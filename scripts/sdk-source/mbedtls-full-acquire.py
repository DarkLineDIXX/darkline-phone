#!/usr/bin/env python3
"""Acquire only exact, reviewed C/H/build/notice blobs from two pinned trees.
Offline dry-run by default; no ref, commit, tree, submodule checkout or archive fetch.
"""
import argparse,hashlib,json,os,pathlib,re,subprocess,tempfile
HERE=pathlib.Path(__file__).resolve().parent
PLAN=HERE/'mbedtls-full-reviewed.json'
PLAN_SHA='972c6db881b3c20e061d1a721777650f4459fead86bad1a82ac279a05dd3df59'
M_REMOTE='https://gitlab.linphone.org/BC/public/external/mbedtls.git'
F_REMOTE='https://github.com/Mbed-TLS/mbedtls-framework.git'
M_COMMIT='bd38a8932dd6ffb12d5916e6303115456f3346f1'
F_COMMIT='ced31491c5ec907a6be533512f19dc1779230ac1'
F_PATHS={'framework/LICENSE','framework/CMakeLists.txt','framework/scripts/mbedtls_framework/__init__.py','framework/scripts/mbedtls_framework/build_tree.py','framework/scripts/mbedtls_framework/config_common.py','framework/scripts/mbedtls_framework/config_macros.py','framework/scripts/mbedtls_framework/typing_util.py'}
M_ROOT={'LICENSE','CMakeLists.txt','.gitmodules','cmake/MbedTLSConfig.cmake.in','scripts/config.py','scripts/framework_scripts_path.py','scripts/project_name.txt'}
def run(args,**kw):
    return subprocess.run(args,check=True,capture_output=True,timeout=240,**kw)
def load():
    raw=PLAN.read_bytes()
    if hashlib.sha256(raw).hexdigest()!=PLAN_SHA:raise ValueError('reviewed manifest changed')
    m=json.loads(raw); rows=m['files']
    if (m['commit'],m['source_git_url'],m['framework_commit'],m['framework_git_url'],len(rows))!=(M_COMMIT,M_REMOTE,F_COMMIT,F_REMOTE,324):raise ValueError('wrong scope')
    seen=set()
    for e in rows:
        name=e['path'];p=pathlib.PurePosixPath(name)
        if p.is_absolute() or '..' in p.parts or str(p)!=name or name in seen or '\\' in name or e['mode'] not in ('100644','100755') or not re.fullmatch('[a-f0-9]{40}',e['git_blob_sha']):raise ValueError('unsafe path')
        seen.add(name)
        if e['origin']=='framework':
            if name not in F_PATHS or e['mode']!='100644' or not 0<e['tree_size']<2*1024*1024:raise ValueError('unapproved framework file')
        elif e['origin']=='mbedtls':
            if not (name in M_ROOT or (name.startswith('include/') and (p.suffix=='.h' or p.name=='CMakeLists.txt')) or (name.startswith('library/') and (p.suffix in ('.c','.h') or p.name=='CMakeLists.txt')) or (name.startswith('3rdparty/') and (p.suffix in ('.c','.h') or p.name in ('CMakeLists.txt','README.md'))) or (name.startswith('pkgconfig/') and (p.name=='CMakeLists.txt' or p.suffix=='.cmake' or name.endswith('.pc.in')))):
                raise ValueError('nonreviewed production class')
            if e['mode']=='100755' and name!='scripts/config.py':raise ValueError('unexpected executable')
        else:raise ValueError('unknown origin')
    return m
