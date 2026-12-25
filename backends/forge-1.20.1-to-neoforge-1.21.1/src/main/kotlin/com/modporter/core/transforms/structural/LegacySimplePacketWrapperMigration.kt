package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.transforms.util.JavaSourceText
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Migrates Forge 1.20.1 `SimpleChannel` packet-wrapper hierarchies (Mantle/IronChests pattern):
 * a wrapper class owning a `SimpleChannel`, a packet base interface (e.g. `ISimplePacket` with
 * `encode(FriendlyByteBuf)` and `handle(Supplier<NetworkEvent.Context>)`), optional thread-safe
 * sub-interfaces (e.g. `IThreadsafePacket` delegating via `enqueueWork`), and concrete packet
 * classes registered via `registerPacket(Packet.class, Packet::new, NetworkDirection.*)`.
 *
 * NeoForge 1.21.1 target SDK (verified in `target-members-1.21.1.tsv.gz`):
 * - Base packet interface extends `CustomPacketPayload`
 * - Payloads register via `@EventBusSubscriber(..., bus = MOD)` + `RegisterPayloadHandlersEvent`
 *   using `PayloadRegistrar#playToClient` / `playToServer` / `playBidirectional`
 * - Wrapper send helpers route through `PacketDistributor#sendToServer`, `sendToPlayer`,
 *   `sendToPlayersTrackingChunk(ServerLevel, ChunkPos, CustomPacketPayload)`,
 *   `sendToPlayersTrackingEntity`, and `sendToPlayersTrackingEntityAndSelf`.
 *
 * Fail-closed refusals (`[UNSUPPORTED_LOADER_API]`):
 * - Refuses if any external caller still invokes `send(PacketDistributor.PacketTarget, ...)`
 * - Refuses if any registered packet class cannot be resolved or lacks a buffer constructor/encoder
 * - Refuses if a `TRACKING_CHUNK` wrapper method lacks a `ServerLevel` parameter in scope.
 */
internal object LegacySimplePacketWrapperMigration {
    const val RULE_ID = "forge-1.20.1-to-neoforge-1.21.1.structural.simple-packet-wrapper"

    data class Result(
        val changes: List<Change> = emptyList(),
        val errors: List<String> = emptyList()
    )

    private data class ParsedFile(
        val path: Path,
        val source: String,
        val unit: CompilationUnit,
        val pkg: String,
        val topType: ClassOrInterfaceDeclaration
    ) {
        val fqn: String get() = if (pkg.isBlank()) topType.nameAsString else "$pkg.${topType.nameAsString}"
    }

    private data class RegisteredPacketSpec(
        val packetFile: ParsedFile,
        val registrationMethod: String // playToClient | playToServer | playBidirectional
    )

    private data class WrapperSpec(
        val wrapperFile: ParsedFile,
        val channelFieldName: String,
        val namespaceExpr: String,
        val namespaceOwnerFqn: String?,
        val protocolVersionExpr: String,
        val registerMethodName: String,
        val packetInterface: ParsedFile,
        val subInterfaces: List<ParsedFile>,
        val encodeMethodName: String,
        val handleMethodName: String,
        val packets: List<RegisteredPacketSpec>,
        val hasPacketTargetSendMethod: Boolean
    )

    fun migrate(pass: StructuralRefactorPass, projectDir: Path, dryRun: Boolean): Result {
        val srcDir = projectDir.resolve("src/main/java")
        val javaFiles = JavaSourceText.walkJavaSourceRoots(srcDir).use { stream ->
            stream.filter { it.extension == "java" }.toList()
        }
        if (javaFiles.isEmpty()) return Result()

        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val parsedByFqn = linkedMapOf<String, ParsedFile>()
        val parsedBySimple = linkedMapOf<String, MutableList<ParsedFile>>()
        val allSources = linkedMapOf<Path, String>()

        for (file in javaFiles) {
            val source = runCatching { file.readText() }.getOrNull() ?: continue
            allSources[file] = source
            val unit = parser.parse(source).result.orElse(null) ?: continue
            val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            val topType = unit.types.firstOrNull { it is ClassOrInterfaceDeclaration } as? ClassOrInterfaceDeclaration
                ?: continue
            val pf = ParsedFile(file, source, unit, pkg, topType)
            parsedByFqn[pf.fqn] = pf
            parsedBySimple.getOrPut(topType.nameAsString) { mutableListOf() }.add(pf)
        }

        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        for (candidate in parsedByFqn.values) {
            if (candidate.topType.isInterface) continue
            if (!candidate.source.contains("SimpleChannel")) continue
            if (!candidate.source.contains("NetworkRegistry")) continue
            val specResult = detectWrapper(pass, candidate, parsedByFqn, parsedBySimple, allSources)
                ?: continue
            if (specResult.second != null) {
                errors += specResult.second!!
                continue
            }
            val spec = specResult.first ?: continue
            applyWrapperMigration(pass, parser, spec, dryRun, changes, errors)
        }

        return Result(changes, errors)
    }

