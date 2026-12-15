package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import kotlinx.serialization.json.*
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * 1.21.1 tier queries on items: `x instanceof TieredItem`, a SwordItem/AxeItem/ShovelItem/HoeItem binding's getTier and
 * getTier of a source AxeItem/ShovelItem/HoeItem subclass (TieredItem 10-19). 26.1.2 has no TieredItem, its vanilla tools
 * are Items, AxeItem/ShovelItem/HoeItem with the material only in components, and project swords and diggers become
 * LegacyTieredItem subclasses. Queries go through the generated LegacyTieredItems: LegacyTieredItem#getTier, the material
 * captured where a project AxeItem/ShovelItem/HoeItem is constructed, the pinned table of the 30 1.21.1 vanilla
 * TieredItems (vanilla-1211-items.json), the 26.1.2 materials of the vanilla tools new in 26.1.2 (copper tools and spears,
 * vanilla-2612-tool-materials.json from 26.1.2 Items: platform data), and `null` (not tiered) for every other item. A
 * third-party item has no 1.21.1 identity the port can read; each query site gets a report note. Tier comparisons stay
 * exact only when no two in-scope materials are equal
 * by value (1.21.1 Tiers, SimpleTier and source tiers compare by reference; ToolMaterial is a record): Neo2612ToolMaterials
 * proves it.
 */
