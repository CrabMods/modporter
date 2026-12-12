package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class ForgeQualifiedOwnerTest {
    @TempDir lateinit var project: Path
    private val reg = "net.minecraftforge.registries.ForgeRegistries"
    private val gen = "net.minecraft.data.DataGenerator"
    private val rule = "forge-typed-registry-handle-rename"
    private val holder = "package app; class Lookup { Object v = $reg.BLOCK_ENTITIES; Object t = $reg.ENTITIES; }"
    private fun write(text: String, name: String="src/main/java/app/Lookup.java"): Path {
        val file=project.resolve(name)
        Files.createDirectories(file.parent)
        return Files.writeString(file,text)
    }
    @Test fun qualifiedAndImportedSelectorsAreReportedPerTokenWithoutTouchingStringLiterals() {
        val input = holder.replace("class Lookup", "import $reg; class Lookup")
            .replace("$reg.ENTITIES","ForgeRegistries.ENTITIES")
            .replace("Object t", "String s = \"ForgeRegistries.ENTITIES\"; Object t")
        val p=write(input)
        val engine=ForgeRegistryFieldRenames()
        assertEquals(setOf(rule),engine.registeredRuleIds)
        assertEquals(listOf(rule,rule),engine.analyze(project).acceptedMatches)
        assertEquals(input,Files.readString(p))
        val result=engine.apply(project)
        assertEquals(listOf(rule,rule),result.acceptedMatches)
        assertEquals(input.replace("BLOCK_ENTITIES;","BLOCK_ENTITY_TYPES;")
            .replace("ForgeRegistries.ENTITIES;","ForgeRegistries.ENTITY_TYPES;"),Files.readString(p))
        assertTrue(ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")).analyze(project).changes.isEmpty())
    }
    @Test fun aPatternBindingCannotBeRewrittenAsAnImportedRegistry() {
        val source = """
            package app;
            import net.minecraftforge.registries.ForgeRegistries;
            class Lookup {
                static class Value { String ENTITIES="data", ENTITY_TYPES="wrong"; }
                String lookup(Object o) {
                    if (o instanceof Value ForgeRegistries) return ForgeRegistries.ENTITIES;
                    return "";
                }
            }
        """.trimIndent()
        val p=write(source)
        val res=ForgeRegistryFieldRenames().apply(project)
        assertTrue(res.changes.isEmpty() && res.skipped.size==1)
        assertEquals(source,Files.readString(p))
    }
    @Test fun authoredPrefixesInOtherFilesAndGeneratedSourcesAreNotStock() {
        val p=write(holder)
        for (owner in listOf(
            "package net.minecraftforge.registries; final class ForgeRegistries {}",
            "package net.minecraftforge.registries; final class ForgeReg\\u0069stries {}",
            "package net.minecraftforge; class registries { static class ForgeRegistries {} }",
            "package app; class net {}",
            "package malformed; class Incomplete {")) {
            write(owner,"src/generated/java/unexpected/Owner.java")
            val res=ForgeRegistryFieldRenames().apply(project)
            assertEquals(2,res.skipped.size,owner)
            assertEquals(0,res.changes.size)
            assertEquals(holder,Files.readString(p))
        }
    }
    @Test fun wildcardImportsAndEvaluatedOrInheritedPackageRootsCannotAuthorizeTokens() {
        for (input in listOf(
            holder.replace("class Lookup","import other.*;class Lookup"),
            holder.replace("class Lookup","import static other.Keys.*;class Lookup"),
            holder.replace("class Lookup","import other.net;class Lookup"),
            holder.replace("class Lookup {","class Lookup { Object net;"),
            holder.replace("class Lookup {","class Lookup { enum Sample { net }"),
            holder.replace("class Lookup {","class Lookup<net> {"),
            holder.replace("class Lookup {","class Lookup extends Foreign {"))) {
            val p=write(input)
            val res=ForgeRegistryFieldRenames().apply(project)
            assertEquals(2,res.skipped.size,input)
            assertTrue(res.changes.isEmpty())
            assertEquals(input,Files.readString(p))
        }
    }
    @Test fun aLocalGeneratorWithItsOwnNamesakeClassNeedsTheOriginalExactClassGuard() {
        val input="""
            package app;
            import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;
            final class DataGenerator {
                static void schedule(GatherDataEvent event, net.minecraft.data.DataProvider a) {
                    net.minecraft.data.DataGenerator g = event.getGenerator();
                    if (g.getClass() != net.minecraft.data.DataGenerator.class) return;
                    if (event.includeServer()) g.addProvider(/* keep */ a);
                }
            }
        """.trimIndent()
        val guard = "if (g.getClass() != $gen.class) return;"
        for (spelling in listOf(gen,"var")) {
            val source = input.replace("$gen g =", "$spelling g =")
            val p=write(source)
            val result=ForgeDataProviders().apply(project)
            assertEquals(1,result.changes.size)
            assertEquals(source.replace("/* keep */ a","/* keep */ true, a"),Files.readString(p))
            for (bad in listOf(source.replace(guard, ""),source.replace(guard,guard+" g=null;"),
                source.replace("final class DataGenerator","final class DataGenerator extends Parent"),
                source.replace("final class DataGenerator","class net {} final class DataGenerator"))) {
                write(bad)
                val blocked=ForgeDataProviders().apply(project)
                assertEquals(1,blocked.skipped.size,bad)
                assertEquals(bad,Files.readString(p))
            }
        }
    }
    @Test fun importedTypeSpellingDoesNotOutrankAnInheritedMemberType() {
        write("package app; class Parent { static class DataGenerator {} static class EntityJoinWorldEvent {} }",
            "src/main/java/app/Parent.java")
        val source="""
            package app;
            import net.minecraft.data.DataGenerator;
            import net.minecraftforge.event.entity.EntityJoinWorldEvent;
            final class Lookup extends Parent {
                void schedule(DataGenerator g) {
                    if (g.getClass() != DataGenerator.class) return;
                    g.addProvider("present");
                }
                Object join(EntityJoinWorldEvent e) { return e.getWorld(); }
            }
        """.trimIndent()
        val p=write(source)
        for (result in listOf(ForgeDataProviders().apply(project),ForgeEventAccessors().apply(project))) {
            assertTrue(result.changes.isEmpty() && result.skipped.isNotEmpty())
            assertEquals(source,Files.readString(p))
        }
    }
    @Test fun narrowerRouteDoesNotAcquireTheQualifiedRegistryPath() {
        val p=write(holder)
        assertEquals(0,ForgeRegistryFieldRenames(setOf("BLOCK_ENTITIES")).apply(project).changes.size)
        assertEquals(holder,Files.readString(p))
    }
}

