package com.modporter.rules.backport

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue

class Forge1192VerifiedProviderClosureTest {
    private val dependency = "independent.provider.MissingBase"
    private val templateOwner = "generated.recipe.BackportProvider"
    private val template = "package generated.recipe; public class BackportProvider {}"

    private fun graph(prefix: String): Pair<Map<String,String>, Forge1192ProviderGraph.Snapshot> {
        val sources = mapOf(
            "$prefix.Root" to "package $prefix; import $dependency; public class Root extends MissingBase {}",
            "$prefix.Leaf" to "package $prefix; public class Leaf extends Root {}")
        return sources to checkNotNull(Forge1192ProviderGraph.identify(
            sources, setOf(dependency), dependency, emptyMap(), emptySet()))
    }

    @Test fun providerAdapterHasNoSplitPackageAcrossIndependentConsumers() {
        val (one, left)=graph("consumerone.data")
        val (two, right)=graph("consumertwo.data")
        assertEquals(setOf("consumerone.data.Root"),left.roots)
        assertEquals(one.keys,left.descendants)
        val a=checkNotNull(Forge1192ProviderGraph.relocate(template,templateOwner,left,one.keys))
        val b=checkNotNull(Forge1192ProviderGraph.relocate(template,templateOwner,right,two.keys))
        assertNotEquals(a.owner.substringBeforeLast('.'),b.owner.substringBeforeLast('.'))
        assertTrue(a.owner.startsWith("consumerone.data.modportergen_"))
        assertTrue(b.owner.startsWith("consumertwo.data.modportergen_"))
        assertNull(Forge1192ProviderGraph.relocate(template,templateOwner,left,one.keys+a.owner))
    }

    @Test fun sameNamedSourceDependencyCannotBeUsedAsTheMissingBinaryAuthority() {
        val (one,_) = graph("consumerone.data")
        val source=one+(dependency to "package independent.provider; public class MissingBase {}")
        assertNull(Forge1192ProviderGraph.identify(source,setOf(dependency),dependency,emptyMap(),emptySet()))
    }

    private val launcher = """
        package example.datagen;
        import net.minecraft.data.PackOutput;
        import net.minecraft.data.DataGenerator;
        import net.minecraftforge.data.event.GatherDataEvent;
        public class Startup {
            public static void data(GatherDataEvent event) {
                DataGenerator generator = event.getGenerator();
                PackOutput output = generator.getPackOutput();
                generator.addProvider(event.includeServer(), new Recipes(output));
            }
        }
    """.trimIndent()
    private val leaf="example.datagen.Recipes"
    private val owners=setOf(leaf,"example.datagen.Startup")

    @Test fun deadPackBindingIsRemovedOnlyAfterTheOwnedEdgeIsRewritten() {
        val changed=checkNotNull(Forge1192VerifiedDatagenLauncherEdge.rewrite(launcher,leaf,owners))
        assertTrue(changed.contains("generator.addProvider(event.includeServer(), new Recipes(generator));"))
        assertFalse(changed.contains("PackOutput"))
        val mixed=launcher.replace("new Recipes(output));","new Recipes(output));\n        consume(output);")
        val retained=checkNotNull(Forge1192VerifiedDatagenLauncherEdge.rewrite(mixed,leaf,owners))
        assertTrue(retained.contains("new Recipes(generator)"))
        assertTrue(retained.contains("PackOutput output = generator.getPackOutput();"))
        assertTrue(retained.contains("consume(output);"))
    }

    @Test fun unknownCallbackGateAndUnrequestedProfileStayHeld() {
        assertNull(Forge1192VerifiedDatagenLauncherEdge.rewrite(
            launcher.replace("event.includeServer()","unproved()"),leaf,owners))
        assertFalse(Forge1192ProviderClosurePass.requested(null,null))
        assertFalse(Forge1192ProviderClosurePass.requested(" ",""))
        assertTrue(Forge1192ProviderClosurePass.requested("only-path",null))
    }
}