def blobs(remote,rows,root,require_head=None):
    env=dict(os.environ,GIT_TRACE_PACKET='1')
    proof=run(['git','-c','protocol.version=2','ls-remote',remote,'HEAD'],env=env)
    if not re.search(br'fetch=[^\n]*\bfilter\b',proof.stderr):raise ValueError('server did not offer filter')
    if require_head and require_head.encode() not in proof.stdout:raise ValueError('vendor HEAD changed, revalidate exact tree')
    git=root/'git';git.mkdir(parents=True)
    run(['git','-C',str(git),'init','-q'])
    run(['git','-C',str(git),'remote','add','origin',remote])
    wanted=sorted({r['git_blob_sha'] for r in rows})
    run(['git','-C',str(git),'-c','protocol.version=2','fetch','--no-tags','--no-write-fetch-head','--no-recurse-submodules','--filter=blob:none','origin',*wanted])
    objects=run(['git','-C',str(git),'cat-file','--batch-all-objects','--batch-check=%(objecttype) %(objectname) %(objectsize)']).stdout
    catalog={}
    for line in objects.decode('ascii').splitlines():
        kind,h,n=line.split();n=int(n)
        if kind!='blob' or h in catalog or not 0<n<=4*1024*1024:raise ValueError('nonregular or unexpected object')
        catalog[h]=n
    if set(catalog)!=set(wanted) or sum(catalog.values())>48*1024*1024:raise ValueError('received object set mismatch')
    bypath=[]
    for e in rows:
        h=e['git_blob_sha'];data=run(['git','-C',str(git),'cat-file','blob',h]).stdout
        n=catalog[h]
        if len(data)!=n or hashlib.sha1(f'blob {n}\0'.encode()+data).hexdigest()!=h or e.get('tree_size',n)!=n or b'\x00' in data or data.startswith(b'version https://git-lfs.github.com/spec/v1'):raise ValueError('invalid source bytes')
        if any(v<32 and v not in (9,10,12,13) for v in data):raise ValueError('unexpected control bytes')
        data.decode('utf-8')
        bypath.append((e,data,{'path':e['path'],'origin':e['origin'],'git_blob_sha':h,'sha256':hashlib.sha256(data).hexdigest(),'size':n,'mode':e['mode']}))
    return bypath
def acquire(m,dest):
    if dest.exists() or dest.is_symlink() or not dest.parent.is_dir():raise ValueError('fresh destination required')
    with tempfile.TemporaryDirectory(prefix='.mbedtls-objects-',dir=dest.parent) as tmp:
        root=pathlib.Path(tmp)
        f=blobs(F_REMOTE,[r for r in m['files'] if r['origin']=='framework'],root/'framework')
        flicense=next(d for r,d,h in f if r['path']=='framework/LICENSE')
        if b'Apache-2.0' not in flicense or b'GPL-2.0-or-later' not in flicense:raise ValueError('unexpected framework license')
        print('framework verified',len(f),'text files',flush=True)
        vendor=blobs(M_REMOTE,[r for r in m['files'] if r['origin']=='mbedtls'],root/'mbedtls',M_COMMIT)
        license=next(h for r,d,h in vendor if r['path']=='LICENSE')
        if license['sha256']!=m['license_sha256']:raise ValueError('vendor license mismatch')
        print('vendor verified',len(vendor),'text files',flush=True)
        staged=root/'materialized';source=staged/'source';source.mkdir(parents=True)
        evidence=[]
        for e,data,rec in sorted(f+vendor,key=lambda x:x[0]['path']):
            p=source/e['path'];p.parent.mkdir(parents=True,exist_ok=True)
            with p.open('xb') as h:h.write(data)
            p.chmod(0o755 if e['mode']=='100755' else 0o644)
            evidence.append(rec)
        total=sum(r['size'] for r in evidence)
        proof={k:v for k,v in m.items() if k!='files'}
        proof.update({'files':evidence,'materialized_bytes':total,'source_package_complete':False,'android_build_verified':False,'public_release_approved':False,'native_host_build_verified':False,'retrieval':'exact approved SHA1 blobs only, protocol v2 filter, received object-set equality'})
        (staged/'provenance.json').write_text(json.dumps(proof,indent=2)+'\n')
        staged.rename(dest)
        print(json.dumps({'files':len(evidence),'bytes':total,'output':str(dest)},indent=2))
if __name__=='__main__':
    a=argparse.ArgumentParser(description=__doc__);a.add_argument('--retrieve',type=pathlib.Path);args=a.parse_args();m=load()
    if args.retrieve:acquire(m,args.retrieve.absolute())
    else:print(json.dumps({'reviewed_files':len(m['files']),'source_package_complete':False}))
