package com.modporter.rules.backport

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class Forge1192TranslationFallbackTest {
    @TempDir lateinit var root: Path
    private val pass = Forge1192TranslationFallback
    private val full = "net.minecraft.network.chat.Component"
    private val simple = "Component"
    private val method = "translatableWithFallback"
    private val api = "import $full;"
    private val call = "$simple.$method"
    private val ordinary = "$simple.translatable"
    private val module = "src/main/java"
    private val defaultCall = "$call(key, null)"

    private fun put(path: String, text: String): Path =
        root.resolve(path).also { it.parent.createDirectories(); it.writeText(text) }

    private fun source(value: String = defaultCall, imports: String = api, before: String = "") =
        """package words;
            |$imports
            |public class Texts {
            |    $before
            |    static Object message(String key, String other, Object[] args) {
            |        return $value;
            |    }
            |}
        """.trimMargin()

    private fun check(before: String, after: String = before, edits: Int = 0, holds: Int = 0) {
        val file = put("$module/words/Texts.java", before)
        val report = pass.analyze(root)
        assertEquals(before, file.readText())
        assertTrue(report.errors.isEmpty() && report.skipped.isEmpty() && report.fallbacks.isEmpty(), report.toString())
        assertEquals(edits, report.changes.size, report.toString())
        assertEquals(holds, report.refusals.size, report.toString())
        assertEquals(report, pass.apply(root))
        assertEquals(after, file.readText())
        if (edits > 0) {
            val again = pass.analyze(root)
            assertTrue(again.refusals.isEmpty() && again.changes.isEmpty())
        }
    }

    private fun replace(before: String, after: String, edits: Int = 2) =
        check(source(before), source(after), edits)

    private fun refuse(text: String) = check(text, holds = 1)

    @Test fun keyOnly() {
        replace(defaultCall, "$ordinary(key)")
    }

    @Test fun explicitlySuppliedArrayRemainsOneArgument() {
        replace("$call(key, null, args)", "$ordinary(key, args)")
    }

    @Test fun preserveObjectCastThatForcesWrapping() {
        replace("$call(key, null, (Object) args)", "$ordinary(key, (Object) args)")
    }

    @Test fun preserveArrayCastIncludingNull() {
        replace("$call(key, null, (Object[]) null)", "$ordinary(key, (Object[]) null)")
    }

    @Test fun preserveBoxingAndSpreadOrder() {
        replace("$call(key, null, 42, args, other)", "$ordinary(key, 42, args, other)")
    }

    @Test fun keyAndArgumentReadsStayInPlace() {
        replace("$call(key.trim(), null, args[0], args[1])", "$ordinary(key.trim(), args[0], args[1])")
    }

    @Test fun nestedVarargFactoryGetsIndependentEdits() {
        replace("$call(other, null, $defaultCall)", "$ordinary(other, $ordinary(key))", 4)
    }

    @Test fun nestedKeyFactoryKeepsTheInnerDelimiter() {
        replace("$call($defaultCall.getString(), null)", "$ordinary($ordinary(key).getString())", 4)
    }

    @Test fun qualifiedCallDoesNotAddAnImport() {
        check(source("$full.$method(key, null)", ""), source("$full.translatable(key)", ""), 2)
    }

    @Test fun preserveScopeAndMethodComments() {
        replace("Component /* left */ . $method /* right */ (key, null)",
            "Component /* left */ . translatable /* right */ (key)")
    }

    @Test fun keepTrailingCommentAndNextComma() {
        replace("$call(key, null /* keep */, other)", "$ordinary(key /* keep */, other)")
    }

    @Test fun tabsAndCrLfStayIntact() {
        val before = source("\t$call(key\t,\tnull)").replace("\n", "\r\n")
        val after = source("\t$ordinary(key)").replace("\n", "\r\n")
        check(before, after, 2)
    }

    @Test fun noInventedDefaultText() = refuse(source("$call(key, \"missing\")"))
    @Test fun emptyStringIsNotNull() = refuse(source("$call(key, \"\")"))
    @Test fun namedFallbackStillMatters() = refuse(source("$call(key, other)"))
    @Test fun doNotLoseSideEffectsOrExceptions() = refuse(source("$call(key, other.trim(), args)"))
    @Test fun castNullIsNotTheLiteralProfile() = refuse(source("$call(key, (String) null)"))
    @Test fun preserveFallbackParentheses() = refuse(source("$call(key, (null))"))
    @Test fun incompleteArity() = refuse(source("$call(key)"))
    @Test fun explicitTypeArgument() = refuse(source("$simple.<String>$method(key, null)"))
    @Test fun delimiterComment() = refuse(source("$call(key, /* why */ null)"))
    @Test fun keyComment() = refuse(source("$call(key /* why */, null)"))
    @Test fun lineComment() = refuse(source("$call(key, // keep\n                null)"))
    @Test fun preservePhysicalLineNumbers() = refuse(source("$call(key,\n                null)"))
    @Test fun conditionalFallbackBlocksBothCallsInFile() =
        refuse(source("key == other ? $defaultCall : $call(key, other)"))

    @Test fun memberTypeMasksNativeImport() =
        refuse(source(before = "static class Component {}"))

    @Test fun fieldMasksNativeImport() =
        refuse(source(before = "static Object Component;"))

    @Test fun parameterMasksNativeImport() =
        refuse(source().replace("Object[] args", "Object Component"))

    @Test fun qualifiedNameCanBeMaskedByValue() =
        refuse(source("$full.$method(key, null)", "", "static Object net;"))

    @Test fun importedTypeCanMaskAPackageHead() =
        refuse(source("$full.$method(key, null)", "import other.net;"))

    @Test fun anonymousClassScope() =
        refuse(source(before = "static Object value = new Object() {};"))

    @Test fun inheritedMembersUnproven() =
        refuse(source().replace("class Texts", "class Texts extends Parent"))

    @Test fun staticWildcardMayBringInAReceiver() =
        refuse(source(imports = "$api\nimport static peers.Sources.*;"))

    @Test fun unqualifiedStaticUse() =
        refuse(source("$method(key, null)", "import static $full.*;"))

    @Test fun staticImportEvenWithoutCalls() =
        refuse(source("key", "import static $full.$method;"))

    @Test fun onDemandTypeImport() =
        refuse(source(imports = "import net.minecraft.network.chat.*;"))

    @Test fun boundSignatureRequiresSeparateProof() =
        refuse(source("Component::$method").replace("static Object", "static java.util.function.BiFunction<String,String,Object>"))

    @Test fun malformedSiblingMakesBindingIncomplete() {
        put("$module/unresolved/One.java", "package unresolved; class One { unparsed ?;")
        refuse(source())
    }

    @Test fun siblingTypeMasksComponent() {
        put("$module/words/Component.java", "package words; final class Component {}")
        refuse(source())
    }

    @Test fun projectCounterpartOfSdkFactory() {
        put("$module/net/minecraft/network/chat/Component.java", "package net.minecraft.network.chat; interface Component {}")
        refuse(source())
    }

    @Test fun possibleTranslationExtension() {
        put("$module/other/Hook.java", "package other; @Mixin($full.class) class Hook {}")
        refuse(source())
    }

    @Test fun alreadyUsesLegacyFactory() = check(source("$ordinary(key, args)"))
    @Test fun commentAndStringAreNotReferences() = check(source("\"$defaultCall\"", before = "// $defaultCall"))
    @Test fun userDefinedComponentViaExplicitImport() = check(source(imports = "import peers.Component;"))
    @Test fun fullyQualifiedProjectFactoryEvenBesideStockImport() = check(source("other.$defaultCall"))
    @Test fun independentMethodReference() = check(source("Texts::$method"))
    @Test fun bareProjectMethod() = check(source("$method(key, other)"))
    @Test fun projectFactoryOnAnInstance() = check(source("key.$method(key, other)"))
}
