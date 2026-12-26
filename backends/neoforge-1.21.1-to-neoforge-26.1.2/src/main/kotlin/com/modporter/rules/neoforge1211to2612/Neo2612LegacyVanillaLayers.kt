package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.resolution.TypeSolver
import com.modporter.core.pipeline.ReportNote
import java.util.IdentityHashMap

/**
 * 1.21.1 render layers added to 26.1.2 living renderers through EntityRenderersEvent.AddLayers, on the generated
 * LegacyVanillaLayers adapter.
 *
 * A player renderer site is `PlayerRenderer r = event.getSkin(skin)` of an AddLayers event whose local r is used only in
 * null tests and as `r.addLayer(new L(..., r, ...))`, r once a direct argument of a source layer L (a 1.21.1 RenderLayer
 * subclass) whose matching constructors pass that parameter straight to RenderLayer's constructor as the layer parent.
 * It becomes `AvatarRenderer<AbstractClientPlayer> r = LegacyVanillaLayers.playerRenderer(event, skin)` (26.1.2
 * AddLayers#getPlayerRenderer of the same skin model) and `LegacyVanillaLayers.addLayer(r, new L(...,
 * LegacyVanillaLayers.player(r), ...))`: the same renderer gets the layer, wrapped as a 26.1.2 layer, in the same order,
 * with the 1.21.1 player model viewing the 26.1.2 model as its parent. The skin is `PlayerSkin.Model.WIDE`/`SLIM` (26.1.2
 * PlayerModelType has both constants, keying the default and the slim player renderer as 1.21.1 did), a for-each
 * variable over the event's getSkins() or the parameter of a lambda given to the event's `getSkins().forEach`, used
 * only as such a skin (26.1.2 getSkins() answers the player renderer keys).
 *
 * A layer target site is a living renderer local (`LivingEntityRenderer<E, M> r`) initialised by `event.getSkin(skin)` or
 * by `event.getRenderer(EntityType.X)` of a 1.21.1 vanilla living type X (or `event.getRenderer(t)` of a for-each variable t
 * over `List.of(EntityType.X, ...)` of such types, the list used only as the loop's iterable; the site then has the views of
 * all its types), used in null tests, as above in addLayer, and as
 * the argument (directly or through Objects.requireNonNull) of a layer helper: a private source method whose only
 * parameter, a living renderer, is used only as `p.addLayer(new L(..., p, ...))`. A layer target stream is
 * `event.getEntityTypes().stream().map(event::getRenderer).filter(LivingEntityRenderer.class::isInstance)
 * .map(LivingEntityRenderer.class::cast).forEach(Owner::helper)` with such a helper. Locals and helper parameters become
 * the generated LegacyRenderLayerParent.Target (the legacy parent that takes layers); the local is initialised by
 * LegacyVanillaLayers.playerTarget / vanillaTarget and the stream by LegacyVanillaLayers.livingTargets, which answer a
 * project renderer itself (as 1.21.1 did) and the legacy parent of a 26.1.2 vanilla renderer (whose layers run at the
 * 1.21.1 model transform of the 1.21.1 vanilla renderer of the type).
 *
 * A layer constructor parameter typed as a 1.21.1 renderer that only reaches RenderLayer's parent parameter is typed as
 * the legacy parent of the layer's own RenderLayer arguments. An adapted layer must not read the dispatcher camera (a
 * 26.1.2 layer receives no camera state) nor the texture of another entity than the one it draws (the 26.1.2 renderer
 * answers textures for render states). A layer given to a vanilla mob renderer must hand its parent only to RenderLayer
 * and ask for no texture (the 26.1.2 vanilla textures are not the 1.21.1 ones); the zombie, husk, skeleton, stray, wither
 * skeleton, zombie villager and piglin renderers' views are their 1.21.1 models posed by the 1.21.1 code (as the armor
 * stand's); a CuriosLayer subclass rebased by Neo2612CuriosClientContracts may forward its parent to curio renderers through
 * a parent field, on views with a 1.21.1 model only; given to a vanilla renderer without a
 * 1.21.1 model view (every one but the player, armor stand and those humanoid renderers), it may use the parent model only in type tests
 * against the project's own model classes, which a 1.21.1 vanilla model never was. A layer of a target stream also reaches
 * other mods' living renderers (and other mods' replacements of vanilla ones), whose 26.1.2 renderer is authoritative for
 * their entities: it runs at that renderer's 26.1.2 layer pose with its light and ageInTicks as the bob, so its render must
 * not read the limb swing, limb swing amount, head yaw or head pitch (a cross-mod report note marks each such site).
 * Everything else around these sites fails closed.
 */
