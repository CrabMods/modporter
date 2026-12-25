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
                    fields = listOf("level" to "Lnet/minecraft/world/level/Level;"),
                    methods = listOf(
                        "setRemoved" to "()V",
                        "setChanged" to "()V",
                        "saveAdditional" to "(Lnet/minecraft/nbt/CompoundTag;)V",
                        "load" to "(Lnet/minecraft/nbt/CompoundTag;)V",
                    ),
                ),
                "net.minecraft.world.level.block.entity.BlockEntityType" to classBytes("net.minecraft.world.level.block.entity.BlockEntityType"),
                "net.minecraft.world.level.block.EntityBlock" to classBytes("net.minecraft.world.level.block.EntityBlock", isInterface = true),
                "net.minecraft.world.level.block.Block" to classBytes(
                    "net.minecraft.world.level.block.Block",
                    fields = listOf("UPDATE_ALL" to "I"),
                ),
                "net.minecraft.world.level.block.state.BlockState" to classBytes("net.minecraft.world.level.block.state.BlockState"),
                "net.minecraft.world.level.block.state.BlockBehaviour" to classBytes("net.minecraft.world.level.block.state.BlockBehaviour"),
                "net.minecraft.world.level.block.state.BlockBehaviour\$StatePredicate" to classBytes("net.minecraft.world.level.block.state.BlockBehaviour\$StatePredicate", isInterface = true),
                "net.minecraft.nbt.CompoundTag" to classBytes("net.minecraft.nbt.CompoundTag"),
                "net.minecraft.nbt.Tag" to classBytes(
                    "net.minecraft.nbt.Tag",
                    isInterface = true,
                    fields = listOf("TAG_COMPOUND" to "B"),
                ),
                "net.minecraft.Util" to classBytes("net.minecraft.Util", fields = listOf("NIL_UUID" to "Ljava/util/UUID;")),
                "net.minecraft.world.entity.Entity" to classBytes(
                    "net.minecraft.world.entity.Entity",
                    methods = listOf(
                        "getLevel" to "()Lnet/minecraft/world/level/Level;",
                        "discard" to "()V",
                    ),
                ),
                "net.minecraft.world.entity.player.Player" to classBytes(
                    "net.minecraft.world.entity.player.Player",
                    superFqn = "net.minecraft.world.entity.Entity",
                    methods = listOf(
                        "getReachDistance" to "()D",
                        "getAttackRange" to "()D",
                    ),
                ),
                "net.minecraft.client.renderer.entity.EntityRenderer" to classBytes("net.minecraft.client.renderer.entity.EntityRenderer"),
                "net.minecraftforge.fml.InterModComms\$IMCMessage" to classBytes(
                    "net.minecraftforge.fml.InterModComms\$IMCMessage",
                    methods = listOf("messageSupplier" to "()Ljava/util/function/Supplier;"),
                ),
                "net.minecraft.server.level.ServerPlayer" to classBytes(
                    "net.minecraft.server.level.ServerPlayer",
                    superFqn = "net.minecraft.world.entity.Entity",
                    methods = listOf("getLevel" to "()Lnet/minecraft/server/level/ServerLevel;"),
                ),
                "net.minecraft.server.level.ServerLevel" to classBytes("net.minecraft.server.level.ServerLevel"),
                "com.mojang.blaze3d.systems.RenderSystem" to classBytes(
                    "com.mojang.blaze3d.systems.RenderSystem",
                    methods = listOf(
                        "setShaderColor" to "(FFFF)V",
                        "setShaderTexture" to "(ILnet/minecraft/resources/ResourceLocation;)V",
                    ),
                ),
                "net.minecraft.resources.ResourceLocation" to classBytes("net.minecraft.resources.ResourceLocation"),
                "net.minecraft.data.recipes.ShapedRecipeBuilder" to classBytes(
                    "net.minecraft.data.recipes.ShapedRecipeBuilder",
                    methods = listOf("save" to "(Ljava/util/function/Consumer;Lnet/minecraft/resources/ResourceLocation;)V"),
                ),
                "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket" to classBytes(
                    "net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket",
                    methods = listOf("create" to "(Lnet/minecraft/world/level/block/entity/BlockEntity;)Lnet/minecraft/network/protocol/game/ClientboundBlockEntityDataPacket;"),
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
                    fields = listOf("world" to "Lnet/minecraft/world/World;"),
                    methods = listOf(
                        "remove" to "()V",
                        "markDirty" to "()V",
                        "write" to "(Lnet/minecraft/nbt/CompoundNBT;)Lnet/minecraft/nbt/CompoundNBT;",
                        "read" to "(Lnet/minecraft/block/BlockState;Lnet/minecraft/nbt/CompoundNBT;)V",
                    ),
                ),
                "net.minecraft.tileentity.TileEntityType" to classBytes("net.minecraft.tileentity.TileEntityType"),
                "net.minecraft.block.ITileEntityProvider" to classBytes("net.minecraft.block.ITileEntityProvider", isInterface = true),
                "net.minecraft.block.Block" to classBytes("net.minecraft.block.Block"),
                "net.minecraft.block.BlockState" to classBytes("net.minecraft.block.BlockState"),
                "net.minecraft.block.AbstractBlock" to classBytes("net.minecraft.block.AbstractBlock"),
                "net.minecraft.block.AbstractBlock\$IPositionPredicate" to classBytes("net.minecraft.block.AbstractBlock\$IPositionPredicate", isInterface = true),
                "net.minecraft.world.IBlockReader" to classBytes("net.minecraft.world.IBlockReader", isInterface = true),
                "net.minecraft.nbt.CompoundNBT" to classBytes("net.minecraft.nbt.CompoundNBT"),
                "net.minecraft.util.Util" to classBytes("net.minecraft.util.Util", fields = listOf("DUMMY_UUID" to "Ljava/util/UUID;")),
                "net.minecraft.entity.Entity" to classBytes(
                    "net.minecraft.entity.Entity",
                    methods = listOf(
                        "getEntityWorld" to "()Lnet/minecraft/world/World;",
                        "remove" to "()V",
                    ),
                ),
                "net.minecraft.entity.LivingEntity" to classBytes(
                    "net.minecraft.entity.LivingEntity",
                    superFqn = "net.minecraft.entity.Entity",
                    methods = listOf("getAttributeValue" to "(Ljava/lang/Object;)D"),
                ),
                "net.minecraft.entity.player.PlayerEntity" to classBytes(
                    "net.minecraft.entity.player.PlayerEntity",
                    superFqn = "net.minecraft.entity.LivingEntity",
                ),
                "net.minecraft.client.renderer.entity.EntityRenderer" to classBytes("net.minecraft.client.renderer.entity.EntityRenderer"),
                "net.minecraft.client.renderer.entity.EntityRendererManager" to classBytes("net.minecraft.client.renderer.entity.EntityRendererManager"),
                "net.minecraftforge.common.ForgeMod" to classBytes(
                    "net.minecraftforge.common.ForgeMod",
                    fields = listOf("REACH_DISTANCE" to "Ljava/lang/Object;"),
                ),
                "net.minecraftforge.fml.ExtensionPoint" to classBytes(
                    "net.minecraftforge.fml.ExtensionPoint",
                    fields = listOf("DISPLAYTEST" to "Ljava/lang/Object;"),
                ),
                "net.minecraftforge.fml.InterModComms\$IMCMessage" to classBytes(
                    "net.minecraftforge.fml.InterModComms\$IMCMessage",
                    methods = listOf("getMessageSupplier" to "()Ljava/util/function/Supplier;"),
                ),
                "net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent" to classBytes("net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent"),
                "net.minecraftforge.fml.client.registry.RenderingRegistry" to classBytes("net.minecraftforge.fml.client.registry.RenderingRegistry"),
                "net.minecraftforge.fml.client.registry.ClientRegistry" to classBytes("net.minecraftforge.fml.client.registry.ClientRegistry"),
                "net.minecraft.entity.player.ServerPlayerEntity" to classBytes(
                    "net.minecraft.entity.player.ServerPlayerEntity",
                    superFqn = "net.minecraft.entity.Entity",
                    methods = listOf("getServerWorld" to "()Lnet/minecraft/world/server/ServerWorld;"),
                ),
                "net.minecraft.world.server.ServerWorld" to classBytes("net.minecraft.world.server.ServerWorld"),
                "com.mojang.blaze3d.systems.RenderSystem" to classBytes(
                    "com.mojang.blaze3d.systems.RenderSystem",
                    methods = listOf("color4f" to "(FFFF)V"),
                ),
                "net.minecraft.client.renderer.texture.TextureManager" to classBytes(
                    "net.minecraft.client.renderer.texture.TextureManager",
                    methods = listOf("bindTexture" to "(Lnet/minecraft/util/ResourceLocation;)V"),
                ),
                "net.minecraft.util.ResourceLocation" to classBytes("net.minecraft.util.ResourceLocation"),
                "net.minecraft.data.ShapedRecipeBuilder" to classBytes(
                    "net.minecraft.data.ShapedRecipeBuilder",
                    methods = listOf("build" to "(Ljava/util/function/Consumer;Lnet/minecraft/util/ResourceLocation;)V"),
                ),
                "net.minecraft.network.play.server.SUpdateTileEntityPacket" to classBytes("net.minecraft.network.play.server.SUpdateTileEntityPacket"),
                "net.minecraftforge.common.util.Constants\$BlockFlags" to classBytes(
                    "net.minecraftforge.common.util.Constants\$BlockFlags",
                    fields = listOf("DEFAULT" to "I"),
                ),
                "net.minecraftforge.common.util.Constants\$NBT" to classBytes(
                    "net.minecraftforge.common.util.Constants\$NBT",
                    fields = listOf("TAG_COMPOUND" to "I"),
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
                id 'net.minecraftforge.gradle' version '5.1.+'
                id 'org.parchmentmc.librarian.forgegradle' version '1.+'
            }
            java.toolchain.languageVersion = JavaLanguageVersion.of(17)
            minecraft {
                mappings channel: 'parchment', version: '2022.08.07-1.18.2'
            }
            dependencies {
                minecraft 'net.minecraftforge:forge:1.18.2-40.3.0'
            }
            tasks.withType(JavaCompile).configureEach {
                options.release = 17
            }
        """.trimIndent()
        val fgTarget = pass.rewriteBuildGradle(fg6)
        assertTrue("id 'net.minecraftforge.gradle' version '[6.0,6.2)'" in fgTarget, fgTarget)
        assertFalse("parchmentmc" in fgTarget, fgTarget)
        assertFalse("options.release" in fgTarget, fgTarget)
        assertTrue("JavaLanguageVersion.of(8)" in fgTarget, fgTarget)
        assertTrue("mappings channel: 'snapshot', version: '20210309-1.16.5'" in fgTarget, fgTarget)
        assertTrue("net.minecraftforge:forge:1.16.5-36.2.42" in fgTarget, fgTarget)

        val props = pass.rewriteProperties("minecraft_version=1.18.2\nmod_minecraft_version=1.18.2\nmod_loader_version=[40,)\nmod_forge_version=[40.0.1,)\nforge_version=40.3.0\nmapping_channel=official\nmapping_version=1.18.2\n")
        assertTrue("minecraft_version=1.16.5" in props)
        assertTrue("mod_minecraft_version=1.16.5" in props, props)
        assertTrue("mod_loader_version=[36,)" in props, props)
        assertTrue("mod_forge_version=[36,)" in props, props)
        assertTrue("forge_version=36.2.42" in props)
        assertTrue("mapping_channel=snapshot" in props)
        assertTrue("mapping_version=20210309-1.16.5" in props)

        val legacyJarTask = pass.rewriteBuildGradle("task deobfJar(type: Jar) {\n    classifier 'deobf'\n}\nshadowJar {\n    classifier \"\"\n}\n")
        assertTrue("archiveClassifier = 'deobf'" in legacyJarTask, legacyJarTask)
        assertTrue("archiveClassifier = \"\"" in legacyJarTask, legacyJarTask)

        val wrapper = pass.rewriteWrapperProperties("distributionUrl=https\\://services.gradle.org/distributions/gradle-7.4.2-bin.zip\n")
        assertTrue("gradle-8.8-bin.zip" in wrapper, wrapper)
        assertTrue("distributionSha256Sum=${Forge1182ToForge1165GradleBuildPass.TARGET_GRADLE_SHA256}" in wrapper, wrapper)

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
    fun `typed ast pass refuses non-lossless java 17 syntax, ambiguous mappings, and 1_17_1_18 features`() {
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
                public record CompactPair(int x, int y) {
                    public CompactPair {
                        if (x < 0) throw new IllegalArgumentException();
                    }
                }
                public int check(Object o, LevelHeightAccessor h, FlyNodeEvaluator eval) {
                    boolean b = (o instanceof String s) || o == null;
                    int val = 1 + switch (o.hashCode()) {
                        case 1 -> 10;
                        default -> h.getMinBuildHeight();
                    };
                    eval.getBlockPathType(null, 0, 0, 0);
                    return b ? val : 0;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "compact constructor" in it }, result.errors.toString())
        assertTrue(result.errors.any { "sealed" in it }, result.errors.toString())
        assertTrue(result.errors.any { "pattern-matching instanceof" in it }, result.errors.toString())
        assertTrue(result.errors.any { "switch expression" in it }, result.errors.toString())
        assertTrue(result.errors.any { "AbstractWidget" in it }, result.errors.toString())
        assertTrue(result.errors.any { "BlockEntityTicker" in it }, result.errors.toString())
        assertTrue(result.errors.any { "getMinBuildHeight" in it }, result.errors.toString())
        assertTrue(result.errors.any { "getBlockPathType" in it }, result.errors.toString())
    }

    @Test
    fun `java 8 downleveler handles clean records, pattern instanceof, switches, foreach var, srg-only methods, serverplayer and rendersystem`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-java8-dl")
        val javaDir = project.resolve("src/main/java/com/example/dl")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("PacketRecord.java")
        Files.writeString(
            file,
            """
            package com.example.dl;

            import com.mojang.blaze3d.systems.RenderSystem;
            import java.util.List;
            import net.minecraft.core.BlockPos;
            import net.minecraft.data.recipes.ShapedRecipeBuilder;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.server.level.ServerPlayer;

            public record PacketRecord(boolean flag, BlockPos pos) {
                private static Object fetch() { return null; }

                public static int demo(ServerPlayer player, Object x, List<BlockPos> list, ShapedRecipeBuilder b, ResourceLocation id) {
                    ServerLevel srv = player.getLevel();
                    b.save(null, id);
                    RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                    RenderSystem.setShaderTexture(0, id);
                    for (var p : list) {
                        BlockPos below = p.below();
                        if (below == null) continue;
                    }
                    if (x instanceof String s && !s.isEmpty()) {
                        int k = s.length();
                        switch (k) {
                            case 1, 2 -> k += 1;
                            default -> k = 0;
                        }
                    }
                    if (fetch() instanceof BlockPos bp) {
                        BlockPos d = bp.below();
                        if (d == null) return 0;
                    }
                    if (!(x instanceof String guardStr)) {
                        return -1;
                    }
                    return switch (guardStr.length()) {
                        case 1 -> 10;
                        default -> srv != null ? 20 : 30;
                    };
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = Files.readString(file)
        assertTrue("public final class PacketRecord" in out, out)
        assertTrue("private final boolean flag;" in out, out)
        assertTrue("private final BlockPos pos;" in out, out)
        assertTrue("public PacketRecord(boolean flag, BlockPos pos)" in out, out)
        assertTrue("public BlockPos pos()" in out, out)
        assertTrue("ServerWorld srv = player.getServerWorld();" in out, out)
        assertTrue("b.build(null, id);" in out, out)
        assertTrue("RenderSystem.color4f(1.0F, 1.0F, 1.0F, 1.0F);" in out, out)
        assertTrue("Minecraft.getInstance().getTextureManager().bindTexture(id);" in out, out)
        assertTrue("for (BlockPos p : list)" in out, out)
        assertTrue("final Object __mpInst0 = fetch();" in out, out)
        assertTrue("if (__mpInst0 instanceof BlockPos)" in out, out)
        assertTrue("BlockPos bp = (BlockPos) __mpInst0;" in out, out)
        assertTrue("String guardStr = (String) x;" in out, out)
        assertTrue("case 1:" in out && "case 2:" in out, out)
        assertTrue("return 10;" in out, out)
        assertFalse("record PacketRecord" in out, out)
        assertFalse("->" in out, out)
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

    @Test
    fun `semantic backport handles block entities, overrides, inherited members, logging, constants, nested types and java8 stdlib`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-semantic")
        val javaDir = project.resolve("src/main/java/com/example/sem")
        Files.createDirectories(javaDir)

        val beFile = javaDir.resolve("DemoBlockEntity.java")
        Files.writeString(
            beFile,
            """
            package com.example.sem;

            import com.mojang.logging.LogUtils;
            import java.nio.file.Path;
            import java.util.List;
            import java.util.Optional;
            import java.util.function.Function;
            import java.util.stream.Stream;
            import net.minecraft.Util;
            import net.minecraft.core.BlockPos;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.nbt.Tag;
            import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            import net.minecraft.world.level.block.state.BlockState;
            import org.slf4j.Logger;

            public class DemoBlockEntity extends BlockEntity {
                private static final Logger LOGGER = LogUtils.getLogger();

                public DemoBlockEntity(BlockPos pos, BlockState state) {
                    super(null, pos, state);
                }

                @Override
                public void setRemoved() {
                    super.setRemoved();
                    if (level != null && level.isClientSide) {
                        setChanged();
                    }
                }

                @Override
                protected void saveAdditional(CompoundTag tag) {
                    super.saveAdditional(tag);
                }

                @Override
                public void load(CompoundTag tag) {
                    super.load(tag);
                }

                public ClientboundBlockEntityDataPacket makePacket() {
                    return ClientboundBlockEntityDataPacket.create(this);
                }

                public Object helpers(Entity entity, BlockBehaviour.StatePredicate pred, String txt, Optional<String> opt, Stream<String> s) {
                    int flags = Block.UPDATE_ALL;
                    int nbt = Tag.TAG_COMPOUND;
                    Object u = Util.NIL_UUID;
                    Object w = entity.getLevel();
                    Function<BlockPos, BlockPos> fn = BlockPos::below;
                    boolean empty = txt.isBlank() || opt.isEmpty();
                    List<String> items = List.of("a", "b");
                    List<String> collected = s.toList();
                    Path p = Path.of("demo");
                    return empty ? items : (collected != null ? fn : (p != null ? pred : (flags + nbt + u.hashCode() + w.hashCode())));
                }
            }
            """.trimIndent(),
        )

        val blockFile = javaDir.resolve("DemoEntityBlock.java")
        Files.writeString(
            blockFile,
            """
            package com.example.sem;

            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.EntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class DemoEntityBlock extends Block implements EntityBlock {
                @Override
                public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
                    return new DemoBlockEntity(pos, state);
                }
            }
            """.trimIndent(),
        )

        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")

        val beOut = Files.readString(beFile)
        assertTrue("import org.apache.logging.log4j.LogManager;" in beOut, beOut)
        assertTrue("import org.apache.logging.log4j.Logger;" in beOut, beOut)
        assertTrue("import net.minecraft.block.*;" in beOut, beOut)
        assertTrue("LogManager.getLogger()" in beOut, beOut)
        assertTrue("public DemoBlockEntity()" in beOut, beOut)
        assertTrue("super(null);" in beOut, beOut)
        assertTrue("public void remove()" in beOut, beOut)
        assertTrue("super.remove();" in beOut, beOut)
        assertTrue("world != null && world.isRemote" in beOut, beOut)
        assertTrue("markDirty();" in beOut, beOut)
        assertTrue("public CompoundNBT write(CompoundNBT tag)" in beOut, beOut)
        assertTrue("super.write(tag);" in beOut, beOut)
        assertTrue("return tag;" in beOut, beOut)
        assertTrue("public void read(BlockState state, CompoundNBT tag)" in beOut, beOut)
        assertTrue("super.read(state, tag);" in beOut, beOut)
        assertTrue("new SUpdateTileEntityPacket(this.getPos(), -1, this.getUpdateTag())" in beOut, beOut)
        assertTrue("Constants.BlockFlags.DEFAULT" in beOut, beOut)
        assertTrue("Constants.NBT.TAG_COMPOUND" in beOut, beOut)
        assertTrue("Util.DUMMY_UUID" in beOut, beOut)
        assertTrue("entity.getEntityWorld()" in beOut, beOut)
        assertTrue("AbstractBlock.IPositionPredicate" in beOut, beOut)
        assertTrue("BlockPos::down" in beOut, beOut)
        assertTrue(".trim().isEmpty()" in beOut, beOut)
        assertTrue("!opt.isPresent()" in beOut, beOut)
        assertTrue("Collections.unmodifiableList(Arrays.asList(\"a\", \"b\"))" in beOut, beOut)
        assertTrue("Collections.unmodifiableList(s.collect(Collectors.toList()))" in beOut, beOut)
        assertTrue("Paths.get(\"demo\")" in beOut, beOut)

        val blkOut = Files.readString(blockFile)
        assertTrue("implements ITileEntityProvider" in blkOut, blkOut)
        assertTrue("public TileEntity createNewTileEntity(IBlockReader worldIn)" in blkOut, blkOut)
        assertTrue("return new DemoBlockEntity();" in blkOut, blkOut)
    }

    @Test
    fun `semantic backport refuses unsafe packet evaluation order and pos-dependent newBlockEntity`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-sem-refuse")
        val javaDir = project.resolve("src/main/java/com/example/semref")
        Files.createDirectories(javaDir)
        Files.writeString(
            javaDir.resolve("UnsafeBlock.java"),
            """
            package com.example.semref;

            import net.minecraft.core.BlockPos;
            import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.EntityBlock;
            import net.minecraft.world.level.block.entity.BlockEntity;
            import net.minecraft.world.level.block.state.BlockState;

            public class UnsafeBlock extends Block implements EntityBlock {
                private BlockEntity lookup() { return null; }

                public ClientboundBlockEntityDataPacket badPacket() {
                    return ClientboundBlockEntityDataPacket.create(lookup());
                }

                @Override
                public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
                    if (pos.getY() < 0) return null;
                    return null;
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "[EVALUATION_ORDER_UNSAFE]" in it }, result.errors.toString())
        assertTrue(result.errors.any { "[NON_LOSSLESS_FEATURE]" in it && "newBlockEntity" in it }, result.errors.toString())
    }

    @Test
    fun `semantic backport handles entity removal, entity renderers, extension points, imc, player reach, and right-hand pattern instanceof`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m3-rules")
        val javaDir = project.resolve("src/main/java/com/example/m3")
        Files.createDirectories(javaDir)
        val file = javaDir.resolve("M3Demo.java")
        Files.writeString(
            file,
            """
            package com.example.m3;

            import java.util.List;
            import java.util.function.Function;
            import java.util.function.Supplier;
            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.player.Player;
            import net.minecraftforge.client.event.EntityRenderersEvent;
            import net.minecraftforge.fml.IExtensionPoint;
            import net.minecraftforge.fml.IExtensionPoint.DisplayTest;
            import net.minecraftforge.fml.InterModComms;
            import net.minecraftforge.fml.ModLoadingContext;

            public class M3Demo extends Entity {
                private static Object lookup() { return null; }

                public void setup(Player player, List<? extends String> names) {
                    discard();
                    double r = Math.max(player.getReachDistance(), player.getAttackRange());
                    for (var s : names) {
                        if (r > 0 && lookup() instanceof String str) {
                            if (str.equals(s)) return;
                        }
                    }
                    ModLoadingContext.get().registerExtensionPoint(DisplayTest.class, () -> new IExtensionPoint.DisplayTest(() -> "ANY", (a, b) -> true));
                    Function<InterModComms.IMCMessage, Supplier<?>> f = InterModComms.IMCMessage::messageSupplier;
                    if (f == null) return;
                }

                @Override
                public void remove(RemovalReason reason) {
                    super.remove(reason);
                }

                public static void onReg(EntityRenderersEvent.RegisterRenderers event) {
                    event.registerEntityRenderer(null, DemoRenderer::new);
                }

                public static class DemoRenderer extends EntityRenderer<M3Demo> {
                    protected DemoRenderer(EntityRendererProvider.Context ctx) {
                        super(ctx);
                    }
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.apply(project)
        assertTrue(result.errors.isEmpty(), "Unexpected errors: ${result.errors}")
        val out = Files.readString(file)
        assertTrue("remove();" in out, out)
        assertTrue("public void remove()" in out, out)
        assertTrue("super.remove();" in out, out)
        assertTrue("player.getAttributeValue(ForgeMod.REACH_DISTANCE.get())" in out, out)
        assertTrue("(player.isCreative() ? 5.0D : 3.0D)" in out, out)
        assertTrue("for (String s : names)" in out, out)
        assertTrue("final Object __mpInst0 = lookup();" in out, out)
        assertTrue("ExtensionPoint.DISPLAYTEST" in out, out)
        assertTrue("Pair.of(" in out, out)
        assertTrue("InterModComms.IMCMessage::getMessageSupplier" in out, out)
        assertTrue("FMLClientSetupEvent event" in out, out)
        assertTrue("RenderingRegistry.registerEntityRenderingHandler" in out, out)
        assertTrue("EntityRendererManager ctx" in out, out)
        assertFalse("IExtensionPoint" in out, out)
        assertFalse("EntityRenderersEvent" in out, out)
        assertFalse("EntityRendererProvider" in out, out)
    }

    @Test
    fun `semantic backport refuses reason-inspecting remove and ctx-using entity renderer`() {
        val pair = makeSdkPair()
        val project = tempDir.resolve("mod-m3-refuse")
        val javaDir = project.resolve("src/main/java/com/example/m3ref")
        Files.createDirectories(javaDir)
        Files.writeString(
            javaDir.resolve("RefuseM3.java"),
            """
            package com.example.m3ref;

            import net.minecraft.client.renderer.entity.EntityRenderer;
            import net.minecraft.client.renderer.entity.EntityRendererProvider;
            import net.minecraft.world.entity.Entity;

            public class RefuseM3 extends Entity {
                @Override
                public void remove(RemovalReason reason) {
                    super.remove(reason);
                    if (reason != null) return;
                }

                public static class BadRenderer extends EntityRenderer<RefuseM3> {
                    protected BadRenderer(EntityRendererProvider.Context ctx) {
                        super(ctx);
                        ctx.toString();
                    }
                }
            }
            """.trimIndent(),
        )
        val pass = Forge1182ToForge1165TypedApiPass(Forge1182BackportSdkContext(pair))
        val result = pass.analyze(project)
        assertTrue(result.errors.any { "RemovalReason" in it && "[NON_LOSSLESS_FEATURE]" in it }, result.errors.toString())
        assertTrue(result.errors.any { "EntityRendererProvider.Context" in it && "[NON_LOSSLESS_FEATURE]" in it }, result.errors.toString())
    }
}
