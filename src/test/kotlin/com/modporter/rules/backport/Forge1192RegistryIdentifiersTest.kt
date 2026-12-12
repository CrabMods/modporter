package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1192RegistryIdentifiersTest {
    @TempDir lateinit var root: Path
    private fun file(path: String, body: String): Path =
        root.resolve("src/main/java/$path.java").also { it.parent.createDirectories(); it.writeText(body) }
    private val module = """
        package names;
        public class Keys {
            public static final String DOMAIN = "sample_mod";
        }
    """.trimIndent()
    private val use = """
        package example;
        import net.minecraft.core.Registry;
        import net.minecraft.core.registries.BuiltInRegistries;
        import net.minecraft.resources.ResourceLocation;
        import names.Keys;
        public class Meter {
            static final String PATH = "events/step.a-b";
            public static final ResourceLocation KEY = new ResourceLocation(Keys.DOMAIN, PATH);
            public static final ResourceLocation ALT = new ResourceLocation("else", "test_2");
            public static void write(ResourceLocation id) {
                Registry.register(BuiltInRegistries.CUSTOM_STAT, id.getPath(), id);
            }
        }
    """.trimIndent()
    private val pass = Forge1192RegistryOwners

    @Test fun literalAndProvenPeerAreOneRegistryTransaction() {
        val other = file("names/Keys", module)
        val java = file("example/Meter", use)
        val dry = pass.analyze(root)
        assertEquals(3, dry.changeCount, dry.toString())
        assertEquals(use, java.readText())
        assertEquals(dry, pass.apply(root))
        assertEquals(module, other.readText())
        assertEquals(use.replace("import net.minecraft.core.registries.BuiltInRegistries;\n", "")
            .replace("BuiltInRegistries.CUSTOM_STAT", "Registry.CUSTOM_STAT")
            .replace("new ResourceLocation", "ResourceLocation.tryBuild"), java.readText())
        assertEquals(0, pass.apply(root).changeCount)
    }

    @Test fun anUnprovenIdentifierCannotMakeAPartialChange() {
        file("names/Keys", module)
        for (body in listOf(
            use.replace("Keys.DOMAIN", "\"\""),
            use.replace("Keys.DOMAIN", "\"UPPER\""),
            use.replace("Keys.DOMAIN", "null"),
            use.replace("Keys.DOMAIN", "sideEffect()"),
            use.replace("Keys.DOMAIN", "Keys.missing"),
            use.replace("events/step.a-b", "bad:role"),
            use.replace("static final String PATH", "static String PATH"),
            use.replace("class Meter {", "class Meter { static Object ResourceLocation;"),
            use.replace("class Meter {", "class Meter { static Object Keys;"),
            use.replace("new ResourceLocation(Keys", "new /* keep */ ResourceLocation(Keys"),
            use.replace("import names.Keys;", "import names.*;"),
        )) {
            val java = file("example/Meter", body)
            val dry = pass.analyze(root)
            assertEquals(dry, pass.apply(root))
            assertEquals(0, dry.changeCount, body)
            assertEquals("forge1192-registry-constant-identifier", dry.refusals.single().ruleId)
            assertEquals(body, java.readText())
        }
    }

    @Test fun externalConstantsMustBeRealAndStable() {
        val java = file("example/Meter", use)
        for (owner in listOf(module.replace("package names", "package another"),
            module.replace("static final String", "static String"),
            module.replace("public static", "private static"),
            module.replace("\"sample_mod\"", "read()"), module.replace("sample_mod", "bad/namespace"))) {
            file("names/Keys", owner)
            val dry = pass.analyze(root)
            assertEquals(dry, pass.apply(root))
            assertTrue(dry.refusals.isNotEmpty())
            assertEquals(use, java.readText())
        }
        file("names/Keys", module)
        file("other/Source", "package net.minecraft.resources; class ResourceLocation {}")
        assertContains(pass.apply(root).refusals.single().reason, "net.minecraft.resources.ResourceLocation")
        assertEquals(use, java.readText())
    }

    @Test fun noGlobalConstructorRewrite() {
        val skipped = use.replace("BuiltInRegistries.CUSTOM_STAT", "Registry.CUSTOM_STAT")
            .replace("import net.minecraft.core.registries.BuiltInRegistries;\n", "")
        val java = file("example/Meter", skipped)
        assertEquals(0, pass.apply(root).changeCount)
        assertEquals(skipped, java.readText())
    }
}
