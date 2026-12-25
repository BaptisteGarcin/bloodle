# Source sets besides main and test, against Gradle: declared by hand, by JVM test suites and by java-test-fixtures; with
# Java, Kotlin and Spring Boot; and `doLast` actions of test tasks.
# checks/retry.py and checks/affected.py, which are short, run at the end.
# Usage: python3 checks/sets.py WORKDIR, after checks/spring.py WORKDIR java3
import glob,os,shutil,subprocess,sys,time
from concurrent.futures import ThreadPoolExecutor
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
import xml.etree.ElementTree as T
ROOT='''plugins { kotlin("jvm") version "2.1.0" apply false; kotlin("plugin.spring") version "2.1.0" apply false; id("org.springframework.boot") version "3.4.1" apply false }
allprojects { repositories { mavenCentral() } }
'''
JUNIT='testImplementation("org.junit.jupiter:junit-jupiter:5.11.3"); testRuntimeOnly("org.junit.platform:junit-platform-launcher")'
# By hand, in Kotlin and Java, seeing `internal` declarations.
HAND='''plugins { kotlin("jvm") }
sourceSets { create("integrationTest") { compileClasspath += sourceSets.main.get().output; runtimeClasspath += sourceSets.main.get().output } }
kotlin { target.compilations.getByName("integrationTest").associateWith(target.compilations.getByName("main")) }
configurations["integrationTestImplementation"].extendsFrom(configurations.testImplementation.get()); configurations["integrationTestRuntimeOnly"].extendsFrom(configurations.testRuntimeOnly.get())
dependencies { %s }
tasks.test { useJUnitPlatform() }
val integrationTest by tasks.registering(Test::class) {
    testClassesDirs = sourceSets["integrationTest"].output.classesDirs; classpath = sourceSets["integrationTest"].runtimeClasspath
    useJUnitPlatform { excludeTags("slow") }
    shouldRunAfter(tasks.test)
}
tasks.check { dependsOn(integrationTest) }
'''%JUNIT
# As a suite, using fixtures; actions follow both kinds of tests.
SUITE='''plugins { java; `java-test-fixtures` }
testing { suites {
    val test by getting(JvmTestSuite::class) { useJUnitJupiter("5.11.3") }
    register<JvmTestSuite>("integrationTest") {
        useJUnitJupiter("5.11.3")
        dependencies { implementation(project()); implementation(testFixtures(project())) }
        targets.all { testTask.configure { shouldRunAfter(test); outputs.file("after.txt"); doLast { file("after.txt").appendText(reports.junitXml.outputLocation.get().asFile.list()!!.count { it.endsWith(".xml") }.toString()) } } }
    }
} }
val follow by tasks.registering { val f = file("after.txt"); val o = layout.buildDirectory.file("follow"); dependsOn("integrationTest"); inputs.file(f); outputs.file(o); doLast { o.get().asFile.writeText(f.readText()) } }
tasks.check { dependsOn("integrationTest", follow) }
'''
# One set on top of `test`.
CHAIN='''plugins { java }
sourceSets { create("functionalTest") { compileClasspath += sourceSets.main.get().output + sourceSets.test.get().output; runtimeClasspath += sourceSets.main.get().output + sourceSets.test.get().output } }
configurations["functionalTestImplementation"].extendsFrom(configurations.testImplementation.get()); configurations["functionalTestRuntimeOnly"].extendsFrom(configurations.testRuntimeOnly.get())
dependencies { %s }
tasks.test { useJUnitPlatform() }
val functionalTest by tasks.registering(Test::class) { testClassesDirs = sourceSets["functionalTest"].output.classesDirs; classpath = sourceSets["functionalTest"].runtimeClasspath; useJUnitPlatform() }
tasks.check { dependsOn(functionalTest) }
'''%JUNIT
BOOT='''plugins { kotlin("jvm"); kotlin("plugin.spring"); id("org.springframework.boot") }
sourceSets { create("integrationTest") { compileClasspath += sourceSets.main.get().output; runtimeClasspath += sourceSets.main.get().output } }
configurations["integrationTestImplementation"].extendsFrom(configurations.testImplementation.get()); configurations["integrationTestRuntimeOnly"].extendsFrom(configurations.testRuntimeOnly.get())
dependencies {
    implementation(platform("org.springframework.boot:spring-boot-dependencies:3.4.1")); implementation("org.springframework.boot:spring-boot-starter-web")
    testImplementation(platform("org.springframework.boot:spring-boot-dependencies:3.4.1")); testImplementation("org.springframework.boot:spring-boot-starter-test"); testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
tasks.withType<Test> { useJUnitPlatform() }
val integrationTest by tasks.registering(Test::class) { testClassesDirs = sourceSets["integrationTest"].output.classesDirs; classpath = sourceSets["integrationTest"].runtimeClasspath }
tasks.check { dependsOn(integrationTest) }
// Elsewhere, and none of the `doLast` business.
tasks.bootRun { doFirst { systemProperty("a", "b") } }
'''
def java(name,body,more=''): return 'import org.junit.jupiter.api.*;\nclass %s { @Test void t() { %s }%s }\n'%(name,body,more)
A='public class A { public static int n() { return 1; } }\n'
KT='import org.junit.jupiter.api.*\nclass HandIT {\n  @Test fun sees() = Assertions.assertTrue(hidden() + Helper.two() > 2)\n  @Test fun reads() = Assertions.assertEquals("set", javaClass.getResource("/which.txt")!!.readText())\n  @Test @Tag("slow") fun slow() { Assertions.fail<Unit>("excluded") }\n}\n'
SPRING='''package com.ex
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
@SpringBootTest class %s(@Autowired val greeter: Greeter) { @Test fun greets() = assertTrue(greeter.greet().startsWith("hi")) }
'''
F={'settings.gradle.kts':'rootProject.name = "s"\ninclude("hand", "suite", "chain", "boot")\n','build.gradle.kts':ROOT,'hand/build.gradle.kts':HAND,'suite/build.gradle.kts':SUITE,'chain/build.gradle.kts':CHAIN,'boot/build.gradle.kts':BOOT,
 'hand/src/main/kotlin/M.kt':'internal fun hidden() = 1\nfun shown() = 1\n','hand/src/main/resources/which.txt':'main','hand/src/integrationTest/resources/which.txt':'set',
 'hand/src/test/kotlin/MTest.kt':'import org.junit.jupiter.api.*\nclass MTest { @Test fun t() = Assertions.assertTrue(hidden() > 0) }\n',
 'hand/src/integrationTest/java/Helper.java':'public class Helper { public static int two() { return 2; } }\n','hand/src/integrationTest/kotlin/HandIT.kt':KT,
 'suite/src/main/java/A.java':A,'suite/src/testFixtures/java/Fix.java':'public class Fix { public static int of(int n) { return A.n() + n; } }\n','suite/src/test/java/ATest.java':java('ATest','Assertions.assertTrue(Fix.of(1) > 1);'),
 'suite/src/integrationTest/java/AIT.java':java('AIT','Assertions.assertTrue(Fix.of(1) + A.n() > 2);'),
 'chain/src/main/java/A.java':A,'chain/src/test/java/Base.java':'class Base { static int of() { return A.n(); } }\n','chain/src/test/java/ATest.java':java('ATest','Assertions.assertTrue(Base.of() > 0);'),'chain/src/functionalTest/java/AFT.java':java('AFT','Assertions.assertTrue(Base.of() > 0);'),
 'boot/src/main/kotlin/App.kt':'package com.ex\nimport org.springframework.boot.autoconfigure.SpringBootApplication\nimport org.springframework.boot.runApplication\nimport org.springframework.stereotype.Service\n@SpringBootApplication class App\nfun main(args: Array<String>) { runApplication<App>(*args) }\n@Service class Greeter { fun greet() = "hi 1" }\n',
 'boot/src/test/kotlin/AppTest.kt':SPRING%'AppTest','boot/src/integrationTest/kotlin/AppIT.kt':SPRING%'AppIT','boot/src/integrationTest/resources/application.properties':'spring.application.name=it\n'}
