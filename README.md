# bloodle

A build tool that takes Gradle's command line and build files. The engine is written in
[Blood](https://github.com/anomalyco/blood); a small JVM worker stays warm to run javac, the Kotlin compiler and tests.

From the sources, on macOS (Apple silicon) or Linux:

    ./build.sh      # needs Blood 0.0.30, JAVA_HOME on a JDK 17+ and Clang (18+ on arm64 Linux, Apple Clang 17+ on macOS)
    ./install.sh    # links ~/.local/bin/bloodle
    bloodle build

On Windows (x86-64):

    sh build.sh     # in Git Bash; also needs Clang 16+, lld-link and Visual Studio's C++ tools
    powershell -ExecutionPolicy Bypass -File install.ps1

`get.sh` (`get.ps1` on Windows) installs a published release instead, with no Blood or C compiler. On Linux the program is
static; it needs `curl` and a JDK.

## Timings

Medians against a warm Gradle daemon, on an Apple M1 Pro with JDK 21. Small test projects: yours will differ.
The Kotlin and Java rows and `clean build` use **Gradle 8.8** with Kotlin 2.2.20; the Spring rows use **Gradle 8.14.3**.
Correctness is also checked with **Gradle 9.1.0** and Java 25, but its speed was not measured.

| | Gradle | bloodle |
|---|---|---|
| Nothing to do | 0.6 s | 0.02 s |
| One Kotlin line, classes | 0.9 s | 0.2 s |
| One Kotlin line, build and tests | 2.6 s | 0.7 s |
| One Java line, classes | 0.8 s | 0.1 s |
| Spring Boot 3.4, one line, one `@SpringBootTest` context | 6.5 s | 1.7 s |
| Spring Boot 3.4, one line, 8 different contexts | 22.5 s | 3.2 s |
| Spring Boot 4.2, one line, one context | 7.6 s | 1.8 s |
| Spring Boot 4.2, one line, 8 different contexts | 23.3 s | 3.6 s |
| Spring Boot 4.2 with KSP, ktlint, JaCoCo and a `doFirst` that acts, one line (JDK 22) | 4.9 s | 1.4 s |
| `clean build`, same sources (300 Kotlin files) | 8.0 s | 0.7 s |
| the same, everything recompiled, warm | 8.2-9.0 s | 6.0-7.6 s |
| the same, everything recompiled, nothing running yet | 29 s | 18 s |

The Spring tests start a web server, JPA and H2. With 8 contexts, tests run again at once first wait for the previous test
JVM to close down: 16.5 s instead of 3.2 s. bloodle does not speed up what the tests themselves wait for, such as
containers or remote calls.

## Memory

Physical memory after a full rebuild and five edits, 14 s after the last one. Same machine and Gradle 8.8 and 8.14.3 as above.

| | Gradle | bloodle |
|---|---|---|
| 300 Kotlin files, idle | 1412 MB | 440 MB |
| the same, highest | 1875 MB | 1052 MB |
| Spring Boot 3.4 with Kotlin and JPA, idle | 940 MB | 447 MB |
| the same, highest | 1550 MB | 891 MB |

- Idle, bloodle is its worker plus one JVM kept ready for the next tests (77 MB, 185 MB with Spring). That JVM goes after 10
  idle minutes, the worker after 3 hours, like Gradle's daemon. A module whose processors run on another JDK keeps one
  more, for as long (180 MB with MapStruct), and so does one woven by AspectJ (280 MB).
- Gradle's figures include its Kotlin daemon: 1030 MB of the 1875. An earlier version of this table had missed it for the
  300 files.
- The worker's heap stops at 384 MB for a project with less than 500 kB of source, at 768 MB for a larger one, and at 2 GB
  if `gradle.properties` gives Gradle or its Kotlin daemon more than 768 MB. A project that runs out goes to Gradle once,
  and gets 2 GB from then on. Projects share a worker, unless a larger one than the one that runs is needed.
- A build that needs Gradle, to be described or for a task of its own, also has Gradle's daemon until 2 to 10 minutes after.
  Where edit after edit needs it, until 30 minutes after.

## Real projects

Same Mac, JDK 21, warm Gradle daemon, other programs open: medians of three edits, a few seconds apart. `checks/projects.py` repeats
them at fixed commits, on GitHub's Linux machines too. Tests that need Docker are skipped on both sides.

| Project | Step | Gradle | bloodle |
|---|---|---|---|
| spring-petclinic (Spring Boot 4.2.0, Gradle 9.9.3) | nothing to do, `classes` | 0.9 s | 0.02 s |
| | one line, `classes` | 1.0 s | 0.3 s |
| | one line, `test` (84 tests) | 19.2 s | 14.9 s |
| spring-petclinic-kotlin (Spring Boot 4.2.1, Kotlin 2.5.0, Gradle 9.9.4) | nothing to do, `classes` | 0.9 s | 0.01 s |
| | one line, `classes` | 1.1 s | 0.4 s |
| | the same with `BLOODLE_KC` | 1.1 s | 0.03 s |
| | one line, `test` (54 tests) | 10.1 s | 4.7 s |
| | the same with `BLOODLE_KC` | 10.1 s | 4.3 s |
| resilience4j-core (Gradle 9.4.1) | nothing to do, `classes` | 0.7 s | 0.01 s |
| | one line, `classes` | 0.7 s | 0.04 s |
| | one line, `test` (250 tests) | 17.8 s | 16.2 s |

### On Linux, six projects

GitHub's `ubuntu-24.04` machines (4 cores, 16 GB), JDK 21, warm Gradle daemon, Gradle's build cache off on both sides.
Each figure is the median of 3 runs; before the edits one more is made and not counted. Each project is at a fixed commit, and
after every step bloodle's class files, resources and test results are compared with Gradle's. To repeat: run the `projects`
workflow, or `python3 checks/projects.py DIR`. One run of December 2026: expect some variation from one machine to another.

One line changed, then:

| Project | Task | Tests | Gradle | bloodle | with `BLOODLE_KC` |
|---|---|---|---|---|---|
| [spring-petclinic](https://github.com/spring-projects/spring-petclinic) | `classes` | | 1.6 s | 0.3 s | |
| | `test` | 84 | 25.8 s | 15.4 s | |
| [spring-petclinic-kotlin](https://github.com/spring-petclinic/spring-petclinic-kotlin) | `classes` | | 1.4 s | 0.6 s | 0.04 s |
| | `test` | 54 | 12.1 s | 4.5 s | 4.2 s |
| [resilience4j](https://github.com/resilience4j/resilience4j) core | `classes` | | 1.2 s | 0.09 s | |
| | `test` | 250 | 19.3 s | 19.0 s | |
| [moshi](https://github.com/square/moshi) | `classes` | | 1.1 s | 0.3 s | |
| | `test` | 1292 | 2.5 s | 1.5 s | |
| [micrometer](https://github.com/micrometer-metrics/micrometer) commons | `classes` | | 3.5 s | 1.1 s | |
| | `test` | 70 | 5.2 s | 2.8 s | |
| [caffeine](https://github.com/ben-manes/caffeine) | `classes` | | 32.3 s | 29.7 s | |

With nothing changed, `classes` takes 0.8 to 3.1 s in Gradle and 0.02 s or less in bloodle on these six.

- bloodle gains little where the time is in the tests themselves (resilience4j) or in tasks of the project's own that both
  run (caffeine).
- Times of the first build are not given: the second tool to build finds the downloads of the first.
- The first build of each goes to Gradle, which describes it. The first edit after it can be slower than Gradle's
  in Java modules with annotation processors other than Lombok, which bloodle then compiles in full, and in Kotlin modules
  when the edit comes before bloodle has compiled them again.
- spring-petclinic's SBOM and checked resources are made by its own Gradle tasks, and only when what they declare changed.
- Nearly all of resilience4j-core's time is the tests themselves, most of it one class. With `--affected`, the same edit took 1.3 s
  on the Mac.
- With kc, which compiles the tests too, all 54 pass. 15 classes are named or shaped otherwise than Kotlin does.
- reactor-core's code, checked by error-prone and NullAway: after a comment changes, `compileJava` takes 0.4 s, and Gradle 2.9 s. Its
  jars stay in Gradle, as its script has bnd write them. Its 10,049 tests run in bloodle on Java 8 in seven JVMs, with the results
  they have in Gradle.

`bloodle test --hot` goes further: the test JVM stays, with its Spring contexts, and takes the classes that changed. On
spring-petclinic without Spring's test AOT and its concurrency test, one method body changed, `test` takes 0.6 s instead of 4.2 s,
and 0.3 s instead of 2.3 s with `--affected`. It is not what Gradle does, so it has to be asked for:

- Only changes within method bodies are taken. A new or removed file, a changed resource or jar, a change to the shape of a
  class, to a constructor or a static initializer, or to a class with `@Bean`, `@PostConstruct` or a configuration start a new JVM.
- What was computed when the context was set up stays, even if the method that computed it has changed.
- A test that fails in a JVM that ran before is run again in a new one. If it passes there, the Spring context of its class is
  closed after every run, which also clears an embedded database. If it still fails in the kept JVM, its class gets a new one
  every time.
- No coverage is taken.
- The JVM goes after 10 minutes without a build, like the others. `--hot=8h`, or `90m`, keeps it for that long after the last
  run, and the worker with it: its Spring contexts stay warm through the day, also over the laptop's sleep, at the cost of
  their memory. `bloodle --stop` ends it.

## What runs natively, and what goes to Gradle

bloodle reads the whole build before running anything. If it meets something it does not fully understand, it says so on
stderr and runs the project's `gradlew` (or `gradle`) with the same arguments. `--no-fallback` turns that into an error.
**So Gradle must stay available for any project that is not covered below.**

Native:

- `build.gradle` and `build.gradle.kts`: declarations, text variables, `ext`/`extra`, templates, `if`/`else`, `?:`,
  ternaries, `findProperty`/`hasProperty`, `System.getenv`; multi-project builds; `allprojects`/`subprojects`
- `gradle.properties`, `-Pname=value`, `ORG_GRADLE_PROJECT_*`; version catalogs (`gradle/libs.versions.toml`)
- plugins `java`, `java-library`, `application`, `base`, Kotlin JVM 2.x with its `spring`, `jpa`, `allopen`, `noarg` and
  `serialization` plugins
- Spring Boot 3 and 4 (`bootJar`, `bootRun`) and `io.spring.dependency-management`, including extra BOMs
- Maven repositories over HTTPS: POMs, BOMs, exclusions, Gradle module metadata, SHA-1 checks
- `clean`, `classes`, `compile*`, `process*Resources`, `test`, `jar`, `assemble`, `check`, `build`, `run`, `startScripts`,
  `distZip`, `distTar`, `installDist`
- in a `test` block: `useJUnitPlatform` with its tags and engines, `filter`, `include`, `exclude`, `maxParallelForks`,
  `forkEvery`, `ignoreFailures`, `environment`, `systemProperty`, `jvmArgs`, the heap sizes and `enableAssertions`, with
  values written out in the script
- extra source sets with their own `Test` task, such as `integrationTest`: `sourceSets`, `extendsFrom`, `tasks.register<Test>`
  and `check.dependsOn`, with the main classes added as `compileClasspath += sourceSets.main.get().output`. The `testing.suites`
  DSL still needs Gradle
- `java { withSourcesJar() }` and `publishToMavenLocal` for one publication of `components["java"]`. The POM is written, Gradle's
  `.module` file is not. A `pom { }` block, signing and `publish` to a remote repository still need Gradle
- JaCoCo's `jacocoTestCoverageVerification` thresholds
- `Copy` tasks with `from`, `into`, `include` and `exclude`, and `Zip` tasks with `from`, `include`, `exclude`,
  `archiveFileName` and `destinationDirectory`
- `JavaExec` tasks on `main`'s runtime classpath (`mainClass`, `args`, `jvmArgs`, `systemProperty`, `maxHeapSize`)
- the script's own `Exec` tasks (`commandLine`, `args`, `workingDir`, `environment`, `dependsOn`), which `check`, `build`,
  `processResources` and the like may depend on. Other tasks a script only `register`s are ignored until one is asked for, which
  Gradle then runs. `doFirst`, `doLast` and listeners need Gradle
- `java-test-fixtures`: `src/testFixtures` and `testImplementation(testFixtures(project(..)))`. No fixtures JAR is made
- the `jacoco` plugin on `test`: `jacocoTestReport` with `dependsOn(test)`, `finalizedBy` and the HTML, XML and CSV reports.
  Without `toolVersion`, JaCoCo 0.8.13 is used, which may not be the version your Gradle brought. Coverage limits
  (`jacocoTestCoverageVerification`) are checked when written with `violationRules`
- tests on the JUnit Platform, JUnit 4 (`useJUnit`, also Gradle's default) or TestNG (`useTestNG`), with their groups and
  categories, and `--tests`, `-x`, `-p`, `-q`, `--offline`, `--rerun-tasks`, `--continue`, `--args`
- `--rerun` for one task, `--dry-run`, `--info`, `--max-workers`, `-Dname=value`, and the options that only say how Gradle itself is to run
  (`--build-cache`, `--no-daemon`, `--priority`, `--configuration-cache`). `--warning-mode fail` goes to Gradle
- annotation processors, toolchains among the JDKs already installed. Java 25 is tested. bloodle runs its worker on JDK 21, or
  on the project's own JDK when that is newer. `BLOODLE_JAVA_HOME` overrides it.

### Builds that Gradle describes first

Loops, functions, custom tasks, `buildSrc`, included builds and in-house plugins don't rule out bloodle. It does not
interpret them itself: the first build runs in Gradle, which also writes down the tasks it set up (sources, classpaths,
options, order). The next builds run from that description.

What to expect:

- The first build takes Gradle's time. So does the next one after a change to a build script, a plugin's source or an
  environment variable the description depends on, and at least once a day.
- The description also serves a shorter list of tasks it holds (`classes` after `build`), from the root folder, without
  `clean`. Not if a script or a plugin looks at which tasks were asked for, nor if Gradle would have described one of
  them otherwise.
- The description is kept in bloodle's home folder. A machine that starts without it, such as a fresh CI runner, builds
  with Gradle first.
- Gradle has to stay installed: it describes the build, and still runs the tasks bloodle does not know.
- Android modules, KSP 1, Kotlin 1.x and tasks that fail when run apart keep the [whole build in Gradle](#always-gradle).

What runs from the description:

- Compiling, resources, tests, JARs, boot JARs, `bootRun` and KSP 2 (`kspKotlin`, `kspTestKotlin`) then run in bloodle. The
  KSP processor may be a module of the same build.
- kapt (Kotlin 2.x, JDK 17 or later) runs in bloodle too, with the project's own Kotlin and processors: stubs, processors, then the
  compiles. The processors run again only if stubs, Java sources, options or what the classpath shows changed, always over the
  whole module; a failure there goes to Gradle. Processor statistics and kapt in a JVM with its own arguments leave the build to Gradle.
  A module on a JDK other than the worker's has its processors run in a JVM of that JDK, kept for the next build for up to
  10 idle minutes. Another set of processors, or a new jar of one of them, gets a new JVM.
- `test`, other `Test` tasks on the same classes, and `bootRun` may have JVM arguments, environment variables, JUnit tags and
  `doFirst` actions. When they only set properties, variables or arguments, bloodle keeps the outcome until the
  build files change, or the files they name (`file(".env").readLines()`). Anything else (writing a file, printing, a value
  set by another task) runs in Gradle's daemon each time, which is made ready while bloodle compiles.
  After a `test` with a `doLast`, or with listeners (`afterTest`, `afterSuite`), Gradle runs only those: the listeners are told what
  the reports say, once all tests are done. A listener for what tests print (`onOutput`) stays with Gradle.
- `include`, `exclude` and `filter {}`, `ignoreFailures`, `forkEvery` and `testLogging` (events, standard streams, full traces) do what they
  do in Gradle. With `maxParallelForks` tests run in that many JVMs at once, each in Gradle's order, shared out by how long each class took the last time, and in
  fewer when there is little to run. When some fail and pass in a JVM of their own, they depended on which others shared it: Gradle runs the task again.
  `--tests`, `--affected` with coverage, and a coverage agent bloodle does not know keep to one JVM. Tests may run on Java 8, where no JVM is kept ready.
  Develocity's test distribution and test selection stay with Gradle.
- A `Delete` task that names files and folders inside its module's build folder runs in bloodle. One that follows links,
  takes a `fileTree` or a `provider { }`, or has actions of its own stays with Gradle.
- Tests that are a Java module (`module-info.java` among them) run as one. AspectJ's post-compile weaving, as the Freefair plugin sets it up, is
  done after each compile, in a JVM kept as the one for kapt is; with aspects from another module (`aspect`, `inpath`) the build stays in Gradle.
- JUnit 4 without the JUnit Platform (`useJUnit()`, the default) runs in bloodle, with the project's own JUnit and its categories.
- TestNG 6.9 to 7.x runs in bloodle, with groups, listeners and what to do when a set-up fails. Its suite files, threads and own reports stay with Gradle.
- With the test-retry plugin, or Develocity's, bloodle tries JUnit Jupiter tests that failed again, in a new JVM, and every try is in the reports.
  Other engines, JUnit 4 and the plugin's own filters leave a build with a failed test to Gradle, which then runs it again. With
  `failOnPassedAfterRetry`, the first failure settles it.
- Other source sets (`integrationTest`, made by hand or by a JVM test suite, and `testFixtures`) and their tests run in bloodle
  like `main` and `test`, with kapt and KSP 2 if they use them. One with unusual compiler options stays with Gradle.
- Groovy: in a build Gradle described, bloodle compiles `compileGroovy` and `compileTestGroovy` itself, with the project's
  own Groovy and the Java sources next to it, each time from scratch, and runs the tests, Spock's included. A Kotlin or Java
  module may build on it. Gradle compiles instead with a configuration script, a transform other than Groovy's and Spock's,
  annotation processors, Groovy before 3, a JDK before 17 or other than the one bloodle's worker runs on, another source set, or an unusual setting; and when
  the compile fails, so that the messages are Gradle's.
- Spring's ahead-of-time processing (`processAot`, `processTestAot`) runs in bloodle: the same program on the same classpath,
  with a class archive of the libraries once a first run has recorded them. A task with an action, a main class, outputs
  or a setting of its own, or with a Java agent, runs in Gradle, as does one that fails.
- JaCoCo's agent and `jacocoTestReport` run in bloodle, with the project's own JaCoCo. Unless the build sets `includes`,
  `excludes` or a `classDumpDir`, or reports on classes it did not make, bloodle has the agent instrument the build's packages
  only, so that the test JVM can use a class archive: reports are the same, and the `.exec` file holds fewer libraries' classes.
  Naming the classes of a `jacoco-report-aggregation` report takes resolving the modules it gathers, so bloodle leaves the
  agent alone when such a report is not among the tasks asked for.
- ktlint (the `org.jlleitschuh.gradle.ktlint` plugin, ktlint 1.x): bloodle has the project's ktlint read the edited files.
  With version 14 of the plugin, bloodle also reports the faults itself: same messages, same reports, same failure. With
  another version, SARIF reports or paths that are not ASCII, the real tasks run in Gradle when there are faults. Sonar
  stays with Gradle.
- detekt 1.23 (`io.gitlab.arturbosch.detekt`), with or without types, and `jacocoTestCoverageVerification`: the project's own detekt
  and JaCoCo run in bloodle with the task's settings. bloodle reports findings and missed limits itself; detekt's reports
  say the same as Gradle's, with the files in alphabetical order.
- A task bloodle does not know (a custom task, a `Zip`, expanded resources) runs in Gradle on its own, and only when its
  declared inputs or outputs changed. It goes straight to the project's Gradle daemon, over a connection kept open, while
  bloodle carries on with the rest. What it prints appears when it ends.
- What Gradle compiled in that first build is taken over, unless a source changed while Gradle was running. The first edit
  of a Java module afterwards compiles what changed, worked out from the classes Gradle wrote; one with weaving or with
  annotation processors other than Lombok is still compiled in full that once. Meanwhile bloodle warms up its compilers and gets a JVM
  ready for the tests: with Spring Boot, KSP and ktlint, that edit takes 2.5 s instead of 5.3 s.
- Gradle's Kotlin compiler leaves no caches bloodle can read, so, when no build is running, bloodle compiles each Kotlin
  module again in a folder of its own, in its home folder. The caches are kept only if the classes are byte
  for byte Gradle's, no source changed and no build compiled the module meanwhile: the first edit then compiles what
  changed. On [moshi](https://github.com/square/moshi) that edit takes 0.8 s instead of 5.7 s. An edit made sooner
  compiles the module in full, and so does one in a Multiplatform or woven module, with a `module-info.java`, or with kc.

In a Kotlin Multiplatform module, bloodle compiles and tests the JVM side (`jvmTest`, `jvmJar`; Kotlin 2.0 to 2.3 tried). KSP 2 on that side is run too. Other targets, and
modules with Java or KSP 1, stay in Gradle.

#### Always Gradle

The whole build stays in Gradle with KSP 1, Android modules, Kotlin 1.x, or tasks that fail when run apart. When nothing
changed since Gradle ran such a build, bloodle says so in about 0.02 s without starting it: it remembers every file the build's
tasks declare. It cannot if one of them runs each time, or has a condition written in the project. In an Android project, plain Kotlin or
Java modules still benefit when built by themselves (`:domain:test`).

## Spring Boot

Most of the time of a small Spring edit is a new JVM loading Spring, whatever the build tool. So after a build, bloodle
starts the next test JVM ahead of time and loads the library classes the last run used. No project class is loaded and no
static initializer runs. It is thrown away if the classpath, arguments or environment differ. It holds 60 to 190 MB. A
build that used several test JVMs, for its modules or forks, gets as many ready again, at most one for each core and one for
each 512 MB free above 2 GB, but at least one. None stays beyond 10 idle minutes. A build that finds none that fits starts
one before it compiles, on a machine with at least 4 cores and 2 GB of free memory. `bootRun` uses a JVM class archive
written in the background after the first start.

bloodle also returns as soon as the last test is done. The test JVM then runs its exit hooks on its own: since Spring
Boot 3.4 (4 included) each web server started by a test takes about 2 s to stop, one after the other. The next tests,
`clean`, `bootRun` or Gradle started by bloodle wait for it to end, for up to 30 s. With JaCoCo, bloodle
waits until its data is written, which is right at the start of the exit. A JVM with another agent is waited for; Mockito's is not concerned.

Modules are tested one at a time unless `org.gradle.parallel` or `--parallel` says otherwise, as in Gradle.

## Only the tests an edit can reach

`bloodle test --affected` is quicker but not guaranteed (see the end of this section). It leaves out the test classes that already passed with exactly the code they can reach, by following
the references in compiled classes. Their reports stay. Gradle has no such option, and `test` without it still runs everything.

| resilience4j-core, one line changed in | Gradle, `test` | `test --affected` |
|---|---|---|
| `ClassUtils`, `IntervalFunction` or `FixedSizeSlidingWindowMetrics` | 17.8 s | 1.0 to 1.3 s |
| `EventProcessor`, whose own test takes 11 s | 17.8 s | 12.4 s |

| spring-petclinic-kotlin, one line added in | bloodle, `test` | `test --affected` | test classes run |
|---|---|---|---|
| `VetController` | 4.5 s | 2.8 s | 2 of 13 |
| `OwnerController` or `PetTypeFormatter` | 4.5 s | 3.1 s | 2 or 3 of 13 |
| `CrashController` | 4.5 s | 3.8 s | 6 of 13 |

- The first run with it runs everything. So does a change of a resource, a jar, a setting or the JDK.
- A test that leads to reflection by name, files or a library bloodle does not know depends on all the code, so any edit runs it again.
- For a test with a Spring context, bloodle notes which classes that context was made of, and runs it again when one of them, or what
  they reach, changes. A change of any annotation, or of what a class extends, runs all of these tests, as it may change what a scan
  finds. So does every edit for a test that starts a context by hand. A test of the whole application still runs after most edits, and
  starting the context is most of its time: expect less than without Spring.
- With `--tests`, or when a task of the project's own follows the tests, it changes nothing. If the build goes to Gradle, every test runs.
- With JaCoCo, the coverage data stays that of all tests: bloodle keeps what each test class covered, and puts it together with what the
  ones that ran cover now. Some more tests run for that: those that share a Spring context or a class with changing static fields with one that
  runs, and those that can reach code which was covered and no longer is. All of them run if test classes run at the same
  time, if the classpath holds a jar built by the project, or with `forkEvery`, the test-retry plugin or JUnit 4 without the JUnit Platform.

**It is not guaranteed: a test it leaves out may fail in a full run.** It only compares the code and settings named above, and
it assumes that the libraries it knows do nothing with the project's classes that references don't show. A test can be left
out wrongly when its result depends on:

- the date or time, randomness, or the order or timing of threads;
- an environment variable of your shell that the build doesn't set itself;
- the network, a database, a container or another program;
- what another test left behind in the same JVM; with JaCoCo, also what was left in a library, a file or a database that
  contexts share.

Use it while you work, and run `test` without it before you push and in CI.

## Clean builds

`clean build` brings a module's compiled classes back when its sources, options and classpath are the ones of its last
*full* compile (`FROM-CACHE`). Results of incremental compiles are never brought back, so `clean` still starts afresh after
edits; `--rerun-tasks` always recompiles. Tests always run again. The first compile of a session is slow, as the Kotlin
compiler has to warm up; the worker then stays for 3 hours.

## Known differences

- Start scripts are shorter than Gradle's. The HTML test report is one plain page of bloodle's own; the XML files
  hold what tests print, by class.
- Slower than Gradle: a build in which ktlint finds a fault that bloodle leaves to Gradle, as Gradle then runs the task
  again. About as slow as Gradle: the first edit after a build that ran in Gradle, if the tests have a `doFirst` that acts.
- After a failed test, modules already running finish. Gradle would skip some of them.
- Classpaths hold the same jars as Gradle's, but not always in the same order: version conflicts and dependencies between
  modules can change it.
- A `./gradlew` started by hand right after bloodle does not wait for test JVMs that are still closing down.
- Java for an older JDK is compiled by the worker's javac with that JDK's level, not by the older javac. The classes do the same,
  but their bytes can differ.
- `--stop` stops bloodle's workers, not Gradle's daemons. A Gradle daemon that bloodle had to start leaves after 10 idle
  minutes instead of 3 hours, or 30 where the last build also needed Gradle. If it has left by then, the next build starts
  it again as it begins, beside bloodle's own work.
- Tested on macOS (Apple silicon), Linux (x86-64; ARM with fewer checks) and Windows Server 2025 (x86-64), on GitHub's
  machines at every push. On Windows: Java, Kotlin, Spring Boot, KSP, kapt, ktlint, detekt, JaCoCo, source sets and test
  suites; Java 25 and Android were not tried there, and the timings and memory above were not measured there. A test JVM kept ready may hold a module's folder open for up to 10 minutes on Windows. Blood itself is a pre-alpha language.

## Extra options

`--affected` (above) · `--test-forks=N` (test classes on N JVMs at once, though the build asks for one; those that fail
only because of which others shared their JVM send the task to Gradle) · `--no-fallback` · `--classpaths` prints each module's resolved jars.

State lives in `<module>/build/bloodle` and in `~/.bloodle` (`BLOODLE_HOME`). The worker exits after 3 idle hours. As it does, its
JVM keeps the classes it loaded in an archive of about 100 MB (`~/.bloodle/worker/*.jsa`, the last three), from which the next
worker starts: on `fixtures/multi`, the first build after `--stop` took 2.85 s instead of 4.04 s (Linux, JDK 21).

On Windows, where Blood has no Unix sockets, the worker listens on a port of `127.0.0.1` and only answers who knows the key in
`~/.bloodle/worker/*.port`, a file for the user alone. `BLOODLE_PORT=yes` does the same elsewhere.

`bloodle test --aot-cache` (JDK 27 or later, experimental) starts test JVMs from an AOT cache of the libraries. A change of the
project's code keeps the cache; a change of a library, the JDK or a JVM setting makes a new one.

- The first run with new libraries records it: the project is loaded apart from the libraries, and a failure there has the
  tests run again as usual. The cache is then made in the background. It takes about 200 MB, and the last three are kept.
- Later runs are ordinary ones, with the libraries first on the class path. So it is not used when the project has classes or
  files in a package of a library, as spring-petclinic's ahead-of-time tests do.
- No coverage is taken: the JaCoCo agent rewrites classes.
- On spring-petclinic without its ahead-of-time tests, on JDK 27 (Apple M1 Pro): one line, then `test`, 16.7 s instead of 19.5 s
  from a new JVM, and 15.3 s instead of 16.1 s with a JVM ready. Not tried on Windows or Linux.

`bloodle test --crac` (Linux, experimental) is `--hot` with the test JVM on disk between two runs rather than in memory: after a
run that passes, it is written there with CRaC, and the next run restores it and puts the changed method bodies into it, after a
reboot too. Any other change takes a new snapshot. A failure in a restored JVM is run again in a new one. Limits:

- Only Azul Zulu's JDK with CRaC (its `crac` build) is used. A company's own JDK, with its certificates or changes, is not one:
  its certificates can be given to Zulu (`-Djavax.net.ssl.trustStore=...`), other changes cannot, and tests may then differ.
- **A snapshot is the memory of the test JVM in a file**, under `~/.bloodle/crac`: passwords and tokens that tests used can be
  read from it. It takes a few hundred megabytes, and those of the last three modules are kept.
- No snapshot is taken while tests leave a connection to another program open, such as a container's database.
- As with `--hot`, the clock, random seeds and caches are those the JVM had, and no coverage is taken.
- Not on macOS or Windows.
- On GitHub's Linux (4 cores), spring-petclinic, one method body changed: 19 s restored, 26 to 28 s without the option.

### A native Kotlin compiler (experimental)

`BLOODLE_KC=/path/to/kc` compiles Kotlin with [this fork of kc](https://github.com/BaptisteGarcin/kotlin-compiler-go), a
Kotlin compiler written in Go, to which `plugin.spring`, `plugin.jpa`, sam-with-receiver, assignment, power-assert and lombok were added. Build it with `go build ./cmd/kc`. It is for Kotlin 2.4
and 2.5. Whatever it refuses, other Kotlin versions and other compiler plugins go to the official compiler, and bloodle says so.
With power-assert, so do modules that use `@PowerAssert` or builders such as `buildList { }`, where kc gives no message. It cannot tell
for builders of your own that infer their types: a failed assertion there has no diagram.

It compiles a whole module each time. On a busy Mac, with 300 Kotlin files, the first build took 2 s instead of 17 to 20 s,
but a one-line edit 0.5 s instead of 0.3 s. The highest memory was about 520 MB instead of 840 MB. So it suits builds from
scratch, small modules and small machines. With bloodle, it was only checked on macOS; kc itself passes its Spring and JPA test on
Linux and Windows.

## For AI coding agents

An agent can use bloodle where it would use `./gradlew`. To have it do so, put this in the project's `AGENTS.md` (or `CLAUDE.md`):

```
Build and test with `bloodle` instead of `./gradlew`; same tasks and most options.
- After an edit: `bloodle classes -q` to see compile errors, `bloodle test -q` to run the tests, `--tests 'Name*'` for some.
- `-q` prints only warnings, errors and failed tests. The exit code is 0 when the build succeeds.
- While iterating, `bloodle test -q --affected` runs only the tests the edit can reach. Run the whole `bloodle test` before finishing.
- A line `bloodle: using Gradle (...)` on stderr means this step ran in Gradle: slower, same result.
```

`bloodle --help` lists the options that are its own.

## Checks

Each script compares with a real Gradle, unless noted, and takes a scratch directory.

| Script | What it covers |
|---|---|
| `checks/scenarios.py DIR 1` and `2` | edits in a multi-module Kotlin and Java project |
| `checks/resolution.py DIR` | dependency resolution |
| `checks/refusals.py DIR` | builds that must be handed to Gradle |
| `checks/spring.py DIR` | Spring Boot 3 and 4 outputs; run it before the scripts marked * |
| `checks/spring_edits.py DIR` * | edits in a Spring project, then `bootRun` |
| `checks/imported.py DIR` * | `buildSrc`, loops, custom tasks |
| `checks/processors.py DIR` * | KSP, kapt, Lombok, an in-house plugin |
| `checks/errorprone.py DIR` * | error-prone and NullAway; `processors.py` runs it too |
| `checks/forks.py DIR` * | tests picked by class file, on several JVMs and on Java 8; `processors.py` runs it too |
| `checks/kapt.py DIR` * | kapt with Kotlin 2.1 and 2.4: MapStruct, Dagger, Spring Boot |
| `checks/android.py DIR` * | an Android app beside a plain module; needs `ANDROID_HOME` |
| `checks/adoption.py DIR` * | sources edited while Gradle is running |
| `checks/incremental.py DIR` * | Java classes after incremental compiles, hand-made and random edits, against Gradle's; `adoption.py` runs it too |
| `checks/whole.py DIR` * | builds Gradle runs whole, when nothing changed: KSP 1, Kotlin 1.9; `adoption.py` runs it too |
| `checks/multi.py DIR` * | the JVM side of Kotlin Multiplatform modules; `CHECK_KOTLIN` picks the version; `adoption.py` runs it too |
| `checks/clean.py DIR` * | `clean` in every order |
| `checks/house_rules.py DIR` * | all at once: in-build KSP processor, `doFirst`, tags, Mockito, JaCoCo, ktlint; `JAVA_LEVEL=25` for Gradle 9.1 |
| `checks/lint.py DIR` * | detekt, coverage limits, what tests print; after `spring.py DIR java3` |
| `checks/jdks.py DIR` * | a JDK above 21, given in `JDK_NEW` |
| `checks/gradles.py DIR` | Gradle 7.5 on JDK 17: no toolchain, an older Lombok, test listeners; JUnit 4 on Gradle 9; jars another task makes; Groovy and Spock, with the classes compared; a Java version for tests alone; `jdks.py` runs it too |
| `checks/first.py DIR` | `doFirst` actions, kept or run each time, and custom tasks around them |
| `checks/sets.py DIR` * | other source sets, JVM test suites, test fixtures, `doLast` on tests |
| `checks/options.py DIR` * | how a build sets up its tests (`forkEvery`, filters, listeners, JUnit 4, retries), and command line options; `first.py` runs it too |
| `checks/retry.py DIR` * | the test-retry plugin; `sets.py` runs it too |
| `checks/affected.py DIR` * | which tests `--affected` runs after each kind of edit; `sets.py` runs it too |
| `checks/closing.py DIR` | test JVMs that close down late (bloodle alone) |
| `checks/isolation.py DIR` | the JVM started ahead of time cannot be noticed (bloodle alone) |
| `checks/kc.py DIR` | Kotlin compiled by kc, given in `BLOODLE_KC` (bloodle alone) |
| `checks/projects.py DIR` | open source projects as they are, with times; `BLOODLE_KC` adds kc |
| `checks/bench.py DIR` | the timings without Spring |
| `checks/bench_spring.py DIR` | the Spring timings: 1 or 8 test contexts, with JaCoCo and AOT processing as wanted |
