# `clean build` may bring a whole compile back. It must match Gradle, and recompile after incremental edits.
# Usage: python3 checks/clean.py WORKDIR, after checks/spring.py WORKDIR java3
import os,re,shutil,subprocess,sys,time
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
S=X.S; g,b=S+'/cl-g',S+'/cl-b'; W=host.gradlew(S+'/sp-java3-w'); E=dict(os.environ,BLOODLE_HOME=S+'/home')
for d in g,b: X.put(d,X.CASES['multi'][0])
ITEM=next(f for f in X.CASES['multi'][0] if f.endswith('Item.kt'))
def step(name,args,kept,edit=None):
    if edit:
        for d in g,b: edit(f'{d}/{ITEM}')
    t=time.time(); G=subprocess.run([W,'--console=plain',*args],cwd=g,capture_output=True,text=True); t1=time.time()
    L=subprocess.run([X.B,'--no-fallback',*args],cwd=b,env=E,capture_output=True,text=True); t2=time.time(); bad=[]
    if G.returncode!=L.returncode: bad.append(f'exit {G.returncode}/{L.returncode} {(L.stdout+L.stderr)[-500:]}')
    n=len(re.findall('compile.* FROM-CACHE',L.stdout))
    if (n>0)!=kept: bad.append(f'{n} compiles kept')
    p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+X.jars(g,b)
    if X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
    print('DIFF' if bad else 'OK  ',f'{name:38}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*bad,flush=True)
def add(text): return lambda p: open(p,'a').write(text)
def undo(p): t=open(p).read(); open(p,'w').write(t.replace('\nclass Two\n',''))
step('first build',['clean','build'],False); step('nothing changed',['clean','build'],True); step('again',['clean','build'],True)
step('an edit, no clean',['build'],False,add('\nclass One\n')); step('clean after an edit',['clean','build'],False)
step('and again',['clean','build'],True)
step('edit and clean together',['clean','build'],False,add('\nclass Two\n')); step('edit undone and clean',['clean','build'],False,undo)
step('an edit right after a kept compile',['build'],False,add('\nclass Three\n')); step('--rerun-tasks',['clean','build','--rerun-tasks'],False)
step('clean alone',['clean'],False); step('build after it',['build'],False)
