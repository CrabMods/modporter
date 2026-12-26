package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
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
    /**
     * Complete set of literal item registration paths under the project namespace when every item registration in
     * the project is closed-world proven via static final NeoForge DeferredRegister fields; null otherwise.
     */
    @Volatile var provenRegisteredItems: Set<String>? = null
    /** Optional reason explaining why [provenRegisteredItems] could not be closed-world proven. */
    @Volatile var provenRegisteredItemsReason: String? = null

    companion object {
        private const val NEO_DEFERRED_REGISTER = "net.neoforged.neoforge.registries.DeferredRegister"
        private const val MC_REGISTRY = "net.minecraft.core.Registry"
        private const val MC_ITEM = "net.minecraft.world.item.Item"
        private val REGISTER_ENTRY_METHODS = setOf("register", "registerItem", "registerSimpleItem", "registerSimpleBlockItem")
        private val SAFE_ZERO_ARG_METHODS = setOf("getEntries", "getRegistryName", "getNamespace")

        /**
         * Proves the complete set of item registration paths for [project]'s literal mod ID from [units], or returns
         * null if any open-world registry hook, external/dynamic registration, escaping register reference, or
         * non-literal item name exists.
         */
        fun provenRegisteredItemPaths(project: Path, units: List<CompilationUnit>): Set<String>? =
            proveRegisteredItemPaths(project, units).first

        /**
         * Same as [provenRegisteredItemPaths], returning `(items, null)` on success or `(null, reason)` on refusal.
         */
        fun proveRegisteredItemPaths(project: Path, units: List<CompilationUnit>): Pair<Set<String>?, String?> {
            fun fail(reason: String): Pair<Set<String>?, String?> = null to reason
            val modId = Neo2612ModMetadata.modIdOrNull(project) ?: return fail("no literal mod_id")
            if (units.isEmpty()) return fail("no source units")

            // 1. Disqualify open-world registration events, standalone model hooks, Registrate, Architectury, and direct Registry.register calls.
            for (unit in units) {
                for (imp in unit.imports) {
                    val name = imp.nameAsString
                    if (name == "net.neoforged.neoforge.registries.RegisterEvent" ||
                        name.startsWith("net.neoforged.neoforge.registries.RegisterEvent.") ||
                        name == "net.neoforged.neoforge.client.event.ModelEvent.RegisterAdditional" ||
                        name.startsWith("com.tterrag.registrate") ||
                        name == "dev.architectury.registry.registries.DeferredRegister"
                    ) return fail("disqualified import $name")
                }
                for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
                    val simple = type.nameAsString
                    val scope = type.scope.map { it.asString() }.orElse("")
                    if (simple == "RegisterEvent" || simple == "RegisterAdditional" || simple == "Registrate") {
                        return fail("disqualified type $simple")
                    }
                    if (simple == "DeferredRegister" && scope == "dev.architectury.registry.registries") {
                        return fail("disqualified Architectury DeferredRegister")
                    }
                }
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString !in setOf("register", "registerForHolder")) continue
                    val scopeText = call.scope.map { it.toString().trim() }.orElse("")
                    val mayBeMcRegistry = scopeText.isEmpty() || scopeText == "Registry" || scopeText.endsWith(".Registry") ||
                        scopeText.contains("BuiltInRegistries")
                    if (!mayBeMcRegistry) continue
                    val resolvedOwner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    if (resolvedOwner == MC_REGISTRY) return fail("direct Registry.${call.nameAsString} call: $call")
                    if (resolvedOwner == null) {
                        if (scopeText == "Registry" || scopeText.endsWith(".Registry") ||
                            scopeText == "BuiltInRegistries.ITEM" || scopeText.endsWith(".BuiltInRegistries.ITEM")
                        ) return fail("unresolved Registry.${call.nameAsString} call: $call")
                    }
                }
            }

            // 2. Index static final String literal constants across all units.
            val fqnConstants = mutableMapOf<String, String>()
            val simpleConstants = mutableMapOf<String, String>()
            val ambiguousSimpleConstants = mutableSetOf<String>()
            for (unit in units) {
                for (cls in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val fqn = cls.fullyQualifiedName.orElse(null)
                    val simple = cls.nameAsString
                    for (field in cls.fields) {
                        if (!field.isStatic || !field.isFinal || field.elementType.asString() != "String") continue
                        for (variable in field.variables) {
                            val lit = (variable.initializer.orElse(null) as? StringLiteralExpr)?.asString() ?: continue
                            if (fqn != null) fqnConstants["$fqn.${variable.nameAsString}"] = lit
                            val simpleKey = "$simple.${variable.nameAsString}"
                            val prev = simpleConstants.putIfAbsent(simpleKey, lit)
                            if (prev != null && prev != lit) ambiguousSimpleConstants += simpleKey
                        }
                    }
                }
            }
            ambiguousSimpleConstants.forEach(simpleConstants::remove)

            fun resolveLiteralString(expr: Expression, enclosingClass: ClassOrInterfaceDeclaration?): String? = when (expr) {
                is StringLiteralExpr -> expr.asString()
                is EnclosedExpr -> resolveLiteralString(expr.inner, enclosingClass)
                is NameExpr -> {
                    val fqn = enclosingClass?.fullyQualifiedName?.orElse(null)
                    val simple = enclosingClass?.nameAsString
                    (fqn?.let { fqnConstants["$it.${expr.nameAsString}"] })
                        ?: (simple?.let { simpleConstants["$it.${expr.nameAsString}"] })
                }
                is FieldAccessExpr -> {
                    val scopeText = expr.scope.toString().trim()
                    fqnConstants["$scopeText.${expr.nameAsString}"]
                        ?: simpleConstants["$scopeText.${expr.nameAsString}"]
                        ?: runCatching { expr.resolve() }.getOrNull()?.takeIf { it.isField }?.asField()?.let {
                            fqnConstants["${it.declaringType().qualifiedName}.${it.name}"]
                        }
                }
                else -> null
            }

            // 3. Discover all item DeferredRegister static final fields.
            data class RegisterField(
                val ownerFqn: String,
                val ownerSimple: String,
                val fieldName: String,
                val ownerClass: ClassOrInterfaceDeclaration,
                val fieldDecl: FieldDeclaration
            )
            val itemRegisters = mutableListOf<RegisterField>()
            val matchedFields = Collections.newSetFromMap(IdentityHashMap<FieldDeclaration, Boolean>())

            for (unit in units) {
                val importsNeoDeferred = unit.imports.any {
                    it.nameAsString == NEO_DEFERRED_REGISTER ||
                        (it.isAsterisk && it.nameAsString == "net.neoforged.neoforge.registries")
                }
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    val isCreateItems = call.nameAsString == "createItems" && call.arguments.size == 1
                    val isCreateItem = call.nameAsString == "create" && call.arguments.size == 2 &&
                        call.getArgument(0).toString().trim().let {
                            it.endsWith("Registries.ITEM") || it.endsWith("BuiltInRegistries.ITEM") || it.endsWith("ForgeRegistries.ITEMS")
                        }
                    if (!isCreateItems && !isCreateItem) continue

                    val scopeText = call.scope.map { it.toString().trim() }.orElse("")
                    if (scopeText != "DeferredRegister" && !scopeText.endsWith(".DeferredRegister")) continue

                    val resolvedOwner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    val isNeoDeferred = resolvedOwner == NEO_DEFERRED_REGISTER ||
                        (resolvedOwner == null && (scopeText == NEO_DEFERRED_REGISTER || (scopeText == "DeferredRegister" && importsNeoDeferred)))
                    if (!isNeoDeferred) return fail("non-NeoForge DeferredRegister creation: $call")

                    val ownerClass = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        ?: return fail("DeferredRegister outside class: $call")
                    val nsArg = if (isCreateItems) call.getArgument(0) else call.getArgument(1)
                    val resolvedNs = resolveLiteralString(nsArg, ownerClass)
                    if (resolvedNs != modId) return fail("DeferredRegister namespace $resolvedNs != $modId: $call")

                    val variable = call.parentNode.orElse(null) as? VariableDeclarator
                        ?: return fail("DeferredRegister not assigned to field: $call")
                    val field = variable.parentNode.orElse(null) as? FieldDeclaration
                        ?: return fail("DeferredRegister not a field declaration: $call")
                    if (!field.isStatic || !field.isFinal || field.variables.size != 1 || field.parentNode.orElse(null) !== ownerClass) {
                        return fail("DeferredRegister field is not static final single-variable: ${variable.nameAsString}")
                    }
                    val ownerFqn = ownerClass.fullyQualifiedName.orElse(null)
                        ?: return fail("DeferredRegister owner class has no FQN: ${ownerClass.nameAsString}")
                    itemRegisters += RegisterField(ownerFqn, ownerClass.nameAsString, variable.nameAsString, ownerClass, field)
                    matchedFields += field
                }
            }

            // Ensure no other field in the project declares an item DeferredRegister.
            for (unit in units) {
                for (field in unit.findAll(FieldDeclaration::class.java)) {
                    if (field in matchedFields) continue
                    val raw = field.elementType.asString().replace(" ", "")
                    if (!raw.contains("DeferredRegister") && !raw.endsWith(".Items")) continue
                    val isSyntacticItemReg = raw == "DeferredRegister.Items" || raw == "$NEO_DEFERRED_REGISTER.Items" ||
                        raw == "DeferredRegister<Item>" || raw == "DeferredRegister<$MC_ITEM>" ||
                        raw == "$NEO_DEFERRED_REGISTER<Item>" || raw == "$NEO_DEFERRED_REGISTER<$MC_ITEM>"
                    val isResolvedItemReg = isSyntacticItemReg || runCatching {
                        val rt = field.elementType.resolve().asReferenceType()
                        rt.qualifiedName == "$NEO_DEFERRED_REGISTER.Items" ||
                            (rt.qualifiedName == NEO_DEFERRED_REGISTER &&
                                rt.typeParametersValues().singleOrNull()?.describe() == MC_ITEM)
                    }.getOrDefault(false)
                    if (isResolvedItemReg) return fail("unmatched item DeferredRegister field: $field")
                }
            }
            if (itemRegisters.isEmpty()) return fail("no item DeferredRegister field found")

            // 4. Verify every use of every discovered item DeferredRegister field across all units.
            fun isShadowed(expr: NameExpr): Boolean {
                val name = expr.nameAsString
                val callable = expr.findAncestor(CallableDeclaration::class.java).orElse(null) ?: return false
                if (callable.parameters.any { it.nameAsString == name }) return true
                return callable.findAll(VariableDeclarator::class.java).any {
                    it.nameAsString == name && it.parentNode.orElse(null) is VariableDeclarationExpr &&
                        it.begin.isPresent && expr.begin.isPresent && it.begin.get().isBefore(expr.begin.get())
                }
            }

            val registered = linkedSetOf<String>()
            for (reg in itemRegisters) {
                val uses = mutableListOf<Expression>()
                for (unit in units) {
                    val hasStaticImport = unit.imports.any {
                        it.isStatic && (it.nameAsString == "${reg.ownerFqn}.${reg.fieldName}" ||
                            (it.isAsterisk && it.nameAsString == reg.ownerFqn))
                    }
                    for (nameExpr in unit.findAll(NameExpr::class.java)) {
                        if (nameExpr.nameAsString != reg.fieldName) continue
                        val parent = nameExpr.parentNode.orElse(null)
                        if (parent is FieldAccessExpr && parent.nameAsString == reg.fieldName && parent.scope === nameExpr) continue
                        if (isShadowed(nameExpr)) continue
                        val enclosing = nameExpr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val matches = if (enclosing === reg.ownerClass) {
                            true
                        } else if (hasStaticImport) {
                            val resolvedField = runCatching { nameExpr.resolve() }.getOrNull()?.takeIf { it.isField }?.asField()
                            resolvedField == null ||
                                (resolvedField.declaringType().qualifiedName == reg.ownerFqn && resolvedField.name == reg.fieldName)
                        } else {
                            false
                        }
                        if (matches) uses += nameExpr
                    }
                    for (fieldExpr in unit.findAll(FieldAccessExpr::class.java)) {
                        if (fieldExpr.nameAsString != reg.fieldName) continue
                        val scopeText = fieldExpr.scope.toString().trim()
                        val enclosing = fieldExpr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val matches = when {
                            scopeText == reg.ownerFqn -> true
                            scopeText == "this" && enclosing === reg.ownerClass -> true
                            scopeText == reg.ownerSimple -> {
                                val resolvedField = runCatching { fieldExpr.resolve() }.getOrNull()?.takeIf { it.isField }?.asField()
                                if (resolvedField != null) {
                                    resolvedField.declaringType().qualifiedName == reg.ownerFqn && resolvedField.name == reg.fieldName
                                } else {
                                    val samePkg = unit.packageDeclaration.map { it.nameAsString }.orElse("") ==
                                        reg.ownerFqn.substringBeforeLast('.', "")
                                    samePkg || unit.imports.any { it.nameAsString == reg.ownerFqn }
                                }
                            }
                            else -> false
                        }
                        if (matches) uses += fieldExpr
                    }
                }
                for (use in uses) {
                    val call = use.parentNode.orElse(null) as? MethodCallExpr
                        ?: return fail("item register ${reg.fieldName} escapes without method call: $use")
                    if (call.scope.orElse(null) !== use) {
                        return fail("item register ${reg.fieldName} passed as argument: $call")
                    }
                    when {
                        call.nameAsString in SAFE_ZERO_ARG_METHODS && call.arguments.isEmpty() -> Unit
                        call.nameAsString == "register" && call.arguments.size == 1 -> Unit
                        call.nameAsString in REGISTER_ENTRY_METHODS && call.arguments.size >= 2 -> {
                            val enclosingClass = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            val direct = resolveLiteralString(call.getArgument(0), enclosingClass)
                            if (direct != null) {
                                registered += direct
                            } else {
                                val argName = call.getArgument(0) as? NameExpr
                                    ?: return fail("non-literal item name in ${reg.fieldName}.${call.nameAsString}: ${call.getArgument(0)}")
                                val helper = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                                    ?: return fail("non-literal item name outside method: $call")
                                if (!helper.isPrivate || !helper.isStatic || enclosingClass !== reg.ownerClass) {
                                    return fail("item register helper is not private static in owner class: ${helper.nameAsString}")
                                }
                                val pIdx = helper.parameters.indexOfFirst { it.nameAsString == argName.nameAsString }
                                if (pIdx < 0) return fail("item name variable is not a helper parameter: $argName")
                                if (reg.ownerClass.findAll(MethodReferenceExpr::class.java).any { it.identifier == helper.nameAsString }) {
                                    return fail("item register helper used as method reference: ${helper.nameAsString}")
                                }
                                val overloads = reg.ownerClass.methods.filter {
                                    it.nameAsString == helper.nameAsString && it.parameters.size == helper.parameters.size
                                }
                                if (overloads.size != 1) {
                                    return fail("item register helper overloaded: ${helper.nameAsString}")
                                }
                                val callSites = reg.ownerClass.findAll(MethodCallExpr::class.java).filter { site ->
                                    site.nameAsString == helper.nameAsString && site.arguments.size == helper.parameters.size &&
                                        site.scope.map { it.toString().trim() }.orElse("").let { s ->
                                            s.isEmpty() || s == reg.ownerSimple || s == reg.ownerFqn
                                        }
                                }
                                for (site in callSites) {
                                    val resolved = resolveLiteralString(site.getArgument(pIdx), reg.ownerClass)
                                        ?: return fail("non-literal helper call site for ${helper.nameAsString}: ${site.getArgument(pIdx)}")
                                    registered += resolved
                                }
                            }
                        }
                        else -> return fail("unsupported item register call: $call")
                    }
                }
            }
            return registered.toSet() to null
        }
    }
}

