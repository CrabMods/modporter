package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedDoorReadsPassTest {
    @TempDir lateinit var temp: Path
    private val profile = ForgeTypedDoorReads.profile
    private fun manifest(): Path {
        val manifest = System.getenv("MODPORTER_FORGE189_DOOR_READS_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return Path.of(requireNotNull(manifest))
    }
    private fun rule(path: Path = manifest()) = ForgeTypedPartialMathCohortPass(path, doorReads = true)
    private fun java(root: Path, name: String, text: String): Path {
        val dir = Files.createDirectories(root.resolve("src/main/java"))
        return Files.writeString(dir.resolve("$name.java"), text)
    }

    @Test fun explicitSelectionReplacesOnlyInheritedLexicalRules() {
        val route = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
            listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL)
        val context = MigrationContext(route, PlatformProfiles.get(route.source), PlatformProfiles.get(route.target),
            allowExperimental = true)
        val provider = Forge189ToForge1122RulePackProvider()
        assertTrue(profile in provider.routeRuleInputProfiles)
        fun select(name: String) = provider.create(context, PipelineOptions(
            routeRuleInputs = temp.resolve("manifest"), validatedRouteRuleInputProfile = name))
        val previous = select(ForgeTypedPartialMathCohortPass.armorIndexProfile)
        val selected = select(profile)
        assertEquals(setOf(profile), selected.first().registeredRuleIds)
        assertEquals(setOf(ForgeTypedPartialMathCohortPass.armorIndexProfile), previous.first().registeredRuleIds)
        assertEquals(previous.drop(1).map { it.javaClass }, selected.drop(1).map { it.javaClass })
        assertTrue(selected.any { it is ForgeWorldProviderDimensionPass })
        assertTrue(selected.none { it is ForgeMathHelperSignaturePass || it is ForgeBlocksStaticFieldPass ||
            it is ForgeItemsStaticFieldPass || it is ForgeEntityWorldFieldPass })
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
    }

    private val doors = listOf(
        "acacia_door" to "ACACIA_DOOR", "birch_door" to "BIRCH_DOOR", "dark_oak_door" to "DARK_OAK_DOOR",
        "iron_door" to "IRON_DOOR", "jungle_door" to "JUNGLE_DOOR", "oak_door" to "OAK_DOOR",
        "spruce_door" to "SPRUCE_DOOR"
    )
    private val imports = "import net.minecraft.block.Block;\r\nimport net.minecraft.block.BlockDoor;\r\n" +
        "import net.minecraft.init.Blocks;\r\nimport java.util.Map;\r\nimport java.util.HashMap;\r\n"
    private val methods = "static int pick(Block v) {return 1;} static int pick(BlockDoor v) {return 2;}"

    @Test fun allSevenKeepTheirOldStaticTypeAtNestedConsumers() {
        val pass = rule()
        val root = Files.createDirectory(temp.resolve("tree"))
        fun code(target: Boolean): String = imports + "class Use {\r\n" +
            "static final Map<Block, Integer> table = new HashMap<>();\r\nstatic {\r\n" +
            doors.joinToString("\r\n") { (old, new) ->
                fun read(prefix: String) = if (target) "((net.minecraft.block.Block) $prefix.$new)" else "$prefix.$old"
                "table.put(" + read("Blocks") + ", Overloads.pick(" + read("net.minecraft.init.Blocks") + "));"
            } + "\r\n}\r\n}\r\n"
        val file = java(root, "Use", code(false))
        val other = java(root, "Overloads", imports + "class Overloads {$methods}")
        val local = java(root, "Local", "class Local {static class Blocks {static int oak_door;} int x=Blocks.oak_door;}")
        val unchanged = listOf(other, local).associateWith { Files.readString(it) }
        val plan = pass.analyze(root)
        assertEquals(List(14) { profile }, plan.acceptedMatches, plan.toString())
        assertEquals(code(false), Files.readString(file))
        val applied = pass.apply(root)
        assertEquals(List(14) { profile }, applied.acceptedMatches, applied.toString())
        assertEquals(1, applied.changeCount)
        assertTrue(applied.errors.isEmpty() && applied.refusals.isEmpty() && applied.fallbacks.isEmpty())
        assertEquals(code(true), Files.readString(file))
        unchanged.forEach { (path, original) -> assertEquals(original, Files.readString(path)) }
        val again = pass.apply(root)
        assertTrue(again.errors.isEmpty() && again.refusals.isEmpty() && again.changes.isEmpty())
    }

    @Test fun registrySideChannelsAndOpenConsumersVetoOtherFiles() {
        val pass = rule()
        val samples = listOf(
            "static void swap(String name, Block b) {} static {swap(\"oak_door\", Blocks.oak_door);}",
            "static native int f(Block b); int n=f(Blocks.iron_door);",
            "int f(Block b){return 1;} int n=f(Blocks.dark_oak_door);",
            "static int f(Block... b){return 1;} int n=f(Blocks.acacia_door);",
            "static <T extends Block> int f(T b){return 1;} int n=f(Blocks.birch_door);",
            "static Map<Object, Integer> data=new HashMap<>(); static {data.put(Blocks.jungle_door, 1);}",
            "Blocks receiver(){return null;} int n=pick(receiver().spruce_door);",
            "int n=pick(Blocks./*keep*/oak_door);",
            "Object state(){return Blocks.iron_door.getStateFromMeta(0);}",
            "Object v=Blocks.oak_door;"
        )
        samples.forEachIndexed { i, example ->
            val root = Files.createDirectory(temp.resolve("bad$i"))
            val a = java(root, "Good", imports + "class Good {Object b=Blocks.bedrock;}")
            val b = java(root, "Bad", imports + "class Bad {$methods $example}")
            val before = listOf(a, b).associateWith { Files.readString(it) }
            val result = pass.apply(root)
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty())
            assertEquals(1, result.refusals.size, result.toString())
            before.forEach { (file, text) -> assertEquals(text, Files.readString(file)) }
        }
    }

    @Test fun onlyThePinnedProjectDeclarationIsVisible() {
        val base = Files.readString(manifest()).trimEnd()
        val root = Files.createDirectory(temp.resolve("source"))
        // Real independent Java project classes, neither game APIs nor part of the SDK.
        val ext = Files.createDirectory(temp.resolve("external"))
        val provider = Files.writeString(ext.resolve("Reporter.java"), "package local.lib; " +
            "public final class Reporter {public static final java.io.PrintStream out=System.out;}")
        val extra = Files.writeString(ext.resolve("Adjacent.java"), "package local.lib; public class Adjacent {}")
        val javac = requireNotNull(ToolProvider.getSystemJavaCompiler())
        assertEquals(0, javac.run(null, null, null, "--release", "8", "-proc:none", "-d", ext.toString(),
            provider.toString(), extra.toString()))
        val jar = ext.resolve("library.jar")
        JarOutputStream(Files.newOutputStream(jar)).use { stream ->
            for (name in listOf("Reporter", "Adjacent")) {
                val path = "local/lib/$name.class"
                stream.putNextEntry(JarEntry(path))
                stream.write(Files.readAllBytes(ext.resolve(path)))
                stream.closeEntry()
            }
        }
        fun sha(path: Path) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path)))
        val binary = sha(ext.resolve("local/lib/Reporter.class"))
        val archive = sha(jar)
        val document = "$base\nforge189-external-project-declaration-v1\n$jar\n$archive\nlocal.lib.Reporter\n$binary\n"
        val path = ext.resolve("profile.txt")
        val original = "package local.app;\n" + imports + "import local.lib.Reporter;\n" +
            "class Use {$methods static {Reporter.out.println(1); pick(Blocks.iron_door);}}"
        val file = java(root, "Use", original)
        for (bad in listOf(document.replace(binary, "0".repeat(64)), document.replace("local.lib.Reporter", "net.minecraft.init.Blocks"),
            document.replace("local.lib.Reporter", "local.lib.Missing"), document.replace(archive, "0".repeat(64)))) {
            val rejected = rule(Files.writeString(path, bad)).apply(root)
            assertTrue(rejected.errors.isNotEmpty() && rejected.changes.isEmpty())
            assertEquals(original, Files.readString(file))
        }
        val pass = rule(Files.writeString(path, document))
        val referencesHiddenClass = original.replace("class Use {", "class Use {local.lib.Adjacent other;")
        Files.writeString(file, referencesHiddenClass)
        val hidden = pass.apply(root)
        assertTrue(hidden.errors.isNotEmpty() && hidden.changes.isEmpty())
        assertEquals(referencesHiddenClass, Files.readString(file))
        Files.writeString(file, original)
        val accepted = pass.apply(root)
        assertEquals(listOf(profile), accepted.acceptedMatches, accepted.toString())
        assertEquals(original.replace("Blocks.iron_door", "((net.minecraft.block.Block) Blocks.IRON_DOOR)"),
            Files.readString(file))
    }
}
