package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/** Producer declarations proved against a distinct stable-39 export. No new global ABI aliases. */
internal class Forge1122StableProducerPass(
    private val mode: String,
    private val source: String? = System.getenv(STABLE),
    private val client: String? = System.getenv(Forge1122StockGeometryPass.CLIENT),
    private val server: String? = System.getenv(Forge1122StockGeometryPass.SERVER),
) : Forge1122ProjectResourcesPass() {
    override val name = "Forge 1.12.2 stable-39 producer contracts"
    override val order = 108
    private val oldNetty: String? = System.getenv(OLD_NETTY)
    private val stockNetty: String? = System.getenv(STOCK_NETTY)
    private val logApi: String? = System.getenv(LOG_API)
    private val guava: String? = System.getenv(Forge1122StockGeometryPass.GUAVA)
    private val strings = mode.endsWith(",$STRING_FRAMES")
    private val fields = mode.removeSuffix(",$STRING_FRAMES")
    private val directions = fields.endsWith(",$DIRECTION_BITS")
    private val profile = fields.removeSuffix(",$DIRECTION_BITS")
    private val directive = when {
        strings && directions -> StockDirectionDirective.Profile.BOTH
        strings -> StockDirectionDirective.Profile.STRINGS
        else -> StockDirectionDirective.Profile.DIRECTIONS
    }
    private val chosen = RULES.filterKeys { it in profile.split(',') }
    private val integral = INTEGRAL_MODE in chosen
    private val transport = POSITION_MODE in chosen || COLLECTOR_MODE in chosen || reservesNativeTagGraph
    override val scopes = buildList {
        for (id in chosen.values.ifEmpty { listOf(SERIALIZER) }) {
            add(Scope.attributed(id, "src/main/java") { module, session -> prepare(module, id, session) })
        }
        if (strings) add(Scope(StockDirectionDirective.STRING_RULE, "src/main/resources/META-INF", ::stringAccess))
        else if (directions) add(Scope(StockDirectionDirective.RULE, "src/main/resources/META-INF", ::directionAccess))
    }

    private fun stringAccess(module: Path): Plan {
        val at = StockDirectionDirective(module, directive)
        val file = at.file
        val changes = if (at.present) emptyList() else listOf(
            Change(file, 1, "Expose only the live string constructor and any selected direction table",
                "absent", directive.declaration.trim(), Confidence.HIGH, StockDirectionDirective.STRING_RULE),
        )
        val assets = if (at.present) Assets(setOf(file)) else Assets(emptySet(), setOf(file))
        return Plan(changes, ReportNote("Native text access",
            "The exact access declaration must also be configured in ForgeGradle. " +
                "The stored resource alone does not prove launch or external callers."),
            { installed, _ -> at.verify(installed) }, at::install, assets = assets,
            checkPack = { _, installed -> at.verify(installed) })
    }

    private data class Inputs(
        val source: Path,
        val client: Path,
        val server: Path,
        val oldNetty: Path?,
        val stockNetty: Path?,
        val logApi: Path?,
        val guava: Path?,
        val stringOverlay: Path?,
        val annotations: Path?,
        val highlightForge: Path?,
        val highlightBus: Path?,
        val nestedNames: Path?,
    )

    private val api = DESCRIPTORS_MODE in chosen || DISPATCH_MODE in chosen
    private val highlight = api &&
        (System.getenv(HIGHLIGHT_FORGE) != null || System.getenv(HIGHLIGHT_BUS) != null)

    private fun verified() = Inputs(
        StockResourceFiles.checked(source,
            "c1f251be000c014ac05e18c0ca6cf1382281171186ffd76907844aa4197eb53c",
            "Forge 14.23.5.2860 stable-39 named client export"),
        StockResourceFiles.checked(client,
            "b4905b126c0ed1ef97b2f1f92ed48af00c2c157b5c740f4531b617d4d558ce48",
            "stock MCP client projection"),
        StockResourceFiles.checked(server,
            "a886f3e7f1403de0d017109188430e70400d03a32e8256c6ffc80945de05f4d5",
            "stock MCP server projection"),
        if (transport) StockResourceFiles.checked(oldNetty,
            "fd5ad66cdd0a496d281b26c699f4511da7c3f95083659ebb7bae22dab876581a",
            "1.12.2 Netty 4.1.9.Final") else null,
        if (transport) StockResourceFiles.checked(stockNetty,
            "972642d0037706485747d34ce50fd67a15f0ed3d8a781882d683824c9977bc86",
            "1.16.5 Netty 4.1.25.Final") else null,
        if (COLLECTOR_MODE in chosen) StockResourceFiles.checked(logApi,
            "ab9cadc80e234580e3f3c8c18644314fccd4b3cd3f7085d4e934866cb561b95d",
            "Independent Log4j API 2.17.0 compiler control") else null,
        if (integral) StockResourceFiles.checked(guava,
            "972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480", "publisher Guava 21.0") else null,
        // One constructor changed by Forge AT 3.0.1; no other class, directory, manifest or fallback.
        // Both authenticated stock jars declare the same original StringNBT bytes.
        if (strings) StockResourceFiles.checked(System.getenv(STRING_AT),
            "f8023079655a7ac5dbaa3a2b9e98982d85b834064435170d236a2dd22de79133",
            "official AT string constructor overlay") else null,
        if (api) StockResourceFiles.checked(System.getenv(API_ANNOTATIONS),
            "766ad2a0783f2687962c8ad74ceecc38a28b9f72a2d085ee438b7813e928d0c7",
            "JSR-305 3.0.2 callback annotations") else null,
        if (highlight) StockResourceFiles.checked(System.getenv(HIGHLIGHT_FORGE),
            "56d2b1501c74638f07162904e61b6bdd5312f27a3ad1f1f72d40b3818ce08ed7",
            "Forge 36.2.34 universal highlight carrier") else null,
        if (highlight) StockResourceFiles.checked(System.getenv(HIGHLIGHT_BUS),
            "8754a57ff4d15dffcab15f50b691f4a9c1108b057fbcfff5c915ce928c41f84e",
            "Forge event bus 4.0.0") else null,
        // Only javac sees this view: the two stable-39 RayTraceResult classes with
        // the mapped InnerClasses simple name. Originals remain the runtime owners.
        if (mode == DISPATCH_MODE) StockResourceFiles.checked(System.getenv(HIT_NAMES),
            "8eb4db4fb770399279234195fb91b2c6b3bbc6f21e8b8feb9127910671faa053",
            "stable-39 RayTraceResult.Type compiler metadata") else null,
    )

    /**
     * The earlier generic compound pass may defer only three independently proven
     * vector-coordinate writes. The same registered producer must prove the complete
     * source and both candidate projections. A skipped or failed preflight owns nothing.
     * Installation keeps the ordinary shared transaction and repeats attribution.
     */
    internal fun ownsVectorCompound(module: Path, file: Path, input: String): Boolean {
        if (TRANSFORM_MODE !in chosen || java.nio.file.Files.readString(file) != input) return false
        val result = analyze(module)
        return result.errors.isEmpty() && result.skipped.isEmpty() && result.refusals.isEmpty() &&
            result.changes.count {
                it.file == file && it.ruleId == TRANSFORM && it.before == "setDouble" && it.after == "putDouble"
            } == 3 && java.nio.file.Files.readString(file) == input
    }

    // This owner covers the entire callback graph, even when the graph fails.
    // The generic compound pass must never commit one implementation beforehand.
    internal val reservesCallbackDescriptors get() = mode == DESCRIPTORS_MODE || mode == DISPATCH_MODE
    internal val reservesNativeTagGraph get() = integral || CALLBACKS_MODE in chosen

    private fun prepare(module: Path, rule: String, session: StableProjectAttribution.Session): Plan {
        require(chosen.isNotEmpty() && chosen.keys.joinToString(",") == profile && (!(directions || strings) || integral)) {
            "Select unique stable-39 producers in order: " + RULES.keys.joinToString(",")
        }
        require(!reservesNativeTagGraph || chosen.keys.all { it == CALLBACKS_MODE || it == INTEGRAL_MODE }) {
            "A persistence graph must be independently closed"
        }
        require(integral || guava == null) { "Guava is only supported for integral frames in this profile" }
        require(transport || (oldNetty == null && stockNetty == null)) {
            "Netty controls require a framed, collector or persistence profile"
        }
        require(COLLECTOR_MODE in chosen || logApi == null) {
            "The log API control requires a tag collector profile"
        }
        require(!api || chosen.size == 1) {
            "Opaque API declarations require an independent source contract"
        }
        val dispatch = rule == DISPATCH
        val listeners = linkedSetOf<Path>()
        val (note, summary) = when (rule) {
            DISPATCH -> DISPATCH_NOTE to "Bind an already delivered block hit to its source-owned predicate"
            DESCRIPTORS -> API_NOTE to "Rebind complete abstract callback descriptors and retain nullability annotations"
            INTEGRAL -> if (strings) STRING_NOTE to
                "Preserve live string references, null diagnostics and the original packet limits"
            else if (directions) DIRECTION_NOTE to
                "Preserve signed direction masks, live set views and native table aliases alongside integral frames"
            else INTEGRAL_NOTE to "Rebind integral, array or paired UUID fields without changing ownership or packet layout"
            CALLBACKS -> CALLBACKS_NOTE to "Rebind opaque native tag parameters and preserve delegate descriptors"
            EQUIPMENT -> EQUIPMENT_NOTE to "Keep the ordered entity, stack and slot callback descriptor"
            COLLECTOR -> COLLECTOR_NOTE to "Keep rejected tags non-throwing and preserve collector identities"
            TRANSFORM -> TRANSFORM_NOTE to "Preserve canonical vector coordinates, numeric calls and paired tags"
            FINITE -> FINITE_NOTE to "Rebind the native enum selector and preserve every authored label and default"
            SERIALIZER -> NOTE to "Rebind the inherited serializer contract, preserving both default methods"
            POSITION -> POSITION_NOTE to "Preserve three full-width signed VarInts without packing coordinates"
            else -> ROCK_NOTE to "Preserve rock, blast resistance, tool requirement and original axis"
        }
        require(System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV) == null &&
            System.getenv(PinnedSourceBinaryAbi.ENV) == null) { "Unclosed producer dependency" }
        val root = module.toRealPath().resolve("src/main/java")
        val pins = verified()
        val controls = if (directions) StockDirectionAccess.capture(
            System.getenv(StockDirectionAccess.CLIENT), System.getenv(StockDirectionAccess.SERVER)
        ) else emptyList()
        val targets = if (directions) controls.map { it.path } else listOf(pins.client, pins.server)
        fun inspect(path: Path, sources: Map<Path, String>, files: Set<Path>, legacy: Boolean):
            Map<Path, StableProjectAttribution.Plan> {
            // Dedicated distributions can bundle their own Netty copy. Resolve the pinned API first.
            val dependencies = listOfNotNull(if (legacy) pins.oldNetty else pins.stockNetty,
                if (legacy) null else pins.logApi, pins.guava, pins.annotations, if (legacy) null else pins.stringOverlay,
                if (legacy && dispatch) pins.nestedNames else null, path,
                if (legacy) null else pins.highlightForge, if (legacy) null else pins.highlightBus)
            return when (rule) {
                INTEGRAL -> IntegralFrameAttribution.inspect(session, dependencies, sources, files, legacy, directions, strings)
                CALLBACKS -> OpaqueTagAttribution.inspect(session, dependencies, sources, files, legacy)
                DESCRIPTORS -> CallbackDescriptorAttribution.inspect(session, dependencies, sources, files, legacy)
                DISPATCH -> {
                    val listener = listeners.single()
                    if (!legacy && path == pins.server) {
                        // There is no camera type on a physical server. The entire client graph
                        // must already have passed. Recompile every other source against the
                        // dedicated SDK alone; a link back to the listener must fail.
                        require(listener in sources && listener in files)
                        CallbackDescriptorAttribution.inspect(session, dependencies,
                            sources.filterKeys { it != listener }, files.filterNot { it == listener }.toSet(), false)
                    } else CallbackDescriptorAttribution.inspectClient(session, dependencies, sources,
                        files, listener, legacy)
                }
                EQUIPMENT -> EquipmentCallbackAttribution.inspect(session, dependencies, sources, files, legacy)
                COLLECTOR -> TagCollectorAttribution.inspect(session, dependencies, sources, files, legacy)
                TRANSFORM -> VectorTransformAttribution.inspect(session, dependencies, sources, files, legacy)
                FINITE -> EnumDirectionAttribution.inspect(session, dependencies, sources, files, legacy)
                SERIALIZER -> IdentitySerializerAttribution.inspect(session, dependencies, sources, files, legacy)
                POSITION -> FullWidthPositionAttribution.inspect(session, dependencies, sources, files, legacy)
                else -> SimpleRockAttribution.inspect(session, dependencies, sources, files, legacy)
            }
        }
        val graph = NativeSubscriptionCohort(root) {
            require(verified() == pins)
            controls.forEach { it.verify() }
        }
        val selected = linkedSetOf<Path>()
        val mapped = linkedSetOf<Path>()
        val directional = directions && rule == INTEGRAL
        var seenTableType = false
        var seenHighlight = false
        val parser = JavaParser(ParserConfiguration().setStoreTokens(true)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val legacySlots = if (api) CallbackDescriptorAttribution.names(true) else emptySet()
        val targetSlots = if (api) CallbackDescriptorAttribution.names(false) else emptySet()
        for (file in graph.paths) {
            val text = graph.read(file).decodeToString(throwOnInvalidSequence = true)
            require(!Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(text) &&
                text.codePoints().noneMatch(Character::isIdentifierIgnorable)) {
                "Producer attribution requires literal canonical Java identifiers: $file"
            }
            // Exact lexical tokens only; a retained Javadoc link or string literal is not
            // an old binary dependency on the second run. javac proves the actual owner below.
            val candidate = directional && ("EnumFacing" in text || "Direction" in text) || when (rule) {
                CALLBACKS, INTEGRAL -> "NBTTagCompound" in text || "CompoundNBT" in text || "NBTBase" in text || "INBT" in text
                DESCRIPTORS, DISPATCH -> legacySlots.any { it in text } || targetSlots.any { it in text }
                EQUIPMENT -> "EntityEquipmentSlot" in text || "EquipmentSlotType" in text
                COLLECTOR -> "Collector" in text && ("NBTTagList" in text || "ListNBT" in text)
                TRANSFORM -> "Vec3d" in text || "Vector3d" in text
                FINITE -> "EnumFacing" in text || "Direction" in text
                SERIALIZER -> "DataSerializer" in text
                POSITION -> "ByteBufUtils" in text || "PacketBuffer" in text
                else -> "Block" in text
            }
            if (!candidate) continue
            require(text.length <= 65536) { "Oversized producer source" }
            val parsed = parser.parse(text)
            require(parsed.isSuccessful && parsed.result.isPresent) { "Unparsed producer candidate" }
            val unit = parsed.result.get()
            val tokens = unit.tokenRange.orElseThrow().map { it.text }.toSet()
            if (directional && ("EnumFacing" in tokens || "Direction" in tokens)) {
                if ("EnumFacing" in tokens || "NBTTagCompound" in tokens) selected.add(file)
                if ("Direction" in tokens || "CompoundNBT" in tokens) mapped.add(file)
                seenTableType = true
            } else if (rule == CALLBACKS || rule == INTEGRAL) {
                // Partition the inventory, not authorization. An unrelated buffer import
                // cannot satisfy either role: both still require exact resolved declarations.
                if (integral && CALLBACKS_MODE in chosen && (rule == INTEGRAL) != ("PacketBuffer" in tokens)) continue
                if ("NBTTagCompound" in tokens || "NBTBase" in tokens) selected.add(file)
                if ("CompoundNBT" in tokens || "INBT" in tokens) mapped.add(file)
            } else if (api) {
                if (dispatch && "SubscribeEvent" in tokens) listeners.add(file)
                if ("DrawBlockHighlightEvent" in tokens || "DrawHighlightEvent" in tokens) seenHighlight = true
                if (legacySlots.any { it in tokens }) selected.add(file)
                if (targetSlots.any { it in tokens }) mapped.add(file)
            } else if (rule == EQUIPMENT) {
                if ("EntityEquipmentSlot" in tokens) selected.add(file)
                if ("EquipmentSlotType" in tokens) mapped.add(file)
            } else if (rule == COLLECTOR) {
                if ("Collector" in tokens && "NBTTagList" in tokens) selected.add(file)
                if ("Collector" in tokens && "ListNBT" in tokens) mapped.add(file)
            } else if (rule == TRANSFORM) {
                if ("Vec3d" in tokens) selected.add(file)
                if ("Vector3d" in tokens) mapped.add(file)
            } else if (rule == FINITE) {
                if ("EnumFacing" in tokens) selected.add(file)
                if ("Direction" in tokens && unit.types.any { it.isEnumDeclaration }) mapped.add(file)
            } else if (rule == POSITION) {
                if ("ByteBufUtils" in tokens) selected.add(file)
                if ("PacketBuffer" in tokens) mapped.add(file)
            } else if (rule == SERIALIZER) {
                if ("DataSerializer" in tokens) selected.add(file)
                if ("IDataSerializer" in tokens) mapped.add(file)
            } else {
                val parents = unit.findAll(ClassOrInterfaceDeclaration::class.java)
                    .flatMap { it.extendedTypes }.map { it.nameAsString }
                if ("BlockRotatedPillar" in tokens) selected.add(file)
                if ("RotatedPillarBlock" in tokens) mapped.add(file)
                if ("Block" in parents) {
                    if ("Properties" in tokens) mapped.add(file) else selected.add(file)
                }
            }
        }
        require(selected.isEmpty() || mapped.isEmpty()) { "Mixed $rule preimages need coordinated review" }
        if (directional) require(seenTableType && (selected.isNotEmpty() || StockDirectionDirective(module, directive).present)) {
            "Direction frames require an attributed native direction set and its access transformer"
        }
        if (strings && rule == INTEGRAL) require(selected.isNotEmpty() ||
            mapped.isNotEmpty() && StockDirectionDirective(module, directive).present) {
            "String frames require a native transfer graph and the matching access declaration"
        }
        if (dispatch) require(highlight && listeners.size == 1) {
            "Client selection requires a single direct listener and both client event pins"
        }
        if (api) require(seenHighlight == highlight) {
            "The highlight declaration and both dedicated compiler inputs must be selected together"
        }
        if (api) require(selected.isNotEmpty() || mapped.isNotEmpty()) {
            "No callback slot references a supported migrating native role"
        }
        if (selected.isEmpty() && mapped.isEmpty()) return Plan.sources(graph, note)
        Forge1122NativeOwnerSourceGuard.check(root, if (strings) PROTECTED + mapOf(
            "net.minecraft.nbt" to (PROTECTED.getValue("net.minecraft.nbt") + "StringNBT"),
            "java.util" to (PROTECTED["java.util"].orEmpty() + "Objects"),
        ) else if (dispatch) PROTECTED + API_PROTECTED + CLIENT_PROTECTED
            else if (api) PROTECTED + API_PROTECTED else PROTECTED)
        val originals = graph.compilerInputs()
        val proof = if (selected.isEmpty()) emptyMap() else inspect(pins.source, originals, selected, true)
        for ((file, plan) in proof) {
            val before = originals.getValue(file)
            val after = StringBuilder(before)
            var limit = before.length
            for (edit in plan.edits().asReversed()) {
                require(edit.end() <= limit && before.substring(edit.start(), edit.end()) == edit.before())
                after.replace(edit.start(), edit.end(), edit.after())
                limit = edit.start()
            }
            graph.stage(file, before.encodeToByteArray(), after.toString(), plan.edits().map {
                Change(file, it.line(), summary, it.before(), it.after(), Confidence.HIGH, rule)
            })
        }
        graph.onProjection(rule) { sources ->
            val files = selected.ifEmpty { mapped }
            var verifiedClient: Map<Path, StableProjectAttribution.Plan>? = null
            for (target in targets) {
                val dedicated = dispatch && target == pins.server
                val baseline = if (dedicated) requireNotNull(verifiedClient) else proof
                val result = inspect(target, sources, files, false)
                val required = if (dedicated) files.filterNot { it in listeners }.toSet() else files
                require(result.keys == required && result.all { (file, plan) ->
                    baseline.isEmpty() || baseline.getValue(file).evidence() == plan.evidence()
                }) { "$rule producer semantics changed on the target" }
                if (dispatch && target == pins.client) verifiedClient = result
            }
        }
        return Plan.sources(graph, note)
    }

    companion object {
        const val ENV = "MODPORTER_FORGE1122_STABLE_PRODUCERS"
        const val STABLE = "MODPORTER_FORGE1122_STABLE39_CLIENT"
        const val MODE = "identity-serializer"
        const val SERIALIZER = "forge1122-1165.stable-identity-serializer"
        const val ROCK_MODE = "simple-rock"
        const val BOTH = "$MODE,$ROCK_MODE"
        const val ROCK = "forge1122-1165.stable-simple-rock"
        const val POSITION_MODE = "full-width-position"
        const val POSITION = "forge1122-1165.stable-full-width-position"
        const val OLD_NETTY = "MODPORTER_FORGE1122_STABLE_SOURCE_NETTY"
        const val STOCK_NETTY = "MODPORTER_FORGE1165_STOCK_TARGET_NETTY"
        const val FINITE_MODE = "direction-map"
        const val FINITE = "forge1122-1165.stable-direction-map"
        const val TRANSFORM_MODE = "vector-transform"
        const val TRANSFORM = "forge1122-1165.stable-vector-transform"
        private val TRANSFORM_NOTE = ReportNote("Canonical vector transforms",
            "Preserve legacy signed-zero allocation, native yaw, numeric overloads and paired coordinate tags. " +
                "External callers, tag identity, mutable state and unverified vector subclasses are not covered.")
        const val COLLECTOR_MODE = "tag-collector"
        const val COLLECTOR = "forge1122-1165.stable-tag-collector"
        const val LOG_API = "MODPORTER_FORGE1165_STOCK_LOG_API"
        private val COLLECTOR_NOTE = ReportNote("Native tag collectors",
            "Preserve ListTag's non-throwing refusal, diagnostics, bound-reference checks and merge aliasing. " +
                "Only native tag values, ordinary buffer collectors and closed source graphs are covered.")
        const val DISPATCH_MODE = "client-selection-dispatch"
        const val DISPATCH = "forge1122-1165.stable-client-selection-dispatch"
        private val DISPATCH_NOTE = ReportNote("Physical client callback only",
            "Checks one already delivered, native player-view block hit and its opaque predicate. " +
                "The dedicated compiler checks every other source without this listener. No registration, " +
                "render timing, underwater eligibility, graphics or runtime side safety is inferred.")
        const val DESCRIPTORS_MODE = "callback-descriptors"
        const val DESCRIPTORS = "forge1122-1165.stable-callback-descriptors"
        const val API_ANNOTATIONS = "MODPORTER_FORGE1122_API_ANNOTATIONS"
        const val HIGHLIGHT_FORGE = "MODPORTER_FORGE1122_API_HIGHLIGHT_FORGE"
        const val HIT_NAMES = "MODPORTER_FORGE1122_DISPATCH_NESTED_NAMES"
        const val HIGHLIGHT_BUS = "MODPORTER_FORGE1122_API_HIGHLIGHT_BUS"
        private val API_NOTE = ReportNote("Opaque callback descriptors",
            "Rebind abstract source signatures only. Keep local enum labels, parameter order and JSR-305 annotations. " +
                "No binary consumers, implementing methods, event registration, dye constants or state contents are migrated.")
        const val EQUIPMENT_MODE = "equipment-callback"
        const val EQUIPMENT = "forge1122-1165.stable-equipment-callback"
        private val EQUIPMENT_NOTE = ReportNote("Equipment callbacks",
            "Rebind complete abstract void notifications only. Preserve every ordered parameter and slot. " +
                "No game event registration, calls, handlers or external consumer ABI are implied.")
        const val CALLBACKS_MODE = "opaque-tag-callbacks"
        const val CALLBACKS = "forge1122-1165.stable-opaque-tag-callbacks"
        private val CALLBACKS_NOTE = ReportNote("Opaque tag callback family",
            "Rebind native parameter types, generic delegates and inherited contracts without operating on tag data. " +
                "No tag payload conversion, third-party callback implementation, transport or world state is inferred.")
        const val DIRECTION_BITS = "direction-bitsets"
        const val STRING_FRAMES = "string-frames"
        const val STRING_AT = "MODPORTER_FORGE1165_STRING_AT"
        private val STRING_NOTE = ReportNote("Live native text values",
            "A non-interned empty string keeps its reference through a live write. Preserve the native null " +
                "diagnostic and signed-short UTF-8 limits. No copy identity, disk identity, external subclass, " +
                "runtime access or installed-save compatibility is inferred.")
        const val INTEGRAL_MODE = "integral-tag-frames"
        const val INTEGRAL = "forge1122-1165.stable-integral-tag-frames"
        private val DIRECTION_NOTE = ReportNote("Integral and native direction frames",
            "Bind the same live enum set to a signed tag byte and packet byte, keeping six valid bits and " +
                "the original native table. Requires the shared access transformer. No external caller, " +
                "runtime registration, installed access or world-save compatibility is inferred.")
        private val INTEGRAL_NOTE = ReportNote("Integral tag and packet codecs",
            "Bind both directions for one primitive field. Keep unsigned byte masks, missing-key behavior, " +
                "dirty notifications, array references, paired UUID tags and packet layout. No floating or string codec, " +
                "packet registration, external caller or world-save conversion is inferred.")
        private val RULES = linkedMapOf(
            MODE to SERIALIZER, ROCK_MODE to ROCK, POSITION_MODE to POSITION, FINITE_MODE to FINITE,
            TRANSFORM_MODE to TRANSFORM, COLLECTOR_MODE to COLLECTOR, EQUIPMENT_MODE to EQUIPMENT, CALLBACKS_MODE to CALLBACKS,
            INTEGRAL_MODE to INTEGRAL, DESCRIPTORS_MODE to DESCRIPTORS, DISPATCH_MODE to DISPATCH)
        private val FINITE_NOTE = ReportNote("Direction enum maps",
            "Native labels, explicit default, null selection and local enum mappings are preserved. " +
                "Ordinal tables, stateful constants and unverified consumers are not covered.")
        private val POSITION_NOTE = ReportNote("Full-width position frames",
            "Three separate signed VarInts, not a packed long. UUID halves and the caller's ByteBuf remain " +
                "in their original order. Smaller caps, channel registration and unverified consumers are held.")
        private val PROTECTED = mapOf(
            "net.minecraft.entity" to setOf("EntityLivingBase", "LivingEntity", "Entity"),
            "net.minecraft.inventory" to setOf("EntityEquipmentSlot", "EquipmentSlotType"),
            "net.minecraft.item" to setOf("ItemStack"),
            "net.minecraftforge.fml.common.network" to setOf("ByteBufUtils"),
            "io.netty.buffer" to setOf("ByteBuf", "Unpooled"),
            "org.apache.logging.log4j" to setOf("Logger", "LogManager"),
            "net.minecraft.util.math" to setOf("BlockPos", "Vec3i", "Vec3d", "MathHelper"),
            "net.minecraft.util.math.vector" to setOf("Vector3i", "Vector3d"),
            "net.minecraft.nbt" to setOf("CompoundNBT", "NBTTagCompound", "NBTTagList", "ListNBT", "NBTBase",
                "INBT", "NBTTagByteArray", "ByteArrayNBT", "EndNBT", "NBTTagEnd"),
            "net.minecraft.block" to setOf("Block", "BlockRotatedPillar", "RotatedPillarBlock",
                "AbstractBlock", "SoundType", "BlockState"),
            "net.minecraft.block.material" to setOf("Material"),
            "net.minecraft.util" to setOf("Direction", "EnumFacing"),
            "net.minecraft.state" to setOf("StateHolder"),
            "net.minecraft.network.datasync" to setOf("DataSerializer", "IDataSerializer", "DataParameter"),
            "net.minecraft.network" to setOf("PacketBuffer"),
        )
        private val API_PROTECTED = mapOf(
            "net.minecraft.block.state" to setOf("IBlockState"),
            "net.minecraft.item" to (PROTECTED.getValue("net.minecraft.item") + setOf("EnumDyeColor", "DyeColor")),
            "net.minecraft.entity.player" to setOf("EntityPlayer", "EntityPlayerMP", "PlayerEntity", "ServerPlayerEntity"),
            "net.minecraft.world" to setOf("World"),
            "javax.annotation" to setOf("Nonnull"),
            "net.minecraftforge.client.event" to setOf("DrawBlockHighlightEvent", "DrawHighlightEvent"),
            "net.minecraftforge.fml.common.eventhandler" to setOf("Event", "Cancelable"),
            "net.minecraftforge.eventbus.api" to setOf("Event", "Cancelable"),
            "java.lang" to setOf("Object"),
            "java.util" to setOf("List"),
            "net.minecraft.util" to (PROTECTED.getValue("net.minecraft.util") + setOf("EnumHand", "Hand")),
        )
        private val CLIENT_PROTECTED = mapOf(
            "net.minecraft.client.renderer" to setOf("ActiveRenderInfo"),
            "net.minecraft.util.math" to (PROTECTED.getValue("net.minecraft.util.math") +
                setOf("RayTraceResult", "BlockRayTraceResult")),
            "net.minecraftforge.fml.common.eventhandler" to setOf("Event", "Cancelable", "SubscribeEvent"),
            "net.minecraftforge.eventbus.api" to setOf("Event", "Cancelable", "SubscribeEvent"),
        )
        private val ROCK_NOTE = ReportNote("Rock constructor properties",
            "Only the verified constructor, effective blast resistance, tool requirement and pillar axis " +
                "are migrated. Harvest events, registration, metadata conversion and existing saves are not covered.")
        private val NOTE = ReportNote("Serializer identity defaults",
            "The key retains its int and exact serializer, and copies preserve identity. Packet layouts, " +
                "key stringification, linked consumers, Forge registration and deployment are not covered.")

        fun requireOneWriterProfile(keys: Set<String>) {
            if (ENV !in keys) return
            val allowed = setOf(
                ENV, STABLE, OLD_NETTY, STOCK_NETTY, LOG_API,
                Forge1122StockGeometryPass.CLIENT, Forge1122StockGeometryPass.SERVER,
                Forge1122StatePropertiesPass.SOURCE_ABI_ENV, Forge1122ProjectLanguagesPass.ENV,
                Forge1122ProjectPackMetadataPass.ENV, Forge1122ProjectVariantsPass.ENV,
                Forge1122ProjectVariantsPass.OLD_CLIENT, Forge1122ProjectVariantsPass.NEW_CLIENT,
                Forge1122ProjectStockTexturesPass.ENV, Forge1122ProjectStockTexturesPass.ART_ENV,
            )
            // Only an independent persistence graph can be combined with this source forwarder.
            // A translated dependency, a second source root or any other Java writer stays held.
            val setting = System.getenv(ENV)
            val annotationControls = when (setting) {
                DESCRIPTORS_MODE -> setOf(API_ANNOTATIONS, HIGHLIGHT_FORGE, HIGHLIGHT_BUS)
                DISPATCH_MODE -> setOf(API_ANNOTATIONS, HIGHLIGHT_FORGE, HIGHLIGHT_BUS, HIT_NAMES)
                else -> emptySet()
            }
            val fields = setting?.removeSuffix(",$STRING_FRAMES")
            val profile = fields?.removeSuffix(",$DIRECTION_BITS")
            val directionControls = if (fields != profile && profile in setOf(
                INTEGRAL_MODE, "$CALLBACKS_MODE,$INTEGRAL_MODE"
            )) setOf(StockDirectionAccess.CLIENT, StockDirectionAccess.SERVER) else emptySet()
            val persistence = profile in setOf(CALLBACKS_MODE, INTEGRAL_MODE, "$CALLBACKS_MODE,$INTEGRAL_MODE")
            val stringControls = if (setting != fields && persistence && profile != CALLBACKS_MODE)
                setOf(STRING_AT) else emptySet()
            val library = if (persistence && profile != CALLBACKS_MODE) setOf(Forge1122StockGeometryPass.GUAVA)
                else emptySet()
            val common = if (persistence && Forge1122CommonTranslationPass.ENV in keys) {
                setOf(Forge1122CommonTranslationPass.ENV, CommonTranslationAbi.SERVER)
            } else emptySet()
            require(keys.none {
                (it.startsWith("MODPORTER_FORGE1122_") || it.startsWith("MODPORTER_FORGE1165_")) && it !in allowed &&
                    it !in common && it !in library && it !in directionControls && it !in stringControls &&
                    it !in annotationControls
            }) { "Separate the stable-39 producer profile from independent Forge Java writers" }
        }
    }
}
