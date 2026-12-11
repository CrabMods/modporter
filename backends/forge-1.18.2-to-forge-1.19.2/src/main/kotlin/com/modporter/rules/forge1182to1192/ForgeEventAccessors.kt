package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Adapts direct access to the same event payload on exact typed Forge callback parameters. */
internal class ForgeEventAccessors private constructor(
    private val supported: Set<String>?,
    entityJoinOwnedByTypedProfile: Boolean,
    private val placementOwnedByTypedProfile: Boolean,
    private val placeDryReceipt: TypedBlockPlaceDryReceipt?,
    livingDeathOwnedByTypedProfile: Boolean,
    trackingOwnedByTypedProfile: Boolean,
    finalDamageOwnedByTypedProfile: Boolean,
) : Pass {
    constructor(supported: Set<String>? = null) : this(supported, false, false, null, false, false, false)
    constructor() : this(null, false, false, null, false, false, false)
    companion object {
        fun excludingTypedEntityJoin() = ForgeEventAccessors(null, true, false, null, false, false, false)
        fun withPrivateCallbackProfiles(entityJoin: Boolean, placement: Boolean) =
            withPrivateCallbackProfiles(entityJoin, placement, null)
        fun withPrivateCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?) =
            withVerifiedCallbackProfiles(entityJoin, placement, receipt, false)
        fun withVerifiedCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?,
                                         livingDeath: Boolean) =
            withVerifiedCallbackProfiles(entityJoin, placement, receipt, livingDeath, false)
        fun withVerifiedCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?,
                                         livingDeath: Boolean, tracking: Boolean) =
            withVerifiedCallbackProfiles(entityJoin, placement, receipt, livingDeath, tracking, false)
        fun withVerifiedCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?,
                                         livingDeath: Boolean, tracking: Boolean, finalDamage: Boolean) =
            ForgeEventAccessors(null, entityJoin, placement, receipt, livingDeath, tracking, finalDamage)
    }
    override val name = "Forge typed event accessors"
    override val order = 14

    private data class Api(
        val source: String, val target: String, val parameterTypes: Set<String>, val accessors: Map<String, String>,
        val withholdUnverifiedDispatch: Boolean = false,
    ) {
        val old get() = source.substringAfterLast('.')
        val next get() = target.substringAfterLast('.')
    }

    private val apis = listOf(
        Api("net.minecraftforge.forge.event.lifecycle.GatherDataEvent", "net.minecraftforge.data.event.GatherDataEvent",
            setOf("GatherDataEvent"), emptyMap()),
        Api("net.minecraftforge.event.world.BlockEvent", "net.minecraftforge.event.level.BlockEvent",
            setOf("BlockEvent.EntityPlaceEvent", "BlockEvent.BreakEvent"), mapOf("getWorld" to "getLevel")),
        Api("net.minecraftforge.event.entity.EntityJoinWorldEvent", "net.minecraftforge.event.entity.EntityJoinLevelEvent",
            setOf("EntityJoinWorldEvent"), mapOf("getWorld" to "getLevel")),
        Api("net.minecraftforge.event.entity.player.PlayerInteractEvent", "net.minecraftforge.event.entity.player.PlayerInteractEvent",
            setOf("PlayerInteractEvent.RightClickBlock", "PlayerInteractEvent.EntityInteract"),
            mapOf("getWorld" to "getLevel", "getPlayer" to "getEntity")),
        Api("net.minecraftforge.event.entity.player.PlayerEvent", "net.minecraftforge.event.entity.player.PlayerEvent",
            setOf("PlayerEvent.PlayerLoggedInEvent", "PlayerEvent.StartTracking"), mapOf("getPlayer" to "getEntity")),
        Api("net.minecraftforge.event.entity.living.LivingDeathEvent", "net.minecraftforge.event.entity.living.LivingDeathEvent",
            setOf("LivingDeathEvent"), mapOf("getEntityLiving" to "getEntity")),
        Api("net.minecraftforge.event.entity.living.LivingDamageEvent", "net.minecraftforge.event.entity.living.LivingDamageEvent",
            setOf("LivingDamageEvent"), mapOf("getEntityLiving" to "getEntity"), withholdUnverifiedDispatch = true),
    ).filter { (supported == null || it.source in supported) &&
        (!entityJoinOwnedByTypedProfile || it.source != "net.minecraftforge.event.entity.EntityJoinWorldEvent") &&
        (!livingDeathOwnedByTypedProfile || it.source != "net.minecraftforge.event.entity.living.LivingDeathEvent") &&
        (!finalDamageOwnedByTypedProfile || it.source != "net.minecraftforge.event.entity.living.LivingDamageEvent") }
        .map { api ->
            if (placementOwnedByTypedProfile && api.source == "net.minecraftforge.event.world.BlockEvent")
                api.copy(parameterTypes = api.parameterTypes - "BlockEvent.EntityPlaceEvent")
            else if (trackingOwnedByTypedProfile && api.source == "net.minecraftforge.event.entity.player.PlayerEvent")
                api.copy(parameterTypes = api.parameterTypes - "PlayerEvent.StartTracking")
            else api
        }

    private data class Edit(val start: Int, val end: Int, val value: String)
    private class Refusal : IllegalArgumentException()
    private fun ensure(ok: Boolean) { if (!ok) throw Refusal() }
    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val parents = listOf(project.resolve("src"), project.resolve("src/main"), project.resolve("src/main/java"))
        val java = parents.last()
        if (parents.any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(java, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if (apis.none { it.source in text }) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    skipped += "${project.relativize(file)}: invalid or unsupported Java"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
                val typeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString }
                val methods = unit.findAll(MethodDeclaration::class.java)
                val allNames = unit.findAll(SimpleName::class.java)
                fun offset(p: Position): Int {
                    var start = 0
                    repeat(p.line - 1) { start = text.indexOf('\n', start) + 1 }
                    return start + p.column - 1
                }
                fun change(node: Node, value: String): Edit {
                    val token = node.range.orElseThrow()
                    val start = offset(token.begin)
                    val end = offset(token.end) + 1
                    ensure("/*" !in text.substring(start, end) && "//" !in text.substring(start, end))
                    return Edit(start, end, value)
                }
                val fileEdits = mutableListOf<Edit>()
                for (api in apis) {
                    val imp = imports[api.old]?.singleOrNull()?.takeIf { it.nameAsString == api.source } ?: continue
                    // A dry run still exposes old source to later passes. Suppress only the obsolete
                    // diagnostic for this exact preimage after the typed postimage was attributed.
                    // Never mask a remaining true legacy Break binding or an unproved Place source.
                    if (!apply && placementOwnedByTypedProfile && api.source == "net.minecraftforge.event.world.BlockEvent" &&
                        placeDryReceipt?.matches(project, file, text) == true &&
                        methods.none { method -> method.parameters.any {
                            val type = it.type as? ClassOrInterfaceType
                            type != null && type.nameWithScope in api.parameterTypes
                        } }) continue
                    val boundEdits = mutableListOf<Edit>()
                    val boundChanges = mutableListOf<Change>()
                    try {
                        ensure(api.old !in typeNames && api.next !in typeNames)
                        val knownTypeUses = mutableListOf(change(imp.name, api.target))
                        if (api.old != api.next) ensure(imports[api.next].isNullOrEmpty() && allNames.none { it.identifier == api.next })
                        for (method in methods) {
                            val body = method.body.orElse(null) ?: continue
                            for (param in method.parameters) {
                                val type = param.type as? ClassOrInterfaceType ?: continue
                                if (param.isVarArgs || type.nameWithScope !in api.parameterTypes || type.typeArguments.isPresent) continue
                                val receiver = param.nameAsString
                                val replacements = body.findAll(MethodCallExpr::class.java).filter {
                                    (it.scope.orElse(null) as? NameExpr)?.nameAsString == receiver &&
                                        it.nameAsString in api.accessors
                                }
                                if (replacements.isNotEmpty()) {
                                    ensure(body.findAll(VariableDeclarator::class.java).none { it.nameAsString == receiver } &&
                                        body.findAll(Parameter::class.java).none { it.nameAsString == receiver })
                                }
                                ensure(body.findAll(MethodReferenceExpr::class.java).none {
                                    it.scope.toString() == receiver && it.identifier in api.accessors
                                })
                                for (call in replacements) {
                                    ensure(call.arguments.isEmpty() && call.typeArguments.isEmpty &&
                                        call.findAncestor(MethodDeclaration::class.java).orElse(null) === method)
                                    val next = api.accessors.getValue(call.nameAsString)
                                    boundEdits += change(call.name, next)
                                    boundChanges += Change(file, call.name.begin.orElseThrow().line, "Read the same native event payload",
                                        call.nameAsString, next, Confidence.MEDIUM, "forge-typed-event-accessor")
                                }
                                if (api.source != api.target) {
                                    knownTypeUses += change(type, type.nameWithScope)
                                    if (api.old != api.next) {
                                        boundEdits += change(type.name, api.next)
                                        boundChanges += Change(file, type.name.begin.orElseThrow().line, "Use the target native event type",
                                            api.old, api.next, Confidence.MEDIUM, "forge-native-event-type")
                                    }
                                }
                            }
                        }
                        if (api.source != api.target) {
                            ensure(knownTypeUses.size > 1 && allNames.filter { it.identifier == api.old }.all { simple ->
                                val pos = offset(simple.begin.orElseThrow())
                                knownTypeUses.any { pos in it.start until it.end }
                            })
                            boundEdits += knownTypeUses.first()
                            if (api.old == api.next) boundChanges += Change(file, imp.begin.orElseThrow().line, "Use relocated native event",
                                api.source, api.target, Confidence.MEDIUM, "forge-native-event-type")
                        }
                        // A declared Forge event parameter does not prove the runtime receiver is
                        // the stock class. Replacing this virtual getter could bypass an external
                        // subtype's original override. Keep only this API untouched and make the
                        // missing proof visible without suppressing unrelated edits in the file.
                        if (api.withholdUnverifiedDispatch && boundEdits.isNotEmpty()) {
                            skipped += "${project.relativize(file)}: unverified ${api.old} receiver dispatch; legacy accessor left unchanged"
                            continue
                        }
                        fileEdits.addAll(boundEdits)
                        changes.addAll(boundChanges)
                    } catch (_: Refusal) {
                        skipped += "${project.relativize(file)}: unsupported ${api.old} binding"
                    }
                }
                if (apply && fileEdits.isNotEmpty()) Files.writeString(file, fileEdits.distinct().sortedByDescending(Edit::start).fold(text) {
                    source, edit -> source.replaceRange(edit.start, edit.end, edit.value)
                })
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }
}

/** A route-local diagnostic receipt, not a write or classpath authorization. */
internal class TypedBlockPlaceDryReceipt {
    private val verified = mutableMapOf<Path, Map<Path, String>>()
    private fun key(path: Path) = path.toAbsolutePath().normalize()
    @Synchronized fun clear(project: Path) {
        verified.remove(key(project))
    }
    @Synchronized fun mark(project: Path, before: Map<Path, String>) {
        verified[key(project)] = before.mapKeys { key(it.key) }.mapValues { TypedDictionaryProof.textSha(it.value) }
    }
    @Synchronized fun matches(project: Path, path: Path, text: String): Boolean =
        verified[key(project)]?.get(key(path)) == TypedDictionaryProof.textSha(text)
}
