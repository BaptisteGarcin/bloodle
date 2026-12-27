# Times the Spring Boot rows of the README, against Gradle 8.14.3. Usage: python3 checks/bench_spring.py WORKDIR [case...]
# WORKDIR is an existing scratch directory; JAVA_HOME must be a JDK 21. A case is 1 or 8 test contexts, each with a web server,
# JPA and H2, then `-jacoco` and `-aot` as wanted: `1`, `8`, `1-jacoco`, `8-aot`, `8-jacoco-aot`. Once set up, one context takes
# about a minute, eight contexts with AOT several. BENCH_REPS sets the edits per row, 3 if not given, and BENCH_BLOODLE
# another bloodle to time.
import os,shutil,statistics as st,subprocess,sys,time
import host
S=os.path.abspath(sys.argv[1]); H=os.path.dirname(os.path.dirname(os.path.abspath(__file__))); B=os.environ.get('BENCH_BLOODLE') or host.bloodle(H)
REPS=int(os.environ.get('BENCH_REPS','3')); HOME=S+'/bs-home'; env=dict(os.environ,BLOODLE_HOME=HOME)
CASES=['1','8','1-jacoco','8-jacoco','1-aot','8-aot']
def project(contexts,jacoco,aot):
    plugins="  id 'java'\n  id 'org.springframework.boot' version '3.4.1'\n  id 'io.spring.dependency-management' version '1.1.7'\n"
    if jacoco: plugins+="  id 'jacoco'\n"
    if aot: plugins+="  id 'org.graalvm.buildtools.native' version '0.10.4'\n"
    test="test {\n  useJUnitPlatform()\n"+("  finalizedBy jacocoTestReport\n" if jacoco else '')+"}\n"
    f={'settings.gradle':"rootProject.name = 'bench'\n",'build.gradle':f"""plugins {{
{plugins}}}
group = 'b'
java {{ toolchain {{ languageVersion = JavaLanguageVersion.of(21) }} }}
repositories {{ mavenCentral() }}
dependencies {{
  implementation 'org.springframework.boot:spring-boot-starter-web'
  implementation 'org.springframework.boot:spring-boot-starter-data-jpa'
  runtimeOnly 'com.h2database:h2'
  testImplementation 'org.springframework.boot:spring-boot-starter-test'
  testRuntimeOnly 'org.junit.platform:junit-platform-launcher'
}}
{test}""",
    'src/main/java/b/App.java':'package b;\n@org.springframework.boot.autoconfigure.SpringBootApplication\npublic class App { public static void main(String[] a) { org.springframework.boot.SpringApplication.run(App.class, a); } }\n',
    'src/main/java/b/Book.java':'package b;\nimport jakarta.persistence.*;\n@Entity public class Book { @Id @GeneratedValue public Long id; public String title; }\n',
    'src/main/java/b/Books.java':'package b;\npublic interface Books extends org.springframework.data.jpa.repository.JpaRepository<Book, Long> { }\n',
    'src/main/java/b/Greeter.java':'package b;\nimport org.springframework.web.bind.annotation.*;\n@RestController public class Greeter {\n  private final Books books;\n  Greeter(Books books) { this.books = books; }\n  @GetMapping("/hi") public String hi() { return "hi v0 " + books.count(); }\n}\n'}
    for i in range(contexts):
        f[f'src/test/java/b/C{i}Test.java']=f"""package b;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "bench.context={i}")
class C{i}Test {{
  @Autowired TestRestTemplate http;
  @Test void hi() {{ org.junit.jupiter.api.Assertions.assertTrue(http.getForObject("/hi", String.class).startsWith("hi")); }}
}}
"""
    return f
