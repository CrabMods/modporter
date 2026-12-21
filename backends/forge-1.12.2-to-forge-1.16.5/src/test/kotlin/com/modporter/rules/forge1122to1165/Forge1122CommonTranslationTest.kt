package com.modporter.rules.forge1122to1165

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1122CommonTranslationTest {
    @TempDir lateinit var root: Path
    private val java get() = root.resolve("src/main/java")
    private val lang get() = root.resolve("src/main/resources/assets/text/lang/en_us.lang")
    private val sdk get() = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV)
    private val client get() = System.getenv(Forge1122ProjectVariantsPass.NEW_CLIENT)
    private val server get() = System.getenv(CommonTranslationAbi.SERVER)
    private val bus get() = System.getProperty("modporter.test.forge1165.eventBusJar")
    private val code = """
        package sample;
        import net.minecraft.util.text.translation.I18n;
        public final class Labels {
            // kept verbatim
            public static String plain(String id) { return I18n.translateToLocal(id); }
            public static String render(String id, Object... values) {
                return I18n.translateToLocalFormatted(id, values);
            }
        }
    """.trimIndent().replace("\n", "\r\n")
    private val observer = "package sample; import net.minecraftforge.fml.common.eventhandler.SubscribeEvent; " +
        "class Receiver { @SubscribeEvent public void receive(Object event) {} }"

    private fun write(path: Path, value: String): Path {
        Files.createDirectories(path.parent)
        return Files.writeString(path, value)
    }
    private fun pass(): Forge1122CommonTranslationPass {
        assumeTrue(sdk != null && client != null && server != null, "Pinned common language inputs are required")
        return Forge1122CommonTranslationPass(Forge1122CommonTranslationPass.MODE)
    }

    private class Check(private val action: () -> Unit) : Forge1122ProjectResourcesPass() {
        override val name = "Late graph observation"
        override val order = 116
        override val scopes = listOf(Scope("test.late") {
            Plan(emptyList(), null, { installed, _ -> if (installed) action() }, { it() })
        })
    }

    private fun group(late: (() -> Unit)? = null): Forge1122ProjectResourcesPass {
        assumeTrue(bus != null)
        return Forge1122ProjectResourcesPass.combine(listOfNotNull(
            pass(), SubscriptionProjectRole(Forge1122NativeEventAnnotationPass(sdk, bus)),
            Forge1122ProjectLanguagesPass("closed", sdk), late?.let(::Check)))
    }

    @Test fun directCommonHelpersKeepTheirContractAndReceiveNoClientImport() {
        val file = write(java.resolve("sample/Labels.java"), code)
        val visitor = pass()
        assertEquals(3, visitor.analyze(root).changes.size)
        assertEquals(code, Files.readString(file))
        val result = visitor.apply(root)
        assertEquals(3, result.changes.size)
        assertEquals(Forge1122CommonTranslationPass.RULE, result.acceptedMatches.single())
        val target = Files.readString(file)
        assertTrue(target.contains("// kept verbatim\r\n") && !target.replace("\r\n", "").contains('\n'))
        assertTrue(target.contains("import net.minecraft.util.text.LanguageMap;"))
        assertFalse(target.contains("I18n") || target.contains("client."))
        assertTrue(target.contains("return String.format(template, values);"))
        assertTrue(target.contains("catch (java.util.IllegalFormatException failure)"))
        assertTrue(target.indexOf("final String template =") in 0 until target.indexOf("try {"))
        assertTrue(visitor.apply(root).changes.isEmpty())
    }

    @Test fun expressionsMixedOwnersAndAliasesCannotBeWidenedIntoForwarders() {
        val visitor = pass()
        for (bad in listOf(
            code.replace("Local(id)", "Local(id.trim())"),
            code.replace("translateToLocal(id)", "translateToFallback(id)"),
            code.replace("Object...", "Object[]"),
            code.replace("String id", "String language").replace("(id", "(language"),
            code.replace("I18n.translateToLocal(id)", "((I18n)null).translateToLocal(id)"),
            code.replace("I18n.translateToLocal(id)", "I18n.translateToLocal(/* keep */id)"),
            code.replace("I18n;", "*;"),
            code.replace("Labels {", "Labels { static final int I18n=1;"),
            code.replace("translation.I18n", "translation.I18\\u006e")
        )) {
            val file = write(java.resolve("sample/Labels.java"), bad)
            val result = visitor.apply(root)
            assertTrue(result.changes.isEmpty() && result.refusals.isNotEmpty(), bad)
            assertEquals(bad, Files.readString(file))
        }
    }

    @Test fun sourceOrTargetPeerInAnUnexpectedFileCannotAdoptANativeOwner() {
        val file = write(java.resolve("sample/Labels.java"), code)
        val visitor = pass()
        for (type in listOf("net.minecraft.util.text.translation.I18n", "net.minecraft.util.text.LanguageMap",
            "sample.String", "sample.LanguageMap", "java.util.IllegalFormatException")) {
            write(java.resolve("other/Unrelated.java"),
                "package " + type.substringBeforeLast('.') + "; class " + type.substringAfterLast('.') + " {}")
            assertTrue(visitor.apply(root).refusals.isNotEmpty(), type)
            assertEquals(code, Files.readString(file))
        }
    }

    @Test fun changedReadOnlyPeerAtTheCommitBoundaryUnwindsBothJavaRolesAndLanguage() {
        val helper = write(java.resolve("sample/Labels.java"), code)
        val event = write(java.resolve("sample/Receiver.java"), observer)
        val peer = write(java.resolve("sample/Extra.java"), "package sample; class Extra {}")
        write(lang, "example.name=ready\n")
        val json = lang.resolveSibling("en_us.json")
        var visited = false
        val result = group {
            assertTrue(Files.readString(helper).contains("LanguageMap.getInstance()"))
            assertTrue(Files.readString(event).contains("net.minecraftforge.eventbus.api"))
            assertTrue(Files.isRegularFile(json))
            write(peer, "package sample; class Extra { int external; }")
            visited = true
        }.apply(root)
        assertTrue(visited)
        assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
        assertEquals(code, Files.readString(helper))
        assertEquals(observer, Files.readString(event))
        assertTrue(Files.readString(peer).contains("external"))
        assertFalse(Files.exists(json))
    }

    @Test fun anInactiveFirstReaderCannotLoseTheNextReadersJavaWrites() {
        val event = write(java.resolve("sample/Receiver.java"), observer)
        val result = group().apply(root)
        assertEquals(1, result.changes.size)
        assertEquals(Forge1122NativeEventAnnotationPass.RULE, result.acceptedMatches.single())
        assertTrue(Files.readString(event).contains("net.minecraftforge.eventbus.api"))
    }

    @Test fun neitherClientNorServerCanStandForTheOther() {
        val file = write(java.resolve("sample/Labels.java"), code)
        pass()
        for (abi in listOf(CommonTranslationAbi(sdk, server, server), CommonTranslationAbi(sdk, client, client),
            CommonTranslationAbi(sdk, client, null))) {
            val result = Forge1122CommonTranslationPass(Forge1122CommonTranslationPass.MODE, abi).apply(root)
            assertTrue(result.refusals.isNotEmpty() && result.changes.isEmpty())
            assertEquals(code, Files.readString(file))
        }
    }
}
