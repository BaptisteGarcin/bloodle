# Tests with `doFirst` actions, against Gradle: settings kept from one build to the next, actions that must run each
# time, and tasks of the project's own along with them; then checks/options.py. Usage: python3 checks/first.py WORKDIR, after checks/spring.py WORKDIR java3
import glob,os,shutil,subprocess,sys,time
from concurrent.futures import ThreadPoolExecutor
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
BUILD='''plugins { java }
repositories { mavenCentral() }
dependencies { testImplementation("org.junit.jupiter:junit-jupiter:5.11.3"); testRuntimeOnly("org.junit.platform:junit-platform-launcher") }
tasks.test {
    useJUnitPlatform()
    doFirst {
%s
    }
}
'''
SETS='''        // Settings only: "file" { and so on.
        val from = System.getenv("FIRST_FROM")
        if (from != null) {
            systemProperty("first.from", "$from!")
        }
        file("local.env").readLines().filter { it.isNotBlank() && !it.startsWith("#") }.forEach { line ->
            val (k, v) = line.split("=", limit = 2)
            environment(k.trim(), v.trim())
        }
        systemProperty("first.value", "one")
        environment("FIRST_DIR", file("x").path)'''
RUNS='''        if (file("stop").exists()) throw GradleException("stopped before the tests")
        file("ran.txt").appendText("x")
        systemProperty("first.value", file("ran.txt").length())'''
OWN='''
val one by tasks.registering { val f = fileTree("notes"); val o = layout.buildDirectory.file("one"); inputs.files(f); outputs.file(o); doLast { o.get().asFile.writeText(f.files.sorted().joinToString { it.readText() } + "1") } }
val two by tasks.registering { val i = layout.buildDirectory.file("one"); val o = layout.buildDirectory.file("two"); dependsOn(one); inputs.file(i); outputs.file(o); doLast { o.get().asFile.writeText(i.get().asFile.readText() + "2") } }
tasks.build { dependsOn(two) }
'''
LAST='''
val last by tasks.registering { val o = layout.buildDirectory.file("last"); doLast { o.get().asFile.writeText("x") } }
tasks.test { finalizedBy(last) }
'''
def test(body): return 'import org.junit.jupiter.api.*;\nclass T { @Test void t() { %s } }\n'%body
WANT='Assertions.assertEquals("one", System.getProperty("first.value")); Assertions.assertEquals(System.getenv("FIRST_FROM") + "!", System.getProperty("first.from")); Assertions.assertNotNull(System.getenv("FIRST_DIR")); Assertions.assertEquals("here", System.getenv("FIRST_ENV")); Assertions.assertTrue(A.n() > 0);'
F={'settings.gradle.kts':'rootProject.name = "f"\ninclude("sets", "runs")\n','sets/build.gradle.kts':BUILD%SETS+OWN,'runs/build.gradle.kts':BUILD%RUNS+LAST,'sets/local.env':'# local settings\nFIRST_ENV = here\n','sets/notes/n.txt':'a',
 'sets/src/main/java/A.java':'class A { static int n() { return 1; } }\n','sets/src/test/java/T.java':test(WANT),
 'runs/src/main/java/A.java':'class A { static int n() { return 1; } }\n','runs/src/test/java/T.java':test('Assertions.assertTrue(A.n() > 0); Assertions.assertNotNull(System.getProperty("first.value"));')}
BEGAN=time.time(); S=X.S; D={w:f'{S}/first-{w}' for w in 'gb'}; OK=True
def edit(p,a,b):
    for d in D.values():
        t=open(f'{d}/{p}').read(); assert a in t,(p,a); open(f'{d}/{p}','w').write(t.replace(a,b,1))
