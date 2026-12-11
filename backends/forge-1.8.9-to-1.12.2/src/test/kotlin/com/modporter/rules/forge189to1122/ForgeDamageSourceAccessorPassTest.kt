package com.modporter.rules.forge189to1122

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ForgeDamageSourceAccessorPassTest {
    @TempDir lateinit var temp: Path
    private val rule = ForgeDamageSourceAccessorPass()

    @Test
    fun `typed damage source distinguishes actor from immediate projectile`() {
        val pre = """
            package pine.hills;
            import net.minecraft.util.DamageSource;
            class Probe {
                Object[] call(DamageSource cause) {
                    String old = "cause.getEntity()";
                    // cause.getSourceOfDamage()
                    return new Object[] {cause.getEntity(), cause.getSourceOfDamage()};
                }
            }
        """.trimIndent().replace("\n", "\r\n")
        val f = put(temp, "Probe.java", pre)
        val p = rule.analyze(temp)
        assertEquals(2, p.changeCount, p.toString())
        assertEquals(pre, Files.readString(f))
        assertEquals(2, rule.apply(temp).changeCount)
        assertEquals(pre.replace("{cause.getEntity(), cause.getSourceOfDamage()}",
            "{cause.getTrueSource(), cause.getImmediateSource()}"), Files.readString(f))
        assertEquals(0, rule.apply(temp).changeCount)
    }

    @Test
    fun `different namespace event chain reads same damage object without merging distinct entity identities`() {
        val pre = event("return new Object[] {evt.source.getEntity(), evt.source.getSourceOfDamage(), evt.source};")
        val f = put(temp, "Probe.java", pre)
        assertEquals(5, rule.apply(temp).changeCount)
        assertEquals(pre.replace("evt.source.getEntity()", "evt.getSource().getTrueSource()")
            .replace("evt.source.getSourceOfDamage()", "evt.getSource().getImmediateSource()")
            .replace(", evt.source}", ", evt.getSource()}"), Files.readString(f))
        assertEquals(0, rule.apply(temp).changeCount)
    }

    @Test
    fun `native living attack slot and its dependent damage chain must remain non-virtual`() {
        val pre = event("return new Object[] {evt.source, evt.source.getEntity(), evt.source.getSourceOfDamage(), evt.ammount};",
            importLine = "import net.minecraftforge.event.entity.living.LivingAttackEvent;",
            eventName = "LivingAttackEvent")
        val f = put(temp, "Probe.java", pre)
        for (result in listOf(rule.analyze(temp), rule.apply(temp))) {
            assertEquals(0, result.changeCount, result.toString())
            assertEquals(3, result.skipped.count { "Legacy LivingAttackEvent.source" in it })
            assertTrue(result.skipped.all { ForgeTypedLegacyLivingAttackRuntime.profile in it })
            assertEquals(pre, Files.readString(f))
        }
    }

    @Test
    fun `foreign types notification and field writes remain exact`() {
        val cases = listOf(
            event("return evt.source.getEntity();", importLine = "import vendor.LivingHurtEvent;"),
            event("return evt.source.getEntity();", annotation = "@vendor.SubscribeEvent"),
            event("evt.source = null; return null;"),
            event("return unknown.source.getEntity();"),
            "package custom.pine; import vendor.DamageSource; class Probe { Object run(DamageSource s){return s.getEntity();} }",
            "package custom.pine; class Probe { Object run(Object s){return s.getEntity();} }"
        )
        cases.forEachIndexed { n, source ->
            val path = temp.resolve("case$n")
            val f = put(path, "Probe.java", source)
            assertEquals(0, rule.apply(path).changeCount, source)
            assertEquals(source, Files.readString(f))
        }
    }

    @Test
    fun `a real source-defined subclass slot is refused rather than silently changing dispatch`() {
        val pre = event("return evt.source.getEntity();")
        val f = put(temp, "Probe.java", pre)
        put(temp, "Special.java", """
            package tower.relay;
            import net.minecraft.util.DamageSource;
            class Special extends DamageSource {
                public net.minecraft.entity.Entity getEntity() { return null; }
            }
        """.trimIndent())
        val result = rule.apply(temp)
        assertEquals(0, result.changeCount)
        assertTrue(result.skipped.any { "custom damage-source dispatch" in it })
        assertEquals(pre, Files.readString(f))
    }

    private fun put(dir: Path, name: String, code: String): Path {
        Files.createDirectories(dir)
        return Files.writeString(dir.resolve(name), code)
    }

    private fun event(body: String, annotation: String = "@SubscribeEvent",
                      importLine: String = "import net.minecraftforge.event.entity.living.LivingHurtEvent;",
                      eventName: String = "LivingHurtEvent") = """
        package tower.relay;
        $importLine
        import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
        class Probe {
            $annotation Object call($eventName evt) {
                $body
            }
        }
    """.trimIndent()
}
