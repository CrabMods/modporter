package com.modporter.rules.forge189to1122

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedBlockRegistrationPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedBlockRegistration.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_REGISTRATION_INPUTS")
        assumeTrue(!manifest.isNullOrBlank())
        return PipelineOptions(routeRuleInputs = Path.of(requireNotNull(manifest)),
            validatedRouteRuleInputProfile = profile)
    }
    private fun rule() = provider.create(context, options()).single()
    private val helper = ForgeTypedBlockRegistration.helper
    private val abi = ForgeTypedBlockRegistration.abi
    private fun source(body: String, extra: String = "") = """
        package demo;
        import net.minecraft.block.Block;
        import net.minecraftforge.fml.common.registry.GameRegistry;
        import net.minecraft.item.ItemBlock;
        import net.minecraft.item.ItemAnvilBlock;
        import net.minecraft.item.ItemCloth;
        import net.minecraft.item.ItemLilyPad;
        import net.minecraft.item.ItemPiston;
        import net.minecraft.item.ItemSnow;
        public final class Register {
            $extra
            public static void put(Block b, String name, Class<? extends ItemBlock> kind, Block other) {
                $body
            }
        }
    """.trimIndent()
    private fun write(home: Path, contents: String) =
        Files.writeString(Files.createDirectories(home.resolve("src/main/java/demo")).resolve("Register.java"), contents)

    @Test fun bothProfilesRemainOptIn() {
        for (selector in listOf(profile, ForgeTypedBlockRegistration.gameplay)) {
            assertTrue(selector in provider.routeRuleInputProfiles)
            assertTrue(provider.create(context, PipelineOptions()).none { selector in it.registeredRuleIds })
        }
        assertEquals(setOf(profile), rule().registeredRuleIds)
    }

    @Test fun implicitAndExplicitStockClassesAreDistinctFromBlockOnly() {
        val cases = listOf(
            "" to "standard",
            "null, " to "noItem",
            "ItemBlock.class, " to "standard",
            "ItemAnvilBlock.class, " to "anvil",
            "ItemLilyPad.class, " to "lily",
            "ItemCloth.class, " to "cloth",
            "ItemPiston.class, " to "piston",
            "ItemSnow.class, " to "snow"
        )
        for ((i, row) in cases.withIndex()) {
            val (candidate, op) = row
            val body = source("GameRegistry.registerBlock(b, " + candidate + "name);")
            val root = temp.resolve("case$i")
            val file = write(root, body)
            val pass = rule()
            val before = pass.analyze(root)
            assertEquals(listOf(profile), before.acceptedMatches, before.toString())
            assertEquals(body, Files.readString(file))
            val result = pass.apply(root)
            assertEquals(before.acceptedMatches, result.acceptedMatches)
            assertEquals(source("$helper.$op(\"$abi\", b, name);"), Files.readString(file))
            assertTrue(pass.apply(root).changes.isEmpty())
        }
    }

    @Test fun preserveGetterAndStringOverloadsAtTheSameCall() {
        for ((index, name) in listOf("b.getUnlocalizedName()", "b.getUnlocalizedName().substring(5)",
            "b\n                    .getUnlocalizedName().replace(\"tile.\", \"\")", "\"tile.MixedCase\"").withIndex()) {
            val home = temp.resolve("virtual$index")
            val original = source("GameRegistry.registerBlock(b, $name);")
            val file = write(home, original)
            val pass = rule().apply(home)
            assertEquals(listOf(profile), pass.acceptedMatches, pass.toString())
            assertEquals(original.replace("GameRegistry.registerBlock(b, ", "$helper.standard(\"$abi\", b, "),
                Files.readString(file))
        }
    }

    @Test fun repeatedSameOwnerStaticFieldReadsRemainInPlace() {
        val text = source("GameRegistry.registerBlock(active, null, active.getUnlocalizedName().substring(5));",
            "public static Block active;")
        val file = write(temp, text)
        val pass = rule().apply(temp)
        assertEquals(listOf(profile), pass.acceptedMatches, pass.toString())
        assertEquals(text.replace("GameRegistry.registerBlock(active, null, ",
            "$helper.noItem(\"$abi\", active, "), Files.readString(file))
    }

    @Test fun openTokensSideEffectsAndWrongOverloadsRejectWithoutPartialWrites() {
        val valid = "GameRegistry.registerBlock(other, name); "
        val cases = listOf(
            "GameRegistry.registerBlock(b, kind, name);",
            "GameRegistry.registerBlock(Local.shadow, name);",
            "GameRegistry.registerBlock(b, Local.class, name);",
            "GameRegistry.registerBlock(b, ItemBlock.class, name, new Object[] {});",
            "GameRegistry.registerBlock(b, (Class<? extends ItemBlock>)null, name);",
            "GameRegistry.registerBlock(b, other.getUnlocalizedName());",
            "GameRegistry.registerBlock(b, b.getUnlocalizedName().substring(6));",
            "GameRegistry.registerBlock(b, b.getUnlocalizedName().replace(\"item.\", \"\"));",
            "GameRegistry.registerBlock(b, name.trim());",
            "GameRegistry.registerBlock(b);",
            "Block result = GameRegistry.registerBlock(b, name);",
            "((GameRegistry)null).registerBlock(b, name);",
            "GameRegistry.registerBlock(b, /* preserve me */ null, name);",
            "java.util.function.BiFunction<Block, String, Block> f = GameRegistry::registerBlock;",
            "int com = 1; GameRegistry.registerBlock(b, name);"
        )
        for ((index, body) in cases.withIndex()) {
            val home = temp.resolve("negative$index")
            val input = source(valid + body, "public static class Local extends ItemBlock { public static Block shadow; public Local(Block b) { super(b); } }")
            val file = write(home, input)
            val result = rule().apply(home)
            assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() &&
                (result.refusals.isNotEmpty() || result.errors.isNotEmpty()),
                "$body: $result")
            assertEquals(input, Files.readString(file))
        }
    }

    @Test fun statisticsMustNotReinvokeAnAuthoredNameGetterAcrossFiles() {
        for ((i, factory) in listOf("", "ItemSnow.class, ", "null, ").withIndex()) {
            val root = temp.resolve("stats$i")
            val text = source("GameRegistry.registerBlock(b, " + factory + "name);")
            val file = write(root, text)
            val other = file.resolveSibling("Sample.java")
            val body = """
                package demo;
                import net.minecraft.block.Block;
                import net.minecraft.block.material.Material;
                class Sample extends Block {
                    Sample(Material m) { super(m); }
                    int reads;
                    @Override public String getUnlocalizedName() { reads++; return "tile.sample"; }
                }
                class Leaf extends Sample { Leaf(Material m) { super(m); } }
            """.trimIndent()
            Files.writeString(other, body)
            val result = rule().apply(root)
            if (factory == "null, ") {
                assertEquals(listOf(profile), result.acceptedMatches, result.toString())
                assertTrue("$helper.noItem(" in Files.readString(file))
            } else {
                assertTrue(result.refusals.isNotEmpty() && result.acceptedMatches.isEmpty() &&
                    result.changes.isEmpty(), result.toString())
                assertEquals(text, Files.readString(file))
            }
            assertEquals(body, Files.readString(other))
        }
    }

    @Test fun unrelatedAndOverloadedGetterNamesDoNotBlockRegistration() {
        val original = source("GameRegistry.registerBlock(b, name);", """
            static class Unrelated { String getUnlocalizedName() { return "independent"; } }
            static class Inherited extends Block {
                Inherited(net.minecraft.block.material.Material m) { super(m); }
                String getUnlocalizedName(int variant) { return "tile.other"; }
            }
        """.trimIndent())
        val file = write(temp, original)
        val result = rule().apply(temp)
        assertEquals(listOf(profile), result.acceptedMatches, result.toString())
        assertTrue("$helper.standard(" in Files.readString(file))
    }

    @Test fun incorrectRuntimeCannotBeAdmitted() {
        val manifest = requireNotNull(options().routeRuleInputs)
        val lines = Files.readAllLines(manifest).toMutableList()
        val wrong = Files.write(temp.resolve("wrong.jar"), byteArrayOf(1, 2, 3))
        lines[lines.lastIndex] = wrong.toString()
        val bad = Files.write(temp.resolve("profile"), lines)
        val project = temp.resolve("root")
        val input = source("GameRegistry.registerBlock(b, name);")
        val file = write(project, input)
        val result = provider.create(context, options().copy(routeRuleInputs = bad)).single().apply(project)
        assertTrue(result.changes.isEmpty() && result.acceptedMatches.isEmpty() &&
            (result.refusals.isNotEmpty() || result.errors.isNotEmpty()), result.toString())
        assertEquals(input, Files.readString(file))
    }
}
