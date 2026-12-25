package com.modporter.rules.forge1182to1165

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.FieldInfo
import javassist.bytecode.MethodInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

class Forge1182ToForge1165Test {
    @TempDir
    lateinit var tempDir: Path

    private fun classBytes(
        fqn: String,
        superFqn: String = "java.lang.Object",
        isInterface: Boolean = false,
        fields: List<Pair<String, String>> = emptyList(),
        methods: List<Pair<String, String>> = emptyList(),
    ): ByteArray {
        val cf = ClassFile(isInterface, fqn, superFqn)
        cf.accessFlags = if (isInterface) {
            AccessFlag.PUBLIC or AccessFlag.INTERFACE or AccessFlag.ABSTRACT
        } else {
            AccessFlag.PUBLIC or AccessFlag.SUPER
        }
        val cp = cf.constPool
        for ((name, desc) in fields) {
            val fi = FieldInfo(cp, name, desc)
            fi.accessFlags = AccessFlag.PUBLIC
            cf.addField(fi)
        }
        for ((name, desc) in methods) {
            val mi = MethodInfo(cp, name, desc)
            mi.accessFlags = if (isInterface) AccessFlag.PUBLIC or AccessFlag.ABSTRACT else AccessFlag.PUBLIC
            cf.addMethod(mi)
        }
        val baos = java.io.ByteArrayOutputStream()
        DataOutputStream(baos).use { cf.write(it) }
        return baos.toByteArray()
    }

    private fun buildSyntheticJar(jarPath: Path, classes: List<Pair<String, ByteArray>>): Path {
        JarOutputStream(Files.newOutputStream(jarPath)).use { jos ->
            for ((cn, bytes) in classes) {
                jos.putNextEntry(JarEntry(cn.replace('.', '/') + ".class"))
                jos.write(bytes)
                jos.closeEntry()
            }
        }
        return jarPath
    }

