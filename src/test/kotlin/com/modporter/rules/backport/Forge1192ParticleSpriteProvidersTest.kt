package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192ParticleSpriteProvidersTest {
    @TempDir lateinit var root: Path
    private val owner = "net.minecraftforge.client.event.RegisterParticleProvidersEvent"
    private val pass = Forge1192ParticleSpriteProviders

    private fun java(text: String) = root.resolve("src/main/java/demo/Foo.java").also {
        it.parent.createDirectories()
        it.writeText(text.trimIndent())
    }

    private fun check(path: Path, error: String? = null) {
        val input = path.readText()
        val analyzed = pass.analyze(root)
        val applied = pass.apply(root)
        assertTrue(analyzed.changes.isEmpty())
        assertEquals(analyzed.errors, applied.errors)
        assertTrue(applied.changes.isEmpty())
        if (error == null) assertTrue(applied.errors.isEmpty())
        else assertTrue(applied.errors.any { error in it }, applied.errors.toString())
        assertEquals(input, path.readText())
    }

    @Test fun holdsUnresolvedForgeParameterAndKeepsConstructorReference() {
        check(java("""
            package demo;
            import $owner;
            class Foo {
                public void expose(RegisterParticleProvidersEvent event) {
                    event.registerSpriteSet(TYPE, Factory::new);
                }
            }
        """), "externally supplied")
    }

    @Test fun holdsExplicitRebinding() {
        check(java("""
            package demo;
            class Foo {
                void expose($owner bare) {
                    bare = produce();
                    bare.registerSpecial(TYPE, FACTORY);
                }
            }
        """), "event parameter is rebound")
    }

    @Test fun holdsSourceVisibleOverride() {
        check(java("""
            package demo;
            import $owner;
            class Foo {
                static class Sub extends RegisterParticleProvidersEvent {
                    void registerSpriteSet(Object type, Object factory) {}
                }
                void expose(RegisterParticleProvidersEvent event) {
                    event.registerSpriteSet(TYPE, FACTORY);
                }
            }
        """), "source-visible registration declaration")
    }

    @Test fun holdsEscapedVirtualMethodReference() {
        check(java("""
            package demo;
            import $owner;
            class Foo {
                Object expose(RegisterParticleProvidersEvent event) {
                    return event::registerSpriteSet;
                }
            }
        """), "open event method reference")
    }

    @Test fun ignoresSameNamedForeignOverload() {
        check(java("""
            package demo;
            import unrelated.RegisterParticleProvidersEvent;
            class Foo {
                void expose(RegisterParticleProvidersEvent event) {
                    event.registerSpriteSet(TYPE, Factory::new);
                }
            }
        """))
    }

    @Test fun ignoresAlreadyMigratedMethodAndDoesNotRewriteFreshEventWithoutProof() {
        check(java("""
            package demo;
            import $owner;
            class Foo {
                void expose(RegisterParticleProvidersEvent event) {
                    event.register(TYPE, FACTORY);
                    new RegisterParticleProvidersEvent(engine).registerSpecial(TYPE, FACTORY);
                }
            }
        """))
    }
}
