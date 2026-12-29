package com.modporter.rules.neoforge2612to262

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

class Neo262ScaffoldTest {
    @Test
    fun mixinIndexIsMandatoryAndPinned() {
        assertTrue(Neo262ApiPass.loadMixinIndex().targets.isNotEmpty())
        val missing = assertFailsWith<IllegalArgumentException> { Neo262ApiPass.loadMixinIndex { null } }
        assertTrue(missing.message.orEmpty().contains("Missing /rules/neoforge2612to262/mixin-target-diff.json.gz"))
        assertFailsWith<IllegalArgumentException> { Neo262ApiPass.loadMixinIndex { byteArrayOf(0).inputStream() } }
    }

    @Test
    fun unchangedMixinOwnerStillChecksNestedTargets(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Hooks.java")
        val source = """
            package example;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.*;
            @Mixin(targets = "example.Unchanged")
            class Hooks {
                @Inject(method = "run", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;knockback(DDD)V"))
                void moved() {}
                @Inject(method = "run", at = @At(value = "INVOKE", target = Specs.TARGET))
                void dynamic() {}
                @Inject(method = "run", at = @At(value = "INVOKE", target = "not-a-descriptor"))
                void malformed() {}
            }
        """.trimIndent()
        file.writeText(source)
        val reasons = Neo262ApiPass(context()).apply(dir).refusals.map { it.reason }
        for (marker in listOf("knockback(DDD)V", "Specs.TARGET", "not-a-descriptor"))
            assertTrue(reasons.any { marker in it }, reasons.toString())
        assertEquals(source, file.readText())
    }

    @Test
    fun nestedBinaryAndSourceOwnersResolveThePinnedDescriptor(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Hooks.java")
        val owner = "com.mojang.blaze3d.opengl.DirectStateAccess"
        val binary = "$owner\$Core"
        val descriptor = "bindFrameBufferTextures(IIIII)V"
        val index = Neo262ApiPass.loadMixinIndex()
        assertTrue(descriptor in index.targets.getValue("$owner.Core").removedMethodDescs)
        assertFailsWith<IllegalArgumentException> {
            Neo262ApiPass.uniqueOwners(listOf(binary, "$owner.Core")) { it }
        }
        val source = """
            package example;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.*;
            import com.mojang.blaze3d.opengl.DirectStateAccess;
            @Mixin(targets = "example.Unchanged")
            class Hooks {
                @Inject(method = "run", at = @At(value = "INVOKE", target = "L${binary.replace('.', '/')};$descriptor"))
                void nested() {}
            }
            @Mixin(targets = "$binary")
            class Binary {
                @Inject(method = "$descriptor", at = @At("HEAD")) void hit() {}
            }
            @Mixin(DirectStateAccess.Core.class)
            class Literal {
                @Inject(method = "$descriptor", at = @At("HEAD")) void hit() {}
            }
        """.trimIndent()
        file.writeText(source)
        val refusals = Neo262ApiPass(context()).apply(dir).refusals
        assertEquals(3, refusals.count { descriptor in it.reason && "$owner.Core" in it.reason }, refusals.toString())
        assertEquals(source, file.readText())
    }

    @Test
    fun foreignAtAndInjectorAnnotationsDoNotOwnMixinTargets(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("AuditHooks.java")
        val source = """
            package example;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.*;
            import audit.At;
            @Mixin(targets = "example.Unchanged")
            class AuditHooks {
                @Audit(where = @example.At(target = "ordinary-label")) void first() {}
                @Audit(where = @At(target = "ordinary-label")) void second() {}
                @audit.Inject(method = Specs.NAME, at = @audit.At(target = Specs.TARGET)) void third() {}
            }
        """.trimIndent()
        file.writeText(source)
        val result = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(source, file.readText())
        file.writeText(source.replace("@example.At", "@org.spongepowered.asm.mixin.injection.At"))
        val refusals = Neo262ApiPass(context()).apply(dir).refusals
        assertTrue("ordinary-label" in refusals.single().reason)
    }

    @Test
    fun explicitStaticAnnotationImportsOverrideMixinWildcards(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Audit.java")
        dir.resolve("src/main/java/audit").createDirectories().resolve("Annotations.java").writeText("""
            package audit;
            public class Annotations {
                public @interface At { String target(); }
                public @interface Inject { String method(); }
            }
        """.trimIndent())
        val source = """
            package example;
            import static audit.Annotations.At;
            import static audit.Annotations.Inject;
            import org.spongepowered.asm.mixin.injection.*;
            import org.spongepowered.asm.mixin.Mixin;
            @Mixin(targets = "example.Unchanged")
            class Hooks {
                @Audit(where = @At(target = "ordinary-label")) void inspect() {}
                @Inject(method = Specs.NAME) void other() {}
            }
        """.trimIndent()
        file.writeText(source)
        val result = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(source, file.readText())
        file.writeText(source.replace("@At(", "@org.spongepowered.asm.mixin.injection.At("))
        assertTrue(Neo262ApiPass(context()).apply(dir).refusals.any { "ordinary-label" in it.reason })
    }

    @Test
    fun singleStaticValuesAndMethodsDoNotHideSpongeAt(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Hooks.java")
        val constants = dir.resolve("src/main/java/audit").createDirectories().resolve("Constants.java")
        val descriptor = "bindFrameBufferTextures(IIIII)V"
        val source = """
            package example;
            import static audit.Constants.At;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.*;
            @Mixin(targets = "example.Unchanged")
            class Hooks {
                @Inject(method = "run", at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/opengl/DirectStateAccess${'$'}Core;$descriptor"))
                void nested() {}
            }
        """.trimIndent()
        file.writeText(source)
        val pass = Neo262ApiPass(context())
        assertTrue("ownership for @At" in pass.apply(dir).refusals.single().reason)
        for (declaration in listOf(
            "class Constants { public static final int At = 1; }",
            "class Constants { public static int At() { return 1; } }",
            "interface Constants { int At = 1; }",
            "enum Constants { At }",
        )) {
            constants.writeText("package audit; public $declaration")
            val refusal = pass.apply(dir).refusals.single()
            assertEquals(Neo262ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET, refusal.ruleId)
            assertTrue(descriptor in refusal.reason && "DirectStateAccess.Core" in refusal.reason, refusal.reason)
            assertEquals(source, file.readText())
        }
        constants.writeText("package audit; public class Constants extends Unknown { public static int At; }")
        assertTrue("ownership for @At" in pass.apply(dir).refusals.single().reason)
    }

    @Test
    fun siblingAnnotationDoesNotHideSpongeAtButEnclosingAnnotationDoes(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Hooks.java")
        dir.resolve("src/main/java/audit").createDirectories().resolve("Constants.java")
            .writeText("package audit; public class Constants { public static final int At = 1; }")
        val descriptor = "bindFrameBufferTextures(IIIII)V"
        val source = """
            package example;
            import static audit.Constants.At;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.*;
            class Unrelated { @interface At {} }
            @Mixin(targets = "example.Unchanged")
            class Hooks {
                @Inject(method = "run", at = @At(value = "INVOKE",
                    target = "Lcom/mojang/blaze3d/opengl/DirectStateAccess${'$'}Core;$descriptor"))
                void nested() {}
            }
            class Outer {
                @Mixin(targets = "example.Unchanged")
                static class LocalHooks {
                    @Audit(where = @At(target = "local-only")) void inspect() {}
                }
                @interface Audit { At where(); }
                @interface At { String target(); }
            }
        """.trimIndent()
        file.writeText(source)
        val refusal = Neo262ApiPass(context()).apply(dir).refusals.single()
        assertEquals(Neo262ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET, refusal.ruleId)
        assertTrue(descriptor in refusal.reason && "DirectStateAccess.Core" in refusal.reason, refusal.reason)
        assertEquals(source, file.readText())
    }

    @Test
    fun nonconstantLoopGuardsLeaveTheMinecraftFieldVisible(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Loops.java")
        file.writeText("""
            package example;
            import net.minecraft.client.Minecraft;
            class Other { Object screen; }
            class Loops {
                Minecraft game;
                static final boolean flag = true;
                void inspect(Object value, boolean flag) {
                    if (!(value instanceof Other game)) while (flag) {}
                    Object result = game.screen;
                }
                void repeat(Object value, final boolean flag) {
                    if (value instanceof Other game) {} else do {} while (flag);
                    Object afterDo = game.screen;
                }
                void local(Object value) {
                    boolean flag = true;
                    if (!(value instanceof Other game)) for (; flag;) {}
                    Object afterFor = game.screen;
                }
                void constant(Object value) {
                    if (!(value instanceof Other game)) while (flag) {}
                    Object pattern = game.screen;
                }
            }
        """.trimIndent())
        val result = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = file.readText()
        for (name in listOf("result", "afterDo", "afterFor"))
            assertTrue("$name = game.gui.screen();" in output, output)
        assertTrue("pattern = game.screen;" in output, output)
    }

