# detekt, ktlint's faults, JaCoCo's limits and what tests print, against Gradle. Usage: python3 checks/lint.py WORKDIR, after checks/spring.py WORKDIR java3
import glob,os,re,shutil,subprocess,sys,time
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
F={'settings.gradle.kts':'rootProject.name = "l"\n','gradle.properties':'org.gradle.jvmargs=-Xmx1g\n','detekt.yml':'''build:
  maxIssues: 1
complexity:
  LongParameterList:
    functionThreshold: 4
style:
  MagicNumber:
    active: true
  UnusedPrivateMember:
    active: true
  ForbiddenMethodCall:
    active: true
    methods: ['kotlin.io.println']
''','build.gradle.kts':'''plugins { kotlin("jvm") version "2.0.21"; id("io.gitlab.arturbosch.detekt") version "1.23.8"; jacoco }
repositories { mavenCentral() }
dependencies { testImplementation("org.junit.jupiter:junit-jupiter:5.11.3"); testRuntimeOnly("org.junit.platform:junit-platform-launcher") }
tasks.test { useJUnitPlatform() }
detekt { buildUponDefaultConfig = true; config.setFrom("detekt.yml") }
tasks.jacocoTestCoverageVerification { dependsOn(tasks.test); violationRules { rule { limit { minimum = "0.6".toBigDecimal() } }; rule { element = "CLASS"; excludes = listOf("*.Skip*"); limit { counter = "METHOD"; value = "MISSEDCOUNT"; maximum = "1".toBigDecimal() } } } }
tasks.check { dependsOn("detektMain", tasks.jacocoTestCoverageVerification) }
''','src/main/kotlin/a/A.kt':'package a\n\nclass A {\n    fun f(x: Int): Int = x + 1\n}\n','src/main/kotlin/a/B.kt':'package a\n\nclass B {\n    fun g(x: Int): Int = x * 42\n}\n',
 'src/test/kotlin/a/ATest.kt':'''package a

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ATest {
    @Test
    fun f() {
        print("one ]]> <two> & \\u0001 é\\n")
        System.err.println("bad")
        assertEquals(2, A().f(1))
    }

    @Test
    fun g() = assertEquals(42, B().g(1))
}
'''}
A='src/main/kotlin/a/A.kt'; S=X.S; D={w:f'{S}/lint-{w}' for w in 'gb'}; OK=True
def report(d):
    """Every report but its date, with this folder's name taken out."""
    out={}
    for f in sorted(glob.glob(d+'/build/reports/detekt/*')): out[os.path.basename(f)]=re.sub(r'\d{4}-\d\d-\d\d \d\d:\d\d:\d\d( UTC)?','',host.without(open(f).read(),d))
    # Gradle takes the files in the order the disk gives them, bloodle by name.
    out={k:'\n'.join(sorted(l.rstrip(',') for l in t.splitlines())) for k,t in out.items()}
    return out
def said(d): return sorted((os.path.basename(f),r.findtext('system-out'),r.findtext('system-err')) for f in glob.glob(d+'/build/test-results/test/*.xml') for r in [ET.parse(f).getroot()])
def edit(p,a,b):
    for d in D.values(): t=open(f'{d}/{p}').read(); assert a in t,(p,a); open(f'{d}/{p}','w').write(t.replace(a,b,1))
def put(p,t):
    for d in D.values():
        f=f'{d}/{p}'
        if t is None: os.remove(f)
        else: os.makedirs(os.path.dirname(f),exist_ok=True); open(f,'w').write(t)