    private fun detectWrapper(
        pass: StructuralRefactorPass,
        wrapper: ParsedFile,
        parsedByFqn: Map<String, ParsedFile>,
        parsedBySimple: Map<String, List<ParsedFile>>,
        allSources: Map<Path, String>
    ): Pair<WrapperSpec?, String?>? {
        val type = wrapper.topType
        val channelField = type.fields.firstOrNull { field ->
            field.elementType.asString().substringAfterLast('.') == "SimpleChannel"
        } ?: return null
        val channelFieldName = channelField.variables.firstOrNull()?.nameAsString ?: return null

        // Find generic registration helper: <MSG extends PacketIface> void registerPacket(Class<MSG>, Function<..., MSG>, ...)
        // delegating to PacketIface::encode and PacketIface::handle.
        var regMethodName: String? = null
        var packetIfaceName: String? = null
        var encodeMethodName: String? = null
        var handleMethodName: String? = null

        for (method in type.methods) {
            val typeParam = method.typeParameters.firstOrNull { it.typeBound.isNonEmpty } ?: continue
            val boundName = typeParam.typeBound.first().nameAsString
            val body = method.body.orElse(null) ?: continue
            val refs = body.findAll(MethodReferenceExpr::class.java)
                .filter { ref -> ref.scope.toString().substringAfterLast('.') == boundName }
            if (refs.size < 2) continue
            val callsRegisterMessageOrHelper = body.findAll(MethodCallExpr::class.java)
                .any { it.nameAsString == method.nameAsString || it.nameAsString == "registerMessage" }
            if (!callsRegisterMessageOrHelper) continue
            regMethodName = method.nameAsString
            packetIfaceName = boundName
            encodeMethodName = refs[0].identifier
            handleMethodName = refs[1].identifier
            break
        }
        if (regMethodName == null || packetIfaceName == null || encodeMethodName == null || handleMethodName == null) {
            return null
        }

        val packetInterface = resolveType(packetIfaceName, wrapper, parsedByFqn, parsedBySimple)
            ?.takeIf { it.topType.isInterface }
            ?: return null

        // Find channel creation metadata: namespaceExpr + protocolVersionExpr
        val maskedWrapper = pass.maskJavaCommentsAndLiterals(wrapper.source)
        val namedArgs = extractChannelNamedArgs(wrapper.source, maskedWrapper) ?: return null
        val namespaceExpr = namedArgs.first
        val namespaceOwnerFqn = resolveNamespaceOwnerFqn(namespaceExpr, wrapper, parsedByFqn, parsedBySimple)
        val protocolVersionExpr = extractProtocolVersionExpr(wrapper.unit)
            ?: return null to "[UNSUPPORTED_LOADER_API] SimpleChannel wrapper ${wrapper.fqn} uses an unprovable networkProtocolVersion(...) supplier expression ($RULE_ID)"

        // Collect all concrete packet registrations calling registerMethodName(P.class, P::new, NetworkDirection.*)
        val registrationCalls = type.findAll(MethodCallExpr::class.java).filter { call ->
            call.nameAsString == regMethodName &&
                call.arguments.size == 3 &&
                call.arguments[0] is ClassExpr
        }
        if (registrationCalls.isEmpty()) return null

        val subInterfaces = parsedByFqn.values.filter { pf ->
            pf.topType.isInterface && pf.topType.extendedTypes.any { it.nameAsString == packetInterface.topType.nameAsString }
        }
        val validInterfaces = (subInterfaces + packetInterface).map { it.topType.nameAsString }.toSet()

        val registeredPackets = mutableListOf<RegisteredPacketSpec>()
        for (call in registrationCalls) {
            val classExpr = call.arguments[0] as ClassExpr
            val packetSimple = classExpr.type.asString().substringAfterLast('.')
            val packetFile = resolveType(packetSimple, wrapper, parsedByFqn, parsedBySimple)
                ?: return null to "[UNSUPPORTED_LOADER_API] SimpleChannel packet wrapper ${wrapper.fqn} registers unresolved packet class '$packetSimple' ($RULE_ID)"

            val implementsIface = packetFile.topType.implementedTypes.any { it.nameAsString in validInterfaces }
            val hasBufCtor = packetFile.topType.constructors.any { ctor ->
                ctor.parameters.size == 1 && isByteBufType(ctor.parameters[0].typeAsString)
            }
            val hasEncode = packetFile.topType.methods.any { m ->
                m.nameAsString == encodeMethodName &&
                    m.parameters.size == 1 &&
                    isByteBufType(m.parameters[0].typeAsString)
            }
            if (!implementsIface || !hasBufCtor || !hasEncode) {
                return null to "[UNSUPPORTED_LOADER_API] Registered packet ${packetFile.fqn} does not match expected ${packetInterface.topType.nameAsString} buffer constructor/encoder contract ($RULE_ID)"
            }

            val dirArg = call.arguments[2]
            val registrationMethod = when {
                dirArg is NullLiteralExpr -> "playBidirectional"
                dirArg is FieldAccessExpr && dirArg.nameAsString == "PLAY_TO_CLIENT" -> "playToClient"
                dirArg is FieldAccessExpr && dirArg.nameAsString == "PLAY_TO_SERVER" -> "playToServer"
                dirArg is NameExpr && dirArg.nameAsString == "PLAY_TO_CLIENT" -> "playToClient"
                dirArg is NameExpr && dirArg.nameAsString == "PLAY_TO_SERVER" -> "playToServer"
                else -> return null to "[UNSUPPORTED_LOADER_API] Registered packet ${packetFile.fqn} uses unsupported NetworkDirection expression '$dirArg' ($RULE_ID)"
            }
            registeredPackets += RegisteredPacketSpec(packetFile, registrationMethod)
        }

        // Check for send(PacketDistributor.PacketTarget, ...) method and verify zero external callers
        val hasPacketTargetSend = type.methods.any { m ->
            m.parameters.any { it.typeAsString.contains("PacketTarget") }
        }
        if (hasPacketTargetSend) {
            val externalCallers = allSources.entries.filter { (path, src) ->
                if (path == wrapper.path) return@filter false
                val masked = pass.maskJavaCommentsAndLiterals(src)
                Regex("""\bPacketTarget\b""").containsMatchIn(masked) ||
                    (src.contains("PacketDistributor.") &&
                        Regex("""\.send\s*\(\s*PacketDistributor\.""").containsMatchIn(masked))
            }
            if (externalCallers.isNotEmpty()) {
                val firstCaller = externalCallers.first().key.fileName
                return null to "[UNSUPPORTED_LOADER_API] SimpleChannel wrapper ${wrapper.fqn} has external PacketDistributor.PacketTarget caller in $firstCaller ($RULE_ID)"
            }
        }

        // Verify any TRACKING_CHUNK method has a ServerLevel parameter in scope
        for (method in type.methods) {
            val bodyText = method.body.map { it.toString() }.orElse("")
            if (bodyText.contains("TRACKING_CHUNK")) {
                val hasServerLevel = method.parameters.any { it.typeAsString.substringAfterLast('.') == "ServerLevel" }
                if (!hasServerLevel) {
                    return null to "[UNSUPPORTED_LOADER_API] SimpleChannel wrapper ${wrapper.fqn}#${method.nameAsString} uses TRACKING_CHUNK without a ServerLevel parameter in scope ($RULE_ID)"
                }
            }
        }

        return WrapperSpec(
            wrapperFile = wrapper,
            channelFieldName = channelFieldName,
            namespaceExpr = namespaceExpr,
            namespaceOwnerFqn = namespaceOwnerFqn,
            protocolVersionExpr = protocolVersionExpr,
            registerMethodName = regMethodName,
            packetInterface = packetInterface,
            subInterfaces = subInterfaces,
            encodeMethodName = encodeMethodName,
            handleMethodName = handleMethodName,
            packets = registeredPackets,
            hasPacketTargetSendMethod = hasPacketTargetSend
        ) to null
    }

