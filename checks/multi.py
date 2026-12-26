# The JVM side of Kotlin Multiplatform modules: expect/actual, resources, a module that uses another, tests that fail, code that
# does not compile. bloodle has to leave the same files as Gradle, and to do it alone after the first build.
# Usage: python3 checks/multi.py WORKDIR, after checks/spring.py WORKDIR java3
import hashlib,json,glob,os,shutil,subprocess,sys,time
import xml.etree.ElementTree as E
sys.argv=sys.argv[:2]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
K=os.environ.get('CHECK_KOTLIN','2.1.0')
def module(deps=''): return 'plugins { kotlin("multiplatform") }\nkotlin { jvmToolchain(21); jvm(); sourceSets { commonMain.dependencies { '+deps+' }; commonTest.dependencies { implementation(kotlin("test")) } } }\n'
F={'settings.gradle.kts':'rootProject.name = "w"\ninclude("lib", "app")\n','build.gradle.kts':'plugins { kotlin("multiplatform") version "'+K+'" apply false }\nsubprojects { repositories { mavenCentral() } }\n',
 'lib/build.gradle.kts':module(),'app/build.gradle.kts':module('implementation(project(":lib"))'),
 'lib/src/commonMain/kotlin/A.kt':'package a\nexpect fun platform(): String\nexpect class Box(x: Int) { val x: Int }\ninternal fun hidden() = 1\ninline fun twice(f: () -> Int) = f() * 2\nfun f() = hidden()\n',
 'lib/src/jvmMain/kotlin/A.jvm.kt':'package a\nactual fun platform() = "jvm"\nactual class Box actual constructor(actual val x: Int)\n',
 'lib/src/commonMain/resources/common.txt':'common\n','lib/src/jvmMain/resources/jvm.txt':'jvm\n',
 'lib/src/commonTest/kotlin/T.kt':'package a\nimport kotlin.test.*\nclass T { @Test fun t() = assertEquals(1, hidden()); @Test fun box() = assertEquals(3, Box(3).x) }\n',
 'lib/src/jvmTest/kotlin/J.kt':'package a\nimport kotlin.test.*\nclass J { @Test fun platform() = assertEquals("jvm", a.platform()); @Test fun res() { for (n in listOf("common", "jvm")) assertNotNull(J::class.java.getResource("/$n.txt")) } }\n',
 'app/src/commonMain/kotlin/B.kt':'package b\nimport a.*\nfun g() = twice { f() } + Box(1).x\nfun h() = platform()\n',
 'app/src/commonTest/kotlin/U.kt':'package b\nimport kotlin.test.*\nclass U { @Test fun t() = assertTrue(g() > 0); @Test fun h() = assertEquals("jvm", b.h()) }\n'}
g,b=X.S+'/mu-g',X.S+'/mu-b'; bad=False; BEGAN=time.time()
for d in g,b: X.put(d,F); shutil.copytree(X.S+'/sp-java3-w',d,dirs_exist_ok=True)
A='lib/src/commonMain/kotlin/A.kt'; V='lib/src/jvmMain/kotlin/A.jvm.kt'; T='lib/src/commonTest/kotlin/T.kt'
def left(d):
    o=X.tree(d)
    for f in glob.glob(d+'/*/build/processedResources/**/*',recursive=True):
        if os.path.isfile(f): o[os.path.relpath(f,d)]=hashlib.sha1(open(f,'rb').read()).hexdigest()
    for f in glob.glob(d+'/*/build/test-results/jvmTest/*.xml'):
        for c in E.parse(f).getroot().iter('testcase'): o[f'{os.path.relpath(f,d)} {c.get("classname")} {c.get("name")}']=(c.find('failure') is not None,c.find('skipped') is not None)
    return o
