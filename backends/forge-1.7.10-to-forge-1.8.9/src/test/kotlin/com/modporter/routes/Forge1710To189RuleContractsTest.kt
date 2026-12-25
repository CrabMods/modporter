package com.modporter.routes

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.rules.legacy.Forge1710To189Directions
import com.modporter.rules.legacy.Forge1710To189FmlPass
import com.modporter.rules.legacy.Forge1710To189TypedApiPass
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Forge1710To189RuleContractsTest {
    companion object {
        // LegacyTypedEngine holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f1710-contracts-sdk-").also { it.toFile().deleteOnExit() }
    }

    @TempDir lateinit var temp: Path

    @Test fun `rewrites all reviewed vanilla and forge type contracts with paired synthetic SDK`() {
        val sdkPair = buildSdkPair(sdkTempRoot.resolve("sdk-match"))
        val modDir = temp.resolve("match-mod").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/contract").createDirectories()
        val sample = pkg.resolve("ContractTypes.java")
        sample.writeText(
            """
            package com.example.contract;

            import cpw.mods.fml.common.Mod;
            import net.minecraft.client.entity.EntityClientPlayerMP;
            import net.minecraft.client.gui.GuiPlayerInfo;
            import net.minecraft.command.IEntitySelector;
            import net.minecraft.inventory.SlotFurnace;
            import net.minecraft.server.gui.IUpdatePlayerListBox;
            import net.minecraftforge.common.util.ForgeDirection;

            @Mod(modid = "contractmod")
            public class ContractTypes {
                public EntityClientPlayerMP player;
                public GuiPlayerInfo info;
                public IEntitySelector filter;
                public SlotFurnace slot;
                public IUpdatePlayerListBox ticker;
                public ForgeDirection facing;
            }
            """.trimIndent(),
        )

        val result = Forge1710To189TypedApiPass(sdkPair).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val ported = sample.readText()
        assertTrue("EntityPlayerSP" in ported, ported)
        assertTrue("NetworkPlayerInfo" in ported, ported)
        assertTrue("Predicate" in ported, ported)
        assertTrue("SlotFurnaceOutput" in ported, ported)
        assertTrue("ITickable" in ported, ported)
        assertTrue("EnumFacing" in ported, ported)
        assertFalse("EntityClientPlayerMP" in ported, ported)
        assertFalse("GuiPlayerInfo" in ported, ported)
        assertFalse("IEntitySelector" in ported, ported)
        assertFalse("SlotFurnace " in ported, ported)
        assertFalse("IUpdatePlayerListBox" in ported, ported)
        assertFalse("ForgeDirection" in ported, ported)
    }

    @Test fun `leaves unrelated user symbols with identical simple names untouched`() {
        val sdkPair = buildSdkPair(sdkTempRoot.resolve("sdk-unrelated"))
        val modDir = temp.resolve("unrelated-mod").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        customPkg.resolve("ForgeDirection.java").writeText("package com.example.custom; public enum ForgeDirection { NORTH }")
        customPkg.resolve("SlotFurnace.java").writeText("package com.example.custom; public class SlotFurnace {}")
        customPkg.resolve("IUpdatePlayerListBox.java").writeText("package com.example.custom; public interface IUpdatePlayerListBox {}")
        customPkg.resolve("EntityClientPlayerMP.java").writeText("package com.example.custom; public class EntityClientPlayerMP {}")
        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val useFile = usePkg.resolve("UnrelatedUser.java")
        useFile.writeText(
            """
            package com.example.use;

            import com.example.custom.EntityClientPlayerMP;
            import com.example.custom.ForgeDirection;
            import com.example.custom.IUpdatePlayerListBox;
            import com.example.custom.SlotFurnace;
            import cpw.mods.fml.common.Mod;

            @Mod(modid = "unrelatedmod")
            public class UnrelatedUser {
                public ForgeDirection dir = ForgeDirection.NORTH;
                public SlotFurnace slot;
                public IUpdatePlayerListBox ticker;
                public EntityClientPlayerMP player;
            }
            """.trimIndent(),
        )

        val result = Forge1710To189TypedApiPass(sdkPair).apply(modDir)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val ported = useFile.readText()
        assertTrue("import com.example.custom.ForgeDirection;" in ported, ported)
        assertTrue("import com.example.custom.SlotFurnace;" in ported, ported)
        assertTrue("import com.example.custom.IUpdatePlayerListBox;" in ported, ported)
        assertTrue("import com.example.custom.EntityClientPlayerMP;" in ported, ported)
        assertFalse("EnumFacing" in ported, ported)
        assertFalse("SlotFurnaceOutput" in ported, ported)
        assertFalse("ITickable" in ported, ported)
        assertFalse("EntityPlayerSP" in ported, ported)
    }

    @Test fun `refuses missing SDK pair, unknown ForgeDirection constants, and unknown FML imports`() {
        val modDir = temp.resolve("refuse-mod").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/refuse").createDirectories()
        val fmlFile = pkg.resolve("BadFml.java")
        val fmlBefore = """
            package com.example.refuse;
            import cpw.mods.fml.common.DoesNotExistIn189;
            public class BadFml {}
        """.trimIndent()
        fmlFile.writeText(fmlBefore)

        val missingSdk = Forge1710To189TypedApiPass(null).apply(modDir)
        assertTrue(missingSdk.errors.isNotEmpty(), "Expected explicit error when SDK pair is missing")

        val badFml = Forge1710To189FmlPass().apply(modDir)
        assertTrue(badFml.errors.any { "DoesNotExistIn189" in it }, badFml.errors.toString())
        assertEquals(fmlBefore, fmlFile.readText())

        val unknownDir = "import net.minecraftforge.common.util.ForgeDirection; class X { Object d = ForgeDirection.UNKNOWN; }"
        val dirOut = Forge1710To189Directions.rewrite(unknownDir)
        assertTrue(dirOut.refused.isNotEmpty())
        assertEquals(unknownDir, dirOut.source)

        val noNamespaceMod = temp.resolve("no-namespace-mod").createDirectories()
        val noNsPkg = noNamespaceMod.resolve("src/main/java/com/example/nons").createDirectories()
        noNsPkg.resolve("NoModAnnotation.java").writeText(
            """
            package com.example.nons;
            import net.minecraft.inventory.SlotFurnace;
            public class NoModAnnotation { public SlotFurnace slot; }
            """.trimIndent(),
        )
        val noNsResult = Forge1710To189TypedApiPass(buildSdkPair(sdkTempRoot.resolve("sdk-nons"))).apply(noNamespaceMod)
        assertTrue(noNsResult.errors.any { "@Mod" in it }, noNsResult.errors.toString())
    }

    private fun buildSdkPair(dir: Path): SdkPair {
        dir.createDirectories()
        val srcJar = compileStubJar(
            dir.resolve("src-1.7.10"),
            dir.resolve("forge-1.7.10.jar"),
            mapOf(
                "cpw/mods/fml/common/Mod.java" to "package cpw.mods.fml.common; public @interface Mod { String modid(); }",
                "net/minecraft/client/entity/EntityClientPlayerMP.java" to "package net.minecraft.client.entity; public class EntityClientPlayerMP {}",
                "net/minecraft/client/gui/GuiPlayerInfo.java" to "package net.minecraft.client.gui; public class GuiPlayerInfo {}",
                "net/minecraft/command/IEntitySelector.java" to "package net.minecraft.command; public interface IEntitySelector {}",
                "net/minecraft/inventory/SlotFurnace.java" to "package net.minecraft.inventory; public class SlotFurnace {}",
                "net/minecraft/server/gui/IUpdatePlayerListBox.java" to "package net.minecraft.server.gui; public interface IUpdatePlayerListBox {}",
                "net/minecraftforge/common/util/ForgeDirection.java" to "package net.minecraftforge.common.util; public enum ForgeDirection { DOWN, UP, NORTH, SOUTH, WEST, EAST, UNKNOWN }",
            ),
        )
        val dstJar = compileStubJar(
            dir.resolve("dst-1.8.9"),
            dir.resolve("forge-1.8.9.jar"),
            mapOf(
                "net/minecraftforge/fml/common/Mod.java" to "package net.minecraftforge.fml.common; public @interface Mod { String modid(); }",
                "net/minecraft/client/entity/EntityPlayerSP.java" to "package net.minecraft.client.entity; public class EntityPlayerSP {}",
                "net/minecraft/client/network/NetworkPlayerInfo.java" to "package net.minecraft.client.network; public class NetworkPlayerInfo {}",
                "com/google/common/base/Predicate.java" to "package com.google.common.base; public interface Predicate<T> {}",
                "net/minecraft/inventory/SlotFurnaceOutput.java" to "package net.minecraft.inventory; public class SlotFurnaceOutput {}",
                "net/minecraft/util/ITickable.java" to "package net.minecraft.util; public interface ITickable {}",
                "net/minecraft/util/EnumFacing.java" to "package net.minecraft.util; public enum EnumFacing { DOWN, UP, NORTH, SOUTH, WEST, EAST }",
            ),
        )
        val lock = dir.resolve("sdk.json")
        lock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.7.10-to-forge-1.8.9",
              "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
              "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.7.10"), PlatformCoordinate("forge", "1.8.9"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        return requireNotNull(SdkPair.resolve(lock, ctx))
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
        val ok = javac.getTask(null, fm, null, listOf("-d", classesDir.toString()), null, fm.getJavaFileObjectsFromPaths(javaFiles)).call()
        fm.close()
        assertTrue(ok, "Synthetic SDK stub compilation failed for $outJar")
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
