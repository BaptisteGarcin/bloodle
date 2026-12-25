# Compiles a Spring Boot application with JPA with kc (BLOODLE_KC), and checks that bloodle stays right: after edits, errors, removed
# files, and when the official compiler takes over. Usage: BLOODLE_KC=path python3 checks/kc.py WORKDIR
# WORKDIR is an existing scratch directory; JAVA_HOME must be a JDK 21.
import glob,os,re,shutil,subprocess,sys,time
sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
S=os.path.abspath(sys.argv[1]); H=os.path.dirname(os.path.dirname(os.path.abspath(__file__))); B=host.bloodle(H)
KC=os.environ['BLOODLE_KC']; bad=0
def say(good,what,more=''):
    global bad
    if not good: bad+=1
    print(('OK   ' if good else 'DIFF ')+what); 
    if not good and more: print(more[-3000:])
def run(p,*args,kc=True):
    e=dict(os.environ,BLOODLE_HOME=os.path.join(S,'kc-home'))
    if not kc: del e['BLOODLE_KC']
    t=time.time(); r=subprocess.run([B,'--no-fallback',*args],cwd=p,env=e,capture_output=True,text=True,encoding='utf-8',errors='replace')
    return r.returncode,r.stdout+r.stderr,time.time()-t
def make(name,files):
    p=os.path.join(S,name); shutil.rmtree(p,ignore_errors=True)
    for f,text in files.items():
        os.makedirs(os.path.dirname(os.path.join(p,f)),exist_ok=True); open(os.path.join(p,f),'w',encoding='utf-8',newline='\n').write(text)
    return p
def classes(p): return {os.path.relpath(f,p).replace(os.sep,'/'):open(f,'rb').read() for f in glob.glob(p+'/build/classes/kotlin/main/**/*.class',recursive=True)}
def by_kc(p): return not os.path.exists(p+'/build/bloodle/kotlin-main-cache')

p=make('kc4',X.kotlin('4.2.1','2.4.21')); src=p+'/src/main/kotlin/com/ex/DemoApplication.kt'
def edit(a,b,f=src):
    s=open(f,encoding='utf-8').read(); assert a in s,a; open(f,'w',encoding='utf-8',newline='\n').write(s.replace(a,b))
code,out,_=run(p,'test')
say(code==0 and by_kc(p),'a Spring Boot application with JPA compiles with kc, and its tests pass',out)
first=classes(p)
edit('"hi "','"hey "'); code,out,took=run(p,'classes'); now=classes(p)
say(code==0 and by_kc(p) and b'hey ' in b''.join(now.values()) and set(now)==set(first),f'a changed line is in the classes ({took*1000:.0f} ms)',out)
code,out,_=run(p,'test'); say(code!=0 and 'hey Ada' in out,'the test sees it',out)
edit('"hey "','"hi "'); code,out,_=run(p,'test'); say(code==0,'and passes once it is back',out)
open(p+'/src/main/kotlin/com/ex/Extra.kt','w').write('package com.ex\nclass Extra { fun x() = 1 }\n')
code,out,_=run(p,'classes'); say(code==0 and any(f.endswith('/Extra.class') for f in classes(p)),'a new file is compiled',out)
edit('.name }','.nome }'); code,out,_=run(p,'classes')
say(code!=0 and re.search(r"e: file://\S+DemoApplication\.kt:\d+:\d+ Unresolved reference 'nome'",out),'an error is told by the official compiler',out)
edit('.nome }','.name }'); os.remove(p+'/src/main/kotlin/com/ex/Extra.kt')
code,out,_=run(p,'test'); say(code==0 and by_kc(p) and set(classes(p))==set(first),'a removed file\'s class goes',out)
code,out,_=run(p,'test',kc=False); say(code==0 and not by_kc(p),'without BLOODLE_KC the official compiler takes over',out)
edit('"hi "','"hey "'); code,out,_=run(p,'classes',kc=False); say(code==0 and b'hey ' in b''.join(classes(p).values()),'and sees edits',out)
edit('"hey "','"hi "'); code,out,_=run(p,'test'); say(code==0 and by_kc(p),'and kc again',out)

