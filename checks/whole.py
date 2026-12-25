# Builds that Gradle runs whole: Kotlin Multiplatform `build` (its metadata tasks), KSP 1, Kotlin 1.9, and one with a task that runs each time. bloodle
# answers by itself exactly when Gradle would find every task up to date. `checks/kmp.py` covers `jvmTest` and `jvmJar`, which bloodle runs itself.
# Usage: python3 checks/whole.py WORKDIR [case...], after checks/spring.py WORKDIR java3
import os,re,shutil,subprocess,sys,time
from concurrent.futures import ThreadPoolExecutor
only=sys.argv[2:]; sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
S='rootProject.name = "w"\n'; REPO='repositories { mavenCentral() }\n'
JU='  testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")\n  testRuntimeOnly("org.junit.platform:junit-platform-launcher")\n'
T='import org.junit.jupiter.api.*\nclass T { @Test fun t() = Assertions.assertTrue(f() > 0) }\n'
def jvm(kotlin,plugins='',deps='',more=''): return 'plugins {\n  kotlin("jvm") version "'+kotlin+'"\n'+plugins+'}\n'+REPO+'kotlin { jvmToolchain(21) }\ndependencies {\n'+deps+JU+'}\ntasks.test { useJUnitPlatform() }\n'+more
C={'multi':('build',{'settings.gradle.kts':S+'include("lib", "app")\n','build.gradle.kts':'plugins { kotlin("multiplatform") version "2.1.0" apply false }\nsubprojects { '+REPO.strip()+' }\n',
 'lib/build.gradle.kts':'plugins { kotlin("multiplatform") }\nkotlin { jvmToolchain(21); jvm(); sourceSets { commonTest.dependencies { implementation(kotlin("test")) } } }\n','app/build.gradle.kts':'plugins { kotlin("multiplatform") }\nkotlin { jvmToolchain(21); jvm(); sourceSets { commonMain.dependencies { implementation(project(":lib")) }; commonTest.dependencies { implementation(kotlin("test")) } } }\n',
 'lib/src/commonMain/kotlin/A.kt':'fun f() = 1\n','lib/src/commonTest/kotlin/T.kt':'import kotlin.test.*\nclass T { @Test fun t() = assertTrue(f() > 0) }\n','app/src/commonMain/kotlin/B.kt':'fun g() = f() + 1\n','app/src/commonTest/kotlin/U.kt':'import kotlin.test.*\nclass U { @Test fun t() = assertTrue(g() > 0) }\n'},'lib/src/commonMain/kotlin/A.kt','lib/src/jvmMain/kotlin/New.kt'),
'ksp1':('build',{'settings.gradle.kts':S,'build.gradle.kts':jvm('1.9.25','  id("com.google.devtools.ksp") version "1.9.25-1.0.20"\n','  implementation("com.squareup.moshi:moshi-kotlin:1.15.2")\n  ksp("com.squareup.moshi:moshi-kotlin-codegen:1.15.2")\n'),
 'src/main/kotlin/A.kt':'fun f() = 1\n@com.squareup.moshi.JsonClass(generateAdapter = true) data class A(val x: Int)\n','src/test/kotlin/T.kt':T},'src/main/kotlin/A.kt','src/main/java/New.java'),
'old':('build',{'settings.gradle.kts':S,'build.gradle.kts':jvm('1.9.25'),'src/main/kotlin/A.kt':'fun f() = 1\n','src/test/kotlin/T.kt':T},'src/main/kotlin/A.kt','src/main/resources/new.txt'),
'always':('build',{'settings.gradle.kts':S,'build.gradle.kts':jvm('1.9.25',more='val stamp by tasks.registering { doLast { println("stamped") } }\ntasks.build { dependsOn(stamp) }\n'),'src/main/kotlin/A.kt':'fun f() = 1\n','src/test/kotlin/T.kt':T},'src/main/kotlin/A.kt','src/main/resources/new.txt')}
def one(name):
    task,F,edited,added=C[name]; g,b=f'{X.S}/wh-{name}-g',f'{X.S}/wh-{name}-b'; out=[]; never=name=='always'
    for d in g,b: X.put(d,F); shutil.copytree(X.S+'/sp-java3-w',d,dirs_exist_ok=True)
    # `alone`: whether bloodle has to answer without Gradle.
    def step(label,change=None,args=(),alone=False,code=0):
        if change:
            for d in g,b: change(d)
        a=[task,*args]; time.sleep(1.2); t=time.time(); G=subprocess.run([host.gradlew(g),'--console=plain',*a],cwd=g,capture_output=True,text=True); t1=time.time(); L=subprocess.run([X.B,*a],cwd=b,env=dict(os.environ,BLOODLE_HOME=X.S+'/home'),capture_output=True,text=True); t2=time.time(); bad=[]
        for w,r in ('gradle',G),('bloodle',L):
            if r.returncode!=code: bad.append(f'{w}: exit {r.returncode} {(r.stdout+r.stderr)[-600:]}')
        if ('using Gradle' in L.stderr)==alone: bad.append('ran '+('in Gradle ' if alone else 'alone ')+L.stderr[:300])
        # Gradle must have found nothing to do either, except to look at how old Kotlin plugins are set up.
        if alone:
            ran=[r for r in re.findall(r'> Task (\S+)\n',G.stdout) if not r.endswith(':checkKotlinGradlePluginConfigurationErrors')]
            if ran or 'up-to-date' not in G.stdout: bad.append(f'Gradle ran {ran}')
        p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
        out.append(' '.join(map(str,['DIFF' if bad else 'OK  ',f'{name:7}{label:22}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*bad])))
    def write(p,t): return lambda d: (os.makedirs(os.path.dirname(f'{d}/{p}'),exist_ok=True),open(f'{d}/{p}','w').write(t))
    text=F[edited]
    step('first build'); step('nothing',alone=not never)
    if never: return out
    step('a body',write(edited,text.replace('= 1','= 2'))); step('nothing after that',alone=not never)
    step('does not compile',write(edited,text.replace('= 1','= "'),),code=1); step('and repaired',write(edited,text.replace('= 1','= 3'))); step('nothing after that',alone=not never)
    step('a file in a new folder',write(added,'class New {}\n')); step('nothing after that',alone=not never)
    step('an output removed',lambda d: shutil.rmtree(f'{d}/{"lib/" if name=="multi" else ""}build/classes')); step('nothing after that',alone=not never)
    step('the build script',lambda d: open(d+'/build.gradle.kts','a').write('// more\n')); step('nothing after that',alone=not never)
    return out
if __name__=='__main__':
    bad=False
    for r in ThreadPoolExecutor(int(os.environ.get('CHECK_POOL','2'))).map(one,only or C): print('\n'.join(r),flush=True); bad|=any(l.startswith('DIFF') for l in r)
    sys.exit(bad)
