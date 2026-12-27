# Open source projects as they are, against their own Gradle: what is built, the tests, the times. Usage: python3 checks/projects.py WORKDIR [name...]
# Needs JDK 17 and 21. EDITS is how many runs each timing is the median of (3), after one more edit that is not counted. With BLOODLE_KC, Kotlin projects are built with kc as well.
import hashlib,os,re,shutil,statistics,subprocess,sys,time
S=os.path.abspath(sys.argv[1]); names=sys.argv[2:]; sys.argv=['x',S]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
EDITS=int(os.environ.get('EDITS','3')); KC=os.environ.get('BLOODLE_KC','')
JDKS=','.join(v for k,v in sorted(os.environ.items()) if re.match(r'JAVA_HOME_\d+_',k))
PROJECTS={
'petclinic':('spring-projects/spring-petclinic','3be767b4d6ebde5e331302c546d31a3e6884737c','src/main/java/org/springframework/samples/petclinic/owner/Owner.java',['classes','test']),
'petclinic-kotlin':('spring-petclinic/spring-petclinic-kotlin','a2a84574c73051783dbe6ef8dc02490a47ebc0c0','src/main/kotlin/org/springframework/samples/petclinic/owner/Owner.kt',['classes','test']),
'resilience4j':('resilience4j/resilience4j','2671d78c7b9852f9947199a932b26e050c0c6d65','resilience4j-core/src/main/java/io/github/resilience4j/core/ClassUtils.java',[':resilience4j-core:classes',':resilience4j-core:test']),
'moshi':('square/moshi','fda59acd68a0fc884c16f659fcaa899d67d3e7ec','moshi/src/main/java/com/squareup/moshi/JsonClass.kt',[':moshi:classes', ':moshi:test']),
'ktlint':('pinterest/ktlint','cfb5f4de1e8ae2ead7de1aab2ac652c872ea2664','ktlint-rule-engine/src/main/kotlin/io/github/ktlint/core/rule/engine/api/Code.kt',[':ktlint-rule-engine:classes', ':ktlint-rule-engine:test']),
'caffeine':('ben-manes/caffeine','61486da57677e732de95b5fc27a20c185e0d8214','caffeine/src/main/java/com/github/benmanes/caffeine/cache/stats/CacheStats.java',[':caffeine:classes']),
'micrometer':('micrometer-metrics/micrometer','be69208515f3ba0e265537b9cf9298e394e5be5c','micrometer-commons/src/main/java/io/micrometer/common/util/StringUtils.java',[':micrometer-commons:classes', ':micrometer-commons:test']),
}
def git(*a): subprocess.run(['git',*a],check=True,capture_output=True)
def fetch(name,repo,commit):
    d=f'{S}/src-{name}'
    if not os.path.exists(d+'/.git/bloodle-ready'):
        shutil.rmtree(d,ignore_errors=True); git('init','-q',d); git('-C',d,'fetch','-q','--depth','1','https://github.com/'+repo,commit); git('-C',d,'checkout','-q','FETCH_HEAD'); open(d+'/.git/bloodle-ready','w').close()
    return d
def edit(f,i):
    t=open(f,encoding='utf-8').read()
    if f.endswith('.kt'): t+=f'\ninternal fun bloodle{i}(name: String) = name + "{i}"\n'
    else: k=t.rstrip().rfind('}'); t=t[:k]+f'\n    static int bloodle{i}(int n) {{\n        return n + {i};\n    }}\n'+t[k:]
    open(f,'w',encoding='utf-8').write(t)
SHAPES={}
def shape(f):
    # bloodle may use a newer javac for the same level: its code differs a little, what others see of the class does not.
    # Asking javap takes a JVM each time, and few classes change from one step to the next.
    k=hashlib.sha256(open(f,'rb').read()).digest()
    if k not in SHAPES: SHAPES[k]=subprocess.run([os.environ['JAVA_HOME']+'/bin/javap','-p','-s','-constants',f],capture_output=True,text=True).stdout
    return SHAPES[k]
def differences(g,b):
    p,q=X.tree(g),X.tree(b); out=[f'{k}: only one has it' for k in sorted(set(p)^set(q))]
    for k in sorted(set(p)&set(q)):
        # The SBOM has a serial number and a time. Spring's generated test contexts hold random names.
        if p[k]==q[k] or '/sbom/' in k or '/aotTest/' in k: continue
        if not k.endswith('.class') or shape(f'{g}/{k}')!=shape(f'{b}/{k}'): out.append(k+': differs')
    # Some parameterized tests are named after an object's address.
    named=lambda d: sorted((c,re.sub(r'@[0-9a-f]+\b','@',n),*r) for c,n,*r in X.tests(d))
    if named(g)!=named(b): out.append('tests differ')
    return out
