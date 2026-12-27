# After Gradle ran a build, bloodle takes its outputs over. Edits made around that moment must never be lost.
# Usage: python3 checks/adoption.py WORKDIR, after checks/spring.py WORKDIR java3
import glob,os,shutil,subprocess,sys,time
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
import imported as I
S=X.S; g,b=S+'/ad-g',S+'/ad-b'; E=dict(os.environ,BLOODLE_HOME=S+'/home')
for d in g,b: X.put(d,I.F); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
ITEM='core/src/main/kotlin/Item.kt'; WEB='web/src/main/kotlin/Web.kt'; CONV='buildSrc/src/main/kotlin/house.conventions.gradle.kts'
def add(d,f,text): open(f'{d}/{f}','a').write(text)
def both(f,text): add(g,f,text); add(b,f,text)
def bloodle(): return subprocess.run([X.B,'build'],cwd=b,env=E,capture_output=True,text=True)
def compare(name,through=False):
    L=bloodle(); G=subprocess.run([host.gradlew(g),'--console=plain','build'],cwd=g,capture_output=True,text=True); bad=[]
    if ('using Gradle' in L.stderr)!=through: bad.append(L.stderr[:200] or 'not in Gradle')
    if G.returncode!=L.returncode: bad.append(f'exit {G.returncode}/{L.returncode} {(L.stdout+L.stderr)[-500:]}')
    p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+X.jars(g,b)
    if X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
    print('DIFF' if bad else 'OK  ',name,*bad,flush=True); return L
def during(edit):
    """Runs the build in Gradle and calls `edit` once the library is compiled, while the rest still runs."""
    both(CONV,'\n// again\n'); since=time.time(); p=subprocess.Popen([X.B,'build'],cwd=b,env=E,stdout=subprocess.PIPE,stderr=subprocess.PIPE,text=True)
    def made(f):
        # Gradle may be replacing it right now.
        try: return os.path.getmtime(f)>=since
        except FileNotFoundError: return False
    def compiled(): return any(made(f) for f in glob.glob(b+'/core/build/classes/kotlin/main/**/*.class',recursive=True))
    while p.poll() is None and not compiled(): time.sleep(.01)
    running=p.poll() is None; edit(); out,err=p.communicate(); print('     edited while Gradle ran:',running and 'using Gradle' in err,'exit',p.returncode,flush=True)
bloodle(); 
both(ITEM,'\nclass Early(val a: Int)\n'); compare('an edit after a Gradle build')
during(lambda: both(ITEM,'\nclass Late(val a: Int)\n')); compare('library class added during a Gradle build')
def swap(): 
    for d in g,b: t=open(f'{d}/{ITEM}').read(); open(f'{d}/{ITEM}','w').write(t.replace('class Late(val a: Int)','class Late(val a: Long)'))
both(ITEM,'\nfun late() = Late(1)\n'); both(WEB,'\nval lateA = late().a\n'); compare('both modules changed')
during(swap); compare('library signature changed during a Gradle build')
def move(): 
    for d in g,b: open(f'{d}/core/src/main/kotlin/Old.kt','w').write('class Old\n'); os.utime(f'{d}/core/src/main/kotlin/Old.kt',(1e9,1e9))
during(move); compare('file with an old date added during a Gradle build')
def drop(): 
    for d in g,b: os.remove(f'{d}/core/src/main/kotlin/Old.kt')
during(drop); compare('file deleted during a Gradle build')
both(CONV,'\n// more\n'); compare('nothing changes during a Gradle build',True); compare('and the next one')
# Builds that Gradle runs whole, and that bloodle must recognise when nothing changed.
sys.exit(max([subprocess.run([sys.executable,os.path.join(os.path.dirname(os.path.abspath(__file__)),c+'.py'),S]).returncode for c in ('whole','multi','incremental')]))
