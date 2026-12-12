package com.modporter.core.transforms.structural

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test

class LegacyJavaFmlActiveBusMigrationTest {
    @Test fun registeredBackendKeepsJavaFmlReceiversAndMetadata() {
        fixture(Files.createTempDirectory("modporter-active-javafml-"))
    }

    @Test fun exactLexicalFieldsDoNotSeeSiblingDeclarations() {
        verifyLexicalRegisterFields()
    }

    @Test fun refusesUnownedMetadataAndProjectCalls() {
        negatives(Files.createTempDirectory("modporter-active-javafml-neg-"))
    }

    internal fun fixture(project: Path) {
        val txt = document("javafml")
        val def = put(project, "src/main/resources/META-INF/neoforge.mods.toml", txt)
        val root = put(project, "src/main/java/neutral/Entry.java", entry())
        val hook = put(project, "src/main/java/neutral/Hooks.java", registration())
        val untouched = put(project, "src/main/java/neutral/Unrelated.java", "package neutral; class Unrelated {}")
        val java = inventory(project)
        val generated = project.resolve("src/main/java/com/modporter/generated/neutral/compat/LegacyJavaFmlModBus.java")
        val preview = StructuralRefactorPass().analyze(project)
        check(preview.changes.any { it.ruleId == RULE && it.file == hook }) { preview.errors }
        check(!Files.exists(generated) && Files.readString(def) == txt && Files.readString(hook) == java.getValue(hook))
        val result = StructuralRefactorPass().apply(project)
        check(result.changes.count { it.ruleId == RULE && it.file == hook } == 1) { result.errors }
        val after = Files.readString(hook)
        check("public static void register()" in after && "com.modporter.generated.neutral.compat.LegacyJavaFmlModBus.current()" in after)
        check("modporterLegacySubscriber0 = Empty.class" in after && ".register(Handler.class)" in after)
        check("FMLJavaModLoadingContext" !in after && "registry.register(" in after)
        check(Files.readString(root) == java.getValue(root) && Files.readString(untouched) == java.getValue(untouched))
        check(Files.readString(def) == txt)
        val generatedBytes = Files.readString(generated)
        check("getActiveContainer()" in generatedBytes && "setActiveContainer(" !in generatedBytes)
        check("static IEventBus current()" in generatedBytes && "NeoForge.EVENT_BUS" !in generatedBytes)
        check(StructuralRefactorPass().apply(project).changes.none { it.ruleId.startsWith(RULE) })
        check(Files.readString(generated) == generatedBytes)
    }

    internal fun verifyLexicalRegisterFields() {
        val text = """
            package neutral;
            import net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.neoforged.neoforge.registries.DeferredRegister;
            final class Hooks {
                static final DeferredRegister<Object> ALPHA = makeRegistry();
                static class Other {
                    static final Object ALPHA = aDifferentScope();
                }
                static class Inner {
                    static void register() {
                        ALPHA.register(FMLJavaModLoadingContext.get().getModEventBus());
                    }
                }
            }
        """.trimIndent()
        val packageName = "com.modporter.generated.neutral.compat"
        val converted = checkNotNull(LegacyJavaFmlRegistrationMigration.plan(text, packageName))
        check(converted.registrations == 1 && "static final Object ALPHA = aDifferentScope();" in converted.java)
        check("ALPHA.register($packageName.LegacyJavaFmlModBus.current());" in converted.java)
        val wrong = listOf(
            text.replace("static class Inner {", "static class Inner { static final Object ALPHA = another();"),
            text.replace("static void register() {", "static void register() { Object ALPHA = other();"),
            text.replace("static void register() {", "static void register(Object ALPHA) {"),
            text.replace("static class Inner {", "static class Inner extends Foreign {"),
            text.replace("final class Hooks {", "final class Hooks extends Foreign {"),
            text.replace("static final DeferredRegister<Object> ALPHA", "static DeferredRegister<Object> ALPHA"),
            text.replace("net.neoforged.neoforge.registries.DeferredRegister", "thirdparty.DeferredRegister")
        )
        for ((i, candidate) in wrong.withIndex()) {
            check(LegacyJavaFmlRegistrationMigration.plan(candidate, packageName) == null) { "wrong lexical field shape $i" }
        }
    }

