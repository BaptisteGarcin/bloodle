# Gradle 7.5 on JDK 17, where tasks name no JDK unless there is a toolchain, with an older Lombok, test listeners, and tests that write next to the script.
# Then Gradle 9 with JUnit 4. Usage: python3 checks/gradles.py WORKDIR [7] [9] [jars] [groovy]. JAVA_HOME must be a JDK 21. Needs a JDK 17, in JAVA_HOME_17 or where macOS keeps them.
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
# A runner that leaves a listener behind, as Mockito's does.
LEFT='''package p;
import org.junit.runner.*; import org.junit.runner.notification.*;
public class ALeft extends org.junit.runners.BlockJUnit4ClassRunner {
  public ALeft(Class<?> c) throws Exception { super(c); }
  @Override public void run(RunNotifier n) { n.addListener(new RunListener() { @Override public void testFinished(Description d) { if (!d.getClassName().equals("p.LeftTest")) throw new IllegalStateException("still here"); } }); super.run(n); }
}
'''
NINE={'settings.gradle':"rootProject.name = 'g9'\n",'data.db':'','build.gradle':"plugins { id 'java' }\nrepositories { mavenCentral() }\nfor (x in [1]) { }\ndependencies { testImplementation 'junit:junit:4.13.2' }\n",
'src/main/java/p/A.java':'package p;\npublic class A { static int n() { return 0; } }\n','src/test/java/p/ATest.java':'package p;\npublic class ATest { @org.junit.Test public void named() { org.junit.Assert.assertTrue(A.n() >= 0); } @org.junit.Ignore @org.junit.Test public void off() { } }\n'}
# A jar another task makes in place of the usual one, and one that nothing makes.
JARS={'settings.gradle':"rootProject.name = 'jars'\ninclude 'fat', 'none', 'extra', 'app'\n",'data.db':'','build.gradle':"for (x in [1]) { }\nsubprojects { apply plugin: 'java-library'; repositories { mavenCentral() }; compileJava.options.release = 11 }\n",
'fat/build.gradle':"jar { enabled = false }\ntasks.register('whole', Jar) { archiveFileName = jar.archiveFileName; from sourceSets.main.output; from 'more' }\nconfigurations.runtimeElements.outgoing { artifacts.clear(); variants.clear(); artifact(tasks.whole) }\n",
'fat/more/more.txt':'more','fat/src/main/java/p/A.java':'package p;\npublic class A { public static int n() { return 0; } }\n','extra/build.gradle':"apply plugin: 'java-test-fixtures'\ndependencies { testImplementation 'junit:junit:4.13.2' }\ntest.testLogging.showStandardStreams = true\njar { exclude 'p/Hidden.class'; from('versions') { exclude '*.md' } }\ntasks.register('pick', Copy) { dependsOn compileJava; from(sourceSets.named('main').flatMap { it.java.classesDirectory }.map { it.file('p/E.class') }); into layout.buildDirectory.dir('picked') }\nclasses.dependsOn 'pick'\n",'extra/versions/v.txt':'v1','extra/src/main/java/p/Hidden.java':'package p;\nclass Hidden { }\n','extra/src/testFixtures/java/p/Fix.java':'package p;\npublic class Fix { public static int f() { return E.e(); } }\n',
'extra/src/test/java/p/ETest.java':'package p;\nimport org.junit.*;\npublic class ETest { @Test public void own() { System.out.println("one own " + getClass().getResource("/p/Hidden.class") + new java.util.Scanner(getClass().getResourceAsStream("/v.txt")).nextLine() + Fix.f()); } }\n','extra/src/main/java/p/E.java':'package p;\npublic class E { public static int e() { return 1; } }\n','none/build.gradle':'jar { enabled = false }\n','none/src/main/java/p/B.java':'package p;\npublic class B { }\n',
'app/build.gradle':"test.testLogging.showStandardStreams = true\ntest.doFirst { systemProperty 'told', 'late' }\ncompileTestJava.options.release = 17\ndependencies { implementation project(':fat'); implementation project(':none'); implementation project(':extra'); testImplementation 'junit:junit:4.13.2' }\n",
'app/src/main/java/p/C.java':'package p;\npublic class C { static int n() { return A.n(); } static B b; }\n',
'app/src/test/java/p/EncTest.java':'package p;\nimport org.junit.*;\n@org.junit.runner.RunWith(org.junit.experimental.runners.Enclosed.class)\npublic class EncTest { public static class In { @Test public void in() { Assert.assertEquals("Test worker", Thread.currentThread().getName()); } } }\n','app/src/test/java/p/ALeft.java':LEFT,'app/src/test/java/p/LeftTest.java':'package p;\n@org.junit.runner.RunWith(ALeft.class)\npublic class LeftTest { @org.junit.Test public void left() { } }\n','app/src/test/java/p/ZTest.java':'package p;\npublic class ZTest { @org.junit.Test public void after() { } }\n','app/src/test/java/p/CTest.java':'package p;\nimport org.junit.*;\npublic class CTest { @Test public void whole() throws Exception { System.out.println("one " + new java.util.Scanner(getClass().getResourceAsStream("/more.txt")).nextLine() + C.n() + new java.util.Scanner(getClass().getResourceAsStream("/v.txt")).nextLine() + E.e() + System.getProperty("told") + level("C") + level("CTest")); }\n  static int level(String c) throws Exception { return CTest.class.getResourceAsStream(c + ".class").readNBytes(8)[7]; }\n  @Test(expected = ClassNotFoundException.class) public void none() throws Exception { Class.forName("p.B"); } }\n'}
# Groovy next to Java and Kotlin, whoever uses it, and Java compiled together with it.
GROOVY={'settings.gradle':"rootProject.name = 'groovy'\ninclude 'lib', 'app', 'kt'\n",'data.db':'','build.gradle':"""plugins { id 'org.jetbrains.kotlin.jvm' version '2.1.20' apply false }
subprojects { apply plugin: 'java-library'; apply plugin: 'groovy'; repositories { mavenCentral() }
  java { sourceCompatibility = 11; targetCompatibility = 11 }
  dependencies { implementation 'org.apache.groovy:groovy:4.0.26'; testImplementation 'org.spockframework:spock-core:2.3-groovy-4.0'; testImplementation 'org.junit.jupiter:junit-jupiter:5.10.2'; testImplementation 'junit:junit:4.13.2'; testRuntimeOnly 'org.junit.vintage:junit-vintage-engine:5.10.2' }
  test { useJUnitPlatform(); testLogging.showStandardStreams = true } }
""",
'lib/build.gradle':'','lib/src/main/groovy/p/J.java':'package p;\npublic class J { public static String j() { return new T().twice("j") + J.class.getSimpleName(); } public static Runnable r() { return new Runnable() { public void run() {} }; } }\n',
'lib/src/main/groovy/p/S.groovy':"package p\nimport groovy.transform.*\ntrait Twice { String twice(String s) { s * 2 } }\n@CompileStatic class T implements Twice { int sum(List<Integer> l) { int t = 0; l.each { t += it }; t } }\n@ToString class V { String a; def twice() { [1, 2].collect { it * 2 } } }\n",
'lib/src/main/java/p/A.java':'package p;\npublic class A { public static int n() { return 0; } }\n','lib/src/main/groovy/p/G.groovy':'package p\nclass G { static int g() { A.n() + 10 } }\n',
'lib/src/test/groovy/p/GSpec.groovy':"package p\nclass GSpec extends spock.lang.Specification { def 'adds #x \\uffff\\u0001'() { expect: println('one ' + G.g()); x > 0\n where: x << [1, 2] } }\n",
'app/build.gradle':"dependencies { implementation project(':lib') }\n",'app/src/main/java/p/C.java':'package p;\npublic class C { static int n() { return G.g(); } }\n',
'app/src/test/java/p/CTest.java':'package p;\npublic class CTest { @org.junit.jupiter.api.Test void c() { System.out.println("one c" + C.n()); } }\n',
'app/src/test/java/p/EncTest.java':'package p;\nimport org.junit.*;\n@org.junit.runner.RunWith(org.junit.experimental.runners.Enclosed.class)\npublic class EncTest { public static class In { @Test public void in() { Assert.assertEquals("Test worker", Thread.currentThread().getName()); } } }\n',
'app/src/test/groovy/p/CSpec.groovy':"package p\nclass CSpec extends spock.lang.Specification { def 'c'() { expect: C.n() >= 10 } }\n",
'kt/build.gradle':"apply plugin: 'org.jetbrains.kotlin.jvm'\ncompileKotlin.compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11\ncompileTestKotlin.compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17\ncompileTestJava.options.release = 17\ndependencies { implementation project(':lib') }\n",'kt/src/main/groovy/p/H.groovy':'package p\nclass H { static int h() { 100 } }\n',
'kt/src/test/kotlin/p/KTest.kt':'package p\nclass KTest { @org.junit.jupiter.api.Test fun k() { println("one k" + javaClass.getResourceAsStream("KTest.class")!!.readNBytes(8)[7] + "/" + H.h() + G.g()) } }\n'}
# Java compiled with an action of the build's own: Gradle does that part, and only that.
ODD={'settings.gradle':"rootProject.name = 'odd'\ninclude 'base', 'side', 'top'\n",'data.db':'','build.gradle':"for (x in [1]) { }\nsubprojects { apply plugin: 'java-library'; repositories { mavenCentral() }; dependencies { testImplementation 'junit:junit:4.13.2' }; test.testLogging.showStandardStreams = true }\n",
'base/build.gradle':"compileJava.doLast { new File(destinationDirectory.get().asFile, 'p/mark.txt').text = 'marked' + fileTree('src/main/java').files.sum { it.text.count(';') } }\n",
'base/src/main/java/p/A.java':'package p;\npublic class A { static final int K = 5; public static int n() { return 0; } }\n',
'base/src/test/java/p/ATest.java':'package p;\npublic class ATest { @org.junit.Test public void a() { System.out.println("one a" + A.n() + new java.util.Scanner(A.class.getResourceAsStream("mark.txt")).nextLine()); } }\n',
'side/build.gradle':"sourceSets { more { compileClasspath += main.output; runtimeClasspath += main.output } }\ncompileMoreJava.doLast { println 'more' }\ncompileTestJava.doLast { new File(destinationDirectory.get().asFile, 'p/test.txt').text = 'told' }\ndependencies { api project(':base'); testImplementation sourceSets.more.output }\n",
'side/src/main/java/p/B.java':'package p;\npublic class B { public static int n() { return A.n() + 10; } }\n','side/src/more/java/p/M.java':'package p;\npublic class M { public static int m() { return B.n() + 100; } }\n',
'side/src/test/java/p/BTest.java':'package p;\npublic class BTest { @org.junit.Test public void b() { System.out.println("one b" + M.m() + new java.util.Scanner(getClass().getResourceAsStream("test.txt")).nextLine()); } }\n',
'top/build.gradle':"dependencies { implementation project(':side') }\n",'top/src/main/java/p/C.java':'package p;\npublic class C { static int n() { return B.n() + A.K; } }\n',
'top/src/test/java/p/CTest.java':'package p;\npublic class CTest { @org.junit.Test public void c() { System.out.println("one c" + C.n() + new java.util.Scanner(A.class.getResourceAsStream("mark.txt")).nextLine()); } }\n'}
# Tests that pass because Gradle gives each class a JVM of its own here, which bloodle does not for so little work.
def spread(n): return 'package p;\npublic class %sTest { @org.junit.Test public void alone() { org.junit.Assert.assertNull(System.setProperty("taken", "%s")); org.junit.Assert.assertTrue(A.n() >= 0); } }\n'%(n,n)
FORKS={'settings.gradle':"rootProject.name = 'forks'\n",'data.db':'','build.gradle':"plugins { id 'java' }\nrepositories { mavenCentral() }\nfor (x in [1]) { }\ndependencies { testImplementation 'junit:junit:4.13.2' }\ntest { maxParallelForks = 2 }\n",
'src/main/java/p/A.java':'package p;\npublic class A { static int n() { return 0; } }\n','src/test/java/p/ATest.java':spread('A'),'src/test/java/p/BTest.java':spread('B')}
# Tests that are the module they test.
MODULE={'settings.gradle':"rootProject.name = 'forks'\n",'data.db':'','build.gradle':"""plugins { id 'java' }
repositories { mavenCentral() }
for (x in [1]) { }
dependencies { testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }
def patch = "--patch-module=shop=${sourceSets.main.java.destinationDirectory.get().asFile}"
compileTestJava { options.compilerArgs << patch }
test { useJUnitPlatform(); jvmArgs patch }
""",
'src/main/java/module-info.java':'module shop { exports p; }\n',
'src/main/java/p/A.java':'package p;\npublic class A { static int n() { return 0; } }\n',
'src/test/java/module-info.java':'module shop { requires org.junit.jupiter.api; opens p to org.junit.platform.commons; }\n',
'src/test/java/p/ATest.java':'package p;\nclass ATest { @org.junit.jupiter.api.Test void named() { org.junit.jupiter.api.Assertions.assertEquals("shop", getClass().getModule().getName()); org.junit.jupiter.api.Assertions.assertEquals("shop", A.class.getModule().getName()); org.junit.jupiter.api.Assertions.assertEquals(0, A.n()); } }\n'}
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
            seen[w]=(sorted((c.get('classname'),c.get('name'),len(c)) for f in glob.glob(d+'/**/build/test-results/test/*.xml',recursive=True) for c in T.parse(f).getroot().iter('testcase')),sorted(l.strip() for l in r.stdout.splitlines() if l.strip().startswith('one ')),open(d+'/data.db').read())
        if seen['g']!=seen['b'] or not seen['g'][0]: bad.append(seen)
        good=good and not bad; print('DIFF' if bad else 'OK  ',f'Gradle {version}: {label:44}','/'.join(line),*bad,flush=True)
    return step,lambda: (subprocess.run([B,'--stop'],env=E,capture_output=True),good)[1]