def ran(w): p=D[w]+'/runs/ran.txt'; return len(open(p).read()) if os.path.exists(p) else 0
def step(label,args=('build',),code=0,alone=True,came='u',says='',kept=False):
    global OK
    time.sleep(1.1); E=dict(os.environ,FIRST_FROM=came,BLOODLE_HOME=S+'/home'); bad=[]; n={w:ran(w) for w in D}
    ends=[d+'/runs/build/last' for d in D.values()]
    for f in ends:
        if os.path.exists(f): os.remove(f)
    def go(w): t=time.time(); r=subprocess.run([host.gradlew(D[w]),'--console=plain',*args] if w=='g' else [X.B,*args],cwd=D[w],env=E,capture_output=True,text=True,timeout=150); return r,time.time()-t
    got=dict(zip(D,ThreadPoolExecutor(2).map(go,D)))
    for w,(r,_) in got.items():
        if r.returncode!=code: bad.append(f'\n{w}: exit {r.returncode}: {(r.stdout+r.stderr)[-1500:]}')
        if says not in r.stdout+r.stderr: bad.append(f'{w} does not say {says}')
    # After a failure the two may have got through different tasks.
    if alone is not False and 'using Gradle' in got['b'][0].stderr: bad.append(got['b'][0].stderr[:300])
    if 'compile' not in label and not all(map(os.path.exists,ends)): bad.append(f'the closing task ran: {[os.path.exists(f) for f in ends]}')
    if kept and not [f for f in glob.glob(S+'/home/models/*/*.first') if os.stat(f).st_mtime>BEGAN]: bad.append('settings were not kept')
    if code==0:
        p,q=X.tree(D['g']),X.tree(D['b']); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
        for m in 'sets','runs':
            if X.tests(f"{D['g']}/{m}")!=X.tests(f"{D['b']}/{m}"): bad.append(m+' tests differ')
        if alone and ran('g')-n['g']!=ran('b')-n['b']: bad.append(f'doFirst ran {n} -> {ran("g")}, {ran("b")}')
        texts=[open(d+'/sets/build/two').read() for d in D.values()]
        if texts[0]!=texts[1]: bad.append(texts)
    OK=OK and not bad; print('DIFF' if bad else 'OK  ',f'{label:34}',' / '.join(f'{t:.1f}s' for _,t in got.values()),*bad,flush=True)
def main():
    for d in D.values(): X.put(d,F); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    step('first build',alone=False); step('no change')
    def line(i):
        for m in 'sets','runs': edit(m+'/src/main/java/A.java',f'return {i};',f'return {i+1};')
    line(1); step('one line in both'); line(2); step('and again',kept=True)
    edit('sets/notes/n.txt','a','b'); step('tasks that follow each other')
    for d in D.values(): os.makedirs(d+'/sets/notes/new/deep'); open(d+'/sets/notes/new/deep/m.txt','w').write('c')
    step('a folder appears')
    for d in D.values(): os.remove(d+'/sets/notes/n.txt'); os.makedirs(d+'/sets/notes/other'); open(d+'/sets/notes/other/o.txt','w').write('d')
    step('another one'); 
    step('another environment',came='v',alone=False); line(3); step('one line with it',came='v')
    edit('sets/build.gradle.kts','"first.value", "one"','"first.value", "two"'); edit('sets/src/test/java/T.java','"one"','"two"'); step('another value',alone=False)
    line(4); step('one line after that')
    edit('sets/local.env','= here','= there'); edit('sets/src/test/java/T.java','"here"','"there"'); step('a file it reads changes',alone=None)
    edit('sets/src/main/java/A.java','return 5;','return "x";'); edit('runs/src/main/java/A.java','return 5;','return 6;'); step('does not compile',code=1,alone=False)
    edit('sets/src/main/java/A.java','return "x";','return 6;'); step('compiles again',alone=None)
    edit('runs/src/main/java/A.java','return 6;','return 7;')
    for d in D.values(): open(d+'/runs/stop','w').close()
    step('doFirst fails',code=1,alone=False,says='stopped before the tests')
    for d in D.values(): os.remove(d+'/runs/stop')
    edit('runs/src/test/java/T.java','A.n() > 0','A.n() < 0'); step('a test fails',code=1,alone=False); edit('runs/src/test/java/T.java','A.n() < 0','A.n() > 0')
    step('and works again')
if __name__=='__main__':
    main(); import options; options.main(); sys.exit(0 if OK and options.OK else 1)
