package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import java.nio.file.Path

/** Curios 15 consumes slot definitions as data instead of InterModComms slot preset registration. */
internal class Neo2612CuriosSlots(private val project: Path, private val enabled: Boolean) {
    private val presets = linkedSetOf<String>()

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        if (unit.imports.none { it.nameAsString == SLOT_TYPE_MESSAGE } ||
            unit.imports.none { it.nameAsString == SLOT_TYPE_PRESET }) return emptyList()
        val owner = unit.primaryType.orElse(null) ?: return emptyList()
        val ownerSimple = owner.nameAsString
        val actions = mutableListOf<() -> Unit>()
        val removedListeners = mutableSetOf<String>()

        for (listener in unit.findAll(MethodDeclaration::class.java)) {
            if (listener.parameters.size != 1 || listener.getParameter(0).typeAsString != "InterModEnqueueEvent") continue
            val statements = listener.body.orElse(null)?.statements ?: continue
            val stmt = statements.singleOrNull() as? ExpressionStmt ?: continue
            val call = stmt.expression as? MethodCallExpr ?: continue
            if (call.nameAsString != "sendTo" || call.scope.orElse(null)?.toString() != "InterModComms" || call.arguments.size != 3) continue
            if (call.getArgument(0).toString() != "\"curios\"" || call.getArgument(1).toString() != "SlotTypeMessage.REGISTER_TYPE") continue
            val match = Regex("""^\(\)\s*->\s*SlotTypePreset\.([A-Z_]+)\.getMessageBuilder\(\)\.build\(\)$""")
                .matchEntire(call.getArgument(2).toString()) ?: continue
            val preset = match.groupValues[1]
            require(preset in PRESETS) { "Unsupported Curios slot preset: $preset" }
            presets += preset
            removedListeners += listener.nameAsString
            actions += { check(listener.remove()) }
        }

        if (removedListeners.isEmpty()) return emptyList()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "addListener" && it.arguments.size == 1 }) {
            val ref = call.getArgument(0) as? MethodReferenceExpr ?: continue
            if (ref.scope.toString() == ownerSimple && ref.identifier in removedListeners) {
                val stmt = call.parentNode.orElse(null) as? ExpressionStmt ?: continue
                actions += { check(stmt.remove()) }
            }
        }
        actions += { unit.imports.removeIf { it.nameAsString in LEGACY_IMPORTS } }
        return actions
    }

    fun generated(): Map<Path, String> {
        if (presets.isEmpty()) return emptyMap()
        val modId = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
            "Curios slot data generation requires a literal mod_id or neoforge.mods.toml modId"
        }
        return presets.associate { preset ->
            val (file, content) = PRESETS.getValue(preset)
            project.resolve("src/main/resources/data/$modId/curios/slots/$file.json") to content
        }
    }

    private companion object {
        const val SLOT_TYPE_MESSAGE = "top.theillusivec4.curios.api.SlotTypeMessage"
        const val SLOT_TYPE_PRESET = "top.theillusivec4.curios.api.SlotTypePreset"
        val PRESETS = mapOf(
            "HEAD" to ("head" to """
                {
                  "order": 40,
                  "icon": "curios:slot/empty_head_slot"
                }
            """.trimIndent() + "\n")
        )
        val LEGACY_IMPORTS = setOf(
            "net.neoforged.fml.InterModComms",
            "net.neoforged.fml.event.lifecycle.InterModEnqueueEvent",
            SLOT_TYPE_MESSAGE,
            SLOT_TYPE_PRESET
        )
    }
}