    private fun applyWrapperMigration(
        pass: StructuralRefactorPass,
        parser: JavaParser,
        spec: WrapperSpec,
        dryRun: Boolean,
        changes: MutableList<Change>,
        errors: MutableList<String>
    ) {
        val needsRegistryBuf = spec.packets.any { pkt ->
            val src = pkt.packetFile.source
            src.contains("RegistryFriendlyByteBuf") ||
                src.contains("ItemStack.STREAM_CODEC") ||
                src.contains("ItemStack.OPTIONAL_STREAM_CODEC") ||
                src.contains(".readItem(") ||
                src.contains(".writeItem(")
        }
        val bufType = if (needsRegistryBuf) "RegistryFriendlyByteBuf" else "FriendlyByteBuf"
        val bufImport = if (needsRegistryBuf) {
            "net.minecraft.network.RegistryFriendlyByteBuf"
        } else {
            "net.minecraft.network.FriendlyByteBuf"
        }

        val plannedWrites = linkedMapOf<Path, String>()

        // 1. Migrate base packet interface (e.g. ISimplePacket)
        val ifaceSrc = migratePacketInterface(pass, spec.packetInterface.source, spec, bufType, bufImport)
        if (!parser.parse(ifaceSrc).isSuccessful) {
            errors += "[UNSUPPORTED_LOADER_API] Generated invalid Java for packet interface ${spec.packetInterface.fqn} ($RULE_ID)"
            return
        }
        plannedWrites[spec.packetInterface.path] = ifaceSrc

        // 2. Migrate sub-interfaces (e.g. IThreadsafePacket)
        val delegateHandlerNames = linkedSetOf<String>()
        for (subIface in spec.subInterfaces) {
            val (subSrc, delegateName, subError) = migrateThreadsafeSubInterface(pass, subIface, spec)
            if (subError != null) {
                errors += subError
                return
            }
            if (delegateName != null) delegateHandlerNames += delegateName
            if (!parser.parse(subSrc).isSuccessful) {
                errors += "[UNSUPPORTED_LOADER_API] Generated invalid Java for packet sub-interface ${subIface.fqn} ($RULE_ID)"
                return
            }
            plannedWrites[subIface.path] = subSrc
        }

        // 3. Migrate concrete packet classes
        for (pktSpec in spec.packets) {
            val pktSrc = migrateConcretePacket(pass, pktSpec.packetFile, spec, bufType, bufImport, delegateHandlerNames)
            if (!parser.parse(pktSrc).isSuccessful) {
                errors += "[UNSUPPORTED_LOADER_API] Generated invalid Java for packet class ${pktSpec.packetFile.fqn} ($RULE_ID)"
                return
            }
            plannedWrites[pktSpec.packetFile.path] = pktSrc
        }

        // 4. Migrate wrapper class (e.g. IronChestNetwork)
        val wrapperSrc = migrateWrapperClass(pass, spec)
        if (!parser.parse(wrapperSrc).isSuccessful) {
            errors += "[UNSUPPORTED_LOADER_API] Generated invalid Java for network wrapper ${spec.wrapperFile.fqn} ($RULE_ID)"
            return
        }
        plannedWrites[spec.wrapperFile.path] = wrapperSrc

        for ((path, updated) in plannedWrites) {
            val original = path.readText()
            if (updated == original) continue
            if (!dryRun) path.writeText(updated)
            changes += Change(
                file = path,
                line = 1,
                description = "Migrate SimpleChannel packet wrapper hierarchy to NeoForge 1.21.1 CustomPacketPayload / RegisterPayloadHandlersEvent",
                before = "SimpleChannel + ${spec.packetInterface.topType.nameAsString} + NetworkEvent.Context",
                after = "CustomPacketPayload + IPayloadContext + RegisterPayloadHandlersEvent",
                confidence = Confidence.HIGH,
                ruleId = RULE_ID
            )
        }
    }

