# Compares bloodle with Gradle 8.14.3 on Spring Boot projects. Usage: python3 checks/spring.py WORKDIR [case...]
# WORKDIR is an existing scratch directory; JAVA_HOME must be a JDK 21.
import glob,hashlib,os,shutil,subprocess,sys,zipfile
import xml.etree.ElementTree as X
import host
from concurrent.futures import ThreadPoolExecutor
S=sys.argv[1]; H=os.path.dirname(os.path.dirname(os.path.abspath(__file__))); B=host.bloodle(H)
JAVA_APP='''package com.ex;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.web.bind.annotation.*;
@SpringBootApplication @RestController
public class DemoApplication {
  public static void main(String[] args) { SpringApplication.run(DemoApplication.class, args); }
  @GetMapping("/hi") public Greeting hi(@RequestParam String name) { return new Greeting("hi " + name); }
}
'''
JAVA_REST={'src/main/java/com/ex/Greeting.java':'package com.ex;\nimport lombok.Value;\n@Value public class Greeting { String text; }\n',
'src/main/resources/application.properties':'spring.application.name=demo\n',
'src/test/java/com/ex/DemoTests.java':'package com.ex;\nimport org.junit.jupiter.api.Test;\nimport org.springframework.boot.test.context.SpringBootTest;\nimport org.springframework.beans.factory.annotation.Autowired;\nimport static org.junit.jupiter.api.Assertions.*;\n@SpringBootTest class DemoTests {\n  @Autowired DemoApplication app;\n  @Test void loads() { assertEquals("hi x", app.hi("x").getText()); }\n}\n'}
KT_APP='''package com.ex
import jakarta.persistence.*
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.data.jpa.repository.JpaRepository
import org.springframework.stereotype.Service
@SpringBootApplication class DemoApplication
fun main(args: Array<String>) { runApplication<DemoApplication>(*args) }
@Entity class Person(@Id var id: Long, var name: String)
interface People : JpaRepository<Person, Long>
@Service class Greeter(private val people: People) { fun greet(id: Long) = "hi " + people.findById(id).get().name }
'''
KT_TEST='''package com.ex
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
@SpringBootTest class DemoTests(@Autowired val people: People, @Autowired val greeter: Greeter) {
  @Test fun `saves and greets`() { people.save(Person(1, "Ada")); assertEquals("hi Ada", greeter.greet(1)) }
}
'''
def java(version,web,test=''):
    return {'settings.gradle':"rootProject.name = 'demo'\n",'src/main/java/com/ex/DemoApplication.java':JAVA_APP,**JAVA_REST,'build.gradle':f'''plugins {{
	id 'java'
	id 'org.springframework.boot' version '{version}'
	id 'io.spring.dependency-management' version '1.1.7'
}}

group = 'com.ex'
version = '0.0.1-SNAPSHOT'

java {{
	toolchain {{
		languageVersion = JavaLanguageVersion.of(21)
	}}
}}

configurations {{
	compileOnly {{
		extendsFrom annotationProcessor
	}}
}}

repositories {{
	mavenCentral()
}}

dependencies {{
	implementation 'org.springframework.boot:spring-boot-starter-security'
	implementation 'org.springframework.boot:{web}'
	compileOnly 'org.projectlombok:lombok'
	developmentOnly 'org.springframework.boot:spring-boot-devtools'
	runtimeOnly 'org.postgresql:postgresql'
	annotationProcessor 'org.projectlombok:lombok'
	testImplementation 'org.springframework.boot:spring-boot-starter-test'
	testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
}}

tasks.named('test') {{
	useJUnitPlatform()
}}
'''}
def kotlin(boot,kt):
    return {'settings.gradle.kts':'rootProject.name = "demo"\n','src/main/kotlin/com/ex/DemoApplication.kt':KT_APP,'src/test/kotlin/com/ex/DemoTests.kt':KT_TEST,'src/main/resources/application.properties':'spring.application.name=demo\n','build.gradle.kts':f'''plugins {{
	kotlin("jvm") version "{kt}"
	kotlin("plugin.spring") version "{kt}"
	id("org.springframework.boot") version "{boot}"
	id("io.spring.dependency-management") version "1.1.7"
	kotlin("plugin.jpa") version "{kt}"
}}

group = "com.ex"
version = "0.0.1-SNAPSHOT"

java {{
	toolchain {{
		languageVersion = JavaLanguageVersion.of(21)
	}}
}}

repositories {{
	mavenCentral()
}}

dependencies {{
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.jetbrains.kotlin:kotlin-reflect")
	runtimeOnly("com.h2database:h2")
	testImplementation("org.springframework.boot:spring-boot-starter-test")
	testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}}

kotlin {{
	compilerOptions {{
		freeCompilerArgs.addAll("-Xjsr305=strict")
	}}
}}

allOpen {{
	annotation("jakarta.persistence.Entity")
	annotation("jakarta.persistence.MappedSuperclass")
	annotation("jakarta.persistence.Embeddable")
}}

tasks.withType<Test> {{
	useJUnitPlatform()
}}
'''}
# Several modules, a version catalog, variables, conditions, properties and a platform.
MULTI={'settings.gradle.kts':'rootProject.name = "shop"\ninclude("core", "web")\n','gradle.properties':'release=7\njunitVersion=5.11.3\n',
'gradle/libs.versions.toml':'''[versions]
kotlin = "2.1.0"
boot = "3.4.1"
jackson = "2.18.2"

[libraries]
boot-bom = { module = "org.springframework.boot:spring-boot-dependencies", version.ref = "boot" }
boot-web = { module = "org.springframework.boot:spring-boot-starter-web" }
boot-test = { module = "org.springframework.boot:spring-boot-starter-test" }
jackson-kotlin = { group = "com.fasterxml.jackson.module", name = "jackson-module-kotlin", version.ref = "jackson" }
guava = "com.google.guava:guava:33.4.0-jre"
lang3 = "org.apache.commons:commons-lang3:3.17.0"

[bundles]
utils = ["guava", "lang3"]

[plugins]
kotlin-jvm = { id = "org.jetbrains.kotlin.jvm", version.ref = "kotlin" }
kotlin-spring = { id = "org.jetbrains.kotlin.plugin.spring", version.ref = "kotlin" }
kotlin-serialization = { id = "org.jetbrains.kotlin.plugin.serialization", version.ref = "kotlin" }
boot = { id = "org.springframework.boot", version.ref = "boot" }
''','build.gradle.kts':'''plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.boot) apply false
}
val base = "1." + "2"
val release: String by project
extra["shared"] = "3.17.0"
allprojects {
    group = "com.shop"
    version = if (project.hasProperty("fancy")) "$base-fancy" else "$base.${release}"
    repositories { mavenCentral() }
}
''','core/build.gradle.kts':'''plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}
val junitVersion: String by project
kotlin { jvmToolchain(21) }
dependencies {
    api(libs.bundles.utils)
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation(platform("org.junit:junit-bom:$junitVersion"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    if (System.getenv("NOPE_NOT_SET") == "1") {
        implementation("does.not:exist:1")
    }
}
tasks.test {
    useJUnitPlatform()
    systemProperty("mode", "check")
    testLogging { events("passed") }
}
tasks.jar { manifest { attributes("Implementation-Title" to "core ${project.version}", "X-Long" to "abcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyzabcdefghijklmnopqrstuvwxyz") } }
''','core/src/main/kotlin/Item.kt':'package com.shop\nimport com.google.common.base.Joiner\nimport kotlinx.serialization.Serializable\nimport kotlinx.serialization.encodeToString\nimport kotlinx.serialization.json.Json\n@Serializable data class Item(val name: String, val tags: List<String>)\nfun Item.json(): String = Json.encodeToString(this)\nfun Item.line(): String = Joiner.on(",").join(tags)\n',
'core/src/test/kotlin/ItemTest.kt':'package com.shop\nimport org.junit.jupiter.api.Assertions.assertEquals\nimport org.junit.jupiter.api.Test\nclass ItemTest {\n  @Test fun json() = assertEquals("""{"name":"a","tags":["x"]}""", Item("a", listOf("x")).json())\n  @Test fun property() = assertEquals("check", System.getProperty("mode"))\n}\n',
'web/build.gradle.kts':'''plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.boot)
}
kotlin { jvmToolchain(21) }
dependencies {
    implementation(project(":core"))
    implementation(platform(libs.boot.bom))
    implementation(libs.boot.web)
    implementation(libs.jackson.kotlin)
    implementation("org.apache.commons:commons-lang3:${rootProject.extra["shared"]}")
    testImplementation(libs.boot.test)
}
springBoot { mainClass.set("com.shop.WebKt") }
tasks.named<Test>("test") { useJUnitPlatform() }
tasks.named<Jar>("jar") { enabled = false }
''','web/src/main/kotlin/Web.kt':'package com.shop\nimport org.springframework.boot.autoconfigure.SpringBootApplication\nimport org.springframework.boot.runApplication\nimport org.springframework.web.bind.annotation.*\n@SpringBootApplication class Web\n@RestController class Items { @GetMapping("/item") fun item() = Item("a", listOf("x", "y")).line() }\nfun main(args: Array<String>) { runApplication<Web>(*args) }\n',
'web/src/test/kotlin/WebTest.kt':'package com.shop\nimport org.junit.jupiter.api.Assertions.assertEquals\nimport org.junit.jupiter.api.Test\nimport org.springframework.beans.factory.annotation.Autowired\nimport org.springframework.boot.test.context.SpringBootTest\n@SpringBootTest class WebTest(@Autowired val items: Items) { @Test fun item() = assertEquals("x,y", items.item()) }\n'}
CASES={'java3':(java('3.4.1','spring-boot-starter-web'),['build']),'kotlin3':(kotlin('3.4.1','2.1.0'),['build']),'multi':(MULTI,['build','-Pfancy']),
'java4':(java('4.2.1','spring-boot-starter-webmvc'),['build']),'kotlin4':(kotlin('4.2.1','2.4.21'),['build'])}
def put(d,files):
    shutil.rmtree(d,ignore_errors=True)
    for p,t in files.items(): os.makedirs(os.path.dirname(f'{d}/{p}') or d,exist_ok=True); open(f'{d}/{p}','w').write(t)
