package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectCopy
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
    loginOwnedByTypedProfile: Boolean = false,
    interactionOwnedByTypedProfile: Boolean = false,
    dataOwnedByTypedProfile: Boolean = false,
) : Pass {
    constructor(supported: Set<String>? = null) : this(supported, false, false, null, false, false, false)
    constructor() : this(null, false, false, null, false, false, false)
    companion object {
        fun excludingTypedEntityJoin() = ForgeEventAccessors(null, true, false, null, false, false, false)
        fun withPrivateCallbackProfiles(entityJoin: Boolean, placement: Boolean) =
            withPrivateCallbackProfiles(entityJoin, placement, null)
        fun withPrivateCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?) =
            withVerifiedCallbackProfiles(entityJoin, placement, receipt, false)
        fun withDataLifecycle(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?,
                              livingDeath: Boolean, tracking: Boolean, finalDamage: Boolean, login: Boolean,
                              interaction: Boolean) =
            ForgeEventAccessors(null, entityJoin, placement, receipt, livingDeath, tracking, finalDamage,
                login, interaction, dataOwnedByTypedProfile = true)
        fun withVerifiedCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?,
                                         livingDeath: Boolean) =
            withVerifiedCallbackProfiles(entityJoin, placement, receipt, livingDeath, false)
        fun withVerifiedCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?,
                                         livingDeath: Boolean, tracking: Boolean) =
            withVerifiedCallbackProfiles(entityJoin, placement, receipt, livingDeath, tracking, false)
        fun withVerifiedCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?,
                                         livingDeath: Boolean, tracking: Boolean, finalDamage: Boolean) =
            ForgeEventAccessors(null, entityJoin, placement, receipt, livingDeath, tracking, finalDamage)
        fun withVerifiedCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?,
                                         livingDeath: Boolean, tracking: Boolean, finalDamage: Boolean, login: Boolean) =
            ForgeEventAccessors(null, entityJoin, placement, receipt, livingDeath, tracking, finalDamage, login)
        fun withVerifiedCallbackProfiles(entityJoin: Boolean, placement: Boolean, receipt: TypedBlockPlaceDryReceipt?,
                                         livingDeath: Boolean, tracking: Boolean, finalDamage: Boolean, login: Boolean,
                                         interaction: Boolean) =
            ForgeEventAccessors(null, entityJoin, placement, receipt, livingDeath, tracking, finalDamage, login, interaction)
    }
    private var output = ProjectCopy.PortOutput()

    @JvmSynthetic
    internal fun forOutput(files: ProjectCopy.PortOutput) = also { it.output = files }

    override val name = "Forge typed event accessors"
    override val order = 14

    private data class Api(
        val source: String, val target: String, val parameterTypes: Set<String>, val accessors: Map<String, String>,
        val withholdUnverifiedDispatch: Boolean = false,
        val directMemberImport: Boolean = false,
        val directPlacePayload: Boolean = false,
    ) {
        val old get() = source.substringAfterLast('.')
        val next get() = target.substringAfterLast('.')
    }

    // Explicit callback profiles own their original source graph. Do not add another
    // spelling to those profiles or to the restricted 1.18.1 fallback.
    private val ordinaryCallbacks = supported == null && placeDryReceipt == null &&
        !entityJoinOwnedByTypedProfile && !placementOwnedByTypedProfile && !livingDeathOwnedByTypedProfile &&
        !trackingOwnedByTypedProfile && !finalDamageOwnedByTypedProfile && !loginOwnedByTypedProfile &&
        !interactionOwnedByTypedProfile && !dataOwnedByTypedProfile

    // Normal client subscribers only. The explicit client binding profile keeps its own graph.
    private var inputKey: Api? = null
    private var inputScroll: Api? = null

    @JvmSynthetic
    internal fun withInputKeyCallbacks() = also {
        check(ordinaryCallbacks)
        val input = "net.minecraftforge.client.event.InputEvent"
        it.inputKey = Api("$input.KeyInputEvent", "$input.Key",
            setOf("KeyInputEvent", "InputEvent.KeyInputEvent"),
            setOf("getKey", "getScanCode", "getAction", "getModifiers").associateWith { name -> name },
            directMemberImport = true)
    }

    @JvmSynthetic
    internal fun withInputCallbacks() = withInputKeyCallbacks().also {
        // Both scroll events are cancellable. Only bind the six direct payload
        // observations; cancellation calls and other receivers remain untouched.
        val input = "net.minecraftforge.client.event.InputEvent"
        it.inputScroll = Api("$input.MouseScrollEvent", "$input.MouseScrollingEvent",
            setOf("MouseScrollEvent", "InputEvent.MouseScrollEvent"),
            setOf("getScrollDelta", "getMouseX", "getMouseY", "isLeftDown", "isMiddleDown", "isRightDown")
                .associateWith { name -> name }, directMemberImport = true)
    }

    // Client and server both post the stock leave notification directly after
    // onRemovedFromWorld. An existing subscriber may observe its Level and Entity.
    private var departure: Api? = null

    @JvmSynthetic
    internal fun withDepartureCallbacks() = also {
        check(ordinaryCallbacks)
        val events = "net.minecraftforge.event.entity"
        it.departure = Api("$events.EntityLeaveWorldEvent", "$events.EntityLeaveLevelEvent",
            setOf("EntityLeaveWorldEvent"), mapOf("getWorld" to "getLevel", "getEntity" to "getEntity"))
    }

    // Both families inherit the same LevelAccessor getter. Keep each outer
    // import atomic, without introducing any level or chunk interactions.
    private var levelNotifications: Api? = null
    private var chunkNotifications: Api? = null

    @JvmSynthetic
    internal fun withLevelNotifications() = also {
        check(ordinaryCallbacks)
        it.levelNotifications = Api("net.minecraftforge.event.world.WorldEvent",
            "net.minecraftforge.event.level.LevelEvent",
            setOf("WorldEvent.Load", "WorldEvent.Save", "WorldEvent.Unload"),
            mapOf("getWorld" to "getLevel"))
        it.chunkNotifications = Api("net.minecraftforge.event.world.ChunkEvent",
            "net.minecraftforge.event.level.ChunkEvent",
            setOf("ChunkEvent.Load", "ChunkEvent.Unload"),
            mapOf("getWorld" to "getLevel", "getChunk" to "getChunk"))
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
            // Even the exact stock getWorld delegates virtually; target getLevel is a field read.
            mapOf("getWorld" to "getLevel", "getPlayer" to "getEntity"), withholdUnverifiedDispatch = true),
        Api("net.minecraftforge.event.entity.player.PlayerEvent", "net.minecraftforge.event.entity.player.PlayerEvent",
            setOf("PlayerEvent.PlayerLoggedInEvent", "PlayerEvent.StartTracking"), mapOf("getPlayer" to "getEntity"),
            withholdUnverifiedDispatch = true),
        Api("net.minecraftforge.event.entity.living.LivingDeathEvent", "net.minecraftforge.event.entity.living.LivingDeathEvent",
            setOf("LivingDeathEvent"), mapOf("getEntityLiving" to "getEntity")),
        Api("net.minecraftforge.event.entity.living.LivingDamageEvent", "net.minecraftforge.event.entity.living.LivingDamageEvent",
            setOf("LivingDamageEvent"), mapOf("getEntityLiving" to "getEntity"), withholdUnverifiedDispatch = true),
    ).filter { (supported == null || it.source in supported) &&
        (!dataOwnedByTypedProfile || it.source != "net.minecraftforge.forge.event.lifecycle.GatherDataEvent") &&
        (!entityJoinOwnedByTypedProfile || it.source != "net.minecraftforge.event.entity.EntityJoinWorldEvent") &&
        (!livingDeathOwnedByTypedProfile || it.source != "net.minecraftforge.event.entity.living.LivingDeathEvent") &&
        (!interactionOwnedByTypedProfile || it.source != "net.minecraftforge.event.entity.player.PlayerInteractEvent") &&
        (!finalDamageOwnedByTypedProfile || it.source != "net.minecraftforge.event.entity.living.LivingDamageEvent") }
        .map { api ->
            if (placementOwnedByTypedProfile && api.source == "net.minecraftforge.event.world.BlockEvent")
                api.copy(parameterTypes = api.parameterTypes - "BlockEvent.EntityPlaceEvent")
            else if (api.source == "net.minecraftforge.event.entity.player.PlayerEvent")
                api.copy(parameterTypes = api.parameterTypes - buildSet {
                    if (trackingOwnedByTypedProfile) add("PlayerEvent.StartTracking")
                    if (loginOwnedByTypedProfile) add("PlayerEvent.PlayerLoggedInEvent")
                })
            else api
        }.flatMap { api ->
            // import ...BlockEvent.BreakEvent; names the same member as BlockEvent.BreakEvent.
            // Keep a separate binding per import, derived from the existing owner and getter map.
            if (!ordinaryCallbacks || api.source != "net.minecraftforge.event.world.BlockEvent") listOf(api)
            else listOf(api) + api.parameterTypes.map { qualified ->
                val member = qualified.substringAfterLast('.')
                api.copy(source = "${api.source}.$member", target = "${api.target}.$member",
                    parameterTypes = setOf(member), directMemberImport = true,
                    directPlacePayload = member == "EntityPlaceEvent")
            }
        }

    /** The syntactic callback pass has no classpath proof of the dynamic receiver.
     * A project-owned direct subclass also opens dispatch to its descendants.
     * Simple names are blockers only, never positive evidence or edit locations. */
    private class AuthoredReceivers(private val departure: Api?, notifications: List<Api>) {
        private val parents = mutableSetOf<String>()
        private val notifications = notifications.flatMap { it.parameterTypes }.map { it.substringAfterLast('.') }
        private val constructed = mutableSetOf<String>()
        fun createsNotification(leaves: Set<String>) = leaves.any { it in constructed }

        var createsDeparture = false
            private set
        var createsPlacement = false
            private set

        private fun departureType(simple: String): Boolean =
            departure != null && (simple == departure.old || simple == departure.next)

        fun collect(unit: CompilationUnit) {
            unit.findAll(ClassOrInterfaceDeclaration::class.java).forEach { declaration ->
                if (!declaration.isInterface) declaration.extendedTypes.forEach { parent ->
                    parents += parent.nameAsString.javaLookupKey()
                }
            }
            unit.findAll(ObjectCreationExpr::class.java).forEach { creation ->
                val name = creation.type.nameAsString.javaLookupKey()
                if (creation.anonymousClassBody.isPresent) parents += name
                if (departureType(name)) createsDeparture = true
                if (name in setOf("EntityPlaceEvent", "EntityMultiPlaceEvent")) createsPlacement = true
                if (name in notifications) constructed += name
            }
            if (notifications.isNotEmpty() || departure != null && !createsDeparture || !createsPlacement) {
                for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
                    if (ref.identifier != "new") continue
                    for (part in ref.scope.findAll(SimpleName::class.java)) {
                        val name = part.identifier.javaLookupKey()
                        if (departureType(name)) createsDeparture = true
                        if (name in setOf("EntityPlaceEvent", "EntityMultiPlaceEvent")) createsPlacement = true
                        if (name in notifications) constructed += name
                    }
                }
            }
        }

        fun mayDispatch(types: Set<String>) = types.any { it.substringAfterLast('.') in parents }
    }

    private data class Edit(val start: Int, val end: Int, val value: String)
    // A field initializer inside a local or anonymous class can see its own inherited
    // member in preference to the outer callback parameter. Its nearest *method*
    // can still be the outer callback. Lifecycle observers must not defer an event read.
    private fun sameReceiverScope(call: MethodCallExpr, method: MethodDeclaration, immediate: Boolean): Boolean {
        var child: Node = call
        while (child !== method) {
            val parent = child.parentNode.orElse(null) ?: return false
            if (parent is MethodDeclaration && parent !== method || parent is TypeDeclaration<*>) return false
            if (immediate && parent is LambdaExpr) return false
            // Arguments run at the enclosing call site, not inside an anonymous member.
            if (parent is ObjectCreationExpr && parent.anonymousClassBody.orElse(null)?.any { it === child } == true) {
                return false
            }
            child = parent
        }
        return true
    }

    /** The two unchanged reads do not give general authority over the placement event. */
    private fun stockPlaceLevelUse(
        unit: CompilationUnit, text: String, owners: Set<String>?, method: MethodDeclaration,
        param: Parameter, reads: List<MethodCallExpr>,
    ): Boolean {
        if (owners == null || unit.imports.any { it.isAsterisk } ||
            !method.isPublic || !method.isStatic || !method.type.isVoidType || method.parameters.size != 1 ||
            method.typeParameters.isNotEmpty() || method.receiverParameter.isPresent ||
            method.annotations.singleOrNull()?.let { it.isMarkerAnnotationExpr && it.nameAsString == "SubscribeEvent" } != true)
            return false
        val holder = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (holder.parentNode.orElse(null) !== unit || holder.isInterface || holder.extendedTypes.isNotEmpty() ||
            holder.implementedTypes.isNotEmpty() || method.parameters[0] !== param) return false
        val busMarker = holder.annotations.singleOrNull()
            ?.takeIf { it.nameAsString == "EventBusSubscriber" && it.isNormalAnnotationExpr }?.asNormalAnnotationExpr()
            ?: return false
        val busNamespace = busMarker.pairs.singleOrNull() ?: return false
        if (busNamespace.nameAsString != "modid" || !(busNamespace.value.isStringLiteralExpr || busNamespace.value.isNameExpr))
            return false
        if (listOf("net.minecraftforge.eventbus.api.SubscribeEvent", "net.minecraftforge.fml.common.Mod.EventBusSubscriber",
                "net.minecraft.world.entity.player.Player",
                "net.minecraft.world.level.LevelAccessor").any { fqn ->
                val simple = fqn.substringAfterLast('.')
                sourceOwnsQualifiedType(owners, fqn) || unit.imports.singleOrNull {
                    it.name.identifier.javaLookupKey() == simple
                }?.let { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn } != true ||
                    !unambiguousRoot(unit, text, owners, simple, false)
            } || listOf("net.minecraftforge.event.world.BlockEvent", "net.minecraftforge.event.level.BlockEvent",
                "net.minecraft.core.BlockPos", "net.minecraft.world.entity.Entity")
                .any { sourceOwnsQualifiedType(owners, it) }) return false
        val level = reads.singleOrNull { it.nameAsString == "getWorld" } ?: return false
        val entity = reads.singleOrNull { it.nameAsString == "getEntity" } ?: return false
        val pos = reads.singleOrNull { it.nameAsString == "getPos" } ?: return false
        val body = method.body.orElse(null) ?: return false
        if (reads.size != 3 || reads.any { !sameReceiverScope(it, method, immediate = true) }) return false
        val local = level.parentNode.orElse(null) as? VariableDeclarator ?: return false
        val decl = local.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: return false
        val stmt = decl.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: return false
        if (decl.variables.singleOrNull() !== local || local.initializer.orElse(null) !== level ||
            local.type.toString() != "LevelAccessor" || body.statements.firstOrNull() !== stmt) return false
        val key = local.nameAsString.javaLookupKey()
        val test = entity.parentNode.orElse(null) as? com.github.javaparser.ast.expr.InstanceOfExpr ?: return false
        if (test.expression !== entity || test.type.toString() != "Player") return false
        val condition = test.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.IfStmt ?: return false
        if (body.statements.getOrNull(1) !== condition || condition.condition !== test) return false
        val lookup = pos.parentNode.orElse(null) as? MethodCallExpr ?: return false
        val receiver = lookup.scope.orElse(null) as? NameExpr ?: return false
        if (receiver.nameAsString != local.nameAsString || lookup.nameAsString != "getBlockEntity" ||
            lookup.typeArguments.isPresent || lookup.arguments.singleOrNull() !== pos ||
            body.findAll(NameExpr::class.java).filter { it.nameAsString.javaLookupKey() == key }.singleOrNull() !== receiver ||
            body.findAll(VariableDeclarator::class.java).count { it.nameAsString.javaLookupKey() == key } != 1) return false
        var parent: Node? = lookup
        while (parent != null && parent !== condition.thenStmt && parent !== condition)
            parent = parent.parentNode.orElse(null)
        return parent === condition.thenStmt
    }

    private class Refusal(val reason: String? = null) : IllegalArgumentException(reason)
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
        val providerNames = DataProviderNameRisk()
        val notifications = listOfNotNull(levelNotifications, chunkNotifications)
        val receivers = AuthoredReceivers(departure, notifications)
        val callbackUses = mutableSetOf<String>()
        val ownerCensus by lazy {
            sourceOwnersWithCallbackUses(project, java, providerNames, callbackUses, receivers::collect)
                ?.mapTo(mutableSetOf()) { it.javaLookupKey() }
        }
        val optInCallbacks = listOfNotNull(inputKey, inputScroll, departure) + notifications
        Files.walk(java).use { files ->
            for (file in files.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                val callbacks = optInCallbacks.filter { it.old in text && it.source.substringBeforeLast('.') in text }
                if (callbacks.isEmpty() && apis.none { it.source in text }) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    skipped += "${project.relativize(file)}: invalid or unsupported Java"
                    continue
                }
                val unit = parsed.result.orElseThrow()
                val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.groupBy { it.name.identifier }
                val typeNames = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString.javaLookupKey() }.toSet() +
                    unit.findAll(TypeParameter::class.java).map { it.nameAsString.javaLookupKey() }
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
                val stableEscapes by lazy { ForgeJavaLexicalLayout.stableEscapeLayout(text, unit) }
                val fileEdits = mutableListOf<Edit>()
                for (api in if (callbacks.isEmpty()) apis else apis + callbacks) {
                    val input = api === inputKey || api === inputScroll
                    val leaving = api === departure
                    val chunk = api === chunkNotifications
                    val notification = chunk || api === levelNotifications
                    val immediate = leaving || notification
                    val subscriber = input || immediate
                    val memberNames = mutableSetOf<String>()
                    val guardedListeners = mutableSetOf<String>()
                    val direct = imports[api.old]?.singleOrNull()?.takeIf { it.nameAsString == api.source }
                    val viaOuter = input && direct == null
                    val imp = if (viaOuter) {
                        val outer = api.source.substringBeforeLast('.')
                        if (unit.findAll(ClassOrInterfaceType::class.java).none {
                                it.scope.isPresent && it.nameWithScope in api.parameterTypes
                            }) continue
                        imports[outer.substringAfterLast('.')]?.singleOrNull()?.takeIf { it.nameAsString == outer }
                    } else direct
                    if (imp == null) continue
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
                        ensure(unit.imports.none { other ->
                            if (other === imp || other.isAsterisk) false
                            else {
                                val name = other.name.identifier.javaLookupKey()
                                name == api.old || name == api.next
                            }
                        })
                        // Never use an equivalent spelling to authorize or locate a rewrite.
                        ensure(allNames.none { it.identifier != api.old && it.identifier.javaLookupKey() == api.old })
                        if (subscriber) {
                            ensure("SubscribeEvent" !in typeNames && (!input || "InputEvent" !in typeNames))
                            ensure(unit.imports.none { it.isAsterisk ||
                                input && it !== imp && it.name.identifier.javaLookupKey() == "InputEvent" })
                            if (notification) ensure(unit.imports.none { other ->
                                val name = other.nameAsString.javaLookupKey()
                                name.startsWith(api.source + ".") || name.startsWith(api.target + ".")
                            })
                            val annotation = unit.imports.singleOrNull {
                                it.name.identifier.javaLookupKey() == "SubscribeEvent"
                            }
                            ensure(annotation != null && !annotation.isStatic &&
                                annotation.nameAsString == "net.minecraftforge.eventbus.api.SubscribeEvent")
                        }
                        val knownTypeUses = mutableListOf(change(imp.name, if (viaOuter) imp.nameAsString else api.target))
                        if (api.old != api.next) ensure(imports[api.next].isNullOrEmpty() && allNames.none { it.identifier.javaLookupKey() == api.next })
                        for (method in methods) {
                            val body = method.body.orElse(null) ?: continue
                            val alternateNames by lazy {
                                body.findAll(SimpleName::class.java).mapNotNull { name ->
                                    name.identifier.javaLookupKey().takeIf { it != name.identifier }
                                }.toSet()
                            }
                            for (param in method.parameters) {
                                val type = param.type as? ClassOrInterfaceType ?: continue
                                if (param.isVarArgs || type.nameWithScope !in api.parameterTypes || type.typeArguments.isPresent) continue
                                if (subscriber) {
                                    ensure(type.scope.isPresent == (viaOuter || notification) && method.parameters.size == 1 &&
                                        method.isPublic && method.isStatic && method.type.isVoidType &&
                                        method.typeParameters.isEmpty() && method.receiverParameter.isEmpty)
                                    if (notification) {
                                        val qualifier = type.scope.orElseThrow()
                                        ensure(qualifier.nameAsString == api.old && qualifier.scope.isEmpty &&
                                            qualifier.typeArguments.isEmpty && qualifier.annotations.isEmpty() && type.annotations.isEmpty())
                                        memberNames += type.nameAsString
                                    }
                                    val annotation = method.annotations.singleOrNull() ?: throw Refusal()
                                    ensure(annotation.nameAsString == "SubscribeEvent")
                                    if (immediate || api === inputKey) {
                                        // EventBus 6.0.3 can make the target parent cancelable where
                                        // 5.0.3 did not. A marker may now miss delivery after a prior
                                        // cancellation. Never synthesize a different subscription.
                                        val flags = if (annotation.isNormalAnnotationExpr)
                                            annotation.asNormalAnnotationExpr().pairs.singleOrNull() else null
                                        if (flags == null || flags.nameAsString != "receiveCanceled" ||
                                            !flags.value.isBooleanLiteralExpr || flags.value.toString() != "true")
                                            throw Refusal("unverified canceled-event delivery for ${api.old}; subscriber unchanged")
                                        guardedListeners += method.nameAsString.javaLookupKey()
                                    } else {
                                        // Mouse scrolling is explicitly cancelable in both versions.
                                        ensure(annotation.isMarkerAnnotationExpr)
                                    }
                                }
                                // A nested member type inherited from a different unit wins over the import.
                                ensure(!hasUnprovedInheritedQualifier(param))
                                val receiver = param.nameAsString
                                ensure(receiver == receiver.javaLookupKey())
                                ensure(receiver !in alternateNames && alternateNames.none { it in api.accessors })
                                val readCalls = body.findAll(MethodCallExpr::class.java).filter {
                                    (it.scope.orElse(null) as? NameExpr)?.nameAsString == receiver
                                }
                                val placePayload = api.directPlacePayload && readCalls.any { it.nameAsString in setOf("getEntity", "getPos") }
                                val accessors = if (placePayload) {
                                    val allowed = api.accessors + mapOf("getEntity" to "getEntity", "getPos" to "getPos")
                                    ensure(stockPlaceLevelUse(unit, text, ownerCensus, method, param,
                                        readCalls.filter { it.nameAsString in allowed }))
                                    ensure(!receivers.createsPlacement && !receivers.mayDispatch(setOf("EntityMultiPlaceEvent", "BlockEvent")))
                                    guardedListeners += method.nameAsString.javaLookupKey()
                                    allowed
                                } else api.accessors
                                val replacements = readCalls.filter { it.nameAsString in accessors }
                                if (api.directMemberImport || immediate) {
                                    // Never move just the import if this event can also escape to an alias,
                                    // a method reference or a consumer outside the proven getter sites.
                                    ensure(replacements.isNotEmpty())
                                    for (use in body.findAll(NameExpr::class.java)) {
                                        if (use.nameAsString != receiver) continue
                                        val read = use.parentNode.orElse(null) as? MethodCallExpr
                                        ensure(read != null && read.scope.orElse(null) === use && read.nameAsString in accessors)
                                    }
                                }
                                if (replacements.isNotEmpty()) {
                                    ensure(body.findAll(VariableDeclarator::class.java).none { it.nameAsString == receiver } &&
                                        body.findAll(Parameter::class.java).none { it.nameAsString == receiver })
                                }
                                ensure(body.findAll(MethodReferenceExpr::class.java).none {
                                    if (immediate) it.scope.findAll(SimpleName::class.java).any { name ->
                                        name.identifier.javaLookupKey() == receiver
                                    } else it.scope.toString() == receiver && (api === inputScroll || it.identifier in api.accessors)
                                })
                                for (call in replacements) {
                                    ensure(call.arguments.isEmpty() && call.typeArguments.isEmpty &&
                                        sameReceiverScope(call, method, immediate))
                                    // Unchanged payload getters prove the allowed use; they are not edits.
                                    val next = accessors.getValue(call.nameAsString)
                                    if (next == call.nameAsString) continue
                                    boundEdits += change(call.name, next)
                                    boundChanges += Change(file, call.name.begin.orElseThrow().line, "Read the same native event payload",
                                        call.nameAsString, next, Confidence.MEDIUM, "forge-typed-event-accessor")
                                }
                                if (api.source != api.target) {
                                    knownTypeUses += change(type, type.nameWithScope)
                                    if (api.old != api.next) {
                                        val name = if (notification) type.scope.orElseThrow().name else type.name
                                        boundEdits += change(name, api.next)
                                        boundChanges += Change(file, name.begin.orElseThrow().line, "Use the target native event type",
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
                            if (!viaOuter) boundEdits += knownTypeUses.first()
                            if (subscriber && !viaOuter) boundChanges += Change(file, imp.begin.orElseThrow().line,
                                "Update the imported native event type", api.source, api.target,
                                Confidence.MEDIUM, "forge-native-event-type")
                            else if (api.old == api.next) boundChanges += Change(file, imp.begin.orElseThrow().line, "Use relocated native event",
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
                        if (boundEdits.isNotEmpty()) {
                            if (!stableEscapes) {
                                skipped += "${project.relativize(file)}: unsupported Unicode escape in ${api.old} source; no event edit"
                                continue
                            }
                            val owners = ownerCensus
                            if (owners == null || sourceOwnsQualifiedType(owners, api.source) || sourceOwnsQualifiedType(owners, api.target) ||
                                subscriber && sourceOwnsQualifiedType(owners, "net.minecraftforge.eventbus.api.SubscribeEvent") ||
                                (immediate || api === inputKey) &&
                                    sourceOwnsQualifiedType(owners, "net.minecraftforge.eventbus.api.Event") ||
                                chunk && (sourceOwnsQualifiedType(owners, "net.minecraftforge.event.world.WorldEvent") ||
                                    sourceOwnsQualifiedType(owners, "net.minecraftforge.event.level.LevelEvent") ||
                                    sourceOwnsQualifiedType(owners, "net.minecraft.world.level.chunk.ChunkAccess")) ||
                                notification && (sourceOwnsQualifiedType(owners, "net.minecraft.world.level.LevelAccessor") ||
                                    memberNames.any { sourceOwnsQualifiedType(owners, "${api.source}.$it") ||
                                        sourceOwnsQualifiedType(owners, "${api.target}.$it") }) ||
                                leaving && (sourceOwnsQualifiedType(owners, "net.minecraftforge.event.entity.EntityEvent") ||
                                    sourceOwnsQualifiedType(owners, "net.minecraft.world.entity.Entity") ||
                                    sourceOwnsQualifiedType(owners, "net.minecraft.world.level.Level"))) {
                                val why = if (owners == null) "event source-owner census unavailable"
                                    else "authored source declares the historical or target Forge event owner"
                                skipped += "${project.relativize(file)}: $why; no event edit"
                                continue
                            }
                            // A flag on the annotation cannot authorize another Consumer.
                            // Wait until the decoded owner census above has visited every unit.
                            if (guardedListeners.any { it in callbackUses })
                                throw Refusal("additional callback use is not proved safe for ${api.old}; subscribers unchanged")
                            if (leaving && receivers.createsDeparture) {
                                skipped += "${project.relativize(file)}: authored departure event construction; no event edit"
                                continue
                            }
                            if (notification && receivers.createsNotification(memberNames)) {
                                skipped += "${project.relativize(file)}: authored ${api.old} construction; no event edit"
                                continue
                            }
                            val boundTypes = if (notification) memberNames else api.parameterTypes
                            if (api.accessors.isNotEmpty() && (receivers.mayDispatch(boundTypes) ||
                                subscriber && !notification && receivers.mayDispatch(setOf(api.next)))) {
                                skipped += "${project.relativize(file)}: possible authored ${api.old} subtype; no event edit"
                                continue
                            }
                        }
                        if (boundEdits.isNotEmpty() && api.old == "GatherDataEvent" && providerNames.holds(unit)) {
                            skipped += "${project.relativize(file)}: provider getName evaluation order is not stable; event import unchanged"
                            continue
                        }
                        if (boundEdits.isNotEmpty() && api.old == "GatherDataEvent" &&
                            unverifiedGatherDelivery(unit, text, ownerCensus, callbackUses)) {
                            skipped += "${project.relativize(file)}: unverified canceled-event delivery for GatherDataEvent; event import unchanged"
                            continue
                        }
                        fileEdits.addAll(boundEdits)
                        changes.addAll(boundChanges)
                    } catch (failure: Refusal) {
                        val reason = failure.reason ?: "unsupported ${api.old} binding"
                        skipped += "${project.relativize(file)}: $reason"
                    }
                }
                if (apply && fileEdits.isNotEmpty()) output.writeString(file, fileEdits.distinct().sortedByDescending(Edit::start).fold(text) {
                    source, edit -> source.replaceRange(edit.start, edit.end, edit.value)
                })
            }
        }
        return PassResult(name, changes, skipped = skipped)
    }
}

// Negative evidence from the same decoded main/generated Java units as the
// owner census. A public subscriber may also be registered through a method
// reference, or called by a lambda whose own delivery flag defaults to false.
// Names can conservatively hold an edit, never authorize one. A literal null
// argument cannot forward the live event; other single arguments are unknown.
@JvmSynthetic
internal fun sourceOwnersWithCallbackUses(
    project: Path, root: Path, providerNames: DataProviderNameRisk?,
    uses: MutableSet<String>, collect: ((CompilationUnit) -> Unit)? = null,
): Set<String>? = inspectSourceOwners(project, root, providerNames) { unit ->
    collect?.invoke(unit)
    for (ref in unit.findAll(MethodReferenceExpr::class.java)) {
        if (ref.identifier != "new") uses += ref.identifier.javaLookupKey()
    }
    for (call in unit.findAll(MethodCallExpr::class.java)) {
        val argument = call.arguments.singleOrNull() ?: continue
        if (!argument.isNullLiteralExpr) uses += call.nameAsString.javaLookupKey()
    }
}

// GatherData is delivered once per mod, but earlier listeners in that mod can
// still cancel the same transformed event. A later addProvider(true, ...) only
// controls scheduling after delivery. Decide on the original import group in
// both passes so a held listener cannot get a partial alias rewrite.
internal fun unverifiedGatherDelivery(
    unit: CompilationUnit, text: String, owners: Set<String>?, callbackUses: Set<String>,
): Boolean {
    val old = "net.minecraftforge.forge.event.lifecycle.GatherDataEvent"
    if (unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == old }) return false
    val callbacks = unit.findAll(MethodDeclaration::class.java).filter { method ->
        val type = method.parameters.singleOrNull()?.type as? ClassOrInterfaceType
        type?.nameWithScope?.javaLookupKey() == "GatherDataEvent"
    }
    // A helper with several arguments cannot itself be the one-event listener.
    if (callbacks.isEmpty()) return false
    val mod = "net.minecraftforge.fml.common.Mod"
    val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
    if (owners == null || listOf(old, "net.minecraftforge.data.event.GatherDataEvent", mod, subscribe,
            "net.minecraftforge.fml.event.IModBusEvent", "net.minecraftforge.eventbus.api.Event")
            .any { sourceOwnsQualifiedType(owners, it) }) return true
    for (qualified in listOf(old, mod, subscribe)) {
        val simple = qualified.substringAfterLast('.')
        val imported = unit.imports.singleOrNull { it.name.identifier.javaLookupKey() == simple }
        if (imported == null || imported.isStatic || imported.isAsterisk || imported.nameAsString != qualified ||
            !unambiguousRoot(unit, text, owners, simple, false)) return true
    }
    val getters = setOf("getGenerator", "getExistingFileHelper", "getModContainer",
        "includeClient", "includeServer", "includeDev", "includeReports", "validate")
    for (method in callbacks) {
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return true
        val parameter = method.parameters.single()
        val body = method.body.orElse(null) ?: return true
        if (!owner.isTopLevelType || !owner.isPublic || owner.isInterface || hasUnprovedInheritedQualifier(method) ||
            owner.methods.count { it.nameAsString.javaLookupKey() == method.nameAsString.javaLookupKey() } != 1 ||
            !method.isPublic || !method.isStatic || !method.type.isVoidType || method.typeParameters.isNotEmpty() ||
            method.receiverParameter.isPresent || parameter.isVarArgs || parameter.typeAsString != "GatherDataEvent")
            return true
        val subscriber = owner.annotations.singleOrNull { it.nameAsString == "Mod.EventBusSubscriber" }
        if (subscriber == null || !subscriber.isNormalAnnotationExpr ||
            subscriber.asNormalAnnotationExpr().pairs.singleOrNull { it.nameAsString == "bus" }?.value?.toString() !=
                "Mod.EventBusSubscriber.Bus.MOD") return true
        val listener = method.annotations.singleOrNull() ?: return true
        if (listener.nameAsString != "SubscribeEvent" || !listener.isNormalAnnotationExpr) return true
        val flag = listener.asNormalAnnotationExpr().pairs.singleOrNull() ?: return true
        if (flag.nameAsString != "receiveCanceled" || !flag.value.isBooleanLiteralExpr ||
            flag.value.toString() != "true") return true
        // A true flag settles the annotation filter, not code observing cancellation
        // or a method reference separately registered as a default Consumer.
        if (method.nameAsString.javaLookupKey() in callbackUses || unit.findAll(MethodReferenceExpr::class.java).any {
                it.identifier.javaLookupKey() == method.nameAsString.javaLookupKey()
            }) return true
        val receiver = parameter.nameAsString
        for (name in body.findAll(SimpleName::class.java)) {
            if (name.identifier.javaLookupKey() != receiver.javaLookupKey()) continue
            val use = name.parentNode.orElse(null) as? NameExpr ?: return true
            val call = use.parentNode.orElse(null) as? MethodCallExpr ?: return true
            if (name.identifier != receiver || call.scope.orElse(null) !== use || call.nameAsString !in getters ||
                call.arguments.isNotEmpty() || call.typeArguments.isPresent) return true
        }
    }
    return false
}