    private fun migratePacketInterface(
        pass: StructuralRefactorPass,
        source: String,
        spec: WrapperSpec,
        bufType: String,
        bufImport: String
    ): String {
        var result = source
        val ifaceName = spec.packetInterface.topType.nameAsString
        // Extend CustomPacketPayload
        Regex("""\binterface\s+${Regex.escape(ifaceName)}\b(\s*\{)""").find(result)?.let { m ->
            result = result.replaceRange(m.range, "interface $ifaceName extends CustomPacketPayload${m.groupValues[1]}")
        }
        Regex("""\binterface\s+${Regex.escape(ifaceName)}\s+extends\s+(?![^{]*\bCustomPacketPayload\b)([^{]+?)\{""").find(result)?.let { m ->
            result = result.replaceRange(m.range, "interface $ifaceName extends ${m.groupValues[1].trim()}, CustomPacketPayload {")
        }

        // Encode buffer type
        if (bufType == "RegistryFriendlyByteBuf") {
            result = Regex("""\bvoid\s+${Regex.escape(spec.encodeMethodName)}\s*\(\s*(?:final\s+)?FriendlyByteBuf\s+([A-Za-z_$][\w$]*)\s*\)""")
                .replace(result) { m -> "void ${spec.encodeMethodName}(RegistryFriendlyByteBuf ${m.groupValues[1]})" }
        }
        // Handle context type
        result = Regex("""\bvoid\s+${Regex.escape(spec.handleMethodName)}\s*\(\s*(?:final\s+)?Supplier\s*<\s*(?:net\.minecraftforge\.network\.)?NetworkEvent\.Context\s*>\s+([A-Za-z_$][\w$]*)\s*\)""")
            .replace(result) { m -> "void ${spec.handleMethodName}(IPayloadContext ${m.groupValues[1]})" }

        result = pass.addImportIfMissing(result, "net.minecraft.network.protocol.common.custom.CustomPacketPayload")
        result = pass.addImportIfMissing(result, "net.neoforged.neoforge.network.handling.IPayloadContext")
        result = pass.addImportIfMissing(result, bufImport)
        result = pass.removeImportIfPresent(result, "net.minecraftforge.network.NetworkEvent")
        if (!Regex("""\bSupplier\b""").containsMatchIn(pass.maskJavaCommentsAndLiterals(result))) {
            result = pass.removeImportIfPresent(result, "java.util.function.Supplier")
        }
        if (bufType == "RegistryFriendlyByteBuf" &&
            !Regex("""\bFriendlyByteBuf\b""").containsMatchIn(pass.maskJavaCommentsAndLiterals(result))
        ) {
            result = pass.removeImportIfPresent(result, "net.minecraft.network.FriendlyByteBuf")
        }
        return result
    }

    private fun migrateThreadsafeSubInterface(
        pass: StructuralRefactorPass,
        subIface: ParsedFile,
        spec: WrapperSpec
    ): Triple<String, String?, String?> {
        var result = subIface.source
        var delegateName: String? = null
        val defaultHandlePattern = Regex(
            """(?s)default\s+void\s+${Regex.escape(spec.handleMethodName)}\s*\(\s*(?:final\s+)?Supplier\s*<\s*(?:net\.minecraftforge\.network\.)?NetworkEvent\.Context\s*>\s+([A-Za-z_$][\w$]*)\s*\)\s*\{([^}]*)\}"""
        )
        val match = defaultHandlePattern.find(result)
        if (match != null) {
            val body = match.groupValues[2]
            val delegateMatch = Regex("""enqueueWork\s*\(\s*\(\s*\)\s*->\s*([A-Za-z_$][\w$]*)\s*\(""").find(body)
            delegateName = delegateMatch?.groupValues?.get(1)
            if (delegateName == null) {
                return Triple(
                    subIface.source,
                    null,
                    "[UNSUPPORTED_LOADER_API] Packet sub-interface ${subIface.fqn} default ${spec.handleMethodName} body does not match provable enqueueWork(() -> delegate(context)) pattern ($RULE_ID)"
                )
            }
            val replacement = "default void ${spec.handleMethodName}(IPayloadContext context) {\n" +
                "    context.enqueueWork(() -> $delegateName(context));\n" +
                "  }"
            result = result.replaceRange(match.range, replacement)
        }
        result = Regex("""\b(?:net\.minecraftforge\.network\.)?NetworkEvent\.Context\b""")
            .replace(result, "IPayloadContext")
        result = pass.addImportIfMissing(result, "net.neoforged.neoforge.network.handling.IPayloadContext")
        result = pass.removeImportIfPresent(result, "net.minecraftforge.network.NetworkEvent")
        if (!Regex("""\bSupplier\b""").containsMatchIn(pass.maskJavaCommentsAndLiterals(result))) {
            result = pass.removeImportIfPresent(result, "java.util.function.Supplier")
        }
        return Triple(result, delegateName, null)
    }

