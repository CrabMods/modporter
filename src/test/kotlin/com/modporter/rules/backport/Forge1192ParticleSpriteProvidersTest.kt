package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ParticleSpriteProvidersTest {
    @TempDir lateinit var root: Path

    private val owner = "net.minecraftforge.client.event.RegisterParticleProvidersEvent"
    private val pass = Forge1192ParticleSpriteProviders

    private fun java(name: String, source: String) = root.resolve("src/main/java/example/$name.java").also {
        it.parent.createDirectories()
        it.writeText(source.trimIndent())
    }

    @Test fun `keeps native sprite-set factory timing and leaves other registration kinds unchanged`() {
        val file = java("Particles", """
            package example;
            import $owner;
            class Particles {
                void register(RegisterParticleProvidersEvent event, int spriteSet) {
                    event.registerSpriteSet(FIRST, Factory::new);
                    event.registerSpriteSet(SECOND, sprite -> new Factory(sprite));
                    event.registerSpecial(THIRD, directProvider);
                    event.registerSprite(FOURTH, oneSpriteProvider);
                }
            }
        """)
        val old = file.readText()
        val dry = pass.analyze(root)
        assertTrue(dry.errors.isEmpty(), dry.toString())
        assertEquals(2, dry.changes.size)
        assertEquals(old, file.readText())
        assertEquals(dry, pass.apply(root))
        val expected = old.replace("registerSpriteSet(FIRST, Factory::new)", "register(FIRST, spriteSet1 -> new Factory(spriteSet1))")
            .replace("registerSpriteSet(SECOND,", "register(SECOND,")
        assertEquals(expected, file.readText())
        val second = pass.apply(root)
        assertTrue(second.errors.isEmpty() && second.changes.isEmpty(), second.toString())
    }

    @Test fun `recognizes the expressly qualified Forge parameter and ignores a different owner's method`() {
        val file = java("Mixed", """
            package example;
            class Mixed {
                void register($owner qualified, OtherEvent other) {
                    qualified.registerSpriteSet(FIRST, sprite -> new Factory(sprite));
                    other.registerSpriteSet(OTHER, OtherFactory::new);
                }
            }
        """)
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(1, result.changes.size)
        assertContains(file.readText(), "qualified.register(FIRST, sprite -> new Factory(sprite))")
        assertContains(file.readText(), "other.registerSpriteSet(OTHER, OtherFactory::new)")
    }

    @Test fun `keeps tabs and CRLF outside the two exact source spans`() {
        val file = java("Tabbed", """
            package example;
            import $owner;
            class Tabbed {
                void register(RegisterParticleProvidersEvent event) {
                    event.registerSpriteSet(FIRST, Factory::new);
                }
            }
        """)
        val original = file.readText().replace("    ", "\t").replace("\n", "\r\n")
        file.writeText(original)
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty(), result.toString())
        assertEquals(1, result.changes.size)
        assertEquals(original.replace("registerSpriteSet(FIRST, Factory::new)", "register(FIRST, spriteSet -> new Factory(spriteSet))"),
            file.readText())
    }

    @Test fun `unrelated import does not infer Forge type from spelling`() {
        val file = java("Other", """
            package example;
            import unrelated.RegisterParticleProvidersEvent;
            class Other {
                void register(RegisterParticleProvidersEvent event) {
                    event.registerSpriteSet(FIRST, Factory::new);
                }
            }
        """)
        val old = file.readText()
        val result = pass.apply(root)
        assertTrue(result.errors.isEmpty() && result.changes.isEmpty(), result.toString())
        assertEquals(old, file.readText())
    }

    @Test fun `rejects unsupported callbacks and lexically shadowed receivers atomically`() {
        val valid = java("AValid", """
            package example;
            import $owner;
            class AValid {
                void register(RegisterParticleProvidersEvent event) {
                    event.registerSpriteSet(FIRST, Factory::new);
                }
            }
        """)
        val old = valid.readText()
        for (callback in listOf("unknownProvider", "factory::make", "(sprite, extra) -> new Factory(sprite)", "Factory<C>::new", "Factory /* preserve */ ::new")) {
            val suspect = java("ZSuspect", """
                package example;
                import $owner;
                class ZSuspect {
                    void register(RegisterParticleProvidersEvent event) {
                        event.registerSpriteSet(FIRST, $callback);
                    }
                }
            """)
            val before = suspect.readText()
            val result = pass.apply(root)
            assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
            assertEquals(old, valid.readText())
            assertEquals(before, suspect.readText())
        }
        val shadowed = java("ZSuspect", """
            package example;
            import $owner;
            class ZSuspect<RegisterParticleProvidersEvent> {
                void register(RegisterParticleProvidersEvent event) {
                    event.registerSpriteSet(FIRST, Factory::new);
                }
            }
        """)
        val before = shadowed.readText()
        val result = pass.apply(root)
        assertTrue(result.errors.isNotEmpty() && result.changes.isEmpty(), result.toString())
        assertFalse(result.errors.single().contains("AValid"))
        assertEquals(old, valid.readText())
        assertEquals(before, shadowed.readText())
    }
}