def tree(d):
    o={}
    for f in glob.glob(d+'/**/build/classes/**/*',recursive=True)+glob.glob(d+'/**/build/resources/**/*',recursive=True):
        if os.path.isfile(f): o[os.path.relpath(f,d)]=hashlib.sha1(open(f,'rb').read()).hexdigest()
    return o
def tests(d): return sorted((c.get('classname'),c.get('name').replace('()',''),c.find('failure') is not None,c.find('skipped') is not None) for f in glob.glob(d+'/**/build/test-results/test/*.xml',recursive=True) for c in X.parse(f).getroot().iter('testcase'))
def jars(g,b):
    out=[]; names=lambda d:{os.path.relpath(p,d) for p in glob.glob(d+'/**/build/libs/*.jar',recursive=True)}
    if names(g)!=names(b): out.append(f'jars: only gradle {sorted(names(g)-names(b))} only bloodle {sorted(names(b)-names(g))}')
    for n in sorted(names(g)&names(b)):
        x,y=zipfile.ZipFile(f'{g}/{n}'),zipfile.ZipFile(f'{b}/{n}'); p,q=x.namelist(),y.namelist()
        if set(p)!=set(q): out.append(f'{n}: only gradle {sorted(set(p)-set(q))[:6]} only bloodle {sorted(set(q)-set(p))[:6]}')
        for e in p:
            # A module's own jar carries timestamps, so its content is compared as its own file.
            if e=='BOOT-INF/classpath.idx' and e in q and x.read(e)!=y.read(e) and sorted(x.read(e).splitlines())==sorted(y.read(e).splitlines()): print(f'     {n}: same libraries, other order'); continue
            if e in q and x.read(e)!=y.read(e) and not (e.startswith('BOOT-INF/lib/') and os.path.basename(e) in {os.path.basename(k) for k in names(g)}):
                out.append(f'{n}: {e} differs'+(f'\n--- gradle\n{x.read(e).decode()[:900]}\n--- bloodle\n{y.read(e).decode()[:900]}' if e.endswith(('.idx','.MF')) else ''))
    return out