def holders(path):
    """Windows: the processes that have a file open, with their command lines."""
    import ctypes; from ctypes import wintypes as W
    class Unique(ctypes.Structure): _fields_=[('pid',W.DWORD),('started',W.FILETIME)]
    class Info(ctypes.Structure): _fields_=[('process',Unique),('name',W.WCHAR*256),('service',W.WCHAR*64),('type',W.DWORD),('status',W.ULONG),('session',W.DWORD),('restartable',W.BOOL)]
    rm=ctypes.WinDLL('rstrtmgr'); session=W.DWORD(); key=ctypes.create_unicode_buffer(33)
    if rm.RmStartSession(ctypes.byref(session),0,key): return []
    try:
        files=(W.LPCWSTR*1)(path); rm.RmRegisterResources(session,1,files,0,None,0,None)
        n=W.UINT(20); need=W.UINT(); infos=(Info*20)(); why=W.DWORD()
        if rm.RmGetList(session,ctypes.byref(need),ctypes.byref(n),infos,ctypes.byref(why)): return [f'{need.value} processes']
        return [subprocess.run(['powershell','-NoProfile','-Command',f'(Get-CimInstance Win32_Process -Filter "ProcessId={i.process.pid}").CommandLine'],capture_output=True,text=True).stdout.strip()[:900] for i in infos[:n.value]]
    finally: rm.RmEndSession(session)
