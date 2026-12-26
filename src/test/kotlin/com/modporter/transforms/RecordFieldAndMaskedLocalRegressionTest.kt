package com.modporter.transforms

import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.structural.collectScopedJavaRecordComponents
import com.modporter.core.transforms.structural.migrateMobEffectHolderLookups
import com.modporter.core.transforms.structural.migrateRecordComponentFieldAccessSource
import com.modporter.core.transforms.structural.resolveApplicableRecordComponents
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class RecordFieldAndMaskedLocalRegressionTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `cross package record does not hijack local non record class field or mutation targets`() {
        val projectDir = tempDir.resolve("record-scope")
        val srcDir = projectDir.resolve("src/main/java")
        val recDir = srcDir.resolve("com/other")
        val clsDir = srcDir.resolve("com/example")
        recDir.createDirectories()
        clsDir.createDirectories()

        recDir.resolve("State.java").writeText("""
            package com.other;

            public record State(int ticks) {}
        """.trimIndent())

        val classSource = """
            package com.example;

            public class Runner {
                private static final class State {
                    int ticks;
                }

                void step(State state) {
                    state.ticks = 0;
                    state.ticks++;
                    ++state.ticks;
                    if (state.ticks < 3) {
                        state.ticks += 1;
                    }
                }
            }
        """.trimIndent()
        clsDir.resolve("Runner.java").writeText(classSource)

        val pass = StructuralRefactorPass()
        val scoped = pass.collectScopedJavaRecordComponents(srcDir)
        val applicable = pass.resolveApplicableRecordComponents(classSource, scoped)
        val migrated = pass.migrateRecordComponentFieldAccessSource(classSource, applicable)

        assertFalse(applicable.containsKey("State"), "Local non-record class State must shadow cross-package record State")
        assertFalse(migrated.contains("state.ticks()"), migrated)
        assertTrue(migrated.contains("state.ticks = 0;"), migrated)
        assertTrue(migrated.contains("state.ticks++;"), migrated)
        assertTrue(migrated.contains("++state.ticks;"), migrated)
        assertTrue(migrated.contains("state.ticks += 1;"), migrated)
    }

    @Test
    fun `same package and imported records migrate reads while guarding mutations`() {
        val projectDir = tempDir.resolve("record-visible")
        val srcDir = projectDir.resolve("src/main/java")
        val pkgDir = srcDir.resolve("com/example")
        pkgDir.createDirectories()

        pkgDir.resolve("Sample.java").writeText("""
            package com.example;

            public record Sample(int count) {}
        """.trimIndent())

        val consumerSource = """
            package com.example;

            public class Consumer {
                int read(Sample sample) {
                    return sample.count + 1;
                }
            }
        """.trimIndent()
        pkgDir.resolve("Consumer.java").writeText(consumerSource)

        val pass = StructuralRefactorPass()
        val scoped = pass.collectScopedJavaRecordComponents(srcDir)
        val applicable = pass.resolveApplicableRecordComponents(consumerSource, scoped)
        val migrated = pass.migrateRecordComponentFieldAccessSource(consumerSource, applicable)

        assertTrue(migrated.contains("return sample.count() + 1;"), migrated)
    }

    @Test
    fun `mob effect local usage rewrite preserves string literals inside matched declaration`() {
        val source = """
            package com.example;

            import net.minecraft.core.registries.BuiltInRegistries;
            import net.minecraft.resources.ResourceLocation;
            import net.minecraft.world.effect.MobEffectInstance;
            import net.minecraft.world.entity.LivingEntity;

            public class Effects {
                void apply(LivingEntity entity, String path, int ticks, int amp) {
                    var effect = BuiltInRegistries.MOB_EFFECT.get(ResourceLocation.fromNamespaceAndPath("minecraft", path));
                    if (effect != null) {
                        entity.addEffect(new MobEffectInstance(effect, ticks, amp));
                    }
                }
            }
        """.trimIndent()

        val migrated = StructuralRefactorPass().migrateMobEffectHolderLookups(source)

        assertTrue(
            migrated.contains(
                """var effect = BuiltInRegistries.MOB_EFFECT.getHolder(ResourceLocation.fromNamespaceAndPath("minecraft", path)).orElse(null);"""
            ),
            migrated
        )
    }
}
