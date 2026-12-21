package com.modporter.rules.forge1122to1165

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class Forge1122DynamicConfigSessionTest {
    private val scope = Forge1122DynamicConfigSession.Scope("verified_owner", "cfg")
    private val foreign = Forge1122DynamicConfigSession.Scope("verified_owner_other", "cfg")
    private val key = Forge1122DynamicConfigSession.Key("selected_category", "selected_key")

    @Test fun `unknown or foreign holders never run callbacks`() {
        val called = mutableListOf<String>()
        val command = Forge1122LegacyConfigCommand<Unit>(true, {
            called += "pre"; Forge1122LegacyConfigCommand.Pre.Cancelled
        }, {error("parse")}, {error("live")}, {error("post")}, {error("property")}, {error("text")})
        val slot = Forge1122DynamicConfigSession.Slot(key, { called += "read"; listOf("  known ") }, command)
        val cli = Forge1122DynamicConfigSession(scope, listOf(slot), callbacks(called))
        val bogus = Forge1122DynamicConfigSession.Key(key.category,"missing")
        check(cli.read(scope,bogus)==null && cli.read(foreign,key)==null)
        check(cli.edit(scope,bogus,arrayOf("a"))==Forge1122DynamicConfigSession.Edited.Unbound)
        check(cli.edit(foreign,key,arrayOf("a"))==Forge1122DynamicConfigSession.Edited.Unbound)
        check(!cli.done(foreign,true,true) && called.isEmpty())
        check(cli.read(scope,key)==listOf("  known "))
        check(cli.edit(scope,key,arrayOf("a"))==Forge1122DynamicConfigSession.Edited.Result(Forge1122LegacyConfigCommand.Result.CANCELLED))
        check(called==listOf("read","pre"))
    }

    @Test fun `gui preserves owner and restart even when On denies Post`() {
        val calls = mutableListOf<String>()
        val denied = Forge1122DynamicConfigSession(scope, emptyList(), callbacks(calls, deny=true))
        check(denied.done(scope,true,true))
        check(calls==listOf("changed","save","loaded:verified_owner","on:cfg:true:true",
            "goto:GAME_RESTART_NOTICE","refresh"))
    }

    @Test fun `clean and nested unscoped screens leave save events alone`() {
        val calls=mutableListOf<String>()
        val unscoped=scope.copy(configId=null)
        val nested=Forge1122DynamicConfigSession(unscoped,emptyList(),callbacks(calls))
        nested.done(unscoped,true,false)
        check(calls==listOf("goto:PARENT"))
        calls.clear()
        val clean=Forge1122DynamicConfigSession(scope,emptyList(),callbacks(calls,changed=false))
        clean.done(scope,false,false)
        check(calls==listOf("changed","goto:PARENT"))
    }

    @Test fun `unloaded mods still save widgets but do not fire events or refresh`() {
        val calls=mutableListOf<String>()
        val unloaded=Forge1122DynamicConfigSession(scope,emptyList(),callbacks(calls,loaded=false))
        unloaded.done(scope,true,true)
        check(calls==listOf("changed","save","loaded:verified_owner","goto:PARENT"))
    }

    @Test fun `legacy Done failure is reported without inventing Post or restart`() {
        val calls=mutableListOf<String>()
        val failing=callbacks(calls).copy(dispatchOn={calls+="on";error("listener failed")})
        val session=Forge1122DynamicConfigSession(scope,emptyList(),failing)
        session.done(scope,true,true)
        check(calls==listOf("changed","save","loaded:verified_owner","on","failure:listener failed","goto:PARENT"))
    }

    @Test fun `runtime owner cannot register the same exact key twice`() {
        val cmd=Forge1122LegacyConfigCommand<Unit>(false,{Forge1122LegacyConfigCommand.Pre.Cancelled},
            {},{},{},{},{})
        val slot=Forge1122DynamicConfigSession.Slot(key,{emptyList()},cmd)
        assertThrows<IllegalArgumentException>{Forge1122DynamicConfigSession(scope,listOf(slot,slot),callbacks(mutableListOf()))}
    }

    private fun callbacks(log: MutableList<String>, deny: Boolean=false, changed: Boolean=true, loaded: Boolean=true) =
        Forge1122DynamicConfigSession.GuiCompletion(
            {log+="changed";changed},
            {log+="save";true},
            {log+="loaded:$it";loaded},
            {log+="on:${it.owner.configId}:${it.worldRunning}:${it.gameRestart}";
                if(deny) Forge1122DynamicConfigSession.OnResult.DENY else Forge1122DynamicConfigSession.OnResult.DEFAULT},
            {log+="post"},
            {log+="refresh"},
            {log+="goto:$it"},
            {log+="failure:${it.message}"})
}
