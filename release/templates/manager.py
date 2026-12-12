"""Community release manager. Uses prebuilt images only; never evaluates a .env as shell code."""
import argparse
import fcntl
import hashlib
import ipaddress
import json
import os
from pathlib import Path
import re
import shutil
import socket
import subprocess
import sys
import tempfile
from urllib.parse import urlsplit

HERE=Path(__file__).resolve().parent
STATE='community.json'
ENV={key:value for key,value in os.environ.items() if not key.startswith(('PANORAGATE_','COMPOSE_'))}


def require(ok, reason):
    if not ok:
        raise SystemExit('操作中止：'+reason)


def execute(*args, env=ENV, cwd=HERE, output=False):
    result=subprocess.run(args,cwd=cwd,env=env,check=True,stdout=subprocess.PIPE if output else None)
    if output:
        return result.stdout.decode().strip()


def sha(path):
    h=hashlib.sha256()
    with path.open('rb') as f:
        while chunk:=f.read(1024*1024): h.update(chunk)
    return h.hexdigest()


def version_key(value):
    match=re.fullmatch(r'(\d+)\.(\d+)\.(\d+)(?:-(alpha|beta|rc)\.(\d+))?',value)
    require(match,'版本号格式错误')
    return (*map(int,match.groups()[:3]), ('alpha','beta','rc',None).index(match[4]),int(match[5] or 0))


def verify():
    print('正在校验发行文件…',flush=True)
    expected={}
    for line in (HERE/'FILES.sha256').read_text().splitlines():
        checksum, name=line.split('  ',1)
        require(name not in expected and not Path(name).is_absolute() and '..' not in Path(name).parts,'校验清单路径无效')
        expected[name]=checksum
    names=set()
    for path in HERE.rglob('*'):
        require(not path.is_symlink(),'不接受发行包内的符号链接')
        if path.is_dir(): continue
        require(path.is_file(),'存在异常文件')
        name=path.relative_to(HERE).as_posix()
        if name=='FILES.sha256': continue
        require(name in expected and sha(path)==expected[name], '文件不在白名单内或校验失败：'+name)
        names.add(name)
    require(names==set(expected),'缺少发行文件')
    meta=json.loads((HERE/'release.json').read_text())
    version_key(meta['version'])
    require(meta['version']==(HERE/'VERSION').read_text().strip() and meta['edition']=='community','版本或版本类型错误')
    require(meta['mode'] in ('online','offline') and ('images.tar' in names)==(meta['mode']=='offline'),'安装包类型不一致')
    require(set(meta['images'])=={'web','server','mysql','redis'},'镜像清单错误')
    print(f"校验通过：社区版 {meta['version']} / linux-{meta['arch']} / {meta['mode']}",flush=True)
    return meta


def safe_path(path):
    path=Path(path)
    require(path.is_absolute() and path==path.resolve() and path!=Path('/') and not any(c in str(path) for c in '\n\r:$'),
            '请使用绝对路径，不允许根目录、符号链接或特殊字符')
    return path


def config(args):
    bind=args.bind
    ipaddress.IPv4Address(bind)
    port=args.port if args.port is not None else (443 if args.tls_dir else 8088)
    require(1 <= port <= 65535,'端口范围为 1–65535')
    require(re.fullmatch('[a-z0-9][a-z0-9_-]{0,47}',args.project),'Compose 项目名格式错误')
    origin=args.origin
    if not origin:
        require(not args.tls_dir and bind=='127.0.0.1','外部访问或 HTTPS 必须传入 --origin，例如 https://gate.example.com')
        origin=','.join('http://'+h+(':'+str(port) if port!=80 else '') for h in ('127.0.0.1','localhost'))
    for value in origin.split(','):
        u=urlsplit(value)
        require(u.scheme in ('http','https') and u.hostname and not u.username and not u.password
                and value==f'{u.scheme}://{u.netloc}' and '*' not in value and not any(c.isspace() for c in value)
                and (not args.tls_dir or u.scheme=='https'),'Origin 必须为完整浏览器源，不含路径、凭据或通配符')
        if u.port is not None: require(1 <= u.port <= 65535,'Origin 端口无效')
    if args.tls_dir:
        cert=safe_path(args.tls_dir)
        require({p.name for p in cert.iterdir()}=={'privkey.pem','fullchain.pem'},'请使用只含两个证书文件的专用目录')
        require(all((cert/n).is_file() and not (cert/n).is_symlink() for n in ('privkey.pem','fullchain.pem')),'请检查专用 TLS 证书目录')
        require(not ((cert/'privkey.pem').stat().st_mode & 0o077),'私钥权限过宽，请设置为 0600')
    return dict(project=args.project,port=port,bind=bind,origin=origin,tls=args.tls_dir)


