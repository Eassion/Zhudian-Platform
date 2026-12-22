#!/bin/bash
# Run only on the existing CRM Docker Compose host, after reviewing these files.
set -euo pipefail
cd "$(dirname "$0")"
[[ $(id -u) == 0 && -f /opt/crm-organization/compose.yaml ]]
/usr/bin/python3 -I -c 'import jwt, cryptography'
if ! id crm-deploy >/dev/null 2>&1; then
    useradd --system --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin crm-deploy
fi
install -D -m 0644 receive.py /usr/local/lib/crm-deploy/receive.py
install -m 0755 crm-install /usr/local/sbin/crm-install
install -m 0644 crm-deploy.socket crm-deploy@.service /etc/systemd/system/
printf '%s\n' 'crm-deploy ALL=(root) NOPASSWD: /usr/local/sbin/crm-install ^[0-9a-f]{40} [0-9a-f]{64}$' > /etc/sudoers.d/.crm-deploy.tmp
chmod 0440 /etc/sudoers.d/.crm-deploy.tmp
visudo -cf /etc/sudoers.d/.crm-deploy.tmp
mv /etc/sudoers.d/.crm-deploy.tmp /etc/sudoers.d/crm-deploy
systemctl daemon-reload
systemctl enable --now crm-deploy.socket
install -m 0644 zz-crm-deploy.conf /etc/nginx/conf.d/
nginx -t
systemctl reload nginx
