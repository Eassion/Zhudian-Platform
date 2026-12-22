"""One buffered POST from the local nginx socket. Run as crm-deploy, never as root."""
import hashlib
import http.client
import io
from concurrent.futures import ThreadPoolExecutor, wait, FIRST_COMPLETED
from math import ceil
import time
import urllib.parse
import zipfile
import re
import subprocess
import sys
from http import HTTPStatus
from http.client import parse_headers

import jwt

ISSUER = 'https://token.actions.githubusercontent.com'
REPOSITORY = 'Eassion/Zhudian-Platform'
MAIN = 'refs/heads/main'
WORKFLOW = f'{REPOSITORY}/.github/workflows/backend.yml@{MAIN}'


def reply(status, message):
    print(f'HTTP/1.0 {status} {HTTPStatus(status).phrase}\r\nContent-Type: text/plain\r\n'
          f'Connection: close\r\n\r\n{message}', flush=True)
    sys.exit(0)


def authorize(token, digest):
    header = jwt.get_unverified_header(token)
    if header.get('alg') != 'RS256' or not header.get('kid'):
        raise ValueError()
    key = jwt.PyJWKClient(ISSUER + '/.well-known/jwks', timeout=10).get_signing_key_from_jwt(token)
    claims = jwt.decode(token, key.key, algorithms=['RS256'], issuer=ISSUER,
                        audience='crm-backend-' + digest, options={'require': ['exp', 'iat', 'nbf']})
    expected = {'iss': ISSUER, 'repository': REPOSITORY, 'repository_id': '1491125440', 'repository_owner_id': '146428224',
                'ref': MAIN, 'workflow_ref': WORKFLOW, 'runner_environment': 'github-hosted'}
    if any(str(claims.get(k)) != v for k, v in expected.items()):
        raise ValueError()
    if claims['event_name'] not in ('push', 'workflow_dispatch') or not re.fullmatch('[a-f0-9]{40}', claims['sha']):
        raise ValueError()
    return claims['sha']


def download(url):
    # Only signed GitHub artifact storage URLs, never follow redirects or log the query.
    parsed = urllib.parse.urlsplit(url)
    if (parsed.scheme != 'https' or parsed.port not in (None, 443) or parsed.username
            or not parsed.hostname or not parsed.hostname.endswith(('.blob.core.windows.net',
                '.actions.githubusercontent.com', '.githubusercontent.com'))):
        raise ValueError('Invalid storage host')
    path = parsed.path + '?' + parsed.query
    deadline = time.monotonic() + 390
    limit = 80 * 1024**2

    def fetch(start, end):
        chunk = bytearray()
        total = None
        for attempt in range(4):
            now = time.monotonic()
            if now >= deadline:
                raise TimeoutError('Artifact deadline exceeded')
            attempt_deadline = min(deadline, now + 90)
            offset = start + len(chunk)
            conn = http.client.HTTPSConnection(parsed.hostname, timeout=min(20, deadline - now))
            try:
                conn.request('GET', path, headers={'Range': f'bytes={offset}-{end}'})
                response = conn.getresponse()
                if response.status in (408, 429, 500, 502, 503, 504):
                    raise OSError(f'Temporary artifact response {response.status}')
                prefix = f'bytes {offset}-{end}/'
                content_range = response.getheader('Content-Range', '')
                if response.status != 206 or not content_range.startswith(prefix):
                    raise ValueError(f'Invalid range response {response.status}')
                size = int(content_range[len(prefix):])
                if total is not None and size != total:
                    raise ValueError('Inconsistent archive size')
                total = size
                while len(chunk) < end - start + 1:
                    if time.monotonic() >= attempt_deadline:
                        raise TimeoutError('Incomplete artifact range')
                    data = response.read1(min(65536, end - start + 1 - len(chunk)))
                    if not data:
                        raise OSError('Incomplete artifact range')
                    chunk.extend(data)
                if time.monotonic() >= deadline:
                    raise TimeoutError('Artifact deadline exceeded')
                return total, chunk
            except (OSError, http.client.HTTPException) as exc:
                if attempt == 3 or time.monotonic() >= deadline:
                    raise
                print(f'Retrying artifact range {start + len(chunk)}-{end}: {type(exc).__name__}',
                      file=sys.stderr)
            finally:
                conn.close()
            time.sleep(attempt + 1)

    size, _ = fetch(0, 0)
    if not 0 < size <= limit:
        raise ValueError('Invalid archive size')
    print(f'Fetching {size} bytes', file=sys.stderr)
    block = max(256 * 1024, ceil(size / 24))
    with ThreadPoolExecutor(max_workers=24) as pool:
        parts = [pool.submit(fetch, i, min(size, i + block) - 1) for i in range(0, size, block)]
        pending = set(parts)
        while pending:
            done, pending = wait(pending, timeout=15, return_when=FIRST_COMPLETED)
            for part in done:
                if part.result()[0] != size:
                    raise ValueError('Inconsistent archive size')
            print(f'Downloaded {len(parts)-len(pending)}/{len(parts)} parts', flush=True)
        archive = io.BytesIO()
        for part in parts:
            archive.write(part.result()[1])
    with zipfile.ZipFile(archive) as bundle:
        entry, = bundle.infolist()
        if not re.fullmatch(r'crm-backend-[^/]+\.jar', entry.filename) or entry.file_size > limit:
            raise ValueError('Invalid artifact')
        return bundle.read(entry)


def main():
    stream = sys.stdin.buffer
    if stream.readline(128).split()[:2] != [b'POST', b'/backend']:
        reply(400, 'Invalid request')
    headers = parse_headers(stream)
    digest = headers.get('X-SHA256', '')
    size = int(headers.get('Content-Length', '0'))
    if not re.fullmatch('[a-f0-9]{64}', digest) or not 0 < size <= 8192:
        reply(400, 'Invalid deployment metadata')
    try:
        sha = authorize(headers.get('Authorization', '').removeprefix('Bearer '), digest)
    except (jwt.PyJWTError, KeyError, ValueError, TypeError, OSError) as exc:
        print('OIDC verification:', type(exc).__name__, file=sys.stderr)
        reply(403, 'Invalid deployment identity')
    # Keep the stream alive across the TLS proxy. Only the final verified receipt means success.
    print('HTTP/1.0 200 OK\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\nAuthorized', flush=True)
    try:
        body = download(stream.read(size).decode('ascii'))
    except (OSError, http.client.HTTPException, ValueError, zipfile.BadZipFile) as exc:
        print('Artifact retrieval:', type(exc).__name__, file=sys.stderr)
        return print('Artifact retrieval failed')
    if hashlib.sha256(body).hexdigest() != digest:
        return print('JAR checksum mismatch')
    result = subprocess.run(['sudo', '-n', '/usr/local/sbin/crm-install', sha, digest],
                            input=body, stdout=sys.stderr)
    if result.returncode != 0:
        return print('Deployment failed. Check server journal and rollback status.')
    print(f'deployed {sha} {digest}')


if __name__ == '__main__':
    main()
