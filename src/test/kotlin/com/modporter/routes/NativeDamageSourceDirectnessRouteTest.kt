package com.modporter.routes

import com.modporter.cli.PortCommand
import com.modporter.core.transforms.structural.NativeDamageSourceDirectness
import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.PipelineOptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeDamageSourceDirectnessRouteTest {
    @TempDir lateinit var tempDir: Path

    @Test
    fun `registered H1 route uses native ownership not fixture identities`() {
        for ((name, namespace) in listOf("Receiver" to "sample.source", "OtherName" to "unrelated.renamed")) {
            val src = tempDir.resolve(name)
            val folder = "src/main/java/" + namespace.replace('.', '/')
            fun put(path: String, source: String) = src.resolve(path).also {
                it.parent.createDirectories()
                it.writeText(source.trimIndent())
            }
            val positivePath = "$folder/$name.java"
            val positive = put(positivePath, """
                package $namespace;

                import net.minecraft.core.Holder;
                import net.minecraft.world.damagesource.DamageSource;
                import net.minecraft.world.damagesource.DamageType;

                final class $name {
                    boolean nativeAllocation(Holder<DamageType> kind) {
                        final DamageSource original = new DamageSource(kind);
                        return original.isIndirect();
                    }

                    boolean unknownDispatch(DamageSource supplied) {
                        return supplied.isIndirect();
                    }
                }
            """)
            val wrongPath = "$folder/WrongOwner.java"
            val wrong = put(wrongPath, """
                package $namespace;

                final class WrongOwner {
                    boolean invoke() { return new DamageSource().isIndirect(); }

                    static final class DamageSource {
                        boolean isIndirect() { return false; }
                    }
                }
            """)
            put("build.gradle", """
                plugins { id 'net.minecraftforge.gradle' version '[6.0,6.2)' }
                dependencies { minecraft "net.minecraftforge:forge:1.20.1-47.2.20" }
            """)
            put("gradle.properties", "minecraft_version=1.20.1\nforge_version=47.2.20\n")
            val beforePositive = positive.readText()
            val beforeWrong = wrong.readText()

            val context = MigrationEngine.context(MigrationRoutes.planner.plan(
                PlatformCoordinate.parse("forge@1.20.1"),
                PlatformCoordinate.parse("neoforge@1.21.1")
            ))
            val dry = MigrationEngine.run(src, context, PipelineOptions(offline = true, resolveDeps = false), dryRun = true)
            assertEquals(0, dry.totalErrors, dry.summary())
            assertEquals(1, dry.passResults.flatMap { it.changes }.count { it.ruleId == NativeDamageSourceDirectness.RULE_ID })
            assertEquals(beforePositive, positive.readText())
            assertEquals(beforeWrong, wrong.readText())

            val out = tempDir.resolve("$name-port")
            assertFalse(out.exists())
            PortCommand().parse(listOf("--src", src.toString(), "--out", out.toString(),
                "--from", "forge@1.20.1", "--to", "neoforge@1.21.1", "--offline", "--no-resolve-deps"))
            val actual = out.resolve(positivePath).readText()
            assertTrue(actual.contains("return (!original.isDirect());"), actual)
            assertTrue(actual.contains("return supplied.isIndirect();"), actual)
            assertEquals(beforeWrong, out.resolve(wrongPath).readText())
            assertEquals(beforePositive, positive.readText())
            assertEquals(beforeWrong, wrong.readText())
        }
    }
}
