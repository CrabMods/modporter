package com.modporter.core.transforms.structural

import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test

internal object LivingTickImportExamples {
    private const val old = "net.minecraftforge.event.entity.living.LivingEvent"
    private const val target = "net.neoforged.neoforge.event.entity.living.LivingEvent"
    private fun sample(owner: String, body: String): String = "package sample;\nimport $owner;\n$body\n"

    fun checkImports() {
        for (owner in listOf(old,target)) {
            val live = listOf(
                "public class FreshName extends LivingEvent { }",
                "public class FreshName { LivingEvent kept; void context(java.util.function.Supplier<LivingEvent> s) {} }",
                "public class FreshName { Class<?> kind = LivingEvent.class; Runnable r = LivingEvent::remaining; }",
                "public class FreshName { LivingEvent.Nested kept; }",
                "@LivingEvent.Annotation public class FreshName { }",
                "public class FreshName { Runnable r = LivingEvent::new; }"
            )
            for (case in live) {
                val input=sample(owner,case)
                assertEquals(input,LegacyLivingTickImports.cleanup(input),case)
                val crlf=input.replace("\n","\r\n")
                assertEquals(crlf,LegacyLivingTickImports.cleanup(crlf),case)
            }
            val unused = listOf(
                "public class FreshName { /* LivingEvent.Fake */ String s=\"LivingEvent in string\"; }",
                "public class FreshName { String LivingEvent; void LivingEvent() {} static class LivingEvent {} }",
                "public class FreshName extends different.library.LivingEvent { Class<?> k=different.library.LivingEvent.class; }",
                "public class FreshName { private static final String d = \"\"\"\nLivingEvent.Fake\n\"\"\"; }"
            )
            for (case in unused) {
                val input=sample(owner,case)
                val without=input.replace("import $owner;\n","")
                assertEquals(without,LegacyLivingTickImports.cleanup(input),case)
                assertEquals(without,LegacyLivingTickImports.cleanup(without),case)
            }
            val suffix=sample(owner,"public class FreshName {}").replace(";\npublic","; // α Keep\npublic").replace("\n","\r\n")
            assertEquals(suffix.replace("import $owner;",""),LegacyLivingTickImports.cleanup(suffix))
            val sameLine="package sample; import $owner; class FreshName {}"
            assertEquals(sameLine.replace("import $owner;",""),LegacyLivingTickImports.cleanup(sameLine))
        }
        val other=sample("different.library.LivingEvent","public class FreshName {}")
        assertEquals(other,LegacyLivingTickImports.cleanup(other))
        val usedNested=sample("$old.LivingTickEvent","class FreshName { Class<?> type=LivingTickEvent.class; }")
        assertEquals(usedNested,LegacyLivingTickImports.cleanup(usedNested))
        val retireNested=sample("$old.LivingTickEvent","class FreshName { /* LivingTickEvent */ String s=\"LivingTickEvent\"; }")
        assertEquals(retireNested.replace("import $old.LivingTickEvent;\n",""),LegacyLivingTickImports.cleanup(retireNested))
        val ambiguousUnicode=sample(old,"class FreshName extends LivingEv\\u0065nt {}")
        assertEquals(ambiguousUnicode,LegacyLivingTickImports.cleanup(ambiguousUnicode))
    }

    fun checkProduction() {
        val pass=StructuralRefactorPass()
        val oldCode=sample(old,"class FreshName { public void tick(LivingEvent.LivingTickEvent event) {} }")
        val migrated=pass.migrateLegacyTickEventSource(oldCode)
        assertTrue(migrated.contains("EntityTickEvent.Post event"),migrated)
        assertTrue(!migrated.contains("import $old;"), migrated)
        assertEquals(migrated,pass.migrateLegacyTickEventSource(migrated))
        val mix=sample(target,"class FreshName extends LivingEvent { public void tick(LivingEvent.LivingTickEvent event) {} }")
        val mixed=pass.migrateLegacyTickEventSource(mix)
        assertTrue(mixed.contains("extends LivingEvent"),mixed)
        assertTrue(mixed.contains("import $target;"),mixed)
        assertTrue(mixed.contains("EntityTickEvent.Post event"),mixed)
        val live=sample(target,"class FreshName extends LivingEvent {}")
        assertEquals(live,pass.migrateLegacyTickEventSource(live))
    }
}

class LivingTickImportOwnershipTest {
    @Test fun exactImportUse() = LivingTickImportExamples.checkImports()
    @Test fun sameTickConversionAndBaseOwnership() = LivingTickImportExamples.checkProduction()
}