S=X.S; D={w:f'{S}/sets-{w}' for w in 'gb'}; OK=True
def edit(p,a,b):
    for d in D.values():
        t=open(f'{d}/{p}').read(); assert a in t,(p,a); open(f'{d}/{p}','w').write(t.replace(a,b,1))
def results(d): return sorted((os.path.relpath(os.path.dirname(f),d),c.get('classname'),c.get('name').replace('()',''),c.find('failure') is not None) for f in glob.glob(d+'/*/build/test-results/*/*.xml') for c in T.parse(f).getroot().iter('testcase'))
def text(p): return open(p).read() if os.path.exists(p) else None
def step(label,args=('build',),code=0,alone=True,says='',never=()):
    global OK
    time.sleep(1.1); bad=[]
    def go(w):
        E=dict(os.environ,BLOODLE_HOME=S+'/home',GRADLE_OPTS=f'-Dorg.gradle.daemon.registry.base={S}/sets-daemons')
        t=time.perf_counter(); r=subprocess.run([host.gradlew(D[w]),'--console=plain',*args] if w=='g' else [X.B,*args],cwd=D[w],env=E,capture_output=True,text=True,timeout=240); return r,time.perf_counter()-t
    # One after the other: these times count.
    got={w:go(w) for w in D}
    for w,(r,_) in got.items():
        if r.returncode!=code: bad.append(f'\n{w}: exit {r.returncode}: {(r.stdout+r.stderr)[-2500:]}')
        if says not in r.stdout+r.stderr: bad.append(f'{w} does not say {says}')
    out=got['b'][0].stdout+got['b'][0].stderr
    if alone and 'using Gradle' in out: bad.append(out[:400])
    for n in never:
        if f'> Task {n}\n' in out: bad.append(n+' ran again')
    if code==0:
        p,q=X.tree(D['g']),X.tree(D['b']); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+X.jars(D['g'],D['b'])
        for name,of in ('tests',results),('after.txt',lambda d:text(d+'/suite/after.txt')),('follow',lambda d:text(d+'/suite/build/follow')):
            if of(D['g'])!=of(D['b']): bad.append(f'{name}: {of(D["g"])} / {of(D["b"])}')
    OK=OK and not bad; print('DIFF' if bad else 'OK  ',f'{label:38}',' / '.join(f'{t:5.2f}s' for _,t in got.values()),*bad,flush=True)