def setup(d,files):
    shutil.rmtree(d,ignore_errors=True)
    for n,t in files.items():
        os.makedirs(os.path.dirname(f'{d}/{n}'),exist_ok=True); open(f'{d}/{n}','w').write(t)
    shutil.copytree(H+'/fixtures/multi/gradle/wrapper',d+'/gradle/wrapper'); shutil.copy(host.gradlew(H+'/fixtures/multi'),d)
    w=d+'/gradle/wrapper/gradle-wrapper.properties'; t=open(w).read().replace('8.8-bin','8.14.3-bin'); open(w,'w').write(t)
def run(tool,d,*args):
    """The seconds of a command, and those of each task: the line of a task is written when it is over."""
    c=([host.gradlew(d)] if tool=='gradle' else [B])+['--console=plain',*args]
    start=last=time.time(); out=[]; tasks={}
    p=subprocess.Popen(c,cwd=d,env=env,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,errors='replace')
    for l in p.stdout:
        now=time.time(); out.append(l)
        if l.startswith('> Task '): tasks[l.split()[2]]=tasks.get(l.split()[2],0)+now-last; last=now
    if p.wait(): sys.exit(f'{tool} {" ".join(args)} failed in {d}:\n'+''.join(out)[-3000:])
    return time.time()-start,tasks
def drop_ready():
    """Ends the test JVMs this bench's bloodle keeps ready. Only Linux says whose a process is."""
    if not os.path.isdir('/proc'): return False
    for pid in filter(str.isdigit,os.listdir('/proc')):
        try: cmd=open(f'/proc/{pid}/cmdline','rb').read(); ours=f'BLOODLE_HOME={HOME}\0'.encode() in open(f'/proc/{pid}/environ','rb').read()
        except OSError: continue
        if ours and b'junit.jar' in cmd: os.kill(int(pid),9)
    return True
def median(x): return f'{st.median(x):6.2f}s'
def case(name):
    parts=name.split('-'); contexts=int(parts[0]); jacoco='jacoco' in parts; aot='aot' in parts
    d={t:f'{S}/bench-spring/{name}/{t}' for t in ('gradle','bloodle')}; n=[0]
    for t in d: setup(d[t],project(contexts,jacoco,aot))
    def edit(t):
        n[0]+=1; p=d[t]+'/src/main/java/b/Greeter.java'; s=open(p).read(); a=s.index('"hi v'); b=s.index(' "',a+1)
        open(p,'w').write(s[:a]+f'"hi v{n[0]}'+s[b:])
    print(f'case {name}: setting up',flush=True)
    for t in d:
        run(t,d[t],'test')
        for i in range(2): edit(t); run(t,d[t],'test')
    def series(label,before,tools=('gradle','bloodle')):
        times={t:[] for t in tools}; tasks={}
        for i in range(REPS):
            for t in (tools if i%2 else tools[::-1]):
                before(t); edit(t); s,k=run(t,d[t],'test'); times[t].append(s)
                if t=='bloodle':
                    for x,y in k.items(): tasks.setdefault(x,[]).append(y)
        print(f'{name:12} {label:40}'+''.join(f' {t} {median(times[t])}' for t in ('gradle','bloodle') if t in times),flush=True)
        return tasks
    def pause(t): time.sleep(5)
    tasks=series('one line',pause)
    print(f'{name:12} {"  bloodle, per task":40} '+', '.join(f'{x} {st.median(y):.1f}' for x,y in tasks.items() if st.median(y)>=.05),flush=True)
    series('one line, tests run again at once',lambda t:(edit(t),run(t,d[t],'test')))
    series('first edit after a Gradle build',lambda t:(edit(t),run('gradle',d[t],'test'),time.sleep(5)))
    if os.path.isdir("/proc"):
        series('one line, no test JVM ready',lambda t:(time.sleep(5),drop_ready() if t=='bloodle' else None))
    else: print(f'{name:12} no test JVM ready: not measured on this system',flush=True)
    subprocess.run([B,'--stop'],cwd=d['bloodle'],env=env,capture_output=True)
for c in sys.argv[2:] or CASES: case(c)