internal object ForgeJavaLexicalLayout {
    /**
     * JLS 3.3 translates eligible escapes before comments and literals are lexed.
     * Edits still address the raw input, so never use translated token positions.
     * Permit ordinary escaped payloads only when their lexical envelope is stable.
     */
    fun stableEscapeLayout(text: String, unit: CompilationUnit): Boolean {
        if ("\\u" !in text) return true
        val tokens = unit.tokenRange.orElse(null) ?: return false
        var offset = 0
        var i = 0
        for (token in tokens) {
            val raw = token.text
            if (!text.startsWith(raw, offset)) return false
            offset += raw.length
            while (i < offset) {
                if (text[i] != '\\') {
                    i++
                    continue
                }
                // No previously accepted escape can have produced a backslash.
                val start = i
                while (i < text.length && text[i] == '\\') i++
                if (i > offset) return false
                if ((i - start) % 2 == 0 || text.getOrNull(i) != 'u') continue
                while (i < text.length && text[i] == 'u') i++
                if (i + 4 > offset) return false
                val digits = text.substring(i, i + 4)
                if (!digits.all { it in "0123456789abcdefABCDEF" }) return false
                i += 4
                val value = digits.toInt(16).toChar()
                if (value == '\\' || value == '\r' || value == '\n' || value.code == 26) return false
                when {
                    raw.startsWith("//") -> Unit
                    raw.startsWith("/*") -> if (value == '*' || value == '/') return false
                    raw.startsWith('"') -> if (value == '"') return false
                    raw.startsWith('\'') -> if (value == '\'') return false
                    else -> return false
                }
            }
        }
        return offset == text.length
    }
}

