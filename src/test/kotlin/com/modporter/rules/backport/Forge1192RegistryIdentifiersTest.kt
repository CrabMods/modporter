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

    private fun serialized(argument: String) = use.replace("Keys.DOMAIN, PATH", argument)
        .replace("new ResourceLocation(\"else\", \"test_2\")", "KEY")

    private fun retarget(body: String) = body.replace("import net.minecraft.core.registries.BuiltInRegistries;\n", "")
        .replace("BuiltInRegistries.CUSTOM_STAT", "Registry.CUSTOM_STAT")

    @Test fun serializedLiteralKeepsItsArgumentAndFieldPosition() {
        file("names/Keys", module)
        for (argument in listOf("\"x:y\"", "/* keep */ \"sample_mod:events/step.a-b\"")) {
            val body = serialized(argument)
            val java = file("example/Meter", body)
            val dry = pass.analyze(root)
            assertEquals(2, dry.changeCount, dry.toString())
            assertEquals(body, java.readText())
            assertEquals(dry, pass.apply(root))
            assertEquals(retarget(body).replace("new ResourceLocation(", "ResourceLocation.tryParse("), java.readText())
            assertEquals(0, pass.apply(root).changeCount)
        }
    }

    @Test fun implicitAndInvalidIdentifiersKeepTheirConstructor() {
        file("names/Keys", module)
        for (id in listOf("", "path", ":path", "x:", "x::y", "Upper:path", "x:bad path", "x/y:z", "s:\\141")) {
            val body = serialized("\"$id\"")
            val java = file("example/Meter", body)
            assertEquals(1, pass.apply(root).changeCount, body)
            assertEquals(retarget(body), java.readText())
        }
    }

    @Test fun noArgumentEvaluationMovesAheadOfResourceLocationInitialization() {
        val peer = module.replace("sample_mod", "sample_mod:path")
            .replace("class Keys {", "class Keys { public static String next() { return DOMAIN; }")
        val other = file("names/Keys", peer)
        for (argument in listOf("Keys.next()", "Keys.DOMAIN", "PATH", "\"x:\" + \"y\"", "(\"x:y\")")) {
            val body = serialized(argument).replace("events/step.a-b", "sample_mod:path")
            val java = file("example/Meter", body)
            assertEquals(1, pass.apply(root).changeCount, body)
            assertEquals(retarget(body), java.readText())
            assertEquals(peer, other.readText())
        }
    }

    @Test fun noUnrelatedOrShadowedSerializedReceiver() {
        file("names/Keys", module)
        val direct = serialized("\"x:y\"")
        for (body in listOf(
            direct.replace("class Meter {", "class Meter { static Object ResourceLocation;"),
            direct.replace("new ResourceLocation", "new /* keep */ ResourceLocation"),
        )) {
            val java = file("example/Meter", body)
            assertEquals(1, pass.apply(root).changeCount, body)
            assertEquals(retarget(body), java.readText())
        }
        val unrelated = retarget(direct)
        val java = file("example/Meter", unrelated)
        assertEquals(0, pass.apply(root).changeCount)
        assertEquals(unrelated, java.readText())
    }

    private val location = "net.minecraft.resources.ResourceLocation"
    private fun qualified(arguments: String) = serialized(arguments)
        .replace("import $location;\n", "")
        .replace("ResourceLocation", location)

    private val defaultBuild = """
        plugins {
            id 'java'
            id 'net.minecraftforge.gradle' version '[6.0,6.2)'
        }
        minecraft {
            mappings channel: mapping_channel, version: mapping_version
        }
        dependencies {
            minecraft "net.minecraftforge:forge:${'$'}{minecraft_version}-${'$'}{forge_version}"
        }
    """.trimIndent() + "\n"

    private fun defaultProject() {
        root.resolve("settings.gradle").writeText("rootProject.name = 'example'\n")
        root.resolve("build.gradle").writeText(defaultBuild)
        root.resolve("gradle.properties").writeText(
            "minecraft_version=1.20.1\nforge_version=47.3.0\nmapping_channel=official\nmapping_version=1.20.1\n"
        )
    }

    @Test fun explicitTwoLiteralOwnerOnlyInARegistryTransaction() {
        defaultProject()
        file("names/Keys", module)
        for (args in listOf("\"sample_mod\", \"events/step.a-b\"", "/* keep */ \"a.b-2\", \"p/a_0\"")) {
            val body = qualified(args)
            val java = file("example/Meter", body)
            val dry = pass.analyze(root)
            assertEquals(2, dry.changeCount, dry.toString())
            assertEquals(body, java.readText())
            assertEquals(dry, pass.apply(root))
            assertEquals(retarget(body).replace("new $location(", "$location.tryBuild("), java.readText())
            assertEquals(0, pass.apply(root).changeCount)
        }
    }

    @Test fun qualifiedFactoryDoesNotCaptureAFieldNamedLikeThePackage() {
        file("names/Keys", module)
        val body = qualified("\"x\", \"y\"").replace("class Meter {", "class Meter { static final int net = 0;")
        val java = file("example/Meter", body)
        assertEquals(1, pass.apply(root).changeCount)
        assertEquals(retarget(body), java.readText())
    }

    @Test fun qualifiedConstructorKeepsInvalidAndNonLiteralArguments() {
        val peer = module.replace("class Keys {", "class Keys { public static String next() { return DOMAIN; }")
        val other = file("names/Keys", peer)
        for (args in listOf(
            "\"\", \"y\"", "\"X\", \"y\"", "\"x\", \"\"", "\"x\", \"y:z\"", "\"x\", \"\\141\"",
            "Keys.next(), \"y\"", "Keys.DOMAIN, PATH", "\"x\", PATH",
        )) {
            val body = qualified(args)
            val java = file("example/Meter", body)
            assertEquals(1, pass.apply(root).changeCount, body)
            assertEquals(retarget(body), java.readText())
            assertEquals(peer, other.readText())
        }
    }

    @Test fun qualifiedSerializedLiteralStaysInTheRegistryTransaction() {
        defaultProject()
        file("names/Keys", module)
        for (argument in listOf("\"x:y\"", "/* retain */ \"sample_mod:events/step.a-b\"")) {
            val body = qualified(argument)
            val java = file("example/Meter", body)
            val dry = pass.analyze(root)
            assertEquals(2, dry.changeCount, dry.toString())
            assertEquals(body, java.readText())
            assertEquals(dry, pass.apply(root))
            assertEquals(retarget(body).replace("new $location(", "$location.tryParse("), java.readText())
            assertEquals(0, pass.apply(root).changeCount)
            val unrelated = retarget(body)
            file("example/Meter", unrelated)
            assertEquals(0, pass.apply(root).changeCount)
            assertEquals(unrelated, java.readText())
        }
    }

    @Test fun qualifiedSerializedIdNeedsAClosedDefaultLayout() {
        file("names/Keys", module)
        val body = qualified("\"x:y\"")
        held(body, "default Java layout")
        defaultProject()
        val build = root.resolve("build.gradle")
        val script = defaultBuild + "sourceSets.main.java.srcDir 'build/generated'\n"
        build.writeText(script)
        held(body, "default Java layout")
        assertEquals(script, build.readText())
    }

    @Test fun qualifiedSerializedFactoryRequiresAnExplicitValidLiteral() {
        defaultProject()
        val peer = module.replace("sample_mod", "sample_mod:path")
            .replace("class Keys {", "class Keys { public static String next() { return DOMAIN; }")
        val other = file("names/Keys", peer)
        for (argument in listOf(
            "\"path\"", "\":path\"", "\"x:\"", "\"x::y\"", "\"X:y\"", "\"a/b:c\"",
            "\"x:\\141\"", "\"x:\" + \"y\"", "(\"x:y\")", "Keys.DOMAIN", "Keys.next()", "PATH",
        )) {
            val body = qualified(argument).replace("events/step.a-b", "sample_mod:path")
            val java = file("example/Meter", body)
            assertEquals(1, pass.apply(root).changeCount, body)
            assertEquals(retarget(body), java.readText())
            assertEquals(peer, other.readText())
        }
    }

    @Test fun qualifiedSerializedReceiverCannotCaptureALocalPackageRoot() {
        defaultProject()
        file("names/Keys", module)
        val body = qualified("\"x:y\"")
        for (kept in listOf(
            body.replace("class Meter {", "class Meter { static final int net = 0;"),
            body.replace("new $location", "new /* keep */ $location"),
        )) {
            val java = file("example/Meter", kept)
            assertEquals(1, pass.apply(root).changeCount, kept)
            assertEquals(retarget(kept), java.readText())
        }
        val owner = shadow.replace("String namespace, String path", "String serialized")
        val peer = file("example/net", "package example;\n$owner")
        held(body, "Registry declaration not owned by the SDK")
        assertEquals("package example;\n$owner", peer.readText())
    }

    @Test fun qualifiedSerializedAndPairChooseTheirOwnFactories() {
        defaultProject()
        file("names/Keys", module)
        val body = qualified("\"x:y\"").replace(" ALT = KEY;", " ALT = new $location(\"x\", \"z\");")
        val java = file("example/Meter", body)
        val dry = pass.analyze(root)
        assertEquals(3, dry.changeCount, dry.toString())
        assertEquals(dry, pass.apply(root))
        assertEquals(retarget(body)
            .replace("new $location(\"x:y\")", "$location.tryParse(\"x:y\")")
            .replace("new $location(\"x\", \"z\")", "$location.tryBuild(\"x\", \"z\")"), java.readText())
    }

    @Test fun noUnrelatedOrCommentedQualifiedConstructorChanges() {
        file("names/Keys", module)
        val direct = qualified("\"x\", \"y\"")
        val commented = direct.replace("new $location", "new /* keep */ $location")
        val java = file("example/Meter", commented)
        assertEquals(1, pass.apply(root).changeCount)
        assertEquals(retarget(commented), java.readText())
        val unrelated = retarget(direct)
        file("example/Meter", unrelated)
        assertEquals(0, pass.apply(root).changeCount)
        assertEquals(unrelated, java.readText())
    }

    private val shadow = """
        final class net {
            static final class minecraft {
                static final class resources {
                    static final class ResourceLocation {
                        ResourceLocation(String namespace, String path) {}
                    }
                }
            }
        }
    """.trimIndent()

    private fun held(body: String, reason: String) {
        val java = file("example/Meter", body)
        val dry = pass.analyze(root)
        assertEquals(0, dry.changeCount, dry.toString())
        assertContains(dry.refusals.single().reason, reason)
        assertEquals(dry, pass.apply(root))
        assertEquals(body, java.readText())
    }

    @Test fun rootTypeInUnitOrPackageBelongsToProject() {
        defaultProject()
        file("names/Keys", module)
        val body = qualified("\"x\", \"y\"")
        val reason = "Registry declaration not owned by the SDK"
        held(body + "\n" + shadow, reason)
        val peer = file("example/net", "package example;\n$shadow")
        held(body, reason)
        assertEquals("package example;\n$shadow", peer.readText())
    }

    @Test fun customSourceRootsAreNotCoveredByTheDefaultCensus() {
        defaultProject()
        file("names/Keys", module)
        for (dir in listOf("build/generated", "src/generated/java")) {
            val peer = root.resolve("$dir/example/net.java")
            peer.parent.createDirectories()
            peer.writeText("package example;\n$shadow")
            val script = defaultBuild + "sourceSets.main.java.srcDir '$dir'\n"
            root.resolve("build.gradle").writeText(script)
            held(qualified("\"x\", \"y\""), "default Java layout")
            assertEquals(script, root.resolve("build.gradle").readText())
            assertEquals("package example;\n$shadow", peer.readText())
        }
    }

    @Test fun noImplicitDefaultFromMissingOrOpenConfiguration() {
        file("names/Keys", module)
        val body = qualified("\"x\", \"y\"")
        held(body, "default Java layout")
        defaultProject()
        val nested = defaultBuild.replace("minecraft {\n", "minecraft {\n    sourceSets.main.java.srcDir 'extra'\n")
        val build = root.resolve("build.gradle")
        build.writeText(nested)
        held(body, "default Java layout")
        build.writeText(defaultBuild)
        root.resolve("settings.gradle").writeText("include 'other'\n")
        held(body, "default Java layout")
    }

    @Test fun extraBuildProofDoesNotGateTheExistingImportPaths() {
        file("names/Keys", module)
        root.resolve("build.gradle").writeText("apply from: 'extra.gradle'\n")
        for ((body, factory) in listOf(use to "tryBuild", serialized("\"x:y\"") to "tryParse")) {
            val java = file("example/Meter", body)
            val dry = pass.analyze(root)
            assertEquals(if (body == use) 3 else 2, dry.changeCount)
            assertEquals(dry, pass.apply(root))
            assertEquals(retarget(body).replace("new ResourceLocation(", "ResourceLocation.$factory("), java.readText())
        }
    }

    private fun mixed(arguments: String) =
        serialized(arguments).replace("new ResourceLocation(", "new $location(")

    @Test fun importedFieldKeepsTheQualifiedPairReceiver() {
        defaultProject()
        val other = file("names/Keys", module)
        for (args in listOf("\"sample_mod\", \"events/step.a-b\"", "/* keep */ \"ab.c\", \"d/e\"")) {
            val body = mixed(args)
            val java = file("example/Meter", body)
            val dry = pass.analyze(root)
            assertEquals(2, dry.changeCount, dry.toString())
            assertEquals(body, java.readText())
            assertEquals(dry, pass.apply(root))
            assertEquals(retarget(body).replace("new $location(", "$location.tryBuild("), java.readText())
            assertEquals(module, other.readText())
            assertEquals(0, pass.apply(root).changeCount)
        }
    }

    @Test fun mixedPairRejectsAmbiguousOrShadowedNames() {
        defaultProject()
        file("names/Keys", module)
        val raw = mixed("\"x\", \"y\"")
        for (body in listOf(
            raw.replace("class Meter {", "class Meter { private static final int net = 0;"),
            raw.replace("class Meter {", "class Meter { static Object ResourceLocation;"),
            raw.replace("import $location;", "import other.ResourceLocation;"),
            raw.replace("import $location;", "import net.minecraft.resources.*;"),
            raw.replace("import $location;", "import $location;\nimport $location;"),
            raw.replace("new $location(", "new /* keep */ $location("),
        )) {
            val java = file("example/Meter", body)
            val dry = pass.analyze(root)
            assertEquals(1, dry.changeCount, body)
            assertEquals(dry, pass.apply(root))
            assertEquals(retarget(body), java.readText())
        }
    }

    @Test fun mixedPairDoesNotMoveEvaluationOrHideFailure() {
        defaultProject()
        val peer = module.replace("class Keys {", "class Keys { public static String next() { return DOMAIN; }")
        val other = file("names/Keys", peer)
        for (args in listOf(
            "Keys.next(), \"y\"", "\"x\", PATH", "Keys.DOMAIN, PATH",
            "\"\", \"y\"", "\"UPPER\", \"y\"", "\"x\", \"bad:role\"",
            "\"x\", \"\\141\"", "\"x:y\"",
        )) {
            val body = mixed(args)
            val java = file("example/Meter", body)
            assertEquals(1, pass.apply(root).changeCount, body)
            assertEquals(retarget(body), java.readText())
            assertEquals(peer, other.readText())
        }
    }

    @Test fun mixedPairRequiresTheCompleteDefaultLayout() {
        file("names/Keys", module)
        val body = mixed("\"x\", \"y\"")
        held(body, "default Java layout")
        defaultProject()
        val extra = defaultBuild + "sourceSets.main.java.srcDir 'build/generated'\n"
        root.resolve("build.gradle").writeText(extra)
        held(body, "default Java layout")
        assertEquals(extra, root.resolve("build.gradle").readText())
    }

    @Test fun mixedPairStillRequiresBothTheTransactionAndSdkOwner() {
        defaultProject()
        file("names/Keys", module)
        val body = mixed("\"x\", \"y\"")
        val unrelated = retarget(body)
        val java = file("example/Meter", unrelated)
        assertEquals(0, pass.apply(root).changeCount)
        assertEquals(unrelated, java.readText())
        val owner = "package net.minecraft.resources; class ResourceLocation {}"
        val peer = file("other/Source", owner)
        held(body, "Registry declaration not owned by the SDK")
        assertEquals(owner, peer.readText())
    }

    @Test fun noGlobalConstructorRewrite() {
        val skipped = use.replace("BuiltInRegistries.CUSTOM_STAT", "Registry.CUSTOM_STAT")
            .replace("import net.minecraft.core.registries.BuiltInRegistries;\n", "")
        val java = file("example/Meter", skipped)
        assertEquals(0, pass.apply(root).changeCount)
        assertEquals(skipped, java.readText())
    }
}
