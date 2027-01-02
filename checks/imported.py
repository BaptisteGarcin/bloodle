# Builds bloodle reads through Gradle once: loops, custom tasks, buildSrc and in-house plugins. Usage: python3 checks/imported.py WORKDIR
# Run checks/spring.py WORKDIR java3 first: it prepares the Gradle wrapper used here.
import os,sys
sys.argv=[sys.argv[0],sys.argv[1]]; sys.path.insert(0,os.path.dirname(os.path.abspath(__file__))); import spring as X,host
F=dict(X.CASES['multi'][0])
F.update({'buildSrc/build.gradle.kts':'plugins { `kotlin-dsl` }\nrepositories { mavenCentral(); gradlePluginPortal() }\ndependencies { implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:2.1.0") }\n',
'buildSrc/src/main/kotlin/house.conventions.gradle.kts':'plugins { id("org.jetbrains.kotlin.jvm") }\nkotlin { jvmToolchain(21); compilerOptions { freeCompilerArgs.add("-Xjsr305=strict") } }\ntasks.withType<Test>().configureEach { useJUnitPlatform(); systemProperty("mode", "check") }\n',
'buildSrc/src/main/kotlin/Stamp.kt':'import org.gradle.api.*\nimport org.gradle.api.file.*\nimport org.gradle.api.tasks.*\nabstract class Stamp : DefaultTask() {\n  @get:InputFile abstract val from: RegularFileProperty\n  @get:OutputDirectory abstract val into: DirectoryProperty\n  @TaskAction fun go() { into.file("Names.kt").get().asFile.writeText("package com.shop\\nval NAMES = listOf(" + from.get().asFile.readLines().filter { it.isNotBlank() }.joinToString { "\\"$it\\"" } + ")\\n") }\n}\n',
'buildSrc/src/main/kotlin/Note.kt':'import org.gradle.api.*\nimport org.gradle.api.file.*\nimport org.gradle.api.tasks.*\nabstract class Note : DefaultTask() {\n  @get:InputFile abstract val from: RegularFileProperty\n  @get:OutputFile abstract val into: RegularFileProperty\n  @TaskAction fun go() { into.get().asFile.writeText("noted " + from.get().asFile.readText()) }\n}\n',
'web/data/names.txt':'x\ny\n'})
F['build.gradle.kts']=F['build.gradle.kts'].replace('    alias(libs.plugins.kotlin.jvm) apply false\n','').replace('alias(libs.plugins.kotlin.spring) apply false','id("org.jetbrains.kotlin.plugin.spring") version "2.1.0" apply false')
F['core/build.gradle.kts']='''plugins {
    id("house.conventions")
    id("org.jetbrains.kotlin.plugin.serialization") version "2.1.0"
}
dependencies {
    for (lib in listOf("com.google.guava:guava:33.4.0-jre", "org.apache.commons:commons-lang3:3.17.0")) { api(lib) }
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3")
    testImplementation("org.junit.jupiter:junit-jupiter:5.11.3")
}
'''
F['web/build.gradle.kts']=F['web/build.gradle.kts'].replace('    alias(libs.plugins.kotlin.jvm)\n','    id("house.conventions")\n').replace('alias(libs.plugins.kotlin.spring)','id("org.jetbrains.kotlin.plugin.spring")').replace('kotlin { jvmToolchain(21) }\n','')+'''
val stamp = tasks.register<Stamp>("stamp") { from = layout.projectDirectory.file("data/names.txt"); into = layout.buildDirectory.dir("generated/stamp") }
kotlin.sourceSets.main { kotlin.srcDir(stamp) }
'''
F['web/src/main/kotlin/Web.kt']=F['web/src/main/kotlin/Web.kt'].replace('listOf("x", "y")','NAMES')
# Transformed resources, a custom archive and a task that only prints: all Gradle's, in the middle of the build.
F['web/build.gradle.kts']+="""
tasks.processResources { filesMatching("application.properties") { expand("release" to project.version) } }
val bundle = tasks.register<Zip>("bundle") { from(sourceSets.main.get().output.classesDirs); from("data"); archiveFileName = "bundle.zip"; destinationDirectory = layout.buildDirectory.dir("bundle") }
tasks.assemble { dependsOn(bundle) }
// A resource computed from another task's result, and a task that asks to run each time and does not say what it reads.
val note = tasks.register<Note>("note") { dependsOn(tasks.compileKotlin); from = layout.projectDirectory.file("data/names.txt"); into = layout.buildDirectory.file("note/note.txt") }
val always = tasks.register("always") {
    val names = file("data/names.txt"); val copy = layout.buildDirectory.file("always/always.txt")
    outputs.file(copy); outputs.upToDateWhen { false }
    doLast { copy.get().asFile.writeText(names.readText()) }
}
tasks.processResources { from(note.flatMap { it.into }.map { it.asFile }); from(always) }
// A plain deletion in the build folder, which bloodle does itself, and one of whatever is there, which stays Gradle's.
val sweep = tasks.register<Delete>("sweep") { delete(layout.buildDirectory.file("swept/index"), layout.buildDirectory.dir("stale")) }
val scan = tasks.register<Delete>("scan") { delete(fileTree(layout.buildDirectory) { include("scanned/*.tmp") }) }
tasks.assemble { dependsOn(sweep, scan) }
"""
F['web/src/main/resources/application.properties']='shop.release=${release}\n'
def main():
    import glob,json,re,shutil,subprocess,time,zipfile
    S=X.S; g,b=S+'/im-g',S+'/im-b'; W=S+'/sp-java3-w'
    for d in g,b: X.put(d,F); shutil.copytree(W,d,dirs_exist_ok=True)
    E=dict(os.environ,BLOODLE_HOME=S+'/home')
    def step(name,edit=None,args=('build',),alone=True):
        if edit:
            f,o,n=edit
            for d in g,b:
                p=f'{d}/{f}'; t=open(p).read() if os.path.exists(p) else ''; assert o in t; open(p,'w').write(t.replace(o,n) if o else n)
        time.sleep(2); t=time.time(); G=subprocess.run([host.gradlew(g),'--console=plain',*args],cwd=g,capture_output=True,text=True); t1=time.time()
        L=subprocess.run([X.B,*args],cwd=b,env=E,capture_output=True,text=True); t2=time.time(); bad=[]
        if alone is not None and ('using Gradle' in L.stderr)==alone: bad.append(L.stderr[:300])
        if G.returncode!=L.returncode: bad.append(f'exit {G.returncode}/{L.returncode} {(G.stdout+G.stderr)[-60:]} {(L.stdout+L.stderr)[-900:]}')
        if not G.returncode:
            p,q=X.tree(g),X.tree(b); bad+=[k for k in sorted(set(p)|set(q)) if p.get(k)!=q.get(k)]+X.jars(g,b)
            z=[sorted((i.filename,i.CRC) for i in zipfile.ZipFile(d+'/web/build/bundle/bundle.zip').infolist()) for d in (g,b)]
            if z[0]!=z[1]: bad.append('bundle.zip differs')
        if X.tests(g)!=X.tests(b): bad.append((X.tests(g),X.tests(b)))
        print('DIFF' if bad else 'OK  ',f'{name:32}',f'{t1-t:.2f}s/{t2-t1:.2f}s','' if alone else 'through Gradle',*bad,flush=True)
    step('first build',alone=None); step('no change'); step('no change again')
    def swept(name):
        made=['swept/index','stale/deep/file','scanned/a.tmp']; kept=['swept/other','scanned/keep']
        for d in g,b:
            for f in made+kept: p=f'{d}/web/build/{f}'; os.makedirs(os.path.dirname(p),exist_ok=True); open(p,'w').close()
        step(name)
        left=[[f for f in made+kept+['stale'] if os.path.exists(f'{d}/web/build/{f}')] for d in (g,b)]
        if left!=[kept,kept]: print('DIFF left after the deletions',left,flush=True)
    swept('files to delete'); swept('and again')
    kinds={t['id']:t['kind'] for f in glob.glob(S+'/home/models/*/*.json') for t in json.load(open(f))['tasks']}
    if (kinds.get(':web:sweep'),kinds.get(':web:scan'))!=('delete','other'): print('DIFF how the deletions are done',kinds.get(':web:sweep'),kinds.get(':web:scan'),flush=True)
    step('one line in the web module',('web/src/main/kotlin/Web.kt','"/item"','"/items"'))
    step('one line in the library',('core/src/main/kotlin/Item.kt','joinToString(","' if False else 'Joiner.on(",")','Joiner.on(","  ).skipNulls()'))
    # A build that needed Gradle long ago starts its daemon again as it begins, beside the tasks Gradle then runs.
    marks=glob.glob(S+'/home/models/*/*.gradle')
    for m in marks: os.utime(m,(time.time()-3600,)*2)
    step('Gradle started as it begins',('web/src/main/kotlin/Web.kt','"/items"','"/items" '))
    if not marks or not any(time.time()-os.stat(m).st_mtime<600 for m in marks): print('DIFF no note that the build needs Gradle',flush=True)
    step('input of the generator',('web/data/names.txt','y\n','y\n\n')); step('new input file',('web/data/more.txt','','hello'))
    step('expanded resource',('web/src/main/resources/application.properties','shop','shop.x=1\nshop'))
    step('generated code breaks a test',('web/data/names.txt','y\n','z\n')); step('repaired',('web/data/names.txt','z\n','y\n'))
    step('convention plugin changes',('buildSrc/src/main/kotlin/house.conventions.gradle.kts','"-Xjsr305=strict"','"-Xjsr305=warn"'),alone=False); step('then alone again')
    # After `build`, shorter lists are read off its description: Gradle is not asked.
    step('a shorter list',('web/src/main/kotlin/Web.kt','"/items"','"/lots"'),('classes',)); step('one module of it',('core/src/main/kotlin/Item.kt','Joiner.on(","  )','Joiner.on(",")'),(':core:test',))
    step('back',('web/src/main/kotlin/Web.kt','"/lots"','"/items"'),('assemble',))
    # Unless something in the build looks at which tasks were asked for.
    step('a build that looks at them',('settings.gradle.kts','rootProject.name','gradle.taskGraph.whenReady { }\nrootProject.name'),alone=False); step('is not narrowed',args=('classes',),alone=False)
    step('one task only',('web/src/main/kotlin/Web.kt','"/items"','"/item"'),('test',),alone=None); step('one task only, again',('web/src/main/kotlin/Web.kt','"/item"','"/things"'),('test',))
if __name__=='__main__': main()
