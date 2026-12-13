package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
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
    private val planar = mode == PLANAR_MODE
    private val frames = mode == FRAME_MODE || mode == ROTATION_AT || planar
    private val rotation = mode == ROTATION || mode == ROTATION_AT
    private val signed = frames || rotation || mode == AXIS_MODE
    private val role = when {
        planar -> PLANAR_RULE
        rotation -> ROTATION_RULE
        frames -> FRAME_RULE
        signed -> AXIS_RULE
        shared -> TABLE_RULE
        else -> RULE
    }
    override val scopes = buildList {
        if (signed) add(Scope.attributed(role, "src/main/java", ::axis))
        else add(Scope(role, "src/main/java", ::prepare))
        if (shared || frames) add(Scope(StockDirectionDirective.RULE, "src/main/resources/META-INF", ::directionAccess))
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

    private fun rotationLibraries(): List<Path> {
        if (!rotation) return emptyList()
        return listOf(
            StockResourceFiles.checked(System.getenv(TROVE),
                "3c8616203d61a12a7e3487e8b34f3c198c2b5ba9e90da0c7ea32d99cd4958012", "Trove 3.0.3"),
            StockResourceFiles.checked(System.getenv(VECMATH),
                "09adf7955baa6bddf57a4bdbf9a91cf690261314969b59a18085ece1e05eccf9", "Vecmath 1.5.2"),
        )
    }

    private fun axis(module: Path, session: StableProjectAttribution.Session): Plan {
        require((frames || atClient == null && atServer == null) &&
            System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV) == null &&
            System.getenv(PinnedSourceBinaryAbi.ENV) == null) { "An axis cohort admits no other Java control" }
        val root = module.toRealPath().resolve("src/main/java")
        val pins = verified()
        val controls = if (frames) StockDirectionAccess.capture(atClient, atServer) else emptyList()
        val targets = if (frames) controls.map { it.path } else listOf(pins.client, pins.server)
        val libraries = rotationLibraries()
        val graph = NativeSubscriptionCohort(root) {
            require(verified() == pins && rotationLibraries() == libraries)
            controls.forEach { it.verify() }
        }
        val parser = JavaParser(ParserConfiguration().setStoreTokens(true)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val legacy = linkedSetOf<Path>()
        val mapped = linkedSetOf<Path>()
        for (file in graph.paths) {
            val text = graph.read(file).decodeToString(throwOnInvalidSequence = true)
            require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(text) &&
                text.codePoints().noneMatch(Character::isIdentifierIgnorable)) { "Noncanonical axis source: $file" }
            if ("EnumFacing" !in text && "Direction" !in text &&
                (!planar || "Vec3d" !in text && "Vector3d" !in text)) continue
            require(text.length <= 65536) { "Oversized axis source" }
            val parsed = parser.parse(text)
            require(parsed.isSuccessful && parsed.result.isPresent) { "Unparsed axis owner: $file" }
            val tokens = parsed.result.get().tokenRange.orElseThrow().map { it.text }.toSet()
            if ("EnumFacing" in tokens || planar && "Vec3d" in tokens) legacy.add(file)
            if ("Direction" in tokens || planar && "Vector3d" in tokens) mapped.add(file)
        }
        require(legacy.isEmpty() != mapped.isEmpty()) { "Require one unmixed signed-axis graph" }
        if (frames && legacy.isEmpty()) require(StockDirectionDirective(module).present) {
            "A mapped frame must already carry its verified shared direction declaration"
        }
        val basisTypes = PROTECTED + mapOf("java.lang" to setOf("String", "Enum", "IllegalArgumentException"))
        Forge1122NativeOwnerSourceGuard.check(root, if (planar) basisTypes + mapOf(
            "java.lang" to setOf("Object", "String", "Override", "ArithmeticException", "IllegalArgumentException"),
            "java.util" to setOf("Map", "EnumMap"),
            "com.google.common.base" to setOf("Objects"),
        ) else if (rotation) basisTypes + mapOf(
            "net.minecraft.util" to setOf("Direction", "EnumFacing", "IStringSerializable"),
            "java.lang" to setOf("String", "Enum", "IllegalArgumentException", "NullPointerException", "Override"),
            "java.util" to setOf("Locale"),
            "com.google.common.collect" to setOf("Maps", "Table", "HashBasedTable"),
            "com.google.common.base" to setOf("Preconditions"),
            "javax.vecmath" to setOf("Matrix3f", "Matrix4f"),
            "gnu.trove.map" to setOf("TIntObjectMap"),
            "gnu.trove.map.hash" to setOf("TIntObjectHashMap"),
        ) else if (frames) basisTypes + mapOf(
            "com.google.common.collect" to setOf("Table", "HashBasedTable")) else basisTypes)
        val selected = legacy.ifEmpty { mapped }
        fun inspect(binary: Path, sources: Map<Path, String>, oldBinding: Boolean) = if (rotation)
            SignedRotationAttribution.inspect(session, listOf(binary, pins.guava) + libraries, sources, selected,
                oldBinding, frames)
        else if (planar)
            PlanarDirectionAttribution.inspect(session, listOf(binary, pins.guava), sources, selected, oldBinding)
        else if (frames)
            SignedFrameAttribution.inspect(session, listOf(binary, pins.guava), sources, selected, oldBinding)
        else SignedAxisAttribution.inspect(session, listOf(binary, pins.guava), sources, selected, oldBinding)
        val originals = graph.compilerInputs()
        val proof = if (legacy.isEmpty()) emptyMap() else inspect(pins.old, originals, true)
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
                Change(file, it.line(),
                    if (planar) "Keep shared face ordering, matrix references and the vector constructor's signed zero"
                    else "Keep signed native directions, axis coordinates and authored lookup tables",
                    it.before(), it.after(), Confidence.HIGH, role)
            })
        }
        graph.onProjection(role) { sources ->
            var baseline = proof
            for (target in targets) {
                val result = inspect(target, sources, false)
                require(result.keys == selected && result.all { (file, plan) ->
                    baseline.isEmpty() || baseline.getValue(file).evidence() == plan.evidence()
                }) { "Native direction mapping changed the signed frame" }
                baseline = result
            }
        }
        return Plan.sources(graph, when {
            planar -> PLANAR_NOTE
            rotation -> ROTATION_NOTE
            frames -> FRAME_NOTE
            else -> AXIS_NOTE
        })
    }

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
        const val PLANAR_MODE = "mcp-20210309-planar-at"
        const val PLANAR_RULE = "forge1122-1165.stock-face-projection"
        private val PLANAR_NOTE = ReportNote("Bidirectional face projection",
            "Preserve shared directional iteration and the authored planar transform algebra. " +
                "Keep the Forge direction transformer at compile and load time; this does not bind graphics.")
        const val ROTATION = "mcp-20210309-signed-rotation"
        const val ROTATION_AT = "mcp-20210309-signed-rotation-at"
        const val ROTATION_RULE = "forge1122-1165.stock-signed-rotation"
        const val TROVE = "MODPORTER_FORGE1122_STOCK_TROVE"
        const val VECMATH = "MODPORTER_FORGE1122_STOCK_VECMATH"
        private val ROTATION_NOTE = ReportNote("Signed orthogonal rotation",
            "Retain both direction permutations and the public serialized-name getter. " +
                "Keep Trove and Vecmath available to every consumer. A companion frame table also requires " +
                "the shared access declaration at build and load time.")
        const val FRAME_MODE = "mcp-20210309-signed-frame-at"
        const val FRAME_RULE = "forge1122-1165.stock-signed-frame"
        private val FRAME_NOTE = ReportNote("Direction frame table",
            "Keep shared native iteration and the ordered cross products of verified signed axes. " +
                "Apply the shared direction transformer to both compiler inputs and the packaged mod.")
        const val AXIS_MODE = "mcp-20210309-signed-axis"
        const val AXIS_RULE = "forge1122-1165.stock-signed-axis"
        private val AXIS_NOTE = ReportNote("Signed-axis enum",
            "Bind native directions by name. Verify constructor offsets, native switch and any private " +
                "negation and cross-product tables in declaration order. No consumer or world migration inferred.")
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
            val support = setOf(TROVE, VECMATH)
            require(keys.none { it in support } || System.getenv(ENV) in setOf(ROTATION, ROTATION_AT)) {
                "Only the signed rotation profiles accept matrix and primitive-map libraries"
            }
            val allowed = support + setOf(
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
