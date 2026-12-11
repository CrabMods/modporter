
package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122NativeEventAnnotationPassTest {
    @TempDir lateinit var project: Path
    private val old = "net.minecraftforge.fml.common.eventhandler"
    private val target = "net.minecraftforge.eventbus.api"

    private fun runner(): Forge1122NativeEventAnnotationPass {
        val original = System.getProperty("modporter.test.forge1122.namedJar")
        val eventBus = System.getProperty("modporter.test.forge1165.eventBusJar")
        assumeTrue(original != null && eventBus != null, "genuine pinned Forge 2705 and EventBus 4.0.0 required")
        return Forge1122NativeEventAnnotationPass(original, eventBus)
    }

    private fun java(name: String, source: String): Path {
        val root=Files.createDirectories(project.resolve("src/main/java"))
        return Files.writeString(root.resolve(name),source)
    }

    @Test fun annotationAndPriorityChangeTogetherOnlyOnApply() {
        val before = """
            import $old.SubscribeEvent;
            import $old.EventPriority;
            class Example { @SubscribeEvent(priority=EventPriority.HIGH, receiveCanceled=true) void listener(Object input) {} }
        """.trimIndent()
        val f=java("Example.java",before)
        val pass=runner()
        val dry=pass.analyze(project)
        assertEquals(emptyList<String>(),dry.errors)
        assertEquals(2,dry.changes.size)
        assertEquals(before,Files.readString(f))
        val apply=pass.apply(project)
        assertEquals(emptyList<String>(),apply.errors)
        assertEquals(2,apply.changes.size)
        assertEquals(before.replace(old,target),Files.readString(f))
        assertTrue(pass.apply(project).changes.isEmpty())
        Files.list(f.parent).use { assertEquals(1L, it.count()) }
    }

    @Test fun unsupportedFullyQualifiedPriorityHoldsEntireFile() {
        val before="import $old.SubscribeEvent; class C { @SubscribeEvent(priority=$old.EventPriority.HIGH) void f(Object e) {} }"
        val f=java("C.java",before)
        val r=runner().apply(project)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.any { it.contains("fully qualified EventPriority") },r.toString())
        assertEquals(before,Files.readString(f))
    }

    @Test fun reflectiveAnnotationClassUseDoesNotSilentlyRelocate() {
        val before="import $old.SubscribeEvent; class C { @SubscribeEvent void f(Object e) {} Class<?> g() { return SubscribeEvent.class; } }"
        val f=java("C.java",before)
        val r=runner().apply(project)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.any { it.contains("outside a native annotation occurrence") },r.toString())
        assertEquals(before,Files.readString(f))
    }

    @Test fun enumValueEscapingTheNativeAnnotationHoldsAllEdits() {
        val before="import $old.SubscribeEvent; import $old.EventPriority; class C { " +
            "@SubscribeEvent(priority=EventPriority.HIGH) void f(Object e) {} " +
            "Object g() { return EventPriority.NORMAL; } }"
        val f=java("C.java",before)
        val r=runner().apply(project)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.any { it.contains("outside a native subscription annotation") },r.toString())
        assertEquals(before,Files.readString(f))
    }

    @Test fun enumTypeOrInvokeIsNotSilentlyRelocated() {
        val before="import $old.EventPriority; class C { EventPriority alias=EventPriority.NORMAL; " +
            "void f($old.Event event) { alias.invoke(event); } }"
        val f=java("C.java",before)
        val r=runner().apply(project)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.any { it.contains("outside a native subscription annotation") },r.toString())
        assertEquals(before,Files.readString(f))
    }

    @Test fun escapedTargetShadowDeniesBeforeAnyWrite() {
        val before="import $old.SubscribeEvent; class C { @SubscribeEvent void f(Object e) {} }"
        val f=java("C.java",before)
        java("WrongFilename.java","package $target; @interface Subs\\u0063ribeEvent {}")
        val r=runner().apply(project)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.errors.any { it.contains("protected native owner") },r.toString())
        assertEquals(before,Files.readString(f))
    }

    @Test fun packageWithInteriorCommentHoldsRatherThanRewritingPartialTokens() {
        val commentOld=old.replace(".fml", "./* lexical gap */fml")
        val before="import $commentOld.SubscribeEvent; class C { @SubscribeEvent void f(Object e) {} }"
        val f=java("C.java",before)
        val r=runner().apply(project)
        assertTrue(r.changes.isEmpty())
        assertTrue(r.skipped.any { it.contains("noncanonical source spelling") },r.toString())
        assertEquals(before,Files.readString(f))
    }
}

