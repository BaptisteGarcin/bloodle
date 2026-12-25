# error-prone and NullAway in javac, and code that uses the library of the JDK it is compiled with, against Gradle.
# Usage: python3 checks/errorprone.py WORKDIR, after checks/spring.py WORKDIR java3. checks/processors.py runs it too.
import os,shutil,subprocess,sys,time
if __name__=='__main__': sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__)))
import spring as X,host
M='src/main/java/p/'
F={'settings.gradle':"rootProject.name = 'ep'\n",'build.gradle':"""plugins { id 'java'; id 'net.ltgt.errorprone' version '4.3.0' }
repositories { mavenCentral() }
java { toolchain { languageVersion = JavaLanguageVersion.of(21) }; sourceCompatibility = 17; targetCompatibility = 17 }
dependencies { errorprone 'com.google.errorprone:error_prone_core:2.38.0'; errorprone 'com.uber.nullaway:nullaway:0.12.7'; implementation 'org.jspecify:jspecify:1.0.0'
  testImplementation 'org.junit.jupiter:junit-jupiter:5.11.3'; testRuntimeOnly 'org.junit.platform:junit-platform-launcher' }
tasks.named('compileJava') { options.errorprone { disableAllChecks = true; option('NullAway:AnnotatedPackages', 'p'); error('NullAway'); warn('ReferenceEquality') } }
tasks.named('compileTestJava') { options.errorprone.enabled = false }
test { useJUnitPlatform() }
""",
M+'A.java':'package p; import org.jspecify.annotations.*;\npublic class A {\n  public static @Nullable String find(int i) { return i > 0 ? "a" : null; }\n  static int n() { return 1; }\n}\n',
# There since Java 21, though this is Java 17.
M+'B.java':'package p; import java.util.*;\npublic class B {\n  public static int last(List<Integer> l) { return l.getLast(); }\n  static int n() { return 1; }\n}\n',
M+'C.java':'package p;\npublic class C {\n  public static int length() { String s = A.find(1); return s == null ? 0 : s.length(); }\n  static String text() { return ""; }\n  static int size() { return text().length(); }\n}\n',
'src/test/java/p/T.java':'package p; import org.junit.jupiter.api.*;\nclass T { @Test void t() { Assertions.assertEquals(1, C.length()); Assertions.assertEquals(2, B.last(java.util.List.of(1, 2))); } }\n'}
def said(d,r): return sorted({l.strip().replace(os.path.realpath(d),'').replace(d,'').lstrip('/') for l in (r.stdout+r.stderr).replace('\\','/').splitlines() if ': error:' in l or ': warning:' in l and '[options]' not in l})
def check():
    S=X.S; g,b=S+'/ep-g',S+'/ep-b'; ok=True; E=dict(os.environ,BLOODLE_HOME=S+'/home')
    for d in g,b: X.put(d,F); shutil.copytree(S+'/sp-java3-w',d,dirs_exist_ok=True)
    def step(label,edit=None,fails=False,alone=True):
        nonlocal ok
        if edit:
            for d in g,b: p=f'{d}/{edit[0]}'; t=open(p).read(); assert edit[1] in t; open(p,'w').write(t.replace(*edit[1:]))
        time.sleep(1.1); t=time.time(); G=subprocess.run([host.gradlew(g),'--console=plain','build'],cwd=g,capture_output=True,text=True); t1=time.time(); L=subprocess.run([X.B,'build'],cwd=b,env=E,capture_output=True,text=True); t2=time.time(); bad=[]
        if (G.returncode!=0)!=fails or (L.returncode!=0)!=fails: bad.append(f'exit {G.returncode}/{L.returncode} {(G.stdout+G.stderr)[-600:]} {(L.stdout+L.stderr)[-1200:]}')
        if alone and 'using Gradle' in L.stderr: bad.append(L.stderr[:300])
        # After a failed compile bloodle starts afresh, and shows again what Gradle showed before.
        if alone and (not set(said(g,G))<=set(said(b,L)) or label in ('one line','a warning','a null') and said(g,G)!=said(b,L)): bad.append((said(g,G),said(b,L)))
        if fails and not said(b,L): bad.append('no error shown')
        if not fails:
            p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+X.jars(g,b)
            if X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
        ok=ok and not bad; print('DIFF' if bad else 'OK  ',f'error-prone {label:34}{t1-t:.2f}s/{t2-t1:.2f}s',*bad,flush=True)
    step('first build',alone=False); step('no change'); step('one line',(M+'A.java','return 1;','return 2;'))
    step('a warning',(M+'B.java','return 1;','return new String("x") == new String("y") ? 1 : 2;'))
    step('a null',(M+'C.java','return s == null ? 0 : s.length();','return s.length();'),fails=True)
    step('put right',(M+'C.java','return s.length();','return s == null ? 0 : s.length();'))
    # Compiles only what changed, and still sees that code elsewhere may now meet a null.
    step('a null for another class',(M+'C.java','String s = A.find(1); return s == null','String s = A.find(1); return A.some().isEmpty() || s == null') ,fails=True)
    step('which now exists',(M+'A.java','  static int n()','  public static String some() { return "x"; }\n  static int n()'))
    step('and may be null',(M+'A.java','public static String some()','public static @Nullable String some()'),fails=True)
    return ok
if __name__=='__main__': sys.exit(0 if check() else 1)
