# `test --affected`: which test classes run after each kind of edit, and that `test` alone still runs them all.
# Usage: python3 checks/affected.py WORKDIR, after checks/spring.py WORKDIR java3. checks/sets.py runs it too.
import glob,os,shutil,subprocess,sys
if __name__=='__main__': sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
import spring as X,host
S=X.S; D=S+'/affected'; OK=True; M='src/main/java/p/'; T='src/test/java/p/'
def test(name,body,more=''): return 'package p; import org.junit.jupiter.api.*; import org.junit.jupiter.params.*; import org.junit.jupiter.params.provider.*;\nclass %s { %s @Test void t() throws Exception { System.out.println("ran %s"); %s } }\n'%(name,more,name,body)
F={'settings.gradle':"rootProject.name = 'affected'\ninclude 'lib'\n",
'lib/build.gradle':"plugins { id 'java-library' }\n",'lib/src/main/java/l/Lib.java':'package l; public class Lib { public static int n() { return 1; } }\n',
'build.gradle':"""plugins { id 'java' }
repositories { mavenCentral() }
dependencies { implementation project(':lib'); testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }
test { useJUnitPlatform() }
""",
M+'A.java':'package p; public class A { public int n() { return new Deep().n(); } }\n',M+'Deep.java':'package p; class Deep { int n() { return 1; } }\n',
M+'B.java':'package p; public class B { public int n() { return 1; } }\n',M+'Alone.java':'package p; public class Alone { }\n',
M+'Port.java':'package p; public interface Port { int n(); }\n',M+'Service.java':'package p; public class Service implements Port { public int n() { return 1; } }\n',
T+'ATest.java':test('ATest','Assertions.assertTrue(new A().n() > 0);'),T+'BTest.java':test('BTest','Assertions.assertTrue(new B().n() > 0);'),
T+'LibTest.java':test('LibTest','Assertions.assertTrue(l.Lib.n() > 0);'),
T+'NameTest.java':test('NameTest','Class.forName("p." + "Al" + "one".trim());'),
T+'NestedTest.java':test('NestedTest','','@Nested class In { @Test void u() { new B().n(); } }'),
T+'Source.java':'package p; class Source { static java.util.stream.Stream<Integer> all() { return java.util.stream.Stream.of(1); } }\n',
T+'SourceTest.java':test('SourceTest','','@ParameterizedTest @MethodSource("p.Source#all") void u(int i) { }')}
ALL={'A','B','Lib','Name','Nested','Source'}
def change(f,a,b):
    t=open(f'{D}/{f}').read(); assert a in t,(f,a); open(f'{D}/{f}','w').write(t.replace(a,b,1))
def add(f,text): os.makedirs(os.path.dirname(f'{D}/{f}'),exist_ok=True); open(f'{D}/{f}','w').write(text)
def step(label,want,args=('--affected',),code=0,native=True):
    global OK
    # Reports carry what their class printed, the kept ones too: what ran shows by their dates.
    seen=lambda: {os.path.basename(f)[7:-4].split('$')[0]:os.stat(f).st_mtime_ns for f in glob.glob(D+'/build/test-results/test/*.xml') if '$' not in f}
    old=seen(); r=subprocess.run([X.B,':test',*args],cwd=D,env=dict(os.environ,BLOODLE_HOME=S+'/home'),capture_output=True,text=True,timeout=240); new=seen(); out=r.stdout+r.stderr; bad=[]
    ran={k[:-4] for k in new if new[k]!=old.get(k)}
    if want is not None and ran!=want: bad.append(f'ran {sorted(ran)}, not {sorted(want)}')
    if {k[:-4] for k in new}!=ALL: bad.append(f'reports of {sorted(new)}')
    if r.returncode!=code or (native and 'using Gradle' in out): bad.append(f'exit {r.returncode}: {out[-1500:]}')
    OK=OK and not bad; print('DIFF' if bad else 'OK  ',f'affected: {label}',*bad,flush=True)
