plugins {
    kotlin("jvm")
    application
}

dependencies {
    implementation(project(":text"))
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin:2.18.2")
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}

application {
    mainClass.set("demo.app.MainKt")
}
