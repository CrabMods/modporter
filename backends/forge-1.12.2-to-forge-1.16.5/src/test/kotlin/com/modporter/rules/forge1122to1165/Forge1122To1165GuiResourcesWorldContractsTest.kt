package com.modporter.rules.forge1122to1165

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Synthetic-SDK positive and negative contract suite covering all remaining 73 clean non-identity
 * top-level Wave 18 declarative rule contracts (22 GUI/client, 13 resources/audio,
 * and 38 core/init/block/entity/world/dispenser/network classes) on `forge-1.12.2-to-forge-1.16.5`.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles never interfere with Windows cleanup.
 */
class Forge1122To1165GuiResourcesWorldContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `class-renames table binds all 73 Wave 18 GUI, resources, audio, and core contracts as strictly 1-to-1 renames`() {
        val renames = Forge1122TypeAndMemberMap.fqnRenames
        val raw = requireNotNull(
            Forge1122TypeAndMemberMap::class.java.getResourceAsStream("/routes/forge1122to1165/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { line ->
                val cols = line.split('\t')
                cols[0] to cols[1]
            }
        val targets = rows.map { it.second }

        assertEquals(73, ALL_WAVE18_1122_PAIRS.size)
        for ((from, to) in ALL_WAVE18_1122_PAIRS) {
            assertEquals(to, renames[from], "Expected exact 1.12.2 -> 1.16.5 rename for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 73 Wave 18 GUI, resources, audio, and core contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave18-1122-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/w18").createDirectories()

        val groups = listOf(
            "GuiAndClientContracts" to GUI_CLIENT_PAIRS,
            "ResourcesAndAudioContracts" to RESOURCES_AUDIO_PAIRS,
            "WorldAndCoreContracts" to WORLD_CORE_PAIRS,
        )

        val generated = groups.map { (className, pairs) ->
            val file = pkg.resolve("$className.java")
            file.writeText(
                buildString {
                    appendLine("package com.example.w18;")
                    appendLine()
                    for ((from, _) in pairs) {
                        appendLine("import $from;")
                    }
                    appendLine()
                    appendLine("public class $className {")
                    pairs.forEachIndexed { idx, (from, _) ->
                        val simple = from.substringAfterLast('.')
                        appendLine("    public $simple ref$idx;")
                    }
                    appendLine("}")
                },
            )
            file to pairs
        }

        val pass = Forge1122To1165TypedApiPass(Forge1122SdkContext(syntheticSdkPair))
        val result = pass.apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))
        assertTrue(result.changes.isNotEmpty(), "Expected typed API rewrites for Wave 18 1.12.2 contracts")
        assertTrue(result.changes.all { it.ruleId in pass.registeredRuleIds }, result.changes.map { it.ruleId }.toString())