def compose(root, state, *cmd, output=False):
    folder=root/'releases'/state['version']
    mode='HTTPS' if state['tls'] else 'HTTP'
    env=dict(ENV,PANORAGATE_DEPLOY_ROOT=str(root),PANORAGATE_WEB_ORIGINS=state['origin'],
             PANORAGATE_RDP_ENABLED=str(state['desktop']).lower(),PANORAGATE_VNC_ENABLED=str(state['desktop']).lower())
    env[f'PANORAGATE_{mode}_BIND']=state['bind']
    env[f'PANORAGATE_{mode}_PORT']=str(state['port'])
    files=['-f','compose.yml']
    if state['tls']:
        env['PANORAGATE_TLS_DIR']=state['tls']
        files+=['-f','compose.https.yml']
    return execute('docker','compose','--env-file','/dev/null','--project-name',state['project'],*files,*cmd,
                   env=env,cwd=folder,output=output)


def check_images(meta):
    for role,ref in meta['images'].items():
        data=json.loads(execute('docker','image','inspect',ref,output=True))[0]
        require(data['Os']=='linux' and data['Architecture']==meta['arch'],f'{role} 镜像架构不兼容')
        if meta['mode']=='offline':
            require(data['Id']==meta['ids'][role],f'{role} 离线镜像标识不匹配')
        if role in ('web','server'):
            labels=data['Config'].get('Labels') or {}
            require(labels.get('org.opencontainers.image.version')==meta['version'],f'{role} 版本与发行包不匹配')


def load_images(meta):
    if meta['mode']=='offline':
        print('导入本地镜像，不访问镜像仓库…',flush=True)
        execute('docker','image','load','-i',str(HERE/'images.tar'))
    else:
        print('拉取成品镜像（未发布镜像时，请改用离线包）…',flush=True)
        for ref in meta['images'].values(): execute('docker','pull',ref)
    check_images(meta)


def deploy_files(root, meta, state):
    folder=root/'releases'/meta['version']
    require(not folder.exists(),'此发行目录已存在，请先检查上次安装记录')
    folder.parent.mkdir(mode=0o700,exist_ok=True)
    # Do not duplicate images.tar, or depend on the location/name of the extracted archive.
    shutil.copytree(HERE,folder,ignore=shutil.ignore_patterns('images.tar','FILES.sha256'))
    # Restrictive extractors create 0700 directories. MySQL reads only these public migrations as its own UID.
    (folder/'sql').chmod(0o755)
    for sql in (folder/'sql').glob('*.sql'):
        sql.chmod(0o644)
    state=dict(state,version=meta['version'],desktop=meta['desktop'])
    compose(root,state,'config','--quiet')
    return state


def store(root,state):
    with tempfile.NamedTemporaryFile(mode='w',dir=root,delete=False) as f:
        json.dump(state,f,ensure_ascii=False,indent=2)
        f.flush();os.fsync(f.fileno())
    os.replace(f.name,root/STATE)


def validate_instance(root,state):
    version_key(state['version'])
    marker=(root/'.panoragate-instance-id').read_text().strip()
    require(marker==state['instance'] and marker==(root/'secrets/instance-id').read_text().strip(),'实例与密钥不匹配，请恢复原始密钥')
    # A stable project name must never take over a different installation.
    for cid in execute('docker','ps','-aq','--filter','label=com.docker.compose.project='+state['project'],output=True).split():
        project_dir=execute('docker','inspect','--format','{{ index .Config.Labels "com.docker.compose.project.working_dir" }}',cid,output=True)
        require(Path(project_dir).parent==root/'releases','发现同名的其他部署，已拒绝操作')


def start(root,state):
    validate_instance(root,state)
    meta=json.loads((root/'releases'/state['version']/'release.json').read_text())
    check_images(meta)
    compose(root,state,'up','-d','--no-build','--pull','never','--wait','--wait-timeout','240')
    print('服务已就绪：'+state['origin'].split(',')[0])


def confirm(args, text):
    if not args.yes:
        require(sys.stdin.isatty() and input(text+' [y/N] ').strip().lower() in ('y','yes'),'未确认操作，可使用 --yes 非交互确认')


