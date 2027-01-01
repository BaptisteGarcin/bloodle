# Kapt against Gradle: MapStruct with Kotlin 2.1 and 2.4 in two modules, Dagger, and Spring Boot with MapStruct and its
# configuration processor. Compares stubs, generated sources, classes, resources and jars after each edit.
# One case has a module on another JDK, JDK_OTHER (22); one a module on JDK 17, whose processors run in a JVM kept from
# one build to the next, and a processor that counts in a static field: every run has to start from nothing.
# Usage: python3 checks/kapt.py WORKDIR [CASE...], after checks/spring.py WORKDIR java3
import glob,os,re,shutil,subprocess,sys,time
from concurrent.futures import ThreadPoolExecutor
only=sys.argv[2:]; sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
def build(kotlin,deps,extra='',plugins='',jdk='21',options='arg("mapstruct.suppressGeneratorTimestamp", "true")'):
    return 'plugins {\n  kotlin("jvm") version "'+kotlin+'"\n  kotlin("kapt") version "'+kotlin+'"\n'+plugins+'}\nrepositories { mavenCentral() }\nkotlin { jvmToolchain('+jdk+') }\nkapt { correctErrorTypes = true; arguments { '+options+' } }\ndependencies {\n'+deps+'\n  testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")\n  testRuntimeOnly("org.junit.platform:junit-platform-launcher")\n}\n'+extra+'tasks.test { useJUnitPlatform() }\n'
MAP='  implementation("org.mapstruct:mapstruct:1.6.3")\n  kapt("org.mapstruct:mapstruct-processor:1.6.3")\n'
KT='package a\nimport org.mapstruct.*\nimport org.mapstruct.factory.Mappers\n/** One. */\ndata class From(var x: Int = 0, var name: String = "")\ndata class To(var x: Int = 0, var name: String? = null)\n@Mapper interface Maps { fun to(a: From): To }\nfun map(a: From): To {\n    val by = Mappers.getMapper(Maps::class.java)\n    return by.to(a)\n}\n'
def two(kotlin,jdk='21'):
    return {'settings.gradle.kts':'rootProject.name = "k"\ninclude("lib", "app")\n','lib/build.gradle.kts':build(kotlin,MAP),'app/build.gradle.kts':build(kotlin,MAP+'  implementation(project(":lib"))\n',jdk=jdk),
     'lib/src/main/kotlin/a/A.kt':KT,'lib/src/main/java/a/J.java':'package a;\npublic class J { static From from(int x, String n) { From f = new From(); f.setX(x); f.setName(n); return f; } public static To of(int x) { return new MapsImpl().to(from(x, "j")); } }\n',
     'lib/src/test/kotlin/a/T.kt':'package a\nimport org.junit.jupiter.api.*\nimport org.mapstruct.*\n@Mapper interface Back { fun back(t: To): From }\nclass T { @Test fun t() { Assertions.assertEquals(3, map(From(3)).x); Assertions.assertEquals(4, BackImpl().back(J.of(4)).x) } }\n',
     'app/src/main/kotlin/b/B.kt':'package b\nimport a.*\nimport org.mapstruct.*\ndata class Seen(var x: Int = 0)\n@Mapper interface Sees { fun see(t: To): Seen }\nfun see(x: Int) = SeesImpl().see(map(From(x))).x\n',
     'app/src/test/kotlin/b/U.kt':'package b\nimport org.junit.jupiter.api.*\nclass U { @Test fun u() = Assertions.assertEquals(5, see(5)) }\n'}
def older(kotlin):
    F=two(kotlin)
    F['settings.gradle.kts']=F['settings.gradle.kts'].replace('"app"','"app", "count"')
    for m,jdk in ('lib','17'),('app','21'): F[m+'/build.gradle.kts']=build(kotlin,MAP+'  kapt(project(":count"))\n'+('  implementation(project(":lib"))\n' if m=='app' else ''),jdk=jdk)
    F['count/build.gradle.kts']='plugins { java }\ntasks.compileJava { options.release.set(17) }\n'
    F['count/src/main/resources/META-INF/services/javax.annotation.processing.Processor']='c.Count\n'
    F['count/src/main/java/c/Count.java']='''package c;
import java.util.Set;
import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.*;
@SupportedAnnotationTypes("org.mapstruct.Mapper")
public class Count extends AbstractProcessor {
    private static int count;
    @Override public SourceVersion getSupportedSourceVersion() { return SourceVersion.latestSupported(); }
    @Override public boolean process(Set<? extends TypeElement> wanted, RoundEnvironment round) {
        for (TypeElement a : wanted) for (Element e : round.getElementsAnnotatedWith(a)) {
            String name = e.getSimpleName() + "Count";
            try (var out = processingEnv.getFiler().createSourceFile("made." + name, e).openWriter()) {
                out.write("package made; public class " + name + " { public static final int N = " + ++count + "; }");
            } catch (java.io.IOException x) { throw new java.io.UncheckedIOException(x); }
        }
        return false;
    }
}
'''
    return F