    private fun migrateConcretePacket(
        pass: StructuralRefactorPass,
        packetFile: ParsedFile,
        spec: WrapperSpec,
        bufType: String,
        bufImport: String,
        delegateHandlerNames: Set<String>
    ): String {
        var result = packetFile.source
        val className = packetFile.topType.nameAsString

        // Align buffer type on constructor and encode method
        if (bufType == "RegistryFriendlyByteBuf") {
            result = Regex("""\b${Regex.escape(className)}\s*\(\s*(final\s+)?FriendlyByteBuf\s+([A-Za-z_$][\w$]*)\s*\)""")
                .replace(result) { m -> "$className(${m.groupValues[1]}RegistryFriendlyByteBuf ${m.groupValues[2]})" }
            result = Regex("""\bvoid\s+${Regex.escape(spec.encodeMethodName)}\s*\(\s*(final\s+)?FriendlyByteBuf\s+([A-Za-z_$][\w$]*)\s*\)""")
                .replace(result) { m -> "void ${spec.encodeMethodName}(${m.groupValues[1]}RegistryFriendlyByteBuf ${m.groupValues[2]})" }
        }

        // Update NetworkEvent.Context -> IPayloadContext in handler methods
        result = Regex("""\bSupplier\s*<\s*(?:net\.minecraftforge\.network\.)?NetworkEvent\.Context\s*>""")
            .replace(result, "IPayloadContext")
        result = Regex("""\b(?:net\.minecraftforge\.network\.)?NetworkEvent\.Context\b""")
            .replace(result, "IPayloadContext")
        result = Regex("""(?m)^[ \t]*IPayloadContext\s+([A-Za-z_$][\w$]*)\s*=\s*([A-Za-z_$][\w$]*)\.get\(\)\s*;\s*\r?\n""")
            .replace(result, "")
        result = Regex("""(?m)^[ \t]*[A-Za-z_$][\w$]*\.setPacketHandled\s*\(\s*true\s*\)\s*;\s*\r?\n""")
            .replace(result, "")
        result = Regex("""\b([A-Za-z_$][\w$]*)\.getSender\s*\(\s*\)""")
            .replace(result) { m -> "((net.minecraft.server.level.ServerPlayer) ${m.groupValues[1]}.player())" }

        // Add TYPE, STREAM_CODEC, and type() if not already present
        if (!result.contains("CustomPacketPayload.Type<")) {
            val payloadId = toSnakeCase(className)
            val typeMembers = buildString {
                append("\n")
                append("  public static final CustomPacketPayload.Type<$className> TYPE = new CustomPacketPayload.Type<>(\n")
                append("      ResourceLocation.fromNamespaceAndPath(${spec.namespaceExpr}, \"$payloadId\"));\n")
                append("  public static final StreamCodec<$bufType, $className> STREAM_CODEC = StreamCodec.of(\n")
                append("      (buf, packet) -> packet.${spec.encodeMethodName}(buf), $className::new);\n\n")
                append("  @Override\n")
                append("  public CustomPacketPayload.Type<? extends CustomPacketPayload> type() {\n")
                append("    return TYPE;\n")
                append("  }\n")
            }
            val classOpen = Regex("""\bclass\s+${Regex.escape(className)}\b[^{]*\{""").find(result)
            if (classOpen != null) {
                val insertAt = classOpen.range.last + 1
                result = result.substring(0, insertAt) + typeMembers + result.substring(insertAt)
            }
        }

        result = pass.addImportIfMissing(result, "net.minecraft.network.protocol.common.custom.CustomPacketPayload")
        result = pass.addImportIfMissing(result, "net.minecraft.network.codec.StreamCodec")
        result = pass.addImportIfMissing(result, "net.minecraft.resources.ResourceLocation")
        result = pass.addImportIfMissing(result, "net.neoforged.neoforge.network.handling.IPayloadContext")
        result = pass.addImportIfMissing(result, bufImport)
        if (spec.namespaceOwnerFqn != null && spec.namespaceOwnerFqn.substringBeforeLast('.', "") != packetFile.pkg) {
            result = pass.addImportIfMissing(result, spec.namespaceOwnerFqn)
        }
        result = pass.removeImportIfPresent(result, "net.minecraftforge.network.NetworkEvent")
        if (!Regex("""\bSupplier\b""").containsMatchIn(pass.maskJavaCommentsAndLiterals(result))) {
            result = pass.removeImportIfPresent(result, "java.util.function.Supplier")
        }
        if (bufType == "RegistryFriendlyByteBuf" &&
            !Regex("""\bFriendlyByteBuf\b""").containsMatchIn(pass.maskJavaCommentsAndLiterals(result))
        ) {
            result = pass.removeImportIfPresent(result, "net.minecraft.network.FriendlyByteBuf")
        }
        return result
    }

