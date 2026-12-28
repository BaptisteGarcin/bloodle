# KSP, kapt, Lombok, an in-house compiled plugin and error-prone, each on a small project, against Gradle. Usage: python3 checks/processors.py WORKDIR [case...]
# `sets`: the same in a source set of one's own, whose tests use `internal` code.
# Run checks/spring.py WORKDIR java3 first: it prepares the Gradle wrapper used here.
import glob,os,shutil,subprocess,sys,time
import xml.etree.ElementTree as T
from concurrent.futures import ThreadPoolExecutor
only=sys.argv[2:]; sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
def files(plugin,dep,kotlin='2.1.0'):
    return {'settings.gradle.kts':'rootProject.name = "p"\n','build.gradle.kts':'plugins {\n  kotlin("jvm") version "'+kotlin+'"\n  '+plugin+'\n}\nrepositories { mavenCentral() }\nkotlin { jvmToolchain(21) }\ndependencies {\n'+dep+'\n  testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")\n}\ntasks.test { useJUnitPlatform() }\n'}
C={'ksp':(dict(files('id("com.google.devtools.ksp") version "2.1.21-2.0.1"','  implementation("com.squareup.moshi:moshi-kotlin:1.15.2")\n  ksp("com.squareup.moshi:moshi-kotlin-codegen:1.15.2")',kotlin='2.1.21'),**{
 'src/main/kotlin/A.kt':'import com.squareup.moshi.*\n@JsonClass(generateAdapter = true) data class A(val x: Int)\nfun json(a: A): String = AJsonAdapter(Moshi.Builder().build()).toJson(a)\n',
 'src/test/kotlin/T.kt':'import org.junit.jupiter.api.*\nclass T { @Test fun t() = Assertions.assertTrue(json(A(1)).startsWith("{")) }\n'}),'val x: Int','val x: Int, val y: Int = 2'),
'kapt':(dict(files('kotlin("kapt") version "2.1.0"','  implementation("org.mapstruct:mapstruct:1.6.3")\n  kapt("org.mapstruct:mapstruct-processor:1.6.3")'),**{
 'src/main/kotlin/A.kt':'import org.mapstruct.*\nimport org.mapstruct.factory.Mappers\ndata class A(var x: Int = 0)\ndata class B(var x: Int = 0)\n@Mapper interface M { fun b(a: A): B }\nfun map(a: A): B = Mappers.getMapper(M::class.java).b(a)\n',
 'src/test/kotlin/T.kt':'import org.junit.jupiter.api.*\nclass T { @Test fun t() = Assertions.assertEquals(3, map(A(3)).x) }\n'}),'data class B(var x: Int = 0)','data class B(var x: Int = 0, var z: Int = 1)')}
SET='''
sourceSets { create("integrationTest") { compileClasspath += sourceSets.main.get().output; runtimeClasspath += sourceSets.main.get().output } }
kotlin { target.compilations.getByName("integrationTest").associateWith(target.compilations.getByName("main")) }
configurations["integrationTestImplementation"].extendsFrom(configurations.testImplementation.get()); configurations["integrationTestRuntimeOnly"].extendsFrom(configurations.testRuntimeOnly.get())
val integrationTest by tasks.registering(Test::class) { testClassesDirs = sourceSets["integrationTest"].output.classesDirs; classpath = sourceSets["integrationTest"].runtimeClasspath; useJUnitPlatform() }
tasks.check { dependsOn(integrationTest) }
'''
for kind,add in ('ksp','kspIntegrationTest'),('kapt','kaptIntegrationTest'):
    F,o,n=C[kind]; F=dict(F); s=F['build.gradle.kts']; at=s.index('  '+kind+'('); s=s[:at].replace('dependencies {',SET+'dependencies {')+s[at:].replace(kind+'(','"'+add+'"(',1); F['build.gradle.kts']=s
    # An option worked out by the build: without it, MapStruct writes the time down.
    if kind=='kapt': F['build.gradle.kts']+='tasks.withType<org.jetbrains.kotlin.gradle.internal.KaptTask>().configureEach { annotationProcessorOptionProviders.add(listOf(CommandLineArgumentProvider { listOf("-Amapstruct.suppressGeneratorTimestamp=true") })) }\n'
    # `test` has none of its own; the other set has all of it.
    F['src/integrationTest/kotlin/A.kt']=F.pop('src/main/kotlin/A.kt')+'fun seen() = base()\n'; F['src/integrationTest/kotlin/T.kt']=F.pop('src/test/kotlin/T.kt').replace('class T {','class T { @Test fun s() = Assertions.assertEquals(1, seen())\n')
    F['src/main/kotlin/Base.kt']='internal fun base() = 1\n'; C[kind+' sets']=(F,o,n,'src/integrationTest/kotlin/A.kt')
