# Compares bloodle with Gradle 8.8. Usage: python3 checks/resolution.py WORKDIR
# WORKDIR is an existing scratch directory; JAVA_HOME must be a JDK 21.
import subprocess,os,shutil,sys
S=sys.argv[1]; H=os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
G=H+'/fixtures/multi/gradlew'; B=H+'/dist/bin/bloodle'
cases={'spring':['org.springframework.boot:spring-boot-starter-web:3.3.5'],'okhttp':['com.squareup.okhttp3:okhttp:4.12.0'],'coroutines':['org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0'],
'serialization':['org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3'],'ktor':['io.ktor:ktor-client-cio:2.3.12'],'hibernate':['org.hibernate.orm:hibernate-core:6.5.2.Final'],
'conflict':['com.google.guava:guava:31.1-jre','com.google.guava:guava:33.4.0-jre','org.slf4j:slf4j-api:1.7.36','ch.qos.logback:logback-classic:1.5.12'],
'jackson':['com.fasterxml.jackson.core:jackson-databind:2.18.2','com.fasterxml.jackson.datatype:jackson-datatype-jsr310:2.15.0'],'aws':['software.amazon.awssdk:s3:2.29.20'],
'netty':['io.netty:netty-handler:4.1.115.Final'],'junit':['org.junit.jupiter:junit-jupiter:5.11.3'],'commons':['org.apache.httpcomponents.client5:httpclient5:5.4.1','commons-io:commons-io:2.18.0','org.apache.commons:commons-lang3:3.17.0'],
'retrofit':['com.squareup.retrofit2:converter-gson:2.11.0'],'flyway':['org.flywaydb:flyway-core:10.21.0','org.postgresql:postgresql:42.7.4','com.zaxxer:HikariCP:6.2.1'],'mockk':['io.mockk:mockk:1.13.13'],'exposed':['org.jetbrains.exposed:exposed-jdbc:0.56.0'],'arrow':['io.arrow-kt:arrow-core:1.2.4'],'koin':['io.insert-koin:koin-core:4.0.0'],
'testcontainers':['org.testcontainers:postgresql:1.20.4'],'micronaut':['io.micronaut:micronaut-http-client:4.7.5'],'ktorserver':['io.ktor:ktor-server-netty:3.0.2','ch.qos.logback:logback-classic:1.5.12'],
'springdata':['org.springframework.boot:spring-boot-starter-data-jpa:3.3.5','org.springframework.boot:spring-boot-starter-security:3.3.5'],'kafka':['org.apache.kafka:kafka-clients:3.9.0','io.micrometer:micrometer-registry-prometheus:1.14.1'],
'grpc':['io.grpc:grpc-netty-shaded:1.68.1','io.grpc:grpc-protobuf:1.68.1'],'log4j':['org.apache.logging.log4j:log4j-core:2.24.2'],'assertj':['org.assertj:assertj-core:3.26.3','org.mockito:mockito-core:5.14.2'],'guice':['com.google.inject:guice:7.0.0']}
R=S+'/res'; shutil.rmtree(R,ignore_errors=True)
for n,d in cases.items():
    os.makedirs(f'{R}/{n}'); open(f'{R}/{n}/settings.gradle','w').write(f"rootProject.name = '{n}'\n")
    open(f'{R}/{n}/build.gradle','w').write("plugins {\n    id 'java-library'\n}\nrepositories { mavenCentral() }\ndependencies {\n"+''.join(f"    implementation '{x}'\n" for x in d)+"}\n")
# One Gradle build holds every case, so the comparison starts Gradle once.
os.makedirs(R+'/all'); open(R+'/all/settings.gradle','w').write(''.join(f"include '{n}'\nproject(':{n}').projectDir = file('../{n}')\n" for n in cases))
open(R+'/all/build.gradle','w').write("""subprojects { p -> p.tasks.register('cp') { doLast { ['compile','runtime'].each { k -> p.configurations[k+'Classpath'].files.each { println "CP ${p.name} $k ${it.name}" } } } } }\n""")
g=subprocess.run([G,'-q','--continue','cp'],cwd=R+'/all',capture_output=True,text=True)
want={}
for l in g.stdout.splitlines():
    if l.startswith('CP '): _,n,k,j=l.split(); want.setdefault((n,k),[]).append(j)
if g.returncode: print('gradle:',g.stderr[:600])
from concurrent.futures import ThreadPoolExecutor
def one(n):
    p=subprocess.run([B,'--no-fallback','--classpaths'],cwd=f'{R}/{n}',env=dict(os.environ,BLOODLE_HOME=S+'/bhome'),capture_output=True,text=True)
    if p.returncode: return n,p.stderr.strip()[-200:]
    o={'compile':[],'runtime':[]}
    for l in p.stdout.splitlines(): _,k,j=l.split(' ',2); o[k].append(os.path.basename(j))
    return n,o
for n,o in ThreadPoolExecutor(4).map(one,cases):
    if isinstance(o,str): print('REFUSED',n,o); continue
    for k in 'compile','runtime':
        wl=want.get((n,k),[]); ol=o[k]; w=set(wl); o[k]=set(ol); print('OK  ' if w==o[k] else 'DIFF',n,k,len(w),len(o[k]),('same order' if wl==ol else 'other order') if w==o[k] else f'only gradle {sorted(w-o[k])} only bloodle {sorted(o[k]-w)}')
