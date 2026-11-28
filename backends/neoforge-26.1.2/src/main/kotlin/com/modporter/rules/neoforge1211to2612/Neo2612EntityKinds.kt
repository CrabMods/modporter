package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType

/**
 * Entity kind tests whose 1.21.1 class no longer names the same set of entities in 26.1.2. Each kind is the set of
 * vanilla classes whose instances a 1.21.1 `instanceof` accepts, mapped to the 26.1.2 classes that accept exactly
 * those entities (26.1.2 `EntityType` registrations and class hierarchy):
 *
 * - `vehicle.Boat` covered every boat, bamboo raft and chest variant (`ChestBoat extends Boat`, raft is a
 *   `Boat.Type`); 26.1.2 splits them into `Boat`, `Raft`, `ChestBoat`, `ChestRaft`, all `vehicle.boat.AbstractBoat`.
 * - `vehicle.ChestBoat` covered chest boats and the chest raft; 26.1.2 `vehicle.boat.AbstractChestBoat`.
 * - `animal.WaterAnimal` covered fish, squid, glow squid and dolphin; 26.1.2 moves squid and dolphin under
 *   `animal.AgeableWaterCreature`, so the test becomes `fish.WaterAnimal || AgeableWaterCreature` on an
 *   effect-free operand without a pattern binding.
 *
 * Only `instanceof` is migrated: a declaration, cast, creation, class literal or subclass of these names has no
 * single 26.1.2 counterpart and is left to the target compiler, which no longer knows the 1.21.1 names.
 */
internal object Neo2612EntityKinds {
    private val single = mapOf(
        "net.minecraft.world.entity.vehicle.Boat" to "net.minecraft.world.entity.vehicle.boat.AbstractBoat",
        "net.minecraft.world.entity.vehicle.ChestBoat" to "net.minecraft.world.entity.vehicle.boat.AbstractChestBoat")
    private val union = mapOf(
        "net.minecraft.world.entity.animal.WaterAnimal" to listOf(
            "net.minecraft.world.entity.animal.fish.WaterAnimal", "net.minecraft.world.entity.animal.AgeableWaterCreature"))
    val names: List<String> = (single.keys + union.keys).toList()
    private val parser = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration()
        .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21))

    fun plan(unit: CompilationUnit): List<Pair<Node, () -> Unit>> {
        val simple = names.map { it.substringAfterLast('.') }.toSet()
        val tests = unit.findAll(InstanceOfExpr::class.java).filter { it.type.asString().substringAfterLast('.') in simple }
        if (tests.isEmpty()) return emptyList()
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val migrated: MutableSet<ClassOrInterfaceType> = java.util.Collections.newSetFromMap(java.util.IdentityHashMap())
        val imports = linkedSetOf<String>()
        for (test in tests) {
            val type = test.type as? ClassOrInterfaceType ?: continue
            val resolved = runCatching { type.resolve() }.getOrNull()?.takeIf { it.isReferenceType } ?: continue
            val source = resolved.asReferenceType().qualifiedName
            val pattern = test.pattern.orElse(null)
            val target = single[source]
            val targets = union[source]
            if (target != null) {
                val simpleTarget = target.substringAfterLast('.')
                // The target simple name, imported, must not already denote another type in this unit (an import, a
                // declared type, or a same-package type the new single-type import would shadow).
                if (unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString.substringAfterLast('.') == simpleTarget && it.nameAsString != target } ||
                    unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).any { it.nameAsString == simpleTarget } ||
                    unit.imports.none { !it.isStatic && it.nameAsString == target } &&
                    unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simpleTarget && it.scope.isEmpty }) continue
                migrated += type
                pattern?.findAll(ClassOrInterfaceType::class.java)?.forEach { migrated += it }
                imports += target
                actions += test to {
                    // The lexical printer mishandles a replaced pattern test or a replaced type child: edit the type node in place.
                    if (type.scope.isPresent) type.removeScope()
                    type.setName(simpleTarget)
                }
            } else if (targets != null) {
                if (pattern != null || !effectFree(test.expression)) continue
                migrated += type
                val text = targets.joinToString(" || ", "(", ")") { "modporterOperand instanceof $it" }
                actions += test to {
                    val replacement = parser.parseExpression<Expression>(text).result.orElseThrow()
                    val operands = replacement.findAll(NameExpr::class.java).filter { it.nameAsString == "modporterOperand" }
                    val operand = test.expression
                    operands.forEachIndexed { index, name -> name.replace(if (index == 0) operand else operand.clone()) }
                    test.replace(replacement)
                }
            }
        }
        for (target in imports) if (unit.imports.none { !it.isStatic && it.nameAsString == target }) actions += unit to { unit.addImport(target) }
        // A source import whose every use was migrated would name a class the target no longer has.
        for (import in unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in names }) {
            val name = import.nameAsString.substringAfterLast('.')
            val remaining = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == name && it !in migrated && it.scope.isEmpty } ||
                unit.findAll(NameExpr::class.java).any { it.nameAsString == name }
            if (!remaining) actions += import to { import.remove() }
        }
        return actions
    }

    private fun effectFree(expression: Expression): Boolean = when (expression) {
        is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> effectFree(expression.scope)
        is EnclosedExpr -> effectFree(expression.inner)
        else -> false
    }
}