internal class Neo2612LegacyVanillaLayers(units: List<CompilationUnit>, private val types: TypeSolver, private val pkg: () -> String,
                                          /** CuriosLayer subclasses rebased onto LegacyRenderLayer, and the curio renderers they forward their parent to. */
                                          private val curios: Neo2612CuriosClientContracts? = null,
                                          private val modelBasePkg: () -> String = pkg) {
    companion object {
        const val ADD_LAYERS = "net.neoforged.neoforge.client.event.EntityRenderersEvent.AddLayers"
        const val PLAYER_RENDERER = "net.minecraft.client.renderer.entity.player.PlayerRenderer"
        const val PLAYER_SKIN = "net.minecraft.client.resources.PlayerSkin"
        const val SKIN_MODEL = "$PLAYER_SKIN.Model"
        private const val MODEL_TYPE = "net.minecraft.world.entity.player.PlayerModelType"
        private const val AVATAR_RENDERER = "net.minecraft.client.renderer.entity.player.AvatarRenderer<net.minecraft.client.player.AbstractClientPlayer>"
        private const val ENTITY_TYPE = "net.minecraft.world.entity.EntityType"
        private const val LIVING_RENDERER = Neo2612EntityRendering.LIVING_RENDERER
        private const val STUCK_IN_BODY_LAYER = "net.minecraft.client.renderer.entity.layers.StuckInBodyLayer"
        const val NOTES = "Layers on vanilla renderers"
        /**
         * The 1.21.1 vanilla living entity types: the 1.21.1 EntityRenderers registrations of LivingEntityRenderer subclasses
         * (each is a 26.1.2 vanilla living type too, drawn by the 26.1.2 renderer class LegacyVanillaLayers names).
         */
        val VANILLA_LIVING_TYPES = setOf("ALLAY", "ARMADILLO", "ARMOR_STAND", "AXOLOTL", "BAT", "BEE", "BLAZE", "BOGGED", "BREEZE", "CAMEL",
            "CAT", "CAVE_SPIDER", "CHICKEN", "COD", "COW", "CREEPER", "DOLPHIN", "DONKEY", "DROWNED", "ELDER_GUARDIAN", "ENDERMAN", "ENDERMITE",
            "EVOKER", "FOX", "FROG", "GHAST", "GIANT", "GLOW_SQUID", "GOAT", "GUARDIAN", "HOGLIN", "HORSE", "HUSK", "ILLUSIONER", "IRON_GOLEM",
            "LLAMA", "MAGMA_CUBE", "MOOSHROOM", "MULE", "OCELOT", "PANDA", "PARROT", "PHANTOM", "PIG", "PIGLIN", "PIGLIN_BRUTE", "PILLAGER",
            "POLAR_BEAR", "PUFFERFISH", "RABBIT", "RAVAGER", "SALMON", "SHEEP", "SHULKER", "SILVERFISH", "SKELETON", "SKELETON_HORSE", "SLIME",
            "SNIFFER", "SNOW_GOLEM", "SPIDER", "SQUID", "STRAY", "STRIDER", "TADPOLE", "TRADER_LLAMA", "TROPICAL_FISH", "TURTLE", "VEX",
            "VILLAGER", "VINDICATOR", "WANDERING_TRADER", "WARDEN", "WITCH", "WITHER", "WITHER_SKELETON", "WOLF", "ZOGLIN", "ZOMBIE",
            "ZOMBIE_HORSE", "ZOMBIE_VILLAGER", "ZOMBIFIED_PIGLIN")
        private const val ADDED_TYPES = "camel husk, copper golem, creaking, happy ghast, nautilus, parched and zombie nautilus"
        const val CROSS_MOD_NOTES = "Layers on other mods' renderers"
        private const val CROSS_MOD_NOTE = ": on another mod's living renderer, or another mod's replacement of a vanilla renderer, the layer runs at " +
            "the pose that mod's 26.1.2 renderer hands its layers, with the packed light it computed, its state's ageInTicks as the bob (the 1.21.1 " +
            "default LivingEntityRenderer#getBob, tickCount + partialTick) and an opaque parent model, wherever its 26.1.2 submit runs layers: that " +
            "renderer is the other mod's own definition of how its entities render in 26.1.2, while its 1.21.1 hooks (model transform, bob, parent " +
            "model) are unknown; the layer reads no limb swing, head angle or texture, and the parent model only in type tests against this " +
            "project's model classes, which a 26.1.2 model of another mod is never an instance of"
    }

    /**
     * The view a layer gets from its target: the player model view, the 1.21.1 armor stand model, the 1.21.1 humanoid model of
     * a zombie, skeleton, zombie villager or piglin renderer (posed by the 1.21.1 code, as the armor stand's), or an opaque model.
     */
    private enum class View { PLAYER, ARMOR_STAND, HUMANOID, OPAQUE }

    /** 1.21.1 vanilla mob types whose humanoid model LegacyVanillaLayers reproduces. */
    private val humanoidTypes = setOf("ZOMBIE", "HUSK", "SKELETON", "STRAY", "WITHER_SKELETON", "ZOMBIE_VILLAGER",
        "PIGLIN", "PIGLIN_BRUTE", "ZOMBIFIED_PIGLIN", "BOGGED", "DROWNED", "ENDERMAN", "GIANT")

    private fun viewOf(type: String) = when (type) {
        "ARMOR_STAND" -> View.ARMOR_STAND
        in humanoidTypes -> View.HUMANOID
        else -> View.OPAQUE
    }

    /** A source layer made at a site, with the argument index of its parent and the view of the site's renderers. */
    private data class Adapted(val name: String, val index: Int, val arity: Int, val site: CompilationUnit, val text: String, val view: View,
                               /** Added to every living renderer (a layer target stream), not to one renderer. */
                               val all: Boolean)

    /** A layer helper: its parameter and the layers it adds. */
    private class Helper(val parameter: Parameter, val layers: List<Pair<MethodCallExpr, ObjectCreationExpr>>)

    val failures = IdentityHashMap<CompilationUnit, String>()
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val notes = mutableListOf<Pair<CompilationUnit, String>>()
    private val crossModNotes = mutableListOf<Pair<CompilationUnit, String>>()
    var used = false
    /** Nodes this adapter re-expresses whole (target locals' and helpers' renderer types, target streams). */
    val claims = mutableListOf<Node>()
    private val adapted = mutableListOf<Adapted>()
    private val declarations = units.flatMap { unit -> unit.findAll(ClassOrInterfaceDeclaration::class.java).map { unit to it } }
        .mapNotNull { (unit, declaration) -> declaration.fullyQualifiedName.orElse(null)?.let { it to (unit to declaration) } }.toMap()
    private val helpers = IdentityHashMap<MethodDeclaration, Helper>()
    /** Helper references that a bound site makes (calls and method references). */
    private val helperReferences = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())

    init {
        for (unit in units) {
            if (Neo2612EntityRendering.isMixinUnit(unit)) continue
            try {
                bindSites(unit)
                checkHelperReferences(unit)
            } catch (failure: IllegalArgumentException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
        // The layers of every site are proven after all sites are known; a layer that is not fails its sites too.
        for ((name, sites) in adapted.groupBy { it.name }) {
            val (unit, declaration) = declarations.getValue(name)
            try {
                bindLayer(unit, declaration, sites)
            } catch (failure: IllegalArgumentException) {
                val message = failure.message ?: failure.toString()
                failures.putIfAbsent(unit, message)
                sites.forEach { failures.putIfAbsent(it.site, message) }
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }

    fun notes(fileOf: (CompilationUnit) -> String): List<ReportNote> =
        notes.filter { (unit, _) -> unit !in failures }.map { (unit, text) -> ReportNote(NOTES, fileOf(unit) + text) } +
            crossModNotes.filter { (unit, _) -> unit !in failures }.map { (unit, text) -> ReportNote(CROSS_MOD_NOTES, fileOf(unit) + text) }

    private fun line(node: Node) = node.begin.map { it.line }.orElse(0)

    private fun qualified(type: Type): String? =
        runCatching { type.resolve().takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName }.getOrNull()

    /**
     * The parameter a simple name denotes: the nearest enclosing lambda or callable declaring it (Java forbids a local of a
     * parameter's name in its scope); a local declaration of the name or a class body in between answers null.
     */
    private fun parameterOf(name: NameExpr): Parameter? {
        if (localDeclaration(name) != null) return null
        var child: Node = name
        var node = name.parentNode.orElse(null)
        while (node != null) {
            val current: Node = node
            val inner = child
            when (current) {
                is LambdaExpr -> current.parameters.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it }
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> return current.parameters.firstOrNull { it.nameAsString == name.nameAsString }
                is com.github.javaparser.ast.body.TypeDeclaration<*> -> return null
                is ObjectCreationExpr -> if (current.arguments.none { it === inner }) return null
            }
            child = current
            node = current.parentNode.orElse(null)
        }
        return null
    }

    /**
     * The local variable a simple name denotes, by Java's scoping of locals (a local is never shadowed by another local or a
     * lambda parameter): the nearest enclosing for-each variable or earlier local declaration of the name in an enclosing
     * block. A parameter of that name, or a class body in between (whose members could shadow it), answers null.
     */
    private fun localDeclaration(name: NameExpr): VariableDeclarator? {
        var child: Node = name
        var node = name.parentNode.orElse(null)
        while (node != null) {
            val current: Node = node
            val inner = child
            when (current) {
                is ForEachStmt -> if (inner === current.body) {
                    current.variable.variables.firstOrNull { it.nameAsString == name.nameAsString }?.let { return it }
                }
                is com.github.javaparser.ast.stmt.BlockStmt -> {
                    val index = current.statements.indexOfFirst { it === inner }
                    current.statements.take(maxOf(index, 0)).reversed().forEach { statement ->
                        val declared = ((statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr)
                            ?.variables?.firstOrNull { it.nameAsString == name.nameAsString }
                        if (declared != null) return declared
                    }
                }
                is LambdaExpr -> if (current.parameters.any { it.nameAsString == name.nameAsString }) return null
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> return null
                is com.github.javaparser.ast.body.TypeDeclaration<*> -> return null
                is ObjectCreationExpr -> if (current.arguments.none { it === inner }) return null
            }
            child = current
            node = current.parentNode.orElse(null)
        }
        return null
    }

    /** Whether two simple names denote the same parameter or local variable. */
    private fun sameVariable(first: NameExpr, second: NameExpr): Boolean {
        if (first.nameAsString != second.nameAsString) return false
        val local = localDeclaration(first)
        if (local != null) return local === localDeclaration(second)
        val parameter = parameterOf(first)
        return parameter != null && parameter === parameterOf(second)
    }

    /**
     * Whether a method reference scope (JavaParser parses `event::m` with a type expression scope) at [site] denotes the
     * parameter or local that [variable] denotes: the same simple name, and walking out from the site no lambda parameter or
     * earlier local of that name intervenes before the variable's own declaration.
     */
    private fun denotes(site: Node, scope: Expression, variable: NameExpr): Boolean {
        val name = (scope as? NameExpr)?.nameAsString ?: (scope as? TypeExpr)?.type?.let { (it as? ClassOrInterfaceType)?.takeIf { type ->
            !type.scope.isPresent && !type.typeArguments.isPresent }?.nameAsString } ?: return false
        if (name != variable.nameAsString) return false
        val local = localDeclaration(variable)
        val parameter = if (local == null) parameterOf(variable) else null
        if (local == null && parameter == null) return false
        var child = site
        var node = site.parentNode.orElse(null)
        while (node != null) {
            val current: Node = node
            val inner = child
            when (current) {
                is LambdaExpr -> current.parameters.firstOrNull { it.nameAsString == name }?.let { return it === parameter }
                is com.github.javaparser.ast.stmt.BlockStmt -> {
                    val index = current.statements.indexOfFirst { it === inner }
                    current.statements.take(maxOf(index, 0)).reversed().forEach { statement ->
                        val declared = ((statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.firstOrNull { it.nameAsString == name }
                        if (declared != null) return declared === local
                    }
                }
                is ForEachStmt -> if (inner === current.body) current.variable.variables.firstOrNull { it.nameAsString == name }?.let { return it === local }
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> return current.parameters.firstOrNull { it.nameAsString == name } === parameter && parameter != null
                is com.github.javaparser.ast.body.TypeDeclaration<*> -> return false
            }
            child = current
            node = current.parentNode.orElse(null)
        }
        return false
    }

    /** Whether [call] is a method of the AddLayers event: by resolution, else by its receiver's declared type. */
    private fun onAddLayers(call: MethodCallExpr): Boolean {
        val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
        if (owner != null) return owner == ADD_LAYERS
        val receiver = call.scope.orElse(null) as? NameExpr ?: return false
        val declared = localDeclaration(receiver)?.type ?: parameterOf(receiver)?.type ?: return false
        return qualified(declared) == ADD_LAYERS
    }

    private fun bindSites(unit: CompilationUnit) {
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            when {
                call.nameAsString == "getSkin" && call.arguments.size == 1 -> {
                    val owner = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
                    if (owner != ADD_LAYERS) {
                        require(owner != null || Neo2612Resolution.cannotBeOwnedBy(call, setOf(ADD_LAYERS), types)) {
                            "Cannot prove whether $call is AddLayers#getSkin"
                        }
                        continue
                    }
                    bindLocalSite(unit, call, null)
                }
                call.nameAsString == "getRenderer" && call.arguments.size == 1 && onAddLayers(call) -> bindTypeSite(unit, call)
                call.nameAsString == "getEntityTypes" && call.arguments.isEmpty() && onAddLayers(call) -> bindTypeStream(unit, call)
            }
        }
    }

    /**
     * AddLayers#getRenderer(EntityType.X) of a 1.21.1 vanilla living type is a layer target site. Another vanilla type, or a
     * loop variable over entity types, has no layer transport; other arguments (the project's own entity types) keep the
     * renderer the project registered.
     */
    private fun bindTypeSite(unit: CompilationUnit, call: MethodCallExpr) {
        when (val argument = call.getArgument(0)) {
            is FieldAccessExpr -> {
                val owner = runCatching { Neo2612Resolution.field(argument, types).let { if (it.isField) it.asField().declaringType().qualifiedName else null } }
                    .getOrNull()
                if (owner != ENTITY_TYPE) return
                require(argument.nameAsString in VANILLA_LIVING_TYPES) {
                    "AddLayers#getRenderer(${argument}) is no 1.21.1 vanilla living renderer, so a 1.21.1 layer added to it has no transport: $call"
                }
                bindLocalSite(unit, call, listOf(argument))
            }
            is NameExpr -> {
                val loop = localDeclaration(argument)?.parentNode?.orElse(null)?.parentNode?.orElse(null) as? ForEachStmt
                if (loop != null && qualified(loop.variable.elementType) == ENTITY_TYPE) {
                    val constants = vanillaTypeList(loop)
                    require(constants != null) { "AddLayers#getRenderer of a loop over entity types needs a layer target per type: $call" }
                    bindLocalSite(unit, call, constants)
                } else {
                    bindDynamicTypeSite(unit, call, argument)
                }
            }
            else -> {}
        }
    }

    /**
     * The 1.21.1 vanilla living types a for-each loop iterates: `List.of(EntityType.X, ...)` as the loop's iterable, or held by
     * a local initialised by it whose only use is that iterable; every element a 1.21.1 vanilla living type. Else null.
     */
    private fun vanillaTypeList(loop: ForEachStmt): List<FieldAccessExpr>? {
        val iterable = loop.iterable
        val list = when (iterable) {
            is MethodCallExpr -> iterable
            is NameExpr -> {
                val declarator = localDeclaration(iterable) ?: return null
                val method = loop.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: return null
                val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == declarator.nameAsString && localDeclaration(it) === declarator }
                if (uses.singleOrNull() !== iterable) return null
                declarator.initializer.orElse(null) as? MethodCallExpr ?: return null
            }
            else -> return null
        }
        val owner = list.scope.orElse(null) as? NameExpr
        if (list.nameAsString != "of" || owner == null || runCatching { Neo2612Resolution.method(list, types).declaringType().qualifiedName }.getOrNull() != "java.util.List") return null
        if (list.arguments.isEmpty()) return null
        return list.arguments.map { element ->
            val access = element as? FieldAccessExpr ?: return null
            val field = runCatching { Neo2612Resolution.field(access, types).let { if (it.isField) it.asField().declaringType().qualifiedName else null } }.getOrNull()
            if (field != ENTITY_TYPE || access.nameAsString !in VANILLA_LIVING_TYPES) return null
            access
        }
    }

    /**
     * Dynamic `EntityType<?>` lookup inside an AddLayers helper (e.g. `renderer = (LivingEntityRenderer) event.getRenderer(entityType);`
     * followed only by null checks and `renderer.addLayer(new SourceLayer(renderer))`): routes through
     * `LegacyVanillaLayers.livingTarget(event, entityType)` so every vanilla, project and cross-mod living renderer gets the layer.
     */
    private fun bindDynamicTypeSite(unit: CompilationUnit, call: MethodCallExpr, argument: NameExpr) {
        val param = parameterOf(argument) ?: return
        if (qualified(param.type) != ENTITY_TYPE) return
        val event = call.scope.orElse(null) as? NameExpr ?: return
        val method = call.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: return
        val cast = (call.parentNode.orElse(null) as? CastExpr)?.takeIf { it.expression === call && qualified(it.type) == LIVING_RENDERER }
        val rhs: Expression = cast ?: call
        val assign = (rhs.parentNode.orElse(null) as? AssignExpr)?.takeIf { it.value === rhs && it.operator == AssignExpr.Operator.ASSIGN && it.target is NameExpr }
        val declarator = when {
            assign != null -> localDeclaration(assign.target.asNameExpr())
            rhs.parentNode.orElse(null) is VariableDeclarator -> (rhs.parentNode.get() as VariableDeclarator).takeIf { it.initializer.orElse(null) === rhs }
            else -> null
        } ?: return
        if (qualified(declarator.type) != LIVING_RENDERER) return
        if (assign != null && declarator.initializer.map { it !is NullLiteralExpr }.orElse(false)) return
        val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == declarator.nameAsString && localDeclaration(it) === declarator }
        val layers = mutableListOf<Pair<MethodCallExpr, ObjectCreationExpr>>()
        val parents = java.util.Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        for (use in uses) {
            val parent = use.parentNode.orElse(null)
            if (assign != null && parent === assign && assign.target === use) continue
            if (parent is BinaryExpr && (parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS) &&
                (parent.left is NullLiteralExpr || parent.right is NullLiteralExpr)) continue
            if (parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "addLayer" && parent.arguments.size == 1) {
                val creation = layerCreation(parent, declarator.nameAsString) { arg -> localDeclaration(arg) === declarator }
                val index = creation.arguments.indexOfFirst { it is NameExpr && it.nameAsString == declarator.nameAsString && localDeclaration(it) === declarator }
                parents += creation.getArgument(index) as NameExpr
                layers += parent to creation
                adapted += Adapted(qualified(creation.type)!!, index, creation.arguments.size, unit,
                    ":${line(parent)}: `${creation.type.nameAsString}` is added to every living renderer via dynamic AddLayers lookup", View.OPAQUE, all = true)
                continue
            }
            if (use in parents) continue
            return
        }
        if (layers.isEmpty()) return
        used = true
        claims += call
        claims += declarator.type
        cast?.let { claims += it.type }
        actions.getOrPut(unit) { mutableListOf() } += {
            val replacement = MethodCallExpr(StaticJavaParser.parseExpression("${pkg()}.LegacyVanillaLayers"), "livingTarget")
                .addArgument(event.clone())
                .addArgument(argument.clone())
            rhs.replace(replacement)
            Neo2612EntityRendering.retypeLocal(declarator, StaticJavaParser.parseClassOrInterfaceType("${pkg()}.LegacyRenderLayerParent.Target"))
        }
    }

    /**
     * A layer target local or player renderer local: `PlayerRenderer r = event.getSkin(skin)` (wrapped player layers), or
     * `LivingEntityRenderer<E, M> r = event.getSkin(skin)` / `event.getRenderer(EntityType.X)` (a layer target).
     */
    private fun bindLocalSite(unit: CompilationUnit, call: MethodCallExpr, vanillaTypes: List<FieldAccessExpr>?) {
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        val event = call.scope.orElse(null) as? NameExpr
            ?: throw IllegalArgumentException("AddLayers#${call.nameAsString} needs a plain event variable as its receiver: $call")
        val declarator = call.parentNode.orElse(null) as? VariableDeclarator
        val declaredType = declarator?.takeIf { it.initializer.orElse(null) === call &&
            (it.parentNode.orElse(null) as? VariableDeclarationExpr)?.variables?.size == 1 }?.let { qualified(it.type) }
        val playerRenderer = vanillaTypes == null && declaredType == PLAYER_RENDERER
        val targetArguments = (declarator?.type as? ClassOrInterfaceType)?.typeArguments?.orElse(null)
        val target = declaredType == LIVING_RENDERER && targetArguments?.size == 2
        require(declarator != null && (playerRenderer || target)) {
            "26.1.2 AddLayers answers 26.1.2 renderers; only a single PlayerRenderer local, or a LivingEntityRenderer local with its entity " +
                "and model type arguments, initialised by this call has a layer transport: $call"
        }
        val views = vanillaTypes?.map { viewOf(it.nameAsString) }?.distinct() ?: listOf(View.PLAYER)
        val skinAction = if (vanillaTypes == null) bindSkin(unit, call.getArgument(0), event) else null
        val method = call.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
            ?: throw IllegalArgumentException("AddLayers#${call.nameAsString} outside a method: $call")
        val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == declarator.nameAsString && localDeclaration(it) === declarator }
        val layers = mutableListOf<Pair<MethodCallExpr, ObjectCreationExpr>>()
        val parents = java.util.Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
        val what = when {
            vanillaTypes == null -> "the 26.1.2 player renderer of `${call.getArgument(0)}`"
            vanillaTypes.size == 1 -> "the 26.1.2 renderer of `${vanillaTypes.single()}`"
            else -> "the 26.1.2 renderers of ${vanillaTypes.joinToString { "`$it`" }} (each type of the loop)"
        }
        for (use in uses) {
            val parent = use.parentNode.orElse(null)
            if (parent is BinaryExpr && (parent.operator == BinaryExpr.Operator.EQUALS || parent.operator == BinaryExpr.Operator.NOT_EQUALS) &&
                (parent.left is NullLiteralExpr || parent.right is NullLiteralExpr)) continue
            if (parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "addLayer" && parent.arguments.size == 1) {
                val creation = layerCreation(parent, declarator.nameAsString) { argument -> localDeclaration(argument) === declarator }
                val index = creation.arguments.indexOfFirst { it is NameExpr && it.nameAsString == declarator.nameAsString && localDeclaration(it) === declarator }
                parents += creation.getArgument(index) as NameExpr
                layers += parent to creation
                for (view in views) adapted += Adapted(qualified(creation.type)!!, index, creation.arguments.size, unit,
                    ":${line(parent)}: `${creation.type.nameAsString}` is added to $what", view, all = false)
                continue
            }
            if (use in parents) continue
            if (target) {
                val helperCall = helperCall(use)
                if (helperCall != null) {
                    for (view in views) bindHelperUse(unit, helperCall, helperOf(helperCall), view, ":${line(helperCall)}: `${helperCall.nameAsString}` adds %s to $what", all = false)
                    continue
                }
            }
            throw IllegalArgumentException(if (playerRenderer) "The 26.1.2 player renderer is no 1.21.1 PlayerRenderer; this use has no transport: ${parent ?: use}"
                else "The 26.1.2 renderer answered by $call has no transport for this use: ${parent ?: use}")
        }

        used = true
        val variable = declarator.nameAsString
        if (playerRenderer) {
            unitActions += {
                skinAction?.invoke()
                val skin = call.getArgument(0)
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression("${pkg()}.LegacyVanillaLayers"), "playerRenderer")
                call.replace(replacement)
                replacement.addArgument(event)
                replacement.addArgument(skin)
                declarator.setType(StaticJavaParser.parseClassOrInterfaceType(AVATAR_RENDERER))
                for ((add, creation) in layers) {
                    creation.arguments.first { it is NameExpr && it.nameAsString == variable && it in parents }
                        .replace(StaticJavaParser.parseExpression("${pkg()}.LegacyVanillaLayers.player($variable)"))
                    val wrapped = MethodCallExpr(StaticJavaParser.parseExpression("${pkg()}.LegacyVanillaLayers"), "addLayer")
                    add.replace(wrapped)
                    wrapped.addArgument(NameExpr(variable))
                    wrapped.addArgument(creation)
                }
            }
        } else {
            claims += declarator.type
            unitActions += {
                // The type delta renames run first: the arguments are read in their 26.1.2 (legacy) form.
                val arguments = (declarator.type as ClassOrInterfaceType).typeArguments.get().joinToString { it.toString() }
                skinAction?.invoke()
                val argument = call.getArgument(0)
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression("${pkg()}.LegacyVanillaLayers"),
                    if (vanillaTypes == null) "playerTarget" else "vanillaTarget")
                call.replace(replacement)
                replacement.addArgument(event)
                replacement.addArgument(argument)
                Neo2612EntityRendering.retypeLocal(declarator, StaticJavaParser.parseClassOrInterfaceType("${pkg()}.LegacyRenderLayerParent.Target<$arguments>"))
            }
        }
        unitActions += { dropImports(unit) }
    }

    /** The source layer created as the sole argument of [add], with the variable [name] once among its arguments. */
    private fun layerCreation(add: MethodCallExpr, name: String, denotes: (NameExpr) -> Boolean): ObjectCreationExpr {
        val creation = add.getArgument(0) as? ObjectCreationExpr
        require(creation != null && !creation.anonymousClassBody.isPresent) {
            "A layer added to a 26.1.2 renderer must be a source layer created in the addLayer call: $add"
        }
        val type = qualified(creation.type)
        require(type != null && type in declarations) { "Only a source layer has a vanilla renderer layer transport: $creation" }
        val parents = creation.arguments.filter { it is NameExpr && it.nameAsString == name && denotes(it) }
        require(parents.size == 1) { "The renderer must be the layer's parent argument, once: $creation" }
        return creation
    }

    /** The helper call taking [use] as its sole argument, directly or through Objects.requireNonNull(use). */
    private fun helperCall(use: NameExpr): MethodCallExpr? {
        var argument: Expression = use
        val parent = use.parentNode.orElse(null) as? MethodCallExpr ?: return null
        var call: MethodCallExpr = parent
        if (parent.nameAsString == "requireNonNull" && parent.arguments.size == 1 && parent.getArgument(0) === use &&
            runCatching { Neo2612Resolution.method(parent, types).declaringType().qualifiedName }.getOrNull() == "java.util.Objects") {
            argument = parent
            call = parent.parentNode.orElse(null) as? MethodCallExpr ?: return null
        }
        if (call.arguments.size != 1 || call.getArgument(0) !== argument) return null
        if (call.scope.map { it !is ThisExpr && it !is TypeExpr && it !is NameExpr }.orElse(false)) return null
        return call
    }

    /**
     * The layer helper a call or method reference names: the one method of the name in the class it addresses whose only
     * parameter is a 1.21.1 LivingEntityRenderer (Java picks it for a living renderer argument: no other one-parameter
     * overload taking a living renderer can be more specific).
     */
    private fun helperOf(reference: Node): MethodDeclaration {
        val (name, scope) = when (reference) {
            is MethodCallExpr -> reference.nameAsString to reference.scope.orElse(null)
            is MethodReferenceExpr -> reference.identifier to reference.scope
            else -> throw IllegalStateException(reference.toString())
        }
        val owner = when (scope) {
            null, is ThisExpr -> reference.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            is TypeExpr -> qualified(scope.type)?.let { declarations[it]?.second }
            is NameExpr -> runCatching { scope.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()?.let { declarations[it]?.second }
                ?: runCatching { StaticJavaParser.parseClassOrInterfaceType(scope.nameAsString) }.getOrNull()?.let { type ->
                    reference.findAncestor(CompilationUnit::class.java).orElse(null)?.let { unit ->
                        unit.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull { it.nameAsString == type.nameAsString } } }
            else -> null
        } ?: throw IllegalArgumentException("A layer helper must be a method of a source class: $reference")
        val candidates = owner.methods.filter { method -> method.nameAsString == name && method.parameters.size == 1 &&
            qualified(method.getParameter(0).type) == LIVING_RENDERER }
        require(candidates.size == 1) { "Cannot prove the layer helper $name taking a living renderer in ${owner.nameAsString}: $reference" }
        return candidates.single()
    }

    /**
     * A use of a layer helper by a site of [view]: the helper's parameter must only take source layers made with it, and the
     * helper must be private (its references are all in this unit and are checked to be bound sites).
     */
    private fun bindHelperUse(unit: CompilationUnit, reference: Node, method: MethodDeclaration, view: View, text: String, all: Boolean) {
        val helper = helpers.getOrPut(method) {
            require(method.isPrivate && method.parameters.size == 1) {
                "A layer helper given 26.1.2 renderers must be a private one-parameter method: ${method.declarationAsString}"
            }
            val parameter = method.getParameter(0)
            require((parameter.type as? ClassOrInterfaceType)?.typeArguments?.orElse(null)?.size == 2) {
                "The layer helper's living renderer parameter needs its entity and model type arguments: ${method.declarationAsString}"
            }
            val body = method.body.orElse(null) ?: throw IllegalArgumentException("A layer helper needs a body: ${method.declarationAsString}")
            val layers = mutableListOf<Pair<MethodCallExpr, ObjectCreationExpr>>()
            val parents = java.util.Collections.newSetFromMap(IdentityHashMap<NameExpr, Boolean>())
            val uses = body.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString && parameterOf(it) === parameter }
            for (use in uses) {
                val parent = use.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "addLayer" && parent.arguments.size == 1) {
                    val creation = layerCreation(parent, parameter.nameAsString) { argument -> parameterOf(argument) === parameter }
                    parents += creation.arguments.first { it is NameExpr && it.nameAsString == parameter.nameAsString && parameterOf(it) === parameter } as NameExpr
                    layers += parent to creation
                    continue
                }
                if (use in parents) continue
                throw IllegalArgumentException("The layer helper's renderer is a 26.1.2 renderer; this use has no transport: ${parent ?: use}")
            }
            claims += parameter.type
            val methodUnit = method.findAncestor(CompilationUnit::class.java).orElse(unit)
            actions.getOrPut(methodUnit) { mutableListOf() } += {
                // The type delta renames run first: the arguments are read in their 26.1.2 (legacy) form.
                val arguments = (parameter.type as ClassOrInterfaceType).typeArguments.get().joinToString { it.toString() }
                parameter.setType(StaticJavaParser.parseClassOrInterfaceType("${pkg()}.LegacyRenderLayerParent.Target<$arguments>"))
            }
            Helper(parameter, layers)
        }
        helperReferences += reference
        val names = helper.layers.joinToString { "`${it.second.type.nameAsString}`" }
        for ((add, creation) in helper.layers) {
            adapted += Adapted(qualified(creation.type)!!, creation.arguments.indexOfFirst { argument ->
                argument is NameExpr && argument.nameAsString == helper.parameter.nameAsString && parameterOf(argument) === helper.parameter },
                creation.arguments.size, unit, text.replace("%s", names) + " (`${method.nameAsString}`:${line(add)})", view, all)
        }
    }

    /** Every reference of a layer helper in [unit] must be a bound site (the helper is private to its class). */
    private fun checkHelperReferences(unit: CompilationUnit) {
        val bound = helpers.keys.filter { it.findAncestor(CompilationUnit::class.java).orElse(null) === unit }
        for (method in bound) {
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != method.nameAsString || reference in helperReferences) continue
                throw IllegalArgumentException("A method reference to the layer helper ${method.nameAsString} outside a layer target site: $reference")
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != method.nameAsString || call.arguments.size != 1 || call in helperReferences) continue
                val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
                    ?: throw IllegalArgumentException("Cannot prove that $call is not the layer helper given 26.1.2 renderers")
                require(resolved.getParam(0).type.let { !it.isReferenceType || it.asReferenceType().qualifiedName != LIVING_RENDERER }) {
                    "The layer helper ${method.nameAsString} is called outside a layer target site: $call"
                }
            }
        }
    }

    /**
     * `event.getEntityTypes().stream().map(event::getRenderer).filter(LivingEntityRenderer.class::isInstance)
     * .map(LivingEntityRenderer.class::cast).forEach(Owner::helper)`: the layer targets of every living renderer.
     */
    private fun bindTypeStream(unit: CompilationUnit, call: MethodCallExpr) {
        val event = call.scope.orElse(null) as? NameExpr
            ?: throw IllegalArgumentException("AddLayers#getEntityTypes needs a plain event variable as its receiver: $call")
        fun next(node: Expression, name: String, arity: Int): MethodCallExpr? = (node.parentNode.orElse(null) as? MethodCallExpr)
            ?.takeIf { it.scope.orElse(null) === node && it.nameAsString == name && it.arguments.size == arity }
        fun classReference(argument: Expression?, identifier: String) = (argument as? MethodReferenceExpr)?.let { reference ->
            reference.identifier == identifier && (reference.scope as? ClassExpr)?.let { qualified(it.type) } == LIVING_RENDERER } == true
        val failure = "AddLayers#getEntityTypes answers 26.1.2 entity types; only `getEntityTypes().stream().map(event::getRenderer)" +
            ".filter(LivingEntityRenderer.class::isInstance).map(LivingEntityRenderer.class::cast).forEach(Owner::helper)` with a layer helper " +
            "has a layer transport: $call"
        val stream = next(call, "stream", 0) ?: throw IllegalArgumentException(failure)
        val map = next(stream, "map", 1)
        val renderer = map?.getArgument(0) as? MethodReferenceExpr
        require(renderer != null && renderer.identifier == "getRenderer" && denotes(renderer, renderer.scope, event)) { failure }
        val filter = next(map, "filter", 1)?.takeIf { classReference(it.getArgument(0), "isInstance") } ?: throw IllegalArgumentException(failure)
        val cast = next(filter, "map", 1)?.takeIf { classReference(it.getArgument(0), "cast") } ?: throw IllegalArgumentException(failure)
        val forEach = next(cast, "forEach", 1)?.takeIf { it.parentNode.orElse(null) is ExpressionStmt } ?: throw IllegalArgumentException(failure)
        val reference = forEach.getArgument(0) as? MethodReferenceExpr ?: throw IllegalArgumentException(failure)
        bindHelperUse(unit, reference, helperOf(reference), View.OPAQUE,
            ":${line(forEach)}: `${reference.identifier}` adds %s to every living renderer of AddLayers", all = true)
        used = true
        claims += cast
        actions.getOrPut(unit) { mutableListOf() } += {
            val replacement = MethodCallExpr(StaticJavaParser.parseExpression("${pkg()}.LegacyVanillaLayers"), "livingTargets")
            cast.replace(replacement)
            replacement.addArgument(event)
        }
    }

    /**
     * The skin argument of getSkin: a PlayerSkin.Model constant becomes the PlayerModelType constant of the same name; a
     * for-each variable over the same event's getSkins(), or the parameter of a lambda given to the same event's
     * `getSkins().forEach`, used only as getSkin arguments is retyped PlayerModelType (an implicitly typed lambda parameter
     * takes the 26.1.2 element type by itself).
     */
    private fun bindSkin(unit: CompilationUnit, skin: Expression, event: NameExpr): (() -> Unit)? {
        if (skin is FieldAccessExpr) {
            // An enum constant resolves as a value of its enum type.
            val constant = runCatching { skin.resolve() }.getOrNull()
            require(constant != null && constant.isEnumConstant && runCatching { constant.type.describe() }.getOrNull() == SKIN_MODEL &&
                skin.nameAsString in setOf("WIDE", "SLIM")) {
                "Only a PlayerSkin.Model constant or a getSkins() loop variable selects a 26.1.2 player renderer: $skin"
            }
            return { skin.replace(StaticJavaParser.parseExpression("$MODEL_TYPE.${skin.nameAsString}")) }
        }
        val name = skin as? NameExpr ?: throw IllegalArgumentException("Only a PlayerSkin.Model constant or a getSkins() loop variable selects a 26.1.2 player renderer: $skin")
        fun skins(iterable: Expression?) = iterable is MethodCallExpr && iterable.nameAsString == "getSkins" && iterable.arguments.isEmpty() &&
            (iterable.scope.orElse(null) as? NameExpr)?.let { sameVariable(it, event) } == true &&
            runCatching { Neo2612Resolution.method(iterable, types).declaringType().qualifiedName }.getOrNull() == ADD_LAYERS
        fun skinUsesOnly(scope: Node, denotes: (NameExpr) -> Boolean, what: String) {
            val uses = scope.findAll(NameExpr::class.java).filter { it.nameAsString == name.nameAsString && denotes(it) }
            require(uses.all { use -> (use.parentNode.orElse(null) as? MethodCallExpr)?.let { it.nameAsString == "getSkin" && it.arguments.size == 1 &&
                    runCatching { Neo2612Resolution.method(it, types).declaringType().qualifiedName }.getOrNull() == ADD_LAYERS } == true }) {
                "A getSkins() $what used other than as a getSkin argument has no 26.1.2 PlayerModelType transport: $name"
            }
        }
        val parameter = parameterOf(name)
        val lambda = parameter?.parentNode?.orElse(null) as? LambdaExpr
        if (lambda != null) {
            val forEach = lambda.parentNode.orElse(null) as? MethodCallExpr
            require(lambda.parameters.size == 1 && forEach != null && forEach.nameAsString == "forEach" && forEach.arguments.size == 1 &&
                forEach.getArgument(0) === lambda && skins(forEach.scope.orElse(null))) {
                "Only a PlayerSkin.Model constant, a getSkins() loop variable or a getSkins().forEach lambda parameter of the same event selects a 26.1.2 player renderer: $skin"
            }
            skinUsesOnly(lambda.body, { parameterOf(it) === parameter }, "lambda parameter")
            if (parameter.type is com.github.javaparser.ast.type.UnknownType) return null
            require(qualified(parameter.type) == SKIN_MODEL) { "The getSkins().forEach lambda parameter must be a PlayerSkin.Model: $parameter" }
            return { parameter.setType(StaticJavaParser.parseClassOrInterfaceType(MODEL_TYPE)) }
        }
        val declarator = localDeclaration(name)
        val loop = declarator?.parentNode?.orElse(null)?.parentNode?.orElse(null) as? ForEachStmt
        require(loop != null && skins(loop.iterable) && qualified(declarator.type) == SKIN_MODEL) {
            "Only a PlayerSkin.Model constant or a getSkins() loop variable of the same event selects a 26.1.2 player renderer: $skin"
        }
        skinUsesOnly(loop.body, { localDeclaration(it) === declarator }, "loop variable")
        // Several getSkin calls may share the loop variable; retyping it twice is harmless.
        return { declarator.setType(StaticJavaParser.parseClassOrInterfaceType(MODEL_TYPE)) }
    }

    /** The 1.21.1 PlayerRenderer and PlayerSkin imports once no reference of the unit names them. */
    private fun dropImports(unit: CompilationUnit) {
        fun named(simple: String) = unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString == simple }
        unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString in setOf(PLAYER_RENDERER, PLAYER_SKIN) &&
            !named(it.nameAsString.substringAfterLast('.')) }
    }

    /**
     * An adapted layer: a direct 1.21.1 RenderLayer subclass (or, given only player renderers, StuckInBodyLayer subclass: the
     * generated LegacyStuckInBodyLayer on the player model view) with its two type arguments, whose constructors of each site's
     * arity pass the parent parameter as `super(parent)`'s argument and use it nowhere else; it reads no dispatcher camera and
     * asks for no texture but its render entity's (none at all on a vanilla mob renderer), and on a renderer without a 1.21.1
     * model view uses the parent model only in type tests against source classes. A parent parameter typed as a renderer
     * becomes the legacy parent.
     */
    private fun bindLayer(unit: CompilationUnit, declaration: ClassOrInterfaceDeclaration, sites: List<Adapted>) {
        val superclass = declaration.extendedTypes.singleOrNull()
        val base = superclass?.let { qualified(it) }
        // A 1.21.1 StuckInBodyLayer (a player model layer) is the generated LegacyStuckInBodyLayer, on the player model view.
        val stuck = base == STUCK_IN_BODY_LAYER && sites.all { it.view == View.PLAYER }
        // A Curios 9.2.3 CuriosLayer subclass replacing its render is the plain 1.21.1 layer it declares (Neo2612CuriosClientContracts).
        val curiosLayer = curios?.rebased(declaration) == true
        val rawRenderLayer = superclass != null && base == Neo2612EntityRendering.RENDER_LAYER && superclass.typeArguments.isEmpty
        require(superclass != null && (base == Neo2612EntityRendering.RENDER_LAYER || stuck || curiosLayer) &&
            (rawRenderLayer || superclass.typeArguments.map { it.size == 2 }.orElse(false))) {
            "A layer added to a 26.1.2 vanilla renderer must extend the 1.21.1 RenderLayer (or, on the player renderer, StuckInBodyLayer) with its " +
                "entity and model arguments: ${declaration.nameAsString}"
        }
        val unitActions = actions.getOrPut(unit) { mutableListOf() }
        if (rawRenderLayer) {
            claims += superclass!!
            val rawRender = declaration.methods.singleOrNull { it.nameAsString == "render" && it.parameters.size == 10 && !it.isStatic }
            val entityParam = rawRender?.getParameter(3)?.takeIf { qualified(it.type) == Neo2612EntityRendering.ENTITY }
            unitActions += {
                declaration.extendedTypes.single().setTypeArguments(
                    StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.entity.LivingEntity"),
                    StaticJavaParser.parseClassOrInterfaceType("${modelBasePkg()}.LegacyEntityModel<net.minecraft.world.entity.LivingEntity>")
                )
                entityParam?.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.world.entity.LivingEntity"))
            }
            for (field in declaration.fields) {
                for (v in field.variables) {
                    val fType = v.type as? ClassOrInterfaceType ?: continue
                    if (qualified(fType) == Neo2612EntityRendering.RENDER_LAYER_PARENT && fType.typeArguments.isEmpty) {
                        claims += fType
                    }
                }
            }
        }
        // A layer of a vanilla mob renderer reaches its parent only through RenderLayer (getParentModel, getTextureLocation).
        val mob = sites.any { it.view != View.PLAYER }
        // Parent fields handing the layer's parent to curio renderers, or dead write-only parent fields never read.
        val unusedParentFields = declaration.fields.filter { it.isPrivate }.flatMap { it.variables }.filter { v ->
            qualified(v.type) == Neo2612EntityRendering.RENDER_LAYER_PARENT &&
                declaration.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == v.nameAsString }.all { fa ->
                    fa.scope is ThisExpr && (fa.parentNode.orElse(null) as? AssignExpr)?.let { it.target === fa } == true
                } &&
                declaration.findAll(NameExpr::class.java).none { ne ->
                    ne.nameAsString == v.nameAsString && localDeclaration(ne) == null && parameterOf(ne) == null
                }
        }.map { it.nameAsString }.toSet()
        val forwarding = curios?.forwardingFields(declaration).orEmpty() + unusedParentFields
        if (curios?.forwardingFields(declaration).orEmpty().isNotEmpty()) {
            require(sites.none { it.view == View.OPAQUE || it.all }) {
                "${declaration.nameAsString} hands its parent to curio renderers and is added to renderers without a 1.21.1 model view, " +
                    "where their use of the parent model is not proven"
            }
            if (mob) curios!!.requireParentModelOnly(declaration.nameAsString)
        }
        val retyped = java.util.Collections.newSetFromMap(IdentityHashMap<Parameter, Boolean>())
        for ((index, arity) in sites.map { it.index to it.arity }.distinct()) {
            val constructors = declaration.constructors.filter { it.parameters.size == arity }
            require(constructors.isNotEmpty()) { "${declaration.nameAsString} has no constructor of the site's arity $arity" }
            for (constructor in constructors) {
                val parameter = constructor.getParameter(index)
                val type = qualified(parameter.type)
                // The adapter checks that the layer holds the parent it was made with: RenderLayer's constructor must receive it.
                requirePassedToSuper(constructor, parameter, only = mob || type != Neo2612EntityRendering.RENDER_LAYER_PARENT, forwarding)
                if (type == Neo2612EntityRendering.RENDER_LAYER_PARENT) {
                    val pType = parameter.type as? ClassOrInterfaceType
                    if (rawRenderLayer && pType != null && pType.typeArguments.isEmpty) {
                        claims += pType
                    }
                    continue
                }
                val renderer = type != null && (type == PLAYER_RENDERER || runCatching { (parameter.type.resolve().asReferenceType()).allAncestors
                    .any { it.qualifiedName == LIVING_RENDERER } }.getOrDefault(false) || type == LIVING_RENDERER)
                require(renderer) { "The parent parameter of ${declaration.nameAsString} is neither a layer parent nor a renderer: $parameter" }
                if (retyped.add(parameter)) unitActions += {
                    val arguments = if (rawRenderLayer) "net.minecraft.world.entity.LivingEntity, ${modelBasePkg()}.LegacyEntityModel<net.minecraft.world.entity.LivingEntity>"
                        else declaration.extendedTypes.single().typeArguments.get().joinToString { it.toString() }
                    parameter.setType(StaticJavaParser.parseClassOrInterfaceType("${pkg()}.LegacyRenderLayerParent<$arguments>"))
                }
            }
        }
        if (retyped.isNotEmpty()) unitActions += { dropImports(unit) }
        for (call in declaration.findAll(MethodCallExpr::class.java)) {
            require(call.nameAsString != "cameraOrientation") {
                "${declaration.nameAsString} is added to a 26.1.2 vanilla renderer, whose layers receive no camera state, and reads the dispatcher camera: $call"
            }
            if (call.nameAsString != "getTextureLocation" || call.arguments.size != 1) continue
            if (call.scope.map { it !is ThisExpr && it !is SuperExpr }.orElse(false)) continue
            require(!mob) {
                "${declaration.nameAsString} is added to a 26.1.2 vanilla mob renderer, whose 26.1.2 textures are not the 1.21.1 ones, and asks for its texture: $call"
            }
            val render = call.findAncestor(MethodDeclaration::class.java).orElse(null)
            val entity = render?.takeIf { it.nameAsString == "render" && it.parameters.size == 10 }?.getParameter(3)
            val argument = call.getArgument(0) as? NameExpr
            require(entity != null && argument != null && argument.nameAsString == entity.nameAsString && parameterOf(argument) === entity) {
                "${declaration.nameAsString} is added to a 26.1.2 vanilla renderer, which answers textures for the entity it draws only: $call"
            }
        }
        if (sites.any { it.view == View.OPAQUE }) requireTypeTestsOnly(declaration)
        if (sites.any { it.all }) requireCrossModInputs(declaration)
        for (site in sites) if (site.all) crossModNotes += site.site to (site.text + CROSS_MOD_NOTE)
        for (site in sites) notes += site.site to (site.text + when (site.view) {
            View.PLAYER -> ", wrapped as a 26.1.2 layer (LegacyVanillaLayers): it runs after the 26.1.2 vanilla layers as in 1.21.1, with the " +
                "1.21.1 animation inputs, and its parent model is the 1.21.1 player model (mesh, parts, cloak) posed and shown as the 26.1.2 player " +
                "model is, so the body follows 26.1.2 vanilla animation and the 26.1.2 slim arm offset; the 26.1.2 mannequin renderers get no " +
                "layer, as 1.21.1 had no mannequins, and the 1.21.1 ear pose another player's Deadmau5 layer left on the shared model is not carried"
            View.ARMOR_STAND -> ", wrapped as a 26.1.2 layer (LegacyVanillaLayers): it runs after the 26.1.2 vanilla layers as in 1.21.1, at the " +
                "1.21.1 armor stand model transform (1.21.1 ArmorStandRenderer.setupRotations, recomputed from the pose 26.1.2 starts its submit " +
                "from) with the 1.21.1 animation inputs, and its parent model is the 1.21.1 armor stand model posed by the 1.21.1 code; a project " +
                "renderer replacing the vanilla one takes it as in 1.21.1, and another mod's replacement stops AddLayers with an error"
            View.HUMANOID -> " (a project renderer takes it as in 1.21.1), wrapped as a 26.1.2 layer of the 26.1.2 vanilla renderer " +
                "(LegacyVanillaLayers): it runs after the 26.1.2 vanilla layers as in 1.21.1, at the model transform of the 1.21.1 renderer of the " +
                "type (its setupRotations, scale, flip and isShaking, recomputed from the pose 26.1.2 starts its submit from) with the 1.21.1 " +
                "animation inputs, and its parent model is the 1.21.1 model of that renderer (the 1.21.1 ZombieModel, SkeletonModel, " +
                "ZombieVillagerModel or PiglinModel mesh, the zombified piglin's hidden right ear) posed by the 1.21.1 code; a baby's 1.21.1 " +
                "model is the adult mesh drawn at the 1.21.1 young scale, where the 26.1.2 vanilla body is a separate baby mesh (a 26.1.2 " +
                "vanilla change); another mod's replacement of the vanilla renderer stops AddLayers with an error"
            View.OPAQUE -> " (a project renderer takes it as in 1.21.1), wrapped as a 26.1.2 layer of the 26.1.2 vanilla renderer of a 1.21.1 " +
                "vanilla living type (LegacyVanillaLayers): it runs after the 26.1.2 vanilla layers as in 1.21.1, at the model transform of the 1.21.1 " +
                "renderer of the type (its setupRotations, scale, flip and isShaking, recomputed from the pose 26.1.2 starts its submit from) with " +
                "the 1.21.1 animation inputs and bob (Chicken, Parrot, Squid and Wolf override it), and its parent model is the 1.21.1 armor stand " +
                "model or an opaque model, which the layer only type-tests against project model classes" +
                (if (site.all) "; the 26.1.2 vanilla types 1.21.1 did not have ($ADDED_TYPES) get no layer, as 1.21.1 had no such type; " +
                    "another mod's living renderer (or another mod's replacement of a vanilla one) takes it at that renderer's 26.1.2 layer pose " +
                    "(see the cross-mod note)"
                else "; another mod's replacement of the vanilla renderer stops AddLayers with an error, since its 1.21.1 hooks are unknown")
        })
    }

    /**
     * A layer of a layer target stream also runs on every living renderer of another mod (or another mod's replacement of a
     * vanilla renderer), whose 26.1.2 renderer is that mod's own definition of how its entities render in 26.1.2: it gets that
     * renderer's 26.1.2 layer pose and packed light, the state's ageInTicks as its bob and the opaque parent model. Its render
     * may read no other renderer-computed input: not the limb swing, limb swing amount, head yaw or head pitch it is passed
     * (the type tests and the texture are checked as for every opaque view).
     */
    private fun requireCrossModInputs(declaration: ClassOrInterfaceDeclaration) {
        val renders = declaration.methods.filter { it.nameAsString == "render" && it.parameters.size == 10 && !it.isStatic }
        val render = renders.singleOrNull()?.takeIf { it.body.isPresent }
            ?: throw IllegalArgumentException("${declaration.nameAsString} is added to other mods' living renderers and needs its own 1.21.1 render body")
        for ((index, input) in listOf(4 to "limb swing", 5 to "limb swing amount", 8 to "head yaw", 9 to "head pitch")) {
            val parameter = render.getParameter(index)
            val reads = render.body.get().findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString && parameterOf(it) === parameter }
            require(reads.isEmpty()) {
                "${declaration.nameAsString} is added to every living renderer, including other mods' (whose 26.1.2 renderer gives only its layer " +
                    "pose, light and ageInTicks), and reads the $input its 1.21.1 renderer computed: ${reads.first().parentNode.orElse(reads.first())}"
            }
        }
    }

    /**
     * A layer given a renderer without a 1.21.1 model view: every getParentModel() of it is the operand of an instanceof test
     * against a source class (a 1.21.1 vanilla model was never one), and it takes no method reference to getParentModel.
     */
    private fun requireTypeTestsOnly(declaration: ClassOrInterfaceDeclaration) {
        for (call in declaration.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getParentModel" || call.arguments.isNonEmpty) continue
            val parent = call.parentNode.orElse(null)
            // Direct overlay pass (`this.getParentModel().renderToBuffer(...)`) draws through the posed 26.1.2 model.
            val overlayDraw = parent is MethodCallExpr && parent.scope.orElse(null) === call &&
                parent.nameAsString == "renderToBuffer" && parent.arguments.size in setOf(4, 5) &&
                call.scope.map { scope -> scope is ThisExpr || scope is SuperExpr }.orElse(true)
            if (overlayDraw) continue
            val test = parent as? InstanceOfExpr
            val target = test?.takeIf { it.expression === call && call.scope.map { scope -> scope is ThisExpr || scope is SuperExpr }.orElse(true) }
                ?.let { qualified(it.type) }?.let { declarations[it]?.second }
            require(target != null && !target.isInterface) {
                "${declaration.nameAsString} is added to 26.1.2 vanilla renderers without a 1.21.1 model view and reads their parent model " +
                    "other than in a type test against a project model class: $call"
            }
        }
        require(declaration.findAll(MethodReferenceExpr::class.java).none { it.identifier == "getParentModel" }) {
            "${declaration.nameAsString} is added to 26.1.2 vanilla renderers without a 1.21.1 model view and refers to getParentModel"
        }
    }

    /** The constructor hands [parameter] to RenderLayer as super(parameter); with [only], it uses it nowhere else. */
    private fun requirePassedToSuper(constructor: ConstructorDeclaration, parameter: Parameter, only: Boolean, forwarding: Set<String> = emptySet()) {
        val first = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
        val passed = first != null && !first.isThis && first.arguments.size == 1 &&
            (first.getArgument(0) as? NameExpr)?.let { it.nameAsString == parameter.nameAsString && parameterOf(it) === parameter } == true
        require(passed) { "The layer constructor must hand its parent parameter to RenderLayer as super(${parameter.nameAsString}): ${constructor.declarationAsString}" }
        // `this.f = parent` into a parent field that only forwards the parent to curio renderers (whose use of it is checked).
        val uses = constructor.body.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString && parameterOf(it) === parameter }
            .filterNot { use -> (use.parentNode.orElse(null) as? AssignExpr)?.let { assign -> assign.value === use &&
                (assign.target as? FieldAccessExpr)?.let { it.scope is ThisExpr && it.nameAsString in forwarding } == true } == true }
        require(!only || uses.size == 1) { "The layer's parent parameter must reach only RenderLayer's constructor: ${constructor.declarationAsString}" }
    }
}
