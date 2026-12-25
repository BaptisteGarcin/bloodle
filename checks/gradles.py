# Gradle 7.5 on JDK 17, where tasks name no JDK unless there is a toolchain, with an older Lombok, test listeners, and tests that write next to the script.
# Then Gradle 9 with JUnit 4. Usage: python3 checks/gradles.py WORKDIR [7] [9] [jars]. JAVA_HOME must be a JDK 21. Needs a JDK 17, in JAVA_HOME_17 or where macOS keeps them.
import glob,os,shutil,subprocess,sys,time
import xml.etree.ElementTree as T
import host
S=os.path.abspath(sys.argv[1]); H=os.path.dirname(os.path.dirname(os.path.abspath(__file__))); B=host.bloodle(H)
def jdk():
    for k,v in os.environ.items():
        if k in ('JAVA_HOME_17','JAVA_HOME_17_X64','JAVA_HOME_17_ARM64','JAVA_HOME_17_arm64'): return v
    return subprocess.run(['/usr/libexec/java_home','-v','17','-F'],capture_output=True,text=True,check=True).stdout.strip()
F={'settings.gradle':"rootProject.name = 'g7'\n",'data.db':'0','build.gradle':"""plugins { id 'java' }
repositories { mavenCentral() }
for (x in [1]) { }
dependencies { compileOnly 'org.projectlombok:lombok:1.18.26'; annotationProcessor 'org.projectlombok:lombok:1.18.26'
  testImplementation 'org.junit.jupiter:junit-jupiter:5.9.3' }
test { useJUnitPlatform(); afterTest { d, r -> println "one $d.name $r.resultType" } }
""",'src/main/java/p/A.java':'package p;\n@lombok.Value public class A { String name; static int n() { return 0; } }\n',
'src/test/java/p/ATest.java':'package p;\nimport java.nio.file.*; import org.junit.jupiter.api.*;\nclass ATest {\n  @Test void named() throws Exception { Files.writeString(Path.of("data.db"), "x", StandardOpenOption.APPEND); Assertions.assertEquals("a", new A("a").getName()); }\n}\n'}
NINE={'settings.gradle':"rootProject.name = 'g9'\n",'data.db':'','build.gradle':"plugins { id 'java' }\nrepositories { mavenCentral() }\nfor (x in [1]) { }\ndependencies { testImplementation 'junit:junit:4.13.2' }\n",
'src/main/java/p/A.java':'package p;\npublic class A { static int n() { return 0; } }\n','src/test/java/p/ATest.java':'package p;\npublic class ATest { @org.junit.Test public void named() { org.junit.Assert.assertTrue(A.n() >= 0); } @org.junit.Ignore @org.junit.Test public void off() { } }\n'}
# A jar another task makes in place of the usual one, and one that nothing makes.
JARS={'settings.gradle':"rootProject.name = 'jars'\ninclude 'fat', 'none', 'app'\n",'data.db':'','build.gradle':"for (x in [1]) { }\nsubprojects { apply plugin: 'java-library'; repositories { mavenCentral() } }\n",
'fat/build.gradle':"jar { enabled = false }\ntasks.register('whole', Jar) { archiveFileName = jar.archiveFileName; from sourceSets.main.output; from 'more' }\nconfigurations.runtimeElements.outgoing { artifacts.clear(); variants.clear(); artifact(tasks.whole) }\n",
'fat/more/more.txt':'more','fat/src/main/java/p/A.java':'package p;\npublic class A { public static int n() { return 0; } }\n','none/build.gradle':'jar { enabled = false }\n','none/src/main/java/p/B.java':'package p;\npublic class B { }\n',
'app/build.gradle':"dependencies { implementation project(':fat'); implementation project(':none'); testImplementation 'junit:junit:4.13.2' }\n",
'app/src/main/java/p/C.java':'package p;\npublic class C { static int n() { return A.n(); } static B b; }\n',
'app/src/test/java/p/CTest.java':'package p;\nimport org.junit.*;\npublic class CTest { @Test public void whole() { Assert.assertNotNull(getClass().getResource("/more.txt")); Assert.assertTrue(C.n() >= 0); }\n  @Test(expected = ClassNotFoundException.class) public void none() throws Exception { Class.forName("p.B"); } }\n'}
def project(version,F,java,n=''):
    n=n or version[0]; D={w:f'{S}/g{n}-{w}' for w in 'gb'}; home=f'{S}/g{n}-home'; shutil.rmtree(home,ignore_errors=True); E=dict(os.environ,BLOODLE_HOME=home,JAVA_HOME=java); good=True
    for d in D.values():
        shutil.rmtree(d,ignore_errors=True); shutil.copytree(H+'/fixtures/multi/gradle/wrapper',d+'/gradle/wrapper'); shutil.copy(host.gradlew(H+'/fixtures/multi'),d)
        p=d+'/gradle/wrapper/gradle-wrapper.properties'; t=open(p).read().replace('8.8-bin',version+'-bin'); open(p,'w').write(t)
        for p,t in F.items(): os.makedirs(os.path.dirname(f'{d}/{p}'),exist_ok=True); open(f'{d}/{p}','w').write(t)
    def step(label,*edits,native=True):
        nonlocal good; bad=[]; line=[]; seen={}
        for w,d in D.items():
            for f,old,new in edits: p=d+'/'+f; t=open(p).read(); assert old in t; open(p,'w').write(t.replace(old,new))
            a=time.time(); r=subprocess.run([host.gradlew(d),'--console=plain','test'] if w=='g' else [B,'test'],cwd=d,env=E,capture_output=True,text=True,timeout=300); line.append(f'{time.time()-a:.2f}s')
            if r.returncode: bad.append(f'\n{w} exits {r.returncode}: {(r.stdout+r.stderr)[-1500:]}')
            if w=='b' and native!=('using Gradle' not in r.stderr): bad.append(r.stderr[:300] or 'did not go to Gradle')
            seen[w]=(sorted((c.get('classname'),c.get('name'),len(c)) for f in glob.glob(d+'/**/build/test-results/test/*.xml',recursive=True) for c in T.parse(f).getroot().iter('testcase')),[l for l in r.stdout.splitlines() if l.startswith('one ')],open(d+'/data.db').read())
        if seen['g']!=seen['b'] or not seen['g'][0]: bad.append(seen)
        good=good and not bad; print('DIFF' if bad else 'OK  ',f'Gradle {version}: {label:44}','/'.join(line),*bad,flush=True)
    return step,lambda: (subprocess.run([B,'--stop'],env=E,capture_output=True),good)[1]
