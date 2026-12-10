package com.modporter.routes

import com.modporter.rules.legacy.Forge1710To189FmlPass
import com.modporter.rules.legacy.Forge1710To189JavaLayoutPass
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class Forge1710To189JavaLayoutTest {
    @TempDir
    lateinit var project: Path

    @Test fun migratesDeclaredProductionRootsAndIgnoresTheTestRoots() {
        project.resolve("build.gradle").writeText("""
            sourceSets.main {
                java.srcDirs "src/common", "src/loader"
            }
            sourceSets {
                main {
                    java {
                        srcDir "generated/source"
                    }
                }
                test {
                    java {
                        srcDirs "verification"
                    }
                }
            }
        """.trimIndent())
        val input = "import cpw.mods.fml.common.Mod; class Demo {}"
        fun java(directory: String) = project.resolve(directory).createDirectories().resolve("Demo.java")
            .also { it.writeText(input) }
        val production = listOf(java("src/common"), java("src/loader"), java("generated/source"))
        val test = java("verification")
        val result = Forge1710To189FmlPass().apply(project)
        assertEquals(3, result.changes.size)
        assertTrue(result.errors.isEmpty())
        assertTrue(production.all { "import net.minecraftforge.fml.common.Mod" in it.readText() })
        assertEquals(input, test.readText())
    }

    @Test fun refusesAnExternalOrUnresolvedProductionSource() {
        val build = project.resolve("build.gradle")
        build.writeText("compileJava {\n    source file(\"../library/src\")\n}\n")
        assertTrue(Forge1710To189JavaLayoutPass().analyze(project).errors.single().contains("inside the project"))
        build.writeText("sourceSets.main {\n    java.srcDir computedFolder\n}\n")
        assertTrue(Forge1710To189JavaLayoutPass().analyze(project).errors.single().contains("Unsupported Java source path"))
    }
}
