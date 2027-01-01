# Edits a Spring Boot project and compares every step with Gradle, then starts it. Usage: python3 checks/spring_edits.py WORKDIR
import glob,hashlib,os,re,shutil,subprocess,sys,time,urllib.request
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
S,B=X.S,X.B; files,_=X.CASES['multi']; g,b=S+'/se-g',S+'/se-b'; X.put(g,files); X.put(b,files); W=host.gradlew(S+'/sp-multi-w')
E=dict(os.environ,BLOODLE_HOME=S+'/home')
def step(name,edit=None,args=('build',)):
    if edit:
        f,o,n=edit
        for d in g,b: p=f'{d}/{f}'; t=open(p).read(); assert o in t; open(p,'w').write(t.replace(o,n))
    t=time.time(); G=subprocess.run([W,'--console=plain',*args],cwd=g,capture_output=True,text=True); t1=time.time()
    L=subprocess.run([B,'--no-fallback',*args],cwd=b,env=E,capture_output=True,text=True); t2=time.time()
    bad=[]
    if G.returncode!=L.returncode: bad.append(f'exit {G.returncode}/{L.returncode} {(G.stdout+G.stderr)[-500:]} {(L.stdout+L.stderr)[-500:]}')
    if not G.returncode:
        p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+X.jars(g,b)
    if X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
    print('DIFF' if bad else 'OK  ',f'{name:34}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*bad,flush=True)
if not os.path.exists(W): sys.exit('run checks/spring.py WORKDIR multi first')
step('clean build'); step('no change')
step('one line in the web module',('web/src/main/kotlin/Web.kt','"y"','"z"'))
step('test follows',('web/src/test/kotlin/WebTest.kt','x,y','x,z'))
step('one line in the library',('core/src/main/kotlin/Item.kt','Joiner.on(",")','Joiner.on(","   ).skipNulls()'))
step('catalog: library version',('gradle/libs.versions.toml','33.4.0-jre','33.3.1-jre'))
step('gradle.properties',('gradle.properties','release=7','release=8'))
step('serialized class changes',('core/src/main/kotlin/Item.kt','val tags: List<String>)','val tags: List<String>, val n: Int = 1)'))
step('-P on the command line',None,('assemble','-Prelease=99'))
port='18473'; p=subprocess.Popen([B,'--no-fallback','bootRun'],cwd=b,env=dict(E,SERVER_PORT=port),stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,start_new_session=True)
got=''
for _ in range(60):
    try: got=urllib.request.urlopen(f'http://127.0.0.1:{port}/item',timeout=2).read().decode(); break
    except OSError: time.sleep(.5)
host.stop(p)
print('OK  ' if got=='x,z' else 'DIFF','bootRun answers',repr(got))
j=[f for f in os.listdir(b+'/web/build/libs') if f.endswith('99.jar')][0]
p=subprocess.Popen([os.environ['JAVA_HOME']+'/bin/java','-jar',b+'/web/build/libs/'+j],env=dict(E,SERVER_PORT=port),stdout=subprocess.DEVNULL); got=''
for _ in range(60):
    try: got=urllib.request.urlopen(f'http://127.0.0.1:{port}/item',timeout=2).read().decode(); break
    except OSError: time.sleep(.5)
p.terminate(); p.wait(20); print('OK  ' if got=='x,z' else 'DIFF','java -jar answers',repr(got))
# Spring's AOT processing, which the native image plugin asks for: bloodle runs `processAot` and `processTestAot` itself.
files,_=X.CASES['java3']; files=dict(files); g,b=S+'/se-aot-g',S+'/se-aot-b'
files['build.gradle']=files['build.gradle'].replace("id 'java'\n","id 'java'\n\tid 'org.graalvm.buildtools.native' version '1.1.20'\n")
X.put(g,files); X.put(b,files)
for d in g,b: shutil.copytree(S+'/sp-multi-w',d,dirs_exist_ok=True)
W=host.gradlew(S+'/sp-multi-w')
# Spring names an inner bean after an object's address.
def generated(d): return {os.path.relpath(f,d):hashlib.sha1(re.sub(rb'\(inner bean\)#[0-9a-f]+',b'(inner bean)',open(f,'rb').read())).hexdigest() for f in glob.glob(d+'/build/generated/aot*/**/*',recursive=True) if os.path.isfile(f)}
def ran():
    """When bloodle last did each of the two itself, by name: it writes this down only then."""
    return {os.path.basename(f):os.stat(f).st_mtime_ns for f in glob.glob(b+'/build/bloodle/aot-*.state')}
def aot(name,did=None,edit=None,code=0):
    """`did`: how many of the two bloodle is to do itself this time."""
    if edit:
        f,o,n=edit
        for d in g,b:
            p=f'{d}/{f}'; t=open(p).read() if os.path.exists(p) else ''; assert o in t; os.makedirs(os.path.dirname(p),exist_ok=True); open(p,'w').write(t.replace(o,n) if o else n)
    before=ran(); args=['--console=plain','test','processAot']
    G=subprocess.run([W,*args],cwd=g,capture_output=True,text=True); L=subprocess.run([B,*args],cwd=b,env=E,capture_output=True,text=True)
    bad=[]
    if (G.returncode!=0)!=(code!=0) or (L.returncode!=0)!=(code!=0): bad.append(f'exit {G.returncode}/{L.returncode} {(G.stdout+G.stderr)[-700:]} {(L.stdout+L.stderr)[-700:]}')
    if not code:
        p,q=generated(g),generated(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)][:8]
        if not p: bad.append('nothing generated')
        if X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
    done=sum(v!=before.get(k) for k,v in ran().items())
    if did is not None and done!=did: bad.append(f'bloodle did {done} of them, not {did}: {(L.stdout+L.stderr)[-900:]}')
    print('DIFF' if bad else 'OK  ',f'{name:34}',*bad,flush=True)