def main():
    shutil.rmtree(D,ignore_errors=True); X.put(D,F); shutil.copytree(S+'/sp-java3-w',D,dirs_exist_ok=True)
    step('first run',ALL,native=False); step('again, natively',None); step('nothing changed',set())
    change(M+'Deep.java','return 1','return 2'); step('two classes away',{'A','Name'})
    change(M+'B.java','return 1','return 2'); step('used by a nested class too',{'B','Nested','Name'})
    change(M+'Alone.java','{ }','{ int x; }'); step('loaded by name only',{'Name'})
    change('lib/src/main/java/l/Lib.java','return 1','return 2'); step('another module',{'Lib','Name'})
    change(T+'Source.java','of(1)','of(1, 2)'); step('named in an annotation',{'Source','Name'})
    change(T+'ATest.java','> 0','> 5'); step('a test fails',{'A','Name'},code=1)
    step('it runs again though nothing changed',{'A'},code=1)
    change(T+'ATest.java','> 5','> 0'); step('put right',{'A','Name'})
    add('src/main/resources/r.txt','1'); step('a resource',ALL)
    # Nothing calls Service, a resource names it: every test may meet it.
    add('src/main/resources/META-INF/services/p.Port','p.Service\n'); step('a service',ALL)
    change(M+'Service.java','return 1','return 2'); step('what the resource names',ALL)
    change(M+'B.java','return 2','return 3'); step('test alone',ALL,())
    step('after test alone, nothing changed',set())
    change(M+'B.java','return 3','return 4'); step('an edit again',{'B','Nested','Name'})
    step('--rerun-tasks',ALL,('--affected','--rerun-tasks'))
    spring(); return OK
