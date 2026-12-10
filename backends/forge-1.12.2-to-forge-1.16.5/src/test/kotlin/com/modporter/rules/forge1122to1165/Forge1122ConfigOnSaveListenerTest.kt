package com.modporter.rules.forge1122to1165

import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class Forge1122ConfigOnSaveListenerTest {
    @Test fun `exact On owner native save excludes other receivers phases and event priority changes`(@TempDir tmp: Path) {
        val pinned=System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
        assumeTrue(pinned != null, "Requires exact original Forge source ABI")
        val jar=Forge1122StatePropertiesPass.verifyAbi(requireNotNull(pinned))
        val source=tmp.toRealPath()
        val pkg=Files.createDirectory(source.resolve("spec"))
        val original="""
            package spec;
            import net.minecraftforge.common.config.Configuration;
            import net.minecraftforge.fml.client.event.ConfigChangedEvent.OnConfigChangedEvent;
            import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
            public class NAME {
                private final String owner;
                private final Configuration file;
                public NAME(String own, Configuration cfg) { this.owner = own; this.file = cfg; }
                @SubscribeEvent public void accept(OnConfigChangedEvent event) {
                    if (owner.equals(event.getModID())) file.save();
                }
            }
        """.trimIndent()
        val cases=mapOf(
            "Good" to original,
            "Extra" to original.replace("file.save();","{ file.save(); file.load(); }"),
            "WrongEvent" to original.replace("OnConfigChangedEvent","PostConfigChangedEvent"),
            "Priority" to original.replace("@SubscribeEvent public",
                "@SubscribeEvent(priority=net.minecraftforge.fml.common.eventhandler.EventPriority.LOW) public"),
            "NewReceiver" to original.replace("file.save();","new Configuration().save();"),
            "Hierarchy" to original.replace("class NAME {","class NAME extends java.util.ArrayList<Object> {"),
            "Forged" to original.replace("import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;", ""),
        )
        for ((name,text) in cases) Files.writeString(pkg.resolve("$name.java"),text.replace("NAME",name))
        Files.writeString(pkg.resolve("SubscribeEvent.java"),"package spec; public @interface SubscribeEvent {}")
        val solver=CombinedTypeSolver(JarTypeSolver(jar),JavaParserTypeSolver(source),ReflectionTypeSolver())
        assertEquals("spec/Good.java",Forge1122ConfigOnSaveListener.observe(source,solver,"spec.Good")?.file)
        for (name in cases.keys-"Good") assertNull(runCatching {
            Forge1122ConfigOnSaveListener.observe(source,solver,"spec.$name")
        }.getOrNull(),name)
    }
}
