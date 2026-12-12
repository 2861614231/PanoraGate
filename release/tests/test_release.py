"""Offline release checks; no Docker daemon, real deployment, credentials or network needed."""
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest
from unittest.mock import patch

RELEASE=Path(__file__).resolve().parents[1]
sys.path[:0]=[str(RELEASE/'scripts'),str(RELEASE/'templates')]
import build
import manager


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        temp=TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.work=Path(temp.name).resolve()
        self.root=self.work/'instance'
        self.state={'version':'0.1.0-alpha.1','desktop':True}
        old=self.root/'releases'/self.state['version']
        old.mkdir(parents=True)
        self.args=SimpleNamespace(backup=str(self.work/'backup'),key_backed_up=True,yes=True)
        self.meta={'version':'0.1.0-alpha.2','arch':'amd64','migrations':{'V001.sql':'same'},'desktop':True}
        (old/'release.json').write_text(json.dumps(dict(self.meta,**self.state)))

    def test_semver_order(self):
        versions=['0.1.0-alpha.1','0.1.0-alpha.10','0.1.0-beta.1','0.1.0-rc.2','0.1.0','0.1.1-alpha.1','0.10.0','1.0.0']
        self.assertEqual(versions,sorted(reversed(versions),key=manager.version_key))
        for invalid in ('latest','../../etc','1.0','1.0.0-preview'):
            with self.assertRaises(SystemExit): manager.version_key(invalid)

    def test_unsafe_roots_are_rejected(self):
        link=self.work/'link';link.symlink_to(self.root,target_is_directory=True)
        for value in ('/', 'relative', link, link/'other', self.root/'../other'):
            with self.assertRaises(SystemExit): manager.safe_path(value)

    def test_external_http_requires_explicit_origin(self):
        args=SimpleNamespace(bind='127.0.0.1',port=9090,origin=None,project='demo',tls_dir=None)
        self.assertIn('http://localhost:9090',manager.config(args)['origin'])
        args.bind='0.0.0.0'
        for value in (None,'*','https://server.example.com/','http://user@example.com'):
            args.origin=value
            with self.assertRaises(SystemExit): manager.config(args)

    def test_upgrade_preconditions_precede_any_docker_call(self):
        with patch.object(manager,'execute') as call:
            for change in ({'version':'0.1.0-alpha.1'},{'version':'0.0.1'},{'arch':'arm64'},
                           {'desktop':False},{'migrations':{'V001.sql':'changed'}},{'migrations':{}}):
                with self.assertRaises(SystemExit):
                    manager.upgrade(self.args,self.root,self.state,{**self.meta,**change})
            self.args.key_backed_up=False
            with self.assertRaises(SystemExit): manager.upgrade(self.args,self.root,self.state,self.meta)
            call.assert_not_called()

    def test_upgrade_does_not_select_new_version_before_health(self):
        steps=[]
        def hook(name):
            def record(*args,**kwargs):
                steps.append(name)
                if name=='deploy': return {**self.state,'version':self.meta['version']}
                if name=='start' and fail: raise RuntimeError('synthetic failure')
            return record
        with patch.multiple(manager,load_images=hook('load'),compose=hook('stop'),backup=hook('backup'),
                            deploy_files=hook('deploy'),start=hook('start'),store=hook('store')):
            fail=True
            with self.assertRaises(RuntimeError): manager.upgrade(self.args,self.root,self.state,self.meta)
            self.assertEqual(steps,['load','stop','backup','deploy','start'])
            steps.clear();fail=False
            manager.upgrade(self.args,self.root,self.state,self.meta)
            self.assertEqual(steps,['load','stop','backup','deploy','start','store'])

    def test_compose_only_replaces_images_and_build(self):
        refs={name:'example.invalid/demo/'+name+':v' for name in ['web','server','mysql','redis']}
        text=build.release_compose(refs,False)
        for image in refs.values(): self.assertIn('image: '+image,text)
        self.assertNotIn('build:',text)
        self.assertNotIn('app-proxy',text)
        self.assertIn('PANORAGATE_RDP_ENABLED: "false"',text)
        self.assertIn('PANORAGATE_VNC_ENABLED: "false"',text)
        self.assertIn('network_mode: none',text)
        self.assertIn('${PANORAGATE_DEPLOY_ROOT:-/opt/panoragate}',text)

    def test_package_inventory_is_explicit(self):
        folder=self.work/'pack'
        migrations=build.common(folder)
        self.assertTrue(migrations)
        paths=[p.relative_to(folder).as_posix() for p in folder.rglob('*') if p.is_file()]
        for required in ('install.sh','upgrade.sh','deploy/docker/nginx/listener-tls.inc','deploy/panoragate-backup.py',
                         'LICENSE','LICENSES/RuoYi-MIT.txt','LICENSES/pako.LICENSE'):
            self.assertIn(required,paths)
        for path in paths:
            self.assertNotIn('secrets/',path)
            self.assertFalse(path.startswith(('.env','config/','recordings/','logs/','deploy/docker/extensions/')))
            self.assertFalse(path.endswith(('.key','.pem','.pyc','.log','.clixml')))


if __name__=='__main__':
    unittest.main()
