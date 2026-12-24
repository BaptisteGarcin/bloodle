# What larger Spring builds add to Gradle, all in one project, against Gradle: a KSP processor written in the build, `doFirst` and
# jvmArgs on bootRun and test, tags, a Mockito agent, JaCoCo, ktlint and a test task of its own. Usage: python3 checks/house_rules.py WORKDIR
# Run checks/spring.py WORKDIR java3 first: it prepares the Gradle wrapper used here. JAVA_LEVEL picks the project's JDK (22), which must be
# installed, and which also runs Gradle: KSP loads the processor in its daemon. GRADLE_VERSION is another Gradle (9.1.0 from Java 25 on). GRADLE_ONLY=1 tries the project without bloodle.
import glob,os,re,shutil,signal,subprocess,sys,time,urllib.request
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
S=X.S; LEVEL=os.environ.get('JAVA_LEVEL','22'); GRADLE=os.environ.get('GRADLE_VERSION','8.14.3' if int(LEVEL)<25 else '9.1.0'); ALONE=bool(os.environ.get('GRADLE_ONLY'))
MARK=f'-Dhouse.rules={os.getpid()}'; DIRS={'g':S+'/hr-g','b':S+'/hr-b'}; PORTS={'g':'18481','b':'18482'}; TOOLS='g' if ALONE else 'gb'
F={'settings.gradle.kts':'rootProject.name = "house"\ninclude("processor", "core", "app")\n',
'gradle.properties':f'org.gradle.jvmargs=-Xmx1536m {MARK}\nkotlin.compiler.execution.strategy=in-process\norg.gradle.java.installations.auto-download=false\n',
'.editorconfig':'root = true\n\n[*.kt]\nktlint_code_style = intellij_idea\n',
'build.gradle.kts':'''plugins {
    kotlin("jvm") version "2.4.21" apply false
    kotlin("plugin.spring") version "2.4.21" apply false
    id("com.google.devtools.ksp") version "2.3.16" apply false
    id("org.springframework.boot") version "4.2.1" apply false
    id("org.jlleitschuh.gradle.ktlint") version "14.2.0" apply false
}
subprojects { repositories { mavenCentral() } }
''',
'processor/build.gradle.kts':f'''plugins {{ kotlin("jvm") }}
kotlin {{ jvmToolchain({LEVEL}) }}
dependencies {{ implementation("com.google.devtools.ksp:symbol-processing-api:2.3.16") }}
''',
'processor/src/main/resources/META-INF/services/com.google.devtools.ksp.processing.SymbolProcessorProvider':'house.DescribeProvider\n',
'processor/src/main/kotlin/house/Describe.kt':'''package house

import com.google.devtools.ksp.processing.*
import com.google.devtools.ksp.symbol.*

class DescribeProvider : SymbolProcessorProvider {
    override fun create(environment: SymbolProcessorEnvironment) = Describe(environment.codeGenerator)
}

class Describe(private val out: CodeGenerator) : SymbolProcessor {
    override fun process(resolver: Resolver): List<KSAnnotated> {
        resolver.getSymbolsWithAnnotation("house.Described").filterIsInstance<KSClassDeclaration>().forEach { c ->
            val name = c.simpleName.asString()
            val fields = c.getAllProperties().map { it.simpleName.asString() }.joinToString(",")
            out.createNewFile(Dependencies(false, c.containingFile!!), c.packageName.asString(), name + "Description").writer().use {
                it.write("package ${c.packageName.asString()}\\n\\nfun $name.describe(): String = \\"one $name($fields)\\"\\n")
            }
        }
        return emptyList()
    }
}
''',
'core/build.gradle.kts':f'''plugins {{ kotlin("jvm") }}
kotlin {{ jvmToolchain({LEVEL}) }}
''',
'core/src/main/kotlin/house/Described.kt':'package house\n\n@Retention(AnnotationRetention.SOURCE)\nannotation class Described\n\nclass Clock {\n    fun now(): Long = System.nanoTime()\n}\n',
'app/build.gradle.kts':f'''plugins {{
    kotlin("jvm")
    kotlin("plugin.spring")
    id("com.google.devtools.ksp")
    id("org.springframework.boot")
    id("org.jlleitschuh.gradle.ktlint")
    jacoco
}}
kotlin {{ jvmToolchain({LEVEL}) }}
jacoco {{ toolVersion = "0.8.16" }}
val mockitoAgent = configurations.create("mockitoAgent")
dependencies {{
    implementation(platform("org.springframework.boot:spring-boot-dependencies:4.2.1"))
    implementation(project(":core"))
    ksp(project(":processor"))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
    mockitoAgent(platform("org.springframework.boot:spring-boot-dependencies:4.2.1"))
    mockitoAgent("org.mockito:mockito-core") {{ isTransitive = false }}
}}
ktlint {{
    filter {{ exclude {{ entry -> "/generated/" in entry.file.path }} }}
}}
tasks.withType<Test> {{ jvmArgs("-javaagent:${{mockitoAgent.asPath}}") }}
tasks.test {{
    useJUnitPlatform {{ excludeTags("slow") }}
    doFirst {{
        if (file("stop").exists()) throw GradleException("stopped before the tests")
        systemProperty("house.first", "property")
        environment("HOUSE_FIRST", "variable")
        file("ran.txt").appendText("x")
    }}
    finalizedBy(tasks.jacocoTestReport)
}}
tasks.jacocoTestReport {{
    dependsOn(tasks.test)
    reports {{ xml.required = true }}
}}
tasks.register<Test>("slowTest") {{
    val tests = sourceSets["test"]
    testClassesDirs = tests.output.classesDirs
    classpath = tests.runtimeClasspath
    useJUnitPlatform {{ includeTags("slow") }}
}}
tasks.bootRun {{
    jvmArgs("-Dhouse.fixed=yes", "-Xmx300m")
    doFirst {{
        systemProperty("house.first", "boot")
        environment("HOUSE_FIRST", "boot")
    }}
}}
''',
'app/src/main/resources/application.properties':'spring.application.name=house\n',
'app/src/main/kotlin/house/App.kt':'''package house

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

@SpringBootApplication
class App

@Described
data class Room(val name: String, val size: Int)

@RestController
class Rooms {
    @GetMapping("/room")
    fun room() = Room("hall", 3).describe() + settings()

    fun settings() = " " + System.getProperty("house.fixed") + " " + System.getProperty("house.first") + " " + System.getenv("HOUSE_FIRST")
}

fun main(args: Array<String>) {
    runApplication<App>(*args)
}
''',
'app/src/test/kotlin/house/AppTest.kt':'''package house

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import java.lang.management.ManagementFactory

@SpringBootTest
class AppTest(@Autowired val rooms: Rooms) {
    @Test
    fun answers() = assertTrue(rooms.room().contains("Room(name,size)"))

    @Test
    fun preparedByTheBuild() = assertEquals(" null property variable", rooms.settings())
}

class MockTest {
    @Test
    fun mocksFinalClasses() {
        assertTrue(ManagementFactory.getRuntimeMXBean().inputArguments.any { it.startsWith("-javaagent:") && it.contains("mockito-core") })
        val clock = Mockito.mock(Clock::class.java)
        Mockito.`when`(clock.now()).thenReturn(7L)
        assertEquals(7L, clock.now())
    }
}

class SlowTest {
    @Test
    @Tag("slow")
    fun slow() = assertEquals(null, System.getProperty("house.first"))
}
'''}
APP='app/src/main/kotlin/house/App.kt'; TEST='app/src/test/kotlin/house/AppTest.kt'; PROC='processor/src/main/kotlin/house/Describe.kt'; WRAPPER=S+'/hr-w'
def java_home():
    """JAVA_HOME if it is that version, else what macOS or a build server's variables know."""
    m=subprocess.run(['/usr/libexec/java_home','-v',LEVEL],capture_output=True,text=True).stdout.strip() if os.path.exists('/usr/libexec/java_home') else ''
    for h in [os.environ.get('JAVA_HOME',''),m]+[v for k,v in os.environ.items() if k.startswith('JAVA_HOME_'+LEVEL)]:
        if h and os.path.exists(h+'/release') and re.search(rf'JAVA_VERSION="{LEVEL}\b',open(h+'/release').read()): return h
    sys.exit(f'no JDK {LEVEL} found')