APP='src/main/java/com/ex/DemoApplication.java'
aot('AOT, described by Gradle')
aot('AOT, one line',edit=(APP,'"hi "','"ho "'),code=1)
aot('AOT, the line back',edit=(APP,'"ho "','"hi "'),did=2)
aot('AOT, a new bean',did=2,edit=('src/main/java/com/ex/Extra.java','','package com.ex;\n@org.springframework.stereotype.Component public class Extra { }\n'))
aot('AOT, nothing changed',did=0)
for d in g,b: os.remove(sorted(glob.glob(d+'/build/generated/aotTestSources/**/*.java',recursive=True))[0])
aot('AOT, a generated file deleted',did=1)
aot('AOT, no AOT for this bean',edit=('src/main/java/com/ex/Extra.java','','package com.ex;\n@org.springframework.stereotype.Component public class Extra implements org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor {\n  public void postProcessBeanDefinitionRegistry(org.springframework.beans.factory.support.BeanDefinitionRegistry r) { r.registerBeanDefinition("made", new org.springframework.beans.factory.support.RootBeanDefinition(String.class, () -> "x")); }\n}\n'),code=1)
for d in g,b: os.remove(d+'/src/main/java/com/ex/Extra.java')
aot('AOT, an action of its own',did=1,edit=('build.gradle',"tasks.named('test') {","tasks.named('processTestAot') { doFirst { println 'first' } }\n\ntasks.named('test') {"))
# JaCoCo on JDK 21: the tests still get a class archive, with the results and the coverage Gradle has.
files,_=X.CASES['java3']; files=dict(files); g,b=S+'/se-cds-g',S+'/se-cds-b'
files['build.gradle']=files['build.gradle'].replace("id 'java'\n","id 'java'\n\tid 'jacoco'\n")+"\ntasks.named('jacocoTestReport') { reports { xml.required = true } }\n"
# Says whether its JVM was given a class archive.
files['src/test/java/com/ex/JvmTest.java']='package com.ex;\nimport org.junit.jupiter.api.Test;\nclass JvmTest {\n  @Test void says() throws Exception { java.nio.file.Files.writeString(java.nio.file.Path.of("build/jvm.txt"), java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments().toString()); }\n}\n'
X.put(g,files); X.put(b,files)
for d in g,b: shutil.copytree(S+'/sp-multi-w',d,dirs_exist_ok=True)
W=host.gradlew(S+'/sp-multi-w'); args=['--console=plain','test','jacocoTestReport']
def covered(d): return re.sub(r'<sessioninfo[^>]*/>','',open(d+'/build/reports/jacoco/test/jacocoTestReport.xml').read())
def edited(o,n):
    for d in g,b: p=d+'/src/test/java/com/ex/JvmTest.java'; t=open(p).read(); assert o in t; open(p,'w').write(t.replace(o,n))
    return subprocess.run([B,*args],cwd=b,env=E,capture_output=True,text=True)
# Gradle's first; then a JVM started without an archive notes its classes, and the archive is made a few seconds later.
subprocess.run([B,*args],cwd=b,env=E,capture_output=True)
subprocess.run([B,'--stop'],env=E,capture_output=True); edited('void says()','void said()'); time.sleep(20); subprocess.run([B,'--stop'],env=E,capture_output=True)
L=edited('void said()','void tells()'); G=subprocess.run([W,*args],cwd=g,capture_output=True,text=True)
bad=[]
if G.returncode or L.returncode: bad.append((G.stdout+G.stderr)[-700:]+(L.stdout+L.stderr)[-700:])
else:
    if X.tests(g)!=X.tests(b) or not X.tests(g): bad.append((X.tests(g),X.tests(b)))
    if covered(g)!=covered(b): bad.append('coverage differs')
    if 'SharedArchiveFile' not in open(b+'/build/jvm.txt').read(): bad.append('no class archive: '+open(b+'/build/jvm.txt').read()[:600])
print('DIFF' if bad else 'OK  ',f'{"JaCoCo, tests with a class archive":34}',*bad,flush=True)