def install(args,root,meta):
    state=config(args)
    ancestor=next(p for p in [root,*root.parents] if p.exists())
    require(shutil.disk_usage(ancestor).free>=2*1024**3,'部署盘可用空间不足 2 GiB')
    require(not root.exists() or root.is_dir() and not any(root.iterdir()),'安装目录不为空，不会覆盖或重建密钥。已安装请用 start.sh 或 upgrade.sh')
    require(not execute('docker','ps','-aq','--filter','label=com.docker.compose.project='+state['project'],output=True),
            'Compose 项目名已被占用，请使用 --project 指定新的项目名')
    with socket.socket() as probe: probe.bind((state['bind'],state['port']))
    print(f"安装目录：{root}，项目：{state['project']}，监听：{state['bind']}:{state['port']}，桌面组件：{meta['desktop']}")
    confirm(args,'确认初始化全新实例？')
    load_images(meta)
    root.mkdir(mode=0o700,parents=True,exist_ok=True)
    require(root.stat().st_uid==0 and not root.stat().st_mode & 0o077,'部署目录需由 root 持有且权限为 0700')
    state=deploy_files(root,meta,state)
    compose(root,state,'--profile','init','run','--rm','--no-deps','--pull','never','init-secrets')
    state['instance']=(root/'.panoragate-instance-id').read_text().strip()
    # Recording services otherwise create these lazily on first use. A backup before the
    # first session must not create root-owned locks that block the unprivileged server.
    for name in ('ssh','desktop'):
        directory=root/'recordings'/name
        directory.mkdir(mode=0o700)
        lock=directory/'.panoragate.lock'
        lock.touch(mode=0o600,exist_ok=False)
        os.chown(lock,10001,10001,follow_symlinks=False)
        os.chown(directory,10001,10001,follow_symlinks=False)
    store(root,state)
    print('请独立备份原始主密钥：',root/'secrets/server/PANORAGATE_CREDENTIAL_MASTER_KEY')
    print('管理员：admin，临时密码仅从受保护的文件读取：',root/'secrets/server/PANORAGATE_BOOTSTRAP_ADMIN_PASSWORD')
    print('后续可执行：bash',root/'releases'/state['version']/'start.sh','--root',root)
    if not args.init_only:
        confirm(args,'已安全备份主密钥，立即启动？')
        start(root,state)


def backup(root,state,destination):
    dest=safe_path(destination)
    require(dest.parent.is_dir() and not dest.exists() and root not in dest.parents and HERE not in dest.parents,'备份目录必须全新、独立且其父目录须已存在')
    require(not compose(root,state,'ps','--status','running','-q','server','web',output=True),'请先运行 stop.sh，确保所有其他写入方也已停止')
    compose(root,state,'up','-d','--no-build','--pull','never','--wait','--wait-timeout','120','mysql')
    try:
        # The existing backup format is reused. Only the database container reads its client password.
        with tempfile.TemporaryDirectory(prefix='pg-client-') as temp:
            tmp=Path(temp)
            (tmp/'client.cnf').write_text('[client]\n')
            for client in ('mysql','mysqldump'):
                wrapper=tmp/client
                wrapper.write_text('#!/bin/sh\nset -eu\nshift\nexec docker exec -i "$PG_DB_CONTAINER" sh -ec '
                    +"'export MYSQL_PWD=\"$(cat /run/secrets/app-password)\"; exec \"$@\"' -- " +client+' --user=panoragate --host=127.0.0.1 "$@"\n')
                wrapper.chmod(0o700)
            cid=compose(root,state,'ps','-q','mysql',output=True)
            require(re.fullmatch('[0-9a-f]{12,64}',cid),'找不到当前实例 MySQL')
            execute(sys.executable,'-I','-B',str(HERE/'deploy/panoragate-backup.py'),'backup','--offline',
                    '--database','panoragate','--defaults-file',str(tmp/'client.cnf'),'--mysql',str(tmp/'mysql'),
                    '--mysqldump',str(tmp/'mysqldump'),'--data',str(root/'data/platform'),
                    '--recordings',str(root/'recordings/ssh'),'--desktop-recordings',str(root/'recordings/desktop'),
                    '--output',str(dest),env=dict(ENV,PG_DB_CONTAINER=cid))
    finally:
        compose(root,state,'stop','mysql')
    print('备份已校验：',dest,'。密钥、TLS 和部署配置需独立保管；系统仍处于停止状态。')


