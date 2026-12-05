package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap

/**
 * 1.21.1 immediate block entity renderers become 26.1.2 extract/submit renderers through a
 * generated interface that runs the unchanged source render body at submission time. Legacy
 * item rendering inside such a renderer is bound to the same submission; item rendering
 * anywhere else keeps its source shape, which cannot link against 26.1.2.
 */
/** The target item model type the resources pass binds legacy `builtin/entity` item models to. */
class Neo2612LegacyItemModels {
    @Volatile var type: String? = null
    /**
     * Item registration names (of the project namespace) whose item a library replica supplies a custom renderer
     * (Neo2612LibraryReplicas#customRendererHolderNames): their item models may reach the 1.21.1 `builtin/entity` renderer
     * through a vanilla parent.
     */
    @Volatile var customRendererItems: Set<String> = emptySet()
}

class Neo2612BlockEntityRenderers(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver? = null) {
    private var renderers = false
    private var items = false
    private var itemModels = false
    private val dispatch = linkedSetOf<String>()
    private val anonymousDispatchOwners = sortedSetOf<String>()
    val customRendererItemNames = linkedSetOf<String>()
    private val blockExtensionDispatch = sortedSetOf<String>()
    private val genericBlockExtensionDispatch = mutableListOf<String>()
    /** Set when legacy item renderers are bound to a generated target item model type. */
    val legacyItemModelType: String? get() = if (itemModels) "${Neo2612Datagen().modId(project)}:modporter_legacy_item_renderer" else null
    /** Set when LegacyBlockEntityRenderer (and its submission Buffers) is generated. */
    val submissionBuffers: Boolean get() = renderers || items || itemModels
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val reprints = IdentityHashMap<CompilationUnit, MutableList<Expression>>()
    internal val cameraOrientations: Set<MethodCallExpr> get() = boundCameraOrientations
    private val boundCameraOrientations = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
    internal val transportedStaticItemCalls = Collections.newSetFromMap(IdentityHashMap<MethodCallExpr, Boolean>())
    /** Units whose renderer value types or renderer member uses have no transport, with the reason. */
    private val failures = IdentityHashMap<CompilationUnit, String>()
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.render" }
    private val createVirtual = Neo2612CreateVirtualBlockEntities(project)
    private var virtualBlockEntities = false