A='src/main/java/p/A.java'
def main():
    good=True; asked=sys.argv[2:]
    if not asked or '7' in asked: good=seven() and good
    if not asked or '9' in asked: good=nine() and good
    if not asked or 'jars' in asked: good=jars() and good
    return good
def seven():
    step,end=project('7.5',F,jdk())
    step('first build',native=False)
    # The tests changed a file next to the script, which could be a setting: Gradle describes the build once more, and finds it the same.
    step('after the tests wrote next to the script',(A,'return 0;','return 1;'),native=False)
    step('one line',(A,'return 1;','return 2;')); step('another',(A,'return 2;','return 3;'))
    step('the script changes',('build.gradle','[1]','[1, 2]'),(A,'return 3;','return 4;'),native=False)
    return end()
def nine():
    step,end=project('9.1.0',NINE,os.environ['JAVA_HOME'])
    step('first build',native=False); step('one line',(A,'return 0;','return 1;'))
    return end()
def jars():
    step,end=project('8.14.3',JARS,os.environ['JAVA_HOME'],'j')
    step('jars of their own',native=False); step('one line behind them',('fat/'+A,'return 0;','return 1;')); step('what else the jar holds',('fat/more/more.txt','more','still more'))
    return end()
if __name__=='__main__': sys.exit(0 if main() else 1)
