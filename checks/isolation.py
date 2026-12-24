# A test JVM is started ahead of time; nothing about that may show. Usage: python3 checks/isolation.py WORKDIR
import glob,os,shutil,subprocess,sys,time
import xml.etree.ElementTree as X
S=sys.argv[1]; H=os.path.dirname(os.path.dirname(os.path.abspath(__file__))); B=H+'/dist/bin/bloodle'; d=S+'/iso'; shutil.rmtree(d,ignore_errors=True); os.makedirs(d+'/src/test/java/t'); os.makedirs(d+'/src/main/java/t')
open(d+'/settings.gradle','w').write("rootProject.name='iso'\n"); open(d+'/build.gradle','w').write("plugins { id 'java' }\nrepositories { mavenCentral() }\ndependencies { testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testImplementation 'org.apache.commons:commons-lang3:3.17.0' }\ntest { useJUnitPlatform(); systemProperty 'p', '1' }\n")
def java(want,extra=''): open(d+'/src/test/java/t/T.java','w').write('package t; import org.junit.jupiter.api.*; import static org.junit.jupiter.api.Assertions.*;\nclass T { static int runs = 0;\n @Test void env() { assertEquals("'+want+'", String.valueOf(System.getenv("BLOODLE_X"))); }\n @Test void fresh() { assertEquals(1, ++runs); assertNull(System.setProperty("left", "x")); }\n @Test void stdin() throws Exception { assertEquals(-1, System.in.read()); }\n @Test void lib() { assertEquals("'+(extra or 'false')+'", String.valueOf(org.apache.commons.lang3.StringUtils.isBlank("a"))); }\n @Test void dir() { assertEquals("iso", java.nio.file.Path.of("").toAbsolutePath().getFileName().toString()); }\n}\n')
def run(name,x,want=0):
    time.sleep(2.5); e=dict(os.environ,BLOODLE_HOME=S+'/home'); e.pop('BLOODLE_X',None)
    if x: e['BLOODLE_X']=x
    t=time.time(); r=subprocess.run([B,'--no-fallback','test','--rerun-tasks'],cwd=d,env=e,capture_output=True,text=True); bad=[c.get('name') for f in glob.glob(d+'/build/test-results/test/*.xml') for c in X.parse(f).getroot().iter('testcase') if c.find('failure') is not None]
    print('OK  ' if r.returncode==want else 'DIFF',f'{name:34}{time.time()-t:.2f}s',bad if r.returncode!=want else '',(r.stdout+r.stderr)[-600:] if r.returncode!=want else '',flush=True)
java('null'); run('first',''); run('from the spare','')
java('é \\"q\\"\\\\n\\n2'); run('another environment','é "q"\\n\n2'); run('the same again','é "q"\\n\n2')
java('null'); run('back',''); 
os.makedirs(d+'/src/main/java/org/apache/commons/lang3'); open(d+'/src/main/java/org/apache/commons/lang3/StringUtils.java','w').write('package org.apache.commons.lang3; public class StringUtils { public static boolean isBlank(CharSequence s) { return true; } }\n')
java('null','true'); run('a project class hides a library','')
java('wrong'); run('a failing test fails','',1)