    private fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(Files.readAllBytes(path))
        return HexFormat.of().formatHex(digest.digest())
    }

    private fun makeSdkPair(): SdkPair {
        val sdkDir = Files.createDirectories(tempDir.resolve("sdk-${System.nanoTime()}"))
        val movedSrc = buildSyntheticJar(
            sdkDir.resolve("source-1182.jar"),
            listOf(
                "net.minecraft.world.level.Level" to classBytes(
                    "net.minecraft.world.level.Level",
                    fields = listOf("isClientSide" to "Z"),
                ),
                "net.minecraft.core.Vec3i" to classBytes("net.minecraft.core.Vec3i"),
                "net.minecraft.core.BlockPos" to classBytes(
                    "net.minecraft.core.BlockPos",
                    superFqn = "net.minecraft.core.Vec3i",
                    methods = listOf("below" to "()Lnet/minecraft/core/BlockPos;"),
                ),
                "net.minecraft.world.level.block.entity.BlockEntity" to classBytes(
                    "net.minecraft.world.level.block.entity.BlockEntity",
                    methods = listOf("setRemoved" to "()V"),
                ),
                "net.minecraftforge.registries.RegistryObject" to classBytes("net.minecraftforge.registries.RegistryObject"),
                "net.minecraft.world.level.LevelHeightAccessor" to classBytes(
                    "net.minecraft.world.level.LevelHeightAccessor",
                    isInterface = true,
                    methods = listOf("getMinBuildHeight" to "()I"),
                ),
                "net.minecraft.world.level.BlockGetter" to classBytes("net.minecraft.world.level.BlockGetter", isInterface = true),
                "net.minecraft.world.level.pathfinder.BlockPathTypes" to classBytes("net.minecraft.world.level.pathfinder.BlockPathTypes"),
                "net.minecraft.world.level.pathfinder.FlyNodeEvaluator" to classBytes(
                    "net.minecraft.world.level.pathfinder.FlyNodeEvaluator",
                    methods = listOf(
                        "getBlockPathType" to "(Lnet/minecraft/world/level/BlockGetter;III)Lnet/minecraft/world/level/pathfinder/BlockPathTypes;",
                    ),
                ),
                "com.example.mod.CustomHelper" to classBytes(
                    "com.example.mod.CustomHelper",
                    methods = listOf("below" to "()V"),
                ),
            ),
        )
        val movedTgt = buildSyntheticJar(
            sdkDir.resolve("target-1165.jar"),
            listOf(
                "net.minecraft.world.World" to classBytes(
                    "net.minecraft.world.World",
                    fields = listOf("isRemote" to "Z"),
                ),
                "net.minecraft.util.math.BlockPos" to classBytes(
                    "net.minecraft.util.math.BlockPos",
                    methods = listOf("down" to "()Lnet/minecraft/util/math/BlockPos;"),
                ),
                "net.minecraft.tileentity.TileEntity" to classBytes(
                    "net.minecraft.tileentity.TileEntity",
                    methods = listOf("remove" to "()V"),
                ),
                "net.minecraftforge.fml.RegistryObject" to classBytes("net.minecraftforge.fml.RegistryObject"),
            ),
        )
        val lockFile = sdkDir.resolve("sdk.json")
        Files.writeString(
            lockFile,
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "forge-1.18.2-to-forge-1.16.5",
              "source": { "path": "source-1182.jar", "sha256": "${sha256(movedSrc)}" },
              "target": { "path": "target-1165.jar", "sha256": "${sha256(movedTgt)}" },
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent(),
        )
        val plan = MigrationRoutes.planner.plan(PlatformCoordinate("forge", "1.18.2"), PlatformCoordinate("forge", "1.16.5"))
        val ctx = MigrationEngine.context(plan, allowExperimental = true)
        return requireNotNull(SdkPair.resolve(lockFile, ctx))
    }

    @Test
    fun `gradle build, properties, wrapper, mods toml and mixin config backport to 1_16_5`() {
        val ctx = Forge1182BackportSdkContext(makeSdkPair())
        val pass = Forge1182ToForge1165GradleBuildPass(ctx)

        val fg6 = """
            plugins {
                id 'net.minecraftforge.gradle' version '[6.0,6.2)'
            }
            java.toolchain.languageVersion = JavaLanguageVersion.of(17)
            minecraft {
                mappings channel: 'official', version: '1.18.2'
                copyIdeResources = true
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.3.0'
            }
        """.trimIndent()
        val fg4 = pass.rewriteBuildGradle(fg6)
        assertTrue("ForgeGradle', version: '4.1.+'" in fg4, fg4)
        assertTrue("JavaLanguageVersion.of(8)" in fg4, fg4)
        assertTrue("mappings channel: 'snapshot', version: '20210309-1.16.5'" in fg4, fg4)
        assertTrue("net.minecraftforge:forge:1.16.5-36.2.42" in fg4, fg4)
        assertFalse("copyIdeResources" in fg4, fg4)

        val props = pass.rewriteProperties("minecraft_version=1.18.2\nforge_version=40.3.0\nmapping_channel=official\nmapping_version=1.18.2\n")
        assertTrue("minecraft_version=1.16.5" in props)
        assertTrue("forge_version=36.2.42" in props)
        assertTrue("mapping_channel=snapshot" in props)
        assertTrue("mapping_version=20210309-1.16.5" in props)

        val wrapper = pass.rewriteWrapperProperties("distributionUrl=https\\://services.gradle.org/distributions/gradle-8.8-bin.zip\ndistributionSha256Sum=abc\n")
        assertTrue("gradle-6.8.3-bin.zip" in wrapper)
        assertFalse("distributionSha256Sum" in wrapper)

        val toml = """
            loaderVersion="[40,)"
            [[dependencies.demo]]
                modId="forge"
                versionRange="[40,)"
            [[dependencies.demo]]
                modId="minecraft"
                versionRange="[1.18.2,1.19)"
        """.trimIndent()
        val tomlOut = pass.rewriteModsToml(toml)
        assertTrue("""loaderVersion="[36,)"""" in tomlOut, tomlOut)
        assertTrue("""versionRange="[36,)"""" in tomlOut, tomlOut)
        assertTrue("""versionRange="[1.16.5,1.17)"""" in tomlOut, tomlOut)

        val mixinOut = pass.rewriteMixinConfig("""{"compatibilityLevel": "JAVA_17"}""")
        assertEquals("""{"compatibilityLevel": "JAVA_8"}""", mixinOut)
    }

    @Test
    fun `pack mcmeta downgrades format and refuses future versions`() {
        val pass = Forge1182ToForge1165ResourcePass(Forge1182BackportSdkContext(makeSdkPair()))
        val (out, err) = pass.rewritePackMcmeta("""{"pack":{"description":"Demo","pack_format":8,"forge:data_pack_format":9}}""")
        assertNull(err)
        assertTrue(""""pack_format": 6""" in out, out)
        assertFalse("forge:data_pack_format" in out, out)

        val (_, futureErr) = pass.rewritePackMcmeta("""{"pack":{"description":"Future","pack_format":15}}""")
        assertNotNull(futureErr)
    }

    @Test
    fun `resource pass refuses 1_17_1_18 vanilla ids and negative world height`() {
        val project = tempDir.resolve("res-refuse")
        val dataDir = project.resolve("src/main/resources/data/demo/worldgen/noise_settings")
        Files.createDirectories(dataDir)
        Files.writeString(dataDir.resolve("overworld.json"), """{"min_y": -64, "block": "minecraft:deepslate"}""")
        val pass = Forge1182ToForge1165ResourcePass(Forge1182BackportSdkContext(makeSdkPair()))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "minecraft:deepslate" in it }, result.errors.toString())
        assertTrue(result.errors.any { "min_y=-64" in it }, result.errors.toString())
    }

    @Test
    fun `mappings exclude ambiguous and semantic classes and map unique entries`() {
        val mappings = Forge1182ToForge1165Mappings.INSTANCE
        assertEquals("net.minecraft.world.World", mappings.mapClassName("net.minecraft.world.level.Level"))
        assertEquals("net.minecraft.util.math.BlockPos", mappings.mapClassName("net.minecraft.core.BlockPos"))
        assertEquals("net.minecraftforge.fml.RegistryObject", mappings.mapClassName("net.minecraftforge.registries.RegistryObject"))

        assertNull(mappings.mapClassName("net.minecraft.client.gui.components.AbstractWidget"))
        assertNotNull(mappings.classExclusion("net.minecraft.client.gui.components.AbstractWidget"))
        assertNull(mappings.mapClassName("net.minecraft.server.packs.resources.ReloadableResourceManager"))
        assertNull(mappings.mapClassName("net.minecraft.world.level.block.entity.BlockEntityTicker"))
        assertNull(mappings.mapClassName("net.minecraft.tags.TagKey"))
    }

    @Test
    fun `typed ast pass migrates unique references and preserves unrelated symbols`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-ok")
        val javaDir = project.resolve("src/main/java/com/example/mod")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("ExampleMod.java")
        Files.writeString(
            file,
            """
            package com.example.mod;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraftforge.registries.RegistryObject;

            public class ExampleMod {
                public void use(Level level, BlockPos pos, BlockEntity be, CustomHelper helper) {
                    boolean client = level.isClientSide;
                    BlockPos below = pos.below();
                    be.setRemoved();
                    helper.below();
                    String msg = ${"\"\"\""}
                        hello
                        world${"\"\"\""};
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = Files.readString(file)
        assertTrue("import net.minecraft.util.math.BlockPos;" in out, out)
        assertTrue("import net.minecraft.world.World;" in out, out)
        assertTrue("import net.minecraft.tileentity.TileEntity;" in out, out)
        assertTrue("import net.minecraftforge.fml.RegistryObject;" in out, out)
        assertTrue("World level" in out, out)
        assertTrue("level.isRemote" in out, out)
        assertTrue("pos.down()" in out, out)
        assertTrue("be.remove()" in out, out)
        assertTrue("helper.below();" in out, "Unrelated symbol must remain untouched:\n$out")
        assertFalse("\"\"\"" in out, "Text block should be downleveled:\n$out")
    }

    @Test
    fun `typed ast pass refuses java 17 syntax, ambiguous mappings, and 1_17_1_18 features`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-refuse")
        val javaDir = project.resolve("src/main/java/com/example/refuse")
        Files.createDirectories(javaDir)
        Files.writeString(
            javaDir.resolve("RefusedMod.java"),
            """
            package com.example.refuse;

            import net.minecraft.client.gui.components.AbstractWidget;
            import net.minecraft.world.level.LevelHeightAccessor;
            import net.minecraft.world.level.block.entity.BlockEntityTicker;
            import net.minecraft.world.level.pathfinder.FlyNodeEvaluator;

            public sealed class RefusedMod permits RefusedSub {
                public record Pair(int x, int y) {}
                public int check(Object o, LevelHeightAccessor h, FlyNodeEvaluator eval) {
                    if (o instanceof String s) {
                        return switch (s.length()) {
                            case 1 -> 10;
                            default -> h.getMinBuildHeight();
                        };
                    }
                    eval.getBlockPathType(null, 0, 0, 0);
                    return 0;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "record" in it }, result.errors.toString())
        assertTrue(result.errors.any { "sealed" in it }, result.errors.toString())
        assertTrue(result.errors.any { "pattern-matching instanceof" in it }, result.errors.toString())
        assertTrue(result.errors.any { "switch expression" in it }, result.errors.toString())
        assertTrue(result.errors.any { "AbstractWidget" in it }, result.errors.toString())
        assertTrue(result.errors.any { "BlockEntityTicker" in it }, result.errors.toString())
        assertTrue(result.errors.any { "getMinBuildHeight" in it }, result.errors.toString())
        assertTrue(result.errors.any { "getBlockPathType" in it }, result.errors.toString())
    }

    @Test
    fun `validation pass catches stale 1_18_2 mojang imports`() {
        val project = tempDir.resolve("mod-stale")
        val javaDir = project.resolve("src/main/java/com/example/stale")
        Files.createDirectories(javaDir)
        Files.writeString(
            javaDir.resolve("Stale.java"),
            "package com.example.stale;\nimport net.minecraft.world.level.Level;\npublic class Stale {}\n",
        )
        val pass = Forge1182ToForge1165ValidationPass(Forge1182BackportSdkContext(makeSdkPair()))
        val result = pass.analyze(project)
        assertEquals(1, result.errors.size, result.errors.toString())
        assertTrue("net.minecraft.world.level.Level" in result.errors.first())
    }
}
