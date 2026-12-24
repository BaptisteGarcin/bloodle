# Edits a Spring Boot project and compares every step with Gradle, then starts it. Usage: python3 checks/spring_edits.py WORKDIR
import os,re,signal,subprocess,sys,time,urllib.request
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X
S,B=X.S,X.B; files,_=X.CASES['multi']; g,b=S+'/se-g',S+'/se-b'; X.put(g,files); X.put(b,files); W=S+'/sp-multi-w/gradlew'
E=dict(os.environ,BLOODLE_HOME=S+'/home')
def step(name,edit=None,args=('build',)):
    if edit:
        f,o,n=edit
        for d in g,b: p=f'{d}/{f}'; t=open(p).read(); assert o in t; open(p,'w').write(t.replace(o,n))
    t=time.time(); G=subprocess.run([W,'--console=plain',*args],cwd=g,capture_output=True,text=True); t1=time.time()
    L=subprocess.run([B,'--no-fallback',*args],cwd=b,env=E,capture_output=True,text=True); t2=time.time()
    bad=[]
    if G.returncode!=L.returncode: bad.append(f'exit {G.returncode}/{L.returncode} {(G.stdout+G.stderr)[-500:]} {(L.stdout+L.stderr)[-500:]}')
    if not G.returncode:
        p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+X.jars(g,b)
    if X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
    print('DIFF' if bad else 'OK  ',f'{name:34}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*bad,flush=True)
if not os.path.exists(W): sys.exit('run checks/spring.py WORKDIR multi first')
step('clean build'); step('no change')
step('one line in the web module',('web/src/main/kotlin/Web.kt','"y"','"z"'))
step('test follows',('web/src/test/kotlin/WebTest.kt','x,y','x,z'))
step('one line in the library',('core/src/main/kotlin/Item.kt','Joiner.on(",")','Joiner.on(","   ).skipNulls()'))
step('catalog: library version',('gradle/libs.versions.toml','33.4.0-jre','33.3.1-jre'))
step('gradle.properties',('gradle.properties','release=7','release=8'))
step('serialized class changes',('core/src/main/kotlin/Item.kt','val tags: List<String>)','val tags: List<String>, val n: Int = 1)'))
step('-P on the command line',None,('assemble','-Prelease=99'))
port='18473'; p=subprocess.Popen([B,'--no-fallback','bootRun'],cwd=b,env=dict(E,SERVER_PORT=port),stdout=subprocess.PIPE,stderr=subprocess.STDOUT,text=True,start_new_session=True)
got=''
for _ in range(60):
    try: got=urllib.request.urlopen(f'http://127.0.0.1:{port}/item',timeout=2).read().decode(); break
    except OSError: time.sleep(.5)
os.killpg(p.pid,signal.SIGTERM); p.wait(20)
print('OK  ' if got=='x,z' else 'DIFF','bootRun answers',repr(got))
j=[f for f in os.listdir(b+'/web/build/libs') if f.endswith('99.jar')][0]
p=subprocess.Popen([os.environ['JAVA_HOME']+'/bin/java','-jar',b+'/web/build/libs/'+j],env=dict(E,SERVER_PORT=port),stdout=subprocess.DEVNULL); got=''
for _ in range(60):
    try: got=urllib.request.urlopen(f'http://127.0.0.1:{port}/item',timeout=2).read().decode(); break
    except OSError: time.sleep(.5)
p.terminate(); p.wait(20); print('OK  ' if got=='x,z' else 'DIFF','java -jar answers',repr(got))
