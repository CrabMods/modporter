package com.modporter.rules.forge1182to1192

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

class ForgeStaticResourceKeysTest {
    @TempDir lateinit var project: Path
    private val root get() = project.resolve("src/main/java")
    private val rule = "forge-typed-static-resource-key-factory"
    private val ids = """
        package example;
        import net.minecraft.resources.ResourceLocation;
        public final class Entries {
            private static final String OWNER = "example.keys";
            static final ResourceLocation NAME = new ResourceLocation(OWNER, /* name */ "icons/name");
            static final ResourceLocation SAME = new net.minecraft.resources.ResourceLocation(Entries.OWNER,"icons/name");
        }
    """.trimIndent().replace("\n","\r\n")
    private fun write(text:String,name:String="example/Entries.java"):Path {
        val destination = root.resolve(name)
        Files.createDirectories(destination.parent)
        return Files.writeString(destination,text)
    }
    private fun pass(): ForgeStaticResourceKeys {
        val old = System.getProperty("modporter.test.staticKeysOldManifest")
        val target = System.getProperty("modporter.test.staticKeysTargetManifest")
        assumeTrue(old != null && target != null,"Both non-JEI resource-key manifests are required")
        fun sha(path:String) = HexFormat.of().formatHex(
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(Path.of(path)))
        )
        return ForgeStaticResourceKeys(listOf(sha(requireNotNull(old)), old,
            sha(requireNotNull(target)), target).joinToString("\t"))
    }
    @Test fun evidenceCannotBeGuessedOrCombinedWithAnotherCompiler() {
        val path = write(ids)
        for (pass in listOf(ForgeStaticResourceKeys("bad"),ForgeStaticResourceKeys("",true))) {
            assertEquals(setOf(rule),pass.registeredRuleIds)
            assertEquals(rule,pass.apply(project).refusals.single().ruleId)
            assertEquals(ids,Files.readString(path))
        }
    }
    @Test fun distinctFieldsKeepBothEvaluationsAndArgumentTrivia() {
        val p = write(ids)
        val pass = pass()
        val dry = pass.analyze(project)
        assertTrue(dry.refusals.isEmpty(), dry.refusals.toString())
        assertEquals(listOf(rule,rule),dry.acceptedMatches)
        assertEquals(ids,Files.readString(p))
        val result = pass.apply(project)
        assertEquals(1,result.changes.size)
        assertEquals(dry.acceptedMatches,result.acceptedMatches)
        val factory = "net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("
        assertEquals(ids.replace("new ResourceLocation(",factory)
            .replace("new net.minecraft.resources.ResourceLocation(",factory),Files.readString(p))
    }
    @Test fun oneUnsafeKeyHoldsEveryFile() {
        val stable = write(ids)
        val pass = pass()
        for (init in listOf(
            "new ResourceLocation(System.getProperty(\"name\"),\"entry\")",
            "new ResourceLocation(((Provider)null).NAME,\"entry\")",
            "new ResourceLocation(\"UPPER\",\"entry\")",
            "new /* key */ ResourceLocation(\"ns\",\"entry\")",
            "new ResourceLocation(\"hidden:one\")",
            "new ResourceLocation(\"ns\",\"entry\") {}"
        )) {
            val src = """
                package example;
                import net.minecraft.resources.ResourceLocation;
                final class Provider {
                    static final String NAME="test";
                    static final ResourceLocation ID = INIT;
                }
            """.trimIndent().replace("INIT",init)
            val q = write(src,"example/Provider.java")
            val result = pass.apply(project)
            assertTrue(result.refusals.isNotEmpty(), init)
            assertTrue(result.changes.isEmpty())
            assertEquals(ids,Files.readString(stable))
            assertEquals(src,Files.readString(q))
        }
    }
    @Test fun unrelatedOwnersAndExistingFactoriesAreNotChanges() {
        val src = """
            package author;
            class ResourceLocation { ResourceLocation(String ns, String id) {} }
            final class Holder {
                static final ResourceLocation USER = new ResourceLocation("ns","id");
                static final net.minecraft.resources.ResourceLocation EXISTING =
                    net.minecraft.resources.ResourceLocation.fromNamespaceAndPath("ns","known");
            }
        """.trimIndent()
        val p = write(src,"author/Holder.java")
        val result = pass().apply(project)
        assertTrue(result.refusals.isEmpty(),result.refusals.toString())
        assertTrue(result.changes.isEmpty())
        assertEquals(src,Files.readString(p))
    }
}