    @Test
    fun unresolvedLoopConstantRefusesReceiverInsteadOfSilentlySkippingIt(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Loops.java")
        val source = """
            package example;
            import net.minecraft.client.Minecraft;
            class Other { Object screen; }
            class Loops {
                Minecraft game;
                void inspect(Object value) {
                    if (!(value instanceof Other game)) while (Flags.ALWAYS) {}
                    Object result = game.screen;
                }
            }
        """.trimIndent()
        file.writeText(source)
        val refusal = Neo262ApiPass(context()).apply(dir).refusals.single()
        assertEquals(Neo262ApiPass.RULE_REFUSE_PATTERN_SCOPE, refusal.ruleId)
        assertTrue("game" in refusal.reason, refusal.reason)
        assertEquals(source, file.readText())
    }

    @Test
    fun nonCompletingGuardsCannotExposeTheMinecraftField(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Loops.java")
        file.writeText("""
            package example;
            import net.minecraft.client.Minecraft;
            class Other { Object screen; }
            class Loops {
                Minecraft game;
                static final boolean ALWAYS = true;
                void spin(Object value) {
                    if (!(value instanceof Other game)) { while (true) {} }
                    Object afterWhile = game.screen;
                }
                void repeat(Object value) {
                    if (value instanceof Other game) {} else do {} while (true);
                    Object afterDo = game.screen;
                }
                void nested(Object value) {
                    if (!(value instanceof Other game)) for (;;) { while (true) { break; } }
                    Object afterFor = game.screen;
                }
                void constant(Object value) {
                    if (!(value instanceof Other game)) while (ALWAYS) {}
                    Object uncertain = game.screen;
                }
                void exits(Object value) {
                    if (!(value instanceof Other game)) while (true) { break; }
                    Object afterBreak = game.screen;
                }
                void labeled(Object value) {
                    if (!(value instanceof Other game)) outer: do { break outer; } while (true);
                    Object afterLabel = game.screen;
                }
            }
        """.trimIndent())
        val result = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = file.readText()
        for (name in listOf("afterWhile", "afterDo", "afterFor", "uncertain"))
            assertTrue("$name = game.screen;" in output, output)
        for (name in listOf("afterBreak", "afterLabel"))
            assertTrue("$name = game.gui.screen();" in output, output)
    }

    @Test
    fun patternScopeFollowsBooleanEdgesAndGuardExits(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Flow.java")
        file.writeText("""
            package example;
            import net.minecraft.client.Minecraft;
            class Other { Object screen; }
            class Flow {
                Minecraft game;
                void inspect(Object candidate) {
                    Object before = game.screen;
                    if (candidate instanceof Other game) { Object inner = game.screen; }
                    else { Object alternative = game.screen; }
                    Object after = game.screen;
                    Object choice = candidate instanceof Other game ? game.screen : game.screen;
                    boolean shorted = !(candidate instanceof Other game) || game.screen != null;
                    if (!(candidate instanceof Other game)) return;
                    Object guarded = game.screen;
                }
                void branch(Object candidate) {
                    if (candidate instanceof Other game) { Object local = game.screen; } else return;
                    Object continued = game.screen;
                }
            }
        """.trimIndent())
        val result = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = file.readText()
        for (name in listOf("before", "alternative", "after")) assertTrue("$name = game.gui.screen()" in output, output)
        for (name in listOf("inner", "guarded", "continued")) assertTrue("$name = game.screen;" in output, output)
        assertTrue("? game.screen : game.gui.screen()" in output, output)
        assertTrue("|| game.screen != null" in output, output)
    }

    @Test
    fun patternBindingsInFieldAndInitializerHideTheMinecraftField(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Patterns.java")
        file.writeText("""
            package example;
            import net.minecraft.client.Minecraft;
            class Other { Object screen; }
            class Patterns {
                Minecraft game;
                Object candidate;
                boolean visible = candidate instanceof Other game && game.screen != null;
                { if (candidate instanceof Other game) { Object seen = game.screen; } }
                Object own = game.screen;
            }
        """.trimIndent())
        val result = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val output = file.readText()
        assertTrue("&& game.screen != null" in output, output)
        assertTrue("seen = game.screen;" in output, output)
        assertTrue("own = game.gui.screen()" in output, output)
    }

