# bloodle returns when tests are done, while their JVM still runs its exit hooks. What follows must not notice.
# Usage: python3 checks/closing.py WORKDIR
import os,shutil,subprocess,sys,time
S=sys.argv[1]; H=os.path.dirname(os.path.dirname(os.path.abspath(__file__))); B=H+'/dist/bin/bloodle'; d=S+'/closing-p'; shutil.rmtree(d,ignore_errors=True)
E=dict(os.environ,BLOODLE_HOME=S+'/home'); PORT=18533; mark=S+'/closing-mark'
def put(p,t): os.makedirs(os.path.dirname(f'{d}/{p}'),exist_ok=True); open(f'{d}/{p}','w').write(t)
put('settings.gradle',"rootProject.name='c'\ninclude 'a','b'\n")
TEST='''package t; import org.junit.jupiter.api.*; import java.nio.file.*;
class T { @Test void holdsThePort() throws Exception { var s = new java.net.ServerSocket(%d);
 Runtime.getRuntime().addShutdownHook(new Thread(() -> { try { Thread.sleep(3000); s.close(); Files.createDirectories(Path.of("build")); Files.writeString(Path.of("build/late.txt"), "x"); Files.writeString(Path.of("%s"), "x"); } catch (Exception e) { } }));
 %s } }
'''
for m in 'ab':
    put(m+'/build.gradle',"plugins { id 'java' }\nrepositories { mavenCentral() }\ndependencies { testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3' }\ntest { useJUnitPlatform() }\n")
def tests(body='System.setOut(new java.io.PrintStream(new java.io.ByteArrayOutputStream()));'):
    for m in 'ab': put(m+'/src/test/java/t/T.java',TEST%(PORT,mark,body))
def run(name,args,code=0,least=0,most=99,then=lambda r:True):
    t=time.time(); r=subprocess.run([B,'--no-fallback',*args],cwd=d,env=E,capture_output=True,text=True); s=time.time()-t; good=r.returncode==code and least<=s<=most and then(r)
    print('OK  ' if good else 'DIFF',f'{name:44}{s:.2f}s','' if good else (r.returncode,(r.stdout+r.stderr)[-700:]),flush=True)
tests(); run('first run',[':a:test']); time.sleep(4)
if os.path.exists(mark): os.remove(mark)
run('returns before the hooks end',[':a:test','--rerun-tasks'],most=2.5,then=lambda r:not os.path.exists(mark))
run('next run waits for the port',[':a:test','--rerun-tasks'],least=1,then=lambda r:os.path.exists(mark))
run('clean waits too',[':a:clean'],least=1,then=lambda r:not os.path.exists(d+'/a/build')); time.sleep(3.5)
print('DIFF' if os.path.exists(d+'/a/build') else 'OK  ','nothing comes back after clean')
run('two modules, one port',['test','--rerun-tasks'],least=3); time.sleep(4)
run('--parallel lets them collide',['test','--rerun-tasks','--parallel'],code=1); time.sleep(4)
put('gradle.properties','org.gradle.parallel=true\n'); run('so does gradle.properties',['test','--rerun-tasks'],code=1); time.sleep(4)
run('--no-parallel wins',['test','--rerun-tasks','--no-parallel']); time.sleep(4)
tests('System.out.print("half a line"); Assertions.fail("no");'); run('a failure is still one',[':a:test'],code=1,then=lambda r:'holdsThePort' in r.stdout and 'bloodle-' not in r.stdout); time.sleep(4)
tests('Runtime.getRuntime().halt(7);'); run('a JVM that dies fails',[':a:test'],code=1)