    private companion object {
        const val RENDERER = "net.minecraft.client.renderer.blockentity.BlockEntityRenderer"
        const val ITEM_RENDERER = "net.minecraft.client.renderer.entity.ItemRenderer"
        const val BUFFERS = "net.minecraft.client.renderer.MultiBufferSource"
        const val ITEM_STACK_RENDERER = "net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer"
        const val CLIENT_ITEM_EXTENSIONS = "net.neoforged.neoforge.client.extensions.common.IClientItemExtensions"
        const val ITEM = "net.minecraft.world.item.Item"
        const val BLOCK = "net.minecraft.world.level.block.Block"
        const val CLIENT_BLOCK_EXTENSIONS = "java.util.function.Consumer<net.neoforged.neoforge.client.extensions.common.IClientBlockExtensions>"
        const val DISPATCHER = "net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher"
        const val CREATE_SMART_RENDERER = "com.simibubi.create.foundation.blockEntity.renderer.SmartBlockEntityRenderer"
        const val CREATE_SAFE_RENDERER = "com.simibubi.create.foundation.blockEntity.renderer.SafeBlockEntityRenderer"
        const val CREATE_CUSTOM_ITEM_RENDERER = "com.simibubi.create.foundation.item.render.CustomRenderedItemModelRenderer"
        const val CREATE_SANDPAPER = "com.simibubi.create.content.equipment.sandPaper.SandPaperItemRenderer"
        val ITEM_RENDERER_OWNERS = setOf("net.minecraft.client.Minecraft", "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context")
        val RENDER = listOf("float", "com.mojang.blaze3d.vertex.PoseStack", BUFFERS, "int", "int")
        val RENDER_STATIC = listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.item.ItemDisplayContext", "int", "int",
            "com.mojang.blaze3d.vertex.PoseStack", BUFFERS, "net.minecraft.world.level.Level", "int")
        val RENDER_STATIC_HELD = listOf("net.minecraft.world.entity.LivingEntity", "net.minecraft.world.item.ItemStack",
            "net.minecraft.world.item.ItemDisplayContext", "boolean", "com.mojang.blaze3d.vertex.PoseStack", BUFFERS,
            "net.minecraft.world.level.Level", "int", "int", "int")
        val CREATE_SAFE_ITEM_RENDERERS = listOf(
            "content.kinetics.crafter.MechanicalCrafterRenderer", "content.processing.basin.BasinRenderer",
            "content.logistics.packager.PackagerRenderer", "content.logistics.depot.EjectorRenderer",
            "content.logistics.chute.ChuteRenderer", "content.logistics.chute.SmartChuteRenderer",
            "content.schematics.cannon.SchematicannonRenderer"
        ).map { "com.simibubi.create.$it" }.toSet()
        val GET_MODEL = listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.level.Level", "net.minecraft.world.entity.LivingEntity", "int")
    }

    /** A source class that implements the 1.21.1 renderer interface itself. */
    private fun legacyRenderer(type: ClassOrInterfaceDeclaration): Int = type.implementedTypes.indexOfFirst {
        it.nameAsString == RENDERER.substringAfterLast('.') && it.resolve().asReferenceType().qualifiedName == RENDERER
    }

    private fun isLegacyRender(method: MethodDeclaration): Boolean {
        if (method.nameAsString != "render" || method.parameters.size != 6 || method.isStatic) return false
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (legacyRenderer(owner) < 0) return false
        return method.parameters.drop(1).map { it.type.resolve().describe() } == RENDER
    }

    private fun parameterOf(expression: Expression): Parameter? = (expression as? NameExpr)?.let { name ->
        runCatching { name.resolve().toAst().orElse(null) }.getOrNull() as? Parameter
    }

    private fun reassigned(method: MethodDeclaration, parameter: Parameter) =
        method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.let(::parameterOf) === parameter } ||
            method.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.let(::parameterOf) === parameter }

    init {
        val legacyTypes = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val index = legacyRenderer(type)
            // 26.1.2 asks the renderer without a block entity (vanilla BeaconRenderer dropped the same
            // parameter); a source answer that never reads its block entity keeps its value.
            for (offScreen in type.methods.filter { it.nameAsString == "shouldRenderOffScreen" && it.parameters.size == 1 }) {
                val parameter = offScreen.getParameter(0)
                if (index < 0) {
                    if (offScreen.annotations.none { it.nameAsString in setOf("Override", "java.lang.Override") }) continue
                    val rendererArgument = runCatching {
                        type.resolve().allAncestors.firstOrNull { it.qualifiedName == RENDERER }
                            ?.typeParametersValues()?.singleOrNull()?.describe()
                    }.getOrNull() ?: continue
                    if (runCatching { parameter.type.resolve().describe() }.getOrNull() != rendererArgument) continue
                }
                val independent = offScreen.body.isPresent && offScreen.findAll(NameExpr::class.java).none { name ->
                        name.nameAsString == parameter.nameAsString && runCatching { name.resolve().toAst().orElse(null) }.getOrNull().let { it == null || it === parameter }
                    }
                if (!independent && index < 0) continue
                require(independent) {
                    "Block entity off-screen rendering query needs a target render-state contract: ${type.nameAsString}"
                }
                actions.getOrPut(unit) { mutableListOf() } += { offScreen.setParameters(com.github.javaparser.ast.NodeList()) }
            }
            if (index < 0) continue
            val implemented = type.implementedTypes[index]
            val argument = implemented.typeArguments.orElse(null)?.singleOrNull()
                ?: throw IllegalArgumentException("Raw block entity renderer needs a source block entity type: ${type.nameAsString}")
            require(type.isAbstract || type.methods.any(::isLegacyRender)) { "Block entity renderer has no source render body: ${type.nameAsString}" }
            val boundsDefaults = type.findAll(MethodCallExpr::class.java).mapNotNull { call ->
                val qualifier = call.scope.orElse(null) as? SuperExpr ?: return@mapNotNull null
                qualifier.takeIf {
                    call.nameAsString == "getRenderBoundingBox" && call.arguments.size == 1 &&
                        call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === type &&
                        qualifier.typeName.map { it.asString() in setOf(implemented.nameAsString, RENDERER) }.orElse(false)
                }
            }
            legacyTypes += type
            renderers = true
            actions.getOrPut(unit) { mutableListOf() } += {
                val replacement = StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyBlockEntityRenderer")
                replacement.setTypeArguments(com.github.javaparser.ast.NodeList(argument.clone()))
                type.implementedTypes[index] = replacement
                // Both platform versions inherit the same bounding-box default from the NeoForge extension.
                boundsDefaults.forEach { it.setTypeName(StaticJavaParser.parseName("$pkg.LegacyBlockEntityRenderer")) }
            }
        }
        bindRendererValues(units, legacyTypes)
        units.firstOrNull { unit -> unit.getClassByName("SmartBlockEntityRenderer").flatMap { it.fullyQualifiedName }
            .orElse(null) == CREATE_SMART_RENDERER }?.let(::bindCreateNameplateCamera)
        // 1.21.1 item stack renderers (BlockEntityWithoutLevelRenderer subclasses, named or anonymous).
        val itemBodies = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        fun extendsItemRenderer(type: ClassOrInterfaceType) = type.nameAsString == ITEM_STACK_RENDERER.substringAfterLast('.') &&
            runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_STACK_RENDERER
        for (unit in units) {
            unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { type -> type.extendedTypes.any(::extendsItemRenderer) }.forEach { itemBodies += it }
            unit.findAll(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent && extendsItemRenderer(it.type) }.forEach { itemBodies += it }
            if (unit.findAll(ClassOrInterfaceType::class.java).any(::extendsItemRenderer)) itemModels = true
        }
        fun renderByItem(method: MethodDeclaration) = method.nameAsString == "renderByItem" && method.parameters.size == 6 && !method.isStatic &&
            method.parentNode.orElse(null).let { it is Node && it in itemBodies } &&
            runCatching { method.parameters.map { it.type.resolve().describe() } }.getOrNull() == listOf("net.minecraft.world.item.ItemStack",
                "net.minecraft.world.item.ItemDisplayContext", "com.mojang.blaze3d.vertex.PoseStack", BUFFERS, "int", "int")
        // Items that supplied client extensions through the removed Item.initializeClient.
        val anonymousRendererCreations = Collections.newSetFromMap(IdentityHashMap<ObjectCreationExpr, Boolean>())
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString != "initializeClient" || method.parameters.size != 1 || method.isStatic) continue
            val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            val creation = method.parentNode.orElse(null) as? ObjectCreationExpr
            if (owner != null) {
                if (owner.resolve().allAncestors.none { it.qualifiedName == ITEM }) continue
                require(method.getParameter(0).type.resolve().describe() == "java.util.function.Consumer<$CLIENT_ITEM_EXTENSIONS>") {
                    "Item client extension hook needs a target registration contract: ${owner.nameAsString}.${method.declarationAsString}"
                }
                val chain = generateSequence(owner) { it.parentNode.orElse(null) as? ClassOrInterfaceDeclaration }.toList()
                require(method.isPublic && chain.all { it.isPublic } && chain.dropLast(1).all { it.isStatic } &&
                        chain.last().parentNode.orElse(null) is CompilationUnit) {
                    "Item client extension hook is not reachable from the target registration event: ${owner.nameAsString}"
                }
                itemModels = true
                dispatch += owner.resolve().qualifiedName
            } else if (creation != null && creation.anonymousClassBody.orElse(null)?.any { it === method } == true) {
                val baseType = runCatching { creation.type.resolve().asReferenceType() }.getOrNull() ?: continue
                if (baseType.qualifiedName != ITEM && baseType.allAncestors.none { it.qualifiedName == ITEM }) continue
                require(method.getParameter(0).type.resolve().describe() == "java.util.function.Consumer<$CLIENT_ITEM_EXTENSIONS>") {
                    "Item client extension hook needs a target registration contract: $creation.${method.declarationAsString}"
                }
                val enclosing = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val chain = generateSequence(enclosing) { it.parentNode.orElse(null) as? ClassOrInterfaceDeclaration }.toList()
                require(method.isPublic && chain.isNotEmpty() && chain.last().parentNode.orElse(null) is CompilationUnit) {
                    "Anonymous item client extension hook is not reachable from the target registration event: ${creation.type}"
                }
                val pkgName = unit.packageDeclaration.map { it.nameAsString }.orElse("")
                val simpleChain = chain.asReversed().joinToString("$") { it.nameAsString }
                anonymousDispatchOwners += if (pkgName.isEmpty()) simpleChain else "$pkgName.$simpleChain"
                anonymousRendererCreations += creation
                itemModels = true
            } else continue
            val unitActions = actions.getOrPut(unit) { mutableListOf() }
            method.annotations.filter { it.nameAsString in setOf("Override", "java.lang.Override") }.forEach { annotation -> unitActions += { annotation.remove() } }
            for (statement in method.body.map { it.statements.toList() }.orElse(emptyList())) {
                val call = ((statement as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? MethodCallExpr) ?: continue
                if (call.nameAsString != "initializeClient" || call.scope.map { !it.isSuperExpr }.orElse(true)) continue
                // 1.21.1 Item.initializeClient was empty; a source parent's override stays a plain call.
                if (call.resolve().declaringType().qualifiedName == ITEM) unitActions += { statement.remove() }
            }
        }
        collectCustomRendererItemNames(units, anonymousRendererCreations)
        // Item extensions answering the removed custom-renderer query keep it on a target-side interface.
        for (unit in units) {
            val unitActions = actions.getOrPut(unit) { mutableListOf() }
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                val body = creation.anonymousClassBody.orElse(null) ?: continue
                if (creation.type.nameAsString != CLIENT_ITEM_EXTENSIONS.substringAfterLast('.') ||
                    runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != CLIENT_ITEM_EXTENSIONS) continue
                if (body.none { it is MethodDeclaration && it.nameAsString == "getCustomRenderer" && it.parameters.isEmpty() }) continue
                itemModels = true
                unitActions += { creation.setType(StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyClientItemExtensions")) }
                // The lexical printer does not observe a creation's type token; reprint it last.
                reprints.getOrPut(unit) { mutableListOf() } += creation
            }
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val index = type.implementedTypes.indexOfFirst { it.nameAsString == CLIENT_ITEM_EXTENSIONS.substringAfterLast('.') &&
                    runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() == CLIENT_ITEM_EXTENSIONS }
                if (index < 0 || type.methods.none { it.nameAsString == "getCustomRenderer" && it.parameters.isEmpty() }) continue
                itemModels = true
                unitActions += { type.implementedTypes[index] = StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyClientItemExtensions") }
            }
        }
        val calls = units.flatMap { unit -> unit.findAll(MethodCallExpr::class.java) }
        val pinnedCreate = Neo2612CreateSourceSnapshot().matches(project)
        val createBuffers = if (pinnedCreate) bindCreateSafeBuffers(units, calls, legacyTypes) else emptySet()
        if (pinnedCreate) {
            bindCreateBlockExtensions(units)
            bindCreateCustomRenderedItems(units)
            bindCreateValueBoxItem(units)
        } else {
            bindGenericBlockExtensions(units)
        }
        val createMethods = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        createBuffers.mapTo(createMethods) { it.parentNode.orElseThrow() }
        fun inLegacy(node: Node): Boolean {
            var current: Node? = node.parentNode.orElse(null)
            while (current != null) {
                if (current in legacyTypes || current in itemBodies || current in createMethods) return true
                current = current.parentNode.orElse(null)
            }
            return false
        }
        // Submission buffers: the migrated render parameters, and the parameters of static or
        // private helpers of a migrated renderer that every project call fills with such buffers.
        val proven = Collections.newSetFromMap(IdentityHashMap<Parameter, Boolean>())
        proven.addAll(createBuffers)
        val helpers = (legacyTypes + itemBodies.filterIsInstance<ClassOrInterfaceDeclaration>()).flatMap { type ->
            type.methods.filter { method -> !isLegacyRender(method) && !renderByItem(method) && (method.isStatic || method.isPrivate) } }
        legacyTypes.flatMap { it.methods.filter(::isLegacyRender) }.forEach { method -> if (!reassigned(method, method.getParameter(3))) proven += method.getParameter(3) }
        itemBodies.flatMap { body -> body.findAll(MethodDeclaration::class.java).filter(::renderByItem) }
            .forEach { method -> if (!reassigned(method, method.getParameter(3))) proven += method.getParameter(3) }
        val helperNames = helpers.map { it.nameAsString }.toSet()
        // Bind by qualified signature: a call in another file may resolve to the solver's own parse.
        val helperCalls = calls.filter { it.nameAsString in helperNames }.groupBy { call -> runCatching { call.resolve().qualifiedSignature }.getOrNull() }
        val referenced = units.flatMap { unit -> unit.findAll(MethodReferenceExpr::class.java) }.map { it.identifier }.toSet()
        var changed = true
        while (changed) {
            changed = false
            for (helper in helpers) {
                if (helper.nameAsString in referenced) continue
                val signature = runCatching { helper.resolve().qualifiedSignature }.getOrNull() ?: continue
                // An unresolvable call of the same name may be a hidden site; the helper then stays unproven.
                if (null in helperCalls.keys && helperCalls[null].orEmpty().any { it.nameAsString == helper.nameAsString }) continue
                val sites = helperCalls[signature].orEmpty()
                if (sites.isEmpty()) continue
                for ((index, parameter) in helper.parameters.withIndex()) {
                    if (parameter in proven || runCatching { parameter.type.resolve().describe() }.getOrNull() != BUFFERS || reassigned(helper, parameter)) continue
                    if (sites.all { site -> site.arguments.size == helper.parameters.size && parameterOf(site.getArgument(index)) in proven }) {
                        proven += parameter; changed = true
                    }
                }
            }
        }
        for (unit in units) {
            val unitActions = actions.getOrPut(unit) { mutableListOf() }
            var retainedItemRenderer = false
            var rewrittenItemRenderer = false
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                when (call.nameAsString) {
                    "getItemRenderer" -> {
                        if (call.arguments.isNonEmpty || !inLegacy(call) || call.resolve().declaringType().qualifiedName !in ITEM_RENDERER_OWNERS) continue
                        val scope = call.scope.orElse(null)
                        require(scope == null || scope.toString() in setOf("Minecraft.getInstance()", "net.minecraft.client.Minecraft.getInstance()") ||
                            scope is NameExpr || scope is ThisExpr) { "Item renderer receiver has evaluation effects that need a separate rule: $call" }
                        items = true
                        unitActions += { call.replace(StaticJavaParser.parseExpression("$pkg.LegacyItemRenderer.instance()")) }
                    }
                    "renderStatic" -> {
                        if (!inLegacy(call)) continue
                        val resolved = call.resolve()
                        if (resolved.declaringType().qualifiedName != ITEM_RENDERER) continue
                        val signature = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
                        val plainHeldCall = signature == RENDER_STATIC_HELD && parameterOf(call.getArgument(5)) in createBuffers
                        // The pinned PackagerRenderer passes no holder and uses the ordinary right-handed model.
                        if (plainHeldCall) {
                            require(call.getArgument(0).isNullLiteralExpr && call.getArgument(3).isBooleanLiteralExpr &&
                                !call.getArgument(3).asBooleanLiteralExpr().value &&
                                (7..8).all { parameterOf(call.getArgument(it)) != null }) {
                                "Create held item call depends on a holder, handed model or evaluation order: $call"
                            }
                            unitActions += { call.setArguments(NodeList(listOf(1, 2, 7, 8, 4, 5, 6, 9).map { call.getArgument(it) })) }
                        } else if (signature != RENDER_STATIC) continue
                        require(parameterOf(call.getArgument(5)) in proven) {
                            "Legacy item rendering needs the migrated block entity submission buffers: $call"
                        }
                        items = true
                    }
                    "getModel" -> {
                        if (call.arguments.size != 4 || !inLegacy(call)) continue
                        val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
                        if (resolved.declaringType().qualifiedName != ITEM_RENDERER) continue
                        // Only `getModel(...).isGui3d()` links against LegacyItemRenderer.Model; any other use
                        // of the 1.21.1 BakedModel result keeps a type 26.1.2 no longer has.
                        items = true
                    }
                    "renderItem" -> {
                        if (call.arguments.size != 5 || !inLegacy(call)) continue
                        val resolved = call.resolve()
                        if (resolved.declaringType().qualifiedName != DISPATCHER) continue
                        val scope = call.scope.orElse(null)
                        require(scope != null && (scope.toString() in setOf("Minecraft.getInstance().getBlockEntityRenderDispatcher()",
                                "net.minecraft.client.Minecraft.getInstance().getBlockEntityRenderDispatcher()") || scope is NameExpr ||
                                scope is FieldAccessExpr && scope.scope.isThisExpr)) {
                            "Block entity item renderer receiver has evaluation effects that need a separate rule: $call"
                        }
                        require(parameterOf(call.getArgument(2)) in proven) {
                            "Legacy block entity item rendering needs the migrated item submission buffers: $call"
                        }
                        itemModels = true
                        unitActions += {
                            val target = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyItemStackRenderer"), "renderBlockEntity")
                            call.replace(target)
                            call.arguments.toList().forEach { target.addArgument(it) }
                        }
                    }
                    "render" -> {
                        if (call.arguments.size != 6) continue
                        val declaration = runCatching { call.resolve().toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: continue
                        require(!isLegacyRender(declaration)) { "Direct legacy block entity rendering needs a target submission contract: $call" }
                    }
                }
            }
            for (reference in unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == ITEM_RENDERER.substringAfterLast('.') }) {
                if (runCatching { reference.resolve().asReferenceType().qualifiedName }.getOrNull() != ITEM_RENDERER) continue
                if (!inLegacy(reference)) { retainedItemRenderer = true; continue }
                rewrittenItemRenderer = true; items = true
                val target = "$pkg.LegacyItemRenderer"
                // Variable and parameter types may be lexical phantoms; replace through their owner.
                val variable = reference.findAncestor(com.github.javaparser.ast.body.VariableDeclarator::class.java).orElse(null)?.takeIf { it.type === reference }
                val parameter = reference.parentNode.orElse(null) as? Parameter
                val method = (reference.parentNode.orElse(null) as? MethodDeclaration)?.takeIf { it.type === reference }
                unitActions += {
                    when {
                        variable != null -> variable.setType(StaticJavaParser.parseClassOrInterfaceType(target))
                        parameter != null && parameter.type === reference -> parameter.setType(StaticJavaParser.parseClassOrInterfaceType(target))
                        method != null -> method.setType(StaticJavaParser.parseClassOrInterfaceType(target))
                        else -> reference.replace(StaticJavaParser.parseClassOrInterfaceType(target))
                    }
                }
            }
            if (rewrittenItemRenderer && !retainedItemRenderer) unit.imports.filter { it.nameAsString == ITEM_RENDERER }.forEach { imported -> unitActions += { imported.remove() } }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "getBlockEntityRenderDispatcher" && call.arguments.isEmpty()) {
                    val owner = runCatching {
                        if (types != null) Neo2612Resolution.method(call, types).declaringType().qualifiedName
                        else call.resolve().declaringType().qualifiedName
                    }.getOrNull()
                    if (owner == "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context") {
                        unitActions += { call.setName("blockEntityRenderDispatcher") }
                    }
                }
            }
            for (access in unit.findAll(FieldAccessExpr::class.java)) {
                if (access.nameAsString != "camera") continue
                val scope = access.scope
                if (scope !is NameExpr &&
                    !(scope is FieldAccessExpr && scope.scope.isThisExpr) &&
                    !(scope is MethodCallExpr && scope.nameAsString in setOf("getBlockEntityRenderDispatcher", "blockEntityRenderDispatcher") && scope.arguments.isEmpty())
                ) continue
                val scopeType = runCatching {
                    if (types != null) Neo2612Resolution.type(scope, types).asReferenceType().qualifiedName
                    else scope.calculateResolvedType().asReferenceType().qualifiedName
                }.getOrNull()
                if (scopeType == DISPATCHER) {
                    unitActions += {
                        check(access.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getMainCamera()")))
                    }
                }
            }
        }
        bindCreateSandpaperSubmission(units)
    }

    /** Prove the submission buffer flows from Create's final render entry through its virtual renderSafe hooks. */
    private fun bindCreateSafeBuffers(units: List<CompilationUnit>, calls: List<MethodCallExpr>,
                                      legacyTypes: Set<ClassOrInterfaceDeclaration>): Set<Parameter> {
        val base = legacyTypes.singleOrNull { it.fullyQualifiedName.orElse(null) == CREATE_SAFE_RENDERER } ?: return emptySet()
        val entry = base.getMethodsByName("render").single(::isLegacyRender)
        val hook = base.getMethodsByName("renderSafe").single()
        val dispatch = entry.findAll(MethodCallExpr::class.java).single { it.nameAsString == hook.nameAsString }
        require(entry.isFinal && hook.isAbstract && dispatch.resolve().qualifiedSignature == hook.resolve().qualifiedSignature &&
            dispatch.arguments.size == entry.parameters.size && dispatch.arguments.withIndex().all { (i, argument) ->
                parameterOf(argument) === entry.getParameter(i)
            } && !reassigned(entry, entry.getParameter(3))) { "Create's safe renderer does not forward its original native submission" }

        val types = units.flatMap { it.types.filterIsInstance<ClassOrInterfaceDeclaration>() }
            .filter { it.fullyQualifiedName.orElse(null) in CREATE_SAFE_ITEM_RENDERERS }
            .associateBy { it.nameAsString }
        require(types.size == CREATE_SAFE_ITEM_RENDERERS.size) { "Create's item renderer family is incomplete" }
        val proven = Collections.newSetFromMap(IdentityHashMap<Parameter, Boolean>())
        for (type in types.values) {
            val renderer = type.resolve().allAncestors.single { it.qualifiedName == CREATE_SAFE_RENDERER }
            val method = type.getMethodsByName("renderSafe").single()
            require(!method.isStatic && method.isProtected &&
                method.getParameter(0).type.resolve().describe() == renderer.typeParametersValues().single().describe() &&
                method.parameters.drop(1).map { it.type.resolve().describe() } == RENDER &&
                !reassigned(method, method.getParameter(3))) { "Create's safe render hook changed: ${method.declarationAsString}" }
            proven += method.getParameter(3)
        }
        val helpers = listOf(
            Triple("MechanicalCrafterRenderer", "renderItems", 1), Triple("ChuteRenderer", "renderItem", 2),
            Triple("BasinRenderer", "renderItem", 2), Triple("SchematicannonRenderer", "renderLaunchedBlocks", 1)
        )
        for ((owner, name, expectedCalls) in helpers) {
            val type = types.getValue(owner)
            val method = type.getMethodsByName(name).single()
            val buffer = method.parameters.single { it.type.resolve().describe() == BUFFERS }
            val index = method.parameters.indexOf(buffer)
            val signature = method.resolve().qualifiedSignature
            val sites = calls.filter { call -> call.nameAsString == name && call.arguments.size == method.parameters.size &&
                runCatching { call.resolve().qualifiedSignature }.getOrNull() == signature }
            require(sites.size == expectedCalls && sites.all { parameterOf(it.getArgument(index)) in proven } &&
                !reassigned(method, buffer)) { "Create item render helper does not receive just the native submission buffer: $signature" }
            proven += buffer
        }
        return proven
    }

    /** NeoForge 21.1's early client initialization called each registered block's virtual hook. */
    private fun bindCreateBlockExtensions(units: List<CompilationUnit>) {
        val types = units.flatMap { it.types.filterIsInstance<ClassOrInterfaceDeclaration>() }
        val hooks = types.flatMap { type -> type.getMethodsByName("initializeClient").filter { method ->
            method.parameters.size == 1 && method.getParameter(0).type.resolve().describe() == CLIENT_BLOCK_EXTENSIONS
        }.map { type to it } }
        val names = hooks.map { (type, _) -> type.resolve().qualifiedName }.toSet()
        require(hooks.size == 5 && names.size == hooks.size) { "Create's source block extension family is incomplete" }
        for ((owner, hook) in hooks) {
            val supers = owner.resolve().allAncestors.map { it.qualifiedName }.toSet()
            require(owner.isPublic && BLOCK in supers && supers.none { it in names }) {
                "Create's block extension hook is unreachable or shadows a second registered hook: ${owner.nameAsString}"
            }
            require(hook.isPublic && !hook.isStatic && hook.type.isVoidType && hook.body.isPresent) {
                "Create's block extension hook is not a public callback: ${hook.declarationAsString}"
            }
        }
        blockExtensionDispatch.addAll(names)
    }

    /** Non-Create 1.21.1 blocks overriding initializeClient(Consumer<IClientBlockExtensions>). */
    private fun bindGenericBlockExtensions(units: List<CompilationUnit>) {
        val hooks = mutableListOf<Triple<Int, String, MethodDeclaration>>()
        for (unit in units) {
            if (Neo2612EntityRendering.isMixinUnit(unit)) continue
            for (type in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                if (!type.isPublic) continue
                val initMethods = type.getMethodsByName("initializeClient")
                if (initMethods.isEmpty()) continue
                val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
                val ancestors = runCatching { resolved.allAncestors }.getOrDefault(emptyList())
                if (ancestors.none { it.qualifiedName == BLOCK }) continue
                for (method in initMethods) {
                    if (method.isStatic || !method.type.isVoidType || !method.body.isPresent) continue
                    if (method.parameters.size != 1) continue
                    if (runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() != CLIENT_BLOCK_EXTENSIONS) continue
                    hooks += Triple(ancestors.size, resolved.qualifiedName, method)
                }
            }
        }
        if (hooks.isEmpty()) return
        val seen = sortedSetOf<String>()
        val orderedNames = mutableListOf<String>()
        for ((_, fqn, method) in hooks.sortedWith(compareByDescending<Triple<Int, String, MethodDeclaration>> { it.first }.thenBy { it.second })) {
            if (seen.add(fqn)) orderedNames += fqn
            val unit = method.findCompilationUnit().orElseThrow()
            actions.getOrPut(unit) { mutableListOf() } += {
                method.annotations.removeIf { it.nameAsString.endsWith("Override") }
                method.removeModifier(Modifier.Keyword.PROTECTED)
                method.removeModifier(Modifier.Keyword.PRIVATE)
                if (!method.isPublic) method.addModifier(Modifier.Keyword.PUBLIC)
            }
        }
        genericBlockExtensionDispatch.addAll(orderedNames)
    }

    /**
     * The source custom item entry passes its submission buffer unchanged to its virtual render method. In SandPaper
     * the same Minecraft renderer local serves a native item submission and a legacy baked-model draw.
     */
    private fun bindCreateSandpaperSubmission(units: List<CompilationUnit>) {
        val sandpaper = units.asSequence()
            .mapNotNull { unit -> unit.getClassByName("SandPaperItemRenderer").orElse(null) }
            .singleOrNull { it.fullyQualifiedName.orElse(null) == CREATE_SANDPAPER } ?: return
        if (!Neo2612CreateSourceSnapshot().matches(project)) return
        val base = units.asSequence()
            .mapNotNull { unit -> unit.getClassByName("CustomRenderedItemModelRenderer").orElse(null) }
            .single { it.fullyQualifiedName.orElse(null) == CREATE_CUSTOM_ITEM_RENDERER }
        val entry = base.getMethodsByName("renderByItem").single()
        val dispatch = entry.findAll(MethodCallExpr::class.java).single { it.nameAsString == "render" && it.arguments.size == 8 }
        val child = sandpaper.getMethodsByName("render").single()
        require(sandpaper.extendedTypes.single().resolve().describe() == CREATE_CUSTOM_ITEM_RENDERER &&
            parameterOf(dispatch.getArgument(5)) === entry.getParameter(3) &&
            dispatch.resolve().declaringType().qualifiedName == CREATE_CUSTOM_ITEM_RENDERER &&
            child.parameters.map { it.type.resolve().describe() } == base.getMethodsByName("render").single().parameters.map { it.type.resolve().describe() }) {
            "Create sandpaper's source render submission changed"
        }
        val call = child.findAll(MethodCallExpr::class.java).single { it.nameAsString == "renderStatic" }
        val resolved = call.resolve()
        val receiver = call.scope.orElseThrow().asNameExpr().resolve().toAst().orElseThrow()
        val variable = when (receiver) {
            is com.github.javaparser.ast.body.VariableDeclarator -> receiver
            is VariableDeclarationExpr -> receiver.variables.single()
            else -> throw IllegalArgumentException("Create sandpaper renderer is no longer local: $call")
        }
        val initialize = variable.initializer.orElseThrow().asMethodCallExpr()
        require(initialize.nameAsString == "getItemRenderer" && initialize.arguments.isEmpty() &&
            initialize.resolve().declaringType().qualifiedName == "net.minecraft.client.Minecraft" &&
            initialize.scope.orElseThrow().toString() == "Minecraft.getInstance()" &&
            resolved.declaringType().qualifiedName == ITEM_RENDERER &&
            (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() } == RENDER_STATIC &&
            parameterOf(call.getArgument(5)) === child.getParameter(5)) {
            "Create sandpaper native item call no longer receives the migrated submission: $call"
        }
        transportedStaticItemCalls += call
        items = true
        actions.getOrPut(sandpaper.findCompilationUnit().orElseThrow()) { mutableListOf() } += {
            call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyItemRenderer.instance()"))
        }
    }

    /**
     * 1.21.1 `BlockEntityRenderer<A>` as the type of a renderer value (a field, parameter, local, return or type argument, e.g. a
     * library builder's renderer factory) is 26.1.2 `BlockEntityRenderer<A, ?>`: a 26.1.2 renderer of A with any render state, which
     * every renderer a 1.21.1 `BlockEntityRenderer<A>` held is in 26.1.2 (a migrated source renderer is a LegacyBlockEntityRenderer<A>,
     * a BlockEntityRenderer<A, LegacyBlockEntityRenderer.State<A>>; another renderer is its own 26.1.2 class). That keeps the value's
     * meaning only while the code calls no 1.21.1 renderer member on such a value, which is proven over every unit (members called on
     * a migrated renderer itself, inside its class, keep their own transport); a project interface extending the 1.21.1 renderer has none.
     * A refusal is the reason of its own unit (reported when the unit is planned), so other units keep their own reasons.
     */
    private fun bindRendererValues(units: List<CompilationUnit>, legacyTypes: Set<ClassOrInterfaceDeclaration>) {
        for (unit in units) {
            if (Neo2612EntityRendering.isMixinUnit(unit)) continue
            try {
                bindRendererValues(unit, legacyTypes)
            } catch (failure: IllegalArgumentException) {
                failures[unit] = failure.message ?: failure.toString()
            }
        }
    }

    private fun bindRendererValues(unit: CompilationUnit, legacyTypes: Set<ClassOrInterfaceDeclaration>) {
        fun inside(node: Node) = generateSequence(node.parentNode.orElse(null)) { it.parentNode.orElse(null) }.any { it in legacyTypes }
        val virtual = createVirtual.bind(unit) { pkg }
        run {
            val values = mutableListOf<ClassOrInterfaceType>()
            for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (type.nameAsString != RENDERER.substringAfterLast('.')) continue
                if (runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() != RENDERER) continue
                val owner = type.parentNode.orElse(null)
                if (owner is ClassOrInterfaceDeclaration) {
                    require(!owner.isInterface) { "A project interface extending the 1.21.1 BlockEntityRenderer has no 26.1.2 transport: ${owner.nameAsString}" }
                    // A migrated renderer's implemented type is the generated LegacyBlockEntityRenderer (bound above).
                    continue
                }
                require(!(owner is ObjectCreationExpr && owner.type === type)) {
                    "An anonymous 1.21.1 BlockEntityRenderer has no 26.1.2 transport: ${owner}"
                }
                val arguments = type.typeArguments.orElse(null)
                require(arguments != null && arguments.size == 1) { "A raw 1.21.1 BlockEntityRenderer type has no 26.1.2 render-state argument: $type" }
                values += type
            }
            for (type in values) {
                val root = declaredType(type)
                val declarator = root.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
                // Setting one variable's type of a multi-variable declaration changes the declaration's common type, which the
                // lexical printer cannot print (UnsupportedOperationException in 3.28.2).
                require(declarator == null || declarator.type !== root ||
                    ((declarator.parentNode.orElse(null) as? com.github.javaparser.ast.nodeTypes.NodeWithVariables<*>)?.variables?.size ?: 1) == 1) {
                    "A 1.21.1 BlockEntityRenderer value type shared by several variables of one declaration has no printable 26.1.2 form: ${declarator?.parentNode?.orElse(null)}"
                }
                // Nor does it observe a replaced type inside a creation type: the creation is reprinted whole after every edit.
                type.findAncestor(ObjectCreationExpr::class.java).orElse(null)
                    ?.takeIf { creation -> creation.type.findAll(ClassOrInterfaceType::class.java).any { it === type } }
                    ?.let { creation -> reprints.getOrPut(unit) { mutableListOf() }.let { list -> if (list.none { it === creation }) list += creation } }
            }
            if (values.isNotEmpty()) actions.getOrPut(unit) { mutableListOf() } += {
                // The lexical printer drops an edit nested in a field's (phantom) variable type, and a clone keeps the printer's text of
                // the original tokens: each enclosing declared type is edited on a clone and replaced by a fresh parse of that clone.
                val clones = IdentityHashMap<com.github.javaparser.ast.type.Type, com.github.javaparser.ast.type.Type>()
                val counterparts = IdentityHashMap<ClassOrInterfaceType, ClassOrInterfaceType>()
                for (type in values) {
                    check(type.findCompilationUnit().isPresent) { "Block entity renderer value type left its unit: $type" }
                    val root = declaredType(type)
                    clones.getOrPut(root) {
                        root.clone().also { clone ->
                            root.findAll(ClassOrInterfaceType::class.java).zip(clone.findAll(ClassOrInterfaceType::class.java))
                                .forEach { (original, copy) -> counterparts[original] = copy }
                        }
                    }
                    val target = requireNotNull(counterparts[type]) { "Block entity renderer value type has no planned counterpart: $type" }
                    target.setTypeArguments(com.github.javaparser.ast.NodeList(target.typeArguments.get().first(), com.github.javaparser.ast.type.WildcardType()))
                }
                for ((root, clone) in clones) {
                    val fresh = StaticJavaParser.parseType(clone.toString())
                    when (val owner = root.parentNode.orElse(null)) {
                        is com.github.javaparser.ast.body.VariableDeclarator -> if (owner.type === root) owner.setType(fresh) else check(root.replace(fresh))
                        is Parameter -> if (owner.type === root) owner.setType(fresh) else check(root.replace(fresh))
                        is MethodDeclaration -> if (owner.type === root) owner.setType(fresh) else check(root.replace(fresh))
                        else -> check(root.replace(fresh)) { "Block entity renderer value type cannot be replaced: $root" }
                    }
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java)) {
                val declaring = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
                if (declaring != RENDERER || call === virtual?.immediateCall) continue
                val scope = call.scope.orElse(null)
                if (call.nameAsString == "render" && call.arguments.size == 6 && scope != null && scope !is ThisExpr && scope !is SuperExpr) {
                    renderers = true
                    virtualBlockEntities = true
                    actions.getOrPut(unit) { mutableListOf() } += {
                        val arguments = call.arguments.toList()
                        val replacement = MethodCallExpr(StaticJavaParser.parseExpression("$pkg.LegacyBlockEntityRenderer"), "render")
                        call.replace(replacement)
                        replacement.addArgument(scope)
                        arguments.forEach { replacement.addArgument(it) }
                    }
                    continue
                }
                require((scope == null || scope is ThisExpr || scope is SuperExpr) && inside(call)) {
                    "A 1.21.1 BlockEntityRenderer member called on a renderer value has no 26.1.2 counterpart: $call"
                }
            }
            for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                val declaring = runCatching { reference.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
                require(declaring != RENDERER) { "A 1.21.1 BlockEntityRenderer member reference has no 26.1.2 counterpart: $reference" }
            }
        }
        if (virtual != null) {
            virtualBlockEntities = true
            actions.getOrPut(unit) { mutableListOf() } += virtual.rewrite
        }
    }

    /** The outermost type enclosing [type] (a type parameter's bound stops at the bound: a type parameter is not a parsable type). */
    private fun declaredType(type: ClassOrInterfaceType): com.github.javaparser.ast.type.Type {
        var current: com.github.javaparser.ast.type.Type = type
        while (true) {
            val parent = current.parentNode.orElse(null)
            if (parent !is com.github.javaparser.ast.type.Type || parent is com.github.javaparser.ast.type.TypeParameter) return current
            current = parent
        }
    }

    /** A generated item class (Neo2612LibraryReplicas) whose 1.21.1 initializeClient the client extension event calls. */
    fun requireItemExtensions(owner: String) {
        itemModels = true
        dispatch += owner
    }

    /** The pinned Frogport and Postbox draw the nameplate with the buffer from their own submission. */
    private fun bindCreateNameplateCamera(unit: CompilationUnit) {
        val owner = unit.getClassByName("SmartBlockEntityRenderer").orElseThrow()
        if (!Neo2612CreateSourceSnapshot().matches(project)) return
        require(owner.resolve().allAncestors.any { it.qualifiedName == RENDERER })
        val method = owner.getMethodsByName("renderNameplateOnHover").single()
        val buffer = method.parameters.single { it.type.resolve().describe() == BUFFERS }
        val orientation = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "cameraOrientation" && it.arguments.isEmpty() }
        val dispatcher = orientation.scope.orElseThrow().asMethodCallExpr()
        require(dispatcher.nameAsString == "getEntityRenderDispatcher" && dispatcher.arguments.isEmpty() &&
            dispatcher.resolve().declaringType().qualifiedName == "net.minecraft.client.Minecraft" &&
            orientation.resolve().declaringType().qualifiedName == Neo2612EntityRendering.DISPATCHER)
        val receiver = dispatcher.scope.orElseThrow().asNameExpr()
        val minecraft = method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
            .single { it.nameAsString == receiver.nameAsString }
        val singleton = minecraft.initializer.orElseThrow().asMethodCallExpr().resolve()
        require(singleton.isStatic && singleton.declaringType().qualifiedName == "net.minecraft.client.Minecraft" &&
            singleton.name == "getInstance" && singleton.numberOfParams == 0)
        boundCameraOrientations.add(orientation)
        actions.getOrPut(unit) { mutableListOf() } += {
            orientation.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockEntityRenderer"))
            orientation.addArgument(NameExpr(buffer.nameAsString))
        }
    }

    private fun bindCreateValueBoxItem(units: List<CompilationUnit>) {
        val unit = units.single {
            it.primaryType.orElse(null)?.fullyQualifiedName?.orElse(null) ==
                "com.simibubi.create.foundation.blockEntity.behaviour.ValueBoxRenderer"
        }
        val method = unit.primaryType.orElseThrow().getMethodsByName("renderFlatItemIntoValueBox").single()
        val draw = method.findAll(MethodCallExpr::class.java).single { it.nameAsString == "renderStatic" }
        val renderer = draw.scope.orElseThrow().asMethodCallExpr()
        require(renderer.toString() == "mc.getItemRenderer()" && renderer.resolve().declaringType().qualifiedName ==
            "net.minecraft.client.Minecraft" && draw.resolve().declaringType().qualifiedName == ITEM_RENDERER &&
            draw.arguments.map(Any::toString) == listOf("filter", "ItemDisplayContext.GUI", "itemLight",
                "OverlayTexture.NO_OVERLAY", "squashedMS", "buffer", "mc.level", "0") &&
            parameterOf(draw.getArgument(5)) === method.getParameter(2))
        // FilteringRenderer is reached from SmartBlockEntityRenderer.render and forwards its submission buffer.
        transportedStaticItemCalls += draw
        items = true
        actions.getOrPut(unit) { mutableListOf() } += {
            draw.setScope(StaticJavaParser.parseExpression("$pkg.LegacyItemRenderer.instance()"))
        }
    }

    internal fun bindCreateCustomRenderedItems(units: List<CompilationUnit>) {
        val unit = units.single {
            it.primaryType.orElse(null)?.fullyQualifiedName?.orElse(null) ==
                "com.simibubi.create.foundation.item.render.CustomRenderedItems"
        }
        val owner = unit.primaryType.orElseThrow()
        val test = owner.getMethodsByName("forEach").single().findAll(InstanceOfExpr::class.java).single()
        val renderer = test.expression.asMethodCallExpr()
        require(test.type.resolve().describe() == CREATE_CUSTOM_ITEM_RENDERER &&
            renderer.nameAsString == "getCustomRenderer" && renderer.arguments.isEmpty() &&
            renderer.scope.orElseThrow().toString() == "IClientItemExtensions.of(item)" &&
            renderer.resolve().declaringType().qualifiedName == CLIENT_ITEM_EXTENSIONS)
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val condition = parser.parseExpression<Expression>(
            "IClientItemExtensions.of(item) instanceof $pkg.LegacyClientItemExtensions extensions" +
                " && extensions.getCustomRenderer() instanceof CustomRenderedItemModelRenderer"
        )
        check(condition.isSuccessful) { "Cannot parse Create's custom item renderer condition: ${condition.problems}" }
        actions.getOrPut(unit) { mutableListOf() } += {
            // Register the parsed tokens so the lexical printer retains the instanceof pattern variable.
            check(test.replace(LexicalPreservingPrinter.setup(condition.result.orElseThrow())))
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }
    fun reprints(unit: CompilationUnit): List<Expression> = reprints[unit].orEmpty()

    fun generated(): Map<Path, String> {
        val names = (if (renderers || items || itemModels) listOf("LegacyBlockEntityRenderer") else emptyList()) +
            (if (virtualBlockEntities || renderers || items || itemModels) listOf("LegacyVirtualBlockEntities") else emptyList()) +
            (if (items) listOf("LegacyItemRenderer") else emptyList()) +
            (if (itemModels) listOf("LegacyItemStackRenderer", "LegacyClientItemExtensions", "LegacyItemRendererModel") else emptyList()) +
            if (blockExtensionDispatch.isNotEmpty() || genericBlockExtensionDispatch.isNotEmpty()) listOf("LegacyBlockClientExtensions") else emptyList()
        val calls = dispatch.joinToString("\n") { owner ->
            "            if (item instanceof $owner source) {\n" +
                "                source.initializeClient(extensions -> event.registerItem(extensions, item));\n" +
                "                continue;\n" +
                "            }"
        }
        val blockCalls = if (genericBlockExtensionDispatch.isNotEmpty()) {
            genericBlockExtensionDispatch.joinToString("\n") { owner ->
                "            if (block instanceof $owner source) {\n" +
                    "                source.initializeClient(extensions -> event.registerBlock(extensions, block));\n" +
                    "                continue;\n" +
                    "            }"
            }
        } else {
            blockExtensionDispatch.joinToString("\n") { owner ->
                "            if (block instanceof $owner source) {\n" +
                    "                source.initializeClient(extensions -> event.registerBlock(extensions, block));\n" +
                    "            }"
            }
        }
        val anonymousOwners = if (anonymousDispatchOwners.isEmpty()) "" else {
            val literals = anonymousDispatchOwners.joinToString(", ") { "\"${it.replace("\\", "\\\\").replace("\"", "\\\"")}\"" }
            "    private static final java.util.Set<String> ANONYMOUS_OWNERS = java.util.Set.of($literals);\n\n"
        }
        val anonymousCalls = if (anonymousDispatchOwners.isEmpty()) "" else {
            "\n            Class<?> itemClass = item.getClass();\n" +
                "            if (itemClass.isAnonymousClass() && itemClass.getEnclosingClass() != null\n" +
                "                    && ANONYMOUS_OWNERS.contains(itemClass.getEnclosingClass().getName())) {\n" +
                "                try {\n" +
                "                    java.lang.reflect.Method init = itemClass.getDeclaredMethod(\"initializeClient\", Consumer.class);\n" +
                "                    init.setAccessible(true);\n" +
                "                    init.invoke(item, (Consumer<net.neoforged.neoforge.client.extensions.common.IClientItemExtensions>) extensions -> event.registerItem(extensions, item));\n" +
                "                } catch (NoSuchMethodException ignored) {\n" +
                "                } catch (ReflectiveOperationException exception) {\n" +
                "                    throw new IllegalStateException(exception);\n" +
                "                }\n" +
                "            }"
        }
        return names.associate { name ->
            val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
                .replace("@ENTITY_PACKAGE@", "${pkg.substringBeforeLast('.')}.entity")
                .replace("@MODID@", Neo2612Datagen().modId(project)).replace("@DISPATCH@", calls).replace("@BLOCK_DISPATCH@", blockCalls)
                .replace("@ANONYMOUS_OWNERS@", anonymousOwners)
                .replace("\n@ANONYMOUS_DISPATCH@", anonymousCalls)
            project.resolve("src/main/java/${pkg.replace('.', '/')}/$name.java") to text
        }
    }

    private fun collectCustomRendererItemNames(units: List<CompilationUnit>, anonymousCreations: Set<ObjectCreationExpr>) {
        if (dispatch.isEmpty() && anonymousCreations.isEmpty()) return
        fun isCustomItemType(type: com.github.javaparser.resolution.types.ResolvedType?): Boolean {
            val ref = type?.takeIf { it.isReferenceType }?.asReferenceType() ?: return false
            return ref.qualifiedName in dispatch || ref.allAncestors.any { it.qualifiedName in dispatch }
        }
        fun isDeferredRegisterCall(call: MethodCallExpr): Boolean {
            if (call.nameAsString !in setOf("register", "registerItem") || call.arguments.size < 2) return false
            val scopeType = runCatching { call.scope.orElse(null)?.calculateResolvedType()?.asReferenceType()?.qualifiedName }.getOrNull()
            return scopeType != null && scopeType.startsWith("net.neoforged.neoforge.registries.DeferredRegister")
        }
        fun registrationCallOf(node: Node): MethodCallExpr? {
            var child: Node = node
            var parent = node.parentNode.orElse(null)
            while (parent != null && parent !is MethodDeclaration && parent !is ClassOrInterfaceDeclaration) {
                if (parent is MethodCallExpr && parent.arguments.drop(1).any { it === child } && isDeferredRegisterCall(parent)) {
                    return parent
                }
                child = parent
                parent = parent.parentNode.orElse(null)
            }
            return null
        }
        fun recordRegisteredName(regCall: MethodCallExpr) {
            val arg0 = regCall.getArgument(0)
            if (arg0 is StringLiteralExpr) {
                customRendererItemNames += arg0.asString()
                return
            }
            val paramName = (arg0 as? NameExpr)?.nameAsString ?: return
            val enclosing = regCall.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return
            val paramIdx = enclosing.parameters.indexOfFirst { it.nameAsString == paramName }
            if (paramIdx < 0) return
            val expectedSig = runCatching { enclosing.resolve().qualifiedSignature }.getOrNull()
            for (u in units) for (caller in u.findAll(MethodCallExpr::class.java)) {
                if (caller.nameAsString != enclosing.nameAsString || caller.arguments.size != enclosing.parameters.size) continue
                if (expectedSig != null && runCatching { caller.resolve().qualifiedSignature }.getOrNull() != expectedSig) continue
                (caller.getArgument(paramIdx) as? StringLiteralExpr)?.let { customRendererItemNames += it.asString() }
            }
        }
        val sources = mutableListOf<Node>()
        for (unit in units) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                if (creation in anonymousCreations || isCustomItemType(runCatching { creation.type.resolve() }.getOrNull())) {
                    sources += creation
                }
            }
            for (ref in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "new" }) {
                val scopeType = (ref.scope as? TypeExpr)?.type
                if (scopeType != null && isCustomItemType(runCatching { scopeType.resolve() }.getOrNull())) {
                    sources += ref
                }
            }
        }
        for (source in sources) {
            val direct = registrationCallOf(source)
            if (direct != null) {
                recordRegisteredName(direct)
                continue
            }
            val helper = source.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
            val expectedSig = runCatching { helper.resolve().qualifiedSignature }.getOrNull()
            for (u in units) for (helperCall in u.findAll(MethodCallExpr::class.java)) {
                if (helperCall.nameAsString != helper.nameAsString || helperCall.arguments.size != helper.parameters.size) continue
                if (expectedSig != null && runCatching { helperCall.resolve().qualifiedSignature }.getOrNull() != expectedSig) continue
                registrationCallOf(helperCall)?.let(::recordRegisteredName)
            }
        }
    }
}
