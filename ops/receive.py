"""One buffered POST from the local nginx socket. Run as crm-deploy, never as root."""
import hashlib
import http.client
import io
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
    conn = http.client.HTTPSConnection(parsed.hostname, timeout=20)
    deadline = time.monotonic() + 105
    try:
        conn.request('GET', parsed.path + '?' + parsed.query)
        response = conn.getresponse()
        if response.status != 200:
            raise ValueError('Storage refused request')
        archive = io.BytesIO()
        limit = 80 * 1024**2
        while chunk := response.read(256 * 1024):
            if archive.tell() + len(chunk) > limit or time.monotonic() > deadline:
                raise ValueError('Artifact too large or too slow')
            archive.write(chunk)
        with zipfile.ZipFile(archive) as bundle:
            entry, = bundle.infolist()
            if not re.fullmatch(r'crm-backend-[^/]+\.jar', entry.filename) or entry.file_size > limit:
                raise ValueError('Invalid artifact')
            return bundle.read(entry)
    finally:
        conn.close()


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
    try:
        body = download(stream.read(size).decode('ascii'))
    except (OSError, http.client.HTTPException, ValueError, zipfile.BadZipFile) as exc:
        print('Artifact retrieval:', type(exc).__name__, file=sys.stderr)
        reply(502, 'Artifact retrieval failed')
    if hashlib.sha256(body).hexdigest() != digest:
        reply(400, 'JAR checksum mismatch')
    result = subprocess.run(['sudo', '-n', '/usr/local/sbin/crm-install', sha, digest],
                            input=body, stdout=sys.stderr)
    if result.returncode != 0:
        reply(502, 'Deployment failed. Check server journal and rollback status.')
    reply(200, f'deployed {sha} {digest}')


if __name__ == '__main__':
    main()
