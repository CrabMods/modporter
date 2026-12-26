import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.UUID

plugins {
    kotlin("jvm") version "1.9.22"
    kotlin("plugin.serialization") version "1.9.22"
    application
    jacoco
    id("com.github.johnrengelman.shadow") version "8.1.1"
}

group = "com.modporter"
version = "0.5.17"

repositories {
    mavenCentral()
}

val testKitRuntimeOnly by configurations.creating
val javaParserVersion = "3.26.4"

subprojects.filter { it.name.startsWith("shared-") }.forEach {
    it.apply(from = rootProject.file("gradle/shared.gradle"))
}
val backends = subprojects.filter { it.name.startsWith("backend-") }
val isolated = backends.filter { (groovy.json.JsonSlurper().parse(it.file("component.json")) as Map<*, *>)["isolated"] == true }
backends.forEach { it.apply(from = rootProject.file("gradle/backend.gradle")) }

dependencies {
    implementation(project(":engine"))
    for (backend in backends) {
        if (backend in isolated) runtimeOnly(project(path = backend.path, configuration = "shadow"))
        else {
            runtimeOnly(project(backend.path))
            testImplementation(project(backend.path))
        }
    }
    testImplementation("com.github.javaparser:javaparser-core:$javaParserVersion")
    testImplementation("com.github.javaparser:javaparser-symbol-solver-core:$javaParserVersion")

    // CLI framework
    implementation("com.github.ajalt.clikt:clikt:4.2.2")

    // JSON serialization for mapping rules
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.2")

    // Coroutines for parallel processing
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.7.3")

    // Logging
    implementation("io.github.microutils:kotlin-logging-jvm:3.0.5")
    implementation("ch.qos.logback:logback-classic:1.4.14")

    // Testing
    testImplementation(kotlin("test"))
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.1")
    testImplementation("com.google.code.gson:gson:2.10.1")
    testImplementation("io.kotest:kotest-assertions-core:5.8.0")
    testImplementation("net.java.dev.jna:jna:5.13.0")
    testImplementation("com.google.jimfs:jimfs:1.3.0")
    testCompileOnly(gradleTestKit())
    testKitRuntimeOnly(gradleTestKit())
}

// TestKit contributes Gradle's older parser to compilation only. Keep the
// parser API used to compile tests identical to the implementation/runtime API.
sourceSets.named("test") {
    val alignedClasspath = compileClasspath.filter { file ->
        !file.name.startsWith("javaparser-core-") ||
            file.name == "javaparser-core-$javaParserVersion.jar"
    }
    compileClasspath = files(
        alignedClasspath.filter { it.name == "javaparser-core-$javaParserVersion.jar" },
        alignedClasspath
    )
}

application {
    mainClass.set("com.modporter.cli.MainKt")
}

// Windows can supply a DOS alias for TEMP. Give JUnit canonical roots for
// the CLI and all components without changing production path validation.
allprojects {
    tasks.withType<Test>().configureEach {
        doFirst {
            val parent = systemProperties["java.io.tmpdir"] ?: System.getProperty("java.io.tmpdir")
            systemProperty("java.io.tmpdir", File(parent.toString()).toPath().toRealPath().toString())
        }
    }
}

tasks.test {
    useJUnitPlatform()
    // The full structural suite retains whole-project JavaParser graphs under JaCoCo.
    maxHeapSize = "4g"
    filter {
        excludeTestsMatching("com.modporter.integration.CompilationVerificationTest")
        excludeTestsMatching("com.modporter.transforms.LegacyPlantResolverTaskDependencyTest")
    }
    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = false
        showExceptions = true
        showCauses = true
    }
}

tasks.register<Test>("testKitTest") {
    description = "Runs Gradle TestKit-backed integration tests in an isolated task"
    group = "verification"

    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath + testKitRuntimeOnly
    filter {
        includeTestsMatching("com.modporter.integration.CompilationVerificationTest")
        includeTestsMatching("com.modporter.transforms.LegacyPlantResolverTaskDependencyTest")
    }
    shouldRunAfter(tasks.test)

    testLogging {
        events("passed", "skipped", "failed")
        showStandardStreams = false
        showExceptions = true
        showCauses = true
    }
}

tasks.named("check") {
    dependsOn("testKitTest")
}

fun Test.defaultEnvironment(name: String, value: String) {
    if (System.getenv(name).isNullOrBlank()) {
        environment(name, value)
    }
}

fun realModBenchmarkCaseIds(): String =
    file("src/test/resources/benchmarks/real-mods.tsv")
        .takeIf { it.exists() }
        ?.readLines()
        ?.asSequence()
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() && !it.startsWith("#") }
        ?.map { it.split('\t') }
        ?.filter { columns -> columns.size >= 7 && !columns[2].equals("missing", ignoreCase = true) }
        ?.map { columns -> columns[0] }
        ?.joinToString(",")
        ?: ""

