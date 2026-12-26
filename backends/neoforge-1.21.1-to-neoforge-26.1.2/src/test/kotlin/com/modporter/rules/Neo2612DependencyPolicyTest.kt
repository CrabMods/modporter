package com.modporter.rules

import com.modporter.core.pipeline.PassResult
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.SourceMask
import com.modporter.platforms.neoforge.ResolvedSourceModule
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.GradleVersions
import com.modporter.rules.neoforge1211to2612.Neo2612BuildPass
import com.modporter.rules.neoforge1211to2612.Neo2612Dependencies
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.*
import kotlin.test.*

/** Pins, property-solved coordinates and the policy for declared dependencies without a NeoForge 26.1.2 build. */
class Neo2612DependencyPolicyTest {
    @TempDir lateinit var temp: Path
    private fun context() = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value) }

    /** A stand-in 1.21.1 artifact: only class names and the mods.toml matter to the policy. */
    private fun jar(name: String, modId: String?, vararg classes: String): Path {
        val file = temp.resolve("repo/$name.jar")
        file.parent.createDirectories()
        ZipOutputStream(file.outputStream()).use { zip ->
            if (modId != null) {
                zip.putNextEntry(ZipEntry("META-INF/neoforge.mods.toml"))
                zip.write("modLoader=\"javafml\"\n[[mods]]\nmodId=\"$modId\"\n".toByteArray())
                zip.closeEntry()
            }
            classes.forEach { zip.putNextEntry(ZipEntry(it.replace('.', '/') + ".class")); zip.write(byteArrayOf(0)); zip.closeEntry() }
        }
        return file
    }
    private fun module(coordinate: String, file: Path, configuration: String = "compileClasspath") =
        coordinate.split(':').let { ResolvedSourceModule(it[0], it[1], it[2], file, configuration) }

    private fun project(name: String, dependencies: String, properties: String = "minecraft_version=1.21.1\nneo_version=21.1.228\n"): Path {
        val root = temp.resolve(name).createDirectories()
        put(root, "build.gradle", "plugins {\n    id 'net.neoforged.moddev' version '2.0.140'\n}\ndependencies {\n$dependencies\n}\n")
        put(root, "gradle.properties", properties)
        put(root, "settings.gradle", "rootProject.name = '$name'\n")
        put(root, "src/main/java/example/Mod.java", "package example;\n\npublic class Mod {\n}\n")
        return root
    }
    private fun run(root: Path, vararg modules: ResolvedSourceModule): PassResult =
        Neo2612BuildPass(context(), sourceModules = { modules.toList() }).apply(root)
    private fun notes(result: PassResult, section: String) = result.notes.filter { it.section == section }.joinToString("\n") { it.text }

    @Test fun `a coordinate held in one local preserves both compile and runtime uses`() {
        val lines = """
            def addon = "dev.emi:emi-neoforge:1.1.22+1.21.1"
            compileOnly addon
            runtimeOnly addon
        """.trimIndent()
        val root = project("coordinate-local", lines)
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val text = root.resolve("build.gradle").readText()
        assertTrue("def addon = \"maven.modrinth:TfSvU3a3:N2tHzL14\"" in text, text)
        assertTrue("compileOnly addon\nruntimeOnly addon" in text, text)
        val unknown = project("unpin-local", lines.replace("dev.emi:emi-neoforge:1.1.22+1.21.1", "org.example:other:1.0"))
        val original = unknown.resolve("build.gradle").readText()
        val refused = run(unknown, module("org.example:other:1.0", jar("other", "examplemod")))
        assertTrue(refused.errors.any { "No NeoForge 26.1.2 decision" in it && "org.example:other" in it }, refused.errors.joinToString())
        assertEquals(original, unknown.resolve("build.gradle").readText())
    }

    @Test fun `declared JEI source aliases update both shared properties without touching similar modules`() {
        val root = project("jei-aliases", """
            compileOnly "mezz.jei:jei-${'$'}{jei_minecraft}-common-api:${'$'}{jei_version}"
            compileOnly "mezz.jei:jei-${'$'}{jei_minecraft}-neoforge-api:${'$'}{jei_version}"
            compileOnly "other:jei-1.21-common-api:1.0"
        """.trimIndent(), "minecraft_version=1.21.1\nneo_version=21.1.228\njei_minecraft=1.21\njei_version=19.8.2.99\n")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val properties = root.resolve("gradle.properties").readText()
        assertTrue("jei_minecraft=26.1.2" in properties && "jei_version=29.53.0.115" in properties, properties)
        assertTrue("other:jei-1.21-common-api:1.0" in root.resolve("build.gradle").readText())
    }

    @Test fun `a verified main artifact replaces the compile-only API classifier`() {
        val root = project("emi-main-api", """
            |    compileOnly("dev.emi:emi-neoforge:1.1.22+1.21.1:api")
            |    runtimeOnly("dev.emi:emi-neoforge:1.1.22+1.21.1")
        """.trimMargin())
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = root.resolve("build.gradle").readText()
        assertContains(build, "compileOnly(\"maven.modrinth:TfSvU3a3:N2tHzL14\")")
        assertContains(build, "runtimeOnly(\"maven.modrinth:TfSvU3a3:N2tHzL14\")")
        assertEquals(build, repeatDependencies(root))
    }

    /** Reapply only the dependency rule; a second whole build pass has independent generated-script guards. */
    private fun repeatDependencies(root: Path, kotlinDsl: Boolean = false, catalog: PortCandidateCatalog = PortCandidateCatalog.EMPTY): String {
        fun blocks(source: String): List<IntRange> {
            val code = SourceMask.mask(source)
            return Regex("""\bdependencies\s*\{""").findAll(code).map { match ->
                var depth = 1
                var end = match.range.last + 1
                while (depth != 0 && end < code.length) {
                    if (code[end] == '{') depth++ else if (code[end] == '}') depth--
                    end++
                }
                match.range.first until end
            }.toList()
        }
        val rule = Neo2612Dependencies(context().target.coordinate, catalog)
        val plan = rule.plan(root, listOf(root), root, ::blocks, emptyList(), emptyMap())
        assertTrue(plan.errors.isEmpty(), plan.errors.joinToString())
        val source = root.resolve(if (kotlinDsl) "build.gradle.kts" else "build.gradle").readText()
        return rule.migrate(source, blocks(source), kotlinDsl, plan)
    }

    @Test fun `required mod runtime closure is pinned without changing compile visibility`() {
        val root = project("runtime-closure", "    runtimeOnly 'maven.modrinth:better-combat:old'")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = root.resolve("build.gradle").readText()
        assertTrue(build.contains("runtimeOnly 'maven.modrinth:better-combat:YPa9bdAg'"), build)
        assertTrue(build.contains("add(\"runtimeOnly\", \"maven.modrinth:player-animation-library:xzViDgSE\")"), build)
        assertTrue(build.contains("add(\"runtimeOnly\", \"maven.modrinth:cloth-config:TimoYzse\")"), build)
        assertFalse(build.contains("compileOnly") || build.contains("implementation"), build)
        assertTrue(notes(result, "Required runtime dependencies").contains("version/xzViDgSE"), result.notes.toString())
        assertEquals(build, repeatDependencies(root), "runtime closure must be idempotent")
    }

    @Test fun `compile only parents do not install their required runtime mods`() {
        for (configuration in listOf("compileOnly", "compileOnlyApi", "testCompileOnly", "testCompileOnlyApi", "annotationProcessor")) {
            val root = project("closure-$configuration", "    $configuration(\"maven.modrinth:better-combat:old\")")
            val result = run(root)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val build = root.resolve("build.gradle").readText()
            assertFalse(build.contains("player-animation-library") || build.contains("cloth-config"), build)
        }
    }

    @Test fun `runtime additions preserve source set and mod configuration in both DSLs`() {
        for (kotlinDsl in listOf(false, true)) {
            val root = project("scopes-$kotlinDsl", """
                |    testImplementation("maven.modrinth:better-combat:old")
                |    modApi("maven.modrinth:better-combat:old")
                |    localRuntime("maven.modrinth:better-combat:old")
                |    runtimeOnly("maven.modrinth:player-animation-library:old")
            """.trimMargin())
            val script = root.resolve(if (kotlinDsl) "build.gradle.kts" else "build.gradle")
            if (kotlinDsl) {
                Files.move(root.resolve("build.gradle"), script)
                script.writeText(script.readText().replace("id 'net.neoforged.moddev' version '2.0.140'", "id(\"net.neoforged.moddev\") version \"2.0.140\""))
            }
            val result = run(root)
            assertTrue(result.errors.isEmpty(), result.errors.joinToString())
            val build = script.readText()
            for (bucket in listOf("testRuntimeOnly", "modRuntimeOnly", "localRuntime")) {
                assertTrue(build.contains("add(\"$bucket\", \"maven.modrinth:player-animation-library:xzViDgSE\")"), build)
                assertTrue(build.contains("add(\"$bucket\", \"maven.modrinth:cloth-config:TimoYzse\")"), build)
            }
            assertEquals(build, repeatDependencies(root, kotlinDsl))
        }
    }

    @Test fun `existing runtime declarations deduplicate closure but compile only and classifiers do not`() {
        val root = project("dedup-closure", """
            |    add("runtimeOnly", "maven.modrinth:better-combat:old")
            |    add("runtimeOnly", "maven.modrinth:player-animation-library:old")
            |    implementation("maven.modrinth:cloth-config:old")
            |    runtimeOnly("maven.modrinth:better-combat:old")
        """.trimMargin())
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = root.resolve("build.gradle").readText()
        assertEquals(1, Regex("maven\\.modrinth:player-animation-library:").findAll(build).count(), build)
        assertEquals(1, Regex("maven\\.modrinth:cloth-config:").findAll(build).count(), build)
        val incomplete = project("incomplete-closure", """
            |    implementation("maven.modrinth:better-combat:old")
            |    compileOnly("maven.modrinth:player-animation-library:old")
            |    runtimeOnly("maven.modrinth:cloth-config:old:api")
        """.trimMargin())
        val incompleteResult = run(incomplete)
        assertTrue(incompleteResult.errors.isEmpty(), incompleteResult.errors.joinToString())
        val completed = incomplete.resolve("build.gradle").readText()
        assertTrue(completed.contains("add(\"runtimeOnly\", \"maven.modrinth:player-animation-library:xzViDgSE\")"), completed)
        assertTrue(completed.contains("add(\"runtimeOnly\", \"maven.modrinth:cloth-config:TimoYzse\")"), completed)
    }

    @Test fun `a required runtime closure with packaged or platform parent fails without writing`() {
        for (statement in listOf("jarJar(\"maven.modrinth:better-combat:old\")",
                "implementation(jarJar(\"maven.modrinth:better-combat:old\"))",
                "runtimeOnly(platform(\"maven.modrinth:better-combat:old\"))",
                "add(\"runtimeOnly\", jarJar(\"maven.modrinth:better-combat:old\"))",
                "add(\"runtimeOnly\", platform(\"maven.modrinth:better-combat:old\"))")) {
            val root = project("packaging-${statement.hashCode()}", "    $statement")
            val before = root.resolve("build.gradle").readText()
            val result = run(root)
            assertTrue(result.errors.any { it.contains("required runtime dependencies") && it.contains("not supported") }, result.errors.joinToString())
            assertEquals(before, root.resolve("build.gradle").readText())
        }
    }

    @Test fun `a closure child with packaging or unproven artifact settings refuses before edits`() {
        for (statement in listOf(
                "jarJar(\"maven.modrinth:player-animation-library:old\")",
                "runtimeOnly(jarJar(\"maven.modrinth:player-animation-library:old\"))",
                "add(\"runtimeOnly\", jarJar(\"maven.modrinth:player-animation-library:old\"))",
                "runtimeOnly(platform(\"maven.modrinth:player-animation-library:old\"))",
                "runtimeOnly(\"maven.modrinth:player-animation-library:old\") { artifact { classifier = \"api\" } }",
                "runtimeOnly(\"maven.modrinth:player-animation-library:old\") { isTransitive = false }",
                "runtimeOnly(\"maven.modrinth:player-animation-library:old@pom\")")) {
            val root = project("child-settings-${statement.hashCode()}", "    runtimeOnly(\"maven.modrinth:better-combat:old\")\n    $statement")
            val before = root.resolve("build.gradle").readText()
            val result = run(root)
            assertTrue(result.errors.any { it.contains("Required runtime dependency") && it.contains("unsupported") }, result.errors.joinToString())
            assertEquals(before, root.resolve("build.gradle").readText())
        }
    }

    @Test fun `a runtime parent must supply its main mod artifact`() {
        for (statement in listOf(
                "runtimeOnly(\"maven.modrinth:better-combat:old\") { artifact { classifier = \"api\" } }",
                "add(\"runtimeOnly\", \"maven.modrinth:better-combat:old\") { capabilities { requireCapability(\"other:mod:1\") } }",
                "runtimeOnly(\"maven.modrinth:better-combat:old:api\")",
                "runtimeOnly(\"maven.modrinth:better-combat:old@pom\")")) {
            val root = project("parent-artifact-${statement.hashCode()}", "    $statement")
            val before = root.resolve("build.gradle").readText()
            val result = run(root)
            assertTrue(result.errors.any { it.contains("main mod artifact selection is not supported") }, result.errors.joinToString())
            assertEquals(before, root.resolve("build.gradle").readText())
        }
    }

    @Test fun `a cursemaven declaration keeps cursemaven and takes the 26_1_2 file id`() {
        val root = project("cursemaven", "    compileOnly \"curse.maven:jade-324717:5813144\"\n    compileOnly \"curse.maven:lootr-361276:5832064\"")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = root.resolve("build.gradle").readText()
        assertTrue(build.contains("compileOnly \"curse.maven:jade-324717:9156414\""), build)
        assertTrue(build.contains("compileOnly \"curse.maven:lootr-361276:8977039\""), build)
        assertTrue(build.contains("https://www.cursemaven.com"), build)
        assertTrue(notes(result, "Pinned dependencies").contains("curse.maven:lootr-361276"), result.notes.toString())
    }

    @Test fun `interpolated coordinates solve their properties and literalize segments the template cannot express`() {
        val root = project("interpolated", """
            |    compileOnly("dev.engine-room.flywheel:flywheel-neoforge-api-${'$'}{flywheel_minecraft_version}:${'$'}{flywheel_version}")
            |    runtimeOnly(jarJar("dev.engine-room.flywheel:flywheel-neoforge-${'$'}{flywheel_minecraft_version}:${'$'}{flywheel_version}") {
            |        version {
            |            strictly "[1.0,2.0)"
            |            prefer flywheel_version
            |        }
            |    })
            |    runtimeOnly("dev.engine-room.vanillin:vanillin-neoforge-${'$'}{flywheel_minecraft_version}:${'$'}{vanillin_version}")
            |    jarJar(implementation("net.createmod.ponder:ponder-neoforge:${'$'}{ponder_version}"))
        """.trimMargin(), "minecraft_version=1.21.1\nflywheel_minecraft_version=1.21.1\nflywheel_version=1.0.6\nvanillin_version=1.1.3-41\nponder_version=1.0.87+mc1.21.1\n")
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = root.resolve("build.gradle").readText()
        assertTrue(build.contains("compileOnly(\"dev.engine-room.flywheel:flywheel-neoforge:${'$'}{flywheel_version}:api\")"), build)
        assertTrue(build.contains("runtimeOnly(jarJar(\"dev.engine-room.flywheel:flywheel-neoforge:${'$'}{flywheel_version}\") {"), build)
        assertTrue(build.contains("strictly \"[1.0,2.0)\"") && build.contains("prefer flywheel_version"), build)
        assertTrue(build.contains("runtimeOnly(\"dev.engine-room.vanillin:vanillin-neoforge:${'$'}{vanillin_version}\")"), build)
        assertTrue(build.contains("apply from: file('gradle/modporter-catnip-sides.gradle')"), build)
        assertTrue(build.contains("jarJar(implementation(project.modporterCatnip))"), build)
        assertTrue(build.contains("jarJar(implementation(\"net.createmod.ponder:ponder-neoforge:${'$'}{ponder_version}\") {") &&
            build.contains("exclude group: \"net.createmod.catnip\", module: \"catnip-neoforge\""), build)
        val properties = root.resolve("gradle.properties").readText()
        assertTrue(properties.contains("flywheel_version=1.0.7-mc26.1-16"), properties)
        assertTrue(properties.contains("vanillin_version=1.1.4-mc26.1-16"), properties)
        assertTrue(properties.contains("ponder_version=1.0.52+mc26.1.2"), properties)
        assertTrue(properties.contains("flywheel_minecraft_version=1.21.1"), properties)
        assertTrue(notes(result, "Pinned dependencies").contains("gradle property `flywheel_version`"), result.notes.toString())
    }

    @Test fun `a property that pinned coordinates need at different values fails closed`() {
        val root = project("conflict", "    compileOnly \"cc.tweaked:cc-tweaked-1.21.1-core-api:${'$'}shared\"\n    compileOnly \"dev.ftb.mods:ftb-chunks-neoforge:${'$'}shared\"",
            "minecraft_version=1.21.1\nshared=1.116.1\n")
        val before = root.resolve("build.gradle").readText()
        val result = run(root)
        assertTrue(result.errors.any { it.contains("Property shared feeds dependency coordinates that need different values") }, result.errors.joinToString())
        assertEquals(before, root.resolve("build.gradle").readText())
    }

    @Test fun `a changed property with another use fails closed`() {
        val root = project("shared-use", "    implementation \"net.createmod.ponder:ponder-neoforge:${'$'}{ponder_version}\"",
            "minecraft_version=1.21.1\nponder_version=1.0.87+mc1.21.1\n")
        root.resolve("build.gradle").appendText("\nversion = ponder_version\n")
        val result = run(root)
        assertTrue(result.errors.any { it.contains("Property ponder_version must change") && it.contains("build.gradle:") }, result.errors.joinToString())
    }

    @Test fun `managed property mismatch in multi-placeholder segment literalizes segment without mutating properties`() {
        val root = project("managed-segment", "    implementation \"example.lib:helper:${'$'}{minecraft_version}-${'$'}{helper_version}\"",
            "minecraft_version=1.21.1\nneo_version=21.1.228\nhelper_version=4.2.0\n")
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", "[[mods]]\nmodId=\"example\"\n[[dependencies.example]]\nmodId=\"helper\"\nversionRange=\"[${'$'}{minecraft_version}-${'$'}{helper_version},)\"\n")
        val artifact = put(temp, "ports-managed/maven/org/example/ports/helper-port/4.2.0-26.1.2-modporter.1/helper-port-4.2.0-26.1.2-modporter.1.jar", "fixture")
        val receipt = put(temp, "ports-managed/r.json", "{\"fixture\":true}")
        fun sha(path: Path) = java.security.MessageDigest.getInstance("SHA-256").digest(path.readBytes()).joinToString("") { "%02x".format(it) }
        val catalogFile = put(
            temp,
            "ports-managed/ports.json",
            """{"schemaVersion":1,"candidates":[{"sourceModule":"example.lib:helper","targetPlatform":"neoforge@26.1.2","coordinate":"org.example.ports:helper-port:4.2.0-26.1.2-modporter.1","repository":"maven","sha256":"${sha(artifact)}","upstreamUrl":"https://example.invalid/helper","sourceRevision":"${"c".repeat(40)}","license":"MIT","packagePrefixes":["example.lib."],"validationReceipt":"r.json","validationReceiptSha256":"${sha(receipt)}"}]}"""
        )
        val catalog = PortCandidateCatalog.load(catalogFile)
        val depRule = Neo2612Dependencies(context().target.coordinate, catalog)
        val build = root.resolve("build.gradle")
        val blocks: (String) -> List<IntRange> = { src ->
            val code = SourceMask.mask(src)
            Regex("""\bdependencies\s*\{""").findAll(code).map { it.range.first..matchingBrace(code, it.range.last) }.toList()
        }
        val plan = depRule.plan(root, listOf(root), root, blocks, emptyList(), mapOf("minecraft_version" to "26.1.2"))
        assertTrue(plan.errors.isEmpty(), plan.errors.joinToString())
        assertTrue(plan.propertyUpdates.isEmpty(), plan.propertyUpdates.toString())
        val migrated = depRule.migrate(build.readText(), blocks(build.readText()), false, plan)
        assertTrue(migrated.contains("org.example.ports:helper-port:4.2.0-26.1.2-modporter.1"), migrated)
    }

    private fun matchingBrace(code: String, open: Int): Int {
        var depth = 1
        var index = open + 1
        while (depth != 0 && index < code.length) {
            if (code[index] == '{') depth++ else if (code[index] == '}') depth--
            index++
        }
        return index - 1
    }

    @Test fun `jarJar version constraints follow the pinned version`() {
        val root = project("jarjar", """
            |    implementation "com.aetherteam.nitrogen:nitrogen_internals:1.21.1-1.1.25-neoforge"
            |    jarJar("com.aetherteam.nitrogen:nitrogen_internals:1.21.1-1.1.25-neoforge") {
            |        version {
            |            strictly "[1.21.1-1.1.25-neoforge,)"
            |            prefer "1.21.1-1.1.25-neoforge"
            |        }
            |    }
        """.trimMargin())
        val result = run(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = root.resolve("build.gradle").readText()
        assertTrue(build.contains("jarJar(\"com.aetherteam.nitrogen:nitrogen_internals:26.1.2-1.3.5-neoforge\")"), build)
        assertTrue(build.contains("strictly \"[1.21.1-1.1.25-neoforge,)\""), build)
        assertTrue(build.contains("prefer \"26.1.2-1.3.5-neoforge\""), build)
    }

    @Test fun `development runtime and unreferenced dependencies without a build are dropped`() {
        val root = project("drop", """
            |    runtimeOnly "maven.modrinth:playeranimator:2.0.4+1.21.1-forge"
            |    compileOnly "curse.maven:citadel-331936:7476597"
            |    compileOnly "net.fabricmc:fabric-loader:0.16.14"
        """.trimMargin())
        val animator = jar("playeranimator", "playeranimator", "dev.kosmx.playerAnim.api.PlayerAnimationAccess")
        val citadel = jar("citadel", "citadel", "com.github.alexthe666.citadel.Citadel")
        val result = run(root, module("maven.modrinth:playeranimator:2.0.4+1.21.1-forge", animator, "runtimeClasspath"),
            module("curse.maven:citadel-331936:7476597", citadel))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = root.resolve("build.gradle").readText()
        assertFalse(build.contains("playeranimator"), build)
        assertFalse(build.contains("citadel"), build)
        assertTrue(build.contains("compileOnly \"net.fabricmc:fabric-loader:0.16.14\""), build)
        val dropped = notes(result, "Dropped dependencies")
        assertTrue(dropped.contains("development runtime only") && dropped.contains("no project source or resource names a type"), dropped)
    }

    @Test fun `a pinned Botania provider keeps its optional handler registration and compile-only scope`() {
        val root = project("botania", """    compileOnly "vazkii.botania:botania-neoforge-1.21.1:452-SNAPSHOT" """)
        val handler = put(root, "src/main/java/example/Provider.java", """
            package example;
            import vazkii.botania.api.item.BlockProvider;
            class Provider { BlockProvider provider; }
        """.trimIndent())
        val registrar = put(root, "src/main/java/example/Registrar.java", """
            package example;
            import net.neoforged.fml.ModList;
            class Registrar { void setup() { if (ModList.get().isLoaded("botania")) new Provider(); } }
        """.trimIndent())
        val original = listOf(handler, registrar).associateWith { it.readText() }
        val botania = jar("botania", "botania", "vazkii.botania.api.item.BlockProvider")
        val result = run(root, module("vazkii.botania:botania-neoforge-1.21.1:452-SNAPSHOT", botania))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertTrue(notes(result, "Excluded integrations").isEmpty())
        original.forEach { (file, source) -> assertEquals(source, file.readText()) }
        val build = root.resolve("build.gradle").readText()
        assertContains(build, """compileOnly "curse.maven:botania-revived-1725641:10205416" """.trimEnd())
        assertFalse(build.contains("runtimeOnly"), build)
        assertEquals(build, repeatDependencies(root))
    }

    @Test fun `a guarded optional integration is excluded with its proof`() {
        val root = project("guarded", "    compileOnly \"maven.modrinth:quark:4.1-488\"")
        put(root, "src/main/java/example/HandlerQuark.java", """
            package example;

            import org.violetmoon.quark.base.Quark;

            public class HandlerQuark implements Handler {
                public int count(Quark provider) { return Helper.size(provider); }
            }
        """.trimIndent())
        put(root, "src/main/java/example/Helper.java", "package example;\n\nclass Helper {\n    static int size(Object o) { return 1; }\n}\n")
        put(root, "src/main/java/example/Handler.java", "package example;\n\npublic interface Handler {\n}\n")
        val registrar = put(root, "src/main/java/example/Registrar.java", """
            package example;

            import java.util.List;
            import net.neoforged.fml.ModList;
            import example.HandlerQuark;

            public class Registrar {
                public static void register(List<Handler> handlers) {
                    handlers.add(new Handler() {});
                    if (ModList.get().isLoaded("quark")) {
                        handlers.add(new HandlerQuark());
                        System.out.println("Quark integration added");
                    }
                }
            }
        """.trimIndent())
        val quark = jar("quark", "quark", "org.violetmoon.quark.base.Quark")
        val result = run(root, module("maven.modrinth:quark:4.1-488", quark))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(root.resolve("src/main/java/example/HandlerQuark.java").exists())
        assertFalse(root.resolve("src/main/java/example/Helper.java").exists(), "a class used only by the integration goes with it")
        assertTrue(root.resolve("src/main/java/example/Handler.java").exists(), "an interface the kept code uses stays")
        val kept = registrar.readText()
        assertFalse(kept.contains("HandlerQuark"), kept)
        assertFalse(kept.contains("isLoaded"), kept)
        assertTrue(kept.contains("handlers.add(new Handler() {});"), kept)
        assertFalse(root.resolve("build.gradle").readText().contains("quark"))
        val excluded = notes(result, "Excluded integrations")
        assertTrue(excluded.contains("removed integration class src/main/java/example/HandlerQuark.java (references org.violetmoon.quark.base.Quark"), excluded)
        assertTrue(excluded.contains("src/main/java/example/Registrar.java:10: removed the statement guarded by `ModList.get().isLoaded(\"quark\")`"), excluded)
        assertTrue(excluded.contains("no NeoForge 26.1.2 build (survey 2026-11-17"), excluded)
    }

    @Test fun `guard flags, short-circuit operands, early exits, mixins and services are excluded precisely`() {
        val root = project("shapes", "    compileOnly \"maven.modrinth:quark:4.1-488\"")
        put(root, "src/main/java/example/Compat.java", """
            package example;

            import net.neoforged.fml.ModList;

            public final class Compat {
                static final String QUARK = "quark";
                public static final boolean QUARK_LOADED = ModList.get().isLoaded(QUARK);
                public static boolean quarkLoaded() { return ModList.get().isLoaded(Compat.QUARK); }
            }
        """.trimIndent())
        put(root, "src/main/java/example/QuarkBridge.java", """
            package example;

            import org.violetmoon.quark.base.Quark;

            public class QuarkBridge implements org.violetmoon.quark.api.IQuarkService {
                public static boolean backpack(Object screen) { return Quark.isBackpack(screen); }
                public static void init() { Quark.init(); }
            }
        """.trimIndent())
        put(root, "src/main/java/example/mixin/QuarkScreenMixin.java", """
            package example.mixin;

            import org.spongepowered.asm.mixin.Mixin;
            import org.violetmoon.quark.base.Quark;

            @Mixin(Quark.class)
            public class QuarkScreenMixin {
            }
        """.trimIndent())
        put(root, "src/main/java/example/mixin/VanillaMixin.java", "package example.mixin;\n\nimport org.spongepowered.asm.mixin.Mixin;\n\n@Mixin(Object.class)\npublic class VanillaMixin {\n}\n")
        val hooks = put(root, "src/main/java/example/Hooks.java", """
            package example;

            import net.neoforged.fml.ModList;

            public class Hooks {
                public static boolean button(Object screen, boolean show) {
                    return screen instanceof String || (ModList.get().isLoaded("quark") && QuarkBridge.backpack(screen)) && show;
                }
                public static void setup() {
                    if (Compat.QUARK_LOADED) QuarkBridge.init();
                    else System.out.println("no quark");
                }
                public static int test() {
                    if (!Compat.quarkLoaded()) {
                        return 0;
                    }
                    QuarkBridge.init();
                    return 1;
                }
            }
        """.trimIndent())
        val mixins = put(root, "src/main/resources/example.mixins.json", """
            {
              "required": true,
              "package": "example.mixin",
              "mixins": [
                "QuarkScreenMixin",
                "VanillaMixin"
              ]
            }
        """.trimIndent())
        val service = put(root, "src/main/resources/META-INF/services/org.violetmoon.quark.api.IQuarkService", "example.QuarkBridge\n")
        val quark = jar("quark", "quark", "org.violetmoon.quark.base.Quark", "org.violetmoon.quark.api.IQuarkService")
        val result = run(root, module("maven.modrinth:quark:4.1-488", quark))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(root.resolve("src/main/java/example/QuarkBridge.java").exists())
        assertFalse(root.resolve("src/main/java/example/mixin/QuarkScreenMixin.java").exists())
        assertTrue(root.resolve("src/main/java/example/Compat.java").exists(), "the guard flags stay")
        val kept = hooks.readText()
        assertTrue(kept.contains("(ModList.get().isLoaded(\"quark\") && false) && show"), kept)
        assertTrue(kept.contains("System.out.println(\"no quark\");") && !kept.contains("Compat.QUARK_LOADED"), kept)
        // The early exit always runs without the mod: it stays (unwrapped) and the dead remainder goes.
        assertTrue(Regex("""int test\(\) \{\s*\{\s*return 0;\s*}\s*}""").containsMatchIn(kept) && !kept.contains("return 1;"), kept)
        assertFalse(kept.contains("QuarkBridge"), kept)
        val config = mixins.readText()
        assertFalse(config.contains("QuarkScreenMixin"), config)
        assertTrue(config.contains("\"VanillaMixin\""), config)
        assertFalse(service.readText().contains("QuarkBridge"))
    }

    @Test fun `an unguarded entry into an integration fails closed and names it`() {
        val root = project("unguarded", "    compileOnly \"curse.maven:farmers-delight-398521:8083481\"")
        put(root, "src/main/java/example/FdHandler.java", """
            package example;

            import vectorwing.farmersdelight.common.registry.ModEffects;

            public class FdHandler {
                public static Object effect() { return ModEffects.NOURISHMENT; }
            }
        """.trimIndent())
        put(root, "src/main/java/example/FdCompat.java", "package example;\n\npublic class FdCompat {\n    public static void init() { FdHandler.effect(); }\n}\n")
        val main = put(root, "src/main/java/example/Main.java", """
            package example;

            public class Main {
                static void setup(java.util.Map<String, Runnable> compat) {
                    compat.put("farmersdelight", FdCompat::init);
                }
            }
        """.trimIndent())
        val before = main.readText()
        val fd = jar("fd", "farmersdelight", "vectorwing.farmersdelight.common.registry.ModEffects")
        val result = run(root, module("curse.maven:farmers-delight-398521:8083481", fd))
        // FdCompat does not name the dependency, so it is a caller of the integration, not part of it.
        assertTrue(result.errors.any { it.contains("src/main/java/example/FdCompat.java:4: unguarded entry into integration class src/main/java/example/FdHandler.java") }, result.errors.joinToString())
        assertEquals(before, main.readText())
        assertTrue(root.resolve("src/main/java/example/FdHandler.java").exists())
    }

    /** A minimal class file `name extends superName` (JVMS 4.1): the policy reads only its supertypes. */
    private fun classFile(name: String, superName: String): ByteArray {
        val bytes = java.io.ByteArrayOutputStream()
        java.io.DataOutputStream(bytes).use { out ->
            out.writeInt(0xCAFEBABE.toInt()); out.writeShort(0); out.writeShort(65)
            out.writeShort(5)
            out.writeByte(1); out.writeUTF(name.replace('.', '/')); out.writeByte(7); out.writeShort(1)
            out.writeByte(1); out.writeUTF(superName.replace('.', '/')); out.writeByte(7); out.writeShort(3)
            out.writeShort(0x0421); out.writeShort(2); out.writeShort(4)
            repeat(4) { out.writeShort(0) }
        }
        return bytes.toByteArray()
    }

    /** A library whose abstract provider extends the 1.21.1 RecipeProvider. */
    private fun providerLibrary(): Path {
        val file = temp.resolve("repo/provider-library.jar")
        file.parent.createDirectories()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("lib/data/AbstractRecipeProvider.class"))
            zip.write(classFile("lib.data.AbstractRecipeProvider", "net.minecraft.data.recipes.RecipeProvider"))
            zip.closeEntry()
        }
        return file
    }

    private val conditioned = """"neoforge:conditions": [{"type": "neoforge:mod_loaded", "modid": "farmersdelight"}]"""

    /** A recipe provider (through a library superclass) with one plain and two Farmer's Delight statements. */
    private fun datagenProject(name: String, canvasStatement: String, canvasRecipe: String?): Path {
        val root = project(name, "    compileOnly \"maven.modrinth:farmers-delight:1.21.1-1.3.4\"", "minecraft_version=1.21.1\nneo_version=21.1.228\nmod_version=1.0.0\n")
        put(root, "src/main/java/example/Mod.java", "package example;\n\npublic class Mod {\n    public static final String MODID = \"example\";\n}\n")
        put(root, "src/main/java/example/data/DataGen.java", """
            package example.data;

            import net.minecraft.data.PackOutput;

            public class DataGen {
                public static Object gather(PackOutput output) { return new ModRecipes(output); }
            }
        """.trimIndent())
        put(root, "src/main/java/example/data/Compat.java", """
            package example.data;

            import net.minecraft.data.recipes.RecipeOutput;
            import net.minecraft.resources.ResourceLocation;

            public final class Compat {
                public static Compat when(Object recipe, String modid) { return new Compat(); }
                public void build(RecipeOutput output, String namespace, String path) { ResourceLocation.fromNamespaceAndPath(namespace, path); }
            }
        """.trimIndent())
        put(root, "src/main/java/example/data/ModRecipes.java", """
            package example.data;

            import example.Mod;
            import lib.data.AbstractRecipeProvider;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.recipes.*;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.item.Items;
            import vectorwing.farmersdelight.FarmersDelight;
            import vectorwing.farmersdelight.common.registry.ModItems;

            public class ModRecipes extends AbstractRecipeProvider {
                public ModRecipes(PackOutput output) { super(output); }

                @Override
                protected void buildRecipes(RecipeOutput consumer) {
                    ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, Items.PAPER).requires(Items.SUGAR_CANE).save(consumer, ResourceLocation.fromNamespaceAndPath(Mod.MODID, "paper"));
                    integration(consumer);
                }

                private void integration(RecipeOutput consumer) {
                    $canvasStatement
                    ShapelessRecipeBuilder.shapeless(RecipeCategory.MISC, ModItems.ROPE.get()).requires(Items.STRING).save(consumer, ResourceLocation.fromNamespaceAndPath(Mod.MODID, "rope_from_string"));
                }
            }
        """.trimIndent())
        val generated = "src/generated/resources/data"
        put(root, "$generated/example/recipe/paper.json", """{"type": "minecraft:crafting_shapeless", "ingredients": [{"item": "minecraft:sugar_cane"}], "result": {"id": "minecraft:paper"}}""")
        canvasRecipe?.let { put(root, "$generated/example/recipe/canvas_from_straw.json", it) }
        put(root, "$generated/example/recipe/rope_from_string.json",
            """{$conditioned, "type": "minecraft:crafting_shapeless", "ingredients": [{"item": "minecraft:string"}], "result": {"id": "farmersdelight:rope"}}""")
        put(root, "$generated/example/advancement/recipes/misc/rope_from_string.json",
            """{$conditioned, "parent": "minecraft:recipes/root", "criteria": {}, "rewards": {"recipes": ["example:rope_from_string"]}}""")
        // Optional entries name the integration's ids without its classes: the 26.1.2 run writes them itself.
        put(root, "$generated/c/tags/item/straw.json", """{"values": ["example:straw", {"id": "farmersdelight:straw", "required": false}]}""")
        put(root, "MODPORTER-PROVENANCE.json", """{"schemaVersion":1,"candidate":{"version":"1.0.0","displayName":"Example","modId":"example"},"generator":{"name":"ModPorter","jarSha256":"previous"},"generatedSupportSources":[]}""")
        return root
    }

    private val canvasStatement = "Compat.when(ShapedRecipeBuilder.shaped(RecipeCategory.MISC, ModItems.CANVAS.get()).pattern(\"##\"), FarmersDelight.MODID).build(consumer, Mod.MODID, \"canvas_from_straw\");"
    private val canvasRecipe = """{$conditioned, "type": "minecraft:crafting_shaped", "key": {"#": {"tag": "c:straw"}}, "pattern": ["##"], "result": {"id": "farmersdelight:canvas"}}"""
    private fun fdModules() = arrayOf(module("maven.modrinth:farmers-delight:1.21.1-1.3.4",
        jar("farmersdelight", "farmersdelight", "vectorwing.farmersdelight.FarmersDelight", "vectorwing.farmersdelight.common.registry.ModItems")),
        module("example.lib:provider-library:1.0", providerLibrary()))

    @Test fun `data generator statements that need an integration without a build are skipped and their accepted outputs carried`() {
        val root = datagenProject("carried", canvasStatement, canvasRecipe)
        val carried = com.modporter.rules.neoforge1211to2612.Neo2612CarriedOutputs()
        val modules = fdModules().toList()
        val result = Neo2612BuildPass(context(), sourceModules = { modules }, carriedOutputs = carried).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val provider = root.resolve("src/main/java/example/data/ModRecipes.java").readText()
        assertFalse(provider.contains("vectorwing") || provider.contains("ModItems") || provider.contains("canvas_from_straw"), provider)
        assertTrue(provider.contains("save(consumer, ResourceLocation.fromNamespaceAndPath(Mod.MODID, \"paper\"));"), provider)
        assertTrue(provider.contains("integration(consumer);") && provider.contains("private void integration(RecipeOutput consumer) {"), provider)
        assertTrue(root.resolve("src/main/java/example/data/DataGen.java").readText().contains("new ModRecipes(output)"))
        val carriedRoot = root.resolve("src/carried/resources/data/example")
        assertEquals(setOf("recipe/canvas_from_straw.json", "recipe/rope_from_string.json", "advancement/recipes/misc/rope_from_string.json"),
            Files.walk(carriedRoot).use { files -> files.filter { it.isRegularFile() }.map { carriedRoot.relativize(it).toString().replace('\\', '/') }.toList() }.toSet())
        val generated = root.resolve("src/generated/resources/data")
        assertFalse(generated.resolve("example/recipe/canvas_from_straw.json").exists(), "carried outputs leave the datagen output directory")
        assertTrue(generated.resolve("example/recipe/paper.json").exists() && generated.resolve("c/tags/item/straw.json").exists(), "outputs the 26.1.2 run writes stay")
        assertTrue(root.resolve("build.gradle").readText().contains("sourceSets.main.resources.srcDir('src/carried/resources')"), root.resolve("build.gradle").readText())
        assertFalse(root.resolve("build.gradle").readText().contains("farmers-delight"))
        val excluded = notes(result, "Excluded integrations")
        assertTrue(excluded.contains("src/main/java/example/data/ModRecipes.java:22: skipped the data generator statement") &&
            excluded.contains("maven.modrinth:farmers-delight has no NeoForge 26.1.2 build"), excluded)
        assertTrue(notes(result, "Carried data generator outputs").contains("src/carried/resources/data/example/advancement/recipes/misc/rope_from_string.json` (recipe example:rope_from_string)"), result.notes.toString())

        // The existing recipe rules convert the carried files; the conditions stay.
        val resources = com.modporter.rules.neoforge1211to2612.Neo2612ResourcesPass(context()).apply(root)
        assertTrue(resources.errors.isEmpty(), resources.errors.joinToString())
        val canvas = Json.parseToJsonElement(carriedRoot.resolve("recipe/canvas_from_straw.json").readText()).jsonObject
        assertEquals("#c:straw", canvas.getValue("key").jsonObject.getValue("#").jsonPrimitive.content)
        assertEquals("farmersdelight", canvas.getValue("neoforge:conditions").jsonArray.single().jsonObject.getValue("modid").jsonPrimitive.content)

        val provenance = com.modporter.rules.neoforge1211to2612.Neo2612ProvenancePass(context(), carried).apply(root)
        assertTrue(provenance.errors.isEmpty(), provenance.errors.joinToString())
        val record = Json.parseToJsonElement(root.resolve("MODPORTER-PROVENANCE.json").readText()).jsonObject.getValue("carriedDataOutputs").jsonObject
        assertEquals("src/carried/resources", record.getValue("root").jsonPrimitive.content)
        val files = record.getValue("files").jsonArray.map { it.jsonObject }
        assertEquals(3, files.size)
        val canvasRecord = files.single { it.getValue("path").jsonPrimitive.content == "data/example/recipe/canvas_from_straw.json" }
        assertEquals(com.modporter.rules.neoforge1211to2612.Neo2612OptionalIntegrations.sha256(carriedRoot.resolve("recipe/canvas_from_straw.json")), canvasRecord.getValue("sha256").jsonPrimitive.content)
        assertEquals("src/main/java/example/data/ModRecipes.java:22", canvasRecord.getValue("statement").jsonPrimitive.content)
        assertEquals("src/generated/resources/data/example/recipe/canvas_from_straw.json", canvasRecord.getValue("acceptedOutput").jsonPrimitive.content)
    }

    @Test fun `data generator statements whose outputs cannot be attributed exactly fail closed`() {
        val cases = listOf(
            Triple("no-id", canvasStatement.replace(".build(consumer, Mod.MODID, \"canvas_from_straw\")", ".save(consumer)"), canvasRecipe) to "its output id is not a literal recipe id",
            Triple("computed-id", canvasStatement.replace("\"canvas_from_straw\"", "Mod.class.getSimpleName()"), canvasRecipe) to "its output id is not a literal recipe id",
            Triple("missing", canvasStatement, null) to "recipe example:canvas_from_straw is not in the accepted 1.21.1 output",
            Triple("unconditioned", canvasStatement, canvasRecipe.replace("$conditioned, ", "")) to "has no top-level neoforge:mod_loaded condition on farmersdelight",
            Triple("unreferenced", canvasStatement, """{"type": "minecraft:crafting_shaped", "key": {"#": {"tag": "c:straw"}}, "pattern": ["##"], "result": {"id": "minecraft:paper"}}""") to "references none of farmersdelight")
        for ((case, reason) in cases) {
            val (name, statement, recipe) = case
            val root = datagenProject(name, statement, recipe)
            val provider = root.resolve("src/main/java/example/data/ModRecipes.java").readText()
            val result = run(root, *fdModules())
            assertTrue(result.errors.any { it.contains("src/main/java/example/data/DataGen.java:6: unguarded entry into integration class src/main/java/example/data/ModRecipes.java") }, "$name: ${result.errors}")
            assertTrue(result.errors.any { it.contains("src/main/java/example/data/ModRecipes.java:22: data generator statement") && it.contains(reason) }, "$name: ${result.errors}")
            assertEquals(provider, root.resolve("src/main/java/example/data/ModRecipes.java").readText(), name)
            assertFalse(root.resolve("src/carried").exists(), name)
        }
    }

    @Test fun `an integration statement outside a recipe provider is not a data generator statement`() {
        val root = datagenProject("not-provider", canvasStatement, canvasRecipe)
        val provider = root.resolve("src/main/java/example/data/ModRecipes.java")
        provider.writeText(provider.readText().replace("extends AbstractRecipeProvider", "extends Object").replace("@Override\n", ""))
        val result = run(root, *fdModules())
        assertTrue(result.errors.any { it.contains("unguarded entry into integration class src/main/java/example/data/ModRecipes.java") }, result.errors.joinToString())
        assertFalse(result.errors.any { it.contains("data generator statement") }, result.errors.joinToString())
    }

    @Test fun `an integration class loaded by a platform annotation fails closed`() {
        val root = project("annotated", "    compileOnly \"curse.maven:cold-sweat-506194:7492465\"")
        put(root, "src/main/java/example/ColdHandler.java", """
            package example;

            import com.momosoftworks.coldsweat.api.Temperature;
            import net.neoforged.fml.common.EventBusSubscriber;

            @EventBusSubscriber
            public class ColdHandler {
                static Object value() { return Temperature.NONE; }
                @net.neoforged.bus.api.SubscribeEvent public static void tick(Object event) { value(); }
            }
        """.trimIndent())
        val sweat = jar("sweat", "cold_sweat", "com.momosoftworks.coldsweat.api.Temperature")
        val result = run(root, module("curse.maven:cold-sweat-506194:7492465", sweat))
        assertTrue(result.errors.any { it.contains("ColdHandler.java:6: integration class is loaded by @EventBusSubscriber") }, result.errors.joinToString())
    }

    /** A compat registry: guard and action are stored together and the action runs only after its own guard passed. */
    private fun registryProject(name: String, invocation: String): Path {
        val root = project(name, "    compileOnly \"curse.maven:farmers-delight-398521:8083481\"")
        put(root, "src/main/java/example/Registry.java", """
            package example;

            import java.util.Map;
            import java.util.concurrent.ConcurrentHashMap;
            import java.util.function.BooleanSupplier;

            public class Registry {
                private static final Map<String, Info> INFOS = new ConcurrentHashMap<>();
                public static class Info {
                    public final String id;
                    public final BooleanSupplier isLoaded;
                    public final Runnable initializer;
                    public Info(String id, BooleanSupplier isLoaded, Runnable initializer, String... classes) {
                        this.id = id;
                        this.isLoaded = isLoaded;
                        this.initializer = initializer;
                    }
                }
                public static void register(String id, BooleanSupplier isLoaded, Runnable initializer, String... classes) {
                    INFOS.put(id, new Info(id, isLoaded, initializer, classes));
                }
                public static void initializeAll() {
                    for (Info info : INFOS.values()) initialize(info);
                }
                private static void initialize(Info info) {
                    $invocation
                }
                private static boolean safeCheck(Info info) {
                    try {
                        return info.isLoaded.getAsBoolean();
                    } catch (Throwable e) {
                        System.out.println(e);
                        return false;
                    }
                }
            }
        """.trimIndent())
        put(root, "src/main/java/example/FdIntegration.java", """
            package example;

            import net.neoforged.fml.ModList;

            public class FdIntegration {
                private static final String ID = "farmersdelight";
                private static Boolean cached = null;
                public static boolean isLoaded() {
                    if (cached == null) {
                        cached = ModList.get().isLoaded(ID);
                    }
                    return cached;
                }
            }
        """.trimIndent())
        put(root, "src/main/java/example/FdHandler.java", """
            package example;

            import vectorwing.farmersdelight.common.registry.ModEffects;

            public class FdHandler {
                public static Object effect() { return ModEffects.NOURISHMENT; }
            }
        """.trimIndent())
        put(root, "src/main/java/example/FdCompat.java", "package example;\n\npublic class FdCompat {\n    public static void init() { Object events = FdEvents.class; }\n}\n")
        put(root, "src/main/java/example/FdEvents.java", "package example;\n\npublic class FdEvents {\n    static Object tick() { return FdHandler.effect(); }\n}\n")
        // A same-named memo field elsewhere does not disturb the guard's single assignment.
        put(root, "src/main/java/example/OtherIntegration.java", "package example;\n\npublic class OtherIntegration {\n    private static Boolean cached = null;\n    static void reset() { cached = Boolean.TRUE; }\n}\n")
        put(root, "src/main/java/example/Bottle.java", """
            package example;

            public class Bottle {
                public static void drink() {
                    if (FdIntegration.isLoaded()) {
                        FdHandler.effect();
                    }
                }
            }
        """.trimIndent())
        put(root, "src/main/java/example/Main.java", """
            package example;

            public class Main {
                static void setup() {
                    Registry.register("farmersdelight", FdIntegration::isLoaded, FdCompat::init, "vectorwing.farmersdelight.common.registry.ModEffects");
                    Registry.register("farmersdelight_client", FdIntegration::isLoaded, () -> FdCompat.init(), "client");
                    Registry.initializeAll();
                }
            }
        """.trimIndent())
        return root
    }

    @Test fun `an action registered with its guard in a holder that checks the guard first is a dead entry`() {
        val fd = jar("fd-registry", "farmersdelight", "vectorwing.farmersdelight.common.registry.ModEffects")
        val root = registryProject("registry", "if (!safeCheck(info)) {\n                        return;\n                    }\n                    try {\n                        info.initializer.run();\n                    } catch (Throwable e) {\n                        System.out.println(e);\n                    }")
        val result = run(root, module("curse.maven:farmers-delight-398521:8083481", fd))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val main = root.resolve("src/main/java/example/Main.java").readText()
        assertTrue(main.contains("Registry.register(\"farmersdelight\", FdIntegration::isLoaded, () -> {}, \"vectorwing.farmersdelight.common.registry.ModEffects\");"), main)
        assertTrue(main.contains("Registry.register(\"farmersdelight_client\", FdIntegration::isLoaded, () -> {}, \"client\");"), main)
        assertFalse(root.resolve("src/main/java/example/FdCompat.java").exists(), "the compat entered only through the dead registration goes")
        assertFalse(root.resolve("src/main/java/example/FdEvents.java").exists(), "a class reached only from the dead compat goes too")
        assertFalse(root.resolve("src/main/java/example/FdHandler.java").exists())
        assertTrue(root.resolve("src/main/java/example/FdIntegration.java").exists(), "the guard stays")
        assertFalse(root.resolve("src/main/java/example/Bottle.java").readText().contains("FdHandler"), "a memoized guard guards too")
        val excluded = notes(result, "Excluded integrations")
        assertTrue(excluded.contains("registered with the guard `FdIntegration::isLoaded`") && excluded.contains("Registry.java runs Info.initializer only after Info.isLoaded returned true"), excluded)
    }

    @Test fun `a holder that runs the action without its own guard keeps the registration unproven`() {
        val fd = jar("fd-unchecked", "farmersdelight", "vectorwing.farmersdelight.common.registry.ModEffects")
        val root = registryProject("registry-unchecked", "info.initializer.run();")
        val result = run(root, module("curse.maven:farmers-delight-398521:8083481", fd))
        assertTrue(result.errors.any { it.contains("FdEvents.java:4: unguarded entry into integration class src/main/java/example/FdHandler.java") }, result.errors.joinToString())
    }

    @Test fun `a module a port candidate provides is pinned, not excluded`() {
        val root = project("candidate-create", "    compileOnly \"curse.maven:create-328085:7408951\"")
        put(root, "src/main/java/example/CreateHook.java", "package example;\n\nimport com.simibubi.create.Create;\n\npublic class CreateHook {\n    static Object id() { return Create.ID; }\n}\n")
        val artifact = put(temp, "catalog/maven/org/crabmods/create-port/1.0.0/create-port-1.0.0.jar", "fixture")
        val receipt = put(temp, "catalog/receipt.json", "{\"fixture\":true}")
        fun sha(path: Path) = java.security.MessageDigest.getInstance("SHA-256").digest(path.readBytes()).joinToString("") { "%02x".format(it) }
        val catalog = put(temp, "catalog/catalog.json", """
            {"schemaVersion":1,"candidates":[{
                "sourceModule":"curse.maven:create-328085","targetPlatform":"neoforge@26.1.2",
                "coordinate":"org.crabmods:create-port:1.0.0","repository":"maven","sha256":"${sha(artifact)}",
                "upstreamUrl":"https://example.invalid/create","sourceRevision":"${"c".repeat(40)}",
                "license":"MIT","packagePrefixes":["com.simibubi.create."],"validationReceipt":"receipt.json",
                "validationReceiptSha256":"${sha(receipt)}"
            }]}
        """.trimIndent())
        val create = jar("create-1211", "create", "com.simibubi.create.Create")
        val result = Neo2612BuildPass(context(), com.modporter.dependencies.PortCandidateCatalog.load(catalog),
            sourceModules = { listOf(module("curse.maven:create-328085:7408951", create)) }).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = root.resolve("build.gradle").readText()
        assertTrue(build.contains("compileOnly \"org.crabmods:create-port:1.0.0\""), build)
        assertTrue(build.contains(temp.resolve("catalog/maven").toUri().toASCIIString()), build)
        assertTrue(root.resolve("src/main/java/example/CreateHook.java").exists())
        assertTrue(notes(result, "Pinned dependencies").contains("port candidate"), result.notes.toString())
    }

    @Test fun `types of a library only the removed dependency brings in leave with it`() {
        val root = project("transitive", "    implementation \"com.blamejared.crafttweaker:CraftTweaker-neoforge-1.21.1:21.0.38\"")
        put(root, "src/main/java/example/FuelManager.java", """
            package example;

            import com.blamejared.crafttweaker.api.annotation.ZenRegister;
            import org.openzen.zencode.java.ZenCodeType;

            @ZenRegister
            @ZenCodeType.Name("mods.example.FuelManager")
            public class FuelManager {
                @ZenCodeType.Method
                public static void addFuel(int time) {}
            }
        """.trimIndent())
        val tweaker = jar("crafttweaker", "crafttweaker", "com.blamejared.crafttweaker.api.annotation.ZenRegister")
        val zencode = jar("zencode", null, "org.openzen.zencode.java.ZenCodeType", "org.openzen.zencode.java.ZenCodeType\$Name", "org.openzen.zencode.java.ZenCodeType\$Method")
        val library = ResolvedSourceModule("org.openzen.zencode", "JavaAnnotations", "0.3.8", zencode, "compileClasspath",
            setOf("com.blamejared.crafttweaker:CraftTweaker-neoforge-1.21.1"))
        val result = run(root, module("com.blamejared.crafttweaker:CraftTweaker-neoforge-1.21.1:21.0.38", tweaker), library)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(root.resolve("src/main/java/example/FuelManager.java").exists())

        // The same library also brought in by a kept declaration stays a foreign (loading) annotation.
        val shared = project("transitive-shared", "    implementation \"com.blamejared.crafttweaker:CraftTweaker-neoforge-1.21.1:21.0.38\"")
        put(shared, "src/main/java/example/FuelManager.java", """
            package example;

            import com.blamejared.crafttweaker.api.annotation.ZenRegister;
            import org.openzen.zencode.java.ZenCodeType;

            @ZenRegister
            @ZenCodeType.Name("mods.example.FuelManager")
            public class FuelManager {
            }
        """.trimIndent())
        val kept = ResolvedSourceModule("org.openzen.zencode", "JavaAnnotations", "0.3.8", zencode, "compileClasspath",
            setOf("com.blamejared.crafttweaker:CraftTweaker-neoforge-1.21.1", "example:kept"))
        val failed = run(shared, module("com.blamejared.crafttweaker:CraftTweaker-neoforge-1.21.1:21.0.38", tweaker), kept)
        assertTrue(failed.errors.any { it.contains("FuelManager.java:7: integration class is loaded by @ZenCodeType.Name") }, failed.errors.joinToString())
    }

    @Test fun `a platform subscriber inside an integration is excluded only when every subscriber body is guarded`() {
        fun subscriber(name: String, body: String): Path {
            val root = project(name, "    compileOnly \"maven.modrinth:quark:4.1-488\"")
            put(root, "src/main/java/example/QuarkCompat.java", """
                package example;

                import net.neoforged.bus.api.SubscribeEvent;
                import net.neoforged.fml.ModList;
                import net.neoforged.fml.common.EventBusSubscriber;
                import org.violetmoon.quark.base.Quark;

                public class QuarkCompat {
                    public static boolean backpack(Object screen) { return Quark.isBackpack(screen); }

                    @EventBusSubscriber(modid = "example")
                    public static class Client {
                        private static Object held = null;
                        private static boolean requested;

                        @SubscribeEvent
                        public static void tick(Object event) {
                            $body
                        }
                    }
                }
            """.trimIndent())
            return root
        }
        val quark = jar("quark-subscriber", "quark", "org.violetmoon.quark.base.Quark")
        val inert = subscriber("inert-subscriber", "if (ModList.get().isLoaded(\"quark\")) { backpack(event); }")
        val result = run(inert, module("maven.modrinth:quark:4.1-488", quark))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(inert.resolve("src/main/java/example/QuarkCompat.java").exists())

        val active = subscriber("active-subscriber", "requested = true; if (ModList.get().isLoaded(\"quark\")) { backpack(event); }")
        val failed = run(active, module("maven.modrinth:quark:4.1-488", quark))
        assertTrue(failed.errors.any { it.contains("QuarkCompat.java:11: integration class is loaded by @EventBusSubscriber") }, failed.errors.joinToString())
    }

    @Test fun `required, packaged or unrecorded dependencies without a build fail closed`() {
        val required = project("required", "    implementation \"maven.modrinth:mmlib:1.3.16-1.21.1\"")
        put(required, "src/main/resources/META-INF/neoforge.mods.toml",
            "modLoader=\"javafml\"\n[[mods]]\nmodId=\"example\"\n[[dependencies.example]]\nmodId=\"mysterious_mountain_lib\"\ntype=\"required\"\n")
        val mmlib = jar("mmlib", "mysterious_mountain_lib", "cn.mcmod_mmf.mmlib.Main")
        assertTrue(run(required, module("maven.modrinth:mmlib:1.3.16-1.21.1", mmlib)).errors.any { it.contains("maven.modrinth:mmlib is a required dependency") })

        val packaged = project("packaged", "    implementation(jarJar(\"curse.maven:create-328085:7408951\"))")
        val create = jar("create", "create", "com.simibubi.create.Create")
        assertTrue(run(packaged, module("curse.maven:create-328085:7408951", create)).errors.any { it.contains("is packaged with jarJar") })

        val unrecorded = project("unrecorded", "    compileOnly \"com.example:unknown-mod:1.0\"")
        val unknown = jar("unknown", "unknownmod", "com.example.Unknown")
        assertTrue(run(unrecorded, module("com.example:unknown-mod:1.0", unknown)).errors.any { it.contains("No NeoForge 26.1.2 decision is recorded for com.example:unknown-mod") })
    }

    @Test fun `parameterized static mod-loaded guard helpers prune guarded branches and reject early-true guards`() {
        fun buildCase(name: String, earlyReturnBeforeCheck: String): Path {
            val root = project(name, "    compileOnly \"curse.maven:thirst-was-taken-679270:7017923\"")
            put(root, "src/main/java/example/CompatHub.java", """
                package example;

                import dev.ghen.thirst.ThirstApi;
                import net.neoforged.fml.common.EventBusSubscriber;
                import net.neoforged.fml.loading.FMLLoader;

                @EventBusSubscriber
                public class CompatHub {
                    private static final boolean THIRST_LOADED = modLoaded("thirst", "1.21.1-2.1.0");

                    public static boolean modLoaded(String modID, String minVer, String maxVer) {
                        $earlyReturnBeforeCheck
                        var mod = FMLLoader.getLoadingModList().getModFileById(modID);
                        if (mod == null) { return false; }
                        return !minVer.isEmpty() || maxVer.isEmpty();
                    }

                    public static boolean modLoaded(String modID, String minVer) { return modLoaded(modID, minVer, ""); }
                    public static boolean modLoaded(String modID) { return modLoaded(modID, ""); }
                    public static boolean isThirstLoaded() { return THIRST_LOADED; }

                    public static int purity(Object stack) {
                        if (THIRST_LOADED) {
                            return ThirstApi.getPurity(stack);
                        }
                        return 0;
                    }
                }
            """.trimIndent())
            put(root, "src/main/java/example/Waterskin.java", """
                package example;

                import dev.ghen.thirst.ThirstApi;

                public class Waterskin {
                    public static void clean(Object stack) {
                        if (CompatHub.isThirstLoaded()) {
                            ThirstApi.clear(stack);
                        }
                    }
                }
            """.trimIndent())
            return root
        }
        val thirst = jar("thirst-param-guard", "thirst", "dev.ghen.thirst.ThirstApi")
        val accepted = buildCase("param-guard-ok", "if (modID.isEmpty()) { return false; }")
        val ok = run(accepted, module("curse.maven:thirst-was-taken-679270:7017923", thirst))
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString())
        val hubText = accepted.resolve("src/main/java/example/CompatHub.java").readText()
        val skinText = accepted.resolve("src/main/java/example/Waterskin.java").readText()
        assertFalse(hubText.contains("ThirstApi"), hubText)
        assertTrue(hubText.contains("return 0;") && hubText.contains("isThirstLoaded()"), hubText)
        assertFalse(skinText.contains("ThirstApi"), skinText)
        assertTrue(skinText.contains("public static void clean"), skinText)

        // Early `return true` before the mod-file check invalidates the absent-mod guarantee.
        val rejected = buildCase("param-guard-bad", "if (Boolean.getBoolean(\"force\")) { return true; }")
        val bad = run(rejected, module("curse.maven:thirst-was-taken-679270:7017923", thirst))
        assertTrue(bad.errors.isNotEmpty(), "Expected early-true parameterized helper to fail closed")
    }

    @Test fun `base-class instance mod-flag guards and dead signature-tainted helper methods keep manager classes intact`() {
        fun buildCase(name: String, extraLiveCall: String, extraFlagMutation: String = ""): Path {
            val root = project(name, """
                compileOnly "curse.maven:BetterThirdPerson-435044:5833474"
                compileOnly "curse.maven:EpicFight-405076:7489617"
            """.trimIndent())
            put(root, "src/main/java/example/ModManager.java", """
                package example;

                import net.neoforged.fml.ModList;

                public abstract class ModManager {
                    private boolean installed = false;
                    private final String modId;

                    public ModManager(String modId) {
                        this.modId = modId;
                    }

                    public void init() {
                        var mod = ModList.get().getModFileById(modId);
                        installed = mod != null;
                    }

                    $extraFlagMutation

                    public boolean isInstalled() {
                        return installed;
                    }
                }
            """.trimIndent())
            put(root, "src/main/java/example/CameraManager.java", """
                package example;

                import io.socol.betterthirdperson.ThirdPartyCamera;

                public class CameraManager extends ModManager {
                    public CameraManager() { super("betterthirdperson"); }

                    public boolean isDecoupled(boolean thirdPerson) {
                        return isInstalled() && thirdPerson && ThirdPartyCamera.isActive();
                    }
                }
            """.trimIndent())
            put(root, "src/main/java/example/CombatHandler.java", """
                package example;

                import yesman.epicfight.PlayerPatch;

                public class CombatHandler implements Runnable {
                    private final CombatManager manager;
                    public CombatHandler(CombatManager manager) { this.manager = manager; }
                    @Override public void run() {
                        PlayerPatch patch = manager.getPlayerPatch(this);
                        if (patch != null) patch.consume();
                    }
                }
            """.trimIndent())
            put(root, "src/main/java/example/CombatManager.java", """
                package example;

                import yesman.epicfight.EpicApi;
                import yesman.epicfight.PlayerPatch;

                public class CombatManager extends ModManager {
                    public CombatManager() { super("epicfight"); }

                    public Runnable createHandler(Object player) {
                        if (isUsingExternal(lookup(player))) {
                            return new CombatHandler(this);
                        }
                        return () -> {};
                    }

                    PlayerPatch getPlayerPatch(Object player) {
                        if (!isInstalled()) {
                            return null;
                        }
                        return EpicApi.getPatch(player);
                    }

                    public boolean isUsingExternal(Object ctx) {
                        if (!isInstalled()) return false;
                        return ctx != null;
                    }

                    private Object lookup(Object player) { return player; }
                }
            """.trimIndent())
            put(root, "src/main/java/example/ModsRegistry.java", """
                package example;

                public class ModsRegistry {
                    public static final CameraManager CAMERA = new CameraManager();
                    public static final CombatManager COMBAT = new CombatManager();
                    public static void probe(Object player) {
                        CAMERA.isDecoupled(true);
                        COMBAT.createHandler(player);
                        $extraLiveCall
                    }
                }
            """.trimIndent())
            return root
        }
        val btp = jar("btp-flag", "betterthirdperson", "io.socol.betterthirdperson.ThirdPartyCamera")
        val ef = jar("ef-flag", "epicfight", "yesman.epicfight.EpicApi", "yesman.epicfight.PlayerPatch")
        val mods = arrayOf(
            module("curse.maven:BetterThirdPerson-435044:5833474", btp),
            module("curse.maven:EpicFight-405076:7489617", ef)
        )

        val accepted = buildCase("base-flag-ok", "")
        val ok = run(accepted, *mods)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString())
        assertFalse(accepted.resolve("src/main/java/example/CombatHandler.java").exists())
        val camText = accepted.resolve("src/main/java/example/CameraManager.java").readText()
        assertFalse(camText.contains("ThirdPartyCamera"), camText)
        assertTrue(camText.contains("isInstalled() && thirdPerson && false"), camText)
        val combatText = accepted.resolve("src/main/java/example/CombatManager.java").readText()
        assertFalse(combatText.contains("PlayerPatch") || combatText.contains("EpicApi") || combatText.contains("CombatHandler"), combatText)
        assertTrue(combatText.contains("if (isUsingExternal(lookup(player))) {}"), combatText)

        // Live unguarded call to the signature-tainted helper refuses atomically.
        val liveCall = buildCase("base-flag-live-call", "COMBAT.getPlayerPatch(player);")
        val badCall = run(liveCall, *mods)
        assertTrue(badCall.errors.isNotEmpty(), "Expected live unguarded call to dead helper to fail closed")

        // Second mutation setting installed=true invalidates the base-class mod-flag proof.
        val mutatedFlag = buildCase("base-flag-mutated", "", "public void forceEnable() { installed = true; }")
        val badFlag = run(mutatedFlag, *mods)
        assertTrue(badFlag.errors.isNotEmpty(), "Expected mutable installed flag to fail closed")
    }

    @Test fun `deep overload chains of parameterized static guards do not poison cache and cycles fail closed`() {
        fun buildChainCase(name: String, cyclic: Boolean): Path {
            val root = project(name, """
                compileOnly "curse.maven:primal-winter-393321:5811975"
                compileOnly "curse.maven:thirst-was-taken-679270:7017923"
            """.trimIndent())
            val terminalBody = if (cyclic) {
                "return modLoaded(modId);"
            } else {
                """
                var file = FMLLoader.getLoadingModList().getModFileById(modId);
                if (file == null) return false;
                return min != null || max != null || true;
                """.trimIndent()
            }
            put(root, "src/main/java/example/CompatManager.java", """
                package example;

                import net.neoforged.fml.loading.FMLLoader;

                public class CompatManager {
                    private static final boolean PRIMAL_WINTER = modLoaded("primalwinter");
                    private static final boolean THIRST = modLoaded("thirst");

                    public static boolean isPrimalWinterLoaded() { return PRIMAL_WINTER; }
                    public static boolean isThirstLoaded() { return THIRST; }
                    public static boolean modLoaded(String modId) { return modLoaded(modId, null); }
                    public static boolean modLoaded(String modId, String min) { return modLoaded(modId, min, null); }
                    public static boolean modLoaded(String modId, String min, String max) {
                        $terminalBody
                    }
                }
            """.trimIndent())
            // Lexicographically first caller triggers deep chain: isPrimalWinterLoaded -> PRIMAL_WINTER -> modLoaded(1) -> modLoaded(2) -> modLoaded(3).
            put(root, "src/main/java/example/AlphaCaller.java", """
                package example;

                import com.alcatrazescapee.primalwinter.PrimalApi;
                import dev.ghen.thirst.ThirstApi;
                import net.neoforged.bus.api.SubscribeEvent;
                import net.neoforged.fml.common.EventBusSubscriber;

                @EventBusSubscriber
                public class AlphaCaller {
                    @SubscribeEvent
                    public static void run(Object event) {
                        if (CompatManager.isPrimalWinterLoaded()) {
                            PrimalApi.freeze();
                        }
                        if (CompatManager.isThirstLoaded()) {
                            ThirstApi.drink();
                        }
                    }
                }
            """.trimIndent())
            return root
        }
        val pw = jar("pw-chain", "primalwinter", "com.alcatrazescapee.primalwinter.PrimalApi")
        val thirst = jar("thirst-chain", "thirst", "dev.ghen.thirst.ThirstApi")
        val mods = arrayOf(
            module("curse.maven:primal-winter-393321:5811975", pw),
            module("curse.maven:thirst-was-taken-679270:7017923", thirst)
        )
        val okRoot = buildChainCase("chain-ok", cyclic = false)
        val ok = run(okRoot, *mods)
        assertTrue(ok.errors.isEmpty(), ok.errors.joinToString("\n"))
        val alpha = okRoot.resolve("src/main/java/example/AlphaCaller.java").readText()
        assertFalse(alpha.contains("PrimalApi") || alpha.contains("ThirstApi"), alpha)

        val cycleRoot = buildChainCase("chain-cycle", cyclic = true)
        val bad = run(cycleRoot, *mods)
        assertTrue(bad.errors.isNotEmpty(), "Expected cyclic modLoaded helper to fail closed")
    }

    @Test fun `local sibling jar files dependency maps generically to verified port candidate and fails closed when ambiguous`() {
        val root = project("local-jar", "    implementation files('../Sibling/build/libs/helperlib-1.21.1-2.7.0.jar')\n    implementation files('../Other/build/libs/unrelated-1.0.0.jar')")
        put(root, "src/main/resources/META-INF/neoforge.mods.toml", "[[mods]]\nmodId=\"example\"\n[[dependencies.example]]\nmodId=\"helperlib\"\n")
        put(root, "src/main/java/example/UseHelper.java", "package example;\nimport example.helper.HelperApi;\npublic class UseHelper {}\n")
        val candJar = temp.resolve("ports-local/maven/org/example/ports/helperlib-port/2.7.0-26.1.2-modporter.1/helperlib-port-2.7.0-26.1.2-modporter.1.jar")
        candJar.parent.createDirectories()
        java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(candJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/neoforge.mods.toml"))
            jos.write("[[mods]]\nmodId=\"helperlib\"\n".toByteArray())
            jos.closeEntry()
        }
        val receipt = put(temp, "ports-local/r.json", "{\"fixture\":true}")
        fun sha(path: Path) = java.security.MessageDigest.getInstance("SHA-256").digest(path.readBytes()).joinToString("") { "%02x".format(it) }
        val catalogFile = put(
            temp,
            "ports-local/ports.json",
            """{"schemaVersion":1,"candidates":[{"sourceModule":"example.lib:helperlib","targetPlatform":"neoforge@26.1.2","coordinate":"org.example.ports:helperlib-port:2.7.0-26.1.2-modporter.1","repository":"maven","sha256":"${sha(candJar)}","upstreamUrl":"https://example.invalid/helperlib","sourceRevision":"${"a".repeat(40)}","license":"MIT","packagePrefixes":["example.helper."],"validationReceipt":"r.json","validationReceiptSha256":"${sha(receipt)}"}]}"""
        )
        val depRule = Neo2612Dependencies(context().target.coordinate, PortCandidateCatalog.load(catalogFile))
        val blocks: (String) -> List<IntRange> = { src ->
            val code = SourceMask.mask(src)
            Regex("""\bdependencies\s*\{""").findAll(code).map { it.range.first..matchingBrace(code, it.range.last) }.toList()
        }
        val plan = depRule.plan(root, listOf(root), root, blocks, emptyList(), emptyMap())
        assertTrue(plan.errors.isEmpty(), plan.errors.joinToString())
        val migrated = depRule.migrate(root.resolve("build.gradle").readText(), blocks(root.resolve("build.gradle").readText()), false, plan)
        assertContains(migrated, "implementation 'org.example.ports:helperlib-port:2.7.0-26.1.2-modporter.1'")
        assertContains(migrated, "implementation files('../Other/build/libs/unrelated-1.0.0.jar')")
        assertContains(migrated, "repositories { maven { url = uri(")

        // Negative: two candidates matching the same modId must fail closed as ambiguous
        val candJar2 = temp.resolve("ports-local/maven/org/example/ports/helperlib-port-alt/2.7.0-26.1.2-modporter.1/helperlib-port-alt-2.7.0-26.1.2-modporter.1.jar")
        candJar2.parent.createDirectories()
        java.nio.file.Files.copy(candJar, candJar2)
        val ambigCatalog = put(
            temp,
            "ports-local/ports-ambig.json",
            """{"schemaVersion":1,"candidates":[{"sourceModule":"example.lib:helperlib","targetPlatform":"neoforge@26.1.2","coordinate":"org.example.ports:helperlib-port:2.7.0-26.1.2-modporter.1","repository":"maven","sha256":"${sha(candJar)}","upstreamUrl":"https://example.invalid/helperlib","sourceRevision":"${"a".repeat(40)}","license":"MIT","packagePrefixes":["example.helper."],"validationReceipt":"r.json","validationReceiptSha256":"${sha(receipt)}"},{"sourceModule":"example.lib:helperlib-alt","targetPlatform":"neoforge@26.1.2","coordinate":"org.example.ports:helperlib-port-alt:2.7.0-26.1.2-modporter.1","repository":"maven","sha256":"${sha(candJar2)}","upstreamUrl":"https://example.invalid/helperlib","sourceRevision":"${"b".repeat(40)}","license":"MIT","packagePrefixes":["example.helper."],"validationReceipt":"r.json","validationReceiptSha256":"${sha(receipt)}"}]}"""
        )
        val ambigPlan = Neo2612Dependencies(context().target.coordinate, PortCandidateCatalog.load(ambigCatalog))
            .plan(root, listOf(root), root, blocks, emptyList(), emptyMap())
        assertTrue(ambigPlan.errors.any { "Ambiguous port candidate match" in it }, ambigPlan.errors.joinToString())

        // Missing source classpath JAR substitution prefers hash-verified 1.21.1 receipt inputArchive, falls back to candidate artifact, and fails closed when unmatched/ambiguous
        val resolvedFromCandidate = depRule.resolveMissingSourceClasspathJar(root, root.resolve("../Sibling/build/libs/helperlib-1.21.1-2.7.0.jar"))
        assertEquals(candJar, resolvedFromCandidate?.file)
        assertEquals("example.lib:helperlib", resolvedFromCandidate?.sourceModule?.key)
        assertEquals(null, depRule.resolveMissingSourceClasspathJar(root, root.resolve("../Other/build/libs/unrelated-1.0.0.jar")))

        val input1211Jar = temp.resolve("ports-local/helperlib-1.21.1.jar")
        java.nio.file.Files.copy(candJar, input1211Jar)
        val receiptWithInput = put(temp, "ports-local/r-input.json", """{"licenseCarryOver":{"inputArchive":{"path":"${input1211Jar.toString().replace("\\", "\\\\")}","sha256":"${sha(input1211Jar)}"}}}""")
        val catalogWithInput = put(
            temp,
            "ports-local/ports-input.json",
            """{"schemaVersion":1,"candidates":[{"sourceModule":"example.lib:helperlib","targetPlatform":"neoforge@26.1.2","coordinate":"org.example.ports:helperlib-port:2.7.0-26.1.2-modporter.1","repository":"maven","sha256":"${sha(candJar)}","upstreamUrl":"https://example.invalid/helperlib","sourceRevision":"${"a".repeat(40)}","license":"MIT","packagePrefixes":["example.helper."],"validationReceipt":"r-input.json","validationReceiptSha256":"${sha(receiptWithInput)}"}]}"""
        )
        val resolvedFromInput = Neo2612Dependencies(context().target.coordinate, PortCandidateCatalog.load(catalogWithInput))
            .resolveMissingSourceClasspathJar(root, root.resolve("../Sibling/build/libs/helperlib-1.21.1-2.7.0.jar"))
        assertEquals(input1211Jar, resolvedFromInput?.file)
    }

    @Test fun `Gradle version ordering and ranges`() {
        assertTrue(GradleVersions.inRange("1.0.7-mc26.1-16", "[1.0,2.0)"))
        assertTrue(GradleVersions.inRange("26.1.2-1.3.5-neoforge", "[1.21.1-1.1.25-neoforge,)"))
        assertTrue(GradleVersions.inRange("15.0.0+26.1.2", "[9.2.3+1.21.1,)"))
        assertFalse(GradleVersions.inRange("2.0.1", "[1.0,2.0)"))
        assertTrue(GradleVersions.compare("1.0-beta", "1.0") < 0)
        assertTrue(GradleVersions.compare("1.0.1", "1.0") > 0)
    }

    @Test fun `port candidate sourceAliases and Groovy localCoordinate apply non-transitive settings idempotently and fail closed on unaliased modules`() {
        fun sha(path: Path) = java.security.MessageDigest.getInstance("SHA-256").digest(path.readBytes()).joinToString("") { "%02x".format(it) }
        val candJar = temp.resolve("ports-alias/maven/org/crabmods/ports/example-lib-port/2.0.0-26.1.2-modporter.1/example-lib-port-2.0.0-26.1.2-modporter.1.jar")
        candJar.parent.createDirectories()
        java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(candJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("META-INF/neoforge.mods.toml"))
            jos.write("[[mods]]\nmodId=\"examplelib\"\n".toByteArray())
            jos.closeEntry()
        }
        val receipt = put(temp, "ports-alias/r.json", "{\"fixture\":true}")
        val catalogFile = put(
            temp,
            "ports-alias/ports.json",
            """{"schemaVersion":1,"candidates":[{"sourceModule":"com.example:lib-1.21.1","sourceAliases":["com.example:lib-1.21"],"targetPlatform":"neoforge@26.1.2","coordinate":"org.crabmods.ports:example-lib-port:2.0.0-26.1.2-modporter.1","repository":"maven","sha256":"${sha(candJar)}","upstreamUrl":"https://example.invalid/lib","sourceRevision":"${"c".repeat(40)}","license":"MIT","packagePrefixes":["com.example.lib."],"validationReceipt":"r.json","validationReceiptSha256":"${sha(receipt)}","transitive":false}]}"""
        )
        val catalog = PortCandidateCatalog.load(catalogFile)

        val root = project(
            "alias-local-coord",
            """
                def ctDep = "com.example:lib-${'$'}{lib_mc}:${'$'}{lib_ver}"
                compileOnly ctDep
                runtimeOnly ctDep
            """.trimIndent(),
            "minecraft_version=1.21.1\nneo_version=21.1.228\nlib_mc=1.21\nlib_ver=1.5.0\n"
        )
        val result = Neo2612BuildPass(context(), catalog).apply(root)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val build = root.resolve("build.gradle").readText()
        assertContains(build, "def ctDep = \"org.crabmods.ports:example-lib-port:\${lib_ver}\"")
        assertContains(build, "compileOnly(ctDep) { setTransitive(false) }")
        assertContains(build, "runtimeOnly(ctDep) { setTransitive(false) }")
        assertContains(build, "repositories { maven { url = uri(")
        val props = root.resolve("gradle.properties").readText()
        assertContains(props, "lib_mc=1.21")
        assertContains(props, "lib_ver=2.0.0-26.1.2-modporter.1")
        assertEquals(build, repeatDependencies(root, catalog = catalog), "localCoordinate candidate rewrite must be idempotent")

        // Negative: a similar module NOT in sourceAliases must fail closed when it provides a modId
        val similar = project("similar-unaliased", "    compileOnly \"com.example:lib-1.20.1:1.0\"")
        val similarJar = jar("lib-1.20.1", "examplelib")
        val refused = Neo2612BuildPass(context(), catalog, sourceModules = { listOf(module("com.example:lib-1.20.1:1.0", similarJar)) }).apply(similar)
        assertTrue(refused.errors.any { "No NeoForge 26.1.2 decision" in it && "com.example:lib-1.20.1" in it }, refused.errors.joinToString())
    }

    @Test fun `port candidate apiInMainArtifact strips api classifier on compileOnly and rejects mismatched classifiers`() {
        fun sha(path: Path) = java.security.MessageDigest.getInstance("SHA-256").digest(path.readBytes()).joinToString("") { "%02x".format(it) }
        fun buildCatalog(dir: String, apiInMainArtifact: Boolean): PortCandidateCatalog {
            val candJar = temp.resolve("$dir/maven/org/crabmods/ports/apimain-port/2.0.0-26.1.2-repair.1/apimain-port-2.0.0-26.1.2-repair.1.jar")
            candJar.parent.createDirectories()
            java.util.jar.JarOutputStream(java.nio.file.Files.newOutputStream(candJar)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry("META-INF/neoforge.mods.toml"))
                jos.write("[[mods]]\nmodId=\"apimain\"\n".toByteArray())
                jos.closeEntry()
            }
            val receipt = put(temp, "$dir/r.json", "{\"fixture\":true}")
            val catalogFile = put(
                temp,
                "$dir/ports.json",
                """{"schemaVersion":1,"candidates":[{"sourceModule":"dev.example:apimain-neoforge","targetPlatform":"neoforge@26.1.2","coordinate":"org.crabmods.ports:apimain-port:2.0.0-26.1.2-repair.1","repository":"maven","sha256":"${sha(candJar)}","upstreamUrl":"https://example.invalid/apimain","sourceRevision":"${"d".repeat(40)}","license":"MIT","packagePrefixes":["dev.example.apimain."],"validationReceipt":"r.json","validationReceiptSha256":"${sha(receipt)}","transitive":false,"apiInMainArtifact":$apiInMainArtifact}]}"""
            )
            return PortCandidateCatalog.load(catalogFile)
        }

        // MATCH: compileOnly drops :api when candidate declares apiInMainArtifact=true, while runtimeOnly keeps main coordinate
        val matchRoot = project(
            "api-main-match",
            """
                compileOnly "dev.example:apimain-neoforge:${'$'}{apimain_ver}:api"
                runtimeOnly "dev.example:apimain-neoforge:${'$'}{apimain_ver}"
            """.trimIndent(),
            "minecraft_version=1.21.1\nneo_version=21.1.228\napimain_ver=1.0.0\n"
        )
        val trueCatalog = buildCatalog("ports-api-main-true", true)
        val matched = Neo2612BuildPass(context(), trueCatalog).apply(matchRoot)
        assertTrue(matched.errors.isEmpty(), matched.errors.joinToString())
        val matchedBuild = matchRoot.resolve("build.gradle").readText()
        assertContains(matchedBuild, "compileOnly(\"org.crabmods.ports:apimain-port:\${apimain_ver}\") { setTransitive(false) }")
        assertContains(matchedBuild, "runtimeOnly(\"org.crabmods.ports:apimain-port:\${apimain_ver}\") { setTransitive(false) }")
        assertFalse(":api\"" in matchedBuild)
        assertEquals(matchedBuild, repeatDependencies(matchRoot, catalog = trueCatalog))

        // UNRELATED: apiInMainArtifact=false retains :api classifier untouched
        val unrelatedRoot = project(
            "api-main-unrelated",
            """
                compileOnly "dev.example:apimain-neoforge:${'$'}{apimain_ver}:api"
                runtimeOnly "dev.example:apimain-neoforge:${'$'}{apimain_ver}"
            """.trimIndent(),
            "minecraft_version=1.21.1\nneo_version=21.1.228\napimain_ver=1.0.0\n"
        )
        val unrelated = Neo2612BuildPass(context(), buildCatalog("ports-api-main-false", false)).apply(unrelatedRoot)
        assertTrue(unrelated.errors.isEmpty(), unrelated.errors.joinToString())
        assertContains(unrelatedRoot.resolve("build.gradle").readText(), "compileOnly(\"org.crabmods.ports:apimain-port:\${apimain_ver}:api\") { setTransitive(false) }")

        // REJECT: compileOnly with non-api classifier is NOT stripped when apiInMainArtifact=true (keeps non-api classifier or fails closed on wrong shape)
        val nonApiRoot = project(
            "api-main-non-api",
            """
                compileOnly "dev.example:apimain-neoforge:${'$'}{apimain_ver}:slim"
            """.trimIndent(),
            "minecraft_version=1.21.1\nneo_version=21.1.228\napimain_ver=1.0.0\n"
        )
        val nonApi = Neo2612BuildPass(context(), buildCatalog("ports-api-main-nonapi", true)).apply(nonApiRoot)
        assertTrue(nonApi.errors.isEmpty(), nonApi.errors.joinToString())
        assertContains(nonApiRoot.resolve("build.gradle").readText(), ":slim\"")
    }

    @Test fun `retired optional integrations clear dead-file test assertions and prune assertAll arms on edited files`() {
        val depJar = jar("opt-dep", "farmersdelight", "vectorwing.farmersdelight.common.registry.ModEffects")
        val root = project("retired-test-assertions", "    compileOnly \"curse.maven:farmers-delight-398521:8083481\"")
        put(root, "src/main/java/example/OptGuard.java", """
            package example;
            import net.neoforged.fml.ModList;
            public class OptGuard {
                public static boolean loaded() { return ModList.get().isLoaded("farmersdelight"); }
            }
        """.trimIndent())
        put(root, "src/main/java/example/OptCompat.java", """
            package example;
            import vectorwing.farmersdelight.common.registry.ModEffects;
            public class OptCompat {
                public static Object run() { return ModEffects.NOURISHMENT; }
            }
        """.trimIndent())
        put(root, "src/main/java/example/OptModifier.java", """
            package example;
            import vectorwing.farmersdelight.common.registry.ModEffects;
            public class OptModifier {
                public static Object apply() { return ModEffects.NOURISHMENT; }
            }
        """.trimIndent())
        put(root, "src/main/java/example/Effects.java", """
            package example;
            public class Effects {
                public static void drink() {
                    ActiveModifier.apply();
                    if (OptGuard.loaded()) {
                        OptModifier.apply();
                    }
                }
            }
        """.trimIndent())
        put(root, "src/main/java/example/ActiveModifier.java", "package example; public class ActiveModifier { public static void apply() {} }\n")
        val testFile = put(root, "src/test/java/example/IntegrationContractTest.java", """
            package example;
            import org.junit.jupiter.api.Test;
            import java.nio.file.Files;
            import java.nio.file.Path;
            import static org.junit.jupiter.api.Assertions.assertAll;
            import static org.junit.jupiter.api.Assertions.assertTrue;
            class IntegrationContractTest {
                private static String read(Path p) throws Exception { return Files.readString(p); }
                @Test void retiredCompatStillGuarded() throws Exception {
                    String s = read(Path.of("src/main/java/example/OptCompat.java"));
                    assertTrue(s.contains("ModEffects.NOURISHMENT"));
                }
                @Test void keepsActiveChecksAlongsideOptionalExclusion() throws Exception {
                    String s = read(Path.of("src/main/java/example/Effects.java"));
                    assertAll(
                        () -> assertTrue(s.contains("ActiveModifier"), "active stays"),
                        () -> assertTrue(s.contains("OptModifier"), "retired optional pruned")
                    );
                }
                @Test void leavesUnmodifiedFileTestAlone() throws Exception {
                    String s = read(Path.of("src/main/java/example/ActiveModifier.java"));
                    assertTrue(s.contains("class ActiveModifier"));
                }
            }
        """.trimIndent())

        val result = run(root, module("curse.maven:farmers-delight-398521:8083481", depJar))
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        assertFalse(root.resolve("src/main/java/example/OptCompat.java").exists())
        assertFalse(root.resolve("src/main/java/example/OptModifier.java").exists())
        val updatedTest = testFile.readText()
        assertFalse("OptCompat.java" in updatedTest, updatedTest)
        assertFalse("OptModifier" in updatedTest, updatedTest)
        assertTrue("ActiveModifier" in updatedTest, updatedTest)
        assertTrue("class ActiveModifier" in updatedTest, updatedTest)
        val excluded = notes(result, "Excluded integrations")
        assertTrue("cleared assertions reading retired integration file" in excluded, excluded)
        assertTrue("removed assertions checking retired integration symbol(s) OptModifier" in excluded, excluded)
    }
}
