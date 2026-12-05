package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * 1.21.1 boats on 26.1.2 (part of the entity family, [Neo2612EntityRendering]).
 *
 * 26.1.2 split the 1.21.1 Boat (one entity type, a synched Boat.Type variant choosing the wood) into AbstractBoat and
 * one entity type per wood; ChestBoat became AbstractChestBoat. The api-types.json deltas rename Boat, ChestBoat and
 * Boat.Status to the 26.1.2 abstract classes (the boats a 1.21.1 test, cast or mixin covered) and Boat.Type to the
 * generated LegacyBoat.Type. This contract binds what a rename cannot:
 *
 * - a project class extending Boat or ChestBoat extends the generated LegacyBoat / LegacyChestBoat (a 26.1.2 Boat /
 *   ChestBoat keeping the 1.21.1 variant, drop item, raft rider height, name and "Type" key); its getDropItem override
 *   and calls become legacyDropItem (26.1.2 AbstractBoat#getDropItem is final and reads the drop supplier);
 * - Boat.Type in an expression is the generated LegacyBoat.Type; getVariant() of a boat that is not a project boat is
 *   LegacyBoat.variantOf (a vanilla 26.1.2 boat's wood is its entity type);
 * - BoatItem(chest, variant, properties) is BoatItem(LegacyBoatTypes.of(variant, chest), properties);
 * - a mixin of Boat.Type that appends variants through its own enum constructor invoker (the 1.21.1 addType shape) is
 *   read: its variants are generated into LegacyBoat.Type in its order, each with its own boat and chest boat entity
 *   type, renderer and a generated BoatSplitFix mixin for old saves, and the mixin itself no longer adds anything;
 * - accessor and shadow fields of a Boat mixin must be fields 26.1.2 AbstractBoat declares with the same type, and an
 *   injection point descriptor naming Boat must name an AbstractBoat method of the same descriptor.
 *
 * It fails closed on the rest: a 1.21.1 vanilla Boat/ChestBoat creation, a variant written on a boat that is not a
 * project boat, a drop item read from a vanilla boat, an injection into Boat/ChestBoat#getDropItem that could change the
 * drop item of a vanilla variant (26.1.2 reads the drop item of every boat, chest boats included, through the final
 * AbstractBoat#getDropItem and the pick result through the drop supplier alone; one that changes only the extended
 * variants' drop item moves to the legacy copy LegacyBoat/LegacyChestBoat#legacyDropItem), a ChestBoat accessor, an
 * invoker, and a BoatRenderer subclass that does not choose its own model and texture.
 */
internal class Neo2612LegacyBoats(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver,
                                  private val entityPkg: () -> String, private val modId: () -> String,
                                  private val mixins: Neo2612GeneratedMixins?) {
    companion object {
        const val BOAT = "net.minecraft.world.entity.vehicle.Boat"
        const val CHEST_BOAT = "net.minecraft.world.entity.vehicle.ChestBoat"
        const val BOAT_TYPE = "$BOAT.Type"
        const val BOAT_ITEM = "net.minecraft.world.item.BoatItem"
        const val BOAT_RENDERER = "net.minecraft.client.renderer.entity.BoatRenderer"
        private const val ABSTRACT_BOAT = "net.minecraft.world.entity.vehicle.boat.AbstractBoat"
        const val NOTES = "Legacy boats"
        /** 26.1.2 AbstractBoat fields (AbstractBoat.java:57-80) by name, with their simple types. */
        private val ABSTRACT_BOAT_FIELDS = mapOf("paddlePositions" to "float[]", "outOfControlTicks" to "float", "deltaRotation" to "float",
            "interpolation" to "InterpolationHandler", "inputLeft" to "boolean", "inputRight" to "boolean", "inputUp" to "boolean",
            "inputDown" to "boolean", "waterLevel" to "double", "landFriction" to "float", "status" to "Status", "oldStatus" to "Status",
            "lastYd" to "double", "isAboveBubbleColumn" to "boolean", "bubbleColumnDirectionIsDown" to "boolean", "bubbleMultiplier" to "float",
            "bubbleAngle" to "float", "bubbleAngleO" to "float")
        /** 26.1.2 AbstractBoat methods with the same JVM descriptor as their 1.21.1 Boat counterpart. */
        private val ABSTRACT_BOAT_METHODS = setOf("tick()V", "floatBoat()V", "controlBoat()V", "tickBubbleColumn()V", "getWaterLevelAbove()F",
            "getGroundFriction()F", "checkInWater()Z", "isUnderWater()Z", "getSinglePassengerXOffset()F", "getBubbleAngle(F)F",
            "getRowingTime(IF)F", "getPaddleState(I)Z", "getMaxPassengers()I")
        private val INJECTORS = setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant", "ModifyReturnValue",
            "ModifyExpressionValue", "WrapOperation", "WrapWithCondition", "WrapMethod")
        private const val SPLIT_FIX_SOURCE = "net/minecraft/util/datafix/fixes/BoatSplitFix.java"
        private const val SPLIT_FIX_SHA256 = "06726c8893a44adac458ea453c4787af9709fe325576bfc33739e67c053504bc"
        private val VANILLA_VARIANTS = setOf("oak", "spruce", "birch", "jungle", "acacia", "cherry", "dark_oak", "mangrove", "bamboo")
    }

    /** A variant the 1.21.1 Boat.Type extension added: its constant, planks (a qualified static field) and name. */
    class Variant(val constant: String, val planks: String, val name: String)

    val failures = IdentityHashMap<CompilationUnit, String>()
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val notes = mutableListOf<Pair<CompilationUnit, String>>()
    val extended = mutableListOf<Variant>()
    /** The legacy boat classes (LegacyBoat, LegacyChestBoat, LegacyBoatTypes) are generated. */
    var used = false

    private val mixinUnits = units.filter(Neo2612EntityRendering::isMixinUnit)

    /** A source injection into 1.21.1 Boat/ChestBoat#getDropItem, proven once the extended variants are known. */
    private class DropHandler(val unit: CompilationUnit, val declaration: ClassOrInterfaceDeclaration, val method: MethodDeclaration,
                              val target: String, val injector: String, val methods: List<String>)
    private val dropHandlers = mutableListOf<DropHandler>()
    /** Moved drop item handlers by generated legacy class (LegacyBoat, LegacyChestBoat): their unit and generated method. */
    private val movedHandlers = linkedMapOf<String, MutableList<Pair<CompilationUnit, String>>>()
    /** Source classes (outside mixins) whose 1.21.1 superclass chain reaches Boat: they extend LegacyBoat / LegacyChestBoat. */
    private val projectBoats: Set<String> = run {
        val classes = units.filterNot(Neo2612EntityRendering::isMixinUnit).flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
            .filter { !it.isInterface && it.extendedTypes.isNonEmpty }
        val found = linkedMapOf<String, String>()
        // Direct subclasses of Boat and ChestBoat, then source subclasses of those, by the simple name they extend.
        do {
            val before = found.size
            val names = setOf("Boat", "ChestBoat") + found.values
            for (declaration in classes) {
                val name = declaration.fullyQualifiedName.orElse(null) ?: continue
                val superclass = declaration.extendedTypes.first()
                if (name in found || superclass.nameAsString !in names) continue
                val base = qualified(superclass) ?: continue
                if (base == BOAT || base == CHEST_BOAT || base in found) found[name] = declaration.nameAsString
            }
        } while (found.size != before)
        found.keys
    }

    init {
        for (unit in units) {
            val text = unit.toString()
            if (!text.contains("Boat")) continue
            try {
                if (unit in mixinUnits) bindMixin(unit)
                bindSource(unit)
            } catch (failure: IllegalArgumentException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
        for (handler in dropHandlers) {
            try {
                bindDropHandler(handler)
            } catch (failure: IllegalArgumentException) {
                failures.putIfAbsent(handler.unit, failure.message ?: failure.toString())
            }
        }
        for ((generated, handlers) in movedHandlers) {
            val registry = mixins
            if (registry == null) {
                handlers.forEach { failures.putIfAbsent(it.first, "Moving a 1.21.1 getDropItem injection needs the generated mixins") }
                continue
            }
            registry.register(project, dropItemMixin(generated, handlers.map { it.second }))
        }
        if (extended.isNotEmpty()) {
            used = true
            val registry = mixins
            if (registry == null) {
                failures.putIfAbsent(units.first(), "The 1.21.1 Boat.Type extension needs the generated BoatSplitFix mixin for old saves")
            } else {
                registry.register(project, Neo2612GeneratedMixins.Mixin("LegacyBoatSplitFix", splitFixMixin(), "net.minecraft.util.datafix.fixes.BoatSplitFix",
                    SPLIT_FIX_SOURCE, SPLIT_FIX_SHA256, Neo2612GeneratedMixins.Side.COMMON, family = "legacy boats"))
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> = notes.map { (unit, text) -> ReportNote(NOTES, fileOf(unit) + text) }

    /** Placeholder values of the LegacyBoat and LegacyBoatTypes templates. */
    fun fill(template: String): String = template
        .replace("@EXTENDED_TYPES@", extended.joinToString("") { ",\n        ${it.constant}(${it.planks}, \"${it.name}\")" })
        .replace("@EXTENSION_NOTE@", if (extended.isEmpty()) "" else
            ", then the constants this project's 1.21.1 Boat.Type extension appended (${extended.joinToString { it.constant }})")
        .replace("@EXTENDED_LIST@", extended.joinToString { "LegacyBoat.Type.${it.constant}" })

    /**
     * 26.1.2 #minecraft:boat (EntityTypeTagsProvider: every non-chest wood boat and the bamboo raft) names the boats that
     * 1.21.1 data named as the minecraft:boat entity type; an extended variant's boat was that type, so its own boat type
     * joins the tag (its chest boat was minecraft:chest_boat, as the vanilla chest boats outside the tag).
     */
    fun generatedData(): Map<Path, String> = if (extended.isEmpty()) emptyMap() else mapOf(
        project.resolve("src/main/resources/data/minecraft/tags/entity_type/boat.json") to
            "{\n  \"replace\": false,\n  \"values\": [\n" + extended.joinToString(",\n") { "    \"${modId()}:${it.name}_boat\"" } + "\n  ]\n}\n")

    /**
     * 1.21.1 Boat#getDropItem / ChestBoat#getDropItem (the ChestBoat override hid the Boat one) answered the destroy drop and
     * the pick result; their legacy copies are LegacyBoat / LegacyChestBoat#legacyDropItem, which the 26.1.2 drop supplier of a
     * legacy boat calls on both paths. A RETURN injection whose every statement is `if (getVariant() == <extended variant>)
     * cir.setReturnValue(<static expression>)` changes only boats of this project's extended variants, which are legacy boats:
     * it moves to a generated mixin of the legacy copy. Any other handler would reach vanilla variants and fails closed.
     */
    private fun bindDropHandler(handler: DropHandler) {
        val method = handler.method
        val where = "${handler.declaration.nameAsString}.${method.nameAsString}"
        fun fail(reason: String): Nothing = throw IllegalArgumentException("@${handler.injector} into 1.21.1 ${handler.target.substringAfterLast('.')}" +
            "#getDropItem has no exact 26.1.2 target ($reason): 26.1.2 reads the drop item of every boat, chest boats included, through the " +
            "final AbstractBoat#getDropItem and the pick result through the drop supplier alone; only a handler that changes the drop item of " +
            "this project's extended variants alone moves to their legacy boats: $where")
        if (handler.injector != "Inject" || handler.methods.any { it != "getDropItem" && it != "getDropItem()Lnet/minecraft/world/item/Item;" }) {
            fail("not an @Inject of getDropItem alone")
        }
        val annotation = method.getAnnotationByName("Inject").orElseThrow()
        val ats = annotation.findAll(AnnotationExpr::class.java).filter { it.nameAsString == "At" }
        val at = ats.singleOrNull() ?: fail("not one injection point")
        val atValue = annotationValue(at) ?: (at as? NormalAnnotationExpr)?.pairs?.singleOrNull()?.takeIf { it.nameAsString == "value" }
            ?.let { (it.value as? StringLiteralExpr)?.asString() }
        if (atValue != "RETURN") fail("not at RETURN")
        if (annotation.findAll(MemberValuePair::class.java).none { it.nameAsString == "cancellable" && it.value.toString() == "true" }) fail("not cancellable")
        if (method.isStatic || method.parameters.size != 1 || method.getParameter(0).type.toString().replace(" ", "") != "CallbackInfoReturnable<Item>") {
            fail("not a (CallbackInfoReturnable<Item>) handler")
        }
        val info = method.getParameter(0).nameAsString
        val variants = extended.associateBy { it.name }
        fun variant(expression: Expression): Variant? {
            val call = when (expression) {
                is MethodCallExpr -> expression
                is NameExpr -> handler.declaration.getFieldByName(expression.nameAsString).orElse(null)
                    ?.takeIf { it.isStatic && it.isFinal && it.variables.size == 1 }?.getVariable(0)?.initializer?.orElse(null) as? MethodCallExpr
                else -> null
            } ?: return null
            val scope = call.scope.orElse(null)?.toString()
            if (call.nameAsString != "byName" || scope != "Boat.Type" && scope != BOAT_TYPE || call.arguments.size != 1) return null
            return (call.getArgument(0) as? StringLiteralExpr)?.asString()?.let(variants::get)
        }
        fun variantRead(expression: Expression) = expression is MethodCallExpr && expression.nameAsString == "getVariant" &&
            expression.arguments.isEmpty() && expression.scope.map { it is ThisExpr }.orElse(true)
        val cases = method.body.orElseThrow().statements.map { statement ->
            val test = statement as? com.github.javaparser.ast.stmt.IfStmt ?: fail("a statement is not a variant test")
            if (test.elseStmt.isPresent) fail("a variant test has an else branch")
            val condition = test.condition as? BinaryExpr ?: fail("a test is not a variant comparison")
            if (condition.operator != BinaryExpr.Operator.EQUALS) fail("a test is not a variant equality")
            val variant = when {
                variantRead(condition.left) -> variant(condition.right)
                variantRead(condition.right) -> variant(condition.left)
                else -> null
            } ?: fail("a test does not compare this boat's variant with an extended variant")
            val then = (test.thenStmt as? com.github.javaparser.ast.stmt.BlockStmt)?.statements?.singleOrNull() ?: test.thenStmt
            val set = ((then as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr)
                ?.takeIf { it.nameAsString == "setReturnValue" && it.arguments.size == 1 && it.scope.map { scope -> scope.toString() == info }.orElse(false) }
                ?: fail("a variant test does not only set the return value")
            variant to staticText(set.getArgument(0)) { fail("the returned item is not a static expression") }
        }
        if (cases.isEmpty()) fail("no variant test")
        val generated = if (handler.target == BOAT) "LegacyBoat" else "LegacyChestBoat"
        val name = "modporter\$${handler.declaration.nameAsString}\$${method.nameAsString}"
        val text = buildString {
            append("    @Inject(method = \"legacyDropItem\", at = @At(\"RETURN\"), cancellable = true)\n")
            append("    private void $name(CallbackInfoReturnable<Item> cir) {\n")
            append("        LegacyBoat.Type variant = (($generated) (Object) this).getVariant();\n")
            for ((variant, item) in cases) append("        if (variant == LegacyBoat.Type.${variant.constant}) {\n            cir.setReturnValue($item);\n        }\n")
            append("    }\n")
        }
        movedHandlers.getOrPut(generated) { mutableListOf() } += handler.unit to text
        notes += handler.unit to ":${method.begin.map { it.line }.orElse(0)}: `$where` changes the drop item of the extended variants " +
            "${cases.joinToString { "`${it.first.name}`" }} only; it moves to the generated mixin of `$generated#legacyDropItem`, the 1.21.1 " +
            "${handler.target.substringAfterLast('.')}#getDropItem of their boats, which their destroy drop and pick result both read"
        add(handler.unit) { method.remove() }
    }

    /** The source text of an expression whose names are all types (static fields and calls), with the types qualified. */
    private fun staticText(expression: Expression, fail: () -> Nothing): String {
        if (expression.findAll(ThisExpr::class.java).isNotEmpty() || expression.findAll(SuperExpr::class.java).isNotEmpty()) fail()
        val copy = expression.clone()
        val names = expression.findAll(NameExpr::class.java).zip(copy.findAll(NameExpr::class.java))
        for ((original, cloned) in names) {
            val context = com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(original, types)
            if (context.solveSymbol(original.nameAsString).isSolved) fail()
            val type = context.solveType(original.nameAsString)
            if (!type.isSolved) fail()
            cloned.replace(StaticJavaParser.parseExpression(type.correspondingDeclaration.qualifiedName))
        }
        return copy.toString()
    }

    private fun dropItemMixin(generated: String, handlers: List<String>): Neo2612GeneratedMixins.Mixin {
        val template = "/rules/neoforge1211to2612/$generated.java.template"
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(requireNotNull(javaClass.getResourceAsStream(template)).use { it.readBytes() })
            .joinToString("") { "%02x".format(it) }
        val owner = if (generated == "LegacyBoat") "Boat" else "ChestBoat"
        val source = "// SPDX-License-Identifier: Apache-2.0\npackage @PACKAGE@;\n\n" +
            "import ${entityPkg()}.LegacyBoat;\n" + (if (generated == "LegacyBoat") "" else "import ${entityPkg()}.$generated;\n") +
            "import net.minecraft.world.item.Item;\nimport org.spongepowered.asm.mixin.Mixin;\nimport org.spongepowered.asm.mixin.injection.At;\n" +
            "import org.spongepowered.asm.mixin.injection.Inject;\nimport org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;\n\n" +
            "/**\n * This project's 1.21.1 injections into $owner#getDropItem on its legacy copy {@code $generated#legacyDropItem}: each\n" +
            " * changes the drop item of this project's extended Boat.Type variants only, whose boats are legacy boats; their destroy\n" +
            " * drop and pick result both read it.\n */\n" +
            "@Mixin($generated.class)\npublic abstract class ${generated}DropItems {\n" + handlers.joinToString("\n") + "}\n"
        return Neo2612GeneratedMixins.Mixin("${generated}DropItems", source, "${entityPkg()}.$generated", template, digest,
            Neo2612GeneratedMixins.Side.COMMON, family = "legacy boats")
    }

    private fun splitFixMixin(): String {
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBoatSplitFix.java.template"))
            .bufferedReader().use { it.readText() }
        fun cases(suffix: String) = extended.joinToString("") { "            case \"${it.name}\" -> result.setReturnValue(\"${modId()}:${it.name}$suffix\");\n" }
        return template.replace("@NORMAL_CASES@", cases("_boat")).replace("@CHEST_CASES@", cases("_chest_boat"))
    }

    private fun add(unit: CompilationUnit, action: () -> Unit) {
        actions.getOrPut(unit) { mutableListOf() } += action
    }

    private fun qualified(type: ClassOrInterfaceType): String? =
        runCatching { type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull()

    private fun mixinTarget(declaration: ClassOrInterfaceDeclaration): String? {
        val annotation = declaration.annotations.firstOrNull { it.nameAsString == "Mixin" || it.nameAsString == "org.spongepowered.asm.mixin.Mixin" }
            ?: return null
        return annotation.findAll(ClassExpr::class.java).mapNotNull { literal -> (literal.type as? ClassOrInterfaceType)?.let(::qualified) }
            .firstOrNull { it == BOAT || it == CHEST_BOAT || it == BOAT_TYPE }
    }

    private fun annotationValue(annotation: AnnotationExpr): String? = when (annotation) {
        is SingleMemberAnnotationExpr -> (annotation.memberValue as? StringLiteralExpr)?.asString()
        is NormalAnnotationExpr -> annotation.pairs.firstOrNull { it.nameAsString == "value" }?.value?.let { it as? StringLiteralExpr }?.asString()
        else -> null
    }

    private fun simpleType(text: String) = text.replace(Regex("\\b[a-z][\\w]*\\."), "").replace(Regex("^(?:Abstract)?Boat\\.Status$"), "Status")

    /** Mixins of 1.21.1 Boat, ChestBoat and Boat.Type. */
    private fun bindMixin(unit: CompilationUnit) {
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val target = mixinTarget(declaration) ?: continue
            if (target == BOAT_TYPE) {
                bindTypeExtension(unit, declaration)
                continue
            }
            for (method in declaration.methods) {
                for (annotation in method.annotations) {
                    val name = annotation.nameAsString.substringAfterLast('.')
                    if (name in INJECTORS) {
                        val methods = annotation.findAll(MemberValuePair::class.java).filter { it.nameAsString == "method" }
                            .flatMap { it.value.findAll(StringLiteralExpr::class.java) }.map { it.asString() }
                        // Proven after every unit is read: the extended variants come from the Boat.Type extension mixin.
                        if (methods.any { it.substringBefore('(') == "getDropItem" }) dropHandlers += DropHandler(unit, declaration, method, target, name, methods)
                    }
                    if (name == "Invoker") throw IllegalArgumentException("@Invoker on 1.21.1 ${target.substringAfterLast('.')} has no proven 26.1.2 counterpart: " +
                        "${declaration.nameAsString}.${method.nameAsString}")
                    if (name == "Accessor") {
                        require(target == BOAT) { "@Accessor on 1.21.1 ChestBoat has no proven 26.1.2 AbstractChestBoat field: ${declaration.nameAsString}.${method.nameAsString}" }
                        val field = annotationValue(annotation)
                            ?: throw IllegalArgumentException("@Accessor without an explicit field name: ${declaration.nameAsString}.${method.nameAsString}")
                        val type = if (method.parameters.isEmpty()) method.type.toString() else method.getParameter(0).type.toString()
                        require(ABSTRACT_BOAT_FIELDS[field] == simpleType(type)) {
                            "@Accessor(\"$field\") of 1.21.1 Boat is not a 26.1.2 AbstractBoat field of type ${simpleType(type)} (AbstractBoat.java:57-80): " +
                                "${declaration.nameAsString}.${method.nameAsString}"
                        }
                    }
                }
            }
            // A mixin class extending 1.21.1 Boat (to reach its members) declares a constructor that Mixin never runs; the 26.1.2
            // AbstractBoat constructor also takes the drop item supplier.
            val superclass = declaration.extendedTypes.firstOrNull()?.let(::qualified)
            if (superclass == BOAT || superclass == CHEST_BOAT) {
                for (invocation in declaration.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                    if (invocation.isThis) continue
                    require(invocation.arguments.size == 2) { "1.21.1 ${superclass.substringAfterLast('.')}(Level, x, y, z) has no 26.1.2 counterpart: $invocation" }
                    add(unit) {
                        invocation.addArgument(StaticJavaParser.parseExpression("() -> { throw new IllegalStateException(\"A mixin constructor never runs\"); }"))
                    }
                }
            }
            for (field in declaration.fields) {
                if (!field.isAnnotationPresent("Shadow")) continue
                for (variable in field.variables) require(ABSTRACT_BOAT_FIELDS[variable.nameAsString] == simpleType(variable.type.toString()) && target == BOAT) {
                    "@Shadow field ${variable.nameAsString} of 1.21.1 ${target.substringAfterLast('.')} is not a 26.1.2 AbstractBoat field of the same type: ${declaration.nameAsString}"
                }
            }
            // A shadow of the 1.21.1 variant getter: the variant of this boat is LegacyBoat.variantOf.
            for (method in declaration.methods.filter { it.isAnnotationPresent("Shadow") }) {
                require(method.nameAsString == "getVariant" && method.parameters.isEmpty()) {
                    "@Shadow method ${method.nameAsString} of 1.21.1 ${target.substringAfterLast('.')} has no proven 26.1.2 counterpart: ${declaration.nameAsString}"
                }
                used = true
                add(unit) { method.remove() }
            }
            for (literal in declaration.findAll(StringLiteralExpr::class.java)) {
                val value = literal.asString()
                require(!value.contains("net/minecraft/world/entity/vehicle/ChestBoat;")) {
                    "Injection point descriptor naming 1.21.1 ChestBoat has no proven 26.1.2 target: \"$value\""
                }
                val owner = "Lnet/minecraft/world/entity/vehicle/Boat;"
                if (!value.contains(owner)) continue
                require(value.startsWith(owner) && value.removePrefix(owner) in ABSTRACT_BOAT_METHODS) {
                    "Injection point descriptor naming 1.21.1 Boat is not a 26.1.2 AbstractBoat method of the same descriptor: \"$value\""
                }
                val replacement = "Lnet/minecraft/world/entity/vehicle/boat/AbstractBoat;" + value.removePrefix(owner)
                // The lexical printer does not observe a literal changed in place inside an annotation: replace the node.
                add(unit) { literal.replace(StringLiteralExpr(replacement)) }
            }
        }
    }

    /**
     * The 1.21.1 enum extension shape (fireproofboats): @Shadow $VALUES/CODEC/BY_ID, a static @Invoker("<init>") of the
     * Boat.Type(Block, String) constructor, a static method that creates a constant with the last ordinal + 1 and appends
     * it to $VALUES, and static final fields initialised by that method with literal names and a static planks field.
     */
    private fun bindTypeExtension(unit: CompilationUnit, declaration: ClassOrInterfaceDeclaration) {
        fun fail(reason: String): Nothing = throw IllegalArgumentException("Mixin ${declaration.nameAsString} of 1.21.1 Boat.Type is not the " +
            "proven enum extension shape (shadowed \$VALUES, an <init> invoker and an appending factory): $reason")
        val invoker = declaration.methods.singleOrNull { method ->
            method.getAnnotationByName("Invoker").map { annotationValue(it) == "<init>" }.orElse(false)
        } ?: fail("no single @Invoker(\"<init>\")")
        if (!invoker.isStatic || invoker.parameters.map { it.type.toString() } != listOf("String", "int", "Block", "String")) {
            fail("the invoker is not Type(String, int, Block, String)")
        }
        val factories = declaration.methods.filter { it !== invoker }
        val factory = factories.singleOrNull() ?: fail("not one factory method")
        if (!factory.isStatic || factory.parameters.map { it.type.toString() } != listOf("String", "Block", "String")) fail("the factory is not (String, Block, String)")
        val body = factory.body.orElseThrow { IllegalArgumentException("factory without body") }
        val created = body.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == invoker.nameAsString } ?: fail("the factory does not invoke <init> once")
        val parameters = factory.parameters.map { it.nameAsString }
        if (created.arguments.size != 4 || created.getArgument(0).toString() != parameters[0] || created.getArgument(2).toString() != parameters[1] ||
            created.getArgument(3).toString() != parameters[2] || !created.getArgument(1).toString().replace(" ", "").endsWith(".size()-1).ordinal()+1")) {
            fail("the constant is not created as (name, last ordinal + 1, planks, name)")
        }
        if (body.findAll(AssignExpr::class.java).none { it.target.toString().substringAfterLast('.') == "\$VALUES" }) fail("the factory does not replace \$VALUES")
        val shadows = declaration.fields.filter { it.isAnnotationPresent("Shadow") }.flatMap { it.variables }.map { it.nameAsString }.toSet()
        if ("\$VALUES" !in shadows || !shadows.all { it in setOf("\$VALUES", "CODEC", "BY_ID") }) fail("shadows $shadows")
        if (declaration.members.any { it !is FieldDeclaration && it !is MethodDeclaration }) fail("it declares other members")
        val constants = declaration.fields.filter { !it.isAnnotationPresent("Shadow") }
        for (field in constants) {
            if (!field.isStatic || !field.isFinal) fail("${field.variables.first().nameAsString} is not a static final constant")
            for (variable in field.variables) {
                val call = variable.initializer.orElse(null) as? MethodCallExpr ?: fail("${variable.nameAsString} is not created by the factory")
                if (call.nameAsString != factory.nameAsString || call.arguments.size != 3 || call.scope.map { it.toString() != declaration.nameAsString }.orElse(false)) {
                    fail("${variable.nameAsString} is not created by the factory")
                }
                val constant = (call.getArgument(0) as? StringLiteralExpr)?.asString() ?: fail("${variable.nameAsString} has no literal constant name")
                val name = (call.getArgument(2) as? StringLiteralExpr)?.asString() ?: fail("${variable.nameAsString} has no literal variant name")
                val planks = call.getArgument(1) as? FieldAccessExpr ?: fail("${variable.nameAsString} planks are not a static field")
                val owner = runCatching { Neo2612Resolution.field(planks, types) }.getOrNull()?.takeIf { it.isField && it.asField().isStatic }
                    ?.asField()?.declaringType()?.qualifiedName ?: fail("${variable.nameAsString} planks $planks are not a static field")
                require(Regex("[A-Z][A-Z0-9_]*").matches(constant) && Regex("[a-z0-9_]+").matches(name) && name !in VANILLA_VARIANTS &&
                    extended.none { it.constant == constant || it.name == name }) {
                    "Boat.Type extension constant $constant (\"$name\") is no new variant of a literal snake case name"
                }
                extended += Variant(constant, "$owner.${planks.nameAsString}", name)
            }
        }
        if (extended.isEmpty()) fail("it adds no variant")
        notes += unit to ": the 1.21.1 Boat.Type extension ${extended.joinToString { "`${it.name}`" }} is generated into `LegacyBoat.Type`; each variant " +
            "is its own entity type (`${modId()}:<variant>_boat`, `${modId()}:<variant>_chest_boat`) as 26.1.2 splits the vanilla woods, old saves " +
            "map to them (generated BoatSplitFix mixin), and this mixin no longer adds anything"
        notes += unit to ": the boat and chest boat models of the extended variants ${extended.joinToString { "`${it.name}`" }} are baked from the " +
            "1.21.1 definitions (`BoatModel.createBodyModel`, `ChestBoatModel.createBodyModel`) by `LegacyBoatRenderer`, as 1.21.1 registered them for " +
            "every variant; a third-party `EntityRenderersEvent.RegisterLayerDefinitions` override of `minecraft:boat/<variant>` or " +
            "`minecraft:chest_boat/<variant>` does not apply to them"
        // The generated LegacyBoat.Type declares the variants; the mixin keeps its configuration entry and adds nothing.
        add(unit) { declaration.members.toList().forEach { it.remove() } }
    }

    private fun receiverIsProjectBoat(call: MethodCallExpr): Boolean {
        val scope = call.scope.orElse(null)
        if (scope == null || scope is ThisExpr || scope is SuperExpr) {
            val owner = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null)
            return owner in projectBoats
        }
        val type = runCatching { Neo2612Resolution.type(scope, types) }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
        return type.qualifiedName in projectBoats
    }

    private fun insideBoatMixin(node: com.github.javaparser.ast.Node): Boolean =
        node.findAncestor(ClassOrInterfaceDeclaration::class.java).map { mixinTarget(it) == BOAT || mixinTarget(it) == CHEST_BOAT }.orElse(false)

    private fun bindSource(unit: CompilationUnit) {
        val mixin = unit in mixinUnits
        val entity = entityPkg()
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (declaration.isInterface) continue
            val superclass = declaration.extendedTypes.firstOrNull() ?: continue
            val base = qualified(superclass)
            if (base == BOAT_RENDERER) {
                require(declaration.methods.any { it.nameAsString == "getModelWithLocation" && it.parameters.size == 1 }) {
                    "BoatRenderer subclass ${declaration.nameAsString} keeps the 1.21.1 variant model lookup, which the legacy boat renderer has only for " +
                        "this project's Boat.Type extension; it must choose its own model and texture (getModelWithLocation)"
                }
            }
            val isProjectBoat = declaration.fullyQualifiedName.orElse(null) in projectBoats && !mixin
            if (isProjectBoat && base != BOAT && base != CHEST_BOAT) {
                for (method in declaration.methods) {
                    if (method.nameAsString == "getDropItem" && method.parameters.isEmpty()) add(unit) { method.setName("legacyDropItem") }
                }
            }
            if (!mixin && isContainerEntityOrVehicle(declaration)) {
                migrateContainerAndVehicle(unit, declaration)
            }
            if (base != BOAT && base != CHEST_BOAT || mixin) continue
            used = true
            val legacy = if (base == BOAT) "LegacyBoat" else "LegacyChestBoat"
            add(unit) { declaration.extendedTypes.first().replace(StaticJavaParser.parseClassOrInterfaceType("$entity.$legacy")) }
            for (method in declaration.methods) {
                if (method.nameAsString == "getDropItem" && method.parameters.isEmpty()) add(unit) { method.setName("legacyDropItem") }
            }
            for (invocation in declaration.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                require(invocation.isThis || invocation.arguments.size == 2) {
                    "1.21.1 ${base.substringAfterLast('.')}(Level, x, y, z) created a minecraft:boat; 26.1.2 has one entity type per wood: $invocation"
                }
            }
            notes += unit to ":${declaration.begin.map { it.line }.orElse(0)}: `${declaration.nameAsString}` extends the generated `$legacy`, a 26.1.2 " +
                "${base.substringAfterLast('.')} with the 1.21.1 variant, drop item and \"Type\" key; as for vanilla 26.1.2 boats, a fall no longer " +
                "breaks it into planks and sticks unless its own code does, and its pick result is its drop item"
        }
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            when (qualified(creation.type)) {
                BOAT, CHEST_BOAT -> require(creation.anonymousClassBody.isPresent) {
                    "A 1.21.1 vanilla ${creation.type.nameAsString} created a minecraft:boat or minecraft:chest_boat of a variant; 26.1.2 creates one entity type per wood: $creation"
                }
                BOAT_ITEM -> {
                    if (creation.arguments.size != 3) continue
                    val chest = creation.getArgument(0)
                    require(chest is BooleanLiteralExpr || chest is NameExpr || chest is FieldAccessExpr && chest.scope is ThisExpr) {
                        "BoatItem(chest, variant, properties) reorders its chest argument, which must be free of evaluation effects: $creation"
                    }
                    used = true
                    add(unit) {
                        val variant = creation.getArgument(1)
                        val properties = creation.getArgument(2)
                        val type = MethodCallExpr(StaticJavaParser.parseExpression("$entity.LegacyBoatTypes"), "of")
                        val replacement = ObjectCreationExpr(null, StaticJavaParser.parseClassOrInterfaceType(creation.type.toString()), NodeList())
                        // Replace first, then move the source arguments in, so later contracts still reach their nodes.
                        creation.replace(replacement)
                        replacement.addArgument(type)
                        replacement.addArgument(properties)
                        type.addArgument(variant)
                        type.addArgument(chest)
                    }
                }
            }
        }
        for (access in unit.findAll(FieldAccessExpr::class.java)) {
            if (access.nameAsString != "Type" || access.scope !is NameExpr || (access.scope as NameExpr).nameAsString != "Boat") continue
            val scope = access.scope as NameExpr
            val resolved = runCatching { com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory.getContext(scope, types).solveType("Boat") }.getOrNull()
            if (resolved == null || !resolved.isSolved || resolved.correspondingDeclaration.qualifiedName != BOAT) continue
            used = true
            add(unit) { access.replace(StaticJavaParser.parseExpression("$entity.LegacyBoat.Type")) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in setOf("getVariant", "setVariant", "getDropItem")) continue
            val shadowed = mixin && call.nameAsString == "getVariant" && call.arguments.isEmpty() && insideBoatMixin(call) &&
                call.scope.map { it is ThisExpr }.orElse(true)
            val owner = if (shadowed) BOAT else runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull() ?: continue
            if (owner != BOAT && owner != CHEST_BOAT && owner !in projectBoats) continue
            when (call.nameAsString) {
                "getDropItem" -> {
                    if (call.arguments.isNonEmpty) continue
                    require(receiverIsProjectBoat(call) && !mixin) {
                        "1.21.1 Boat#getDropItem of a boat that is not a project boat is the 26.1.2 protected final AbstractBoat#getDropItem: $call"
                    }
                    add(unit) { call.setName("legacyDropItem") }
                }
                "setVariant" -> require(receiverIsProjectBoat(call) && !mixin) {
                    "A 26.1.2 vanilla boat has no variant to set (its wood is its entity type): $call"
                }
                "getVariant" -> {
                    if (call.arguments.isNonEmpty || receiverIsProjectBoat(call) && !mixin) continue
                    used = true
                    val scope = call.scope.orElse(null)
                    val self = scope == null || scope is ThisExpr
                    require(!self || mixin) { "getVariant() of this boat outside a project boat: $call" }
                    notes += unit to ":${call.begin.map { it.line }.orElse(0)}: `$call` is `LegacyBoat.variantOf`, the wood a 26.1.2 vanilla boat's entity " +
                        "type names; a boat of no 1.21.1 variant (the 26.1.2 pale oak boat, another mod's boat) answers `OAK`"
                    add(unit) {
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$entity.LegacyBoat"), "variantOf")
                        call.replace(replacement)
                        replacement.addArgument(if (self) StaticJavaParser.parseExpression("($ABSTRACT_BOAT) (Object) this") else scope)
                    }
                }
            }
        }
    }

    private fun isContainerEntityOrVehicle(declaration: ClassOrInterfaceDeclaration): Boolean =
        runCatching {
            val resolved = declaration.resolve()
            resolved.allAncestors.any {
                it.qualifiedName == "net.minecraft.world.entity.vehicle.ContainerEntity" ||
                    it.qualifiedName == "net.minecraft.world.entity.vehicle.VehicleEntity"
            }
        }.getOrDefault(false)

    private fun migrateContainerAndVehicle(unit: CompilationUnit, declaration: ClassOrInterfaceDeclaration) {
        val lootRenames = mapOf(
            "getLootTable" to "getContainerLootTable",
            "setLootTable" to "setContainerLootTable",
            "getLootTableSeed" to "getContainerLootTableSeed",
            "setLootTableSeed" to "setContainerLootTableSeed"
        )
        for (method in declaration.methods) {
            lootRenames[method.nameAsString]?.let { renamed ->
                if (method.parameters.size <= 1) add(unit) { method.setName(renamed) }
            }
            if (method.nameAsString == "destroy" && method.parameters.size == 1 &&
                runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == "net.minecraft.world.damagesource.DamageSource"
            ) {
                val srcParam = method.getParameter(0).nameAsString
                add(unit) {
                    val levelParam = "modporterServerLevel"
                    method.parameters.addFirst(com.github.javaparser.ast.body.Parameter(
                        StaticJavaParser.parseType("net.minecraft.server.level.ServerLevel"), levelParam
                    ))
                    for (call in method.findAll(MethodCallExpr::class.java)) {
                        if (call.scope.orElse(null) is SuperExpr && call.nameAsString == "destroy" && call.arguments.size == 1) {
                            call.arguments.addFirst(NameExpr(levelParam))
                        } else if (call.nameAsString == "chestVehicleDestroyed" && call.arguments.size == 3) {
                            call.setArgument(1, NameExpr(levelParam))
                        }
                    }
                }
            }
        }
        for (call in declaration.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString in lootRenames && call.arguments.size <= 1) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                if (resolved != null && resolved.declaringType().let {
                        it.qualifiedName == "net.minecraft.world.entity.vehicle.ContainerEntity" ||
                            it.qualifiedName == declaration.fullyQualifiedName.orElse(null)
                    }
                ) {
                    add(unit) { call.setName(lootRenames.getValue(call.nameAsString)) }
                }
            }
            if (call.nameAsString == "angerNearbyPiglins" && call.arguments.size == 2) {
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                if (resolved != null && resolved.isStatic &&
                    resolved.declaringType().qualifiedName == "net.minecraft.world.entity.monster.piglin.PiglinAi"
                ) {
                    add(unit) {
                        val player = call.getArgument(0).clone()
                        val anger = call.getArgument(1).clone()
                        val stmt = call.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                        if (stmt != null && player is NameExpr) {
                            stmt.replace(StaticJavaParser.parseStatement(
                                "if (${player.nameAsString}.level() instanceof net.minecraft.server.level.ServerLevel) net.minecraft.world.entity.monster.piglin.PiglinAi.angerNearbyPiglins((net.minecraft.server.level.ServerLevel) ${player.nameAsString}.level(), ${player.nameAsString}, $anger);"
                            ))
                        }
                    }
                }
            }
        }
    }
}
