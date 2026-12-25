# Kotlin Multiplatform JVM modules: Gradle writes the model once, then bloodle runs jvmTest and jvmJar itself.
# Edits, resources, errors, filters, removed outputs and fragments must match Gradle, on Kotlin 2.2 and 2.1.
# `build` and `check` stay whole Gradle builds, because the plugin's metadata and test report tasks write other files
# on their own than in a whole build.
# Usage: python3 checks/kmp.py WORKDIR
import glob,hashlib,os,shutil,subprocess,sys,time
import xml.etree.ElementTree as ET
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as Y,host
S=Y.S; H=os.path.dirname(os.path.dirname(os.path.abspath(__file__))); B=Y.B
ROOT='rootProject.name = "kmp"\n'; REPO='repositories { mavenCentral() }\n'
F={'settings.gradle.kts':ROOT+'include("lib", "app")\n',
'build.gradle.kts':'plugins { kotlin("multiplatform") version "2.2.20" apply false }\nsubprojects { '+REPO.strip()+' }\n',
'lib/build.gradle.kts':'plugins { kotlin("multiplatform") }\nkotlin { jvmToolchain(21); jvm(); sourceSets { commonTest.dependencies { implementation(kotlin("test")) } } }\n',
'app/build.gradle.kts':'plugins { kotlin("multiplatform") }\nkotlin { jvmToolchain(21); jvm(); sourceSets { commonMain.dependencies { implementation(project(":lib")) }; commonTest.dependencies { implementation(kotlin("test")) } } }\n',
'lib/src/commonMain/kotlin/A.kt':'fun f() = 1\n','lib/src/commonTest/kotlin/T.kt':'import kotlin.test.*\nclass T { @Test fun t() = assertTrue(f() > 0); @Test fun u() = assertTrue(f() > 0) }\n',
'app/src/commonMain/kotlin/B.kt':'fun g() = f() + 1\n','app/src/commonTest/kotlin/U.kt':'import kotlin.test.*\nclass U { @Test fun t() = assertTrue(g() > 0); @Test fun u() = assertTrue(g() > 0) }\n'}
W=S+'/kmp-w'; g=S+'/kmp-g'; b=S+'/kmp-b'; E=dict(os.environ,BLOODLE_HOME=S+'/kmp-home')
shutil.copytree(H+'/fixtures/multi/gradle/wrapper',W+'/gradle/wrapper',dirs_exist_ok=True); shutil.copy(host.gradlew(H+'/fixtures/multi'),W)
for d in g,b: Y.put(d,F); shutil.copytree(W,d,dirs_exist_ok=True)
def run(d,*args):
    c=[host.gradlew(W),'--console=plain',*args] if d==g else [B,*args]
    t=time.time(); p=subprocess.run(c,cwd=d,env=E,capture_output=True,text=True,timeout=300); return p,time.time()-t
def files(d):
    o={}
    for pat in ('/**/build/classes/**/*','/**/build/resources/**/*','/**/build/processedResources/**/*'):
        for f in glob.glob(d+pat,recursive=True):
            if os.path.isfile(f): o[os.path.relpath(f,d)]=hashlib.sha1(open(f,'rb').read()).hexdigest()
    return o
def tests(d): return sorted((c.get('classname'),c.get('name'),c.find('failure') is not None,c.find('skipped') is not None) for f in glob.glob(d+'/**/build/test-results/**/*.xml',recursive=True) for c in ET.parse(f).getroot().iter('testcase'))
def w(p,t): return lambda d: (os.makedirs(os.path.dirname(f'{d}/{p}'),exist_ok=True),open(f'{d}/{p}','w').write(t))
def add(p,t): return lambda d: open(f'{d}/{p}','a').write(t)
def sub(p,a,b):
    def f(d):
        s=open(f'{d}/{p}').read(); assert a in s,(p,a); open(f'{d}/{p}','w').write(s.replace(a,b,1))
    return f
