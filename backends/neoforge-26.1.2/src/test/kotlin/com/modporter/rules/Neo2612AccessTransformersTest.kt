package com.modporter.rules

import com.modporter.rules.neoforge1211to2612.Neo2612AccessTransformers
import java.nio.file.Files
import java.util.jar.JarOutputStream
import java.util.zip.ZipEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Neo2612AccessTransformersTest {
    @Test
    fun `entries whose targets exist stay and a vanished descriptor with nothing left to widen becomes a comment`() {
        val source = """
            # example
            public net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen selectedTab
            public net.minecraft.client.particle.DripParticle <init>(Lnet/minecraft/client/multiplayer/ClientLevel;DDDLnet/minecraft/world/level/material/Fluid;)V
        """.trimIndent()

        val result = Neo2612AccessTransformers.migrate(source)

        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val lines = result.text.lines()
        assertEquals("public net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen selectedTab", lines[1])
        assertTrue(lines[2].startsWith("# ModPorter 26.1.2: public net.minecraft.client.particle.DripParticle <init>("), lines[2])
        assertTrue(lines[2].endsWith("every <init> of net.minecraft.client.particle.DripParticle is already public"), lines[2])
        assertEquals(result.text, Neo2612AccessTransformers.migrate(result.text).text)
    }

    @Test
    fun `a missing field or class, or a target still narrower than requested, fails closed`() {
        val result = Neo2612AccessTransformers.migrate(
            """
            public net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen noSuchField
            public example.NoSuchClass
            public-f net.minecraft.client.particle.DripParticle <init>(Lnet/minecraft/client/multiplayer/ClientLevel;DDDLnet/minecraft/world/level/material/Fluid;)V
            """.trimIndent()
        )

        assertEquals(3, result.errors.size, result.errors.toString())
    }

    @Test
    fun `an entry absent from the source classpath too had no effect and becomes a comment, a present one fails closed`() {
        // Source classpath: legacy.Kept { int present; void run() }, built with javassist like a real class file.
        val pool = javassist.ClassPool(true)
        val kept = pool.makeClass("legacy.Kept")
        kept.addField(javassist.CtField.make("int present;", kept))
        kept.addMethod(javassist.CtNewMethod.make("public void run() {}", kept))
        val jar = Files.createTempFile("source-classpath", ".jar")
        try {
            JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(ZipEntry("legacy/Kept.class"))
                out.write(kept.toBytecode())
                out.closeEntry()
            }
            val source = Neo2612AccessTransformers.SourceMembers(listOf(jar))
            val result = Neo2612AccessTransformers.migrate(
                """
                public net.minecraft.client.renderer.model.ModelRenderer field_78804_l
                public net.minecraft.client.renderer.model.ModelRenderer func_228305_a_(IIFFFFFFFFFZZ)V
                public net.minecraft.client.renderer.model.ModelRenderer${'$'}TexturedQuad
                public legacy.Gone *()
                public legacy.Kept present
                public legacy.Kept run()V
                public legacy.Kept absent
                public net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen *
                """.trimIndent(),
                source
            )
            val lines = result.text.lines()
            (0..3).forEach { assertTrue(lines[it].startsWith("# ModPorter 26.1.2: ") && lines[it].endsWith("the entry had no effect"), lines[it]) }
            assertTrue(lines[6].startsWith("# ModPorter 26.1.2: public legacy.Kept absent"), lines[6])
            assertEquals("public net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen *", lines[7])
            assertEquals(listOf(
                "Access transformer field legacy.Kept present does not exist in 26.1.2",
                "Access transformer target legacy.Kept run()V does not exist in 26.1.2 and is not already accessible"
            ), result.errors)
        } finally {
            Files.deleteIfExists(jar)
        }
    }

    @Test
    fun `a target vanished in 26_1_2 retires only while no project source names it`() {
        val entries = """
            public-f net.minecraft.world.level.storage.PrimaryLevelData worldOptions
            public net.minecraft.client.renderer.RenderType${'$'}CompositeRenderType
            public net.minecraft.client.renderer.LevelRenderer renderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V
            public com.mojang.blaze3d.vertex.PoseStack poseStack
            public net.minecraft.client.renderer.RenderType${'$'}CompositeRenderType state
            public net.minecraft.client.renderer.RenderStateShard${'$'}TextureStateShard texture
        """.trimIndent()
        // A parameter named like a field, package segments (`block.state.`) and a model JSON key passed to a
        // builder are not references to these targets.
        val unrelated = Neo2612AccessTransformers.ProjectReferences(listOf(
            """
            import net.minecraft.world.level.block.state.BlockState;
            class Model {
                void render(PoseStack poseStack) { poseStack.pushPose(); builder.texture("texture", id); }
                Object age() { return net.minecraft.world.level.block.state.properties.BlockStateProperties.AGE_3; }
            }
            """.trimIndent()))
        // The 1.21.1 classpath declares every target, so none was inert; RenderType moved (api-types.json) to a 26.1.2 class
        // 1.21.1 did not have, and the moved names exist in 26.1.2 no more than the old ones.
        val legacy = Neo2612AccessTransformers.SourceMembers(listOf(legacyJar(mapOf(
            "net.minecraft.world.level.storage.PrimaryLevelData" to listOf("worldOptions:Lnet/minecraft/world/level/levelgen/WorldOptions;"),
            "net.minecraft.client.renderer.RenderType" to emptyList(),
            "net.minecraft.client.renderer.RenderType\$CompositeRenderType" to listOf("state:Lnet/minecraft/client/renderer/RenderType\$CompositeState;"),
            "net.minecraft.client.renderer.LevelRenderer" to listOf("renderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"),
            "com.mojang.blaze3d.vertex.PoseStack" to listOf("poseStack:Ljava/util/Deque;"),
            "net.minecraft.client.renderer.RenderStateShard\$TextureStateShard" to listOf("texture:Ljava/util/Optional;")))))
        val retired = Neo2612AccessTransformers.migrate(entries, legacy, references = unrelated)
        assertTrue(retired.errors.isEmpty(), retired.errors.toString())
        retired.text.lines().forEach { assertTrue(it.startsWith("# ModPorter 26.1.2: ") && it.endsWith("nothing is left to widen"), it) }

        val using = Neo2612AccessTransformers.ProjectReferences(listOf(
            "class Regen { void run(PrimaryLevelData data) { data.worldOptions = options; } }",
            "class Shader extends RenderType.CompositeRenderType {}",
            "@Mixin(LevelRenderer.class) class Hook { @Invoker(\"renderSectionLayer\") void call(); }",
            "class Stack extends PoseStack { Object top() { return poseStack.getLast(); } }",
            "class Shapes { Object of(Object type) { return type.state.textureState; } }",
            "class Peek { Object f() throws Exception { return Shard.class.getDeclaredField(\"texture\"); } }"))
        val kept = Neo2612AccessTransformers.migrate(entries, legacy, references = using)
        assertEquals(entries, kept.text)
        assertEquals(6, kept.errors.size, kept.errors.toString())
        assertTrue(kept.errors.any { "net.minecraft.client.renderer.rendertype.RenderType\$CompositeRenderType does not exist in 26.1.2 " +
            "(1.21.1 net.minecraft.client.renderer.RenderType\$CompositeRenderType)" in it }, kept.errors.toString())

        // Generated support sources compile against 26.1.2: their own `poseStack` field names no widened target.
        val generated = Neo2612AccessTransformers.ProjectReferences(listOf(
            """
            package com.modporter.generated.example.v2612.client.model;
            final class Recorder { Object poseStack; boolean same(Recorder other, Object stack) { return other.poseStack == stack; } }
            """.trimIndent()))
        val ignored = Neo2612AccessTransformers.migrate("public com.mojang.blaze3d.vertex.PoseStack poseStack", references = generated)
        assertTrue(ignored.errors.isEmpty(), ignored.errors.toString())
        assertTrue(ignored.text.startsWith("# ModPorter 26.1.2: "), ignored.text)
    }

    @Test
    fun `an entry takes its 26_1_2 names from the type moves and member renames of the api delta before its checks`() {
        // StarMeowCraft: AbstractArrow moved to projectile.arrow (api-types.json) with setPierceLevel and firedFromWeapon unchanged;
        // Tier moved to ToolMaterial with getUses renamed to durability; Level#isDay renamed to isBrightOutside in place.
        val arrow = "net.minecraft.world.entity.projectile.AbstractArrow"
        val entries = """
            public $arrow setPierceLevel(B)V # pierce
            public $arrow firedFromWeapon
            public net.minecraft.world.item.Tier getUses()I
            public net.minecraft.world.level.Level isDay()Z
        """.trimIndent()
        val classpath = mapOf(arrow to listOf("firedFromWeapon:Lnet/minecraft/world/item/ItemStack;", "setPierceLevel(B)V"),
            "net.minecraft.world.item.Tier" to listOf("getUses()I"), "net.minecraft.world.level.Level" to listOf("isDay()Z"))
        val source = Neo2612AccessTransformers.SourceMembers(listOf(legacyJar(classpath)))
        val result = Neo2612AccessTransformers.migrate(entries, source)
        assertTrue(result.errors.isEmpty(), result.errors.toString())
        val lines = result.text.lines()
        assertEquals(8, lines.size, result.text)
        assertTrue(lines[0].startsWith("# ModPorter 26.1.2: public $arrow setPierceLevel(B)V - 26.1.2 names it " +
            "net.minecraft.world.entity.projectile.arrow.AbstractArrow setPierceLevel(B)V ($arrow -> net.minecraft.world.entity.projectile.arrow.AbstractArrow " +
            "(api-types.json type move"), lines[0])
        assertEquals("public net.minecraft.world.entity.projectile.arrow.AbstractArrow setPierceLevel(B)V # pierce", lines[1])
        assertEquals("public net.minecraft.world.entity.projectile.arrow.AbstractArrow firedFromWeapon", lines[3])
        assertTrue("net.minecraft.world.item.Tier#getUses -> durability (api-types.json method rename)" in lines[4], lines[4])
        assertEquals("public net.minecraft.world.item.ToolMaterial durability()I", lines[5])
        assertTrue("net.minecraft.world.level.Level#isDay -> isBrightOutside (api-types.json method rename)" in lines[6], lines[6])
        assertEquals("public net.minecraft.world.level.Level isBrightOutside()Z", lines[7])
        assertEquals(result.text, Neo2612AccessTransformers.migrate(result.text, source).text)

        // Unproven mappings fail closed: a delta that changes the call shape (CompoundTag#getInt gains a default argument), a move
        // without the 1.21.1 classpath to prove it, and a move whose target 1.21.1 already had (a merge) keeps the 1.21.1 owner.
        val shape = Neo2612AccessTransformers.migrate("public net.minecraft.nbt.CompoundTag getInt(Ljava/lang/String;)I", source)
        assertTrue(shape.errors.single().contains("api-types.json changes the call shape of net.minecraft.nbt.CompoundTag#getInt (getIntOr)"), shape.errors.toString())
        val unproven = Neo2612AccessTransformers.migrate("public $arrow firedFromWeapon")
        assertTrue(unproven.errors.single().contains("without the 1.21.1 source classpath the move is not proven"), unproven.errors.toString())
        val merged = Neo2612AccessTransformers.migrate("public $arrow firedFromWeapon", Neo2612AccessTransformers.SourceMembers(listOf(legacyJar(classpath +
            ("net.minecraft.world.entity.projectile.arrow.AbstractArrow" to emptyList())))))
        assertEquals(listOf("Access transformer field $arrow firedFromWeapon does not exist in 26.1.2"), merged.errors)
    }

    @Test
    fun `humanoid model hooks, chunk generator 9-arg, weather rainSoundTime and trim models retire once migrated`() {
        val entries = """
            public net.minecraft.client.model.HumanoidModel poseRightArm(Lnet/minecraft/world/entity/LivingEntity;)V
            public net.minecraft.client.model.HumanoidModel poseLeftArm(Lnet/minecraft/world/entity/LivingEntity;)V
            public net.minecraft.client.model.HumanoidModel getAttackArm(Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/entity/HumanoidArm;
            public net.minecraft.world.level.chunk.ChunkGenerator tryGenerateStructure(Lnet/minecraft/world/level/levelgen/structure/StructureSet${'$'}StructureSelectionEntry;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/core/RegistryAccess;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;JLnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/core/SectionPos;)Z
            public net.minecraft.client.renderer.LevelRenderer rainSoundTime
            public net.minecraft.data.models.ItemModelGenerators GENERATED_TRIM_MODELS
            public net.minecraft.data.models.ItemModelGenerators${'$'}TrimModelData
        """.trimIndent()
        val legacy = Neo2612AccessTransformers.SourceMembers(listOf(legacyJar(mapOf(
            "net.minecraft.client.model.HumanoidModel" to listOf(
                "poseRightArm(Lnet/minecraft/world/entity/LivingEntity;)V",
                "poseLeftArm(Lnet/minecraft/world/entity/LivingEntity;)V",
                "getAttackArm(Lnet/minecraft/world/entity/LivingEntity;)Lnet/minecraft/world/entity/HumanoidArm;"
            ),
            "net.minecraft.world.level.chunk.ChunkGenerator" to listOf(
                "tryGenerateStructure(Lnet/minecraft/world/level/levelgen/structure/StructureSet\$StructureSelectionEntry;Lnet/minecraft/world/level/StructureManager;Lnet/minecraft/core/RegistryAccess;Lnet/minecraft/world/level/levelgen/RandomState;Lnet/minecraft/world/level/levelgen/structure/templatesystem/StructureTemplateManager;JLnet/minecraft/world/level/chunk/ChunkAccess;Lnet/minecraft/world/level/ChunkPos;Lnet/minecraft/core/SectionPos;)Z"
            ),
            "net.minecraft.client.renderer.LevelRenderer" to listOf("rainSoundTime:I"),
            "net.minecraft.data.models.ItemModelGenerators" to listOf("GENERATED_TRIM_MODELS:Ljava/util/List;"),
            "net.minecraft.data.models.ItemModelGenerators\$TrimModelData" to emptyList()
        ))))
        val migratedRefs = Neo2612AccessTransformers.ProjectReferences(listOf(
            """
            import com.modporter.generated.example.v2612.client.model.LegacyHumanoidModel;
            import com.modporter.generated.example.v2612.datagen.LegacyItemModelGenerators;
            class Migrated extends LegacyHumanoidModel<Object> {
                @Override protected void poseRightArm(Object e) { super.poseRightArm(e); }
                @Override protected void poseLeftArm(Object e) { super.poseLeftArm(e); }
                @Override protected Object getAttackArm(Object e) { return super.getAttackArm(e); }
                void gen(ChunkGenerator g, Object a, Object b, Object c, Object d, Object e, long f, Object h, Object i, Object j, Object k) {
                    g.tryGenerateStructure(a, b, c, d, e, f, h, i, j, k);
                }
                void rain(LevelRenderer r) { r.weatherEffectRenderer.rainSoundTime++; }
                Object trims() { return new LegacyItemModelGenerators.TrimModelData("a", null, java.util.Map.of()) != null ? LegacyItemModelGenerators.GENERATED_TRIM_MODELS : null; }
            }
            """.trimIndent()
        ))
        val retired = Neo2612AccessTransformers.migrate(entries, legacy, references = migratedRefs)
        assertTrue(retired.errors.isEmpty(), retired.errors.toString())
        assertEquals(7, retired.text.lines().size, retired.text)
        retired.text.lines().forEach {
            assertTrue(it.startsWith("# ModPorter 26.1.2: ") && it.endsWith("nothing is left to widen"), it)
        }

        val unmigratedRefs = Neo2612AccessTransformers.ProjectReferences(listOf(
            """
            import net.minecraft.client.model.HumanoidModel;
            import net.minecraft.data.models.ItemModelGenerators;
            class Unmigrated extends HumanoidModel<Object> {
                void arms(Object e) { poseRightArm(e); poseLeftArm(e); getAttackArm(e); }
                void gen(ChunkGenerator g, Object a, Object b, Object c, Object d, Object e, long f, Object h, Object i, Object j) {
                    g.tryGenerateStructure(a, b, c, d, e, f, h, i, j);
                }
                void rain(LevelRenderer r) { r.rainSoundTime = 0; }
                Object trims(ItemModelGenerators.TrimModelData d) { return ItemModelGenerators.GENERATED_TRIM_MODELS; }
            }
            """.trimIndent()
        ))
        val kept = Neo2612AccessTransformers.migrate(entries, legacy, references = unmigratedRefs)
        assertEquals(7, kept.errors.size, kept.errors.toString())
    }

    @Test
    fun `RenderType OutlineProperty AT retires once migrated to LegacyRenderStateShard`() {
        val entries = "public net.minecraft.client.renderer.RenderType${'$'}OutlineProperty # OutlineProperty"
        val legacy = Neo2612AccessTransformers.SourceMembers(listOf(legacyJar(mapOf(
            "net.minecraft.client.renderer.RenderType" to emptyList(),
            "net.minecraft.client.renderer.RenderType\$OutlineProperty" to emptyList()
        ))))
        val migratedRefs = Neo2612AccessTransformers.ProjectReferences(listOf(
            """
            package example;
            import net.minecraft.client.renderer.rendertype.RenderType;
            class Migrated extends com.modporter.generated.example.v2612.client.LegacyRenderStateShard {
                Object outline() {
                    return com.modporter.generated.example.v2612.client.LegacyRenderStateShard.OutlineProperty.IS_OUTLINE;
                }
            }
            """.trimIndent()
        ))
        val retired = Neo2612AccessTransformers.migrate(entries, legacy, references = migratedRefs)
        assertTrue(retired.errors.isEmpty(), retired.errors.toString())
        assertTrue(retired.text.startsWith("# ModPorter 26.1.2: ") && retired.text.endsWith("nothing is left to widen"), retired.text)

        val unmigratedRefs = Neo2612AccessTransformers.ProjectReferences(listOf(
            """
            package example;
            import net.minecraft.client.renderer.rendertype.RenderType;
            class Unmigrated {
                Object outline() { return RenderType.OutlineProperty.IS_OUTLINE; }
            }
            """.trimIndent()
        ))
        val kept = Neo2612AccessTransformers.migrate(entries, legacy, references = unmigratedRefs)
        assertEquals(1, kept.errors.size, kept.errors.toString())
    }

    /** A 1.21.1 source classpath JAR of [classes], each with its fields (`name:descriptor`) and methods (`name(descriptor)`). */
    private fun legacyJar(classes: Map<String, List<String>>): java.nio.file.Path {
        val jar = Files.createTempFile("source-classpath", ".jar")
        jar.toFile().deleteOnExit()
        JarOutputStream(Files.newOutputStream(jar)).use { out ->
            for ((name, members) in classes) {
                val file = javassist.bytecode.ClassFile(false, name, null)
                for (member in members) {
                    if ('(' in member) file.addMethod(javassist.bytecode.MethodInfo(file.constPool, member.substringBefore('('), member.substring(member.indexOf('('))))
                    else file.addField(javassist.bytecode.FieldInfo(file.constPool, member.substringBefore(':'), member.substringAfter(':')))
                }
                out.putNextEntry(ZipEntry(name.replace('.', '/') + ".class"))
                java.io.DataOutputStream(out).let { data -> file.write(data); data.flush() }
                out.closeEntry()
            }
        }
        return jar
    }
}
