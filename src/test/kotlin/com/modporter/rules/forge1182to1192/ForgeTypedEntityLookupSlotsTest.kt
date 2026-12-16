package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeTypedEntityLookupSlotsTest {
    @TempDir lateinit var project: Path
    private val loop = """
        package orchard;
        import java.util.*;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;
        import static net.minecraftforge.registries.ForgeRegistries.ITEMS;

        public class Lookup {
            public List<EntityType<?>> find(List<ResourceLocation> ids) {
                List<EntityType<?>> output = new ArrayList<>();
                for (ResourceLocation input : ids) {
                    EntityType<?> value = ENTITIES.getValue(input);
                    output.add(value);
                }
                return output;
            }
        }
    """.trimIndent() + "\n"

    private val branch = """
        package orchard;
        import java.util.*;
        import net.minecraft.resources.ResourceLocation;
        import net.minecraft.world.entity.EntityType;
        import static net.minecraftforge.registries.ForgeRegistries.ENTITIES;

        public class Lookup {
            public EntityType<?> find(String text) {
                String[] names = text.split(":");
                EntityType<?> value = null;
                if (names.length == 1) value = ENTITIES.getValue(new ResourceLocation(names[0]));
                else if (names.length == 2) value = ENTITIES.getValue(new ResourceLocation(names[0], names[1]));
                else if (names.length == 3) {
                    value = ENTITIES.getValue(new ResourceLocation(names[0], names[1]));
                }
                return value;
            }
        }
    """.trimIndent() + "\n"

    private fun check(text: String, edits: Int, peer: Pair<String, String>? = null) {
        val path = "src/main/java/orchard/Lookup.java"
        fun write(name: String, body: String): Path {
            val f = project.resolve(name)
            Files.createDirectories(f.parent)
            return Files.writeString(f, body)
        }
        val f = write(path, text)
        val extra = peer?.let { write(it.first, it.second) }
        val pass = ForgeRegistryFieldRenames().withOrdinaryImports(ForwardOutput()).withQualifiedRegisters(true)
        val first = pass.analyze(project)
        assertEquals(0, first.errorCount)
        assertEquals(text, Files.readString(f))
        assertEquals(first, pass.apply(project))
        assertEquals(List(edits) { "ENTITIES" }, first.changes.map { it.before })
        assertEquals(List(edits) { "ENTITY_TYPES" }, first.changes.map { it.after })
        assertEquals(List(edits) { "forge-typed-registry-handle-rename" }, first.acceptedMatches)
        if (edits == 0) {
            assertEquals(listOf("$path: unproved explicit Forge registry import or value binding"), first.skipped)
            assertEquals(text, Files.readString(f))
        } else {
            assertTrue(first.skipped.isEmpty())
            assertEquals(text.replace("ENTITIES", "ENTITY_TYPES"), Files.readString(f))
            assertTrue(pass.analyze(project).changes.isEmpty())
        }
        if (extra != null) assertEquals(requireNotNull(peer).second, Files.readString(extra))
    }

    @Test fun foreachBindingRetainsLookupAndOtherRegistryImport() = check(loop, 2)
    @Test fun branchLocalRetainsEachConstructedKeyAndOrder() = check(branch, 4)
    @Test fun computedLoopKeyRemainsWhole() = check(loop.replace("getValue(input)", "getValue(input.withPrefix(\"x\"))"), 0)
    @Test fun fieldWriteRemainsWhole() = check(branch.replace("value = ENTITIES", "this.value = ENTITIES"), 0)
    @Test fun differentArrayScopeRemainsWhole() = check(branch.replace("names[0], names[1]", "names[0], other[1]"), 0)
    @Test fun generatedNativeTypeOwnerRemainsWhole() = check(branch, 0,
        "src/generated/java/net/minecraft/resources/ResourceLocation.java" to
            "package net.minecraft.resources; public class ResourceLocation {}")
    @Test fun priorDeclarationFromSiblingRemainsWhole() = check(
        branch.replace("EntityType<?> value = null;", "{ EntityType<?> value = null; }"), 0)
    @Test fun stockStableSiblingReadIsNotRewritten() = check(
        loop.replace("class Lookup {", "class Lookup {\n    static Object unchanged = ITEMS;"), 2)
    @Test fun foreignSameSimpleRegistryImportStaysWhole() = check(
        loop.replace("ForgeRegistries.ITEMS;", "Unrelated.ITEMS;")
            .replace("net.minecraftforge.registries.Unrelated.ITEMS;", "orchard.ForgeRegistries.ITEMS;"), 0)
    @Test fun competingDestinationDeclarationRemainsWhole() = check(
        loop.replace("class Lookup {", "class Lookup { Object ENTITY_TYPES;"), 0)
}
