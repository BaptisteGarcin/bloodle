# An Android app next to a plain Kotlin module: the app is Gradle's, the module is not. Usage: python3 checks/android.py WORKDIR
# Needs an Android SDK in ANDROID_HOME (copied first: the Android plugin installs what it misses), and checks/spring.py WORKDIR java3 run before.
import glob,os,re,shutil,subprocess,sys,time
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X
sdk=X.S+'/android-sdk'
for part in 'platforms','licenses','build-tools':
    if not os.path.exists(f'{sdk}/{part}'): shutil.copytree(f"{os.environ['ANDROID_HOME']}/{part}",f'{sdk}/{part}',symlinks=True)
os.environ['ANDROID_HOME']=sdk; os.environ.pop('ANDROID_SDK_ROOT',None)
api=max(int(p.rsplit('-',1)[1]) for p in glob.glob(sdk+'/platforms/android-*') if p.rsplit('-',1)[1].isdigit())
F={'settings.gradle.kts':'pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }\ndependencyResolutionManagement { repositories { google(); mavenCentral() } }\nrootProject.name = "droid"\ninclude("app", "domain")\n',
'gradle.properties':'org.gradle.jvmargs=-Xmx2g\n','local.properties':f'sdk.dir={sdk}\n',
'build.gradle.kts':'plugins {\n  id("com.android.application") version "8.9.2" apply false\n  kotlin("android") version "2.1.0" apply false\n  kotlin("jvm") version "2.1.0" apply false\n}\n',
'app/build.gradle.kts':f'plugins {{ id("com.android.application"); kotlin("android") }}\nandroid {{\n  namespace = "com.ex"\n  compileSdk = {api}\n  defaultConfig {{ applicationId = "com.ex"; minSdk = 26 }}\n  compileOptions {{ sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }}\n}}\nkotlin {{ jvmToolchain(21); compilerOptions {{ jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 }} }}\ndependencies {{ implementation(project(":domain")) }}\n',
'app/src/main/AndroidManifest.xml':'<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application android:label="x"/></manifest>\n',
'app/src/main/kotlin/App.kt':'package com.ex\nclass App : android.app.Activity() { val n = double(2) }\n',
'domain/build.gradle.kts':'plugins { kotlin("jvm") }\nkotlin { jvmToolchain(21); compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }\njava { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }\ndependencies { testImplementation("org.junit.jupiter:junit-jupiter:5.11.3") }\ntasks.test { useJUnitPlatform() }\n',
'domain/src/main/kotlin/D.kt':'package com.ex\nfun double(x: Int) = x * 2\n','domain/src/test/kotlin/T.kt':'package com.ex\nimport org.junit.jupiter.api.*\nclass T { @Test fun t() = Assertions.assertEquals(4, double(2)) }\n'}
g,b=X.S+'/an-g',X.S+'/an-b'
for d in g,b: X.put(d,F); shutil.copytree(X.S+'/sp-java3-w',d,dirs_exist_ok=True)
def step(name,args,edit=None,alone=True):
    if edit:
        for d in g,b: p=f'{d}/domain/src/main/kotlin/D.kt'; t=open(p).read(); open(p,'w').write(t.replace(*edit))
    time.sleep(2); t=time.time(); G=subprocess.run([g+'/gradlew','--console=plain',*args],cwd=g,capture_output=True,text=True); t1=time.time(); L=subprocess.run([X.B,*args],cwd=b,env=dict(os.environ,BLOODLE_HOME=X.S+'/home'),capture_output=True,text=True); t2=time.time(); bad=[]
    if G.returncode or L.returncode: bad.append(f'exit {G.returncode}/{L.returncode} {(G.stdout+G.stderr)[-700:]} {(L.stdout+L.stderr)[-700:]}')
    if alone is not None and ('using Gradle' in L.stderr)==alone: bad.append(L.stderr[:300])
    if X.tests(g)!=X.tests(b) or not X.tests(g) and 'test' in args[0]: bad.append((X.tests(g),X.tests(b)))
    p,q=X.tree(g+'/domain'),X.tree(b+'/domain'); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]
    # Gradle must have found nothing to do either.
    if alone and 'app' in args[0] and re.search(r'> Task \S+\n',G.stdout): bad.append('Gradle had work: '+' '.join(re.findall(r'> Task (\S+)\n',G.stdout)))
    if 'assemble' in args[0] and len(glob.glob(b+'/app/build/outputs/apk/debug/*.apk'))!=1: bad.append('no APK')
    print('DIFF' if bad else 'OK  ',f'{name:32}',f'{t1-t:.2f}s/{t2-t1:.2f}s',*bad,flush=True)
step('plain module, first',[':domain:test'],alone=None); step('plain module, one line',[':domain:test'],('x * 2','2 * x')); step('plain module, again',[':domain:test'],('2 * x','x + x'))
step('the app',[':app:assembleDebug'],alone=False); step('the app, again',[':app:assembleDebug']); step('the app, one line',[':app:assembleDebug'],('x + x','x * 2'),alone=False); step('the app, again',[':app:assembleDebug'])
for d in g,b: os.makedirs(d+'/app/src/debug/kotlin'); open(d+'/app/src/debug/kotlin/More.kt','w').write('package com.ex\nclass More\n')
step('a file in a new folder',[':app:assembleDebug'],alone=False); step('the app, again',[':app:assembleDebug'])
