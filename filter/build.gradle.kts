import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// Pure Kotlin/JVM: the colour engine has no Android dependency, so it can be
// tested (and its look previewed on real photos) on any desktop or CI machine.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    testImplementation(libs.junit)
}

tasks.test {
    systemProperty("samples.dir", rootProject.file("samples").absolutePath)
    maxHeapSize = "2g"
    testLogging { showStandardStreams = true }
}
