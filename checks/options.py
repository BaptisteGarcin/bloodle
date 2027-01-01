# Test tasks as builds set them up, and Gradle's command line options, against Gradle: several JVMs, patterns, ignored failures, JUnit 4, Java 8,
# listeners, `doFirst` with `doLast`, tests tried again, another working folder. Usage: python3 checks/options.py WORKDIR [module...]. Needs a JDK 8 for `eight`, which is left out without one.
import glob,json,os,re,shutil,subprocess,sys,time
from concurrent.futures import ThreadPoolExecutor
from collections import Counter
import xml.etree.ElementTree as T
import host
S=os.path.abspath(sys.argv[1]); H=os.path.dirname(os.path.dirname(os.path.abspath(__file__))); B=host.bloodle(H)
FIVE="dependencies { testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher:1.11.3' }\n"
NINE="dependencies { testImplementation 'org.testng:testng:7.5.1' }\n"
FOUR="dependencies { testImplementation 'junit:junit:4.13.2' }\n"
# The loop keeps bloodle from reading the script by itself.
HEAD="plugins { id 'java' }\nrepositories { mavenCentral() }\nfor (x in [1]) { }\n"
def five(n,body='',more=''): return 'import org.junit.jupiter.api.*;\nclass %s { @Test void a() throws Exception { %s } @Test void b() { }%s }\n'%(n,body,more)
OLD={'src/test/java/PlainTest.java':'import org.junit.*;\npublic class PlainTest { @Test public void a() { System.out.println("said"); } @Ignore @Test public void off() { } @Test public void maybe() { Assume.assumeTrue(false); } public static class Inner { @Test public void in() { } } }\n',
 'src/test/java/OffTest.java':'import org.junit.*;\n@Ignore public class OffTest { @Test public void a() { } @Test public void b() { } }\n',
 'src/test/java/BaseTest.java':'public abstract class BaseTest { @org.junit.Test public void inherited() { } }\n','src/test/java/ChildTest.java':'public class ChildTest extends BaseTest { }\n',
 'src/test/java/ThreeTest.java':'public class ThreeTest extends junit.framework.TestCase { public void testIt() { assertTrue(true); } }\n','src/test/java/Helper.java':'public class Helper { }\n',
 'src/test/java/CasesTest.java':'import java.util.*; import org.junit.*; import org.junit.runner.*; import org.junit.runners.*;\n@RunWith(Parameterized.class) public class CasesTest { @Parameterized.Parameters public static Collection<Object[]> d() { return Arrays.asList(new Object[][] {{1}, {2}}); } public CasesTest(int n) { } @Test public void c() { } }\n'}