class Neo2612BlockEntityRenderers(private val project: Path, units: List<CompilationUnit>, private val types: TypeSolver? = null) {
    private var renderers = false
    private var signRenderers = false
    private var hangingSignRenderers = false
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
    private val legacyVirtual = Neo2612LegacyVirtualBlockEntities(project)
    private var virtualBlockEntities = false
    // The owner check below can only match members declared on the source renderer interface.
    private val rendererMemberNames by lazy {
        runCatching { types?.solveType(RENDERER)?.declaredMethods?.mapTo(mutableSetOf()) { it.name } }.getOrNull()
    }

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
        const val SIGN_RENDERER = "net.minecraft.client.renderer.blockentity.SignRenderer"
        const val HANGING_SIGN_RENDERER = "net.minecraft.client.renderer.blockentity.HangingSignRenderer"
        const val MODEL_LAYERS = "net.minecraft.client.model.geom.ModelLayers"
        val ITEM_RENDERER_OWNERS = setOf("net.minecraft.client.Minecraft", "net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider.Context")
        val RENDER = listOf("float", "com.mojang.blaze3d.vertex.PoseStack", BUFFERS, "int", "int")
        val RENDER_STATIC = listOf("net.minecraft.world.item.ItemStack", "net.minecraft.world.item.ItemDisplayContext", "int", "int",
            "com.mojang.blaze3d.vertex.PoseStack", BUFFERS, "net.minecraft.world.level.Level", "int")
        val RENDER_STATIC_HELD = listOf("net.minecraft.world.entity.LivingEntity", "net.minecraft.world.item.ItemStack",
            "net.minecraft.world.item.ItemDisplayContext", "boolean", "com.mojang.blaze3d.vertex.PoseStack", BUFFERS,
            "net.minecraft.world.level.Level", "int", "int", "int")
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
        bindSignRenderers(units, legacyTypes)
        val legacyTypeFqns = legacyTypes.mapNotNull { runCatching { it.resolve().qualifiedName }.getOrNull() }.toSet()
        val legacySubtypes = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        if (legacyTypeFqns.isNotEmpty()) {
            for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.isInterface || type in legacyTypes) continue
                if (runCatching { type.resolve().allAncestors.any { it.qualifiedName in legacyTypeFqns } }.getOrDefault(false)) {
                    legacySubtypes += type
                }
            }
        }
        val legacyHierarchy = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>()).apply {
            addAll(legacyTypes)
            addAll(legacySubtypes)
        }
        fun isHierarchyLegacyRender(method: MethodDeclaration): Boolean {
            if (method.nameAsString != "render" || method.parameters.size != 6 || method.isStatic) return false
            val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
            if (owner !in legacyHierarchy) return false
            if (isLegacyRender(method)) return true
            if (runCatching { method.parameters.drop(1).map { it.type.resolve().describe() } }.getOrNull() != RENDER) return false
            val expectedBe = runCatching {
                owner.resolve().allAncestors.firstOrNull { it.qualifiedName == RENDERER }?.typeParametersValues()?.singleOrNull()?.describe()
            }.getOrNull() ?: return false
            return runCatching { method.getParameter(0).type.resolve().describe() }.getOrNull() == expectedBe
        }
        bindRendererValues(units, legacyHierarchy)
        bindNameplateCamera(units)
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
        val (safeTypes, safeBuffers, safeMethods) = bindDelegatedSafeBuffers(units, legacyTypes)
        bindGenericBlockExtensions(units)
        bindCustomItemExtensionInstanceOf(units)
        bindStaticValueBoxItem(units)
        fun inLegacy(node: Node): Boolean {
            var current: Node? = node.parentNode.orElse(null)
            while (current != null) {
                if (current in legacyHierarchy || current in safeTypes || current in itemBodies || current in safeMethods) return true
                current = current.parentNode.orElse(null)
            }
            return false
        }
        // Submission buffers: the migrated render parameters, and helpers of a migrated renderer
        // (static, private, or non-overridden virtual helpers) that every project call fills with such buffers.
        val proven = Collections.newSetFromMap(IdentityHashMap<Parameter, Boolean>())
        proven.addAll(safeBuffers)
        val projectClasses = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        val methodsBySignature = mutableMapOf<Pair<String, Int>, MutableList<ClassOrInterfaceDeclaration>>()
        for (cls in projectClasses) {
            for (m in cls.methods) methodsBySignature.getOrPut(m.nameAsString to m.parameters.size) { mutableListOf() } += cls
        }
        fun isOverriddenInProject(owner: ClassOrInterfaceDeclaration, method: MethodDeclaration): Boolean {
            val candidates = methodsBySignature[method.nameAsString to method.parameters.size].orEmpty()
            if (candidates.size <= 1) return false
            val ownerFqn = runCatching { owner.resolve().qualifiedName }.getOrNull() ?: return true
            return candidates.any { other ->
                other !== owner && runCatching { other.resolve().allAncestors.any { it.qualifiedName == ownerFqn } }.getOrDefault(false)
            }
        }
        val helpers = (legacyHierarchy + safeTypes + itemBodies.filterIsInstance<ClassOrInterfaceDeclaration>()).flatMap { type ->
            type.methods.filter { method ->
                !isHierarchyLegacyRender(method) && !renderByItem(method) &&
                    (method.isStatic || method.isPrivate || !isOverriddenInProject(type, method))
            }
        }
        legacyHierarchy.flatMap { it.methods.filter(::isHierarchyLegacyRender) }.forEach { method -> if (!reassigned(method, method.getParameter(3))) proven += method.getParameter(3) }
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
                    "getBlockEntityRenderer" -> {
                        if (call.arguments.isNonEmpty) continue
                        val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
                        if (resolved.declaringType().qualifiedName != ITEM_RENDERER) continue
                        itemModels = true
                        unitActions += { call.replace(StaticJavaParser.parseExpression("$pkg.LegacyItemStackRenderer.vanillaDefault()")) }
                    }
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
                        val plainHeldCall = signature == RENDER_STATIC_HELD && parameterOf(call.getArgument(5)) in proven &&
                            call.getArgument(0).isNullLiteralExpr && call.getArgument(3).isBooleanLiteralExpr &&
                            !call.getArgument(3).asBooleanLiteralExpr().value
                        if (plainHeldCall) {
                            require((7..8).all { parameterOf(call.getArgument(it)) != null }) {
                                "Legacy held item call depends on a holder, handed model or evaluation order: $call"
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
                        if (!isHierarchyLegacyRender(declaration)) continue
                        val scope = call.scope.orElse(null)
                        val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val enclosingType = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val allowedSuperRender = scope is SuperExpr && scope.typeName.isEmpty &&
                            enclosingMethod != null && enclosingType != null &&
                            enclosingMethod.parentNode.orElse(null) === enclosingType &&
                            enclosingType in legacySubtypes &&
                            isHierarchyLegacyRender(enclosingMethod) &&
                            parameterOf(call.getArgument(3)) in proven
                        require(allowedSuperRender) { "Direct legacy block entity rendering needs a target submission contract: $call" }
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
        bindDelegatedItemRendererSubmission(units, itemBodies)
    }

    /** Prove submission buffers flow from final render entries on abstract BlockEntityRenderer bases through virtual hooks. */
    private fun bindDelegatedSafeBuffers(
        units: List<CompilationUnit>,
        legacyTypes: Set<ClassOrInterfaceDeclaration>
    ): Triple<Set<ClassOrInterfaceDeclaration>, Set<Parameter>, Set<Node>> {
        val safeTypes = Collections.newSetFromMap(IdentityHashMap<ClassOrInterfaceDeclaration, Boolean>())
        val proven = Collections.newSetFromMap(IdentityHashMap<Parameter, Boolean>())
        val safeMethods = Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
        for (base in legacyTypes) {
            if (!base.isAbstract) continue
            val baseFqn = base.fullyQualifiedName.orElse(null) ?: continue
            val entry = base.getMethodsByName("render").singleOrNull(::isLegacyRender) ?: continue
            if (!entry.isFinal || reassigned(entry, entry.getParameter(3))) continue
            val delegatingCall = entry.findAll(MethodCallExpr::class.java).singleOrNull { call ->
                call.arguments.size == entry.parameters.size && call.scope.isEmpty &&
                    call.arguments.withIndex().all { (i, arg) -> parameterOf(arg) === entry.getParameter(i) }
            } ?: continue
            val hook = base.methods.singleOrNull { m ->
                m.isAbstract && m.nameAsString == delegatingCall.nameAsString &&
                    m.parameters.size == entry.parameters.size &&
                    runCatching { m.resolve().qualifiedSignature == delegatingCall.resolve().qualifiedSignature }.getOrDefault(false)
            } ?: continue
            for (unit in units) for (type in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                if (type === base) continue
                val resolved = runCatching { type.resolve() }.getOrNull() ?: continue
                if (resolved.allAncestors.none { it.qualifiedName == baseFqn }) continue
                val method = type.getMethodsByName(hook.nameAsString).singleOrNull { candidate ->
                    !candidate.isStatic && candidate.parameters.size == entry.parameters.size &&
                        runCatching { candidate.parameters.drop(1).map { it.type.resolve().describe() } }.getOrNull() == RENDER
                } ?: continue
                if (!reassigned(method, method.getParameter(3))) {
                    safeTypes += type
                    proven += method.getParameter(3)
                    safeMethods += method
                }
            }
        }
        return Triple(safeTypes, proven, safeMethods)
    }

    /** 1.21.1 blocks overriding initializeClient(Consumer<IClientBlockExtensions>). */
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

    /** Custom item renderers forwarding their submission buffer into a virtual render hook may call ItemRenderer#renderStatic. */
    private fun bindDelegatedItemRendererSubmission(units: List<CompilationUnit>, itemBodies: Set<Node>) {
        for (base in itemBodies.filterIsInstance<ClassOrInterfaceDeclaration>()) {
            val baseFqn = base.fullyQualifiedName.orElse(null) ?: continue
            val entry = base.getMethodsByName("renderByItem").singleOrNull { it.parameters.size == 6 && !it.isStatic } ?: continue
            val dispatch = entry.findAll(MethodCallExpr::class.java).singleOrNull { call ->
                call.arguments.size == 8 && call.scope.isEmpty && parameterOf(call.getArgument(5)) === entry.getParameter(3)
            } ?: continue
            val hookName = dispatch.nameAsString
            val baseHook = base.getMethodsByName(hookName).singleOrNull { !it.isStatic && it.parameters.size == 8 } ?: continue
            val expectedParams = runCatching { baseHook.parameters.map { it.type.resolve().describe() } }.getOrNull() ?: continue
            for (unit in units) for (type in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                if (type === base) continue
                if (runCatching { type.resolve().allAncestors.any { it.qualifiedName == baseFqn } }.getOrDefault(false).not()) continue
                val child = type.getMethodsByName(hookName).singleOrNull { m ->
                    !m.isStatic && m.parameters.size == 8 &&
                        runCatching { m.parameters.map { it.type.resolve().describe() } }.getOrNull() == expectedParams
                } ?: continue
                for (call in child.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "renderStatic" }) {
                    val resolved = runCatching { call.resolve() }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != ITEM_RENDERER) continue
                    val sig = (0 until resolved.numberOfParams).map { resolved.getParam(it).type.describe() }
                    if (sig != RENDER_STATIC || parameterOf(call.getArgument(5)) !== child.getParameter(5)) continue
                    val receiver = (call.scope.orElse(null) as? NameExpr)?.let { runCatching { it.resolve().toAst().orElse(null) }.getOrNull() }
                    val variable = when (receiver) {
                        is com.github.javaparser.ast.body.VariableDeclarator -> receiver
                        is VariableDeclarationExpr -> receiver.variables.singleOrNull()
                        else -> null
                    } ?: continue
                    val initialize = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
                    if (initialize.nameAsString == "getItemRenderer" && initialize.arguments.isEmpty() &&
                        runCatching { initialize.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.client.Minecraft" &&
                        initialize.scope.orElse(null)?.toString() == "Minecraft.getInstance()") {
                        transportedStaticItemCalls += call
                        items = true
                        actions.getOrPut(unit) { mutableListOf() } += {
                            call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyItemRenderer.instance()"))
                        }
                    }
                }
            }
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
        val virtual = legacyVirtual.bind(unit) { pkg }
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
                if (rendererMemberNames?.contains(call.nameAsString) == false) continue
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
                if (rendererMemberNames?.contains(reference.identifier) == false) continue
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

    /** BlockEntityRenderer subclasses with a hover nameplate helper forward their submission buffer to cameraOrientation. */
    private fun bindNameplateCamera(units: List<CompilationUnit>) {
        for (unit in units) {
            for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val hasRendererAncestor = runCatching { owner.resolve().allAncestors.any { it.qualifiedName == RENDERER } }.getOrDefault(false)
                if (!hasRendererAncestor) continue
                val method = owner.getMethodsByName("renderNameplateOnHover").singleOrNull() ?: continue
                val buffer = method.parameters.singleOrNull { runCatching { it.type.resolve().describe() }.getOrNull() == BUFFERS } ?: continue
                val orientation = method.findAll(MethodCallExpr::class.java).singleOrNull {
                    it.nameAsString == "cameraOrientation" && it.arguments.isEmpty()
                } ?: continue
                val dispatcher = orientation.scope.orElse(null) as? MethodCallExpr ?: continue
                if (dispatcher.nameAsString != "getEntityRenderDispatcher" || !dispatcher.arguments.isEmpty() ||
                    runCatching { dispatcher.resolve().declaringType().qualifiedName }.getOrNull() != "net.minecraft.client.Minecraft" ||
                    runCatching { orientation.resolve().declaringType().qualifiedName }.getOrNull() != Neo2612EntityRendering.DISPATCHER) continue
                val receiver = dispatcher.scope.orElse(null) as? NameExpr ?: continue
                val minecraft = method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                    .singleOrNull { it.nameAsString == receiver.nameAsString } ?: continue
                val singleton = runCatching { minecraft.initializer.orElse(null)?.asMethodCallExpr()?.resolve() }.getOrNull() ?: continue
                if (!singleton.isStatic || singleton.declaringType().qualifiedName != "net.minecraft.client.Minecraft" ||
                    singleton.name != "getInstance" || singleton.numberOfParams != 0) continue
                boundCameraOrientations.add(orientation)
                actions.getOrPut(unit) { mutableListOf() } += {
                    orientation.setScope(StaticJavaParser.parseExpression("$pkg.LegacyBlockEntityRenderer"))
                    orientation.addArgument(NameExpr(buffer.nameAsString))
                }
            }
        }
    }

    private fun bindStaticValueBoxItem(units: List<CompilationUnit>) {
        for (unit in units) for (method in unit.findAll(MethodDeclaration::class.java)) {
            if (!method.isStatic) continue
            val bufferParam = method.parameters.firstOrNull {
                runCatching { it.type.resolve().describe() }.getOrNull() == BUFFERS
            } ?: continue
            if (reassigned(method, bufferParam)) continue
            for (draw in method.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "renderStatic" && it.arguments.size == 8 }) {
                val renderer = draw.scope.orElse(null) as? MethodCallExpr ?: continue
                if (renderer.nameAsString != "getItemRenderer" || renderer.arguments.isNotEmpty()) continue
                if (runCatching { renderer.resolve().declaringType().qualifiedName }.getOrNull() != "net.minecraft.client.Minecraft") continue
                if (runCatching { draw.resolve().declaringType().qualifiedName }.getOrNull() != ITEM_RENDERER) continue
                val mcName = (renderer.scope.orElse(null) as? NameExpr)?.nameAsString ?: continue
                if (draw.getArgument(1).toString() != "ItemDisplayContext.GUI" ||
                    draw.getArgument(3).toString() != "OverlayTexture.NO_OVERLAY" ||
                    draw.getArgument(6).toString() != "$mcName.level" ||
                    draw.getArgument(7).toString() != "0" ||
                    parameterOf(draw.getArgument(5)) !== bufferParam) continue
                transportedStaticItemCalls += draw
                items = true
                actions.getOrPut(unit) { mutableListOf() } += {
                    draw.setScope(StaticJavaParser.parseExpression("$pkg.LegacyItemRenderer.instance()"))
                }
            }
        }
    }

    private fun bindSignRenderers(
        units: List<CompilationUnit>,
        legacyTypes: MutableSet<ClassOrInterfaceDeclaration>
    ) {
        val signClasses = setOf(SIGN_RENDERER, HANGING_SIGN_RENDERER)
        for (unit in units) {
            val unitActions = actions.getOrPut(unit) { mutableListOf() }
            var unitUsesSignBridge = false
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.isInterface) continue
                val extIdx = type.extendedTypes.indexOfFirst { ext ->
                    val qn = runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull()
                    qn in signClasses || ext.nameAsString in setOf("SignRenderer", "HangingSignRenderer")
                }
                if (extIdx < 0) continue
                val ext = type.extendedTypes[extIdx]
                val resolvedExt = runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull()
                val isHanging = resolvedExt == HANGING_SIGN_RENDERER || ext.nameAsString == "HangingSignRenderer"
                val targetName = if (isHanging) "$pkg.LegacyHangingSignRenderer" else "$pkg.LegacySignRenderer"
                legacyTypes += type
                renderers = true
                signRenderers = true
                if (isHanging) hangingSignRenderers = true
                unitUsesSignBridge = true
                unitActions += {
                    type.extendedTypes[extIdx] = StaticJavaParser.parseClassOrInterfaceType(targetName)
                }
            }
            val signModelUses = unit.findAll(ClassOrInterfaceType::class.java).filter { t ->
                val qn = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                qn in setOf("$SIGN_RENDERER.SignModel", "$HANGING_SIGN_RENDERER.HangingSignModel", SIGN_RENDERER, HANGING_SIGN_RENDERER) ||
                    (t.nameAsString in setOf("SignModel", "HangingSignModel") &&
                        unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString in signClasses })
            }
            if (signModelUses.isNotEmpty() || unitUsesSignBridge) {
                for (t in signModelUses) {
                    val parentDecl = t.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
                    if (parentDecl != null && parentDecl.extendedTypes.any { it === t }) continue
                    val simple = t.nameAsString
                    val resolved = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
                    val targetType = when {
                        resolved == "$HANGING_SIGN_RENDERER.HangingSignModel" || simple == "HangingSignModel" -> {
                            renderers = true
                            signRenderers = true
                            hangingSignRenderers = true
                            "$pkg.LegacyHangingSignRenderer.HangingSignModel"
                        }
                        resolved == "$SIGN_RENDERER.SignModel" || simple == "SignModel" -> {
                            renderers = true
                            signRenderers = true
                            "$pkg.LegacySignRenderer.SignModel"
                        }
                        resolved == HANGING_SIGN_RENDERER || simple == "HangingSignRenderer" -> {
                            renderers = true
                            signRenderers = true
                            hangingSignRenderers = true
                            "$pkg.LegacyHangingSignRenderer"
                        }
                        resolved == SIGN_RENDERER || simple == "SignRenderer" -> {
                            renderers = true
                            signRenderers = true
                            "$pkg.LegacySignRenderer"
                        }
                        else -> continue
                    }
                    unitUsesSignBridge = true
                    unitActions += { t.replace(StaticJavaParser.parseClassOrInterfaceType(targetType)) }
                }
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    val scopeStr = call.scope.orElse(null)?.toString()
                    when (call.nameAsString) {
                        "createSignModel" -> if (scopeStr == "SignRenderer" || scopeStr == SIGN_RENDERER ||
                            runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == SIGN_RENDERER) {
                            renderers = true; signRenderers = true; unitUsesSignBridge = true
                            unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacySignRenderer")) }
                        }
                        "createHangingSignModel" -> if (scopeStr == "HangingSignRenderer" || scopeStr == HANGING_SIGN_RENDERER ||
                            runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == HANGING_SIGN_RENDERER) {
                            renderers = true; signRenderers = true; hangingSignRenderers = true; unitUsesSignBridge = true
                            unitActions += { call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyHangingSignRenderer")) }
                        }
                    }
                }
            }
            if (unitUsesSignBridge) {
                for (imp in unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in signClasses }) {
                    unitActions += { imp.remove() }
                }
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.arguments.size != 1) continue
                    val scopeStr = call.scope.orElse(null)?.toString()
                    val isModelLayers = scopeStr == "ModelLayers" || scopeStr == MODEL_LAYERS ||
                        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == MODEL_LAYERS
                    if (!isModelLayers) continue
                    when (call.nameAsString) {
                        "createSignModelName" -> unitActions += { call.setName("createStandingSignModelName") }
                        "createHangingSignModelName" -> unitActions += {
                            call.addArgument(
                                StaticJavaParser.parseExpression("net.minecraft.world.level.block.HangingSignBlock.Attachment.CEILING")
                            )
                        }
                    }
                }
            }
        }
    }

    private fun bindCustomItemExtensionInstanceOf(units: List<CompilationUnit>) {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        for (unit in units) for (test in unit.findAll(InstanceOfExpr::class.java)) {
            val renderer = test.expression as? MethodCallExpr ?: continue
            if (renderer.nameAsString != "getCustomRenderer" || renderer.arguments.isNotEmpty()) continue
            val ofCall = renderer.scope.orElse(null) as? MethodCallExpr ?: continue
            if (ofCall.nameAsString != "of" || ofCall.arguments.size != 1 ||
                runCatching { renderer.resolve().declaringType().qualifiedName }.getOrNull() != CLIENT_ITEM_EXTENSIONS) continue
            val targetType = runCatching { test.type.resolve().asReferenceType() }.getOrNull() ?: continue
            if (targetType.allAncestors.none { it.qualifiedName == ITEM_STACK_RENDERER }) continue
            val itemArg = ofCall.getArgument(0)
            val condition = parser.parseExpression<Expression>(
                "IClientItemExtensions.of($itemArg) instanceof $pkg.LegacyClientItemExtensions extensions" +
                    " && extensions.getCustomRenderer() instanceof ${test.type}"
            )
            check(condition.isSuccessful) { "Cannot parse custom item renderer instanceof condition: ${condition.problems}" }
            actions.getOrPut(unit) { mutableListOf() } += {
                check(test.replace(LexicalPreservingPrinter.setup(condition.result.orElseThrow())))
            }
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        failures[unit]?.let { throw IllegalArgumentException(it) }
        return actions[unit].orEmpty()
    }
    fun reprints(unit: CompilationUnit): List<Expression> = reprints[unit].orEmpty()

    fun generated(): Map<Path, String> {
        val names = (if (renderers || items || itemModels) listOf("LegacyBlockEntityRenderer") else emptyList()) +
            (if (signRenderers || hangingSignRenderers) listOf("LegacySignRenderer") else emptyList()) +
            (if (hangingSignRenderers) listOf("LegacyHangingSignRenderer") else emptyList()) +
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
