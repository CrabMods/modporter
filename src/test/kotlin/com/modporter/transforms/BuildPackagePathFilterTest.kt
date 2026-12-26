package com.modporter.transforms

import com.modporter.core.transforms.ast.AstTransformPass
import com.modporter.core.transforms.text.TextReplacementPass
import com.modporter.core.transforms.util.JavaSourceText
import com.modporter.mapping.MappingDatabase
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class BuildPackagePathFilterTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `distinguishes gradle build outputs from packages named build`() {
        assertTrue(JavaSourceText.isInBuildOutputDirectory("build/generated/Foo.java"))
        assertTrue(JavaSourceText.isInBuildOutputDirectory("submod/build/tmp/Foo.java"))
        assertTrue(JavaSourceText.isInBuildOutputDirectory("build/src/main/java/Foo.java"))

        assertFalse(JavaSourceText.isInBuildOutputDirectory("src/main/java/com/example/build/Foo.java"))
        assertFalse(JavaSourceText.isInBuildOutputDirectory("src/main/java/build/Foo.java"))
        assertFalse(JavaSourceText.isInBuildOutputDirectory("submod/src/test/java/com/example/build/Foo.java"))
        assertFalse(JavaSourceText.isInBuildOutputDirectory("src/main/resources/assets/demo/build/data.json"))
    }

    @Test
    fun `text and ast passes process java packages named build while skipping gradle build outputs`() {
        val projectDir = tempDir.resolve("build-pkg-filter")
        val pkgDir = projectDir.resolve("src/main/java/com/example/build")
        val rootBuildDir = projectDir.resolve("build/generated")
        val subBuildDir = projectDir.resolve("submod/build/tmp")
        pkgDir.createDirectories()
        rootBuildDir.createDirectories()
        subBuildDir.createDirectories()

        val sample = """
            package com.example.build;

            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.entity.Entity;

            public class Sample {
                Object run(Entity entity) {
                    var id = new ResourceLocation("demo", "x");
                    return entity.m_20148_().toString() + id;
                }
            }
        """.trimIndent()
        val pkgFile = pkgDir.resolve("Sample.java").also { it.writeText(sample) }
        val rootGenFile = rootBuildDir.resolve("Gen.java").also { it.writeText(sample) }
        val subTmpFile = subBuildDir.resolve("Tmp.java").also { it.writeText(sample) }

        val mappings = MappingDatabase.load("/mappings/forge2neo")
        val textResult = TextReplacementPass(mappings).apply(projectDir)
        assertTrue(textResult.errors.isEmpty(), textResult.errors.joinToString("\n"))
        val astResult = AstTransformPass(mappings).apply(projectDir)
        assertTrue(astResult.errors.isEmpty(), astResult.errors.joinToString("\n"))

        val pkgText = pkgFile.readText()
        assertFalse(pkgText.contains("m_20148_"), pkgText)
        assertTrue(pkgText.contains("entity.getUUID()"), pkgText)
        assertTrue(pkgText.contains("""ResourceLocation.fromNamespaceAndPath("demo", "x")"""), pkgText)

        assertTrue(rootGenFile.readText().contains("m_20148_"))
        assertTrue(rootGenFile.readText().contains("""new ResourceLocation("demo", "x")"""))
        assertTrue(subTmpFile.readText().contains("m_20148_"))
        assertTrue(subTmpFile.readText().contains("""new ResourceLocation("demo", "x")"""))
    }
}
