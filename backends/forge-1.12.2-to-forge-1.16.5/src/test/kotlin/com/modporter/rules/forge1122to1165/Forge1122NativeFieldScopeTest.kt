package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.assertThrows

class Forge1122NativeFieldScopeTest {
    @TempDir lateinit var root: Path

    @Test fun `observes exact native old file owner and rejects cross-owner and wrong config variable`() {
        val sdk=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(sdk!=null)
        val model = root.resolve("src/main/java/Fixture.java")
        Files.createDirectories(model.parent)
        val fixture = """
            import java.io.File;
            import net.minecraftforge.common.MinecraftForge;
            import net.minecraftforge.common.config.Configuration;
            import net.minecraftforge.fml.common.Mod;
            import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
            @Mod(modid="fixture")
            class Fixture {
                static class Fields {}
                static class Save {
                    Save(String owner, Configuration file) {}
                }
                static void attach(String owner, Configuration file, Class<?> shape) {}
                @Mod.EventHandler
                public void launch(FMLPreInitializationEvent startup) {
                    final Configuration other = null;
                    final File chosen = startup.getSuggestedConfigurationFile();
                    Configuration local = new Configuration(chosen);
                    Fixture.attach("fixture", local, Fields.class);
                    MinecraftForge.EVENT_BUS.register(new Save("fixture", local));
                    if (local.hasChanged()) local.save();
                }
            }
        """.trimIndent()
        Files.writeString(model,fixture)
        val analyzer=Forge1122LegacyPreInitConfigFlow(requireNotNull(sdk))
        val found=analyzer.observe(root).single()
        check(found.modId=="fixture" && found.configType.endsWith("Fields") && found.owner.endsWith("Fixture"))
        for (variant in listOf(fixture.replace("new Save(\"fixture\"","new Save(\"foreign\""),
            fixture.replace("if (local.hasChanged()) local.save();","if (local.hasChanged()) other.save();"),
            fixture.replace("@Mod.EventHandler",""))) {
            Files.writeString(model,variant)
            check(analyzer.observe(root).isEmpty())
            check(Files.readString(model)==variant)
        }
    }

    class Fields {
        companion object {
            @JvmField var online = 9
            @JvmField var second = 4
            @JvmField val finalValue = 13
            @JvmField var later = false
            @JvmField var list = arrayOf("x")
        }
    }

    private object Online : ConfigFieldAccess.Integer {
        override fun read() = Fields.online
        override fun write(value: Int) { Fields.online = value }
    }
    private object Later : ConfigFieldAccess.Flag {
        override fun read() = Fields.later
        override fun write(value: Boolean) { Fields.later = value }
    }
    private object Entries : ConfigFieldAccess.Strings {
        override fun read() = Fields.list
        override fun write(value: Array<String>) { Fields.list = value }
    }

    @Test fun `scope folds lookup only and refuses unsupported storage before applying fields`() {
        Fields.online=9;Fields.later=false;Fields.list=arrayOf("x")
        val owner=Forge1122DynamicConfigSession.Scope("fixture","cfg")
        val a=Forge1122DynamicConfigSession.Key("Type","Value")
        val b=Forge1122DynamicConfigSession.Key("Type","later")
        val c=Forge1122DynamicConfigSession.Key("Type","list")
        val field=Fields::class.java
        val specs=listOf(
            Forge1122DirectConfigScope.Declared("online",Online,a.category,a.name,true),
            Forge1122DirectConfigScope.Declared("later",Later,b.category,b.name,false),
            Forge1122DirectConfigScope.Declared("list",Entries,c.category,c.name,true))
        val numeric=Forge1122DirectConfigScope.Raw("INTEGER",false,listOf("10"),true)
        val bad=Forge1122DirectConfigScope.Raw("INTEGER",false,listOf("2"),true)
        assertThrows<IllegalArgumentException> {
            Forge1122DirectConfigScope.initialize(owner,field,specs,mapOf(a to numeric,b to bad)) {error("unexpected parse")}
        }
        check(Fields.online==9)
        val bool=Forge1122DirectConfigScope.Raw("BOOLEAN",false,listOf("true"),true)
        val quoted=Forge1122DirectConfigScope.Raw("STRING",true,listOf(" \"duplicate\" ","\"duplicate\""),false)
        val ok=Forge1122DirectConfigScope.initialize(owner,field,specs,mapOf(a to numeric,b to bool,c to quoted)){ error("unexpected parse") }
        check(Fields.online==10 && Fields.later && Fields.list.contentEquals(arrayOf("duplicate","duplicate")))
        check(ok.keyForLookup(owner,"TYPE","value")==a && ok.raw(owner,c)==quoted.tokens)
        check(ok.keyForLookup(owner.copy(modId="foreign"),"Type","Value")==null &&
            ok.raw(owner,Forge1122DynamicConfigSession.Key("Type","unknown"))==null)
    }

