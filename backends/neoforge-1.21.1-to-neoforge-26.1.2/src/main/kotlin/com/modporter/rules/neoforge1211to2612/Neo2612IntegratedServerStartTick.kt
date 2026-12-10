package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.Type
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * The 1.21.1 integrated server's first loop iteration as a full tick, for projects that listen to server ticks.
 *
 * 1.21.1 (NeoForm sourcesAndCompiledWithNeoForge output of NeoForge 21.1.230): the client opens its in-memory connection
 * and sends Hello only once its integrated server isReady() (Minecraft.java:2091, 2103-2109). MinecraftServer#runServer
 * sets that after the first loop iteration's tickServer and waitUntilNextTick (MinecraftServer.java:707, 712, 721), and
 * that iteration always runs MinecraftServer#tickServer, ServerTickEvent.Pre (:915), the level ticks with their
 * LevelTickEvents and ServerTickEvent.Post (:943), since the client has no player yet (IntegratedServer.java:102-110,
 * Minecraft#getConnection 2299-2301). At least one full tick precedes every login; the accepted g16fa WorldEdit client run
 * logs the non-paused branch ("Changing view distance", worldedit-runClientWorld.log:131) before "logged in" (:134).
 *
 * 26.1.2 (minecraft-patched-26.1.2.126.jar sha256 96d5f1a8b046e1ae80d59ee6e5c2b63c267e10e12e4517d09a49d94c5baceddd):
 * IntegratedServer#tickServer pauses while the player list is empty (IntegratedServer.java:130) and then only ticks its
 * connections (:139-140, 171-177); the login itself runs from queued packets before the tick (MinecraftServer.java:1033,
 * ServerConfigurationPacketListenerImpl#handleConfigurationFinished, PrepareSpawnTask:192, PlayerList#placeNewPlayer), and
 * ServerTickEvent fires only in MinecraftServer#tickServer (:1001, :1025). The host's login therefore precedes every server
 * and level tick event. A dedicated server is unaffected: its first iteration is a full tick (pausing needs at least 20
 * empty ticks, MinecraftServer.java:981-998), and a login needs several later iterations.
 *
 * The transport is a generated client mixin ([TEMPLATE]): while `!isReady() && getTickCount() == 0`, the branch test of
 * IntegratedServer#tickServer (the third read of `paused`, IntegratedServer.java:139; bytecode offset 86) reads false, so
 * the first loop iteration takes 26.1.2's own non-paused branch once. `paused` is not written, so the next iteration sees
 * no running-to-paused transition and makes no "Saving and pausing" autosave (:132-137). Several ported mods each
 * generating it still add exactly one tick: every modifier is `paused && (isReady() || tickCount != 0)`, a function of
 * server state that only the branch changes, so chained modifiers yield the same value before the one branch; that
 * branch's MinecraftServer#tickServer increments tickCount (:1000; the integrated server's pauseWhenEmptySeconds is 0,
 * :2310) and runServer sets isReady after the iteration (:794), so no later call is forced. The difference from vanilla
 * 26.1.2: one more server tick at singleplayer start (game time +1 and one tick of the loaded levels).
 *
 * Trigger: the project registers a ServerTickEvent or LevelTickEvent (Pre or Post) listener: a static `@SubscribeEvent`
 * method of an `@EventBusSubscriber` class, a `@SubscribeEvent` method of a class related to one an IEventBus#register call
 * registers (by instance or class literal), or an IEventBus#addListener argument typed with such an event. Every such
 * listener receives the integrated server's ticks whatever its Dist: the integrated server posts them on NeoForge.EVENT_BUS
 * in the client process, and a level tick listener sees its server levels too. A registration whose types cannot be
 * resolved counts as a listener and is named in the report.
 */
class Neo2612IntegratedServerStartTick(private val project: Path, units: List<CompilationUnit>, private val mixins: Neo2612GeneratedMixins) {
    private val listeners = mutableListOf<String>()
    private val assumed = mutableListOf<String>()

    private data class Subscriber(val method: MethodDeclaration, val owner: String, val event: String, val static: Boolean, val annotated: Boolean)

    init {
        val subscribers = units.flatMap { unit -> unit.findAll(MethodDeclaration::class.java) }.mapNotNull { method ->
            if (method.annotations.none { it.nameAsString == "SubscribeEvent" || it.nameAsString == SUBSCRIBE_EVENT }) return@mapNotNull null
            val event = method.parameters.singleOrNull()?.let { tickEvent(it.type) } ?: return@mapNotNull null
            val owner = method.findAncestor(TypeDeclaration::class.java).orElse(null) ?: return@mapNotNull null
            Subscriber(method, qualified(owner), event, method.isStatic,
                owner.annotations.any { it.nameAsString == "EventBusSubscriber" || it.nameAsString == EVENT_BUS_SUBSCRIBER })
        }
        // Types an IEventBus#register call registers, with every project ancestor and descendant (the runtime object may be either).
        val registered = mutableSetOf<String>()
        val hierarchy = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.associate { declaration ->
            qualified(declaration) to (runCatching { declaration.resolve().allAncestors.map { it.qualifiedName } }.getOrNull().orEmpty())
        }
        fun related(a: String, b: String) = a == b || b in hierarchy[a].orEmpty() || a in hierarchy[b].orEmpty()
        // register(...) calls whose argument type is unknown and whose receiver may be an event bus may register any subscriber.
        val unresolved = mutableListOf<String>()
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            when (call.nameAsString) {
                "register" -> {
                    val argument = call.arguments.singleOrNull() ?: continue
                    val bus = busCall(call)
                    // A register(...) call of another receiver, or an unresolved one without tick subscribers to register, is irrelevant.
                    if (bus == false || (bus == null && subscribers.isEmpty())) continue
                    val type = registeredType(argument)
                    when {
                        type == null -> unresolved += "`$call`"
                        bus == true -> registered += type
                        subscribers.any { related(it.owner, type) } -> { registered += type; assumed += "`$call` (its receiver type is unresolved)" }
                    }
                }
                "addListener" -> for (argument in call.arguments) {
                    val event = listenerEvent(argument, units) ?: continue
                    listeners += "`$call` (${event.substringAfterLast("event.tick.")})"
                }
            }
        }
        for (subscriber in subscribers) {
            val method = "${subscriber.owner}#${subscriber.method.nameAsString}(${subscriber.event.substringAfterLast("event.tick.")})"
            when {
                subscriber.annotated && subscriber.static -> listeners += "$method via @EventBusSubscriber"
                registered.any { related(subscriber.owner, it) } -> listeners += "$method via IEventBus#register"
                unresolved.isNotEmpty() -> {
                    listeners += method
                    assumed += "$method, since ${unresolved.distinct().joinToString()} may register it"
                }
            }
        }
        if (listeners.isNotEmpty()) {
            val template = requireNotNull(javaClass.getResourceAsStream(TEMPLATE)).bufferedReader().use { it.readText() }
            mixins.register(project, Neo2612GeneratedMixins.Mixin(MIXIN, template, INTEGRATED_SERVER, "net/minecraft/client/server/IntegratedServer.java",
                INTEGRATED_SERVER_SHA256, Neo2612GeneratedMixins.Side.CLIENT, "integrated server start tick"))
        }
    }

    /** Whether the project gets the generated start-tick mixin. */
    val used get() = listeners.isNotEmpty()

    fun notes(): List<ReportNote> = if (listeners.isEmpty()) emptyList() else listOf(ReportNote(SECTION,
        "The project registers server tick listeners (${listeners.distinct().joinToString("; ")})" +
            (if (assumed.isEmpty()) "" else "; counted as listeners: ${assumed.distinct().joinToString("; ")}") +
            ". 1.21.1 ran the integrated server's first loop iteration as a full tick before the client could connect " +
            "(Minecraft.java:2091/2103-2109 wait for isReady, set after the first tickServer at MinecraftServer.java:707/721; " +
            "IntegratedServer.java:102-110 never pauses before the client has a player; g16fa worldedit-runClientWorld.log:131 before :134), " +
            "while 26.1.2 pauses an integrated server with no players (IntegratedServer.java:130) and logs the host in before any tick " +
            "(MinecraftServer.java:1033 before :1035). The generated client mixin `$MIXIN` takes 26.1.2's non-paused branch once while " +
            "`!isReady() && getTickCount() == 0`, without writing `paused` (no extra autosave); chained copies from other ported mods " +
            "still add exactly one tick. Difference from vanilla 26.1.2: one more server tick at singleplayer start (game time +1, " +
            "one tick of the loaded levels); dedicated servers are unchanged"))

    /** true: an IEventBus call; false: provably another receiver; null: unresolved. */
    private fun busCall(call: MethodCallExpr): Boolean? {
        val owner = runCatching { call.resolve().declaringType() }.getOrNull() ?: return null
        return owner.qualifiedName == EVENT_BUS || runCatching { owner.asReferenceType().allAncestors.any { it.qualifiedName == EVENT_BUS } }.getOrDefault(false)
    }

    private fun registeredType(argument: Expression): String? = when (argument) {
        is ClassExpr -> runCatching { argument.type.resolve().asReferenceType().qualifiedName }.getOrNull()
        is ThisExpr -> argument.findAncestor(TypeDeclaration::class.java).orElse(null)?.let { qualified(it) }
        else -> runCatching { argument.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
    }

    private fun listenerEvent(argument: Expression, units: List<CompilationUnit>): String? = when (argument) {
        is ClassExpr -> tickEvent(argument.type)
        is LambdaExpr -> argument.parameters.firstOrNull()?.type?.takeUnless { it.isUnknownType }?.let { tickEvent(it) }
        is MethodReferenceExpr -> runCatching { argument.resolve() }.getOrNull()?.let { method ->
            if (method.numberOfParams == 1) runCatching { method.getParam(0).type.describe() }.getOrNull()?.takeIf { it in TICK_EVENTS } else null
        } ?: units.flatMap { it.findAll(MethodDeclaration::class.java) }.firstOrNull { method ->
            method.nameAsString == argument.identifier && method.parameters.size == 1 && tickEvent(method.parameters[0].type) != null &&
                runCatching { argument.resolve() }.isFailure
        }?.let { method -> tickEvent(method.parameters[0].type)?.also { assumed += "unresolved method reference `$argument`" } }
        else -> null
    }

    private fun tickEvent(type: Type): String? {
        val resolved = runCatching { type.resolve().describe() }.getOrNull()
        if (resolved != null) return resolved.takeIf { it in TICK_EVENTS }
        // Unresolved: the source spelling of a tick event type counts.
        val text = type.asString()
        return TICK_EVENTS.firstOrNull { it == text || it.removePrefix("net.neoforged.neoforge.event.tick.") == text }
    }

    private fun qualified(type: TypeDeclaration<*>): String =
        runCatching { type.resolve().qualifiedName }.getOrNull() ?: type.fullyQualifiedName.orElse(type.nameAsString)

    companion object {
        const val SECTION = "Integrated server start tick"
        const val MIXIN = "LegacyIntegratedServerStartTickMixin"
        private const val TEMPLATE = "/rules/neoforge1211to2612/LegacyIntegratedServerStartTickMixin.java.template"
        private const val INTEGRATED_SERVER = "net.minecraft.client.server.IntegratedServer"
        /** minecraft-patched-26.1.2.126-sources.jar net/minecraft/client/server/IntegratedServer.java. */
        private const val INTEGRATED_SERVER_SHA256 = "4bbcaadfa732635dd090894884900bb07c3beac82d6c493d5db5eddaf9015887"
        private const val SUBSCRIBE_EVENT = "net.neoforged.bus.api.SubscribeEvent"
        private const val EVENT_BUS_SUBSCRIBER = "net.neoforged.fml.common.EventBusSubscriber"
        private const val EVENT_BUS = "net.neoforged.bus.api.IEventBus"
        private val TICK_EVENTS = listOf("ServerTickEvent", "ServerTickEvent.Pre", "ServerTickEvent.Post", "LevelTickEvent", "LevelTickEvent.Pre", "LevelTickEvent.Post")
            .map { "net.neoforged.neoforge.event.tick.$it" }.toSet()
    }
}