p=make('kc3',X.kotlin('3.4.1','2.1.0'))
code,out,_=run(p,'classes'); say(code==0 and not by_kc(p) and "the project's Kotlin is 2.1" in out,'a project on an older Kotlin keeps the official compiler, and bloodle says so',out)
p=os.path.join(S,'kc-multi'); shutil.rmtree(p,ignore_errors=True); shutil.copytree(H+'/fixtures/multi',p,ignore=shutil.ignore_patterns('build','.gradle'))
edit('2.2.20','2.4.21',p+'/build.gradle.kts'); code,out,_=run(p,'test'); caches=glob.glob(p+'/*/build/bloodle/kotlin-*-cache')
say(code==0 and not caches,'several modules, with Java between them, compile with kc and pass their tests',out)

p=make('kc-plugins',{'settings.gradle.kts':'rootProject.name = "plugins"\n','build.gradle.kts':"""plugins { kotlin("jvm") version "2.4.21"; kotlin("plugin.sam.with.receiver") version "2.4.21"; kotlin("plugin.assignment") version "2.4.21" }
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
samWithReceiver { annotation("p.Receives") }
assignment { annotation("p.Assigned") }
""",'src/main/java/p/Receives.java':'package p;\npublic @interface Receives { }\n','src/main/java/p/Assigned.java':'package p;\npublic @interface Assigned { }\n',
 'src/main/java/p/Act.java':'package p;\n@Receives public interface Act { int on(String s); }\n',
 'src/main/kotlin/p/Main.kt':'package p\n@Assigned class Prop { var now = ""; fun assign(s: String) { now = s } }\nclass Holder { val prop = Prop() }\nfun main() { val h = Holder(); h.prop = "four"; println("n=" + Act { length }.on(h.prop.now)) }\n'})
e=dict(os.environ,BLOODLE_HOME=os.path.join(S,'kc-home')); shutil.copytree(H+'/fixtures/multi/gradle/wrapper',p+'/gradle/wrapper'); shutil.copy(host.gradlew(H+'/fixtures/multi'),p)
# Gradle describes this build first: bloodle does not know these plugins by their names.
r=subprocess.run([B,'classes'],cwd=p,env=e,capture_output=True,text=True,encoding='utf-8',errors='replace'); say(r.returncode==0,'sam-with-receiver and assignment, first in Gradle',r.stdout+r.stderr)
edit('"n="','"m="',p+'/src/main/kotlin/p/Main.kt'); code,out,_=run(p,'classes')
say(code==0 and by_kc(p) and 'official' not in out,'then compiled with kc',out)
r=subprocess.run([os.path.join(os.environ['JAVA_HOME'],'bin','java'),'-cp',os.pathsep.join([p+'/build/classes/kotlin/main',p+'/build/classes/java/main',*glob.glob(os.path.expanduser('~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.4.21/*/kotlin-stdlib-2.4.21.jar'))]),'p.MainKt'],capture_output=True,text=True)
say(r.stdout.strip()=='m=4','and does what it says',out+r.stdout+r.stderr)

