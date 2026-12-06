package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.types.ResolvedType
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * 1.21.1 saddles on 26.1.2 (part of the entity family, [Neo2612EntityRendering]).
 *
 * 26.1.2 removed the Saddleable interface: a vanilla saddle is an item in the saddle equipment slot. The api-types.json
 * delta renames Saddleable to the generated LegacySaddleable (its four 1.21.1 members), so a project entity keeps its own
 * 1.21.1 saddle state. This contract binds what a rename cannot:
 *
 * - a project with legacy saddleable entities gets three generated mixins: the 1.21.1 SaddleItem interaction on them
 *   (ItemStack#interactLivingEntity), the 1.21.1 saddle dispenser in its 1.21.1 target order among all entities
 *   (EquipmentDispenseItemBehavior#dispenseEquipment), and no 26.1.2 saddle equipment for them (canEquipWithDispenser);
 * - `x instanceof Saddleable && ((Saddleable) x).isSaddled()` (or the pattern form) of any entity is
 *   LegacySaddleable.legacySaddled(x): the project's saddleables answer their own state, the 1.21.1 vanilla saddleables
 *   (Pig, Strider, AbstractHorse) their 26.1.2 saddle slot, as vanilla 26.1.2 keeps their saddles;
 * - a SaddleLayer is the generated 1.21.1-exact LegacySaddleLayer of a project saddleable; its texture must be a 26.1.2
 *   texture: the 1.21.1 vanilla pig saddle is the top half of the 26.1.2 pig saddle equipment texture, so the pig saddle
 *   model it draws is baked at texture height 64 (every pig mesh UV lies in rows 0-32).
 *
 * It fails closed on every other test, cast or class literal of Saddleable on an entity that is not a project saddleable,
 * on a mixin implementing or targeting Saddleable, on a source subclass of a vanilla saddleable overriding a Saddleable
 * member 26.1.2 no longer declares, on a SaddleLayer of another entity, and on a saddle texture or saddle model bake it
 * cannot prove.
 */
internal class Neo2612LegacySaddles(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver,
                                    private val entityPkg: () -> String, private val mixins: Neo2612GeneratedMixins?) {
    companion object {
        const val SADDLEABLE = "net.minecraft.world.entity.Saddleable"
        const val SADDLE_LAYER = "net.minecraft.client.renderer.entity.layers.SaddleLayer"
        const val NOTES = "Legacy saddles"
        private const val PIG_MODEL = "net.minecraft.client.model.PigModel"
        private const val MODEL_LAYERS = "net.minecraft.client.model.geom.ModelLayers"
        private const val RESOURCE_LOCATION = "net.minecraft.resources.ResourceLocation"
        private const val REGISTER_LAYERS = "net.neoforged.neoforge.client.event.EntityRenderersEvent.RegisterLayerDefinitions"
        private val BAKERS = setOf("net.minecraft.client.renderer.entity.EntityRendererProvider.Context", "net.minecraft.client.model.geom.EntityModelSet")
        private val PARENTS = setOf(Neo2612EntityRendering.LIVING_RENDERER, Neo2612EntityRendering.RENDER_LAYER_PARENT)
        /** Saddleable members that the 26.1.2 vanilla saddleables no longer declare (isSaddled is 26.1.2 Mob#isSaddled). */
        private val REMOVED_MEMBERS = setOf("isSaddleable", "equipSaddle", "getSaddleSoundEvent")
        /**
         * 1.21.1 minecraft:textures/entity/pig/pig_saddle.png (64x32, sha256 9d6ef196...020, client jar sha256 499f6897...0c99) is
         * absent in 26.1.2; it is the top 64x32 of 26.1.2 textures/entity/equipment/pig_saddle/saddle.png (64x64, sha256
         * 773087a4...0177, client jar sha256 b1b31585...b0d0) RGBA for RGBA, whose bottom half is fully transparent, the only
         * 26.1.2 entity texture with that top; neither has a .png.mcmeta.
         */
        private const val PIG_SADDLE = "minecraft:textures/entity/pig/pig_saddle.png"
        private const val PIG_SADDLE_TARGET = "textures/entity/equipment/pig_saddle/saddle.png"
        /** The 1.21.1 vanilla pig saddle layer (1.21.1 LayerDefinitions L228). */
        const val PIG_SADDLE_LAYER = "PIG_SADDLE"

        /** A generated mixin: its 26.1.2 target and the target's sha256 in minecraft-patched-26.1.2.126-sources.jar. */
        private class Target(val name: String, val target: String, val source: String, val sha256: String)
        private val MIXINS = listOf(
            Target("LegacySaddleInteraction", "net.minecraft.world.item.ItemStack", "net/minecraft/world/item/ItemStack.java",
                "15d4b428b48d6a84f0b14683a23f23c5c0adc2dee4638cd1d857c05e7a38c98c"),
            Target("LegacySaddleDispense", "net.minecraft.core.dispenser.EquipmentDispenseItemBehavior",
                "net/minecraft/core/dispenser/EquipmentDispenseItemBehavior.java", "8c836127ba35aca8a7e4285226f0e44aadc4b28233c74ee7129a09e56b52150b"),
            Target("LegacySaddleEquipment", "net.minecraft.world.entity.LivingEntity", "net/minecraft/world/entity/LivingEntity.java",
                "5d7c1918f6471c88535d518b1406330f3f11be6a75678b83052ff5cd5c714357"))
    }

    val failures = IdentityHashMap<CompilationUnit, String>()
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val notes = mutableListOf<Pair<CompilationUnit, String>>()
    /** Every Saddleable pattern this family either consumes whole or rejects with its saddle-specific diagnostic. */
    private val patterns = java.util.Collections.newSetFromMap(IdentityHashMap<InstanceOfExpr, Boolean>())
    /** The project names Saddleable: the generated LegacySaddleable exists. */
    var used = false
        private set
    /** Bakes of the vanilla PIG_SADDLE layer that draw the 26.1.2 pig saddle texture: baked at texture height 64. */
    val tallVanillaBakes: MutableSet<MethodCallExpr> = java.util.Collections.newSetFromMap(IdentityHashMap())

    private val mixinUnits = units.filter(Neo2612EntityRendering::isMixinUnit)
    private val declarations = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).map { unit to it } }

    /** Source types whose 1.21.1 Saddleable comes through source types (direct or inherited): the legacy saddleables. */
    private val saddleables: Set<String> = run {
        val found = linkedSetOf<String>()
        val sources = declarations.filter { (unit, _) -> unit !in mixinUnits }.map { it.second }
        do {
            val before = found.size
            for (declaration in sources) {
                val name = declaration.fullyQualifiedName.orElse(null) ?: continue
                if (name in found) continue
                if ((declaration.extendedTypes + declaration.implementedTypes).any { qualified(it).let { type -> type == SADDLEABLE || type in found } }) {
                    found += name
                }
            }
        } while (found.size != before)
        found
    }

    /** A pig saddle drawn by a saddle layer: the texture literal to re-point and the bake of its model. */
    private class TallSaddle(val unit: CompilationUnit, val creation: ObjectCreationExpr, val bake: MethodCallExpr, val layer: String)
    private val tallSaddles = mutableListOf<TallSaddle>()

    init {
        for (unit in units) {
            try {
                bind(unit)
            } catch (failure: IllegalArgumentException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
        bindTallSaddles(units)
        if (saddleables.isNotEmpty()) {
            used = true
            val registry = mixins
            if (registry == null) {
                failures.putIfAbsent(units.first(), "Legacy saddleables need the generated saddle mixins")
            } else {
                for (target in MIXINS) {
                    val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/${target.name}.java.template")) { "no template ${target.name}" }
                        .bufferedReader().use { it.readText() }.replace("@ENTITY_PACKAGE@", entityPkg())
                    registry.register(project, Neo2612GeneratedMixins.Mixin(target.name, source, target.target, target.source, target.sha256,
                        Neo2612GeneratedMixins.Side.COMMON, family = "legacy saddles"))
                }
            }
        }
    }

    /** A Saddleable pattern whose complete meaning is owned by this family, including its fail-closed cases. */
    fun ownsPattern(test: InstanceOfExpr): Boolean = test in patterns

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> = notes.map { (unit, text) -> ReportNote(NOTES, fileOf(unit) + text) }

    private fun line(node: Node) = node.begin.map { it.line }.orElse(0)

    private fun qualified(type: ClassOrInterfaceType): String? =
        runCatching { type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull()

    private fun names(type: Type, name: String) = type is ClassOrInterfaceType && type.nameAsString == name.substringAfterLast('.') && qualified(type) == name

    private fun bind(unit: CompilationUnit) {
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        val mixin = unit in mixinUnits
        val masked = com.modporter.platforms.SourceMask.mask(unit.toString())
        if (unit.imports.any { !it.isStatic && it.nameAsString == SADDLEABLE } || masked.contains(SADDLEABLE) ||
            unit.findAll(ClassOrInterfaceType::class.java).any { names(it, SADDLEABLE) }) used = true
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val name = declaration.fullyQualifiedName.orElse(null) ?: continue
            if (mixin) {
                require((declaration.extendedTypes + declaration.implementedTypes).none { names(it, SADDLEABLE) }) {
                    "Mixin ${declaration.nameAsString} makes a vanilla class Saddleable; 26.1.2 vanilla saddleables keep their saddle in the saddle equipment slot"
                }
                continue
            }
            if (name in saddleables || declaration.isInterface) continue
            val inherited = runCatching { declaration.resolve().getAllAncestors().any { it.qualifiedName == SADDLEABLE } }.getOrDefault(false)
            if (!inherited) continue
            val removed = declaration.methods.firstOrNull { !it.isStatic && it.nameAsString in REMOVED_MEMBERS }
            require(removed == null) {
                "Source class ${declaration.nameAsString} is Saddleable only through a 1.21.1 vanilla saddleable, whose 26.1.2 class keeps its saddle " +
                    "in the saddle equipment slot and declares no ${removed!!.nameAsString}: ${removed.declarationAsString}"
            }
        }
        val handledCasts = java.util.Collections.newSetFromMap(IdentityHashMap<CastExpr, Boolean>())
        for (test in unit.findAll(InstanceOfExpr::class.java)) {
            if (!names(test.type, SADDLEABLE)) continue
            if (test.pattern.isPresent) patterns += test
            val saddled = saddledTest(test)
            if (saddled != null) {
                saddled.second?.let { handledCasts += it }
                unitActions += saddled.first
                notes += unit to ":${line(test)}: `${saddled.third}` is `LegacySaddleable.legacySaddled(...)`: this project's legacy saddleables " +
                    "answer their own 1.21.1 saddle state; the 1.21.1 vanilla saddleables (Pig, Strider, AbstractHorse) answer their 26.1.2 saddle " +
                    "equipment slot (Mob#isSaddled), where vanilla 26.1.2 keeps their saddles"
                continue
            }
            require(!test.pattern.isPresent && projectSaddleable(test.expression)) {
                "A 1.21.1 Saddleable test also matched vanilla Pig, Strider and AbstractHorse, which 26.1.2 saddles through equipment; only " +
                    "`x instanceof Saddleable && ((Saddleable) x).isSaddled()` of an effect-free x has a 26.1.2 counterpart: $test"
            }
        }
        for (cast in unit.findAll(CastExpr::class.java)) {
            if (cast in handledCasts || !names(cast.type, SADDLEABLE)) continue
            require(projectSaddleable(cast.expression)) {
                "A cast to 1.21.1 Saddleable of an entity that is not a project saddleable has no 26.1.2 counterpart (vanilla saddleables keep their saddle in equipment): $cast"
            }
        }
        for (literal in unit.findAll(ClassExpr::class.java)) {
            require(!names(literal.type, SADDLEABLE)) { "The 1.21.1 Saddleable class literal has no 26.1.2 counterpart: $literal" }
        }
        if (!mixin) bindLayers(unit)
    }

    /** The static type of [expression] is a project saddleable. */
    private fun projectSaddleable(expression: Expression): Boolean {
        val type = runCatching { Neo2612Resolution.type(expression, types) }.getOrNull() ?: return false
        return type.isReferenceType && type.asReferenceType().qualifiedName in saddleables
    }

    private fun unwrap(expression: Expression): Expression = if (expression is EnclosedExpr) unwrap(expression.inner) else expression

    private fun effectFree(expression: Expression): Boolean = when (expression) {
        is NameExpr, is ThisExpr -> true
        is FieldAccessExpr -> effectFree(expression.scope)
        is EnclosedExpr -> effectFree(expression.inner)
        else -> false
    }

    /**
     * `x instanceof Saddleable && ((Saddleable) x).isSaddled()` or `x instanceof Saddleable s && s.isSaddled()` of an
     * effect-free x: the action replacing the conjunction, the cast it consumed and the source text.
     */
    private fun saddledTest(test: InstanceOfExpr): Triple<() -> Unit, CastExpr?, String>? {
        var operand: Node = test
        while (operand.parentNode.orElse(null) is EnclosedExpr) operand = operand.parentNode.get()
        val conjunction = operand.parentNode.orElse(null) as? BinaryExpr ?: return null
        if (conjunction.operator != BinaryExpr.Operator.AND || conjunction.left !== operand) return null
        val call = unwrap(conjunction.right) as? MethodCallExpr ?: return null
        if (call.nameAsString != "isSaddled" || call.arguments.isNonEmpty) return null
        val receiver = unwrap(test.expression)
        if (!effectFree(receiver)) return null
        val scope = unwrap(call.scope.orElse(null) ?: return null)
        val pattern = test.pattern.orElse(null)
        val cast = if (pattern != null) {
            val binding = (pattern as? TypePatternExpr)?.nameAsString ?: return null
            if (scope !is NameExpr || scope.nameAsString != binding) return null
            // The binding must not be read anywhere else.
            null
        } else {
            val cast = scope as? CastExpr ?: return null
            if (!names(cast.type, SADDLEABLE) || unwrap(cast.expression).toString() != receiver.toString()) return null
            cast
        }
        if (pattern != null) {
            val binding = (pattern as TypePatternExpr).nameAsString
            val enclosing = conjunction.findAncestor(com.github.javaparser.ast.stmt.Statement::class.java).orElse(null) ?: return null
            if (enclosing.findAll(NameExpr::class.java).count { it.nameAsString == binding } != 1) return null
        }
        val source = conjunction.toString()
        val helper = "${entityPkg()}.LegacySaddleable"
        return Triple({
            val replacement = MethodCallExpr(com.github.javaparser.StaticJavaParser.parseExpression(helper), "legacySaddled",
                NodeList<Expression>(receiver.clone()))
            check(conjunction.replace(replacement)) { "Saddled test cannot be replaced: $source" }
        }, cast, source)
    }

    /** Saddle layers: a 1.21.1-exact legacy layer of a project saddleable, with a 26.1.2 saddle texture. */
    private fun bindLayers(unit: CompilationUnit) {
        for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (!names(creation.type, SADDLE_LAYER)) continue
            require(!creation.anonymousClassBody.isPresent && creation.arguments.size == 3) {
                "Only the 1.21.1 three-argument SaddleLayer constructor has a legacy layer transport: $creation"
            }
            require(saddleEntity(creation)) {
                "A 1.21.1 SaddleLayer reads Saddleable#isSaddled of its entity; only this project's legacy saddleables keep a 1.21.1 saddle state on 26.1.2: $creation"
            }
            val model = unwrap(creation.getArgument(1)) as? ObjectCreationExpr
            val modelType = model?.let { qualified(it.type) }
            require(modelType != null && (modelType in Neo2612EntityRendering.MODELS || declarations.any { it.second.fullyQualifiedName.orElse(null) == modelType })) {
                "The saddle model of a legacy saddle layer must be created from a legacy or source model class: $creation"
            }
            notes += unit to ":${line(creation)}: `${creation.type}` is the generated `LegacySaddleLayer`, the 1.21.1 SaddleLayer (saddled check, " +
                "copyPropertiesTo, prepareMobModel, setupAnim, drawn in the 1.21.1 no-cull cutout type, 26.1.2 entityCutout)"
            val texture = creation.getArgument(2)
            val id = textureId(texture) ?: throw IllegalArgumentException(
                "Cannot prove that the saddle texture is not a 1.21.1 vanilla texture absent in 26.1.2: $texture")
            if (id == PIG_SADDLE) {
                require(modelType == PIG_MODEL && model.arguments.size == 1) {
                    "The 26.1.2 pig saddle texture is 64x64 and only a 1.21.1 pig model baked at height 64 samples it as 1.21.1 did: $creation"
                }
                val bake = unwrap(model.getArgument(0)) as? MethodCallExpr
                require(bake != null && bake.nameAsString == "bakeLayer" && bake.arguments.size == 1 && bake.scope.map(::effectFree).orElse(false) &&
                    runCatching { Neo2612Resolution.method(bake, types).declaringType().qualifiedName }.getOrNull() in BAKERS) {
                    "Cannot prove the layer that the pig saddle model bakes: $model"
                }
                val layer = fieldKey(bake.getArgument(0)) ?: throw IllegalArgumentException("Cannot prove the layer that the pig saddle model bakes: $bake")
                tallSaddles += TallSaddle(unit, creation, bake, layer)
                continue
            }
            if (!id.startsWith("minecraft:textures/") || !id.endsWith(".png")) continue
            val atlas = "minecraft:" + id.removePrefix("minecraft:textures/").removeSuffix(".png")
            val target = Neo2612VanillaResources.textures.target(atlas)
            require(target == atlas) {
                "The saddle texture $id is a 1.21.1 vanilla texture ${if (target == null) "absent in 26.1.2" else "renamed in 26.1.2"} without a saddle texture rule: $texture"
            }
        }
    }

    /** The entity type of a saddle layer is a project saddleable (explicit type argument, or the renderer the diamond infers from). */
    private fun saddleEntity(creation: ObjectCreationExpr): Boolean {
        val arguments = creation.type.typeArguments.orElse(null)
        val entity: ResolvedType = if (arguments != null && arguments.isNonEmpty) {
            runCatching { arguments[0].resolve() }.getOrNull() ?: return false
        } else {
            if (unwrap(creation.getArgument(0)) !is ThisExpr) return false
            val owner = creation.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
            val parent = runCatching { owner.resolve().getAllAncestors() }.getOrNull()?.firstOrNull { it.qualifiedName in PARENTS } ?: return false
            parent.typeParametersValues().firstOrNull() ?: return false
        }
        return saddleableType(entity)
    }

    private fun saddleableType(type: ResolvedType): Boolean = when {
        type.isReferenceType -> type.asReferenceType().qualifiedName in saddleables
        type.isTypeVariable -> type.asTypeParameter().bounds.any { it.isExtends && saddleableType(it.type) }
        else -> false
    }

    /** A literal resource id of [expression] ("namespace:path"), through ResourceLocation factories and constant fields. */
    private fun textureId(expression: Expression, depth: Int = 0): String? {
        if (depth > 4) return null
        return when (val value = unwrap(expression)) {
            is MethodCallExpr -> {
                val owner = runCatching { Neo2612Resolution.method(value, types).declaringType().qualifiedName }.getOrNull()
                if (owner != RESOURCE_LOCATION) return null
                when {
                    value.nameAsString == "parse" && value.arguments.size == 1 -> constant(value.getArgument(0), depth)?.let { if (':' in it) it else "minecraft:$it" }
                    value.nameAsString == "withDefaultNamespace" && value.arguments.size == 1 -> constant(value.getArgument(0), depth)?.let { "minecraft:$it" }
                    value.nameAsString == "fromNamespaceAndPath" && value.arguments.size == 2 -> {
                        val namespace = constant(value.getArgument(0), depth) ?: return null
                        constant(value.getArgument(1), depth)?.let { "$namespace:$it" }
                    }
                    else -> null
                }
            }
            is NameExpr, is FieldAccessExpr -> constantField(value)?.let { textureId(it, depth + 1) }
            else -> null
        }
    }

    private fun constant(expression: Expression, depth: Int): String? = when (val value = unwrap(expression)) {
        is StringLiteralExpr -> value.asString()
        is NameExpr, is FieldAccessExpr -> (constantField(value)?.let(::unwrap) as? StringLiteralExpr)?.asString()
            ?: constantField(value)?.takeIf { depth < 4 }?.let { constant(it, depth + 1) }
        else -> null
    }

    /** The initializer of a static final source field that [expression] names. */
    private fun constantField(expression: Expression): Expression? {
        val resolved = runCatching {
            when (expression) {
                is FieldAccessExpr -> Neo2612Resolution.field(expression, types)
                is NameExpr -> expression.resolve()
                else -> null
            }
        }.getOrNull() ?: return null
        if (!resolved.isField) return null
        val owner = resolved.asField().declaringType().qualifiedName
        val declaration = declarations.firstOrNull { it.second.fullyQualifiedName.orElse(null) == owner }?.second ?: return null
        val field = declaration.fields.firstOrNull { field -> field.variables.any { it.nameAsString == resolved.name } } ?: return null
        if (!field.isStatic || !field.isFinal) return null
        return field.variables.first { it.nameAsString == resolved.name }.initializer.orElse(null)
    }

    /** "owner.FIELD" of a model layer field reference. */
    private fun fieldKey(expression: Expression): String? {
        val resolved = runCatching {
            when (val value = unwrap(expression)) {
                is FieldAccessExpr -> Neo2612Resolution.field(value, types)
                is NameExpr -> value.resolve()
                else -> null
            }
        }.getOrNull() ?: return null
        if (!resolved.isField) return null
        return "${resolved.asField().declaringType().qualifiedName}.${resolved.name}"
    }

    /**
     * Pig saddles drawn with the 1.21.1 vanilla pig saddle texture take the 26.1.2 one, which is 64 high: their model is baked
     * at texture height 64. A vanilla PIG_SADDLE bake becomes the 1.21.1 definition at height 64; a project layer must have
     * one registration, `() -> PigModel.createBodyLayer(deformation)`, which gains the height, and no other bake.
     */
    private fun bindTallSaddles(units: List<CompilationUnit>) {
        if (tallSaddles.isEmpty()) return
        val bakes = units.flatMap { unit -> unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "bakeLayer" && it.arguments.size == 1 }.map { unit to it } }
        val registrations = units.flatMap { unit ->
            unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "registerLayerDefinition" && it.arguments.size == 2 }.map { unit to it }
        }
        for ((layer, saddles) in tallSaddles.groupBy { it.layer }) {
            val unit = saddles.first().unit
            try {
                val siteBakes = saddles.map { it.bake }
                val others = bakes.filter { (_, bake) -> siteBakes.none { it === bake } && fieldKey(bake.getArgument(0)) == layer }
                require(others.isEmpty()) {
                    "The pig saddle layer $layer is baked at texture height 64 for the 26.1.2 pig saddle texture, and also baked elsewhere: ${others.first().second}"
                }
                if (layer == "$MODEL_LAYERS.$PIG_SADDLE_LAYER") {
                    tallVanillaBakes += siteBakes
                } else {
                    val registered = registrations.filter { (_, call) -> fieldKey(call.getArgument(0)) == layer }
                    val (registrationUnit, registration) = registered.singleOrNull()
                        ?: throw IllegalArgumentException("The pig saddle layer $layer needs exactly one layer definition registration, found ${registered.size}")
                    val owner = runCatching { Neo2612Resolution.method(registration, types).declaringType().qualifiedName }.getOrNull()
                    val supplier = registration.getArgument(1) as? LambdaExpr
                    val body = when (val statement = supplier?.body) {
                        is ExpressionStmt -> statement.expression
                        is BlockStmt -> (statement.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                        else -> null
                    }?.let(::unwrap) as? MethodCallExpr
                    val factory = body?.let { runCatching { Neo2612Resolution.method(it, types) }.getOrNull() }
                    require(owner == REGISTER_LAYERS && supplier != null && supplier.parameters.isEmpty() && body != null && factory != null &&
                        factory.isStatic && factory.declaringType().qualifiedName == PIG_MODEL && factory.name == "createBodyLayer" && factory.numberOfParams == 1) {
                        "The pig saddle layer $layer must be registered as () -> PigModel.createBodyLayer(deformation) to be baked at texture height 64: $registration"
                    }
                    actions.getOrPut(registrationUnit) { mutableListOf() } += {
                        check(body.findCompilationUnit().isPresent) { "Pig saddle layer definition left its unit: $body" }
                        body.addArgument(IntegerLiteralExpr("64"))
                    }
                    notes += registrationUnit to ":${line(registration)}: the pig saddle layer `${layer.substringAfterLast('.')}` is baked at texture height 64 " +
                        "(`LegacyPigModel.createBodyLayer(deformation, 64)`) for the 26.1.2 pig saddle texture; every UV of the 1.21.1 pig mesh lies in rows 0-32"
                }
                for (saddle in saddles) {
                    val literal = retexture(saddle.creation.getArgument(2))
                        ?: throw IllegalArgumentException("The 1.21.1 pig saddle texture must be an inline ResourceLocation literal to take the 26.1.2 texture: ${saddle.creation}")
                    // The lexical printer does not print an in-place setString: the literal is replaced whole.
                    actions.getOrPut(saddle.unit) { mutableListOf() } += {
                        check(literal.first.replace(StringLiteralExpr(literal.second))) { "Pig saddle texture literal left its unit: ${literal.first}" }
                    }
                    notes += saddle.unit to ":${line(saddle.creation)}: the 1.21.1 vanilla `$PIG_SADDLE` (absent in 26.1.2) is the 26.1.2 " +
                        "`minecraft:$PIG_SADDLE_TARGET`, a 64x64 texture whose top 64x32 is the 1.21.1 image RGBA for RGBA and whose bottom half is " +
                        "transparent; its pig saddle model is baked at texture height 64, so every sampled pixel is unchanged"
                }
            } catch (failure: IllegalArgumentException) {
                failures.putIfAbsent(unit, failure.message ?: failure.toString())
            }
        }
    }

    /** The path literal of an inline ResourceLocation pig saddle id and its 26.1.2 replacement. */
    private fun retexture(expression: Expression): Pair<StringLiteralExpr, String>? {
        val call = unwrap(expression) as? MethodCallExpr ?: return null
        val literal = unwrap(call.arguments.lastOrNull() ?: return null) as? StringLiteralExpr ?: return null
        val value = literal.asString()
        return when {
            value == "minecraft:textures/entity/pig/pig_saddle.png" -> literal to "minecraft:$PIG_SADDLE_TARGET"
            value == "textures/entity/pig/pig_saddle.png" -> literal to PIG_SADDLE_TARGET
            else -> null
        }
    }
}