def upgrade(args,root,state,meta):
    old=json.loads((root/'releases'/state['version']/'release.json').read_text())
    require(version_key(meta['version'])>version_key(state['version']),'只接受更高版本，拒绝重复安装和降级')
    require(old['migrations']==meta['migrations'],'数据库迁移清单有变化，需要人工审核迁移；未停服、未执行 SQL')
    require(meta['arch']==old['arch'] and meta['desktop']==state['desktop'],'不支持自动切换架构或桌面构建类型')
    require(args.key_backed_up,'请先单独备份当前主密钥和配置，再传 --key-backed-up 确认')
    dest=safe_path(args.backup)
    require(dest.parent.is_dir() and not dest.exists() and root not in dest.parents and HERE not in dest.parents,'请选择新的独立备份目录，父目录须已存在')
    confirm(args,'将停止本实例、备份并切换到新版本，确认其他写入方均已停止？')
    load_images(meta)
    compose(root,state,'stop')
    backup(root,state,dest)
    new=deploy_files(root,meta,state)
    start(root,new)
    store(root,new)
    print('升级成功，原版本目录和备份均已保留。')


def main():
    os.umask(0o077)
    parser=argparse.ArgumentParser(description='PanoraGate 社区版部署管理')
    commands=parser.add_subparsers(dest='cmd',required=True)
    for name in ('install','start','stop','restart','status','backup','upgrade','verify'):
        sub=commands.add_parser(name)
        if name!='verify': sub.add_argument('--root',default='/opt/panoragate',help='实例数据目录（绝对路径）')
        if name in ('install','upgrade'): sub.add_argument('--yes',action='store_true',help='非交互确认')
        if name=='install':
            sub.add_argument('--project',default='panoragate-community')
            sub.add_argument('--bind',default='127.0.0.1')
            sub.add_argument('--port',type=int)
            sub.add_argument('--origin',help='实际浏览器 Origin，例如 https://gate.example.com')
            sub.add_argument('--tls-dir',help='只含 fullchain.pem 和 privkey.pem 的证书目录')
            sub.add_argument('--init-only',action='store_true',help='仅初始化，独立备份主密钥后使用 start.sh')
        if name=='backup': sub.add_argument('--output',required=True)
        if name=='upgrade':
            sub.add_argument('--backup',required=True)
            sub.add_argument('--key-backed-up',action='store_true')
    args=parser.parse_args()
    if args.cmd=='verify':
        verify();return
    require(os.geteuid()==0 and sys.platform=='linux','请在 Linux Docker 主机上使用 sudo bash 运行')
    root=safe_path(args.root)
    require(root!=HERE and HERE not in root.parents and (root not in HERE.parents or args.cmd not in ('install','upgrade')),'部署目录与发行包必须分开')
    meta=verify() if args.cmd in ('install','upgrade') else None
    if meta:
        require(execute('docker','version','--format','{{.Server.Os}}/{{.Server.Arch}}',output=True)=='linux/'+meta['arch'],'CPU 架构不匹配')
    compose_version=execute('docker','compose','version','--short',output=True)
    require(tuple(map(int,re.match(r'v?(\d+)\.(\d+)\.(\d+)',compose_version).groups()))>=(2,24,4),'需要 Docker Compose 2.24.4+')
    lock_path=Path('/run/lock')/('panoragate-'+hashlib.sha256(str(root).encode()).hexdigest()[:20]+'.lock')
    with os.fdopen(os.open(lock_path,os.O_CREAT|os.O_WRONLY|os.O_NOFOLLOW,0o600),'w') as lock:
        fcntl.flock(lock,fcntl.LOCK_EX|fcntl.LOCK_NB)
        if args.cmd=='install':
            install(args,root,meta);return
        require((root/STATE).is_file(),'未发现发行版安装记录，请检查 --root；脚本不会接管已有源码部署')
        state=json.loads((root/STATE).read_text())
        validate_instance(root,state)
        if args.cmd=='status': compose(root,state,'ps','-a')
        if args.cmd in ('stop','restart'): compose(root,state,'stop')
        if args.cmd in ('start','restart'): start(root,state)
        if args.cmd=='backup': backup(root,state,args.output)
        if args.cmd=='upgrade': upgrade(args,root,state,meta)


if __name__=='__main__':
    try:
        main()
    except (OSError,ValueError,KeyError,subprocess.CalledProcessError) as exc:
        raise SystemExit(f'操作失败：{exc}。请检查配置和服务状态，勿删除已有密钥或数据。')