        for ((file, pairs) in generated) {
            val out = file.readText()
            pairs.forEachIndexed { idx, (from, to) ->
                assertTrue("import $to;" in out, "Missing rewritten import $to in ${file.fileName}")
                assertFalse("import $from;" in out, "Stale import remained $from in ${file.fileName}")
                val targetSimple = to.substringAfterLast('.')
                assertTrue(
                    "public $targetSimple ref$idx;" in out || "public $to ref$idx;" in out,
                    "Expected rewritten field type $targetSimple (or $to) for ref$idx in ${file.fileName}",
                )
            }
        }
    }

    @Test
    fun `leaves unrelated custom classes sharing Wave 18 1_12_2 simple names untouched`() {
        val modDir = temp.resolve("wave18-1122-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "EntityEntry",
            "MapColor",
            "ItemMonsterPlacer",
            "GameSettings",
            "IThreadListener",
            "INetHandlerPlayClient",
            "GuiMainMenu",
            "GuiInventory",
            "IResourceManager",
            "FileResourcePack",
            "PositionedSoundRecord",
            "PotionType",
            "BiomeColorHelper",
            "EntityTrackerEntry",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomWave18Symbols.java")
        val beforeUnrelated = buildString {
            appendLine("package com.example.use;")
            appendLine()
            for (name in customNames) {
                appendLine("import com.example.custom.$name;")
            }
            appendLine()
            appendLine("public class CustomWave18Symbols {")
            customNames.forEachIndexed { idx, name ->
                appendLine("    public $name local$idx;")
            }
            appendLine("}")
        }
        unrelatedFile.writeText(beforeUnrelated)

        val pass = Forge1122To1165TypedApiPass(Forge1122SdkContext(syntheticSdkPair))
        val result = pass.apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val out = unrelatedFile.readText()
        assertEquals(beforeUnrelated, out, "Unrelated custom classes must remain unchanged")
        assertFalse("net.minecraft." in out, out)
        assertFalse("net.minecraftforge." in out, out)
    }

    companion object {
        private val GUI_CLIENT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.client.settings.GameSettings" to "net.minecraft.client.GameSettings",
            "net.minecraft.client.gui.toasts.GuiToast" to "net.minecraft.client.gui.toasts.ToastGui",
            "net.minecraft.client.gui.Gui" to "net.minecraft.client.gui.AbstractGui",
            "net.minecraft.client.gui.GuiConfirmOpenLink" to "net.minecraft.client.gui.screen.ConfirmOpenLinkScreen",
            "net.minecraft.client.gui.inventory.GuiInventory" to "net.minecraft.client.gui.screen.inventory.InventoryScreen",
            "net.minecraft.client.multiplayer.PlayerControllerMP" to "net.minecraft.client.multiplayer.PlayerController",
            "net.minecraft.client.gui.GuiMainMenu" to "net.minecraft.client.gui.screen.MainMenuScreen",
            "net.minecraft.client.gui.GuiIngameMenu" to "net.minecraft.client.gui.screen.IngameMenuScreen",
            "net.minecraft.client.gui.GuiWorldSelection" to "net.minecraft.client.gui.screen.WorldSelectionScreen",
            "net.minecraft.client.gui.GuiDownloadTerrain" to "net.minecraft.client.gui.screen.DownloadTerrainScreen",
            "net.minecraft.client.multiplayer.GuiConnecting" to "net.minecraft.client.gui.screen.ConnectingScreen",
            "net.minecraft.client.gui.GuiYesNo" to "net.minecraft.client.gui.screen.ConfirmScreen",
            "net.minecraft.client.gui.recipebook.GuiRecipeBook" to "net.minecraft.client.gui.recipebook.RecipeBookGui",
            "net.minecraft.client.gui.inventory.GuiCrafting" to "net.minecraft.client.gui.screen.inventory.CraftingScreen",
            "net.minecraft.client.gui.GuiWinGame" to "net.minecraft.client.gui.screen.WinGameScreen",
            "net.minecraft.client.gui.GuiButtonImage" to "net.minecraft.client.gui.widget.button.ImageButton",
            "net.minecraft.client.gui.GuiLanguage" to "net.minecraft.client.gui.screen.LanguageScreen",
            "net.minecraft.client.gui.GuiMultiplayer" to "net.minecraft.client.gui.screen.MultiplayerScreen",
            "net.minecraft.client.gui.GuiOptions" to "net.minecraft.client.gui.screen.OptionsScreen",
            "net.minecraft.client.gui.GuiIngame" to "net.minecraft.client.gui.IngameGui",
            "net.minecraft.client.gui.BossInfoClient" to "net.minecraft.client.gui.ClientBossInfo",
            "net.minecraft.client.gui.GuiUtilRenderComponents" to "net.minecraft.client.gui.RenderComponentsUtil",
        )

        private val RESOURCES_AUDIO_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.client.resources.IResourcePack" to "net.minecraft.resources.IResourcePack",
            "net.minecraft.client.resources.AbstractResourcePack" to "net.minecraft.resources.ResourcePack",
            "net.minecraft.client.resources.SimpleReloadableResourceManager" to "net.minecraft.resources.SimpleReloadableResourceManager",
            "net.minecraft.client.resources.FallbackResourceManager" to "net.minecraft.resources.FallbackResourceManager",
            "net.minecraft.client.resources.IResourceManager" to "net.minecraft.resources.IResourceManager",
            "net.minecraft.client.resources.FileResourcePack" to "net.minecraft.resources.FilePack",
            "net.minecraft.client.resources.FolderResourcePack" to "net.minecraft.resources.FolderPack",
            "net.minecraft.client.resources.IResource" to "net.minecraft.resources.IResource",
            "net.minecraft.client.resources.IResourceManagerReloadListener" to "net.minecraft.resources.IResourceManagerReloadListener",
            "net.minecraft.client.resources.IReloadableResourceManager" to "net.minecraft.resources.IReloadableResourceManager",
            "net.minecraft.client.resources.data.IMetadataSectionSerializer" to "net.minecraft.resources.data.IMetadataSectionSerializer",
            "net.minecraft.client.audio.PositionedSoundRecord" to "net.minecraft.client.audio.SimpleSound",
            "net.minecraft.client.audio.MovingSound" to "net.minecraft.client.audio.TickableSound",
        )

        private val WORLD_CORE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraftforge.fml.common.registry.EntityEntry" to "net.minecraft.entity.EntityType",
            "net.minecraft.init.Bootstrap" to "net.minecraft.util.registry.Bootstrap",
            "net.minecraft.dispenser.IBehaviorDispenseItem" to "net.minecraft.dispenser.IDispenseItemBehavior",
            "net.minecraft.block.material.EnumPushReaction" to "net.minecraft.block.material.PushReaction",
            "net.minecraft.block.material.MapColor" to "net.minecraft.block.material.MaterialColor",
            "net.minecraft.block.state.BlockFaceShape" to "net.minecraft.util.BlockVoxelShape",
            "net.minecraft.item.ItemMonsterPlacer" to "net.minecraftforge.common.ForgeSpawnEggItem",
            "net.minecraft.util.EnumBlockRenderType" to "net.minecraft.block.BlockRenderType",
            "net.minecraft.util.EnumHandSide" to "net.minecraft.util.HandSide",
            "net.minecraft.util.ReportedException" to "net.minecraft.crash.ReportedException",
            "net.minecraft.util.EntityDamageSourceIndirect" to "net.minecraft.util.IndirectEntityDamageSource",
            "net.minecraft.util.math.Vec2f" to "net.minecraft.util.math.vector.Vector2f",
            "net.minecraft.entity.player.EnumPlayerModelParts" to "net.minecraft.entity.player.PlayerModelPart",
            "net.minecraft.stats.StatList" to "net.minecraft.stats.Stats",
            "net.minecraft.util.IThreadListener" to "net.minecraft.util.concurrent.ThreadTaskExecutor",
            "net.minecraft.network.datasync.DataSerializer" to "net.minecraft.network.datasync.IDataSerializer",
            "net.minecraft.util.EntitySelectors" to "net.minecraft.util.EntityPredicates",
            "net.minecraft.advancements.critereon.AbstractCriterionInstance" to "net.minecraft.advancements.criterion.CriterionInstance",
            "net.minecraft.entity.IEntityLivingData" to "net.minecraft.entity.ILivingEntityData",
            "net.minecraft.entity.passive.EntityFlying" to "net.minecraft.entity.passive.IFlyingAnimal",
            "net.minecraft.entity.EnumCreatureAttribute" to "net.minecraft.entity.CreatureAttribute",
            "net.minecraft.entity.EnumCreatureType" to "net.minecraft.entity.EntityClassification",
            "net.minecraft.network.play.INetHandlerPlayClient" to "net.minecraft.client.network.play.IClientPlayNetHandler",
            "net.minecraft.network.play.INetHandlerPlayServer" to "net.minecraft.network.play.IServerPlayNetHandler",
            "net.minecraft.potion.PotionType" to "net.minecraft.potion.Potion",
            "net.minecraft.init.SoundEvents" to "net.minecraft.util.SoundEvents",
            "net.minecraft.init.Biomes" to "net.minecraft.world.biome.Biomes",
            "net.minecraft.init.PotionTypes" to "net.minecraft.potion.Potions",
            "net.minecraft.init.Enchantments" to "net.minecraft.enchantment.Enchantments",
            "net.minecraft.block.state.pattern.BlockMatcher" to "net.minecraft.block.pattern.BlockMatcher",
            "net.minecraft.block.state.pattern.BlockStateMatcher" to "net.minecraft.block.pattern.BlockStateMatcher",
            "net.minecraft.block.state.pattern.BlockPattern" to "net.minecraft.block.pattern.BlockPattern",
            "net.minecraft.world.biome.BiomeColorHelper" to "net.minecraft.world.biome.BiomeColors",
            "net.minecraft.world.ColorizerGrass" to "net.minecraft.world.GrassColors",
            "net.minecraft.world.ColorizerFoliage" to "net.minecraft.world.FoliageColors",
            "net.minecraft.entity.EntityTrackerEntry" to "net.minecraft.world.TrackedEntity",
            "net.minecraft.util.MouseHelper" to "net.minecraft.client.MouseHelper",
            "net.minecraft.dispenser.BehaviorProjectileDispense" to "net.minecraft.dispenser.ProjectileDispenseBehavior",
        )

        private val ALL_WAVE18_1122_PAIRS: List<Pair<String, String>> =
            GUI_CLIENT_PAIRS + RESOURCES_AUDIO_PAIRS + WORLD_CORE_PAIRS

        private val sdkTempRoot: Path by lazy {
            Files.createTempDirectory("modporter-f1122-w18-contracts-sdk-").also { it.toFile().deleteOnExit() }
        }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("sdk").createDirectories()
            val srcSources = ALL_WAVE18_1122_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val dstSources = ALL_WAVE18_1122_PAIRS.associate { (_, to) ->
                val pkg = to.substringBeforeLast('.')
                val simple = to.substringAfterLast('.')
                to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }

            val srcJar = compileStubJar(dir.resolve("src-1.12.2"), dir.resolve("forge-1.12.2-w18.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.16.5"), dir.resolve("forge-1.16.5-w18.jar"), dstSources)
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.12.2-to-forge-1.16.5",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.12.2"),
                PlatformCoordinate("forge", "1.16.5"),
            )
            val ctx = MigrationEngine.context(plan, allowExperimental = true)
            requireNotNull(SdkPair.resolve(lock, ctx))
        }

        private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
            val classesDir = srcRoot.resolve("classes").createDirectories()
            val javaFiles = sources.map { (rel, body) ->
                val p = srcRoot.resolve("src/$rel")
                p.parent.createDirectories()
                p.writeText(body)
                p
            }
            val javac = ToolProvider.getSystemJavaCompiler()
            val fm = javac.getStandardFileManager(null, null, null)
            val ok = javac.getTask(
                null,
                fm,
                null,
                listOf("-d", classesDir.toString()),
                null,
                fm.getJavaFileObjectsFromPaths(javaFiles),
            ).call()
            fm.close()
            assertTrue(ok, "Synthetic Forge 1.12.2/1.16.5 Wave 18 SDK stub compilation failed for $outJar")
            JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                        jar.write(Files.readAllBytes(cls))
                        jar.closeEntry()
                    }
                }
            }
            return outJar
        }

        private fun sha256(path: Path): String =
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                .joinToString("") { "%02x".format(it) }
    }
}