internal class Neo2612TieredQueries(private val project: Path, units: List<CompilationUnit>, private val helperPackage: String,
    private val sourceTypes: Set<String>, private val materials: Neo2612ToolMaterials) {
    private val helper get() = "$helperPackage.LegacyTieredItems"
    private val handledTypes = java.util.Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceType, Boolean>())
    private val notes = mutableListOf<com.modporter.core.pipeline.ReportNote>()

    fun notes(): List<com.modporter.core.pipeline.ReportNote> = notes.toList()

    private fun note(test: Node) {
        val type = test.findAncestor(ClassOrInterfaceDeclaration::class.java).flatMap { it.fullyQualifiedName }.orElse("?")
        val line = test.range.map { it.begin.line }.orElse(0)
        notes += com.modporter.core.pipeline.ReportNote("Platform semantics",
            "$type:$line `$test`: a 1.21.1 TieredItem query answers from LegacyTieredItems; an item of another mod (no 1.21.1 identity " +
                "the port can read) answers null (not tiered), and a vanilla item new in 26.1.2 (copper tools, spears) answers its 26.1.2 " +
                "ToolMaterial (vanilla-2612-tool-materials.json)")
    }

    /** Project-wide: whether any 1.21.1 tier query needs the runtime table, so every project axe/shovel/hoe captures its material. */
    val used: Boolean = units.any { unit -> unit.findAll(InstanceOfExpr::class.java).any { kind(it) != null } ||
        unit.findAll(MethodCallExpr::class.java).any { capturedGetTier(it) } }

    /** Project-wide: 1.21.1 tier values compared by equals, ==, or as hash keys. */
    private val comparisons: Boolean = units.any { unit ->
        unit.findAll(MethodCallExpr::class.java).any { call -> (call.nameAsString == "equals" && call.arguments.size == 1 &&
            (call.scope.map { tierTyped(it) }.orElse(false) || tierTyped(call.getArgument(0)))) ||
            (call.nameAsString == "equals" && call.arguments.size == 2 && call.scope.map { it.toString() == "Objects" || it.toString() == "java.util.Objects" }.orElse(false) &&
                call.arguments.any { tierTyped(it) }) } ||
            unit.findAll(BinaryExpr::class.java).any { it.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS) &&
                (tierTyped(it.left) || tierTyped(it.right)) } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { type -> type.nameAsString in setOf("Map", "HashMap", "Set", "HashSet", "IdentityHashMap") &&
                type.typeArguments.map { arguments -> arguments.any { it is ClassOrInterfaceType && it.nameAsString in setOf("Tier", "Tiers") } }.orElse(false) }
    }

    init { if (comparisons) materials.requireInjective() }

    fun handled(type: ClassOrInterfaceType) = type in handledTypes
    fun ownsPattern(test: InstanceOfExpr): Boolean = kind(test) != null

    private fun tierTyped(expression: Expression): Boolean = runCatching { expression.calculateResolvedType().describe() }.getOrNull() in setOf(TIER, TIERS)

    private fun qualified(type: ClassOrInterfaceType) = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()

    /** The LegacyTieredItems.Kind of a test that needs the table, or null. */
    private fun kind(test: InstanceOfExpr): String? {
        val type = (test.pattern.orElse(null) as? TypePatternExpr)?.type as? ClassOrInterfaceType ?: test.type as? ClassOrInterfaceType ?: return null
        val name = qualified(type) ?: return null
        val kind = KINDS[name] ?: return null
        if (kind == "TIERED" || kind == "PICKAXE" && test.pattern.isEmpty) return kind
        val binding = (test.pattern.orElse(null) as? TypePatternExpr)?.nameAsString ?: return null
        val scope = test.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        return kind.takeIf { scope.findAll(MethodCallExpr::class.java).any { call -> call.nameAsString == "getTier" && call.arguments.isEmpty() &&
            (call.scope.orElse(null) as? NameExpr)?.nameAsString == binding } }
    }

    /** `getTier()` on a source class below 1.21.1 AxeItem/ShovelItem/HoeItem, whose 26.1.2 class keeps no tier. */
    private fun capturedGetTier(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "getTier" || call.arguments.isNotEmpty()) return false
        if (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() != TIERED_ITEM) return false
        val receiver = call.scope.orElse(null)
        val ancestors = runCatching {
            if (receiver == null || receiver is ThisExpr || receiver is SuperExpr) call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().resolve().allAncestors
            else receiver.calculateResolvedType().asReferenceType().allAncestors
        }.getOrNull() ?: return false
        val names = ancestors.map { it.qualifiedName }
        return names.any { it in CAPTURED } && names.none { it == SWORD_ITEM || it == "net.minecraft.world.item.PickaxeItem" }
    }

    fun plan(unit: CompilationUnit, actions: MutableList<() -> Unit>) {
        for (test in unit.findAll(InstanceOfExpr::class.java)) {
            val kind = kind(test) ?: continue
            (test.type as? ClassOrInterfaceType)?.let { handledTypes += it }
            ((test.pattern.orElse(null) as? TypePatternExpr)?.type as? ClassOrInterfaceType)?.let { handledTypes += it }
            note(test)
            require(kind != "DIGGER") {
                "1.21.1 ${kind.lowercase()} tier test has no 26.1.2 class distinguishing it from other LegacyDiggerItem tools: $test"
            }
            val operand = test.expression
            require(runCatching { operand.calculateResolvedType().asReferenceType().let { type ->
                type.qualifiedName == ITEM || type.allAncestors.any { it.qualifiedName == ITEM } } }.getOrDefault(false)) {
                "1.21.1 tier test on a non-Item operand has no 26.1.2 table query: $test"
            }
            fun query(value: Expression) = MethodCallExpr(StaticJavaParser.parseExpression(helper), "tier")
                .addArgument(value).addArgument(StaticJavaParser.parseExpression("$helper.Kind.$kind"))
            val pattern = test.pattern.orElse(null)
            require(pattern == null || pattern is TypePatternExpr) { "Record pattern on a tier test has no 26.1.2 contract: $test" }
            val binding = (pattern as? TypePatternExpr)?.nameAsString
            if (binding == null) {
                actions += { test.replace(BinaryExpr(query(test.expression.clone()), NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS)) }
                continue
            }
            val method = test.findAncestor(MethodDeclaration::class.java).orElseThrow()
            require(method.findAll(TypePatternExpr::class.java).count { it.nameAsString == binding } == 1 &&
                method.findAll(VariableDeclarator::class.java).none { it.nameAsString == binding } &&
                method.findAll(Parameter::class.java).none { it.nameAsString == binding }) { "Tier test binding name is reused in its method: $test" }
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == binding }
            for (use in uses) {
                val call = use.parentNode.orElse(null) as? MethodCallExpr
                require(call != null && call.scope.orElse(null) === use && call.nameAsString == "getTier" && call.arguments.isEmpty()) {
                    "1.21.1 tier test binding is used beyond getTier, which the 26.1.2 table query cannot give: $use in ${use.parentNode.orElse(use)}"
                }
            }
            // The leading conjunct of an if or return condition: the operand is evaluated first in both versions, so its
            // table answer can be taken once before the statement.
            var condition: Node = test
            while (condition.parentNode.orElse(null).let { it is BinaryExpr && it.operator == BinaryExpr.Operator.AND && it.left === condition }) {
                condition = condition.parentNode.orElseThrow()
            }
            val statement = condition.parentNode.orElse(null)
            require((statement is IfStmt && statement.condition === condition || statement is ReturnStmt && statement.expression.orElse(null) === condition) &&
                (statement.parentNode.orElse(null) is BlockStmt)) {
                "1.21.1 tier test binding needs a leading if or return condition: $test"
            }
            val names = method.findAll(SimpleName::class.java).map { it.identifier }.toSet()
            var local = "modporterTier"
            var suffix = 0
            while (local in names || local in reserved) local = "modporterTier${++suffix}"
            reserved += local
            val name = local
            actions += {
                val declaration = StaticJavaParser.parseStatement("$MATERIAL $name = null;") as ExpressionStmt
                (declaration.expression as VariableDeclarationExpr).variables.single().setInitializer(query(test.expression.clone()))
                uses.forEach { use -> (use.parentNode.orElseThrow() as MethodCallExpr).replace(NameExpr(name)) }
                test.replace(BinaryExpr(NameExpr(name), NullLiteralExpr(), BinaryExpr.Operator.NOT_EQUALS))
                (statement!!.parentNode.orElseThrow() as BlockStmt).statements.addBefore(declaration, statement as com.github.javaparser.ast.stmt.Statement)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { capturedGetTier(it) }) {
            val receiver = call.scope.orElse(null)?.takeUnless { it is SuperExpr } ?: ThisExpr()
            require(receiver is ThisExpr || receiver is NameExpr || receiver is FieldAccessExpr) { "getTier receiver of a source axe, shovel or hoe is not a stable value: $call" }
            actions += { call.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "tierOf").addArgument(receiver.clone())) }
        }
    }

    private val reserved = mutableSetOf<String>()

    /** `LegacyTieredItems.capture(item, material)` for a constructed project axe, shovel or hoe. */
    fun capture(item: Expression, material: Expression): MethodCallExpr =
        MethodCallExpr(StaticJavaParser.parseExpression(helper), "capture").addArgument(item).addArgument(material)

    fun generated(requireTable: Boolean = false): Map<Path, String> {
        if (!used && !requireTable) return emptyMap()
        fun table(name: String) = Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name"))
            .bufferedReader().use { it.readText() }).jsonObject
        val legacy = table("vanilla-1211-items.json").getValue("tiered").jsonObject.entries.map { (id, value) ->
            val (type, tier) = value.jsonArray.map { it.jsonPrimitive.content }
            "table.put(Items.${id.uppercase()}, new Entry(Kind.${type.removeSuffix("Item").uppercase()}, ToolMaterial.$tier));"
        }
        // Vanilla tools new in 26.1.2: platform data (26.1.2 Items), no 1.21.1 answer existed.
        val current = table("vanilla-2612-tool-materials.json").getValue("tools").jsonObject.entries.map { (id, value) ->
            val (kind, tier) = value.jsonArray.map { it.jsonPrimitive.content }
            "table.put(Items.${id.uppercase()}, new Entry(Kind.$kind, ToolMaterial.$tier));"
        }
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyTieredItems.java.template")) { "Missing LegacyTieredItems template" }
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", helperPackage)
            .replace("@VANILLA_TOOLS@", (legacy + current).joinToString("\n            "))
        return mapOf(project.resolve("src/main/java/${helperPackage.replace('.', '/')}/LegacyTieredItems.java") to template)
    }

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val TIER = "net.minecraft.world.item.Tier"
        const val TIERS = "net.minecraft.world.item.Tiers"
        const val TIERED_ITEM = "net.minecraft.world.item.TieredItem"
        const val SWORD_ITEM = "net.minecraft.world.item.SwordItem"
        const val MATERIAL = "net.minecraft.world.item.ToolMaterial"
        val CAPTURED = setOf("net.minecraft.world.item.AxeItem", "net.minecraft.world.item.ShovelItem", "net.minecraft.world.item.HoeItem")
        val KINDS = mapOf(TIERED_ITEM to "TIERED", SWORD_ITEM to "SWORD", "net.minecraft.world.item.AxeItem" to "AXE",
            "net.minecraft.world.item.ShovelItem" to "SHOVEL", "net.minecraft.world.item.HoeItem" to "HOE",
            "net.minecraft.world.item.PickaxeItem" to "PICKAXE", "net.minecraft.world.item.DiggerItem" to "DIGGER")
    }
}
