package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/**
 * When a project accesses `getBreakChance()` or `setBreakChance(float)` on 1.21.1 `AnvilRepairEvent`
 * (which NeoForge 26.1.2's `AnvilCraftEvent.Post` removed), transports `AnvilRepairEvent` onto
 * `LegacyAnvilRepairEvent` + a zero-reflection Mixin on `AnvilMenu#onTake` that feeds the configured break chance
 * directly into the vanilla `0.12F` damage roll. Projects that never touch breakChance keep the direct
 * `AnvilCraftEvent.Post` mapping in `api-types.json`.
 */
internal class Neo2612AnvilRepair(
    private val project: Path,
    units: List<CompilationUnit>,
    private val mixins: Neo2612GeneratedMixins
) {
    val ownsEvent: Boolean
    private var used = false

    companion object {
        const val ANVIL_REPAIR_EVENT = "net.neoforged.neoforge.event.entity.player.AnvilRepairEvent"
        private const val TARGET_SOURCE = "net/minecraft/world/inventory/AnvilMenu.java"
        private const val TARGET_SHA256 = "3fef583b0eaacc3bb8a481e21d8c0c587de63cd7f097e1441bf28ffe31e727d6"
    }

    init {
        ownsEvent = units.any { unit ->
            unit.findAll(MethodCallExpr::class.java).any { call ->
                ((call.nameAsString == "getBreakChance" && call.arguments.isEmpty()) ||
                    (call.nameAsString == "setBreakChance" && call.arguments.size == 1)) &&
                    runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == ANVIL_REPAIR_EVENT
            }
        }
    }

    private fun pkg(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.server"
    private fun eventFqn(project: Path) = "${pkg(project)}.LegacyAnvilRepairEvent"
    private fun resource(name: String) = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")
    ).bufferedReader().use { it.readText() }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        if (!ownsEvent) return emptyList()
        val matches = unit.findAll(ClassOrInterfaceType::class.java).filter { type ->
            type.nameAsString == "AnvilRepairEvent" &&
                runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == ANVIL_REPAIR_EVENT
        }
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == ANVIL_REPAIR_EVENT }
        if (matches.isEmpty() && imports.isEmpty()) return emptyList()
        val fqn = eventFqn(project)
        used = true
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacyAnvilRepairMixin",
                source = resource("LegacyAnvilRepairMixin.java.template").replace("@EVENT@", fqn),
                target = "net.minecraft.world.inventory.AnvilMenu",
                targetSource = TARGET_SOURCE,
                targetSourceSha256 = TARGET_SHA256,
                side = Neo2612GeneratedMixins.Side.COMMON,
                family = "legacy anvil repair breakChance event"
            )
        )
        return listOf({
            for (type in matches) {
                type.replace(StaticJavaParser.parseClassOrInterfaceType(fqn))
            }
            for (imp in imports) {
                imp.remove()
            }
        })
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val p = pkg(project)
        val text = resource("LegacyAnvilRepairEvent.java.template").replace("@PACKAGE@", p)
        return mapOf(project.resolve("src/main/java/${p.replace('.', '/')}/LegacyAnvilRepairEvent.java") to text)
    }
}