# Spring Boot: every main class is edited in turn, and each test class that initializes it when run alone (as the JVM itself says)
# has to run again. LEFT is how many of the others may run for nothing at most: the option would be of no use if all did.
I='import org.springframework.stereotype.*; import org.springframework.context.annotation.*; import org.springframework.web.bind.annotation.*; import org.springframework.context.event.*; import jakarta.persistence.*;\n'
def main_class(name,head,body='',more=''): return f'package p; {I}{head} {{ {more} int edit() {{ return 1; }} {body} }}\n'
SPRING={
'App':('@org.springframework.boot.autoconfigure.SpringBootApplication public class App','public static void main(String[] a) { org.springframework.boot.SpringApplication.run(App.class, a); }'),
'Book':('@Entity @EntityListeners(Listener.class) public class Book','public String title = "a"; public Isbn isbn = new Isbn();','@Id public Long id;'),
'Isbn':('public class Isbn','public String text = "1";'),
'IsbnConverter':('@Converter(autoApply = true) public class IsbnConverter implements AttributeConverter<Isbn, String>','public String convertToDatabaseColumn(Isbn i) { return i.text; } public Isbn convertToEntityAttribute(String s) { Isbn i = new Isbn(); i.text = s; return i; }'),
'Listener':('public class Listener','@PrePersist void before(Object o) { new Heard().edit(); }'),'Heard':'class Heard',
'BooksExtraImpl':('class BooksExtraImpl implements BooksExtra','public int extra() { return 1; }'),
'Prices':('@Service class PriceList implements Prices','public int price() { return new Tax().edit(); }'),'Tax':'class Tax',
'BookController':('@RestController class BookController','@GetMapping("/book") String book() { return "b" + prices.price(); }','@org.springframework.beans.factory.annotation.Autowired Prices prices;'),
'HelloController':('@RestController class HelloController','@GetMapping("/hello") String hello() { return new Words().say(); }'),'Words':('class Words','String say() { return "hi"; }'),
'Advice':('@RestControllerAdvice class Advice','@ExceptionHandler(IllegalStateException.class) String no() { return "no"; }'),
'OnFlag':('class OnFlag implements Condition','public boolean matches(ConditionContext c, org.springframework.core.type.AnnotatedTypeMetadata m) { return false; }'),
'Flagged':'@Component @Conditional(OnFlag.class) class Flagged',
'Picks':('class Picks implements ImportSelector','public String[] selectImports(org.springframework.core.type.AnnotationMetadata m) { return new String[] { "p.Pic" + "ked" }; }'),'Picked':'class Picked','Setup':'@Configuration @Import(Picks.class) class Setup',
'Started':('@Component class Started','@EventListener void on(org.springframework.boot.context.event.ApplicationReadyEvent e) { new Heard2().edit(); }'),'Heard2':'class Heard2',
'Early':('public class Early implements org.springframework.boot.env.EnvironmentPostProcessor','public void postProcessEnvironment(org.springframework.core.env.ConfigurableEnvironment e, org.springframework.boot.SpringApplication a) { }'),
'Plain':('public class Plain','static int twice(int n) { return 2 * n; }'),'Unused':'class Unused'}
G={'settings.gradle':"rootProject.name = 'affected-spring'\n",'build.gradle':"""plugins { id 'java'; id 'org.springframework.boot' version '3.4.1'; id 'io.spring.dependency-management' version '1.1.7' }
repositories { mavenCentral() }
dependencies { implementation 'org.springframework.boot:spring-boot-starter-web'; implementation 'org.springframework.boot:spring-boot-starter-data-jpa'; runtimeOnly 'com.h2database:h2'; testImplementation 'org.springframework.boot:spring-boot-starter-test'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }
test { useJUnitPlatform() }
""",'src/main/resources/META-INF/spring.factories':'org.springframework.boot.env.EnvironmentPostProcessor=p.Early\n',
M+'BooksExtra.java':'package p; interface BooksExtra { int extra(); }\n',M+'Books.java':'package p; public interface Books extends org.springframework.data.jpa.repository.JpaRepository<Book, Long>, BooksExtra { }\n'}
for n,x in SPRING.items(): G[M+n+'.java']=main_class(n,*((x,) if isinstance(x,str) else x))
G[M+'Prices.java']=G[M+'Prices.java'].replace('@Service class','interface Prices { int price(); }\n@Service class')
W='import org.springframework.boot.test.context.*; import org.springframework.boot.test.autoconfigure.web.servlet.*; import org.springframework.boot.test.autoconfigure.orm.jpa.*; import org.springframework.test.web.servlet.*; import org.springframework.beans.factory.annotation.*; import org.springframework.test.context.bean.override.mockito.*; import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;\n'
def spring_test(name,head,body,more=''): return f'package p; import org.junit.jupiter.api.*; {W}{head} class {name} {{ {more} @Test void t() throws Exception {{ {body} }} }}\n'
G.update({T+n+'.java':spring_test(n,*x) for n,x in {
'FullTest':('@SpringBootTest','Assertions.assertEquals(1, books.extra()); Book b = new Book(); b.id = 1L; books.saveAndFlush(b);','@Autowired Books books;'),
'FullAgainTest':('@SpringBootTest','Assertions.assertEquals(1, prices.price());','@Autowired Prices prices;'),
'HelloSliceTest':('@WebMvcTest(HelloController.class)','mvc.perform(get("/hello"));','@Autowired MockMvc mvc;'),
'BookSliceTest':('@WebMvcTest(BookController.class)','mvc.perform(get("/book"));','@Autowired MockMvc mvc; @MockitoBean Prices prices;'),
'JpaSliceTest':('@DataJpaTest','Book b = new Book(); b.id = 2L; books.saveAndFlush(b);','@Autowired Books books;'),
'PlainTest':('','Assertions.assertEquals(4, Plain.twice(2));')}.items()})
def spring():
    global OK,D
    import re,time
    D=S+'/affected-spring'; shutil.rmtree(D,ignore_errors=True); X.put(D,G); shutil.copytree(S+'/sp-java3-w',D,dirs_exist_ok=True); E=dict(os.environ,BLOODLE_HOME=S+'/home')
    seen=lambda: {os.path.basename(f)[7:-4]:os.stat(f).st_mtime_ns for f in glob.glob(D+'/build/test-results/test/*.xml')}
    def go(*args,**env):
        old=seen(); r=subprocess.run([X.B,'test',*args],cwd=D,env=dict(E,**env),capture_output=True,text=True,timeout=240); new=seen()
        return {k for k in new if new[k]!=old.get(k)},r
    names={n[len(T):-5] for n in G if n.startswith(T)}; bad=[]
    _,r=go(); r=r if r.returncode else go('--rerun-tasks')[1]
    if r.returncode or 'using Gradle' in r.stderr: bad.append((r.stdout+r.stderr)[-1500:])
    # What each test class starts, run alone. A name of its own, or the JVM kept from the run before is taken, whose file is gone.
    uses={}
    for n in names:
        for f in glob.glob(S+'/init-*.log'):
            try: os.remove(f)
            except OSError: pass  # still open by a JVM kept from the run before; its name is not this class's
        go('--tests',n,JAVA_TOOL_OPTIONS=f'-Xlog:class+init=info:file={S}/init-{n}-%p.log::filecount=0')
        for f in glob.glob(f'{S}/init-{n}-*.log'):
            for c in re.findall(r"nitializing '(p/[^'$]+)",open(f,errors='replace').read()): uses.setdefault(c[2:],set()).add(n)
    if len(uses)<len(SPRING): bad.append(f'only {sorted(uses)} seen to start')
    ran,_=go('--affected','--rerun-tasks')
    if ran!=names: bad.append(f'ran {ran}')
    OK=OK and not bad; print('DIFF' if bad else 'OK  ','affected: Spring, every test',*bad,flush=True)
    extra=0
    for n in SPRING:
        c='PriceList' if n=='Prices' else n; change(M+n+'.java','int edit() { return 1; }','int edit() { return 1 + 0 * hashCode(); }'); ran,r=go('--affected'); missed=uses.get(c,set())-ran; extra+=len(ran-uses.get(c,set()))
        ok=not missed and not r.returncode; OK=OK and ok; print('OK  ' if ok else 'DIFF',f'affected: Spring, {n}: ran {len(ran)} of {len(names)}, {len(uses.get(c,set()))} needed',*([f'missed {missed}'] if missed else []),*([] if ok else [(r.stdout+r.stderr)[-1200:]]),flush=True)
    # What a scan sees, what beans are made from, and tests that start a context of their own.
    contexts=names-{'PlainTest'}
    def add(files):
        for f,t in files.items(): os.makedirs(os.path.dirname(f'{D}/{f}'),exist_ok=True); open(f'{D}/{f}','w').write(t)
    for n,edit,want in [('a new component',lambda:add({M+'Fresh.java':main_class('Fresh','@Component class Fresh')}),contexts),
        ('another annotation',lambda:change(M+'HelloController.java','"/hello"','{"/hello", "/hi"}'),contexts),
        ('a setting',lambda:add({'src/main/resources/application.properties':'a.b=1\n'}),names),
        ('a new test',lambda:add({T+'RunnerTest.java':spring_test('RunnerTest','','new org.springframework.boot.test.context.runner.ApplicationContextRunner().withUserConfiguration(Setup.class).run(c -> { });'),
            T+'MainTest.java':spring_test('MainTest','@WebMvcTest(HelloController.class)','if (Plain.twice(1) > 5) App.main(new String[0]);')}),{'RunnerTest','MainTest'}),
        ('those with a context of their own',lambda:change(M+'Unused.java','return 1 +','return 2 +'),{'RunnerTest','MainTest'}),
        ('nothing',lambda:None,set())]:
        edit(); ran,r=go('--affected'); ok=want<=ran and (n!='nothing' or not ran) and not r.returncode; OK=OK and ok
        print('OK  ' if ok else 'DIFF',f'affected: Spring, {n}: ran {len(ran)}',*([] if ok else [f'missed {want-ran}',(r.stdout+r.stderr)[-1200:]]),flush=True)
    few=extra<=LEFT; OK=OK and few; print('OK  ' if few else 'DIFF',f'affected: Spring, {extra} test classes ran for nothing in all')
LEFT=20
if __name__=='__main__': sys.exit(0 if main() else 1)