M={'forks':(HEAD+FIVE+"test { useJUnitPlatform(); maxParallelForks = 3 }\n",{f'src/test/java/F{i}Test.java':five(f'F{i}Test','Thread.sleep(700); Assertions.assertNotNull(System.getProperty("org.gradle.test.worker"));') for i in range(6)}),
 'every':(HEAD+FIVE+"test { useJUnitPlatform(); forkEvery = 1 }\n",{f'src/test/java/E{i}Test.java':five(f'E{i}Test','Assertions.assertNull(System.getProperty("seen")); System.setProperty("seen", "yes");') for i in range(3)}),
 'patterns':(HEAD+FIVE+"test { useJUnitPlatform(); include '**/*Test.class'; exclude 'slow/**'; filter { excludeTestsMatching '*ATest.b' } }\n",{'src/test/java/ATest.java':five('ATest'),'src/test/java/BIT.java':five('BIT'),'src/test/java/slow/CTest.java':'package slow;\n'+five('CTest')}),
 'ignored':(HEAD+FIVE+"test { useJUnitPlatform(); ignoreFailures = true }\n",{'src/test/java/ATest.java':five('ATest','Assertions.fail("on purpose");')}),
 'logged':(HEAD+FIVE+"test { useJUnitPlatform(); testLogging { events 'passed', 'skipped'; showStandardStreams = true } }\n",{'src/test/java/ATest.java':five('ATest','System.out.println("said so");',' @Disabled @Test void c() { }')}),
 'listened':(HEAD+FIVE+"test { useJUnitPlatform(); afterTest { d, r -> println \"one $d.className $d.name $r.resultType\" }; afterSuite { d, r -> if (!d.parent) println \"all $r.resultType $r.testCount $r.successfulTestCount $r.skippedTestCount\" } }\n",{'src/test/java/ATest.java':five('ATest','',' @Disabled @Test void c() { }')}),
 'plugged':(HEAD.replace("id 'java'","id 'java'; id 'com.adarshr.test-logger' version '4.0.0'")+FIVE+"test { useJUnitPlatform() }\n",{'src/test/java/ATest.java':five('ATest','System.out.println("said");',' @Disabled @Test void c() { }')}),
 'around':(HEAD+FIVE+"test { useJUnitPlatform(); def from = null; doFirst { from = 'set before'; systemProperty 'mode', 'x' }; doLast { logger.lifecycle(\"after: $from\") } }\n",{'src/test/java/ATest.java':five('ATest','Assertions.assertEquals("x", System.getProperty("mode"));')}),
 # Fails at the first try, which only a file can tell the second.
 'retried':(HEAD.replace("id 'java'","id 'java'; id 'org.gradle.test-retry' version '1.6.2'")+FIVE+"test { useJUnitPlatform(); testLogging { events 'passed', 'failed' }; retry { maxRetries = 2; maxFailures = 5 } }\n",{'src/test/java/ATest.java':five('ATest','java.io.File f = new java.io.File("build/seen"); if (f.exists()) f.delete(); else { f.createNewFile(); Assertions.fail("first try"); }',' @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints = {1, 2}) void p(int n) throws Exception { java.io.File f = new java.io.File("build/p"); if (n == 1) return; if (f.exists()) f.delete(); else { f.createNewFile(); Assertions.fail("p"); } }')}),
 'retriedold':(HEAD.replace("id 'java'","id 'java'; id 'org.gradle.test-retry' version '1.6.2'")+FOUR+"test { testLogging { events 'passed', 'failed' }; retry { maxRetries = 1 } }\n",{'src/test/java/ATest.java':'import org.junit.*;\npublic class ATest { @Test public void a() throws Exception { java.io.File f = new java.io.File("build/seen"); if (f.exists()) f.delete(); else { f.createNewFile(); Assert.fail("first try"); } } @Test public void b() { } }\n'}),
 'old':(HEAD+FOUR,OLD),'oldpart':(HEAD+FOUR+"test { include '**/P*Test*' }\n",OLD),
 'categories':(HEAD+FOUR+"test { useJUnit { includeCategories 'Slow'; excludeCategories 'Odd' } }\n",{'src/test/java/Slow.java':'public interface Slow { }\n','src/test/java/Slower.java':'public interface Slower extends Slow { }\n','src/test/java/Odd.java':'public interface Odd { }\n',
  'src/test/java/ATest.java':'import org.junit.*; import org.junit.experimental.categories.*;\npublic class ATest { @Category(Slow.class) @Test public void slow() { } @Category(Slower.class) @Test public void slower() { } @Category({Slow.class, Odd.class}) @Test public void odd() { } @Test public void plain() { } }\n',
  'src/test/java/BTest.java':'import org.junit.*; import org.junit.experimental.categories.*;\n@Category(Slow.class) public class BTest { @Test public void all() { } @Category(Odd.class) @Test public void but() { } }\n','src/test/java/CTest.java':'public class CTest { @org.junit.Test public void none() { } }\n'}),
 'testng':(HEAD+NINE+"test { ignoreFailures = true; useTestNG { excludeGroups 'slow' } }\n",{
  'src/test/java/ATest.java':'import org.testng.*;\nimport org.testng.annotations.*;\npublic class ATest { @BeforeMethod public void before() { } @Test public void a() { System.out.println("said"); } @Test(groups = "slow") public void slow() { } @DataProvider public Object[][] d() { return new Object[][] {{1, "x"}, {2, null}}; } @Test(dataProvider = "d") public void p(int n, String s) { } @Test(dependsOnMethods = "a") public void after() { } @Test public void skips() { throw new SkipException("no"); } @Test public void fails() { Assert.fail("on purpose"); } @Test(dependsOnMethods = "fails") public void never() { } @Test(enabled = false) public void off() { } }\n',
  'src/test/java/BTest.java':'import org.testng.*;\nimport org.testng.annotations.*;\n@Test public class BTest extends Base { public void whole() { } }\n','src/test/java/Base.java':'import org.testng.*;\nimport org.testng.annotations.*;\npublic abstract class Base { @Test public void inherited() { } }\n',
  'src/test/java/CTest.java':'import org.testng.*;\nimport org.testng.annotations.*;\npublic class CTest { @BeforeClass public void broken() { throw new IllegalStateException("set-up"); } @Test public void c() { } }\n'}),
 'eight':(HEAD+FIVE+"java { toolchain { languageVersion = JavaLanguageVersion.of(8) } }\ntest { useJUnitPlatform() }\n",{'src/test/java/ATest.java':five('ATest','Assertions.assertEquals("1.8", System.getProperty("java.specification.version"));')}),
 'elsewhere':(HEAD+FIVE+"test { useJUnitPlatform(); workingDir = rootDir }\n",{'src/test/java/ATest.java':five('ATest','Assertions.assertTrue(new java.io.File("settings.gradle").exists());')}),
}
# Beside them: a module without tests, whose `test` bloodle would not know how to run, and one whose tests it leaves to Gradle.
BESIDE={'bare':(HEAD,{'src/main/java/Bare.java':'public class Bare { }\n'}),'gated':(HEAD+FIVE+"test { useJUnitPlatform(); onlyIf { true } }\n",{'src/test/java/ATest.java':five('ATest')})}
# What a build prints that both must print.
SAYS=re.compile(r'^(one |all |after: |\w[\w ]* > .* (?:PASSED|SKIPPED|FAILED)|    said so|  Test )')
# Tests of these fail once more at the end: what follows them runs once, as in Gradle.
BREAK=('listened','plugged')
OK=True; BEGAN=time.time()
def results(d): return sorted((c.get('classname'),c.get('name').replace('()',''),c.find('failure') is not None,c.find('skipped') is not None) for f in glob.glob(d+'/build/test-results/test/*.xml') for c in T.parse(f).getroot().iter('testcase'))
def call(w,m,args): 
    d=f'{S}/opt-{w}'; E=dict(os.environ,BLOODLE_HOME=S+'/home'); t=time.perf_counter()
    r=subprocess.run(([host.gradlew(d),'--console=plain'] if w=='g' else [B])+[a.replace('@',f':{m}:') for a in args],cwd=d,env=E,capture_output=True,text=True,timeout=180); return r,time.perf_counter()-t
