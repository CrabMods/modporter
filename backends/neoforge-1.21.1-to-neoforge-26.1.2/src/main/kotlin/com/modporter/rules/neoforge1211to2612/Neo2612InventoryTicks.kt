package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Path
import java.util.IdentityHashMap

/** Preserve the source Inventory callback, including client execution, global slot and equipment ordering. */
internal class Neo2612InventoryTicks(private val project: Path, units: List<CompilationUnit>, types: TypeSolver,
                                     private val mixins: Neo2612GeneratedMixins) {
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val headers = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()
    private var helperUsed = false
    private var hooked = false
    private val owner = Neo2612ModMetadata.supportOwner(project)
    private val pkg get() = "com.modporter.generated.${requireNotNull(owner)}.v2612.items"
    private val contract = Json.parseToJsonElement(resource("item-inventory-tick-contract.json")).jsonObject.also {
        require(it.getValue("from").jsonPrimitive.content == "neoforge@1.21.1" && it.getValue("to").jsonPrimitive.content == "neoforge@26.1.2")
        require(it.getValue("mainSlots").jsonPrimitive.int == 36 && it.getValue("legacySlots").jsonPrimitive.int == 41)
    }
    private fun resource(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name"))
        .bufferedReader().use { it.readText() }
    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }
    private val parameters = listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.level.Level", "net.minecraft.world.entity.Entity", "int", "boolean")
    private val item = "net.minecraft.world.item.Item"
    private val hookName = "modporterInventoryTick"

    init {
        val hooks = linkedMapOf<String, MethodDeclaration>()
        val classes = linkedSetOf<ClassOrInterfaceDeclaration>()
        fun itemOwner(declaration: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration) =
            declaration.qualifiedName == item || declaration.allAncestors.any { it.qualifiedName == item }
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "inventoryTick" || method.isStatic || method.parameters.size != 5) continue
            val resolved = method.resolve()
            if ((0 until resolved.numberOfParams).map { resolved.getParam(it).type.erasure().describe() } != parameters || !itemOwner(resolved.declaringType())) continue
            val type = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                ?: throw IllegalArgumentException("Anonymous item inventoryTick needs a named callback owner: $method")
            require(method.isPublic && method.type.isVoidType && !method.isAbstract && method.body.isPresent) { "Inventory callback is not a public concrete void method: $method" }
            require(type.methods.none { it.nameAsString == hookName }) { "Inventory callback transport name already exists in ${type.nameAsString}" }
            hooks[resolved.qualifiedSignature] = method
            classes += type
            helperUsed = true
            hooked = true
            add(unit) { method.setName(hookName) }
        }
        if (hooked) {
            require(!ClientContracts.isLibrary(project)) { "Library inventory callbacks need an exported single-owner hook contract" }
            require(owner != null) { "Inventory callbacks need an owning mod id" }
            for (type in classes) {
                val unit = type.findCompilationUnit().orElseThrow()
                headers.getOrPut(unit) { mutableListOf() } += type
                late.getOrPut(unit) { mutableListOf() } += {
                    type.addImplementedType(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyInventoryTick"))
                }
            }
        }
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "inventoryTick" || call.arguments.size != 5) continue
            val resolved = Neo2612Resolution.method(call, types)
            if ((0 until resolved.numberOfParams).map { resolved.getParam(it).type.erasure().describe() } != parameters || !itemOwner(resolved.declaringType())) continue
            when {
                resolved.qualifiedSignature in hooks -> add(unit) { call.setName(hookName) }
                resolved.declaringType().qualifiedName == item && call.scope.map { it.isSuperExpr }.orElse(false) -> {
                    // Source Item#inventoryTick was empty. Keep evaluating every argument once and in order.
                    helperUsed = true
                    add(unit) { call.setName("emptySuper"); call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyInventoryTicks")) }
                }
                resolved.declaringType().qualifiedName == item && !call.scope.map { it.isSuperExpr }.orElse(false) -> {
                    // Virtual dispatch on an arbitrary Item (e.g. a backpack/pouch ticking contained stacks):
                    // route project LegacyInventoryTick items to their 1.21.1 5-arg callback and other items
                    // to 26.1.2 server-side Item#inventoryTick(ItemStack, ServerLevel, Entity, EquipmentSlot).
                    require(owner != null) { "Inventory callback virtual dispatch needs an owning mod id: $call" }
                    helperUsed = true
                    add(unit) {
                        val receiver = call.scope.map { it.clone() }.orElseGet { com.github.javaparser.ast.expr.ThisExpr() }
                        call.setName("invoke")
                        call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyInventoryTicks"))
                        call.arguments.addFirst(receiver)
                    }
                }
                else -> throw IllegalArgumentException("Inventory callback call has no source-bound legacy owner: $call")
            }
        }
        for (unit in units) for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != "inventoryTick") continue
            val resolved = reference.resolve()
            if (!itemOwner(resolved.declaringType())) continue
            require(resolved.qualifiedSignature in hooks) { "Inventory callback method reference has no source-bound legacy owner: $reference" }
            add(unit) { reference.setIdentifier(hookName) }
        }
        if (hooked) {
            for ((name, target) in listOf("LegacyInventoryTickMixin" to "net.minecraft.world.entity.player.Inventory",
                "LegacyEquipmentTickMixin" to "net.minecraft.world.entity.EntityEquipment")) {
                val path = target.replace('.', '/') + ".java"
                val sha = contract.getValue("targetSources").jsonObject.getValue(path).jsonPrimitive.content
                val source = resource("$name.java.template").replace("@HELPER@", "$pkg.LegacyInventoryTicks")
                    .replace("@FIRST_EQUIPMENT_SLOT@", contract.getValue("mainSlots").jsonPrimitive.content)
                    .replace("@LEGACY_SLOT_COUNT@", contract.getValue("legacySlots").jsonPrimitive.content)
                mixins.register(project, Neo2612GeneratedMixins.Mixin(name, source, target, path, sha, family = "legacy item inventory ticks"))
            }
        }
    }
    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()
    fun printed(unit: CompilationUnit, text: String): String = headers[unit].orEmpty()
        .sortedBy { type -> generateSequence(type.parentNode.orElse(null)) { it.parentNode.orElse(null) }.count() }
        .fold(text) { current, type -> Neo2612PrintedSource.classHeader(type, current) }
    fun generated(): Map<Path, String> = if (!helperUsed) emptyMap() else listOf("LegacyInventoryTick", "LegacyInventoryTicks").associate { name ->
        project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to resource("$name.java.template").replace("@PACKAGE@", pkg)
    }
    fun notes(): List<ReportNote> = if (!hooked) emptyList() else listOf(ReportNote("Item inventory ticks",
        "Source inventoryTick bodies retain both logical sides and global slots 0-40 at the Inventory#tick call position; the new EntityEquipment callback is skipped for these items, preventing duplicate equipment ticks. Source Item super calls remain evaluated no-ops."))
}