// Test.maxHeapSize only limits the benchmark worker. Without an explicit child
// default, an otherwise unconfigured game JVM can size itself from the whole host.
// JAVA_TOOL_OPTIONS is also part of the native receipt fingerprint.
fun Test.configureBenchmarkHeap() {
    maxHeapSize = System.getenv("MODPORTER_BENCHMARK_MAX_HEAP") ?: "4g"
    val options = listOf("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")
    val configured = options.any { name ->
        System.getenv(name).orEmpty().split(Regex("""\s+""")).any {
            it.startsWith("-Xmx") || it.startsWith("-XX:MaxHeapSize=") || it.startsWith("-XX:MaxRAM")
        }
    }
    if (!configured) {
        val existing = System.getenv("JAVA_TOOL_OPTIONS").orEmpty()
        environment("JAVA_TOOL_OPTIONS", "$existing -Xmx4g".trim())
    }
}

tasks.register<Test>("realModBenchmark") {
    dependsOn("modporterTestingEnsure")
    description = "Ports real mod benchmark targets from src/test/resources/benchmarks/real-mods.tsv"
    group = "verification"
    useJUnitPlatform()
    configureBenchmarkHeap()
    extensions.configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isEnabled = false
    }
    environment("MODPORTER_REAL_MOD_TEST", "true")
    filter {
        includeTestsMatching("com.modporter.integration.RealModBenchmarkTest")
    }
    shouldRunAfter(tasks.test)
    outputs.upToDateWhen { false }

    testLogging {
        events("passed", "skipped", "failed", "standard_out", "standard_error")
        showStandardStreams = true
        showExceptions = true
        showCauses = true
    }
}

tasks.register<Test>("strictRealModBenchmark") {
    dependsOn("modporterTestingEnsure")
    description = "Ports real mod benchmark targets and requires strict runtime success gates"
    group = "verification"
    useJUnitPlatform()
    configureBenchmarkHeap()
    extensions.configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isEnabled = false
    }
    environment("MODPORTER_REAL_MOD_TEST", "true")
    defaultEnvironment("MODPORTER_BENCHMARK_STRICT_RUNTIME", "true")
    defaultEnvironment("MODPORTER_BENCHMARK_CASES", realModBenchmarkCaseIds())
    defaultEnvironment("MODPORTER_BENCHMARK_TIMEOUT_SECONDS", "540")
    defaultEnvironment("MODPORTER_BENCHMARK_UPDATE_README", "true")
    filter {
        includeTestsMatching("com.modporter.integration.RealModBenchmarkTest")
    }
    shouldRunAfter(tasks.test)
    outputs.upToDateWhen { false }

    testLogging {
        events("passed", "skipped", "failed", "standard_out", "standard_error")
        showStandardStreams = true
        showExceptions = true
        showCauses = true
    }
}

fun Test.configureSelectedBenchmark(scope: String) {
    dependsOn("modporterTestingEnsure")
    group = "verification"
    useJUnitPlatform()
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    configureBenchmarkHeap()
    extensions.configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isEnabled = false
    }
    environment("MODPORTER_REAL_MOD_TEST", "true")
    defaultEnvironment("MODPORTER_BENCHMARK_TIMEOUT_SECONDS", "540")
    systemProperty("modporter.benchmark.scope", scope)
    for (option in listOf("Gate", "Cases", "ResolveOnly")) {
        providers.gradleProperty("modporterBenchmark$option").orNull?.let {
            systemProperty("modporter.benchmark.${option.lowercase()}", it)
        }
    }
    filter {
        includeTestsMatching("com.modporter.integration.RealModBenchmarkTest.real mod benchmark manifest")
    }
    outputs.upToDateWhen { false }
    testLogging {
        events("passed", "failed")
    }
}

tasks.register<Test>("publicTrackingRealModBenchmark") {
    description = "Checks the latest source-branch commits of the maintained public benchmark mods"
    configureSelectedBenchmark("public-tracking")
    testLogging {
        showStandardStreams = true
    }
}