A='src/main/java/p/A.java'
def odd():
    step,end=project('8.14.3',ODD,os.environ['JAVA_HOME'],'o')
    step('Java with an action of its own',native=False); step('nothing'); step('one line in it',('base/'+A,'return 0;','return 1;')); step('a constant in it',('base/'+A,'K = 5','K = 6'))
    step('above it',('side/src/main/java/p/B.java','10','20')); step('a set with an action',('side/src/more/java/p/M.java','100','200')); step('tests with an action',('side/src/test/java/p/BTest.java','one b','one more b'))
    step('a name others use',('base/'+A,'int n()','long n()'),('side/src/main/java/p/B.java','int n()','long n()'),('side/src/more/java/p/M.java','int m()','long m()'),('top/src/main/java/p/C.java','int n()','long n()'))
    return end()
def forks():
    step,end=project('8.14.3',FORKS,os.environ['JAVA_HOME'],'f')
    step('a JVM for each class',native=False); step('one line, on two JVMs',('src/main/java/p/A.java','return 0;','return 1;')); step('another, on one',('src/main/java/p/A.java','return 1;','return 2;'),native=False)
    return end()
# A name selects a class and its @Nested ones, not the static classes in it.
NAMED={'settings.gradle':"rootProject.name = 'forks'\n",'data.db':'','build.gradle':"plugins { id 'java' }\nrepositories { mavenCentral() }\nfor (x in [1]) { }\ndependencies { testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }\ntest { useJUnitPlatform(); filter { includeTestsMatching '*Tests' } }\n",
'src/main/java/p/A.java':'package p;\npublic class A { static int n() { return 0; } }\n',
'src/test/java/p/OuterTests.java':'package p;\nimport org.junit.jupiter.api.*;\nclass OuterTests { @Test void top() {} static class Cases { @Test void in() {} static class DeepTests { @Test void deep() {} } } @Nested class Within { @Test void within() {} } }\n'}
def named():
    step,end=project('8.14.3',NAMED,os.environ['JAVA_HOME'],'n')
    step('a name and nested classes',native=False); step('one line',('src/main/java/p/A.java','return 0;','return 1;'))
    return end()
