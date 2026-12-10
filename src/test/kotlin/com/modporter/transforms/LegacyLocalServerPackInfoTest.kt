package com.modporter.core.transforms.structural

import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

internal object LegacyLocalServerPackInfoExamples {
    val source = """
        package alternate.fixture;
        import net.minecraft.server.packs.repository.Pack;
        import net.minecraft.server.packs.repository.PackSource;
        import net.minecraft.server.packs.PackType;
        import net.minecraft.SharedConstants;
        import net.minecraft.world.flag.FeatureFlagSet;
        import net.minecraft.network.chat.Component;
        final class RandomNamespace {
            private static void load(final String id, final Component title) {
                final Pack.Info metadata = new Pack.Info(title, SharedConstants.DATA_PACK_FORMAT, FeatureFlagSet.of(/*keep*/));
                // preserve lazy supplier creation and fixed/required flags
                Pack selected = Pack.create(id, title, false, s -> originalSupplier(s), metadata,
                    PackType.SERVER_DATA, Pack.Position.BOTTOM, true, PackSource.DEFAULT);
                use(selected);
            }
        }
    """.trimIndent()

    val expected = source.replace("Pack.Info","Pack.Metadata")
        .replace("SharedConstants.DATA_PACK_FORMAT",
            "net.minecraft.server.packs.repository.PackCompatibility.forVersion(" +
                "new net.minecraft.util.InclusiveRange<>(SharedConstants.DATA_PACK_FORMAT), " +
                "SharedConstants.getCurrentVersion().getPackVersion(PackType.SERVER_DATA))")
        .replace("FeatureFlagSet.of(/*keep*/)","FeatureFlagSet.of(/*keep*/), java.util.List.of(), false")

    fun positive() {
        assertEquals(expected,LegacyLocalServerPackInfo.migrate(source))
        assertEquals(expected,LegacyLocalServerPackInfo.migrate(expected))
        assertEquals(expected.replace("\n","\r\n"),LegacyLocalServerPackInfo.migrate(source.replace("\n","\r\n")))
        assertEquals(expected.replace("// preserve","\t// 一🐚 preserve"),LegacyLocalServerPackInfo.migrate(
            source.replace("// preserve","\t// 一🐚 preserve")))
        assertEquals(source,LegacyLocalServerPackInfo.migrate(source) { it == "alternate.fixture" })
        val otherNames=source.replace("metadata","manifest").replace("RandomNamespace","SupportClasses")
        assertEquals(expected.replace("metadata","manifest").replace("RandomNamespace","SupportClasses"),
            LegacyLocalServerPackInfo.migrate(otherNames))
    }

    fun unchanged() {
        val candidates=mapOf(
            "wrong side" to source.replace("PackType.SERVER_DATA","PackType.CLIENT_RESOURCES"),
            "same simple name" to source.replace("net.minecraft.server.packs.repository.Pack;","unrelated.Pack;"),
            "field" to source.replace("final Pack.Info metadata = ", "class MetadataOwner { final Pack.Info metadata = ")
                .replace("use(selected);","use(selected); }"),
            "alias" to source.replace("Pack selected", "Pack.Info alias = metadata;\n        Pack selected").replace(", metadata,",", alias,"),
            "escape" to source.replace("use(selected);","use(selected); consume(() -> metadata);"),
            "reassignment" to source.replace("use(selected);","metadata = null; use(selected);"),
            "wrong format" to source.replace("SharedConstants.DATA_PACK_FORMAT","SharedConstants.RESOURCE_PACK_FORMAT") +
                "\n// DATA_PACK_FORMAT",
            "format expression" to source.replace("SharedConstants.DATA_PACK_FORMAT","SharedConstants.DATA_PACK_FORMAT + choose()"),
            "feature evaluation" to source.replace("FeatureFlagSet.of(/*keep*/)","FeatureFlagSet.of(select())"),
            "wrong arity" to source.replace("FeatureFlagSet.of(/*keep*/)","SharedConstants.DATA_PACK_FORMAT, FeatureFlagSet.of(), true"),
            "wrong consumer argument" to source.replace(", metadata,",", metadataCopy,"),
            "control order" to source.replace("Pack selected","mutateState();\n        Pack selected"),
            "condition" to source.replace("final Pack.Info","if (check()) { final Pack.Info").replace("use(selected);","use(selected); }"),
            "conditional call" to source.replace("Pack selected = Pack.create", "Pack selected = check() ? Pack.create").replace("PackSource.DEFAULT);","PackSource.DEFAULT) : null;"),
            "delay or different source" to source.replace("PackSource.DEFAULT","PackSource.BUILT_IN"),
            "non-pure pack id" to source.replace("Pack.create(id,","Pack.create(nextId(),"),
            "non-pure position flags" to source.replace("BOTTOM, true,","BOTTOM, flag(),"),
            "inherited shadow" to source.replace("final class RandomNamespace", "final class RandomNamespace extends ForeignExports"),
            "value shadows native owner" to source.replace("final String id,","final String id, final ForeignPack Pack,"),
            "package prefix shadow" to source.replace("final String id,","final String id, final Something net,"),
            "package lookalike import" to source.replace("import net.minecraft.SharedConstants;", "import some.shared.SharedConstants;"),
            "lookalike type variable" to source.replace("void load(", "<Pack> void load("),
            "unproven method reference supplier" to source.replace("s -> originalSupplier(s)","thing::get"),
            "escape into anonymous class" to source.replace("use(selected);","new Runnable() { public void run() { consume(metadata); } };"),
            "noncanonical upstream pack token" to source.replace("Pack.create(","Pack /*note*/ .create("),
            "literal/comment only" to """
                // Pack.Info value = new Pack.Info(title, SharedConstants.DATA_PACK_FORMAT, FeatureFlagSet.of());
                // Pack selected = Pack.create(id, title, false, x -> pack, value, PackType.SERVER_DATA, Pack.Position.TOP, true, PackSource.DEFAULT);
                final class Owned { String never = "new Pack.Info(...)"; }
            """.trimIndent()
        )
        for ((why,input) in candidates) {
            assertTrue(input != source,why)
            assertEquals(input,LegacyLocalServerPackInfo.migrate(input),why)
        }
    }
}

class LegacyLocalServerPackInfoTest {
    @Test fun `native local declaration preserves metadata and consumer semantics`() =
        LegacyLocalServerPackInfoExamples.positive()

    @Test fun `legacy local declaration is not guessed through unknown owner or consumer`() =
        LegacyLocalServerPackInfoExamples.unchanged()
}