def again():
    for d in D.values():
        if os.path.exists(d+'/suite/after.txt'): os.remove(d+'/suite/after.txt')
TESTS=[':hand:integrationTest',':suite:integrationTest',':chain:functionalTest',':boot:integrationTest']
def main():
    for d in D.values(): X.put(d,F); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    step('first build',alone=False); step('no change',never=TESTS); step('still none',never=TESTS)
    edit('hand/src/main/kotlin/M.kt','hidden() = 1','hidden() = 2'); step('a line of Kotlin main',never=TESTS[1:])
    edit('hand/src/integrationTest/kotlin/HandIT.kt','> 2)','> 1)'); step('a line of the Kotlin set',never=TESTS[1:]+[':hand:compileKotlin',':hand:compileTestKotlin'])
    edit('hand/src/integrationTest/java/Helper.java','return 2;','return 3;'); step('a line of its Java',never=TESTS[1:])
    edit('hand/src/integrationTest/resources/which.txt','set','sets'); edit('hand/src/integrationTest/kotlin/HandIT.kt','"set"','"sets"'); step('a resource and its test',never=TESTS[1:])
    edit('boot/src/main/kotlin/App.kt','hi 1','hi 2'); step('a line of Spring Boot',never=TESTS[:3])
    edit('boot/src/integrationTest/kotlin/AppIT.kt','"hi"','"hi "'); step('a line of its set',never=TESTS[:3]+[':boot:test'])
    edit('suite/src/main/java/A.java','return 1;','return 2;'); step('main, with doLast',never=[TESTS[0],TESTS[2],TESTS[3]])
    edit('suite/src/testFixtures/java/Fix.java','+ n','+ n + 1'); step('fixtures',never=[TESTS[0],TESTS[2],TESTS[3]])
    edit('chain/src/test/java/Base.java','return A.n();','return A.n() + 1;'); step('tests that a set needs',never=[TESTS[0],TESTS[1],TESTS[3]])
    edit('chain/src/test/java/Base.java','static int of()','static long of()'); step('and their ABI',never=[TESTS[0],TESTS[1],TESTS[3]])
    step('only its tests',(':chain:test',),alone=False); edit('chain/src/test/java/Base.java','static long of()','static int of()'); step('changed there',(':chain:test',)); step('then all')
    step('clean build',('clean','build'),alone=False); step('another',('clean','build')); step('no change after it',never=TESTS)
    edit('hand/src/main/kotlin/M.kt','hidden()','secret()'); edit('hand/src/test/kotlin/MTest.kt','hidden()','secret()'); step('an internal name is gone',code=1,alone=False)
    edit('hand/src/integrationTest/kotlin/HandIT.kt','hidden()','secret()'); step('and followed')
    edit('suite/src/integrationTest/java/AIT.java','> 2','< 0'); step('a test of the set fails',code=1,alone=False,says='AIT'); edit('suite/src/integrationTest/java/AIT.java','< 0','> 2')
    # After a failure, Gradle and bloodle may have got through different tasks.
    again(); step('and works again'); step('nothing again',never=TESTS)
    edit('hand/build.gradle.kts','excludeTags("slow")','includeTags("slow")'); step('other tags',code=1,alone=False,says='HandIT'); edit('hand/build.gradle.kts','includeTags("slow")','excludeTags("slow")')
    again(); step('back to those before',alone=False); step('one of them by name',('integrationTest','--tests','AIT'),code=1,alone=False)
    edit('suite/build.gradle.kts','doLast { file','doLast { if (file("stop").exists()) throw GradleException("stopped after the tests"); file'); step('another action',alone=False)
    for d in D.values(): open(d+'/suite/stop','w').close()
    edit('suite/src/main/java/A.java','return 2;','return 3;'); step('doLast fails',code=1,alone=False,says='stopped after the tests')
    for d in D.values(): os.remove(d+'/suite/stop')
    step('and passes'); edit('suite/src/main/java/A.java','return 3;','return 4;'); step('what doLast wrote is no setting')
if __name__=='__main__':
    try:
        main()
        import retry,affected; OK=retry.main() and OK; OK=affected.main() and OK
    finally: subprocess.run([host.gradlew(D['g']),'--stop'],cwd=D['g'],env=dict(os.environ,GRADLE_OPTS=f'-Dorg.gradle.daemon.registry.base={S}/sets-daemons'),capture_output=True,timeout=60)
    sys.exit(0 if OK else 1)