JDK=java_home()
def command(w,args): return ([host.gradlew(WRAPPER),'--console=plain'] if w=='g' else [X.B])+args
def env(w): return dict(os.environ,JAVA_HOME=JDK,BLOODLE_HOME=S+'/home',SERVER_PORT=PORTS[w])
def run(w,args): return subprocess.run(command(w,args),cwd=DIRS[w],env=env(w),capture_output=True,text=True)
def both(f): return dict(zip(TOOLS,ThreadPoolExecutor(2).map(f,TOOLS)))
def edit(p,old,new):
    for w in TOOLS:
        f=f'{DIRS[w]}/{p}'; t=open(f).read(); assert old in t,(p,old); open(f,'w').write(t.replace(old,new,1))
def results(d): return sorted((os.path.basename(os.path.dirname(f)),c.get('classname'),c.get('name').replace('()',''),c.find('failure') is not None) for f in glob.glob(d+'/*/build/test-results/*/*.xml') for c in ET.parse(f).getroot().iter('testcase'))
def coverage(d):
    f=d+'/app/build/reports/jacoco/test/jacocoTestReport.xml'
    if not os.path.exists(f): return None
    return sorted((c.get('name'),m.get('name'),m.get('desc'),n.get('type'),n.get('missed'),n.get('covered')) for c in ET.parse(f).getroot().iter('class') for m in c.iter('method') for n in m.iter('counter'))
