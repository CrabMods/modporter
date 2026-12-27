plugins {
    kotlin("jvm")
    id("com.github.johnrengelman.shadow")
}

// backend.gradle supplies the engine, JUnit and generated ServiceLoader resource.
// Keep the Java 25 source parser private to this backend. The host runs on JVM 17.
dependencies {
    implementation("com.github.javaparser:javaparser-core:3.28.2")
}

tasks.shadowJar {
    archiveClassifier.set("backend")
    relocate("com.github.javaparser", "com.modporter.backends.neoforge262tofabric262.internal.javaparser")
    dependencies { exclude(dependency("org.jetbrains.kotlin:.*:.*")) }
    mergeServiceFiles()
}
