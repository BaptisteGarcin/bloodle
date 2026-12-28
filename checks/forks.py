# Tests picked by class file, on several JVMs at once and on Java 8, against Gradle.
# Usage: python3 checks/forks.py WORKDIR, after checks/spring.py WORKDIR java3. checks/processors.py runs it too.
# Java 8 is left out where JAVA_HOME_8_X64, JAVA_HOME_8_ARM64 or JDK_8 names none.
import glob,os,re,shutil,subprocess,sys,time
from concurrent.futures import ThreadPoolExecutor
if __name__=='__main__': sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
import spring as X,host
import xml.etree.ElementTree as T
NAME=next((n for n in ('JDK_8','JAVA_HOME_8_ARM64','JAVA_HOME_8_X64') if os.environ.get(n)),None)
def test(name,body='',more='',head='class'): return f'package p; import org.junit.jupiter.api.*;\n{head} {name} {{ static {{ System.out.println("in " + System.getProperty("org.gradle.test.worker") + " on " + System.getProperty("java.specification.version")); }}\n  @Test void t() throws Exception {{ {body} }}{more}\n}}\n'
P='src/test/java/p/'
def files(java):
    return {'settings.gradle':"rootProject.name = 'forks'\n",'build.gradle':"""plugins { id 'java' }
repositories { mavenCentral() }
java { toolchain { languageVersion = JavaLanguageVersion.of(21) }; sourceCompatibility = 8; targetCompatibility = 8 }
dependencies { testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }
test { useJUnitPlatform(); maxParallelForks = 3; scanForTestClasses = false
  include '**/*Test.*'; exclude '**/*Abstract*.*', 'p/skipped/**'
  javaLauncher = javaToolchains.launcherFor { languageVersion = JavaLanguageVersion.of(%s) } }
"""%java,
    'src/main/java/p/A.java':'package p;\npublic class A { public static int n() { return 1; } }\n',
    # Java 8 cannot read what newer compilers write about the constructor of an inner class.
    P+'OneTest.java':test('OneTest','Thread.sleep(2500); Assertions.assertEquals(1, A.n());',(' @Nested class Within { @Test void w() { System.err.println("within \\u00e9 & <b>]]>"); } }' if java>8 else '')+' @Disabled @Test void off() {}'),
    P+'TwoTest.java':test('TwoTest','Thread.sleep(2500);'),P+'ThreeTest.java':test('ThreeTest','Thread.sleep(2500);'),P+'FourTest.java':test('FourTest'),
    P+'SomeAbstractTest.java':test('SomeAbstractTest','Assertions.fail("excluded");'),P+'Other.java':test('Other','Assertions.fail("not included");'),
    P+'BaseAbstract.java':test('BaseAbstract',head='abstract class'),P+'FromTest.java':'package p;\nclass FromTest extends BaseAbstract { }\n',
    P+'skipped/GoneTest.java':test('GoneTest','Assertions.fail("excluded");').replace('package p;','package p.skipped;')}
def told(d): return {re.sub(r'.*TEST-|\.xml','',f):re.findall(r'in (\d+) on (\S+)',open(f,encoding='utf-8').read()) for f in glob.glob(d+'/build/test-results/test/*.xml')}
def one(java):
    S=X.S; g,b=f'{S}/fk-{java}-g',f'{S}/fk-{java}-b'; out=[]; I=['-Porg.gradle.java.installations.fromEnv='+NAME] if NAME else []
    for d in g,b: X.put(d,files(java)); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    def step(label,edit=None,args=('test',),code=0,alone=True,jvms=None,ran=None):
        if edit:
            for d in g,b: p=f'{d}/{edit[0]}'; t=open(p).read(); assert edit[1] in t; open(p,'w').write(t.replace(*edit[1:]))
        time.sleep(1.1); t=time.time(); G=subprocess.run([host.gradlew(g),'--console=plain',*I,*[a for a in args if a!='--affected']],cwd=g,capture_output=True,text=True); t1=time.time()
        L=subprocess.run([X.B,*I,*args],cwd=b,env=dict(os.environ,BLOODLE_HOME=S+'/home'),capture_output=True,text=True); t2=time.time(); bad=[]
        if (G.returncode!=0)!=bool(code) or (L.returncode!=0)!=bool(code): bad.append(f'exit {G.returncode}/{L.returncode} {(G.stdout+G.stderr)[-500:]} {(L.stdout+L.stderr)[-900:]}')
        if alone and 'using Gradle' in L.stderr: bad.append('ran in Gradle '+L.stderr[:300])
        if X.tests(g)!=X.tests(b) or not X.tests(b): bad.append((X.tests(g),X.tests(b)))
        seen=told(b); on={v for x in seen.values() for _,v in x}
        if on!={'1.8' if java==8 else str(java)}: bad.append(f'on Java {on}')
        if jvms and len({w for x in seen.values() for w,_ in x})!=jvms: bad.append(f'JVMs: {seen}')
        if jvms:
            # One page for all of them, and one line, which is only shown after a failure.
            n=len(X.tests(b)); page=open(b+'/build/reports/tests/test/index.html',encoding='utf-8').read()
            if code and (f'tests: {n} run, {code} failed, 1 skipped' not in L.stdout or L.stdout.count('tests: ')!=1): bad.append(L.stdout[-600:])
            if f'<p>{n} tests,' not in page or not all(k in page for k in seen): bad.append('page')
        if ran is not None and f'{ran} not run again' not in L.stdout: bad.append(L.stdout[-600:])
        out.append(' '.join(map(str,['DIFF' if bad else 'OK  ',f'forks, Java {java}: {label:22}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*bad])))
    step('first run',alone=False); step('no change')
    step('all of them',('src/main/java/p/A.java','return 1;','return Integer.valueOf(1);'),jvms=3)
    step('one fails',(P+'TwoTest.java','(2500); }','(2500); } @BeforeAll static void b() { throw new IllegalStateException("two"); }'),code=1,jvms=3)
    step('put right',(P+'TwoTest.java',' @BeforeAll static void b() { throw new IllegalStateException("two"); }',''),jvms=3)
    step('one by name',args=('test','--tests','FourTest'),jvms=None); step('all again',args=('test','--rerun-tasks'),jvms=3); step('clean, then one by name',args=('clean','test','--tests','FourTest'),alone=False); step('all after that',jvms=3)
    # The JVMs of the run before are ready for these: one for each fork, and what they run is what is there now.
    step('new classes fail',('src/main/java/p/A.java','Integer.valueOf(1)','Integer.valueOf(2)'),code=1,jvms=3)
    step('and pass again',('src/main/java/p/A.java','Integer.valueOf(2)','Integer.valueOf(1)'),jvms=3)
    step('--affected, all',(P+'FourTest.java','class','/* */ class'),args=('test','--affected'))
    step('--affected, one',(P+'FourTest.java','System.out','int i = 1; System.out'),args=('test','--affected'),ran='4 test classes')
    step('other patterns',('build.gradle',"'p/skipped/**'","'**/Three*'"),code=1,alone=False); step('and theirs',(P+'FourTest.java','i = 1','i = 2'),code=1)
    return out
def check():
    ok=True
    with ThreadPoolExecutor(int(os.environ.get('CHECK_POOL','2'))) as pool:
        for r in pool.map(one,[21]+([8] if NAME else [])): ok=ok and not any(l.startswith('DIFF') for l in r); print('\n'.join(r),flush=True)
    if not NAME: print('     no Java 8 here')
    return ok
if __name__=='__main__': sys.exit(0 if check() else 1)