def dagger(kotlin):
    return {'settings.gradle.kts':'rootProject.name = "d"\n','build.gradle.kts':build(kotlin,'  implementation("com.google.dagger:dagger:2.57.2")\n  kapt("com.google.dagger:dagger-compiler:2.57.2")\n',options='arg("dagger.formatGeneratedSource", "disabled")'),
     'src/main/kotlin/a/A.kt':'package a\nimport dagger.*\nimport javax.inject.*\nclass Pump @Inject constructor() { fun go(): Int {\n    return 7\n} }\nclass Maker @Inject constructor(val pump: Pump)\n@Module class Mod { @Provides fun name(): String = "x" }\n@Component(modules = [Mod::class]) interface Shop { fun maker(): Maker; fun name(): String }\nfun run() = DaggerShop.create().let { it.name() + it.maker().pump.go() }\n',
     'src/test/kotlin/a/T.kt':'package a\nimport org.junit.jupiter.api.*\nclass T { @Test fun t() = Assertions.assertTrue(run().startsWith("x")) }\n'}
def spring(kotlin,boot,web):
    return {'settings.gradle.kts':'rootProject.name = "s"\n','build.gradle.kts':build(kotlin,'  implementation("org.springframework.boot:'+web+'")\n  implementation("org.jetbrains.kotlin:kotlin-reflect")\n  testImplementation("org.springframework.boot:spring-boot-starter-test")\n'+MAP+'  kapt("org.springframework.boot:spring-boot-configuration-processor")\n',
      plugins='  kotlin("plugin.spring") version "'+kotlin+'"\n  id("org.springframework.boot") version "'+boot+'"\n  id("io.spring.dependency-management") version "1.1.7"\n',options='arg("mapstruct.defaultComponentModel", "spring"); arg("mapstruct.suppressGeneratorTimestamp", "true")'),
     'src/main/resources/application.properties':'shop.name=corner\n',
     'src/main/kotlin/a/A.kt':'package a\nimport org.mapstruct.*\nimport org.springframework.boot.autoconfigure.SpringBootApplication\nimport org.springframework.boot.context.properties.*\nimport org.springframework.boot.runApplication\nimport org.springframework.stereotype.Service\n/** Settings.\n * @property name of the shop */\n@ConfigurationProperties("shop") data class Shop(val name: String = "none", val size: Int = 3)\ndata class From(var x: Int = 0, var name: String = "")\ndata class To(var x: Int = 0, var name: String? = null)\n@Mapper interface Maps { fun to(a: From): To }\n@Service class Uses(val maps: Maps, val shop: Shop) { fun map(a: From): To {\n    val by = maps\n    return by.to(a)\n} }\n@SpringBootApplication @EnableConfigurationProperties(Shop::class) class App\nfun main(args: Array<String>) { runApplication<App>(*args) }\n',
     'src/test/kotlin/a/T.kt':'package a\nimport org.junit.jupiter.api.*\nimport org.springframework.beans.factory.annotation.Autowired\nimport org.springframework.boot.test.context.SpringBootTest\n@SpringBootTest class T(@Autowired val uses: Uses) { @Test fun t() { Assertions.assertEquals(3, uses.map(From(3)).x); Assertions.assertEquals("corner", uses.shop.name) } }\n'}
C={'2.1':two('2.1.0'),'2.4':two('2.4.21'),'2.4 jdks':two('2.4.21',os.environ.get('JDK_OTHER','22')),'2.4 older':older('2.4.21'),'dagger':dagger('2.1.0'),'spring3':spring('2.1.0','3.4.1','spring-boot-starter-web'),'spring4':spring('2.4.21','4.2.1','spring-boot-starter-webmvc')}
def made(d):
    o={}
    for p in 'generated/source/kapt','generated/source/kaptKotlin','tmp/kapt3/classes','tmp/kapt3/stubs':
        for f in glob.glob(f'{d}/**/build/{p}/**/*',recursive=True):
            # Kapt's own notes hold absolute paths. Gradle's incremental runs, unlike its full ones, show MapStruct another compiler name.
            if os.path.isfile(f) and not f.endswith('.kapt_metadata'): o[os.path.relpath(f,d)]=re.sub(rb'compiler: .*?, environment',b'',open(f,'rb').read())
    return o