GOOD=True
def main():
    global GOOD
    rows=[]
    # Testcontainers finds Docker's socket whatever DOCKER_HOST says. GitHub's machines are thrown away afterwards.
    if os.environ.get('GITHUB_ACTIONS')=='true' and sys.platform=='linux': subprocess.run(['sudo','systemctl','stop','docker.socket','docker.service'])
    for name,(repo,commit,file,goals) in PROJECTS.items():
        if names and name not in names: continue
        src=fetch(name,repo,commit); tools=['gradle','bloodle']+(['kc'] if KC and file.endswith('.kt') else [])
        D={t:f'{S}/{name}-{t}' for t in tools}
        # Containers would time their download: tests that need Docker are skipped on both sides.
        # Each with a worker of its own: one keeps a test JVM ready for the last project only, and two copies in turn would never have it.
        E={t:dict(os.environ,BLOODLE_HOME=f'{S}/home-{t}',DOCKER_HOST='tcp://127.0.0.1:1') for t in tools}
        for t in tools: E[t].pop('BLOODLE_KC',None)
        if 'kc' in tools: E['kc']['BLOODLE_KC']=KC
        for d in D.values():
            shutil.rmtree(d,ignore_errors=True); shutil.copytree(src,d,symlinks=True)
            with open(d+'/gradle.properties','a') as f: f.write('\norg.gradle.caching=false\n'+(f'org.gradle.java.installations.paths={JDKS}\n' if JDKS else ''))
        edits=0
        for goal in goals:
            took={}
            def step(label,native=True):
                global GOOD
                line=[]; bad=[]
                # Whoever comes next pays for what the one before left running: a JVM closing down, another getting ready.
                turn=len(took.get(('gradle','edit'),[]))%len(tools)
                for t in tools[turn:]+tools[:turn]:
                    if label.startswith('edit') and goal.endswith('test'): time.sleep(5)
                    a=time.time(); r=subprocess.run([host.gradlew(D[t]),'--console=plain',goal] if t=='gradle' else [X.B,goal],cwd=D[t],env=E[t],capture_output=True,text=True,timeout=900); s=time.time()-a
                    took.setdefault((t,label.split()[0]),[]).append(s); line.append(f'{t} {s:.2f}s')
                    if r.returncode: bad.append(f'{t} exits {r.returncode}: {(r.stdout+r.stderr)[-1500:]}')
                    if t!='gradle' and native and 'using Gradle' in r.stderr: bad.append(r.stderr[:300])
                    if t=='kc' and label.startswith('edit'): line+=[l for l in r.stdout.splitlines() if 'kc left this' in l][:1]
                for t in tools[1:]:
                    found=differences(D['gradle'],D[t]); classes=[x for x in found if t=='kc' and '.class: ' in x]
                    # Another compiler names what it generates its own way: counted, not refused.
                    if classes: line.append(f'{len(classes)} classes of kc named or shaped otherwise')
                    bad+=[f'{t}: {x}' for x in found if x not in classes][:6]
                GOOD=GOOD and not bad; print('DIFF' if bad else 'OK  ',f'{name} {goal} {label}: '+', '.join(line),*bad,flush=True)
            step('first',native=False)
            # The same for tests: once is enough to see that they do not run again.
            for _ in range(EDITS if goal==goals[0] else 1): step('nothing')
            for i in range(EDITS+1):
                edits+=1
                for d in D.values(): edit(f'{d}/{file}',edits)
                step(f'edit {i}' if i else 'edit 0, not counted')
            for label in 'nothing','edit': rows.append((name,goal,label,len(X.tests(D['gradle'])),*[f'{t} {statistics.median(took[t,label][-EDITS:]):.2f}s' for t in tools]))
    for t in 'bloodle','kc': subprocess.run([X.B,'--stop'],env=dict(os.environ,BLOODLE_HOME=f'{S}/home-{t}'),capture_output=True)
    print('\nMedians:'); [print(*r,sep=' | ') for r in rows]
if __name__=='__main__': main(); sys.exit(0 if GOOD else 1)