    private object SplitAccess : ConfigFieldAccess.Integer {
        override fun read() = Fields.online
        override fun write(value: Int) { Fields.second = value }
    }
    private object EffectfulRead : ConfigFieldAccess.Integer {
        override fun read(): Int { Fields.second++; return Fields.online }
        override fun write(value: Int) { Fields.online = value }
    }
    private object EffectfulWrite : ConfigFieldAccess.Integer {
        override fun read() = Fields.online
        override fun write(value: Int) { Fields.online = value + 1 }
    }
    class Other {
        companion object { @JvmField var online = 13 }
    }

    @Test fun refusesUnboundOrIndirectAccessWithoutInvokingAnyAccessor() {
        Fields.online = 9
        Fields.second = 4
        val owner = Forge1122DynamicConfigSession.Scope("fixture", "cfg")
        val key = Forge1122DynamicConfigSession.Key("Type", "Value")
        val spec = Forge1122DirectConfigScope.Declared("online", Online, key.category, key.name, true)
        val old = Forge1122DirectConfigScope.Raw("INTEGER", false, listOf("15"), true)
        fun refuse(vararg approved: Forge1122DirectConfigScope.Declared, type: Class<*> = Fields::class.java) {
            assertThrows<IllegalArgumentException> {
                Forge1122DirectConfigScope.initialize(owner, type, approved.toList(), mapOf(key to old)) {
                    error("invalid binding must fail before parsing")
                }
            }
            check(Fields.online == 9 && Fields.second == 4 && Other.online == 13)
        }
        refuse(spec, type = Other::class.java)
        refuse(spec.copy(fieldName = "second"))
        refuse(spec.copy(fieldName = "finalValue"))
        refuse(spec.copy(fieldName = "missing"))
        refuse(spec.copy(field = Later))
        refuse(spec.copy(field = SplitAccess))
        refuse(spec.copy(field = EffectfulRead))
        refuse(spec.copy(field = EffectfulWrite))
        refuse(spec, spec.copy(property = "different"))
        refuse(spec, Forge1122DirectConfigScope.Declared("later", Later, "type", "VALUE", false))
    }

    @Test fun typedBindingsRetainDefaultsMalformedStorageAndSynchronousObserverOrder() {
        Fields.online = 9
        Fields.later = false
        Fields.list = arrayOf("a", "a")
        val owner = Forge1122DynamicConfigSession.Scope("fixture", "cfg")
        val number = Forge1122DynamicConfigSession.Key("Type", "online")
        val flag = Forge1122DynamicConfigSession.Key("Type", "later")
        val strings = Forge1122DynamicConfigSession.Key("Type", "list")
        val broken = Forge1122DirectConfigScope.Raw("INTEGER", false, listOf("broken"), true)
        val errors = mutableListOf<Forge1122DynamicConfigSession.Key>()
        val scope = Forge1122DirectConfigScope.initialize(owner, Fields::class.java, listOf(
            Forge1122DirectConfigScope.Declared("online", Online, "Type", "online", true),
            Forge1122DirectConfigScope.Declared("later", Later, "Type", "later", false),
            Forge1122DirectConfigScope.Declared("list", Entries, "Type", "list", true)
        ), mapOf(number to broken), errors::add)
        check(errors == listOf(number) && Fields.online == 9)
        check(scope.raw(owner, strings) == listOf("\"a\"", "\"a\""))
        val trace = mutableListOf<String>()
        val slots = scope.slots(Forge1122DirectConfigScope.NativeHooks(
            { key, value ->
                trace += "pre:" + Fields.online + ":" + scope.raw(owner, key)?.first()
                if (value.single() == "cancel") Forge1122LegacyConfigCommand.Pre.Cancelled
                else Forge1122LegacyConfigCommand.Pre.Accept(value)
            },
            { key -> trace += "post:" + Fields.online + ":" + scope.raw(owner, key)?.first() },
            { key, value -> trace += "store:" + value.single() + ":" + scope.text(owner, key)?.first() }
        )).associateBy { it.key }
        check(slots.getValue(number).command.execute(arrayOf("14")) == Forge1122LegacyConfigCommand.Result.ONLINE)
        check(trace == listOf("pre:9:broken", "post:14:broken", "store:14:broken"))
        check(scope.raw(owner, number) == listOf("14") && scope.text(owner, number) == listOf("14"))
        trace.clear()
        check(slots.getValue(number).command.execute(arrayOf("cancel")) == Forge1122LegacyConfigCommand.Result.CANCELLED)
        check(trace == listOf("pre:14:14") && Fields.online == 14)
        check(slots.getValue(flag).command.execute(arrayOf("true")) == Forge1122LegacyConfigCommand.Result.OFFLINE)
        check(!Fields.later && scope.raw(owner, flag) == listOf("true"))
        check(slots.getValue(strings).command.execute(arrayOf(" \"b\" ")) == Forge1122LegacyConfigCommand.Result.ONLINE)
        check(Fields.list.contentEquals(arrayOf("b")))
    }
}