def generated(d): return {os.path.relpath(f,d):open(f).read() for f in glob.glob(d+'/app/build/generated/ksp/**/*.kt',recursive=True)}
def ran(d): f=d+'/app/ran.txt'; return len(open(f).read()) if os.path.exists(f) else 0
known=set(); OK=True
def say(label,bad,took=''):
    global OK
    OK=OK and not bad; print('DIFF' if bad else 'OK  ',f'{label:34}{took}',*bad,flush=True)
def step(label,args=['build'],code=0,change=None,alone=True,want=lambda d:None,says=''):
    """Runs both tools and compares what they leave. A command line bloodle has not seen yet is shown to it first, in Gradle."""
    if not ALONE and tuple(args) not in known and alone is not None: run('b',args)
    known.add(tuple(args))
    if change: change()
    before={w:ran(DIRS[w]) for w in TOOLS}
    def one(w): t=time.time(); r=run(w,args); return r,time.time()-t
    got=both(one); bad=[]
    for w,(r,_) in got.items():
        if r.returncode!=code: bad.append(f'\n{w}: exit {r.returncode}, not {code}: {(r.stdout+r.stderr)[-1800:]}')
        if says not in r.stdout+r.stderr: bad.append(f'{w}: does not say {says}')
        x=want(DIRS[w])
        if x: bad.append(f'{w}: {x}')
    if not ALONE:
        g,b=DIRS['g'],DIRS['b']; L=got['b'][0]
        if alone and 'using Gradle' in L.stderr: bad.append(L.stderr[:300])
        p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
        if code==0: bad+=X.jars(g,b)
        for name,f in ('tests',results),('coverage',coverage),('generated',generated):
            if f(g)!=f(b): bad.append(f'{name}: {f(g)} / {f(b)}'[:900])
        n={w:ran(DIRS[w])-before[w] for w in TOOLS}
        if alone and n['g']!=n['b']: bad.append(f'doFirst ran {n}')
    say(label,bad,' / '.join(f'{t:.1f}s' for _,t in got.values()))
