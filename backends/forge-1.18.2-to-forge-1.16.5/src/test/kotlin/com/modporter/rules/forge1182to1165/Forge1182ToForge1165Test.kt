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
                    methods = listOf("getLevel" to "()Lnet/minecraft/world/level/Level;"),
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
                    methods = listOf("getEntityWorld" to "()Lnet/minecraft/world/World;"),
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

        val props = pass.rewriteProperties("minecraft_version=1.18.2\nforge_version=40.3.0\nmapping_channel=official\nmapping_version=1.18.2\n")
        assertTrue("minecraft_version=1.16.5" in props)
        assertTrue("forge_version=36.2.42" in props)
        assertTrue("mapping_channel=snapshot" in props)
        assertTrue("mapping_version=20210309-1.16.5" in props)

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
}