tasks.register<Test>("privateRealModBenchmark") {
    description = "Checks an explicitly selected external, private source manifest"
    configureSelectedBenchmark("private")
    doNotTrackState("Private benchmark reports are retained outside Gradle caches")
    // The private mod's nested Gradle builds inherit this setting.
    environment("GRADLE_OPTS", "${System.getenv("GRADLE_OPTS").orEmpty()} -Dorg.gradle.caching=false".trim())

    val privateRunId = "private-" + UUID.randomUUID().toString()
    val manifestPath = providers.provider {
        val value = providers.gradleProperty("modporterPrivateManifest").orNull
            ?: throw GradleException("Supply -PmodporterPrivateManifest with an external TSV file")
        val manifest = file(value).toPath().toRealPath()
        require(Files.isRegularFile(manifest) &&
            !manifest.startsWith(projectDir.toPath().toRealPath())) {
            "modporterPrivateManifest must be a file outside the public checkout"
        }
        manifest
    }
    // Keep the test framework's captured output alongside the private benchmark evidence.
    val evidenceDir = layout.dir(manifestPath.map { it.parent.resolve(privateRunId).toFile() })
    reports.junitXml.required.set(false)
    reports.html.outputLocation.set(evidenceDir.map { it.dir("test-report") })
    binaryResultsDirectory.set(evidenceDir.map { it.dir("test-results") })
    testLogging {
        showExceptions = false
        showStandardStreams = false
    }
    doFirst {
        val manifest = manifestPath.get()
        val runDir = manifest.parent.resolve(privateRunId)
        // Gradle can create the parent of its test output directories before this action.
        Files.createDirectories(runDir)
        require(Files.isDirectory(runDir, LinkOption.NOFOLLOW_LINKS) && runDir.toRealPath() == runDir &&
            !Files.exists(runDir.resolve("benchmark"), LinkOption.NOFOLLOW_LINKS)) {
            "Private benchmark run directory is linked or already in use"
        }
        logger.lifecycle("Private benchmark evidence directory: $runDir")
        systemProperty("modporter.benchmark.privateManifest", manifest.toString())
        systemProperty("modporter.benchmark.privateRunDir", runDir.toString())
    }
}

kotlin {
    jvmToolchain(17)
    sourceSets.named("main") { kotlin.include("com/modporter/cli/**") }
}

// The established integration suite still exercises internal transformations.
tasks.named<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>("compileTestKotlin") {
    // Gradle can expose a project through a JAR or through its classes directory.
    val friends = listOf(project(":backend-forge-1201"), project(":engine"))
    friendPaths.from(friends.map { it.layout.buildDirectory.dir("classes/kotlin/main") })
    friendPaths.from(configurations.testCompileClasspath.get().filter { file ->
        friends.any { file.toPath().startsWith(it.layout.buildDirectory.get().asFile.toPath()) }
    })
}
sourceSets.named("main") {
    java.include("com/modporter/cli/**")
    resources.include("modporter-version.properties")
}
tasks.processResources {
    val wrapperResourceName = "gradle-wrapper.payload"
    inputs.property("legacyResolverWrapperResourceName", wrapperResourceName)
    from("gradle/wrapper") {
        include("gradle-wrapper.jar", "gradle-wrapper.properties")
        // Shadow expands entries ending in .jar. Keep the wrapper intact as a resource.
        rename("gradle-wrapper.jar", wrapperResourceName)
        into("modporter/legacy-resolver/gradle/wrapper")
    }
    inputs.property("version", project.version.toString())
    filesMatching("modporter-version.properties") {
        expand("version" to project.version.toString())
    }

}

tasks.withType<Jar>().configureEach {
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    manifest {
        attributes(
            "Main-Class" to "com.modporter.cli.MainKt",
            "Implementation-Title" to "ModPorter",
            "Implementation-Version" to project.version.toString()
        )
    }
}

tasks.shadowJar {
    archiveClassifier.set("all")
    mergeServiceFiles()
}

// The all-in-one JAR remains the default. This ZIP contains the same resolved
// runtime as separate, versioned component JARs and a content lock.
val componentZip by tasks.registering(Exec::class) {
    val main = tasks.jar.flatMap { it.archiveFile }
    val runtime = configurations.runtimeClasspath.get()
    val producer = tasks.shadowJar.flatMap { it.archiveFile }
    val out = layout.buildDirectory.file("distributions/modporter-$version-components.zip")
    dependsOn(tasks.jar, tasks.shadowJar, runtime)
    inputs.file(producer)
    inputs.file(main)
    inputs.files(runtime)
    inputs.files("scripts/component_distribution.py", "scripts/components.py", "LICENSE", "NOTICE")
    inputs.files(fileTree("backends") { include("*/component.json") })
    inputs.property("version", project.version.toString())
    outputs.file(out)
    doFirst {
        commandLine(listOf("python", "-B", "scripts/component_distribution.py",
            "--version", project.version.toString(), "--out", out.get().asFile.absolutePath,
            "--producer", producer.get().asFile.absolutePath, "--main", main.get().asFile.absolutePath) + runtime.files.map { it.absolutePath })
    }
}

tasks.test {
    finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport {
    dependsOn(tasks.test)
    reports {
        xml.required.set(true)
        html.required.set(true)
        csv.required.set(true)
    }
}

tasks.jacocoTestCoverageVerification {
    violationRules {
        rule {
            limit {
                minimum = "0.60".toBigDecimal()
            }
        }
    }
}

apply(from = "gradle/modporter-testing.gradle")
