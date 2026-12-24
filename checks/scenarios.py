# Compares bloodle with Gradle 8.8. Usage: python3 checks/scenarios.py WORKDIR 1|2
# WORKDIR is an existing scratch directory; JAVA_HOME must be a JDK 21.
import subprocess,os,shutil,sys,glob,hashlib,time
import xml.etree.ElementTree as X
import host
S=sys.argv[1]; part=sys.argv[2]; H=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
B=host.bloodle(H)
G=host.gradlew(H+'/fixtures/multi')
env=dict(os.environ,BLOODLE_HOME=S+'/bhome')
src=H+'/fixtures/multi'
dirs={'gradle':S+'/sg'+part,'bloodle':S+'/sb'+part}
for d in dirs.values(): shutil.rmtree(d,ignore_errors=True); shutil.copytree(src,d,ignore=shutil.ignore_patterns('build','.gradle','.kotlin'))
def go(k,*a):
    c=[G,'--console=plain','--offline'] if k=='gradle' else [B,'--no-fallback']
    t=time.time(); p=subprocess.run(c+list(a),cwd=dirs[k],env=env,capture_output=True,text=True,timeout=170); return p.returncode,time.time()-t,p.stdout+p.stderr
def snap(d):
    o={}
    for f in glob.glob(d+'/*/build/classes/**/*',recursive=True)+glob.glob(d+'/*/build/resources/**/*',recursive=True):
        if os.path.isfile(f): o[os.path.relpath(f,d)]=hashlib.sha1(open(f,'rb').read()).hexdigest()
    return o
def tests(d):
    o=[]
    for f in glob.glob(d+'/*/build/test-results/test/*.xml'):
        for c in X.parse(f).getroot().iter('testcase'): o.append((c.get('classname'),c.get('name').replace('()',''),c.find('failure') is not None))
    return sorted(o)
def edit(path,a,b):
    for d in dirs.values():
        p=d+'/'+path; s=open(p).read() if os.path.exists(p) else ''
        if a is not None: assert a in s,(path,a); s=s.replace(a,b)
        else: s=b
        if s is None: os.remove(p); continue
        os.makedirs(os.path.dirname(p),exist_ok=True); open(p,'w').write(s)
def check(name,*args):
    args=args or ('build',)
    g=go('gradle',*args); b=go('bloodle',*args)
    sg,sb=snap(dirs['gradle']),snap(dirs['bloodle'])
    diff=[k for k in sorted(set(sg)|set(sb)) if sg.get(k)!=sb.get(k)]
    tg,tb=tests(dirs['gradle']),tests(dirs['bloodle'])
    ok=g[0]==b[0] and not diff and tg==tb
    print(f"{'OK  ' if ok else 'DIFF'} {name:44} exit {g[0]}/{b[0]} tests {len(tg)}/{len(tb)} {g[1]:.2f}s/{b[1]:.2f}s",flush=True)
    if not ok:
        print('   classes',diff[:8]); print('   tests',[t for t in tg if t not in tb],[t for t in tb if t not in tg])
        if g[0]!=b[0]: print('   G:',g[2][-300:]); print('   B:',b[2][-3000:])
K='core/src/main/kotlin/demo/Greeter.kt'
if part=='1':
    check('clean build'); check('no change')
    edit(K,'"Hello ${p.name}"','"Hello " + p.name'); check('Kotlin body')
    edit('core/src/main/java/demo/core/Limits.java','MAX = 40','MAX = 1'); check('Java constant (breaks a test)')
    edit('core/src/main/java/demo/core/Limits.java','MAX = 1;','MAX = 41;'); check('test fixed')
    edit(K,'listOf(block(), block())','listOf(block(), block(), block())'); check('inline body across modules (breaks tests)')
    edit(K,'listOf(block(), block(), block())','listOf(block(), block())'); check('inline body restored')
    edit(K,'val age: Int)','val age: Int, val x: Int = 0)'); check('ABI: data class field')
    edit(K,'fun greet(p','fun salute(p'); check('ABI break: compile error downstream')
    edit(K,'fun salute(p','fun greet(p'); check('compile error fixed')
else:
    check('clean build')
    edit('core/src/main/java/demo/core/Extra.java',None,'package demo.core;\npublic class Extra { public int n() { return Limits.MAX; } class In {} }\n'); check('Java file added')
    edit('core/src/main/java/demo/core/Extra.java',None,None); check('Java file removed')
    edit('core/src/main/kotlin/demo/More.kt',None,'package demo.core\nclass More { fun a() = Pad() }\n'); check('Kotlin file added')
    edit('core/src/main/kotlin/demo/More.kt',None,None); check('Kotlin file removed')
    edit('app/src/main/resources/app.properties',None,'a=changed\n'); check('resource changed')
    for d in dirs.values(): os.remove(d+'/text/build/classes/kotlin/main/demo/text/Words.class')
    check('output class deleted by hand')
    check('clean + build','clean','build'); check('one test','test','--tests','demo.core.GreeterTest','--rerun-tasks') if False else None
    check('--tests in one module',':core:test','--tests','demo.core.GreeterTest.pads')
    check('--tests matching nothing',':core:test','--tests','nope.Nothing')
    check('-x test','build','-x','test')