    @Test
    fun geodeUsesOnlyAnAssignedVisibleBlockGetter(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Geode.java")
        val make = "Object value = new GeodeBlockSettings(null, null, null, null, null, null, " +
            "BlockTags.FEATURES_CANNOT_REPLACE, BlockTags.GEODE_INVALID_BLOCKS);"
        val getter = "HolderGetter<Block> blocks = source();"
        fun source(body: String) = """
            package example;
            import net.minecraft.core.HolderGetter;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.world.level.levelgen.GeodeBlockSettings;
            abstract class Geode {
                abstract HolderGetter<Block> source();
                void make() { $body }
            }
        """.trimIndent()
        for (body in listOf(
            "$make $getter", "{ $getter } $make", "HolderGetter<Block> blocks; $make",
            "HolderGetter<OtherBlock> blocks = null; $make", "$getter HolderGetter<Block> other = source(); $make",
            "class Local { HolderGetter<Block> blocks = source(); } $make",
            "$getter blocks = source(); Runnable task = () -> { $make };",
            "$getter Runnable task = () -> { $make }; blocks = source();",
            "$getter (blocks) = source(); Runnable task = () -> { Runnable inner = () -> { $make }; };",
        )) {
            val input = source(body)
            file.writeText(input)
            val result = Neo262ApiPass(context()).apply(dir)
            assertTrue(result.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_GEODE_BLOCK_SETTINGS_TAG }, body)
            assertEquals(input, file.readText())
        }
        for (body in listOf(
            "$getter { $make }",
            "$getter Runnable task = () -> { $make };",
            "Runnable task = () -> { $getter blocks = source(); $make };",
            "{ $getter blocks = source(); } $getter Runnable task = () -> { $make };",
        )) {
            file.writeText(source(body))
            val result = Neo262ApiPass(context()).apply(dir)
            assertEquals(0, result.errorCount, result.refusals.toString())
            assertTrue("blocks.getOrThrow(BlockTags.FEATURES_CANNOT_REPLACE)" in file.readText(), body)
        }
    }

    @Test
    fun receiverUsesOnlyVisibleDeclarationsAndOwnFields(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Scopes.java")
        file.writeText("""
            package example;
            import net.minecraft.client.Minecraft;
            class Other { Object screen; }
            class Scopes {
                Other mc;
                Minecraft game;
                void run() {
                    { Minecraft mc = null; Object yes = mc.screen; }
                    { Object sibling = mc.screen; }
                    Object earlier = mc.screen;
                    Minecraft mc = null;
                    Object later = mc.screen;
                    java.util.function.Function<Other, Object> f = game -> game.screen;
                    java.util.function.Function<Other, Object> g = (Other game) -> game.screen;
                    { Other game = null; Object local = game.screen; Object field = this.game.screen; }
                }
                class Nested { Other game; Object nested = this.game.screen; }
            }
            class Peer { Minecraft mc; Object own = this.mc.screen; }
        """.trimIndent())
        val result = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val out = file.readText()
        for (expected in listOf("yes = mc.gui.screen()", "sibling = mc.screen;", "earlier = mc.screen;",
            "later = mc.gui.screen()", "local = game.screen;", "field = this.game.gui.screen()",
            "nested = this.game.screen;", "own = this.mc.gui.screen()")) assertTrue(expected in out, out)
        assertEquals(2, out.split("-> game.screen;").size - 1, out)
    }

    @Test
    fun blockChangedRefusesObservableFieldReads(@TempDir dir: Path) {
        val file = dir.resolve("src/main/java/example").createDirectories().resolve("Reads.java")
        for (value in listOf("nullable.level", "Reads.global", "observed", "this.observed")) {
            val source = """
                package example;
                import net.minecraft.client.Minecraft;
                class Reads {
                    Object level;
                    static Object global;
                    volatile Object observed;
                    void call(Reads nullable) {
                        Minecraft.getInstance().levelRenderer.blockChanged($value, null, null, null, 0);
                    }
                }
            """.trimIndent()
            file.writeText(source)
            val result = Neo262ApiPass(context()).apply(dir)
            assertTrue(result.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_BLOCK_CHANGED_SIDE_EFFECT }, value)
            assertEquals(source, file.readText())
        }
    }

    @Test
    fun dependencyTablesBindReorderedKeysAndPreserveSurroundingText(@TempDir dir: Path) {
        val file = dir.resolve("src/main/resources/META-INF").createDirectories().resolve("neoforge.mods.toml")
        dir.resolve("build.gradle").writeText("plugins { id 'java' }\n")
        val original = """
            [[mods]]
            modId = 'example'
            description = '''
            [[dependencies.example]]
            modId = 'minecraft'
            versionRange = '[26.1.2]'
            '''
            [[dependencies.example]] # fields in either order
            versionRange = '[26.1.1,)' # retain
            type = 'REQUIRED'
            modId = 'minecraft'
            [modproperties.example]
            versionRange = '[26.1.2]'
            [[dependencies.example]]
            "modId" = "neoforge"
            versionRange = "[26.1.2.21-beta,)"
            [[dependencies.example]]
            versionRange = '[26.1.2]'
            modId = 'elsewhere'
        """.trimIndent().replace("\n", "\r\n")
        file.writeText(original)
        val pass = Neo262BuildPass(context())
        val preview = pass.analyze(dir)
        assertEquals(Neo262BuildPass.RULE_MODS_TOML, preview.changes.single().ruleId)
        assertEquals(original, file.readText())
        val result = pass.apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        assertEquals(original.replace("[26.1.1,)", "[26.2]").replace("[26.1.2.21-beta,)", "[26.2.0.95,)"), file.readText())
        assertTrue(pass.apply(dir).changes.isEmpty())
    }

    @Test
    fun dependencyRangeRejectsMissingOwnershipConflictsAndExclusionsAtomically(@TempDir dir: Path) {
        val file = dir.resolve("src/main/templates/META-INF").createDirectories().resolve("neoforge.mods.toml")
        val props = dir.resolve("gradle.properties")
        val build = dir.resolve("build.gradle")
        props.writeText(developmentProperties)
        build.writeText(developmentDependencies)
        val required = "[[dependencies.example]]\nmodId = 'minecraft'\nversionRange = '[26.1.2]'\n"
        val pass = Neo262BuildPass(context())
        for (bad in listOf(
            required.replace("modId = 'minecraft'\n", ""),
            required + "modId = 'other'\n",
            required + "\"versionRange\" = '[26.2]'\n",
            required + "type = 'incompatible'\n",
            required.replace("[26.1.2]", "[26.1.2],[27]"),
            required.replace("[26.1.2]", "[26.1.1]"),
            required.replace("[26.1.2]", "[26.1.2,\${upper})"),
            required.replace("minecraft", "\${dependency}"),
        )) {
            file.writeText(bad)
            val refused = pass.apply(dir)
            assertEquals(Neo262DependencyRanges.REFUSAL, refused.refusals.single().ruleId, bad)
            assertEquals(bad, file.readText())
            assertEquals(developmentProperties, props.readText())
            assertEquals(developmentDependencies, build.readText())
        }
    }

    @Test
    fun dependencyRangesLeaveUnrelatedTablesVersionsAndTemplatesAlone(@TempDir dir: Path) {
        val file = dir.resolve("src/main/templates/META-INF").createDirectories().resolve("neoforge.mods.toml")
        dir.resolve("build.gradle").writeText("")
        val text = """
            [[mods]]
            modId = "minecraft"
            versionRange = "[26.1.2]"
            [[dependencies.example]]
            modId = "minecraft"
            versionRange = "[26.10,)"
            [[dependencies.example]]
            modId = "neoforge"
            versionRange = "${'$'}{neo_version_range}" # 26.1.2
        """.trimIndent()
        file.writeText(text)
        val result = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, result.errorCount)
        assertTrue(result.changes.isEmpty())
        assertEquals(text, file.readText())
    }

    private val developmentDependencies = """
        plugins {
            id 'net.neoforged.moddev' version '2.0.141'
        }
        configurations {
            runtimeClasspath.extendsFrom localRuntime
        }
        dependencies {
            compileOnly "mezz.jei:jei-${'$'}{jei_minecraft}-common-api:${'$'}{jei_version}"
            compileOnly "mezz.jei:jei-${'$'}{jei_minecraft}-neoforge-api:${'$'}{jei_version}"
            localRuntime "mezz.jei:jei-${'$'}{jei_minecraft}-neoforge:${'$'}{jei_version}"
        }
    """.trimIndent() + "\n"
    private val developmentProperties =
        "mc_version=26.1.2\r\njei_minecraft = 26.1.2\r\njei_version=29.5.0.26\r\n# jei_version=keep\r\n"

    @Test
    fun pairedDevelopmentCoordinatesPreserveScopesAndFormatting(@TempDir dir: Path) {
        val gradle = dir.resolve("build.gradle")
        val props = dir.resolve("gradle.properties")
        val pass = Neo262BuildPass(context())
        for (source in listOf("29.5.0.24", "29.5.0.26", "29.5.0.28", "29.6.2.31", "29.43.0.106", "29.47.0.110")) {
            val withConfig = source in setOf("29.43.0.106", "29.47.0.110")
            val script = developmentDependencies.lines().filterNot {
                source == "29.47.0.110" && "common-api" in it
            }.joinToString("\n").replace("dependencies {", "dependencies {\n    localRuntime \"org.example:other:1.0\"")
            val original = developmentProperties.replace("29.5.0.26", source)
            gradle.writeText(script)
            props.writeText(original)
            val preview = pass.analyze(dir)
            assertEquals(1, preview.changes.count { it.ruleId == Neo262JeiDependencies.RULE })
            assertEquals(original, props.readText())
            val result = pass.apply(dir)
            assertEquals(0, result.errorCount, result.refusals.toString())
            val target = if (withConfig) "30.48.0.244" else "30.7.0.41"
            assertEquals(original.replace("26.1.2", "26.2").replace(source, target), props.readText())
            assertEquals(script.replace("2.0.141", "2.0.151"), gradle.readText())
            val repeat = pass.apply(dir)
            assertEquals(0, repeat.errorCount)
            assertTrue(repeat.changes.isEmpty())
        }
    }

    @Test
    fun unrelatedDevelopmentCoordinatesAreUntouched(@TempDir dir: Path) {
        val props = dir.resolve("gradle.properties")
        val script = dir.resolve("build.gradle")
        script.writeText(developmentDependencies.replace("mezz.jei:", "org.example:"))
        props.writeText(developmentProperties)
        val result = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, result.errorCount)
        assertEquals(developmentProperties.replace("mc_version=26.1.2", "mc_version=26.2"), props.readText())
        assertTrue(result.changes.none { it.ruleId == Neo262JeiDependencies.RULE })
    }

    @Test
    fun ambiguousDevelopmentBindingsRefuseBeforeAnyBuildEdits(@TempDir dir: Path) {
        val props = dir.resolve("gradle.properties")
        val script = dir.resolve("build.gradle")
        val metadata = dir.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        metadata.parent.createDirectories()
        val literal = "[[dependencies.example]]\nmodId=\"minecraft\"\nversionRange=\"[26.1.2]\"\n"
        metadata.writeText(literal)
        fun rejected(build: String = developmentDependencies, values: String = developmentProperties) {
            script.writeText(build)
            props.writeText(values)
            val result = Neo262BuildPass(context()).apply(dir)
            assertEquals(Neo262JeiDependencies.REFUSAL, result.refusals.single().ruleId)
            assertEquals(values, props.readText())
            assertEquals(build, script.readText())
            assertEquals(literal, metadata.readText())
        }
        rejected(values = "")
        rejected(values = developmentProperties.replace("29.5.0.26", "29.+"))
        rejected(values = developmentProperties.replace("29.5.0.26", "29.5.0.99"))
        rejected(values = developmentProperties.replace("29.5.0.26", "30.7.0.41"))
        rejected(values = developmentProperties + "jei_version:29.5.0.26\n")
        rejected(values = developmentProperties + "jei\\_version=29.5.0.26\n")
        rejected(values = developmentProperties + "jei_minecraft=26.1.2\n")
        rejected(developmentDependencies.replace("localRuntime \"", "runtimeOnly \""))
        rejected(developmentDependencies.replace("compileOnly", "//compileOnly"))
        rejected(developmentDependencies.replace("dependencies {", "if (enabled) {\ndependencies {") + "}\n")
        rejected(developmentDependencies.replace("dependencies {", "if (enabled)\ndependencies {"))
        rejected(developmentDependencies.replace("dependencies {", "def example = /\ndependencies {") + "/\n")
        rejected(developmentDependencies.replace("dependencies {", "/*\ndependencies {") + "*/\n")
        rejected(developmentDependencies.replace("extendsFrom localRuntime", "extendsFrom other"))
        rejected(developmentDependencies + "ext.other = jei_version\n")
        rejected(developmentDependencies + "dependencies {\n    runtimeOnly \"mezz.jei:jei-26.2-neoforge:30.+\"\n}\n")
        dir.resolve("settings.gradle").writeText("ext.jei_version = '29.5.0.26'\n")
        rejected()
    }

    private fun context(): MigrationContext {
        val route = requireNotNull(MigrationRoutes.get("neoforge-26.1.2-to-neoforge-26.2"))
        return MigrationContext(
            route = route,
            source = PlatformProfiles.get(route.source),
            target = PlatformProfiles.get(route.target),
        )
    }

    @Test
    fun pairedCoreLibColorAndMinecraftFieldRead(@TempDir dir: Path) {
        dir.resolve("gradle.properties").writeText("corelib_version=2.1.12\nminecraft_version=26.1.2\n")
        val dep = "de.maxhenkel.corelib:corelib:\${corelib_version}+\${minecraft_version}"
        dir.resolve("build.gradle").writeText("dependencies {\n    shadow \"$dep:api\"\n    runtimeOnly \"$dep\"\n}\n")
        val file = dir.resolve("src/main/java/example/Render.java")
        file.parent.createDirectories()
        val source = """
            package example;
            import de.maxhenkel.corelib.FontColorUtils;
            import net.minecraft.ChatFormatting;
            import net.minecraft.client.Minecraft;
            class Render {
                private Minecraft mc;
                int color() {
                    if (mc.options.hideGui) return 0;
                    return FontColorUtils.getFontColor(ChatFormatting.BLACK);
                }
                int other(Fake FontColorUtils) { return FontColorUtils.getFontColor(ChatFormatting.RED); }
            }
        """.trimIndent() + "\n"
        val pass = Neo262ApiPass(context())
        file.writeText(source)
        val result = pass.apply(dir)
        assertEquals(0, result.errorCount, result.refusals.toString())
        val after = file.readText()
        assertTrue("mc.gui.hud.isHidden()" in after, after)
        assertTrue("FontColorUtils.getFontColor(net.minecraft.network.chat.TextColor.BLACK)" in after, after)
        assertTrue("FontColorUtils.getFontColor(ChatFormatting.RED)" in after, after)
        assertTrue(pass.apply(dir).refusals.isEmpty())
        val style = source.replace("Formatting.BLACK", "Formatting.BOLD")
        file.writeText(style)
        assertEquals(Neo262ApiPass.RULE_REFUSE_CORELIB_FONT_COLOR, pass.apply(dir).refusals.single().ruleId)
        assertEquals(style, file.readText())
        file.writeText(source)
        val props = dir.resolve("gradle.properties")
        val paired = props.readText()
        fun assertRefused() {
            assertEquals(Neo262ApiPass.RULE_REFUSE_CORELIB_FONT_COLOR, pass.apply(dir).refusals.single().ruleId)
            assertEquals(source, file.readText())
        }
        props.writeText(paired.replace("2.1.12", "2.0.0"))
        assertRefused()
        props.writeText(paired.replace("26.1.2", "26.0"))
        assertRefused()
        props.writeText("corelib_version=2.1.12\n")
        assertRefused()
        props.writeText(paired)
        val build = dir.resolve("build.gradle")
        val conflict = "runtimeOnly \"de.maxhenkel.corelib:corelib:2.2.0+26.2\""
        build.writeText(build.readText().replace("runtimeOnly", "$conflict\n    runtimeOnly"))
        assertRefused()
    }

    @Test
    fun providerRegistersExactRouteAndRejectsWrongEndpoints() {
        val provider = Neo262RulePackProvider()
        assertEquals("neoforge2612-neoforge262", provider.id)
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
    fun buildPassMigratesPropertiesScriptsAndLiteralToml(@TempDir dir: Path) {
        val tomlDir = dir.resolve("src/main/resources/META-INF").createDirectories()
        val templateDir = dir.resolve("src/main/templates/META-INF").createDirectories()
        dir.resolve("gradle.properties").writeText(
            """
            org.gradle.java.home=/opt/jdks/jdk25
            minecraft_version=26.1.2
            minecraft_version_range=[26.1.2]
            neo_version=26.1.2.126
            neo_version_range=[26.1.2.126,)
            mod_id=examplemod
            custom_version=26.1.2-custom
            """.trimIndent() + "\n"
        )
        dir.resolve("build.gradle").writeText(
            """
            plugins {
                id 'net.neoforged.moddev' version '2.0.148'
            }
            neoForge {
                version = '26.1.2.126'
            }
            """.trimIndent() + "\n"
        )
        tomlDir.resolve("neoforge.mods.toml").writeText(
            """
            [[dependencies.examplemod]]
                modId="neoforge"
                versionRange="[26.1.2.126,)"
            [[dependencies.examplemod]]
                modId="minecraft"
                versionRange="[26.1.2]"
            [[dependencies.examplemod]]
                modId="otherlib"
                versionRange="[26.1.2,)"
            """.trimIndent() + "\n"
        )
        templateDir.resolve("neoforge.mods.toml").writeText(
            """
            [[dependencies.${'$'}{mod_id}]]
                modId="minecraft"
                versionRange="${'$'}{minecraft_version_range}"
            """.trimIndent() + "\n"
        )

        val res = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)

        val props = dir.resolve("gradle.properties").readText()
        assertFalse(props.contains("org.gradle.java.home"))
        assertTrue(props.contains("minecraft_version=26.2"))
        assertTrue(props.contains("minecraft_version_range=[26.2]"))
        assertTrue(props.contains("neo_version=26.2.0.95"))
        assertTrue(props.contains("neo_version_range=[26.2.0.95,)"))
        assertTrue(props.contains("custom_version=26.1.2-custom"))

        val build = dir.resolve("build.gradle").readText()
        assertTrue(build.contains("id 'net.neoforged.moddev' version '2.0.151'"))
        assertTrue(build.contains("version = '26.2.0.95'"))

        dir.resolve("build.gradle").writeText("neoForge { version = '26.1.2.59-beta' }\n")
        val betaRes = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, betaRes.errorCount)
        assertTrue(dir.resolve("build.gradle").readText().contains("version = '26.2.0.95'"))

        val toml = tomlDir.resolve("neoforge.mods.toml").readText()
        assertTrue(toml.contains("versionRange=\"[26.2.0.95,)\""))
        assertTrue(toml.contains("versionRange=\"[26.2]\""))
        assertTrue(toml.contains("modId=\"otherlib\"\n    versionRange=\"[26.1.2,)\""))

        val templateToml = templateDir.resolve("neoforge.mods.toml").readText()
        assertTrue(templateToml.contains("versionRange=\"${'$'}{minecraft_version_range}\""))
    }

    @Test
    fun buildPassRefusesGradle8Wrapper(@TempDir dir: Path) {
        dir.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' version '2.0.148' }\n")
        dir.resolve("gradle/wrapper").createDirectories().resolve("gradle-wrapper.properties").writeText(
            "distributionUrl=https\\://services.gradle.org/distributions/gradle-8.14.4-bin.zip\n"
        )
        val res = Neo262BuildPass(context()).apply(dir)
        assertEquals(1, res.refusals.size)
        assertEquals(Neo262BuildPass.RULE_WRAPPER_REFUSED, res.refusals.single().ruleId)
    }

    @Test
    fun resourcesPassMigratesPackFormatsAndRefusesMalformedJson(@TempDir dir: Path) {
        val resDir = dir.resolve("src/main/resources").createDirectories()
        val pack = resDir.resolve("pack.mcmeta")
        pack.writeText(
            """
            {
              "pack": {
                "description": "Test",
                "min_format": [84, 0],
                "max_format": [101, 1]
              }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ResourcesPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val updated = pack.readText()
        assertTrue(updated.contains("88"))
        assertTrue(updated.contains("107"))

        pack.writeText("{not valid json")
        val bad = Neo262ResourcesPass(context()).apply(dir)
        assertEquals(1, bad.refusals.size)
        assertEquals(Neo262ResourcesPass.RULE_PACK_MCMETA_REFUSED, bad.refusals.single().ruleId)
    }

    @Test
    fun apiPassParsesJava25AndLeavesUnrelatedSymbolsUntouched(@TempDir dir: Path) {
        val src = dir.resolve("src/main/java/example").createDirectories().resolve("Sample.java")
        val original = """
            package example;
            public class Sample {
                public String label() { return "unchanged"; }
            }
        """.trimIndent() + "\n"
        src.writeText(original)
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        assertEquals(0, res.changeCount)
        assertEquals(original, src.readText())
    }

    @Test
    fun apiPassMigratesTypesRegistryFieldsBlockPosAndGuiWithNegativeControls(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val migrated = pkg.resolve("Migrated.java")
        migrated.writeText(
            """
            package example;
            import com.mojang.blaze3d.vertex.VertexFormat;
            import net.minecraft.advancements.criterion.ItemPredicate;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.monster.MagmaCube;
            import net.minecraft.world.level.block.entity.BlockEntityType;
            import net.minecraft.world.phys.Vec3;
            public class Migrated {
                static class MyBox { Vec3 getCenter() { return Vec3.ZERO; } }
                public Object types(MagmaCube cube, ItemPredicate pred, VertexFormat.Mode mode) {
                    Object a = EntityType.CREEPER;
                    Object b = BlockEntityType.CHEST;
                    Object c = VertexFormat.Mode.QUADS;
                    Object s = Minecraft.getInstance().screen;
                    Minecraft.getInstance().gui.setOverlayMessage(null, false);
                    return s;
                }
                public Vec3 center(BlockPos pos) {
                    return pos.getCenter();
                }
                public Vec3 bottom(BlockPos pos) {
                    return pos.getBottomCenter();
                }
                public Vec3 unrelated(MyBox pos) {
                    return pos.getCenter();
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = migrated.readText()
        assertTrue(out.contains("import net.minecraft.advancements.predicates.ItemPredicate;"), out)
        assertTrue(out.contains("import net.minecraft.world.entity.monster.cubemob.MagmaCube;"), out)
        assertTrue(out.contains("import net.minecraft.world.entity.EntityTypes;"), out)
        assertTrue(out.contains("import net.minecraft.world.level.block.entity.BlockEntityTypes;"), out)
        assertTrue(out.contains("import com.mojang.blaze3d.PrimitiveTopology;"), out)
        assertTrue(out.contains("EntityTypes.CREEPER"), out)
        assertTrue(out.contains("BlockEntityTypes.CHEST"), out)
        assertTrue(out.contains("PrimitiveTopology.QUADS"), out)
        assertTrue(out.contains("Minecraft.getInstance().gui.screen()"), out)
        assertTrue(out.contains("Minecraft.getInstance().gui.hud.setOverlayMessage(null, false)"), out)
        assertTrue(out.contains("Vec3.atCenterOf(pos)"), out)
        assertTrue(out.contains("Vec3.atBottomCenterOf(pos)"), out)
        // Negative control: shadowed local parameter `MyBox pos` MUST remain untouched!
        assertTrue(out.contains("public Vec3 unrelated(MyBox pos) {\n        return pos.getCenter();\n    }"), out)
    }

    @Test
    fun apiPassExplicitlyRefusesBreakingTypesWithoutLosslessMapping(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Breaking.java")
        val original = """
            package example;
            import com.mojang.blaze3d.textures.TextureFormat;
            import net.minecraft.util.Tuple;
            public class Breaking {
                public Tuple<String, TextureFormat> bad() { return null; }
            }
        """.trimIndent() + "\n"
        file.writeText(original)
        val res = Neo262ApiPass(context()).apply(dir)
        assertTrue(res.refusals.any { it.ruleId == "neo262-refuse-texture-format" }, "Missing texture format refusal")
        assertTrue(res.refusals.any { it.ruleId == "neo262-refuse-tuple" }, "Missing tuple refusal")
        // Refused files must NOT be silently rewritten!
        assertEquals(original, file.readText())
    }

    @Test
    fun apiPassHandlesJava25PatternInstanceOfWithScreenRewriteAndBlockPosZero(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("PatternScreen.java")
        file.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            import net.minecraft.world.phys.Vec3;
            public class PatternScreen {
                public boolean check(Minecraft mc) {
                    if (mc.screen instanceof String s) {
                        return !s.isEmpty();
                    }
                    return false;
                }
                public Vec3 originCenter() {
                    return BlockPos.ZERO.getCenter();
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = file.readText()
        assertTrue(out.contains("mc.gui.screen() instanceof String s"), out)
        assertTrue(out.contains("Vec3.atCenterOf(BlockPos.ZERO)"), out)
    }

    @Test
    fun buildPassMigratesModdevRepositoriesAndVersionCatalog(@TempDir dir: Path) {
        dir.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' }\n")
        dir.resolve("settings.gradle").writeText(
            """
            plugins {
                id 'net.neoforged.moddev.repositories' version '2.0.134'
            }
            """.trimIndent() + "\n"
        )
        dir.resolve("gradle").createDirectories().resolve("libs.versions.toml").writeText(
            """
            [versions]
            minecraft = "26.1.2"
            neoforge = "26.1.2.78"
            moddev = "2.0.141"
            other = "1.0.0"
            """.trimIndent() + "\n"
        )
        val res = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        assertTrue(dir.resolve("settings.gradle").readText().contains("version '2.0.151'"))
        val catalog = dir.resolve("gradle/libs.versions.toml").readText()
        assertTrue(catalog.contains("minecraft = \"26.2\""), catalog)
        assertTrue(catalog.contains("neoforge = \"26.2.0.95\""), catalog)
        assertTrue(catalog.contains("moddev = \"2.0.151\""), catalog)
        assertTrue(catalog.contains("other = \"1.0.0\""), catalog)
    }

    @Test
    fun resourcesPassMigratesAccessTransformerTypesAndDescriptors(@TempDir dir: Path) {
        val metaInf = dir.resolve("src/main/resources/META-INF").createDirectories()
        val at = metaInf.resolve("accesstransformer.cfg")
        at.writeText(
            """
            # Kiwi AT example
            public net.minecraft.advancements.criterion.BlockPredicate matchesComponents(Lnet/minecraft/world/level/block/entity/BlockEntity;Lnet/minecraft/advancements/criterion/DataComponentMatchers;)Z
            public net.minecraft.world.entity.monster.Slime setSize(IZ)V # keep comment
            public net.minecraft.world.level.Level myUnrelatedField
            """.trimIndent() + "\n"
        )
        val res = Neo262ResourcesPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val out = at.readText()
        assertTrue(
            out.contains(
                "public net.minecraft.advancements.predicates.BlockPredicate matchesComponents(" +
                    "Lnet/minecraft/world/level/block/entity/BlockEntity;" +
                    "Lnet/minecraft/advancements/predicates/DataComponentMatchers;)Z"
            ),
            out,
        )
        assertTrue(out.contains("public net.minecraft.world.entity.monster.cubemob.Slime setSize(IZ)V # keep comment"), out)
        assertTrue(out.contains("public net.minecraft.world.level.Level myUnrelatedField"), out)
    }

    @Test
    fun apiPassMigratesThisFieldBlockPosCollectionsGuiToHudAndMobEffectWithNegativeControls(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("AdvancedMigration.java")
        file.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.client.gui.Gui;
            import net.minecraft.core.BlockPos;
            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.effect.MobEffect;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.item.Items;
            import net.minecraft.world.level.block.Block;
            import net.minecraft.world.level.block.Blocks;
            import net.minecraft.world.phys.Vec3;
            public class AdvancedMigration extends MobEffect {
                static class Holder { Vec3 getBottomCenter() { return Vec3.ZERO; } }
                private BlockPos targetPos;
                private Holder otherHolder;
                public AdvancedMigration() { super(null, 0); }
                public Vec3 viaThis() { return this.targetPos.getBottomCenter(); }
                public Vec3 unrelatedThis() { return this.otherHolder.getBottomCenter(); }
                public Object collections() {
                    Block a = Blocks.RED_BED;
                    Block b = Blocks.COPPER_BLOCK;
                    Block c = Blocks.WAXED_EXPOSED_COPPER;
                    Object d = Items.LIGHT_BLUE_DYE;
                    Object e = Items.OXIDIZED_CUT_COPPER_STAIRS;
                    return new Object[] { a, b, c, d, e };
                }
                public void ui(Minecraft mc, Gui.HeartType heart) {
                    mc.setScreen(null);
                    mc.gui.getChat();
                    Object h = Gui.HeartType.NORMAL;
                }
                @Override
                public boolean isInstantenous() { return true; }
                @Override
                public void applyInstantenousEffect(ServerLevel l, Entity s, Entity i, LivingEntity t, int a, double h) {}
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = file.readText()
        assertTrue(out.contains("Vec3.atBottomCenterOf(this.targetPos)"), out)
        assertTrue(out.contains("this.otherHolder.getBottomCenter()"), out)
        assertTrue(out.contains("Blocks.BED.red()"), out)
        assertTrue(out.contains("Blocks.COPPER_BLOCK.weathering().unaffected()"), out)
        assertTrue(out.contains("Blocks.COPPER_BLOCK.waxed().exposed()"), out)
        assertTrue(out.contains("Items.DYE.lightBlue()"), out)
        assertTrue(out.contains("Items.CUT_COPPER_STAIRS.weathering().oxidized()"), out)
        assertTrue(out.contains("import net.minecraft.client.gui.Hud;"), out)
        assertTrue(out.contains("Hud.HeartType heart"), out)
        assertTrue(out.contains("Hud.HeartType.NORMAL"), out)
        assertTrue(out.contains("mc.gui.setScreen(null)"), out)
        assertTrue(out.contains("mc.gui.hud.getChat()"), out)
        assertTrue(out.contains("public boolean isInstantaneous()"), out)
        assertTrue(out.contains("public void applyInstantaneousEffect("), out)

        // Idempotency: re-running pass on already-migrated Blocks.COPPER_BLOCK.weathering().unaffected() must not double-wrap!
        val res2 = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res2.errorCount)
        assertEquals(0, res2.changeCount)
    }

    @Test
    fun apiPassMigratesFullyQualifiedStaticFieldAndMethodScopesOnMovedClasses(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("FqnScope.java")
        file.writeText(
            """
            package example;
            public class FqnScope {
                public Object trigger() {
                    return net.minecraft.advancements.CriteriaTriggers.SUMMONED_ENTITY;
                }
                public Object arg() {
                    return net.minecraft.commands.arguments.ColorArgument.color();
                }
                public Object unrelatedField() {
                    return com.example.CriteriaTriggers.CUSTOM;
                }
                public Object unrelatedCall() {
                    return com.example.ColorArgument.color();
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val out = file.readText()
        assertTrue(out.contains("net.minecraft.advancements.triggers.CriteriaTriggers.SUMMONED_ENTITY"), out)
        assertTrue(out.contains("net.minecraft.commands.arguments.TeamColorArgument.color()"), out)
        assertTrue(out.contains("com.example.CriteriaTriggers.CUSTOM"), out)
        assertTrue(out.contains("com.example.ColorArgument.color()"), out)
    }

    @Test
    fun buildPassMigratesDependencyRangePropertyVariants(@TempDir dir: Path) {
        dir.resolve("build.gradle").writeText("plugins { id 'net.neoforged.moddev' version '2.0.151' }\n")
        dir.resolve("gradle.properties").writeText(
            """
            minecraft_version=26.1.2
            minecraft_dependency=[26.1.2,26.2)
            neoforge_version=26.1.2.22-beta
            neoforge_dependency=[26.1.2.22-beta,)
            other_dependency=[26.1.2,)
            """.trimIndent() + "\n"
        )
        val res = Neo262BuildPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        val props = dir.resolve("gradle.properties").readText()
        assertTrue(props.contains("minecraft_version=26.2"), props)
        assertTrue(props.contains("minecraft_dependency=[26.2]"), props)
        assertTrue(props.contains("neoforge_version=26.2.0.95"), props)
        assertTrue(props.contains("neoforge_dependency=[26.2.0.95,)"), props)
        assertTrue(props.contains("other_dependency=[26.1.2,)"), props)
    }

    @Test
    fun apiPassMigratesBlockItemTagsToastPostSpawnProcessorHolderMobEffectAndRuinedPortalRecord(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Wave2Api.java")
        file.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.Holder;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.tags.ItemTags;
            import net.minecraft.world.effect.MobEffect;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.level.levelgen.structure.structures.RuinedPortalPiece;
            public class Wave2Api {
                private RuinedPortalPiece.Properties properties;
                public Object tags() {
                    return new Object[] { BlockTags.DIAMOND_ORES, BlockTags.SAPLINGS, ItemTags.DOORS, BlockTags.DIRT };
                }
                public Object toast(Minecraft mc) {
                    return mc.getToastManager();
                }
                public void spawn(Object frame) {
                    EntityType.createDefaultStackConfig(null, null, null).accept(frame);
                }
                public boolean instant(Holder<MobEffect> holder) {
                    return holder.value().isInstantenous();
                }
                public boolean portal() {
                    return this.properties.overgrown && this.properties.vines;
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = file.readText()
        assertTrue(out.contains("import net.minecraft.tags.BlockItemTags;"), out)
        assertTrue(out.contains("BlockItemTags.DIAMOND_ORES.block()"), out)
        assertTrue(out.contains("BlockItemTags.SAPLINGS.block()"), out)
        assertTrue(out.contains("BlockItemTags.DOORS.item()"), out)
        assertTrue(out.contains("BlockTags.DIRT"), out)
        assertTrue(out.contains("mc.gui.toastManager()"), out)
        assertTrue(out.contains("EntityType.createDefaultStackConfig(null, null, null).apply(frame)"), out)
        assertTrue(out.contains("holder.value().isInstantaneous()"), out)
        assertTrue(out.contains("this.properties.overgrown() && this.properties.vines()"), out)
    }

    @Test
    fun apiPassMigratesIntrinsicTagsProviderAddAndLeavesUnrelatedTagUntouched(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val tagsFile = pkg.resolve("MyTags.java")
        tagsFile.writeText(
            """
            package example;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.world.level.block.Blocks;
            import net.neoforged.neoforge.common.data.BlockTagsProvider;
            public class MyTags extends BlockTagsProvider {
                public void addTags() {
                    tag(BlockTags.MINEABLE_WITH_PICKAXE).add(Blocks.WHITE_WOOL, customBlock.get());
                    tag(BlockTags.MINEABLE_WITH_SHOVEL).addTag(BlockTags.DIRT).add(alreadyKey.getKey());
                }
            }
            """.trimIndent() + "\n"
        )
        val unrelated = pkg.resolve("NotTags.java")
        val unrelatedSrc = """
            package example;
            public class NotTags {
                public void run() { tag("x").add("literal"); }
            }
        """.trimIndent() + "\n"
        unrelated.writeText(unrelatedSrc)

        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = tagsFile.readText()
        assertTrue(out.contains("Blocks.WOOL.white().builtInRegistryHolder().key()"), out)
        assertTrue(out.contains("customBlock.get().builtInRegistryHolder().key()"), out)
        assertTrue(out.contains(".add(alreadyKey.getKey())"), out)
        assertEquals(unrelatedSrc, unrelated.readText())

        // Idempotent on second pass
        val res2 = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res2.errorCount)
        assertEquals(0, res2.changeCount)
    }

    @Test
    fun apiPassMigratesLevelRendererToExtractorAndRefusesSideEffectArgs(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val okFile = pkg.resolve("SyncPacket.java")
        okFile.writeText(
            """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            public class SyncPacket {
                public void handle(BlockPos pos) {
                    Minecraft.getInstance().levelRenderer.blockChanged(null, pos, null, null, 0);
                    Minecraft.getInstance().levelRenderer.setSectionDirty(0, 1, 2);
                    Object d = Minecraft.getInstance().levelRenderer.debugRenderer;
                }
            }
            """.trimIndent() + "\n"
        )
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = okFile.readText()
        assertTrue(out.contains("Minecraft.getInstance().levelExtractor.blockChanged(pos, 0)"), out)
        assertTrue(out.contains("Minecraft.getInstance().levelExtractor.setSectionDirty(0, 1, 2)"), out)
        assertTrue(out.contains("Minecraft.getInstance().levelExtractor.debugRenderer"), out)

        val badFile = pkg.resolve("SideEffectSync.java")
        val badSrc = """
            package example;
            import net.minecraft.client.Minecraft;
            import net.minecraft.core.BlockPos;
            public class SideEffectSync {
                public void handle(BlockPos pos) {
                    Minecraft.getInstance().levelRenderer.blockChanged(getLevel(), pos, null, null, 0);
                }
            }
        """.trimIndent() + "\n"
        badFile.writeText(badSrc)
        val badRes = Neo262ApiPass(context()).apply(dir)
        assertTrue(badRes.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_BLOCK_CHANGED_SIDE_EFFECT })
        assertTrue(badRes.refusals.any { it.reason.contains("[EVALUATION_ORDER_UNSAFE]") })
        assertEquals(badSrc, badFile.readText())
    }

    @Test
    fun apiPassDoesNotRenameMobEffectMethodsOnUnrelatedClass(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("UnrelatedEffect.java")
        val original = """
            package example;
            public class UnrelatedEffect {
                public boolean isInstantenous() { return false; }
            }
        """.trimIndent() + "\n"
        file.writeText(original)
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        assertEquals(0, res.changeCount)
        assertEquals(original, file.readText())
    }

    @Test
    fun apiPassIgnoresLocallyShadowedTypeName(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val file = pkg.resolve("Shadow.java")
        val original = """
            package example;
            import net.minecraft.world.entity.monster.Slime;
            public class Shadow {
                static class Slime {}
                public Slime make() { return new Slime(); }
            }
        """.trimIndent() + "\n"
        file.writeText(original)
        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount)
        assertEquals(0, res.changeCount)
        assertEquals(original, file.readText())
    }

    @Test
    fun apiPassMigratesInheritedScreenMinecraftBlendFactorModelCameraRenderTargetAndHideGuiRead(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val screenFile = pkg.resolve("MyDialogScreen.java")
        screenFile.writeText(
            """
            package example;
            import com.mojang.blaze3d.pipeline.BlendFunction;
            import com.mojang.blaze3d.platform.DestFactor;
            import com.mojang.blaze3d.platform.SourceFactor;
            import com.mojang.blaze3d.vertex.PoseStack;
            import com.mojang.blaze3d.vertex.VertexConsumer;
            import net.minecraft.client.gui.screens.Screen;
            import net.minecraft.client.model.Model;
            import net.minecraft.network.chat.Component;
            public class MyDialogScreen extends Screen {
                private Model<?> model;
                public MyDialogScreen() { super(Component.empty()); }
                public Object ui(PoseStack ps, VertexConsumer vc) {
                    this.minecraft.setScreen(null);
                    minecraft.gui.getChat();
                    boolean hidden = minecraft.options.hideGui;
                    Object cam = minecraft.gameRenderer.getMainCamera();
                    Object rt = minecraft.getMainRenderTarget();
                    model.renderToBuffer(ps, vc, 0, 0);
                    return new BlendFunction(SourceFactor.SRC_ALPHA, DestFactor.ONE_MINUS_SRC_ALPHA);
                }
            }
            """.trimIndent() + "\n"
        )
        // Negative controls: non-Screen class & shadowed minecraft & unrelated renderToBuffer/getMainCamera/hideGui
        val negFile = pkg.resolve("UnrelatedClient.java")
        val negSrc = """
            package example;
            public class UnrelatedClient {
                static class FakeApp {
                    FakeOpts options;
                    FakeGr gameRenderer;
                    void setScreen(Object o) {}
                    Object getMainRenderTarget() { return null; }
                }
                static class FakeOpts { boolean hideGui; }
                static class FakeGr { Object getMainCamera() { return null; } }
                static class FakeDrawer { void renderToBuffer(Object a, Object b, int c, int d) {} }
                public Object run(FakeApp minecraft, FakeDrawer drawer) {
                    minecraft.setScreen(null);
                    boolean h = minecraft.options.hideGui;
                    Object cam = minecraft.gameRenderer.getMainCamera();
                    Object rt = minecraft.getMainRenderTarget();
                    drawer.renderToBuffer(null, null, 0, 0);
                    return new Object[] { h, cam, rt };
                }
            }
        """.trimIndent() + "\n"
        negFile.writeText(negSrc)

        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val out = screenFile.readText()
        assertTrue(out.contains("this.minecraft.gui.setScreen(null);"), out)
        assertTrue(out.contains("minecraft.gui.hud.getChat();"), out)
        assertTrue(out.contains("boolean hidden = minecraft.gui.hud.isHidden();"), out)
        assertTrue(out.contains("minecraft.gameRenderer.mainCamera();"), out)
        assertTrue(out.contains("minecraft.mainRenderTarget();"), out)
        assertTrue(out.contains("model.renderToBuffer(ps, vc, 0, 0, -1);"), out)
        assertTrue(out.contains("new BlendFunction(BlendFactor.SRC_ALPHA, BlendFactor.ONE_MINUS_SRC_ALPHA)"), out)
        assertEquals(1, Regex("import com\\.mojang\\.blaze3d\\.platform\\.BlendFactor;").findAll(out).count(), out)
        assertFalse(out.contains("SourceFactor") || out.contains("DestFactor"), out)
        assertEquals(negSrc, negFile.readText())
    }

    @Test
    fun apiPassExplicitlyRefusesOptionsHideGuiWritesDetachedOptionsNametagDistanceAndEditBoxSetFilter(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()

        val hideWrite = pkg.resolve("HideWrite.java")
        val hideWriteSrc = """
            package example;
            import net.minecraft.client.Minecraft;
            public class HideWrite {
                public void hide(Minecraft mc) { mc.options.hideGui = true; }
            }
        """.trimIndent() + "\n"
        hideWrite.writeText(hideWriteSrc)

        val detachedOpts = pkg.resolve("DetachedOpts.java")
        val detachedOptsSrc = """
            package example;
            import net.minecraft.client.Options;
            public class DetachedOpts {
                public boolean check(Options opts) { return opts.hideGui; }
            }
        """.trimIndent() + "\n"
        detachedOpts.writeText(detachedOptsSrc)

        val nametag = pkg.resolve("NametagAttr.java")
        val nametagSrc = """
            package example;
            import net.neoforged.neoforge.common.NeoForgeMod;
            public class NametagAttr {
                public Object attr() { return NeoForgeMod.NAMETAG_DISTANCE; }
            }
        """.trimIndent() + "\n"
        nametag.writeText(nametagSrc)

        val editBox = pkg.resolve("FilterInput.java")
        val editBoxSrc = """
            package example;
            import net.minecraft.client.gui.components.EditBox;
            public class FilterInput {
                public void init(EditBox box) { box.setFilter(s -> !s.isEmpty()); }
            }
        """.trimIndent() + "\n"
        editBox.writeText(editBoxSrc)

        // Negative control: unrelated NeoForgeMod / setFilter MUST NOT trigger refusal
        val unrelated = pkg.resolve("SafeHelper.java")
        val unrelatedSrc = """
            package example;
            public class SafeHelper {
                static class NeoForgeMod { static final Object NAMETAG_DISTANCE = null; }
                static class MyList { void setFilter(Object fn) {} }
                public Object ok(MyList list) { list.setFilter(null); return NeoForgeMod.NAMETAG_DISTANCE; }
            }
        """.trimIndent() + "\n"
        unrelated.writeText(unrelatedSrc)

        val res = Neo262ApiPass(context()).apply(dir)
        assertTrue(res.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_OPTIONS_HIDE_GUI && it.file == hideWrite && it.reason.contains("[NON_LOSSLESS_FEATURE]") })
        assertTrue(res.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_OPTIONS_HIDE_GUI && it.file == detachedOpts && it.reason.contains("[NON_LOSSLESS_FEATURE]") })
        assertTrue(res.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_NEOFORGE_NAMETAG_DISTANCE && it.file == nametag && it.reason.contains("[NON_LOSSLESS_FEATURE]") })
        assertTrue(res.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_EDITBOX_SET_FILTER && it.file == editBox && it.reason.contains("[MISSING_TARGET_SDK]") })
        assertTrue(res.refusals.none { it.file == unrelated }, "Unrelated helper must not be refused: ${res.refusals}")
        // Refused files must remain unmodified
        assertEquals(hideWriteSrc, hideWrite.readText())
        assertEquals(detachedOptsSrc, detachedOpts.readText())
        assertEquals(nametagSrc, nametag.readText())
        assertEquals(editBoxSrc, editBox.readText())
        assertEquals(unrelatedSrc, unrelated.readText())
    }

    @Test
    fun apiPassExpandsRemovedCriterionWildcardMigratesI18nExistsAndRefusesTreeConfigBuilder5Arg(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val okFile = pkg.resolve("AdvAndI18n.java")
        okFile.writeText(
            """
            package example;
            import net.minecraft.advancements.criterion.*;
            import net.minecraft.client.resources.language.I18n;
            import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
            public class AdvAndI18n {
                public Object use(ItemPredicate pred) {
                    boolean has = I18n.exists("key.test");
                    Object t = ShotCrossbowTrigger.TriggerInstance.shotCrossbow(null, null);
                    Object sixArg = new TreeConfiguration.TreeConfigurationBuilder(null, null, null, null, null, null);
                    return new Object[] { pred, has, t, sixArg };
                }
            }
            """.trimIndent() + "\n"
        )
        val unrelatedFile = pkg.resolve("CustomWildcard.java")
        val unrelatedSrc = """
            package example;
            import com.example.criterion.*;
            public class CustomWildcard {
                static class I18n { static boolean exists(String k) { return true; } }
                static class TreeConfigurationBuilder { TreeConfigurationBuilder(Object a, Object b, Object c, Object d, Object e) {} }
                public Object run() {
                    return new Object[] { I18n.exists("x"), new TreeConfigurationBuilder(null, null, null, null, null) };
                }
            }
        """.trimIndent() + "\n"
        unrelatedFile.writeText(unrelatedSrc)

        val okRes = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, okRes.errorCount, "Unexpected refusals: ${okRes.refusals}")
        val out = okFile.readText()
        assertFalse(out.contains("net.minecraft.advancements.criterion.*"), out)
        assertTrue(out.contains("import net.minecraft.advancements.predicates.ItemPredicate;"), out)
        assertTrue(out.contains("import net.minecraft.advancements.triggers.ShotCrossbowTrigger;"), out)
        assertTrue(out.contains("import net.minecraft.locale.Language;"), out)
        assertTrue(out.contains("Language.getInstance().has(\"key.test\")"), out)
        assertEquals(unrelatedSrc, unrelatedFile.readText())

        // 5-arg TreeConfigurationBuilder must be explicitly refused
        val badTree = pkg.resolve("LegacyTree.java")
        val badTreeSrc = """
            package example;
            import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
            public class LegacyTree {
                public Object make() {
                    return new TreeConfiguration.TreeConfigurationBuilder(null, null, null, null, null);
                }
            }
        """.trimIndent() + "\n"
        badTree.writeText(badTreeSrc)
        val badRes = Neo262ApiPass(context()).apply(dir)
        assertTrue(badRes.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_TREE_CONFIG_BUILDER_5ARG && it.file == badTree && it.reason.contains("[NON_LOSSLESS_FEATURE]") })
        assertEquals(badTreeSrc, badTree.readText())
    }

    @Test
    fun apiPassPairedSdkMixinVerifierCatchesMovedSlimeShadowAndAllowsSurvivingTargets(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val brokenMixin = pkg.resolve("SlimeMixin.java")
        val brokenSrc = """
            package example;
            import net.minecraft.world.entity.monster.Slime;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Shadow;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(Slime.class)
            public abstract class SlimeMixin {
                @Shadow public abstract int getSize();
                @Inject(method = "isTiny()Z", at = @At("HEAD"))
                private void onTiny() {}
            }
        """.trimIndent() + "\n"
        brokenMixin.writeText(brokenSrc)

        val brokenAtMixin = pkg.resolve("KnockbackMixin.java")
        val brokenAtSrc = """
            package example;
            import net.minecraft.world.entity.player.Player;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            @Mixin(Player.class)
            public abstract class KnockbackMixin {
                @Inject(method = "attack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;knockback(DDD)V"))
                private void onKnockback() {}
            }
        """.trimIndent() + "\n"
        brokenAtMixin.writeText(brokenAtSrc)

        val validMixin = pkg.resolve("ValidSlimeMixin.java")
        validMixin.writeText(
            """
            package example;
            import net.minecraft.world.entity.monster.Slime;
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

        val res = Neo262ApiPass(context()).apply(dir)
        assertTrue(
            res.refusals.any {
                it.ruleId == Neo262ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET &&
                    it.file == brokenMixin &&
                    it.reason.contains("[MISSING_TARGET_SDK]") &&
                    it.reason.contains("getSize") &&
                    it.reason.contains("AbstractCubeMob")
            },
            "Expected SlimeMixin @Shadow getSize refusal, got: ${res.refusals}",
        )
        assertTrue(
            res.refusals.any {
                it.ruleId == Neo262ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET &&
                    it.file == brokenMixin &&
                    it.reason.contains("isTiny")
            },
            "Expected SlimeMixin @Inject isTiny refusal, got: ${res.refusals}",
        )
        assertTrue(
            res.refusals.any {
                it.ruleId == Neo262ApiPass.RULE_REFUSE_MIXIN_MISSING_TARGET &&
                    it.file == brokenAtMixin &&
                    it.reason.contains("knockback(DDD)V")
            },
            "Expected KnockbackMixin @At(target=...) descriptor refusal, got: ${res.refusals}",
        )
        assertTrue(res.refusals.none { it.file == validMixin }, "ValidSlimeMixin should not be refused: ${res.refusals}")
        assertEquals(brokenSrc, brokenMixin.readText())
        assertEquals(brokenAtSrc, brokenAtMixin.readText())
    }

    @Test
    fun apiPassMigratesGeodeBlockSettingsAndEntitySubPredicatesWithNegativeControls(@TempDir dir: Path) {
        val pkg = dir.resolve("src/main/java/example").createDirectories()
        val geodeFile = pkg.resolve("GeodeReg.java")
        geodeFile.writeText(
            """
            package example;
            import net.minecraft.data.worldgen.BootstrapContext;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.world.level.levelgen.GeodeBlockSettings;
            public class GeodeReg {
                public Object make(BootstrapContext<?> context) {
                    return new GeodeBlockSettings(null, null, null, null, null, null, BlockTags.FEATURES_CANNOT_REPLACE, BlockTags.GEODE_INVALID_BLOCKS);
                }
            }
            """.trimIndent() + "\n"
        )
        val espImpl = pkg.resolve("WetPredicate.java")
        espImpl.writeText(
            """
            package example;
            import com.mojang.serialization.MapCodec;
            import net.minecraft.advancements.criterion.EntitySubPredicate;
            public record WetPredicate() implements EntitySubPredicate {
                public static final MapCodec<WetPredicate> CODEC = MapCodec.unit(new WetPredicate());
                @Override
                public MapCodec<WetPredicate> codec() { return CODEC; }
            }
            """.trimIndent() + "\n"
        )
        val espReg = pkg.resolve("ModConditions.java")
        espReg.writeText(
            """
            package example;
            import com.mojang.serialization.MapCodec;
            import net.minecraft.advancements.criterion.EntitySubPredicate;
            import net.minecraft.core.registries.Registries;
            import net.minecraft.world.level.storage.loot.predicates.LootItemCondition;
            import net.neoforged.neoforge.registries.DeferredHolder;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public class ModConditions {
                public static final DeferredRegister<MapCodec<? extends LootItemCondition>> LOOT = DeferredRegister.create(Registries.LOOT_CONDITION_TYPE, "ex");
                public static final DeferredRegister<MapCodec<? extends EntitySubPredicate>> ESP = DeferredRegister.create(Registries.ENTITY_SUB_PREDICATE_TYPE, "ex");
                public static final DeferredHolder<MapCodec<? extends EntitySubPredicate>, MapCodec<WetPredicate>> WET = ESP.register("wet", () -> WetPredicate.CODEC);
            }
            """.trimIndent() + "\n"
        )

        val res = Neo262ApiPass(context()).apply(dir)
        assertEquals(0, res.errorCount, "Unexpected refusals: ${res.refusals}")
        val geodeOut = geodeFile.readText()
        assertTrue(geodeOut.contains("import net.minecraft.core.registries.Registries;"), geodeOut)
        assertTrue(geodeOut.contains("context.lookup(Registries.BLOCK).getOrThrow(BlockTags.FEATURES_CANNOT_REPLACE)"), geodeOut)
        assertTrue(geodeOut.contains("context.lookup(Registries.BLOCK).getOrThrow(BlockTags.GEODE_INVALID_BLOCKS)"), geodeOut)

        val implOut = espImpl.readText()
        assertTrue(implOut.contains("import net.minecraft.advancements.predicates.entity.EntitySubPredicate;"), implOut)
        assertFalse(implOut.contains("@Override"), implOut)

        val regOut = espReg.readText()
        assertTrue(regOut.contains("import com.mojang.serialization.Codec;"), regOut)
        assertTrue(regOut.contains("DeferredRegister<MapCodec<? extends LootItemCondition>> LOOT"), regOut)
        assertTrue(regOut.contains("DeferredRegister<Codec<? extends EntitySubPredicate>> ESP"), regOut)
        assertTrue(regOut.contains("DeferredHolder<Codec<? extends EntitySubPredicate>, Codec<WetPredicate>> WET"), regOut)
        assertTrue(regOut.contains("() -> WetPredicate.CODEC.codec()"), regOut)

        // Negative control: GeodeBlockSettings without BootstrapContext in scope MUST be refused
        val badGeode = pkg.resolve("NoCtxGeode.java")
        val badSrc = """
            package example;
            import net.minecraft.tags.BlockTags;
            import net.minecraft.world.level.levelgen.GeodeBlockSettings;
            public class NoCtxGeode {
                public Object make() {
                    return new GeodeBlockSettings(null, null, null, null, null, null, BlockTags.FEATURES_CANNOT_REPLACE, BlockTags.GEODE_INVALID_BLOCKS);
                }
            }
        """.trimIndent() + "\n"
        badGeode.writeText(badSrc)
        val badRes = Neo262ApiPass(context()).apply(dir)
        assertTrue(badRes.refusals.any { it.ruleId == Neo262ApiPass.RULE_REFUSE_GEODE_BLOCK_SETTINGS_TAG && it.file == badGeode })
        assertEquals(badSrc, badGeode.readText())
    }

    @Test
    fun resourcesPassRemovesValidLegacyGlmManifestRefusesReplaceAndFlagsTypeSpecificJson(@TempDir dir: Path) {
        val resRoot = dir.resolve("src/main/resources")
        val modGlmDir = resRoot.resolve("data/exmod/loot_modifiers").createDirectories()
        modGlmDir.resolve("bonus.json").writeText("{\"type\":\"neoforge:add_table\"}\n")
        val manifest = resRoot.resolve("data/neoforge/loot_modifiers").createDirectories().resolve("global_loot_modifiers.json")
        manifest.writeText("{\"entries\":[\"exmod:bonus\"]}\n")

        val okRes = Neo262ResourcesPass(context()).apply(dir)
        assertEquals(0, okRes.errorCount, "Unexpected refusals: ${okRes.refusals}")
        assertFalse(manifest.exists(), "Valid legacy GLM manifest should be removed")
        assertTrue(modGlmDir.resolve("bonus.json").exists(), "Actual modifier JSON must remain")

        // Replace=true manifest MUST be refused and preserved
        manifest.writeText("{\"replace\":true,\"entries\":[\"exmod:bonus\"]}\n")
        val badGlm = Neo262ResourcesPass(context()).apply(dir)
        assertTrue(badGlm.refusals.any { it.ruleId == Neo262ResourcesPass.RULE_REFUSE_LEGACY_GLM_MANIFEST })
        assertTrue(manifest.exists(), "Refused manifest must not be deleted")
        manifest.deleteIfExists()

        // Legacy EntityPredicate JSON with 'type_specific' MUST be refused
        val advFile = resRoot.resolve("data/exmod/advancement").createDirectories().resolve("wet.json")
        advFile.writeText("{\"criteria\":{\"wet\":{\"conditions\":{\"player\":{\"type_specific\":{\"type\":\"exmod:wet\"}}}}}}\n")
        val badAdv = Neo262ResourcesPass(context()).apply(dir)
        assertTrue(badAdv.refusals.any { it.ruleId == Neo262ResourcesPass.RULE_REFUSE_ENTITY_PREDICATE_TYPE_SPECIFIC_JSON && it.file == advFile })
    }
}
