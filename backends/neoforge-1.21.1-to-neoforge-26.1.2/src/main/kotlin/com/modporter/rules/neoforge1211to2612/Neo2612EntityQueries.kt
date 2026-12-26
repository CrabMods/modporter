package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path

/**
 * Removed water predicates and read-only iteration of the source's four humanoid armour slots.
 * The source SDK has exactly three concrete native getArmorSlots implementations: Mob (sha256
 * 0c2502c77a2c7bb9cee9d4d850c8a29b37c2a3b5baf98e0e67d1c481cbd7c4cf), ArmorStand
 * (42356b187a57b83dfae20465e8ed779781efb172b9e7127f10c574c1d311c156) and Player
 * (6cc29c40ef70b4cb7878456117548a156cbbbc4a51d30aaa351983f4ffc1dc5c). Each returns the live four-slot list.
 * Target EntityEquipment (0b03a36bd2e05cb237fff699399ac79c02a49240f2f7c4632471f6f3b6ba7267) stores these slots;
 * PlayerEquipment (c8c4af63439412ebf0872645b4da9f4fc2e0d1fe379ee59ba4da4ca68b391011) redirects MAINHAND only.
 */
internal class Neo2612EntityQueries(private val project: Path, private val units: List<CompilationUnit>,
    private val types: TypeSolver, private val mixins: Neo2612GeneratedMixins) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity" }
    private var water = false
    private var armor = false
    private val emptyArmorOverrides by lazy {
        val matches = mutableListOf<Triple<CompilationUnit, String, MethodDeclaration>>()
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val ownerFqn = type.fullyQualifiedName.orElse(null) ?: continue
            val resolvedType = runCatching { type.resolve() }.getOrNull() ?: continue
            if (resolvedType.allAncestors.none { it.qualifiedName == LIVING }) continue
            val method = type.getMethodsByName("getArmorSlots").singleOrNull() ?: continue
            if (!method.parameters.isEmpty() || !method.isPublic || method.isStatic || !method.isAnnotationPresent("Override")) continue
            val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: continue
            val resolved = runCatching { returned.resolve() }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName == "java.util.Collections" && resolved.name == "emptyList" && resolved.numberOfParams == 0) {
                matches += Triple(unit, ownerFqn, method)
            }
        }
        matches
    }
    private val equipmentMethod by lazy { "modporter\$${Neo2612Datagen().modId(project)}\$equipment" }
    private val rainMethod by lazy { "modporter\$${Neo2612Datagen().modId(project)}\$rain" }
    private val rainInvoker by lazy { mixins.register(project, Neo2612GeneratedMixins.Mixin(
        name = "LegacyEntityRainInvoker", target = ENTITY,
        targetSource = "net/minecraft/world/entity/Entity.java",
        targetSourceSha256 = "f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd",
        family = "source private rain predicate",
        source = """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;
            import net.minecraft.world.entity.Entity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Invoker;
            @Mixin(Entity.class)
            public interface LegacyEntityRainInvoker {
                @Invoker("isInRain") boolean $rainMethod();
            }
        """.trimIndent() + "\n"
    )) }
    private val armorAccessor by lazy { mixins.register(project, Neo2612GeneratedMixins.Mixin(
        name = "LegacyArmorSlotsAccessor", target = LIVING,
        targetSource = "net/minecraft/world/entity/LivingEntity.java",
        targetSourceSha256 = "5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357",
        family = "source four-slot armour iteration",
        source = """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;
            import net.minecraft.world.entity.EntityEquipment;
            import net.minecraft.world.entity.LivingEntity;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.gen.Accessor;
            @Mixin(LivingEntity.class)
            public interface LegacyArmorSlotsAccessor {
                @Accessor("equipment") EntityEquipment $equipmentMethod();
            }
        """.trimIndent() + "\n"
    )) }

    fun plan(unit: CompilationUnit, claimedCall: (MethodCallExpr) -> Boolean = { false }): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for ((targetUnit, _, method) in emptyArmorOverrides) {
            if (targetUnit === unit) {
                val annotation = method.annotations.single { it.nameAsString == "Override" }
                actions += { check(annotation.remove()) }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in QUERY_NAMES || call.arguments.isNotEmpty()) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            val owner = method.declaringType().qualifiedName
            val armorCall = call.nameAsString == "getArmorSlots" && owner in ARMOR_OWNERS &&
                method.returnType.erasure().describe() == "java.lang.Iterable"
            val waterCall = call.nameAsString != "getArmorSlots" && owner == ENTITY && method.returnType.describe() == "boolean"
            if (!armorCall && !waterCall) continue
            require(!method.isStatic) { "Entity query is not an instance method: $call" }
            refuseSourceOverrides(if (armorCall) setOf("getArmorSlots", "createEquipment") else setOf(call.nameAsString))
            if (claimedCall(call)) continue
            if (armorCall) {
                proveArmorIteration(unit, call)
                require(units.none { source -> source.findAll(MethodDeclaration::class.java).any { it.nameAsString == equipmentMethod } }) {
                    "Generated armour equipment accessor collides with a source method: $equipmentMethod"
                }
                armorAccessor
                armor = true
            } else {
                require(units.none { source -> source.findAll(MethodDeclaration::class.java).any { candidate ->
                    candidate.nameAsString == rainMethod || candidate.nameAsString == "isInRain" && candidate.parameters.isEmpty() &&
                        candidate.resolve().declaringType().let { declaration ->
                            declaration.packageName == "net.minecraft.world.entity" && declaration.allAncestors.any { it.qualifiedName == ENTITY }
                        }
                } }) { "Source rain declaration would collide with the target package-private rain method or generated invoker" }
                rainInvoker
                water = true
            }
            val receiver = call.scope.orElse(null) ?: run {
                val declaration = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve()
                require(declaration.qualifiedName == ENTITY || declaration.allAncestors.any { it.qualifiedName == ENTITY }) {
                    "Implicit outer entity query needs a qualified source receiver: $call"
                }
                require(generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                    .takeWhile { it !is ClassOrInterfaceDeclaration }.none { it is ObjectCreationExpr && it.anonymousClassBody.isPresent }) {
                    "Anonymous outer entity query needs a qualified source receiver: $call"
                }
                ThisExpr()
            }
            require(receiver !is SuperExpr) { "A super entity query needs its source default body: $call" }
            val receiverType = if (call.scope.isPresent) {
                runCatching { receiver.calculateResolvedType().erasure().describe() }.getOrNull()
            } else {
                runCatching { call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve().qualifiedName }.getOrNull()
            }
            val clientSubType = receiverType != null && receiverType.startsWith("net.minecraft.client.")
            val helper = if (armorCall) "$pkg.LegacyArmorSlots" else "$pkg.LegacyWaterQueries"
            actions += {
                call.setScope(StaticJavaParser.parseExpression(helper))
                if (clientSubType) {
                    val castTarget = when (receiver) {
                        is NameExpr, is FieldAccessExpr, is MethodCallExpr, is ThisExpr, is EnclosedExpr -> receiver
                        else -> EnclosedExpr(receiver)
                    }
                    call.addArgument(com.github.javaparser.ast.expr.CastExpr(StaticJavaParser.parseType("Object"), castTarget))
                } else {
                    call.addArgument(receiver)
                }
            }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier in QUERY_NAMES }) {
            val method = runCatching { reference.resolve() }.getOrNull() ?: continue
            require(method.declaringType().qualifiedName !in ARMOR_OWNERS + ENTITY) {
                "Removed entity-query references need captured source dispatch: $reference"
            }
        }
        return actions
    }

    private fun refuseSourceOverrides(names: Set<String>) {
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString !in names || method.parameters.isNotEmpty() || method.isStatic) continue
            val owner = runCatching { method.resolve().declaringType() }.getOrElse {
                throw IllegalArgumentException("Cannot bind possible entity query override: $method", it)
            }
            if (emptyArmorOverrides.any { it.second == owner.qualifiedName && it.third === method }) continue
            require(owner.qualifiedName != ENTITY && owner.allAncestors.none { it.qualifiedName == ENTITY }) {
                "A project entity overrides a transported query or target equipment factory: ${owner.qualifiedName}#${method.nameAsString}"
            }
        }
    }

    private fun local(name: NameExpr): VariableDeclarator? = runCatching {
        when (val declaration = name.resolve().toAst().orElse(null)) {
            is VariableDeclarator -> declaration
            is VariableDeclarationExpr -> declaration.variables.singleOrNull { it.nameAsString == name.nameAsString }
            else -> null
        }
    }.getOrNull()

    private fun proveArmorIteration(unit: CompilationUnit, call: MethodCallExpr) {
        val parent = call.parentNode.orElse(null)
        if (parent is ForEachStmt && parent.iterable === call) return
        if (parent is com.github.javaparser.ast.stmt.ReturnStmt && parent.expression.orElse(null) === call) {
            val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val returnErasure = enclosing?.let { runCatching { it.type.resolve().erasure().describe() }.getOrNull() }
            if (returnErasure == "java.lang.Iterable") return
        }
        val variable = parent as? VariableDeclarator
        require(variable != null && variable.initializer.orElse(null) === call && variable.parentNode.orElse(null) is VariableDeclarationExpr &&
            variable.type.resolve().erasure().describe() == "java.lang.Iterable") {
            "Armour-slot collection identity may not escape; consume it in a foreach or a read-only local Iterable: $call"
        }
        val uses = unit.findAll(NameExpr::class.java).filter { it.nameAsString == variable!!.nameAsString && local(it) === variable }
        require(uses.isNotEmpty() && uses.all { name -> (name.parentNode.orElse(null) as? ForEachStmt)?.iterable === name }) {
            "Armour-slot local may only be read by foreach; collection mutation, aliases and identity escape need a separate contract: $variable"
        }
    }

    fun generated(): Map<Path, String> {
        val result = linkedMapOf<Path, String>()
        fun add(name: String, extra: (String) -> String = { it }) {
            val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
            result[project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java")] = extra(source)
        }
        if (water) add("LegacyWaterQueries") { it.replace("@RAIN_ACCESSOR@", rainInvoker).replace("@RAIN_METHOD@", rainMethod) }
        if (armor) add("LegacyArmorSlots") { it.replace("@ACCESSOR@", armorAccessor)
            .replace("@EQUIPMENT_METHOD@", equipmentMethod).replace("@PROJECT_ARMOR_DISPATCH@",
                emptyArmorOverrides.joinToString("") { (_, ownerFqn, _) ->
                    "        if (entity instanceof $ownerFqn legacy) return legacy.getArmorSlots();\n"
                }) }
        return result
    }

    fun notes(): List<ReportNote> = buildList {
        if (water) add(ReportNote("Entity water queries", "Removed 1.21.1 predicates retain virtual water reads, the native rain predicate through a hash-bound invoker, and lazy bubble-column checks in source short-circuit order. " +
            "Entity.java source sha256 8e4d7b36eeea5de997d064ae7f9863d22b702eb650fd7eb22982ebdf76907839; target f03d8ba41fc253b97855aea7f39e058e003c76eabd22df41229d95f0c3b7e1cd."))
        if (armor) {
            val dispatch = if (emptyArmorOverrides.isEmpty()) "" else "Audited empty-armour overrides dispatch their own method. "
            add(ReportNote("Four-slot armour iteration", "Source foreach reads FEET, LEGS, CHEST, HEAD, including empty stacks, from the live target equipment store; BODY and SADDLE are excluded. " +
                "Each iterator reads each slot when next() runs and retains ItemStack identity. A hash-bound accessor avoids introducing virtual getItemBySlot callbacks. " +
                dispatch + "Unbound project query/factory overrides and collection identity, mutation or escape refuse; native mixin application remains a runtime gate."))
        }
    }

    companion object {
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val LIVING = "net.minecraft.world.entity.LivingEntity"
        private val ARMOR_OWNERS = setOf(LIVING, "net.minecraft.world.entity.Mob", "net.minecraft.world.entity.player.Player", "net.minecraft.world.entity.decoration.ArmorStand")
        private val QUERY_NAMES = setOf("isInWaterOrBubble", "isInWaterRainOrBubble", "getArmorSlots")
        val names = QUERY_NAMES.toList()
    }
}
