package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Retains the removed 1.21.1 Player#playNotifySound virtual family.
 *
 * Calls are redirected to a common helper with the original receiver and argument nodes. The helper first dispatches
 * a target-side subclass declaration of the legacy signature, then follows the old vanilla lineage by class name:
 * ServerPlayer (including FakePlayer) sends the player's own packet, LocalPlayer calls playLocalSound through a
 * client-only bridge, and base Player does nothing. The common helper has no LocalPlayer symbolic reference.
 */
internal class Neo2612NotifySounds(
    private val project: Path,
    units: List<CompilationUnit>,
    private val types: TypeSolver
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var used = false
    private val owner = Neo2612ModMetadata.supportOwner(project)
    private val pkg get() = "com.modporter.generated.${requireNotNull(owner)}.v2612.sounds"
    private val helper get() = "$pkg.LegacyNotifySounds"
    private val clientHelper get() = "$pkg.LegacyNotifySoundsClient"

    private val contract = Json.parseToJsonElement(resource("notify-sound-contract.json")).jsonObject.also { root ->
        require(root.getValue("from").jsonPrimitive.content == "neoforge@1.21.1")
        require(root.getValue("to").jsonPrimitive.content == "neoforge@26.1.2")
    }
    private val oldPlayer = contract.getValue("dispatchClasses").jsonObject.getValue("player").jsonPrimitive.content
    private val oldServerPlayer = contract.getValue("dispatchClasses").jsonObject.getValue("serverPlayer").jsonPrimitive.content
    private val oldLocalPlayer = contract.getValue("dispatchClasses").jsonObject.getValue("localPlayer").jsonPrimitive.content
    private val oldFakePlayer = contract.getValue("dispatchClasses").jsonObject.getValue("fakePlayer").jsonPrimitive.content
    private val sourcePlayerSubclasses = linkedSetOf<String>()

    private fun resource(name: String) = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")
    ).bufferedReader().use { it.readText() }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    init {
        for (declaration in units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java) }) {
            val resolved = try {
                declaration.resolve()
            } catch (_: Exception) {
                continue
            }
            if (resolved.qualifiedName != oldPlayer && playerOwner(resolved)) {
                sourcePlayerSubclasses += resolved.qualifiedName
            }
        }

        val unitsByDeclaration = units.flatMap { unit ->
            unit.findAll(MethodDeclaration::class.java).map { method -> unit to method }
        }
        for ((_, method) in unitsByDeclaration) {
            if (method.nameAsString != NAME || method.parameters.size != PARAMETERS.size || method.isStatic) continue
            val resolved = try {
                method.resolve()
            } catch (failure: Exception) {
                throw IllegalArgumentException("Cannot classify playNotifySound declaration: ${method.declarationAsString}", failure)
            }
            if (!legacySignature(resolved) || !playerOwner(resolved.declaringType())) continue
            throw IllegalArgumentException(
                "Source Player playNotifySound override needs a virtual override transport before 26.1.2 can remove the base method: " +
                    method.declarationAsString
            )
        }

        for (unit in units) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != NAME) continue
                val resolved = try {
                    reference.resolve()
                } catch (failure: Exception) {
                    throw IllegalArgumentException("Cannot classify playNotifySound method reference: $reference", failure)
                }
                if (!legacySignature(resolved) || !playerOwner(resolved.declaringType())) continue
                throw IllegalArgumentException(
                    "Player playNotifySound method reference needs a bound-receiver transport that preserves creation-time " +
                        "receiver evaluation and null checking: $reference"
                )
            }

            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != NAME || call.arguments.size != PARAMETERS.size) continue
                val resolved = try {
                    Neo2612Resolution.method(call, types)
                } catch (failure: Exception) {
                    if (Neo2612Resolution.cannotBeOwnedBy(call, VANILLA_OWNERS, types)) continue
                    throw IllegalArgumentException("Cannot classify possible Player#playNotifySound call: $call", failure)
                }
                if (!legacySignature(resolved) || !playerOwner(resolved.declaringType())) continue
                require(resolved.declaringType().qualifiedName in VANILLA_OWNERS) {
                    "Linked Player playNotifySound override needs a source-bound virtual transport: $call"
                }
                val receiver = call.scope.orElse(null)
                require(receiver !is SuperExpr) {
                    "Player playNotifySound super dispatch needs a direct-owner transport that retains the super receiver node: $call"
                }
                if (receiver != null) requireKnownStaticReceiver(receiver, call)
                require(owner != null) { "Player playNotifySound calls need an owning support package" }
                val retainedReceiver = receiver ?: implicitReceiver(call)
                used = true
                add(unit) {
                    call.setScope(StaticJavaParser.parseExpression(helper))
                    call.arguments.addFirst(retainedReceiver)
                }
            }
        }

        for (unit in actions.keys) {
            require(!JavaParserFactory.getContext(unit, types).solveSymbol("com").isSolved) {
                "Player playNotifySound helper package is shadowed by a source value named com"
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> = if (!used) emptyMap() else linkedMapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyNotifySounds.java") to
            resource("LegacyNotifySounds.java.template")
                .replace("@PACKAGE@", pkg)
                .replace("@PLAYER_CLASS@", oldPlayer)
                .replace("@SERVER_PLAYER_CLASS@", oldServerPlayer)
                .replace("@LOCAL_PLAYER_CLASS@", oldLocalPlayer)
                .replace("@FAKE_PLAYER_CLASS@", oldFakePlayer)
                .replace("@SOURCE_PLAYER_SUBCLASSES@", sourcePlayerSubclasses.sorted().joinToString(", ") { name -> "\"$name\"" })
                .replace("@CLIENT_CLASS@", clientHelper),
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyNotifySoundsClient.java") to
            resource("LegacyNotifySoundsClient.java.template").replace("@PACKAGE@", pkg)
    )

    fun notes(): List<ReportNote> = if (!used) emptyList() else listOf(
        ReportNote(
            "Player notification sounds",
            "1.21.1 playNotifySound dispatch is retained: ServerPlayer and FakePlayer send the self packet with the source " +
                "seed, LocalPlayer plays directly through a client-only bridge, base Player remains a no-op, and target-side " +
                "subclass declarations keep virtual precedence. Inherited dispatch is accepted only for the audited vanilla classes or " +
                "exact source subclasses; an unproved runtime subclass without a retained override fails closed. A ServerPlayer subclass " +
                "overriding getRandom fails at the seed step because the old body read Entity.random directly. Source or linked overrides, " +
                "unsafe implicit receivers, super calls, and method references without a source-bound transport fail before mutation."
        )
    )

    /** Simple source names that make this family relevant to masked-source preflight. */
    fun names(): Set<String> = setOf(NAME)

    private fun requireKnownStaticReceiver(receiver: com.github.javaparser.ast.expr.Expression, call: MethodCallExpr) {
        val type = runCatching { receiver.calculateResolvedType() }.getOrNull() ?: return
        if (!type.isReferenceType) return
        val declaration = type.asReferenceType().typeDeclaration.orElse(null) ?: return
        if (!playerOwner(declaration)) return
        val name = declaration.qualifiedName
        require(name in VANILLA_OWNERS || name == oldFakePlayer || name in sourcePlayerSubclasses) {
            "Linked Player subclass without a source inheritance proof needs a virtual transport: $call ($name)"
        }
    }

    private fun implicitReceiver(call: MethodCallExpr): ThisExpr {
        var current: Node? = call.parentNode.orElse(null)
        while (current != null) {
            if (current is ObjectCreationExpr && current.anonymousClassBody.isPresent) {
                throw IllegalArgumentException(
                    "Cannot prove which this receives implicit Player#playNotifySound inside an anonymous class: $call"
                )
            }
            if (current is ClassOrInterfaceDeclaration) {
                val resolved = try {
                    current.resolve()
                } catch (failure: Exception) {
                    throw IllegalArgumentException("Cannot classify implicit playNotifySound receiver: $call", failure)
                }
                require(playerOwner(resolved)) {
                    "Implicit Player#playNotifySound resolves through an enclosing instance rather than the current Player this: $call"
                }
                return ThisExpr()
            }
            current = current.parentNode.orElse(null)
        }
        throw IllegalArgumentException("Cannot locate the implicit playNotifySound receiver: $call")
    }

    private fun legacySignature(method: ResolvedMethodDeclaration): Boolean =
        method.name == NAME && parameters(method) == PARAMETERS && method.returnType.describe() == "void"

    private fun parameters(method: ResolvedMethodDeclaration): List<String> =
        (0 until method.numberOfParams).map { index -> method.getParam(index).type.erasure().describe() }

    private fun playerOwner(type: ResolvedReferenceTypeDeclaration): Boolean {
        if (type.qualifiedName == oldPlayer) return true
        runCatching { return type.allAncestors.any { ancestor -> ancestor.qualifiedName == oldPlayer } }
        var current: ResolvedReferenceTypeDeclaration? = type
        val seen = HashSet<String>()
        while (current != null && current.isClass && seen.add(current.qualifiedName)) {
            val node = current
            val sup = runCatching { node.asClass().superClass.orElse(null)?.typeDeclaration?.orElse(null) }.getOrNull() ?: break
            if (sup.qualifiedName == oldPlayer) return true
            current = sup
        }
        return false
    }

    private companion object {
        const val NAME = "playNotifySound"
        val PARAMETERS = listOf(
            "net.minecraft.sounds.SoundEvent",
            "net.minecraft.sounds.SoundSource",
            "float",
            "float"
        )
        val VANILLA_OWNERS = setOf(
            "net.minecraft.world.entity.player.Player",
            "net.minecraft.server.level.ServerPlayer",
            "net.minecraft.client.player.LocalPlayer"
        )
    }
}