def edit(m,n):
    for w in 'gb':
        f=sorted(glob.glob(f'{S}/opt-{w}/{m}/src/test/java/*Test.java'))[0]
        with open(f,'a') as o: o.write(f'class Extra{n} {{ }}\n')
def step(m,label,args=('@test',),code=0,native=True,same=True):
    global OK
    got={w:call(w,m,args) for w in 'gb'}; bad=[]; out={w:r.stdout+r.stderr for w,(r,_) in got.items()}
    for w,(r,_) in got.items():
        if r.returncode!=code: bad.append(f'\n{w}: exit {r.returncode}: {out[w][-1500:]}')
    if native and 'using Gradle' in out['b']: bad.append(out['b'][:300])
    # Handed to Gradle as a task of its own, which bloodle does not say.
    for f in glob.glob(f'{S}/home/models/*/*.json') if native else []:
        bad+=[f"Gradle runs the tests: {t['why']}" for t in json.load(open(f))['tasks'] if t['id']==f':{m}:test' and t['kind']!='test' and os.path.getmtime(f)>BEGAN]
    if same:
        x,y=results(f'{S}/opt-g/{m}'),results(f'{S}/opt-b/{m}')
        if x!=y or not x: bad.append(f'\ntests only in Gradle {[i for i in x if i not in y]} only in bloodle {[i for i in y if i not in x]} of {len(x)}')
        p,q=(Counter(l.replace('()','').rstrip() for l in re.sub(r'\x1b\[[0-9;]*[mK]','',out[w]).splitlines() if SAYS.match(l)) for w in 'gb')
        # The plugin has Gradle keep quiet about failures, as it shows them itself. bloodle shows them all the same.
        if m=='plugged': q-=Counter(l for l in q if ' > ' in l and l.endswith(' FAILED'))
        if p!=q: bad.append(f'\nsaid only by Gradle {sorted((p-q).elements())} only by bloodle {sorted((q-p).elements())}')
    if bad: OK=False
    print('DIFF' if bad else 'OK  ',f'{m+": "+label:34}',' / '.join(f'{t:5.2f}s' for _,t in got.values()),*bad,flush=True)
    return out
