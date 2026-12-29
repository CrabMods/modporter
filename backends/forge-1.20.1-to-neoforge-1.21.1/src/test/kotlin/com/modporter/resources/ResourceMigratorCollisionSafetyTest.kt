package com.modporter.resources

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.Pipeline
import com.modporter.mapping.MappingDatabase
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.legacy.Forge1201ToNeo1211RulePackProvider
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResourceMigratorCollisionSafetyTest {
    @TempDir
    lateinit var tempDir: Path

    private val db: MappingDatabase by lazy { MappingDatabase.load("/mappings/forge2neo") }
    private val json = Json { prettyPrint = false }

    private fun newProject(name: String): Path {
        val dir = tempDir.resolve(name).createDirectories()
        val metaInf = dir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[47,)"
            license="MIT"
            [[mods]]
            modId="probe"
            version="1.0.0"
            displayName="Probe"
            [[dependencies.probe]]
            modId="forge"
            mandatory=true
            versionRange="[47,)"
            ordering="NONE"
            side="BOTH"
            [[dependencies.probe]]
            modId="minecraft"
            mandatory=true
            versionRange="[1.20.1,1.21)"
            ordering="NONE"
            side="BOTH"
            """.trimIndent() + "\n"
        )
        dir.resolve("src/main/resources/pack.mcmeta").writeText(
            """{"pack":{"description":"Probe","pack_format":15}}""" + "\n"
        )
        return dir
    }

    private fun writeFile(root: Path, rel: String, content: String): Path {
        val path = root.resolve(rel)
        path.parent.createDirectories()
        path.writeText(content)
        return path
    }

    private fun treeManifest(root: Path): Map<String, String> {
        val digest = MessageDigest.getInstance("SHA-256")
        val entries = linkedMapOf<String, String>()
        Files.walk(root).use { stream ->
            stream.sorted().forEach { path ->
                if (path == root) return@forEach
                val rel = root.relativize(path).toString().replace('\\', '/')
                when {
                    Files.isSymbolicLink(path) -> entries[rel] = "SYMLINK:${Files.readSymbolicLink(path)}"
                    Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) -> entries["$rel/"] = "DIR"
                    Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) -> {
                        val sha = digest.digest(Files.readAllBytes(path)).joinToString("") { "%02x".format(it) }
                        entries[rel] = "FILE:$sha"
                    }
                }
            }
        }
        return entries
    }

    private fun assertDryRunApplyParity(dryRunResult: PassResult, applyResult: PassResult) {
        assertEquals(dryRunResult.errors, applyResult.errors, "dry-run and apply must report identical errors")
        assertEquals(
            dryRunResult.changes.map { Triple(it.ruleId, it.before, it.after) },
            applyResult.changes.map { Triple(it.ruleId, it.before, it.after) },
            "dry-run and apply must report identical changes"
        )
    }

    private fun runViaRulePackProvider(projectDir: Path, dryRun: Boolean): PassResult {
        val route = requireNotNull(MigrationRoutes.get("forge-1.20.1-to-neoforge-1.21.1"))
        val context = MigrationContext(
            route = route,
            source = PlatformProfiles.get(route.source),
            target = PlatformProfiles.get(route.target)
        )
        val passes = Forge1201ToNeo1211RulePackProvider().create(
            context,
            PipelineOptions(offline = true, resolveDeps = false),
            db
        )
        val resourcePass = passes.single { it is ResourceMigrationPass }
        return Pipeline(listOf(resourcePass), dryRun = dryRun).run(projectDir).passResults.single()
    }

    private fun projectWithPendingChanges(name: String, tag: String = "probe_blocks"): Path {
        val project = newProject(name)
        writeFile(project, "gradle.properties", "mod_id=probe\nmc_version=1.20.1\nforge_version=47.2.0\n")
        writeFile(project, "build.gradle", """
            plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
            minecraft { runs { client {} } }
            dependencies { minecraft 'net.minecraftforge:forge:1.20.1-47.2.0' }
        """.trimIndent() + "\n")
        writeFile(project, "src/main/java/example/Probe.java", """
            package example;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.BlockTags;
            @Mod("probe")
            public class Probe {
                static final Object TAG = BlockTags.create(new ResourceLocation("probe", "$tag"));
            }
        """.trimIndent() + "\n")
        writeFile(project, "src/main/resources/data/probe/recipes/probe.json", """{"type":"probe:recipe"}""")
        return project
    }

    private fun fullPipeline(project: Path, dryRun: Boolean): List<PassResult> {
        val route = requireNotNull(MigrationRoutes.get("forge-1.20.1-to-neoforge-1.21.1"))
        val ctx = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target))
        val passes = Forge1201ToNeo1211RulePackProvider().create(ctx, PipelineOptions(offline = true, resolveDeps = false), db)
        return Pipeline(passes, dryRun = dryRun, migrationContext = ctx).run(project).passResults
    }

    private fun assertPreflightRefusal(project: Path, reason: String) {
        val before = treeManifest(project)
        for (dryRun in listOf(true, false)) {
            val results = fullPipeline(project, dryRun)
            assertEquals("Legacy migration dependency inventory", results.first().passName)
            assertTrue(results.first().errors.any { reason in it }, results.toString())
            assertTrue(results.all { it.changes.isEmpty() }, results.toString())
            assertEquals(before, treeManifest(project), "No Java, build, layout or other project writes")
        }
        val resourceOnly = runViaRulePackProvider(project, dryRun = false)
        assertTrue(resourceOnly.errors.any { reason in it }, resourceOnly.errors.toString())
        assertEquals(before, treeManifest(project), "Direct resource migration must refuse before publication")
    }

    @Test
    fun `invalid JSON and unsafe source tags stop the full pipeline before Java or build writes`() {
        val control = projectWithPendingChanges("valid-control")
        val before = treeManifest(control)
        val results = fullPipeline(control, dryRun = false)
        assertTrue(results.all { it.errors.isEmpty() }, results.toString())
        val after = treeManifest(control)
        for (file in listOf("build.gradle", "src/main/java/example/Probe.java")) {
            assertTrue(before.getValue(file) != after.getValue(file), "Expected a real pending edit to $file")
        }

        val invalid = projectWithPendingChanges("invalid-json")
        writeFile(invalid, "src/main/resources/data/probe/recipes/bad.json", """{"broken":""")
        assertPreflightRefusal(invalid, "res-json-strict")
        val invalidAsset = projectWithPendingChanges("invalid-asset")
        writeFile(invalidAsset, "src/main/resources/assets/probe/models/item/bad.json", "{} trailing")
        assertPreflightRefusal(invalidAsset, "res-json-strict")
        val badBytes = projectWithPendingChanges("invalid-utf8")
        Files.write(badBytes.resolve("src/main/resources/data/probe/recipes/probe.json"), byteArrayOf(0xC3.toByte(), 0x28))
        assertPreflightRefusal(badBytes, "malformed UTF-8")
        assertPreflightRefusal(projectWithPendingChanges("unsafe-tag", "../escaped"), "unsafe path segments")
    }

    @Test
    fun `malformed vertex shader stops the full pipeline before Java build or layout writes`() {
        val project = projectWithPendingChanges("invalid-vertex-shader")
        val shader = project.resolve("src/main/resources/assets/probe/shaders/core/bad.vsh")
        Files.createDirectories(shader.parent)
        Files.write(shader, byteArrayOf(0xC3.toByte(), 0x28))
        assertPreflightRefusal(project, "malformed UTF-8 in vertex shader")
    }

    @Test
    fun `escaped GLM and nested advancement keys collide before layout publication`() {
        val keys = listOf(
            """"conditi\u006fns":[],"neoforge:conditions":[]""",
            """"conditions":[],"neoforge\u003aconditions":[]"""
        )
        for ((index, pair) in keys.withIndex()) {
            val glm = projectWithPendingChanges("escaped-glm-$index")
            writeFile(glm, "src/main/resources/data/probe/loot_modifiers/test.json", """{"type":"probe:glm",$pair}""")
            assertPreflightRefusal(glm, "after global loot modifier rename")
            val adv = projectWithPendingChanges("escaped-adv-$index")
            writeFile(adv, "src/main/resources/data/probe/advancements/test.json", """{"criteria":{"test":{$pair}}}""")
            assertPreflightRefusal(adv, "after advancement condition rename")
        }
    }

    @Test
    fun `main and generated data roots plan one missing source tag in both modes`() {
        val project = projectWithPendingChanges("two-data-roots")
        writeFile(project, "src/generated/resources/data/probe/recipe/generated.json", """{"type":"probe:recipe"}""")
        val before = treeManifest(project)
        val dry = runViaRulePackProvider(project, dryRun = true)
        assertEquals(before, treeManifest(project))
        val applied = runViaRulePackProvider(project, dryRun = false)
        assertTrue(applied.errors.isEmpty(), applied.errors.toString())
        assertDryRunApplyParity(dry, applied)
        val relative = "resources/data/probe/tags/block/probe_blocks.json"
        for (result in listOf(dry, applied)) {
            assertEquals(project.resolve("src/main/$relative"), result.changes.single { it.ruleId == "res-source-defined-block-tag" }.file)
        }
        assertTrue(project.resolve("src/main/$relative").exists())
        assertFalse(project.resolve("src/generated/$relative").exists())
    }

    @Test
    fun `dual file forge and c tags with matching replace merge losslessly with dry-run parity`() {
        val project = newProject("dual-tag-compatible")
        writeFile(
            project,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"replace":false,"values":["probe:forge_ore","probe:shared_ore"]}""" + "\n"
        )
        writeFile(
            project,
            "src/main/resources/data/c/tags/items/ore_probe.json",
            """{"replace":false,"values":["probe:c_ore","probe:shared_ore"]}""" + "\n"
        )
        val before = treeManifest(project)

        val dryResult = runViaRulePackProvider(project, dryRun = true)
        assertTrue(dryResult.errors.isEmpty(), dryResult.errors.joinToString("\n"))
        assertEquals(before, treeManifest(project), "dry-run must not mutate any files")

        val applyResult = runViaRulePackProvider(project, dryRun = false)
        assertTrue(applyResult.errors.isEmpty(), applyResult.errors.joinToString("\n"))
        assertDryRunApplyParity(dryResult, applyResult)

        val mergedPath = project.resolve("src/main/resources/data/c/tags/item/ore_probe.json")
        assertTrue(mergedPath.exists(), "merged common tag must exist")
        assertFalse(project.resolve("src/main/resources/data/forge").exists(), "empty data/forge dir must be pruned")

        val parsed = json.parseToJsonElement(mergedPath.readText()) as JsonObject
        assertEquals(false, parsed["replace"]?.jsonPrimitive?.booleanOrNull)
        val values = (parsed["values"] as JsonArray).map { it.jsonPrimitive.content }
        assertEquals(listOf("probe:c_ore", "probe:shared_ore", "probe:forge_ore"), values)
    }

    @Test
    fun `dual file forge and c tags with conflicting replace refuse pre-write with zero loss`() {
        val project = newProject("dual-tag-replace-conflict")
        writeFile(
            project,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"replace":true,"values":["probe:forge_ore"]}""" + "\n"
        )
        writeFile(
            project,
            "src/main/resources/data/c/tags/items/ore_probe.json",
            """{"replace":false,"values":["probe:c_ore"]}""" + "\n"
        )
        val before = treeManifest(project)

        val dryResult = runViaRulePackProvider(project, dryRun = true)
        assertTrue(dryResult.errors.any { it.contains("conflicting 'replace'") }, dryResult.errors.joinToString("\n"))
        assertEquals(before, treeManifest(project), "dry-run must not mutate any files")

        val applyResult = runViaRulePackProvider(project, dryRun = false)
        assertDryRunApplyParity(dryResult, applyResult)
        assertEquals(before, treeManifest(project), "pre-write refusal must leave entire tree untouched")
    }

    @Test
    fun `dual file non-tag forge vs neoforge conflict refuses pre-write with zero loss`() {
        val project = newProject("dual-nontag-conflict")
        writeFile(
            project,
            "src/main/resources/data/forge/loot_modifiers/probe.json",
            """{"type":"probe:forge_modifier"}""" + "\n"
        )
        writeFile(
            project,
            "src/main/resources/data/neoforge/loot_modifiers/probe.json",
            """{"type":"probe:neoforge_modifier"}""" + "\n"
        )
        val before = treeManifest(project)

        val dryResult = runViaRulePackProvider(project, dryRun = true)
        assertTrue(
            dryResult.errors.any { it.contains("res-forge-to-neoforge") && it.contains("conflicting non-tag content") },
            dryResult.errors.joinToString("\n")
        )
        assertEquals(before, treeManifest(project))

        val applyResult = runViaRulePackProvider(project, dryRun = false)
        assertDryRunApplyParity(dryResult, applyResult)
        assertEquals(before, treeManifest(project), "pre-write refusal must leave entire tree untouched")
    }

    @Test
    fun `malformed tag json refuses pre-write with zero loss`() {
        val project = newProject("malformed-tag-json")
        writeFile(
            project,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"values": ["probe:ore_a", """
        )
        writeFile(
            project,
            "src/main/resources/data/c/tags/items/ore_probe.json",
            """{"values":["probe:ore_b"]}""" + "\n"
        )
        val before = treeManifest(project)

        val dryResult = runViaRulePackProvider(project, dryRun = true)
        assertTrue(dryResult.errors.any { it.contains("malformed tag JSON") }, dryResult.errors.joinToString("\n"))
        assertEquals(before, treeManifest(project))

        val applyResult = runViaRulePackProvider(project, dryRun = false)
        assertDryRunApplyParity(dryResult, applyResult)
        assertEquals(before, treeManifest(project), "malformed tag JSON refusal must leave tree untouched")
    }

    @Test
    fun `identical content dual files deduplicate losslessly across tags, non-tags, mergeDir, and mods toml`() {
        val project = newProject("identical-dual-files")
        val sameTag = """{"values":["probe:iron_ore"]}""" + "\n"
        val sameModifier = """{"type":"probe:same_modifier"}""" + "\n"
        val sameRecipe = """{"type":"minecraft:crafting_shapeless","ingredients":[],"result":{"id":"probe:item"}}""" + "\n"
        val existingModsToml = project.resolve("src/main/resources/META-INF/mods.toml").readText()

        writeFile(project, "src/main/resources/META-INF/neoforge.mods.toml", existingModsToml)
        writeFile(project, "src/main/resources/data/forge/tags/items/ore_probe.json", sameTag)
        writeFile(project, "src/main/resources/data/c/tags/items/ore_probe.json", sameTag)
        writeFile(project, "src/main/resources/data/forge/loot_modifiers/probe.json", sameModifier)
        writeFile(project, "src/main/resources/data/neoforge/loot_modifiers/probe.json", sameModifier)
        writeFile(project, "src/main/resources/data/probe/recipes/same.json", sameRecipe)
        writeFile(project, "src/main/resources/data/probe/recipe/same.json", sameRecipe)
        val before = treeManifest(project)

        val dryResult = runViaRulePackProvider(project, dryRun = true)
        assertTrue(dryResult.errors.isEmpty(), dryResult.errors.joinToString("\n"))
        assertEquals(before, treeManifest(project))

        val applyResult = runViaRulePackProvider(project, dryRun = false)
        assertTrue(applyResult.errors.isEmpty(), applyResult.errors.joinToString("\n"))
        assertDryRunApplyParity(dryResult, applyResult)

        assertFalse(project.resolve("src/main/resources/META-INF/mods.toml").exists())
        assertTrue(project.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists())
        assertEquals(sameTag, project.resolve("src/main/resources/data/c/tags/item/ore_probe.json").readText())
        assertEquals(sameModifier, project.resolve("src/main/resources/data/neoforge/loot_modifiers/probe.json").readText())
        assertEquals(sameRecipe, project.resolve("src/main/resources/data/probe/recipe/same.json").readText())
        assertFalse(project.resolve("src/main/resources/data/forge").exists())
        assertFalse(project.resolve("src/main/resources/data/probe/recipes").exists())
    }

    @Test
    fun `n-to-1 common tag path normalization merges compatible tags and refuses conflicting or malformed ones`() {
        val okProject = newProject("n-to-1-compatible")
        writeFile(
            okProject,
            "src/main/resources/data/forge/tags/items/glass.json",
            """{"values":["probe:forge_glass","probe:shared_glass"]}""" + "\n"
        )
        writeFile(
            okProject,
            "src/main/resources/data/c/tags/items/glass.json",
            """{"values":["probe:c_glass"]}""" + "\n"
        )
        writeFile(
            okProject,
            "src/main/resources/data/c/tags/items/glass_blocks.json",
            """{"values":["probe:existing_glass","probe:shared_glass"]}""" + "\n"
        )
        val okBefore = treeManifest(okProject)

        val okDry = runViaRulePackProvider(okProject, dryRun = true)
        assertTrue(okDry.errors.isEmpty(), okDry.errors.joinToString("\n"))
        assertEquals(okBefore, treeManifest(okProject))

        val okApply = runViaRulePackProvider(okProject, dryRun = false)
        assertTrue(okApply.errors.isEmpty(), okApply.errors.joinToString("\n"))
        assertDryRunApplyParity(okDry, okApply)

        val merged = json.parseToJsonElement(
            okProject.resolve("src/main/resources/data/c/tags/item/glass_blocks.json").readText()
        ) as JsonObject
        val mergedValues = (merged["values"] as JsonArray).map { it.jsonPrimitive.content }
        assertEquals(
            listOf("probe:existing_glass", "probe:shared_glass", "probe:c_glass", "probe:forge_glass"),
            mergedValues
        )
        assertFalse(okProject.resolve("src/main/resources/data/c/tags/item/glass.json").exists())

        // Conflicting replace (explicit true vs implicit false) in N-to-1 normalization -> pre-write refusal
        val badReplace = newProject("n-to-1-replace-conflict")
        writeFile(badReplace, "src/main/resources/data/c/tags/items/glass.json", """{"replace":true,"values":["probe:a"]}""")
        writeFile(badReplace, "src/main/resources/data/c/tags/items/glass_blocks.json", """{"values":["probe:b"]}""")
        val badReplaceBefore = treeManifest(badReplace)
        val badReplaceDry = runViaRulePackProvider(badReplace, dryRun = true)
        assertTrue(badReplaceDry.errors.any { it.contains("conflicting 'replace'") }, badReplaceDry.errors.joinToString("\n"))
        val badReplaceApply = runViaRulePackProvider(badReplace, dryRun = false)
        assertDryRunApplyParity(badReplaceDry, badReplaceApply)
        assertEquals(badReplaceBefore, treeManifest(badReplace))

        // Unproven non-values key in N-to-1 normalization -> pre-write refusal
        val badKey = newProject("n-to-1-extra-key")
        writeFile(badKey, "src/main/resources/data/c/tags/items/glass.json", """{"values":["probe:a"],"conditions":[]}""")
        writeFile(badKey, "src/main/resources/data/c/tags/items/glass_blocks.json", """{"values":["probe:b"]}""")
        val badKeyBefore = treeManifest(badKey)
        val badKeyDry = runViaRulePackProvider(badKey, dryRun = true)
        assertTrue(badKeyDry.errors.any { it.contains("unproven or conflicting non-values key") }, badKeyDry.errors.joinToString("\n"))
        val badKeyApply = runViaRulePackProvider(badKey, dryRun = false)
        assertDryRunApplyParity(badKeyDry, badKeyApply)
        assertEquals(badKeyBefore, treeManifest(badKey))

        // Non-array values in N-to-1 normalization -> pre-write refusal
        val badValues = newProject("n-to-1-non-array-values")
        writeFile(badValues, "src/main/resources/data/c/tags/items/glass.json", """{"values":"probe:a"}""")
        writeFile(badValues, "src/main/resources/data/c/tags/items/glass_blocks.json", """{"values":["probe:b"]}""")
        val badValuesBefore = treeManifest(badValues)
        val badValuesDry = runViaRulePackProvider(badValues, dryRun = true)
        assertTrue(badValuesDry.errors.any { it.contains("'values' must be an array") }, badValuesDry.errors.joinToString("\n"))
        val badValuesApply = runViaRulePackProvider(badValues, dryRun = false)
        assertDryRunApplyParity(badValuesDry, badValuesApply)
        assertEquals(badValuesBefore, treeManifest(badValues))
    }

    @Test
    fun `existing differing mods toml, template mods toml, and mergeDir collisions all refuse pre-write`() {
        // Site 1: differing META-INF/neoforge.mods.toml
        val modsConflict = newProject("mods-toml-conflict")
        writeFile(modsConflict, "src/main/resources/META-INF/neoforge.mods.toml", "modLoader=\"javafml\"\n# existing\n")
        val modsBefore = treeManifest(modsConflict)
        val modsDry = runViaRulePackProvider(modsConflict, dryRun = true)
        assertTrue(modsDry.errors.any { it.contains("res-mods-toml") }, modsDry.errors.joinToString("\n"))
        val modsApply = runViaRulePackProvider(modsConflict, dryRun = false)
        assertDryRunApplyParity(modsDry, modsApply)
        assertEquals(modsBefore, treeManifest(modsConflict))

        // Site 2: mergeDir non-identical collision
        val mergeConflict = newProject("merge-dir-conflict")
        writeFile(mergeConflict, "src/main/resources/data/probe/recipes/sword.json", """{"id":"a"}""")
        writeFile(mergeConflict, "src/main/resources/data/probe/recipe/sword.json", """{"id":"b"}""")
        val mergeBefore = treeManifest(mergeConflict)
        val mergeDry = runViaRulePackProvider(mergeConflict, dryRun = true)
        assertTrue(mergeDry.errors.any { it.contains("res-folder-rename") }, mergeDry.errors.joinToString("\n"))
        val mergeApply = runViaRulePackProvider(mergeConflict, dryRun = false)
        assertDryRunApplyParity(mergeDry, mergeApply)
        assertEquals(mergeBefore, treeManifest(mergeConflict))

        // Site 4: template META-INF/neoforge.mods.toml already exists
        val tplConflict = newProject("template-mods-toml-conflict")
        val tplContent = "modLoader=\"javafml\"\nloaderVersion=\"\${forge_version_range}\"\n"
        writeFile(tplConflict, "src/main/templates/META-INF/mods.toml", tplContent)
        writeFile(tplConflict, "src/main/templates/META-INF/neoforge.mods.toml", tplContent)
        val tplBefore = treeManifest(tplConflict)
        val tplDry = runViaRulePackProvider(tplConflict, dryRun = true)
        assertTrue(tplDry.errors.any { it.contains("res-template-mods-toml") }, tplDry.errors.joinToString("\n"))
        val tplApply = runViaRulePackProvider(tplConflict, dryRun = false)
        assertDryRunApplyParity(tplDry, tplApply)
        assertEquals(tplBefore, treeManifest(tplConflict), "template conflict must block resource mods.toml rename too")
    }

    @Test
    fun `mid-run write and delete failures roll back cleanly to exact full-path tree digest`() {
        // 1. Mid-run failure during write phase (after first write succeeds and creates new directories)
        val writeFailProject = newProject("rollback-on-write-fail")
        writeFile(
            writeFailProject,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"values":["probe:forge_ore"]}""" + "\n"
        )
        writeFile(
            writeFailProject,
            "src/main/resources/data/c/tags/item/ore_probe.json",
            """{"values":["probe:c_ore"]}""" + "\n"
        )
        writeFile(
            writeFailProject,
            "src/main/resources/data/forge/loot_modifiers/extra.json",
            """{"type":"probe:extra"}""" + "\n"
        )
        val beforeWriteFail = treeManifest(writeFailProject)

        val writeFailPass = ResourceMigrationPass(db)
        var writeOps = 0
        writeFailPass.layoutMutationHook = { target ->
            writeOps++
            if (writeOps == 3) throw IOException("Simulated mid-run write failure on $target")
        }
        val writeFailResult = writeFailPass.apply(writeFailProject)
        assertTrue(
            writeFailResult.errors.any { it.contains("rolled back cleanly") },
            writeFailResult.errors.joinToString("\n")
        )
        assertEquals(beforeWriteFail, treeManifest(writeFailProject), "rollback after write failure must match exact pre-run manifest")

        // 2. Mid-run failure during delete phase (after all writes and first delete have succeeded)
        val deleteFailProject = newProject("rollback-on-delete-fail")
        writeFile(
            deleteFailProject,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"values":["probe:forge_ore"]}""" + "\n"
        )
        writeFile(
            deleteFailProject,
            "src/main/resources/data/c/tags/item/ore_probe.json",
            """{"values":["probe:c_ore"]}""" + "\n"
        )
        writeFile(
            deleteFailProject,
            "src/main/resources/data/forge/loot_modifiers/extra.json",
            """{"type":"probe:extra"}""" + "\n"
        )
        val beforeDeleteFail = treeManifest(deleteFailProject)

        val deleteFailPass = ResourceMigrationPass(db)
        deleteFailPass.layoutMutationHook = { path ->
            if (path.toString().replace('\\', '/').endsWith("data/forge/tags/items/ore_probe.json")) {
                throw IOException("Simulated mid-run delete failure on $path")
            }
        }
        val deleteFailResult = deleteFailPass.apply(deleteFailProject)
        assertTrue(
            deleteFailResult.errors.any { it.contains("rolled back cleanly") },
            deleteFailResult.errors.joinToString("\n")
        )
        assertEquals(beforeDeleteFail, treeManifest(deleteFailProject), "rollback after delete failure must match exact pre-run manifest")
    }

    @Test
    fun `foreign file injected at absent target path before write is not overwritten`() {
        val project = newProject("toctou-absent-target")
        val target = project.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        val foreignText = "# foreign file injected before write\nmodLoader=\"foreign\"\n"
        val origModsToml = project.resolve("src/main/resources/META-INF/mods.toml").readText()

        val pass = ResourceMigrationPass(db)
        pass.layoutMutationHook = { path ->
            if (path.toAbsolutePath().normalize() == target.toAbsolutePath().normalize()) {
                target.writeText(foreignText)
            }
        }
        val result = pass.apply(project)
        assertTrue(
            result.errors.any { it.contains("Refusing to overwrite unexpected target file") },
            result.errors.joinToString("\n")
        )
        assertTrue(target.exists(), "foreign target file must remain present")
        assertEquals(foreignText, target.readText(), "foreign target file must not be overwritten")
        assertEquals(origModsToml, project.resolve("src/main/resources/META-INF/mods.toml").readText())
    }

    @Test
    fun `source file replaced with foreign content before delete is not deleted`() {
        val project = newProject("toctou-source-before-delete")
        val forgeTag = writeFile(
            project,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"values":["probe:forge_ore"]}""" + "\n"
        )
        val cTag = writeFile(
            project,
            "src/main/resources/data/c/tags/item/ore_probe.json",
            """{"values":["probe:c_ore"]}""" + "\n"
        )
        val origCTag = cTag.readText()
        val foreignSource = """{"values":["foreign:do_not_delete"]}""" + "\n"

        val pass = ResourceMigrationPass(db)
        pass.layoutMutationHook = { path ->
            if (path.toAbsolutePath().normalize() == forgeTag.toAbsolutePath().normalize()) {
                forgeTag.writeText(foreignSource)
            }
        }
        val result = pass.apply(project)
        assertTrue(
            result.errors.any { it.contains("Refusing to delete source modified after preflight") },
            result.errors.joinToString("\n")
        )
        assertTrue(forgeTag.exists(), "foreign replacement at source path must not be deleted")
        assertEquals(foreignSource, forgeTag.readText(), "foreign replacement at source path must remain intact")
        assertEquals(origCTag, cTag.readText(), "earlier tag merge write must roll back cleanly")
        assertFalse(
            project.resolve("src/main/resources/META-INF/neoforge.mods.toml").exists(),
            "earlier mods.toml target write must roll back cleanly"
        )
    }

    @Test
    fun `rollback neither deletes nor overwrites foreign content that replaced a written target`() {
        // Case A: newly created target (existedBefore == false) replaced by foreign file before 2nd write fails
        val newTargetProject = newProject("toctou-rollback-new-target")
        writeFile(
            newTargetProject,
            "src/main/resources/data/forge/loot_modifiers/extra.json",
            """{"type":"probe:extra"}""" + "\n"
        )
        val newModsTarget = newTargetProject.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        val secondTarget = newTargetProject.resolve("src/main/resources/data/neoforge/loot_modifiers/extra.json")
        val foreignNew = "# foreign content replacing newly written neoforge.mods.toml\n"

        val passA = ResourceMigrationPass(db)
        passA.layoutMutationHook = { path ->
            if (path.toAbsolutePath().normalize() == secondTarget.toAbsolutePath().normalize()) {
                assertTrue(newModsTarget.exists(), "first write must have completed before second write hook")
                newModsTarget.writeText(foreignNew)
                throw IOException("Simulated second write failure")
            }
        }
        val thrownA = try {
            passA.apply(newTargetProject)
            null
        } catch (ex: IOException) {
            ex
        }
        assertTrue(thrownA != null, "rollback refusal on foreign content must fail loudly")
        assertTrue(
            thrownA.suppressed.any { it.message?.contains("Rollback refused to modify foreign content") == true },
            "suppressed error must report rollback refusal: ${thrownA.suppressed.map { it.message }}"
        )
        assertTrue(newModsTarget.exists(), "rollback must not delete foreign file at newly created target")
        assertEquals(foreignNew, newModsTarget.readText(), "rollback must not overwrite foreign file at newly created target")

        // Case B: pre-existing overwritten target (existedBefore == true) replaced by foreign file before next write fails
        val existingTargetProject = newProject("toctou-rollback-existing-target")
        writeFile(
            existingTargetProject,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"values":["probe:forge_ore"]}""" + "\n"
        )
        val existingCTag = writeFile(
            existingTargetProject,
            "src/main/resources/data/c/tags/item/ore_probe.json",
            """{"values":["probe:c_ore"]}""" + "\n"
        )
        writeFile(
            existingTargetProject,
            "src/main/resources/data/forge/loot_modifiers/extra.json",
            """{"type":"probe:extra"}""" + "\n"
        )
        val thirdTarget = existingTargetProject.resolve("src/main/resources/data/neoforge/loot_modifiers/extra.json")
        val foreignExisting = """{"values":["foreign:keep_me"]}""" + "\n"

        val passB = ResourceMigrationPass(db)
        passB.layoutMutationHook = { path ->
            if (path.toAbsolutePath().normalize() == thirdTarget.toAbsolutePath().normalize()) {
                existingCTag.writeText(foreignExisting)
                throw IOException("Simulated third write failure")
            }
        }
        val thrownB = try {
            passB.apply(existingTargetProject)
            null
        } catch (ex: IOException) {
            ex
        }
        assertTrue(thrownB != null, "rollback refusal on foreign content at pre-existing target must fail loudly")
        assertTrue(
            thrownB.suppressed.any { it.message?.contains("Rollback refused to modify foreign content") == true },
            "suppressed error must report rollback refusal: ${thrownB.suppressed.map { it.message }}"
        )
        assertTrue(existingCTag.exists(), "rollback must not delete foreign file at pre-existing target")
        assertEquals(foreignExisting, existingCTag.readText(), "rollback must not overwrite foreign file at pre-existing target")
    }

    @Test
    fun `dedup delete refuses when target witness disappears or mutates before deleting source (P0-1)`() {
        val project = newProject("p0-1-dedup-witness")
        val sameModifier = """{"type":"probe:same_modifier"}""" + "\n"
        val forgeMod = writeFile(project, "src/main/resources/data/forge/loot_modifiers/probe.json", sameModifier)
        val neoMod = writeFile(project, "src/main/resources/data/neoforge/loot_modifiers/probe.json", sameModifier)

        val pass = ResourceMigrationPass(db)
        pass.layoutMutationHook = { path ->
            if (path.toAbsolutePath().normalize() == forgeMod.toAbsolutePath().normalize()) {
                Files.delete(neoMod)
            }
        }
        val result = pass.apply(project)
        assertTrue(
            result.errors.any { it.contains("target witness") },
            result.errors.joinToString("\n")
        )
        assertTrue(forgeMod.exists(), "source must NOT be deleted when dedup target witness vanished!")
        assertEquals(sameModifier, forgeMod.readText())
    }

    @Test
    fun `symlink ancestor with absent intermediate directory refuses pre-write and never writes outside root (P0-3)`() {
        val externalDir = tempDir.resolve("external-symlink-target").createDirectories()
        val project = newProject("p0-3-symlink-ancestor")
        writeFile(
            project,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"values":["probe:ore"]}""" + "\n"
        )
        val dataC = project.resolve("src/main/resources/data/c")
        Files.createSymbolicLink(dataC, externalDir)
        val beforeExternal = treeManifest(externalDir)

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(
            dry.errors.any { it.contains("symbolic link ancestor") || it.contains("resolves outside project root") },
            dry.errors.joinToString("\n")
        )
        val apply = runViaRulePackProvider(project, dryRun = false)
        assertDryRunApplyParity(dry, apply)
        assertEquals(beforeExternal, treeManifest(externalDir), "symlink ancestor must never allow writes outside project root!")
        assertTrue(project.resolve("src/main/resources/data/forge/tags/items/ore_probe.json").exists())
    }

    @Test
    fun `duplicate keys in tag json refuse pre-write with zero loss (P1-1)`() {
        for ((label, badJson) in listOf(
            "duplicate-values" to """{"values":["probe:a"],"values":["probe:b"]}""" + "\n",
            "duplicate-replace" to """{"replace":false,"replace":true,"values":["probe:a"]}""" + "\n",
        )) {
            val project = newProject("p1-1-$label")
            writeFile(project, "src/main/resources/data/forge/tags/items/ore_probe.json", badJson)
            writeFile(project, "src/main/resources/data/c/tags/items/ore_probe.json", """{"values":["probe:c"]}""" + "\n")
            val before = treeManifest(project)

            val dry = runViaRulePackProvider(project, dryRun = true)
            assertTrue(dry.errors.any { it.contains("duplicate key") }, "$label dry: ${dry.errors}")
            val apply = runViaRulePackProvider(project, dryRun = false)
            assertDryRunApplyParity(dry, apply)
            assertEquals(before, treeManifest(project), "$label must leave tree untouched")
        }
    }

    @Test
    fun `temp cleanup failure after createLink still rolls back newly published target (P1-2)`() {
        val project = newProject("p1-2-after-publish-fail")
        val target = project.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        val before = treeManifest(project)

        val pass = ResourceMigrationPass(db)
        pass.afterTempPublishHook = { published ->
            if (published.toAbsolutePath().normalize() == target.toAbsolutePath().normalize()) {
                assertTrue(target.exists(), "target must already be published before temp cleanup hook")
                throw IOException("Simulated temp cleanup failure after publish")
            }
        }
        val result = pass.apply(project)
        assertTrue(result.errors.any { it.contains("rolled back cleanly") }, result.errors.joinToString("\n"))
        assertFalse(target.exists(), "rollback must remove published target even when post-publish temp cleanup failed")
        assertEquals(before, treeManifest(project))
    }

    @Test
    fun `forge common tag reference inside tag json has strict dry-run and apply parity (P1-3)`() {
        val project = newProject("p1-3-dry-apply-namespace-parity")
        writeFile(
            project,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"values":["#forge:ingots/iron","probe:ore_a"]}""" + "\n"
        )
        writeFile(
            project,
            "src/main/resources/data/c/tags/items/ore_probe.json",
            """{"values":["probe:ore_b"]}""" + "\n"
        )
        val before = treeManifest(project)

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(dry.errors.isEmpty(), dry.errors.joinToString("\n"))
        assertEquals(before, treeManifest(project), "dry-run must not mutate any files")
        assertTrue(
            dry.changes.any { it.ruleId == "res-common-tag-namespace" },
            "dry-run must report #forge:ingots/iron namespace transform: ${dry.changes.map { it.ruleId }}"
        )

        val apply = runViaRulePackProvider(project, dryRun = false)
        assertTrue(apply.errors.isEmpty(), apply.errors.joinToString("\n"))
        assertDryRunApplyParity(dry, apply)
        val mergedText = project.resolve("src/main/resources/data/c/tags/item/ore_probe.json").readText()
        assertTrue(mergedText.contains("#c:ingots/iron"), mergedText)
        assertFalse(mergedText.contains("#forge:ingots/iron"), mergedText)
    }

    @Test
    fun `symlinked data json without layout op refuses pre-write and never mutates external target (task-9523 P0-3)`() {
        val externalDir = tempDir.resolve("external-json-target").createDirectories()
        val externalJson = externalDir.resolve("x.json")
        val originalExternal = """{"values":["#forge:ingots/iron"]}""" + "\n"
        externalJson.writeText(originalExternal)

        val project = newProject("p0-3-symlink-data-json-no-layout-op")
        val linkPath = project.resolve("src/main/resources/data/probe/tags/item/x.json")
        linkPath.parent.createDirectories()
        Files.createSymbolicLink(linkPath, externalJson)
        val beforeProject = treeManifest(project)
        val beforeExternal = treeManifest(externalDir)

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(
            dry.errors.any { it.contains("symbolic link inside data directory") },
            "dry-run must refuse symlink inside data/: ${dry.errors}"
        )
        assertEquals(beforeProject, treeManifest(project), "dry-run must not mutate project")
        assertEquals(beforeExternal, treeManifest(externalDir), "dry-run must not mutate external target")

        val apply = runViaRulePackProvider(project, dryRun = false)
        assertDryRunApplyParity(dry, apply)
        assertEquals(beforeProject, treeManifest(project), "apply must refuse pre-write with zero project writes")
        assertEquals(beforeExternal, treeManifest(externalDir), "apply must NEVER mutate external symlink target!")
        assertEquals(originalExternal, externalJson.readText(), "external target content must remain byte-identical")
    }

    @Test
    fun `already-normalized tag json with duplicate keys refuses pre-write without collapsing keys (task-9523 P1-1)`() {
        val project = newProject("p1-1-normalized-dup-key-no-layout-op")
        val badTag = """{"values":["probe:a"],"values":["#forge:custom_probe"]}""" + "\n"
        val tagFile = writeFile(project, "src/main/resources/data/c/tags/item/ore_probe.json", badTag)
        val before = treeManifest(project)

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(
            dry.errors.any { it.contains("duplicate key 'values'") },
            "dry-run must refuse duplicate key in already-normalized tag JSON: ${dry.errors}"
        )
        assertEquals(before, treeManifest(project), "dry-run must not mutate project")

        val apply = runViaRulePackProvider(project, dryRun = false)
        assertDryRunApplyParity(dry, apply)
        assertEquals(before, treeManifest(project), "apply must refuse pre-write with zero project writes")
        assertEquals(badTag, tagFile.readText(), "duplicate-key JSON must NOT be reserialized or collapsed!")
    }

    @Test
    fun `mcfunction forge tag reference has strict dry-run and apply parity (task-9523 P1-3)`() {
        val project = newProject("p1-3-mcfunction-dry-apply-parity")
        val fnContent = "execute if block ~ ~-1 ~ #forge:stone run say hi\n"
        writeFile(project, "src/main/resources/data/probe/function/check.mcfunction", fnContent)
        writeFile(project, "src/main/resources/data/probe/functions/legacy.mcfunction", fnContent)
        val before = treeManifest(project)

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(dry.errors.isEmpty(), dry.errors.joinToString("\n"))
        assertEquals(before, treeManifest(project), "dry-run must not mutate any files")
        val dryFnChanges = dry.changes.filter { it.ruleId == "res-mcfunction-common-tag-reference" }
        assertEquals(2, dryFnChanges.size, "dry-run must report both .mcfunction tag transforms: ${dry.changes}")

        val apply = runViaRulePackProvider(project, dryRun = false)
        assertTrue(apply.errors.isEmpty(), apply.errors.joinToString("\n"))
        assertDryRunApplyParity(dry, apply)
        assertEquals(
            "execute if block ~ ~-1 ~ #c:stones run say hi\n",
            project.resolve("src/main/resources/data/probe/function/check.mcfunction").readText()
        )
        assertEquals(
            "execute if block ~ ~-1 ~ #c:stones run say hi\n",
            project.resolve("src/main/resources/data/probe/function/legacy.mcfunction").readText()
        )
    }

    private fun newProjectNoLayoutOp(name: String): Path {
        val dir = tempDir.resolve(name).createDirectories()
        val metaInf = dir.resolve("src/main/resources/META-INF").createDirectories()
        metaInf.resolve("neoforge.mods.toml").writeText(
            """
            modLoader="javafml"
            loaderVersion="[1,)"
            license="MIT"
            [[mods]]
            modId="probe"
            version="1.0.0"
            displayName="Probe"
            """.trimIndent() + "\n"
        )
        return dir
    }

    @Test
    fun `symlinked empty external resource root with liquid and light blocks refuses pre-write with zero external creation (task-9989 P0-3)`() {
        val externalEmpty = tempDir.resolve("external-empty-resources").createDirectories()
        val project = tempDir.resolve("p0-3-symlink-resource-root").createDirectories()
        val srcMain = project.resolve("src/main").createDirectories()
        Files.createSymbolicLink(srcMain.resolve("resources"), externalEmpty)
        writeFile(
            project,
            "src/main/java/com/example/ProbeBlocks.java",
            """
            package com.example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.LightBlock;
            import net.minecraft.world.level.block.LiquidBlock;
            @Mod("probe")
            public class ProbeBlocks {
                public static final String MOD_ID = "probe";
                public static final Object BLOCKS =
                    DeferredRegister.create(Registries.BLOCK, ProbeBlocks.MOD_ID);
                public static final Object PROBE_FLUID =
                    BLOCKS.register("probe_fluid", () -> new LiquidBlock(null, null));
                public static final Object PROBE_LIGHT =
                    BLOCKS.register("probe_light", () -> new LightBlock(null));
            }
            """.trimIndent() + "\n"
        )
        val beforeProject = treeManifest(project)
        val beforeExternal = treeManifest(externalEmpty)
        assertTrue(beforeExternal.isEmpty(), "external directory must start completely empty")

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(
            dry.errors.any { it.contains("symbolic link") },
            "dry-run must refuse symlinked resource root even with zero layout ops: ${dry.errors}"
        )
        assertEquals(beforeProject, treeManifest(project), "dry-run must not mutate project")
        assertTrue(treeManifest(externalEmpty).isEmpty(), "dry-run must never write into external dir")

        val apply = runViaRulePackProvider(project, dryRun = false)
        assertDryRunApplyParity(dry, apply)
        assertEquals(beforeProject, treeManifest(project), "apply must refuse pre-write with zero project writes")
        assertTrue(
            treeManifest(externalEmpty).isEmpty(),
            "apply must NEVER create liquid/light assets inside external symlinked resource root!"
        )
    }

    @Test
    fun `ancestor replaced with external symlink after preflight is refused before temp or publish write (task-9989 P0-3)`() {
        val externalDir = tempDir.resolve("external-ancestor-swap").createDirectories()
        val project = newProject("p0-3-ancestor-swap-after-preflight")
        writeFile(
            project,
            "src/main/resources/data/forge/tags/items/ore_probe.json",
            """{"values":["probe:ore_a"]}""" + "\n"
        )
        val target = project.resolve("src/main/resources/data/c/tags/item/ore_probe.json").toAbsolutePath().normalize()
        val pass = ResourceMigrationPass(db)
        pass.layoutMutationHook = { path ->
            if (path.toAbsolutePath().normalize() == target) {
                val itemDir = target.parent
                Files.delete(itemDir)
                Files.createSymbolicLink(itemDir, externalDir)
            }
        }
        val result = pass.apply(project)
        assertTrue(
            result.errors.any { it.contains("symbolic link") || it.contains("rolled back") },
            "must refuse ancestor symlink replacement after preflight: ${result.errors}"
        )
        assertTrue(
            treeManifest(externalDir).isEmpty(),
            "external directory must receive ZERO files (not even temp files) when ancestor becomes a symlink!"
        )
    }

    @Test
    fun `truly empty layout plan with no mods toml still refuses data symlink pre-write (task-9989 P0-3)`() {
        val externalDir = tempDir.resolve("external-true-empty-plan").createDirectories()
        val externalJson = externalDir.resolve("x.json")
        val originalExternal = """{"values":["#forge:ingots/iron"]}""" + "\n"
        externalJson.writeText(originalExternal)

        val project = newProjectNoLayoutOp("p0-3-true-no-layout-op-symlink")
        val linkPath = project.resolve("src/main/resources/data/probe/tags/item/x.json")
        linkPath.parent.createDirectories()
        Files.createSymbolicLink(linkPath, externalJson)
        val beforeProject = treeManifest(project)
        val beforeExternal = treeManifest(externalDir)

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(
            dry.errors.any { it.contains("symbolic link inside data directory") },
            "dry-run must refuse data symlink even when layout plan has 0 writes/deletes: ${dry.errors}"
        )
        val apply = runViaRulePackProvider(project, dryRun = false)
        assertDryRunApplyParity(dry, apply)
        assertEquals(beforeProject, treeManifest(project), "truly empty layout plan refusal must do 0 writes")
        assertEquals(beforeExternal, treeManifest(externalDir), "external symlink target must remain untouched")
    }

    @Test
    fun `leading utf8 bom and trailing garbage refuse pre-write in truly empty layout plan (task-9989 P1-1)`() {
        val cases = listOf(
            "bom-dup-key" to "\uFEFF" + """{"values":["probe:a"],"values":["probe:b"]}""" + "\n",
            "bom-single-key" to "\uFEFF" + """{"values":["probe:a"]}""" + "\n",
            "trailing-garbage" to """{"values":["probe:a"]} trailing_garbage""" + "\n",
        )
        for ((label, badJson) in cases) {
            val project = newProjectNoLayoutOp("p1-1-$label")
            val tagFile = writeFile(project, "src/main/resources/data/c/tags/item/probe.json", badJson)
            val before = treeManifest(project)

            val dry = runViaRulePackProvider(project, dryRun = true)
            assertTrue(
                dry.errors.any { it.contains("BOM") || it.contains("trailing content") },
                "$label dry must refuse strict RFC-8259 violation: ${dry.errors}"
            )
            val apply = runViaRulePackProvider(project, dryRun = false)
            assertDryRunApplyParity(dry, apply)
            assertEquals(before, treeManifest(project), "$label apply must do 0 writes")
            assertEquals(badJson, tagFile.readText(), "$label content must stay byte-identical")
        }
    }

    @Test
    fun `post-rename conditions key collision refuses pre-write with zero writes in truly empty layout plan (task-9989 P1-1)`() {
        val project = newProjectNoLayoutOp("p1-1-post-rename-conditions-collision")
        val collidingRecipe = """
            {
              "type": "minecraft:crafting_shapeless",
              "conditions": [{"type": "forge:mod_loaded", "modid": "alpha"}],
              "neoforge:conditions": [{"type": "neoforge:mod_loaded", "modid": "beta"}],
              "ingredients": [{"tag": "forge:ingots/iron"}],
              "result": {"id": "minecraft:stick"}
            }
        """.trimIndent() + "\n"
        val recipeFile = writeFile(project, "src/main/resources/data/probe/recipe/collide.json", collidingRecipe)
        val before = treeManifest(project)

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(
            dry.errors.any { it.contains("duplicate key 'neoforge:conditions'") || it.contains("res-json-post-rename-duplicate-key") },
            "dry-run must refuse post-rename conditions key collision: ${dry.errors}"
        )
        assertEquals(before, treeManifest(project), "dry-run must do 0 writes")

        val apply = runViaRulePackProvider(project, dryRun = false)
        assertDryRunApplyParity(dry, apply)
        assertEquals(before, treeManifest(project), "apply must refuse pre-write with 0 writes")
        assertEquals(collidingRecipe, recipeFile.readText(), "colliding recipe must NOT collapse keys")
    }

    @Test
    fun `asset loader model subtitles item model and source block tag have strict dry-run and apply parity (task-9989 P1-3)`() {
        val project = newProject("p1-3-asset-and-generated-parity")
        writeFile(
            project,
            "src/main/resources/assets/probe/models/item/custom_obj.json",
            """{"loader":"forge:obj","model":"probe:models/item/custom_obj.obj"}""" + "\n"
        )
        writeFile(
            project,
            "src/main/resources/assets/probe/sounds.json",
            """{"ping":{"subtitle":"subtitles.probe.ping_sound","sounds":["probe:ping"]}}""" + "\n"
        )
        writeFile(
            project,
            "src/main/resources/data/probe/tags/item/keep.json",
            """{"values":["minecraft:stick"]}""" + "\n"
        )
        writeFile(
            project,
            "src/main/java/com/example/ProbeMod.java",
            """
            package com.example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            @Mod("probe")
            public class ProbeMod {
                public static final TagKey<Block> PROBE_BLOCKS =
                    BlockTags.create(ResourceLocation.fromNamespaceAndPath("probe", "probe_blocks"));
                public static final DeferredRegister<Item> ITEMS =
                    DeferredRegister.create(ForgeRegistries.ITEMS, "probe");
                public static final RegistryObject<Item> GADGET =
                    ITEMS.register("gadget", () -> new Item(new Item.Properties()));
            }
            """.trimIndent() + "\n"
        )
        val texPath = project.resolve("src/main/resources/assets/probe/textures/item/gadget.png")
        texPath.parent.createDirectories()
        javax.imageio.ImageIO.write(
            java.awt.image.BufferedImage(16, 16, java.awt.image.BufferedImage.TYPE_INT_ARGB),
            "png",
            texPath.toFile()
        )
        val before = treeManifest(project)

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(dry.errors.isEmpty(), dry.errors.joinToString("\n"))
        assertEquals(before, treeManifest(project), "dry-run must NOT mutate any files on disk")
        val dryRuleIds = dry.changes.mapNotNull { it.ruleId }.toSet()
        assertTrue("res-model-extension-neoforge-namespace" in dryRuleIds, "missing loader rule in dry: $dryRuleIds")
        assertTrue("res-sound-subtitle-lang" in dryRuleIds, "missing subtitle rule in dry: $dryRuleIds")
        assertTrue("res-create-missing-item-model" in dryRuleIds, "missing item model rule in dry: $dryRuleIds")
        assertTrue("res-source-defined-block-tag" in dryRuleIds, "missing block tag rule in dry: $dryRuleIds")

        val apply = runViaRulePackProvider(project, dryRun = false)
        assertTrue(apply.errors.isEmpty(), apply.errors.joinToString("\n"))
        assertDryRunApplyParity(dry, apply)
        assertTrue(
            project.resolve("src/main/resources/assets/probe/models/item/custom_obj.json").readText().contains("neoforge:obj")
        )
        assertTrue(project.resolve("src/main/resources/assets/probe/lang/en_us.json").exists())
        assertTrue(project.resolve("src/main/resources/assets/probe/models/item/gadget.json").exists())
        assertTrue(project.resolve("src/main/resources/data/probe/tags/block/probe_blocks.json").exists())
    }

    @Test
    fun `post-pass ResourceMigrationPass API fixture for missing liquid and light block assets has strict dry-run and apply parity (task-9989 P1-3)`() {
        // Explicit post-pass ResourceMigrationPass API unit fixture (simulates Java already rewritten
        // to Registries.BLOCK by preceding TextReplacementPass; see native Forge full-pipeline test below).
        val project = newProject("p1-3-liquid-light-parity")
        writeFile(
            project,
            "src/main/java/com/example/ProbeBlocks.java",
            """
            package com.example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.LightBlock;
            import net.minecraft.world.level.block.LiquidBlock;
            @Mod("probe")
            public class ProbeBlocks {
                public static final String MOD_ID = "probe";
                public static final Object BLOCKS =
                    DeferredRegister.create(Registries.BLOCK, ProbeBlocks.MOD_ID);
                public static final Object PROBE_FLUID =
                    BLOCKS.register("probe_fluid", () -> new LiquidBlock(null, null));
                public static final Object PROBE_LIGHT =
                    BLOCKS.register("probe_light", () -> new LightBlock(null));
            }
            """.trimIndent() + "\n"
        )
        val before = treeManifest(project)

        val dry = runViaRulePackProvider(project, dryRun = true)
        assertTrue(dry.errors.isEmpty(), dry.errors.joinToString("\n"))
        assertEquals(before, treeManifest(project), "dry-run must NOT create liquid/light assets")
        val dryRuleIds = dry.changes.mapNotNull { it.ruleId }.toSet()
        assertTrue("res-liquid-blockstate-level-variants" in dryRuleIds, "missing liquid blockstate in dry: $dryRuleIds")
        assertTrue("res-liquid-block-model" in dryRuleIds, "missing liquid model in dry: $dryRuleIds")
        assertTrue("res-light-blockstate-level-variants" in dryRuleIds, "missing light blockstate in dry: $dryRuleIds")

        val apply = runViaRulePackProvider(project, dryRun = false)
        assertTrue(apply.errors.isEmpty(), apply.errors.joinToString("\n"))
        assertDryRunApplyParity(dry, apply)
        assertTrue(project.resolve("src/main/resources/assets/probe/blockstates/probe_fluid.json").exists())
        assertTrue(project.resolve("src/main/resources/assets/probe/models/block/probe_fluid.json").exists())
        assertTrue(project.resolve("src/main/resources/assets/probe/blockstates/probe_light.json").exists())
    }

    @Test
    fun `phase 8 task-10605 P0-1 P0-2 P1-1 P1-2 P1-3 P1-4 closures in ResourceMigrator`() {
        // P0-1: source-defined block tag with .. traversal must refuse with 0 writes outside project root!
        val escapeBase = tempDir.resolve("p8-p0-1-escape-host").createDirectories()
        val escapeProj = escapeBase.resolve("project").createDirectories()
        escapeProj.resolve("src/main/resources/data/probe").createDirectories()
        writeFile(
            escapeProj,
            "src/main/java/com/example/EscapeTagMod.java",
            """
            package com.example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.block.Block;
            @Mod("probe")
            public class EscapeTagMod {
                public static final TagKey<Block> ESC =
                    BlockTags.create(ResourceLocation.fromNamespaceAndPath("probe", "../../../../../../escaped_tag"));
            }
            """.trimIndent() + "\n"
        )
        val escDry = runViaRulePackProvider(escapeProj, dryRun = true)
        val escApply = runViaRulePackProvider(escapeProj, dryRun = false)
        assertTrue(escDry.errors.any { "unsafe path segments" in it || "escapes project root" in it }, "${escDry.errors}")
        assertDryRunApplyParity(escDry, escApply)
        assertFalse(escapeBase.resolve("escaped_tag.json").exists(), "Must NEVER create file outside project root!")

        // P0-2: post-publish ancestor swap inside afterTempPublishHook must refuse before Files.deleteIfExists(temp)!
        val extTempDir = tempDir.resolve("p8-p0-2-external-temp").createDirectories()
        val p02Proj = newProject("p8-p0-2-after-publish-ancestor-swap")
        writeFile(p02Proj, "src/main/resources/data/forge/tags/items/ore_probe.json", """{"values":["probe:a"]}""" + "\n")
        val targetTag = p02Proj.resolve("src/main/resources/data/c/tags/item/ore_probe.json").toAbsolutePath().normalize()
        val p02Pass = ResourceMigrationPass(db)
        p02Pass.afterTempPublishHook = { published ->
            if (published.toAbsolutePath().normalize() == targetTag) {
                val parent = targetTag.parent
                Files.walk(parent).sorted(Comparator.reverseOrder()).forEach(Files::delete)
                Files.createSymbolicLink(parent, extTempDir)
            }
        }
        val p02Thrown = runCatching { p02Pass.apply(p02Proj) }
        assertTrue(
            p02Thrown.isFailure || p02Thrown.getOrNull()?.errors?.isNotEmpty() == true,
            "Post-publish ancestor symlink swap must fail loudly before temp cleanup!"
        )
        assertTrue(treeManifest(extTempDir).isEmpty(), "External directory must remain untouched!")

        // P1-1: Invalid UTF-8 data JSON must refuse pre-write identically in dry-run and apply!
        val utf8Proj = newProjectNoLayoutOp("p8-p1-1-invalid-utf8")
        val badUtf8File = utf8Proj.resolve("src/main/resources/data/c/tags/item/bad_utf8.json")
        badUtf8File.parent.createDirectories()
        Files.write(badUtf8File, byteArrayOf(0x7B, 0xFF.toByte(), 0xFE.toByte(), 0x7D))
        val beforeUtf8 = treeManifest(utf8Proj)
        val utf8Dry = runViaRulePackProvider(utf8Proj, dryRun = true)
        val utf8Apply = runViaRulePackProvider(utf8Proj, dryRun = false)
        assertTrue(utf8Dry.errors.any { "malformed UTF-8" in it }, "${utf8Dry.errors}")
        assertDryRunApplyParity(utf8Dry, utf8Apply)
        assertEquals(beforeUtf8, treeManifest(utf8Proj))

        // P1-2: Signed \u+041 JSON escape must refuse pre-write!
        val signedEscProj = newProjectNoLayoutOp("p8-p1-2-signed-unicode")
        writeFile(signedEscProj, "src/main/resources/data/c/tags/item/signed.json", """{"\u+041":["probe:a"]}""" + "\n")
        val beforeSigned = treeManifest(signedEscProj)
        val signedDry = runViaRulePackProvider(signedEscProj, dryRun = true)
        val signedApply = runViaRulePackProvider(signedEscProj, dryRun = false)
        assertTrue(signedDry.errors.any { "invalid \\u escape" in it }, "${signedDry.errors}")
        assertDryRunApplyParity(signedDry, signedApply)
        assertEquals(beforeSigned, treeManifest(signedEscProj))

        // P1-3a: Global loot modifier with both conditions & neoforge:conditions refuses pre-write!
        val glmProj = newProjectNoLayoutOp("p8-p1-3-glm-dup-key")
        writeFile(
            glmProj,
            "src/main/resources/data/probe/loot_modifiers/add_drop.json",
            """{"type":"probe:add","conditions":[{"condition":"minecraft:survives_explosion"}],"neoforge:conditions":[{"condition":"minecraft:killed_by_player"}]}""" + "\n"
        )
        val beforeGlm = treeManifest(glmProj)
        val glmDry = runViaRulePackProvider(glmProj, dryRun = true)
        val glmApply = runViaRulePackProvider(glmProj, dryRun = false)
        assertTrue(glmDry.errors.any { "duplicate key 'conditions' after global loot modifier rename" in it }, "${glmDry.errors}")
        assertDryRunApplyParity(glmDry, glmApply)
        assertEquals(beforeGlm, treeManifest(glmProj))

        // P1-3b: Nested advancement trigger with both conditions & neoforge:conditions refuses pre-write!
        val advProj = newProjectNoLayoutOp("p8-p1-3-adv-dup-key")
        writeFile(
            advProj,
            "src/main/resources/data/probe/advancement/root.json",
            """{"criteria":{"c":{"trigger":"minecraft:impossible","conditions":{},"neoforge:conditions":{}}}}""" + "\n"
        )
        val beforeAdv = treeManifest(advProj)
        val advDry = runViaRulePackProvider(advProj, dryRun = true)
        val advApply = runViaRulePackProvider(advProj, dryRun = false)
        assertTrue(advDry.errors.any { "duplicate key 'conditions' after advancement condition rename" in it }, "${advDry.errors}")
        assertDryRunApplyParity(advDry, advApply)
        assertEquals(beforeAdv, treeManifest(advProj))

        // P1-4: Existing tags/blocks/custom_blocks.json scheduled to become tags/block/custom_blocks.json
        // must NOT produce a spurious dry-run-only res-source-defined-block-tag change!
        val tagParityProj = newProject("p8-p1-4-plural-block-tag-dry-parity")
        writeFile(tagParityProj, "src/main/resources/data/probe/tags/blocks/custom_blocks.json", """{"values":["minecraft:stone"]}""" + "\n")
        writeFile(
            tagParityProj,
            "src/main/java/com/example/TagParityMod.java",
            """
            package com.example;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.block.Block;
            @Mod("probe")
            public class TagParityMod {
                public static final TagKey<Block> CUSTOM =
                    BlockTags.create(ResourceLocation.fromNamespaceAndPath("probe", "custom_blocks"));
            }
            """.trimIndent() + "\n"
        )
        val tagDry = runViaRulePackProvider(tagParityProj, dryRun = true)
        val tagApply = runViaRulePackProvider(tagParityProj, dryRun = false)
        assertTrue(tagDry.errors.isEmpty(), "${tagDry.errors}")
        assertFalse(tagDry.changes.any { it.ruleId == "res-source-defined-block-tag" }, "Dry-run must see planned plural->singular move!")
        assertDryRunApplyParity(tagDry, tagApply)
    }

    @Test
    fun `phase 8 unmodified native Forge 1201 DeferredRegister ForgeRegistries BLOCKS and MOD_ID full pipeline parity and negative controls`() {
        // Exact unmodified native Forge 1.20.1 registration shape (preserved verbatim from p7v2,
        // NEVER reshaped!) PLUS unrelated same-name register negative controls.
        val nativeJava = """
            package com.example;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.LightBlock;
            import net.minecraft.world.level.block.LiquidBlock;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.registries.DeferredRegister;
            import net.minecraftforge.registries.ForgeRegistries;
            import net.minecraftforge.registries.RegistryObject;
            @Mod("probe")
            public class ProbeBlocks {
                public static final String MOD_ID = "probe";
                public static final DeferredRegister<Block> BLOCKS =
                    DeferredRegister.create(ForgeRegistries.BLOCKS, MOD_ID);
                public static final RegistryObject<LiquidBlock> PROBE_FLUID =
                    BLOCKS.register("probe_fluid", () -> new LiquidBlock(null, null));
                public static final RegistryObject<LightBlock> PROBE_LIGHT =
                    BLOCKS.register("probe_light", () -> new LightBlock(null));
                public static void unrelatedNegativeControls(Helper helper, OtherRegistry OTHER) {
                    helper.BLOCKS.register("unrelated_fluid", () -> new LiquidBlock(null, null));
                    OTHER.register("unrelated_light", () -> new LightBlock(null));
                }
            }
        """.trimIndent() + "\n"

        val project = newProject("p8-native-forge-full-pipeline-parity")
        writeFile(project, "src/main/java/com/example/ProbeBlocks.java", nativeJava)
        val before = treeManifest(project)

        val provider = Forge1201ToNeo1211RulePackProvider()
        val route = requireNotNull(MigrationRoutes.get("forge-1.20.1-to-neoforge-1.21.1"))
        val ctx = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target))
        val dryRes = Pipeline(provider.create(ctx, PipelineOptions(offline = true), db), dryRun = true, migrationContext = ctx).run(project)
        assertEquals(before, treeManifest(project), "Full-pipeline dry-run must perform 0 writes on disk!")
        assertTrue(dryRes.passResults.all { it.errors.isEmpty() }, "${dryRes.passResults}")

        val applyRes = Pipeline(provider.create(ctx, PipelineOptions(offline = true), db), dryRun = false, migrationContext = ctx).run(project)
        assertTrue(applyRes.passResults.all { it.errors.isEmpty() }, "${applyRes.passResults}")

        val dryPassSummary = dryRes.passResults.map { Triple(it.passName, it.changes.mapNotNull { c -> c.ruleId }.sorted(), it.errors) }
        val applyPassSummary = applyRes.passResults.map { Triple(it.passName, it.changes.mapNotNull { c -> c.ruleId }.sorted(), it.errors) }
        assertEquals(dryPassSummary, applyPassSummary, "Full pipeline must have 100% ALL-PASS dry-run == apply parity on native Forge 1.20.1!")

        val resRuleIds = applyRes.passResults.first { it.passName == "Resource Migration" }.changes.mapNotNull { it.ruleId }.toSet()
        assertTrue("res-liquid-blockstate-level-variants" in resRuleIds, "$resRuleIds")
        assertTrue("res-liquid-block-model" in resRuleIds, "$resRuleIds")
        assertTrue("res-light-blockstate-level-variants" in resRuleIds, "$resRuleIds")

        assertTrue(project.resolve("src/main/resources/assets/probe/blockstates/probe_fluid.json").exists())
        assertTrue(project.resolve("src/main/resources/assets/probe/models/block/probe_fluid.json").exists())
        assertTrue(project.resolve("src/main/resources/assets/probe/blockstates/probe_light.json").exists())
        assertFalse(project.resolve("src/main/resources/assets/probe/blockstates/unrelated_fluid.json").exists(), "helper.BLOCKS.register must NOT match!")
        assertFalse(project.resolve("src/main/resources/assets/probe/blockstates/unrelated_light.json").exists(), "OTHER.register must NOT match!")

        // Existing custom complete liquid blockstate/model must NOT be overwritten!
        val keepProj = newProject("p8-native-forge-existing-resource-non-overwrite")
        writeFile(keepProj, "src/main/java/com/example/ProbeBlocks.java", nativeJava)
        val customModel = """{"textures":{"particle":"probe:block/custom_fluid_still"}}""" + "\n"
        val fullLevels = (0..15).joinToString(",") { "\"level=$it\":{\"model\":\"probe:block/custom_fluid\"}" }
        val customBlockstate = """{"variants":{$fullLevels}}""" + "\n"
        writeFile(keepProj, "src/main/resources/assets/probe/models/block/probe_fluid.json", customModel)
        writeFile(keepProj, "src/main/resources/assets/probe/blockstates/probe_fluid.json", customBlockstate)
        val keepApply = Pipeline(provider.create(ctx, PipelineOptions(offline = true), db), dryRun = false, migrationContext = ctx).run(keepProj)
        assertTrue(keepApply.passResults.all { it.errors.isEmpty() }, "${keepApply.passResults}")
        assertEquals(customModel, keepProj.resolve("src/main/resources/assets/probe/models/block/probe_fluid.json").readText())
        assertEquals(customBlockstate, keepProj.resolve("src/main/resources/assets/probe/blockstates/probe_fluid.json").readText())
    }
}