/**
 * Discover exact top-level owners by declared package, not by source-file layout.
 * Deliberately separate name decoding from the edit parser's coordinate system.
 * This scans standard main/generated Java roots of the selected project only.
 */
internal fun sourceDeclaredOwners(project: Path, sourceRoot: Path): Set<String>? =
    sourceDeclaredOwners(project, sourceRoot, null)

internal fun sourceDeclaredOwners(
    project: Path, sourceRoot: Path, providerNames: DataProviderNameRisk?
): Set<String>? = inspectSourceOwners(project, sourceRoot, providerNames, null)

private fun inspectSourceOwners(
    project: Path, sourceRoot: Path, providerNames: DataProviderNameRisk?,
    inspect: ((CompilationUnit) -> Unit)?,
): Set<String>? = try {
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        .setPreprocessUnicodeEscapes(true))
    val generated = project.resolve("src/generated/java")
    require(!Files.isSymbolicLink(generated.parent) && !Files.isSymbolicLink(generated))
    val found = mutableSetOf<String>()
    for (root in listOf(sourceRoot, generated).filter { Files.isDirectory(it, NOFOLLOW_LINKS) }) {
        Files.walk(root).use { siblings ->
            for (source in siblings.toList()) {
                if (Files.isSymbolicLink(source)) {
                    require(!source.fileName.toString().endsWith(".java") && !Files.isDirectory(source))
                    continue
                }
                if (!source.fileName.toString().endsWith(".java") || !Files.isRegularFile(source, NOFOLLOW_LINKS)) continue
                val parsed = parser.parse(Files.readString(source))
                val unit = parsed.result.orElse(null)
                require(parsed.isSuccessful && unit != null)
                providerNames?.collect(unit)
                inspect?.invoke(unit)
                val namespace = unit.packageDeclaration.orElse(null)?.nameAsString
                unit.types.forEach {
                    found += if (namespace == null) it.nameAsString else "$namespace.${it.nameAsString}"
                }
            }
        }
    }
    found.toSet()
} catch (_: Exception) {
    null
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

/** Keep multiplicity when a migration needs proof of one declared owner, not just presence. */
@JvmSynthetic
internal fun sourceDeclaredOwnersWithCounts(
    project: Path, sourceRoot: Path, counts: MutableMap<String, Int>
): Set<String>? = inspectSourceOwners(project, sourceRoot, null) { unit ->
    val namespace = unit.packageDeclaration.orElse(null)?.nameAsString
    for (type in unit.types) {
        val name = if (namespace == null) type.nameAsString else "$namespace.${type.nameAsString}"
        val key = name.javaLookupKey()
        counts[key] = (counts[key] ?: 0) + 1
    }
}