def main():
    todo=sys.argv[2:] or list(M)
    if not glob.glob(os.path.expanduser('~/Library/Java/JavaVirtualMachines/*1.8*'))+glob.glob(os.path.expanduser('~/.sdkman/candidates/java/8*'))+glob.glob('/usr/lib/jvm/*8*'): todo=[m for m in todo if m!='eight']
    for w in 'gb':
        d=f'{S}/opt-{w}'; shutil.rmtree(d,ignore_errors=True); shutil.copytree(H+'/fixtures/multi/gradle/wrapper',d+'/gradle/wrapper'); shutil.copy(host.gradlew(H+'/fixtures/multi'),d)
        p=d+'/gradle/wrapper/gradle-wrapper.properties'; t=open(p).read().replace('8.8-bin','8.14.3-bin'); open(p,'w').write(t)
        F={'settings.gradle':"rootProject.name = 'opt'\ninclude "+', '.join(f"'{m}'" for m in todo+list(BESIDE))+'\n'}
        for m,(script,files) in [(m,M[m]) for m in todo]+list(BESIDE.items()):
            F[m+'/build.gradle']=script; F.update({f'{m}/{p}':t for p,t in files.items()})
        for p,t in F.items(): os.makedirs(os.path.dirname(f'{d}/{p}') or d,exist_ok=True); open(f'{d}/{p}','w').write(t)
    for n,m in enumerate(todo):
        step(m,'first build',native=False); edit(m,n); step(m,'after an edit'); step(m,'nothing to do',same=False)
    m=todo[0]
    for label,args in (('--rerun',('@test','--rerun')),('--info',('@test','--info','-Dorg.gradle.caching=false')),('--dry-run',('@test','-m'))): step(m,label,args,same=label=='--rerun')
    if 'testng' in todo:
        step('testng','--tests, a method',('@test','--tests','ATest.p')); step('testng','--tests, a class',('@test','--tests','BTest'))
    if 'elsewhere' in todo:
        # Other lists of tasks: Gradle describes each the first time.
        for w in 'gb':
            for other in (':bare:test',':gated:test'): call(w,'elsewhere',('@test',other))
        step('elsewhere','--tests, no tests beside',('@test',':bare:test','--tests','ATest'))
        out=step('elsewhere','--tests, beside Gradle\'s',('@test',':gated:test','--tests','ATest'),native=False)
        if '--tests with :gated:test, which Gradle runs (a condition)' not in out['b']: globals().update(OK=False); print('DIFF why the tests go to Gradle is not said',out['b'][-600:])
    for w in 'gb': call(w,m,('@classes','-Dmine=1'))
    out=step(m,'-D, told apart',('@classes','-Dmine=1'),same=False)
    a,b=(re.findall(r':\S+ SKIPPED',(call(w,m,('@test','-m'))[0].stdout)) for w in 'gb')
    if a!=b: globals().update(OK=False); print('DIFF --dry-run names',a,b)
    for m in todo:
        if m in BREAK:
            for w in 'gb': f=f'{S}/opt-{w}/{m}/src/test/java/ATest.java'; t=open(f).read(); open(f,'w').write(t.replace('@Test void b() { }','@Test void b() { Assertions.fail("on purpose"); }',1))
            step(m,'a failed test',code=1)
if __name__=='__main__': main(); sys.exit(0 if OK else 1)