MAIN='package p\nfun check(n: Int) { val list = listOf(1, 2); assert(list.size == n) }\nfun main() { try { check(3) } catch (e: AssertionError) { println(e.message) } }\n'
p=make('kc-assert',{'settings.gradle.kts':'rootProject.name = "asserts"\n','build.gradle.kts':"""plugins { kotlin("jvm") version "2.4.21"; kotlin("plugin.power-assert") version "2.4.21" }
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
powerAssert { functions = listOf("kotlin.assert"); includedSourceSets = listOf("main") }
""",'src/main/kotlin/p/Main.kt':MAIN})
shutil.copytree(H+'/fixtures/multi/gradle/wrapper',p+'/gradle/wrapper'); shutil.copy(host.gradlew(H+'/fixtures/multi'),p)
def shown(): return subprocess.run([os.path.join(os.environ['JAVA_HOME'],'bin','java'),'-ea','-cp',os.pathsep.join([p+'/build/classes/kotlin/main',*glob.glob(os.path.expanduser('~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.4.21/*/kotlin-stdlib-2.4.21.jar'))]),'p.MainKt'],capture_output=True,text=True).stdout
r=subprocess.run([B,'classes'],cwd=p,env=e,capture_output=True,text=True,encoding='utf-8',errors='replace'); theirs=shown(); say(r.returncode==0 and '|' in theirs,'power-assert, first in Gradle',r.stdout+r.stderr+theirs)
edit('fun main','// more\nfun main',p+'/src/main/kotlin/p/Main.kt'); code,out,_=run(p,'classes'); say(code==0 and by_kc(p) and 'official' not in out and shown()==theirs,'then compiled with kc, with the same message',out+shown())
edit('// more','fun more() = buildList { assert(add(1)) }',p+'/src/main/kotlin/p/Main.kt'); code,out,_=run(p,'classes'); say(code==0 and not by_kc(p) and 'power-assert here' in out,'what kc leaves without a message keeps the official compiler, and bloodle says so',out)

p=make('kc-lombok',{'settings.gradle.kts':'rootProject.name = "lombok"\n','build.gradle.kts':"""plugins { kotlin("jvm") version "2.4.21"; kotlin("plugin.lombok") version "2.4.21" }
repositories { mavenCentral() }
kotlin { jvmToolchain(21) }
dependencies { compileOnly("org.projectlombok:lombok:1.18.42"); annotationProcessor("org.projectlombok:lombok:1.18.42") }
""",'src/main/java/p/Cup.java':'package p;\n@lombok.Data @lombok.Builder public class Cup { private int size; private String name; }\n',
 'src/main/kotlin/p/Main.kt':'package p\nfun main() { val c = Cup.builder().size(3).name("tea").build(); c.size = c.size + 1; println(c.name + c.size) }\n'})
shutil.copytree(H+'/fixtures/multi/gradle/wrapper',p+'/gradle/wrapper'); shutil.copy(host.gradlew(H+'/fixtures/multi'),p)
def told(): return subprocess.run([os.path.join(os.environ['JAVA_HOME'],'bin','java'),'-cp',os.pathsep.join([p+'/build/classes/kotlin/main',p+'/build/classes/java/main',*glob.glob(os.path.expanduser('~/.gradle/caches/modules-2/files-2.1/org.jetbrains.kotlin/kotlin-stdlib/2.4.21/*/kotlin-stdlib-2.4.21.jar'))]),'p.MainKt'],capture_output=True,text=True).stdout.strip()
r=subprocess.run([B,'classes'],cwd=p,env=e,capture_output=True,text=True,encoding='utf-8',errors='replace'); say(r.returncode==0 and told()=='tea4','lombok, first in Gradle',r.stdout+r.stderr+told())
edit('+ 1','+ 2',p+'/src/main/kotlin/p/Main.kt'); code,out,_=run(p,'classes'); say(code==0 and by_kc(p) and 'official' not in out and told()=='tea5','then compiled with kc',out+told())
edit('private int size;','private int size; private int more;',p+'/src/main/java/p/Cup.java'); edit('c.name +','c.more.toString() + c.name +',p+'/src/main/kotlin/p/Main.kt'); code,out,_=run(p,'classes'); say(code==0 and by_kc(p) and told()=='0tea5','a new field in Java is seen',out+told())

subprocess.run([B,'--stop'],env=dict(os.environ,BLOODLE_HOME=os.path.join(S,'kc-home')),capture_output=True)
sys.exit(1 if bad else 0)
