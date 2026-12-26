package com.modporter.transforms

import com.modporter.core.transforms.ast.AstTransformPass
import com.modporter.core.transforms.structural.StructuralRefactorPass
import com.modporter.core.transforms.structural.migrateLegacyDamageBonusMobTypeCalls
import com.modporter.mapping.MappingDatabase
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EndVertexAndEnchantmentBonusRegressionTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `removes standalone endVertex statements and obsolete override while preserving chains`() {
        val projectDir = tempDir.resolve("end-vertex")
        val pkgDir = projectDir.resolve("src/main/java/com/example")
        pkgDir.createDirectories()
        val file = pkgDir.resolve("DelegatingConsumer.java")
        file.writeText("""
            package com.example;

            import com.mojang.blaze3d.vertex.VertexConsumer;

            public class DelegatingConsumer implements VertexConsumer {
                private final VertexConsumer delegate;

                public DelegatingConsumer(VertexConsumer delegate) {
                    this.delegate = delegate;
                }

                @Override
                public void endVertex() {
                    this.delegate.endVertex();
                }

                public void emit(VertexConsumer consumer) {
                    consumer.addVertex(0, 0, 0).setColor(1f, 1f, 1f, 1f).endVertex();
                }
            }
        """.trimIndent())

        val result = AstTransformPass(MappingDatabase.load("/mappings/forge2neo")).apply(projectDir)
        assertTrue(result.errors.isEmpty(), result.errors.joinToString("\n"))
        val updated = file.readText()
        assertFalse(updated.contains("this.delegate;"), updated)
        assertFalse(updated.contains("@Override\n    public void endVertex()"), updated)
        assertFalse(updated.contains("@Override\r\n    public void endVertex()"), updated)
        assertFalse(updated.contains(".endVertex()"), updated)
        assertTrue(updated.contains("consumer.addVertex(0, 0, 0).setColor(1f, 1f, 1f, 1f);"), updated)
    }

    @Test
    fun `preserves fully qualified EnchantmentHelper prefix when wrapping damage bonus`() {
        val source = """
            package com.example;

            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.entity.LivingEntity;
            import net.minecraft.world.entity.ai.attributes.Attributes;
            import net.minecraft.world.item.ItemStack;

            public class CombatBonus {
                public void hit(ServerLevel level, LivingEntity attacker, LivingEntity target, ItemStack stack) {
                    float base = (float) attacker.getAttributeValue(Attributes.ATTACK_DAMAGE);
                    float bonus = 1.0f;
                    float dmg = base + bonus
                            + net.minecraft.world.item.enchantment.EnchantmentHelper.getDamageBonus(stack, target.getMobType());
                    target.hurt(attacker.damageSources().mobAttack(attacker), dmg);
                }
            }
        """.trimIndent()

        val migrated = StructuralRefactorPass().migrateLegacyDamageBonusMobTypeCalls(source)

        assertFalse(migrated.contains("net.minecraft.world.item.enchantment.("), migrated)
        assertTrue(
            migrated.contains(
                "(net.minecraft.world.item.enchantment.EnchantmentHelper.modifyDamage(level, stack, target, attacker.damageSources().mobAttack(attacker), base) - base)"
            ),
            migrated
        )
    }
}
