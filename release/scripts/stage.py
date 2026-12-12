"""Create a clean, versioned source tree. Never edit the developer's working copy."""
import json
import re
import shutil
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
VERSION = (ROOT / 'VERSION').read_text().strip()
if not re.fullmatch(r'(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)\.(?:0|[1-9]\d*)(?:-(?:alpha|beta|rc)\.[1-9]\d*)?', VERSION):
    raise ValueError('VERSION 应为 1.2.3 或 1.2.3-alpha.1 / beta.1 / rc.1')


def copy(src, dst):
    if src.is_symlink() or not src.is_file():
        raise ValueError(f'仅允许常规文件: {src}')
    dst.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(src, dst)
    dst.chmod(0o755 if dst.suffix == '.sh' or dst.name == 'panoragate-rdp-replay' else 0o644)


def tree(src, dst, skip=()):
    if src.is_symlink():
        raise ValueError(f'不允许符号链接: {src}')
    for p in src.iterdir():
        if p.name in skip or p.name in ('node_modules', 'target', '.git', '.idea', '.local', '__pycache__'):
            continue
        if p.is_symlink() or p.name.startswith('.env') or p.suffix.lower() in ('.key','.pem','.pfx','.p12','.jks','.clixml','.log'):
            raise ValueError(f'拒绝打包本地文件: {p}')
        if p.is_dir():
            tree(p, dst / p.name, skip)
        else:
            copy(p, dst / p.name)


def prepare(work, arch, desktop):
    old = ET.parse(ROOT / 'pom.xml').findtext('{*}version')
    for file in ('LICENSE','LICENSES/RuoYi-MIT.txt','deploy/docker/web.Dockerfile','deploy/docker/server.Dockerfile','deploy/docker/nginx.conf'):
        copy(ROOT/file, work/file)
    tree(ROOT/'deploy/docker/nginx', work/'deploy/docker/nginx')
    # Only Maven modules, main sources and an explicit frontend allowlist enter the build context.
    def module(rel):
        src, dst = ROOT/rel, work/rel
        pom = (src/'pom.xml').read_text()
        dst.mkdir(parents=True, exist_ok=True)
        (dst/'pom.xml').write_text(pom.replace('>'+old+'<', '>'+VERSION+'<'))
        if (src/'src/main').is_dir():
            tree(src/'src/main',dst/'src/main',('native',))
        for item in ET.fromstring(pom).findall('{*}modules/{*}module'):
            name=item.text.strip()
            if not re.fullmatch('panoragate-[a-z0-9-]+', name):
                raise ValueError(f'未识别的子模块: {name}')
            module(rel/name)
    module(Path('.'))
    config=work/'panoragate-server/src/main/resources/application.yml'
    text=config.read_text()
    if f'  version: {old}\n' not in text:
        raise ValueError('后端开发版版本不一致')
    config.write_text(text.replace(f'  version: {old}\n', f'  version: {VERSION}\n', 1))
    if desktop:
        machine={'amd64':'linux-x86_64','arm64':'linux-aarch64'}[arch]
        for module_path, manifest in [('panoragate-native-audit','audit-libraries.list'),
                ('panoragate-protocol/panoragate-protocol-rdp','native-libraries.list')]:
            base=Path('panoragate-fortress')/module_path/'src/main/resources/native'
            names=[manifest]+(ROOT/base/machine/manifest).read_text().splitlines()
            if manifest=='native-libraries.list':
                # OpenSSL loads the legacy provider by filename, not as a JNI preload.
                names.append('legacy.so')
            for name in names:
                if not re.fullmatch(r'[A-Za-z0-9_+.-]+',name) or name.startswith('.'):
                    raise ValueError('原生组件清单包含非法文件名')
                rel=base/machine/name
                copy(ROOT/rel,work/rel)
        for file in ('panoragate-rdp-replay','runtime-files.list','runtime-files.sha256'):
            rel=base/'rdp-replay'/machine/file
            copy(ROOT/rel,work/rel)
    ui = work/'panoragate-ui'
    for directory in ('src','html','public','vite'):
        tree(ROOT/'panoragate-ui'/directory,ui/directory)
    for name in ('.env.production','vite.config.js','index.html','package.json','package-lock.json'):
        copy(ROOT/'panoragate-ui'/name,ui/name)
    for name in ('package.json','package-lock.json'):
        package=json.loads((ui/name).read_text())
        package['version']=VERSION
        if name=='package-lock.json':
            package['packages']['']['version']=VERSION
        (ui/name).write_text(json.dumps(package,ensure_ascii=False,indent=2)+'\n')
    html=ui/'index.html'
    html.write_text(html.read_text().replace('<head>',f'<head>\n  <meta name="panoragate-version" content="{VERSION}">',1))
