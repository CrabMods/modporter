package com.modporter.rules.backport

import com.modporter.rules.backport.dependencies.JeiDependencyRoles
import com.modporter.rules.backport.dependencies.JeiDependencyRoles.Edge
import com.modporter.rules.backport.dependencies.JeiDependencyRoles.Scope
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192JeiRuntimeTest {
    @TempDir lateinit var root: Path
    private val build get() = root.resolve("build.gradle")
    private val props get() = root.resolve("gradle.properties")
    private val wrapper get() = root.resolve("gradle/wrapper/gradle-wrapper.properties")
    private val extra = "runtimeOnly fg.deobf(\"net.mezzdev.config:mezz_config-1.19.2-forge:0.7.1\")"
    private val runtime = "runtimeOnly fg.deobf(\"mezz.jei:jei-\${mcversion}-forge:\${jei_version}\")"
    private val parameters = "mcversion=1.20.1\njei_version=15.2.0.22\n"
    private val script = """
        plugins {
            id 'net.minecraftforge.gradle' version '[6.0,6.2)'
        }
        dependencies {
            compileOnly fg.deobf("mezz.jei:jei-${'$'}{mcversion}-common-api:${'$'}{jei_version}")
            compileOnly fg.deobf("mezz.jei:jei-${'$'}{mcversion}-forge-api:${'$'}{jei_version}")
            $runtime
        }
    """.trimIndent()

    private fun input(g: String = script, p: String = parameters) {
        wrapper.parent.createDirectories()
        wrapper.writeText("distributionUrl=https\\://services.gradle.org/distributions/gradle-8.1.1-bin.zip\n")
        props.writeText(p)
        build.writeText(g)
    }

    private fun held() {
        val before = listOf(build, props, wrapper).associateWith { it.readText() }
        val report = Forge1192GradlePins.apply(root)
        assertTrue(report.errors.isNotEmpty() && report.changes.isEmpty(), report.toString())
        before.forEach { (f, text) -> assertEquals(text, f.readText()) }
    }

    @Test fun selectsMandatoryCompanionOnlyWhenDevRuntimeIsActive() {
        val g = script.replace(runtime, "$runtime // preserve owner").replace("\n", "\r\n")
        input(g)
        val dry = Forge1192GradlePins.analyze(root)
        assertEquals(g, build.readText())
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(4, dry.changes.size)
        assertEquals(dry, Forge1192GradlePins.apply(root))
        assertEquals(g.replace("[6.0,6.2)", "6.0.54").replace("// preserve owner", "// preserve owner\r\n    $extra"), build.readText())
        assertEquals("mcversion=1.20.1\njei_version=11.81.0.1103\n", props.readText())
        val repeat = Forge1192GradlePins.apply(root)
        assertTrue(repeat.errors.isEmpty() && repeat.changes.isEmpty(), repeat.toString())
        assertFalse("mezz_config_gui" in build.readText())
    }

    @Test fun apiOnlyAndExactlyOnce() {
        for (consumer in listOf("", "// $runtime")) {
            input(script.replace(runtime, consumer))
            val p = Forge1192GradlePins.apply(root)
            assertTrue(p.errors.isEmpty() && p.changes.size == 3, p.toString())
            assertFalse(extra in build.readText())
        }
        input(script.replace(runtime, "$runtime\n    $extra"))
        val planned = Forge1192GradlePins.apply(root)
        assertTrue(planned.errors.isEmpty(), planned.toString())
        assertEquals(1, build.readText().split(extra).size - 1)
    }

    @Test fun historicalPairedTargetUsesTheSameTypedClosure() {
        val paired = script.lines().joinToString("\n") { line ->
            if (!line.contains("mezz.jei:")) line
            else {
                val scope = if ("runtimeOnly " in line) "runtimeOnly compileOnly(" else "compileOnly("
                val arg = line.substringAfter("fg.deobf(").replace("\${jei_version}", "\${project.jei_version}")
                "    ${scope}fg.deobf($arg)"
            }
        }
        input(paired, "mcversion=1.19.2\njei_version=11.81.0.1103\n")
        val plan = Forge1192GradlePins.apply(root)
        assertTrue(plan.errors.isEmpty() && extra in build.readText(), plan.toString())
        assertTrue("runtimeOnly compileOnly(" in build.readText())
        assertTrue(Forge1192GradlePins.apply(root).changes.isEmpty())
    }

    @Test fun activeUnknownRuntimeGraphsAndCrossOwnerCommentsAreHeld() {
        for (variant in listOf(
            script.replace("common-api", "forge-api"),
            script.replace("forge-api", "lib"),
            script.replace(runtime, "$runtime\n    $runtime"),
            script.replace(runtime, runtime.replace("runtimeOnly", "compileOnly")),
            script.replace(runtime, runtime.replace("mcversion", "minecraft_version")),
            script.replace(runtime, runtime.replace("jei_version", "override")),
            script.replace(runtime, "$runtime\n    $extra\n    $extra"),
            script.replace(runtime, "$runtime\n    " + extra.replace("0.7.1", "1.0.0")),
            script.replace(runtime, "$runtime\n    " + extra.replace("runtimeOnly", "implementation")),
            script.replace(runtime, "$runtime\n    runtimeOnly fg.deobf(\"\${other}\")"),
            script.replace(runtime, "$runtime\n    implementation(\"dynamic:dependency:9\")"),
            script.replace(runtime, "other {\n        $runtime\n    }"),
            script + "\nminecraft {\n    project.dependencies.add(\"runtimeOnly\", \"foreign:other:1\")\n}",
            script + "\nsourceSets.main.resources {\n    afterEvaluate {\n        dependsOn \"foreign\"\n    }\n}",
            script + "\nminecraft {\n    runs {\n        server {\n            dependencies.add(\"runtimeOnly\", \"unknown:edge:1\")\n        }\n    }\n}",
            script + "\napply from: 'overrides.gradle'",
            script.replace("dependencies {", "def dependencies = '''\ndependencies {") + "\n'''",
            script.replace("dependencies {", "buildscript {\n    dependencies {") + "\n}",
            script.replace("dependencies {", "dependencies {\n    if (flag) {") + "\n}",
            script.replace("dependencies {", "runtimeOnly = outside\ndependencies {")
        )) {
            input(variant)
            held()
        }
        for (variant in listOf(parameters + "mcversion=1.19.2\n", "jei_version=15.2.0.22\n", parameters.replace("1.20.1", "1.18.2"))) {
            input(p = variant)
            held()
        }
        input()
        root.resolve("settings.gradle").writeText("include ':other'\n")
        held()
    }

    @Test fun typedGraphRefusesAmbiguityOrAnotherTargetRelease() {
        fun role(kind: String, scope: Scope) = Edge("mezz.jei", "jei-1.19.2-$kind", "11.81.0.1103", scope)
        val api = listOf(role("common-api", Scope.COMPILE_ONLY), role("forge-api", Scope.COMPILE_ONLY))
        assertEquals(emptyList(), JeiDependencyRoles.requiredRuntime(api))
        val needed = listOf(Edge("net.mezzdev.config", "mezz_config-1.19.2-forge", "0.7.1", Scope.RUNTIME_ONLY))
        for (scope in listOf(Scope.RUNTIME_ONLY, Scope.COMPILE_AND_DEV_RUNTIME))
            assertEquals(needed, JeiDependencyRoles.requiredRuntime(api + role("forge", scope)))
        assertFailsWith<IllegalArgumentException> { JeiDependencyRoles.requiredRuntime(api + api.first()) }
        assertFailsWith<IllegalArgumentException> {
            JeiDependencyRoles.requiredRuntime(api + Edge("mezz.jei", "jei-1.19.2-forge", "other", Scope.RUNTIME_ONLY))
        }
    }
}
