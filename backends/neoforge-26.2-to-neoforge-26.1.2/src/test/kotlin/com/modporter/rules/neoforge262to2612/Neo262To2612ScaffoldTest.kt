package com.modporter.rules.neoforge262to2612

import com.modporter.core.pipeline.Pipeline
import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.*
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class Neo262To2612ScaffoldTest {
    private fun context(): MigrationContext {
        val route = requireNotNull(MigrationRoutes.get("neoforge-26.2-to-neoforge-26.1.2"))
        return MigrationContext(
            route = route,
            source = PlatformProfiles.get(route.source),
            target = PlatformProfiles.get(route.target),
        )
    }

    @Test
    fun providerRegistersExactRouteAndRejectsWrongEndpoints() {
        val provider = Neo262To2612RulePackProvider()
        assertEquals("neoforge262-neoforge2612", provider.id)
        val passes = provider.create(context(), PipelineOptions())
        assertEquals(3, passes.size)

        val wrongRoute = requireNotNull(MigrationRoutes.get("neoforge-1.21.1-to-neoforge-26.1.2"))
        val wrongCtx = MigrationContext(
            route = wrongRoute,
            source = PlatformProfiles.get(wrongRoute.source),
            target = PlatformProfiles.get(wrongRoute.target),
        )
        assertFailsWith<IllegalArgumentException> {
            provider.create(wrongCtx, PipelineOptions())
        }
    }

    @Test
    fun buildPassBackportsPropertiesScriptsCatalogAndLiteralToml(@TempDir dir: Path) {
        val tomlDir = dir.resolve("src/main/resources/META-INF").createDirectories()
        val templateDir = dir.resolve("src/main/templates/META-INF").createDirectories()
        dir.resolve("gradle.properties").writeText(
            """
            org.gradle.java.home=/opt/jdks/jdk25
            minecraft_version=26.2
            minecraft_version_range=[26.2]
            minecraft_dependency=[26.2,26.3)
            neo_version=26.2.0.95
            neo_version_range=[26.2.0.95,)
            neoforge_dependency=[26.2.0.95,)
            mod_id=examplemod
            custom_version=26.2-custom
            """.trimIndent() + "\n"
        )
        dir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.neoforged.moddev' version '2.0.151'
            }
            neoForge {
                version = '26.2.0.95'
            }
            """.trimIndent() + "\n"
        )
        dir.resolve("settings.gradle").writeText(
            """
            plugins {
                id 'net.neoforged.moddev.repositories' version '2.0.151'
            }
            """.trimIndent() + "\n"
        )
        dir.resolve("gradle").createDirectories().resolve("libs.versions.toml").writeText(
            """
            [versions]
            minecraft = "26.2"
            neoforge = "26.2.0.95"
            moddev = "2.0.151"
            other = "1.0.0"
            """.trimIndent() + "\n"
        )
        tomlDir.resolve("neoforge.mods.toml").writeText(
            """
            [[dependencies.examplemod]]
                modId="neoforge"
                versionRange="[26.2.0.95,)"
            [[dependencies.examplemod]]
                modId="minecraft"
                versionRange="[26.2]"
            [[dependencies.examplemod]]
                modId="otherlib"
                versionRange="[26.2,)"
            """.trimIndent() + "\n"
        )
        templateDir.resolve("neoforge.mods.toml").writeText(
            """
            [[dependencies.${'$'}{mod_id}]]
                modId="minecraft"
                versionRange="${'$'}{minecraft_version_range}"
            """.trimIndent() + "\n"
        )

        val res = Neo262To2612BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)

        val props = dir.resolve("gradle.properties").readText()
        assertFalse(props.contains("org.gradle.java.home"))
        assertTrue(props.contains("minecraft_version=26.1.2"), props)
        assertTrue(props.contains("minecraft_version_range=[26.1.2]"), props)
        assertTrue(props.contains("minecraft_dependency=[26.1.2]"), props)
        assertTrue(props.contains("neo_version=26.1.2.126"), props)
        assertTrue(props.contains("neo_version_range=[26.1.2.126,)"), props)
        assertTrue(props.contains("neoforge_dependency=[26.1.2.126,)"), props)
        assertTrue(props.contains("custom_version=26.2-custom"), props)

        val build = dir.resolve("build.gradle").readText()
        assertTrue(build.contains("id 'net.neoforged.moddev' version '2.0.148'"), build)
        assertTrue(build.contains("version = '26.1.2.126'"), build)
        assertTrue(dir.resolve("settings.gradle").readText().contains("version '2.0.148'"))

        val catalog = dir.resolve("gradle/libs.versions.toml").readText()
        assertTrue(catalog.contains("minecraft = \"26.1.2\""), catalog)
        assertTrue(catalog.contains("neoforge = \"26.1.2.126\""), catalog)
        assertTrue(catalog.contains("moddev = \"2.0.148\""), catalog)
        assertTrue(catalog.contains("other = \"1.0.0\""), catalog)

        val toml = tomlDir.resolve("neoforge.mods.toml").readText()
        assertTrue(toml.contains("versionRange=\"[26.1.2.126,)\""), toml)
        assertTrue(toml.contains("versionRange=\"[26.1.2]\""), toml)
        assertTrue(toml.contains("modId=\"otherlib\"\n    versionRange=\"[26.2,)\""), toml)

        val templateToml = templateDir.resolve("neoforge.mods.toml").readText()
        assertTrue(templateToml.contains("versionRange=\"${'$'}{minecraft_version_range}\""), templateToml)
    }

    @Test
    fun buildPassPinsOnlyDirectJeiDependenciesAndPreservesSharedProperties(@TempDir dir: Path) {
        val props = dir.resolve("gradle.properties")
        val script = dir.resolve("build.gradle")
        props.writeText("minecraft_version=26.2\njei_version=30.48.0.244\n")
        val coordinate = "mezz.jei:jei-\${minecraft_version}-neoforge:\${jei_version}"
        script.writeText(
            """
            // localRuntime "$coordinate"
            buildscript { dependencies { runtimeOnly "$coordinate" } }
            dependencies {
                localRuntime "$coordinate" // client
                compileOnly "mezz.jei:jei-26.2-neoforge-api:30.48.0.242"
                compileOnly 'mezz.jei:jei-26.2-common-api:30.48.0.242'
                implementation "other:library:${'$'}{jei_version}"
                runtimeOnly "mezz.jei:jei-26.1.2-neoforge:29.5.0.28"
                runtimeOnly "mezz.jei:jei-26.2-fabric:30.48.0.242"
            }
            """.trimIndent() + "\n"
        )
        val pass = Neo262To2612BuildPass(context())
        val before = script.readText()
        assertEquals(0, pass.analyze(dir).errorCount)
        assertEquals(before, script.readText())
        val result = pass.apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals("minecraft_version=26.1.2\njei_version=30.48.0.244\n", props.readText())
        assertEquals(
            before.replace(
                "localRuntime \"$coordinate\" // client",
                """localRuntime ("mezz.jei:jei-26.1.2-neoforge:29.53.0.115") { exclude(group: "net.mezzdev.config", module: "mezz_config-26.1.2-neoforge") } // client""",
            ).replace("26.2-neoforge-api:30.48.0.242", "26.1.2-neoforge-api:29.53.0.115")
                .replace("'mezz.jei:jei-26.2-common-api:30.48.0.242'", "\"mezz.jei:jei-26.1.2-common-api:29.53.0.115\""),
            script.readText(),
        )
        assertTrue(pass.apply(dir).changes.isEmpty())
    }

    @Test
    fun buildPassJeiKotlinDslAndAtomicRefusalForAmbiguousVersions(@TempDir dir: Path) {
        val pass = Neo262To2612BuildPass(context())
        val script = dir.resolve("build.gradle.kts")
        val props = dir.resolve("gradle.properties")
        val before = "dependencies { runtimeOnly(\"mezz.jei:jei-\${mc_version}-neoforge:\${jei_version}\") }\n"
        for (source in listOf("", "jei_version=30.+\n", "jei_version=30.1.0.1\njei_version=30.2.0.2\n")) {
            props.writeText("mc_version=26.2\n$source")
            script.writeText(before)
            assertEquals(Neo262To2612BuildPass.RULE_JEI_REFUSED, pass.apply(dir).refusals.single().ruleId)
            assertEquals(before, script.readText())
            assertEquals("mc_version=26.2\n$source", props.readText())
        }
        props.writeText("mc_version=26.2\njei_version=30.48.0.244\n")
        script.writeText("val jei_version = \"30.20.1.1\"\n$before")
        assertEquals(Neo262To2612BuildPass.RULE_JEI_REFUSED, pass.apply(dir).refusals.single().ruleId)
        script.writeText(before)
        assertEquals(0, pass.apply(dir).errorCount)
        assertEquals(
            """dependencies { runtimeOnly("mezz.jei:jei-26.1.2-neoforge:29.53.0.115") { exclude(group = "net.mezzdev.config", module = "mezz_config-26.1.2-neoforge") } }""" + "\n",
            script.readText(),
        )
    }

    @Test
    fun buildPassRefusesGradle8Wrapper(@TempDir dir: Path) {
        dir.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' version '2.0.151' }\n")
        dir.resolve("gradle/wrapper").createDirectories().resolve("gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        val res = Neo262To2612BuildPass(context()).apply(dir)
        assertEquals(1, res.refusals.size)
        assertEquals(Neo262To2612BuildPass.RULE_WRAPPER_REFUSED, res.refusals.single().ruleId)
    }

    private val coreLibProperties = "minecraft_version=26.2\ncorelib_version=2.1.12\n"
    private val coreLibScript = """
        dependencies {
            shadow "de.maxhenkel.corelib:corelib:${'$'}{corelib_version}+${'$'}{minecraft_version}:api"
            runtimeOnly "de.maxhenkel.corelib:corelib:${'$'}{corelib_version}+${'$'}{minecraft_version}"
            compileOnly "de.maxhenkel.corelib:corelib:${'$'}{corelib_version}+${'$'}{minecraft_version}:javadoc"
        }
    """.trimIndent()
    private val coreLibColors = """
        package example;
        import de.maxhenkel.corelib.FontColorUtils;
        import net.minecraft.network.chat.TextColor;
        class Palette {
            int foreground() { return FontColorUtils.getFontColor(TextColor.BLACK); }
            TextColor ordinary() { return TextColor.GOLD; }
        }
    """.trimIndent()

    private fun colorPass(root: Path): Neo262To2612ApiPass {
        val sdk = root.resolve("fixture-sdk").createDirectories()
        val color = sdk.resolve("TextColor.java").apply {
            writeText("package net.minecraft.network.chat; public class TextColor { public static final TextColor BLACK = new TextColor(), GOLD = new TextColor(); }")
        }
        val core = sdk.resolve("FontColorUtils.java").apply {
            writeText("package de.maxhenkel.corelib; public class FontColorUtils { public static int getFontColor(net.minecraft.network.chat.TextColor c) { return 1; } }")
        }
        val javac = javax.tools.ToolProvider.getSystemJavaCompiler()
        assertEquals(0, javac.run(null, null, null, "-d", sdk.toString(), color.toString(), core.toString()))
        val bindings = Neo262ColorBindings { copy, _, inputs ->
            val sources = copy.resolve("src/main/java").toFile().walkTopDown().filter { it.extension == "java" }
            inputs.writeLines(listOf(sdk.toString()) + sources.map { it.absolutePath }.toList())
        }
        return Neo262To2612ApiPass(context(), bindings)
    }

    @Test
    fun inheritedColorQualifiersRequireCompilerBoundOwners(@TempDir dir: Path) {
        dir.resolve("gradle.properties").writeText(coreLibProperties)
        dir.resolve("build.gradle").writeText(coreLibScript)
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val base = pkg.resolve("Base.java")
        val file = pkg.resolve("Palette.java")
        val pass = colorPass(dir)
        val source = coreLibColors.replace("class Palette {", "class Palette extends Base {")
        for (member in listOf(
            "protected static Redirect FontColorUtils = new Redirect();",
            "protected static Redirect TextColor = new Redirect();",
        )) {
            base.writeText("""
                package example;
                import net.minecraft.network.chat.TextColor;
                class Base { $member }
                class Redirect {
                    TextColor BLACK, GOLD;
                    int getFontColor(Object value) { return value instanceof TextColor ? 1 : 2; }
                }
            """.trimIndent())
            file.writeText(source)
            val result = pass.apply(dir)
            assertTrue(result.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_CORELIB_FONT_COLOR })
            assertEquals(0, result.changeCount)
            assertEquals(source, file.readText())
        }
        base.writeText("package example; class Base {}")
        assertTrue(Neo262To2612ApiPass(context()).apply(dir).refusals.isNotEmpty())
        assertTrue(pass.apply(dir).refusals.isEmpty())
        assertTrue("net.minecraft.ChatFormatting.BLACK" in file.readText())
    }

    @Test
    fun bindsCoreLibColorsBeforeGeneralTextColorExpansion(@TempDir dir: Path) {
        dir.resolve("gradle.properties").writeText(coreLibProperties)
        dir.resolve("build.gradle").writeText(coreLibScript)
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Palette.java")
        file.writeText(coreLibColors)
        val pass = colorPass(dir)
        val result = pass.apply(dir)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(1, result.changes.count { it.ruleId == Neo262To2612ApiPass.RULE_CORELIB_FONT_COLOR })
        val after = file.readText()
        assertTrue(after.contains("FontColorUtils.getFontColor(net.minecraft.ChatFormatting.BLACK)"), after)
        assertTrue(after.contains("TextColor.fromLegacyFormat(ChatFormatting.GOLD)"), after)
        val again = pass.apply(dir)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty())
        file.writeText(coreLibColors.replace("de.maxhenkel.corelib", "example.other"))
        val other = pass.apply(dir)
        assertTrue(other.refusals.isEmpty())
        assertTrue(file.readText().contains("FontColorUtils.getFontColor(TextColor.fromLegacyFormat(ChatFormatting.BLACK))"))
    }

    @Test
    fun coreLibColorRequiresUniqueChatWildcardWithoutProjectShadow(@TempDir dir: Path) {
        dir.resolve("gradle.properties").writeText(coreLibProperties)
        dir.resolve("build.gradle").writeText(coreLibScript)
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Palette.java")
        val source = coreLibColors.replace("chat.TextColor;", "chat.*;")
        val pass = colorPass(dir)
        file.writeText(source)
        assertTrue(pass.apply(dir).refusals.isEmpty())
        assertTrue(file.readText().contains("FontColorUtils.getFontColor(net.minecraft.ChatFormatting.BLACK)"))
        for (other in listOf("import other.*;", "import other.TextColor;")) {
            val ambiguous = source.replace("import net.minecraft.network.chat.*;", "import net.minecraft.network.chat.*;\n$other")
            file.writeText(ambiguous)
            assertTrue(pass.apply(dir).refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_CORELIB_FONT_COLOR })
            assertEquals(ambiguous, file.readText())
        }
        file.writeText(source)
        pkg.resolve("Other.java").writeText("package example; class TextColor {}")
        assertTrue(pass.apply(dir).refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_CORELIB_FONT_COLOR })
        assertEquals(source, file.readText())
    }

    @Test
    fun refusesUnsupportedCoreLibBindingsAndDynamicColorsAtomically(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Palette.java")
        val props = dir.resolve("gradle.properties")
        val script = dir.resolve("build.gradle")
        fun refused(source: String = coreLibColors, gradle: String = coreLibScript, properties: String = coreLibProperties) {
            file.writeText(source)
            props.writeText(properties)
            script.writeText(gradle)
            val result = Neo262To2612ApiPass(context()).apply(dir)
            assertTrue(result.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_CORELIB_FONT_COLOR })
            assertEquals(source, file.readText())
        }
        refused(properties = coreLibProperties.replace("2.1.12", "2.1.+"))
        refused(properties = coreLibProperties + "corelib_version=2.1.12\n")
        refused(gradle = "/* $coreLibScript */")
        refused(gradle = "subprojects {\n$coreLibScript\n}")
        refused(gradle = "def corelib_version = 'other'\n$coreLibScript")
        refused(gradle = "$coreLibScript\n$coreLibScript")
        refused(coreLibColors.replace("TextColor.BLACK", "TextColor.fromRgb(rgb())"))
        refused(coreLibColors.replace("TextColor.BLACK", "TextColor.UNKNOWN"))
        refused(coreLibColors.replace("class Palette {", "class Palette { Object net;"))
        refused(coreLibColors.replace("import de.maxhenkel.corelib.FontColorUtils;", "import de.maxhenkel.corelib.*;"))
    }

    private fun remotePlayerSource() = """
        package example;
        import net.minecraft.client.player.RemotePlayer;
        import net.minecraft.client.multiplayer.ClientLevel;
        import com.mojang.authlib.GameProfile;
        import net.minecraft.world.entity.ai.attributes.AttributeInstance;
        import net.minecraft.world.entity.ai.attributes.Attributes;
        class Preview extends RemotePlayer {
            Preview(ClientLevel level, GameProfile profile) {
                super(level, profile);
                AttributeInstance distance = getAttributes().getInstance(Attributes.NAME_TAG_DISTANCE);
                if (distance != null) {
                    distance.setBaseValue(0D);
                }
            }
        }
    """.trimIndent()

    @Test
    fun apiPassBackportsGuardedRemotePlayerZeroWriteOnce(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Preview.java")
        val before = remotePlayerSource()
        file.writeText(before)
        val pass = Neo262To2612ApiPass(context())
        assertEquals(Neo262To2612ApiPass.RULE_REMOTE_PLAYER_NAME_TAG_ZERO, pass.analyze(dir).changes.single().ruleId)
        assertEquals(before, file.readText())
        assertTrue(pass.apply(dir).refusals.isEmpty())
        val after = file.readText()
        assertTrue(after.contains("getAttributes().getInstance(net.neoforged.neoforge.common.NeoForgeMod.NAMETAG_DISTANCE)"))
        assertTrue(after.contains("if (distance != null)"))
        assertTrue(after.contains("distance.setBaseValue(0D);"))
        val second = pass.apply(dir)
        assertTrue(second.refusals.isEmpty() && second.changes.isEmpty())
        assertEquals(after, file.readText())
    }

    @Test
    fun observedPlayerMapVetoesHolderEvenWithOnlyTwoLocalUses(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Preview.java")
        val pass = Neo262To2612ApiPass(context())
        for (observer in listOf(
            "Object expose() { return getAttributes(); }",
            "void persist() { write(super.getAttributes()); }",
            "void escape() { capture(this); }",
        )) {
            val source = remotePlayerSource().dropLast(1) + observer + "}"
            file.writeText(source)
            val result = pass.apply(dir)
            assertEquals(Neo262To2612ApiPass.RULE_REFUSE_VANILLA_NAMETAG_DISTANCE, result.refusals.single().ruleId)
            assertEquals(source, file.readText())
        }
        file.writeText(remotePlayerSource())
        pkg.resolve("Observe.java").writeText("package example; class Observe { Object read(Preview p) { return p.getAttributes(); } }")
        assertEquals(Neo262To2612ApiPass.RULE_REFUSE_VANILLA_NAMETAG_DISTANCE, pass.apply(dir).refusals.single().ruleId)
        assertEquals(remotePlayerSource(), file.readText())
    }

    @Test
    fun privateRenderCacheInitializationDoesNotPermitCacheEscape(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val player = pkg.resolve("Preview.java")
        val view = pkg.resolve("View.java")
        val source = remotePlayerSource().replace("class Preview", "public class Preview")
        val consumer = """
            package example;
            import de.maxhenkel.corelib.CachedMap;
            import net.minecraft.client.gui.screens.inventory.InventoryScreen;
            class View {
                private final CachedMap<String, Preview> cache;
                View() { this.cache = new CachedMap<>(1000L); }
                void draw() {
                    Preview proxy = cache.get(key, () -> new Preview(level, profile));
                    InventoryScreen.extractEntityInInventoryFollowsMouse(graphics, 1, 2, 3, 4, 5, 0F, 0F, 0F, proxy);
                }
            }
        """.trimIndent()
        val pass = Neo262To2612ApiPass(context())
        player.writeText(source)
        view.writeText(consumer.dropLast(1) + " Object expose() { return this.cache; } }")
        assertEquals(Neo262To2612ApiPass.RULE_REFUSE_VANILLA_NAMETAG_DISTANCE, pass.apply(dir).refusals.single().ruleId)
        assertEquals(source, player.readText())
        view.writeText(consumer)
        val result = pass.apply(dir)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(Neo262To2612ApiPass.RULE_REMOTE_PLAYER_NAME_TAG_ZERO, result.changes.single().ruleId)
    }

    @Test
    fun apiPassRefusesUnprovenNameTagWritesAndLeavesUnrelatedTypesAlone(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Preview.java")
        val pass = Neo262To2612ApiPass(context())
        val source = remotePlayerSource()
        for ((from, to) in listOf(
            "0D" to "513D",
            "0D" to "compute()",
            "distance != null" to "distance == null",
            "distance.setBaseValue(0D);" to "distance.getValue();",
            "distance.setBaseValue(0D);" to "distance.setBaseValue(0D); save(distance);",
            "super(level, profile);" to "super(level, profile); int net = 0;",
            "getAttributes()" to "other.getAttributes()",
            "net.minecraft.client.player.RemotePlayer" to "example.other.RemotePlayer",
            "import net.minecraft.world.entity.ai.attributes.Attributes;" to "import net.minecraft.world.entity.ai.attributes.*;",
            "extends RemotePlayer {" to "extends RemotePlayer { Object getAttributes() { return null; }",
        )) {
            val before = source.replace(from, to)
            file.writeText(before)
            val result = pass.apply(dir)
            assertTrue(result.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_VANILLA_NAMETAG_DISTANCE }, to)
            assertEquals(before, file.readText())
        }
        val unrelated = source.replace("net.minecraft.world.entity.ai.attributes.Attributes", "other.Attributes")
        file.writeText(unrelated)
        val result = pass.apply(dir)
        assertTrue(result.refusals.isEmpty() && result.changes.isEmpty())
        assertEquals(unrelated, file.readText())
    }

    @Test
    fun resourcesPassMapsOnlyExactDecimalDataBoundsAndIsIdempotent(@TempDir dir: Path) {
        val pack = dir.resolve("src/main/resources").createDirectories().resolve("pack.mcmeta")
        val original = """{"pack":{"description":"107.1","max_format":107.1,"min_format":107.1},"custom":107.1}"""
        pack.writeText(original)
        val pass = Neo262To2612ResourcesPass(context())
        assertEquals(1, pass.analyze(dir).changes.size)
        assertEquals(original, pack.readText())
        val result = pass.apply(dir)
        assertTrue(result.refusals.isEmpty())
        assertEquals(Neo262To2612ResourcesPass.RULE_PACK_MCMETA, result.changes.single().ruleId)
        val mapped = pack.readText()
        assertTrue(mapped.contains("\"min_format\": 101.1"))
        assertTrue(mapped.contains("\"max_format\": 101.1"))
        assertTrue(mapped.contains("\"description\": \"107.1\""))
        assertTrue(mapped.contains("\"custom\": 107.1"))
        val again = pass.apply(dir)
        assertTrue(again.refusals.isEmpty() && again.changes.isEmpty())
        assertEquals(mapped, pack.readText())
    }

    @Test
    fun resourcesPassRejectsUnprovenDecimalBoundsAtomically(@TempDir dir: Path) {
        val pack = dir.resolve("src/main/resources").createDirectories().resolve("pack.mcmeta")
        val pass = Neo262To2612ResourcesPass(context())
        for (fields in listOf(
            """"min_format":107.1""",
            """"pack_format":107.1""",
            """"min_format":107.1,"max_format":101.1""",
            """"min_format":107.1,"max_format":[107,1]""",
            """"min_format":107.10,"max_format":107.10""",
            """"min_format":107.2,"max_format":107.2""",
            """"min_format":"107.1","max_format":"107.1"""",
            """"min_format":107.1,"max_format":107.1,"pack_format":107""",
            """"min_format":107.1,"max_format":107.1,"supported_formats":[101,107]""",
        )) {
            val before = """{"pack":{$fields}}"""
            pack.writeText(before)
            val result = pass.apply(dir)
            assertEquals(Neo262To2612ResourcesPass.RULE_PACK_MCMETA_REFUSED, result.refusals.single().ruleId, fields)
            assertEquals(before, pack.readText())
        }
    }

    @Test
    fun resourcesPassBackportsPackFormatsAccessTransformersAndPreservesNativeGlmFiles(@TempDir dir: Path) {
        val resDir = dir.resolve("src/main/resources").createDirectories()
        val pack = resDir.resolve("pack.mcmeta")
        pack.writeText(
            """
            {
              "pack": {
                "description": "Test",
                "min_format": [88, 0],
                "max_format": [107, 1]
              }
            }
            """.trimIndent() + "\n"
        )
        val metaInf = resDir.resolve("META-INF").createDirectories()
        val at = metaInf.resolve("accesstransformer.cfg")
        at.writeText(
            """
            public net.minecraft.advancements.predicates.BlockPredicate matchesComponents(Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/advancements/predicates/DataComponentMatchers;)Z
            public net.minecraft.world.entity.monster.cubemob.Slime setSize(IZ)V # keep comment
            public net.minecraft.world.level.Level myUnrelatedField
            """.trimIndent() + "\n"
        )
        val lmDir = resDir.resolve("data/exmod/loot_modifiers").createDirectories()
        lmDir.resolve("bonus.json").writeText("{\"type\":\"neoforge:add_table\"}\n")

        val res = Neo262To2612ResourcesPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val updatedPack = pack.readText()
        assertTrue(updatedPack.contains("84"), updatedPack)
        assertTrue(updatedPack.contains("101"), updatedPack)

        val atOut = at.readText()
        assertTrue(
            atOut.contains(
                "public net.minecraft.advancements.criterion.BlockPredicate matchesComponents(" +
                    "Lnet/minecraft/world/level/block/entity/BlockEntity;" +
                    "Lnet/minecraft/advancements/criterion/DataComponentMatchers;)Z"
            ),
            atOut,
        )
        assertTrue(atOut.contains("public net.minecraft.world.entity.monster.Slime setSize(IZ)V # keep comment"), atOut)
        assertTrue(atOut.contains("public net.minecraft.world.level.Level myUnrelatedField"), atOut)

        // NeoForge 26.1.2 already loads data/<ns>/loot_modifiers/*.json directly; do not synthesize broken legacy manifest
        val manifest = resDir.resolve("data/neoforge/loot_modifiers/global_loot_modifiers.json")
        assertFalse(manifest.exists(), "Must not synthesize legacy global_loot_modifiers.json for 26.1.2")
        assertTrue(lmDir.resolve("bonus.json").isRegularFile())

        // Malformed pack.mcmeta must be refused
        pack.writeText("{not valid json")
        val bad = Neo262To2612ResourcesPass(context()).apply(dir)
        assertEquals(1, bad.refusals.size)
        assertEquals(Neo262To2612ResourcesPass.RULE_PACK_MCMETA_REFUSED, bad.refusals.single().ruleId)
    }

    @Test
    fun apiPassBackportsTypesRegistryFieldsCollectionsTagsGuiHudAndLeavesShadowedUntouched(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Backported.java")
        file.writeText(
            """
            package example;
            import com.mojang.blaze3d.IndexType;
            import com.mojang.blaze3d.PrimitiveTopology;
            import net.minecraft.advancements.predicates.ItemPredicate;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Hud;
            import net.minecraft.commands.arguments.TeamColorArgument;
            import net.minecraft.tags.BlockItemTags;
            import net.minecraft.world.entity.EntityTypes;
            import net.minecraft.world.entity.monster.cubemob.MagmaCube;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.Blocks;
            import net.minecraft.world.level.block.entity.BlockEntityTypes;
            public class Backported {
                public Object[] all(MagmaCube cube, ItemPredicate pred, PrimitiveTopology mode, IndexType idx, Hud.HeartType heart) {
                    Object a = EntityTypes.CREEPER;
                    Object b = BlockEntityTypes.CHEST;
                    Object c = PrimitiveTopology.QUADS;
                    Object d = IndexType.INT;
                    Object e = Hud.HeartType.NORMAL;
                    Object f = TeamColorArgument.color();
                    Block g = Blocks.BED.red();
                    Block h = Blocks.COPPER_BLOCK.weathering().unaffected();
                    Block i = Blocks.COPPER_BLOCK.waxed().exposed();
                    Object j = Items.DYE.lightBlue();
                    Object k = Items.CUT_COPPER_STAIRS.weathering().oxidized();
                    Object l = BlockItemTags.DIAMOND_ORES.block();
                    Object m = BlockItemTags.DOORS.item();
                    Object s = Minecraft.getInstance().gui.screen();
                    Minecraft.getInstance().gui.setScreen(null);
                    Minecraft.getInstance().gui.hud.setOverlayMessage(null, false);
                    Object toast = Minecraft.getInstance().gui.toastManager();
                    Object splash = Minecraft.getInstance().gui.splashManager();
                    Object ov = Minecraft.getInstance().gui.overlay();
                    Object cl = Minecraft.getInstance().gui.chatListener();
                    boolean hidden = Minecraft.getInstance().gui.hud.isHidden();
                    Object wp = Minecraft.getInstance().gui.hud.getWaypointStyles();
                    Object rt = Minecraft.getInstance().gameRenderer.mainRenderTarget();
                    Object cam = Minecraft.getInstance().gameRenderer.mainCamera();
                    return new Object[] { cube, pred, mode, idx, heart, a, b, c, d, e, f, g, h, i, j, k, l, m, s, toast, splash, ov, cl, hidden, wp, rt, cam };
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = file.readText()
        assertTrue(out.contains("import com.mojang.blaze3d.vertex.VertexFormat;"), out)
        assertTrue(out.contains("import net.minecraft.advancements.criterion.ItemPredicate;"), out)
        assertTrue(out.contains("import net.minecraft.client.gui.Gui;"), out)
        assertTrue(out.contains("import net.minecraft.commands.arguments.ColorArgument;"), out)
        assertTrue(out.contains("import net.minecraft.tags.BlockTags;"), out)
        assertTrue(out.contains("import net.minecraft.tags.ItemTags;"), out)
        assertTrue(out.contains("import net.minecraft.world.entity.EntityType;"), out)
        assertTrue(out.contains("import net.minecraft.world.entity.monster.MagmaCube;"), out)
        assertTrue(out.contains("import net.minecraft.world.level.block.entity.BlockEntityType;"), out)
        // Obsolete 26.2-only imports must be removed so 26.1.2 compilation succeeds!
        assertFalse(out.contains("import net.minecraft.tags.BlockItemTags;"), out)
        assertFalse(out.contains("import net.minecraft.world.entity.EntityTypes;"), out)
        assertFalse(out.contains("import net.minecraft.world.level.block.entity.BlockEntityTypes;"), out)
        assertFalse(out.contains("import net.minecraft.client.gui.Hud;"), out)
        assertFalse(out.contains("PrimitiveTopology"), out)

        assertTrue(out.contains("VertexFormat.Mode mode"), out)
        assertTrue(out.contains("VertexFormat.IndexType idx"), out)
        assertTrue(out.contains("Gui.HeartType heart"), out)
        assertTrue(out.contains("EntityType.CREEPER"), out)
        assertTrue(out.contains("BlockEntityType.CHEST"), out)
        assertTrue(out.contains("VertexFormat.Mode.QUADS"), out)
        assertTrue(out.contains("VertexFormat.IndexType.INT"), out)
        assertTrue(out.contains("Gui.HeartType.NORMAL"), out)
        assertTrue(out.contains("ColorArgument.color()"), out)
        assertTrue(out.contains("Blocks.RED_BED"), out)
        assertTrue(out.contains("Blocks.COPPER_BLOCK"), out)
        assertTrue(out.contains("Blocks.WAXED_EXPOSED_COPPER"), out)
        assertTrue(out.contains("Items.LIGHT_BLUE_DYE"), out)
        assertTrue(out.contains("Items.OXIDIZED_CUT_COPPER_STAIRS"), out)
        assertTrue(out.contains("BlockTags.DIAMOND_ORES"), out)
        assertTrue(out.contains("ItemTags.DOORS"), out)
        assertTrue(out.contains("Minecraft.getInstance().screen"), out)
        assertTrue(out.contains("Minecraft.getInstance().setScreen(null)"), out)
        assertTrue(out.contains("Minecraft.getInstance().gui.setOverlayMessage(null, false)"), out)
        assertTrue(out.contains("Minecraft.getInstance().getToastManager()"), out)
        assertTrue(out.contains("Minecraft.getInstance().getSplashManager()"), out)
        assertTrue(out.contains("Minecraft.getInstance().getOverlay()"), out)
        assertTrue(out.contains("Minecraft.getInstance().getChatListener()"), out)
        assertTrue(out.contains("Minecraft.getInstance().options.hideGui"), out)
        assertTrue(out.contains("Minecraft.getInstance().getWaypointStyles()"), out)
        assertTrue(out.contains("Minecraft.getInstance().getMainRenderTarget()"), out)
        assertTrue(out.contains("Minecraft.getInstance().gameRenderer.getMainCamera()"), out)

        // Idempotency check
        val res2 = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res2.errorCount, "Unexpected refusals on idempotency run: ${res2.refusals}")
        assertEquals(0, res2.changeCount)
    }

    @Test
    fun apiPassBackportsScreenMinecraftMobEffectPostSpawnRuinedPortalLevelExtractorTagsGeodeAndEsp(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()

        val screenFile = pkg.resolve("MyDialogScreen.java")
        screenFile.writeText(
            """
            package example;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.network.chat.Component;
            public class MyDialogScreen extends Screen {
                public MyDialogScreen() { super(Component.empty()); }
                public boolean ui() {
                    this.minecraft.gui.setScreen(null);
                    minecraft.gui.hud.getChat();
                    minecraft.levelExtractor.setSectionDirty(0, 1, 2);
                    Object dbg = minecraft.levelExtractor.debugRenderer;
                    return minecraft.gui.hud.isHidden() && dbg != null;
                }
            }
            """.trimIndent() + "\n"
        )

        val miscFile = pkg.resolve("MiscBackport.java")
        miscFile.writeText(
            """
            package example;
            import net.minecraft.core.Holder;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.effect.MobEffect;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalPiece;
            public class MiscBackport extends MobEffect {
                private RuinedPortalPiece.Properties properties;
                public MiscBackport() { super(null, 0); }
                @Override
                public boolean isInstantaneous() { return true; }
                @Override
                public void applyInstantaneousEffect(ServerLevel l, Entity s, Entity i, LivingEntity t, int a, double h) {}
                public boolean check(Holder<MobEffect> holder, Object frame) {
                    EntityType.createDefaultStackConfig(null, null, null).apply(frame);
                    return holder.value().isInstantaneous() && this.properties.overgrown() && this.properties.vines();
                }
            }
            """.trimIndent() + "\n"
        )

        val tagsFile = pkg.resolve("MyTags.java")
        tagsFile.writeText(
            """
            package example;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.world.level.block.Blocks;
            import net.neoforged.neoforge.common.data.BlockTagsProvider;
            public class MyTags extends BlockTagsProvider {
                public void addTags() {
                    tag(BlockTags.MINEABLE_WITH_PICKAXE).add(Blocks.WOOL.white().builtInRegistryHolder().key(), customBlock.get().builtInRegistryHolder().key());
                }
            }
            """.trimIndent() + "\n"
        )

        val geodeFile = pkg.resolve("GeodeReg.java")
        geodeFile.writeText(
            """
            package example;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.world.level.levelgen.GeodeBlockSettings;
            public class GeodeReg {
                public Object make(BootstrapContext<?> context) {
                    return new GeodeBlockSettings(null, null, null, null, null, null, context.lookup(Registries.BLOCK).getOrThrow(BlockTags.FEATURES_CANNOT_REPLACE), context.lookup(Registries.BLOCK).getOrThrow(BlockTags.GEODE_INVALID_BLOCKS));
                }
            }
            """.trimIndent() + "\n"
        )

        val espImpl = pkg.resolve("WetPredicate.java")
        espImpl.writeText(
            """
            package example;
            import com.mojang.serialization.MapCodec;
            import net.minecraft.advancements.predicates.entity.EntitySubPredicate;
            public record WetPredicate() implements EntitySubPredicate {
                public static final MapCodec<WetPredicate> CODEC = MapCodec.unit(new WetPredicate());
                public MapCodec<WetPredicate> codec() { return CODEC; }
            }
            """.trimIndent() + "\n"
        )

        val espReg = pkg.resolve("ModConditions.java")
        espReg.writeText(
            """
            package example;
            import com.mojang.serialization.Codec;
            import net.minecraft.advancements.predicates.entity.EntitySubPredicate;
            import net.minecraft.core.registries.Registries;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModConditions {
                public static final DeferredRegister<Codec<? extends EntitySubPredicate>> ESP = DeferredRegister.create(Registries.ENTITY_SUB_PREDICATE_TYPE, "ex");
                public static final DeferredHolder<Codec<? extends EntitySubPredicate>, Codec<WetPredicate>> WET = ESP.register("wet", () -> WetPredicate.CODEC.codec());
            }
            """.trimIndent() + "\n"
        )

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")

        val sOut = screenFile.readText()
        assertTrue(sOut.contains("this.minecraft.setScreen(null);"), sOut)
        assertTrue(sOut.contains("minecraft.gui.getChat();"), sOut)
        assertTrue(sOut.contains("minecraft.levelRenderer.setSectionDirty(0, 1, 2);"), sOut)
        assertTrue(sOut.contains("minecraft.levelRenderer.debugRenderer;"), sOut)
        assertTrue(sOut.contains("minecraft.options.hideGui"), sOut)

        val mOut = miscFile.readText()
        assertTrue(mOut.contains("public boolean isInstantenous()"), mOut)
        assertTrue(mOut.contains("public void applyInstantenousEffect("), mOut)
        assertTrue(mOut.contains("EntityType.createDefaultStackConfig(null, null, null).accept(frame);"), mOut)
        assertTrue(mOut.contains("holder.value().isInstantenous()"), mOut)
        assertTrue(mOut.contains("this.properties.overgrown && this.properties.vines"), mOut)

        val tOut = tagsFile.readText()
        assertTrue(tOut.contains(".add(Blocks.WHITE_WOOL, customBlock.get())"), tOut)

        val gOut = geodeFile.readText()
        assertTrue(gOut.contains("BlockTags.FEATURES_CANNOT_REPLACE, BlockTags.GEODE_INVALID_BLOCKS"), gOut)
        assertFalse(gOut.contains("getOrThrow"), gOut)

        val implOut = espImpl.readText()
        assertTrue(implOut.contains("import net.minecraft.advancements.criterion.EntitySubPredicate;"), implOut)
        assertTrue(implOut.contains("@Override"), implOut)

        val regOut = espReg.readText()
        assertTrue(regOut.contains("import com.mojang.serialization.MapCodec;"), regOut)
        assertTrue(regOut.contains("DeferredRegister<MapCodec<? extends EntitySubPredicate>> ESP"), regOut)
        assertTrue(regOut.contains("DeferredHolder<MapCodec<? extends EntitySubPredicate>, MapCodec<WetPredicate>> WET"), regOut)
        assertTrue(regOut.contains("() -> WetPredicate.CODEC)"), regOut)
    }

    @Test
    fun apiPassExplicitlyRefusesNonLossless262ApisAndLeavesFilesUnmodified(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()

        val blendFile = pkg.resolve("BlendUse.java")
        val blendSrc = """
            package example;
            import com.mojang.blaze3d.GpuFormat;
            import com.mojang.blaze3d.platform.BlendFactor;
            import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;
            public class BlendUse {
                public Object[] bad(BlendFactor f, GpuFormat g, AbstractCubeMob m) { return new Object[] { f, g, m }; }
            }
        """.trimIndent() + "\n"
        blendFile.writeText(blendSrc)

        val hudFile = pkg.resolve("HudToggle.java")
        val hudSrc = """
            package example;
            import net.minecraft.client.Minecraft;
            public class HudToggle {
                public void toggle(Minecraft mc) { mc.gui.hud.toggle(); }
            }
        """.trimIndent() + "\n"
        hudFile.writeText(hudSrc)

        val extractorFile = pkg.resolve("BlockChangedSync.java")
        val extractorSrc = """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            public class BlockChangedSync {
                public void sync(BlockPos pos) { Minecraft.getInstance().levelExtractor.blockChanged(pos, 3); }
            }
        """.trimIndent() + "\n"
        extractorFile.writeText(extractorSrc)

        val attrTreeColl = pkg.resolve("New262Features.java")
        val attrTreeCollSrc = """
            package example;
            import net.minecraft.world.entity.ai.attributes.Attributes;
            import net.minecraft.world.level.block.Blocks;
            import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
            public class New262Features {
                public Object[] features() {
                    return new Object[] {
                        Attributes.NAME_TAG_DISTANCE,
                        TreeConfiguration.defaultPlaceBelowTreeTrunkProvider(null),
                        Blocks.WOOL.map(b -> b)
                    };
                }
            }
        """.trimIndent() + "\n"
        attrTreeCollFileWrite(attrTreeColl, attrTreeCollSrc)

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(res.refusals.any { it.ruleId == "neoforge-26.2-to-neoforge-26.1.2.refuse.blend-factor" && it.file == blendFile })
        assertTrue(res.refusals.any { it.ruleId == "neoforge-26.2-to-neoforge-26.1.2.refuse.gpu-format" && it.file == blendFile })
        assertTrue(res.refusals.any { it.ruleId == "neoforge-26.2-to-neoforge-26.1.2.refuse.abstract-cube-mob" && it.file == blendFile })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_HUD_API && it.file == hudFile })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_LEVEL_EXTRACTOR_BLOCK_CHANGED && it.file == extractorFile })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_VANILLA_NAMETAG_DISTANCE && it.file == attrTreeColl })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_TREE_DEFAULT_BELOW_TRUNK && it.file == attrTreeColl })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_COLLECTION_API && it.file == attrTreeColl })

        // Refused files must remain completely untouched
        assertEquals(blendSrc, blendFile.readText())
        assertEquals(hudSrc, hudFile.readText())
        assertEquals(extractorSrc, extractorFile.readText())
        assertEquals(attrTreeCollSrc, attrTreeColl.readText())
    }

    private fun attrTreeCollFileWrite(path: Path, text: String) {
        path.writeText(text)
    }

    @Test
    fun apiPassPairedSdkReverseMixinVerifierCatches262OnlyTargetsAndAllowsSurvivingTargets(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val brokenMixin = pkg.resolve("GameRenderer262Mixin.java")
        val brokenSrc = """
            package example;
            import net.minecraft.client.renderer.GameRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(GameRenderer.class)
            public abstract class GameRenderer262Mixin {
                @Shadow public abstract Object mainRenderTarget();
                @Inject(method = "mainCamera", at = @At("HEAD"))
                private void onMainCamera() {}
            }
        """.trimIndent() + "\n"
        brokenMixin.writeText(brokenSrc)

        val cubeMixin = pkg.resolve("CubeMixin.java")
        val cubeSrc = """
            package example;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(targets = "net.minecraft.world.entity.monster.cubemob.AbstractCubeMob")
            public abstract class CubeMixin {}
        """.trimIndent() + "\n"
        cubeMixin.writeText(cubeSrc)

        val validMixin = pkg.resolve("ValidSlimeMixin.java")
        validMixin.writeText(
            """
            package example;
            import net.minecraft.world.entity.monster.cubemob.Slime;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(Slime.class)
            public abstract class ValidSlimeMixin {
                @Shadow public abstract void setSize(int size, boolean resetHealth);
                @Inject(method = "setSize", at = @At("TAIL"))
                private void afterSetSize() {}
            }
            """.trimIndent() + "\n"
        )

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(
            res.refusals.any {
                it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET &&
                    it.file == brokenMixin &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("mainRenderTarget")
            },
            "Expected GameRenderer262Mixin mainRenderTarget refusal, got: ${res.refusals}",
        )
        assertTrue(
            res.refusals.any {
                it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET &&
                    it.file == brokenMixin &&
                    it.reason.contains("mainCamera")
            },
            "Expected GameRenderer262Mixin mainCamera refusal, got: ${res.refusals}",
        )
        assertTrue(
            res.refusals.any {
                it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET &&
                    it.file == cubeMixin &&
                    it.reason.contains("AbstractCubeMob")
            },
            "Expected CubeMixin AbstractCubeMob target refusal, got: ${res.refusals}",
        )
        assertTrue(res.refusals.none { it.file == validMixin }, "ValidSlimeMixin must not be refused: ${res.refusals}")
        assertEquals(brokenSrc, brokenMixin.readText())
        assertEquals(cubeSrc, cubeMixin.readText())
    }

    @Test
    fun apiPassVerifiesInvokerTargetsBeforeWritingAnyJava(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val broken = pkg.resolve("BrokenInvoker.java")
        val source = """
            package example;
            import net.minecraft.client.renderer.LevelRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;
            import net.minecraft.client.renderer.state.level.CameraRenderState;
            @Mixin(LevelRenderer.class)
            public interface BrokenInvoker {
                @Invoker("submitHitOutline") void renderOutline();
                @Invoker void callSubmitHitOutline();
                @Invoker void invokeSubmitBlockOutline();
                @org.spongepowered.asm.mixin.gen.Invoker(value = "compileSections")
                void compile(net.minecraft.client.renderer.state.level.CameraRenderState state);
                @Invoker void callCompileSections(CameraRenderState state);
                @Invoker("compileSections(Lnet/minecraft/client/Camera;)V") void misleadingHint(CameraRenderState state);
                String TARGET = "submitHitOutline";
                @Invoker(TARGET) void callAllChanged();
            }
        """.trimIndent() + "\n"
        broken.writeText(source)
        val peer = pkg.resolve("Peer.java")
        val peerSource = """
            package example;
            import net.minecraft.world.entity.monster.cubemob.Slime;
            public class Peer { Slime slime; }
        """.trimIndent() + "\n"
        peer.writeText(peerSource)
        val result = Neo262To2612ApiPass(context()).apply(dir)
        val failures = result.refusals
        assertEquals(7, failures.size, failures.toString())
        assertTrue(failures.all {
            it.file == broken && it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET &&
                it.reason.contains("@Invoker") && it.reason.contains("LevelRenderer")
        })
        assertEquals(2, failures.count { it.reason.contains("target method 'submitHitOutline'") })
        assertTrue(failures.any { it.reason.contains("target method 'submitBlockOutline'") })
        val removed = "compileSections(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"
        assertEquals(3, failures.count { it.reason.contains("target descriptor '$removed'") })
        assertTrue(failures.any { it.reason.contains("non-literal") })
        assertEquals(source, broken.readText())
        assertEquals(peerSource, peer.readText())

        broken.writeText(
            """
            package example;
            import net.minecraft.client.renderer.LevelRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.*;
            @Mixin(LevelRenderer.class)
            public interface BrokenInvoker {
                @Invoker("allChanged") void callSubmitHitOutline();
                @Invoker void callAllChanged();
                @Invoker("compileSections") void compile(net.minecraft.client.Camera camera);
                @Invoker void callCompileSections(net.minecraft.client.Camera camera);
                @Invoker("$removed") void misleadingHint(net.minecraft.client.Camera camera);
            }
            """.trimIndent() + "\n"
        )
        val shadowed = pkg.resolve("LocalOnly.java")
        shadowed.writeText(
            """
            package example;
            import net.minecraft.client.renderer.LevelRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;
            class LocalOnly {
                @interface Invoker { String value(); }
                @Mixin(LevelRenderer.class)
                interface LocalMixin { @Invoker("submitHitOutline") void untouched(); }
            }
            """.trimIndent() + "\n"
        )
        val clean = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(clean.refusals.isEmpty(), clean.refusals.toString())
        assertTrue(peer.readText().contains("net.minecraft.world.entity.monster.Slime;"))
    }

    @Test
    fun apiPassChecksInvokerScopeAndOnlyExactDeclaredSignatures(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Scopes.java")
        for (importName in listOf("Invoker", "*")) {
            val source = """
                package example;
                import net.minecraft.client.renderer.LevelRenderer;
                import net.minecraft.client.renderer.state.level.CameraRenderState;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.gen.$importName;
                class Scopes {
                    @interface Invoker { String value(); }
                    @Mixin(LevelRenderer.class)
                    interface Local {
                        @Invoker("submitHitOutline") void untouched();
                        @org.spongepowered.asm.mixin.gen.Invoker("submitBlockOutline") void fullyQualified();
                    }
                }
                @Mixin(LevelRenderer.class)
                interface Real {
                    @Invoker("submitHitOutline") void imported();
                    @Invoker("compileSections") void explicit(CameraRenderState state);
                    @Invoker("compileSections") int differentReturn(CameraRenderState state);
                    @Invoker("compileSections") void differentArray(CameraRenderState[] state);
                    @Invoker("compileSections") void differentArity(CameraRenderState state, int count);
                    @Invoker("compileSections") <CameraRenderState> void generic(CameraRenderState state);
                }
                @Mixin(LevelRenderer.class)
                interface Other {
                    class CameraRenderState {}
                    @Invoker void callCompileSections(CameraRenderState state);
                }
            """.trimIndent() + "\n"
            file.writeText(source)
            val failures = Neo262To2612ApiPass(context()).apply(dir).refusals
            val expected = listOf("fullyQualified", "imported", "explicit").map { name ->
                source.lines().indexOfFirst { it.contains("void $name(") } + 1
            }
            val unproved = failures.filter { it.reason.contains("changed overload family") }
            assertEquals(expected, (failures - unproved.toSet()).map { it.line }.sorted(), failures.toString())
            val incompatible = listOf("differentReturn", "differentArray", "differentArity", "generic", "callCompileSections")
            assertEquals(incompatible.map { name -> source.lines().indexOfFirst { it.contains(" $name(") } + 1 },
                unproved.map { it.line }.sorted(), failures.toString())
            assertEquals(source, file.readText())
        }
    }

    @Test
    fun apiPassIgnoresLocallyShadowedTypeNamesAndWildcardExpands262Packages(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val shadow = pkg.resolve("Shadow.java")
        val shadowSrc = """
            package example;
            import net.minecraft.world.entity.monster.cubemob.Slime;
            public class Shadow {
                static class Slime {}
                public Slime make() { return new Slime(); }
            }
        """.trimIndent() + "\n"
        shadow.writeText(shadowSrc)

        val wildcard = pkg.resolve("Wildcard262.java")
        wildcard.writeText(
            """
            package example;
            import net.minecraft.advancements.predicates.*;
            import net.minecraft.advancements.triggers.*;
            public class Wildcard262 {
                public Object use(ItemPredicate pred) {
                    return new Object[] { pred, ShotCrossbowTrigger.TriggerInstance.shotCrossbow(null, null) };
                }
            }
            """.trimIndent() + "\n"
        )

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        assertEquals(shadowSrc, shadow.readText())
        val wOut = wildcard.readText()
        assertFalse(wOut.contains("net.minecraft.advancements.predicates.*"), wOut)
        assertFalse(wOut.contains("net.minecraft.advancements.triggers.*"), wOut)
        assertTrue(wOut.contains("import net.minecraft.advancements.criterion.ItemPredicate;"), wOut)
        assertTrue(wOut.contains("import net.minecraft.advancements.criterion.ShotCrossbowTrigger;"), wOut)
    }

    @Test
    fun apiPassExplicitlyRefusesDirectHudLevelExtractorHolderSetGeodeAndNonLosslessEspWithNegativeControls(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()

        val directHud = pkg.resolve("DirectHud.java")
        val directHudSrc = """
            package example;
            import net.minecraft.client.gui.Hud;
            public class DirectHud {
                public void use(Hud h) {}
            }
        """.trimIndent() + "\n"
        directHud.writeText(directHudSrc)

        val directExtractor = pkg.resolve("DirectExtractor.java")
        val directExtractorSrc = """
            package example;
            import net.minecraft.client.renderer.extract.LevelExtractor;
            public class DirectExtractor {
                public void use(LevelExtractor e) {}
            }
        """.trimIndent() + "\n"
        directExtractor.writeText(directExtractorSrc)

        val directGeode = pkg.resolve("DirectGeode.java")
        val directGeodeSrc = """
            package example;
            import net.minecraft.core.HolderSet;
            import net.minecraft.world.level.levelgen.GeodeBlockSettings;
            public class DirectGeode {
                public Object make() {
                    return new GeodeBlockSettings(null, null, null, null, null, null, HolderSet.direct(), HolderSet.direct());
                }
            }
        """.trimIndent() + "\n"
        directGeode.writeText(directGeodeSrc)

        val espNoCodec = pkg.resolve("MissingCodecPred.java")
        val espNoCodecSrc = """
            package example;
            import net.minecraft.advancements.predicates.entity.EntitySubPredicate;
            public record MissingCodecPred() implements EntitySubPredicate {}
        """.trimIndent() + "\n"
        espNoCodec.writeText(espNoCodecSrc)

        val rawBit = pkg.resolve("RawBlockItemTag.java")
        val rawBitSrc = """
            package example;
            import net.minecraft.tags.BlockItemTags;
            public class RawBlockItemTag {
                public Object raw() { return BlockItemTags.DIAMOND_ORES; }
            }
        """.trimIndent() + "\n"
        rawBit.writeText(rawBitSrc)

        // Negative control: locally shadowed Attributes / Blocks / Hud MUST NOT be refused or edited
        val safeShadow = pkg.resolve("SafeShadow.java")
        val safeShadowSrc = """
            package example;
            public class SafeShadow {
                static class Attributes { static final Object NAME_TAG_DISTANCE = null; }
                static class Hud { void toggle() {} }
                public Object ok(Hud h) { h.toggle(); return Attributes.NAME_TAG_DISTANCE; }
            }
        """.trimIndent() + "\n"
        safeShadow.writeText(safeShadowSrc)

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_HUD_API && it.file == directHud })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_LEVEL_EXTRACTOR && it.file == directExtractor })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_GEODE_BLOCK_SETTINGS_HOLDER_SET && it.file == directGeode })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_ENTITY_SUB_PREDICATE_MISSING_CODEC && it.file == espNoCodec })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_BLOCK_ITEM_TAG_ID && it.file == rawBit })
        assertTrue(res.refusals.none { it.file == safeShadow }, "Locally shadowed types must not be refused: ${res.refusals}")

        assertEquals(directHudSrc, directHud.readText())
        assertEquals(directExtractorSrc, directExtractor.readText())
        assertEquals(directGeodeSrc, directGeode.readText())
        assertEquals(espNoCodecSrc, espNoCodec.readText())
        assertEquals(rawBitSrc, rawBit.readText())
        assertEquals(safeShadowSrc, safeShadow.readText())
    }

    @Test
    fun apiPassBackportsConstantDyeColorPickGuiHeightFieldsAndCustomJavaRootWithNegativeControls(@TempDir dir: Path) {
        val pkg = dir.resolve("java/example").createDirectories()
        val okFile = pkg.resolve("CustomRootHud.java")
        okFile.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.world.item.DyeColor;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.block.Blocks;
            public class CustomRootHud {
                public Object[] probe() {
                    int l = Minecraft.getInstance().gui.hud.leftHeight;
                    Minecraft.getInstance().gui.hud.rightHeight += 10;
                    Object s = Minecraft.getInstance().gui.screen();
                    return new Object[] {
                        l, s,
                        Items.STAINED_GLASS_PANE.pick(DyeColor.RED),
                        Blocks.WOOL.pick(net.minecraft.world.item.DyeColor.LIGHT_BLUE)
                    };
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = okFile.readText()
        assertTrue(out.contains("Minecraft.getInstance().gui.leftHeight;"), out)
        assertTrue(out.contains("Minecraft.getInstance().gui.rightHeight += 10;"), out)
        assertTrue(out.contains("Minecraft.getInstance().screen;"), out)
        assertTrue(out.contains("Items.RED_STAINED_GLASS_PANE"), out)
        assertTrue(out.contains("Blocks.LIGHT_BLUE_WOOL"), out)

        // Java `var` local inference for `var mc = Minecraft.getInstance()` + negative control for unrelated `var`
        val varFile = pkg.resolve("VarMinecraft.java")
        varFile.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            public class VarMinecraft {
                static class FakeApp { static FakeApp getInstance() { return null; } FakeGui gui; }
                static class FakeGui { Object toastManager() { return null; } }
                public Object[] run() {
                    var mc = Minecraft.getInstance();
                    var fake = FakeApp.getInstance();
                    return new Object[] { mc.gui.toastManager(), fake.gui.toastManager() };
                }
            }
            """.trimIndent() + "\n"
        )
        val varRes = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, varRes.errorCount, "Unexpected refusals: ${varRes.refusals}")
        val varOut = varFile.readText()
        assertTrue(varOut.contains("mc.getToastManager()"), varOut)
        assertTrue(varOut.contains("fake.gui.toastManager()"), varOut)

        // Negative control: pick(null) & map(...) MUST still be refused!
        val dynFile = pkg.resolve("DynamicPick.java")
        val dynSrc = """
            package example;
            import net.minecraft.world.item.Items;
            public class DynamicPick {
                public Object pickNull() { return Items.STAINED_GLASS.pick(null); }
            }
        """.trimIndent() + "\n"
        dynFile.writeText(dynSrc)
        val dynRes = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(dynRes.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_COLLECTION_API && it.file == dynFile })
        assertEquals(dynSrc, dynFile.readText())

        // StructureProcessor interface implementation in 26.2 MUST be refused (class, record, sub-interface, anonymous class)
        val spFile = pkg.resolve("MyProcessor.java")
        val spSrc = """
            package example;
            import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
            public class MyProcessor implements StructureProcessor {}
        """.trimIndent() + "\n"
        spFile.writeText(spSrc)

        val spRec = pkg.resolve("RecProcessor.java")
        val spRecSrc = """
            package example;
            import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
            public record RecProcessor() implements StructureProcessor {}
        """.trimIndent() + "\n"
        spRec.writeText(spRecSrc)

        val spIface = pkg.resolve("SubProcessor.java")
        val spIfaceSrc = """
            package example;
            import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
            public interface SubProcessor extends StructureProcessor {}
        """.trimIndent() + "\n"
        spIface.writeText(spIfaceSrc)

        val spAnon = pkg.resolve("AnonProcessor.java")
        val spAnonSrc = """
            package example;
            import net.minecraft.world.level.levelgen.structure.templatesystem.StructureProcessor;
            public class AnonProcessor {
                public Object make() { return new StructureProcessor() {}; }
            }
        """.trimIndent() + "\n"
        spAnon.writeText(spAnonSrc)

        val spRes = Neo262To2612ApiPass(context()).apply(dir)
        for (f in listOf(spFile, spRec, spIface, spAnon)) {
            assertTrue(
                spRes.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_STRUCTURE_PROCESSOR_INTERFACE && it.file == f },
                "Expected StructureProcessor refusal for ${f.fileName}, got: ${spRes.refusals}",
            )
        }
        assertEquals(spSrc, spFile.readText())
        assertEquals(spRecSrc, spRec.readText())
        assertEquals(spIfaceSrc, spIface.readText())
        assertEquals(spAnonSrc, spAnon.readText())
    }

    @Test
    fun apiPassCatchesWildcardImportedRefusalsAndRespectsLocalShadowing(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()

        val wildcardBlend = pkg.resolve("WildcardBlend.java")
        val wildcardBlendSrc = """
            package example;
            import com.mojang.blaze3d.platform.*;
            public class WildcardBlend {
                public Object use(BlendFactor f) { return BlendFactor.SRC_ALPHA; }
            }
        """.trimIndent() + "\n"
        wildcardBlend.writeText(wildcardBlendSrc)

        val wildcardHud = pkg.resolve("WildcardHud.java")
        val wildcardHudSrc = """
            package example;
            import net.minecraft.client.gui.*;
            public class WildcardHud {
                public void use(Hud hud) {}
            }
        """.trimIndent() + "\n"
        wildcardHud.writeText(wildcardHudSrc)

        val wildcardSp = pkg.resolve("WildcardSp.java")
        val wildcardSpSrc = """
            package example;
            import net.minecraft.world.level.levelgen.structure.templatesystem.*;
            public class WildcardSp implements StructureProcessor {}
        """.trimIndent() + "\n"
        wildcardSp.writeText(wildcardSpSrc)

        val wildcardColl = pkg.resolve("WildcardColl.java")
        val wildcardCollSrc = """
            package example;
            import net.minecraft.world.level.block.*;
            public class WildcardColl {
                public Object mapped() { return Blocks.WOOL.map(b -> b); }
            }
        """.trimIndent() + "\n"
        wildcardColl.writeText(wildcardCollSrc)

        // Negative control: locally shadowed BlendFactor & StructureProcessor under wildcard imports MUST NOT be refused
        val shadowed = pkg.resolve("WildcardShadowed.java")
        val shadowedSrc = """
            package example;
            import com.mojang.blaze3d.platform.*;
            import net.minecraft.world.level.levelgen.structure.templatesystem.*;
            public class WildcardShadowed {
                interface StructureProcessor {}
                enum BlendFactor { SRC_ALPHA }
                static class LocalImpl implements StructureProcessor {}
                public Object ok(BlendFactor f) { return BlendFactor.SRC_ALPHA; }
            }
        """.trimIndent() + "\n"
        shadowed.writeText(shadowedSrc)

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(res.refusals.any { it.ruleId == "neoforge-26.2-to-neoforge-26.1.2.refuse.blend-factor" && it.file == wildcardBlend })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_HUD_API && it.file == wildcardHud })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_STRUCTURE_PROCESSOR_INTERFACE && it.file == wildcardSp })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_COLLECTION_API && it.file == wildcardColl })
        assertTrue(res.refusals.none { it.file == shadowed }, "Locally shadowed wildcard types must not be refused: ${res.refusals}")

        assertEquals(wildcardBlendSrc, wildcardBlend.readText())
        assertEquals(wildcardHudSrc, wildcardHud.readText())
        assertEquals(wildcardSpSrc, wildcardSp.readText())
        assertEquals(wildcardCollSrc, wildcardColl.readText())
        assertEquals(shadowedSrc, shadowed.readText())
    }

    @Test
    fun apiPassExpandsTagAppenderArityWhenProvableAndRefusesAmbiguousUsage(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()

        val intrinsicFile = pkg.resolve("MyBlockTags.java")
        intrinsicFile.writeText(
            """
            package example;
            import net.minecraft.data.tags.TagAppender;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.block.Block;
            import net.neoforged.neoforge.common.data.BlockTagsProvider;
            public class MyBlockTags extends BlockTagsProvider {
                public TagAppender<Block> custom(TagKey<Block> key) { return tag(key); }
            }
            """.trimIndent() + "\n"
        )

        val keyFile = pkg.resolve("MyBiomeTags.java")
        keyFile.writeText(
            """
            package example;
            import net.minecraft.data.tags.BiomeTagsProvider;
            import net.minecraft.data.tags.TagAppender;
            import net.minecraft.tags.TagKey;
            import net.minecraft.world.level.biome.Biome;
            public class MyBiomeTags extends BiomeTagsProvider {
                public TagAppender<Biome> custom(TagKey<Biome> key) { return tag(key); }
            }
            """.trimIndent() + "\n"
        )

        val unrelated = pkg.resolve("UnrelatedAppender.java")
        val unrelatedSrc = """
            package example;
            public class UnrelatedAppender {
                interface TagAppender<X> {}
                public TagAppender<String> ok() { return null; }
            }
        """.trimIndent() + "\n"
        unrelated.writeText(unrelatedSrc)

        val okRes = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, okRes.errorCount, "Unexpected refusals: ${okRes.refusals}")
        assertTrue(intrinsicFile.readText().contains("public TagAppender<Block, Block> custom("), intrinsicFile.readText())
        val keyOut = keyFile.readText()
        assertTrue(keyOut.contains("import net.minecraft.resources.ResourceKey;"), keyOut)
        assertTrue(keyOut.contains("public TagAppender<ResourceKey<Biome>, Biome> custom("), keyOut)
        assertEquals(unrelatedSrc, unrelated.readText())

        // Ambiguous TagAppender<T> outside a provable provider MUST fail closed
        val ambigFile = pkg.resolve("AmbiguousHelper.java")
        val ambigSrc = """
            package example;
            import net.minecraft.data.tags.TagAppender;
            import net.minecraft.world.level.block.Block;
            public class AmbiguousHelper {
                public void fill(TagAppender<Block> appender) {}
            }
        """.trimIndent() + "\n"
        ambigFile.writeText(ambigSrc)
        val ambigRes = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(
            ambigRes.refusals.any {
                it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_TAG_APPENDER_ARITY &&
                    it.file == ambigFile &&
                    it.reason.contains("[AMBIGUOUS_TARGET]")
            },
            "Expected AMBIGUOUS_TARGET refusal for TagAppender<Block> outside provider, got: ${ambigRes.refusals}",
        )
        assertEquals(ambigSrc, ambigFile.readText())
    }

    @Test
    fun pipelineStagesCrossPassEditsAtomicallyAndAbortsDiskWritesOnLaterRefusal(@TempDir root: Path) {
        // Case A: ApiPass refusal must leave BuildPass files (gradle.properties, build.gradle) & pack.mcmeta 100% untouched on disk!
        val apiRefuseDir = root.resolve("api-refuse").createDirectories()
        val propsA = apiRefuseDir.resolve("gradle.properties")
        val propsOrig = "minecraft_version=26.2\nneo_version=26.2.0.95\n"
        propsA.writeText(propsOrig)
        val buildA = apiRefuseDir.resolve("build.gradle")
        val buildOrig = "plugins { id 'net.neoforged.moddev' version '2.0.151' }\n"
        buildA.writeText(buildOrig)
        val packA = apiRefuseDir.resolve("src/main/resources").createDirectories().resolve("pack.mcmeta")
        val packOrig = "{\"pack\":{\"description\":\"t\",\"min_format\":[88,0],\"max_format\":[88,0]}}\n"
        packA.writeText(packOrig)
        val javaA = apiRefuseDir.resolve("src/main/java/example").createDirectories().resolve("Bad.java")
        val javaOrig = """
            package example;
            import net.minecraft.world.entity.EntityTypes;
            import net.minecraft.world.entity.monster.cubemob.AbstractCubeMob;
            public class Bad {
                public Object[] x(AbstractCubeMob m) { return new Object[] { EntityTypes.CREEPER, m }; }
            }
        """.trimIndent() + "\n"
        javaA.writeText(javaOrig)

        val ctx = context()
        val pipeA = Pipeline(Neo262To2612RulePackProvider().create(ctx, PipelineOptions()), dryRun = false, migrationContext = ctx)
        val resA = pipeA.run(apiRefuseDir)
        assertTrue(resA.totalErrors > 0, "Expected API refusal to record blocking error")
        assertEquals(propsOrig, propsA.readText(), "gradle.properties must NOT be mutated when ApiPass refuses")
        assertEquals(buildOrig, buildA.readText(), "build.gradle must NOT be mutated when ApiPass refuses")
        assertEquals(packOrig, packA.readText(), "pack.mcmeta must NOT be mutated when ApiPass refuses")
        assertEquals(javaOrig, javaA.readText(), "Bad.java must NOT be mutated when ApiPass refuses")

        // Case B: ResourcesPass refusal must leave BuildPass & ApiPass files 100% untouched on disk!
        val resRefuseDir = root.resolve("res-refuse").createDirectories()
        val propsB = resRefuseDir.resolve("gradle.properties").apply { writeText(propsOrig) }
        val buildB = resRefuseDir.resolve("build.gradle").apply { writeText(buildOrig) }
        val packB = resRefuseDir.resolve("src/main/resources").createDirectories().resolve("pack.mcmeta")
        val badPackOrig = "{not valid json"
        packB.writeText(badPackOrig)
        val javaB = resRefuseDir.resolve("src/main/java/example").createDirectories().resolve("Good.java")
        val goodJavaOrig = """
            package example;
            import net.minecraft.world.entity.EntityTypes;
            public class Good { public Object c() { return EntityTypes.CREEPER; } }
        """.trimIndent() + "\n"
        javaB.writeText(goodJavaOrig)

        val pipeB = Pipeline(Neo262To2612RulePackProvider().create(ctx, PipelineOptions()), dryRun = false, migrationContext = ctx)
        val resB = pipeB.run(resRefuseDir)
        assertTrue(resB.totalErrors > 0, "Expected ResourcesPass refusal to record blocking error")
        assertEquals(propsOrig, propsB.readText(), "gradle.properties must NOT be mutated when ResourcesPass refuses")
        assertEquals(buildOrig, buildB.readText(), "build.gradle must NOT be mutated when ResourcesPass refuses")
        assertEquals(goodJavaOrig, javaB.readText(), "Good.java must NOT be mutated when ResourcesPass refuses")
        assertEquals(badPackOrig, packB.readText())

        // Case C: Clean pipeline across all 3 passes MUST flush all staged edits cleanly!
        val okDir = root.resolve("all-ok").createDirectories()
        val propsC = okDir.resolve("gradle.properties").apply { writeText(propsOrig) }
        val buildC = okDir.resolve("build.gradle").apply { writeText(buildOrig) }
        val packC = okDir.resolve("src/main/resources").createDirectories().resolve("pack.mcmeta").apply { writeText(packOrig) }
        val javaC = okDir.resolve("src/main/java/example").createDirectories().resolve("Good.java").apply { writeText(goodJavaOrig) }

        val pipeC = Pipeline(Neo262To2612RulePackProvider().create(ctx, PipelineOptions()), dryRun = false, migrationContext = ctx)
        val resC = pipeC.run(okDir)
        assertEquals(0, resC.totalErrors)
        assertTrue(propsC.readText().contains("minecraft_version=26.1.2"), propsC.readText())
        assertTrue(buildC.readText().contains("version '2.0.148'"), buildC.readText())
        assertTrue(javaC.readText().contains("EntityType.CREEPER"), javaC.readText())
        assertTrue(packC.readText().contains("84"), packC.readText())
    }

    @Test
    fun buildPassHandlesUserdevNeoVersionRangeAndTomlTrailingComments(@TempDir dir: Path) {
        dir.resolve("build.gradle").writeText("plugins { id 'net.neoforged.gradle.userdev' version '7.1.39' }\n")
        val props = dir.resolve("gradle.properties")
        props.writeText(
            """
            minecraft_version=26.2
            minecraft_version_range=[26.2,26.3)
            neo_version=[26.2,26.3)
            """.trimIndent() + "\n"
        )
        val toml = dir.resolve("src/main/resources/META-INF").createDirectories().resolve("neoforge.mods.toml")
        toml.writeText(
            """
            [[dependencies.uc]] #optional
                modId="neoforge" #mandatory
                type="required" #mandatory
                versionRange="[26.2,26.3)" #mandatory
            [[dependencies.uc]]
                modId="other_mod" #optional
                versionRange="[26.2,26.3)" #do not touch third-party mod ranges
            """.trimIndent() + "\n"
        )
        val res = Neo262To2612BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val propsOut = props.readText()
        assertTrue(propsOut.contains("neo_version=26.1.2.126"), propsOut)
        assertTrue(propsOut.contains("minecraft_version=26.1.2"), propsOut)
        val tomlOut = toml.readText()
        assertTrue(tomlOut.contains("versionRange=\"[26.1.2.126,)\" #mandatory"), tomlOut)
        assertTrue(tomlOut.contains("versionRange=\"[26.2,26.3)\" #do not touch third-party mod ranges"), tomlOut)
    }

    @Test
    fun apiPassBackportsParticleRenderTypeLiteralAndRefusesSideEffectsOrShorthand(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val okFile = pkg.resolve("LeafParticle.java")
        okFile.writeText(
            """
            package example;
            import net.minecraft.client.particle.ParticleRenderType;
            public class LeafParticle {
                public static final ParticleRenderType LEAF = new ParticleRenderType("LEAF_SHEET", "LS");
            }
            """.trimIndent() + "\n"
        )
        val unrelated = pkg.resolve("LocalParticle.java")
        val unrelatedSrc = """
            package example;
            public class LocalParticle {
                record ParticleRenderType(String a, String b) {}
                public static final ParticleRenderType X = new ParticleRenderType("A", "B");
            }
        """.trimIndent() + "\n"
        unrelated.writeText(unrelatedSrc)

        val okRes = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, okRes.errorCount, "Unexpected refusals: ${okRes.refusals}")
        assertTrue(okFile.readText().contains("new ParticleRenderType(\"LEAF_SHEET\")"), okFile.readText())
        assertEquals(unrelatedSrc, unrelated.readText())

        // Non-literal 2nd arg must refuse [EVALUATION_ORDER_UNSAFE]; shorthand() must refuse [MISSING_TARGET_SDK]
        val badFile = pkg.resolve("BadParticle.java")
        val badSrc = """
            package example;
            import net.minecraft.client.particle.ParticleRenderType;
            public class BadParticle {
                static String compute() { return "X"; }
                public String f(ParticleRenderType rt) {
                    ParticleRenderType x = new ParticleRenderType("A", compute());
                    return rt.shorthand();
                }
            }
        """.trimIndent() + "\n"
        badFile.writeText(badSrc)
        val badRes = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(badRes.refusals.any {
            it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_PARTICLE_RENDER_TYPE_SHORTHAND &&
                it.reason.contains("[EVALUATION_ORDER_UNSAFE]")
        }, "Expected EVALUATION_ORDER_UNSAFE refusal: ${badRes.refusals}")
        assertTrue(badRes.refusals.any {
            it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_PARTICLE_RENDER_TYPE_SHORTHAND &&
                it.reason.contains("[MISSING_TARGET_SDK]")
        }, "Expected MISSING_TARGET_SDK refusal: ${badRes.refusals}")
        assertEquals(badSrc, badFile.readText())
    }

    @Test
    fun apiPassBackportsGuiGraphicsExtractorEntityJomlReadOnlyArgsAndIgnoresUnrelatedReceivers(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val okFile = pkg.resolve("DeedScreen.java")
        okFile.writeText(
            """
            package example;
            import net.minecraft.client.gui.GuiGraphicsExtractor;
            import org.joml.Quaternionfc;
            import org.joml.Vector3fc;
            public class DeedScreen {
                private static final Vector3fc TRANS = null;
                private static final Quaternionfc ROT = null;
                public void draw(GuiGraphicsExtractor graphics, Object state) {
                    graphics.entity(state, 1.0f, TRANS, ROT, null, 0, 0, 10, 10);
                }
            }
            """.trimIndent() + "\n"
        )
        val unrelated = pkg.resolve("OtherGraphics.java")
        val unrelatedSrc = """
            package example;
            import org.joml.Vector3fc;
            public class OtherGraphics {
                interface GuiGraphicsExtractor { void entity(Object a, float b, Vector3fc c, Object d, Object e, int f, int g, int h, int i); }
                private static final Vector3fc TRANS = null;
                public void draw(GuiGraphicsExtractor graphics, Object state) {
                    graphics.entity(state, 1.0f, TRANS, null, null, 0, 0, 10, 10);
                }
            }
        """.trimIndent() + "\n"
        unrelated.writeText(unrelatedSrc)

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = okFile.readText()
        assertTrue(out.contains("import org.joml.Vector3f;"), out)
        assertTrue(out.contains("import org.joml.Quaternionf;"), out)
        assertTrue(out.contains("(TRANS == null ? null : new Vector3f(TRANS))"), out)
        assertTrue(out.contains("(ROT == null ? null : new Quaternionf(ROT))"), out)
        assertEquals(unrelatedSrc, unrelated.readText())
    }

    @Test
    fun apiPassRefusesParticleRenderTypeShorthandAcrossAllReceiverFormsAndIgnoresShadowed(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val f1 = pkg.resolve("ThisFieldShorthand.java")
        val s1 = """
            package example;
            import net.minecraft.client.particle.ParticleRenderType;
            public class ThisFieldShorthand {
                private final ParticleRenderType rt = ParticleRenderType.SINGLE_QUADS;
                public String f() { return this.rt.shorthand(); }
            }
        """.trimIndent() + "\n"
        f1.writeText(s1)

        val f2 = pkg.resolve("StaticAndChainedShorthand.java")
        val s2 = """
            package example;
            import net.minecraft.client.particle.ParticleRenderType;
            public class StaticAndChainedShorthand {
                private static final ParticleRenderType CUSTOM = ParticleRenderType.SINGLE_QUADS;
                public String a() { return StaticAndChainedShorthand.CUSTOM.shorthand(); }
                public String b() { return ParticleRenderType.SINGLE_QUADS.shorthand(); }
                public String c() { return new ParticleRenderType("X", "Y").shorthand(); }
                public String d(Object o) { return ((ParticleRenderType) o).shorthand(); }
            }
        """.trimIndent() + "\n"
        f2.writeText(s2)

        val shadowed = pkg.resolve("ShadowedPrt.java")
        val shadowedSrc = """
            package example;
            public class ShadowedPrt {
                record ParticleRenderType(String a, String b) { String shorthand() { return b; } }
                private final ParticleRenderType rt = new ParticleRenderType("A", "B");
                public String f() { return this.rt.shorthand() + new ParticleRenderType("C", "D").shorthand(); }
            }
        """.trimIndent() + "\n"
        shadowed.writeText(shadowedSrc)

        val res = Neo262To2612ApiPass(context()).apply(dir)
        val f1Refs = res.refusals.filter { it.file == f1 && it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_PARTICLE_RENDER_TYPE_SHORTHAND }
        val f2Refs = res.refusals.filter { it.file == f2 && it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_PARTICLE_RENDER_TYPE_SHORTHAND }
        assertEquals(1, f1Refs.size, "Expected 1 shorthand refusal on this.rt: ${res.refusals}")
        assertEquals(4, f2Refs.size, "Expected 4 shorthand refusals on static/const/chained/cast forms: ${res.refusals}")
        assertTrue(res.refusals.none { it.file == shadowed }, "Shadowed ParticleRenderType must not be refused: ${res.refusals}")
        assertEquals(s1, f1.readText())
        assertEquals(s2, f2.readText())
        assertEquals(shadowedSrc, shadowed.readText())
    }

    @Test
    fun apiPassRefuses262OnlyVanillaBlocksAndItemsFieldsAndIgnoresShadowedOwners(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val bad = pkg.resolve("Vanilla262Usage.java")
        val badSrc = """
            package example;
            import net.minecraft.world.level.block.*;
            import net.minecraft.world.item.Items;
            import static net.minecraft.world.item.Items.MUSIC_DISC_BOUNCE;
            public class Vanilla262Usage {
                public Object[] x() {
                    return new Object[] { Blocks.CINNABAR, Items.SULFUR, MUSIC_DISC_BOUNCE };
                }
            }
        """.trimIndent() + "\n"
        bad.writeText(badSrc)

        val ok = pkg.resolve("ShadowedVanilla.java")
        val okSrc = """
            package example;
            public class ShadowedVanilla {
                static class Blocks { static final String CINNABAR = "x"; }
                static class Items { static final String SULFUR = "y"; }
                public Object[] x() { return new Object[] { Blocks.CINNABAR, Items.SULFUR }; }
            }
        """.trimIndent() + "\n"
        ok.writeText(okSrc)

        val res = Neo262To2612ApiPass(context()).apply(dir)
        val badRefs = res.refusals.filter { it.file == bad && it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_VANILLA_262_CONTENT }
        assertEquals(3, badRefs.size, "Expected 3 vanilla 26.2 content refusals: ${res.refusals}")
        assertTrue(badRefs.all { it.reason.contains("[MISSING_TARGET_SDK]") })
        assertTrue(res.refusals.none { it.file == ok }, "Shadowed Blocks/Items must not be refused: ${res.refusals}")
        assertEquals(badSrc, bad.readText())
        assertEquals(okSrc, ok.readText())
    }

    @Test
    fun resourcesPassAndPipelineRefuse262OnlyVanillaDataIdsAtomicallyAndAllowOptionalTags(@TempDir root: Path) {
        // Case A: Recipe referencing 26.2-only minecraft:cinnabar must refuse [MISSING_TARGET_SDK] and abort all cross-pass disk writes!
        val badDir = root.resolve("bad-recipe").createDirectories()
        val props = badDir.resolve("gradle.properties")
        val propsOrig = "minecraft_version=26.2\nneo_version=26.2.0.95\n"
        props.writeText(propsOrig)
        val build = badDir.resolve("build.gradle")
        val buildOrig = "plugins { id 'net.neoforged.moddev' version '2.0.151' }\n"
        build.writeText(buildOrig)
        val java = badDir.resolve("src/main/java/example").createDirectories().resolve("Good.java")
        val javaOrig = "package example;\nimport net.minecraft.world.entity.EntityTypes;\npublic class Good { Object a = EntityTypes.CREEPER; }\n"
        java.writeText(javaOrig)
        val recipeDir = badDir.resolve("src/main/resources/data/uc/recipe").createDirectories()
        val badRecipe = recipeDir.resolve("compress_cinnabar.json")
        badRecipe.writeText("{\"type\":\"minecraft:crafting_shaped\",\"key\":{\"#\":\"minecraft:cinnabar\"},\"result\":{\"id\":\"uc:compressed_cinnabar\"}}\n")
        val reqTag = badDir.resolve("src/main/resources/data/uc/tags/item").createDirectories().resolve("req.json")
        reqTag.writeText("{\"replace\":false,\"values\":[\"minecraft:sulfur\"]}\n")

        val ctx = context()
        val pipe = Pipeline(Neo262To2612RulePackProvider().create(ctx, PipelineOptions()), dryRun = false, migrationContext = ctx)
        val badRes = pipe.run(badDir)
        val dataRefs = badRes.passResults.flatMap { it.refusals }.filter {
            it.ruleId == Neo262To2612ResourcesPass.RULE_REFUSE_VANILLA_262_DATA_CONTENT
        }
        assertEquals(2, dataRefs.size, "Expected 2 data content refusals (recipe + required tag): $dataRefs")
        assertTrue(dataRefs.all { it.reason.contains("[MISSING_TARGET_SDK]") })
        assertEquals(propsOrig, props.readText(), "gradle.properties must remain untouched on data-content refusal")
        assertEquals(buildOrig, build.readText(), "build.gradle must remain untouched on data-content refusal")
        assertEquals(javaOrig, java.readText(), "Good.java must remain untouched on data-content refusal")

        // Case B: Optional tag (required: false), custom namespace ID, 26.1.2 vanilla ID, and advancement prose must NOT be refused!
        val okDir = root.resolve("ok-data").createDirectories()
        val okTag = okDir.resolve("src/main/resources/data/mymod/tags/item").createDirectories().resolve("opt.json")
        okTag.writeText("{\"replace\":false,\"values\":[{\"id\":\"minecraft:cinnabar\",\"required\":false},\"mymod:cinnabar\",\"minecraft:cobblestone\"]}\n")
        val okAdv = okDir.resolve("src/main/resources/data/mymod/advancement").createDirectories().resolve("story.json")
        okAdv.writeText("{\"display\":{\"title\":\"minecraft:cinnabar\",\"description\":\"minecraft:sulfur\"}}\n")

        val okRes = Neo262To2612ResourcesPass(ctx).apply(okDir)
        assertEquals(0, okRes.errorCount, "Optional tag / custom ID / prose text must not be refused: ${okRes.refusals}")
    }

    @Test
    fun apiPassBackportsTextColorConstantsAndIgnoresShadowedTextColor(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val ok = pkg.resolve("TitleColor.java")
        ok.writeText(
            """
            package example;
            import net.minecraft.network.chat.TextColor;
            public class TitleColor {
                public TextColor red() { return TextColor.RED; }
                public TextColor fq() { return net.minecraft.network.chat.TextColor.GOLD; }
            }
            """.trimIndent() + "\n"
        )
        val shadowed = pkg.resolve("LocalTextColor.java")
        val shadowedSrc = """
            package example;
            public class LocalTextColor {
                enum TextColor { RED }
                public TextColor r() { return TextColor.RED; }
            }
        """.trimIndent() + "\n"
        shadowed.writeText(shadowedSrc)

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = ok.readText()
        assertTrue(out.contains("import net.minecraft.ChatFormatting;"), out)
        assertTrue(out.contains("TextColor.fromLegacyFormat(ChatFormatting.RED)"), out)
        assertTrue(out.contains("net.minecraft.network.chat.TextColor.fromLegacyFormat(ChatFormatting.GOLD)"), out)
        assertEquals(shadowedSrc, shadowed.readText())
    }

    @Test
    fun apiPassBackportsMutableComponentWithColorTextColorAndPreservesIntAndStyleOverloads(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val f = pkg.resolve("ColoredTitle.java")
        f.writeText(
            """
            package example;
            import net.minecraft.network.chat.Component;
            import net.minecraft.network.chat.MutableComponent;
            import net.minecraft.network.chat.Style;
            import net.minecraft.network.chat.TextColor;
            public class ColoredTitle {
                public MutableComponent a() {
                    return Component.translatable("k").withColor(TextColor.RED);
                }
                public MutableComponent b(MutableComponent c, TextColor tc) {
                    return c.withColor(tc);
                }
                public MutableComponent keepInt() {
                    return Component.literal("x").withColor(0xFF0000);
                }
                public Style keepStyle(Style s) {
                    return s.withColor(TextColor.GOLD);
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = f.readText()
        assertTrue(out.contains("Component.translatable(\"k\").withStyle(mpStyle -> mpStyle.withColor(TextColor.fromLegacyFormat(ChatFormatting.RED)))"), out)
        assertTrue(out.contains("c.withStyle(mpStyle -> mpStyle.withColor(tc))"), out)
        assertTrue(out.contains("Component.literal(\"x\").withColor(0xFF0000)"), out)
        assertTrue(out.contains("s.withColor(TextColor.fromLegacyFormat(ChatFormatting.GOLD))"), out)
    }

    @Test
    fun apiPassBackportsEntitySpawnRequestFalseAndRefusesIgnoreChecksTrueOrEscapingType(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val ok = pkg.resolve("SpawnNormal.java")
        ok.writeText(
            """
            package example;
            import net.minecraft.world.entity.EntitySpawnReason;
            import net.minecraft.world.entity.EntitySpawnRequest;
            import net.minecraft.world.entity.EntityType;
            public class SpawnNormal {
                public Object spawn(net.minecraft.world.level.storage.ValueInput nbt, net.minecraft.world.level.Level level) {
                    return EntityType.create(nbt, level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, false));
                }
            }
            """.trimIndent() + "\n"
        )
        val okRes = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, okRes.errorCount, "Unexpected refusals: ${okRes.refusals}")
        val okOut = ok.readText()
        assertTrue(okOut.contains("EntityType.create(nbt, level, EntitySpawnReason.COMMAND)"), okOut)
        assertFalse(okOut.contains("EntitySpawnRequest"), okOut)

        val bad = pkg.resolve("SpawnIgnoreChecks.java")
        val badSrc = """
            package example;
            import net.minecraft.world.entity.EntitySpawnReason;
            import net.minecraft.world.entity.EntitySpawnRequest;
            import net.minecraft.world.entity.EntityType;
            public class SpawnIgnoreChecks {
                public Object spawn(net.minecraft.world.level.storage.ValueInput nbt, net.minecraft.world.level.Level level) {
                    return EntityType.create(nbt, level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, true));
                }
            }
        """.trimIndent() + "\n"
        bad.writeText(badSrc)
        val badRes = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(
            badRes.refusals.any {
                it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_ENTITY_SPAWN_REQUEST &&
                    it.file == bad &&
                    it.reason.contains("[NON_LOSSLESS_FEATURE]")
            },
            "Expected NON_LOSSLESS_FEATURE refusal for ignoreChecks=true: ${badRes.refusals}",
        )
        assertEquals(badSrc, bad.readText())
    }

    @Test
    fun apiPassRefusesBindGroupLayoutsAnd262PictureInPictureRendererAndIgnoresShadowed(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val bgl = pkg.resolve("PipelineBgl.java")
        val bglSrc = """
            package example;
            import net.minecraft.client.renderer.BindGroupLayouts;
            public class PipelineBgl {
                public Object layout() { return BindGroupLayouts.DYNAMIC_TRANSFORMS; }
            }
        """.trimIndent() + "\n"
        bgl.writeText(bglSrc)

        val pip = pkg.resolve("MyPipRenderer.java")
        val pipSrc = """
            package example;
            import net.minecraft.client.gui.render.pip.PictureInPictureRenderer;
            public class MyPipRenderer extends PictureInPictureRenderer<Object> {
                protected void renderToTexture(Object state, Object poseStack, Object collector) {}
            }
        """.trimIndent() + "\n"
        pip.writeText(pipSrc)

        val shadowed = pkg.resolve("ShadowedPip.java")
        val shadowedSrc = """
            package example;
            public class ShadowedPip {
                static abstract class PictureInPictureRenderer<T> {}
                static class Sub extends PictureInPictureRenderer<Object> {
                    protected void renderToTexture(Object a, Object b, Object c) {}
                }
            }
        """.trimIndent() + "\n"
        shadowed.writeText(shadowedSrc)

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(
            res.refusals.any { it.file == bgl && it.ruleId == "neoforge-26.2-to-neoforge-26.1.2.refuse.bind-group-layout" },
            "Expected bind-group-layout refusal: ${res.refusals}",
        )
        assertTrue(
            res.refusals.any { it.file == pip && it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_PIP_RENDERER_SUBMIT_NODE },
            "Expected pip-renderer-submit-node refusal: ${res.refusals}",
        )
        assertTrue(res.refusals.none { it.file == shadowed }, "Shadowed PictureInPictureRenderer must not be refused: ${res.refusals}")
        assertEquals(bglSrc, bgl.readText())
        assertEquals(pipSrc, pip.readText())
        assertEquals(shadowedSrc, shadowed.readText())
    }

    @Test
    fun resourcesPassAllowsGradleTemplatedPackMcmetaAndRefusesMalformedJson(@TempDir root: Path) {
        val tmplDir = root.resolve("tmpl").createDirectories()
        val tmplPack = tmplDir.resolve("src/main/resources").createDirectories().resolve("pack.mcmeta")
        val tmplSrc = "{\n  \"pack\": {\n    \"description\": \"\${mod_id}\",\n    \"pack_format\": 84\n  }\n}\n"
        tmplPack.writeText(tmplSrc)
        val okRes = Neo262To2612ResourcesPass(context()).apply(tmplDir)
        assertEquals(0, okRes.errorCount, "A quoted description template does not obscure numeric bounds: ${okRes.refusals}")
        assertEquals(tmplSrc, tmplPack.readText())

        val badDir = root.resolve("bad").createDirectories()
        badDir.resolve("src/main/resources").createDirectories().resolve("pack.mcmeta").writeText("{not valid json")
        val badRes = Neo262To2612ResourcesPass(context()).apply(badDir)
        assertTrue(badRes.refusals.any { it.ruleId == Neo262To2612ResourcesPass.RULE_PACK_MCMETA_REFUSED })
    }

    @Test
    fun apiPassBackportsChunkAccessPostProcessingAndIgnoresUnrelatedReceivers(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val ok = pkg.resolve("Piece.java")
        ok.writeText(
            """
            package example;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.level.WorldGenLevel;
            import net.minecraft.world.level.chunk.ChunkAccess;
            public class Piece {
                public void mark(WorldGenLevel level, ChunkAccess chunk, BlockPos pos) {
                    level.getChunk(pos).markPosForPostProcessing(pos);
                    chunk.markPosForPostProcessing(pos);
                }
            }
            """.trimIndent() + "\n"
        )
        val unrelated = pkg.resolve("CustomChunk.java")
        val unrelatedSrc = """
            package example;
            public class CustomChunk {
                void markPosForPostProcessing(Object p) {}
                public void test(CustomChunk c, Object p) { c.markPosForPostProcessing(p); }
            }
        """.trimIndent() + "\n"
        unrelated.writeText(unrelatedSrc)

        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = ok.readText()
        assertTrue(out.contains("level.getChunk(pos).markPosForPostprocessing(pos);"), out)
        assertTrue(out.contains("chunk.markPosForPostprocessing(pos);"), out)
        assertEquals(unrelatedSrc, unrelated.readText())
    }

    @Test
    fun apiPassUnwrapsIntrinsicTagsProviderKeyHelpersAndDeferredHolderGetKey(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val f = pkg.resolve("MyTags.java")
        f.writeText(
            """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.data.PackOutput;
            import net.minecraft.resources.ResourceKey;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.Blocks;
            import net.neoforged.neoforge.common.data.BlockTagsProvider;
            import java.util.Map;
            import java.util.concurrent.CompletableFuture;
            public class MyTags extends BlockTagsProvider {
                public MyTags(PackOutput out, CompletableFuture<HolderLookup.Provider> lp) { super(out, lp, "ex"); }
                private static ResourceKey<Block> keyA(Block b) { return b.builtInRegistryHolder().key(); }
                private ResourceKey<Block> keyB(Block b) { return ResourceKey.create(Registries.BLOCK, BuiltInRegistries.BLOCK.getKey(b)); }
                private static ResourceKey<Block> keyC(Block b) { return BuiltInRegistries.BLOCK.getResourceKey(b).orElseThrow(); }
                @Override
                protected void addTags(HolderLookup.Provider provider) {
                    tag(null).add(keyA(Blocks.STONE)).add(keyB(Blocks.DIRT)).add(keyC(Blocks.OAK_LOG));
                    tag(null).add(ModBlocks.FOO.getKey());
                }
                public Object keepMapEntry(Map.Entry<String, Block> e) { return e.getKey(); }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = f.readText()
        assertTrue(out.contains(".add(Blocks.STONE).add(Blocks.DIRT).add(Blocks.OAK_LOG)"), out)
        assertTrue(out.contains("tag(null).add(ModBlocks.FOO.get())"), out)
        assertTrue(out.contains("return e.getKey();"), out)
    }

    @Test
    fun rendererLightMovesOnlyTheOwnerAndPreservesEvaluationOrder(@TempDir dir: Path) {
        val src = dir.resolve("src/main/java/example").createDirectories().resolve("View.java")
        val source = """
            package example;
            import net.minecraft.util.LightCoordsUtil;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            class View implements BlockEntityRenderer {
                static class LevelRenderer {}
                int draw(Bin be) {
                    int a = LightCoordsUtil.getLightCoords(be.getLevel(), be.getBlockPos().above());
                    int b = net.minecraft.util.LightCoordsUtil.getLightCoords(nextWorld(), nextPos());
                    return LightCoordsUtil.pack(a, b);
                }
            }
        """.trimIndent()
        src.writeText(source)
        val pass = Neo262To2612ApiPass(context())
        val preview = pass.analyze(dir)
        assertEquals(2, preview.changes.count { it.ruleId == Neo262To2612ApiPass.RULE_RENDER_LIGHT })
        assertEquals(source, src.readText())
        val result = pass.apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val out = src.readText()
        val target = "net.minecraft.client.renderer.LevelRenderer.getLightCoords"
        assertTrue(out.contains("$target(be.getLevel(), be.getBlockPos().above())"), out)
        assertTrue(out.contains("$target(nextWorld(), nextPos())"), out)
        assertTrue(out.contains("LightCoordsUtil.pack(a, b)"), out)
        assertEquals(0, pass.apply(dir).changes.size)
        assertEquals(out, src.readText())
    }

    @Test
    fun rendererLightLeavesCustomOwnersAndShadowedReceiversUntouched(@TempDir dir: Path) {
        val root = dir.resolve("src/main/java/example").createDirectories()
        val examples = listOf(
            "import demo.LightCoordsUtil; class View { int read() { return LightCoordsUtil.getLightCoords(a,b); } }",
            "import net.minecraft.util.LightCoordsUtil; class View { int read(Custom LightCoordsUtil) { return LightCoordsUtil.getLightCoords(a,b); } }",
            "import net.minecraft.util.LightCoordsUtil; class View { static class LightCoordsUtil {} int read() { return LightCoordsUtil.getLightCoords(a,b); } }",
            "class View { int read(Custom net) { return net.minecraft.util.LightCoordsUtil.getLightCoords(a,b); } }",
        )
        examples.forEachIndexed { i, text -> root.resolve("Case$i.java").writeText(text) }
        val result = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertTrue(result.changes.isEmpty())
        examples.forEachIndexed { i, text -> assertEquals(text, root.resolve("Case$i.java").readText()) }
    }

    @Test
    fun rendererLightRefusesUnprovenSideAndUnsupportedOverloadAtomically(@TempDir dir: Path) {
        val src = dir.resolve("src/main/java/example").createDirectories().resolve("Read.java")
        val source = """
            package example;
            import net.minecraft.util.LightCoordsUtil;
            import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
            class Read implements BlockEntityRenderer {
                int safe() { return LightCoordsUtil.getLightCoords(level, pos); }
                int custom() { return LightCoordsUtil.getLightCoords(getter, level, state, pos); }
                static class Common {
                    int unsafe() { return LightCoordsUtil.getLightCoords(level, pos); }
                }
            }
        """.trimIndent()
        src.writeText(source)
        val pass = Neo262To2612ApiPass(context())
        val planned = pass.analyze(dir)
        assertEquals(1, planned.changes.count { it.ruleId == Neo262To2612ApiPass.RULE_RENDER_LIGHT })
        val result = pass.apply(dir)
        assertEquals(0, result.changeCount)
        assertEquals(planned.refusals, result.refusals)
        assertEquals(2, result.refusals.count { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_RENDER_LIGHT })
        assertEquals(source, src.readText())
    }

    @Test
    fun apiPassBackportsGameRendererGameRenderStateAndIgnoresShadowed(@TempDir dir: Path) {
        val pos = dir.resolve("src/main/java/example/RenderClient.java")
        pos.parent.createDirectories()
        pos.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.renderer.GameRenderer;
            public class RenderClient {
                private GameRenderer fieldRenderer;
                Object fromMc() { return Minecraft.getInstance().gameRenderer.gameRenderState(); }
                Object fromParam(GameRenderer gr) { return gr.gameRenderState(); }
                Object fromField() { return this.fieldRenderer.gameRenderState(); }
            }
            """.trimIndent() + "\n"
        )
        val neg = dir.resolve("src/main/java/example/CustomRender.java")
        neg.writeText(
            """
            package example;
            public class CustomRender {
                static class GameRenderer { Object gameRenderState() { return null; } }
                Object keep(GameRenderer gr) { return gr.gameRenderState(); }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        assertEquals(3, res.changes.count { it.ruleId == Neo262To2612ApiPass.RULE_GAME_RENDERER_STATE })
        val posOut = pos.readText()
        assertTrue(posOut.contains("Minecraft.getInstance().gameRenderer.getGameRenderState()"), posOut)
        assertTrue(posOut.contains("return gr.getGameRenderState();"), posOut)
        assertTrue(posOut.contains("return this.fieldRenderer.getGameRenderState();"), posOut)
        val negOut = neg.readText()
        assertTrue(negOut.contains("return gr.gameRenderState();"), negOut)
    }

    @Test
    fun apiPassChecksAccessorScopePerDeclaringType(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Scopes.java")
        for (importName in listOf("Accessor", "*")) {
            val source = """
                package example;
                import net.minecraft.client.renderer.LevelRenderer;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.gen.$importName;
                class Scopes {
                    @interface Accessor { String value(); }
                    @Mixin(LevelRenderer.class)
                    interface Local {
                        @Accessor("modelManager") Object untouched();
                        @org.spongepowered.asm.mixin.gen.Accessor("modelManager") Object fullyQualified();
                    }
                }
                @Mixin(LevelRenderer.class)
                interface Real {
                    @Accessor("modelManager") Object imported();
                }
            """.trimIndent() + "\n"
            file.writeText(source)
            val failures = Neo262To2612ApiPass(context()).apply(dir).refusals
            val expected = listOf("fullyQualified", "imported").map { name ->
                source.lines().indexOfFirst { it.contains("Object $name(") } + 1
            }
            assertEquals(expected, failures.map { it.line }.sorted(), failures.toString())
            assertTrue(failures.all { it.reason.contains("@Accessor") })
            assertEquals(source, file.readText())
        }
    }

    @Test
    fun apiPassPairedSdkReverseMixinVerifierCatchesMissingInvokerAndAccessorAndIgnoresShadowed(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val broken = pkg.resolve("BrokenLevelRendererAccessor.java")
        broken.writeText(
            """
            package example;
            import net.minecraft.client.renderer.LevelRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            import org.spongepowered.asm.mixin.gen.Invoker;
            @Mixin(LevelRenderer.class)
            public interface BrokenLevelRendererAccessor {
                @Invoker("submitHitOutline")
                void renderOutline();
                @Invoker
                void callSubmitHitOutline();
                @Accessor("modelManager")
                Object getModelMgr();
                @Accessor
                Object getGameRenderer();
                @Accessor
                Object getENTITY_OUTLINE_CLEAR_COLOR();
            }
            """.trimIndent() + "\n"
        )
        val ok = pkg.resolve("ValidLevelRendererAccessor.java")
        ok.writeText(
            """
            package example;
            import net.minecraft.client.renderer.LevelRenderer;
            import net.minecraft.client.renderer.SubmitNodeStorage;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(LevelRenderer.class)
            public interface ValidLevelRendererAccessor {
                @Accessor("submitNodeStorage")
                SubmitNodeStorage getStorage();
                @Accessor
                SubmitNodeStorage getSubmitNodeStorage();
            }
            """.trimIndent() + "\n"
        )
        val shadowed = pkg.resolve("ShadowedGenAnnotations.java")
        shadowed.writeText(
            """
            package example;
            import net.minecraft.client.renderer.LevelRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            public class ShadowedGenAnnotations {
                @interface Invoker { String value() default ""; }
                @interface Accessor { String value() default ""; }
                @Mixin(LevelRenderer.class)
                public interface LocalOnly {
                    @Invoker("submitHitOutline")
                    void keepInvoker();
                    @Accessor("modelManager")
                    Object keepAccessor();
                }
            }
            """.trimIndent() + "\n"
        )

        val brokenDir = dir.resolve("broken-only")
        brokenDir.resolve("src/main/java/example").createDirectories()
        brokenDir.resolve("src/main/java/example/BrokenLevelRendererAccessor.java").writeText(broken.readText())
        val brokenRes = Neo262To2612ApiPass(context()).apply(brokenDir)
        assertEquals(5, brokenRes.refusals.size, "Expected 5 refusals (2 @Invoker + 3 @Accessor): ${brokenRes.refusals}")
        assertTrue(brokenRes.refusals.all { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET })

        val cleanDir = dir.resolve("clean-only")
        cleanDir.resolve("src/main/java/example").createDirectories()
        cleanDir.resolve("src/main/java/example/ValidLevelRendererAccessor.java").writeText(ok.readText())
        cleanDir.resolve("src/main/java/example/ShadowedGenAnnotations.java").writeText(shadowed.readText())
        val cleanRes = Neo262To2612ApiPass(context()).apply(cleanDir)
        assertEquals(0, cleanRes.errorCount, "Unexpected refusals on valid/shadowed @Invoker/@Accessor: ${cleanRes.refusals}")
    }

    @Test
    fun apiPassUnwrapsBuiltInRegistryHolderGetKeyAndLocalTagAppenderVarsAndPreservesLists(@TempDir dir: Path) {
        val f = dir.resolve("src/main/java/example/MyItemTags.java")
        f.parent.createDirectories()
        f.writeText(
            """
            package example;
            import net.minecraft.core.HolderLookup;
            import net.minecraft.data.PackOutput;
            import net.minecraft.world.level.block.Blocks;
            import net.neoforged.neoforge.common.data.ItemTagsProvider;
            import java.util.List;
            import java.util.Map;
            import java.util.concurrent.CompletableFuture;
            public class MyItemTags extends ItemTagsProvider {
                public MyItemTags(PackOutput out, CompletableFuture<HolderLookup.Provider> lp) { super(out, lp, "ex"); }
                @Override
                protected void addTags(HolderLookup.Provider provider) {
                    tag(null).add(Blocks.STONE.asItem().builtInRegistryHolder().getKey());
                    var custom = tag(null);
                    List<Object> plain = List.of();
                    custom.add(ModBlocks.FOO.getKey());
                    plain.add(entry.getKey());
                }
                Map.Entry<String, Object> entry;
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = f.readText()
        assertTrue(out.contains("tag(null).add(Blocks.STONE.asItem());"), out)
        assertFalse(out.contains("builtInRegistryHolder().get()"), out)
        assertTrue(out.contains("custom.add(ModBlocks.FOO.get());"), out)
        assertTrue(out.contains("plain.add(entry.getKey());"), out)
    }

    @Test
    fun apiPassRefusesVulkanBackendAndNativeLibrariesBootstrapAtomically(@TempDir dir: Path) {
        val f = dir.resolve("src/main/java/example/VulkanMod.java")
        f.parent.createDirectories()
        f.writeText(
            """
            package example;
            import com.mojang.blaze3d.platform.NativeLibrariesBootstrap;
            import com.mojang.blaze3d.vulkan.VulkanBackend;
            import org.lwjgl.vulkan.VK10;
            public class VulkanMod {
                Object a = NativeLibrariesBootstrap.class;
                Object b = VulkanBackend.class;
                int c = VK10.VK_SUCCESS;
            }
            """.trimIndent() + "\n"
        )
        val before = f.readText()
        val res = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(res.refusals.size >= 3, "Expected >=3 Vulkan backend refusals: ${res.refusals}")
        assertTrue(res.refusals.all { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_VULKAN_BACKEND })
        assertEquals(before, f.readText())
    }

    @Test
    fun spawnRequestRejectsShadowedImportAndObjectFactories(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Spawns.java")
        val request = "new EntitySpawnRequest(EntitySpawnReason.COMMAND, false)"
        val cases = listOf(
            "loadEntityRecursive(tag, level, $request, e -> e)",
            "factory.create(level, $request)",
            "factory.create(input, level, $request)",
            "EntityType.create(input, level, $request)",
            "net.minecraft.world.entity.EntityType.create(tag, level, $request)",
            "net.minecraft.world.entity.EntityType.create(input, unknown, $request)",
        )
        for (call in cases) {
            val source = """
                package example;
                import static net.minecraft.world.entity.EntityType.loadEntityRecursive;
                import net.minecraft.world.entity.EntityType;
                import net.minecraft.world.entity.EntityProcessor;
                import net.minecraft.world.entity.EntitySpawnRequest;
                import net.minecraft.world.entity.EntitySpawnReason;
                import net.minecraft.world.level.Level;
                import net.minecraft.world.level.storage.ValueInput;
                import net.minecraft.nbt.CompoundTag;
                class Factory {
                    Object create(Level level, Object request) { return request; }
                    Object create(ValueInput input, Level level, Object request) { return request; }
                }
                class Spawns {
                    Object loadEntityRecursive(CompoundTag tag, Level level, Object request, EntityProcessor processor) {
                        return request;
                    }
                    Object run(CompoundTag tag, ValueInput input, Level level, Factory factory, Factory EntityType, Object unknown) {
                        return $call;
                    }
                }
            """.trimIndent() + "\n"
            file.writeText(source)
            val result = Neo262To2612ApiPass(context()).apply(dir)
            assertTrue(result.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_ENTITY_SPAWN_REQUEST }, call)
            assertTrue(result.changes.none { it.ruleId == Neo262To2612ApiPass.RULE_ENTITY_SPAWN_REQUEST_UNWRAP }, call)
            assertEquals(source, file.readText(), call)
        }
    }

    @Test
    fun spawnRequestRequiresPairedEntityTypeDescriptors(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Spawn.java")
        val request = "new EntitySpawnRequest(EntitySpawnReason.COMMAND, false)"
        file.writeText("""
            package example;
            import static net.minecraft.world.entity.EntityType.loadEntityRecursive;
            import net.minecraft.world.entity.*;
            import net.minecraft.world.level.Level;
            import net.minecraft.world.level.storage.ValueInput;
            import net.minecraft.nbt.CompoundTag;
            class Spawn {
                void run(EntityType<?> type, Level level, ValueInput input, CompoundTag tag, EntityProcessor processor) {
                    type.create(level, $request);
                    EntityType.create(input, level, $request);
                    loadEntityRecursive(tag, level, $request, e -> e);
                    EntityType.loadEntityRecursive(input, level, $request, processor);
                }
            }
        """.trimIndent())
        val result = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        assertEquals(4, result.changes.count { it.ruleId == Neo262To2612ApiPass.RULE_ENTITY_SPAWN_REQUEST_UNWRAP })
        assertFalse("EntitySpawnRequest" in file.readText())
    }

    @Test
    fun collectionOwnersRespectParameterFieldAndLambdaShadows(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Collections.java")
        val source = """
            package example;
            import net.minecraft.world.level.block.Blocks;
            import net.minecraft.world.item.DyeColor;
            import java.util.function.Function;
            class Custom {
                Custom BED = this;
                Object pick(DyeColor c) { return c; }
                Object asList() { return this; }
            }
            class WithField {
                Custom Blocks;
                Object[] read(DyeColor c) { return new Object[]{Blocks.BED.pick(c), Blocks.BED.asList()}; }
            }
            class Collections {
                Object[] run(Custom Blocks, DyeColor c) { return new Object[]{Blocks.BED.pick(c), Blocks.BED.asList()}; }
                Function<Custom, Object[]> lambda(DyeColor c) {
                    return Blocks -> new Object[]{Blocks.BED.pick(c), Blocks.BED.asList()};
                }
                Object[] local(DyeColor c) {
                    var Blocks = new Custom();
                    return new Object[]{Blocks.BED.pick(c), Blocks.BED.asList()};
                }
                Object[] vanilla(DyeColor c) { return new Object[]{Blocks.BED.pick(c), Blocks.BED.asList()}; }
            }
        """.trimIndent() + "\n"
        file.writeText(source)
        val result = Neo262To2612ApiPass(context()).apply(dir)
        assertTrue(result.refusals.isEmpty(), result.refusals.toString())
        val out = file.readText()
        assertEquals(4, out.split("Blocks.BED.pick(c)").size - 1, out)
        assertEquals(4, out.split("Blocks.BED.asList()").size - 1, out)
        val vanilla = out.substringAfter("vanilla(DyeColor c)").replace(Regex("\\s+"), " ")
        assertTrue("case WHITE -> Blocks.WHITE_BED" in vanilla, out)
        assertTrue("java.util.List.of(Blocks.WHITE_BED" in vanilla, out)
    }

    @Test
    fun accessorConstantDoesNotInferFromGetter(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Fields.java")
        val source = """
            package example;
            import net.minecraft.client.renderer.LevelRenderer;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            interface Keys { String FIELD = "modelManager"; }
            @Mixin(LevelRenderer.class)
            interface Fields {
                @Accessor(Keys.FIELD) Object getOther();
                @Accessor(value = Keys.FIELD) Object getAnother();
                @Accessor Object getSubmitNodeStorage();
                @Accessor("") Object getModelManager();
            }
        """.trimIndent() + "\n"
        file.writeText(source)
        val failures = Neo262To2612ApiPass(context()).apply(dir).refusals
        assertEquals(3, failures.size, failures.toString())
        assertTrue(failures.all { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET })
        assertEquals(2, failures.count { it.reason.contains("non-literal @Accessor") && "Keys.FIELD" in it.reason })
        assertEquals(1, failures.count { "target field 'modelManager'" in it.reason })
        assertEquals(source, file.readText())
    }

    @Test
    fun invokerChecksExplicitWildcardAndNestedDescriptors(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Invokers.java")
        for ((camera, keyImport, key) in listOf(
            Triple("CameraRenderState", "InputConstants.Key", "Key"),
            Triple("*", "InputConstants", "InputConstants.Key"),
            Triple("*", "InputConstants.*", "Key"),
            Triple("*", "*", "com.mojang.blaze3d.platform.InputConstants.Key"),
        )) {
            val source = """
                package example;
                import net.minecraft.client.*;
                import net.minecraft.client.renderer.LevelRenderer;
                import net.minecraft.client.renderer.state.level.$camera;
                import com.mojang.blaze3d.platform.$keyImport;
                import org.spongepowered.asm.mixin.Mixin;
                import org.spongepowered.asm.mixin.gen.Invoker;
                @Mixin(LevelRenderer.class)
                interface Invokers {
                    @Invoker("compileSections") void compile(CameraRenderState state);
                    @Invoker("compileSections") void unknown(Unknown state);
                    @Invoker("compileSections") void valid(Camera camera);
                }
                @Mixin(KeyMapping.class)
                interface Keys {
                    @Invoker("matches") boolean matchesKey($key key);
                }
            """.trimIndent() + "\n"
            file.writeText(source)
            val failures = Neo262To2612ApiPass(context()).apply(dir).refusals
            assertEquals(3, failures.size, failures.toString())
            assertTrue(failures.all { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET })
            assertTrue(failures.any { "target descriptor 'compileSections(Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V'" in it.reason })
            assertTrue(failures.any { "target descriptor 'matches(Lcom/mojang/blaze3d/platform/InputConstants\$Key;)Z'" in it.reason })
            assertTrue(failures.any { "unresolved signature" in it.reason && "compileSections" in it.reason })
            assertEquals(source, file.readText())
        }
    }

    @Test
    fun enumOutlineRendererVetoPreservesWholeTree(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Outline.java")
        val peer = pkg.resolve("Peer.java")
        val source = """
            package example;
            import net.neoforged.neoforge.client.CustomBlockOutlineRenderer;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.SubmitNodeCollector;
            import net.minecraft.client.renderer.state.level.BlockOutlineRenderState;
            import net.minecraft.client.renderer.state.level.LevelRenderState;
            enum Outline implements CustomBlockOutlineRenderer {
                INSTANCE;
                public boolean render(BlockOutlineRenderState outline, SubmitNodeCollector collector,
                                      PoseStack pose, LevelRenderState level) { return false; }
            }
        """.trimIndent() + "\n"
        val peerSource = "package example; import net.minecraft.world.entity.monster.cubemob.Slime; class Peer { Slime s; }\n"
        file.writeText(source)
        peer.writeText(peerSource)
        val failures = Neo262To2612ApiPass(context()).apply(dir).refusals
        assertEquals(Neo262To2612ApiPass.RULE_REFUSE_CUSTOM_BLOCK_OUTLINE_RENDERER, failures.single().ruleId)
        assertEquals(file, failures.single().file)
        assertEquals(source, file.readText())
        assertEquals(peerSource, peer.readText())
    }

    @Test
    fun apiPassRefusesCustomBlockOutlineRendererAcrossAllFormsAndIgnoresShadowed(@TempDir dir: Path) {
        val posDir = dir.resolve("pos")
        val pos = posDir.resolve("src/main/java/example/OutlineMod.java")
        pos.parent.createDirectories()
        val before = """
            package example;
            import net.neoforged.neoforge.client.CustomBlockOutlineRenderer;
            public class OutlineMod {
                static class Impl implements CustomBlockOutlineRenderer {}
                interface Sub extends CustomBlockOutlineRenderer {}
                record RecImpl() implements CustomBlockOutlineRenderer {}
                Object anon = new CustomBlockOutlineRenderer() {};
            }
            """.trimIndent() + "\n"
        pos.writeText(before)
        val posRes = Neo262To2612ApiPass(context()).apply(posDir)
        assertEquals(4, posRes.refusals.size, "Expected 4 refusals: ${posRes.refusals}")
        assertTrue(posRes.refusals.all { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_CUSTOM_BLOCK_OUTLINE_RENDERER })
        assertEquals(before, pos.readText())

        val negDir = dir.resolve("neg")
        val neg = negDir.resolve("src/main/java/example/LocalOutline.java")
        neg.parent.createDirectories()
        neg.writeText(
            """
            package example;
            public class LocalOutline {
                interface CustomBlockOutlineRenderer {}
                static class LocalImpl implements CustomBlockOutlineRenderer {}
            }
            """.trimIndent() + "\n"
        )
        val negRes = Neo262To2612ApiPass(context()).apply(negDir)
        assertEquals(0, negRes.errorCount, "Unexpected refusals on shadowed interface: ${negRes.refusals}")
    }

    @Test
    fun apiPassBackportsLoadEntityRecursiveEntitySpawnRequestAndRefusesIgnoreChecksTrue(@TempDir dir: Path) {
        val posDir = dir.resolve("pos")
        val pos = posDir.resolve("src/main/java/example/LoadSpawn.java")
        pos.parent.createDirectories()
        pos.writeText(
            """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EntitySpawnReason;
            import net.minecraft.world.entity.EntitySpawnRequest;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.level.Level;
            public class LoadSpawn {
                public Entity load(CompoundTag tag, Level level) {
                    return EntityType.loadEntityRecursive(tag, level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, false), e -> e);
                }
            }
            """.trimIndent() + "\n"
        )
        val posRes = Neo262To2612ApiPass(context()).apply(posDir)
        assertEquals(0, posRes.errorCount, "Unexpected refusals: ${posRes.refusals}")
        val out = pos.readText()
        assertFalse(out.contains("EntitySpawnRequest"), out)
        assertTrue(out.contains("EntityType.loadEntityRecursive(tag, level, EntitySpawnReason.COMMAND, e -> e)"), out)

        val negDir = dir.resolve("neg")
        val neg = negDir.resolve("src/main/java/example/LoadSpawnIgnore.java")
        neg.parent.createDirectories()
        val before = """
            package example;
            import net.minecraft.nbt.CompoundTag;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EntitySpawnReason;
            import net.minecraft.world.entity.EntitySpawnRequest;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.level.Level;
            public class LoadSpawnIgnore {
                public Entity load(CompoundTag tag, Level level) {
                    return EntityType.loadEntityRecursive(tag, level, new EntitySpawnRequest(EntitySpawnReason.COMMAND, true), e -> e);
                }
            }
            """.trimIndent() + "\n"
        neg.writeText(before)
        val negRes = Neo262To2612ApiPass(context()).apply(negDir)
        assertTrue(negRes.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_ENTITY_SPAWN_REQUEST })
        assertEquals(before, neg.readText())
    }

    @Test
    fun apiPassBackportsDynamicColorCollectionPickAndCollectionAsListForEach(@TempDir dir: Path) {
        val posDir = dir.resolve("pos")
        val pos = posDir.resolve("src/main/java/example/CollectionOps.java")
        pos.parent.createDirectories()
        pos.writeText(
            """
            package example;
            import java.util.List;
            import java.util.function.Consumer;
            import net.minecraft.world.item.DyeColor;
            import net.minecraft.world.item.Item;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.Blocks;
            public class CollectionOps {
                public Block pickBed(DyeColor color) {
                    return Blocks.BED.pick(color);
                }
                public List<Block> shulkers() {
                    return Blocks.DYED_SHULKER_BOX.asList();
                }
                public void visitCopper(Consumer<Block> c) {
                    Blocks.COPPER_BLOCK.forEach(c);
                }
                public List<Item> dyes() {
                    return Items.DYE.asList();
                }
            }
            """.trimIndent() + "\n"
        )
        val posRes = Neo262To2612ApiPass(context()).apply(posDir)
        assertEquals(0, posRes.errorCount, "Unexpected refusals: ${posRes.refusals}")
        val out = pos.readText()
        val flat = out.replace(Regex("\\s+"), " ")
        assertTrue(flat.contains("switch(color)") || flat.contains("switch (color)"), out)
        assertTrue(flat.contains("case WHITE -> Blocks.WHITE_BED;"), out)
        assertTrue(flat.contains("case BLACK -> Blocks.BLACK_BED;"), out)
        assertTrue(flat.contains("java.util.List.of(Blocks.WHITE_SHULKER_BOX, Blocks.ORANGE_SHULKER_BOX"), out)
        assertTrue(flat.contains("Blocks.BLACK_SHULKER_BOX)"), out)
        assertTrue(flat.contains("java.util.List.of(Blocks.COPPER_BLOCK, Blocks.EXPOSED_COPPER, Blocks.WEATHERED_COPPER, Blocks.OXIDIZED_COPPER, Blocks.WAXED_COPPER_BLOCK, Blocks.WAXED_EXPOSED_COPPER, Blocks.WAXED_WEATHERED_COPPER, Blocks.WAXED_OXIDIZED_COPPER).forEach(c)"), out)
        assertTrue(flat.contains("java.util.List.of(Items.WHITE_DYE, Items.ORANGE_DYE"), out)

        // Negative control: locally shadowed Blocks class must remain untouched!
        val negDir = dir.resolve("neg")
        val neg = negDir.resolve("src/main/java/example/ShadowedBlocks.java")
        neg.parent.createDirectories()
        val negBefore = """
            package example;
            public class ShadowedBlocks {
                static class Blocks {
                    static class Coll { Object pick(Object x) { return x; } Object asList() { return null; } }
                    static final Coll BED = new Coll();
                }
                public Object run(Object x) { return Blocks.BED.pick(x); }
            }
            """.trimIndent() + "\n"
        neg.writeText(negBefore)
        val negRes = Neo262To2612ApiPass(context()).apply(negDir)
        assertEquals(0, negRes.errorCount, "Unexpected refusals: ${negRes.refusals}")
        assertEquals(negBefore, neg.readText())
    }

    @Test
    fun apiPassRefuses262OnlyTagKeyFieldsAndIgnoresShadowedAnd2612Tags(@TempDir dir: Path) {
        val posDir = dir.resolve("pos")
        val pos = posDir.resolve("src/main/java/example/NewTags.java")
        pos.parent.createDirectories()
        val before = """
            package example;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.tags.EntityTypeTags;
            public class NewTags {
                Object a = BlockTags.SNOW_GOLEM_IMMUNE_TO;
                Object b = ItemTags.SULFUR_CUBE_FOOD;
                Object c = EntityTypeTags.NOT_AFFECTED_BY_GEYSERS;
            }
            """.trimIndent() + "\n"
        pos.writeText(before)
        val posRes = Neo262To2612ApiPass(context()).apply(posDir)
        assertEquals(3, posRes.refusals.size, "Expected 3 tag refusals: ${posRes.refusals}")
        assertTrue(posRes.refusals.all { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_VANILLA_262_CONTENT })
        assertEquals(before, pos.readText())

        // Negative control: surviving 26.1.2 tags & shadowed BlockTags must not be refused
        val negDir = dir.resolve("neg")
        val neg = negDir.resolve("src/main/java/example/SurvivingTags.java")
        neg.parent.createDirectories()
        neg.writeText(
            """
            package example;
            import net.minecraft.tags.BlockTags;
            public class SurvivingTags {
                Object a = BlockTags.LOGS;
            }
            """.trimIndent() + "\n"
        )
        val negRes = Neo262To2612ApiPass(context()).apply(negDir)
        assertEquals(0, negRes.errorCount, "Unexpected refusals on surviving 26.1.2 tags: ${negRes.refusals}")
    }

    @Test
    fun apiPassRefusesBlockItemIdMenuTabBarGameTestMockServerPlayerAndSubmitMovingBlock3Arg(@TempDir dir: Path) {
        val posDir = dir.resolve("pos")
        val pkg = posDir.resolve("src/main/java/example").createDirectories()

        val f1 = pkg.resolve("Refs.java")
        val s1 = """
            package example;
            import net.minecraft.references.BlockItemId;
            import net.minecraft.client.gui.components.tabs.MenuTabBar;
            public class Refs {
                BlockItemId id;
                MenuTabBar bar;
            }
            """.trimIndent() + "\n"
        f1.writeText(s1)

        val f2 = pkg.resolve("GameTestUse.java")
        val s2 = """
            package example;
            import net.minecraft.gametest.framework.GameTestHelper;
            import net.minecraft.world.level.GameType;
            public class GameTestUse {
                void run(GameTestHelper helper) { helper.makeMockServerPlayer(GameType.SURVIVAL); }
            }
            """.trimIndent() + "\n"
        f2.writeText(s2)

        val f3 = pkg.resolve("MovingBlockUse.java")
        val s3 = """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.SubmitNodeCollector;
            import net.minecraft.client.renderer.block.MovingBlockRenderState;
            public class MovingBlockUse {
                void run(SubmitNodeCollector collector, PoseStack stack, MovingBlockRenderState state, int outline) {
                    collector.submitMovingBlock(stack, state, outline);
                }
            }
            """.trimIndent() + "\n"
        f3.writeText(s3)

        val res = Neo262To2612ApiPass(context()).apply(posDir)
        assertTrue(res.refusals.any { it.ruleId == "neoforge-26.2-to-neoforge-26.1.2.refuse.block-item-id" && it.file == f1 })
        assertTrue(res.refusals.any { it.ruleId == "neoforge-26.2-to-neoforge-26.1.2.refuse.menu-tab-bar" && it.file == f1 })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_GAMETEST_MOCK_SERVER_PLAYER && it.file == f2 })
        assertTrue(res.refusals.any { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_SUBMIT_MOVING_BLOCK_OUTLINE && it.file == f3 })
        assertEquals(s1, f1.readText())
        assertEquals(s2, f2.readText())
        assertEquals(s3, f3.readText())

        // Negative control: 2-arg submitMovingBlock and shadowed helpers must not be refused
        val negDir = dir.resolve("neg")
        val neg = negDir.resolve("src/main/java/example/OkCalls.java")
        neg.parent.createDirectories()
        neg.writeText(
            """
            package example;
            import com.mojang.blaze3d.vertex.PoseStack;
            import net.minecraft.client.renderer.SubmitNodeCollector;
            import net.minecraft.client.renderer.block.MovingBlockRenderState;
            public class OkCalls {
                static class GameTestHelper { void makeMockServerPlayer(Object g) {} }
                void ok(SubmitNodeCollector collector, PoseStack stack, MovingBlockRenderState state, GameTestHelper h) {
                    collector.submitMovingBlock(stack, state);
                    h.makeMockServerPlayer(null);
                }
            }
            """.trimIndent() + "\n"
        )
        val negRes = Neo262To2612ApiPass(context()).apply(negDir)
        assertEquals(0, negRes.errorCount, "Unexpected refusals on 2-arg submitMovingBlock / shadowed GameTestHelper: ${negRes.refusals}")
    }

    @Test
    fun apiPassRefusesVillagerDataFinalizedAndIgnoresShadowedVillager(@TempDir dir: Path) {
        val posDir = dir.resolve("pos")
        val pos = posDir.resolve("src/main/java/example/CustomVillager.java")
        pos.parent.createDirectories()
        val before = """
            package example;
            import net.minecraft.world.entity.npc.villager.Villager;
            public class CustomVillager extends Villager {
                void init(Villager other) {
                    this.setVillagerDataFinalized(true);
                    other.getVillagerDataFinalized();
                }
            }
            """.trimIndent() + "\n"
        pos.writeText(before)
        val posRes = Neo262To2612ApiPass(context()).apply(posDir)
        assertEquals(2, posRes.refusals.size, "Expected 2 villager refusals: ${posRes.refusals}")
        assertTrue(posRes.refusals.all { it.ruleId == Neo262To2612ApiPass.RULE_REFUSE_VILLAGER_DATA_FINALIZED })
        assertEquals(before, pos.readText())

        val negDir = dir.resolve("neg")
        val neg = negDir.resolve("src/main/java/example/ShadowedVillager.java")
        neg.parent.createDirectories()
        neg.writeText(
            """
            package example;
            public class ShadowedVillager {
                static class Villager { void setVillagerDataFinalized(boolean b) {} }
                void ok(Villager v) { v.setVillagerDataFinalized(true); }
            }
            """.trimIndent() + "\n"
        )
        val negRes = Neo262To2612ApiPass(context()).apply(negDir)
        assertEquals(0, negRes.errorCount, "Unexpected refusals on shadowed Villager: ${negRes.refusals}")
    }
}
