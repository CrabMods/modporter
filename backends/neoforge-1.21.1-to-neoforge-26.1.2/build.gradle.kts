plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("com.github.johnrengelman.shadow")
    jacoco
}

group = rootProject.group
version = rootProject.version
repositories { mavenCentral() }

val javaParserVersion = "3.28.2"
dependencies {
    compileOnly(project(":"))
    implementation("com.github.javaparser:javaparser-core:$javaParserVersion")
    implementation("com.github.javaparser:javaparser-symbol-solver-core:$javaParserVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.2")
    testImplementation(project(":"))
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.1")
}

kotlin { jvmToolchain(17) }
tasks.test {
    useJUnitPlatform()
    maxHeapSize = "1g"
    testLogging { events("passed", "skipped", "failed") }
}
tasks.processResources {
    from("validation/scripts/runtime_process_inventory.ps1") {
        into("rules/neoforge1211to2612/public-runtime")
    }
    from("src/main/java/com/modporter/rules/neoforge1211to2612/snbt/LegacySnbtGrammar.java") {
        into("rules/neoforge1211to2612")
        rename { "$it.template" }
    }
}
tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
tasks.shadowJar {
    archiveClassifier.set("backend")
    relocate("com.github.javaparser", "com.modporter.backends.neoforge2612.internal.javaparser")
    relocate("javassist", "com.modporter.backends.neoforge2612.internal.javassist")
    relocate("com.google.common", "com.modporter.backends.neoforge2612.internal.guava")
    relocate("com.google.thirdparty", "com.modporter.backends.neoforge2612.internal.guavaextras")
    dependencies {
        exclude(dependency("org.jetbrains.kotlin:.*:.*"))
        exclude(dependency("org.jetbrains.kotlinx:.*:.*"))
    }
    mergeServiceFiles()
}