def marks(): return max([os.stat(f).st_mtime_ns for f in glob.glob(D['b']+'/.gradle/**/*',recursive=True)]+[0])
def step(label,args=('build','--continue'),code=0,alone=True,change=None,says=''):
    global OK
    if change: change()
    time.sleep(1.1); E=dict(os.environ,BLOODLE_HOME=S+'/home'); bad=[]
    def go(w): t=time.time(); r=subprocess.run([host.gradlew(D[w]),'--console=plain',*args] if w=='g' else [X.B,*args],cwd=D[w],env=E,capture_output=True,text=True,timeout=200); return r,time.time()-t
    before=marks(); got={w:go(w) for w in D}
    for w,(r,_) in got.items():
        if r.returncode!=code: bad.append(f'\n{w}: exit {r.returncode}: {(r.stdout+r.stderr)[-1500:]}')
        if says not in r.stdout+r.stderr: bad.append(f'{w} does not say {says}: {(r.stdout+r.stderr)[-900:]}')
    # Gradle leaves its marks in .gradle: without them bloodle did it all.
    if alone and marks()>before: bad.append('Gradle ran: '+got['b'][0].stderr[:300])
    p,q=report(D['g']),report(D['b']); bad+=[f'{k}: {p.get(k,"")[:300]} / {q.get(k,"")[:300]}' for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
    if said(D['g'])!=said(D['b']): bad.append((said(D['g']),said(D['b'])))
    if not all(os.path.exists(d+'/build/reports/tests/test/index.html') for d in D.values()): bad.append('no HTML report')
    OK=OK and not bad; print('DIFF' if bad else 'OK  ',f'{label:34}',' / '.join(f'{t:.1f}s' for _,t in got.values()),*bad,flush=True)
def main():
    for d in D.values(): X.put(d,F); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    step('first build',alone=False); step('no change')
    step('one line',change=lambda:edit(A,'x + 1','1 + x')); step('and again',change=lambda:edit(A,'1 + x','x + 1'))
    step('a finding too many',code=1,change=lambda:edit(A,'x + 1','x + 77 - 76'),says='MagicNumber')
    step('fixed',change=lambda:edit(A,'x + 77 - 76','x + 1'))
    step('one line after that',change=lambda:edit(A,'x + 1','1 + x'))
    step('a new file with faults',code=1,change=lambda:put('src/main/kotlin/a/C.kt','package a\n\nclass C {\n    private fun h(a: Int, b: Int, c: Int, d: Int) = a + b + c + d\n}\n'),says='LongParameterList')
    step('gone again',change=lambda:put('src/main/kotlin/a/C.kt',None))
    # Only seen with types.
    step('a forbidden call',code=1,alone=False,change=lambda:edit(A,'    fun f(x: Int): Int = 1 + x','    fun f(x: Int): Int {\n        println(x)\n        return 1 + x\n    }\n\n    fun k() = println(2)'),says='ForbiddenMethodCall')
    step('allowed by the settings',alone=False,change=lambda:edit('detekt.yml',"    active: true\n    methods: ['kotlin.io.println']","    active: false"))
    step('stricter settings',code=1,alone=False,change=lambda:edit('detekt.yml','maxIssues: 1','maxIssues: 0'),says='MagicNumber')
    step('and back',alone=False,change=lambda:edit('detekt.yml','maxIssues: 0','maxIssues: 1'))
    step('code no test runs',code=1,change=lambda:put('src/main/kotlin/a/U.kt','package a\n\nclass U {\n    fun a(x: Int) = x\n    fun b(x: Int) = x\n    fun c(x: Int) = x\n}\n'),says='Rule violated')
    step('left out of the limits',change=lambda:(put('src/main/kotlin/a/U.kt',None),put('src/main/kotlin/a/Skip.kt','package a\n\nclass Skip {\n    fun a(x: Int) = x\n}\n')))
    step('clean build, the first',('clean','build'),alone=False); step('clean build',('clean','build'))
    base='<?xml version="1.0" ?>\n<SmellBaseline>\n  <ManuallySuppressedIssues/>\n  <CurrentIssues>\n    <ID>MagicNumber:B.kt$B$42</ID>\n  </CurrentIssues>\n</SmellBaseline>\n'
    step('a baseline',alone=False,change=lambda:(put('base.xml',base),edit('build.gradle.kts','config.setFrom("detekt.yml")','config.setFrom("detekt.yml"); baseline = file("base.xml")')))
    step('a finding on top of it',change=lambda:edit(A,'1 + x','77 - 76 + x'),code=1,says='MagicNumber')
    step('gone',change=lambda:edit(A,'77 - 76 + x','1 + x'))
    step('one line with a baseline',change=lambda:edit(A,'1 + x','x + 1'))
    step('a shorter baseline',change=lambda:edit('base.xml','<ID>MagicNumber:B.kt$B$42</ID>',''),alone=False)
    step('no test folder yet, one line',change=lambda:edit(A,'x + 1','1 + x'))
    step('tests in a new folder',code=1,alone=False,change=lambda:put('src/test/java/a/T.kt','package a\n\nclass T {\n    fun p(a: Int, b: Int, c: Int, d: Int) = a + b + c + d\n    fun q(a: Int, b: Int, c: Int, d: Int) = a + b + c + d\n}\n'),says='LongParameterList')
    step('a fault less there',code=1,change=lambda:edit('src/test/java/a/T.kt','c: Int, d: Int) = a + b + c + d\n    fun q','c: Int) = a + b + c\n    fun q'),says='LongParameterList')
    step('and the other',alone=False,change=lambda:edit('src/test/java/a/T.kt','c: Int, d: Int) = a + b + c + d','c: Int) = a + b + c'))
    step('one line with that folder',change=lambda:edit(A,'1 + x','x + 1'))
    step('one fault more there',code=1,alone=False,change=lambda:edit('src/test/java/a/T.kt','fun q(a: Int, b: Int, c: Int) = a + b + c','fun q(a: Int, b: Int, c: Int, d: Int, e: Int) = a + b + c + d + e\n    fun r(a: Int, b: Int, c: Int, d: Int) = a + b + c + d'),says='LongParameterList')
# bloodle has JaCoCo instrument the build's packages only, its other modules' and the unnamed one too, and every class once a
# report reads a library's: the report has to be Gradle's either way.
C={'settings.gradle':"rootProject.name = 'c'\ninclude 'lib'\n",'lib/build.gradle':"plugins { id 'java-library' }\n",
'lib/src/main/java/l/Lib.java':'package l; public class Lib { public static int n(int x) { return x > 0 ? 1 : 2; } }\n',
'src/main/java/Bare.java':'public class Bare { public static int n(int x) { return x > 0 ? 3 : 4; } }\n',
'src/test/java/BareTest.java':'import org.junit.jupiter.api.*; class BareTest { @Test void t() { Assertions.assertEquals(4, l.Lib.n(1) + Bare.n(1)); new org.opentest4j.AssertionFailedError("x"); } }\n',
'build.gradle':"""plugins { id 'java'; id 'jacoco' }
repositories { mavenCentral() }
dependencies { implementation project(':lib'); testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }
test { useJUnitPlatform(); finalizedBy jacocoTestReport }
jacocoTestReport { reports { xml.required = true }; classDirectories.from(project(':lib').layout.buildDirectory.dir('classes/java/main')) }
"""}
def coverage():
    global OK
    d={w:f'{S}/lint-cover-{w}' for w in 'gb'}; E=dict(os.environ,BLOODLE_HOME=S+'/home')
    for x in d.values(): X.put(x,C); shutil.copytree(S+'/sp-java3-w',x,dirs_exist_ok=True)
    def put(p,a,b):
        for x in d.values(): t=open(f'{x}/{p}').read(); assert a in t,(p,a); open(f'{x}/{p}','w').write(t.replace(a,b,1))
    def step(label,change=None):
        global OK
        if change: change()
        time.sleep(1.1); got={w:subprocess.run([host.gradlew(d[w]),'--console=plain','test'] if w=='g' else [X.B,'test'],cwd=d[w],env=E,capture_output=True,text=True,timeout=200) for w in d}
        bad=[f'{w}: exit {r.returncode}: {(r.stdout+r.stderr)[-900:]}' for w,r in got.items() if r.returncode]
        p,q=(re.sub('<sessioninfo[^>]*>','',open(x+'/build/reports/jacoco/test/jacocoTestReport.xml').read()) for x in d.values())
        if p!=q: bad.append(f'reports differ: {[(a,b) for a,b in zip(p.split(">"),q.split(">")) if a!=b][:4]}')
        OK=OK and not bad; print('DIFF' if bad else 'OK  ',f'coverage: {label}',*bad,flush=True)
    def forks():
        for i in range(3):
            for x in d.values(): open(f'{x}/src/test/java/F{i}Test.java','w').write(f'import org.junit.jupiter.api.*; class F{i}Test {{ @Test void t() {{ Bare.n({i}); l.Lib.n({i}); }} }}\n')
        put('build.gradle','useJUnitPlatform();','useJUnitPlatform(); maxParallelForks = 3;')
    step('first build'); step('several JVMs',forks); step('an edit in another module',lambda:put('lib/src/main/java/l/Lib.java','1 : 2','5 - 4 : 2'))
    step('an edit in the unnamed package',lambda:put('src/main/java/Bare.java','3 : 4','6 - 3 : 4'))
    step("a report on a library's classes",lambda:put('build.gradle','classes/java/main\'))',"classes/java/main')); classDirectories.from(zipTree(configurations.testRuntimeClasspath.filter { it.name.startsWith('opentest4j') }.singleFile))"))
    step('and an edit with it',lambda:put('lib/src/main/java/l/Lib.java','5 - 4 : 2','1 : 2'))
# Naming the classes of a report that gathers modules resolves all they depend on. A build without the report does not do
# that, and neither may the description of one: this report leaves a file behind when it is asked for its classes.
G={'settings.gradle':"rootProject.name = 'g'\n",
'src/main/java/Bare.java':C['src/main/java/Bare.java'],
'src/test/java/BareTest.java':'import org.junit.jupiter.api.*; class BareTest { @Test void t() { Assertions.assertEquals(3, Bare.n(1)); } }\n',
'build.gradle':"""plugins { id 'java'; id 'jacoco'; id 'jacoco-report-aggregation' }
repositories { mavenCentral() }
dependencies { testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }
test { useJUnitPlatform() }
def asked = file('asked')
tasks.register('gathered', JacocoReport) { classDirectories.from({ asked.text = 'yes'; [] }) }
"""}
def gathering():
    global OK
    d=f'{S}/lint-gather'; X.put(d,G); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    r=subprocess.run([X.B,'test'],cwd=d,env=dict(os.environ,BLOODLE_HOME=S+'/home'),capture_output=True,text=True,timeout=300)
    bad=[f'exit {r.returncode}: {(r.stdout+r.stderr)[-900:]}'] if r.returncode else []
    if os.path.exists(d+'/asked'): bad.append('the report was asked for its classes')
    OK=OK and not bad; print('DIFF' if bad else 'OK  ','coverage: a report that gathers modules is left alone',*bad,flush=True)
# ktlint: a check with faults has its reports, its messages and its failure, then again once they are corrected.
def kt(name,body): return f'package a\n\nclass {name} {{\n    {body}\n}}\n'
K={'settings.gradle.kts':'rootProject.name = "k"\n','.editorconfig':'root = true\n\n[*.kt]\nktlint_code_style = intellij_idea\n',
'build.gradle.kts':'''import org.jlleitschuh.gradle.ktlint.reporter.ReporterType
plugins { kotlin("jvm") version "2.0.21"; id("org.jlleitschuh.gradle.ktlint") version "14.2.0" }
repositories { mavenCentral() }
ktlint { reporters { reporter(ReporterType.PLAIN); reporter(ReporterType.CHECKSTYLE); reporter(ReporterType.JSON); reporter(ReporterType.HTML) } }
''',
'src/main/kotlin/a/A.kt':kt('A','fun one(): Int = 1'),'src/main/kotlin/a/B.kt':kt('B','fun two(): Int = 2'),'src/test/kotlin/a/ATest.kt':'package a\n\nclass ATest\n'}
def ktlint():
    d={w:f'{S}/lint-kt-{w}' for w in 'gb'}; E=dict(os.environ,BLOODLE_HOME=S+'/home')
    for x in d.values(): X.put(x,K); shutil.copytree(S+'/sp-java3-w',x,dirs_exist_ok=True)
    def put(p,t):
        for x in d.values():
            if t is None: os.remove(f'{x}/{p}')
            else: os.makedirs(os.path.dirname(f'{x}/{p}'),exist_ok=True); open(f'{x}/{p}','w').write(t)
    # ktlint's HTML report lists the files in the order of a hash of their whole paths, so two folders need not agree, as
    # two copies that Gradle builds would not. The files' parts are compared whatever their order.
    def in_order(t):
        parts=re.findall(r'<h3>.*?</ul>\s*',t,re.S)
        return t.replace(''.join(parts),''.join(sorted(parts))) if parts else t
    def reports(x): return {os.path.relpath(f,x):in_order(host.without(open(f).read(),x)) for f in glob.glob(x+'/build/reports/ktlint/**/*',recursive=True) if os.path.isfile(f)}
    def said(r,x): return sorted(set(m.strip() for m in re.findall(r'^(?:e: |\s*> )?(\S*src\S+:\d+:\d+ .*|KtLint found .*|\s*- \S+)$',host.without(r.stdout+r.stderr,x),re.M)))
    def marked(): return max([os.stat(f).st_mtime_ns for f in glob.glob(d['b']+'/.gradle/**/*',recursive=True)]+[0])
    # Not the scripts: what a machine adds to them is not ktlint clean.
    TASKS=['ktlintMainSourceSetCheck','ktlintTestSourceSetCheck']
    def step(label,change=None,code=0,alone=True):
        global OK
        if change: change()
        time.sleep(1.1); before=marked()
        got={w:subprocess.run([host.gradlew(d[w]),'--console=plain',*TASKS] if w=='g' else [X.B,*TASKS],cwd=d[w],env=E,capture_output=True,text=True,timeout=300) for w in d}
        bad=[f'{w}: exit {r.returncode}: {(r.stdout+r.stderr)[-900:]}' for w,r in got.items() if r.returncode!=code]
        if alone and marked()>before: bad.append('Gradle ran: '+got['b'].stderr[:300])
        a,b=(said(got[w],d[w]) for w in 'gb')
        if a!=b: bad.append(f'messages: {a} / {b}')
        p,q=(reports(d[w]) for w in 'gb'); bad+=[f'{k}: {p.get(k,"")[-300:]} / {q.get(k,"")[-300:]}' for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
        OK=OK and not bad; print('DIFF' if bad else 'OK  ',f'ktlint: {label}',*bad,flush=True)
    A,B,T='src/main/kotlin/a/A.kt','src/main/kotlin/a/B.kt','src/test/kotlin/a/ATest.kt'
    step('first build',alone=False); step('one line',lambda:put(A,kt('A','fun one(): Int = 10')))
    step('a fault',lambda:put(A,kt('A','fun one( ): Int = 1')),code=1); step('nothing after it',code=1)
    step('several faults',lambda:put(A,kt('A','fun one( ) : Int=1')),code=1)
    step('in two files',lambda:put(B,kt('B','fun Two(): Int=2')),code=1)
    step('one corrected',lambda:put(A,kt('A','fun one(): Int = 1')),code=1)
    step('all corrected',lambda:put(B,kt('B','fun two(): Int = 2')))
    step('in the tests',lambda:put(T,'package a\n\nclass ATest{ }\n'),code=1); step('corrected',lambda:put(T,'package a\n\nclass ATest\n'))
    step('a new file with a fault',lambda:put('src/main/kotlin/a/C.kt','package a\n\nclass C{ }\n'),code=1)
    step('gone, with an edit',lambda:(put('src/main/kotlin/a/C.kt',None),put(A,kt('A','fun one(): Int = 12'))))
    base='<?xml version="1.0" encoding="utf-8"?>\n<baseline version="1.0">\n    <file name="src/main/kotlin/a/B.kt">\n        <error line="3" column="1" source="standard:filename" />\n        <error line="4" column="9" source="standard:function-naming" />\n    </file>\n</baseline>\n'
    step('other settings',lambda:(put('base.xml',base),put('build.gradle.kts',K['build.gradle.kts'].replace('ktlint { ','ktlint { verbose.set(true); relative.set(true); ignoreFailures.set(true); baseline.set(file("base.xml")); '))),alone=False)
    step('a fault let through',lambda:put(A,kt('A','fun one( ): Int = 12')))
    step('one the baseline has',lambda:put(B,kt('B','fun Two(): Int = 2')))
    step('both corrected',lambda:(put(A,kt('A','fun one(): Int = 12')),put(B,kt('B','fun two(): Int = 2'))))
if __name__=='__main__': main(); coverage(); gathering(); ktlint(); sys.exit(0 if OK else 1)
