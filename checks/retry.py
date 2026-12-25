# Tests with Gradle's test-retry plugin, against Gradle: ones that pass, that pass at the second try, and that never do.
# Usage: python3 checks/retry.py WORKDIR, after checks/spring.py WORKDIR java3. checks/sets.py runs it too.
import os,shutil,subprocess,sys
if __name__=='__main__': sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
import spring as X,host
S=X.S; D={w:f'{S}/retry-{w}' for w in 'gb'}; OK=True
MODULE="""plugins { id 'java'; id 'org.gradle.test-retry' version '1.6.2' }
repositories { mavenCentral() }
dependencies { testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }
for (x in [1]) { test { useJUnitPlatform(); retry { %s } } }
"""
# Fails while there is no file `seen`, which it then makes; with a file `never`, it always fails. Not next to the build scripts:
# bloodle takes what is there for a part of them.
TEST="""import org.junit.jupiter.api.*; import java.nio.file.*;
class T { @Test void steady() { } @Test void shaky() throws Exception { boolean seen = Files.exists(Path.of("marks/seen")); if (!seen) Files.createFile(Path.of("marks/seen")); Assertions.assertTrue(seen && !Files.exists(Path.of("marks/never"))); } }
"""
F={'settings.gradle':"rootProject.name = 'retry'\ninclude 'again', 'strict', 'off'\n",'again/build.gradle':MODULE%'maxRetries = 2','strict/build.gradle':MODULE%'maxRetries = 2; failOnPassedAfterRetry = true','off/build.gradle':MODULE%'maxRetries = 0'}
F.update({m+'/src/test/java/T.java':TEST for m in ('again','strict','off')})
def step(label,module,seen,never,code,through):
    global OK
    bad=[]; out={}
    for w,d in D.items():
        for name,there in ('seen',seen),('never',never):
            p=f'{d}/{module}/marks/{name}'; os.makedirs(os.path.dirname(p),exist_ok=True)
            if os.path.exists(p): os.remove(p)
            if there: open(p,'w').close()
        with open(f'{d}/{module}/src/test/java/T.java','a') as f: f.write('// '+label+'\nclass Extra%d { }\n'%step.n)
        r=subprocess.run([host.gradlew(d),'--console=plain',f':{module}:test'] if w=='g' else [X.B,f':{module}:test'],cwd=d,env=dict(os.environ,BLOODLE_HOME=S+'/home'),capture_output=True,text=True,timeout=240); out[w]=r.stdout+r.stderr
        if r.returncode!=code: bad.append(f'{w}: exit {r.returncode}: {out[w][-1500:]}')
    step.n+=1
    if through is not None and ('using Gradle' in out['b'])!=through: bad.append(out['b'][:400])
    # Gradle writes down every try, and bloodle's second run starts afresh.
    if not through and not code and X.tests(D['g'])!=X.tests(D['b']): bad.append((X.tests(D['g']),X.tests(D['b'])))
    OK=OK and not bad; print('DIFF' if bad else 'OK  ',f'retry: {label}',*bad,flush=True)
step.n=0
def main():
    for d in D.values(): shutil.rmtree(d,ignore_errors=True); X.put(d,F); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    for m in 'again','strict','off': step(f'{m}, first build',m,True,False,0,None)
    step('all pass','again',True,False,0,False); step('one passes at the second try','again',False,False,0,True)
    step('bloodle again afterwards','again',True,False,0,False); step('one never passes','again',True,True,1,True)
    step('the second try does not count','strict',False,False,1,False); step('no second try','off',False,False,1,False)
    return OK
if __name__=='__main__': sys.exit(0 if main() else 1)