def rm(p): return lambda d: os.remove(f'{d}/{p}')
def both(*fs): return lambda d: [f(d) for f in fs]
def step(name,*args,change=None,alone=True,code=0):
    if change:
        for d in g,b: change(d)
    G,tg=run(g,*args); L,tb=run(b,*args); bad=[]
    for k,r in ('gradle',G),('bloodle',L):
        if r.returncode!=code: bad.append(f'{k}: exit {r.returncode} {(r.stdout+r.stderr)[-700:]}')
    in_gradle='using Gradle' in L.stderr
    if alone is not None and in_gradle==alone: bad.append('bloodle '+('used Gradle' if in_gradle else 'did not use Gradle')+' '+L.stderr[:200])
    p,q=files(g),files(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
    if tests(g)!=tests(b): bad.append(f'tests {tests(g)} / {tests(b)}')
    bad+=Y.jars(g,b)
    print('DIFF' if bad else 'OK  ',f'{name:24}',f'{tg:.2f}s/{tb:.2f}s',*bad,flush=True); return not bad
if __name__=='__main__':
    ok=True
    ok&=step('first jvmTest','jvmTest',alone=False); ok&=step('nothing','jvmTest')
    ok&=step('a body','jvmTest',change=sub('lib/src/commonMain/kotlin/A.kt','fun f() = 1','fun f() = 2'))
    ok&=step('a jvm body','jvmTest',change=w('lib/src/jvmMain/kotlin/New.kt','class New {}\n'))
    ok&=step('resources','jvmTest',change=both(w('lib/src/commonMain/resources/c.txt','c\n'),w('lib/src/jvmMain/resources/j.txt','j\n'),w('lib/src/commonTest/resources/t.txt','t\n'),w('app/src/jvmMain/resources/a.txt','a\n')))
    ok&=step('a resource edited','jvmTest',change=sub('lib/src/jvmMain/resources/j.txt','j','j2'))
    ok&=step('a resource removed','jvmTest',change=rm('lib/src/jvmMain/resources/j.txt'))
    ok&=step('does not compile','jvmTest',change=sub('lib/src/commonMain/kotlin/A.kt','fun f() = 2','fun f() = "'),code=1)
    ok&=step('and repaired','jvmTest',change=sub('lib/src/commonMain/kotlin/A.kt','fun f() = "','fun f() = 3'))
    ok&=step('a test fails','jvmTest',change=sub('lib/src/commonTest/kotlin/T.kt','f() > 0','f() > 100'),code=1)
    ok&=step('test repaired','jvmTest',change=sub('lib/src/commonTest/kotlin/T.kt','f() > 100','f() > 0'))
    ok&=step('a new folder','jvmTest',change=w('lib/src/commonMain/kotlin/new/New.kt','fun nn() = 1\n'))
    ok&=step('and removed','jvmTest',change=rm('lib/src/commonMain/kotlin/new/New.kt'))
    ok&=step('an output removed','jvmTest',change=lambda d: shutil.rmtree(f'{d}/lib/build/classes'))
    ok&=step('some tests','jvmTest','--tests','*.u')
    ok&=step('the build script','jvmTest',change=add('lib/build.gradle.kts','// more\n'),alone=False)
    ok&=step('nothing after that','jvmTest')
    ok&=step('a body after that','jvmTest',change=add('lib/src/commonMain/kotlin/A.kt','\nfun p() = 5\n'))
    ok&=step('first jvmJar','jvmJar',alone=False); ok&=step('jvmJar again','jvmJar')
    ok&=step('a jvmJar body','jvmJar',change=w('lib/src/jvmMain/kotlin/New.kt','class New2 {}\n'))
    ok&=step('one module',f':lib:jvmTest',alone=False)
    ok&=step('one module edited',f':lib:jvmTest',change=w('lib/src/jvmMain/kotlin/New.kt','class New3 {}\n'))
    ok&=step('build','build',alone=False); ok&=step('nothing in build','build')
    ok&=step('a body in build','build',change=add('lib/src/commonMain/kotlin/A.kt','\nfun q() = 6\n'),alone=False)
    ok&=step('check','check',alone=False)
    ok&=step('a body in check','check',change=add('lib/src/commonMain/kotlin/A.kt','\nfun r() = 7\n'),alone=False)
    ok&=step('fragments','jvmTest',alone=False,change=both(sub('lib/build.gradle.kts','sourceSets { commonTest.dependencies','sourceSets { val jvmShared by creating { dependsOn(commonMain.get()) }; jvmMain { dependsOn(jvmShared) }; commonTest.dependencies'),w('lib/src/jvmShared/kotlin/S.kt','fun s() = f() + 1\n'),w('lib/src/jvmMain/kotlin/Use.kt','fun use() = s()\n')))
    ok&=step('a fragment body','jvmTest',change=sub('lib/src/jvmShared/kotlin/S.kt','f() + 1','f() + 2'))
    ok&=step('a fragment test','jvmTest',change=w('lib/src/jvmTest/kotlin/FT.kt','import kotlin.test.*\nclass FT { @Test fun t() = assertTrue(use() > 0) }\n'))
    ok&=step('a fragment test fails','jvmTest',change=sub('lib/src/jvmTest/kotlin/FT.kt','use() > 0','use() > 100'),code=1)
    ok&=step('fragment test repaired','jvmTest',change=sub('lib/src/jvmTest/kotlin/FT.kt','use() > 100','use() > 0'))
    ok&=step('fragment jvmJar','jvmJar',alone=False)
    ok&=step('a fragment jvmJar body','jvmJar',change=sub('lib/src/jvmShared/kotlin/S.kt','f() + 2','f() + 3'))
    # Kotlin 2.1 too: no diagnostics checker task, same path through the model.
    g,b,E=S+'/kmp21-g',S+'/kmp21-b',dict(os.environ,BLOODLE_HOME=S+'/kmp21-home')
    F21=dict(F); F21['build.gradle.kts']=F21['build.gradle.kts'].replace('2.2.20','2.1.0')
    for d in g,b: Y.put(d,F21); shutil.copytree(W,d,dirs_exist_ok=True)
    ok&=step('2.1 first jvmTest','jvmTest',alone=False)
    ok&=step('2.1 a body','jvmTest',change=sub('lib/src/commonMain/kotlin/A.kt','fun f() = 1','fun f() = 3'))
    ok&=step('2.1 jvmJar','jvmJar',alone=False)
    ok&=step('2.1 a jvm body','jvmJar',change=w('lib/src/jvmMain/kotlin/New.kt','class N21 {}\n'))
    sys.exit(0 if ok else 1)
