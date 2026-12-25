# Java versions above and below bloodle's usual one, against Gradle. Usage: JDK_NEW=/path/to/jdk python3 checks/jdks.py WORKDIR
# Run checks/spring.py WORKDIR java3 first. JDK_NEW is any JDK above 21; Gradle finds it through JAVA_HOME-like settings given here.
import os,re,shutil,subprocess,sys,time
from concurrent.futures import ThreadPoolExecutor
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
NEW=os.environ['JDK_NEW']; V=re.search(r'JAVA_VERSION="(\d+)',open(NEW+'/release').read())[1]
def script(body,java): return f'plugins {{ {body} }}\nrepositories {{ mavenCentral() }}\n{java}\ndependencies {{ testImplementation("org.junit.jupiter:junit-jupiter:5.11.3"); testRuntimeOnly("org.junit.platform:junit-platform-launcher") }}\ntasks.test {{ useJUnitPlatform() }}\n'
TEST='import org.junit.jupiter.api.*;\nclass T { @Test void t() { Assertions.assertEquals("%s", A.name(new A.P(1, 2))); Assertions.assertEquals(%s, Runtime.version().feature()); } }\n'
JAVA={'src/main/java/A.java':'public class A { record P(int x, int y) {}\n static String name(Object o) { return switch (o) { case P(var x, _) when x > 0 -> "P" + x; default -> "?"; }; }\n}\n','src/test/java/T.java':TEST%('P1',V)}
KOT={'src/main/kotlin/A.kt':'data class A(val x: Int)\nfun json(a: A): String = "{" + a.x\n','src/test/kotlin/T.kt':'import org.junit.jupiter.api.*\nclass T { @Test fun t() { Assertions.assertEquals("{1", json(A(1))); Assertions.assertEquals(%s, Runtime.version().feature()) } }\n'%V}
TOOL='java { toolchain { languageVersion = JavaLanguageVersion.of(%s) } }'
C={'java':dict(JAVA,**{'settings.gradle.kts':'rootProject.name = "p"\n','build.gradle.kts':script('java',TOOL%V)}),
 'kotlin':dict(KOT,**{'settings.gradle.kts':'rootProject.name = "p"\n','build.gradle.kts':script('kotlin("jvm") version "2.4.21"',f'kotlin {{ jvmToolchain({V}) }}')}),
 'older':dict(KOT,**{'settings.gradle.kts':'rootProject.name = "p"\n','build.gradle.kts':script('kotlin("jvm") version "2.4.21"',f'kotlin {{ jvmToolchain({V}); compilerOptions {{ jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21 }} }}\ntasks.withType<JavaCompile> {{ options.release = 21 }}')})}
def one(name):
    S=X.S; g,b=f'{S}/jd-{name}-g',f'{S}/jd-{name}-b'; out=[]
    for d in g,b: X.put(d,C[name]); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    f='src/main/java/A.java' if name=='java' else 'src/main/kotlin/A.kt'
    def step(label,edit=None,alone=True,args=('build',)):
        if edit:
            for d in g,b: p=d+'/'+f; t=open(p).read(); assert edit[0] in t; open(p,'w').write(t.replace(*edit,1))
        time.sleep(1.2); E=dict(os.environ,JDK_NEW=NEW); I=['-Porg.gradle.java.installations.fromEnv=JDK_NEW','-Porg.gradle.java.installations.auto-download=false']
        t=time.time(); G=subprocess.run([host.gradlew(g),'--console=plain',*I,*args],cwd=g,env=E,capture_output=True,text=True); t1=time.time()
        L=subprocess.run([X.B,*I,*args],cwd=b,env=dict(E,BLOODLE_HOME=S+'/home',JDK_NEW_HOME=NEW,JAVA_HOME_NEW=NEW),capture_output=True,text=True); t2=time.time(); bad=[]
        if G.returncode or L.returncode: bad.append(f'exit {G.returncode}/{L.returncode} {(G.stdout+G.stderr)[-500:]} {(L.stdout+L.stderr)[-900:]}')
        if alone is not None and ('using Gradle' in L.stderr)==alone: bad.append('ran '+('in Gradle ' if alone else 'alone ')+L.stderr[:300])
        p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+X.jars(g,b)
        if X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
        out.append(' '.join(map(str,['DIFF' if bad else 'OK  ',f'{name} {V} {label:18}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*bad])))
    step('first build',alone=None); step('no change'); step('one line',(' x: Int',' x: Int, val y: Int = 2') if f.endswith('kt') else ('static','/* */ static')); step('clean build',args=('clean','build'))
    return out
# Gradle's javac refuses a level above its own: bloodle, whose own JDK is newer, must fail as well and not find zero tests.
def above():
    S=X.S; E=dict(os.environ); out=[]
    old=next((v for k,v in sorted(os.environ.items()) if re.match(r'JAVA_HOME_17',k)),'')
    if not old: return ['--   above: needs JAVA_HOME_17']
    d=S+'/jd-above'; X.put(d,dict(JAVA,**{'src/main/java/A.java':'public class A { }\n','src/test/java/T.java':'import org.junit.jupiter.api.*;\nclass T { @Test void t() { } }\n','settings.gradle.kts':'rootProject.name = "p"\n','build.gradle.kts':script('java','tasks.withType<JavaCompile> { options.release = 21 }')})); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    for label,java,code in ('JDK 17',old,1),('JDK 21',os.environ['JAVA_HOME'],0),('JDK 17 again',old,1):
        r=subprocess.run([X.B,'test'],cwd=d,env=dict(E,BLOODLE_HOME=S+'/home',JAVA_HOME=java),capture_output=True,text=True)
        out.append(('OK  ' if r.returncode==code else 'DIFF')+f' above: release 21 with {label}: exit {r.returncode}'+('' if r.returncode==code else r.stderr[-600:]))
    return out
if __name__=='__main__':
    print('\n'.join(above()),flush=True)
    for r in ThreadPoolExecutor(3).map(one,C): print('\n'.join(r),flush=True)
    import gradles; gradles.main()
