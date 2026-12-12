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
version = "0.5.3"

repositories {
    mavenCentral()
}

val testKitRuntimeOnly by configurations.creating
val javaParserVersion = "3.26.4"

dependencies {
    runtimeOnly(project(path = ":backend-neoforge-2612", configuration = "shadow"))
    // Java AST parsing
    implementation("com.github.javaparser:javaparser-core:$javaParserVersion")
    implementation("com.github.javaparser:javaparser-symbol-solver-core:$javaParserVersion")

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

tasks.register<Test>("realModBenchmark") {
    dependsOn("modporterTestingEnsure")
    description = "Ports real mod benchmark targets from src/test/resources/benchmarks/real-mods.tsv"
    group = "verification"
    // Whole-project JavaParser snapshots exceed Gradle Test's default 512 MiB heap for Create.
    maxHeapSize = "8g"
    extensions.configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isEnabled = false
    }

    useJUnitPlatform()
    maxHeapSize = System.getenv("MODPORTER_BENCHMARK_MAX_HEAP") ?: "4g"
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
    maxHeapSize = "8g"
    extensions.configure<org.gradle.testing.jacoco.plugins.JacocoTaskExtension> {
        isEnabled = false
    }

    useJUnitPlatform()
    maxHeapSize = System.getenv("MODPORTER_BENCHMARK_MAX_HEAP") ?: "4g"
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
    maxHeapSize = System.getenv("MODPORTER_BENCHMARK_MAX_HEAP") ?: "4g"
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

val forge1201ToNeo1211 = layout.projectDirectory.dir("backends/forge-1.20.1-to-neoforge-1.21.1")

kotlin {
    jvmToolchain(17)
    sourceSets.named("main") {
        kotlin.srcDir(forge1201ToNeo1211.dir("src/main/kotlin"))
    }
}

sourceSets.named("main") {
    resources.srcDir(forge1201ToNeo1211.dir("src/main/resources"))
}

tasks.processResources {
    from("scripts") {
        include(
            "fabric_h1_dispatch.py", "fabric/yarn_h1.py", "fabric/yarn_layout.py", "fabric_sdk_preflight.py",
            "fabric/yarn/YarnContract.java", "fabric/yarn/YarnPass.java", "fabric/yarn/PayloadPass.java",
            "fabric/yarn/FoodPass.java", "fabric/yarn/DebugPass.java", "fabric/yarn/PositionedPass.java",
            "fabric/yarn/AtlasPass.java", "fabric/yarn/AtlasBounds.java", "fabric/yarn/AtlasCells.java",
            "fabric/yarn/AtlasBridge.java.template",
            "fabric_yarn_export.py", "fabric_yarn_independent.py", "fabric_independent_h1.py",
            "fabric/independent/IndependentH1.java", "fabric/independent/YarnNamedTable.java",
            "fabric/independent/YarnSelectors.java",
            "fabric_h1_projection.py", "fabric/qualified_h1.py", "fabric/qualified_layout.py",
            "fabric/qualified/StateContract.java", "fabric/qualified/StatePropertyRules.java",
            "fabric/qualified/LegacyIdentityStrategy.java", "fabric/qualified/RecordVariantRule.java",
            "fabric/qualified/ImmutableReferenceView.java.template",
            "fabric_port.py", "fabric_yarn_classes.py", "fabric_yarn_route_preflight.py",
            "fabric/__init__.py", "fabric/artifact.py", "fabric/catalog.py", "fabric/effective.py", "fabric/route.py"
        )
        into("modporter/fabric-source")
    }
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
    from("LICENSE") { into("META-INF/modporter") }
    from("NOTICE") { into("META-INF/modporter") }
    from("third_party") { into("META-INF/modporter/third-party") }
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
