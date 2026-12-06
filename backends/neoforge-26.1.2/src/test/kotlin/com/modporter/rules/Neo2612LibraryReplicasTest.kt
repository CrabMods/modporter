package com.modporter.rules

import com.github.javaparser.ParserConfiguration
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.*
import com.modporter.platforms.PlatformCoordinate
import com.modporter.platforms.neoforge.ResolvedSourceModule
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.neoforge1211to2612.Neo2612ApiTypesPass
import com.modporter.rules.neoforge1211to2612.Neo2612LibraryReplicas
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.*
import kotlin.test.*

class Neo2612LibraryReplicasTest {
    @TempDir lateinit var temp: Path
    private fun put(root: Path, name: String, value: String) = root.resolve(name).also { it.parent.createDirectories(); it.writeText(value.trimIndent()) }
    private val context = MigrationEngine.context(MigrationRoutes.planner.plan(PlatformCoordinate("neoforge", "1.21.1"), PlatformCoordinate("neoforge", "26.1.2")), allowExperimental = true)
    private val nitrogen = listOf("com.aetherteam.nitrogen.item.block.EntityBlockItem", "com.aetherteam.nitrogen.client.renderer.NitrogenRenderers",
        "com.aetherteam.nitrogen.client.renderer.NitrogenRenderers\$1", "com.aetherteam.nitrogen.client.renderer.blockentity.NitrogenBlockEntityWithoutLevelRenderer")

