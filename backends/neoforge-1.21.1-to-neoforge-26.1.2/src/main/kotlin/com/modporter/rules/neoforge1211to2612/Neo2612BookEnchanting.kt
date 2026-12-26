package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Path
import java.util.IdentityHashMap

/** Retain the book/item veto after repair and naming, before cost/repair/enchantment finalization. */
internal class Neo2612BookEnchanting(private val project: Path, units: List<CompilationUnit>, types: TypeSolver,
                                    private val mixins: Neo2612GeneratedMixins) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val headers = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private var used = false
    private var hooked = false
    private val owner = Neo2612ModMetadata.supportOwner(project)
    private val pkg get() = "com.modporter.generated.${requireNotNull(owner)}.v2612.items"
    private val item = "net.minecraft.world.item.Item"
    private val stack = "net.minecraft.world.item.ItemStack"
    private val itemExtension = "net.neoforged.neoforge.common.extensions.IItemExtension"
    private val stackExtension = "net.neoforged.neoforge.common.extensions.IItemStackExtension"
    private val name = "isBookEnchantable"
    private fun itemOwner(type: ResolvedReferenceTypeDeclaration) = type.qualifiedName in setOf(item, itemExtension) ||
        type.allAncestors.any { it.qualifiedName == item || it.qualifiedName == itemExtension }
    private fun resource(file: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$file")).bufferedReader().use { it.readText() }
    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }

    init {
        val classes = mutableSetOf<ClassOrInterfaceDeclaration>()
        val hooks = mutableSetOf<String>()
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != name || method.parameters.size != 2 || method.isStatic) continue
            val resolved = method.resolve()
            if ((0 until resolved.numberOfParams).map { resolved.getParam(it).type.erasure().describe() } != listOf(stack, stack) || !itemOwner(resolved.declaringType())) continue
            val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                ?: throw IllegalArgumentException("Book enchantment callback needs a named item owner: $method")
            require((method.isPublic || type.isInterface) && method.type.asString() == "boolean" && method.body.isPresent && !method.isAbstract) {
                "Book enchantment callback must be public and concrete: $method"
            }
            hooks += resolved.qualifiedSignature
            classes += type
            used = true
            hooked = true
        }
        if (hooked) {
            require(!ClientContracts.isLibrary(project)) { "Library book enchantment hooks need an exported single-owner contract" }
            require(owner != null) { "Book enchantment hooks need an owning mod id" }
            for (type in classes) {
                val unit = type.findCompilationUnit().orElseThrow()
                headers.getOrPut(unit) { mutableListOf() } += type
                late.getOrPut(unit) { mutableListOf() } += {
                    val iface = StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyBookEnchantable")
                    if (type.isInterface) type.addExtendedType(iface) else type.addImplementedType(iface)
                }
            }
        }
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != name || call.arguments.size !in 1..2) continue
            val resolved = Neo2612Resolution.method(call, types)
            val parameters = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.erasure().describe() }
            val itemCall = parameters == listOf(stack, stack) && itemOwner(resolved.declaringType())
            val stackCall = parameters == listOf(stack) && resolved.declaringType().qualifiedName in setOf(stack, stackExtension)
            if (!itemCall && !stackCall) continue
            if (resolved.qualifiedSignature in hooks) continue // Includes source project super dispatch.
            val receiver = call.scope.orElse(null)
                ?: throw IllegalArgumentException("Implicit book enchantment default call needs its source receiver: $call")
            used = true
            if (receiver.isSuperExpr) {
                require(itemCall && resolved.declaringType().qualifiedName == itemExtension) {
                    "Book enchantment super call does not bind the source default-true body: $call"
                }
                add(unit) { call.setName("defaultBookEnchantable"); call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBookEnchanting")) }
            } else {
                require(resolved.declaringType().qualifiedName in setOf(item, itemExtension, stack, stackExtension)) {
                    "External book enchantment override needs a migrated hook owner: $call"
                }
                add(unit) { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBookEnchanting")); call.arguments.addFirst(receiver) }
            }
        }
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != name) continue
            val resolved = reference.resolve()
            if (!itemOwner(resolved.declaringType()) && resolved.declaringType().qualifiedName !in setOf(stack, stackExtension)) continue
            require(resolved.qualifiedSignature in hooks) { "Book enchantment method reference needs captured-receiver transport: $reference" }
        }
        if (hooked) {
            val source = "net/minecraft/world/inventory/AnvilMenu.java"
            val contract = Json.parseToJsonElement(resource("book-enchanting-contract.json")).jsonObject
            val sha = contract.getValue("targetSources").jsonObject.getValue(source).jsonPrimitive.content
            mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyBookEnchantingMixin",
                resource("LegacyBookEnchantingMixin.java.template").replace("@HELPER@", "$pkg.LegacyBookEnchanting"),
                "net.minecraft.world.inventory.AnvilMenu", source, sha, family = "legacy anvil book enchantment veto"))
        }
    }
    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()
    fun printed(unit: CompilationUnit, text: String): String = headers[unit].orEmpty()
        .sortedBy { type -> generateSequence(type.parentNode.orElse(null)) { it.parentNode.orElse(null) }.count() }
        .fold(text) { current, type -> Neo2612PrintedSource.classHeader(type, current) }
    fun generated(): Map<Path, String> = if (!used) emptyMap() else listOf("LegacyBookEnchantable", "LegacyBookEnchanting").associate { name ->
        project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to resource("$name.java.template").replace("@PACKAGE@", pkg)
    }
    fun notes(): List<ReportNote> = if (!hooked) emptyList() else listOf(ReportNote("Anvil book enchantment",
        "Source book/item veto runs after repair and naming, before cost and enchantment finalization, including creative players. The source default remains true, with short-circuiting and evaluated super arguments preserved."))
}