# AspectJ weaves what was just compiled, Java and Kotlin alike.
def aspect(n,of,by): return 'package p;\nimport org.aspectj.lang.ProceedingJoinPoint;\nimport org.aspectj.lang.annotation.*;\n@Aspect public class %s { @Around("execution(* p.%s(..))") public Object a(ProceedingJoinPoint j) throws Throwable { return (int) j.proceed() + %d; } }\n'%(n,of,by)
ASPECTS={'settings.gradle':"rootProject.name = 'forks'\n",'data.db':'','build.gradle':"plugins { id 'org.jetbrains.kotlin.jvm' version '2.1.21'; id 'io.freefair.aspectj.post-compile-weaving' version '8.14' }\nrepositories { mavenCentral() }\nfor (x in [1]) { }\ntasks.withType(JavaCompile).configureEach { compileJava { doLast { task -> logger.info(\"Compiled with \" + task.javaCompiler.get().metadata.installationPath) } } }\ndependencies { implementation 'org.aspectj:aspectjrt:1.9.24'; testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }\ntest { useJUnitPlatform() }\n",
'src/main/java/p/A.java':'package p;\npublic class A { public static int n() { return 0; } }\n','src/main/java/p/Ten.java':aspect('Ten','A.n',10),
'src/test/java/p/Helper.java':'package p;\npublic class Helper { public static int h() { return 1; } }\n','src/test/java/p/Hundred.java':aspect('Hundred','Helper.h',100),
'src/test/kotlin/p/K.kt':'package p\nfun k() = 5\n',
'src/test/java/p/ATest.java':'package p;\nimport static org.junit.jupiter.api.Assertions.assertEquals;\nclass ATest { @org.junit.jupiter.api.Test void woven() { assertEquals(10, A.n()); assertEquals(101, Helper.h()); assertEquals(5, KKt.k()); } }\n'}
def aspects():
    step,end=project('8.14.3',ASPECTS,os.environ['JAVA_HOME'],'a')
    T='src/test/java/p/ATest.java'
    step('woven by AspectJ',native=False); step('nothing'); step('the class advised',('src/main/java/p/A.java','return 0;','return 1;'),(T,'(10, A.n())','(11, A.n())'))
    step('the aspect',('src/main/java/p/Ten.java','+ 10;','+ 20;'),(T,'(11, A.n())','(21, A.n())'))
    step('a test class advised',('src/test/java/p/Helper.java','return 1;','return 2;'),(T,'(101,','(102,'))
    return end()