F=files('id("com.acme.house")',''); F['settings.gradle.kts']='pluginManagement { includeBuild("house") }\n'+F['settings.gradle.kts']
F['build.gradle.kts']=F['build.gradle.kts'].replace('tasks.test { useJUnitPlatform() }\n','')
C['house']=(dict(F,**{'house/settings.gradle.kts':'rootProject.name = "house"\n','house/build.gradle.kts':'plugins { `java-gradle-plugin` }\ngradlePlugin { plugins { create("h") { id = "com.acme.house"; implementationClass = "acme.House" } } }\n',
 'house/src/main/java/acme/House.java':'package acme;\nimport org.gradle.api.*;\nimport org.gradle.api.plugins.JavaPluginExtension;\nimport org.gradle.api.tasks.testing.Test;\npublic class House implements Plugin<Project> { public void apply(Project p) {\n p.getTasks().withType(Test.class).configureEach(t -> { t.useJUnitPlatform(); t.systemProperty("house", "yes"); });\n var info = p.getTasks().register("houseInfo", Info.class, t -> t.getOut().set(p.getLayout().getBuildDirectory().dir("house")));\n p.getExtensions().getByType(JavaPluginExtension.class).getSourceSets().getByName("main").getResources().srcDir(info);\n} }\n',
 'house/src/main/java/acme/Info.java':'package acme;\nimport org.gradle.api.*;\nimport org.gradle.api.file.DirectoryProperty;\nimport org.gradle.api.tasks.*;\npublic abstract class Info extends DefaultTask { @OutputDirectory public abstract DirectoryProperty getOut();\n @TaskAction void go() throws Exception { java.nio.file.Files.writeString(getOut().get().getAsFile().toPath().resolve("house.txt"), getProject().getName()); } }\n',
 'src/main/kotlin/A.kt':'data class A(val x: Int)\nfun json(a: A): String = "{" + a.x\n',
 'src/test/kotlin/T.kt':'import org.junit.jupiter.api.*\nclass T { @Test fun t() { Assertions.assertEquals("yes", System.getProperty("house")); Assertions.assertEquals("p", T::class.java.getResource("/house.txt")!!.readText()); Assertions.assertTrue(json(A(1)).startsWith("{")) } }\n'}),'val x: Int','val x: Int, val y: Int = 2')
C['lombok']=({'settings.gradle':'rootProject.name = "p"\n','build.gradle':'plugins { id "java" }\nrepositories { mavenCentral() }\njava { toolchain { languageVersion = JavaLanguageVersion.of(21) } }\ndependencies {\n  compileOnly "org.projectlombok:lombok:1.18.36"\n  annotationProcessor "org.projectlombok:lombok:1.18.36"\n  testImplementation "org.junit.jupiter:junit-jupiter:5.11.3"\n}\ntest { useJUnitPlatform() }\n',
 'src/main/java/A.java':'@lombok.Data\npublic class A {\n    private int x;\n}\n',
 'src/main/java/B.java':'public class B {\n    public static int of(A a) { return a.getX(); }\n}\n',
 'src/test/java/T.java':'class T { @org.junit.jupiter.api.Test void t() { org.junit.jupiter.api.Assertions.assertEquals(0, B.of(new A())); } }\n'},'int x;','int x;\n    private int y;')
# Gradle's daemon runs out of its usual metaspace after a few KSP builds.
def one(name):
    F,o,n,*of=C[name]; S=X.S; id=name.replace(' ','-'); g,b=f'{S}/pr-{id}-g',f'{S}/pr-{id}-b'; out=[]
    for d in g,b: X.put(d,F); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    def step(label,edit=None,alone=True):
        if edit:
            for d in g,b: p=d+'/'+(edit[2] if len(edit)>2 else (of or ['src/main/kotlin/A.kt'])[0]); t=open(p).read(); assert edit[0] in t; open(p,'w').write(t.replace(*edit[:2]))
        time.sleep(2); t=time.time(); G=subprocess.run([host.gradlew(g),'--console=plain','-Dorg.gradle.jvmargs=-Xmx1g -XX:MaxMetaspaceSize=1g','build'],cwd=g,capture_output=True,text=True); t1=time.time(); L=subprocess.run([X.B,'build'],cwd=b,env=dict(os.environ,BLOODLE_HOME=S+'/home'),capture_output=True,text=True); t2=time.time(); bad=[]
        if G.returncode or L.returncode: bad.append(f'exit {G.returncode}/{L.returncode} {(G.stdout+G.stderr)[-300:]} {(L.stdout+L.stderr)[-1200:]}')
        if alone is not None and ('using Gradle' in L.stderr)==alone: bad.append('ran '+('in Gradle' if alone else 'alone')+L.stderr[:300])
        p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+X.jars(g,b)
        if X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
        if of:
            ran=[sorted((c.get('classname'),c.get('name').replace('()',''),len(c)) for f in glob.glob(d+'/build/test-results/integrationTest/*.xml') for c in T.parse(f).getroot().iter('testcase')) for d in (g,b)]
            if ran[0]!=ran[1] or len(ran[1])!=2: bad.append(ran)
        out.append(' '.join(map(str,['DIFF' if bad else 'OK  ',f'{name} {label:26}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*bad])))
    java=['src/main/java/A.java'] if name=='lombok' else []
    line=('public class','/* */ public class',*java) if java else ('fun ','/* */ fun ')
    step('first build',alone=None); step('no change'); step('no change again'); step('annotated class changes',(o,n,*java)); step('one line',line)
    if name=='house':
        step('the plugin changes',('"house.txt"), getProject().getName());','"house.txt"), getProject().getName()); java.nio.file.Files.writeString(getOut().get().getAsFile().toPath().resolve("more.txt"), "x");','house/src/main/java/acme/Info.java'),alone=False)
        step('then one line',('fun ','/* */ fun '))
    return out
if __name__=='__main__':
    import errorprone,forks; pool=ThreadPoolExecutor(int(os.environ.get('CHECK_POOL','3'))); last=[] if only else [pool.submit(errorprone.check),pool.submit(forks.check)]
    for r in pool.map(one,only or C): print('\n'.join(r),flush=True)
    for l in last: l.result()
