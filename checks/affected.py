# `test --affected`: which test classes run after each kind of edit, and that `test` alone still runs them all.
# Usage: python3 checks/affected.py WORKDIR, after checks/spring.py WORKDIR java3. checks/sets.py runs it too.
import glob,os,shutil,subprocess,sys
if __name__=='__main__': sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
import spring as X,host
S=X.S; D=S+'/affected'; OK=True; M='src/main/java/p/'; T='src/test/java/p/'
def test(name,body,more=''): return 'package p; import org.junit.jupiter.api.*; import org.junit.jupiter.params.*; import org.junit.jupiter.params.provider.*;\nclass %s { %s @Test void t() throws Exception { System.out.println("ran %s"); %s } }\n'%(name,more,name,body)
F={'settings.gradle':"rootProject.name = 'affected'\ninclude 'lib'\n",
'lib/build.gradle':"plugins { id 'java-library' }\n",'lib/src/main/java/l/Lib.java':'package l; public class Lib { public static int n() { return 1; } }\n',
'build.gradle':"""plugins { id 'java' }
repositories { mavenCentral() }
dependencies { implementation project(':lib'); testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }
test { useJUnitPlatform() }
""",
M+'A.java':'package p; public class A { public int n() { return new Deep().n(); } }\n',M+'Deep.java':'package p; class Deep { int n() { return 1; } }\n',
M+'B.java':'package p; public class B { public int n() { return 1; } }\n',M+'Alone.java':'package p; public class Alone { }\n',
M+'Port.java':'package p; public interface Port { int n(); }\n',M+'Service.java':'package p; public class Service implements Port { public int n() { return 1; } }\n',
T+'ATest.java':test('ATest','Assertions.assertTrue(new A().n() > 0);'),T+'BTest.java':test('BTest','Assertions.assertTrue(new B().n() > 0);'),
T+'LibTest.java':test('LibTest','Assertions.assertTrue(l.Lib.n() > 0);'),
T+'NameTest.java':test('NameTest','Class.forName("p." + "Al" + "one".trim());'),
T+'NestedTest.java':test('NestedTest','','@Nested class In { @Test void u() { new B().n(); } }'),
T+'Source.java':'package p; class Source { static java.util.stream.Stream<Integer> all() { return java.util.stream.Stream.of(1); } }\n',
T+'SourceTest.java':test('SourceTest','','@ParameterizedTest @MethodSource("p.Source#all") void u(int i) { }')}
ALL={'A','B','Lib','Name','Nested','Source'}
def change(f,a,b):
    t=open(f'{D}/{f}').read(); assert a in t,(f,a); open(f'{D}/{f}','w').write(t.replace(a,b,1))
def add(f,text): os.makedirs(os.path.dirname(f'{D}/{f}'),exist_ok=True); open(f'{D}/{f}','w').write(text)
def step(label,want,args=('--affected',),code=0,native=True):
    global OK
    # Reports carry what their class printed, the kept ones too: what ran shows by their dates.
    seen=lambda: {os.path.basename(f)[7:-4].split('$')[0]:os.stat(f).st_mtime_ns for f in glob.glob(D+'/build/test-results/test/*.xml') if '$' not in f}
    old=seen(); r=subprocess.run([X.B,':test',*args],cwd=D,env=dict(os.environ,BLOODLE_HOME=S+'/home'),capture_output=True,text=True,timeout=240); new=seen(); out=r.stdout+r.stderr; bad=[]
    ran={k[:-4] for k in new if new[k]!=old.get(k)}
    if want is not None and ran!=want: bad.append(f'ran {sorted(ran)}, not {sorted(want)}')
    if {k[:-4] for k in new}!=ALL: bad.append(f'reports of {sorted(new)}')
    if r.returncode!=code or (native and 'using Gradle' in out): bad.append(f'exit {r.returncode}: {out[-1500:]}')
    OK=OK and not bad; print('DIFF' if bad else 'OK  ',f'affected: {label}',*bad,flush=True)
def main():
    shutil.rmtree(D,ignore_errors=True); X.put(D,F); shutil.copytree(S+'/sp-java3-w',D,dirs_exist_ok=True)
    step('first run',ALL,native=False); step('again, natively',None); step('nothing changed',set())
    change(M+'Deep.java','return 1','return 2'); step('two classes away',{'A','Name'})
    change(M+'B.java','return 1','return 2'); step('used by a nested class too',{'B','Nested','Name'})
    change(M+'Alone.java','{ }','{ int x; }'); step('loaded by name only',{'Name'})
    change('lib/src/main/java/l/Lib.java','return 1','return 2'); step('another module',{'Lib','Name'})
    change(T+'Source.java','of(1)','of(1, 2)'); step('named in an annotation',{'Source','Name'})
    change(T+'ATest.java','> 0','> 5'); step('a test fails',{'A','Name'},code=1)
    step('it runs again though nothing changed',{'A'},code=1)
    change(T+'ATest.java','> 5','> 0'); step('put right',{'A','Name'})
    add('src/main/resources/r.txt','1'); step('a resource',ALL)
    # Nothing calls Service, a resource names it: every test may meet it.
    add('src/main/resources/META-INF/services/p.Port','p.Service\n'); step('a service',ALL)
    change(M+'Service.java','return 1','return 2'); step('what the resource names',ALL)
    change(M+'B.java','return 2','return 3'); step('test alone',ALL,())
    step('after test alone, nothing changed',set())
    change(M+'B.java','return 3','return 4'); step('an edit again',{'B','Nested','Name'})
    step('--rerun-tasks',ALL,('--affected','--rerun-tasks'))
    return OK
if __name__=='__main__': sys.exit(0 if main() else 1)