    private fun migrateWrapperClass(
        pass: StructuralRefactorPass,
        spec: WrapperSpec
    ): String {
        var result = spec.wrapperFile.source
        val className = spec.wrapperFile.topType.nameAsString
        val ch = Regex.escape(spec.channelFieldName)

        // 1. Remove SimpleChannel field and `private int id = 0;` counter field
        result = Regex("""(?m)^[ \t]*(?:public|protected|private)?\s*(?:static\s+)?(?:final\s+)?SimpleChannel\s+$ch\s*;\s*\r?\n?""")
            .replace(result, "")
        result = Regex("""(?m)^[ \t]*(?:private|protected|public)?\s*int\s+id\s*=\s*0\s*;\s*\r?\n?""")
            .replace(result, "")

        // 2. Remove `this.network = NetworkRegistry...simpleChannel();` statement
        result = removeStatementMatching(result, Regex("""(?:this\.)?$ch\s*=\s*NetworkRegistry\b"""))

        // 3. Remove registerPacket(...) helper method declarations and unreferenced send(PacketTarget, ...)
        result = removeMethodsMatching(result) { header ->
            Regex("""\b${Regex.escape(spec.registerMethodName)}\s*\(""").containsMatchIn(header) ||
                (spec.hasPacketTargetSendMethod && header.contains("PacketTarget"))
        }

        // 4. Remove registerPacket(...) call statements inside setup() or elsewhere
        result = removeStatementMatching(result, Regex("""(?m)^[ \t]*(?:[A-Za-z_$][\w$]*\.)?${Regex.escape(spec.registerMethodName)}\s*\("""))

        // 5. Rewrite legacy sends inside wrapper methods
        // 5a. TRACKING_CHUNK: find enclosing method's ServerLevel parameter
        result = rewriteTrackingChunkSends(result, spec.channelFieldName)

        // 5b. Direct SimpleChannel sends (in case TextReplacementPass did not run beforehand)
        result = Regex("""(?:this\.)?$ch\.sendToServer\s*\(\s*([^;]+?)\s*\)""")
            .replace(result) { m -> "PacketDistributor.sendToServer(${castToPayload(m.groupValues[1])})" }
        result = Regex("""(?:this\.)?$ch\.sendTo\s*\(\s*([^,]+?)\s*,\s*([A-Za-z_$][\w$]*)\.connection\.connection\s*,\s*NetworkDirection\.PLAY_TO_CLIENT\s*\)""")
            .replace(result) { m -> "PacketDistributor.sendToPlayer(${m.groupValues[2]}, ${castToPayload(m.groupValues[1])})" }
        result = Regex("""(?:this\.)?$ch\.send\s*\(\s*PacketDistributor\.TRACKING_ENTITY_AND_SELF\.with\s*\(\s*\(\s*\)\s*->\s*([^)]+?)\s*\)\s*,\s*([^;]+?)\s*\)""")
            .replace(result) { m -> "PacketDistributor.sendToPlayersTrackingEntityAndSelf(${m.groupValues[1].trim()}, ${castToPayload(m.groupValues[2])})" }
        result = Regex("""(?:this\.)?$ch\.send\s*\(\s*PacketDistributor\.TRACKING_ENTITY\.with\s*\(\s*\(\s*\)\s*->\s*([^)]+?)\s*\)\s*,\s*([^;]+?)\s*\)""")
            .replace(result) { m -> "PacketDistributor.sendToPlayersTrackingEntity(${m.groupValues[1].trim()}, ${castToPayload(m.groupValues[2])})" }

        // 5c. Already-migrated PacketDistributor calls passing an `Object` argument -> cast to CustomPacketPayload
        result = Regex("""PacketDistributor\.sendToServer\s*\(\s*([A-Za-z_$][\w$]*)\s*\)""")
            .replace(result) { m -> "PacketDistributor.sendToServer((CustomPacketPayload) ${m.groupValues[1]})" }
        result = Regex("""PacketDistributor\.sendToPlayer\s*\(\s*([^,]+?)\s*,\s*([A-Za-z_$][\w$]*)\s*\)""")
            .replace(result) { m -> "PacketDistributor.sendToPlayer(${m.groupValues[1].trim()}, (CustomPacketPayload) ${m.groupValues[2]})" }
        result = Regex("""PacketDistributor\.sendToPlayersTrackingEntityAndSelf\s*\(\s*([^,]+?)\s*,\s*([A-Za-z_$][\w$]*)\s*\)""")
            .replace(result) { m -> "PacketDistributor.sendToPlayersTrackingEntityAndSelf(${m.groupValues[1].trim()}, (CustomPacketPayload) ${m.groupValues[2]})" }
        result = Regex("""PacketDistributor\.sendToPlayersTrackingEntity\s*\(\s*([^,]+?)\s*,\s*([A-Za-z_$][\w$]*)\s*\)""")
            .replace(result) { m -> "PacketDistributor.sendToPlayersTrackingEntity(${m.groupValues[1].trim()}, (CustomPacketPayload) ${m.groupValues[2]})" }

        // 6. Add @EventBusSubscriber(modid = ..., bus = EventBusSubscriber.Bus.MOD) and RegisterPayloadHandlersEvent handler
        if (!result.contains("@EventBusSubscriber")) {
            Regex("""(?m)^([ \t]*)(public\s+class\s+${Regex.escape(className)}\b)""").find(result)?.let { m ->
                result = result.replaceRange(
                    m.range,
                    "${m.groupValues[1]}@EventBusSubscriber(modid = ${spec.namespaceExpr}, bus = EventBusSubscriber.Bus.MOD)\n${m.groupValues[1]}${m.groupValues[2]}"
                )
            }
        }
        val registrations = spec.packets.joinToString("\n") { pkt ->
            val pktSimple = pkt.packetFile.topType.nameAsString
            "    registrar.${pkt.registrationMethod}($pktSimple.TYPE, $pktSimple.STREAM_CODEC, (payload, context) -> payload.${spec.handleMethodName}(context));"
        }
        val registerMethod = """

  @SubscribeEvent
  public static void registerPayloads(final RegisterPayloadHandlersEvent event) {
    final PayloadRegistrar registrar = event.registrar(${spec.protocolVersionExpr});
$registrations
  }
"""
        val lastBrace = result.lastIndexOf('}')
        if (lastBrace > 0) {
            result = result.substring(0, lastBrace) + registerMethod + "\n" + result.substring(lastBrace)
        }

        // 7. Imports
        result = pass.addImportIfMissing(result, "net.minecraft.network.protocol.common.custom.CustomPacketPayload")
        result = pass.addImportIfMissing(result, "net.neoforged.bus.api.SubscribeEvent")
        result = pass.addImportIfMissing(result, "net.neoforged.fml.common.EventBusSubscriber")
        result = pass.addImportIfMissing(result, "net.neoforged.neoforge.network.PacketDistributor")
        result = pass.addImportIfMissing(result, "net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent")
        result = pass.addImportIfMissing(result, "net.neoforged.neoforge.network.registration.PayloadRegistrar")
        for (pkt in spec.packets) {
            if (pkt.packetFile.pkg != spec.wrapperFile.pkg && pkt.packetFile.pkg.isNotBlank()) {
                result = pass.addImportIfMissing(result, pkt.packetFile.fqn)
            }
        }
        for (legacyImport in listOf(
            "net.minecraftforge.network.NetworkDirection",
            "net.minecraftforge.network.NetworkEvent",
            "net.minecraftforge.network.NetworkRegistry",
            "net.minecraftforge.network.simple.SimpleChannel"
        )) {
            result = pass.removeImportIfPresent(result, legacyImport)
        }
        val masked = pass.maskJavaCommentsAndLiterals(result)
        for ((simple, fqn) in listOf(
            spec.packetInterface.topType.nameAsString to spec.packetInterface.fqn,
            "FriendlyByteBuf" to "net.minecraft.network.FriendlyByteBuf",
            "ResourceLocation" to "net.minecraft.resources.ResourceLocation",
            "BiConsumer" to "java.util.function.BiConsumer",
            "Function" to "java.util.function.Function",
            "Optional" to "java.util.Optional",
            "Supplier" to "java.util.function.Supplier"
        )) {
            val withoutImport = pass.removeImportIfPresent(masked, fqn)
            if (!Regex("""\b${Regex.escape(simple)}\b""").containsMatchIn(withoutImport)) {
                result = pass.removeImportIfPresent(result, fqn)
            }
        }
        return result
    }

