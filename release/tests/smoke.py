#!/usr/bin/env python3
"""Test a trusted local offline archive with its own project, ports, synthetic data and keys."""
import argparse
import hashlib
import http.client
import json
import os
from pathlib import Path
import socket
import subprocess
import sys
import tarfile
import tempfile
import uuid


def checksum(path):
    h=hashlib.sha256()
    with path.open('rb') as f:
        while part:=f.read(1024*1024): h.update(part)
    return h.hexdigest()


def probe(port,version):
    for path, status, marker in (('/',200,'panoragate-version" content="'+version),('/prod-api/',200,version),('/prod-api/getInfo',401,'')):
        conn=http.client.HTTPConnection('127.0.0.1',port,timeout=10)
        try:
            conn.request('GET',path)
            res=conn.getresponse()
            if res.status!=status or marker not in res.read().decode():
                raise RuntimeError(f'{path}: unexpected HTTP status or version: {res.status}')
        finally: conn.close()


def test(archive,work):
    project='pg-release-test-'+uuid.uuid4().hex[:12]
    name=archive.name.removesuffix('.tar.gz')
    folder=work/name
    root=work/'instance'
    expected=(archive.parent/'SHA256SUMS').read_text().splitlines()
    if f'{checksum(archive)}  {archive.name}' not in expected:
        raise RuntimeError('Archive checksum mismatch')
    with tarfile.open(archive,'r|gz') as tf:
        for part in tf:
            path=Path(part.name)
            if path.parts[:1]!=(name,) or '..' in path.parts or not (part.isfile() or part.isdir()):
                raise RuntimeError('Unexpected tar entry')
            tf.extract(part,work, set_attrs=False)
    # Ignore the user's Compose project and environment. The only reachable host port is random loopback.
    env={k:v for k,v in os.environ.items() if not k.startswith(('PANORAGATE_','COMPOSE_','DOCKER_HOST','DOCKER_CONTEXT'))}
    def run(*args, fail=False, quiet=False):
        result=subprocess.run(args,env=env,cwd=folder,timeout=420,stdout=subprocess.DEVNULL if quiet else None,
                              stderr=subprocess.PIPE if fail else None)
        if (result.returncode==0)==fail: raise RuntimeError('Unexpected result: '+str(args[:2]))
        return result.stderr or b''
    def command(script,*args,**options): return run('bash',script+'.sh','--root',str(root),*args,**options)
    with socket.socket() as s:
        s.bind(('127.0.0.1',0));port=s.getsockname()[1]
    meta=json.loads((folder/'release.json').read_text())
    if meta['mode']!='offline': raise RuntimeError('An offline archive is required')
    run('bash','verify.sh')
    marker=folder/'unexpected.txt'; marker.write_text('test')
    run('bash','verify.sh',fail=True,quiet=True)
    marker.unlink()
    try:
        command('install','--project',project,'--port',str(port),'--yes')
        probe(port,meta['version'])
        key=root/'secrets/server/PANORAGATE_CREDENTIAL_MASTER_KEY'
        before=checksum(key)
        if '安装目录不为空'.encode() not in command('install','--project',project,'--yes',fail=True):
            raise RuntimeError('Repeated initialization was not refused as expected')
        if '只接受更高版本'.encode() not in command('upgrade','--backup',str(work/'bad-upgrade'),'--yes','--key-backed-up',fail=True):
            raise RuntimeError('Same-version upgrade was not refused as expected')
        for kind in ('ssh','desktop'):
            (root/'recordings'/kind/'fixture.txt').write_text('synthetic-'+kind)
        (root/'data/platform/fixture.txt').write_text('synthetic-data')
        command('status')
        command('stop')
        dest=work/'snapshot'
        command('backup','--output',str(dest))
        run('python3','-I','-B','deploy/panoragate-backup.py','verify','--backup',str(dest))
        if (dest/'secrets').exists() or (dest/'database.sql').stat().st_size==0: raise RuntimeError('Invalid backup')
        for group,kind in [('recordings','ssh'),('desktop-recordings','desktop'),('data','data')]:
            if (dest/group/'fixture.txt').read_text()!='synthetic-'+kind: raise RuntimeError('Missing backup content')
            if kind!='data': (root/'recordings'/kind/'fixture.txt').unlink()
        command('start')
        probe(port,meta['version'])
        if checksum(key)!=before: raise RuntimeError('Master key changed')
        print('PASS: release checksums, tamper rejection, isolated install, SPA/API versions, authentication, duplicate install/upgrade refusal, backup verification, restart and key preservation.')
    except Exception:
        for service in ('mysql','redis','server','web'):
            cid=project+'-'+service+'-1'
            diag=subprocess.run(['docker','logs','--tail','90',cid],env=env,text=True,capture_output=True)
            for line in (diag.stdout+diag.stderr).splitlines():
                if any(word in line.lower() for word in ('error','denied','failed','exception','/docker-entrypoint-initdb.d/v03')) and not any(word in line.lower() for word in ('password','token','secret','credential','jdbc:')):
                    print(service,line[:165],flush=True)
        raise
    finally:
        # No source directories, existing projects, named volumes or images are removed.
        run('docker','compose','--env-file','/dev/null','-p',project,'-f','compose.yml','down','--timeout','20')


if __name__=='__main__':
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive',type=Path)
    args=parser.parse_args()
    if os.geteuid()!=0 or sys.platform!='linux': raise SystemExit('Use a dedicated local rootful Linux Docker test host')
    with tempfile.TemporaryDirectory(prefix='pg-release-test-',dir='/var/tmp') as work:
        test(args.archive.resolve(strict=True),Path(work))
