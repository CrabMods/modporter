package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoute
import com.modporter.routes.RouteStatus
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ForgeTypedStackCountPassTest {
    @TempDir lateinit var temp: Path
    private val provider = Forge189ToForge1122RulePackProvider()
    private val profile = ForgeTypedStackCountPass.profile
    private val context = MigrationRoute("test", "forge@1.8.9", "forge@1.12.2",
        listOf("forge189-forge1122"), "", RouteStatus.EXPERIMENTAL).let {
        MigrationContext(it, PlatformProfiles.get(it.source), PlatformProfiles.get(it.target), allowExperimental = true)
    }
    private fun options(): PipelineOptions {
        val manifest = System.getenv("MODPORTER_FORGE189_STACK_COUNT_INPUTS")
        val catalog = System.getenv("MODPORTER_FORGE189_STACK_COUNT_CATALOG")
        assumeTrue(!manifest.isNullOrBlank() && !catalog.isNullOrBlank())
        return PipelineOptions(portCandidates = PortCandidateCatalog.load(Path.of(requireNotNull(catalog))),
            routeRuleInputs = Path.of(requireNotNull(manifest)), validatedRouteRuleInputProfile = profile)
    }
    private fun rule(options: PipelineOptions = options()) = provider.create(context, options).single()
    private val prefix = ForgeTypedStackCountPass.helper + ".read(\"" + ForgeTypedStackCountPass.abi + "\", "
    private fun call(code: String) = "$prefix$code)"
    private val header = "package sample;\nimport net.minecraft.item.ItemStack;\n"
    private val simple = "int get(ItemStack item) { return item.stackSize; }"
    private fun sources(tag: String, body: String, other: String = simple): Path {
        val root = temp.resolve(tag)
        val base = Files.createDirectories(root.resolve("src/main/java/sample"))
        Files.writeString(base.resolve("A.java"), header + "class A { $other }\n")
        Files.writeString(base.resolve("B.java"), (header + "class B {\n$body\n}\n").replace("\n", "\r\n"))
        return root
    }
    private fun files(root: Path) = listOf("A", "B").associate {
        val p = root.resolve("src/main/java/sample/$it.java")
        p to Files.readString(p)
    }
    private fun held(root: Path, config: PipelineOptions = options()) {
        val before = files(root)
        val r = rule(config).apply(root)
        assertTrue(r.acceptedMatches.isEmpty() && r.changes.isEmpty() &&
            (r.errors.isNotEmpty() || r.refusals.isNotEmpty()), r.toString())
        assertEquals(before, files(root))
    }

    @Test fun selectableOnlyWithMatchingCatalogAndProfile() {
        assertTrue(profile in provider.routeRuleInputProfiles)
        assertTrue(provider.create(context, PipelineOptions()).none { profile in it.registeredRuleIds })
        assertFailsWith<IllegalArgumentException> {
            provider.create(context, PipelineOptions(routeRuleInputs = temp, validatedRouteRuleInputProfile = profile))
        }
        for (other in listOf(null, ForgeNativeEventSlots.stackProfile, ForgeTypedDecorationSlots.profile,
            ForgeTypedItemTooltipPass.profile)) {
            assertFailsWith<IllegalArgumentException> { provider.create(context, options().copy(validatedRouteRuleInputProfile = other)) }
        }
        assertEquals(setOf(profile), rule().registeredRuleIds)
    }

    @Test fun sideEffectsNestedReadsAndOverloadsStayInOrder() {
        val body = """
            ItemStack field;
            ItemStack[] byIndex;
            int pos;
            ItemStack select(int n) { return byIndex[n]; }
            int limit(long v) { return -1; }
            int limit(int v) { return v; }
            int get(ItemStack item, int k) {
                return item != null && item.stackSize > 0 ? limit(select(field.stackSize).stackSize)
                    : Math.min(k, byIndex[pos++].stackSize);
            }
        """.trimIndent()
        val root = sources("reads", body)
        val pass = rule()
        val before = files(root)
        val dry = pass.analyze(root)
        assertEquals(List(5) { profile }, dry.acceptedMatches, dry.toString())
        assertEquals(before, files(root))
        val result = pass.apply(root)
        assertEquals(dry.acceptedMatches, result.acceptedMatches, result.toString())
        assertEquals(2, result.changes.size)
        val after = files(root)
        for ((p, text) in before) {
            val expected = text.replace("item.stackSize", call("item"))
                .replace("select(field.stackSize).stackSize", call("select(" + call("field") + ")"))
                .replace("byIndex[pos++].stackSize", call("byIndex[pos++]"))
            assertEquals(expected, after.getValue(p))
        }
        assertFalse(Files.exists(root.resolve("modporter-runtime")))
        val second = pass.apply(root)
        assertTrue(second.errors.isEmpty() && second.refusals.isEmpty() && second.changes.isEmpty(), second.toString())
        assertEquals(after, files(root))
    }

    @Test fun onlyResolvedNativeFieldAccessesChange() {
        val body = """
            static class Own { int stackSize; }
            String example = "item.stackSize";
            int read(Own other, ItemStack item) {
                // item.stackSize
                return other.stackSize + (item).stackSize;
            }
        """.trimIndent()
        val root = sources("foreign", body, "int stackSize;")
        val before = files(root)
        val r = rule().apply(root)
        assertEquals(listOf(profile), r.acceptedMatches, r.toString())
        assertEquals(before.mapValues { it.value.replace("(item).stackSize", call("(item)")) }, files(root))
    }

    @Test fun neverCommitsEarlierReadsIfOneSlotIsMutated() {
        listOf("item.stackSize = 2", "item.stackSize += 1", "(item.stackSize)++",
            "--item.stackSize").forEachIndexed { i, statement ->
            held(sources("write$i", "void edit(ItemStack item) { $statement; }"))
        }
    }

    @Test fun notAnInventoryOrGenericProducerMigration() {
        held(sources("split", "ItemStack cut(ItemStack x) { return x.splitStack(x.stackSize); }"))
        held(sources("generic", "<T> ItemStack pick(T x) {return null;} int read(){return pick(2).stackSize;}"))
        held(sources("boundary", "int read(ItemStack x) {return x /*keep*/.stackSize;}"))
        held(sources("cast", "int read(Object x) {return ((ItemStack) x).stackSize;}"))
    }

    @Test fun validatesReentryOwnerAndCompilerRoles() {
        held(sources("forged", simple.replace("item.stackSize", call("item").replace("/2", "/3")),
            simple.replace("item.stackSize", call("item"))))
        val config = options()
        val rows = Files.readAllLines(requireNotNull(config.routeRuleInputs)).toMutableList()
        java.util.Collections.swap(rows, 1, 2)
        val altered = Files.writeString(temp.resolve("swapped.txt"), rows.joinToString("\n") + "\n")
        held(sources("roles", simple), config.copy(routeRuleInputs = altered))
        val shadow = sources("shadow", simple)
        Files.writeString(shadow.resolve("src/main/java/Foreign.java"), "package com.modporter.shadow; class Foreign {}")
        held(shadow)
        val binary = sources("embedded", simple)
        Files.writeString(binary.resolve("other.class"), "not a class")
        held(binary)
    }
}
