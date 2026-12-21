package com.modporter.rules.forge1122to1165

import com.modporter.rules.forge1122to1165.Forge1122ConfigCommandRouting.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class Forge1122ConfigCommandRoutingTest {
    @Test fun `list edits obey old tokens exact occurrences snapshot order and defaults`() {
        var values=listOf("one","one","two")
        val p=Property("Section","Names","display","STRING",true,listOf("default","default"),{values}) {
            values=it.toList(); Forge1122LegacyConfigCommand.Result.ONLINE
        }
        val router=Forge1122ConfigCommandRouting.bind(listOf(Holder("Owner",listOf(p),{"/test/config"})))
        assertTrue(router.executeGreedyTail("remove OWNER section NAMES one") is Response.Completed)
        assertEquals(listOf("one","two"),values)
        assertTrue(router.executeGreedyTail("append Owner Section Names \"two words\"") is Response.Completed)
        assertEquals(listOf("one","two","\"two","words\""),values)
        val read=(router.executeGreedyTail("get owner section names") as Response.Completed).replies.single()
        assertEquals(listOf("Owner","Section","Names",values.toString(),"STRING"),read.arguments)
        router.executeGreedyTail("clear owner section names")
        assertEquals(emptyList<String>(),values)
        router.executeGreedyTail("default owner section names unnecessary")
        assertEquals(listOf("default","default"),values)
        assertEquals(listOf("section"),router.suggestions(listOf("GET","OWNER","SEC")))
    }
    @Test fun `validation ordering explicit save and conversion failures are scoped`() {
        var saves=0
        var known="before"
        val p=Property("a","b","hint","STRING",false,listOf("default"),{listOf(known)}) {
            if (it.single()=="invalid") throw InvalidOriginalToken(IllegalArgumentException("bad codec"))
            if (it.single()=="failure") throw IllegalStateException("other")
            known=it.single(); Forge1122LegacyConfigCommand.Result.ONLINE
        }
        val h=Holder("test",listOf(p),{saves++;"/test/config"})
        val router=Forge1122ConfigCommandRouting.bind(listOf(h), "examplemod.command")
        fun code(input:String)=(router.executeGreedyTail(input) as Response.Rejected).reply.translation
        assertEquals("examplemod.command.invalid_command",code("GET foreign"))
        assertEquals("examplemod.command.unknown_modid",code("get foreign"))
        assertEquals("examplemod.command.no_enough_args",code("get test"))
        assertEquals("examplemod.command.unknown_value",code("get test a unknown"))
        assertEquals("examplemod.command.not_multiple",code("append test a b hello"))
        assertEquals("examplemod.command.invalid_type",code("set test a b invalid"))
        assertEquals("examplemod.command.unknown_error",code("set test a b failure"))
        assertEquals("before",known)
        assertTrue(router.executeGreedyTail("save test extra") is Response.Completed)
        assertEquals(1,saves)
        assertThrows(IllegalArgumentException::class.java) {
            Forge1122ConfigCommandRouting.bind(listOf(h,h.copy(id="TEST")))
        }
    }
}
