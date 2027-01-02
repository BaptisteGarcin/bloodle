# Incremental Java against Gradle's classes. Usage: python3 checks/incremental.py WORKDIR [steps [seed...]]
# Edits by hand, then a series drawn at random (random_java.py): `steps` of them for each seed.
# Run checks/spring.py WORKDIR java3 first: it prepares the Gradle wrapper used here.
import copy,glob,os,shutil,subprocess,sys
STEPS=int(sys.argv[2]) if len(sys.argv)>2 else 40; SEEDS=[int(a) for a in sys.argv[3:]] or [1]
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host,random_java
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
def check(label,expect=None,quiet=False,clean=False):
    """Builds both and compares the classes. `expect`: the classes bloodle writes, by simple name, or 'all'.
    True if it built. `clean`: against a full compile, which Gradle's own incremental one does not always equal: it
    takes a second class of one name, and misses a new class that takes over a name imported with `*`."""
    global GOOD
    before=written()
    G=subprocess.run([host.gradlew(S+'/sp-java3-w'),'--console=plain','classes','testClasses',*(['--rerun-tasks'] if clean else [])],cwd=g,capture_output=True,text=True)
    L=subprocess.run([X.B,'classes','testClasses'],cwd=b,env=E,capture_output=True,text=True); bad=[]
    if (G.returncode==0)!=(L.returncode==0): bad.append(f'exit {G.returncode}/{L.returncode} {(L.stdout+L.stderr)[-800:]}')
    if G.returncode==0:
        p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
    if expect is not None:
        after=written(); new=sorted(os.path.basename(f)[:-6] for f,t in after.items() if before.get(f)!=t)
        want=sorted(os.path.basename(f)[:-6] for f in after) if expect=='all' else sorted(expect.split())
        if new!=want: bad.append(f'wrote {new}, not {want}')
    GOOD=GOOD and not bad
    if bad or not quiet: print('DIFF' if bad else 'OK  ',label,*bad,flush=True)
    return G.returncode==0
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
edit(LIB+'Base.java','public int size()','public long size()'); check('a signature after Gradle','Base Base$Part Aside Impl Use Check')
by_gradle(); check('built by Gradle again')
edit(LIB+'Base.java','NAME = "base"','NAME = "root"'); check('a constant after Gradle','all')
# Sources whose folders don't say which classes are theirs: no state, so everything.
put(LIB+'odd/Far.java','package r;\npublic class Far { public int far() { return 1; } }\n'); check('a source away from its package')
by_gradle(); check('built by Gradle again')
edit(LIB+'odd/Far.java','return 1','return 2'); check('its first edit compiles everything','Alone Alone$1 Aside Base Base$Part Far Impl Named')
def gone(f):
    for d in g,b: os.remove(f'{d}/{f}')
# New and removed files, and a library's API seen from the application.
g,b=S+'/inc-n-g',S+'/inc-n-b'; start(); check('first build')
put(LIB+'Fresh.java','package p;\npublic class Fresh { public int f() { return 1; } }\n'); check('a new file','Fresh')
gone(LIB+'Fresh.java'); check('a removed file','')
put(LIB+'More.java','package p;\nclass More {}\n'); gone(LIB+'Alone.java'); check('one removed, one new','More')
put(LIB+'Twice.java','package p;\nclass Aside {}\n'); check('a new file with a class another has',clean=True)
gone(LIB+'Twice.java'); check('and without it',clean=True)
# `q.Other` imports `p.*`; the new `q.Base` is what `Use` names from now on, and it has no `Part`.
put(APP+'Base.java','package q;\npublic class Base {}\n'); check('a new file that takes over a name',clean=True)
gone(APP+'Base.java'); check('and gives it back',clean=True)
edit(LIB+'Impl.java','public String both','public int more() { return 1; }\n    public String both'); check('a method more in the library')
edit(LIB+'Named.java','default String name()','default CharSequence name()'); check('a default method that no longer fits')
edit(LIB+'Named.java','default CharSequence name()','default String name()'); check('and fits again')
gone(LIB+'Impl.java'); check('a removed file that others use')
put(LIB+'Impl.java',F[LIB+'Impl.java']); check('and back')
# Series of edits drawn at random, over two modules.
def series(seed,build,steps,lombok=None):
    global g,b,files,GOOD
    name=f'seed {seed}'+(' with Lombok' if lombok else '')
    g,b=f'{S}/inc-r{seed}{"l" if lombok else ""}-g',f'{S}/inc-r{seed}{"l" if lombok else ""}-b'
    P=random_java.Project(seed,bool(lombok))
    if lombok: random_java.repair(P,S+'/inc-try',os.path.join(os.environ['JAVA_HOME'],'bin','javac'),lombok)
    else: P.forget()
    for d in g,b:
        shutil.rmtree(d,ignore_errors=True); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
        X.put(d,{'settings.gradle':F['settings.gradle'],'build.gradle':build,'app/build.gradle':F['app/build.gradle'],'lib/build.gradle':''})
    files={}; was=GOOD; GOOD=True
    def write(new):
        global files
        for f in set(files)-set(new):
            for d in g,b: os.remove(f'{d}/{f}')
        for f,t in new.items():
            if files.get(f)!=t: put(f,t)
        files=new
    for step in range(steps+1):
        kept=copy.deepcopy((P.types,P.next))
        if step:
            P.log=[]
            for _ in range(P.r.choice([1,1,1,2,3])): P.edit()
        write(P.files())
        built=check(f'seed {seed} step {step} {P.log}',quiet=True,clean=True)
        if not GOOD: break
        # What does not build is undone.
        if not built: P.types,P.next=kept; write(P.files())
    print('OK  ' if GOOD else 'DIFF',f'{name}: {step} random edits',flush=True); GOOD=was and GOOD