# Kotlin over a module that has none: the Kotlin compiler has to be told what changed there in its own words.
MIXED={'settings.gradle':"rootProject.name = 'forks'\ninclude 'base'\n",'data.db':'','build.gradle':"plugins { id 'org.jetbrains.kotlin.jvm' version '2.1.21' }\nrepositories { mavenCentral() }\nfor (x in [1]) { }\ndependencies { implementation project(':base'); testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }\ntest { useJUnitPlatform() }\n",
'base/build.gradle':"plugins { id 'java-library' }\n",'base/src/main/java/p/A.java':'package p;\npublic class A { public static int n() { return 0; } }\n',
'src/main/kotlin/p/K.kt':'package p\nfun k() = A.n() + 5\n',
'src/test/kotlin/p/KTest.kt':'package p\nclass KTest { @org.junit.jupiter.api.Test fun five() { org.junit.jupiter.api.Assertions.assertEquals(5, k()) } }\n'}
def mixed():
    step,end=project('8.14.3',MIXED,os.environ['JAVA_HOME'],'k')
    T='src/test/kotlin/p/KTest.kt'
    step('Kotlin over Java',native=False); step('nothing'); step('Kotlin changes',('src/main/kotlin/p/K.kt','+ 5','+ 6'),(T,'(5,','(6,'))
    step('Java below changes',('base/src/main/java/p/A.java','return 0;','return 1;'),(T,'(6,','(7,'))
    step('and Kotlin again',('src/main/kotlin/p/K.kt','+ 6','+ 7'),(T,'(7,','(8,'))
    return end()
