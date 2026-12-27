package com.modporter.rules.fabric1192to1201

import com.modporter.core.pipeline.PipelineResult
import com.modporter.report.ReportGenerator
import com.modporter.rules.fabric1192to1201.Fabric1192Install.Step
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Fabric1192MigrationTest {
    @TempDir
    lateinit var tempDir: Path

    private fun tiny(version: String) = (
        "tiny\t2\t0\tintermediary\tnamed\n" +
            "c\tnet/minecraft/class_${if (version.startsWith("1.19")) "1" else "2"}\tnet/minecraft/item/ArmorMaterial\n" +
            "\tm\t()I\tmethod_1\tgetEnchantability\n"
        ).toByteArray()

    private fun digest(path: Path): String = java.util.HexFormat.of().formatHex(
        java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
    )

    private fun pairedSdk(recipes: Boolean = false, mappingFault: String = ""): Fabric1192SdkContext {
        fun fixture(target: Boolean): Path {
            val dir = Files.createDirectories(tempDir.resolve(if (target) "target-sdk" else "source-sdk"))
            val param = if (target) "ArmorItem.Type" else "net.minecraft.entity.EquipmentSlot"
            val protection = if (target) "getProtection" else "getProtectionAmount"
            val nested = if (target) """
                public enum Type {
                    HELMET, CHESTPLATE, LEGGINGS, BOOTS;
                    public net.minecraft.entity.EquipmentSlot getEquipmentSlot() { throw new AssertionError(); }
                }
            """ else ""
            val sources = mapOf(
                "EquipmentSlot" to """
                    package net.minecraft.entity;
                    public enum EquipmentSlot {
                        MAINHAND, OFFHAND, FEET, LEGS, CHEST, HEAD;
                        public int getEntitySlotId() { throw new AssertionError(); }
                    }
                """,
                "ArmorMaterial" to """
                    package net.minecraft.item;
                    public interface ArmorMaterial {
                        int getDurability($param slot);
                        int $protection($param slot);
                    }
                """,
                "Item" to "package net.minecraft.item; public class Item { public static class Settings {} }",
                "ArmorItem" to """
                    package net.minecraft.item;
                    public class ArmorItem extends Item {
                        $nested
                        public ArmorItem(ArmorMaterial material, $param slot, Settings settings) {}
                    }
                """,
            )
            val registry = if (target) "net.minecraft.registry" else "net.minecraft.util.registry"
            val argument = if (target) "$registry.DynamicRegistryManager registries" else ""
            val recipeSources = if (!recipes) emptyMap() else mapOf(
                "ItemStack" to "package net.minecraft.item; public class ItemStack {}",
                "TagKey" to "package ${if (target) "net.minecraft.registry.tag" else "net.minecraft.tag"}; public final class TagKey<T> {}",
                "Recipe" to """
                    package net.minecraft.recipe;
                    public interface Recipe<T> { net.minecraft.item.ItemStack getOutput($argument); }
                """,
                "RecipeManager" to "package net.minecraft.recipe; public class RecipeManager {}",
                "DynamicRegistryManager" to """
                    package $registry;
                    public interface DynamicRegistryManager { interface Immutable extends DynamicRegistryManager {} }
                """,
                "MinecraftServer" to """
                    package net.minecraft.server;
                    public abstract class MinecraftServer {
                        public abstract net.minecraft.recipe.RecipeManager getRecipeManager();
                        public abstract $registry.DynamicRegistryManager.Immutable getRegistryManager();
                    }
                """,
                "Event" to "package net.fabricmc.fabric.api.event; public interface Event<T> { void register(T callback); }",
                "ServerLifecycleEvents" to """
                    package net.fabricmc.fabric.api.event.lifecycle.v1;
                    public class ServerLifecycleEvents {
                        public interface ServerStarted { void onServerStarted(net.minecraft.server.MinecraftServer server); }
                        public static final net.fabricmc.fabric.api.event.Event<ServerStarted> SERVER_STARTED = null;
                    }
                """,
            )
            val files = (sources + recipeSources).map { (name, text) ->
                dir.resolve("$name.java").also { it.writeText(text) }.toString()
            }
            val compiler = javax.tools.ToolProvider.getSystemJavaCompiler()
            assertEquals(0, compiler.run(null, null, null, "-d", dir.toString(), *files.toTypedArray()))
            val jar = dir.resolveSibling("${dir.fileName}.jar")
            java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { out ->
                Files.walk(dir).use { paths ->
                    paths.filter { it.toString().endsWith(".class") }.forEach { path ->
                        out.putNextEntry(java.util.jar.JarEntry(dir.relativize(path).toString().replace('\\', '/')))
                        Files.copy(path, out)
                        out.closeEntry()
                    }
                }
            }
            return jar
        }
        fun artifact(path: Path): String {
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
            return """{"path":"${path.fileName}","sha256":"${java.util.HexFormat.of().formatHex(hash)}"}"""
        }
        val yarnDigests = mutableListOf<String>()
        fun yarn(version: String): String {
            val target = version.startsWith("1.20")
            val filename = if (target && mappingFault == "renamed") "yarn-1.20.1+build.11-v2.jar" else "yarn-$version-v2.jar"
            val jar = tempDir.resolve(filename)
            java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(java.util.jar.JarEntry("mappings/mappings.tiny"))
                out.write(when {
                    target && mappingFault == "malformed" -> version.toByteArray()
                    target && mappingFault == "header-only" -> "tiny\t2\t0\tintermediary\tnamed\n".toByteArray()
                    target && mappingFault == "wrong-namespace" -> "tiny\t2\t0\tofficial\tnamed\nc\ta\tb\n".toByteArray()
                    else -> tiny(version)
                })
                out.closeEntry()
            }
            yarnDigests.add(digest(jar))
            if (target && mappingFault == "substituted") {
                Files.copy(tempDir.resolve("yarn-1.19.2+build.28-v2.jar"), jar, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
            if (target && mappingFault == "duplicate") {
                val extra = Files.copy(jar, tempDir.resolve("second.jar"))
                return "${artifact(jar)}, ${artifact(extra)}"
            }
            return artifact(jar)
        }
        fun mod(id: String, version: String): String {
            val jar = tempDir.resolve("$id.jar")
            java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { out ->
                out.putNextEntry(java.util.jar.JarEntry("fabric.mod.json"))
                out.write("""{"id":"$id","version":"$version"}""".toByteArray())
                out.closeEntry()
            }
            return artifact(jar)
        }
        val lock = tempDir.resolve("sdk-lock.json")
        lock.writeText(
            """
            {
              "schema":"modporter.sdk-pair.v1", "route":"fabric-1.19.2-to-fabric-1.20.1",
              "source":${artifact(fixture(false))}, "target":${artifact(fixture(true))},
              "sourceClasspath":[${yarn("1.19.2+build.28")}],
              "targetClasspath":[${yarn("1.20.1+build.10")}, ${mod("fabricloader", "0.16.10")}, ${mod("fabric-api", "0.92.6+1.20.1")}]
            }
            """.trimIndent()
        )
        val route = com.modporter.routes.MigrationRoute(
            id = "fabric-1.19.2-to-fabric-1.20.1", from = "fabric@1.19.2", to = "fabric@1.20.1",
            rulePacks = listOf("fabric1192-fabric1201"), validationProfile = "fabric-1.20.1",
            status = com.modporter.routes.RouteStatus.EXPERIMENTAL,
        )
        val context = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfile("fabric@1.19.2", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.19.2", ">=0.14.21", 10, 9),
            target = com.modporter.platforms.PlatformProfile("fabric@1.20.1", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.20.1", ">=0.14.21", 15, 15),
        )
        return Fabric1192SdkContext(com.modporter.registry.SdkPair.resolve(lock, context),
            yarnPins = Fabric1192YarnPins(yarnDigests.first(), yarnDigests.last()))
    }

    private fun splitProject(name: String): Path {
        val root = tempDir.resolve(name)
        writeProject(root, emptyMap(), mappingsLine =
            "mappings \"net.fabricmc:yarn:\${project.minecraft_version}+build.\${project.yarn_build}:v2\"")
        val props = root.resolve("gradle.properties")
        props.writeText(props.readText().replace("yarn_mappings=1.19.2+build.28", "yarn_build=28"))
        return root
    }

    @Test
    fun `split coordinates reject renamed duplicate substituted and malformed mappings`() {
        for (fault in listOf("renamed", "duplicate", "substituted", "malformed", "header-only", "wrong-namespace")) {
            val root = splitProject(fault)
            val sdk = pairedSdk(mappingFault = fault)
            val before = snapshotProjectFiles(root)
            val failed = Fabric1192GradleBuildPass(sdk).apply(root)
            assertTrue(failed.refusals.any { it.ruleId == "fabric1192.yarn-build" }, fault)
            assertEquals(before, snapshotProjectFiles(root))
        }
    }

    @Test
    fun `independent SDK pins reject valid looking untrusted Tiny rows`() {
        val sdk = Fabric1192SdkContext(pairedSdk().sdkPair)
        val root = splitProject("untrusted")
        val before = snapshotProjectFiles(root)
        val failed = Fabric1192GradleBuildPass(sdk).apply(root)
        assertTrue(failed.refusals.any { it.ruleId == "fabric1192.yarn-build" })
        assertEquals(before, snapshotProjectFiles(root))
    }

    @Test
    fun `computed property readers and escaped duplicate effective keys refuse without writing`() {
        val sdk = pairedSdk()
        val cases = listOf(
            "build.gradle" to """version = project.property("yarn_" + "build")""",
            "settings.gradle" to """def x = providers.gradleProperty(key)""",
            "build.gradle" to """version = project["yarn_" + "build"]""",
            "build.gradle" to """version = "${'$'}{findProperty('yarn_' + 'build')}" """,
            "build.gradle" to "project.minecraft_version = '1.19.2'",
            "gradle.properties" to "yarn\\u005fbuild=29",
            "gradle.properties" to "yarn_\\\n  build:29",
            "gradle.properties" to "minecraft_version 1.19.2",
        )
        for ((i, case) in cases.withIndex()) {
            val root = splitProject("effective-$i")
            val file = root.resolve(case.first)
            file.writeText((if (Files.exists(file)) file.readText() else "") + case.second + "\n")
            val before = snapshotProjectFiles(root)
            val failed = Fabric1192GradleBuildPass(sdk).apply(root)
            assertTrue(failed.refusals.any { it.ruleId == "fabric1192.yarn-build" }, case.toString())
            assertEquals(before, snapshotProjectFiles(root))
        }
        val root = splitProject("independent")
        root.resolve("settings.gradle").writeText("def x = project.property('other') // project.property(key)\n")
        val pass = Fabric1192GradleBuildPass(sdk)
        assertTrue(pass.apply(root).refusals.isEmpty())
        assertTrue(pass.apply(root).changes.isEmpty())
    }

    @Test
    fun `mapping detection and source roots ignore documentation and unrelated scopes`() {
        val root = tempDir.resolve("scoped")
        writeProject(root, emptyMap())
        val build = root.resolve("build.gradle")
        val extra = Files.createDirectories(root.resolve("extra"))
        val another = Files.createDirectories(root.resolve("another"))
        Files.createDirectories(root.resolve("decoy"))
        build.writeText(build.readText() + """
            // mappings loom.officialMojangMappings()
            def doc = "mappings loom.officialMojangMappings()"
            unrelated { java.srcDir("decoy") }
            sourceSets {
                named("test") { java.srcDir("decoy") }
                getByName("main") { java.srcDir("another") }
            }
            sourceSets.main.java.srcDirs += ["extra"]
        """.trimIndent() + "\n")
        val info = Fabric1192ProjectLayout.inspect(root)
        assertEquals(Fabric1192ProjectLayout.MappingMode.YARN, info.mappingMode)
        assertEquals(listOf(root.resolve("src/main/java"), extra, another), info.javaRoots)
        build.writeText(build.readText() + "repositories {\n")
        val before = snapshotProjectFiles(root)
        assertTrue(Fabric1192GradleBuildPass(pairedSdk()).apply(root).refusals.isNotEmpty())
        assertEquals(before, snapshotProjectFiles(root))
    }

    @Test
    fun `split Yarn mapping uses the locked build number and refuses ambiguity atomically`() {
        val sdk = pairedSdk()
        val mappings = "mappings \"net.fabricmc:yarn:\${project.minecraft_version}+build.\${project.yarn_build}:v2\""
        fun project(name: String, line: String = mappings, extra: String = ""): Path {
            val root = tempDir.resolve(name)
            writeProject(root, emptyMap(), mappingsLine = line)
            val props = root.resolve("gradle.properties")
            props.writeText(props.readText().replace("yarn_mappings=1.19.2+build.28", "yarn_build=28"))
            val build = root.resolve("build.gradle")
            build.writeText(build.readText() + "// $mappings\n" + extra)
            return root
        }
        val positive = project("split")
        val result = Fabric1192GradleBuildPass(sdk).apply(positive)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(1, result.changes.count { it.ruleId == "fabric1192.yarn-build" })
        assertTrue("yarn_build=10" in positive.resolve("gradle.properties").readText())
        assertTrue("// $mappings" in positive.resolve("build.gradle").readText())

        val unrelated = project("unrelated", "mappings \"net.fabricmc:yarn:1.19.2+build.28:v2\"")
        assertTrue(Fabric1192GradleBuildPass(sdk).apply(unrelated).refusals.isEmpty())
        assertTrue("yarn_build=28" in unrelated.resolve("gradle.properties").readText())
        for (root in listOf(
            project("computed", mappings.replace("yarn_build}", "yarn_build + 1}")),
            project("shared", extra = "version = project.yarn_build\n"),
            project("duplicate").also { Files.writeString(it.resolve("gradle.properties"), "yarn_build=28\n", java.nio.file.StandardOpenOption.APPEND) },
            project("missing-sdk"),
        )) {
            val before = Files.walk(root).use { paths ->
                paths.filter { Files.isRegularFile(it) }.toList().associateWith { it.readText() }
            }
            val pair = if (root.fileName.toString() == "missing-sdk") Fabric1192SdkContext() else sdk
            val failed = Fabric1192GradleBuildPass(pair).apply(root)
            assertTrue(failed.refusals.any { it.ruleId == "fabric1192.yarn-build" }, root.fileName.toString())
            before.forEach { (path, text) -> assertEquals(text, path.readText()) }
        }
    }

    @Test
    fun `literal Minecraft and Yarn dependencies use the paired SDK in both dialects`() {
        val sdk = pairedSdk()
        for (kotlin in listOf(false, true)) {
            val root = tempDir.resolve("literal-$kotlin")
            writeProject(root, emptyMap())
            val build = root.resolve(if (kotlin) "build.gradle.kts" else "build.gradle")
            if (kotlin) Files.move(root.resolve("build.gradle"), build)
            val game = "com.mojang:minecraft:1.19.2"
            val yarn = "net.fabricmc:yarn:1.19.2+build.28:v2"
            val mapping = if (kotlin) "mappings(\"$yarn\")" else "mappings '$yarn'"
            build.writeText("""
                plugins { id("fabric-loom") version "1.0-SNAPSHOT" }
                dependencies {
                    minecraft("$game")
                    $mapping
                    // $mapping
                    implementation("$yarn")
                }
                funExample { mappings("$yarn") }
            """.trimIndent())
            val result = Fabric1192GradleBuildPass(sdk).apply(root)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            assertEquals(2, result.changes.count { it.ruleId == "fabric1192.literal-sdk-coordinate" })
            val output = build.readText()
            assertTrue("minecraft(\"com.mojang:minecraft:1.20.1\")" in output)
            assertTrue(mapping.replace("1.19.2+build.28", "1.20.1+build.10") in output)
            assertTrue("// $mapping" in output && "implementation(\"$yarn\")" in output)
            assertTrue("funExample { mappings(\"$yarn\") }" in output)
        }
    }

    @Test
    fun `literal coordinates refuse conflicting or unverified bindings atomically`() {
        val sdk = pairedSdk()
        val mapping = "mappings 'net.fabricmc:yarn:1.19.2+build.28:v2'"
        for ((i, line) in listOf(
            mapping.replace("28", "27"),
            "$mapping\n    $mapping",
            "$mapping + suffix",
            mapping.replace("28", "\${buildNumber}").replace("'", "\""),
            mapping,
        ).withIndex()) {
            val root = tempDir.resolve("ambiguous-$i")
            writeProject(root, emptyMap(), mappingsLine = line)
            val before = snapshotProjectFiles(root)
            val pair = if (line == mapping) Fabric1192SdkContext() else sdk
            val result = Fabric1192GradleBuildPass(pair).apply(root)
            assertTrue(result.refusals.any { it.ruleId == "fabric1192.literal-sdk-coordinate" }, line)
            assertEquals(before, snapshotProjectFiles(root))
        }
    }

    private val recipeFilters = """
        package demo;
        import net.minecraft.recipe.Recipe;
        import net.minecraft.recipe.RecipeManager;
        import net.minecraft.item.ItemStack;
        import java.util.function.Predicate;
        import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
        class Filters {
            static void install(ItemStack target) {
                ServerLifecycleEvents.SERVER_STARTED.register(game -> {
                    final RecipeManager recipes = game.getRecipeManager();
                    select(recipes, target);
                });
            }
            private static void select(RecipeManager source, ItemStack item) {
                select(source, entry -> entry.getOutput() == item);
            }
            private static void select(RecipeManager source, Predicate<Recipe<?>> test) {}
        }
    """.trimIndent()

    @Test
    fun `a private recipe predicate receives the registry belonging to its server`() {
        val sdk = pairedSdk(recipes = true)
        val root = tempDir.resolve("recipe-filter")
        writeProject(root, mapOf("demo/Filters.java" to recipeFilters))
        val result = Fabric1192TypedApiPass(sdk).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val output = root.resolve("src/main/java/demo/Filters.java").readText()
        assertTrue("select(recipes, target, game.getRegistryManager())" in output, output)
        assertTrue("net.minecraft.registry.DynamicRegistryManager modporterRegistries" in output, output)
        assertTrue("select(source, entry -> entry.getOutput(modporterRegistries) == item)" in output, output)
        assertEquals(3, result.changes.count { it.ruleId == Fabric1192RecipePredicateRewriter.RULE })
        val unrelated = tempDir.resolve("other-filter")
        val custom = recipeFilters.replace("import net.minecraft.recipe.Recipe;", "import demo.other.Recipe;")
        writeProject(unrelated, mapOf("demo/Filters.java" to custom))
        val other = Fabric1192TypedApiPass(sdk).apply(unrelated)
        assertTrue(other.refusals.isEmpty() && other.changes.none { it.ruleId == Fabric1192RecipePredicateRewriter.RULE })
        assertEquals(custom, unrelated.resolve("src/main/java/demo/Filters.java").readText())
    }

    @Test
    fun `recipe filter overload resolution uses source field types before TagKey moves in either file order`() {
        val sdk = pairedSdk(recipes = true)
        for (holder in listOf("EarlyTags", "LateTags")) {
            val root = tempDir.resolve(holder)
            val filters = recipeFilters
                .replace("import net.minecraft.recipe.Recipe;", "import net.minecraft.recipe.Recipe; import net.minecraft.tag.TagKey;")
                .replace("select(recipes, target);", "select(recipes, $holder.FIRST); select(recipes, $holder.SECOND);")
                .replace("class Filters {", """
                    class Filters {
                        private static void select(RecipeManager manager, TagKey<?> tag) {
                            int count = select(manager, recipe -> {
                                final ItemStack output = recipe.getOutput();
                                return output != null;
                            });
                        }
                """.trimIndent())
                .replace("private static void select(RecipeManager source, Predicate<Recipe<?>> test) {}",
                    "private static int select(RecipeManager source, Predicate<Recipe<?>> test) { return 0; }")
            val tags = """
                package demo;
                import net.minecraft.tag.TagKey;
                public final class $holder {
                    public static final TagKey<net.minecraft.item.ItemStack> FIRST = null;
                    public static final TagKey<net.minecraft.item.ItemStack> SECOND = null;
                }
            """.trimIndent()
            writeProject(root, mapOf("demo/Filters.java" to filters, "demo/$holder.java" to tags))
            val result = Fabric1192TypedApiPass(sdk).apply(root)
            assertTrue(result.refusals.isEmpty(), result.refusals.toString())
            val out = root.resolve("src/main/java/demo/Filters.java").readText()
            assertEquals(2, out.split(".getOutput(modporterRegistries)").size - 1, out)
            assertEquals(2, out.split("game.getRegistryManager()").size - 1, out)
            assertTrue("import net.minecraft.registry.tag.TagKey;" in out, out)
            assertTrue("import net.minecraft.registry.tag.TagKey;" in root.resolve("src/main/java/demo/$holder.java").readText())
        }
    }

    @Test
    fun `unverified callback ownership overloads and escaping recipe filters refuse without writing`() {
        val sdk = pairedSdk(recipes = true)
        for ((i, source) in listOf(
            recipeFilters.replace("final RecipeManager", "RecipeManager"),
            recipeFilters.replace("game.getRecipeManager()", "another.getRecipeManager()"),
            recipeFilters.replace("SERVER_STARTED", "OTHER_EVENT"),
            recipeFilters.replace("private static void", "public static void"),
            recipeFilters.replace("select(recipes, target);", "select(recipes, null);"),
            recipeFilters.replace("select(recipes, target);", "select(recipes, target); use(Filters::select);"),
            recipeFilters.replace("ItemStack item", "ItemStack modporterRegistries"),
            recipeFilters,
        ).withIndex()) {
            val root = tempDir.resolve("unverified-filter-$i")
            writeProject(root, mapOf("demo/Filters.java" to source))
            val before = snapshotProjectFiles(root)
            val pair = if (source == recipeFilters) Fabric1192SdkContext() else sdk
            val result = Fabric1192TypedApiPass(pair).apply(root)
            assertTrue(result.refusals.any { it.ruleId == Fabric1192RecipePredicateRewriter.RULE }, source)
            assertEquals(before, snapshotProjectFiles(root))
        }
    }

    private fun armorSources(slot: String) = mapOf(
        "demo/Material.java" to """
            package demo;
            import net.minecraft.item.ArmorMaterial;
            import net.minecraft.entity.EquipmentSlot;
            public class Material implements ArmorMaterial {
                private static final int[] VALUES = {13, 15, 16, 11};
                @Override public int getDurability(EquipmentSlot slot) { return VALUES[slot.getEntitySlotId()] * 15; }
                @Override public int getProtectionAmount(EquipmentSlot slot) { return VALUES[slot.getEntitySlotId()]; }
            }
        """.trimIndent(),
        "demo/Helmet.java" to """
            package demo;
            import net.minecraft.entity.EquipmentSlot;
            import net.minecraft.item.*;
            public class Helmet extends ArmorItem {
                public Helmet(ArmorMaterial m, EquipmentSlot slot, Settings settings) { super(m, slot, settings); }
            }
        """.trimIndent(),
        "demo/Factory.java" to """
            package demo;
            import net.minecraft.entity.EquipmentSlot;
            import net.minecraft.item.*;
            class Factory {
                ArmorItem make(EquipmentSlot input) { return new Helmet(new Material(), $slot, new Item.Settings()); }
                ArmorItem other() { return new ArmorItem(new Material(), EquipmentSlot.FEET, new Item.Settings()); }
                EquipmentSlot untouched() { return EquipmentSlot.HEAD; }
            }
        """.trimIndent(),
    )

    @Test
    fun `armor constructors and material overrides preserve equipment slot indexing`() {
        val project = tempDir.resolve("armor")
        writeProject(project, armorSources("EquipmentSlot.HEAD"))
        val pass = Fabric1192TypedApiPass(pairedSdk())
        val result = pass.apply(project)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(5, result.changes.count { it.ruleId == "fabric1192.armor-type" })
        val dir = project.resolve("src/main/java/demo")
        val mat = dir.resolve("Material.java").readText()
        assertTrue("getProtection(net.minecraft.item.ArmorItem.Type slot)" in mat, mat)
        assertTrue("VALUES[slot.getEquipmentSlot().getEntitySlotId()] * 15" in mat, mat)
        assertTrue("net.minecraft.item.ArmorItem.Type slot" in dir.resolve("Helmet.java").readText())
        val factory = dir.resolve("Factory.java").readText()
        assertTrue("ArmorItem.Type.HELMET" in factory && "ArmorItem.Type.BOOTS" in factory, factory)
        assertTrue("return EquipmentSlot.HEAD;" in factory)
        val again = pass.apply(project)
        assertTrue(again.refusals.isEmpty() && again.changes.none { it.ruleId == "fabric1192.armor-type" })
    }

    @Test
    fun `armor switches retain the authors original slot cases and default`() {
        val root = tempDir.resolve("switches")
        val sources = armorSources("EquipmentSlot.LEGS").mapValues { (_, s) ->
            s.replace("return VALUES[slot.getEntitySlotId()];",
                "return switch (slot) { case HEAD -> 2; case CHEST -> 5; case LEGS -> 6; default -> 1; };")
        }
        writeProject(root, sources)
        val result = Fabric1192TypedApiPass(pairedSdk()).apply(root)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val mat = root.resolve("src/main/java/demo/Material.java").readText()
        val parser = com.github.javaparser.JavaParser(
            com.github.javaparser.ParserConfiguration().setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17)
        )
        fun switch(source: String) = parser.parse(source).result.orElseThrow()
            .findAll(com.github.javaparser.ast.expr.SwitchExpr::class.java).single()
        val migrated = switch(mat)
        assertEquals("slot.getEquipmentSlot()", migrated.selector.toString())
        assertEquals(switch(sources.getValue("demo/Material.java")).entries, migrated.entries)
        assertTrue("ArmorItem.Type.LEGGINGS" in root.resolve("src/main/java/demo/Factory.java").readText())
    }

    @Test
    fun `armor rejects unproven slots signatures and references before publishing any edits`() {
        val sdk = pairedSdk()
        val valid = armorSources("EquipmentSlot.HEAD")
        val cases = listOf(
            armorSources("EquipmentSlot.MAINHAND"),
            armorSources("input"),
            armorSources("EquipmentSlot./*keep*/HEAD"),
            valid.mapValues { (_, s) -> s.replace("super(m, slot,", "super(m, EquipmentSlot.HEAD,") },
            valid.mapValues { (_, s) -> s.replace("slot.getEntitySlotId()", "slot.ordinal()") },
            valid.mapValues { (_, s) -> s.replace("class Factory {", "class Factory { int stale(ArmorMaterial m) { return m.getDurability(EquipmentSlot.HEAD); }") },
            valid.mapValues { (_, s) -> s.replace("class Factory {", "class Factory { Object ctor = Helmet::new;") },
            valid.mapValues { (_, s) -> s.replace("class Factory {", "class Factory { static class EquipmentSlot { static EquipmentSlot HEAD; }") },
            valid,
        )
        for ((index, sources) in cases.withIndex()) {
            val root = tempDir.resolve("negative-$index")
            writeProject(root, sources)
            fun snapshot() = Files.walk(root).use { paths ->
                paths.filter { Files.isRegularFile(it) }.toList().associateWith { it.readText() }
            }
            val before = snapshot()
            val ctx = if (index == cases.lastIndex) Fabric1192SdkContext() else sdk
            val result = Fabric1192TypedApiPass(ctx).apply(root)
            assertTrue(result.refusals.any { it.ruleId == "fabric1192.armor-type" }, "case $index")
            assertTrue(result.changes.none { it.ruleId == "fabric1192.armor-type" })
            assertEquals(before, snapshot())
        }
    }

    @Test
    fun `unrelated armor names are left untouched`() {
        val root = tempDir.resolve("unrelated")
        val body = "package demo; class ArmorItem { ArmorItem(Object m, Object s, Object o) {} } " +
            "class Other { Object x = new ArmorItem(null, null, null); }"
        writeProject(root, mapOf("demo/Other.java" to body))
        val result = Fabric1192TypedApiPass(Fabric1192SdkContext()).apply(root)
        assertTrue(result.refusals.isEmpty() && result.changes.isEmpty())
        assertEquals(body, root.resolve("src/main/java/demo/Other.java").readText())
    }

    @Test
    fun `enum anonymous and inherited materials block every constructor edit across passes`() {
        val pair = pairedSdk()
        val original = armorSources("EquipmentSlot.HEAD")
        val source = original.getValue("demo/Material.java")
        val header = "public class Material implements ArmorMaterial {"
        val cases = listOf(
            source.replace(header, "public enum Material implements ArmorMaterial { INSTANCE;") to "Material.INSTANCE",
            source.replace(header, "public class Material { static ArmorMaterial INSTANCE = new ArmorMaterial() {") + "; }" to "Material.INSTANCE",
            source.replace(header, "interface Base extends ArmorMaterial {} public class Material implements Base {") to "new Material()",
            source.replace(header, "class Base implements ArmorMaterial {") + "\npublic class Material extends Base {}" to "new Material()",
            source.replace(header, "class Base {") + "\npublic class Material extends Base implements ArmorMaterial {}" to "new Material()",
        )
        for ((i, case) in cases.withIndex()) {
            val root = tempDir.resolve("material-$i")
            val factory = original.getValue("demo/Factory.java").replace("new Material()", case.second)
            writeProject(root, original + mapOf("demo/Material.java" to case.first, "demo/Factory.java" to factory))
            val before = snapshotProjectFiles(root)
            val sdk = Fabric1192SdkContext(pair.sdkPair, stageAcrossPasses = true, yarnPins = pair.yarnPins)
            val build = Fabric1192GradleBuildPass(sdk).apply(root)
            assertTrue(build.refusals.isEmpty() && build.changes.isEmpty())
            assertTrue(sdk.plannedChanges(root).isNotEmpty())
            val typed = Fabric1192TypedApiPass(sdk).apply(root)
            assertTrue(typed.refusals.any { it.ruleId == "fabric1192.armor-type" }, "case $i")
            assertTrue(typed.changes.none { it.ruleId == "fabric1192.armor-type" })
            assertTrue(Fabric1192ResourcePass(sdk).apply(root).changes.isEmpty())
            assertEquals(before, snapshotProjectFiles(root))
        }
    }

    @Test
    fun `failed second installation and failed final verification reverse all published entries`() {
        for (boundary in listOf(Step.INSTALL, Step.INSTALLED)) {
            val root = Files.createDirectory(tempDir.resolve(boundary.name))
            val original = root.resolve("existing.txt").also { it.writeText("original") }
            val added = root.resolve("new/nested/generated.java")
            val last = root.resolve("last.txt").also { it.writeText("last") }
            val restored = mutableListOf<Path>()
            val installer = Fabric1192Install { step, path ->
                if (step == Step.RESTORE) restored.add(path)
                if (step == boundary && path == (if (step == Step.INSTALL) added else last)) throw IOException("injected")
            }
            val sdk = Fabric1192SdkContext(stageAcrossPasses = true, install = installer)
            val before = snapshotProjectFiles(root)
            sdk.stageWrites(root, linkedMapOf(original to "changed", added to "generated", last to "changed"))
            val failure = assertFailsWith<Fabric1192Install.Failure> { sdk.flushStagedWrites(root) }
            assertTrue(failure.recovery.isEmpty())
            assertEquals(if (boundary == Step.INSTALL) listOf(original) else listOf(last, added, original), restored)
            assertEquals(before, snapshotProjectFiles(root))
            assertFalse(Files.exists(root.resolve("new")))
            assertEquals("original", sdk.readEffectiveText(root, original))
        }
    }

    @Test
    fun `corrupt staging and symlinked parent fail before installing anything`() {
        val root = Files.createDirectory(tempDir.resolve("project"))
        val target = root.resolve("existing").also { it.writeText("original") }
        val installer = Fabric1192Install { step, path ->
            if (step == Step.PREPARED) path.writeText("corrupt")
            if (step == Step.INSTALL) error("Reached installation")
        }
        val failed = assertFailsWith<Fabric1192Install.Failure> { installer.publish(root, mapOf(target to "new")) }
        assertEquals("original", target.readText())
        assertEquals("Check failed.", failed.cause?.message)
        val outside = Files.createDirectory(tempDir.resolve("outside"))
        val link = Files.createSymbolicLink(root.resolve("linked"), outside)
        assertFailsWith<Fabric1192Install.Failure> {
            Fabric1192Install().publish(root, linkedMapOf(target to "new", link.resolve("bad") to "bad"))
        }
        assertEquals("original", target.readText())
        assertFalse(Files.exists(outside.resolve("bad")))
    }

    @Test
    fun `rollback failure retains its recovery copy and continues restoring earlier entries`() {
        val a = tempDir.resolve("a").also { it.writeText("first") }
        val b = tempDir.resolve("b").also { it.writeText("second") }
        val installer = Fabric1192Install { step, path ->
            if (path == b && step in setOf(Step.INSTALLED, Step.RESTORE)) throw IOException("injected")
        }
        val failure = assertFailsWith<Fabric1192Install.Failure> {
            installer.publish(tempDir, linkedMapOf(a to "new", b to "new"))
        }
        assertEquals("first", a.readText())
        assertEquals("new", b.readText())
        assertEquals("second", requireNotNull(failure.recovery.getValue(b)).readText())
        assertEquals(1, failure.cause?.suppressed?.size)
        assertFalse(failure.message.orEmpty().contains(tempDir.toString()))
    }

    @Test
    fun `post commit cleanup failure warns without undoing a verified installation`() {
        val root = tempDir.resolve("cleanup")
        writeProject(root, emptyMap())
        var failed = false
        val installer = Fabric1192Install { step, _ ->
            if (step == Step.CLEANUP && !failed) {
                failed = true
                throw IOException("injected")
            }
        }
        val sdk = Fabric1192SdkContext(stageAcrossPasses = true, install = installer)
        Fabric1192GradleBuildPass(sdk).apply(root)
        val result = Fabric1192ResourcePass(sdk).apply(root)
        assertTrue(failed && result.refusals.isEmpty() && result.errors.isEmpty())
        assertTrue(result.notes.any { it.section == "Cleanup warning" && "committed" in it.text })
        assertTrue("1.8.13" in root.resolve("build.gradle").readText())
        assertTrue("minecraft_version=1.20.1" in root.resolve("gradle.properties").readText())
    }

    @Test
    fun `reports and refusals are identical across disjoint roots and omit private excerpts`() {
        val documents = listOf("ROOT_CANARY_A", "ROOT_CANARY_B").map { dir ->
            val root = tempDir.resolve(dir).resolve("project")
            writeProject(root, emptyMap(), extraResources = mapOf("pack.mcmeta" to """{"overlays":{}}"""))
            val sdk = Fabric1192SdkContext()
            val build = Fabric1192GradleBuildPass(sdk).analyze(root)
            val resources = Fabric1192ResourcePass(sdk).analyze(root)
            val refusal = resources.refusals.single()
            assertFalse(refusal.file.isAbsolute)
            assertTrue(build.changes.all { !it.file.isAbsolute })
            val canary = resources.copy(
                errors = listOf("failed at /unusual-root/PATH_CANARY/source", "C:\\User Files\\WIN_CANARY\\test"),
                skipped = listOf("read \\\\server\\SHARE_CANARY\\test"),
                changes = listOf(build.changes.first().copy(confidence = com.modporter.core.pipeline.Confidence.MEDIUM,
                    before = "token=SECRET_CANARY", after = "D:/tmp/WIN_CANARY/file")),
                refusals = listOf(refusal.copy(file = tempDir.resolve("outside/$dir"), reason = "invalid $root/input")),
            ).forReport(root)
            val result = PipelineResult(listOf(build, resources, canary), dryRun = true)
            val md = tempDir.resolve("$dir.md")
            val json = tempDir.resolve("$dir.json")
            ReportGenerator().apply { generate(result, md); generateRuleReport(result, json) }
            val text = md.readText() + json.readText() + refusal + canary.refusals.single()
            assertTrue("pack.mcmeta" in text && "fabric1192.pack-mcmeta" in text)
            assertFalse("CANARY" in text || tempDir.toString() in text, text)
            text
        }
        assertEquals(documents.first(), documents.last())
    }

    @Test
    fun `discarded plans report zero applied changes and retain the original rule refusal`() {
        val root = tempDir.resolve("discarded")
        writeProject(root, emptyMap(), extraResources = mapOf("pack.mcmeta" to """{"overlays":{}}"""))
        val sdk = Fabric1192SdkContext(stageAcrossPasses = true)
        val passes = listOf(Fabric1192GradleBuildPass(sdk), Fabric1192TypedApiPass(sdk), Fabric1192ResourcePass(sdk))
        fun run(dryRun: Boolean) = com.modporter.core.pipeline.Pipeline(passes, dryRun = dryRun).run(root)
        val before = snapshotProjectFiles(root)
        val plan = run(true)
        assertTrue(plan.totalChanges > 0)
        val result = run(false)
        assertEquals(0, result.totalChanges)
        assertEquals("fabric1192.pack-mcmeta", result.passResults.flatMap { it.refusals }.single().ruleId)
        assertEquals(before, snapshotProjectFiles(root))
        val md = tempDir.resolve("discarded.md")
        val json = tempDir.resolve("discarded.json")
        ReportGenerator().apply { generate(result, md); generateRuleReport(result, json) }
        assertTrue("**Total changes**: 0" in md.readText())
        assertTrue("fabric1192.pack-mcmeta" in json.readText())
        assertTrue(result.passResults.flatMap { it.ruleOutcomes() }.all { it.changes == 0 && it.hiddenChanges == 0 })
        root.resolve("src/main/resources/pack.mcmeta").writeText("""{"pack":{"pack_format":9}}""")
        val expected = run(true).passResults.flatMap { it.changes }
        val committed = run(false)
        assertEquals(expected, committed.passResults.flatMap { it.changes })
        assertTrue(expected.isNotEmpty())
        val failed = splitProject("same-pass")
        val build = Fabric1192GradleBuildPass(Fabric1192SdkContext()).apply(failed)
        assertTrue(build.changes.isEmpty() && build.refusals.any { it.ruleId == "fabric1192.yarn-build" })
    }

    private fun writeProject(
        root: Path,
        javaFiles: Map<String, String>,
        mappingsLine: String = """mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"""",
        extraResources: Map<String, String> = emptyMap(),
    ) {
        val javaDir = root.resolve("src/main/java")
        val resDir = root.resolve("src/main/resources")
        Files.createDirectories(javaDir)
        Files.createDirectories(resDir)
        Files.createDirectories(root.resolve("gradle/wrapper"))
        root.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.6-bin.zip\n"
        )
        root.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.19.2
            yarn_mappings=1.19.2+build.28
            loader_version=0.14.10
            fabric_version=0.77.0+1.19.2
            """.trimIndent() + "\n"
        )
        root.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '1.0-SNAPSHOT'
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                $mappingsLine
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "demo1192",
              "version": "1.0.0",
              "depends": { "fabricloader": ">=0.14.10", "minecraft": "~1.19.2" }
            }
            """.trimIndent() + "\n"
        )
        for ((rel, body) in javaFiles) {
            val target = javaDir.resolve(rel)
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
        for ((rel, body) in extraResources) {
            val target = resDir.resolve(rel)
            Files.createDirectories(target.parent)
            target.writeText(body)
        }
    }

    @Test
    fun `migrates registry moves, Material to MapColor, JOML math, Entity getWorld, and resources`() {
        val proj = tempDir.resolve("positive")
        writeProject(
            proj,
            mapOf(
                "com/demo/DemoMod.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Material;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.Vec3f;
                    import net.minecraft.util.registry.Registry;
                    public class DemoMod {
                        public static final Block DEMO = new Block(FabricBlockSettings.of(Material.STONE));
                        public static final Vec3f AXIS = new Vec3f(0, 1, 0);
                        public void init() {
                            Registry.register(Registry.BLOCK, new Identifier("demo1192", "demo"), DEMO);
                        }
                        public boolean isClient(Entity e) {
                            return e.world.isClient();
                        }
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":9,"description":"demo"}}""",
                "data/demo1192/recipes/upgrade.json" to """{"type":"minecraft:smithing","base":{"item":"minecraft:diamond_sword"},"addition":{"item":"minecraft:netherite_ingot"},"result":{"item":"minecraft:netherite_sword"}}""",
                "data/demo1192/loot_tables/blocks/demo.json" to """{"pools":[{"conditions":[{"condition":"minecraft:alternative","terms":[]}]}]}""",
                "data/demo1192/functions/sun.mcfunction" to "weather clear 0\nweather rain 60\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val buildRes = Fabric1192GradleBuildPass(sdk).apply(proj)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val javaOut = proj.resolve("src/main/java/com/demo/DemoMod.java").readText()
        assertTrue(javaOut.contains("FabricBlockSettings.create().mapColor(MapColor.STONE_GRAY)"), javaOut)
        assertTrue(javaOut.contains("Registries.BLOCK"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.Registry;"), javaOut)
        assertTrue(javaOut.contains("import org.joml.Vector3f;"), javaOut)
        assertTrue(javaOut.contains("Vector3f AXIS"), javaOut)
        assertTrue(javaOut.contains("e.getWorld().isClient()"), javaOut)
        assertFalse(javaOut.contains("net.minecraft.util.registry.Registry"), javaOut)
        assertFalse(javaOut.contains("net.minecraft.block.Material"), javaOut)

        assertTrue(proj.resolve("src/main/resources/pack.mcmeta").readText().contains("\"pack_format\": 15"))
        assertTrue(proj.resolve("src/main/resources/data/demo1192/recipes/upgrade.json").readText().contains("minecraft:smithing_transform"))
        assertTrue(proj.resolve("src/main/resources/data/demo1192/loot_tables/blocks/demo.json").readText().contains("minecraft:any_of"))
        assertTrue(proj.resolve("src/main/resources/data/demo1192/functions/sun.mcfunction").readText().contains("weather rain 60s"))
    }

    @Test
    fun `preserves shadowed types and unrelated symbols`() {
        val proj = tempDir.resolve("shadow")
        writeProject(
            proj,
            mapOf(
                "com/demo/ShadowGuard.java" to """
                    package com.demo;
                    public class ShadowGuard {
                        static class Material {
                            static final String STONE = "user-stone";
                        }
                        static class Registry {
                            static final String BLOCK = "user-block";
                        }
                        static class Holder {
                            String world = "my-world";
                        }
                        public String test(Holder h) {
                            return Material.STONE + ":" + Registry.BLOCK + ":" + h.world;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(apiRes.changes.isEmpty(), "Expected zero changes on shadowed user types, got: ${apiRes.changes}")
        assertTrue(apiRes.refusals.isEmpty())
    }

    @Test
    fun `refuses official Mojang mappings and ambiguous mappings`() {
        val official = tempDir.resolve("official")
        writeProject(official, emptyMap(), mappingsLine = "mappings loom.officialMojangMappings()")
        val officialRes = Fabric1192GradleBuildPass(Fabric1192SdkContext(null)).apply(official)
        assertEquals(1, officialRes.refusals.size)

        val ambiguous = tempDir.resolve("ambiguous")
        writeProject(
            ambiguous,
            emptyMap(),
            mappingsLine = "mappings \"net.fabricmc:yarn:1.19.2+build.28:v2\"\n    mappings loom.officialMojangMappings()",
        )
        val ambRes = Fabric1192GradleBuildPass(Fabric1192SdkContext(null)).apply(ambiguous)
        assertEquals(1, ambRes.refusals.size)
    }

    @Test
    fun `refuses unknown Material constant and pack overlays`() {
        val proj = tempDir.resolve("refuse")
        writeProject(
            proj,
            mapOf(
                "com/demo/CustomMat.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Material;
                    public class CustomMat {
                        Object s = FabricBlockSettings.of(Material.UNKNOWN_CUSTOM);
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf(
                "pack.mcmeta" to """{"pack":{"pack_format":9},"overlays":{"entries":[]}}""",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.any { it.ruleId == "fabric1192.material-to-mapcolor" })
        assertTrue(resRes.refusals.any { it.ruleId == "fabric1192.pack-mcmeta" })
    }

    @Test
    fun `migrates Kotlin DSL build, RegistryKeys, TagKey, Packet, Material predicates, JOML RotationAxis, and Entity bare world`() {
        val proj = tempDir.resolve("wave1-kts")
        val javaDir = proj.resolve("src/main/java")
        val resDir = proj.resolve("src/main/resources")
        Files.createDirectories(javaDir.resolve("com/demo"))
        Files.createDirectories(resDir)
        Files.createDirectories(proj.resolve("gradle/wrapper"))
        proj.resolve("gradle/wrapper/gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-7.6-bin.zip\n"
        )
        proj.resolve("gradle.properties").writeText(
            """
            loom_version=1.1-SNAPSHOT
            minecraft_version=1.19.2
            yarn_mappings=1.19.2+build.28
            loader_version=0.14.14
            fabric_version=0.75.1+1.19.2
            """.trimIndent() + "\n"
        )
        proj.resolve("settings.gradle.kts").writeText(
            """
            pluginManagement {
                repositories {
                    jcenter()
                    gradlePluginPortal()
                }
                plugins {
                    id("fabric-loom") version settings["loom_version"]
                }
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("build.gradle.kts").writeText(
            """
            plugins {
                id("fabric-loom")
            }
            dependencies {
                minecraft("com.mojang:minecraft:${'$'}{project["minecraft_version"]}")
                mappings("net.fabricmc:yarn:${'$'}{project["yarn_mappings"]}:v2")
                modImplementation("net.fabricmc:fabric-loader:${'$'}{project["loader_version"]}")
                modImplementation("net.fabricmc.fabric-api:fabric-api:${'$'}{project["fabric_version"]}")
            }
            """.trimIndent() + "\n"
        )
        resDir.resolve("fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "wave1demo",
              "version": "1.0.0",
              "depends": { "fabricloader": ">=0.14.14", "minecraft": "1.19.x" }
            }
            """.trimIndent() + "\n"
        )
        javaDir.resolve("com/demo/Wave1Demo.java").writeText(
            """
            package com.demo;
            import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
            import net.minecraft.block.Block;
            import net.minecraft.block.BlockState;
            import net.minecraft.block.MapColor;
            import net.minecraft.block.Material;
            import net.minecraft.block.OreBlock;
            import net.minecraft.block.entity.BlockEntity;
            import net.minecraft.entity.Entity;
            import net.minecraft.network.Packet;
            import net.minecraft.tag.BlockTags;
            import net.minecraft.tag.TagKey;
            import net.minecraft.util.math.Vec3f;
            import net.minecraft.util.registry.Registry;
            import net.minecraft.util.registry.RegistryEntry;
            import net.minecraft.util.registry.RegistryKey;

            public class Wave1Demo {
                public static final Block CUSTOM_ORE = new OreBlock(FabricBlockSettings.of(Material.STONE, MapColor.DEEPSLATE_GRAY));
                public static final TagKey<Block> LOGS = BlockTags.LOGS;

                public Object check(BlockState state, Packet<?> pkt, RegistryEntry<Block> entry) {
                    boolean a = state.getMaterial().isLiquid();
                    boolean b = state.getMaterial() == Material.AIR;
                    Object q = Vec3f.POSITIVE_Y.getDegreesQuaternion(90f);
                    RegistryKey<?> key = Registry.BIOME_KEY;
                    return a && b ? q : key;
                }

                public static abstract class CustomMob extends Entity {
                    public boolean checkOwnWorld() {
                        return world.isClient();
                    }
                    public boolean checkShadowedParam(Object world) {
                        return world != null;
                    }
                }

                public static abstract class CustomBe extends BlockEntity {
                    public Object checkBeWorld() {
                        return world;
                    }
                }
            }
            """.trimIndent() + "\n"
        )

        val sdk = Fabric1192SdkContext(null)
        val buildRes = Fabric1192GradleBuildPass(sdk).apply(proj)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val propsOut = proj.resolve("gradle.properties").readText()
        assertTrue(propsOut.contains("loom_version=1.8.13"), propsOut)
        assertTrue(propsOut.contains("minecraft_version=1.20.1"), propsOut)
        val settingsOut = proj.resolve("settings.gradle.kts").readText()
        assertFalse(settingsOut.contains("jcenter()"), settingsOut)
        assertTrue(settingsOut.contains("mavenCentral()"), settingsOut)

        val javaOut = javaDir.resolve("com/demo/Wave1Demo.java").readText()
        assertTrue(javaOut.contains("new ExperienceDroppingBlock(FabricBlockSettings.create().mapColor(MapColor.DEEPSLATE_GRAY))"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.tag.BlockTags;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.tag.TagKey;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.network.packet.Packet;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.RegistryKeys;"), javaOut)
        assertTrue(javaOut.contains("import net.minecraft.registry.entry.RegistryEntry;"), javaOut)
        assertTrue(javaOut.contains("state.isLiquid()"), javaOut)
        assertTrue(javaOut.contains("state.isAir()"), javaOut)
        assertTrue(javaOut.contains("RotationAxis.POSITIVE_Y.rotationDegrees(90f)"), javaOut)
        assertTrue(javaOut.contains("RegistryKeys.BIOME"), javaOut)
        assertTrue(javaOut.contains("return this.getWorld().isClient();"), javaOut)
        assertTrue(javaOut.contains("return world != null;"), javaOut)
        assertTrue(javaOut.contains("return world;"), javaOut)
        assertFalse(javaOut.contains("net.minecraft.util.registry."), javaOut)
        assertFalse(javaOut.contains("net.minecraft.tag."), javaOut)
        assertFalse(javaOut.contains("net.minecraft.block.Material"), javaOut)
        assertFalse(javaOut.contains("net.minecraft.util.math.Vec3f"), javaOut)
    }

    @Test
    fun `preserves multiline plugins block and migrates AbstractButtonBlock and FabricItemGroupBuilder`() {
        val proj = tempDir.resolve("wave2a-itemgroup")
        writeProject(
            proj,
            mapOf(
                "com/demo/DemoGroups.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
                    import net.minecraft.block.AbstractButtonBlock;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.Identifier;
                    public class DemoGroups {
                        public static final ItemGroup CUSTOM = FabricItemGroupBuilder.build(
                            new Identifier("demo1192", "main"),
                            () -> new ItemStack(DEMO_ITEM)
                        );
                        public static final Item DEMO_ITEM = new Item(new Item.Settings().group(CUSTOM));
                        public static final Item COMBAT_ITEM = new Item(new Item.Settings().group(ItemGroup.COMBAT));
                        public boolean isButton(Object o) {
                            return o instanceof AbstractButtonBlock;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        // Overwrite build.gradle with multiline plugins block matching real mods
        proj.resolve("build.gradle").writeText(
            """
            plugins {
                id 'fabric-loom' version '0.12-SNAPSHOT'
                id 'maven-publish'
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
            }
            """.trimIndent() + "\n"
        )
        val sdk = Fabric1192SdkContext(null)
        val buildRes = Fabric1192GradleBuildPass(sdk).apply(proj)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val buildOut = proj.resolve("build.gradle").readText()
        assertTrue(buildOut.contains("id 'fabric-loom' version '1.8.13'\n    id 'maven-publish'") ||
            buildOut.contains("id 'fabric-loom' version '1.8.13'\r\n    id 'maven-publish'"), buildOut)

        val javaOut = proj.resolve("src/main/java/com/demo/DemoGroups.java").readText()
        assertTrue(javaOut.contains("ModPorterItemGroupBridge.build("), javaOut)
        assertTrue(javaOut.contains("ModPorterItemGroupBridge.track(CUSTOM, new Item(new Item.Settings()))"), javaOut)
        assertTrue(javaOut.contains("ModPorterItemGroupBridge.track(ItemGroups.COMBAT, new Item(new Item.Settings()))"), javaOut)
        assertTrue(javaOut.contains("o instanceof ButtonBlock"), javaOut)
        assertFalse(javaOut.contains("FabricItemGroupBuilder"), javaOut)
        assertFalse(javaOut.contains("AbstractButtonBlock"), javaOut)

        val bridgeFile = proj.resolve("src/main/java/com/demo/ModPorterItemGroupBridge.java")
        assertTrue(Files.isRegularFile(bridgeFile), "Expected generated ModPorterItemGroupBridge.java")
        assertTrue(bridgeFile.readText().contains("FabricItemGroup.builder()"))
    }

    @Test
    fun `migrates wildcard JOML imports, EntityDamageSource, EntityPredicate Extended, and DrawableHelper to DrawContext`() {
        val proj = tempDir.resolve("wave2b-rules")
        writeProject(
            proj,
            mapOf(
                "com/demo/WildcardMathAndDamage.java" to """
                    package com.demo;
                    import net.minecraft.entity.damage.EntityDamageSource;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.predicate.entity.EntityPredicate;
                    import net.minecraft.util.math.*;
                    public class WildcardMathAndDamage {
                        public static EntityDamageSource make(PlayerEntity p) {
                            return new EntityDamageSource("custom", p);
                        }
                        public static EntityPredicate.Extended anyPred() {
                            return EntityPredicate.Extended.ofLegacy(EntityPredicate.ANY);
                        }
                        public void useMath(Matrix4f mat, Vec3f vec) {
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/DemoScreen.java" to """
                    package com.demo;
                    import net.minecraft.client.gui.DrawableHelper;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.client.gui.widget.ButtonWidget;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.text.Text;
                    public class DemoScreen extends Screen {
                        protected DemoScreen(Text title) { super(title); }
                        public ButtonWidget makeBtn() {
                            return new ButtonWidget(10, 20, 100, 20, Text.literal("OK"), b -> {});
                        }
                        @Override
                        public void render(MatrixStack matrices, int mouseX, int mouseY, float delta) {
                            matrices.push();
                            DrawableHelper.fill(matrices, 0, 0, 10, 10, 0xFF000000);
                            this.textRenderer.draw(matrices, "hi", 5, 5, 0xFFFFFF);
                            matrices.pop();
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val dmgOut = proj.resolve("src/main/java/com/demo/WildcardMathAndDamage.java").readText()
        assertTrue(dmgOut.contains("public static DamageSource make(PlayerEntity p)"), dmgOut)
        assertTrue(dmgOut.contains("new DamageSource(RegistryEntry.of(new DamageType(\"custom\", 0.1f)), p)"), dmgOut)
        assertTrue(dmgOut.contains("public static LootContextPredicate anyPred()"), dmgOut)
        assertTrue(dmgOut.contains("return LootContextPredicate.EMPTY;"), dmgOut)
        assertTrue(dmgOut.contains("import org.joml.Matrix4f;"), dmgOut)
        assertTrue(dmgOut.contains("import org.joml.Vector3f;"), dmgOut)
        assertTrue(dmgOut.contains("useMath(Matrix4f mat, Vector3f vec)"), dmgOut)
        assertFalse(dmgOut.contains("EntityDamageSource"), dmgOut)

        val scrOut = proj.resolve("src/main/java/com/demo/DemoScreen.java").readText()
        assertTrue(scrOut.contains("ButtonWidget.builder(Text.literal(\"OK\"), b -> {"), scrOut)
        assertTrue(scrOut.contains(".dimensions(10, 20, 100, 20).build()"), scrOut)
        assertTrue(scrOut.contains("public void render(DrawContext matrices, int mouseX, int mouseY, float delta)"), scrOut)
        assertTrue(scrOut.contains("matrices.getMatrices().push();"), scrOut)
        assertTrue(scrOut.contains("matrices.fill(0, 0, 10, 10, 0xFF000000);"), scrOut)
        assertTrue(scrOut.contains("matrices.drawText(this.textRenderer, \"hi\", (int) (5), (int) (5), 0xFFFFFF, false);"), scrOut)
        assertFalse(scrOut.contains("DrawableHelper"), scrOut)
    }

    @Test
    fun `migrates Wave 3 APIs SoundEvent, BlockPos ofFloored, DamageSources, createSpawnPacket, ModelTransformationMode, MathHelper, lambda Entity world, and ServerPlayerEntity`() {
        val proj = tempDir.resolve("wave3-apis")
        writeProject(
            proj,
            mapOf(
                "com/demo/SlashBase.java" to """
                    package com.demo;
                    import net.minecraft.entity.LivingEntity;
                    public class SlashBase {
                        public interface HitAction {
                            void run(LivingEntity target);
                        }
                        public SlashBase(HitAction action) {}
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave3Mod.java" to """
                    package com.demo;
                    import javax.annotation.Nullable;
                    import net.fabricmc.fabric.api.item.v1.FabricItemSettings;
                    import net.minecraft.client.Keyboard;
                    import net.minecraft.client.gui.widget.ButtonWidget;
                    import net.minecraft.client.gui.widget.EntryListWidget;
                    import net.minecraft.client.render.model.json.ModelTransformation;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.network.Packet;
                    import net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket;
                    import net.minecraft.network.packet.s2c.play.EntityTrackerUpdateS2CPacket;
                    import net.minecraft.network.packet.s2c.play.PlayerListS2CPacket;
                    import net.minecraft.network.packet.s2c.play.PlayerPositionLookS2CPacket;
                    import net.minecraft.server.MinecraftServer;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.minecraft.server.network.ServerPlayNetworkHandler;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.sound.SoundEvent;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.MathHelper;
                    import net.minecraft.util.math.Vec3d;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import static net.minecraft.network.packet.s2c.play.PlayerListS2CPacket.Action.REMOVE_PLAYER;

                    public class Wave3Mod extends SlashBase {
                        public static final SoundEvent SWOOSH = new SoundEvent(new Identifier("demo1192", "swoosh"));
                        public static final CustomItem CUSTOM = new CustomItem();

                        public static class CustomItem extends Item {
                            public CustomItem() {
                                super(new FabricItemSettings().group(ItemGroup.TOOLS).maxCount(1));
                            }
                        }

                        public Wave3Mod() {
                            super(target -> {
                                boolean c = target.world.isClient();
                            });
                        }

                        @Nullable
                        public Object misc(
                            PlayerEntity player,
                            ServerPlayerEntity sp,
                            ServerCommandSource src,
                            ServerPlayNetworkHandler handler,
                            EntitySpawnS2CPacket spawnPkt,
                            Vec3d pos,
                            ItemStack stack,
                            Keyboard kb,
                            float f
                        ) {
                            BlockPos bp1 = new BlockPos(pos);
                            BlockPos bp2 = new BlockPos(1.5, 2.0, 3.5);
                            BlockPos bpInt = new BlockPos(1, 2, 3);
                            float inv = MathHelper.fastInverseSqrt(f);
                            ItemStack proj = player.getArrowType(stack);
                            player.damage(DamageSource.MAGIC, 2f);
                            player.damage(DamageSource.player(player), 4f);
                            src.sendFeedback(Text.literal("ok"), false);
                            Object addr = handler.connection.getAddress();
                            Object et = spawnPkt.getEntityTypeId();
                            Object sw = sp.getWorld();
                            Object mode = ModelTransformation.Mode.GROUND;
                            Object flagCls = PlayerPositionLookS2CPacket.Flag.class;
                            RenderSystem.disableTexture();
                            kb.setRepeatEvents(true);
                            return new EntityTrackerUpdateS2CPacket(1, player.getDataTracker(), true);
                        }

                        public static abstract class CustomEntity extends Entity {
                            @Override
                            public Packet<?> createSpawnPacket() {
                                return new EntitySpawnS2CPacket(this);
                            }
                        }

                        public static class CustomServerPlayer extends ServerPlayerEntity {
                            private final PlayerListS2CPacket removePkt;
                            public CustomServerPlayer(MinecraftServer srv, ServerWorld w, com.mojang.authlib.GameProfile prof) {
                                super(srv, w, prof, null);
                                this.removePkt = new PlayerListS2CPacket(REMOVE_PLAYER, this);
                            }
                        }

                        public static class CustomBtn extends ButtonWidget {
                            public CustomBtn(int x, int y, int w, int h, Text msg, PressAction onPress) {
                                super(x, y, w, h, msg, onPress);
                            }
                            @Override
                            public void render(MatrixStack ms, int mx, int my, float delta) {
                                int px = x + y;
                                x = px;
                            }
                        }

                        public static class CustomEntry extends EntryListWidget.Entry<CustomEntry> {
                            @Override
                            public void render(MatrixStack ms, int i, int y, int x, int w, int h, int mx, int my, boolean hov, float d) {}
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val out = proj.resolve("src/main/java/com/demo/Wave3Mod.java").readText()
        assertTrue(out.contains("import org.jetbrains.annotations.Nullable;"), out)
        assertFalse(out.contains("javax.annotation.Nullable"), out)
        assertTrue(out.contains("SoundEvent.of(new Identifier(\"demo1192\", \"swoosh\"))"), out)
        assertTrue(out.contains("ModPorterItemGroupBridge.track(net.minecraft.item.ItemGroups.TOOLS, new CustomItem())"), out)
        assertTrue(out.contains("super(new FabricItemSettings().maxCount(1))"), out)
        assertTrue(out.contains("target.getWorld().isClient()"), out)
        assertTrue(out.contains("BlockPos.ofFloored(pos)"), out)
        assertTrue(out.contains("BlockPos.ofFloored(1.5, 2.0, 3.5)"), out)
        assertTrue(out.contains("new BlockPos(1, 2, 3)"), out)
        assertTrue(out.contains("MathHelper.inverseSqrt(f)"), out)
        assertTrue(out.contains("player.getProjectileType(stack)"), out)
        assertTrue(out.contains("player.getDamageSources().magic()"), out)
        assertTrue(out.contains("player.getDamageSources().playerAttack(player)"), out)
        assertTrue(out.contains("src.sendFeedback(() -> Text.literal(\"ok\"), false)"), out)
        assertTrue(out.contains("handler.getConnectionAddress()"), out)
        assertTrue(out.contains("spawnPkt.getEntityType()"), out)
        assertTrue(out.contains("sp.getServerWorld()"), out)
        assertTrue(out.contains("ModelTransformationMode.GROUND"), out)
        assertTrue(out.contains("PositionFlag.class"), out)
        assertFalse(out.contains("disableTexture"), out)
        assertFalse(out.contains("setRepeatEvents"), out)
        assertTrue(out.contains("getChangedEntries()"), out)
        assertTrue(out.contains("public Packet<ClientPlayPacketListener> createSpawnPacket()"), out)
        assertTrue(out.contains("super(srv, w, prof);"), out)
        assertTrue(out.contains("private final Packet<?> removePkt;"), out)
        assertTrue(out.contains("new PlayerRemoveS2CPacket(java.util.List.of(this.getUuid()))"), out)
        assertTrue(out.contains("super(x, y, w, h, msg, onPress, DEFAULT_NARRATION_SUPPLIER);"), out)
        assertTrue(out.contains("int px = this.getX() + this.getY();"), out)
        assertTrue(out.contains("this.setX(px);"), out)
        assertTrue(out.contains("extends ModPorterEntryListBridge.PublicEntry<CustomEntry>"), out)
        assertTrue(out.contains("public void render(DrawContext ms, int i,"), out)
        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/demo/ModPorterEntryListBridge.java")))
    }

    @Test
    fun `refuses static DamageSource without World or Entity in scope`() {
        val proj = tempDir.resolve("wave3-refuse-damage")
        writeProject(
            proj,
            mapOf(
                "com/demo/StaticDamage.java" to """
                    package com.demo;
                    import net.minecraft.entity.damage.DamageSource;
                    public class StaticDamage {
                        public static final DamageSource BAD = DamageSource.GENERIC;
                    }
                """.trimIndent() + "\n",
            ),
        )
        val apiRes = Fabric1192TypedApiPass(Fabric1192SdkContext(null)).apply(proj)
        assertTrue(
            apiRes.refusals.any { it.ruleId == "fabric1192.damage-source" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected explicit NON_LOSSLESS_FEATURE refusal, got: ${apiRes.refusals}"
        )
    }

    @Test
    fun `migrates Wave 4 APIs ItemRenderer, InGameHud Mixin + transitive DrawContext helper, Biome precipitation, StructurePlacementCalculator, Structures, LootContextParameterSet, and LoginHandler Accessor`() {
        val proj = tempDir.resolve("wave4-apis")
        writeProject(
            proj,
            mapOf(
                "com/demo/HudHelper.java" to """
                    package com.demo;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    public class HudHelper {
                        public static void drawTop(MatrixStack ms, TextRenderer tr, String s) {
                            drawLeaf(ms, tr, s);
                        }
                        public static void drawLeaf(MatrixStack ms, TextRenderer tr, String s) {
                            tr.drawWithShadow(ms, s, 1, 2, 0xFFFFFF);
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/mixin/DemoHudMixin.java" to """
                    package com.demo.mixin;
                    import com.demo.HudHelper;
                    import net.minecraft.client.MinecraftClient;
                    import net.minecraft.client.gui.DrawableHelper;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import net.minecraft.client.util.math.MatrixStack;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(InGameHud.class)
                    public class DemoHudMixin extends DrawableHelper {
                        @Shadow private MinecraftClient client;
                        @Inject(method = "Lnet/minecraft/client/gui/hud/InGameHud;render(Lnet/minecraft/client/util/math/MatrixStack;F)V", at = @At("RETURN"))
                        private void onRender(MatrixStack ms, float delta, CallbackInfo ci) {
                            this.fillGradient(ms, 0, 0, 10, 10, 0, 0);
                            HudHelper.drawTop(ms, client.textRenderer, "hi");
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/mixin/SpawnPktAccessor.java" to """
                    package com.demo.mixin;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.network.packet.s2c.play.EntitySpawnS2CPacket;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Accessor;
                    @Mixin(EntitySpawnS2CPacket.class)
                    public interface SpawnPktAccessor {
                        @Accessor("entityTypeId")
                        void setEntityTypeId(EntityType<?> t);
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave4Misc.java" to """
                    package com.demo;
                    import net.minecraft.client.render.VertexConsumerProvider;
                    import net.minecraft.client.render.item.ItemRenderer;
                    import net.minecraft.client.render.model.json.ModelTransformation;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.network.ServerLoginNetworkHandler;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.world.biome.Biome;
                    import net.minecraft.world.gen.chunk.placement.ConcentricRingsStructurePlacement;
                    import net.minecraft.world.gen.structure.Structure;
                    import net.minecraft.world.gen.structure.Structures;
                    import net.minecraft.util.registry.RegistryEntry;
                    public class Wave4Misc {
                        public void render(ItemRenderer ir, ItemStack s, MatrixStack ms, VertexConsumerProvider vcp) {
                            ir.renderItem(s, ModelTransformation.Mode.FIXED, 15, 0, ms, vcp, 0);
                        }
                        public Object biome(Biome b) {
                            return b.getPrecipitation();
                        }
                        public Object structures(ServerWorld world, RegistryEntry<Structure> entry, ConcentricRingsStructurePlacement p, Structure s) {
                            Object a = world.getChunkManager().getChunkGenerator().getStructurePlacement(entry, world.getChunkManager().getNoiseConfig());
                            Object b = world.getChunkManager().getChunkGenerator().getConcentricRingsStartChunks(p, world.getChunkManager().getNoiseConfig());
                            return s == Structures.STRONGHOLD ? a : b;
                        }
                        public Object loot(LootTable table, LootContext.Builder builder) {
                            return table.generateLoot(builder.build(LootContextTypes.ENTITY));
                        }
                        public Object callLoot(LootTable table, LootContext.Builder b) {
                            return loot(table, b);
                        }
                        public Object loginAddr(ServerLoginNetworkHandler handler) {
                            return handler.connection.getAddress();
                        }
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf(
                "demo1192.mixins.json" to """{"required":true,"package":"com.demo.mixin","mixins":["DemoHudMixin","SpawnPktAccessor"]}""",
            ),
        )
        // Add mixins entry to fabric.mod.json
        proj.resolve("src/main/resources/fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "demo1192",
              "version": "1.0.0",
              "mixins": ["demo1192.mixins.json"],
              "depends": { "fabricloader": ">=0.14.10", "minecraft": "~1.19.2" }
            }
            """.trimIndent() + "\n"
        )

        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val hudMixin = proj.resolve("src/main/java/com/demo/mixin/DemoHudMixin.java").readText()
        assertTrue(hudMixin.contains("Lnet/minecraft/client/gui/DrawContext;F)V"), hudMixin)
        assertTrue(hudMixin.contains("private void onRender(DrawContext ms, float delta, CallbackInfo ci)"), hudMixin)
        assertTrue(hudMixin.contains("ms.fillGradient(0, 0, 10, 10, 0, 0)"), hudMixin)

        val helper = proj.resolve("src/main/java/com/demo/HudHelper.java").readText()
        assertTrue(helper.contains("public static void drawTop(DrawContext ms, TextRenderer tr, String s)"), helper)
        assertTrue(helper.contains("public static void drawLeaf(DrawContext ms, TextRenderer tr, String s)"), helper)
        assertTrue(helper.contains("ms.drawTextWithShadow(tr, s, (int) (1), (int) (2), 0xFFFFFF)"), helper)

        val spawnAcc = proj.resolve("src/main/java/com/demo/mixin/SpawnPktAccessor.java").readText()
        assertTrue(spawnAcc.contains("@Accessor(\"entityType\")"), spawnAcc)

        val misc = proj.resolve("src/main/java/com/demo/Wave4Misc.java").readText()
        assertTrue(misc.contains("ir.renderItem(s, ModelTransformationMode.FIXED, 15, 0, ms, vcp, null, 0)"), misc)
        assertTrue(misc.contains("b.getPrecipitation(BlockPos.ORIGIN)"), misc)
        assertTrue(misc.contains("world.getChunkManager().getStructurePlacementCalculator().getPlacements(entry)"), misc)
        assertTrue(misc.contains("world.getChunkManager().getStructurePlacementCalculator().getPlacementPositions(p)"), misc)
        assertTrue(misc.contains("world.getRegistryManager().get(RegistryKeys.STRUCTURE).get(StructureKeys.STRONGHOLD)"), misc)
        assertFalse(misc.contains("net.minecraft.world.gen.structure.Structures"), misc)
        assertTrue(misc.contains("LootContextParameterSet.Builder builder"), misc)
        assertTrue(misc.contains("LootContextParameterSet.Builder b"), misc)
        assertTrue(misc.contains("((ModPorterLoginHandlerAccessor) handler).modporter\$getConnection().getAddress()"), misc)

        val genAcc = proj.resolve("src/main/java/com/demo/mixin/ModPorterLoginHandlerAccessor.java")
        assertTrue(Files.isRegularFile(genAcc), "Expected generated ModPorterLoginHandlerAccessor.java")
        assertTrue(proj.resolve("src/main/resources/demo1192.mixins.json").readText().contains("ModPorterLoginHandlerAccessor"))
    }

    @Test
    fun `migrates Wave 5 Enchantment shadow field rename, CommandContext getSource sendFeedback, Biome downfall AccessWidener, and LivingEntity dropLoot Mixin descriptor`() {
        val proj = tempDir.resolve("wave5-apis")
        writeProject(
            proj,
            mapOf(
                "com/demo/mixin/EnchMixin.java" to """
                    package com.demo.mixin;
                    import net.minecraft.enchantment.Enchantment;
                    import net.minecraft.enchantment.EnchantmentTarget;
                    import org.spongepowered.asm.mixin.Final;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(Enchantment.class)
                    public abstract class EnchMixin {
                        @Shadow @Final public EnchantmentTarget type;
                        public EnchantmentTarget read() {
                            return type != null ? this.type : null;
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/mixin/DropLootMixin.java" to """
                    package com.demo.mixin;
                    import com.demo.LootHelper;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(LivingEntity.class)
                    public abstract class DropLootMixin {
                        @Inject(method = "dropLoot", at = @At(value = "INVOKE", target = "Lnet/minecraft/loot/LootTable;generateLoot(Lnet/minecraft/loot/context/LootContext;Ljava/util/function/Consumer;)V"))
                        private void onDrop(CallbackInfo ci, LootTable table, LootContext.Builder builder) {
                            LootHelper.extra(table, builder);
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/LootHelper.java" to """
                    package com.demo;
                    import com.mojang.brigadier.context.CommandContext;
                    import net.minecraft.enchantment.Enchantment;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.minecraft.text.Text;
                    import net.minecraft.world.biome.Biome;
                    public class LootHelper {
                        public static void extra(LootTable table, LootContext.Builder builder) {
                            table.generateLoot(builder.build(LootContextTypes.ENTITY));
                        }
                        public static void cmd(CommandContext<ServerCommandSource> ctx) {
                            ctx.getSource().sendFeedback(Text.literal("done"), false);
                        }
                        public static boolean biomeAndEnch(Biome b, Enchantment e) {
                            return b.getDownfall() > 0.5f && b.hasHighHumidity() && e.type != null;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)

        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val enchOut = proj.resolve("src/main/java/com/demo/mixin/EnchMixin.java").readText()
        assertTrue(enchOut.contains("@Shadow") && enchOut.contains("public EnchantmentTarget target;"), enchOut)
        assertTrue(enchOut.contains("return target != null ? this.target : null;"), enchOut)

        val dropOut = proj.resolve("src/main/java/com/demo/mixin/DropLootMixin.java").readText()
        assertTrue(dropOut.contains("generateLoot(Lnet/minecraft/loot/context/LootContextParameterSet;JLjava/util/function/Consumer;)V"), dropOut)
        assertTrue(dropOut.contains("LootContextParameterSet.Builder builder"), dropOut)

        val helperOut = proj.resolve("src/main/java/com/demo/LootHelper.java").readText()
        assertTrue(helperOut.contains("ctx.getSource().sendFeedback(() -> Text.literal(\"done\"), false);"), helperOut)
        assertTrue(helperOut.contains("ModPorterBiomeBridge.getDownfall(b) > 0.5f"), helperOut)
        assertTrue(helperOut.contains("(ModPorterBiomeBridge.getDownfall(b) > 0.85F)"), helperOut)
        assertTrue(helperOut.contains("e.target != null"), helperOut)

        assertTrue(Files.isRegularFile(proj.resolve("src/main/java/com/demo/ModPorterBiomeBridge.java")))
        val awFile = proj.resolve("src/main/resources/modporter-1192.accesswidener")
        assertTrue(Files.isRegularFile(awFile), "Expected generated modporter-1192.accesswidener")
        assertTrue(awFile.readText().contains("accessible field net/minecraft/world/biome/Biome weather Lnet/minecraft/world/biome/Biome\$Weather;"))
        assertTrue(proj.resolve("src/main/resources/fabric.mod.json").readText().contains("\"accessWidener\": \"modporter-1192.accesswidener\""))
        assertTrue(proj.resolve("build.gradle").readText().contains("accessWidenerPath = file(\"src/main/resources/modporter-1192.accesswidener\")"))
    }

    @Test
    fun `rewrites class-renames descriptors inside Mixin Inject annotations`() {
        val proj = tempDir.resolve("wave6-mixin-desc")
        writeProject(
            proj,
            mapOf(
                "com/demo/mixin/NetMixin.java" to """
                    package com.demo.mixin;
                    import net.minecraft.network.Packet;
                    import net.minecraft.server.network.ServerPlayNetworkHandler;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(ServerPlayNetworkHandler.class)
                    public abstract class NetMixin {
                        @Inject(method = "sendPacket(Lnet/minecraft/network/Packet;Lnet/minecraft/network/PacketCallbacks;)V", at = @At("HEAD"))
                        private void onSend(Packet<?> pkt, CallbackInfo ci) {}
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")
        val out = proj.resolve("src/main/java/com/demo/mixin/NetMixin.java").readText()
        assertTrue(out.contains("sendPacket(Lnet/minecraft/network/packet/Packet;Lnet/minecraft/network/PacketCallbacks;)V"), out)
        assertTrue(out.contains("import net.minecraft.network.packet.Packet;"), out)
    }

    @Test
    fun `migrates Block isTranslucent, getDroppedStacks LootContextParameterSet, ItemPlacementContext getPlayerFacing, and aligns Mixin LocalCapture LVT`() {
        val proj = tempDir.resolve("wave7-block-lvt")
        writeProject(
            proj,
            mapOf(
                "com/demo/CustomFurnace.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.block.AbstractFurnaceBlock;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.item.ItemPlacementContext;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.util.math.Direction;
                    import net.minecraft.world.BlockView;
                    public abstract class CustomFurnace extends AbstractFurnaceBlock {
                        protected CustomFurnace(Settings s) { super(s); }
                        @Override
                        public List<ItemStack> getDroppedStacks(BlockState state, LootContext.Builder builder) {
                            return List.of();
                        }
                        @Override
                        public boolean isTranslucent(BlockState state, BlockView view, BlockPos pos) {
                            return true;
                        }
                        public Direction facing(ItemPlacementContext ctx) {
                            return ctx.getPlayerFacing();
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val out = proj.resolve("src/main/java/com/demo/CustomFurnace.java").readText()
        assertTrue(out.contains("getDroppedStacks(BlockState state, LootContextParameterSet.Builder builder)"), out)
        assertTrue(out.contains("public boolean isTransparent(BlockState state, BlockView view, BlockPos pos)"), out)
        assertTrue(out.contains("return ctx.getHorizontalPlayerFacing();"), out)

        // Positive LVT alignment: unique monotonic insertion gap
        val aligned = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Z", "Lnet/minecraft/util/math/Vec3d;", "D", "D", "D", "I"),
            targetLvt = listOf(
                "Z", "Lnet/minecraft/util/math/Vec3d;",
                "Lnet/minecraft/util/math/BlockPos;", "Lnet/minecraft/block/BlockState;",
                "Lnet/minecraft/util/math/Vec3d;", "Lnet/minecraft/util/math/Vec3d;", "Lnet/minecraft/util/hit/HitResult;",
                "D", "D", "D", "I",
            ),
        )
        assertTrue(aligned is Fabric1192TypedApiPass.LvtAlignment.Insert, "Expected unique insertion alignment, got: $aligned")
        assertEquals(2, aligned.insertAt)
        assertEquals(5, aligned.descriptors.size)

        // Exact prefix match: no modification
        val exact = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Lnet/minecraft/util/Identifier;", "Lnet/minecraft/loot/LootTable;"),
            targetLvt = listOf("Lnet/minecraft/util/Identifier;", "Lnet/minecraft/loot/LootTable;", "I"),
        )
        assertTrue(exact is Fabric1192TypedApiPass.LvtAlignment.ExactMatch)

        // Negative LVT alignment: ambiguous / missing local must refuse
        val broken = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Z", "I"),
            targetLvt = listOf("Z", "D", "I", "D", "I"),
        )
        assertTrue(broken is Fabric1192TypedApiPass.LvtAlignment.Incompatible, "Expected incompatible refusal for ambiguous LVT, got: $broken")
    }

    @Test
    fun `parses JVM method descriptors and aligns Mixin Inject parameter insertions while refusing drift`() {
        val targetParams = Fabric1192TypedApiPass.parseMethodParamDescriptors(
            "(Lnet/minecraft/registry/DynamicRegistryManager;Lnet/minecraft/recipe/Recipe;Lnet/minecraft/util/collection/DefaultedList;I)Z"
        )
        assertEquals(
            listOf(
                "Lnet/minecraft/registry/DynamicRegistryManager;",
                "Lnet/minecraft/recipe/Recipe;",
                "Lnet/minecraft/util/collection/DefaultedList;",
                "I",
            ),
            targetParams,
        )

        // Positive: prepended DynamicRegistryManager parameter (AbstractFurnaceBlockEntity.craftRecipe)
        val prepended = Fabric1192TypedApiPass.alignFullParamList(
            expected = listOf("Lnet/minecraft/recipe/Recipe;", "Lnet/minecraft/util/collection/DefaultedList;", "I"),
            targetParams = targetParams!!,
        )
        assertTrue(prepended is Fabric1192TypedApiPass.LvtAlignment.Insert, "Expected prepended DynamicRegistryManager insertion, got: $prepended")
        assertEquals(0, prepended.insertAt)
        assertEquals(listOf("Lnet/minecraft/registry/DynamicRegistryManager;"), prepended.descriptors)

        // Exact match: no modification
        val same = Fabric1192TypedApiPass.alignFullParamList(targetParams, targetParams)
        assertTrue(same is Fabric1192TypedApiPass.LvtAlignment.ExactMatch)

        // Negative: removed parameter must refuse
        val removed = Fabric1192TypedApiPass.alignFullParamList(
            expected = listOf("I", "Z"),
            targetParams = listOf("I"),
        )
        assertTrue(removed is Fabric1192TypedApiPass.LvtAlignment.Incompatible)

        // Negative: ambiguous duplicate parameter insertion must refuse
        val ambiguous = Fabric1192TypedApiPass.alignFullParamList(
            expected = listOf("I"),
            targetParams = listOf("I", "I"),
        )
        assertTrue(ambiguous is Fabric1192TypedApiPass.LvtAlignment.Incompatible)
    }

    @Test
    fun `migrates Wave 9 nested DrawTexture, GUI_ICONS_TEXTURE, TooltipComponent, ScreenHandler, DamageTypes, local Material, Block Settings, and LocalCapture subtype narrowing`() {
        val proj = tempDir.resolve("wave9")
        writeProject(
            proj,
            mapOf(
                "com/demo/CustomHud.java" to """
                    package com.demo;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import net.minecraft.client.gui.DrawableHelper;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import net.minecraft.client.gui.tooltip.TooltipComponent;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.render.item.ItemRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.util.Identifier;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    public class CustomHud {
                        private static final Identifier TEX = new Identifier("demo", "tex.png");
                        public static void drawHud(MatrixStack matrices, boolean flag) {
                            RenderSystem.setShaderTexture(0, TEX);
                            if (flag) {
                                DrawableHelper.drawTexture(matrices, 1, 2, 0, 0, 9, 9, 256, 256);
                            }
                            RenderSystem.setShaderTexture(0, DrawableHelper.GUI_ICONS_TEXTURE);
                        }
                        @Mixin(InGameHud.class)
                        public static class HudMixin {
                            @Inject(method = "render", at = @At("TAIL"))
                            private void onRender(MatrixStack m, float tickDelta, CallbackInfo ci) {
                                CustomHud.drawHud(m, true);
                            }
                        }
                        public static class Tip implements TooltipComponent {
                            @Override public int getHeight() { return 10; }
                            @Override public int getWidth(TextRenderer tr) { return 10; }
                            @Override
                            public void drawItems(TextRenderer tr, int x, int y, MatrixStack matrices, ItemRenderer itemRenderer, int z) {
                                RenderSystem.setShaderTexture(0, TEX);
                                DrawableHelper.drawTexture(matrices, x, y, 0, 0, 9, 9, 256, 256);
                            }
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave9Core.java" to """
                    package com.demo;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.block.Material;
                    import net.minecraft.client.gui.widget.TextFieldWidget;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.screen.ScreenHandler;
                    import net.minecraft.screen.ScreenHandlerType;
                    import net.minecraft.util.registry.Registry;
                    public class Wave9Core extends Block {
                        public static final ScreenHandlerType<MyHandler> TYPE = new ScreenHandlerType<>(MyHandler::new);
                        public Wave9Core() {
                            super(Settings.of(Material.STONE));
                        }
                        public boolean checkLiquid(BlockState state) {
                            Material mat = state.getMaterial();
                            return !mat.isLiquid();
                        }
                        public boolean isVoid(DamageSource src) {
                            return src == DamageSource.OUT_OF_WORLD || src.isOutOfWorld();
                        }
                        public void focus(TextFieldWidget tf, PlayerEntity p) {
                            tf.setTextFieldFocused(true);
                            p.currentScreenHandler.close(p);
                            var k1 = Registry.STRUCTURE_PROCESSOR_LIST_KEY;
                            var k2 = Registry.STRUCTURE_POOL_KEY;
                        }
                        public static class MyHandler extends ScreenHandler {
                            public MyHandler(int syncId, net.minecraft.entity.player.PlayerInventory inv) { super(TYPE, syncId); }
                            @Override public ItemStack transferSlot(PlayerEntity player, int index) { return ItemStack.EMPTY; }
                            @Override public boolean canUse(PlayerEntity player) { return true; }
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val hud = proj.resolve("src/main/java/com/demo/CustomHud.java").readText()
        assertTrue(hud.contains("public static void drawHud(DrawContext matrices, boolean flag)"), hud)
        assertTrue(hud.contains("matrices.drawTexture(TEX, 1, 2, 0, 0, 9, 9, 256, 256);"), hud)
        assertTrue(hud.contains("new Identifier(\"textures/gui/icons.png\")"), hud)
        assertTrue(hud.contains("public void drawItems(TextRenderer tr, int x, int y, DrawContext matrices)"), hud)
        assertFalse(hud.contains("DrawableHelper"), hud)

        val core = proj.resolve("src/main/java/com/demo/Wave9Core.java").readText()
        assertTrue(core.contains("Settings.create().mapColor(MapColor.STONE_GRAY)"), core)
        assertTrue(core.contains("return !state.isLiquid();"), core)
        assertFalse(core.contains("net.minecraft.block.Material"), core)
        assertTrue(core.contains("src.isOf(DamageTypes.OUT_OF_WORLD)"), core)
        assertTrue(core.contains("tf.setFocused(true);"), core)
        assertTrue(core.contains("p.currentScreenHandler.onClosed(p);"), core)
        assertTrue(core.contains("new ScreenHandlerType<>(MyHandler::new, FeatureFlags.VANILLA_FEATURES)"), core)
        assertTrue(core.contains("public ItemStack quickMove(PlayerEntity player, int index)"), core)
        assertTrue(core.contains("RegistryKeys.PROCESSOR_LIST"), core)
        assertTrue(core.contains("RegistryKeys.TEMPLATE_POOL"), core)

        // Positive LocalCapture subtype narrowing (HitResult -> BlockHitResult)
        val narrow = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Ljava/util/List;", "Lnet/minecraft/util/hit/HitResult;", "Lnet/minecraft/util/math/BlockPos;"),
            targetLvt = listOf("Ljava/util/List;", "Lnet/minecraft/util/hit/BlockHitResult;", "Lnet/minecraft/util/math/BlockPos;"),
            isStrictSubtype = { sub, sup -> sub == "Lnet/minecraft/util/hit/BlockHitResult;" && sup == "Lnet/minecraft/util/hit/HitResult;" },
        )
        assertTrue(narrow is Fabric1192TypedApiPass.LvtAlignment.Narrow, "Expected subtype narrowing, got: $narrow")
        assertEquals(mapOf(1 to "Lnet/minecraft/util/hit/BlockHitResult;"), narrow.narrowed)

        // Negative: supertype widening (BlockHitResult -> HitResult) must still refuse
        val widen = Fabric1192TypedApiPass.alignLocalCaptureLvt(
            expected = listOf("Lnet/minecraft/util/hit/BlockHitResult;"),
            targetLvt = listOf("Lnet/minecraft/util/hit/HitResult;"),
            isStrictSubtype = { sub, sup -> sub == "Lnet/minecraft/util/hit/BlockHitResult;" && sup == "Lnet/minecraft/util/hit/HitResult;" },
        )
        assertTrue(widen is Fabric1192TypedApiPass.LvtAlignment.Incompatible, "Supertype widening must refuse: $widen")
    }

    @Test
    fun `migrates Wave 10 record accessors, ClientPlayNetworking lambdas, PlayerPublicKey ctors, FlowableFluid, WorldAccess ticks, and refuses custom DamageSource subclass`() {
        val proj = tempDir.resolve("wave10")
        writeProject(
            proj,
            mapOf(
                "com/demo/Ctx.java" to """
                    package com.demo;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    public record Ctx(ServerPlayerEntity player) {}
                """.trimIndent() + "\n",
                "com/demo/Handler.java" to """
                    package com.demo;
                    public interface Handler {
                        void accept(Ctx ctx, String arg);
                    }
                """.trimIndent() + "\n",
                "com/demo/Reg.java" to """
                    package com.demo;
                    public class Reg {
                        public static void register(String id, Handler handler) {}
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave10Uses.java" to """
                    package com.demo;
                    import com.mojang.authlib.GameProfile;
                    import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.client.gui.widget.TextFieldWidget;
                    import net.minecraft.client.network.AbstractClientPlayerEntity;
                    import net.minecraft.client.world.ClientWorld;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.fluid.FlowableFluid;
                    import net.minecraft.fluid.Fluids;
                    import net.minecraft.network.encryption.PlayerPublicKey;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.math.BlockPos;
                    import net.minecraft.world.World;
                    import net.minecraft.world.WorldAccess;
                    public abstract class Wave10Uses extends FlowableFluid {
                        public void registerAll() {
                            Reg.register("w", (ctx, arg) -> {
                                ServerWorld sw = ctx.player().getWorld();
                            });
                            ClientPlayNetworking.registerGlobalReceiver(new Identifier("demo", "pkt"), (client, handler, buf, sender) -> {
                                client.execute(() -> {
                                    var e = client.player.world.getEntityById(1);
                                });
                            });
                        }
                        @Override
                        protected boolean isInfinite() {
                            return false;
                        }
                        public void tickFluid(WorldAccess wa, BlockPos pos) {
                            wa.createAndScheduleFluidTick(pos, Fluids.WATER, 5);
                        }
                        public abstract static class SubPlayer extends PlayerEntity {
                            public SubPlayer(World w, BlockPos p, float y, GameProfile gp, PlayerPublicKey pk) {
                                super(w, p, y, gp, pk);
                            }
                        }
                        public abstract static class SubClientPlayer extends AbstractClientPlayerEntity {
                            public SubClientPlayer(ClientWorld w, GameProfile gp, PlayerPublicKey pk) {
                                super(w, gp, pk);
                            }
                        }
                        public static class MyScreen extends Screen {
                            int x = 10;
                            protected MyScreen() { super(Text.empty()); }
                            public void initField() {
                                new TextFieldWidget(this.textRenderer, this.x + 5, 0, 20, 10, Text.empty()) {
                                    public int innerX() { return this.x; }
                                };
                            }
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")

        val out = proj.resolve("src/main/java/com/demo/Wave10Uses.java").readText()
        assertTrue(out.contains("ServerWorld sw = ctx.player().getServerWorld();"), out)
        assertTrue(out.contains("client.player.getWorld().getEntityById(1)"), out)
        assertTrue(out.contains("protected boolean isInfinite(World world)"), out)
        assertTrue(out.contains("wa.scheduleFluidTick(pos, Fluids.WATER, 5);"), out)
        assertTrue(out.contains("super(w, p, y, gp);"), out)
        assertTrue(out.contains("super(w, gp);"), out)
        assertTrue(out.contains("this.x + 5"), "Outer Screen.x in constructor arg must NOT rewrite to getX(): $out")
        assertTrue(out.contains("return this.getX();"), "Inner TextFieldWidget.x must rewrite to getX(): $out")

        // Negative refusal: anonymous custom DamageSource(String) subclass
        val negProj = tempDir.resolve("wave10-neg-ds")
        writeProject(
            negProj,
            mapOf(
                "com/demo/CustomDs.java" to """
                    package com.demo;
                    import net.minecraft.entity.damage.DamageSource;
                    public class CustomDs {
                        public static final DamageSource CUSTOM = new DamageSource("custom") {
                            @Override public boolean bypassesArmor() { return true; }
                        };
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negRes = Fabric1192TypedApiPass(sdk).apply(negProj)
        assertTrue(
            negRes.refusals.any { it.ruleId == "fabric1192.damage-source" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal on anonymous custom DamageSource(String) subclass, got: ${negRes.refusals}",
        )
    }

    @Test
    fun `migrates Wave 11 SoundEvents Reference unwrap, PlaySoundS2CPacket entry wrap, ServerPlayerEntity mixin cast, ChunkLevelType, and retired Ladysnake repo URL`() {
        val proj = tempDir.resolve("wave11")
        writeProject(
            proj,
            mapOf(
                "com/demo/Wave11Sound.java" to """
                    package com.demo;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.network.packet.s2c.play.PlaySoundS2CPacket;
                    import net.minecraft.server.network.ServerPlayerEntity;
                    import net.minecraft.server.world.ChunkHolder;
                    import net.minecraft.sound.SoundCategory;
                    import net.minecraft.sound.SoundEvent;
                    import net.minecraft.sound.SoundEvents;
                    import org.spongepowered.asm.mixin.Mixin;
                    public class Wave11Sound {
                        void play(SoundEvent event) {
                            play(SoundEvents.UI_BUTTON_CLICK);
                            play(SoundEvents.BLOCK_NOTE_BLOCK_HAT);
                            var p = new PlaySoundS2CPacket(event, SoundCategory.MASTER, 0, 0, 0, 1f, 1f, 0L);
                        }
                        boolean checkLevel(ChunkHolder.LevelType lt) {
                            return lt == ChunkHolder.LevelType.ENTITY_TICKING;
                        }
                        @Mixin(ServerPlayerEntity.class)
                        public abstract static class SpeMixin extends PlayerEntity {
                            SpeMixin() { super(null, null, 0f, null); }
                            void tickMe() {
                                this.world.getTime();
                            }
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        proj.resolve("build.gradle").writeText(
            proj.resolve("build.gradle").readText() + "\nrepositories { maven { url 'https://ladysnake.jfrog.io/artifactory/mods' } }\n"
        )
        val sdk = Fabric1192SdkContext(null)
        val buildRes = Fabric1192GradleBuildPass(sdk).apply(proj)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(buildRes.refusals.isEmpty(), "Unexpected build refusals: ${buildRes.refusals}")
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")

        val bg = proj.resolve("build.gradle").readText()
        assertTrue(bg.contains("https://maven.ladysnake.org/releases"), bg)
        assertFalse(bg.contains("ladysnake.jfrog.io"), bg)

        val out = proj.resolve("src/main/java/com/demo/Wave11Sound.java").readText()
        assertTrue(out.contains("play(SoundEvents.UI_BUTTON_CLICK.value());"), out)
        assertTrue(out.contains("play(SoundEvents.BLOCK_NOTE_BLOCK_HAT.value());"), out)
        assertTrue(out.contains("new PlaySoundS2CPacket(Registries.SOUND_EVENT.getEntry(event),"), out)
        assertTrue(out.contains("boolean checkLevel(ChunkLevelType lt)"), out)
        assertTrue(out.contains("return lt == ChunkLevelType.ENTITY_TICKING;"), out)
        assertTrue(out.contains("((ServerPlayerEntity) (Object) this).getServerWorld().getTime();"), out)
    }

    @Test
    fun `migrates Wave 12 ItemGroup helper param propagation, CommandRegistryWrapper, DamageTypeTags, Vec3d toVector3f, and Entity getLeashOffset`() {
        val proj = tempDir.resolve("wave12")
        writeProject(
            proj,
            mapOf(
                "com/demo/Wave12Mod.java" to """
                    package com.demo;
                    import net.minecraft.block.Block;
                    import net.minecraft.command.CommandRegistryWrapper;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.minecraft.item.BlockItem;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.util.math.Vec3d;
                    import net.minecraft.util.math.Vec3f;
                    import net.minecraft.util.registry.Registry;
                    public class Wave12Mod {
                        private static Item register(Block b, ItemGroup group) {
                            return new BlockItem(b, new Item.Settings().group(group));
                        }
                        public static Item init(Block b) {
                            return register(b, ItemGroup.DECORATIONS);
                        }
                        public Object wrap() {
                            return CommandRegistryWrapper.of(Registry.ITEM);
                        }
                        public boolean checkDamage(DamageSource s) {
                            return s.isExplosive() || s.isProjectile() || s.isFire();
                        }
                        public Vec3f toVec(Vec3d a, Vec3d b) {
                            return new Vec3f(a.subtract(b));
                        }
                        public Vec3d leash(Entity e) {
                            return e.getLeashOffset();
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")

        val out = proj.resolve("src/main/java/com/demo/Wave12Mod.java").readText()
        assertTrue(out.contains("private static Item register(Block b, RegistryKey<ItemGroup> group)"), out)
        assertTrue(out.contains("register(b, ItemGroups.FUNCTIONAL)"), out)
        assertTrue(out.contains("return Registries.ITEM.getReadOnlyWrapper();"), out)
        assertFalse(out.contains("CommandRegistryWrapper"), out)
        assertTrue(out.contains("s.isIn(DamageTypeTags.IS_EXPLOSION)"), out)
        assertTrue(out.contains("s.isIn(DamageTypeTags.IS_PROJECTILE)"), out)
        assertTrue(out.contains("s.isIn(DamageTypeTags.IS_FIRE)"), out)
        assertTrue(out.contains("return a.subtract(b).toVector3f();"), out)
        assertTrue(out.contains("return e.getLeashOffset(1.0F);"), out)

        // Negative refusal: unsupported CommandRegistryWrapper static call
        val negProj = tempDir.resolve("wave12-neg-crw")
        writeProject(
            negProj,
            mapOf(
                "com/demo/BadCrw.java" to """
                    package com.demo;
                    import net.minecraft.command.CommandRegistryWrapper;
                    public class BadCrw {
                        Object x() { return CommandRegistryWrapper.unsupported(); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negRes = Fabric1192TypedApiPass(sdk).apply(negProj)
        assertTrue(
            negRes.refusals.any { it.ruleId == "fabric1192.registry-move" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal on unsupported CommandRegistryWrapper call, got: ${negRes.refusals}",
        )
    }

    @Test
    fun `migrates Wave 13 overloaded and transitive ItemGroup helpers, TooltipComponent delegation and overlay, TextRenderer TextLayerType, and ItemStack getEquipSound`() {
        val proj = tempDir.resolve("wave13")
        writeProject(
            proj,
            mapOf(
                "com/demo/OverloadedItems.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
                    import net.fabricmc.fabric.api.item.v1.FabricItemSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.item.BlockItem;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.util.Identifier;
                    import net.minecraft.util.registry.Registry;
                    public class OverloadedItems {
                        public static final ItemGroup CUSTOM_TAB = FabricItemGroupBuilder.build(new Identifier("demo", "tab"), () -> ItemStack.EMPTY);
                        private static Item register(Block block, ItemGroup group) {
                            return register(new BlockItem(block, new Item.Settings().group(group)));
                        }
                        private static Item register(BlockItem item) {
                            return register(item.getBlock(), (Item) item);
                        }
                        protected static Item register(Block block, Item item) {
                            return register(Registry.BLOCK.getId(block), item);
                        }
                        private static Item register(Identifier id, Item item) {
                            return Registry.register(Registry.ITEM, id, item);
                        }
                        private static Block registerBlock(String name, Block block, ItemGroup group) {
                            registerBlockItem(name, block, group);
                            return Registry.register(Registry.BLOCK, new Identifier("demo", name), block);
                        }
                        private static Item registerBlockItem(String name, Block block, ItemGroup group) {
                            return Registry.register(Registry.ITEM, new Identifier("demo", name),
                                new BlockItem(block, new FabricItemSettings().group(group)));
                        }
                        private static Item registerCustom(Block block, ItemGroup group) {
                            return new BlockItem(block, new Item.Settings().group(group));
                        }
                        public static void init(Block b) {
                            register(b, ItemGroup.DECORATIONS);
                            registerBlock("comp", b, ItemGroup.BUILDING_BLOCKS);
                            registerCustom(b, CUSTOM_TAB);
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/Wave13UiAndSound.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.gui.tooltip.TooltipComponent;
                    import net.minecraft.client.render.VertexConsumerProvider;
                    import net.minecraft.client.render.item.ItemRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.sound.SoundEvent;
                    import net.minecraft.util.math.Matrix4f;
                    public class Wave13UiAndSound {
                        private TextRenderer textRenderer;
                        public void drawBer(String s, Matrix4f mat, VertexConsumerProvider vcp, boolean flag, int light) {
                            this.textRenderer.draw(s, 0, 0, 0xFFFFFF, false, mat, vcp, false, 0, light);
                            this.textRenderer.draw(s, 0, 0, 0xFFFFFF, false, mat, vcp, true, 0, light);
                            this.textRenderer.draw(s, 0, 0, 0xFFFFFF, false, mat, vcp, flag, 0, light);
                        }
                        public SoundEvent equip(ItemStack stack) {
                            return stack.getEquipSound();
                        }
                        public static class LayoutTip implements TooltipComponent {
                            private List<TooltipComponent> children;
                            @Override public int getHeight() { return 18; }
                            @Override public int getWidth(TextRenderer tr) { return 18; }
                            @Override
                            public void drawItems(TextRenderer tr, int x, int y, MatrixStack matrices, ItemRenderer itemRenderer, int z) {
                                for (TooltipComponent tc : children) {
                                    tc.drawItems(tr, x, y, matrices, itemRenderer, z);
                                }
                            }
                        }
                        public static class StackTip implements TooltipComponent {
                            private ItemStack stack;
                            @Override public int getHeight() { return 18; }
                            @Override public int getWidth(TextRenderer tr) { return 18; }
                            @Override
                            public void drawItems(TextRenderer tr, int x, int y, MatrixStack matrices, ItemRenderer itemRenderer, int z) {
                                itemRenderer.renderInGui(stack, x, y);
                                itemRenderer.renderGuiItemOverlay(tr, stack, x, y, "2");
                            }
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected refusals: ${apiRes.refusals}")

        val items = proj.resolve("src/main/java/com/demo/OverloadedItems.java").readText()
        assertTrue(items.contains("private static Item register(Block block, RegistryKey<ItemGroup> group)"), items)
        assertTrue(items.contains("protected static Item register(Block block, Item item)"), items)
        assertTrue(items.contains("private static Block registerBlock(String name, Block block, RegistryKey<ItemGroup> group)"), items)
        assertTrue(items.contains("private static Item registerBlockItem(String name, Block block, RegistryKey<ItemGroup> group)"), items)
        assertTrue(items.contains("private static Item registerCustom(Block block, ItemGroup group)"), "Custom ItemGroup helper must NOT widen: $items")

        val ui = proj.resolve("src/main/java/com/demo/Wave13UiAndSound.java").readText()
        assertTrue(ui.contains("TextRenderer.TextLayerType.NORMAL"), ui)
        assertTrue(ui.contains("TextRenderer.TextLayerType.SEE_THROUGH"), ui)
        assertTrue(ui.contains("((flag) ? TextRenderer.TextLayerType.SEE_THROUGH : TextRenderer.TextLayerType.NORMAL)"), ui)
        assertTrue(ui.contains("Optional.ofNullable(Equipment.fromStack(stack)).map(Equipment::getEquipSound).orElse(null)"), ui)
        assertTrue(ui.contains("tc.drawItems(tr, x, y, matrices);"), ui)
        assertTrue(ui.contains("matrices.drawItem(stack, x, y);"), ui)
        assertTrue(ui.contains("matrices.drawItemInSlot(tr, stack, x, y, \"2\");"), ui)
        assertFalse(ui.contains("ItemRenderer itemRenderer, int z"), ui)

        // Negative refusal: TooltipComponent.drawItems referencing dropped z directly must refuse
        val negTip = tempDir.resolve("wave13-neg-tip")
        writeProject(
            negTip,
            mapOf(
                "com/demo/BadTip.java" to """
                    package com.demo;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.gui.tooltip.TooltipComponent;
                    import net.minecraft.client.render.item.ItemRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    public class BadTip implements TooltipComponent {
                        @Override public int getHeight() { return 10; }
                        @Override public int getWidth(TextRenderer tr) { return 10; }
                        @Override
                        public void drawItems(TextRenderer tr, int x, int y, MatrixStack matrices, ItemRenderer itemRenderer, int z) {
                            matrices.translate(0, 0, z);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negTipRes = Fabric1192TypedApiPass(sdk).apply(negTip)
        assertTrue(
            negTipRes.refusals.any { it.ruleId == "fabric1192.draw-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal when TooltipComponent.drawItems uses z directly, got: ${negTipRes.refusals}",
        )
    }

    @Test
    fun `migrates Wave 14 TameableEntity method_48926, LootContextParameterSet Builder add and seed-preserving random, and refuses removed 1192 chat signing types`() {
        val proj = tempDir.resolve("wave14")
        writeProject(
            proj,
            mapOf(
                "com/demo/PetEntity.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.entity.passive.TameableEntity;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.LootTables;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextParameters;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.math.random.Random;
                    import net.minecraft.world.World;
                    public class PetEntity extends TameableEntity {
                        public PetEntity(EntityType<? extends PetEntity> type, World world) { super(type, world); }
                        public List<ItemStack> gifts(Random random) {
                            LootTable table = this.world.getServer().getLootManager().getTable(LootTables.CAT_MORNING_GIFT_GAMEPLAY);
                            LootContext.Builder builder = (new LootContext.Builder((ServerWorld) this.world))
                                .parameter(LootContextParameters.THIS_ENTITY, this)
                                .optionalParameter(LootContextParameters.ORIGIN, this.getPos())
                                .random(random);
                            return table.generateLoot(builder.build(LootContextTypes.GIFT));
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val sdk = Fabric1192SdkContext(null)
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        val resRes = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        assertTrue(resRes.refusals.isEmpty(), "Unexpected resource refusals: ${resRes.refusals}")

        val pet = proj.resolve("src/main/java/com/demo/PetEntity.java").readText()
        assertTrue(pet.contains("public EntityView method_48926()"), pet)
        assertTrue(pet.contains("return this.getWorld();"), pet)
        assertTrue(pet.contains("getLootManager().getLootTable("), pet)
        assertTrue(pet.contains("LootContextParameterSet.Builder builder ="), pet)
        assertTrue(pet.contains(".add(LootContextParameters.THIS_ENTITY, this)"), pet)
        assertTrue(pet.contains(".addOptional(LootContextParameters.ORIGIN, this.getPos())"), pet)
        assertFalse(pet.contains(".random(random)"), pet)
        assertTrue(pet.contains("table.generateLoot(builder.build(LootContextTypes.GIFT), random.nextLong())"), pet)

        // Negative 1: LootContext.Builder.random(...) without matching LootTable.generateLoot(...) must fail closed
        val negLoot = tempDir.resolve("wave14-neg-loot")
        writeProject(
            negLoot,
            mapOf(
                "com/demo/LooseLoot.java" to """
                    package com.demo;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.math.random.Random;
                    public class LooseLoot {
                        LootContext.Builder make(ServerWorld sw, Random r) {
                            return new LootContext.Builder(sw).random(r);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negLootRes = Fabric1192TypedApiPass(sdk).apply(negLoot)
        assertTrue(
            negLootRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal on detached LootContext.Builder.random(...), got: ${negLootRes.refusals}",
        )

        // Negative 2: Wildcard-imported deleted 1.19.2 chat signing types must refuse cleanly at port time
        val negChat = tempDir.resolve("wave14-neg-chat")
        writeProject(
            negChat,
            mapOf(
                "com/demo/OldChat.java" to """
                    package com.demo;
                    import net.minecraft.network.message.*;
                    public class OldChat {
                        Object make() { return new MessageMetadata(null, null, 0L); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        Fabric1192TypedApiPass(sdk).apply(negChat)
        val negChatRes = Fabric1192ResourcePass(sdk).apply(negChat)
        assertTrue(
            negChatRes.refusals.any { it.ruleId == "fabric1192.validate-no-deleted-imports" && it.reason.contains("MessageMetadata") },
            "Expected fail-closed refusal on wildcard-imported MessageMetadata, got: ${negChatRes.refusals}",
        )
    }

    @Test
    fun `verifies BytecodeIndex first-jar-wins precedence and hasMethodInHierarchy across interfaces`() {
        val pool1 = javassist.ClassPool(true)
        val iface = pool1.makeInterface("com.demo.LookupIface")
        iface.addMethod(javassist.CtNewMethod.make("public String getLootTable(String id) { return id; }", iface))
        val impl = pool1.makeClass("com.demo.LookupImpl")
        impl.addInterface(iface)
        val main1 = pool1.makeClass("com.demo.MainClass")
        main1.addMethod(javassist.CtNewMethod.make("public static void main(String[] a) {}", main1))
        main1.addMethod(javassist.CtNewMethod.make("public static void main(String[] a, boolean b) {}", main1))

        val pool2 = javassist.ClassPool(true)
        val main2 = pool2.makeClass("com.demo.MainClass")
        main2.addMethod(javassist.CtNewMethod.make("public static void main(String[] a) {}", main2))

        fun writeJar(path: Path, vararg classes: javassist.CtClass) {
            java.util.jar.JarOutputStream(Files.newOutputStream(path)).use { jos ->
                for (c in classes) {
                    jos.putNextEntry(java.util.jar.JarEntry(c.name.replace('.', '/') + ".class"))
                    jos.write(c.toBytecode())
                    jos.closeEntry()
                }
            }
        }
        val jar1 = tempDir.resolve("first.jar")
        val jar2 = tempDir.resolve("second.jar")
        writeJar(jar1, iface, impl, main1)
        writeJar(jar2, main2)

        val idx = Fabric1192SdkContext.BytecodeIndex(listOf(jar1, jar2))
        val sigs = idx.getMethodSignatures("com.demo.MainClass", "main")
        assertEquals(2, sigs.size, "First JAR must take precedence over later duplicate class in classpath: $sigs")
        assertFalse(idx.hasMethod("com.demo.LookupImpl", "getLootTable"))
        assertTrue(idx.hasMethodInHierarchy("com.demo.LookupImpl", "getLootTable"))
    }

    private fun snapshotProjectFiles(root: Path): Map<String, String> {
        val snap = sortedMapOf<String, String>()
        Files.walk(root).use { stream ->
            stream.filter { Files.isRegularFile(it) }.forEach { p ->
                snap[root.relativize(p).toString().replace('\\', '/')] = p.readText()
            }
        }
        return snap
    }

    @Test
    fun `enforces zero disk mutations on cross-pass and intra-pass refusals and during analyze`() {
        val provider = Fabric1192ToFabric1201RulePackProvider()
        val route = com.modporter.routes.MigrationRoute(
            id = "fabric-1.19.2-to-fabric-1.20.1",
            from = "fabric@1.19.2",
            to = "fabric@1.20.1",
            rulePacks = listOf("fabric1192-fabric1201"),
            validationProfile = "fabric-1.20.1",
            status = com.modporter.routes.RouteStatus.EXPERIMENTAL,
        )
        val ctx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfile("fabric@1.19.2", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.19.2", ">=0.14.21", 10, 9),
            target = com.modporter.platforms.PlatformProfile("fabric@1.20.1", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.20.1", ">=0.14.21", 15, 15),
        )

        // 1. Cross-pass refusal: Pass 1 & Pass 2 succeed cleanly, Pass 3 refuses pack.mcmeta overlays -> ZERO disk mutations
        val crossProj = tempDir.resolve("m11-cross-refuse")
        writeProject(
            crossProj,
            mapOf(
                "com/demo/ValidMod.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Material;
                    public class ValidMod {
                        public static final Block B = new Block(FabricBlockSettings.of(Material.STONE));
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf("pack.mcmeta" to """{"pack":{"pack_format":9},"overlays":{"entries":[]}}"""),
        )
        val crossBefore = snapshotProjectFiles(crossProj)
        val crossPasses = provider.create(ctx, com.modporter.registry.PipelineOptions())
        val crossResults = crossPasses.map { it.apply(crossProj) }
        assertTrue(crossResults.any { it.refusals.isNotEmpty() }, "Expected Pass 3 refusal on overlays")
        assertEquals(crossBefore, snapshotProjectFiles(crossProj), "Cross-pass refusal must leave EVERY file on disk untouched")

        // 2. Cross-pass analyze() on a clean migratable project with generated accessWidener -> ZERO disk mutations
        val analyzeProj = tempDir.resolve("m11-analyze-clean")
        writeProject(
            analyzeProj,
            mapOf(
                "com/demo/BiomeMod.java" to """
                    package com.demo;
                    import net.minecraft.world.biome.Biome;
                    public class BiomeMod {
                        public float rain(Biome b) { return b.getDownfall(); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val analyzeBefore = snapshotProjectFiles(analyzeProj)
        val analyzePasses = provider.create(ctx, com.modporter.registry.PipelineOptions())
        val analyzeResults = analyzePasses.map { it.analyze(analyzeProj) }
        assertTrue(analyzeResults.all { it.refusals.isEmpty() }, "Unexpected analyze refusals: ${analyzeResults.flatMap { it.refusals }}")
        assertTrue(analyzeResults.sumOf { it.changes.size } > 0, "Expected reported changes during analyze()")
        assertEquals(analyzeBefore, snapshotProjectFiles(analyzeProj), "analyze() must never mutate disk")

        // 3. Cross-pass apply() on the same project flushes BOTH GradleBuildPass AND ResourcePass build.gradle edits atomically
        val applyPasses = provider.create(ctx, com.modporter.registry.PipelineOptions())
        val applyResults = applyPasses.map { it.apply(analyzeProj) }
        assertTrue(applyResults.all { it.refusals.isEmpty() }, "Unexpected apply refusals: ${applyResults.flatMap { it.refusals }}")
        val finalBuildGradle = analyzeProj.resolve("build.gradle").readText()
        assertTrue(finalBuildGradle.contains("1.8.13"), "GradleBuildPass edit must be preserved: $finalBuildGradle")
        assertTrue(finalBuildGradle.contains("accessWidenerPath"), "ResourcePass accessWidener edit must build on staged build.gradle: $finalBuildGradle")

        // 4. Intra-pass refusal in GradleBuildPass ([MISSING_TARGET_SDK] on gradle.properties) -> ZERO disk mutations
        val sdkLockDir = tempDir.resolve("m11-sdk-lock")
        Files.createDirectories(sdkLockDir)
        fun writeDummyJar(path: Path, entryName: String, body: String): String {
            java.util.jar.JarOutputStream(Files.newOutputStream(path)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry(entryName))
                jos.write(body.toByteArray())
                jos.closeEntry()
            }
            val md = java.security.MessageDigest.getInstance("SHA-256")
            return java.util.HexFormat.of().formatHex(md.digest(Files.readAllBytes(path)))
        }
        val srcSha = writeDummyJar(sdkLockDir.resolve("src.jar"), "marker1192.txt", "1.19.2")
        val tgtSha = writeDummyJar(sdkLockDir.resolve("tgt.jar"), "marker1201.txt", "1.20.1")
        val lockFile = sdkLockDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.19.2-to-fabric-1.20.1",
              "source": { "path": "src.jar", "sha256": "$srcSha" },
              "target": { "path": "tgt.jar", "sha256": "$tgtSha" },
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent() + "\n"
        )
        val missingSdkProj = tempDir.resolve("m11-gradle-refuse")
        writeProject(missingSdkProj, mapOf("com/demo/Ok.java" to "package com.demo; public class Ok {}\n"))
        val gradleBefore = snapshotProjectFiles(missingSdkProj)
        val sdkWithEmptyPair = Fabric1192SdkContext(com.modporter.registry.SdkPair.resolve(lockFile, ctx))
        val gradleRes = Fabric1192GradleBuildPass(sdkWithEmptyPair).apply(missingSdkProj)
        assertTrue(
            gradleRes.refusals.any { it.reason.contains("[MISSING_TARGET_SDK]") },
            "Expected [MISSING_TARGET_SDK] refusal on referenced fabric_version/loader_version, got: ${gradleRes.refusals}",
        )
        assertEquals(gradleBefore, snapshotProjectFiles(missingSdkProj), "Intra-pass Gradle refusal must leave wrapper/properties/build untouched")

        // 5. Intra-pass refusal in TypedApiPass (File A valid, File B unknown Material) -> File A untouched on disk
        val apiProj = tempDir.resolve("m11-api-refuse")
        writeProject(
            apiProj,
            mapOf(
                "com/demo/FileA.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Material;
                    public class FileA {
                        public static final Block B = new Block(FabricBlockSettings.of(Material.STONE));
                    }
                """.trimIndent() + "\n",
                "com/demo/FileB.java" to """
                    package com.demo;
                    import net.fabricmc.fabric.api.object.builder.v1.block.FabricBlockSettings;
                    import net.minecraft.block.Block;
                    import net.minecraft.block.Material;
                    public class FileB {
                        public static final Block BAD = new Block(FabricBlockSettings.of(Material.NON_EXISTENT_MAT));
                    }
                """.trimIndent() + "\n",
            ),
        )
        val apiBefore = snapshotProjectFiles(apiProj)
        val apiRes = Fabric1192TypedApiPass(Fabric1192SdkContext(null)).apply(apiProj)
        assertTrue(apiRes.refusals.isNotEmpty(), "Expected intra-pass refusal on unknown Material")
        assertEquals(apiBefore, snapshotProjectFiles(apiProj), "Intra-pass TypedApiPass refusal must leave FileA untouched on disk")
    }

    @Test
    fun `refuses static imports, static wildcard imports, wildcard static calls, static field reads, and same-package deleted 1192 types`() {
        val sdk = Fabric1192SdkContext(null)
        val cases = listOf(
            "static-single" to ("com/demo/A.java" to """
                package com.demo;
                import static net.minecraft.network.message.DecoratedContents.EMPTY;
                public class A { Object x = EMPTY; }
            """.trimIndent() + "\n"),
            "static-wildcard" to ("com/demo/B.java" to """
                package com.demo;
                import static net.minecraft.network.message.MessageMetadata.*;
                public class B {}
            """.trimIndent() + "\n"),
            "wildcard-static-call" to ("com/demo/C.java" to """
                package com.demo;
                import net.minecraft.network.message.*;
                public class C { Object x() { return MessageMetadata.of(null); } }
            """.trimIndent() + "\n"),
            "wildcard-static-field" to ("com/demo/D.java" to """
                package com.demo;
                import net.minecraft.network.message.*;
                public class D { Object x() { return DecoratedContents.EMPTY; } }
            """.trimIndent() + "\n"),
            "same-package-type" to ("net/minecraft/network/message/E.java" to """
                package net.minecraft.network.message;
                public class E { MessageMetadata m; }
            """.trimIndent() + "\n"),
        )
        for ((name, fileSpec) in cases) {
            val proj = tempDir.resolve("m11-del-$name")
            writeProject(proj, mapOf(fileSpec))
            val res = Fabric1192ResourcePass(sdk).apply(proj)
            assertTrue(
                res.refusals.any { it.ruleId == "fabric1192.validate-no-deleted-imports" },
                "Case '$name' must refuse deleted 1.19.2 symbol, got refusals=${res.refusals}",
            )
        }
    }

    @Test
    fun `migrates LootContext putDrop to addDynamicDrop, skips Override ItemGroup helper, and refuses LootContext consumers`() {
        val sdk = Fabric1192SdkContext(null)

        // Positive: putDrop((unusedCtx, consumer) -> ...) -> addDynamicDrop((consumer) -> ...) + @Override ItemGroup helper NOT widened
        val posProj = tempDir.resolve("m11-loot-pos")
        writeProject(
            posProj,
            mapOf(
                "com/demo/PutDropAndOverride.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.block.Block;
                    import net.minecraft.item.BlockItem;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextParameters;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.Identifier;
                    public class PutDropAndOverride implements ItemFactory {
                        public List<ItemStack> gen(LootTable table, ServerWorld sw, Identifier id, ItemStack drop) {
                            return table.generateLoot(
                                new LootContext.Builder(sw)
                                    .parameter(LootContextParameters.BLOCK_STATE, null)
                                    .putDrop(id, (ctx, consumer) -> consumer.accept(drop))
                                    .build(LootContextTypes.GIFT)
                            );
                        }
                        @Override
                        public Item make(Block b, ItemGroup g) {
                            return new BlockItem(b, new Item.Settings().group(g));
                        }
                        public void init(Block b) {
                            make(b, ItemGroup.DECORATIONS);
                        }
                    }
                    interface ItemFactory {
                        Item make(Block b, ItemGroup g);
                    }
                """.trimIndent() + "\n",
            ),
        )
        val posRes = Fabric1192TypedApiPass(sdk).apply(posProj)
        assertTrue(posRes.refusals.isEmpty(), "Unexpected refusals: ${posRes.refusals}")
        val posOut = posProj.resolve("src/main/java/com/demo/PutDropAndOverride.java").readText()
        assertTrue(posOut.contains("new LootContextParameterSet.Builder(sw)"), posOut)
        assertTrue(posOut.contains(".add(LootContextParameters.BLOCK_STATE, null)"), posOut)
        assertTrue(posOut.contains(".addDynamicDrop(id, (consumer) -> consumer.accept(drop))"), posOut)
        assertTrue(posOut.contains("public Item make(Block b, ItemGroup g)"), "@Override method parameter must NOT be widened: $posOut")

        // Negative 1: putDrop lambda uses removed LootContext parameter -> refuse fail-closed
        val negPutDropCtx = tempDir.resolve("m11-loot-neg-putdrop-ctx")
        writeProject(
            negPutDropCtx,
            mapOf(
                "com/demo/PutDropUsesCtx.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextParameters;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.Identifier;
                    public class PutDropUsesCtx {
                        public List<ItemStack> gen(LootTable table, ServerWorld sw, Identifier id) {
                            return table.generateLoot(
                                new LootContext.Builder(sw)
                                    .putDrop(id, (ctx, consumer) -> consumer.accept(ctx.get(LootContextParameters.TOOL)))
                                    .build(LootContextTypes.GIFT)
                            );
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negPutDropCtxRes = Fabric1192TypedApiPass(sdk).apply(negPutDropCtx)
        assertTrue(
            negPutDropCtxRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal when putDrop lambda uses LootContext param, got: ${negPutDropCtxRes.refusals}",
        )

        // Negative 2: putDrop receives a LootContext.Dropper variable -> refuse fail-closed
        val negPutDropVar = tempDir.resolve("m11-loot-neg-putdrop-var")
        writeProject(
            negPutDropVar,
            mapOf(
                "com/demo/PutDropVar.java" to """
                    package com.demo;
                    import java.util.List;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.LootTable;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.Identifier;
                    public class PutDropVar {
                        public List<ItemStack> gen(LootTable table, ServerWorld sw, Identifier id, LootContext.Dropper drop) {
                            return table.generateLoot(
                                new LootContext.Builder(sw)
                                    .putDrop(id, drop)
                                    .build(LootContextTypes.GIFT)
                            );
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negPutDropVarRes = Fabric1192TypedApiPass(sdk).apply(negPutDropVar)
        assertTrue(
            negPutDropVarRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal when putDrop takes LootContext.Dropper variable, got: ${negPutDropVarRes.refusals}",
        )

        // Negative 3: LootContext ctx = new LootContext.Builder(sw).build(LootContextTypes.GIFT);
        val negAssign = tempDir.resolve("m11-loot-neg-assign")
        writeProject(
            negAssign,
            mapOf(
                "com/demo/AssignCtx.java" to """
                    package com.demo;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    import net.minecraft.server.world.ServerWorld;
                    public class AssignCtx {
                        LootContext buildIt(ServerWorld sw) {
                            LootContext ctx = new LootContext.Builder(sw).build(LootContextTypes.GIFT);
                            return ctx;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val beforeAssign = snapshotProjectFiles(negAssign)
        val negAssignRes = Fabric1192TypedApiPass(sdk).apply(negAssign)
        assertTrue(
            negAssignRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal when .build(...) is assigned to LootContext, got: ${negAssignRes.refusals}",
        )
        assertEquals(beforeAssign, snapshotProjectFiles(negAssign), "Refused LootContext file must remain untouched on disk")

        // Negative 2: unattached return new LootContext.Builder(sw);
        val negRet = tempDir.resolve("m11-loot-neg-ret")
        writeProject(
            negRet,
            mapOf(
                "com/demo/RetBuilder.java" to """
                    package com.demo;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.server.world.ServerWorld;
                    public class RetBuilder {
                        LootContext.Builder make(ServerWorld sw) {
                            return new LootContext.Builder(sw);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negRetRes = Fabric1192TypedApiPass(sdk).apply(negRet)
        assertTrue(
            negRetRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal on unattached returned LootContext.Builder, got: ${negRetRes.refusals}",
        )

        // Negative 3: LootCondition.test(b.build(LootContextTypes.GIFT)) expects LootContext
        val negCond = tempDir.resolve("m11-loot-neg-cond")
        writeProject(
            negCond,
            mapOf(
                "com/demo/CondCheck.java" to """
                    package com.demo;
                    import net.minecraft.loot.condition.LootCondition;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextTypes;
                    public class CondCheck {
                        boolean check(LootCondition c, LootContext.Builder b) {
                            return c.test(b.build(LootContextTypes.GIFT));
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negCondRes = Fabric1192TypedApiPass(sdk).apply(negCond)
        assertTrue(
            negCondRes.refusals.any { it.ruleId == "fabric1192.loot-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal when builder.build(...) is passed to LootCondition.test(LootContext), got: ${negCondRes.refusals}",
        )
    }

    @Test
    fun `migrates GameRenderer shaders, TooltipContext Default, TranslatableTextContent, server-translations-api, and deleted wildcard package imports`() {
        val sdk = Fabric1192SdkContext(null)
        val proj = tempDir.resolve("m12-apis-pos")
        writeProject(
            proj,
            mapOf(
                "com/demo/M12Apis.java" to """
                    package com.demo;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import fr.catcore.server.translations.api.LocalizationTarget;
                    import fr.catcore.server.translations.api.text.LocalizableText;
                    import java.util.function.Supplier;
                    import net.minecraft.client.item.TooltipContext;
                    import net.minecraft.client.render.GameRenderer;
                    import net.minecraft.text.Text;
                    import net.minecraft.text.TranslatableTextContent;
                    import net.minecraft.util.math.Vec3f;
                    import net.minecraft.util.registry.*;
                    import net.minecraft.tag.*;
                    public class M12Apis {
                        public Object shader() {
                            RenderSystem.setShader(GameRenderer::getPositionTexShader);
                            return GameRenderer.getPositionColorShader();
                        }
                        public TooltipContext tip(boolean adv) {
                            return adv ? TooltipContext.Default.ADVANCED : TooltipContext.Default.NORMAL;
                        }
                        public TranslatableTextContent text(Object[] args) {
                            TranslatableTextContent a = new TranslatableTextContent("key.a");
                            return new TranslatableTextContent("key.b", args);
                        }
                        public Text loc(Text t, LocalizationTarget target) {
                            return LocalizableText.asLocalizedFor(t, target);
                        }
                        public Object rot(Vec3f axis, float deg) {
                            return axis.getDegreesQuaternion(deg);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("src/main/java/com/demo/M12Apis.java").readText()
        assertTrue(out.contains("GameRenderer::getPositionTexProgram"), out)
        assertTrue(out.contains("GameRenderer.getPositionColorProgram()"), out)
        assertTrue(out.contains("TooltipContext.ADVANCED"), out)
        assertTrue(out.contains("TooltipContext.BASIC"), out)
        assertTrue(out.contains("new TranslatableTextContent(\"key.a\", null, TranslatableTextContent.EMPTY_ARGUMENTS)"), out)
        assertTrue(out.contains("new TranslatableTextContent(\"key.b\", null, args)"), out)
        assertTrue(out.contains("import xyz.nucleoid.server.translations.api.LocalizationTarget;"), out)
        assertTrue(out.contains("import xyz.nucleoid.server.translations.api.Localization;"), out)
        assertTrue(out.contains("Localization.text(t, target)"), out)
        assertFalse(out.contains("fr.catcore.server.translations"), out)
        assertTrue(out.contains("new Quaternionf().fromAxisAngleDeg(axis, deg)"), out)
        assertTrue(out.contains("import net.minecraft.registry.*;"), out)
        assertTrue(out.contains("import net.minecraft.registry.tag.*;"), out)
        assertFalse(out.contains("net.minecraft.util.registry.*"), out)

        // Negative: direct LocalizableText type reference fails closed
        val negLoc = tempDir.resolve("m12-loc-neg")
        writeProject(
            negLoc,
            mapOf(
                "com/demo/BadLoc.java" to """
                    package com.demo;
                    import fr.catcore.server.translations.api.text.LocalizableText;
                    public class BadLoc {
                        LocalizableText field;
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negLocRes = Fabric1192TypedApiPass(sdk).apply(negLoc)
        assertTrue(
            negLocRes.refusals.any { it.ruleId == "fabric1192.server-translations" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal for direct LocalizableText type ref, got: ${negLocRes.refusals}",
        )
    }

    @Test
    fun `migrates Toast draw, InGameHud Invoker renderOverlay, nested lambda drawTexture, and refuses unattached Invoker renderOverlay`() {
        val sdk = Fabric1192SdkContext(null)
        val proj = tempDir.resolve("m12-gui-pos")
        writeProject(
            proj,
            mapOf(
                "com/demo/DemoToast.java" to """
                    package com.demo;
                    import net.minecraft.client.toast.SystemToast;
                    import net.minecraft.client.toast.ToastManager;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.text.Text;
                    public class DemoToast extends SystemToast {
                        public DemoToast(Type t, Text title, Text desc) { super(t, title, desc); }
                        @Override
                        public Visibility draw(MatrixStack matrices, ToastManager manager, long startTime) {
                            return super.draw(matrices, manager, startTime);
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/OverlayInvoker.java" to """
                    package com.demo;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import net.minecraft.util.Identifier;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Invoker;
                    @Mixin(InGameHud.class)
                    public interface OverlayInvoker {
                        @Invoker("renderOverlay")
                        void invokeOverlay(Identifier texture, float opacity);
                    }
                """.trimIndent() + "\n",
                "com/demo/OverlayHudMixin.java" to """
                    package com.demo;
                    import com.mojang.blaze3d.systems.RenderSystem;
                    import java.util.Optional;
                    import net.minecraft.client.gui.DrawableHelper;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.util.Identifier;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
                    @Mixin(InGameHud.class)
                    public abstract class OverlayHudMixin {
                        @Inject(method = "render", at = @At("TAIL"))
                        void onRender(MatrixStack matrices, float tickDelta, CallbackInfo ci) {
                            OverlayInvoker inv = (OverlayInvoker) this;
                            inv.invokeOverlay(new Identifier("demo", "tex.png"), 1.0f);
                            Optional.of(new Identifier("demo", "badge.png")).ifPresent(tex -> {
                                RenderSystem.setShaderTexture(0, tex);
                                DrawableHelper.drawTexture(matrices, 1, 2, 0f, 0f, 16, 16, 16, 16);
                            });
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val toastOut = proj.resolve("src/main/java/com/demo/DemoToast.java").readText()
        assertTrue(toastOut.contains("public Visibility draw(DrawContext matrices, ToastManager manager, long startTime)"), toastOut)
        val invOut = proj.resolve("src/main/java/com/demo/OverlayInvoker.java").readText()
        assertTrue(invOut.contains("void invokeOverlay(DrawContext context, Identifier texture, float opacity)"), invOut)
        val hudOut = proj.resolve("src/main/java/com/demo/OverlayHudMixin.java").readText()
        assertTrue(hudOut.contains("inv.invokeOverlay(matrices, new Identifier(\"demo\", \"tex.png\"), 1.0f)"), hudOut)
        assertTrue(hudOut.contains("matrices.drawTexture(tex, 1, 2, 0f, 0f, 16, 16, 16, 16)"), hudOut)
        assertFalse(hudOut.contains("DrawableHelper"), hudOut)

        // Negative: calling @Invoker("renderOverlay") outside a DrawContext method fails closed
        val negProj = tempDir.resolve("m12-gui-neg")
        writeProject(
            negProj,
            mapOf(
                "com/demo/OverlayInvoker.java" to """
                    package com.demo;
                    import net.minecraft.client.gui.hud.InGameHud;
                    import net.minecraft.util.Identifier;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.gen.Invoker;
                    @Mixin(InGameHud.class)
                    public interface OverlayInvoker {
                        @Invoker("renderOverlay")
                        void invokeOverlay(Identifier texture, float opacity);
                    }
                """.trimIndent() + "\n",
                "com/demo/BadCaller.java" to """
                    package com.demo;
                    import net.minecraft.util.Identifier;
                    public class BadCaller {
                        void run(OverlayInvoker inv) {
                            inv.invokeOverlay(new Identifier("demo", "a.png"), 1.0f);
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negRes = Fabric1192TypedApiPass(sdk).apply(negProj)
        assertTrue(
            negRes.refusals.any { it.ruleId == "fabric1192.draw-context" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal when @Invoker(\"renderOverlay\") is called outside DrawContext method, got: ${negRes.refusals}",
        )
    }

    @Test
    fun `hoists non-effectively-final sendFeedback loop args, migrates Mixin World dummy ctor and ChunkSection getYOffset loop, and refuses unattached getYOffset`() {
        val sdk = Fabric1192SdkContext(null)
        val proj = tempDir.resolve("m12-world-pos")
        writeProject(
            proj,
            mapOf(
                "com/demo/LoopFeedback.java" to """
                    package com.demo;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.minecraft.text.Text;
                    public class LoopFeedback {
                        void dump(ServerCommandSource src, int n) {
                            for (int i = 0; i < n; i++) {
                                src.sendFeedback(Text.literal("Entry " + i), false);
                            }
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/ServerWorldDummyMixin.java" to """
                    package com.demo;
                    import java.util.function.Supplier;
                    import net.minecraft.server.world.ServerWorld;
                    import net.minecraft.util.profiler.Profiler;
                    import net.minecraft.util.registry.RegistryEntry;
                    import net.minecraft.util.registry.RegistryKey;
                    import net.minecraft.world.MutableWorldProperties;
                    import net.minecraft.world.World;
                    import net.minecraft.world.dimension.DimensionType;
                    import org.spongepowered.asm.mixin.Mixin;
                    @Mixin(ServerWorld.class)
                    public abstract class ServerWorldDummyMixin extends World {
                        protected ServerWorldDummyMixin(MutableWorldProperties p, RegistryKey<World> k, RegistryEntry<DimensionType> d, Supplier<Profiler> pr, boolean c, boolean dbg, long seed, int max) {
                            super(p, k, d, pr, c, dbg, seed, max);
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/SectionLoop.java" to """
                    package com.demo;
                    import net.minecraft.world.chunk.ChunkSection;
                    import net.minecraft.world.chunk.WorldChunk;
                    public class SectionLoop {
                        int sumY(WorldChunk chunk) {
                            int total = 0;
                            for (ChunkSection sec : chunk.getSectionArray()) {
                                total += sec.getYOffset();
                            }
                            return total;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val fbOut = proj.resolve("src/main/java/com/demo/LoopFeedback.java").readText()
        assertTrue(fbOut.contains("final var __mpFeedback1 = Text.literal(\"Entry \" + i);"), fbOut)
        assertTrue(fbOut.contains("src.sendFeedback(() -> __mpFeedback1, false);"), fbOut)
        val worldOut = proj.resolve("src/main/java/com/demo/ServerWorldDummyMixin.java").readText()
        assertTrue(worldOut.contains("DynamicRegistryManager modporterRegistryManager"), worldOut)
        assertTrue(worldOut.contains("super(p, k, modporterRegistryManager, d, pr, c, dbg, seed, max);"), worldOut)
        val secOut = proj.resolve("src/main/java/com/demo/SectionLoop.java").readText()
        assertTrue(secOut.contains("ChunkSectionPos.getBlockCoord(chunk.sectionIndexToCoord(__mpSecIdx1))"), secOut)
        assertFalse(secOut.contains("getYOffset()"), secOut)

        // Negative: unattached ChunkSection.getYOffset() outside chunk.getSectionArray() loop refuses fail-closed
        val negSec = tempDir.resolve("m12-sec-neg")
        writeProject(
            negSec,
            mapOf(
                "com/demo/BadSec.java" to """
                    package com.demo;
                    import net.minecraft.world.chunk.ChunkSection;
                    public class BadSec {
                        int y(ChunkSection sec) { return sec.getYOffset(); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negSecRes = Fabric1192TypedApiPass(sdk).apply(negSec)
        assertTrue(
            negSecRes.refusals.any { it.ruleId == "fabric1192.world-api" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal for unattached ChunkSection.getYOffset(), got: ${negSecRes.refusals}",
        )
    }

    @Test
    fun `migrates NbtHelper toBlockState, BlockArgumentParser, Properties ROTATION_MAX, DamageSource name, ItemStack areNbtEqual, drawItemTooltip, downward LootContext helper, and escapes inner class entrypoint dollar in fabric mod json`() {
        val sdk = Fabric1192SdkContext(null)
        val proj = tempDir.resolve("m12b-pos")
        writeProject(
            proj,
            mapOf(
                "com/demo/M12bHelper.java" to """
                    package com.demo;
                    import com.mojang.brigadier.StringReader;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.client.gui.screen.Screen;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.command.argument.BlockArgumentParser;
                    import net.minecraft.enchantment.Enchantment;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.loot.context.LootContext;
                    import net.minecraft.loot.context.LootContextParameters;
                    import net.minecraft.nbt.NbtCompound;
                    import net.minecraft.nbt.NbtHelper;
                    import net.minecraft.state.property.Properties;
                    import net.minecraft.text.Text;
                    import net.minecraft.util.registry.Registry;
                    public class M12bHelper extends Screen {
                        protected M12bHelper(Text t) { super(t); }
                        public BlockState state(NbtCompound nbt) { return NbtHelper.toBlockState(nbt); }
                        public Object parse(StringReader r) throws Exception { return BlockArgumentParser.block(Registry.BLOCK, r, true); }
                        public int rotMax() { return Properties.ROTATION_MAX; }
                        public String dmgName(DamageSource s) { return s.name; }
                        public Object enchTarget(Enchantment e) { return e.type; }
                        public boolean sameNbt(ItemStack a, ItemStack b) { return ItemStack.areNbtEqual(a, b) && ItemStack.areItemsEqualIgnoreDamage(a, b); }
                        public void render(MatrixStack matrices, int mouseX, int mouseY, float delta) {
                            ItemStack hovered = ItemStack.EMPTY;
                            this.renderTooltip(matrices, hovered, mouseX, mouseY);
                        }
                        public static Object lootOwner(LootContext.Builder b) {
                            return b.getNullable(LootContextParameters.THIS_ENTITY);
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/AbstractBlockDropMixin.java" to """
                    package com.demo;
                    import net.minecraft.block.AbstractBlock;
                    import net.minecraft.block.BlockState;
                    import net.minecraft.loot.context.LootContext;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
                    @Mixin(AbstractBlock.class)
                    public class AbstractBlockDropMixin {
                        @Inject(method = "getDroppedStacks", at = @At("HEAD"))
                        private void onDrops(BlockState state, LootContext.Builder builder, CallbackInfoReturnable<?> cir) {
                            M12bHelper.lootOwner(builder);
                        }
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf(
                "fabric.mod.json" to """
                    {
                      "schemaVersion": 1,
                      "id": "demo",
                      "version": "${'$'}{version}",
                      "entrypoints": { "main": ["com.demo.Mod\u0024Common"] },
                      "depends": { "minecraft": "1.19.2" }
                    }
                """.trimIndent() + "\n"
            ),
        )
        val apiRes = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(apiRes.refusals.isEmpty(), "Unexpected API refusals: ${apiRes.refusals}")
        val resPass = Fabric1192ResourcePass(sdk).apply(proj)
        assertTrue(resPass.refusals.isEmpty(), "Unexpected Resource refusals: ${resPass.refusals}")

        val out = proj.resolve("src/main/java/com/demo/M12bHelper.java").readText()
        assertTrue(out.contains("NbtHelper.toBlockState(Registries.BLOCK.getReadOnlyWrapper(), nbt)"), out)
        assertTrue(out.contains("BlockArgumentParser.block(Registries.BLOCK.getReadOnlyWrapper(), r, true)"), out)
        assertTrue(out.contains("RotationPropertyHelper.getMax()"), out)
        assertTrue(out.contains("s.getName()"), out)
        assertTrue(out.contains("e.target"), out)
        assertTrue(out.contains("ItemStack.areItemsEqual(a, b)"), out)
        assertTrue(out.contains("Objects.equals((a).getNbt(), (b).getNbt())"), out)
        assertTrue(out.contains("matrices.drawItemTooltip(this.textRenderer, hovered, mouseX, mouseY)"), out)
        assertTrue(out.contains("public static Object lootOwner(LootContextParameterSet.Builder b)"), out)
        assertTrue(out.contains("b.getOptional(LootContextParameters.THIS_ENTITY)"), out)

        val fmjOut = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmjOut.contains("""com.demo.Mod\u0024Common"""), "Inner-class dollar must remain \\u0024 escaped: $fmjOut")
        assertTrue(fmjOut.contains("""${'$'}{version}"""), "Gradle template placeholder must be preserved: $fmjOut")

        // Negative: impure args in ItemStack.areNbtEqual refuse fail-closed with [EVALUATION_ORDER_UNSAFE]
        val negImpure = tempDir.resolve("m12b-neg-impure")
        writeProject(
            negImpure,
            mapOf(
                "com/demo/ImpureNbt.java" to """
                    package com.demo;
                    import net.minecraft.item.ItemStack;
                    public class ImpureNbt {
                        ItemStack next() { return ItemStack.EMPTY; }
                        boolean bad() { return ItemStack.areNbtEqual(next(), next()); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negImpureRes = Fabric1192TypedApiPass(sdk).apply(negImpure)
        assertTrue(
            negImpureRes.refusals.any { it.reason.contains("[EVALUATION_ORDER_UNSAFE]") },
            "Expected [EVALUATION_ORDER_UNSAFE] refusal on impure areNbtEqual args, got: ${negImpureRes.refusals}",
        )
    }

    @Test
    fun `migrates Entity stepHeight, shadow world preservation, Item getEquipSound, anonymous ScreenHandler, Brigadier executes lambda, ItemStack isItemEqualIgnoreDamage, Recipe getOutput and craft, and refuses Recipe without World`() {
        val sdk = Fabric1192SdkContext(null)
        val proj = tempDir.resolve("m12c-pos")
        writeProject(
            proj,
            mapOf(
                "com/demo/M12cApis.java" to """
                    package com.demo;
                    import com.mojang.brigadier.CommandDispatcher;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.LivingEntity;
                    import net.minecraft.entity.player.PlayerEntity;
                    import net.minecraft.inventory.CraftingInventory;
                    import net.minecraft.item.Item;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.recipe.CraftingRecipe;
                    import net.minecraft.recipe.SmeltingRecipe;
                    import net.minecraft.screen.ScreenHandler;
                    import net.minecraft.server.command.CommandManager;
                    import net.minecraft.server.command.ServerCommandSource;
                    import net.minecraft.sound.SoundEvent;
                    import net.minecraft.text.Text;
                    import net.minecraft.world.World;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(Entity.class)
                    public abstract class M12cApis {
                        @Shadow public World world;
                        public World keepShadow() { return this.world; }
                        public SoundEvent equip(Item item) { return item.getEquipSound(); }
                        public void step(LivingEntity e) { e.stepHeight = 1.1F; float h = e.stepHeight; }
                        public boolean sameItem(ItemStack a, ItemStack b) { return a.isItemEqualIgnoreDamage(b); }
                        public ItemStack cook(World world, SmeltingRecipe sr, CraftingRecipe cr, CraftingInventory inv) {
                            ItemStack x = sr.getOutput();
                            return cr.craft(inv);
                        }
                        public ScreenHandler anon() {
                            return new ScreenHandler(null, 0) {
                                @Override public ItemStack transferSlot(PlayerEntity p, int idx) { return ItemStack.EMPTY; }
                                @Override public boolean canUse(PlayerEntity p) { return true; }
                            };
                        }
                        public void cmd(CommandDispatcher<ServerCommandSource> d) {
                            d.register(CommandManager.literal("ok").executes(ctx -> {
                                ctx.getSource().sendFeedback(Text.literal("done"), true);
                                return 1;
                            }));
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res = Fabric1192TypedApiPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("src/main/java/com/demo/M12cApis.java").readText()
        assertTrue(out.contains("return this.world;"), "@Shadow world in @Mixin(Entity) must be preserved: $out")
        assertTrue(out.contains("Equipment.fromStack((item).getDefaultStack())"), out)
        assertTrue(out.contains("e.setStepHeight(1.1F);"), out)
        assertTrue(out.contains("e.getStepHeight()"), out)
        assertTrue(out.contains("(!(b).isEmpty() && a.isOf((b).getItem()))"), out)
        assertTrue(out.contains("sr.getOutput(world.getRegistryManager())"), out)
        assertTrue(out.contains("cr.craft(inv, world.getRegistryManager())"), out)
        assertTrue(out.contains("public ItemStack quickMove(PlayerEntity p, int idx)"), out)
        assertTrue(out.contains("sendFeedback(() -> Text.literal(\"done\"), true)"), out)

        // Negative: Recipe.getOutput() with no World or DynamicRegistryManager in scope refuses fail-closed
        val negRecipe = tempDir.resolve("m12c-neg-recipe")
        writeProject(
            negRecipe,
            mapOf(
                "com/demo/NoWorldRecipe.java" to """
                    package com.demo;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.recipe.SmeltingRecipe;
                    public class NoWorldRecipe {
                        ItemStack out(SmeltingRecipe r) { return r.getOutput(); }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negRecipeRes = Fabric1192TypedApiPass(sdk).apply(negRecipe)
        assertTrue(
            negRecipeRes.refusals.any { it.ruleId == "fabric1192.recipe-api" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected refusal for Recipe.getOutput() without World/DynamicRegistryManager in scope, got: ${negRecipeRes.refusals}",
        )
    }

    @Test
    fun `enforces comment-string-and-scope-safe Gradle DSL rewrites for plugins, archive classifier, per-scope jcenter, and dynamic coord properties`() {
        // 1. Groovy build.gradle covering ALL audit counterexamples:
        //    - real plugins { id 'fabric-loom' version '1.0.1' } -> rewritten
        //    - def message = id 'fabric-loom' version '0.12.1' -> untouched
        //    - // id 'fabric-loom' version '0.11.0' & /* ... */ & triple-quoted string -> untouched
        //    - ext { classifier = 'server' } & publishing artifact { classifier = 'sources' } -> untouched
        //    - jar { classifier = 'dev' } & tasks.withType(Jar).configureEach { classifier = 'all' } -> archiveClassifier.set(...)
        //    - buildscript { repositories { mavenCentral() } } paired with project repositories { jcenter() } -> project jcenter() becomes mavenCentral(), NOT deleted!
        //    - repositories { /* mavenCentral() */ jcenter() } -> becomes mavenCentral(), NOT deleted!
        //    - dynamic coord property discovery (sgui_version, cloth_config_api_version, permissions_api_version) + fabric.mod.json ${supported_versions}
        //    - commented-out dependency does NOT trigger [MISSING_TARGET_SDK]
        val proj = tempDir.resolve("gradle-dsl-scope-pos")
        val resDir = proj.resolve("src/main/resources")
        Files.createDirectories(resDir)
        Files.createDirectories(proj.resolve("src/main/java/com/demo"))
        proj.resolve("src/main/java/com/demo/Empty.java").writeText("package com.demo; public class Empty {}\n")
        resDir.resolve("fabric.mod.json").writeText(
            """
            {
              "schemaVersion": 1,
              "id": "dslscope",
              "version": "${'$'}{version}",
              "depends": {
                "fabricloader": ">=${'$'}{loader_version}",
                "minecraft": "${'$'}{supported_versions}"
              }
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("gradle.properties").writeText(
            """
            minecraft_version=1.19.2
            supported_versions=1.19.2
            yarn_mappings=1.19.2+build.28
            loader_version=0.14.14
            fabric_version=0.73.2+1.19.2
            sgui_version=1.1.5+1.19.1
            cloth_config_api_version=8.2.88
            permissions_api_version=0.2-SNAPSHOT
            """.trimIndent() + "\n"
        )
        proj.resolve("settings.gradle").writeText(
            """
            pluginManagement {
                repositories {
                    mavenCentral()
                    gradlePluginPortal()
                }
            }
            dependencyResolutionManagement {
                repositories {
                    jcenter()
                }
            }
            """.trimIndent() + "\n"
        )
        proj.resolve("build.gradle").writeText(
            """
            buildscript {
                repositories {
                    mavenCentral()
                }
            }
            plugins {
                id 'fabric-loom' version '1.0.1'
                // id 'fabric-loom' version '0.11.0'
            }
            /* id 'fabric-loom' version '0.11.0' */
            def message = id 'fabric-loom' version '0.12.1'
            def doc = '''
            id 'fabric-loom' version '0.11.0'
            classifier = 'from-doc'
            jcenter()
            '''
            ext {
                classifier = 'server'
            }
            repositories {
                // mavenCentral()
                jcenter()
            }
            subprojects {
                repositories {
                    mavenCentral()
                    jcenter()
                }
            }
            dependencies {
                minecraft "com.mojang:minecraft:${'$'}{project.minecraft_version}"
                mappings "net.fabricmc:yarn:${'$'}{project.yarn_mappings}:v2"
                modImplementation "net.fabricmc:fabric-loader:${'$'}{project.loader_version}"
                modImplementation "net.fabricmc.fabric-api:fabric-api:${'$'}{project.fabric_version}"
                modImplementation include("eu.pb4:sgui:${'$'}{project.sgui_version}")
                include modApi("me.shedaniel.cloth:cloth-config-fabric:${'$'}{project.cloth_config_api_version}") {
                    exclude(group: "net.fabricmc.fabric-api")
                }
                include(modImplementation("me.lucko:fabric-permissions-api:${'$'}{project.permissions_api_version}"))
                // modImplementation "mezz.jei:jei-1.19.2-fabric:11.6.0.1016"
            }
            processResources {
                filesMatching("fabric.mod.json") {
                    expand "supported_versions": project.supported_versions
                }
            }
            jar {
                classifier = 'dev'
                ext {
                    classifier = 'nested-ext'
                }
            }
            tasks.withType(Jar).configureEach {
                classifier = 'all'
            }
            publishing {
                publications {
                    mavenJava(MavenPublication) {
                        artifact(remapJar) {
                            classifier = 'sources'
                        }
                    }
                }
            }
            """.trimIndent() + "\n"
        )

        val route = com.modporter.routes.MigrationRoute(
            id = "fabric-1.19.2-to-fabric-1.20.1",
            from = "fabric@1.19.2",
            to = "fabric@1.20.1",
            rulePacks = listOf("fabric1192-fabric1201"),
            validationProfile = "fabric-1.20.1",
            status = com.modporter.routes.RouteStatus.EXPERIMENTAL,
        )
        val migCtx = com.modporter.routes.MigrationContext(
            route = route,
            source = com.modporter.platforms.PlatformProfile("fabric@1.19.2", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.19.2", ">=0.14.21", 10, 9),
            target = com.modporter.platforms.PlatformProfile("fabric@1.20.1", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.20.1", ">=0.14.21", 15, 15),
        )
        val jarDir = tempDir.resolve("dsl-jars")
        Files.createDirectories(jarDir)
        fun shaOf(p: Path): String {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            return java.util.HexFormat.of().formatHex(md.digest(Files.readAllBytes(p)))
        }
        fun makeJar(name: String, entry: String, content: ByteArray): Pair<String, String> {
            val jar = jarDir.resolve(name)
            java.util.jar.JarOutputStream(Files.newOutputStream(jar)).use { jos ->
                jos.putNextEntry(java.util.jar.JarEntry(entry))
                jos.write(content)
                jos.closeEntry()
            }
            return name to shaOf(jar)
        }
        fun makeModJar(name: String, id: String, version: String): Pair<String, String> =
            makeJar(name, "fabric.mod.json", """{"schemaVersion":1,"id":"$id","version":"$version"}""".toByteArray())
        val (srcName, srcSha) = makeJar("src-mc.jar", "marker1192.txt", "1.19.2".toByteArray())
        val (tgtName, tgtSha) = makeJar("tgt-mc.jar", "marker1201.txt", "1.20.1".toByteArray())
        val sourceYarn = makeJar("yarn-1.19.2+build.28-v2.jar", "mappings/mappings.tiny", tiny("1.19.2"))
        val targetYarn = makeJar("yarn-1.20.1+build.10-v2.jar", "mappings/mappings.tiny", tiny("1.20.1"))
        val targetMods = listOf(
            targetYarn,
            makeModJar("fabric-loader.jar", "fabricloader", "0.16.10"),
            makeModJar("fabric-api.jar", "fabric-api", "0.92.6+1.20.1"),
            makeModJar("sgui.jar", "sgui", "1.2.2+1.20"),
            makeModJar("cloth-config.jar", "cloth-config", "11.1.136"),
            makeModJar("perms.jar", "fabric-permissions-api-v0", "0.3.1"),
        )
        val cpJson = targetMods.joinToString(",") { (n, s) -> """{"path":"$n","sha256":"$s"}""" }
        val lockFile = jarDir.resolve("sdk-lock.json")
        lockFile.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.19.2-to-fabric-1.20.1",
              "source": { "path": "$srcName", "sha256": "$srcSha" },
              "target": { "path": "$tgtName", "sha256": "$tgtSha" },
              "sourceClasspath": [{"path":"${sourceYarn.first}","sha256":"${sourceYarn.second}"}],
              "targetClasspath": [$cpJson]
            }
            """.trimIndent() + "\n"
        )
        val sdkPair = com.modporter.registry.SdkPair.resolve(lockFile, migCtx)
        val sdk = Fabric1192SdkContext(sdkPair, yarnPins = Fabric1192YarnPins(sourceYarn.second, targetYarn.second))
        val res = Fabric1192GradleBuildPass(sdk).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")

        val buildOut = proj.resolve("build.gradle").readText()
        val settingsOut = proj.resolve("settings.gradle").readText()
        val propsOut = proj.resolve("gradle.properties").readText()

        // Counterexample 1 assertions (plugins block only; comments, assignments, triple-quoted strings untouched)
        assertTrue(buildOut.contains("id 'fabric-loom' version '1.8.13'"), buildOut)
        assertTrue(buildOut.contains("// id 'fabric-loom' version '0.11.0'"), buildOut)
        assertTrue(buildOut.contains("/* id 'fabric-loom' version '0.11.0' */"), buildOut)
        assertTrue(buildOut.contains("def message = id 'fabric-loom' version '0.12.1'"), buildOut)
        assertTrue(buildOut.contains("id 'fabric-loom' version '0.11.0'\nclassifier = 'from-doc'\njcenter()"), buildOut)

        // Counterexample 2 assertions (archive tasks rewritten; ext, nested ext, publishing untouched)
        assertTrue(buildOut.contains("ext {\n    classifier = 'server'\n}"), buildOut)
        assertTrue(buildOut.contains("ext {\n        classifier = 'nested-ext'\n    }"), buildOut)
        assertTrue(buildOut.contains("artifact(remapJar) {\n                classifier = 'sources'\n            }"), buildOut)
        assertTrue(buildOut.contains("jar {\n    archiveClassifier.set('dev')"), buildOut)
        assertTrue(buildOut.contains("tasks.withType(Jar).configureEach {\n    archiveClassifier.set('all')"), buildOut)

        // Counterexample 3 assertions (per-scope repositories jcenter() handling)
        assertTrue(buildOut.contains("repositories {\n    // mavenCentral()\n    mavenCentral()\n}"), buildOut)
        assertTrue(buildOut.contains("subprojects {\n    repositories {\n        mavenCentral()\n    }\n}"), buildOut)
        assertTrue(settingsOut.contains("dependencyResolutionManagement {\n    repositories {\n        mavenCentral()\n    }\n}"), settingsOut)

        // Dynamic coord properties + supported_versions
        assertTrue(propsOut.contains("supported_versions=1.20.1"), propsOut)
        assertTrue(propsOut.contains("sgui_version=1.2.2+1.20"), propsOut)
        assertTrue(propsOut.contains("cloth_config_api_version=11.1.136"), propsOut)
        assertTrue(propsOut.contains("permissions_api_version=0.3.1"), propsOut)

        // Negative: custom `jcenter { ... }` configuration closure fails closed with zero disk mutations
        val negProj = tempDir.resolve("gradle-dsl-scope-neg")
        Files.createDirectories(negProj.resolve("src/main/resources"))
        negProj.resolve("src/main/resources/fabric.mod.json").writeText("""{"schemaVersion":1,"id":"negj","version":"1.0"}""")
        val origNegBuild = "plugins {\n    id 'fabric-loom' version '1.0.1'\n}\nrepositories {\n    jcenter {\n        content { includeGroup 'com.example' }\n    }\n}\n"
        negProj.resolve("build.gradle").writeText(origNegBuild)
        val negRes = Fabric1192GradleBuildPass(Fabric1192SdkContext(null, stageAcrossPasses = false)).apply(negProj)
        assertTrue(
            negRes.refusals.any { it.ruleId == "fabric1192.gradle-8-compat" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal for custom jcenter { ... } block, got: ${negRes.refusals}",
        )
        assertEquals(origNegBuild, negProj.resolve("build.gradle").readText(), "build.gradle must not be mutated on refusal")

        // Kotlin DSL (.gradle.kts) parity check via shared GradleDslParser
        val ktsProj = tempDir.resolve("gradle-dsl-scope-kts")
        Files.createDirectories(ktsProj.resolve("src/main/resources"))
        ktsProj.resolve("src/main/resources/fabric.mod.json").writeText("""{"schemaVersion":1,"id":"dslkts","version":"1.0"}""")
        ktsProj.resolve("build.gradle.kts").writeText(
            """
            buildscript {
                repositories {
                    mavenCentral()
                }
            }
            plugins {
                id("fabric-loom") version "1.0.1"
                // id("fabric-loom") version "0.11.0"
            }
            val msg = "id(\"fabric-loom\") version \"0.12.1\""
            ext {
                classifier = "server"
            }
            repositories {
                jcenter()
            }
            tasks.named<Jar>("jar") {
                classifier = "dev"
            }
            """.trimIndent() + "\n"
        )
        val ktsRes = Fabric1192GradleBuildPass(Fabric1192SdkContext(null, stageAcrossPasses = false)).apply(ktsProj)
        assertTrue(ktsRes.refusals.isEmpty(), "Unexpected Kotlin DSL refusals: ${ktsRes.refusals}")
        val ktsOut = ktsProj.resolve("build.gradle.kts").readText()
        assertTrue(ktsOut.contains("""id("fabric-loom") version "1.8.13""""), ktsOut)
        assertTrue(ktsOut.contains("""// id("fabric-loom") version "0.11.0""""), ktsOut)
        assertTrue(ktsOut.contains("""val msg = "id(\"fabric-loom\") version \"0.12.1\"""""), ktsOut)
        assertTrue(ktsOut.contains("ext {\n    classifier = \"server\"\n}"), ktsOut)
        assertTrue(ktsOut.contains("repositories {\n    mavenCentral()\n}"), ktsOut)
        assertTrue(ktsOut.contains("tasks.named<Jar>(\"jar\") {\n    archiveClassifier.set(\"dev\")\n}"), ktsOut)
    }

    @Test
    fun `migrates SaplingGenerator getTreeFeature ModifyVariable to RegistryKey and refuses removed Mixin Shadow fields`() {
        val sdkNoIdx = Fabric1192SdkContext(null)
        val proj = tempDir.resolve("sapling-pos")
        writeProject(
            proj,
            mapOf(
                "com/demo/SwampMixin.java" to """
                    package com.demo;
                    import net.minecraft.block.sapling.SaplingGenerator;
                    import net.minecraft.util.registry.RegistryEntry;
                    import net.minecraft.world.gen.feature.ConfiguredFeature;
                    import net.minecraft.world.gen.feature.TreeConfiguredFeatures;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyVariable;
                    @Mixin(SaplingGenerator.class)
                    public class SwampMixin {
                        @ModifyVariable(
                            method = "generate",
                            at = @At(
                                value = "INVOKE_ASSIGN",
                                target = "Lnet/minecraft/block/sapling/SaplingGenerator;getTreeFeature"
                                    + "(Lnet/minecraft/util/math/random/Random;Z)"
                                    + "Lnet/minecraft/util/registry/RegistryEntry;"
                            )
                        )
                        private RegistryEntry<? extends ConfiguredFeature<?, ?>> swap(RegistryEntry<? extends ConfiguredFeature<?, ?>> tree) {
                            if (tree == TreeConfiguredFeatures.OAK) return TreeConfiguredFeatures.SWAMP_OAK;
                            return tree;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val res = Fabric1192TypedApiPass(sdkNoIdx).apply(proj)
        assertTrue(res.refusals.isEmpty(), "Unexpected refusals: ${res.refusals}")
        val out = proj.resolve("src/main/java/com/demo/SwampMixin.java").readText()
        assertTrue(out.contains("import net.minecraft.registry.RegistryKey;"), out)
        assertTrue(out.contains("Lnet/minecraft/block/sapling/SaplingGenerator;getTreeFeature(Lnet/minecraft/util/math/random/Random;Z)Lnet/minecraft/registry/RegistryKey;"), out)
        assertTrue(out.contains("private RegistryKey<ConfiguredFeature<?, ?>> swap(RegistryKey<ConfiguredFeature<?, ?>> tree)"), out)

        // Negative 1: calling tree.value() on SaplingGenerator.getTreeFeature @ModifyVariable refuses fail-closed
        val negSapling = tempDir.resolve("sapling-neg")
        writeProject(
            negSapling,
            mapOf(
                "com/demo/BadSwampMixin.java" to """
                    package com.demo;
                    import net.minecraft.block.sapling.SaplingGenerator;
                    import net.minecraft.util.registry.RegistryEntry;
                    import net.minecraft.world.gen.feature.ConfiguredFeature;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.ModifyVariable;
                    @Mixin(SaplingGenerator.class)
                    public class BadSwampMixin {
                        @ModifyVariable(
                            method = "generate",
                            at = @At(value = "INVOKE_ASSIGN", target = "Lnet/minecraft/block/sapling/SaplingGenerator;getTreeFeature(Lnet/minecraft/util/math/random/Random;Z)Lnet/minecraft/util/registry/RegistryEntry;")
                        )
                        private RegistryEntry<? extends ConfiguredFeature<?, ?>> inspect(RegistryEntry<? extends ConfiguredFeature<?, ?>> tree) {
                            Object v = tree.value();
                            return tree;
                        }
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negSaplingRes = Fabric1192TypedApiPass(sdkNoIdx).apply(negSapling)
        assertTrue(
            negSaplingRes.refusals.any { it.ruleId == "fabric1192.worldgen-structure" && it.reason.contains("[NON_LOSSLESS_FEATURE]") },
            "Expected fail-closed refusal when SaplingGenerator Mixin calls tree.value(), got: ${negSaplingRes.refusals}",
        )

        // Negative 2: @Shadow field removed in 1.20.1 target SDK (e.g. SimpleRegistry.valueToEntryFunction) refuses fail-closed
        val shadowDir = tempDir.resolve("shadow-sdk")
        Files.createDirectories(shadowDir)
        val poolSrc = javassist.ClassPool(true)
        val srcSimple = poolSrc.makeClass("net.minecraft.util.registry.SimpleRegistry")
        srcSimple.addField(javassist.CtField.make("private Object valueToEntryFunction;", srcSimple))
        val srcJar = shadowDir.resolve("shadow-src.jar")
        java.util.jar.JarOutputStream(Files.newOutputStream(srcJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/util/registry/SimpleRegistry.class"))
            jos.write(srcSimple.toBytecode())
            jos.closeEntry()
        }
        val poolTgt = javassist.ClassPool(true)
        val tgtSimple = poolTgt.makeClass("net.minecraft.registry.SimpleRegistry")
        tgtSimple.addField(javassist.CtField.make("private Object intrusiveValueToEntry;", tgtSimple))
        val tgtJar = shadowDir.resolve("shadow-tgt.jar")
        java.util.jar.JarOutputStream(Files.newOutputStream(tgtJar)).use { jos ->
            jos.putNextEntry(java.util.jar.JarEntry("net/minecraft/registry/SimpleRegistry.class"))
            jos.write(tgtSimple.toBytecode())
            jos.closeEntry()
        }
        fun shaHex(p: Path): String =
            java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
        val shadowLock = shadowDir.resolve("sdk-lock.json")
        shadowLock.writeText(
            """
            {
              "schema": "modporter.sdk-pair.v1",
              "route": "fabric-1.19.2-to-fabric-1.20.1",
              "source": { "path": "shadow-src.jar", "sha256": "${shaHex(srcJar)}" },
              "target": { "path": "shadow-tgt.jar", "sha256": "${shaHex(tgtJar)}" },
              "sourceClasspath": [],
              "targetClasspath": []
            }
            """.trimIndent() + "\n"
        )
        val shadowRoute = com.modporter.routes.MigrationRoute(
            id = "fabric-1.19.2-to-fabric-1.20.1",
            from = "fabric@1.19.2",
            to = "fabric@1.20.1",
            rulePacks = listOf("fabric1192-fabric1201"),
            validationProfile = "fabric-1.20.1",
            status = com.modporter.routes.RouteStatus.EXPERIMENTAL,
        )
        val shadowCtx = com.modporter.routes.MigrationContext(
            route = shadowRoute,
            source = com.modporter.platforms.PlatformProfile("fabric@1.19.2", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.19.2", ">=0.14.21", 10, 9),
            target = com.modporter.platforms.PlatformProfile("fabric@1.20.1", 17, "yarn", "0.16.10", "8.10.2", "fabric-loom", "1.8.13", "1.20.1", ">=0.14.21", 15, 15),
        )
        val shadowPair = com.modporter.registry.SdkPair.resolve(shadowLock, shadowCtx)
        val negShadow = tempDir.resolve("shadow-neg")
        writeProject(
            negShadow,
            mapOf(
                "com/demo/SimpleRegMixin.java" to """
                    package com.demo;
                    import net.minecraft.util.registry.SimpleRegistry;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.Shadow;
                    @Mixin(SimpleRegistry.class)
                    public class SimpleRegMixin {
                        @Shadow private Object valueToEntryFunction;
                    }
                """.trimIndent() + "\n",
            ),
        )
        val negShadowRes = Fabric1192TypedApiPass(Fabric1192SdkContext(shadowPair, stageAcrossPasses = false)).apply(negShadow)
        assertTrue(
            negShadowRes.refusals.any { it.ruleId == "fabric1192.mixin-accessor-rename" && it.reason.contains("[NON_LOSSLESS_FEATURE]") && it.reason.contains("valueToEntryFunction") },
            "Expected fail-closed refusal for removed @Shadow field valueToEntryFunction, got: ${negShadowRes.refusals}",
        )

        // Generated non-Mixin bridge classes (ModPorterItemGroupBridge) must NEVER be emitted inside a *.mixins.json package
        val mixinPkgProj = tempDir.resolve("helper-avoids-mixin-pkg")
        writeProject(
            mixinPkgProj,
            mapOf(
                "com/demo/mixin/DummyMixin.java" to """
                    package com.demo.mixin;
                    public class DummyMixin {}
                """.trimIndent() + "\n",
                "com/demo/common/DemoMod.java" to """
                    package com.demo.common;
                    import net.fabricmc.fabric.api.client.itemgroup.FabricItemGroupBuilder;
                    import net.minecraft.item.ItemGroup;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.item.Items;
                    import net.minecraft.util.Identifier;
                    public class DemoMod {
                        public static final ItemGroup TAB = FabricItemGroupBuilder.build(
                            new Identifier("demo", "tab"),
                            () -> new ItemStack(Items.STICK)
                        );
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"demo","version":"1.0","mixins":["demo.mixins.json"],"depends":{"minecraft":"1.19.2"}}""",
                "demo.mixins.json" to """{"required":true,"package":"com.demo.mixin","compatibilityLevel":"JAVA_17","mixins":["DummyMixin"]}""",
            ),
        )
        val helperSdk = Fabric1192SdkContext(null, stageAcrossPasses = false)
        assertTrue(Fabric1192TypedApiPass(helperSdk).apply(mixinPkgProj).refusals.isEmpty())
        assertTrue(Fabric1192ResourcePass(helperSdk).apply(mixinPkgProj).refusals.isEmpty())
        assertFalse(Files.exists(mixinPkgProj.resolve("src/main/java/com/demo/mixin/ModPorterItemGroupBridge.java")))
        assertTrue(Files.exists(mixinPkgProj.resolve("src/main/java/com/demo/common/ModPorterItemGroupBridge.java")))
    }

    @Test
    fun `migrates M13 qualified Outer this world, JukeboxBlockEntity setRecord getRecord, DamageSource isMagic, TooltipComponent super drawItems, and bounded fabric mod json minecraft range`() {
        val sdk = Fabric1192SdkContext(null, stageAcrossPasses = false)
        val proj = tempDir.resolve("m13-apis")
        writeProject(
            proj,
            mapOf(
                "com/demo/BearEntity.java" to """
                    package com.demo;
                    import net.minecraft.block.entity.JukeboxBlockEntity;
                    import net.minecraft.entity.Entity;
                    import net.minecraft.entity.EntityType;
                    import net.minecraft.entity.damage.DamageSource;
                    import net.minecraft.item.ItemStack;
                    import net.minecraft.world.World;
                    public abstract class BearEntity extends Entity {
                        public BearEntity(EntityType<?> type, World world) { super(type, world); }
                        class InnerGoal {
                            World ownerWorld() { return BearEntity.this.world; }
                        }
                        boolean magic(DamageSource source) { return source.isMagic(); }
                        ItemStack play(JukeboxBlockEntity juke, ItemStack disc) {
                            juke.setRecord(disc);
                            return juke.getRecord();
                        }
                    }
                """.trimIndent() + "\n",
                "com/demo/StewTip.java" to """
                    package com.demo;
                    import net.minecraft.client.font.TextRenderer;
                    import net.minecraft.client.gui.tooltip.TooltipComponent;
                    import net.minecraft.client.render.item.ItemRenderer;
                    import net.minecraft.client.util.math.MatrixStack;
                    import net.minecraft.item.Items;
                    public class StewTip implements TooltipComponent {
                        @Override public int getHeight() { return 10; }
                        @Override public int getWidth(TextRenderer tr) { return 10; }
                        @Override
                        public void drawItems(TextRenderer tr, int x, int y, MatrixStack matrices, ItemRenderer itemRenderer, int z) {
                            TooltipComponent.super.drawItems(tr, x, y, matrices, itemRenderer, z);
                            itemRenderer.renderGuiItemIcon(Items.STICK.getDefaultStack(), x, y);
                        }
                    }
                """.trimIndent() + "\n",
            ),
            extraResources = mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"m13demo","version":"1.0","depends":{"fabricloader":">=0.14.19","minecraft":">=1.19 <1.19.4"}}""",
            ),
        )
        assertTrue(Fabric1192TypedApiPass(sdk).apply(proj).refusals.isEmpty())
        assertTrue(Fabric1192ResourcePass(sdk).apply(proj).refusals.isEmpty())

        val bear = proj.resolve("src/main/java/com/demo/BearEntity.java").readText()
        assertTrue(bear.contains("return BearEntity.this.getWorld();"), bear)
        assertTrue(bear.contains("source.isIn(DamageTypeTags.WITCH_RESISTANT_TO)"), bear)
        assertTrue(bear.contains("juke.setDisc(disc);"), bear)
        assertTrue(bear.contains("return juke.getStack();"), bear)

        val tip = proj.resolve("src/main/java/com/demo/StewTip.java").readText()
        assertTrue(tip.contains("public void drawItems(TextRenderer tr, int x, int y, DrawContext matrices)"), tip)
        assertTrue(tip.contains("TooltipComponent.super.drawItems(tr, x, y, matrices);"), tip)
        assertTrue(tip.contains("matrices.drawItem(Items.STICK.getDefaultStack(), x, y);"), tip)

        val fmj = proj.resolve("src/main/resources/fabric.mod.json").readText()
        assertTrue(fmj.contains("\">=1.20.1 <1.21\""), fmj)

        // Open-ended >=1.19 in fabric.mod.json already includes 1.20.1 and must be preserved
        val openProj = tempDir.resolve("m13-open-range")
        writeProject(
            openProj,
            mapOf("com/demo/Ok.java" to "package com.demo; public class Ok {}\n"),
            extraResources = mapOf(
                "fabric.mod.json" to """{"schemaVersion":1,"id":"m13open","version":"1.0","depends":{"fabricloader":">=0.16.10","minecraft":">=1.19"}}""",
            ),
        )
        assertTrue(Fabric1192ResourcePass(sdk).apply(openProj).refusals.isEmpty())
        assertTrue(openProj.resolve("src/main/resources/fabric.mod.json").readText().contains("\">=1.19\""))

        // Split environment source sets (`src/client/java`) must be discovered and migrated alongside `src/main/java`
        val splitProj = tempDir.resolve("m13-split-client")
        writeProject(
            splitProj,
            mapOf("com/demo/CommonMod.java" to "package com.demo; public class CommonMod {}\n"),
        )
        val clientJava = splitProj.resolve("src/client/java/com/demo/DemoScreen.java")
        Files.createDirectories(clientJava.parent)
        clientJava.writeText(
            """
            package com.demo;
            import com.mojang.blaze3d.systems.RenderSystem;
            import net.minecraft.client.gui.screen.Screen;
            import net.minecraft.client.util.math.MatrixStack;
            import net.minecraft.text.Text;
            import net.minecraft.util.Identifier;
            public class DemoScreen extends Screen {
                private static final Identifier TEX = new Identifier("demo", "bg.png");
                protected DemoScreen(Text title) { super(title); }
                @Override
                public void render(MatrixStack matrices, int mouseX, int mouseY, float delta) {
                    renderBackground(matrices);
                    RenderSystem.setShaderTexture(0, TEX);
                    this.drawTexture(matrices, 0, 0, 0, 0, 100, 100);
                }
            }
            """.trimIndent() + "\n"
        )
        assertTrue(Fabric1192TypedApiPass(sdk).apply(splitProj).refusals.isEmpty())
        val screenOut = clientJava.readText()
        assertTrue(screenOut.contains("public void render(DrawContext matrices, int mouseX, int mouseY, float delta)"), screenOut)
        assertTrue(screenOut.contains("matrices.drawTexture(TEX, 0, 0, 0, 0, 100, 100)"), screenOut)
    }
}
