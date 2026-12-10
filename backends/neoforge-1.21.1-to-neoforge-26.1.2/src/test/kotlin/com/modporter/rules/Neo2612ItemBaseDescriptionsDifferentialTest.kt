package com.modporter.rules

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import com.modporter.rules.neoforge1211to2612.Neo2612GeneratedMixins
import com.modporter.rules.neoforge1211to2612.Neo2612ItemBaseDescriptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.URLClassLoader
import java.nio.file.Path
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class Neo2612ItemBaseDescriptionsDifferentialTest {
    @TempDir lateinit var temp: Path

    private data class Rendered(val access: String, val helper: String, val mixin: String)

    @Test fun `compiled structural model preserves legacy cache identity receiver and null behavior`() {
        val rendered = rendered()
        val expected = compileAndRun("legacy", modelSources(target = false, rendered), "probe.Driver")
        val actual = compileAndRun("target", modelSources(target = true, rendered), "probe.Driver")
        assertEquals(expected, actual)
        assertEquals(
            "primaryTrace:RR|fresh:true|keyIdentity:true|reads:1|descriptionKey:true|" +
                "null:R:java.lang.NullPointerException|separateTrace:RRR|equalDistinct:true|separateKeys:true|separateReads:1,1|finalReads:1",
            actual
        )
    }

    @Test fun `compiled target helper refuses an untransported runtime legacy declaration`() {
        val rendered = rendered()
        val sources = modelSources(target = true, rendered).toMutableMap()
        sources["external/LegacyItem.java"] = """
            package external;
            public class LegacyItem extends net.minecraft.world.item.Item {
                public LegacyItem() { super("item.external.legacy", "Legacy"); }
                protected String getOrCreateDescriptionId() { return "legacy.override"; }
            }
        """
        sources["probe/GuardDriver.java"] = """
            package probe;
            public final class GuardDriver {
                public static String run() {
                    try {
                        com.modporter.generated.example.v2612.item.LegacyItemBaseDescriptions.description(new external.LegacyItem());
                        return "none";
                    } catch (Throwable failure) {
                        return failure.getClass().getName() + ":" + failure.getMessage();
                    }
                }
            }
        """
        assertEquals(
            "java.lang.IllegalStateException:Untransported runtime Item description override: " +
                "external.LegacyItem#getOrCreateDescriptionId",
            compileAndRun("runtime-guard", sources, "probe.GuardDriver")
        )
    }

    @Test fun `compiled target helper ignores private and static legacy names`() {
        val rendered = rendered()
        val sources = modelSources(target = true, rendered).toMutableMap()
        sources["external/PrivateNamedItem.java"] = """
            package external;
            public class PrivateNamedItem extends net.minecraft.world.item.Item {
                public PrivateNamedItem() { super("item.external.private", "Private"); }
                private net.minecraft.network.chat.Component getDescription() { return null; }
                private String getOrCreateDescriptionId() { return "private"; }
            }
        """
        sources["external/StaticNamedItem.java"] = """
            package external;
            public class StaticNamedItem extends net.minecraft.world.item.Item {
                public StaticNamedItem() { super("item.external.static", "Static"); }
                public static net.minecraft.network.chat.Component getDescription() { return null; }
                protected static String getOrCreateDescriptionId() { return "static"; }
            }
        """
        sources["probe/ModifierDriver.java"] = """
            package probe;
            public final class ModifierDriver {
                public static String run() {
                    String privateKey = com.modporter.generated.example.v2612.item.LegacyItemBaseDescriptions
                        .description(new external.PrivateNamedItem()).key();
                    String staticKey = com.modporter.generated.example.v2612.item.LegacyItemBaseDescriptions
                        .description(new external.StaticNamedItem()).key();
                    return privateKey + "|" + staticKey;
                }
            }
        """
        assertEquals(
            "item.external.private|item.external.static",
            compileAndRun("runtime-modifiers", sources, "probe.ModifierDriver")
        )
    }

    @Test fun `reviewed source Item bypasses reflection of an unrelated missing client descriptor`() {
        val clientType = """
            package client;
            public final class OnlyClientType {}
        """
        val knownItem = """
            package external;
            public class KnownClientDescriptorItem extends net.minecraft.world.item.Item {
                public KnownClientDescriptorItem() { super("item.external.known_client_descriptor", "Known client descriptor"); }
                public client.OnlyClientType clientOnly() { return null; }
            }
        """
        val rendered = rendered(mapOf(
            "client/OnlyClientType.java" to clientType,
            "external/KnownClientDescriptorItem.java" to knownItem
        ))
        assertTrue("Set.of(\"external.KnownClientDescriptorItem\")" in rendered.helper, rendered.helper)
        val sources = modelSources(target = true, rendered).toMutableMap()
        sources["client/OnlyClientType.java"] = clientType
        sources["external/KnownClientDescriptorItem.java"] = knownItem
        sources["probe/KnownServerDriver.java"] = """
            package probe;
            public final class KnownServerDriver {
                public static String run() {
                    try {
                        return "description:" +
                            com.modporter.generated.example.v2612.item.LegacyItemBaseDescriptions
                                .description(new external.KnownClientDescriptorItem()).key();
                    } catch (Throwable failure) {
                        return "failure:" + failure.getClass().getName() + ":" + failure.getMessage();
                    }
                }
            }
        """
        assertEquals(
            "description:item.external.known_client_descriptor",
            compileAndRun(
                "runtime-known-client-descriptor",
                sources,
                "probe.KnownServerDriver",
                deniedClasses = setOf("client.OnlyClientType")
            )
        )
    }

    @Test fun `unknown Item exposes only success or the precise unsupported descriptor boundary`() {
        val rendered = rendered()
        assertTrue("private static final Set<String> KNOWN_SOURCE_ITEMS = Set.of();" in rendered.helper, rendered.helper)
        val sources = modelSources(target = true, rendered).toMutableMap()
        sources["client/OnlyClientType.java"] = """
            package client;
            public final class OnlyClientType {}
        """
        sources["external/UnknownClientDescriptorItem.java"] = """
            package external;
            public class UnknownClientDescriptorItem extends net.minecraft.world.item.Item {
                public UnknownClientDescriptorItem() { super("item.external.unknown_client_descriptor", "Unknown client descriptor"); }
                public client.OnlyClientType clientOnly() { return null; }
            }
        """
        sources["probe/UnknownServerDriver.java"] = """
            package probe;
            public final class UnknownServerDriver {
                public static String run() {
                    try {
                        return "description:" +
                            com.modporter.generated.example.v2612.item.LegacyItemBaseDescriptions
                                .description(new external.UnknownClientDescriptorItem()).key();
                    } catch (IllegalStateException failure) {
                        Throwable cause = failure.getCause();
                        return "guard:" + failure.getClass().getName() + ":" + failure.getMessage() +
                            ":cause:" + (cause == null ? "none" : cause.getClass().getName());
                    } catch (Throwable failure) {
                        return "raw:" + failure.getClass().getName() + ":" + failure.getMessage();
                    }
                }
            }
        """
        val result = compileAndRun(
            "runtime-unknown-client-descriptor",
            sources,
            "probe.UnknownServerDriver",
            deniedClasses = setOf("client.OnlyClientType")
        )
        // Unknown classes retain the exact-hook guard. JVMs may resolve unrelated descriptors internally.
        val safe = result == "description:item.external.unknown_client_descriptor"
        val failClosed = result.startsWith(
            "guard:java.lang.IllegalStateException:Cannot inspect runtime Item description hooks for " +
                "external.UnknownClientDescriptorItem#getDescription: java.lang.NoClassDefFoundError"
        ) && result.endsWith(":cause:java.lang.NoClassDefFoundError")
        assertTrue(safe || failClosed, result)
    }

    private fun rendered(additionalSources: Map<String, String> = emptyMap()): Rendered {
        val root = temp.resolve("rendered").createDirectories()
        put(root, "gradle.properties", "mod_id=example\n")
        val api = root.resolve("api")
        put(api, "net/minecraft/network/chat/Component.java", """
            package net.minecraft.network.chat;
            public class Component { public static Component translatable(String key) { return new Component(); } }
        """)
        put(api, "net/minecraft/world/item/Item.java", """
            package net.minecraft.world.item;
            public class Item {
                public Item() {}
                public Item(String descriptionId, String name) {}
                public net.minecraft.network.chat.Component getDescription() {
                    return net.minecraft.network.chat.Component.translatable(getDescriptionId());
                }
                protected String getOrCreateDescriptionId() { return "item.example"; }
                public String getDescriptionId() { return getOrCreateDescriptionId(); }
            }
        """)
        val source = """
            package example;
            class Use {
                net.minecraft.network.chat.Component run(net.minecraft.world.item.Item item) { return item.getDescription(); }
            }
        """.trimIndent()
        val sources = linkedMapOf("example/Use.java" to source).apply { putAll(additionalSources) }
        sources.forEach { (path, text) -> put(root, "src/main/java/$path", text) }

        val solver = CombinedTypeSolver()
        val configuration = ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
            .setSymbolResolver(JavaSymbolSolver(solver))
        solver.add(JavaParserTypeSolver(api, configuration))
        solver.add(JavaParserTypeSolver(root.resolve("src/main/java"), configuration))
        solver.add(ReflectionTypeSolver())
        val parser = JavaParser(configuration)
        val units = sources.values.map { text ->
            LexicalPreservingPrinter.setup(parser.parse(text.trimIndent()).result.orElseThrow())
        }
        val mixins = Neo2612GeneratedMixins()
        val rule = Neo2612ItemBaseDescriptions(root, units, solver, mixins)
        units.forEach { unit -> rule.plan(unit).forEach { it() } }
        assertTrue(units.any { unit -> LexicalPreservingPrinter.print(unit).contains("LegacyItemBaseDescriptions.description(item)") })

        val generated = rule.generated().values
        val access = generated.single { "interface LegacyItemDescriptionAccess" in it }
        val helper = generated.single { "final class LegacyItemBaseDescriptions" in it }
        val mixin = mixins.registered(root).single().source.replace("@PACKAGE@", "generated.mixin")
        return Rendered(access, helper, mixin)
    }

    private fun put(root: Path, name: String, text: String): Path = root.resolve(name).also { file ->
        file.parent.createDirectories()
        file.writeText(text.trimIndent())
    }

    private fun compileAndRun(
        name: String,
        sources: Map<String, String>,
        driver: String,
        deniedClasses: Set<String> = emptySet()
    ): String {
        val root = temp.resolve(name)
        val sourceRoot = root.resolve("src").createDirectories()
        val classes = root.resolve("classes").createDirectories()
        val files = sources.map { (path, source) -> put(sourceRoot, path, source) }
        val diagnostics = ByteArrayOutputStream()
        assertEquals(
            0,
            assertNotNull(ToolProvider.getSystemJavaCompiler()).run(
                null,
                diagnostics,
                diagnostics,
                *(listOf("-encoding", "UTF-8", "-d", classes.toString()) + files.map { it.toString() }).toTypedArray()
            ),
            diagnostics.toString("UTF-8")
        )
        val loader = object : URLClassLoader(arrayOf(classes.toUri().toURL()), null) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> {
                if (name in deniedClasses) throw ClassNotFoundException(name)
                return super.loadClass(name, resolve)
            }
        }
        loader.use {
            return Class.forName(driver, true, loader).getMethod("run").invoke(null) as String
        }
    }

    /**
     * The target fixture inherits the real generated mixin class so javac checks its descriptors and the driver can
     * exercise the merged member shape. This is deliberately not evidence that Sponge Mixin applies it to Minecraft.
     */
    private fun modelSources(target: Boolean, rendered: Rendered): Map<String, String> = buildMap {
        put("net/minecraft/network/chat/Component.java", """
            package net.minecraft.network.chat;
            public class Component {
                private final String key;
                private Component(String key) { this.key = key; }
                public static Component translatable(String key) { return new Component(key); }
                public static Component literal(String value) { return new Component("literal:" + value); }
                public String key() { return key; }
            }
        """)
        if (target) {
            put("com/modporter/generated/example/v2612/item/LegacyItemDescriptionAccess.java", rendered.access)
            put("com/modporter/generated/example/v2612/item/LegacyItemBaseDescriptions.java", rendered.helper)
            put("generated/mixin/LegacyItemDescriptionMixin.java", rendered.mixin)
            put("org/spongepowered/asm/mixin/Mixin.java", """
                package org.spongepowered.asm.mixin;
                @java.lang.annotation.Target(java.lang.annotation.ElementType.TYPE)
                @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)
                public @interface Mixin { Class<?>[] value(); }
            """)
            put("org/spongepowered/asm/mixin/Unique.java", """
                package org.spongepowered.asm.mixin;
                @java.lang.annotation.Target({java.lang.annotation.ElementType.FIELD, java.lang.annotation.ElementType.METHOD})
                @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.CLASS)
                public @interface Unique {}
            """)
            put("net/minecraft/world/item/Item.java", """
                package net.minecraft.world.item;
                public class Item extends generated.mixin.LegacyItemDescriptionMixin {
                    private final String descriptionId;
                    private final net.minecraft.network.chat.Component name;
                    private int descriptionIdReads;
                    public Item(String descriptionId, String name) {
                        this.descriptionId = descriptionId;
                        this.name = net.minecraft.network.chat.Component.literal(name);
                    }
                    public final String getDescriptionId() { descriptionIdReads++; return descriptionId; }
                    public final int descriptionIdReads() { return descriptionIdReads; }
                    public final net.minecraft.network.chat.Component getName() { return name; }
                    @Override public boolean equals(Object other) { return other instanceof Item; }
                    @Override public int hashCode() { return 1; }
                }
            """)
        } else {
            put("net/minecraft/world/item/Item.java", """
                package net.minecraft.world.item;
                public class Item {
                    private final String configuredDescriptionId;
                    private final net.minecraft.network.chat.Component name;
                    private String descriptionId;
                    private int descriptionIdReads;
                    public Item(String descriptionId, String name) {
                        this.configuredDescriptionId = descriptionId;
                        this.name = net.minecraft.network.chat.Component.literal(name);
                    }
                    protected String getOrCreateDescriptionId() {
                        if (descriptionId == null) {
                            descriptionIdReads++;
                            descriptionId = configuredDescriptionId;
                        }
                        return descriptionId;
                    }
                    public String getDescriptionId() { return getOrCreateDescriptionId(); }
                    public net.minecraft.network.chat.Component getDescription() {
                        return net.minecraft.network.chat.Component.translatable(getDescriptionId());
                    }
                    public final int descriptionIdReads() { return descriptionIdReads; }
                    public final net.minecraft.network.chat.Component getName() { return name; }
                    @Override public boolean equals(Object other) { return other instanceof Item; }
                    @Override public int hashCode() { return 1; }
                }
            """)
        }
        val descriptionCall = if (target) {
            "com.modporter.generated.example.v2612.item.LegacyItemBaseDescriptions.description(receiver(item))"
        } else {
            "receiver(item).getDescription()"
        }
        put("probe/Driver.java", """
            package probe;
            public final class Driver {
                private static final StringBuilder TRACE = new StringBuilder();
                private static net.minecraft.world.item.Item receiver(net.minecraft.world.item.Item item) {
                    TRACE.append('R');
                    return item;
                }
                private static net.minecraft.network.chat.Component describe(net.minecraft.world.item.Item item) {
                    return $descriptionCall;
                }
                public static String run() {
                    net.minecraft.world.item.Item firstItem =
                        new net.minecraft.world.item.Item(new String("item.example.a"), "Custom A");
                    TRACE.setLength(0);
                    net.minecraft.network.chat.Component first = describe(firstItem);
                    net.minecraft.network.chat.Component second = describe(firstItem);
                    String primaryTrace = TRACE.toString();

                    TRACE.setLength(0);
                    String nullFailure;
                    try { describe(null); nullFailure = "none"; }
                    catch (Throwable failure) { nullFailure = failure.getClass().getName(); }
                    String nullTrace = TRACE.toString();

                    net.minecraft.world.item.Item equalOne =
                        new net.minecraft.world.item.Item(new String("item.example.b"), "Custom B");
                    net.minecraft.world.item.Item equalTwo =
                        new net.minecraft.world.item.Item(new String("item.example.c"), "Custom C");
                    TRACE.setLength(0);
                    net.minecraft.network.chat.Component one = describe(equalOne);
                    net.minecraft.network.chat.Component two = describe(equalTwo);
                    net.minecraft.network.chat.Component third = describe(firstItem);
                    String separateTrace = TRACE.toString();

                    return String.join("|",
                        "primaryTrace:" + primaryTrace,
                        "fresh:" + (first != second && second != third),
                        "keyIdentity:" + (first.key() == second.key() && second.key() == third.key()),
                        "reads:" + firstItem.descriptionIdReads(),
                        "descriptionKey:" + (first.key().equals("item.example.a") && first.key() != firstItem.getName().key()),
                        "null:" + nullTrace + ":" + nullFailure,
                        "separateTrace:" + separateTrace,
                        "equalDistinct:" + (equalOne != equalTwo && equalOne.equals(equalTwo)),
                        "separateKeys:" + (one.key().equals("item.example.b") && two.key().equals("item.example.c") && one.key() != two.key()),
                        "separateReads:" + equalOne.descriptionIdReads() + "," + equalTwo.descriptionIdReads(),
                        "finalReads:" + firstItem.descriptionIdReads());
                }
            }
        """)
    }
}
