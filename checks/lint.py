# detekt, JaCoCo's limits and what tests print, against Gradle. Usage: python3 checks/lint.py WORKDIR, after checks/spring.py WORKDIR java3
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
    step('a new file with faults',code=1,alone=False,change=lambda:put('src/main/kotlin/a/C.kt','package a\n\nclass C {\n    private fun h(a: Int, b: Int, c: Int, d: Int) = a + b + c + d\n}\n'),says='LongParameterList')
    step('gone again',change=lambda:put('src/main/kotlin/a/C.kt',None))
    # Only seen with types.
    step('a forbidden call',code=1,alone=False,change=lambda:edit(A,'    fun f(x: Int): Int = 1 + x','    fun f(x: Int): Int {\n        println(x)\n        return 1 + x\n    }\n\n    fun k() = println(2)'),says='ForbiddenMethodCall')
    step('allowed by the settings',alone=False,change=lambda:edit('detekt.yml',"    active: true\n    methods: ['kotlin.io.println']","    active: false"))
    step('stricter settings',code=1,alone=False,change=lambda:edit('detekt.yml','maxIssues: 1','maxIssues: 0'),says='MagicNumber')
    step('and back',alone=False,change=lambda:edit('detekt.yml','maxIssues: 0','maxIssues: 1'))
    step('code no test runs',code=1,alone=False,change=lambda:put('src/main/kotlin/a/U.kt','package a\n\nclass U {\n    fun a(x: Int) = x\n    fun b(x: Int) = x\n    fun c(x: Int) = x\n}\n'),says='Rule violated')
    step('left out of the limits',change=lambda:(put('src/main/kotlin/a/U.kt',None),put('src/main/kotlin/a/Skip.kt','package a\n\nclass Skip {\n    fun a(x: Int) = x\n}\n')),alone=False)
    step('clean build, the first',('clean','build'),alone=False); step('clean build',('clean','build'))
    base='<?xml version="1.0" ?>\n<SmellBaseline>\n  <ManuallySuppressedIssues/>\n  <CurrentIssues>\n    <ID>MagicNumber:B.kt$B$42</ID>\n  </CurrentIssues>\n</SmellBaseline>\n'
    step('a baseline',alone=False,change=lambda:(put('base.xml',base),edit('build.gradle.kts','config.setFrom("detekt.yml")','config.setFrom("detekt.yml"); baseline = file("base.xml")')))
    step('a finding on top of it',change=lambda:edit(A,'1 + x','77 - 76 + x'),code=1,says='MagicNumber')
    step('gone',change=lambda:edit(A,'77 - 76 + x','1 + x'))
    step('one line with a baseline',change=lambda:edit(A,'1 + x','x + 1'))
    step('a shorter baseline',change=lambda:edit('base.xml','<ID>MagicNumber:B.kt$B$42</ID>',''),alone=False)
    step('no test folder yet, one line',change=lambda:edit(A,'x + 1','1 + x'))
    step('tests in a new folder',code=1,alone=False,change=lambda:put('src/test/java/a/T.kt','package a\n\nclass T {\n    fun p(a: Int, b: Int, c: Int, d: Int) = a + b + c + d\n    fun q(a: Int, b: Int, c: Int, d: Int) = a + b + c + d\n}\n'),says='LongParameterList')
    step('a fault less there',code=1,alone=False,change=lambda:edit('src/test/java/a/T.kt','c: Int, d: Int) = a + b + c + d\n    fun q','c: Int) = a + b + c\n    fun q'),says='LongParameterList')
    step('and the other',alone=False,change=lambda:edit('src/test/java/a/T.kt','c: Int, d: Int) = a + b + c + d','c: Int) = a + b + c'))
    step('one line with that folder',change=lambda:edit(A,'1 + x','x + 1'))
    step('one fault more there',code=1,alone=False,change=lambda:edit('src/test/java/a/T.kt','fun q(a: Int, b: Int, c: Int) = a + b + c','fun q(a: Int, b: Int, c: Int, d: Int, e: Int) = a + b + c + d + e\n    fun r(a: Int, b: Int, c: Int, d: Int) = a + b + c + d'),says='LongParameterList')
if __name__=='__main__': main(); sys.exit(0 if OK else 1)