    private fun rewriteTrackingChunkSends(source: String, channelFieldName: String): String {
        val ch = Regex.escape(channelFieldName)
        val methodHeader = Regex("""(?m)^[ \t]*(?:public|protected|private)?\s*(?:static\s+)?void\s+[A-Za-z_$][\w$]*\s*\(([^)]*)\)\s*\{""")
        var result = source
        var cursor = 0
        while (true) {
            val match = methodHeader.find(result, cursor) ?: break
            val openBrace = result.indexOf('{', match.range.last - 1)
            val closeBrace = findMatchingBraceLocal(result, openBrace)
            if (openBrace < 0 || closeBrace < 0) {
                cursor = match.range.last + 1
                continue
            }
            val body = result.substring(openBrace + 1, closeBrace)
            if (!body.contains("TRACKING_CHUNK")) {
                cursor = closeBrace + 1
                continue
            }
            val serverLevelParam = Regex("""\bServerLevel\s+([A-Za-z_$][\w$]*)\b""")
                .find(match.groupValues[1])?.groupValues?.get(1)
            if (serverLevelParam == null) {
                cursor = closeBrace + 1
                continue
            }
            val rewrittenBody = Regex(
                """(?:this\.)?$ch\.send\s*\(\s*PacketDistributor\.TRACKING_CHUNK\.with\s*\(\s*\(\s*\)\s*->\s*([^)]+?)\s*\)\s*,\s*([^;]+?)\s*\)"""
            ).replace(body) { m ->
                val chunkExpr = m.groupValues[1].trim()
                val msgExpr = castToPayload(m.groupValues[2])
                "PacketDistributor.sendToPlayersTrackingChunk($serverLevelParam, $chunkExpr.getPos(), $msgExpr)"
            }
            result = result.substring(0, openBrace + 1) + rewrittenBody + result.substring(closeBrace)
            cursor = openBrace + 1 + rewrittenBody.length + 1
        }
        return result
    }

    private fun castToPayload(expr: String): String {
        val trimmed = expr.trim()
        return if (trimmed.startsWith("(CustomPacketPayload)")) trimmed else "(CustomPacketPayload) $trimmed"
    }

    private fun removeStatementMatching(source: String, needle: Regex): String {
        var result = source
        while (true) {
            val match = needle.find(result) ?: break
            val lineStart = result.lastIndexOf('\n', match.range.first).let { if (it < 0) 0 else it + 1 }
            val semi = findStatementSemicolon(result, match.range.first)
            if (semi < 0) break
            var end = semi + 1
            while (end < result.length && (result[end] == ' ' || result[end] == '\t')) end++
            if (end < result.length && result[end] == '\r') end++
            if (end < result.length && result[end] == '\n') end++
            result = result.removeRange(lineStart, end)
        }
        return result
    }

    private fun findStatementSemicolon(source: String, from: Int): Int {
        var paren = 0
        var brace = 0
        var inStr = false
        var esc = false
        for (i in from until source.length) {
            val c = source[i]
            if (inStr) {
                if (c == '"' && !esc) inStr = false
                esc = c == '\\' && !esc
                continue
            }
            when (c) {
                '"' -> { inStr = true; esc = false }
                '(' -> paren++
                ')' -> if (paren > 0) paren--
                '{' -> brace++
                '}' -> if (brace > 0) brace--
                ';' -> if (paren == 0 && brace == 0) return i
            }
        }
        return -1
    }

