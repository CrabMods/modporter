package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * A mod's own 1.21.1 `net.minecraft.client.color.item.ItemColor` implementations (lead request, client round 15).
 *
 * 26.1.2 has no ItemColor (item tints are data-driven ItemTintSources). A library's ItemColor references become its
 * generated LegacyItemColors.ItemColor (Neo2612LibraryClientContracts), and a consumer linking library tables retypes them
 * to the library's interface (Neo2612LinkedClientContracts). A mod without linked tables gets the same generated
 * interface (LibraryItemColors.java.template, `int getColor(ItemStack stack, int tintIndex)`, 1.21.1 ItemColor's single
 * method), so its implementations, fields and parameters keep their bodies. 1.21.1 RegisterColorHandlersEvent.Item
 * #register(color, items) stored the colour object once per item and ItemColors#getColor called its getColor; the item
 * visual family turns the registration into LegacyItemVisuals#registerColor(ColorFunction, ...), whose generated tint calls
 * the function where 1.21.1 ItemColors did, so an ItemColor-typed argument is passed as `argument::getColor` (evaluated once,
 * at the registration, as 1.21.1 evaluated it). Anonymous ItemColor classes and ItemColor method references have no
 * proven printer transport and fail closed.
 */
class Neo2612ProjectItemColors(private val linked: () -> Boolean) {
    companion object {
        const val ITEM_COLOR = "net.minecraft.client.color.item.ItemColor"
        private const val EVENT = "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item"
    }

    private var generate = false
    private val notes = mutableListOf<ReportNote>()
    fun notes(): List<ReportNote> = notes.toList()

    private fun pkg(project: Path) = "com.modporter.generated.${requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
        "Project ItemColor implementations need a literal owning mod_id for their generated interface"
    }}.v2612.client"

    private fun itemColor(type: com.github.javaparser.resolution.types.ResolvedType): Boolean = runCatching {
        type.isReferenceType && type.asReferenceType().let { reference ->
            reference.qualifiedName == ITEM_COLOR || reference.allAncestors.any { it.qualifiedName == ITEM_COLOR }
        }
    }.getOrDefault(false)

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        if (ClientContracts.isLibrary(project)) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        // ItemColor-typed colour arguments of item colour registrations: the item visual family's ColorFunction sink.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "register" || call.arguments.isEmpty()) continue
            if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != EVENT) continue
            val color = call.getArgument(0)
            if (color is LambdaExpr || color is MethodReferenceExpr) continue
            val type = runCatching { color.calculateResolvedType() }.getOrNull()
                ?: throw IllegalArgumentException("Item colour registration `$call` passes a colour whose 1.21.1 type does not resolve")
            if (!itemColor(type)) continue
            val receiver = when (color) {
                is NameExpr, is FieldAccessExpr, is ObjectCreationExpr, is MethodCallExpr, is ThisExpr -> color.clone()
                else -> EnclosedExpr(color.clone())
            }
            notes += ReportNote("Item colours", "`$call`: the 1.21.1 ItemColor `$color` is registered as `${receiver}::getColor`, evaluated once at the " +
                "registration as 1.21.1 evaluated it, and called where 1.21.1 ItemColors#getColor called it")
            actions += { check(color.replace(MethodReferenceExpr(receiver, null, "getColor"))) { "Item colour argument left its registration: $call" } }
        }
        // ItemColor references: the linked library rule retypes them when this mod links library client tables.
        if (linked()) return actions
        val types = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "ItemColor" && ClientContracts.qualified(it) == ITEM_COLOR }
        if (types.isEmpty()) return actions
        val replacement = "${pkg(project)}.LegacyItemColors.ItemColor"
        val declarations = linkedSetOf<Node>()
        for (type in types) {
            if (type.findAncestor(ObjectCreationExpr::class.java).map { creation -> creation.type.findAll(ClassOrInterfaceType::class.java).any { it === type } }.orElse(false) ||
                type.findAncestor(MethodReferenceExpr::class.java).isPresent || type.findAncestor(ClassExpr::class.java).isPresent) {
                throw IllegalArgumentException("`${type.parentNode.orElse(type)}` names 1.21.1 ItemColor in a creation, method reference or class literal, " +
                    "which has no proven printer transport onto the generated $replacement")
            }
            val declaration = ClientContracts.declarationOf(type)
            if (declaration != null) declarations += declaration else actions += { type.replace(StaticJavaParser.parseClassOrInterfaceType(replacement)) }
        }
        for (declaration in declarations) {
            val original = ClientContracts.declaredType(declaration)
            actions += { ClientContracts.retype(declaration, "ItemColor", replacement, original) }
        }
        actions += { ClientContracts.dropUnused(unit, setOf("ItemColor")) }
        generate = true
        notes += ReportNote("Item colours", "${unit.storage.map { it.fileName }.orElse("<source>")}: 1.21.1 ItemColor references become the generated " +
            "$replacement, 1.21.1 ItemColor's single method with the same signature, so implementations keep their bodies")
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        if (!generate) return emptyMap()
        val pkg = pkg(project)
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LibraryItemColors.java.template")).bufferedReader().use { it.readText() }
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemColors.java") to template.replace("@PACKAGE@", pkg))
    }
}