def module():
    step,end=project('8.14.3',MODULE,os.environ['JAVA_HOME'],'m')
    step('tests that are a module',native=False); step('nothing'); step('a body',('src/main/java/p/A.java','return 0;','return 0 + 0;'))
    step('a signature',('src/main/java/p/A.java','static int n()','static long n()'),('src/test/java/p/ATest.java','assertEquals(0, A.n())','assertEquals(0L, A.n())'))
    step('a test added',('src/test/java/p/ATest.java','@org.junit.jupiter.api.Test void named','@org.junit.jupiter.api.Test void more() {} @org.junit.jupiter.api.Test void named'))
    return end()
def main():
    good=True; asked=sys.argv[2:]
    if not asked or '7' in asked: good=seven() and good
    if not asked or '9' in asked: good=nine() and good
    if not asked or 'jars' in asked: good=jars() and good
    if not asked or 'groovy' in asked: good=groovy() and good
    if not asked or 'odd' in asked: good=odd() and good
    if not asked or 'forks' in asked: good=forks() and good
    if not asked or 'module' in asked: good=module() and good
    if not asked or 'mixed' in asked: good=mixed() and good
    if not asked or 'aspects' in asked: good=aspects() and good
    if not asked or 'named' in asked: good=named() and good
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
    step('a jar with more than classes',('extra/versions/v.txt','v1','v2'),('extra/src/main/java/p/E.java','1;','2;'))
    # Only the compiler can tell: the test classes hold the constant itself.
    step('a constant behind them',('fat/'+A,'static int n() {','static final int K = 5; public static int n() {'),('app/src/main/java/p/C.java','return A.n();','return A.K;')); step('its value',('fat/'+A,'K = 5','K = 6'))
    return end()
