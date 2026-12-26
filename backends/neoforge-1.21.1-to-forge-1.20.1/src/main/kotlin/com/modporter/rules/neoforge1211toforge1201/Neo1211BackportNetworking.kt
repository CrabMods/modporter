package com.modporter.rules.neoforge1211toforge1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Lowers proven NeoForge 1.21.1 `RegisterPayloadHandlersEvent` + `CustomPacketPayload` +
 * `StreamCodec` + `IPayloadContext` + `PacketDistributor` + `NetworkRegistry.hasChannel`
 * to Forge 1.20.1 `SimpleChannel` (`NetworkRegistry.newSimpleChannel`).
 *
 * Uses surgical span edits so nested payload records and sibling helper methods in the
 * registrar class (e.g., `syncToClient`, `handleSyncOnClient`) are preserved verbatim.
 *
 * Strictly refuses:
 * - `configurationToClient` / `configurationToServer` / `configurationBidirectional`
 * - Dynamic or conditional payload registration
 * - Unproven `StreamCodec` expressions or non-standard handlers
 * - `ctx.player()` inside `BIDIRECTIONAL` handlers
 *
 * Unlowered constructs are left untouched so [Neo1211ToForge1201ApiPass] rejects them loudly.
 */
internal class Neo1211BackportNetworking(
    private val symbols: Neo1211SourceClasspath
) : Pass {
    override val name = "Backport proven CustomPacketPayload networking to Forge 1.20.1 SimpleChannel"
    override val order = 4
    override val migratesBuildRoot = true

    private val excluded = setOf(".git", ".gradle", "build", "out", "run", "runs")

    private data class PayloadEntry(
        val direction: String, // "PLAY_TO_CLIENT", "PLAY_TO_SERVER", or "BIDIRECTIONAL"
        val payloadSimpleName: String,
        val payloadFqn: String,
        val handlerExpr: String // e.g., "Packet::handle" or "Registrar::handleSyncOnClient"
    )

    private data class RegistrarFile(
        val file: Path,
        val unit: CompilationUnit,
        val source: String,
        val classDecl: ClassOrInterfaceDeclaration,
        val classFqn: String,
        val registerMethod: MethodDeclaration,
        val channelNameExpr: String,
        val protocolVersionExpr: String,
        val entries: List<PayloadEntry>,
        val hasEventBusSubscriber: Boolean,
        val hasOtherSubscribeEvents: Boolean
    )

    private data class CodecField(
        val readExpr: String,
        val writeExpr: (String) -> String
    )

    private data class SpanEdit(val start: Int, val before: String, val after: String)

    override fun analyze(projectDir: Path): PassResult = process(projectDir, apply = false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, apply = true)

    private fun process(project: Path, apply: Boolean): PassResult {
        if (!project.isDirectory(NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(symbols.parserConfiguration())
        val changes = mutableListOf<Change>()
        val errors = mutableListOf<String>()

        val javaFiles = mutableListOf<Path>()
        Files.walk(project).use { stream ->
            stream.filter { it.isRegularFile(NOFOLLOW_LINKS) && it.extension == "java" }.sorted().forEach { file ->
                val parts = project.relativize(file).map { it.toString() }
                val srcIdx = parts.indices.firstOrNull { parts[it] == "src" && parts.getOrNull(it + 2) == "java" }
                if (srcIdx == null || parts.take(srcIdx).any { it in excluded }) return@forEach
                javaFiles.add(file)
            }
        }

        val quickText = javaFiles.associateWith { it.readText() }
        val regFiles = quickText.entries.filter {
            "RegisterPayloadHandlersEvent" in it.value
        }
        if (regFiles.isEmpty()) return PassResult(name, emptyList())

        // Parse all files that participate in networking, indexing both top-level and nested types.
        val units = linkedMapOf<Path, CompilationUnit>()
        val classesByFqn = linkedMapOf<String, Pair<Path, TypeDeclaration<*>>>()
        val classesBySimple = linkedMapOf<String, MutableList<Pair<Path, TypeDeclaration<*>>>>()
        for ((f, text) in quickText) {
            if ("RegisterPayloadHandlersEvent" !in text &&
                "CustomPacketPayload" !in text &&
                "PacketDistributor" !in text &&
                "NetworkRegistry" !in text &&
                "@Mod" !in text
            ) continue
            val p = parser.parse(text)
            if (!p.isSuccessful) continue
            val u = p.result.orElseThrow()
            units[f] = u
            val pkg = u.packageDeclaration.map { it.nameAsString + "." }.orElse("")
            fun indexType(prefix: String, t: TypeDeclaration<*>) {
                val fqn = prefix + t.nameAsString
                classesByFqn[fqn] = f to t
                classesBySimple.getOrPut(t.nameAsString) { mutableListOf() } += (f to t)
                for (m in t.members) {
                    if (m is TypeDeclaration<*>) indexType("$fqn.", m)
                }
            }
            for (t in u.types) indexType(pkg, t)
        }

        val parsedRegistrars = mutableListOf<RegistrarFile>()
        for ((file, _) in regFiles) {
            val u = units[file] ?: continue
            val text = quickText.getValue(file)
            val rf = parseRegistrar(file, u, text, classesByFqn, classesBySimple) ?: return PassResult(
                name, emptyList(),
                errors = listOf("${project.relativize(file)}: RegisterPayloadHandlersEvent uses unsupported configuration/dynamic/unproven registration shape")
            )
            parsedRegistrars += rf
        }
        if (parsedRegistrars.isEmpty()) return PassResult(name, emptyList())

        // Collect surgical SpanEdits per file so a registrar class and its nested payload records merge cleanly.
        val fileEdits = linkedMapOf<Path, MutableList<SpanEdit>>()
        val fileRemoveImports = linkedMapOf<Path, MutableSet<String>>()
        val fileAddImports = linkedMapOf<Path, MutableSet<String>>()
        val payloadChannels = mutableMapOf<String, String>()
        val payloadTypeIdExprs = mutableMapOf<String, String>()
        val loweredPayloadNames = mutableSetOf<String>()

        for (rf in parsedRegistrars) {
            val rEdits = fileEdits.getOrPut(rf.file) { mutableListOf() }
            val rImports = fileRemoveImports.getOrPut(rf.file) { mutableSetOf() }
            val rAddImports = fileAddImports.getOrPut(rf.file) { mutableSetOf() }
            val starts = computeLineStarts(rf.source)

            // Replace ONLY the register(RegisterPayloadHandlersEvent) method body/declaration with SimpleChannel fields + register().
            val (ms, me) = bounds(rf.registerMethod, starts)
            rEdits += SpanEdit(ms, rf.source.substring(ms, me), buildRegistrarMembers(rf, rAddImports))

            // Strip @EventBusSubscriber on the registrar ONLY if there are no other @SubscribeEvent methods.
            if (rf.hasEventBusSubscriber && !rf.hasOtherSubscribeEvents) {
                val ebsAnn = rf.classDecl.annotations.firstOrNull {
                    it.nameAsString == "EventBusSubscriber" || it.nameAsString == "net.neoforged.fml.common.EventBusSubscriber"
                }
                if (ebsAnn != null) {
                    var (as_, ae) = bounds(ebsAnn, starts)
                    while (ae < rf.source.length && (rf.source[ae] == '\r' || rf.source[ae] == '\n')) ae++
                    rEdits += SpanEdit(as_, rf.source.substring(as_, ae), "")
                }
                rImports += "net.neoforged.fml.common.EventBusSubscriber"
                rImports += "net.neoforged.bus.api.SubscribeEvent"
            }
            rImports += "net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent"
            rImports += "net.neoforged.neoforge.network.registration.PayloadRegistrar"

            // Also rewrite any handler methods living directly on the registrar class (e.g., `handleSyncOnClient`).
            for (entry in rf.entries) {
                if ("::" in entry.handlerExpr) {
                    val (ownerRef, methodName) = entry.handlerExpr.split("::", limit = 2)
                    val ownerSimple = ownerRef.substringAfterLast('.')
                    if (ownerSimple == rf.classDecl.nameAsString || ownerRef == rf.classFqn) {
                        val hMethod = rf.classDecl.methods.firstOrNull {
                            it.nameAsString == methodName && it.parameters.size == 2 &&
                                isPayloadContextType(it.getParameter(1).typeAsString)
                        }
                        if (hMethod != null) {
                            val hEdits = collectHandlerEdits(rf.source, rf.unit, starts, hMethod, entry.direction, rAddImports)
                                ?: return PassResult(
                                    name, emptyList(),
                                    errors = listOf("${project.relativize(rf.file)}: Handler $methodName uses unsupported IPayloadContext usage")
                                )
                            rEdits += hEdits
                            rImports += "net.neoforged.neoforge.network.handling.IPayloadContext"
                        }
                    }
                }
            }

            // Collect edits for every registered payload class/record (whether top-level or nested in the registrar!).
            for (entry in rf.entries) {
                val (pFile, pType) = classesByFqn[entry.payloadFqn]
                    ?: classesBySimple[entry.payloadSimpleName]?.singleOrNull()
                    ?: return PassResult(
                        name, emptyList(),
                        errors = listOf("${project.relativize(rf.file)}: Could not uniquely resolve payload type ${entry.payloadFqn}")
                    )
                val pSource = quickText.getValue(pFile)
                val pUnit = units.getValue(pFile)
                val pAddImports = fileAddImports.getOrPut(pFile) { mutableSetOf() }
                val pEdits = collectPayloadEdits(pSource, pUnit, pType, entry, pAddImports)
                    ?: return PassResult(
                        name, emptyList(),
                        errors = listOf("${project.relativize(pFile)}: CustomPacketPayload ${entry.payloadSimpleName} uses unproven StreamCodec or handler shape")
                    )
                fileEdits.getOrPut(pFile) { mutableListOf() } += pEdits
                fileRemoveImports.getOrPut(pFile) { mutableSetOf() } += listOf(
                    "net.minecraft.network.codec.StreamCodec",
                    "net.minecraft.network.codec.ByteBufCodecs",
                    "net.minecraft.network.protocol.common.custom.CustomPacketPayload",
                    "net.neoforged.neoforge.network.handling.IPayloadContext",
                    "io.netty.buffer.ByteBuf"
                )
                payloadChannels[entry.payloadSimpleName] = "${rf.classFqn}.CHANNEL"
                payloadChannels[entry.payloadFqn] = "${rf.classFqn}.CHANNEL"
                loweredPayloadNames += entry.payloadSimpleName
                loweredPayloadNames += entry.payloadFqn
                extractPayloadTypeIdExpr(pType)?.let { idExpr ->
                    payloadTypeIdExprs[entry.payloadSimpleName] = idExpr
                    payloadTypeIdExprs[entry.payloadFqn] = idExpr
                }
            }
        }

        // Apply all surgical edits per file (so registrar + nested payloads combine with zero overwrites).
        val plannedText = linkedMapOf<Path, String>()
        for ((file, edits) in fileEdits) {
            val orig = quickText.getValue(file)
            val applied = applySpanEdits(orig, edits)
                ?: return PassResult(
                    name, emptyList(),
                    errors = listOf("${project.relativize(file)}: Overlapping networking AST edits; refusing unsafe rewrite")
                )
            var cleaned = applied
            for (imp in fileRemoveImports[file].orEmpty()) {
                // Keep import if still referenced anywhere in the rewritten text (e.g., sibling method uses @SubscribeEvent).
                val simple = imp.substringAfterLast('.')
                val withoutImp = cleaned.replace(Regex("""(?m)^import\s+${Regex.escape(imp)};\r?\n?"""), "")
                val stillUsed = if (imp in setOf(
                        "net.neoforged.bus.api.SubscribeEvent",
                        "net.neoforged.fml.common.EventBusSubscriber",
                        "io.netty.buffer.ByteBuf"
                    )
                ) {
                    Regex("""(?<![A-Za-z0-9_$])${Regex.escape(simple)}(?![A-Za-z0-9_$])""").containsMatchIn(withoutImp)
                } else {
                    false
                }
                if (!stillUsed) cleaned = withoutImp
            }
            plannedText[file] = insertSafeImports(cleaned, fileAddImports[file].orEmpty())
        }

        val defaultChannel = if (parsedRegistrars.size == 1) "${parsedRegistrars.single().classFqn}.CHANNEL" else null

        // Wire `RegistrarClass.register();` into @Mod constructor for any registrar whose event listener was removed.
        val modHooked = mutableSetOf<String>()
        for ((file, u) in units) {
            val text = plannedText[file] ?: quickText.getValue(file)
            if ("addListener" !in text) continue
            val mPkg = u.packageDeclaration.map { it.nameAsString }.orElse("")
            val addImps = linkedSetOf<String>()
            var next = text
            for (rf in parsedRegistrars) {
                val addListenerRe = Regex("""(?m)^[ \t]*[A-Za-z0-9_.]+\.addListener\([ \t]*(?:${Regex.escape(rf.classFqn)}|${Regex.escape(rf.classDecl.nameAsString)})::${Regex.escape(rf.registerMethod.nameAsString)}[ \t]*\);[ \t]*\r?\n?""")
                if (addListenerRe.containsMatchIn(next)) {
                    val regRef = if (rf.classFqn.substringBeforeLast('.', "") == mPkg) {
                        rf.classDecl.nameAsString
                    } else {
                        shortOrFqn(rf.classFqn, u, addImps)
                    }
                    next = addListenerRe.replace(next, "        $regRef.register();\n")
                    modHooked += rf.classFqn
                }
            }
            if (next != text) plannedText[file] = insertSafeImports(next, addImps)
        }

        val pendingCalls = parsedRegistrars.filter { it.classFqn !in modHooked }
        if (pendingCalls.isNotEmpty()) {
            val modEntry = units.entries.firstOrNull { (f, u) ->
                val text = plannedText[f] ?: quickText.getValue(f)
                u.types.any { t -> t is ClassOrInterfaceDeclaration && t.annotations.any { it.nameAsString == "Mod" || it.nameAsString == "net.neoforged.fml.common.Mod" } } &&
                    "@Mod" in text
            }
            if (modEntry != null) {
                val (mFile, mUnit) = modEntry
                val mPkg = mUnit.packageDeclaration.map { it.nameAsString }.orElse("")
                val mSource = plannedText[mFile] ?: quickText.getValue(mFile)
                val modCls = mUnit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
                    .first { t -> t.annotations.any { it.nameAsString == "Mod" || it.nameAsString == "net.neoforged.fml.common.Mod" } }
                val ctor = modCls.constructors.firstOrNull()
                if (ctor != null) {
                    val addImps = linkedSetOf<String>()
                    val starts = computeLineStarts(mSource)
                    val bp = ctor.body.range.orElseThrow().begin
                    val openIdx = starts[bp.line - 1] + bp.column
                    val calls = pendingCalls.joinToString("") { rf ->
                        val regRef = if (rf.classFqn.substringBeforeLast('.', "") == mPkg) {
                            rf.classDecl.nameAsString
                        } else {
                            shortOrFqn(rf.classFqn, mUnit, addImps)
                        }
                        "\n        $regRef.register();"
                    }
                    plannedText[mFile] = insertSafeImports(mSource.substring(0, openIdx) + calls + mSource.substring(openIdx), addImps)
                }
            }
        }

        // Rewrite PacketDistributor.*, NetworkRegistry.hasChannel, <LoweredPayload>.TYPE.id(),
        // and private static StreamCodec<FriendlyByteBuf, T> round-trip helpers on lowered payloads.
        for ((file, text) in quickText) {
            val before = plannedText[file] ?: text
            val hasTypeIdRef = payloadTypeIdExprs.isNotEmpty() && ".TYPE.id()" in before
            val hasStreamCodecRef = loweredPayloadNames.isNotEmpty() && "StreamCodec" in before && ".STREAM_CODEC" in before
            if ("PacketDistributor" !in before && "NetworkRegistry" !in before && !hasTypeIdRef && !hasStreamCodecRef) continue
            val reparsed = parser.parse(before)
            if (!reparsed.isSuccessful) continue
            val curUnit = reparsed.result.orElseThrow()
            var after = before
            if ("PacketDistributor" in after || "NetworkRegistry" in after) {
                after = rewriteSendSites(after, curUnit, payloadChannels, defaultChannel)
            }
            if (hasTypeIdRef) {
                val u2 = if (after === before) curUnit else parser.parse(after).result.orElse(curUnit)
                after = rewritePayloadTypeIdRefs(after, u2, payloadTypeIdExprs)
            }
            if (hasStreamCodecRef) {
                val u3 = if (after === before) curUnit else parser.parse(after).result.orElse(curUnit)
                after = rewriteStreamCodecHelpers(after, u3, loweredPayloadNames)
            }
            if (after != before) plannedText[file] = after
        }

        for ((file, after) in plannedText) {
            val before = quickText.getValue(file)
            if (before != after) {
                if (apply) file.writeText(after)
                changes += Change(
                    file, 1,
                    "Backport CustomPacketPayload/RegisterPayloadHandlersEvent to Forge 1.20.1 SimpleChannel",
                    before, after, Confidence.HIGH, "backport-simplechannel-1201"
                )
            }
        }
        return PassResult(name, changes, errors)
    }

    private fun parseRegistrar(
        file: Path,
        unit: CompilationUnit,
        source: String,
        classesByFqn: Map<String, Pair<Path, TypeDeclaration<*>>>,
        classesBySimple: Map<String, List<Pair<Path, TypeDeclaration<*>>>>
    ): RegistrarFile? {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val cls = unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()
            .singleOrNull { c ->
                c.methods.any { m -> m.parameters.size == 1 && m.getParameter(0).typeAsString.endsWith("RegisterPayloadHandlersEvent") }
            } ?: return null
        val regMethod = cls.methods.singleOrNull { m ->
            m.parameters.size == 1 && m.getParameter(0).typeAsString.endsWith("RegisterPayloadHandlersEvent")
        } ?: return null
        val body = regMethod.body.orElse(null) ?: return null

        val bodyText = body.toString()
        if ("configurationToClient" in bodyText || "configurationToServer" in bodyText || "configurationBidirectional" in bodyText) {
            return null
        }

        val registrarCall = body.findAll(MethodCallExpr::class.java).firstOrNull { it.nameAsString == "registrar" && it.arguments.size == 1 }
            ?: return null
        val registrarArg = registrarCall.getArgument(0).toString()
        val versionedCall = body.findAll(MethodCallExpr::class.java).firstOrNull {
            it.nameAsString == "versioned" && it.arguments.size == 1 &&
                it.scope.orElse(null) == registrarCall
        }

        val ebsAnn = cls.annotations.firstOrNull {
            it.nameAsString == "EventBusSubscriber" || it.nameAsString == "net.neoforged.fml.common.EventBusSubscriber"
        }
        val hasEbs = ebsAnn != null
        val ebsModId = (ebsAnn as? NormalAnnotationExpr)?.pairs
            ?.firstOrNull { it.nameAsString == "modid" }?.value?.toString()
        val hasOtherSubEvents = cls.methods.any { m ->
            m !== regMethod && m.annotations.any { it.nameAsString.endsWith("SubscribeEvent") }
        }

        val importsBySimple = unit.imports.filter { !it.isAsterisk && !it.isStatic }
            .associate { it.name.identifier to it.nameAsString }
        val classFqn = if (pkg.isNotEmpty()) "$pkg.${cls.nameAsString}" else cls.nameAsString

        val entries = mutableListOf<PayloadEntry>()
        for (call in body.findAll(MethodCallExpr::class.java)) {
            val dir = when (call.nameAsString) {
                "playToClient" -> "PLAY_TO_CLIENT"
                "playToServer" -> "PLAY_TO_SERVER"
                "playBidirectional" -> "BIDIRECTIONAL"
                else -> continue
            }
            if (call.arguments.size != 3) return null
            val typeArg = call.getArgument(0).toString()
            if (!typeArg.endsWith(".TYPE")) return null
            val payloadSimple = typeArg.removeSuffix(".TYPE").substringAfterLast('.')
            val nestedFqn = "$classFqn.$payloadSimple"
            val payloadFqn = when {
                nestedFqn in classesByFqn -> nestedFqn
                payloadSimple in importsBySimple -> importsBySimple.getValue(payloadSimple)
                pkg.isNotEmpty() && "$pkg.$payloadSimple" in classesByFqn -> "$pkg.$payloadSimple"
                else -> classesBySimple[payloadSimple]?.singleOrNull()?.let { (pf, pt) ->
                    classesByFqn.entries.firstOrNull { it.value.first == pf && it.value.second == pt }?.key
                } ?: return null
            }
            val handlerExpr = call.getArgument(2).toString()
            entries += PayloadEntry(dir, payloadSimple, payloadFqn, handlerExpr)
        }
        if (entries.isEmpty()) return null

        // NeoForge 1.21.1: `event.registrar(ns).versioned(v)` vs 1-arg `event.registrar(version)`!
        val channelNameExpr: String
        val protocolVersionExpr: String
        if (versionedCall != null) {
            channelNameExpr = registrarArg
            protocolVersionExpr = versionedCall.getArgument(0).toString()
        } else {
            protocolVersionExpr = registrarArg
            val firstPayloadType = classesByFqn[entries.first().payloadFqn]?.second
            val fromPayload = firstPayloadType?.let { extractPayloadNamespaceExpr(it, cls) }
            channelNameExpr = ebsModId ?: fromPayload ?: return null
        }

        return RegistrarFile(file, unit, source, cls, classFqn, regMethod, channelNameExpr, protocolVersionExpr, entries, hasEbs, hasOtherSubEvents)
    }

    private fun extractPayloadNamespaceExpr(payloadType: TypeDeclaration<*>, enclosingClass: ClassOrInterfaceDeclaration): String? {
        val typeField = payloadType.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == "TYPE" } ?: return null
        val init = typeField.initializer.orElse(null) as? ObjectCreationExpr ?: return null
        val rlExpr = init.arguments.firstOrNull() ?: return null
        if (rlExpr is MethodCallExpr && rlExpr.nameAsString == "fromNamespaceAndPath" && rlExpr.arguments.size == 2) {
            return rlExpr.getArgument(0).toString()
        }
        if (rlExpr.isNameExpr) {
            val fieldName = rlExpr.asNameExpr().nameAsString
            val refField = enclosingClass.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == fieldName }
            val refInit = refField?.initializer?.orElse(null) as? MethodCallExpr
            if (refInit != null && refInit.nameAsString == "fromNamespaceAndPath" && refInit.arguments.size == 2) {
                return refInit.getArgument(0).toString()
            }
        }
        return null
    }

    private fun buildRegistrarMembers(rf: RegistrarFile, addImports: MutableSet<String>): String {
        val sb = StringBuilder()
        val rfPkg = rf.unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val rlType = shortOrFqn("net.minecraft.resources.ResourceLocation", rf.unit, addImports)
        val simpleChan = shortOrFqn("net.minecraftforge.network.simple.SimpleChannel", rf.unit, addImports)
        val netReg = shortOrFqn("net.minecraftforge.network.NetworkRegistry", rf.unit, addImports)
        val netDir = shortOrFqn("net.minecraftforge.network.NetworkDirection", rf.unit, addImports)
        val optType = shortOrFqn("java.util.Optional", rf.unit, addImports)
        val hasProtocolField = rf.classDecl.fields.flatMap { it.variables }.any { it.nameAsString == "PROTOCOL_VERSION" }
        if (!hasProtocolField) {
            sb.append("public static final String PROTOCOL_VERSION = ${rf.protocolVersionExpr};\n")
        }
        val chanNameExpr = if (":" in rf.channelNameExpr) {
            "new $rlType(${rf.channelNameExpr})"
        } else {
            "new $rlType(${rf.channelNameExpr}, \"main\")"
        }
        val protoRef = if (hasProtocolField) "PROTOCOL_VERSION" else rf.protocolVersionExpr
        sb.append("    private static final $rlType CHANNEL_NAME = $chanNameExpr;\n")
        sb.append("    public static final $simpleChan CHANNEL = ")
        sb.append("$netReg.newSimpleChannel(\n")
        sb.append("        CHANNEL_NAME,\n")
        sb.append("        () -> $protoRef,\n")
        sb.append("        ($protoRef)::equals,\n")
        sb.append("        ($protoRef)::equals\n")
        sb.append("    );\n\n")
        sb.append("    private static boolean modporterRegistered = false;\n\n")
        sb.append("    public static void register() {\n")
        sb.append("        if (modporterRegistered) return;\n")
        sb.append("        modporterRegistered = true;\n")
        sb.append("        int id = 0;\n")
        for (entry in rf.entries) {
            val payloadRef = if (entry.payloadFqn.substringBeforeLast('.', "") == rfPkg) {
                entry.payloadSimpleName
            } else {
                entry.payloadFqn
            }
            val dirOpt = when (entry.direction) {
                "PLAY_TO_CLIENT" -> "$optType.of($netDir.PLAY_TO_CLIENT)"
                "PLAY_TO_SERVER" -> "$optType.of($netDir.PLAY_TO_SERVER)"
                else -> "$optType.empty()"
            }
            val handlerCall = when {
                "::" in entry.handlerExpr -> {
                    val (clsRef, methodRef) = entry.handlerExpr.split("::", limit = 2)
                    "$clsRef.$methodRef(msg, ctx)"
                }
                entry.handlerExpr.startsWith("(") && "->" in entry.handlerExpr -> {
                    val arrow = entry.handlerExpr.indexOf("->")
                    val params = entry.handlerExpr.substring(1, entry.handlerExpr.indexOf(")")).split(",").map { it.trim() }
                    var body = entry.handlerExpr.substring(arrow + 2).trim()
                    if (params.size == 2) {
                        body = body.replace(Regex("""(?<![A-Za-z0-9_$])${Regex.escape(params[0])}(?![A-Za-z0-9_$])"""), "msg")
                        body = body.replace(Regex("""(?<![A-Za-z0-9_$])${Regex.escape(params[1])}(?![A-Za-z0-9_$])"""), "ctx")
                    }
                    body
                }
                else -> "${entry.handlerExpr}(msg, ctx)"
            }
            sb.append("        CHANNEL.registerMessage(\n")
            sb.append("            id++,\n")
            sb.append("            $payloadRef.class,\n")
            sb.append("            $payloadRef::modporterEncode,\n")
            sb.append("            $payloadRef::modporterDecode,\n")
            sb.append("            (msg, ctx) -> $handlerCall,\n")
            sb.append("            $dirOpt\n")
            sb.append("        );\n")
        }
        sb.append("    }")
        return sb.toString()
    }

    private fun collectPayloadEdits(
        source: String,
        unit: CompilationUnit,
        type: TypeDeclaration<*>,
        entry: PayloadEntry,
        addImports: MutableSet<String>
    ): List<SpanEdit>? {
        val codecField = type.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == "STREAM_CODEC" }
            ?: return null
        val codecInit = codecField.initializer.orElse(null) ?: return null
        val bufType = shortOrFqn("net.minecraft.network.FriendlyByteBuf", unit, addImports)
        val synthEncodeDecode = synthesizeCodecMethods(type, codecInit, bufType) ?: return null

        val starts = computeLineStarts(source)
        val edits = mutableListOf<SpanEdit>()

        // 1. Remove `implements CustomPacketPayload` (or just CustomPacketPayload from list).
        val impls = when (type) {
            is ClassOrInterfaceDeclaration -> type.implementedTypes
            is RecordDeclaration -> type.implementedTypes
            else -> return null
        }
        val customImpl = impls.firstOrNull {
            it.nameWithScope == "CustomPacketPayload" ||
                it.nameWithScope == "net.minecraft.network.protocol.common.custom.CustomPacketPayload"
        }
        if (customImpl != null) {
            if (impls.size == 1) {
                val (is_, ie) = bounds(customImpl, starts)
                var delStart = is_
                val beforeImpl = source.substring(0, is_)
                val kwIdx = beforeImpl.lastIndexOf("implements")
                if (kwIdx >= 0 && beforeImpl.substring(kwIdx + "implements".length).isBlank()) {
                    delStart = kwIdx
                    while (delStart > 0 && (source[delStart - 1] == ' ' || source[delStart - 1] == '\t')) delStart--
                }
                edits += SpanEdit(delStart, source.substring(delStart, ie), "")
            } else {
                val idx = impls.indexOf(customImpl)
                val (is_, ie) = bounds(customImpl, starts)
                var delStart = is_
                var delEnd = ie
                if (idx > 0) {
                    val comma = source.lastIndexOf(',', is_)
                    if (comma >= 0) delStart = comma
                } else {
                    val comma = source.indexOf(',', ie)
                    if (comma >= 0) delEnd = comma + 1
                }
                edits += SpanEdit(delStart, source.substring(delStart, delEnd), "")
            }
        }

        // 2. Remove TYPE field, STREAM_CODEC field, and type() method.
        for (f in type.fields) {
            if (f.variables.size == 1 && f.getVariable(0).nameAsString in setOf("TYPE", "STREAM_CODEC")) {
                var (fs, fe) = bounds(f, starts)
                while (fs > 0 && (source[fs - 1] == ' ' || source[fs - 1] == '\t')) fs--
                while (fe < source.length && (source[fe] == '\r' || source[fe] == '\n')) fe++
                edits += SpanEdit(fs, source.substring(fs, fe), "")
            }
        }
        for (m in type.getMethodsByName("type")) {
            if (m.parameters.isEmpty()) {
                var (ms, me) = bounds(m, starts)
                while (ms > 0 && (source[ms - 1] == ' ' || source[ms - 1] == '\t')) ms--
                while (me < source.length && (source[me] == '\r' || source[me] == '\n')) me++
                edits += SpanEdit(ms, source.substring(ms, me), "")
            }
        }

        // 3. Rewrite handler method(s) inside payload class taking IPayloadContext -> Supplier<NetworkEvent.Context>.
        for (m in type.findAll(MethodDeclaration::class.java)) {
            if (m.parameters.size != 2 || !isPayloadContextType(m.getParameter(1).typeAsString)) continue
            val hEdits = collectHandlerEdits(source, unit, starts, m, entry.direction, addImports) ?: return null
            edits += hEdits
        }

        // 4. Inject synthesized modporterEncode/modporterDecode.
        val endPos = type.range.orElseThrow().end
        val insertAt = starts[endPos.line - 1] + endPos.column - 1
        edits += SpanEdit(insertAt, "", synthEncodeDecode)
        return edits
    }

    private fun isPayloadContextType(t: String): Boolean =
        t == "IPayloadContext" || t == "net.neoforged.neoforge.network.handling.IPayloadContext"

    private fun collectHandlerEdits(
        source: String,
        unit: CompilationUnit,
        starts: List<Int>,
        method: MethodDeclaration,
        direction: String,
        addImports: MutableSet<String>
    ): List<SpanEdit>? {
        val p1 = method.getParameter(1)
        val p1Name = p1.nameAsString
        val body = method.body.orElse(null) ?: return null
        val (bs, be) = bounds(body, starts)
        val rawBody = source.substring(bs + 1, be - 1)
        val hasEnqueue = body.findAll(MethodCallExpr::class.java).any {
            it.nameAsString == "enqueueWork" && it.scope.orElse(null)?.toString() == p1Name
        }

        // Resolve `ctx.player()` by direction (never map S2C client handler to getSender()!).
        val playerRepl = when (direction) {
            "PLAY_TO_SERVER" -> "$p1Name.getSender()"
            "PLAY_TO_CLIENT" -> "net.minecraft.client.Minecraft.getInstance().player"
            else -> null
        }
        val playerCalls = body.findAll(MethodCallExpr::class.java).filter {
            it.nameAsString == "player" && it.arguments.isEmpty() && it.scope.orElse(null)?.toString() == p1Name
        }
        if (playerCalls.isNotEmpty() && playerRepl == null) return null

        val edits = mutableListOf<SpanEdit>()
        val supplierType = shortOrFqn("java.util.function.Supplier", unit, addImports)
        val netEvent = shortOrFqn("net.minecraftforge.network.NetworkEvent", unit, addImports)
        val (ts, te) = bounds(p1.type, starts)
        edits += SpanEdit(ts, source.substring(ts, te), "$supplierType<$netEvent.Context>")
        val supName = "${p1Name}Supplier"
        val (ns, ne) = bounds(p1.name, starts)
        edits += SpanEdit(ns, source.substring(ns, ne), supName)

        var newInner = rawBody
        if (playerRepl != null) {
            if (direction == "PLAY_TO_SERVER") {
                // Java 17 forbids pattern `instanceof ServerPlayer` when static type is already ServerPlayer.
                newInner = newInner.replace(
                    Regex("""(?<![A-Za-z0-9_$])${Regex.escape(p1Name)}\s*\.\s*player\s*\(\s*\)(\s+instanceof\s+(?:net\.minecraft\.server\.level\.)?ServerPlayer\b)"""),
                    "((net.minecraft.world.entity.player.Player) $p1Name.getSender())$1"
                )
            }
            newInner = newInner.replace(
                Regex("""(?<![A-Za-z0-9_$])${Regex.escape(p1Name)}\s*\.\s*player\s*\(\s*\)"""),
                playerRepl
            )
        }
        val wrappedBody = if (hasEnqueue) {
            "{\n            $netEvent.Context $p1Name = $supName.get();\n            $p1Name.setPacketHandled(true);$newInner}"
        } else {
            "{\n            $netEvent.Context $p1Name = $supName.get();\n            $p1Name.enqueueWork(() -> {$newInner});\n            $p1Name.setPacketHandled(true);\n        }"
        }
        edits += SpanEdit(bs, source.substring(bs, be), wrappedBody)
        return edits
    }

    private fun synthesizeCodecMethods(type: TypeDeclaration<*>, codecInit: Expression, bufType: String): String? {
        val simpleName = type.nameAsString
        if (codecInit is ObjectCreationExpr && codecInit.anonymousClassBody.isPresent &&
            codecInit.type.nameAsString.endsWith("StreamCodec")
        ) {
            val members = codecInit.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()
            val encMethod = members.firstOrNull { it.nameAsString == "encode" && it.parameters.size == 2 && it.body.isPresent }
                ?: return null
            val decMethod = members.firstOrNull { it.nameAsString == "decode" && it.parameters.size == 1 && it.body.isPresent }
                ?: return null
            val bufP = encMethod.getParameter(0).nameAsString
            val msgP = encMethod.getParameter(1).nameAsString
            val decBufP = decMethod.getParameter(0).nameAsString
            val encodeBody = encMethod.body.get().toString()
            val decodeBody = decMethod.body.get().toString()
            return """
    public static void modporterEncode($simpleName $msgP, $bufType $bufP) $encodeBody

    public static $simpleName modporterDecode($bufType $decBufP) $decodeBody
"""
        }
        val codecCall = codecInit as? MethodCallExpr ?: return null
        val method = codecCall.nameAsString
        return when (method) {
            "unit" -> {
                if (codecCall.arguments.size != 1) return null
                val inst = codecCall.getArgument(0).toString()
                """
    public static void modporterEncode($simpleName msg, $bufType buf) {}

    public static $simpleName modporterDecode($bufType buf) {
        return $inst;
    }
"""
            }
            "of", "ofMember" -> {
                if (codecCall.arguments.size != 2) return null
                val enc = codecCall.getArgument(0)
                val dec = codecCall.getArgument(1)
                val isOfMember = method == "ofMember"
                val writeLine = when {
                    enc is MethodReferenceExpr -> {
                        if (isOfMember) {
                            val hasInstanceEnc = type.getMethodsByName(enc.identifier).any { !it.isStatic && it.parameters.size == 1 }
                            if (hasInstanceEnc) "msg.${enc.identifier}(buf);" else "${enc.scope}.${enc.identifier}(msg, buf);"
                        } else {
                            "${enc.scope}.${enc.identifier}(buf, msg);"
                        }
                    }
                    enc is LambdaExpr && enc.parameters.size == 2 -> {
                        val p0 = enc.parameters[0].nameAsString
                        val p1 = enc.parameters[1].nameAsString
                        var b = if (enc.body is BlockStmt) {
                            enc.body.toString().trim().removeSurrounding("{", "}").trim()
                        } else {
                            enc.body.toString().trim()
                        }
                        val firstTarget = if (isOfMember) "msg" else "buf"
                        val secondTarget = if (isOfMember) "buf" else "msg"
                        b = b.replace(Regex("""(?<![A-Za-z0-9_$])${Regex.escape(p0)}(?![A-Za-z0-9_$])"""), "__MP_P0__")
                        b = b.replace(Regex("""(?<![A-Za-z0-9_$])${Regex.escape(p1)}(?![A-Za-z0-9_$])"""), "__MP_P1__")
                        b = b.replace("__MP_P0__", firstTarget).replace("__MP_P1__", secondTarget)
                        if (enc.body is BlockStmt || b.endsWith(";")) b else "$b;"
                    }
                    else -> return null
                }
                val readLine = when {
                    dec is MethodReferenceExpr -> "return ${dec.scope}.${dec.identifier}(buf);"
                    dec is LambdaExpr && dec.parameters.size == 1 -> {
                        val p0 = dec.parameters[0].nameAsString
                        val raw = if (dec.body is BlockStmt) {
                            dec.body.toString().trim().removeSurrounding("{", "}").trim()
                        } else {
                            dec.body.toString().trim()
                        }
                        val replaced = raw.replace(Regex("""(?<![A-Za-z0-9_$])${Regex.escape(p0)}(?![A-Za-z0-9_$])"""), "buf")
                        if (dec.body is BlockStmt) replaced else "return $replaced;"
                    }
                    else -> return null
                }
                """
    public static void modporterEncode($simpleName msg, $bufType buf) {
        $writeLine
    }

    public static $simpleName modporterDecode($bufType buf) {
        $readLine
    }
"""
            }
            "composite" -> {
                val args = codecCall.arguments
                if (args.size < 3 || args.size % 2 == 0) return null
                val fieldCount = (args.size - 1) / 2
                val fields = mutableListOf<Pair<CodecField, String>>()
                for (i in 0 until fieldCount) {
                    val cf = translateStreamCodec(args[i * 2]) ?: return null
                    val getterExpr = args[i * 2 + 1]
                    val accessor = when {
                        getterExpr is MethodReferenceExpr -> "msg.${getterExpr.identifier}()"
                        else -> return null
                    }
                    fields += cf to accessor
                }
                val ctorRef = args.last()
                val ctorCall = if (ctorRef is MethodReferenceExpr && ctorRef.identifier == "new") {
                    "new $simpleName(${(0 until fieldCount).joinToString(", ") { "f$it" }})"
                } else return null

                buildString {
                    append("\n    public static void modporterEncode($simpleName msg, $bufType buf) {\n")
                    for ((cf, acc) in fields) {
                        append("        ").append(cf.writeExpr(acc)).append("\n")
                    }
                    append("    }\n\n")
                    append("    public static $simpleName modporterDecode($bufType buf) {\n")
                    for ((idx, pair) in fields.withIndex()) {
                        append("        var f$idx = ${pair.first.readExpr};\n")
                    }
                    append("        return $ctorCall;\n")
                    append("    }\n")
                }
            }
            else -> null
        }
    }

    private fun translateStreamCodec(expr: Expression): CodecField? {
        if (expr is MethodCallExpr && expr.nameAsString == "apply" && expr.arguments.size == 1) {
            val inner = translateStreamCodec(expr.scope.orElse(null) ?: return null) ?: return null
            val wrapper = expr.getArgument(0).toString()
            if (wrapper == "ByteBufCodecs.list()" || wrapper == "net.minecraft.network.codec.ByteBufCodecs.list()") {
                return CodecField(
                    readExpr = "buf.readList(b -> ${inner.readExpr.replace("buf", "b")})",
                    writeExpr = { v -> "buf.writeCollection($v, (b, e) -> { ${inner.writeExpr("e").replace("buf", "b")} });" }
                )
            }
            if (wrapper == "ByteBufCodecs.optional()" || wrapper == "net.minecraft.network.codec.ByteBufCodecs.optional()") {
                return CodecField(
                    readExpr = "buf.readOptional(b -> ${inner.readExpr.replace("buf", "b")})",
                    writeExpr = { v -> "buf.writeOptional($v, (b, e) -> { ${inner.writeExpr("e").replace("buf", "b")} });" }
                )
            }
            return null
        }
        return when (expr.toString().removePrefix("net.minecraft.network.codec.").removePrefix("net.minecraft.resources.").removePrefix("net.minecraft.core.").removePrefix("net.minecraft.network.chat.")) {
            "ByteBufCodecs.BOOL" -> CodecField("buf.readBoolean()") { "buf.writeBoolean($it);" }
            "ByteBufCodecs.BYTE" -> CodecField("buf.readByte()") { "buf.writeByte($it);" }
            "ByteBufCodecs.SHORT" -> CodecField("buf.readShort()") { "buf.writeShort($it);" }
            "ByteBufCodecs.INT" -> CodecField("buf.readInt()") { "buf.writeInt($it);" }
            "ByteBufCodecs.VAR_INT" -> CodecField("buf.readVarInt()") { "buf.writeVarInt($it);" }
            "ByteBufCodecs.VAR_LONG" -> CodecField("buf.readVarLong()") { "buf.writeVarLong($it);" }
            "ByteBufCodecs.FLOAT" -> CodecField("buf.readFloat()") { "buf.writeFloat($it);" }
            "ByteBufCodecs.DOUBLE" -> CodecField("buf.readDouble()") { "buf.writeDouble($it);" }
            "ByteBufCodecs.STRING_UTF8" -> CodecField("buf.readUtf()") { "buf.writeUtf($it);" }
            "ByteBufCodecs.COMPOUND_TAG" -> CodecField("buf.readNbt()") { "buf.writeNbt($it);" }
            "ResourceLocation.STREAM_CODEC" -> CodecField("buf.readResourceLocation()") { "buf.writeResourceLocation($it);" }
            "BlockPos.STREAM_CODEC" -> CodecField("buf.readBlockPos()") { "buf.writeBlockPos($it);" }
            "UUIDUtil.STREAM_CODEC" -> CodecField("buf.readUUID()") { "buf.writeUUID($it);" }
            "ComponentSerialization.STREAM_CODEC" -> CodecField("buf.readComponent()") { "buf.writeComponent($it);" }
            else -> null
        }
    }

    private fun extractPayloadTypeIdExpr(payloadType: TypeDeclaration<*>): String? {
        val typeField = payloadType.fields.flatMap { it.variables }.firstOrNull { it.nameAsString == "TYPE" } ?: return null
        val init = typeField.initializer.orElse(null) as? ObjectCreationExpr ?: return null
        val rlExpr = init.arguments.firstOrNull() ?: return null
        if (rlExpr is MethodCallExpr && rlExpr.scope.orElse(null)?.toString()?.endsWith("ResourceLocation") == true) {
            return when (rlExpr.nameAsString) {
                "fromNamespaceAndPath" -> if (rlExpr.arguments.size == 2) {
                    "new net.minecraft.resources.ResourceLocation(${rlExpr.getArgument(0)}, ${rlExpr.getArgument(1)})"
                } else null
                "withDefaultNamespace" -> if (rlExpr.arguments.size == 1) {
                    "new net.minecraft.resources.ResourceLocation(\"minecraft\", ${rlExpr.getArgument(0)})"
                } else null
                "parse" -> if (rlExpr.arguments.size == 1) {
                    "new net.minecraft.resources.ResourceLocation(${rlExpr.getArgument(0)})"
                } else null
                else -> rlExpr.toString()
            }
        }
        return rlExpr.toString()
    }

    private fun rewritePayloadTypeIdRefs(
        source: String,
        unit: CompilationUnit,
        payloadTypeIdExprs: Map<String, String>
    ): String {
        val starts = computeLineStarts(source)
        val edits = mutableListOf<SpanEdit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "id" || call.arguments.isNotEmpty()) continue
            val sc = call.scope.orElse(null) as? com.github.javaparser.ast.expr.FieldAccessExpr ?: continue
            if (sc.nameAsString != "TYPE") continue
            val ownerStr = sc.scope.toString()
            val mapped = payloadTypeIdExprs[ownerStr]
                ?: payloadTypeIdExprs[ownerStr.substringAfterLast('.')]
                ?: continue
            val (cs, ce) = bounds(call, starts)
            edits += SpanEdit(cs, source.substring(cs, ce), mapped)
        }
        return applySpanEdits(source, edits) ?: source
    }

    private fun rewriteStreamCodecHelpers(
        source: String,
        unit: CompilationUnit,
        loweredPayloadNames: Set<String>
    ): String {
        val starts = computeLineStarts(source)
        val edits = mutableListOf<SpanEdit>()
        var rewroteAny = false
        for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (!method.isPrivate || !method.isStatic) continue
            val body = method.body.orElse(null) ?: continue
            for ((idx, param) in method.parameters.withIndex()) {
                val pt = param.type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: continue
                if (pt.nameAsString != "StreamCodec" && pt.nameWithScope != "net.minecraft.network.codec.StreamCodec") continue
                val targs = pt.typeArguments.orElse(null) ?: continue
                if (targs.size != 2) continue
                val bufType = targs[0].toString()
                val msgType = targs[1].toString()
                if (bufType != "FriendlyByteBuf" && bufType != "net.minecraft.network.FriendlyByteBuf") continue
                val pName = param.nameAsString
                // Ensure every reference to pName in body is strictly encode(2) or decode(1).
                val refs = body.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).filter { it.nameAsString == pName }
                if (refs.isEmpty()) continue
                val validBody = refs.all { ref ->
                    val parent = ref.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
                    parent.scope.orElse(null) === ref &&
                        ((parent.nameAsString == "encode" && parent.arguments.size == 2) ||
                            (parent.nameAsString == "decode" && parent.arguments.size == 1))
                }
                if (!validBody) continue
                // Ensure every call site to this helper in the same class passes <LoweredPayload>.STREAM_CODEC.
                val enclosing = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: continue
                val calls = enclosing.findAll(MethodCallExpr::class.java).filter {
                    it.nameAsString == method.nameAsString && it.arguments.size == method.parameters.size &&
                        (it.scope.isEmpty || it.scope.get().toString() == enclosing.nameAsString)
                }
                if (calls.isEmpty()) continue
                val callReplacements = calls.map { c ->
                    val arg = c.getArgument(idx) as? com.github.javaparser.ast.expr.FieldAccessExpr ?: return@map null
                    if (arg.nameAsString != "STREAM_CODEC") return@map null
                    val owner = arg.scope.toString()
                    if (owner !in loweredPayloadNames && owner.substringAfterLast('.') !in loweredPayloadNames) return@map null
                    arg to "$owner::modporterEncode, $owner::modporterDecode"
                }
                if (callReplacements.any { it == null }) continue

                val (ps, pe) = bounds(param, starts)
                edits += SpanEdit(
                    ps, source.substring(ps, pe),
                    "java.util.function.BiConsumer<$msgType, $bufType> ${pName}Encode, java.util.function.Function<$bufType, $msgType> ${pName}Decode"
                )
                for (ref in refs) {
                    val parent = ref.parentNode.get() as MethodCallExpr
                    if (parent.nameAsString == "encode") {
                        val (cs, ce) = bounds(parent, starts)
                        val bufArg = parent.getArgument(0).toString()
                        val msgArg = parent.getArgument(1).toString()
                        edits += SpanEdit(cs, source.substring(cs, ce), "${pName}Encode.accept($msgArg, $bufArg)")
                    } else {
                        val (ms, me) = bounds(parent.name, starts)
                        val (rs, re) = bounds(ref, starts)
                        edits += SpanEdit(rs, source.substring(rs, re), "${pName}Decode")
                        edits += SpanEdit(ms, source.substring(ms, me), "apply")
                    }
                }
                for (pair in callReplacements) {
                    val (argNode, repl) = pair!!
                    val (as_, ae) = bounds(argNode, starts)
                    edits += SpanEdit(as_, source.substring(as_, ae), repl)
                }
                rewroteAny = true
            }
        }
        if (!rewroteAny) return source
        var out = applySpanEdits(source, edits) ?: return source
        val withoutImp = out.replace(Regex("""(?m)^import\s+net\.minecraft\.network\.codec\.StreamCodec;\r?\n?"""), "")
        if (!Regex("""(?<![A-Za-z0-9_$])StreamCodec(?![A-Za-z0-9_$])""").containsMatchIn(withoutImp)) {
            out = withoutImp
        }
        return out
    }

    private fun rewriteSendSites(
        source: String,
        unit: CompilationUnit,
        payloadChannels: Map<String, String>,
        defaultChannel: String?
    ): String {
        val starts = computeLineStarts(source)
        val edits = mutableListOf<SpanEdit>()
        val addImports = linkedSetOf<String>()
        val curPkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        var usedForgeDistributor = false
        val strippedImports = setOf(
            "net.neoforged.neoforge.network.PacketDistributor",
            "net.neoforged.neoforge.network.registration.NetworkRegistry"
        )
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scopeStr = call.scope.orElse(null)?.toString() ?: continue
            if (scopeStr == "PacketDistributor" || scopeStr == "net.neoforged.neoforge.network.PacketDistributor") {
                val chanFqn = defaultChannel ?: payloadChannels.values.firstOrNull() ?: continue
                val regFqn = chanFqn.removeSuffix(".CHANNEL")
                val chanRef = if (regFqn.substringBeforeLast('.', "") == curPkg) {
                    "${regFqn.substringAfterLast('.')}.CHANNEL"
                } else {
                    "${shortOrFqn(regFqn, unit, addImports, strippedImports)}.CHANNEL"
                }
                val (cs, ce) = bounds(call, starts)
                val repl = when (call.nameAsString) {
                    "sendToServer" -> if (call.arguments.size == 1) "$chanRef.sendToServer(${call.getArgument(0)})" else null
                    "sendToPlayer" -> if (call.arguments.size == 2) {
                        usedForgeDistributor = true
                        val pd = shortOrFqn("net.minecraftforge.network.PacketDistributor", unit, addImports, strippedImports)
                        "$chanRef.send($pd.PLAYER.with(() -> ${call.getArgument(0)}), ${call.getArgument(1)})"
                    } else null
                    "sendToAllPlayers" -> if (call.arguments.size == 1) {
                        usedForgeDistributor = true
                        val pd = shortOrFqn("net.minecraftforge.network.PacketDistributor", unit, addImports, strippedImports)
                        "$chanRef.send($pd.ALL.noArg(), ${call.getArgument(0)})"
                    } else null
                    "sendToPlayersTrackingEntity" -> if (call.arguments.size == 2) {
                        usedForgeDistributor = true
                        val pd = shortOrFqn("net.minecraftforge.network.PacketDistributor", unit, addImports, strippedImports)
                        "$chanRef.send($pd.TRACKING_ENTITY.with(() -> ${call.getArgument(0)}), ${call.getArgument(1)})"
                    } else null
                    "sendToPlayersTrackingEntityAndSelf" -> if (call.arguments.size == 2) {
                        usedForgeDistributor = true
                        val pd = shortOrFqn("net.minecraftforge.network.PacketDistributor", unit, addImports, strippedImports)
                        "$chanRef.send($pd.TRACKING_ENTITY_AND_SELF.with(() -> ${call.getArgument(0)}), ${call.getArgument(1)})"
                    } else null
                    "sendToPlayersTrackingChunk" -> if (call.arguments.size == 3) {
                        usedForgeDistributor = true
                        val pd = shortOrFqn("net.minecraftforge.network.PacketDistributor", unit, addImports, strippedImports)
                        "$chanRef.send($pd.TRACKING_CHUNK.with(() -> ${call.getArgument(0)}.getChunkAt(${call.getArgument(1)}.getWorldPosition())), ${call.getArgument(2)})"
                    } else null
                    else -> null
                }
                if (repl != null) edits += SpanEdit(cs, source.substring(cs, ce), repl)
            } else if ((scopeStr == "NetworkRegistry" || scopeStr == "net.neoforged.neoforge.network.registration.NetworkRegistry") &&
                call.nameAsString == "hasChannel" && call.arguments.size == 2
            ) {
                val (cs, ce) = bounds(call, starts)
                edits += SpanEdit(cs, source.substring(cs, ce), "true")
            }
        }
        val applied = applySpanEdits(source, edits) ?: return source
        var out = applied
        out = out.replace(Regex("""(?m)^import\s+net\.neoforged\.neoforge\.network\.PacketDistributor;\r?\n?"""), "")
        out = out.replace(Regex("""(?m)^import\s+net\.neoforged\.neoforge\.network\.registration\.NetworkRegistry;\r?\n?"""), "")
        if (!usedForgeDistributor) addImports.remove("net.minecraftforge.network.PacketDistributor")
        return insertSafeImports(out, addImports)
    }

    private fun shortOrFqn(
        fqn: String,
        unit: CompilationUnit,
        addImports: MutableSet<String>,
        ignoredImports: Set<String> = emptySet()
    ): String {
        val simple = fqn.substringAfterLast('.')
        val declared = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()
        val existing = unit.imports
            .filter { !it.isStatic && !it.isAsterisk && it.nameAsString !in ignoredImports }
            .associate { it.name.identifier to it.nameAsString }
        if (existing[simple] == fqn) return simple
        if (existing[simple] != null || simple in declared) return fqn
        if (addImports.any { it.substringAfterLast('.') == simple && it != fqn }) return fqn
        addImports += fqn
        return simple
    }

    private fun insertSafeImports(text: String, fqns: Set<String>): String {
        if (fqns.isEmpty()) return text
        val missing = fqns.filter { fqn ->
            !Regex("""(?m)^import\s+${Regex.escape(fqn)};""").containsMatchIn(text)
        }
        if (missing.isEmpty()) return text
        val block = missing.joinToString("\n") { "import $it;" } + "\n"
        val lastImport = Regex("""(?m)^import\s+[^\r\n]+;\r?\n""").findAll(text).lastOrNull()
        if (lastImport != null) {
            return text.substring(0, lastImport.range.last + 1) + block + text.substring(lastImport.range.last + 1)
        }
        val pkgMatch = Regex("""(?m)^package\s+[^\r\n]+;\r?\n""").find(text)
        if (pkgMatch != null) {
            return text.substring(0, pkgMatch.range.last + 1) + "\n" + block + text.substring(pkgMatch.range.last + 1)
        }
        return block + "\n" + text
    }

    private fun applySpanEdits(source: String, edits: List<SpanEdit>): String? {
        if (edits.isEmpty()) return source
        val sb = StringBuilder(source)
        var guard = source.length
        for (e in edits.distinctBy { Triple(it.start, it.before, it.after) }.sortedByDescending { it.start }) {
            val end = e.start + e.before.length
            if (e.start < 0 || end > guard) return null
            sb.replace(e.start, end, e.after)
            guard = e.start
        }
        return sb.toString()
    }

    private fun bounds(node: Node, starts: List<Int>): Pair<Int, Int> {
        val r = node.range.orElseThrow()
        return (starts[r.begin.line - 1] + r.begin.column - 1) to
            (starts[r.end.line - 1] + r.end.column)
    }

    private fun computeLineStarts(text: String): List<Int> {
        val starts = mutableListOf(0)
        for (i in text.indices) {
            if (text[i] == '\n' || (text[i] == '\r' && text.getOrNull(i + 1) != '\n')) starts += i + 1
        }
        return starts
    }
}
