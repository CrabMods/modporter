package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.SuperExpr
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
 * Transports the three boolean weather members removed from 1.21.1 LevelData without replacing them with the target
 * Level rain/thunder interpolation thresholds.
 *
 * PrimaryLevelData reads and writes the server WeatherData. Exact DerivedLevelData reads still dispatch through its
 * wrapped ServerLevelData and setRaining remains a no-op. ClientLevelData keeps its separate legacy raining bit in a
 * weak identity table, reports thunder false, and receives START/STOP updates immediately before the target's native
 * rain-level write. Any other runtime LevelData class is refused so a removed virtual override is never silently lost.
 */
internal class Neo2612WeatherData(
    private val project: Path,
    units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val mixins: Neo2612GeneratedMixins,
    private val claimedCall: (MethodCallExpr) -> Boolean = { false },
    private val legacyLevelData: Neo2612LegacyLevelData? = null
) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var used = false
    private val owner = Neo2612ModMetadata.supportOwner(project)
    private val pkg get() = "com.modporter.generated.${requireNotNull(owner)}.v2612.weather"
    private val helper get() = "$pkg.LegacyWeatherData"
    private val access get() = "$pkg.LegacyDerivedWeatherDataAccess"

    private val contract = Json.parseToJsonElement(resource("weather-data-contract.json")).jsonObject.also { root ->
        require(root.getValue("from").jsonPrimitive.content == "neoforge@1.21.1")
        require(root.getValue("to").jsonPrimitive.content == "neoforge@26.1.2")
    }
    private val target = contract.getValue("target").jsonObject
    private val targetDerived = target.getValue("derivedLevelData").jsonObject
    private val targetPacketListener = target.getValue("clientPacketListener").jsonObject

    private fun resource(name: String) = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")
    ).bufferedReader().use { it.readText() }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    init {
        for (unit in units) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier !in LEGACY_DECLARATIONS) continue
                val resolved = try {
                    reference.resolve()
                } catch (failure: Exception) {
                    throw IllegalArgumentException("Cannot classify possible LevelData weather method reference: $reference", failure)
                }
                if (!legacySignature(resolved)) continue
                if (resolved.declaringType().qualifiedName != LEVEL_DATA) {
                    throw IllegalArgumentException("Linked LevelData weather override needs an explicit virtual transport: $reference")
                }
                throw IllegalArgumentException(
                    "LevelData weather method reference needs a bound-receiver adapter preserving creation-time evaluation and null checking: $reference"
                )
            }

            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val arity = ARITY[call.nameAsString] ?: continue
                if (call.arguments.size != arity) continue
                if (claimedCall(call)) continue
                val resolved = try {
                    Neo2612Resolution.method(call, types)
                } catch (failure: Exception) {
                    if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(LEVEL_DATA), types)) continue
                    throw IllegalArgumentException("Cannot classify possible LevelData weather call: $call", failure)
                }
                if (!legacySignature(resolved)) continue
                require(resolved.declaringType().qualifiedName in VANILLA_WEATHER_OWNERS ||
                    legacyLevelData?.isShape(resolved.declaringType()) == true) {
                    "Linked LevelData weather override needs an explicit virtual transport: $call"
                }
                val receiver = call.scope.orElse(null)
                    ?: throw IllegalArgumentException("Implicit LevelData weather dispatch needs an explicit-this transport: $call")
                require(receiver !is SuperExpr) {
                    "LevelData weather super dispatch needs a direct-owner transport: $call"
                }
                require(owner != null) { "LevelData weather calls need an owning support package" }
                used = true
                add(unit) {
                    call.setScope(StaticJavaParser.parseExpression(helper))
                    call.arguments.addFirst(receiver)
                }
            }
        }

        // Existing source-owned level-data transports remain independent when this fallback has no consumers.
        // If a base-typed call needs this helper, a project override must not silently lose its virtual dispatch.
        if (used) for (method in units.flatMap { it.findAll(MethodDeclaration::class.java) }) {
            if (!sourceSignature(method)) continue
            val resolved = try {
                method.resolve()
            } catch (failure: Exception) {
                throw IllegalArgumentException("Cannot classify possible LevelData weather declaration: ${method.declarationAsString}", failure)
            }
            if (!levelDataOwner(resolved.declaringType())) continue
            if (resolved.declaringType().qualifiedName == LEVEL_DATA) continue
            if (method.nameAsString == "setRaining" && legacyLevelData?.isShape(resolved.declaringType()) == true) continue
            throw IllegalArgumentException(
                "Source LevelData ${method.nameAsString} declaration is a removed virtual weather override and needs an explicit transport: " +
                    method.declarationAsString
            )
        }

        for (unit in actions.keys) {
            require(!JavaParserFactory.getContext(unit, types).solveSymbol("com").isSolved) {
                "LevelData weather helper package is shadowed by a source value named com"
            }
        }

        if (used) {
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyDerivedWeatherDataMixin",
                source = resource("LegacyDerivedWeatherDataMixin.java.template").replace("@ACCESS@", access),
                target = DERIVED_LEVEL_DATA,
                targetSource = targetDerived.getValue("source").jsonPrimitive.content,
                targetSourceSha256 = targetDerived.getValue("sourceSha256").jsonPrimitive.content,
                family = "legacy LevelData boolean weather"
            ))
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                name = "LegacyWeatherPacketMixin",
                source = resource("LegacyWeatherPacketMixin.java.template").replace("@HELPER@", helper),
                target = CLIENT_PACKET_LISTENER,
                targetSource = targetPacketListener.getValue("source").jsonPrimitive.content,
                targetSourceSha256 = targetPacketListener.getValue("sourceSha256").jsonPrimitive.content,
                side = Neo2612GeneratedMixins.Side.CLIENT,
                family = "legacy LevelData boolean weather"
            ))
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun generated(): Map<Path, String> = if (!used) emptyMap() else run {
        val shapes = legacyLevelData?.proven().orEmpty()
        val setRainingShapes = shapes.joinToString("") { shape ->
            if ("setRaining" in shape.setters) "if (data instanceof ${shape.name} legacy) {\n            legacy.setRaining(value);\n            return;\n        }\n        "
            else "if (data instanceof ${shape.name}) {\n            return;\n        }\n        "
        }
        val derivedWeatherShapes = shapes.joinToString("") { " || data instanceof ${it.name}" }
        linkedMapOf(
            project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyDerivedWeatherDataAccess.java") to
                resource("LegacyDerivedWeatherDataAccess.java.template").replace("@PACKAGE@", pkg),
            project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyWeatherData.java") to
                resource("LegacyWeatherData.java.template")
                    .replace("@PACKAGE@", pkg)
                    .replace("@ACCESS@", access)
                    .replace("@DATA_WEATHER_SETRAINING@", setRainingShapes)
                    .replace("@DATA_WEATHER_DERIVED_TYPES@", derivedWeatherShapes)
        )
    }

    fun notes(): List<ReportNote> = if (!used) emptyList() else listOf(
        ReportNote(
            "LevelData boolean weather",
            "The removed 1.21.1 LevelData isRaining, isThundering, and setRaining calls use an exact runtime dispatch: the server primary " +
                "uses global WeatherData, exact DerivedLevelData reads its wrapped data and ignores setRaining, and ClientLevelData uses a weak " +
                "identity raining bit with thunder fixed false. A source-hash-bound ClientPacketListener hook updates that bit before native " +
                "START/STOP rain-level writes; RAIN_LEVEL_CHANGE is untouched. Client setRaining changes only the bit, so neither 0.2 rain nor " +
                "0.9 thunder thresholds substitute for legacy booleans. Receiver/argument order and null failure are retained. Source declarations, " +
                "linked overrides, method references, implicit/super dispatch, and unknown runtime LevelData classes fail closed. Generated-source and " +
                "compiled differential fixtures prove the authored dispatch and hook descriptors, not actual Sponge Mixin application to Minecraft."
        )
    )

    fun names(): Set<String> = LEGACY_DECLARATIONS

    private fun sourceSignature(method: MethodDeclaration): Boolean {
        if (method.nameAsString !in LEGACY_DECLARATIONS || method.isStatic || method.accessSpecifier == AccessSpecifier.PRIVATE) return false
        return when (method.nameAsString) {
            "setRaining" -> method.parameters.size == 1 && method.getParameter(0).type.isPrimitiveType &&
                method.getParameter(0).type.asPrimitiveType().type.name == "BOOLEAN" && method.type.isVoidType
            else -> method.parameters.isEmpty() && method.type.isPrimitiveType && method.type.asPrimitiveType().type.name == "BOOLEAN"
        }
    }

    private fun legacySignature(method: ResolvedMethodDeclaration): Boolean {
        val arity = ARITY[method.name] ?: return false
        if (method.numberOfParams != arity) return false
        return when (method.name) {
            "setRaining" -> method.returnType.isVoid && method.getParam(0).type.isPrimitive &&
                method.getParam(0).type.asPrimitive().describe() == "boolean"
            else -> method.returnType.isPrimitive && method.returnType.asPrimitive().describe() == "boolean"
        } && levelDataOwner(method.declaringType())
    }

    private fun levelDataOwner(type: ResolvedReferenceTypeDeclaration): Boolean =
        type.qualifiedName == LEVEL_DATA || runCatching { type.allAncestors.any { it.qualifiedName == LEVEL_DATA } }.getOrDefault(false)

    companion object {
        const val LEVEL_DATA = "net.minecraft.world.level.storage.LevelData"
        const val PRIMARY_LEVEL_DATA = "net.minecraft.world.level.storage.PrimaryLevelData"
        const val DERIVED_LEVEL_DATA = "net.minecraft.world.level.storage.DerivedLevelData"
        private val VANILLA_WEATHER_OWNERS = setOf(LEVEL_DATA, PRIMARY_LEVEL_DATA, DERIVED_LEVEL_DATA)
        const val CLIENT_PACKET_LISTENER = "net.minecraft.client.multiplayer.ClientPacketListener"
        private val ARITY = mapOf("isRaining" to 0, "isThundering" to 0, "setRaining" to 1)
        private val LEGACY_DECLARATIONS = ARITY.keys
    }
}