    internal fun negatives(total: Path) {
        val valid = document("javafml")
        check(JavaFmlOwnedModDescriptor.parse(valid) == "neutral")
        val denied = listOf(
            document("kotlinforforge"), document("lowcodefml"),
            valid.replace("modLoader='javafml'", "#modLoader='javafml'"),
            valid.replace("modLoader='javafml'", "modLoader='other'\nmodLoader='javafml'"),
            valid.replace("modLoader='javafml'", "description='''\nmodLoader='javafml'\n'''"),
            valid.replace("modLoader='javafml'", "modLoader=\"\${loader}\""),
            valid.replace("modLoader='javafml'", "[other]\nmodLoader='javafml'"),
            valid.replace("modId='neutral'", "modId='neutral'\nmodId='another'"),
            valid + "\n[[mods]]\nmodId='another'\n", valid + "\n[mods]\nfoo='bar'\n",
            valid.replace("modId='neutral'", "modId='neutral'\ndescription='''\nunterminated"),
            valid.replace("modId='neutral'", "modId='?'")
        )
        for ((idx, d) in denied.withIndex()) check(JavaFmlOwnedModDescriptor.parse(d) == null) { "descriptor $idx" }
        val cases = listOf(
            Triple("wrong-loader", document("kotlinforforge"), entry()),
            Triple("foreign-annotation", valid, entry().replace("net.neoforged.fml.common.Mod", "other.Mod")),
            Triple("unowned-call", valid, entry().replace("Hooks.register();", "async(() -> Hooks.register());")),
            Triple("wrong-meta", valid.replace("modId='neutral'", "modId='not_neutral'"), entry()),
            Triple("mixed-registration-owner", valid, entry())
        )
        for ((key, descriptor, root) in cases) {
            val folder = total.resolve(key)
            val metadata = put(folder, "src/main/resources/META-INF/neoforge.mods.toml", descriptor)
            put(folder, "src/main/java/neutral/Entry.java", root)
            if (key == "mixed-registration-owner") {
                put(folder, "src/main/java/neutral/Hooks.java",
                    registration().replace("DeferredRegister<Object> registry", "Object registry"))
            } else put(folder, "src/main/java/neutral/Hooks.java", registration())
            val before = inventory(folder)
            check(JavaFmlActiveBusMigration.planAndApply(folder, before, false).isEmpty()) { key }
            check(before == inventory(folder) && descriptor == Files.readString(metadata))
        }
        val collision = total.resolve("collision")
        put(collision, "src/main/resources/META-INF/neoforge.mods.toml", valid)
        put(collision, "src/main/java/neutral/Entry.java", entry())
        put(collision, "src/main/java/neutral/Hooks.java", registration())
        val generated = put(collision, "src/main/java/com/modporter/generated/neutral/compat/LegacyJavaFmlModBus.java", "// outside ownership")
        val same = inventory(collision)
        check(JavaFmlActiveBusMigration.planAndApply(collision, same, false).isEmpty() && inventory(collision) == same)
        check(Files.readString(generated) == "// outside ownership")
    }

    companion object {
        const val RULE = "struct-legacy-javafml-active-bus"
        fun put(project: Path, path: String, txt: String): Path = project.resolve(path).also {
            Files.createDirectories(it.parent); Files.writeString(it, txt)
        }
        fun inventory(project: Path): Map<Path, String> = Files.walk(project.resolve("src/main/java")).use { paths ->
            paths.filter { Files.isRegularFile(it) && it.toString().endsWith(".java") }.sorted()
                .toList().associateWith(Files::readString)
        }
        fun document(loader: String) = "modLoader='$loader'\nloaderVersion='[1,)'\nlicense='MIT'\n[[mods]]\nmodId='neutral'\n"
        fun entry(): String = """
            package neutral;
            import net.neoforged.fml.ModContainer;
            import net.neoforged.fml.common.Mod;
            import net.neoforged.bus.api.IEventBus;
            @Mod("neutral")
            public class Entry {
                public Entry(IEventBus bus, ModContainer owner) { Hooks.register(); }
            }
        """.trimIndent()
        fun registration(): String = """
            package neutral;
            import net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext;
            import net.neoforged.neoforge.registries.DeferredRegister;
            public final class Hooks {
                static final DeferredRegister<Object> registry = makeRegistry();
                public static void register() {
                    FMLJavaModLoadingContext.get().getModEventBus().register(Empty.class);
                    FMLJavaModLoadingContext.get().getModEventBus().register(Handler.class);
                    registry.register(FMLJavaModLoadingContext.get().getModEventBus());
                }
                static class Empty {}
                static class Handler { static void notEmpty() {} }
            }
        """.trimIndent()
    }
}
