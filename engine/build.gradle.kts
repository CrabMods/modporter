plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    `java-library`
}

repositories { mavenCentral() }
dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.2")
    api("io.github.microutils:kotlin-logging-jvm:3.0.5")
    implementation("net.java.dev.jna:jna:5.13.0")
}
kotlin {
    jvmToolchain(17)
    sourceSets.named("main") {
        kotlin.srcDir(rootProject.file("src/main/kotlin"))
        kotlin.exclude("com/modporter/cli/**")
    }
}
sourceSets.named("main") {
    java.srcDir(rootProject.file("src/main/java"))
}
val registry = layout.buildDirectory.dir("generated/registry")
val generateRegistry by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    inputs.files(rootProject.fileTree("backends") { include("*/component.json") })
    inputs.file(rootProject.file("scripts/components.py"))
    outputs.dir(registry)
    commandLine("python", "-B", "scripts/components.py", "--output", registry.get().asFile)
}
tasks.processResources {
    dependsOn(generateRegistry)
    from(registry)
    from(rootProject.file("LICENSE")) { into("META-INF/modporter") }
    from(rootProject.file("NOTICE")) { into("META-INF/modporter") }
    from(rootProject.file("third_party")) { into("META-INF/modporter/third-party") }
    from(rootProject.file("src/main/resources")) {
        exclude("routes/migrations.json", "rules/packs.json", "platforms/profiles.json",
            "rules/com.modporter.rules.RulePackProvider", "modporter-version.properties")
    }
}
tasks.jar {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}
