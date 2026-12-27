# Scripts bloodle must hand to Gradle rather than guess, and near misses it must read. Usage: python3 checks/refusals.py WORKDIR
import os,shutil,subprocess,sys
import host
S=sys.argv[1]; H=os.path.dirname(os.path.dirname(os.path.abspath(__file__))); B=host.bloodle(H)
P="plugins { id 'java' }\n"; BOOT="plugins { id 'java'; id 'org.springframework.boot' version '3.4.1'; id 'io.spring.dependency-management' version '1.1.7' }\nrepositories { mavenCentral() }\n"
NO={'source sets':P+"sourceSets { main { java { srcDirs = ['src'] } } }",'custom task':P+"tasks.register('hi') { doLast { println 'hi' } }\ncheck.dependsOn 'hi'",'loop':P+"for (x in ['a']) { dependencies { implementation x } }",
'each':P+"['a:b:1'].each { dependencies.add('implementation', it) }",'configurations.all':P+"configurations.all { resolutionStrategy.force 'a:b:1' }",'exclude all':P+"configurations { implementation { exclude group: 'x' } }",
'unknown method':P+"version = 'a'.toUpperCase().foo()",'unknown property':P+"version = nothingHere",'unknown plugin':"plugins { id 'com.acme.x' version '1' }",'build info':BOOT+"springBoot { buildInfo() }",
'layered jar':BOOT+"bootJar { layered { enabled = false } }",'boot with application':"plugins { id 'application'; id 'org.springframework.boot' version '3.4.1' }",'native image':"plugins { id 'java'; id 'org.graalvm.buildtools.native' version '0.10.4' }",
'doLast on jar':P+"jar { doLast { println 'x' } }",'exec':P+"version = 'git describe'.execute().text",'snapshot bom':BOOT+"dependencyManagement { imports { mavenBom 'a:b:1-SNAPSHOT' } }",
'buildscript':"buildscript { repositories { mavenCentral() } }\n"+P,'apply from':P+"apply from: 'x.gradle'",'def with closure':P+"def f = { 1 }",'function':P+"def v() { '1' }\nversion = v()",'reassigned variable':P+"def v = '1'\nv = '2'\nversion = v",'afterEvaluate':P+"afterEvaluate { version = '2' }"}
YES={'ternary':P+"version = project.hasProperty('x') ? '1' : '2'",'test logging':P+"test { useJUnitPlatform(); testLogging { events 'failed' } }",'nested template':P+"def a = [1]\n" if False else P+"def a = '1'\nversion = \"${a == '1' ? \"x-${a}\" : 'n'}\"",'elvis':P+"version = findProperty('x') ?: '1'",'sources jar':P+"java { withSourcesJar() }",'unused lazy task':P+"tasks.register('hi') { doLast { println 'hi' } }"}
def run(text):
    d=S+'/refuse'; shutil.rmtree(d,ignore_errors=True); os.makedirs(d); open(d+'/settings.gradle','w').write("rootProject.name = 'r'\n"); open(d+'/build.gradle','w').write(text+'\n')
    r=subprocess.run([B,'--no-fallback','assemble'],cwd=d,env=dict(os.environ,BLOODLE_HOME=S+'/home'),capture_output=True,text=True); return r.returncode,(r.stderr or r.stdout).strip().replace(d+'/','')[-140:]
for want,cases in((2,NO),(0,YES)):
    for n,t in cases.items(): c,m=run(t); print('OK  ' if c==want else 'DIFF',f'{n:22}',m if want else '',flush=True)
# A disabled jar that another module needs.
