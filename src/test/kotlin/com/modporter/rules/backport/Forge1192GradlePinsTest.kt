package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192GradlePinsTest {
    @TempDir lateinit var dir: Path
    private val build get() = dir.resolve("build.gradle")
    private val props get() = dir.resolve("gradle.properties")
    private val wrapper get() = dir.resolve("gradle/wrapper/gradle-wrapper.properties")
    private val forge = "net.minecraftforge.gradle"
    private val sourceBuild = "plugins {\n    id '$forge' version '[6.0,6.2)'\n}\n"
    private val sourceWrapper = "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.1.1-bin.zip\n"
    private fun inputs(script: String = sourceBuild, properties: String = "mod_id=fixture\n") {
        wrapper.parent.createDirectories()
        wrapper.writeText(sourceWrapper)
        build.writeText(script)
        props.writeText(properties)
    }

    private val official = "minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n"
    private fun mapped(line: String) = sourceBuild + "minecraft {\n    $line\n}\n"
    private val direct = "mappings channel: mapping_channel, version: mapping_version"

    private fun refuse(script: String, properties: String = official) {
        inputs(script, properties)
        for (rule in listOf(Forge1192VersionProperties, Forge1192GradlePins)) {
            val dry = rule.analyze(dir)
            assertTrue(dry.errors.single().contains("mapping consumer"), script)
            assertTrue(dry.changes.isEmpty(), script)
            assertEquals(dry, rule.apply(dir))
            assertEquals(script, build.readText())
            assertEquals(properties, props.readText())
            assertEquals(sourceWrapper, wrapper.readText())
        }
    }

    @Test fun refuseConflictingOrStaleMappingsEvenWithOfficialProperties() {
        for (line in listOf(
            "mappings channel: 'parchment', version: '2023.07.30-1.20.1'",
            "mappings channel: 'other', version: mapping_version",
            "mappings channel: 'official', version: '1.20.1'",
            "mappings channel: \"official\", version: \"1.19.2\"",
            "mappings(channel: mapping_channel, version: '1.20.1')",
            "mappings channel: mapping_channel,\n        version: pickVersion()",
            "mappings channel: mappingChannel, version: mapping_version",
            "mappings channel: mapping_channel, version: project.otherVersion",
            "mappings channel: channel(), version: mapping_version",
            "mappings channel: mapping_channel, version: mapping_version + '-extra'",
            "$direct\n        .toString()",
            "$direct\n    $direct"
        )) refuse(mapped(line))
    }

    @Test fun requireOneDirectDeclarationWithUnshadowedKeys() {
        for (script in listOf(
            mapped("def mapping_version = '1.20.1'\n    $direct"),
            mapped("ext.mapping_channel = 'other'\n    $direct"),
            mapped("project.ext['mapping_channel'] = 'other'\n    $direct"),
            mapped("def project = shadow\n    mappings channel: project.mapping_channel, version: project.mapping_version"),
            mapped("runs {\n        $direct\n    }"),
            mapped(direct).replace("minecraft {", "other {"),
            mapped(direct) + "minecraft { }\n",
            mapped(direct).removeSuffix("}\n"),
            mapped(direct) + "/*",
            mapped(direct) + "println '",
            mapped(direct) + "minecraft.'mappings'(channel: 'other', version: 'bad')"
        )) refuse(script)
    }

    @Test fun keepDirectAndProjectMappingSpellings() {
        val otherKeys = official.replace("mapping_channel", "mcp_channel").replace("mapping_version", "mcp_mappings")
        for ((line, properties) in listOf(
            direct to official,
            "mappings channel: project.mcp_channel, version: project.mcp_mappings" to otherKeys,
            "mappings channel: project.mapping_channel, version: project.mapping_version" to official,
            "mappings(channel: 'official', version: project.mapping_version)" to official,
            "mappings channel: \"official\",\n        version: mapping_version" to official,
            "/* mappings channel: 'other' */ $direct // mappings" to official
        )) {
            val script = mapped(line).replace("\n", "\r\n")
            inputs(script, properties)
            val propsPlan = Forge1192VersionProperties.analyze(dir)
            val pinPlan = Forge1192GradlePins.analyze(dir)
            assertEquals(3, propsPlan.changes.size, line)
            assertEquals(2, pinPlan.changes.size, line)
            assertEquals(script, build.readText())
            assertEquals(properties, props.readText())
            assertEquals(propsPlan, Forge1192VersionProperties.apply(dir))
            assertEquals(pinPlan, Forge1192GradlePins.apply(dir))
            assertEquals(script.replace("[6.0,6.2)", "6.0.54"), build.readText())
            assertEquals(properties.replace("1.20.1", "1.19.2").replace("47.3.0", "43.5.0"), props.readText())
            assertEquals(sourceWrapper.replace("8.1.1", "8.8"), wrapper.readText())
            for (rule in listOf(Forge1192VersionProperties, Forge1192GradlePins)) {
                val again = rule.apply(dir)
                assertTrue(again.errors.isEmpty() && again.changes.isEmpty(), line)
            }
        }
    }

    @Test fun targetLiteralIsStableAndCommentsAreNotConsumers() {
        val target = official.replace("1.20.1", "1.19.2").replace("47.3.0", "43.5.0")
        val script = mapped("mappings channel: 'official', version: '1.19.2'").replace("[6.0,6.2)", "6.0.54")
        inputs(script, target)
        wrapper.writeText(sourceWrapper.replace("8.1.1", "8.8"))
        for (rule in listOf(Forge1192VersionProperties, Forge1192GradlePins)) {
            val again = rule.apply(dir)
            assertTrue(again.errors.isEmpty() && again.changes.isEmpty())
        }
        inputs(sourceBuild + "// mappings channel: 'other'\nprintln \"example mappings call\"\n", official)
        assertEquals(3, Forge1192VersionProperties.analyze(dir).changes.size)
        assertEquals(2, Forge1192GradlePins.analyze(dir).changes.size)
    }

    private val dependency = "net.minecraftforge:forge:"
    private val live = "\${minecraft_version}-\${forge_version}"
    private fun coordinate(line: String) = mapped(direct) + "dependencies {\n    $line\n}\n"
    private fun mapForm(version: String) = "minecraft([\n" +
        "        group  : \"net.minecraftforge\",\n" +
        "        name   : \"forge\",\n" +
        "        version: \"$version\"\n" +
        "    ])"

    private fun rejectCoordinate(script: String, reason: String = "Unproved Forge coordinate consumer") {
        inputs(script, official)
        for (rule in listOf(Forge1192VersionProperties, Forge1192GradlePins)) {
            val dry = rule.analyze(dir)
            assertEquals(listOf(reason), dry.errors, script)
            assertTrue(dry.changes.isEmpty())
            assertEquals(dry, rule.apply(dir))
            assertEquals(script, build.readText())
            assertEquals(official, props.readText())
            assertEquals(sourceWrapper, wrapper.readText())
        }
    }

    @Test fun refuseFrozenAndMisboundForgeCoordinatesBeforeEitherVersionPassWrites() {
        for (line in listOf(
            "minecraft \"${dependency}1.20.1-47.3.0\"",
            "minecraft('${dependency}1.20.1-47.3.0')",
            "minecraft \"${dependency}1.19.2-43.5.0\"",
            "minecraft '$dependency$live'",
            "minecraft \"$dependency\${otherMinecraft}-\${forge_version}\"",
            "minecraft \"$dependency\${minecraft_version}-\${project.otherForge}\"",
            "minecraft \"$dependency\${minecraft_version}-47.3.0\"",
            "minecraft \"$dependency$live\" + '-more'",
            "minecraft \"$dependency$live\"\n    .toString()",
            mapForm("1.20.1-47.3.0"),
            mapForm("\${project.minecraft_version}-\${project.otherForge}"),
            mapForm(live).replace("\"$live\"", "'$live'")
        )) rejectCoordinate(coordinate(line))
    }

    @Test fun rejectAmbiguousForgeOwnersDuplicatesAndOverrides() {
        val line = "minecraft \"$dependency$live\""
        for (script in listOf(
            coordinate("$line\n    $line"),
            coordinate("$line\n    " + mapForm(live)),
            coordinate(line).replace("dependencies {", "other {"),
            coordinate("if (enabled) {\n        $line\n    }"),
            coordinate("def forge_version = '47.3.0'\n    $line"),
            coordinate("project.ext['minecraft_version'] = '1.20.1'\n    $line"),
            coordinate("setProperty('forge_version', '47.3.0')\n    $line"),
            coordinate(line).replace(mapped(direct), sourceBuild).removeSuffix("}\n")
        )) rejectCoordinate(script)
        // An existing mappings call sees the unbalanced project first. Keep both failures precise.
        rejectCoordinate(coordinate(line).removeSuffix("}\n"), "Unproved ForgeGradle mapping consumer")
    }

    @Test fun keepVariableAndMapConsumersForTheExactVersionKeysInUse() {
        val legacy = official.replace("minecraft_version", "mcversion").replace("forge_version", "forgeversion")
        for ((line, properties) in listOf(
            "minecraft \"$dependency$live\"" to official,
            "minecraft(\"$dependency\${project.mc_version}-\${project.forge_version}\")" to
                official.replace("minecraft_version", "mc_version"),
            "minecraft \"$dependency\$minecraft_version-\$project.forge_version\"" to official,
            mapForm("\${project.mcversion}-\${project.forgeversion}") to legacy,
            mapForm(live) to official,
            "/* minecraft '${dependency}1.20.1-47.3.0' */ minecraft \"$dependency$live\"" to official
        )) {
            val script = coordinate(line).replace("\n", "\r\n")
            inputs(script, properties)
            val dry = Forge1192VersionProperties.analyze(dir)
            val pins = Forge1192GradlePins.analyze(dir)
            assertEquals(3, dry.changes.size, line)
            assertEquals(2, pins.changes.size, line)
            assertEquals(script, build.readText())
            assertEquals(properties, props.readText())
            assertEquals(dry, Forge1192VersionProperties.apply(dir))
            assertEquals(pins, Forge1192GradlePins.apply(dir))
            assertEquals(script.replace("[6.0,6.2)", "6.0.54"), build.readText())
            assertEquals(properties.replace("1.20.1", "1.19.2").replace("47.3.0", "43.5.0"), props.readText())
        }
    }

    @Test fun ignoreInactiveCoordinateTextAndKeepAnAlreadyBoundTargetLiteral() {
        inputs(mapped(direct) + "// minecraft '${dependency}1.20.1-47.3.0'\n", official)
        assertEquals(3, Forge1192VersionProperties.analyze(dir).changes.size)
        assertEquals(2, Forge1192GradlePins.analyze(dir).changes.size)
        val target = official.replace("1.20.1", "1.19.2").replace("47.3.0", "43.5.0")
        val script = coordinate("minecraft '${dependency}1.19.2-43.5.0'").replace("[6.0,6.2)", "6.0.54")
        inputs(script, target)
        wrapper.writeText(sourceWrapper.replace("8.1.1", "8.8"))
        for (rule in listOf(Forge1192VersionProperties, Forge1192GradlePins)) {
            val again = rule.apply(dir)
            assertTrue(again.errors.isEmpty() && again.changes.isEmpty())
        }
    }

    @Test fun `retargets supported plugin and wrapper without unrelated mutations`() {
        inputs()
        val dry = Forge1192GradlePins.analyze(dir)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changes.size)
        assertEquals(sourceBuild, build.readText())
        assertEquals(sourceWrapper, wrapper.readText())
        assertEquals(dry, Forge1192GradlePins.apply(dir))
        assertEquals(sourceBuild.replace("[6.0,6.2)", "6.0.54"), build.readText())
        assertEquals(sourceWrapper.replace("8.1.1", "8.8"), wrapper.readText())
        assertEquals("mod_id=fixture\n", props.readText())
        val twice = Forge1192GradlePins.apply(dir)
        assertTrue(twice.errors.isEmpty() && twice.changes.isEmpty(), twice.toString())
    }

    @Test fun `rejects unknown legacy dependency input before writing any file`() {
        inputs(properties = "jei_version=15.2.0.19\n")
        val rejected = Forge1192GradlePins.apply(dir)
        assertTrue(rejected.errors.isNotEmpty() && rejected.changes.isEmpty(), rejected.toString())
        assertEquals(sourceBuild, build.readText())
        assertEquals(sourceWrapper, wrapper.readText())
        assertEquals("jei_version=15.2.0.19\n", props.readText())
    }
}
