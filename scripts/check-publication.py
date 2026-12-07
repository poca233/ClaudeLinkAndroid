"""Check the files Git would publish; never print matched secret values."""
from pathlib import Path
import re
import subprocess
import sys
from urllib.parse import urlsplit

root = Path(__file__).resolve().parents[1]
listing = subprocess.check_output(['git', '-C', str(root), 'ls-files', '--cached', '--others', '--exclude-standard', '-z'])
names = sorted(set(filter(None, listing.decode('utf-8').split('\0'))))
problems = []
token = re.compile(rb'(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{50,}|-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----)')
urls = re.compile(r'(?:socks5?|https?|trojan|vless|vmess|ss)://[^\s<>"\x27]+')
for name in names:
    path = root / name
    if not path.is_file():
        continue
    parts = Path(name).parts
    if '.git' in parts or path.name in {'local.properties', 'service-account-credentials.json'} or path.suffix.lower() in {'.keystore', '.jks', '.enc', '.log'}:
        problems.append((name, 'private/local file type'))
        continue
    # Upstream test certificates and key fixtures are public source, not user data.
    if name.startswith('vendor/sing-box/'):
        continue
    data = path.read_bytes()
    if token.search(data):
        problems.append((name, 'credential/private-key pattern'))
    text = data.decode('utf-8', errors='ignore')
    if re.search(r'https?://[^\s<>"\x27]*(?:token2|access_token|api_key)=[A-Za-z0-9_-]{12,}', text):
        problems.append((name, 'live-looking token in URL'))
    for candidate in urls.findall(text):
        try:
            url = urlsplit(candidate)
            host = url.hostname or ''
        except ValueError:
            continue
        placeholder = host in {'localhost', '127.0.0.1', '::1', '10.0.2.2', 'example.com', 'example.org', 'example.net'} or '.example.' in host or host.endswith('.example')
        if url.password and host and not placeholder and '$' not in candidate and '{' not in candidate:
            problems.append((name, 'non-example proxy credential URL'))
if problems:
    for name, reason in sorted(set(problems)):
        print(f'BLOCKED: {name}: {reason}')
    sys.exit(1)
print(f'Publication check passed for {len(names)} files; no secret values were printed.')