    private fun api(): Path {
        val api = temp.resolve("api")
        val block = "net/minecraft/world/level/block"
        mapOf(
            "net/minecraft/world/level/block/state/BlockState.java" to "package net.minecraft.world.level.block.state; public class BlockState {}",
            "net/minecraft/world/level/block/state/BlockBehaviour.java" to """
                package net.minecraft.world.level.block.state;
                public abstract class BlockBehaviour {
                    public static class Properties { public static Properties of() { return null; } }
                    protected net.minecraft.world.level.block.RenderShape getRenderShape(BlockState state) { return net.minecraft.world.level.block.RenderShape.MODEL; }
                }
            """,
            "$block/RenderShape.java" to "package net.minecraft.world.level.block; public enum RenderShape { INVISIBLE, ENTITYBLOCK_ANIMATED, MODEL }",
            "$block/Block.java" to "package net.minecraft.world.level.block; public class Block extends net.minecraft.world.level.block.state.BlockBehaviour { public Block(Properties properties) {} }",
            "$block/BedBlock.java" to """
                package net.minecraft.world.level.block;
                public class BedBlock extends Block {
                    public BedBlock(Properties properties) { super(properties); }
                    @Override protected RenderShape getRenderShape(net.minecraft.world.level.block.state.BlockState state) { return RenderShape.ENTITYBLOCK_ANIMATED; }
                }
            """,
            "net/minecraft/world/level/block/entity/BlockEntity.java" to "package net.minecraft.world.level.block.entity; public class BlockEntity {}",
            "net/minecraft/world/item/Item.java" to "package net.minecraft.world.item; public class Item { public Item(Properties properties) {} public static class Properties {} }",
            "net/minecraft/world/item/BlockItem.java" to "package net.minecraft.world.item; public class BlockItem extends Item { public BlockItem(net.minecraft.world.level.block.Block block, Properties properties) { super(properties); } }",
            "com/aetherteam/nitrogen/item/block/EntityBlockItem.java" to """
                package com.aetherteam.nitrogen.item.block;
                public class EntityBlockItem extends net.minecraft.world.item.BlockItem {
                    public <B extends net.minecraft.world.level.block.Block> EntityBlockItem(B block, java.util.function.Supplier<? extends net.minecraft.world.level.block.entity.BlockEntity> blockEntity, Properties properties) { super(block, properties); }
                    public java.util.Optional<java.util.function.Supplier<? extends net.minecraft.world.level.block.entity.BlockEntity>> getBlockEntity() { return null; }
                }
            """,
            "com/aetherteam/nitrogen/client/renderer/NitrogenRenderers.java" to """
                package com.aetherteam.nitrogen.client.renderer;
                public class NitrogenRenderers { public static final Object entityBlockItemRenderProperties = null; }
            """
        ).forEach { (name, value) -> put(api, name, value) }
        return api
    }

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** A stand-in 1.21.1 Nitrogen jar and the bundled contract rebound to its class hashes (the templates stay the real ones). */
    private fun library(version: String = "1.21.1-1.1.25-neoforge", tamper: Boolean = false): Pair<Neo2612LibraryReplicas, Path> {
        val jar = temp.resolve("nitrogen-$version${if (tamper) "-t" else ""}.jar")
        var contract = Neo2612LibraryReplicas.bundled(Neo2612LibraryReplicas.RESOURCE)
        ZipOutputStream(jar.outputStream()).use { zip ->
            for (name in nitrogen) {
                val bytes = "class $name".toByteArray()
                zip.putNextEntry(ZipEntry(name.replace('.', '/') + ".class")); zip.write(if (tamper && name.endsWith("EntityBlockItem")) "changed".toByteArray() else bytes); zip.closeEntry()
                val real = Regex(""""name": "${Regex.escape(name)}",\s*"classSha256": "([0-9a-f]{64})"""").find(contract)!!.groupValues[1]
                contract = contract.replace(real, sha256(bytes))
            }
        }
        val module = ResolvedSourceModule("com.aetherteam.nitrogen", "nitrogen_internals", version, jar, "compileClasspath")
        return Neo2612LibraryReplicas({ listOf(module) }, { contract }) to jar
    }

    private fun project(name: String, sources: Map<String, String>): Path {
        val root = temp.resolve(name).createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        for ((file, source) in sources) put(root, "src/main/java/example/$file", source)
        put(root, "src/main/resources/assets/example/blockstates/sky_bed.json", """{"variants": {"": {"model": "example:block/sky_bed"}}}""")
        put(root, "src/main/resources/assets/example/models/block/sky_bed.json", """{"textures": {"particle": "example:block/sky_bed"}}""")
        return root
    }

    private fun run(root: Path, replicas: Neo2612LibraryReplicas,
                    itemModels: com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels? = null): com.modporter.core.pipeline.PassResult {
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api(), config)); solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        return Neo2612ApiTypesPass(context, { config }, { solver }, libraryReplicas = replicas, legacyItemModels = itemModels).apply(root)
    }

    private val holder = "Holder.java" to """
        package example;
        public final class Holder<T> {
            private final java.util.function.Supplier<T> factory;
            private Holder(java.util.function.Supplier<T> factory) { this.factory = factory; }
            public static <T> Holder<T> register(String name, java.util.function.Supplier<T> factory) { return new Holder<>(factory); }
            public T get() { return factory.get(); }
        }
    """

    private fun beds(item: String) = mapOf(holder,
        "SkyBed.java" to """
            package example;
            public class SkyBed extends net.minecraft.world.level.block.BedBlock {
                public SkyBed(Properties properties) { super(properties); }
            }
        """,
        "SkyBedEntity.java" to "package example; public class SkyBedEntity extends net.minecraft.world.level.block.entity.BlockEntity { public SkyBedEntity() {} }",
        "Blocks.java" to """
            package example;
            import com.aetherteam.nitrogen.item.block.EntityBlockItem;
            import net.minecraft.world.item.BlockItem;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.state.BlockBehaviour;
            public final class Blocks {
                public static final Holder<Block> SKY_BED = Holder.register("sky_bed", () -> new SkyBed(BlockBehaviour.Properties.of()));
                public static final Holder<Item> SKY_BED_ITEM = Holder.register("sky_bed", () -> item(SKY_BED));
                static Item item(Holder<? extends Block> holder) {
                    Block block = holder.get();
                    $item
                    return new BlockItem(block, new Item.Properties());
                }
            }
        """)

    @Test fun `an entity block item of a library version without the class ports onto its hash-bound replica and draws its bed in entity scenes`() {
        val (replicas, _) = library()
        val root = project("replica", beds("if (block == SKY_BED.get()) { return new EntityBlockItem(block, SkyBedEntity::new, new Item.Properties()); }"))
        val itemModels = com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels()
        val result = run(root, replicas, itemModels)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        // The registration name of the holder whose block the custom-renderer item takes: item models of that path may
        // reach builtin/entity through a vanilla parent (resources pass).
        assertEquals("example:modporter_legacy_item_renderer", itemModels.type)
        assertEquals(setOf("sky_bed"), itemModels.customRendererItems)
        val generated = root.resolve("src/main/java/com/modporter/generated/example/v2612")
        val item = generated.resolve("libraries/LegacyEntityBlockItem.java").readText()
        assertTrue(item.startsWith("// SPDX-License-Identifier: Apache-2.0"), item)
        assertTrue(item.contains("public class LegacyEntityBlockItem extends BlockItem"), item)
        assertTrue(item.contains("consumer.accept(com.modporter.generated.example.v2612.client.render.LegacyNitrogenRenderers.entityBlockItemRenderProperties);"), item)
        val renderer = generated.resolve("client/render/LegacyNitrogenBlockEntityWithoutLevelRenderer.java").readText()
        assertTrue(renderer.contains("item instanceof com.modporter.generated.example.v2612.libraries.LegacyEntityBlockItem entityBlockItem"), renderer)
        assertTrue(generated.resolve("client/render/LegacyNitrogenRenderers.java").readText().contains("new com.modporter.generated.example.v2612.client.render.LegacyNitrogenBlockEntityWithoutLevelRenderer("))
        val blocks = root.resolve("src/main/java/example/Blocks.java").readText()
        assertTrue(blocks.contains("com.modporter.generated.example.v2612.libraries.LegacyEntityBlockItem"), blocks)
        assertFalse(blocks.contains("com.aetherteam.nitrogen"), blocks)
        // The 26.1.2 client extension event calls the replica's initializeClient, as 1.21.1 ClientExtensionsManager did.
        val itemModel = generated.resolve("client/render/LegacyItemRendererModel.java").readText()
        assertTrue(itemModel.contains("if (item instanceof com.modporter.generated.example.v2612.libraries.LegacyEntityBlockItem source) {"), itemModel)
        // The bed's item supplies the custom renderer: entity scenes draw the bed through it and assert it at runtime.
        val scenes = generated.resolve("client/render/LegacyEntityBlockModels.java").readText()
        assertTrue(scenes.contains("java.util.Set.of(\"example.SkyBed\")"), scenes)
        assertTrue(result.notes.any { it.text.contains("com.aetherteam.nitrogen.item.block.EntityBlockItem") && it.text.contains("LegacyEntityBlockItem") }, result.notes.joinToString())
    }

    @Test fun `a bed whose item is not proven to supply a custom renderer keeps the entity scene gate`() {
        val (replicas, _) = library()
        // The custom-renderer item takes some other block: the vanilla bed branch stays possible for the bed.
        val root = project("unproven", beds("if (block != SKY_BED.get()) { return new EntityBlockItem(block, SkyBedEntity::new, new Item.Properties()); }"))
        val itemModels = com.modporter.rules.neoforge1211to2612.Neo2612LegacyItemModels()
        assertTrue(run(root, replicas, itemModels).errors.any { it.contains("inherited from net.minecraft.world.level.block.BedBlock") && it.contains("entity scenes") })
        assertEquals(emptySet(), itemModels.customRendererItems)
    }

    @Test fun `replica uses that can reach an unreproduced member path or another library build fail closed`() {
        val nullSupplier = project("null-supplier", beds("if (block == SKY_BED.get()) { return new EntityBlockItem(block, null, new Item.Properties()); }"))
        assertTrue(run(nullSupplier, library().first).errors.any { it.contains("argument 2 may be null") }, "null supplier")
        val direct = project("direct", beds("Object properties = com.aetherteam.nitrogen.client.renderer.NitrogenRenderers.entityBlockItemRenderProperties;"))
        assertTrue(run(direct, library().first).errors.any { it.contains("NitrogenRenderers") && it.contains("direct project use") }, "direct renderer use")
        val sealed = project("sealed", beds("") + ("Custom.java" to """
            package example;
            public class Custom extends com.aetherteam.nitrogen.item.block.EntityBlockItem {
                public Custom(net.minecraft.world.level.block.Block block) { super(block, SkyBedEntity::new, new Properties()); }
                @Override public java.util.Optional<java.util.function.Supplier<? extends net.minecraft.world.level.block.entity.BlockEntity>> getBlockEntity() { return java.util.Optional.empty(); }
            }
        """))
        assertTrue(run(sealed, library().first).errors.any { it.contains("overrides EntityBlockItem#getBlockEntity") }, "sealed member")
        val tampered = project("tampered", beds("if (block == SKY_BED.get()) { return new EntityBlockItem(block, SkyBedEntity::new, new Item.Properties()); }"))
        assertTrue(run(tampered, library(tamper = true).first).errors.any { it.contains("was derived from class sha256") }, "tampered class")
        val other = project("other-version", beds("if (block == SKY_BED.get()) { return new EntityBlockItem(block, SkyBedEntity::new, new Item.Properties()); }"))
        assertTrue(run(other, library("1.21.1-1.1.24-neoforge").first).errors.any { it.contains("was derived from 1.21.1-1.1.25-neoforge") }, "other version")
    }

    @Test fun `the bundled contract binds templates the generated replicas emit`() {
        val contract = Neo2612LibraryReplicas.bundled(Neo2612LibraryReplicas.RESOURCE)
        for (match in Regex(""""template": "([^"]+)",\s*"templateSha256": "([0-9a-f]{64})"""").findAll(contract)) {
            val text = Neo2612LibraryReplicas.bundled("/rules/neoforge1211to2612/${match.groupValues[1]}")
            assertEquals(match.groupValues[2], sha256(text.toByteArray()), match.groupValues[1])
            assertTrue(text.startsWith("// SPDX-License-Identifier: Apache-2.0"), match.groupValues[1])
        }
        val delta = Neo2612LibraryReplicas.bundled("/rules/neoforge1211to2612/api-types.json")
        assertTrue(Regex(""""from": "com\.aetherteam\.nitrogen\.item\.block\.EntityBlockItem",\s*"to": "com\.modporter\.generated\.@MODID@\.v2612\.libraries\.LegacyEntityBlockItem"""").containsMatchIn(delta))
    }

    @Test fun `replicates NitrogenConfiguredFeatureBuilders and INBTSynchable packet family`() {
        val contract = Neo2612LibraryReplicas.bundled(Neo2612LibraryReplicas.RESOURCE)
        val extra = listOf(
            "com.aetherteam.nitrogen.data.resources.builders.NitrogenConfiguredFeatureBuilders",
            "com.aetherteam.nitrogen.attachment.INBTSynchable",
            "com.aetherteam.nitrogen.attachment.INBTSynchable\$Direction",
            "com.aetherteam.nitrogen.attachment.INBTSynchable\$Type",
            "com.aetherteam.nitrogen.attachment.AttachmentUtil",
            "com.aetherteam.nitrogen.network.packet.SyncPacket",
            "com.aetherteam.nitrogen.network.packet.SyncPacket\$1",
            "com.aetherteam.nitrogen.network.packet.SyncEntityPacket",
            "com.aetherteam.nitrogen.network.packet.SyncLevelPacket"
        )
        var rebound = contract
        val jar = temp.resolve("nitrogen-sync.jar")
        ZipOutputStream(jar.outputStream()).use { zip ->
            for (name in nitrogen + extra) {
                val bytes = "class $name".toByteArray()
                zip.putNextEntry(ZipEntry(name.replace('.', '/') + ".class")); zip.write(bytes); zip.closeEntry()
                val real = Regex(""""name": "${Regex.escape(name)}",\s*"classSha256": "([0-9a-f]{64})"""").find(rebound)!!.groupValues[1]
                rebound = rebound.replace(real, sha256(bytes))
            }
        }
        put(api().parent.resolve("api"), "com/aetherteam/nitrogen/data/resources/builders/NitrogenConfiguredFeatureBuilders.java", """
            package com.aetherteam.nitrogen.data.resources.builders;
            public class NitrogenConfiguredFeatureBuilders { public static Object grassPatch(Object p, int tries) { return null; } }
        """)
        val apiDir = temp.resolve("sync-api")
        put(apiDir, "com/aetherteam/nitrogen/data/resources/builders/NitrogenConfiguredFeatureBuilders.java", """
            package com.aetherteam.nitrogen.data.resources.builders;
            public class NitrogenConfiguredFeatureBuilders { public static Object grassPatch(Object p, int tries) { return null; } }
        """)
        put(apiDir, "com/aetherteam/nitrogen/attachment/INBTSynchable.java", """
            package com.aetherteam.nitrogen.attachment;
            public interface INBTSynchable {
                enum Direction { SERVER, CLIENT }
                enum Type { INT }
            }
        """)
        val source = temp.resolve("sync-proj").createDirectories()
        put(source, "gradle.properties", "mod_id=example\n")
        put(source, "src/main/java/example/Sample.java", """
            package example;
            import com.aetherteam.nitrogen.attachment.INBTSynchable;
            import com.aetherteam.nitrogen.data.resources.builders.NitrogenConfiguredFeatureBuilders;
            public class Sample implements INBTSynchable {
                Direction dir = Direction.CLIENT;
                Object patch = NitrogenConfiguredFeatureBuilders.grassPatch(null, 8);
            }
        """)
        val module = ResolvedSourceModule("com.aetherteam.nitrogen", "nitrogen_internals", "1.21.1-1.1.25-neoforge", jar, "compileClasspath")
        val replicas = Neo2612LibraryReplicas({ listOf(module) }, { rebound })
        val solver = CombinedTypeSolver()
        val config = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21).setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(apiDir, config)); solver.add(JavaParserTypeSolver(source.resolve("src/main/java"), config)); solver.add(ReflectionTypeSolver())
        val result = Neo2612ApiTypesPass(context, { config }, { solver }, libraryReplicas = replicas).apply(source)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString())
        val generated = source.resolve("src/main/java/com/modporter/generated/example/v2612")
        assertTrue(generated.resolve("libraries/LegacyINBTSynchable.java").exists())
        assertTrue(generated.resolve("libraries/LegacyAttachmentUtil.java").exists())
        assertTrue(generated.resolve("libraries/LegacySyncPacket.java").exists())
        assertTrue(generated.resolve("libraries/LegacySyncEntityPacket.java").exists())
        assertTrue(generated.resolve("libraries/LegacySyncLevelPacket.java").exists())
        assertTrue(generated.resolve("libraries/LegacyNitrogenConfiguredFeatureBuilders.java").exists())
        assertTrue(generated.resolve("worldgen/LegacyRandomPatchConfiguration.java").exists())
        val sampleText = source.resolve("src/main/java/example/Sample.java").readText()
        assertFalse(sampleText.contains("com.aetherteam.nitrogen"), sampleText)
        assertTrue(generated.resolve("libraries/LegacyNitrogenConfiguredFeatureBuilders.java").readText()
            .contains("com.modporter.generated.example.v2612.worldgen.LegacyRandomPatchConfiguration"))
    }
}
