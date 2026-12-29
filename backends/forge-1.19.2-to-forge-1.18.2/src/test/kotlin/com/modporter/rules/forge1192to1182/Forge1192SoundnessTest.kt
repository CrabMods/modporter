package com.modporter.rules.forge1192to1182

import com.github.javaparser.JavaParser
import com.modporter.core.pipeline.ProjectRefusal
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class Forge1192SoundnessTest {
    private val sdk = Forge1192BackportSdkContext()
    private val build = Forge1192ToForge1182GradleBuildPass(sdk)
    private fun rewrite(code: String) = run {
        val parsed = JavaParser().parse(code)
        assertTrue(parsed.isSuccessful, parsed.problems.toString())
        Forge1192ToForge1182TypedApiPass.rewriteUnit(Path.of("Example.java"), parsed.result.get(), sdk)
    }

    @Test fun overloadedApplicationConstructorsKeepEffectsAndSdkShapesNeedProof() {
        val application = """
            package demo;
            class ItemInHandLayer {
                ItemInHandLayer(Object a) {} ItemInHandLayer(Object a, Object b) {}
            }
            class AbstractSoundInstance {
                AbstractSoundInstance(Object a,Object b) {} AbstractSoundInstance(Object a,Object b,Object c) {}
            }
            class Example extends demo.AbstractSoundInstance {
                static Object recordRenderer() { return new Object(); }
                Example() { super(null, null, recordRenderer()); }
                Object layer = new demo.ItemInHandLayer(null, recordRenderer());
                Object sound = new demo.AbstractSoundInstance(null, null, recordRenderer());
                Object message = net.minecraft.network.chat.Component.literal("convert");
            }
        """.trimIndent()
        val result = rewrite(application)
        assertTrue(result.refusals.isEmpty())
        val code = assertNotNull(result.updatedSource)
        assertTrue("new demo.ItemInHandLayer(null, recordRenderer())" in code)
        assertTrue("new demo.AbstractSoundInstance(null, null, recordRenderer())" in code)
        assertTrue("super(null, null, recordRenderer())" in code)
        val sdkCases = listOf(
            "class X { Object o = new net.minecraft.client.renderer.entity.layers.ItemInHandLayer(p, renderer()); }",
            "class X { Object o = new net.minecraft.client.resources.sounds.AbstractSoundInstance(s, source, random()) {}; }",
            "class X extends net.minecraft.client.resources.sounds.AbstractTickableSoundInstance { X(){super(s, source, random());} }",
            "class X { Object o = new net.minecraft.commands.arguments.item.ItemInput(item.builtInRegistryHolder(), null); }")
        for (source in sdkCases) {
            val outcome = rewrite(source)
            assertNull(outcome.updatedSource)
            assertTrue(outcome.refusals.any { "constructor" in it.reason })
        }
    }

    @Test fun conditionalProvidersNeverSkipOrReorderArgumentEvaluation() {
        val pattern = """
            import net.minecraft.data.DataGenerator;
            class Example {
                int count;
                boolean enabled() { count++; return false; }
                Object createAndRegister() { count++; throw new RuntimeException(); }
                DataGenerator receiver() { count++; return null; }
                void run(DataGenerator gen) { CALL; }
            }
        """
        for (call in listOf("gen.addProvider(enabled(), createAndRegister())",
            "receiver().addProvider(enabled(), createAndRegister())", "gen.addProvider(false, createAndRegister())")) {
            val outcome = rewrite(pattern.replace("CALL", call))
            assertNull(outcome.updatedSource)
            assertTrue(outcome.refusals.any { "EVALUATION_ORDER_UNSAFE" in it.reason })
        }
        val ok = rewrite(pattern.replace("CALL", "gen.addProvider(true, createAndRegister())"))
        assertTrue("gen.addProvider(createAndRegister())" in assertNotNull(ok.updatedSource))
    }

    @Test fun explicitQuadLayersAndOverridesVetoTogether() {
        val result = rewrite("""
            import net.minecraft.client.resources.model.BakedModel;
            import net.minecraft.client.renderer.RenderType;
            class Example implements BakedModel {
                Object getQuads(Object s,Object side,Object r,Object d,RenderType rt) { return rt; }
                Object call(BakedModel model) { return model.getQuads(s, side, rng, data, nextLayer()); }
            }
        """)
        assertNull(result.updatedSource)
        assertEquals(2, result.refusals.count { "getQuads" in it.reason })
        val other = rewrite("class Example { void f(Example other) { other.getQuads(a,b,c,d,nextLayer()); } }")
        assertTrue(other.refusals.isEmpty() && other.changes.isEmpty())
    }

    @Test fun dependencyOwnershipIsTableLocalAndPreservesUnrelatedRanges() {
        val library = "[[dependencies.demo]]\nversionRange = '[1.19.2,2)' # untouched\nmodId='demo_lib'\n" +
            "[[dependencies.demo]]\nmodId='demo_lib'\nversionRange=\"[430,431)\"\n"
        val quoted = "description='''\n[[dependencies.demo]]\nmodId='forge'\nversionRange='[43,)'\n'''\n"
        val source = "loaderVersion=\"[43,)\"\n[[mods]]\nmodId='demo'\n" + quoted + library +
            "[[dependencies.demo]]\nversionRange = '[1.19.2,1.20)' # game\nmodId = 'minecraft'\n" +
            "[[dependencies.demo]]\nmodId='forge'\nversionRange=\"[43,44)\"\n"
        val out = build.rewriteModsToml(source)
        assertTrue(library in out && quoted in out)
        assertTrue("versionRange = '[1.18.2,1.19)' # game" in out)
        assertTrue("versionRange=\"[40,)\"" in out)
        assertEquals(out, Forge1192Metadata.process(out, "", migrate = false))
        for (bad in listOf("[430,431)", "(43.5.0,44)", "[44,43]")) {
            assertFailsWith<ProjectRefusal> { build.rewriteModsToml(source.replace("[43,44)", bad)) }
        }
        assertFailsWith<ProjectRefusal> { build.rewriteModsToml(source + "modId='demo_lib'\n") }
        assertFailsWith<ProjectRefusal> { Forge1192Metadata.process(out.replace("[40,)", "[41,)"), "", false) }
    }

    @Test fun loaderBoundsArePreciseAndRequireUniqueResolvedProperties() {
        fun check(range: String, props: String = "") =
            Forge1192Metadata.process("loaderVersion=\"$range\"\n", props, migrate = false)
        for (range in listOf("[40,)", "[40.3.0]", "[40.3,40.3.1)", "(40.2.99,40.3.0]", "(,40.3]")) check(range)
        val variable = "\$" + "{customLoader}"
        check(variable, "customLoader=[40.3.0,41)")
        for (range in listOf(variable, "[40.99,41)", "(40.3.0,41)", "[40,40.3)", "[40.3.1,)", "[40.3.0,40.3.0)")) {
            assertFailsWith<ProjectRefusal> { check(range) }
        }
        assertFailsWith<ProjectRefusal> { check(variable, "customLoader=[40,)\ncustomLoader=[41,)") }
    }

    @Test fun onlyProvenRootPublishingBlocksAreRetired() {
        val nested = "tasks.register('sample') {\n    uploadArchives {\n        version = '1.19.2-nested'\n    }\n}\n"
        val quoted = "def example = '''\nuploadArchives { println 'string' }\nversion = '1.19.2-x'\n'''\n"
        val root = "apply plugin: 'maven'\nuploadArchives { println 'retired' }\n"
        val result = build.rewriteBuildGradle(root + nested + quoted)
        assertTrue(nested in result && quoted in result)
        assertFalse("retired" in result)
        assertEquals("uploadArchives { custom() }", build.rewriteBuildGradle("uploadArchives { custom() }"))
        assertFailsWith<ProjectRefusal> { build.rewriteBuildGradle("uploadArchives {") }
    }

    @Test fun sharedGradleDslParserScopesSettingsSourcesAndCopyTasks(@org.junit.jupiter.api.io.TempDir temp: Path) {
        val project = java.nio.file.Files.createDirectories(temp.resolve("proj"))
        java.nio.file.Files.createDirectories(project.resolve("src/main/resources"))
        java.nio.file.Files.createDirectories(project.resolve("src/generated/resources"))
        java.nio.file.Files.writeString(
            project.resolve("settings.gradle"),
            """
            // include ':commented'
            def note = "include ':quoted'"
            include ':common', ':forge'
            """.trimIndent()
        )
        assertEquals(listOf(":common", ":forge"), Forge1192BackportJavaLayout.settingsSubprojects(project))

        java.nio.file.Files.writeString(project.resolve("settings.gradle"), "pluginManagement {\n include ':broken'\n")
        assertFailsWith<ProjectRefusal> { Forge1192BackportJavaLayout.settingsSubprojects(project) }
        java.nio.file.Files.delete(project.resolve("settings.gradle"))

        java.nio.file.Files.writeString(
            project.resolve("build.gradle"),
            """
            // srcDir '../escape'
            sourceSets {
                main {
                    resources {
                        srcDir 'src/generated/resources'
                    }
                }
            }
            """.trimIndent()
        )
        assertEquals(
            listOf("src/main/resources", "src/generated/resources"),
            Forge1192BackportJavaLayout.sourceRoots(project, resources = true)
        )

        val copyBuild = """
            task replaceResources {
                // doLast is mentioned only in a comment
                copy {
                    from('extra')
                    into processResources.destinationDir
                }
            }
        """.trimIndent()
        val rewritten = build.rewriteBuildGradle(copyBuild)
        assertTrue("mustRunAfter processResources" in rewritten)
        assertTrue("doLast {" in rewritten)
        assertTrue("classes.dependsOn 'replaceResources'" in rewritten)

        // Subscript read of sourceSets.main.resources.srcDirs[0] in Forge MDK data run config is not a dynamic path mutation.
        val mdkDataRun = """
            minecraft {
                runs {
                    data {
                        args '--mod', 'demo', '--existing', sourceSets.main.resources.srcDirs[0]
                    }
                }
            }
            sourceSets.main.resources { srcDir 'src/generated/resources' }
        """.trimIndent()
        assertEquals(emptySet(), Forge1192BuildSyntax(mdkDataRun).accessTransformers(project))
        assertFailsWith<ProjectRefusal> {
            Forge1192BuildSyntax("sourceSets.main.resources.srcDirs = [dynamicDir]").accessTransformers(project)
        }
        assertFailsWith<ProjectRefusal> {
            Forge1192BuildSyntax("sourceSets.main.resources.srcDirs += ['../outside']").accessTransformers(project)
        }
    }
}
