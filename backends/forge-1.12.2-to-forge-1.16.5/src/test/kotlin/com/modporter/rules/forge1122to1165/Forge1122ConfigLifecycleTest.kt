package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class Forge1122ConfigLifecycleTest {
    @Test fun `Post error leaves live change but preserves previous storage and display`() {
        var live=7; var raw=7; var text=7
        val edit=Forge1122LegacyConfigCommand(true, {Forge1122LegacyConfigCommand.Pre.Accept(it)},
            {it.single().toInt()}, {live=it}, {
                check(live==8 && raw==7 && text==7)
                error("legacy listener failed")
            }, {raw=it.single().toInt()}, {text=it.single().toInt()})
        assertThrows<IllegalStateException>{ edit.execute(arrayOf("8")) }
        check(live==8 && raw==7 && text==7)
    }

    @Test fun `reentrant Post runs inner change before outer property commit`() {
        var live=7; var raw=7
        var reentered=false
        lateinit var edit: Forge1122LegacyConfigCommand<Int>
        edit=Forge1122LegacyConfigCommand(true, {Forge1122LegacyConfigCommand.Pre.Accept(it)},
            {it.single().toInt()}, {live=it}, {
                if (!reentered) {
                    reentered=true
                    check(edit.execute(arrayOf("15"))==Forge1122LegacyConfigCommand.Result.ONLINE)
                    check(live==15 && raw==15)
                }
            }, {raw=it.single().toInt()}, {})
        edit.execute(arrayOf("8"))
        check(live==15 && raw==8)
    }

    @Test fun `cancel bypasses codec and storage`() {
        val edit=Forge1122LegacyConfigCommand<Unit>(true,{Forge1122LegacyConfigCommand.Pre.Cancelled},
            {error("parse")},{error("live")},{error("post")},{error("property")},{error("text")})
        check(edit.execute(arrayOf("bad"))==Forge1122LegacyConfigCommand.Result.CANCELLED)
    }
}
