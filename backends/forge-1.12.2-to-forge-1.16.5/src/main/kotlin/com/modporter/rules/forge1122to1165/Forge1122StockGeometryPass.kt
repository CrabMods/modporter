package com.modporter.rules.forge1122to1165

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/** A separate, opt-in stock MCP compiler contract. Never a replacement for a named Forge SDK. */
internal class Forge1122StockGeometryPass(
    private val mode: String,
    private val old: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val client: String? = System.getenv(CLIENT),
    private val server: String? = System.getenv(SERVER),
    private val guava: String? = System.getenv(GUAVA),
    private val atClient: String? = System.getenv(StockDirectionAccess.CLIENT),
    private val atServer: String? = System.getenv(StockDirectionAccess.SERVER),
) : Forge1122ProjectResourcesPass() {
    override val name = "Forge 1.12.2 integral vector carriers and enum offsets"
    override val order = 108
    private val shared = mode == SHARED_MODE
    private val role = if (shared) TABLE_RULE else RULE
    override val scopes = buildList {
        add(Scope(role, "src/main/java", ::prepare))
        if (shared) add(Scope(StockDirectionDirective.RULE, "src/main/resources/META-INF", ::access))
    }

    private fun access(module: Path): Plan {
        val directive = StockDirectionDirective(module)
        val file = directive.file
        val changes = if (directive.present) emptyList() else listOf(
            Change(file, 1, "Expose the target native ordinal array, retaining static and final",
                "absent", StockDirectionDirective.TEXT.trim(), Confidence.HIGH, StockDirectionDirective.RULE),
        )
        val assets = if (directive.present) Assets(setOf(file)) else Assets(emptySet(), setOf(file))
        return Plan(changes, ReportNote("Shared direction table access",
            "Use this exact access transformer in ForgeGradle as well as the packaged META-INF resource. " +
                "This does not modify the build script or prove patched Forge linkage."),
            { installed, _ -> directive.verify(installed) }, directive::install, assets = assets,
            checkPack = { _, installed -> directive.verify(installed) })
    }

    private data class Inputs(val old: Path, val client: Path, val server: Path, val guava: Path)

    private fun verified() = Inputs(
        StockResourceFiles.checked(old,
            "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d", "named Forge 2859 client ABI"),
        StockResourceFiles.checked(client,
            "b4905b126c0ed1ef97b2f1f92ed48af00c2c157b5c740f4531b617d4d558ce48", "stock MCP client projection"),
        StockResourceFiles.checked(server,
            "a886f3e7f1403de0d017109188430e70400d03a32e8256c6ffc80945de05f4d5", "stock MCP server projection"),
        StockResourceFiles.checked(guava,
            "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480", "publisher Guava 21.0"),
    )

    private fun prepare(module: Path): Plan {
        require(shared || mode == MODE && atClient == null && atServer == null) {
            "Use the explicit $SHARED_MODE profile with both direction access controls, or $MODE without them"
        }
        require(System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV) == null &&
            System.getenv(PinnedSourceBinaryAbi.ENV) == null) { "Unclosed geometry source dependency" }
        val root = module.toRealPath().resolve("src/main/java")
        val pins = verified()
        val controls = if (shared) StockDirectionAccess.capture(atClient, atServer) else emptyList()
        val targets = if (shared) controls.map { it.path } else listOf(pins.client, pins.server)
        val graph = NativeSubscriptionCohort(root) {
            require(verified() == pins)
            controls.forEach { it.verify() }
        }
        val mapped = linkedSetOf<Path>()
        val selected = linkedSetOf<Path>()
        for (file in graph.paths) {
            val source = graph.read(file).decodeToString(throwOnInvalidSequence = true)
            require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(source) &&
                source.codePoints().noneMatch(Character::isIdentifierIgnorable)) {
                "Geometry attribution requires literal, canonical Java identifiers: $file"
            }
            if (shared && REPLACEMENTS.containsMatchIn(source)) {
                require(source.length <= 65536) { "Oversized projected geometry owner" }
                mapped.add(file)
            }
            if (LEGACY.containsMatchIn(source)) {
                require(source.length <= 65536 && !REPLACEMENTS.containsMatchIn(source)) {
                    "Oversized or mixed geometry owner: $file"
                }
                selected.add(file)
            }
        }
        if (selected.isEmpty() && !shared) return Plan.sources(graph, NOTE)
        if (shared && selected.isEmpty()) {
            require(StockDirectionDirective(module).present && mapped.isNotEmpty()) {
                "A new AT needs an attributed legacy table read or alias"
            }
        }
        Forge1122NativeOwnerSourceGuard.check(root, PROTECTED)
        val originals = graph.compilerInputs()
        val proof = if (selected.isEmpty()) emptyMap() else
            StockGeometryAttribution.inspect(listOf(pins.old, pins.guava), originals, selected, true, shared)
        if (shared && proof.isNotEmpty()) require(proof.values.any { "shared-direction" in it.evidence() }) {
            "No direct shared direction table binding"
        }
        for ((file, plan) in proof) {
            val before = originals.getValue(file)
            val result = StringBuilder(before)
            var ceiling = before.length
            for (edit in plan.edits().asReversed()) {
                require(edit.end() <= ceiling && before.substring(edit.start(), edit.end()) == edit.before())
                result.replace(edit.start(), edit.end(), edit.after())
                ceiling = edit.start()
            }
            graph.stage(file, before.encodeToByteArray(), result.toString(), plan.edits().map {
                Change(file, it.line(), "Rebind a verified geometry type under the stock MCP contract",
                    it.before(), it.after(), Confidence.HIGH, role)
            })
        }
        graph.onProjection(role) { sources ->
            for (target in targets) {
                val receipt = StockGeometryAttribution.inspect(listOf(target, pins.guava), sources,
                    selected.ifEmpty { mapped }, false, shared)
                if (shared) require(receipt.values.any { "shared-direction" in it.evidence() }) {
                    "No verified native table alias or read on the target"
                }
                require(proof.all { (path, original) -> original.evidence() == receipt.getValue(path).evidence() }) {
                    "Target changed geometry methods, field identity, overload selection or evaluation structure"
                }
            }
        }
        return Plan.sources(graph, if (shared) TABLE_NOTE else NOTE)
    }

    companion object {
        const val ENV = "MODPORTER_FORGE1122_STOCK_GEOMETRY"
        const val SHARED_MODE = "mcp-20210309-shared-direction-at"
        const val TABLE_RULE = "forge1122-1165.stock-geometry-shared-table"
        const val MODE = "mcp-20210309"
        const val CLIENT = "MODPORTER_FORGE1165_STOCK_MCP_CLIENT"
        const val SERVER = "MODPORTER_FORGE1165_STOCK_MCP_SERVER"
        const val GUAVA = "MODPORTER_FORGE1122_STOCK_GUAVA"
        const val RULE = "forge1122-1165.stock-geometry-carriers"
        // This proof sees the entire preimage and the single, coordinated postimage. A separately
        // enabled named-Forge writer could have already changed a subset before those snapshots.
        fun requireOneWriterProfile(keys: Set<String>) {
            if (ENV !in keys) return
            val allowed = setOf(
                ENV, CLIENT, SERVER, GUAVA, Forge1122StatePropertiesPass.SOURCE_ABI_ENV,
                StockDirectionAccess.CLIENT, StockDirectionAccess.SERVER,
                Forge1122ProjectVariantsPass.ENV, Forge1122ProjectVariantsPass.OLD_CLIENT,
                Forge1122ProjectVariantsPass.NEW_CLIENT, Forge1122ProjectStockTexturesPass.ENV,
                Forge1122ProjectStockTexturesPass.ART_ENV, Forge1122ProjectPackMetadataPass.ENV,
                Forge1122ProjectLanguagesPass.ENV, Forge1122CommonTranslationPass.ENV, CommonTranslationAbi.SERVER,
            )
            require(keys.none {
                (it.startsWith("MODPORTER_FORGE1122_") || it.startsWith("MODPORTER_FORGE1165_")) && it !in allowed
            }) { "Separate the closed stock geometry profile from independently enabled Forge Java writers" }
        }

        private val LEGACY = Regex("""\b(Vec3d|Vec3i|EnumFacing)\b""")
        private val REPLACEMENTS = Regex("""\b(Vector3d|Vector3i|Direction)\b""")
        private val PROTECTED = mapOf(
            "net.minecraft.util" to setOf("EnumFacing", "Direction"),
            "net.minecraft.util.math" to setOf("MathHelper", "BlockPos", "Vec3d", "Vec3i"),
            "net.minecraft.util.math.vector" to setOf("Vector3d", "Vector3i"),
            "com.google.common.collect" to setOf("Maps"),
        )
        private val TABLE_NOTE = ReportNote("Stock geometry and shared direction arrays",
            "Typed ordinal reads and aliases preserve the native table and out-of-range failures. " +
                "Requires the declared Forge access transformer; no external caller, game or patched SDK proof.")
        private val NOTE = ReportNote("Stock geometry carriers",
            "Source and both stock MCP 20210309 projections attributed. Includes no patched Forge SDK, " +
                "external callers, saved position format, mutable positions or rendering proof.")
    }
}
