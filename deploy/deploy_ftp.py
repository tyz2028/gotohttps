#!/usr/bin/env python3
"""Upload the Remote-Relay server + web client to the FTP host in ftp.json."""
import ftplib
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
with open(os.path.join(ROOT, 'deploy', 'ftp.json'), encoding='utf-8') as f:
    cfg = json.load(f)

FILES = [
    ('server/index.php', 'index.php'),
    ('server/config.php', 'config.php'),
    ('server/.htaccess', '.htaccess'),
    ('web/index.html', 'index.html'),
    ('web/app.js', 'app.js'),
    ('web/style.css', 'style.css'),
]


def main():
    ftp = ftplib.FTP()
    ftp.connect(cfg['host'], int(cfg.get('port', 21)), timeout=30)
    ftp.login(cfg['user'], cfg['password'])
    ftp.set_pasv(True)
    remote_root = cfg.get('remote_root', '/htdocs')
    try:
        ftp.cwd(remote_root)
    except ftplib.error_perm:
        ftp.mkd(remote_root)
        ftp.cwd(remote_root)
    for local_rel, remote_name in FILES:
        local_path = os.path.join(ROOT, local_rel)
        with open(local_path, 'rb') as f:
            ftp.storbinary('STOR ' + remote_name, f)
        print('uploaded', local_rel, '->', remote_root + '/' + remote_name)
    try:
        print('--- remote listing ---')
        ftp.retrlines('LIST')
    except Exception:
        pass
    ftp.quit()


if __name__ == '__main__':
    sys.exit(main())