def get(w,p):
    for _ in range(300):
        if p.poll() is not None: return f'exit {p.returncode}'
        try: return urllib.request.urlopen(f'http://localhost:{PORTS[w]}/room',timeout=2).read().decode()
        except OSError: time.sleep(.2)
    return 'no answer'
def boot(w):
    log=open(f'{S}/hr-{w}.log','w+'); p=subprocess.Popen(command(w,['bootRun']),cwd=DIRS[w],env=env(w),stdout=log,stderr=subprocess.STDOUT,stdin=subprocess.DEVNULL,start_new_session=True)
    try: return get(w,p),open(log.name).read()
    finally:
        if p.poll() is None: host.stop(p) if host.WINDOWS else os.killpg(p.pid,signal.SIGINT)
        try: p.wait(20)
        except subprocess.TimeoutExpired: host.stop(p) if host.WINDOWS else os.killpg(p.pid,signal.SIGKILL)
        # The port is free again once the application is gone.
        for _ in range(50):
            try: urllib.request.urlopen(f'http://localhost:{PORTS[w]}/room',timeout=1); time.sleep(.2)
            except OSError: break
def main():
    import socket
    for p in PORTS.values():
        with socket.socket() as k:
            if k.connect_ex(('localhost',int(p)))==0: sys.exit(f'port {p} is taken')
    shutil.copytree(S+'/sp-java3-w',WRAPPER,dirs_exist_ok=True); w=WRAPPER+'/gradle/wrapper/gradle-wrapper.properties'; t=open(w).read(); open(w,'w').write(re.sub(r'gradle-[\d.]+-bin',f'gradle-{GRADLE}-bin',t))
    for x in TOOLS: X.put(DIRS[x],F); shutil.copytree(WRAPPER,DIRS[x],dirs_exist_ok=True)
    step('first build',alone=None,want=lambda d:None if len(results(d))==3 and coverage(d) else f'{len(results(d))} tests, coverage {bool(coverage(d))}')
    step('no change')
    step('one line',change=lambda:edit(APP,'Room("hall", 3)','Room("hall", 4)'))
    step('the processor changes',change=lambda:edit(PROC,'\\"one $name','\\"two $name'),want=lambda d:None if 'two Room' in str(generated(d)) else 'generated code is old')
    step('clean build',['clean','build'])
    step('one tag, a task of its own',[':app:slowTest'],change=lambda:edit(TEST,'fun slow() =','fun slower() ='),want=lambda d:None if ('slowTest','house.SlowTest','slower',False) in results(d) else f'tests {results(d)}')
    step('a test fails',code=1,change=lambda:edit(TEST,'Room(name,size)','Room(size)'),want=lambda d:None if ('test','house.AppTest','answers',True) in results(d) else f'tests {results(d)}')
    def stop():
        edit(TEST,'Room(size)','Room(name,size)')
        for x in TOOLS: open(DIRS[x]+'/app/stop','w').close()
    # Gradle has the last word on a failure of its own.
    step('doFirst fails',code=1,change=stop,alone=False,says='stopped before the tests')
    for x in TOOLS: os.remove(DIRS[x]+'/app/stop')
    step('and works again')
    if not ALONE: boot('b')
    got=both(boot); bad=[f'{x}: {a} {l[-900:]}' for x,(a,l) in got.items() if a!='two Room(name,size) yes boot boot']
    if not ALONE and 'using Gradle' in got['b'][1]: bad.append(got['b'][1][:300])
    say('bootRun',bad)
if __name__=='__main__':
    try: main()
    finally:
        # Only the daemons this run started carry its mark.
        subprocess.run(['pkill','-f','--',MARK+'( |$)'])
    sys.exit(0 if OK else 1)