def one(name):
    F=C[name]; S=X.S; g,b=f'{S}/ka-{name.replace(" ","-")}-g',f'{S}/ka-{name.replace(" ","-")}-b'; out=[]; m='lib/' if name[0]=='2' else ''; A=m+'src/main/kotlin/a/A.kt'; E=dict(os.environ,BLOODLE_HOME=S+'/home')
    for d in g,b: X.put(d,F); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    def edit(p,*pairs):
        for d in g,b:
            t=open(f'{d}/{p}').read()
            for o,n in pairs: assert o in t,(p,o); t=t.replace(o,n)
            open(f'{d}/{p}','w').write(t)
    def step(label,args=('build',),alone=True,code=0,kapt=None,says=''):
        time.sleep(1.5); t=time.time(); G=subprocess.run([host.gradlew(g),'--console=plain',*args],cwd=g,env=E,capture_output=True,text=True); t1=time.time(); L=subprocess.run([X.B,*args],cwd=b,env=E,capture_output=True,text=True); t2=time.time(); bad=[]
        for w,r in ('gradle',G),('bloodle',L):
            if r.returncode!=code: bad.append(f'\n{w}: exit {r.returncode}: {(r.stdout+r.stderr)[-500:]}')
            if says not in r.stdout+r.stderr: bad.append(f'{w} does not say {says}')
        if alone is not None and ('using Gradle' in L.stderr)==alone: bad.append('ran '+('in Gradle: ' if alone else 'alone')+L.stderr[:400])
        # `kapt`: whether processors had to run.
        ran=re.search(r'> Task :(lib:)?kaptKotlin\n',L.stdout) is not None
        if kapt is not None and ran!=kapt: bad.append('processors '+('ran' if ran else 'did not run'))
        if code==0:
            for p,q in (X.tree(g),X.tree(b)),(made(g),made(b)): bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
            bad+=X.jars(g,b)
            if not X.tests(g) and not m or X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
        out.append(' '.join(map(str,['DIFF' if bad else 'OK  ',f'{name:9}{label:26}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*bad])))
    step('first build',alone=None); step('nothing',kapt=False); step('nothing again',kapt=False)
    body=('return 7','return 6 + 1') if name=='dagger' else ('return by.to(a)','return by.to(a).also { it.x += 0 }')
    edit(A,body); step('a body',kapt=False); edit(A,('    '+body[1],'    // more\n\n    '+body[0])); step('a body, lines moved',kapt=False)
    if name=='dagger': edit(A,('class Maker @Inject constructor(val pump: Pump)','class Maker @Inject constructor(val pump: Pump, val name: String)'))
    else: edit(A,('data class From(var x: Int = 0, var name: String = ""','data class From(var x: Int = 0, var name: String = "", var y: Long = 1'),('var name: String? = null','var name: String? = null, var y: Long = 2'))
    step('a signature',kapt=True)
    more=m+'src/main/kotlin/a/More.kt'
    for d in g,b: open(f'{d}/{more}','w').write('package a\nimport javax.inject.*\n@Singleton class More @Inject constructor(val pump: Pump)\n' if name=='dagger' else 'package a\nimport org.mapstruct.*\n@Mapper interface More { fun from(a: To): From }\n')
    step('annotated class added',kapt=True)
    for d in g,b: os.remove(f'{d}/{more}')
    step('and removed',kapt=True)
    if m:
        for d in g,b: t=open(f'{d}/{m}src/main/java/a/J.java').read(); open(f'{d}/{m}src/main/java/a/J.java','w').write(t.replace('"j"','"k"'))
        step('a Java body',kapt=True)
    if name=='dagger': edit(A,('@Component(modules = [Mod::class])','@Component')); step('processor fails',alone=None,code=1,says='MissingBinding'); edit(A,('@Component ','@Component(modules = [Mod::class]) '))
    else: edit(A,('fun to(a: From): To','@Mapping(target = "nope", source = "x") fun to(a: From): To')); step('processor fails',alone=None,code=1,says='nope'); edit(A,('@Mapping(target = "nope", source = "x") ',''))
    step('and works again',alone=None)
    edit(m+'build.gradle.kts',('arguments { ','arguments { arg("dagger.fastInit", "enabled"); ' if name=='dagger' else 'arguments { arg("mapstruct.suppressGeneratorVersionInfoComment", "true"); ')); step('another option',alone=False)
    edit(A,(body[0],body[1])); step('a body after that',kapt=False); step('clean build',args=('clean','build'),alone=None); step('clean build again',args=('clean','build'),kapt=True)
    return out
if __name__=='__main__':
    bad=False
    for r in ThreadPoolExecutor(2).map(one,only or C): print('\n'.join(r),flush=True); bad|=any(l.startswith('DIFF') for l in r)
    sys.exit(bad)
