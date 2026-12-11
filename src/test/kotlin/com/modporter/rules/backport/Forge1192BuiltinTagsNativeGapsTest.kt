package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192BuiltinTagsNativeGapsTest {
    @TempDir lateinit var project: Path

    private fun java(name: String, content: String) =
        project.resolve("src/main/java/example/$name.java").also {
            it.parent.createDirectories()
            it.writeText(content.trimIndent())
        }

    private fun fixture(theBody: String, nested: String = ""): Pair<Path,Path> {
        val provider = java("Provider", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.data.tags.EntityTypeTagsProvider;
            import net.minecraft.tags.EntityTypeTags;
            import net.minecraft.world.entity.EntityType;
            import net.minecraftforge.common.data.ExistingFileHelper;
            public final class Provider extends EntityTypeTagsProvider {
                public Provider(PackOutput output, CompletableFuture<HolderLookup.Provider> lookup, ExistingFileHelper helper) {
                    super(output, lookup, "example", helper);
                }
                @Override protected void addTags(HolderLookup.Provider lookup) {
                    $theBody
                }
                $nested
            }
        """)
        val caller = java("Gatherer", """
            package example;
            import java.util.concurrent.CompletableFuture;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.DataGenerator;
            import net.minecraft.data.PackOutput;
            import net.minecraftforge.common.data.ExistingFileHelper;
            import net.minecraftforge.data.event.GatherDataEvent;
            public final class Gatherer {
                public static void collect(GatherDataEvent event) {
                    DataGenerator generator = event.getGenerator();
                    PackOutput pack = generator.getPackOutput();
                    CompletableFuture<HolderLookup.Provider> lookup = event.getLookupProvider();
                    ExistingFileHelper helper = event.getExistingFileHelper();
                    generator.addProvider(event.includeServer(), new Provider(pack, lookup, helper));
                }
            }
        """)
        return provider to caller
    }

    @Test fun knownNativeMissingGameplayCannotPartiallyRewriteFiles() {
        val (provider, caller) = fixture(
            "this.tag(EntityTypeTags.FALL_DAMAGE_IMMUNE).add(EntityType.PIG); " +
                "this.tag(net.minecraft.tags.EntityTypeTags.DISMOUNTS_UNDERWATER).add(EntityType.PIG);"
        )
        val copies = listOf(provider.readText(), caller.readText())
        val analysis = Forge1192BuiltinTagsDatagen.analyze(project)
        val result = Forge1192BuiltinTagsDatagen.apply(project)
        assertEquals(analysis.errors,result.errors)
        assertTrue(result.changes.isEmpty())
        assertTrue(result.errors.single().contains("EntityTypeTags.DISMOUNTS_UNDERWATER, EntityTypeTags.FALL_DAMAGE_IMMUNE"))
        assertTrue(result.errors.single().contains("emitting the tag alone would change gameplay"))
        assertEquals(copies,listOf(provider.readText(),caller.readText()))
    }

    @Test fun ordinaryNativeTagStillMigratesPair() {
        val (provider, caller) = fixture("this.tag(EntityTypeTags.ARROWS).add(EntityType.ARROW);")
        val result = Forge1192BuiltinTagsDatagen.apply(project)
        assertTrue(result.errors.isEmpty(),result.errors.toString())
        assertEquals(2,result.changes.size)
        assertTrue(provider.readText().contains("this.tag(EntityTypeTags.ARROWS).add(EntityType.ARROW);"))
        assertTrue(caller.readText().contains("event.includeServer()"))
    }

    @Test fun authorNestedAliasIsNotTheNativeMissingSymbol() {
        val (provider, _) = fixture(
            "this.tag(EntityTypeTags.FALL_DAMAGE_IMMUNE).add(EntityType.ARROW);",
            "private static final class EntityTypeTags { static final net.minecraft.tags.TagKey<EntityType<?>> FALL_DAMAGE_IMMUNE = net.minecraft.tags.EntityTypeTags.ARROWS; }"
        )
        val result = Forge1192BuiltinTagsDatagen.apply(project)
        assertTrue(result.errors.isEmpty(),result.errors.toString())
        assertEquals(2,result.changes.size)
        assertTrue(provider.readText().contains("private static final class EntityTypeTags"))
    }

    @Test fun patternValueWithVanillaSpellingIsNotTheNativeMissingSymbol() {
        val (provider, _) = fixture(
            "if (new Object() instanceof TagBag EntityTypeTags) this.tag(EntityTypeTags.FALL_DAMAGE_IMMUNE).add(EntityType.ARROW);",
            "private static final class TagBag { final net.minecraft.tags.TagKey<EntityType<?>> FALL_DAMAGE_IMMUNE = net.minecraft.tags.EntityTypeTags.ARROWS; }"
        )
        val result = Forge1192BuiltinTagsDatagen.apply(project)
        assertTrue(result.errors.isEmpty(),result.errors.toString())
        assertEquals(2,result.changes.size)
        assertTrue(provider.readText().contains("instanceof TagBag EntityTypeTags"))
    }
}
