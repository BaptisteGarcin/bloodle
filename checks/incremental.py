# Incremental Java against a full compile by Gradle. Usage: python3 checks/incremental.py WORKDIR
# Run checks/spring.py WORKDIR java3 first: it prepares the Gradle wrapper used here.
import glob,os,shutil,subprocess,sys
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
S=X.S; g,b=S+'/inc-g',S+'/inc-b'; E=dict(os.environ,BLOODLE_HOME=S+'/home'); GOOD=True
LIB='lib/src/main/java/p/'; APP='app/src/main/java/q/'
F={'settings.gradle':'rootProject.name = "inc"\ninclude "lib", "app"\n',
'build.gradle':'subprojects {\n  apply plugin: "java-library"\n  java { toolchain { languageVersion = JavaLanguageVersion.of(21) } }\n}\n',
'app/build.gradle':'dependencies { api project(":lib") }\n','lib/build.gradle':'',
LIB+'package-info.java':'/** Things. */\npackage p;\n',
LIB+'Base.java':'package p;\npublic class Base {\n    public static final String NAME = "base";\n    public int size() { return 1; }\n    public static class Part { public int n; }\n}\nclass Aside {}\n',
LIB+'Named.java':'package p;\npublic interface Named { default String name() { return "n"; } }\n',
LIB+'Impl.java':'package p;\npublic class Impl extends Base implements Named {\n    public String both() { return name() + NAME + size(); }\n}\n',
LIB+'Alone.java':'package p;\npublic class Alone { public String say() { return new Object() { public String toString() { return "alone"; } }.toString(); } }\n',
APP+'Use.java':'package q;\nimport p.*;\npublic class Use {\n    public String use(Impl i) { return i.both() + new Base.Part().n + i.size(); }\n}\n',
APP+'Other.java':'package q;\npublic class Other { public int two() { return 2; } }\n',
'app/src/test/java/q/Check.java':'package q;\nclass Check { String check() { return new Use().use(new p.Impl()) + new Other().two(); } }\n'}
def written():
    return {os.path.relpath(f,b):os.stat(f).st_mtime_ns for f in glob.glob(b+'/*/build/classes/java/*/**/*.class',recursive=True)}
def check(label,expect=None):
    """Builds both and compares the classes. `expect`: the classes bloodle writes, by simple name, or 'all'."""
    global GOOD
    before=written()
    G=subprocess.run([host.gradlew(S+'/sp-java3-w'),'--console=plain','classes','testClasses'],cwd=g,capture_output=True,text=True)
    L=subprocess.run([X.B,'classes','testClasses'],cwd=b,env=E,capture_output=True,text=True); bad=[]
    if (G.returncode==0)!=(L.returncode==0): bad.append(f'exit {G.returncode}/{L.returncode} {(L.stdout+L.stderr)[-800:]}')
    if G.returncode==0:
        p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
    if expect is not None:
        after=written(); new=sorted(os.path.basename(f)[:-6] for f,t in after.items() if before.get(f)!=t)
        want=sorted(os.path.basename(f)[:-6] for f in after) if expect=='all' else sorted(expect.split())
        if new!=want: bad.append(f'wrote {new}, not {want}')
    GOOD=GOOD and not bad; print('DIFF' if bad else 'OK  ',label,*bad,flush=True)
def edit(f,old,new):
    for d in g,b:
        t=open(f'{d}/{f}').read(); assert old in t,(f,old); open(f'{d}/{f}','w').write(t.replace(old,new,1))
def put(f,text):
    for d in g,b: os.makedirs(os.path.dirname(f'{d}/{f}'),exist_ok=True); open(f'{d}/{f}','w').write(text)
def by_gradle():
    """The next build runs in Gradle, whose classes bloodle takes over."""
    put('build.gradle',open(g+'/build.gradle').read()+'// again\n')
def start():
    for d in g,b: X.put(d,F); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
# The first edit after a build Gradle did compiles what changed, and no more.
start(); check('first build')
edit(APP+'Other.java','return 2','return 3'); check('one body after Gradle','Other')
by_gradle(); check('built by Gradle again')
edit('app/src/test/java/q/Check.java','two()','two() + 1'); check('a test after Gradle','Check')
by_gradle(); edit(LIB+'Alone.java','"alone"','"lone"'); check('built by Gradle again, with a change')
edit(LIB+'Base.java','return 1','return 10'); check('a library body after Gradle','Base Base$Part Aside')
by_gradle(); check('built by Gradle again')
edit(LIB+'Base.java','public int size()','public long size()'); check('a signature after Gradle','Base Base$Part Aside Impl Use Other Check')
by_gradle(); check('built by Gradle again')
edit(LIB+'Base.java','NAME = "base"','NAME = "root"'); check('a constant after Gradle','all')
# Sources whose folders don't say which classes are theirs: no state, so everything.
put(LIB+'odd/Far.java','package r;\npublic class Far { public int far() { return 1; } }\n'); check('a source away from its package')
by_gradle(); check('built by Gradle again')
edit(LIB+'odd/Far.java','return 1','return 2'); check('its first edit compiles everything','Alone Alone$1 Aside Base Base$Part Far Impl Named')
subprocess.run([X.B,'--stop'],env=E,capture_output=True)
sys.exit(0 if GOOD else 1)