    private fun removeMethodsMatching(source: String, predicate: (String) -> Boolean): String {
        var result = source
        val methodStart = Regex(
            """(?m)^[ \t]*(?:public|protected|private)\s+(?:static\s+)?(?:<[^>]+>\s+)?void\s+[A-Za-z_$][\w$]*\s*\([^)]*\)\s*\{"""
        )
        var cursor = 0
        while (true) {
            val match = methodStart.find(result, cursor) ?: break
            val openBrace = result.indexOf('{', match.range.last - 1)
            val closeBrace = findMatchingBraceLocal(result, openBrace)
            if (openBrace < 0 || closeBrace < 0) {
                cursor = match.range.last + 1
                continue
            }
            if (!predicate(match.value)) {
                cursor = closeBrace + 1
                continue
            }
            // Also trim preceding javadoc comment if immediately attached
            var start = match.range.first
            val before = result.substring(0, start)
            val javadocMatch = Regex("""(?s)(?:^|\n)[ \t]*/\*\*(?:(?!\*/).)*\*/[ \t]*\r?\n[ \t]*$""").find(before)
            if (javadocMatch != null) {
                start = if (javadocMatch.value.startsWith("\n")) javadocMatch.range.first + 1 else javadocMatch.range.first
            }
            var end = closeBrace + 1
            if (end < result.length && result[end] == '\r') end++
            if (end < result.length && result[end] == '\n') end++
            result = result.removeRange(start, end)
            cursor = start
        }
        return result
    }

    private fun findMatchingBraceLocal(source: String, openBrace: Int): Int {
        if (openBrace < 0 || openBrace >= source.length || source[openBrace] != '{') return -1
        var depth = 0
        var inStr = false
        var esc = false
        for (i in openBrace until source.length) {
            val c = source[i]
            if (inStr) {
                if (c == '"' && !esc) inStr = false
                esc = c == '\\' && !esc
                continue
            }
            when (c) {
                '"' -> { inStr = true; esc = false }
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    private fun extractChannelNamedArgs(source: String, masked: String): Pair<String, String>? {
        val pattern = Regex(
            """NetworkRegistry\s*\.\s*(?:ChannelBuilder\s*\.\s*named|newSimpleChannel)\s*\(\s*(?:ResourceLocation\.fromNamespaceAndPath|new\s+ResourceLocation)\s*\("""
        )
        val match = pattern.find(masked) ?: return null
        val innerOpen = masked.indexOf('(', match.range.last)
        if (innerOpen < 0) return null
        var depth = 0
        var comma = -1
        var close = -1
        for (i in innerOpen until masked.length) {
            when (masked[i]) {
                '(' -> depth++
                ')' -> {
                    depth--
                    if (depth == 0) {
                        close = i
                        break
                    }
                }
                ',' -> if (depth == 1 && comma < 0) comma = i
            }
        }
        if (comma < 0 || close < 0) return null
        val ns = source.substring(innerOpen + 1, comma).trim()
        val path = source.substring(comma + 1, close).trim()
        return if (ns.isNotBlank() && path.isNotBlank()) ns to path else null
    }

    private fun extractProtocolVersionExpr(unit: CompilationUnit): String? {
        val call = unit.findAll(MethodCallExpr::class.java)
            .firstOrNull { it.nameAsString == "networkProtocolVersion" && it.arguments.size == 1 }
            ?: return null
        val arg = call.arguments[0]
        return when (arg) {
            is LambdaExpr -> {
                if (arg.parameters.isNotEmpty()) return null
                when (val body = arg.body) {
                    is com.github.javaparser.ast.stmt.ExpressionStmt -> body.expression.toString().trim()
                    is com.github.javaparser.ast.stmt.BlockStmt -> {
                        val single = body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt
                        single?.expression?.map { it.toString().trim() }?.orElse(null)
                    }
                    else -> null
                }
            }
            is MethodReferenceExpr -> {
                if (arg.identifier == "new") null else "${arg.scope}.${arg.identifier}()"
            }
            else -> null
        }
    }

    private fun resolveNamespaceOwnerFqn(
        namespaceExpr: String,
        wrapper: ParsedFile,
        parsedByFqn: Map<String, ParsedFile>,
        parsedBySimple: Map<String, List<ParsedFile>>
    ): String? {
        val ownerSimple = Regex("""^([A-Za-z_$][\w$]*)\.[A-Za-z_$][\w$]*$""")
            .find(namespaceExpr)?.groupValues?.get(1) ?: return null
        return resolveType(ownerSimple, wrapper, parsedByFqn, parsedBySimple)?.fqn
            ?: wrapper.unit.imports
                .firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == ownerSimple }
                ?.nameAsString
    }

    private fun resolveType(
        simpleName: String,
        context: ParsedFile,
        parsedByFqn: Map<String, ParsedFile>,
        parsedBySimple: Map<String, List<ParsedFile>>
    ): ParsedFile? {
        context.unit.imports
            .firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == simpleName }
            ?.let { imp -> parsedByFqn[imp.nameAsString]?.let { return it } }
        val samePkg = if (context.pkg.isBlank()) simpleName else "${context.pkg}.$simpleName"
        parsedByFqn[samePkg]?.let { return it }
        for (imp in context.unit.imports.filter { !it.isStatic && it.isAsterisk }) {
            parsedByFqn["${imp.nameAsString}.$simpleName"]?.let { return it }
        }
        return parsedBySimple[simpleName]?.singleOrNull()
    }

    private fun isByteBufType(typeName: String): Boolean {
        val simple = typeName.substringAfterLast('.')
        return simple == "FriendlyByteBuf" || simple == "RegistryFriendlyByteBuf"
    }

    private fun toSnakeCase(name: String): String =
        name.replace(Regex("""([a-z0-9])([A-Z])"""), "$1_$2")
            .replace(Regex("""([A-Z]+)([A-Z][a-z])"""), "$1_$2")
            .lowercase()
}