for seed in SEEDS: series(seed,F['build.gradle'],STEPS)

# Lombok changes the classes it is given and writes no file, so those modules compile incrementally too.
LOMBOK='org.projectlombok:lombok:1.18.36'
F={'settings.gradle':F['settings.gradle'],'app/build.gradle':F['app/build.gradle'],'lib/build.gradle':'',
'build.gradle':F['build.gradle'].replace('  java {','  repositories { mavenCentral() }\n  dependencies { compileOnly "'+LOMBOK+'"; annotationProcessor "'+LOMBOK+'" }\n  java {'),
LIB+'Person.java':'package p;\n@lombok.Data\npublic class Person {\n    private String name;\n    private int age;\n}\n',
LIB+'Root.java':'package p;\n@lombok.experimental.SuperBuilder\npublic class Root { private int id; }\n',
LIB+'Leaf.java':'package p;\n@lombok.experimental.SuperBuilder\npublic class Leaf extends Root { private String tag; }\n',
LIB+'Plain.java':'package p;\npublic class Plain { public int one() { return 1; } }\n',
APP+'Use.java':'package q;\nimport p.*;\nimport lombok.val;\npublic class Use {\n    public String use(Person p) { val leaf = Leaf.builder().id(1).tag("t").build(); return p.getName() + p.getAge() + leaf; }\n}\n',
APP+'Other.java':'package q;\n@lombok.Getter\npublic class Other { private int two = 2; }\n'}
g,b=S+'/inc-l-g',S+'/inc-l-b'; start(); check('Lombok: first build',clean=True)
edit(APP+'Other.java','= 2','= 3'); check('Lombok: one body after Gradle','Other',clean=True)
edit(LIB+'Plain.java','return 1','return 10'); check('Lombok: a library body','Plain',clean=True)
edit(LIB+'Person.java','private int age','private long age'); check('Lombok: a field other modules read','Person Use',clean=True)
edit(LIB+'Root.java','private int id','private long id'); check('Lombok: a field of a parent builder',clean=True)
put(LIB+'Fresh.java','package p;\n@lombok.Value\npublic class Fresh { int f; }\n'); check('Lombok: a new file','Fresh',clean=True)
gone(LIB+'Fresh.java'); check('Lombok: a removed file','',clean=True)
edit(LIB+'Person.java','@lombok.Data','@lombok.Setter'); check('Lombok: getters others call go',clean=True)
edit(LIB+'Person.java','@lombok.Setter','@lombok.Data'); check('Lombok: and come back',clean=True)
# No input of the task, yet it changes what every class gets.
put('lombok.config','lombok.accessors.chain = true\n'); edit(LIB+'Plain.java','return 10','return 12'); check('Lombok: a new lombok.config','all',clean=True)
put(LIB+'Holder.java','package p;\nimport java.util.function.Supplier;\npublic class Holder { @lombok.experimental.Delegate private final Supplier<Person> from = Person::new; }\n'); check('Lombok: a delegate',clean=True)
edit(LIB+'Plain.java','return 12','return 11'); check('Lombok: with a delegate, the whole module','Holder Leaf Leaf$LeafBuilder Leaf$LeafBuilderImpl Person Plain Root Root$RootBuilder Root$RootBuilderImpl',clean=True)
jar=glob.glob(os.path.join(os.environ.get('GRADLE_USER_HOME') or os.path.expanduser('~/.gradle'),'caches/modules-2/files-2.1/org.projectlombok/lombok/1.18.36/*/lombok-1.18.36.jar'))[0]
build=F['build.gradle']
for seed in SEEDS: series(seed,build,STEPS//2,jar)
subprocess.run([X.B,'--stop'],env=E,capture_output=True)
sys.exit(0 if GOOD else 1)
