# `test --crac` on spring-petclinic: snapshots taken and restored, and results that stay right. Linux, with JAVA_HOME on a
# JDK 17 that has CRaC (Azul Zulu's `crac` build). Usage: python3 checks/crac.py WORKDIR
import os,shutil,subprocess,sys,time
S=os.path.abspath(sys.argv[1]); sys.argv=['x',S]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,projects as P
repo,commit,_,_=P.PROJECTS['petclinic']
src=P.fetch('petclinic',repo,commit)
# Testcontainers finds Docker's socket whatever DOCKER_HOST says. GitHub's machines are thrown away afterwards.
if os.environ.get('GITHUB_ACTIONS')=='true': subprocess.run(['sudo','systemctl','stop','docker.socket','docker.service'])
d=f'{S}/crac'; shutil.rmtree(d,ignore_errors=True); shutil.copytree(src,d,symlinks=True)
with open(d+'/gradle.properties','a') as f: f.write('\norg.gradle.caching=false\n')
env=dict(os.environ,BLOODLE_HOME=f'{S}/home-crac',DOCKER_HOST='tcp://127.0.0.1:1')
V=d+'/src/main/java/org/springframework/samples/petclinic/vet/VetController.java'
def edit(old,new):
    t=open(V).read(); assert old in t,old; open(V,'w').write(t.replace(old,new,1))
def method(i):
    t=open(V).read(); k=t.rstrip().rfind('}'); open(V,'w').write(t[:k]+f'\n    static int crac{i}() {{\n        return {i};\n    }}\n'+t[k:])
def stop(): subprocess.run([X.B,'--stop'],cwd=d,env=env,capture_output=True)
def test(*more):
    # The worker is gone between two runs: what is restored comes from the disk.
    stop(); time.sleep(3)
    a=time.time(); r=subprocess.run([X.B,'test',*more],cwd=d,env=env,capture_output=True,text=True,timeout=900); return r,time.time()-a
GOOD=True
def run(label,code=0,said=None,*more):
    global GOOD
    r,took=test('--crac',*more)
    out=r.stdout+r.stderr; notes=[l[:220] for l in out.splitlines() if '--crac: ' in l or '--hot: ' in l]
    ok=(r.returncode!=0)==(code!=0) and (said is None or any(said in n for n in notes))
    GOOD=GOOD and ok
    print('OK  ' if ok else 'FAIL',f'{label}: {took:.2f}s, exit {r.returncode}',notes,flush=True)
    if not ok: print(out[-4000:],flush=True)
run('first, by Gradle')
run('snapshot',0,'snapshot taken','--rerun')
# The first may find that some tests need their context closed, and take its snapshot again.
run('restored or taken again',0,None,'--rerun')
edit('return "vets/vetList";','String unused = "1";\n        return "vets/vetList";')
run('a changed body')
edit('String unused = "1";','String unused = "2";')
run('restored',0,'restored from the snapshot')
edit('return "vets/vetList";','return "vets/nothing";')
run('a broken body',1)
edit('return "vets/nothing";','return "vets/vetList";')
run('mended')
method(1)
run('a new method')
run('after it',0,None,'--rerun')
# For comparison, without the option: as much from the disk, no JVM ready.
for i in range(3):
    r,took=test('--rerun'); print(f'     without --crac: {took:.2f}s, exit {r.returncode}',flush=True)
stop()
sys.exit(0 if GOOD else 1)
