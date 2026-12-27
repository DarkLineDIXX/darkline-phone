#!/usr/bin/env python3
"""Retrieve exact reviewed Opus fixed-point/ARM64 source blobs only, no media.
Dry run is offline. Explicit Git blobs, no commit/ref/checkout/archive.
"""
import argparse,hashlib,json,os,pathlib,re,subprocess,tempfile
HERE=pathlib.Path(__file__).resolve().parent
PLAN=HERE/'opus-android-extension-reviewed.json'
PLAN_SHA='de86e887279e898bcaca02a7c46d913fcde983c2444eb784f82a349d35addebc'
REMOTE='https://gitlab.linphone.org/BC/public/external/opus.git'
COMMIT='f86ad14bbbe9644efee876ebb73a5931b25c4627'
def run(args,**kw):return subprocess.run(args,check=True,capture_output=True,timeout=180,**kw)
def load():
    raw=PLAN.read_bytes()
    if hashlib.sha256(raw).hexdigest()!=PLAN_SHA:raise ValueError('manifest changed')
    m=json.loads(raw); rows=m['files']
    if (m['commit'],m['source_git_url'],len(rows))!=(COMMIT,REMOTE,47):raise ValueError('review scope')
    seen=set()
    for x in rows:
        p=pathlib.PurePosixPath(x['path'])
        if p.is_absolute() or '..' in p.parts or str(p)!=x['path'] or x['path'] in seen or '\\' in x['path'] or x['mode']!='100644' or not re.fullmatch('[0-9a-f]{40}',x['git_blob_sha']):raise ValueError('unsafe source path')
        if not (x['path']=='celt/static_modes_fixed.h' or re.fullmatch(r'(?:silk/fixed(?:/arm)?|silk/arm|celt/arm)/[A-Za-z0-9_]+\.[ch]',x['path'])):raise ValueError('outside approved code scope')
        if re.search(r'(?i)(?:test|fixture|demo|armv4|armv5|ne10)',x['path']):raise ValueError('excluded path')
        seen.add(x['path'])
    return m
def acquire(m,dest):
    if dest.exists() or dest.is_symlink() or not dest.parent.is_dir():raise ValueError('fresh destination required')
    env=dict(os.environ,GIT_TRACE_PACKET='1')
    proof=run(['git','-c','protocol.version=2','ls-remote',REMOTE,'HEAD'],env=env)
    if not re.search(br'fetch=[^\n]*\bfilter\b',proof.stderr):raise ValueError('missing filter capability')
    # Vendor HEAD may differ from pinned commit. Exact path/blob metadata
    # at the pinned COMMIT was verified before creating this immutable manifest.
    with tempfile.TemporaryDirectory(prefix='.opus-reviewed-',dir=dest.parent) as tmp:
        root=pathlib.Path(tmp);git=root/'objects';git.mkdir()
        run(['git','-C',str(git),'init','-q'])
        run(['git','-C',str(git),'remote','add','origin',REMOTE])
        ids=sorted({x['git_blob_sha'] for x in m['files']})
        run(['git','-C',str(git),'-c','protocol.version=2','fetch','--no-tags','--no-write-fetch-head','--no-recurse-submodules','--filter=blob:none','origin',*ids])
        cat={}
        for line in run(['git','-C',str(git),'cat-file','--batch-all-objects','--batch-check=%(objecttype) %(objectname) %(objectsize)']).stdout.decode('ascii').splitlines():
            kind,h,n=line.split();n=int(n)
            if kind!='blob' or h in cat or not 0<n<=1024*1024:raise ValueError('unexpected object')
            cat[h]=n
        if set(cat)!=set(ids) or sum(cat.values())>8*1024*1024:raise ValueError('unexpected received object set')
        stage=root/'stage';src=stage/'source';src.mkdir(parents=True)
        evidence=[]
        for x in m['files']:
            h=x['git_blob_sha'];b=run(['git','-C',str(git),'cat-file','blob',h]).stdout
            if len(b)!=cat[h] or hashlib.sha1(f'blob {len(b)}\0'.encode()+b).hexdigest()!=h or b'\x00' in b or b.startswith(b'version https://git-lfs.github.com/spec/v1'):raise ValueError('not verified source')
            if any(v<32 and v not in (9,10,12,13) for v in b):raise ValueError('unexpected control bytes')
            b.decode('utf-8')
            p=src/x['path'];p.parent.mkdir(parents=True,exist_ok=True)
            with p.open('xb') as f:f.write(b)
            evidence.append({'path':x['path'],'git_blob_sha':h,'sha256':hashlib.sha256(b).hexdigest(),'size':len(b)})
        j={k:v for k,v in m.items() if k!='files'}
        j.update({'files':evidence,'materialized_bytes':sum(x['size'] for x in evidence),'source_package_complete':False,'public_release_approved':False,'android_build_verified':False,'retrieval':'approved explicit blobs only; set equality; no media'})
        (stage/'provenance.json').write_text(json.dumps(j,indent=2)+'\n')
        stage.rename(dest)
        print(json.dumps({'verified_files':len(evidence),'bytes':j['materialized_bytes'],'destination':str(dest)}))
if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__);p.add_argument('--retrieve',type=pathlib.Path);a=p.parse_args();m=load()
    if a.retrieve:acquire(m,a.retrieve.absolute())
    else:print(json.dumps({'reviewed_paths':len(m['files']),'source_package_complete':False,'files_retrieved':False}))