def run(name):
    files,args=CASES[name]; g,b=f'{S}/sp-{name}-g',f'{S}/sp-{name}-b'; put(g,files); put(b,files)
    shutil.copytree(H+'/fixtures/multi/gradle/wrapper',S+f'/sp-{name}-w/gradle/wrapper',dirs_exist_ok=True); shutil.copy(host.gradlew(H+'/fixtures/multi'),S+f'/sp-{name}-w')
    w=S+f'/sp-{name}-w/gradle/wrapper/gradle-wrapper.properties'; t=open(w).read().replace('8.8-bin','8.14.3-bin'); open(w,'w').write(t)
    G=subprocess.run([host.gradlew(S+f'/sp-{name}-w'),'--console=plain',*args],cwd=g,capture_output=True,text=True)
    L=subprocess.run([B,'--no-fallback',*args],cwd=b,env=dict(os.environ,BLOODLE_HOME=S+'/home'),capture_output=True,text=True)
    p,q=tree(g),tree(b); d=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]; out=[]
    if G.returncode or L.returncode: out.append(f'exit {G.returncode}/{L.returncode}\nG: {(G.stdout+G.stderr)[-900:] if G.returncode else ""}\nB: {(L.stdout+L.stderr)[-1500:] if L.returncode else ""}')
    if d: out.append(f'classes differ: {d[:8]}')
    if tests(g)!=tests(b): out.append(f'tests {tests(g)} / {tests(b)}')
    out+=jars(g,b)
    return f'{"DIFF" if out else "OK  "} {name}: {len(p)} files, {len(tests(g))} tests\n'+''.join('   '+x+'\n' for x in out)
if __name__=='__main__':
    todo=sys.argv[2:] or list(CASES)
    with ThreadPoolExecutor(2) as pool:
        for r in pool.map(run,todo): print(r,end='',flush=True)