def groovy():
    step,end=project('8.14.3',GROOVY,os.environ['JAVA_HOME'],'r')
    def same(label):
        a,b=({os.path.relpath(f,d):open(f,'rb').read() for f in glob.glob(d+'/*/build/classes/**/*.class',recursive=True)} for d in (f'{S}/gr-g',f'{S}/gr-b'))
        # bloodle's own record says that it compiled, and did not leave that to Gradle.
        ours=os.path.exists(f'{S}/gr-b/lib/build/bloodle/groovy-main.state')
        bad=sorted(k for k in set(a)|set(b) if a.get(k)!=b.get(k))
        print('OK  ' if not bad and ours and a else 'DIFF',f'Gradle 8.14.3: {label:44}',f'{len(a)} classes',*bad,'' if ours else 'Gradle compiled Groovy',flush=True)
        return not bad and ours and bool(a)
    step('Groovy and Spock',native=False); step('the Java below',('lib/'+A,'return 0;','return 1;')); step('the Groovy',('lib/src/main/groovy/p/G.groovy','10','20')); step('what Kotlin sees',('kt/src/main/groovy/p/H.groovy','int h() { 100','long h() { 200'))
    step('a Groovy class renamed',('kt/src/main/groovy/p/H.groovy','class H {','class H0 {'),('kt/src/test/kotlin/p/KTest.kt','H.h()','H0.h()')); step('only a Spock test',('lib/src/test/groovy/p/GSpec.groovy','[1, 2]','[1, 2, 3]')); step('a class more',('lib/src/main/groovy/p/G.groovy','class G {','class I { }\nclass G { static final int Z = 1;'),('app/src/main/java/p/C.java','G.g()','G.g() + new I().hashCode() * 0'))
    step('Java compiled with the Groovy',('lib/src/main/groovy/p/J.java','twice("j")','twice("k")'),('lib/src/main/groovy/p/G.groovy','A.n() + 20','A.n() + 20 + J.j().length() * 0'))
    classes=same('the same classes')
    return end() and classes
if __name__=='__main__': sys.exit(0 if main() else 1)
