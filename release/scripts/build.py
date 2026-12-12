"""Assemble the current working tree into local community packages. Never push or publish."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import tempfile
from stage import ROOT, VERSION, copy, prepare, tree


def run(*cmd, cwd=ROOT, capture=False, **kwargs):
    result = subprocess.run(cmd, cwd=cwd, check=True, stdout=subprocess.PIPE if capture else None, **kwargs)
    if capture:
        return result.stdout.decode().strip()


def digest(path):
    h = hashlib.sha256()
    with path.open('rb') as f:
        while chunk := f.read(1024 * 1024):
            h.update(chunk)
    return h.hexdigest()


def inspect(ref, arch):
    data = json.loads(run('docker','image','inspect',ref,capture=True))[0]
    if (data['Os'],data['Architecture']) != ('linux',arch):
        raise ValueError(f'镜像架构不匹配: {ref}')
    return data['Id']


def image_build(src, args, arch):
    # Either let the original Dockerfiles build the source, or use the local Maven/npm caches.
    if args.host_tools and not args.repack:
        mvn = ['mvn','-B','-ntp','-Dmaven.test.skip=true','-pl','panoragate-server','-am','package']
        if args.maven_settings:
            mvn += ['-s',str(args.maven_settings.resolve(strict=True))]
        if args.maven_repo:
            mvn += ['-Dmaven.repo.local='+str(args.maven_repo.resolve())]
        if arch == 'arm64':
            mvn += ['-Dwebrtc.native.classifier=linux-aarch64']
        run(*mvn,cwd=src)
        run('npm','ci','--no-audit','--no-fund','--prefer-offline',cwd=src/'panoragate-ui')
        run('npm','run','build:prod',cwd=src/'panoragate-ui')
    result = {}
    for service in ('server','web'):
        reference = f'panoragate-build/{service}:{VERSION}-{arch}'
        dockerfile = src / 'deploy/docker' / (service+'.Dockerfile')
        if args.repack:
            data=json.loads(run('docker','image','inspect',reference,capture=True))[0]
            labels=data['Config'].get('Labels') or {}
            if labels.get('org.opencontainers.image.version')!=VERSION or labels.get('org.opencontainers.image.title')!='PanoraGate Community '+service:
                raise ValueError('缓存镜像和当前发行版本不匹配')
            result[service]=reference
            continue
        context = src
        if args.host_tools:
            # Reuse the exact runtime stage without a second compilation inside Docker.
            context = src.parent / service
            context.mkdir()
            text = 'FROM '+dockerfile.read_text().rsplit('\nFROM ',1)[1]
            if service == 'server':
                shutil.copyfile(src/'panoragate-server/target/panoragate-server.jar',context/'server.jar')
                text=text.replace('--from=build /src/panoragate-server/target/panoragate-server.jar','server.jar')
            else:
                tree(src/'panoragate-ui/dist',context/'dist')
                copy(src/'deploy/docker/nginx.conf',context/'deploy/docker/nginx.conf')
                tree(src/'deploy/docker/nginx',context/'deploy/docker/nginx')
                text=text.replace('--from=build /src/panoragate-ui/dist/','dist/')
            if '--from=build' in text:
                raise ValueError('镜像运行阶段已变化，请更新本地构建适配器')
            dockerfile = context/'Dockerfile'
            dockerfile.write_text(text)
        elif arch == 'arm64' and service == 'server':
            dockerfile.write_text(dockerfile.read_text().replace('RUN mvn ', 'RUN mvn -Dwebrtc.native.classifier=linux-aarch64 '))
        run('docker','build','--label','org.opencontainers.image.version='+VERSION,
            '--label','org.opencontainers.image.title=PanoraGate Community '+service,
            '-t',reference,'-f',str(dockerfile),'.',cwd=context)
        inspect(reference,arch)
        result[service]=reference
    if args.desktop:
        for main in ('protocol.rdp.RdpRuntimeCheck','audit.process.AuditRuntimeCheck'):
            run('docker','run','--rm','--pull','never','--network','none','--entrypoint','java',result['server'],
                '-Dloader.main=com.panora.gate.fortress.'+main,'-cp','./panoragate-server.jar',
                'org.springframework.boot.loader.launch.PropertiesLauncher',timeout=120)
    return result


def release_compose(refs, desktop):
    # Keep the source Compose's variables, anchors, maintenance profiles and mounts, not the builder's environment.
    text=(ROOT/'compose.yml').read_text()
    text=text[text.index('x-server-image:'):]
    for role in ('server','web'):
        text,count=re.subn(r'(?m)^( +)build:\n +context: \.\n +dockerfile: deploy/docker/'+role+r'\.Dockerfile\n','',text)
        if count!=1:
            raise ValueError('源码 Compose 构建段已变化，请复核发行配置')
        text=text.replace(f'image: panoragate-{role}:local', 'image: '+refs[role])
    for role in ('mysql','redis'):
        text,n=re.subn(r'(?m)^    image: '+role+r':[^\s]+$', '    image: '+refs[role],text)
        if n!=1: raise ValueError('找不到基础镜像 '+role)
    if not desktop:
        for key in ('RDP','VNC'):
            text=text.replace('${PANORAGATE_'+key+'_ENABLED:-true}', '"false"')
    return '# Community release: prebuilt images only. Use the packaged scripts.\n'+text


def check_compose(folder,refs):
    env={k:v for k,v in os.environ.items() if not k.startswith(('COMPOSE_', 'PANORAGATE_'))}
    config=json.loads(run('docker','compose','--env-file','/dev/null','-f','compose.yml','--profile','*',
                          'config','--format','json',cwd=folder,env=env,capture=True))
    services=config['services']
    if set(services)!=set(refs)|{'init-secrets','rotate-token-secret','rotate-credential-key'}:
        raise ValueError('发行版服务范围意外变化')
    for key,service in services.items():
        if 'build' in service or service['image']!=refs.get(key,refs['server']):
            raise ValueError('发行版镜像配置异常: '+key)
        if any(v.get('type')=='bind' and v['source'].startswith(str(ROOT)) for v in service.get('volumes',[])):
            raise ValueError('禁止绑定源码目录')


def common(folder):
    for item in ['VERSION','CHANGELOG.md','LICENSE','COMMERCIAL-LICENSE.md','LICENSES/RuoYi-MIT.txt',
                 'compose.https.yml','deploy/docker/nginx/listener-tls.inc','deploy/panoragate-backup.py']:
        copy(ROOT/item,folder/item)
    for page in ('STORAGE.md','SSH.md','DESKTOP.md','ACCESS.md','OPERATIONS.md','DOCKER.md','ARCHITECTURE.md','DATABASE.md'):
        copy(ROOT/'docs'/page,folder/'docs'/page)
    copy(ROOT/'panoragate-ui/src/utils/vendor/pako.LICENSE',folder/'LICENSES/pako.LICENSE')
    fortress=ROOT/'panoragate-fortress'
    for source in sorted(fortress.glob('**/src/main/resources/META-INF/third-party')):
        tree(source, folder/'LICENSES'/source.parents[4].name)
    tree(ROOT/'release/templates',folder)
    for cmd in ('install','start','stop','restart','status','backup','upgrade','verify'):
        path=folder/(cmd+'.sh')
        path.write_text('#!/usr/bin/env bash\nset -euo pipefail\ncd "$(dirname "$0")"\nexec python3 -I -B manager.py '+cmd+' "$@"\n')
        path.chmod(0o755)
    migrations=sorted((ROOT/'sql').glob('V*__*.sql'))
    if not migrations or [p.name.split('__')[0] for p in migrations]!=[f'V{i:03d}' for i in range(1,len(migrations)+1)]:
        raise ValueError('数据库迁移编号重复或不连续')
    for path in migrations:
        copy(path,folder/'sql'/path.name)
    return {p.name:digest(p) for p in migrations}


def package(work, out, kind, refs, ids, arch, desktop):
    name=f'panoragate-v{VERSION}-{kind}-{arch}'
    folder=work/name
    folder.mkdir()
    migrations=common(folder)
    (folder/'compose.yml').write_text(release_compose(refs,desktop))
    check_compose(folder,refs)
    manifest={'version':VERSION,'edition':'community','mode':kind,'arch':arch,'desktop':desktop,
              'images':refs,'migrations':migrations}
    if kind=='offline':
        manifest['ids']=ids
        print('正在导出四个镜像到离线包…',flush=True)
        run('docker','image','save','-o',str(folder/'images.tar'),*refs.values())
    (folder/'release.json').write_text(json.dumps(manifest,indent=2,sort_keys=True)+'\n')
    files=sorted(p for p in folder.rglob('*') if p.is_file())
    (folder/'FILES.sha256').write_text(''.join(f'{digest(p)}  {p.relative_to(folder)}\n' for p in files))
    run('bash','verify.sh',cwd=folder)
    archive=out/(name+'.tar.gz')
    run('tar','--sort=name','--owner=0','--group=0','--numeric-owner','--mode=u+rwX,go+rX,go-w',
        '-I','gzip -1 -n','-cf',str(archive),name,cwd=work)
    run('gzip','-t',str(archive))
    return archive


def main():
    parser=argparse.ArgumentParser(description='PanoraGate 本地社区版构建（不推送、不发布）')
    parser.add_argument('--registry',help='另生成在线包，例如 ghcr.io/你的用户名；不会推送镜像')
    parser.add_argument('--desktop',action='store_true',help='加入当前 CPU 架构的桌面构件并强制执行容器自检')
    parser.add_argument('--repack',action='store_true',help='仅更新安装脚本和文档，复用本次同版本已构建的本地镜像')
    parser.add_argument('--host-tools',action='store_true',help='使用本机 Linux Maven/JDK、Node/npm 编译，Docker 只构建运行阶段')
    parser.add_argument('--maven-settings',type=Path)
    parser.add_argument('--maven-repo',type=Path)
    parser.add_argument('--output',type=Path,default=ROOT/'dist')
    args=parser.parse_args()
    if args.registry and not re.fullmatch(r'[a-z0-9][a-z0-9.-]*(?::[0-9]+)?(?:/[a-z0-9][a-z0-9._-]*)+',args.registry):
        parser.error('请输入小写镜像仓库路径，不含协议、密码和尾随斜杠')
    arch={'x86_64':'amd64','aarch64':'arm64'}.get(platform.machine())
    if platform.system()!='Linux' or not arch or run('docker','version','--format','{{.Server.Os}}/{{.Server.Arch}}',capture=True)!='linux/'+arch:
        parser.error('请使用与本机同架构的 Linux Docker（amd64 或 arm64）')
    output=args.output.resolve()
    output.mkdir(parents=True,exist_ok=True)
    final=output/('v'+VERSION)
    if final.exists():
        parser.error(f'{final} 已存在，请换用 --output 或更新版本，不覆盖历史发行包')
    data={}
    for role in ('mysql','redis'):
        ref=re.search(r'(?m)^    image: ('+role+r':\S+)$',(ROOT/'compose.yml').read_text())[1]
        if subprocess.run(['docker','image','inspect',ref],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL).returncode:
            run('docker','pull',ref)
        data[role]=ref
    with tempfile.TemporaryDirectory(prefix='pg-build-') as temp, tempfile.TemporaryDirectory(dir=output,prefix='.pack-') as pending:
        work=Path(temp); src=work/'src'; out=Path(pending)
        print(f'正在构建 PanoraGate {VERSION} / linux-{arch}，桌面组件：{args.desktop}',flush=True)
        if not args.repack:
            prepare(src,arch,args.desktop)
        app=image_build(src,args,arch)
        images={**app,**data}
        ids={k:inspect(v,arch) for k,v in images.items()}
        local={k:f'panoragate-offline/{k}:{VERSION}-{arch}-{ids[k][7:19]}' for k in images}
        for role,ref in local.items():
            run('docker','tag',images[role],ref)
        archives=[]
        if args.registry:
            remote={k:f'{args.registry}/panoragate-{k}:{VERSION}' for k in app}
            archives.append(package(work,out,'online',{**remote,**data},ids,arch,args.desktop))
        archives.append(package(work,out,'offline',local,ids,arch,args.desktop))
        (out/'SHA256SUMS').write_text(''.join(f'{digest(a)}  {a.name}\n' for a in archives))
        out.rename(final)
        print('构建完成：',final)
        print('试装请使用 offline 包。在线包仅在对应镜像已上传后可用。')


if __name__=='__main__':
    try:
        main()
    except (ValueError,OSError,subprocess.CalledProcessError,subprocess.TimeoutExpired) as exc:
        raise SystemExit(f'构建中止：{exc}')
