plugins {
    kotlin("jvm")
    `java-library`
}

dependencies {
    api(project(":core"))
    implementation("com.google.guava:guava:33.4.0-jre")
    testImplementation(kotlin("test"))
}

kotlin {
    jvmToolchain(21)
}

tasks.test {
    useJUnitPlatform()
}