def step(label,change=None,args=('jvmTest','jvmJar'),code=0,alone=True):
    global bad
    if change:
        for d in g,b: change(d)
    t=time.time(); G=subprocess.run([host.gradlew(g),'--console=plain','--continue',*args],cwd=g,capture_output=True,text=True); t1=time.time()
    L=subprocess.run([X.B,'--continue',*args],cwd=b,env=dict(os.environ,BLOODLE_HOME=X.S+'/home'),capture_output=True,text=True); t2=time.time(); why=[]
    for w,r in ('gradle',G),('bloodle',L):
        if r.returncode!=code: why.append(f'{w}: exit {r.returncode} {(r.stdout+r.stderr)[-900:]}')
    if alone and 'using Gradle' in L.stderr: why.append('ran in Gradle '+L.stderr[:300])
    if any(x in L.stdout+L.stderr for x in ('e: e: ','w: w: ')): why.append('a mark twice')
    p,q=left(g),left(b); why+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+(X.jars(g,b) if code==0 else [])
    if why and os.name=='nt':
        for j in glob.glob(b+'/*/build/libs/*.jar'): why+=[f'{os.path.basename(j)} is open in {h}' for h in holders(j)]
    bad|=bool(why); print(*(['DIFF' if why else 'OK  ',f'{label:32}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*why]),flush=True)
def sub(p,x,y):
    def f(d):
        s=open(f'{d}/{p}').read(); assert x in s,(p,x); open(f'{d}/{p}','w').write(s.replace(x,y))
    return f
def write(p,s): return lambda d: (os.makedirs(os.path.dirname(f'{d}/{p}'),exist_ok=True),open(f'{d}/{p}','w').write(s))
step('first build',alone=False); step('nothing',alone=False)
# A task left to Gradle would go unnoticed otherwise.
for f in [f for f in glob.glob(X.S+'/home/models/*/*.json') if os.path.getmtime(f)>BEGAN]:
    m=json.load(open(f))
    if any('mu-b' in str(x.get('dir')) for x in m.get('modules',[])):
        rest=[(t['id'],t.get('why')) for t in m['tasks'] if t['kind']=='other']
        if rest: bad=True; print('DIFF left to Gradle',rest)
step('a common body',sub(A,'internal fun hidden() = 1','internal fun hidden() = 0 + 1'))
step('an inline function',sub(A,'f() * 2','f() * 3'))
step('an actual body',sub(V,'"jvm"','"j" + "vm"'))
step('a new pair',lambda d: (sub(A,'fun f()','expect fun more(): Int\nfun f()')(d),sub(V,'actual fun platform','actual fun more() = 7\nactual fun platform')(d)))
step('an expect without actual',sub(V,'actual fun more() = 7\n',''),code=1)
step('and repaired',sub(V,'actual fun platform','actual fun more() = 8\nactual fun platform'))
step('a new common file',write('lib/src/commonMain/kotlin/C.kt','package a\nfun c() = java.io.File("x").name\n'))
step('the file removed',lambda d: os.remove(d+'/lib/src/commonMain/kotlin/C.kt'))
step('a test that fails',sub(T,'assertEquals(1, hidden())','assertEquals(2, hidden())'),code=1)
step('and repaired',sub(T,'assertEquals(2, hidden())','assertEquals(1, hidden())'))
step('a resource',write('lib/src/jvmMain/resources/jvm.txt','other\n'))
step('a new resource',write('app/src/commonMain/resources/new.txt','new\n'))
step('one test',args=(':lib:jvmTest','--tests','a.J'),change=sub(V,'= 8','= 9'),alone=False)
step('one test again',args=(':lib:jvmTest','--tests','a.J'),change=sub(V,'= 9','= 10'))
step('a JavaScript target',sub('app/build.gradle.kts','jvm();','jvm(); js { nodejs() };'),alone=False)
step('a body beside it',sub('app/src/commonMain/kotlin/B.kt','Box(1).x','Box(2).x'))
# A processor for the JVM side, its main code and its tests.
KSP={'2.1.0':'2.1.0-1.0.29','2.2.21':'2.2.21-2.0.5','2.3.0':'2.3.4'}.get(K)
if KSP:
    def processor(d):
        sub('build.gradle.kts','apply false }','apply false; id("com.google.devtools.ksp") version "'+KSP+'" apply false }')(d)
        sub('app/build.gradle.kts','kotlin("multiplatform") }','kotlin("multiplatform"); id("com.google.devtools.ksp") }')(d)
        open(d+'/app/build.gradle.kts','a').write('kotlin { sourceSets { jvmMain.dependencies { implementation("com.squareup.moshi:moshi-kotlin:1.15.2") } } }\ndependencies { listOf("kspJvm", "kspJvmTest").forEach { add(it, "com.squareup.moshi:moshi-kotlin-codegen:1.15.2") } }\n')
        open(d+'/gradle.properties','a').write('\nksp.useKSP2=true\norg.gradle.jvmargs=-Xmx2g -XX:MaxMetaspaceSize=1g\n')
        write('app/src/jvmMain/kotlin/M.kt','package b\n@com.squareup.moshi.JsonClass(generateAdapter = true) data class M(val x: Int)\n')(d)
        write('app/src/jvmTest/kotlin/V.kt','package b\nimport kotlin.test.*\nclass V { @Test fun t() = assertEquals(1, MJsonAdapter(com.squareup.moshi.Moshi.Builder().build()).fromJson("{\\"x\\":1}")!!.x) }\n')(d)
    step('a processor',processor,alone=False)
    step('what it reads',sub('app/src/jvmMain/kotlin/M.kt','val x: Int','val x: Int, val y: String = "y"'))
    step('another class for it',write('app/src/jvmMain/kotlin/N.kt','package b\n@com.squareup.moshi.JsonClass(generateAdapter = true) data class N(val n: Int)\n'))
    step('and gone again',lambda d: os.remove(d+'/app/src/jvmMain/kotlin/N.kt'))
    step('something it refuses',sub('app/src/jvmMain/kotlin/M.kt','data class M','private data class M'),code=1,alone=False)  # a failed processor is Gradle's to confirm
    step('put right',sub('app/src/jvmMain/kotlin/M.kt','private data class M','data class M'),alone=False)
    step('one for the tests',write('app/src/jvmTest/kotlin/W.kt','package b\n@com.squareup.moshi.JsonClass(generateAdapter = true) data class W(val w: Int)\n'))
    step('a common body with it',sub('app/src/commonMain/kotlin/B.kt','fun h() = platform()','fun h() = platform() + ""'))
step('Java in the module',write('lib/src/jvmMain/java/Z.java','public class Z {}\n'),alone=False)
step('used by the other module',sub('app/src/commonMain/kotlin/B.kt','fun h()','fun k() = 1\nfun h()'),alone=False)
step('more of it',write('lib/src/jvmMain/java/Y.java','public class Y {}\n'),alone=False)
step('and gone',lambda d: shutil.rmtree(d+'/lib/src/jvmMain/java'),alone=False)
step('withJava()',lambda d: (sub('lib/build.gradle.kts','jvm();','jvm { withJava() };')(d),write('lib/src/jvmMain/java/a/Z.java','package a; public class Z { int z() { return 1; } }\n')(d)),alone=False)
step('its Java',sub('lib/src/jvmMain/java/a/Z.java','return 1','return 2'),alone=False)
step('used by Kotlin',write('app/src/jvmMain/kotlin/D.kt','package b\nfun d(z: a.Z) = z\n'),alone=False)
step('its Kotlin',sub(A,'0 + 1','1 + 0'),alone=False)
# A Gradle daemon that ran KSP may keep a jar of the build open, which Windows will not delete. That is Gradle's own.
if os.name=='nt': subprocess.run([host.gradlew(g),'--stop'],cwd=g,capture_output=True)
step('clean',args=('clean','jvmTest','jvmJar'),alone=False)
sys.exit(bad)
