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
            @JvmField var later = false
            @JvmField var list = arrayOf("x")
        }
    }

    @Test fun `scope folds lookup only and refuses unsupported storage before applying fields`() {
        Fields.online=9;Fields.later=false;Fields.list=arrayOf("x")
        val owner=Forge1122DynamicConfigSession.Scope("fixture","cfg")
        val a=Forge1122DynamicConfigSession.Key("Type","Value")
        val b=Forge1122DynamicConfigSession.Key("Type","later")
        val c=Forge1122DynamicConfigSession.Key("Type","list")
        val field=Fields::class.java
        val specs=listOf(
            Forge1122ReflectedConfigScope.Declared(field.getField("online"),a.category,a.name,true),
            Forge1122ReflectedConfigScope.Declared(field.getField("later"),b.category,b.name,false),
            Forge1122ReflectedConfigScope.Declared(field.getField("list"),c.category,c.name,true))
        val numeric=Forge1122ReflectedConfigScope.Raw("INTEGER",false,listOf("10"),true)
        val bad=Forge1122ReflectedConfigScope.Raw("INTEGER",false,listOf("2"),true)
        assertThrows<IllegalArgumentException> {
            Forge1122ReflectedConfigScope.initialize(owner,field,specs,mapOf(a to numeric,b to bad)) {error("unexpected parse")}
        }
        check(Fields.online==9)
        val bool=Forge1122ReflectedConfigScope.Raw("BOOLEAN",false,listOf("true"),true)
        val quoted=Forge1122ReflectedConfigScope.Raw("STRING",true,listOf(" \"duplicate\" ","\"duplicate\""),false)
        val ok=Forge1122ReflectedConfigScope.initialize(owner,field,specs,mapOf(a to numeric,b to bool,c to quoted)){ error("unexpected parse") }
        check(Fields.online==10 && Fields.later && Fields.list.contentEquals(arrayOf("duplicate","duplicate")))
        check(ok.keyForLookup(owner,"TYPE","value")==a && ok.raw(owner,c)==quoted.tokens)
        check(ok.keyForLookup(owner.copy(modId="foreign"),"Type","Value")==null &&
            ok.raw(owner,Forge1122DynamicConfigSession.Key("Type","unknown"))==null)
    }
}
