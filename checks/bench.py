# Compares bloodle with Gradle 8.8. Usage: python3 checks/bench.py WORKDIR
# WORKDIR is an existing scratch directory; JAVA_HOME must be a JDK 21.
import subprocess,os,shutil,sys,time,statistics as st
S=sys.argv[1]; H=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
G=H+'/fixtures/multi/gradlew'; B=H+'/dist/bin/bloodle'
src=H+'/fixtures/multi'; env=dict(os.environ,BLOODLE_HOME=S+'/bhome')
D={'gradle':S+'/bg','bloodle':S+'/bb'}
for d in D.values():
    shutil.rmtree(d,ignore_errors=True); shutil.copytree(src,d,ignore=shutil.ignore_patterns('build','.gradle','.kotlin'))
    k=d+'/core/src/main/kotlin/demo/gen'; j=d+'/core/src/main/java/demo/gen'; os.makedirs(k); os.makedirs(j)
    for i in range(300):
        prev=f'S{i-1}' if i%10 else 'Any'
        open(f'{k}/S{i}.kt','w').write(f'package demo.gen\ndata class D{i}(val a: Int, val b: String, val c: List<Int>)\nclass S{i} {{\n'+''.join(f'    fun f{m}(d: D{i}): Int = d.c.filter {{ it > {m} }}.map {{ it * d.a }}.sum() + d.b.length\n' for m in range(12))+(f'    fun g(p: {prev}): Int = p.f1(D{i-1}(1, "x", listOf(1)))\n' if i%10 else '')+'}\n')
    for i in range(100): open(f'{j}/J{i}.java','w').write(f'package demo.gen;\npublic class J{i} {{\n'+''.join(f'  public int f{m}(int x) {{ return x * {m} + {i}; }}\n' for m in range(12))+'}\n')
def go(k,*a):
    c=[G,'--console=plain','--offline'] if k=='gradle' else [B,'--no-fallback']
    t=time.time(); p=subprocess.run(c+list(a),cwd=D[k],env=env,capture_output=True,text=True); 
    if p.returncode: print(k,a,(p.stdout+p.stderr)[-800:]); sys.exit(1)
    return time.time()-t
n=0
def sub(path,f):
    for d in D.values(): p=d+'/'+path; s=open(p).read(); open(p,'w').write(f(s))
def series(name,edit,reps,*args):
    r={'gradle':[],'bloodle':[]}
    for i in range(reps):
        global n; n+=1
        if edit: edit(n)
        for k in (('gradle','bloodle') if i%2 else ('bloodle','gradle')): r[k].append(go(k,*args))
    g,b=(st.median(r[k]) for k in ('gradle','bloodle')); print(f'{name:34} gradle {g:6.2f}s  bloodle {b:6.2f}s  x{g/b:.1f}   ranges {min(r["gradle"]):.2f}-{max(r["gradle"]):.2f} / {min(r["bloodle"]):.2f}-{max(r["bloodle"]):.2f}',flush=True)
import re
for k in D: go(k,'build'); go(k,'clean','build')
series('no change (build)',None,5,'build')
series('1 Kotlin line, classes',lambda n:sub('core/src/main/kotlin/demo/gen/S5.kt',lambda s:re.sub(r'it > 3\d*',f'it > 3{n}',s)),5,'classes')
series('1 Kotlin line, build + tests',lambda n:sub('core/src/main/kotlin/demo/gen/S5.kt',lambda s:re.sub(r'it > 3\d*',f'it > 3{n}',s)),4,'build')
series('1 Java line, classes',lambda n:sub('core/src/main/java/demo/gen/J5.java',lambda s:re.sub(r'x \* 3\d* ',f'x * 3{n} ',s)),4,'classes')
series('new Kotlin method, classes',lambda n:sub('core/src/main/kotlin/demo/gen/S5.kt',lambda s:s.rstrip()[:-1]+f'    fun n{n}() = {n}\n}}\n'),4,'classes')
series('clean build',None,3,'clean','build')
