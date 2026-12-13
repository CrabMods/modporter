package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ReturnStmt
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

@Serializable private data class VanillaProperty(val id: String, val itemField: String, val evaluation: String)
@Serializable private data class VanillaProperties(val from: String, val to: String, val sourceOwner: String,
    val properties: List<VanillaProperty>, val sourceInputs: Map<String, String>)

/** Preserve the registered source callbacks; data definitions select them through target codecs. */
class Neo2612ItemVisuals {
    private val vanilla = Json.decodeFromString<VanillaProperties>(requireNotNull(javaClass.getResourceAsStream(
        "/rules/neoforge1211to2612/vanilla-item-properties.json")).bufferedReader().use { it.readText() }).also { data ->
        require(data.from == "neoforge@1.21.1" && data.to == "neoforge@26.1.2" && data.sourceOwner == "net.minecraft.client.renderer.item.ItemProperties")
        require(data.properties.map { it.id }.distinct().size == data.properties.size)
        require(data.sourceInputs.isNotEmpty() && data.sourceInputs.all { (path, hash) ->
            path.startsWith("net/minecraft/client/") && hash.matches(Regex("[0-9a-f]{64}")) })
        require(data.properties.all { it.id.matches(Regex("minecraft:[a-z0-9_/.-]+")) &&
            it.itemField.matches(Regex("[A-Z_][A-Z0-9_]*")) && it.evaluation in setOf("ACTIVE_USE_SAME_STACK") })
    }
    val properties = linkedSetOf<String>()
    var hasColors = false
        private set
    /** An item colour reads block colours through the generated block tint helper. */
    var needsBlockTints = false
        private set
    /** Item colour tables of linked libraries (Neo2612LinkedClientContracts) the generated tint source consults. */
    private val linkedColors = linkedSetOf<String>()

    /** The generated spawn egg class (Neo2612SpawnEggs) whose 1.21.1 colours the generated item tint keeps, or null. */
    var spawnEggItem: String? = null
        private set
    val spawnEggs get() = spawnEggItem != null

    /** This mod builds 1.21.1 spawn eggs; their item tint is the colour NeoForge 1.21.1 registered for them. */
    fun spawnEggs(project: Path, item: String) {
        owner(project)
        require(spawnEggItem == null || spawnEggItem == item)
        spawnEggItem = item
        hasColors = true
    }

    /** A linked library entry point registers a 1.21.1 item colour for this mod's items. */
    fun linkColors(project: Path, table: String) {
        owner(project)
        linkedColors += table
        hasColors = true
    }
    private var modId: String? = null
    private var cachedNonAir: Pair<List<CompilationUnit>, Neo2612NonAirItems>? = null
    private val helpers get() = "com.modporter.generated.${requireNotNull(modId)}.v2612.client.LegacyItemVisuals"
    val propertyType get() = "${requireNotNull(modId)}:modporter_legacy_property"
    val tintType get() = "${requireNotNull(modId)}:modporter_legacy_tint"

    private fun owner(project: Path): String {
        // A library (Registrate's main source set declares no mod) has no namespace of its own for
        // the generated codecs, and FML injects @EventBusSubscriber classes only for mod containers,
        // so the generated registration would never run inside it.
        val id = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
            if (Neo2612ModMetadata.supportOwner(project) != null)
                "Item visual codecs need a literal owning mod_id; this project declares none (a library), so its tint/property codecs have no proven namespace or registration owner"
            else "Item visual codecs need a literal owning mod_id"
        }
        require(modId == null || modId == id)
        modId = id
        return id
    }

    fun requireVanillaProperty(project: Path, property: String): Boolean {
        if (vanilla.properties.none { it.id == property }) return false
        owner(project)
        properties += property
        return true
    }

    fun plan(project: Path, unit: CompilationUnit, projectUnits: List<CompilationUnit> = listOf(unit)): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val imports = unit.imports.map { it.nameAsString }
        if (imports.none { it.contains("ItemProperties") || it.contains("RegisterColorHandlersEvent") }) return actions
        val nonAir by lazy {
            cachedNonAir?.takeIf { it.first === projectUnits }?.second
                ?: Neo2612NonAirItems(projectUnits).also { cachedNonAir = projectUnits to it }
        }
        // Only an actual item property or item colour registration needs the owning namespace: a
        // block colour handler in the same file (Registrate's BlockBuilder) is not this contract.
        val id by lazy { owner(project) }
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "register" }
        val rewritten = linkedSetOf<MethodCallExpr>()
        val boundEvents = mutableListOf<com.github.javaparser.ast.type.Type>()
        val seenColorMethods = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodDeclaration, Boolean>())
        val owners = setOf("net.minecraft.client.renderer.item.ItemProperties", "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item")
        for (call in calls) {
            // A method reference argument can leave an unrelated receiver's overloads ambiguous to
            // the solver; such a call is outside this contract when its receiver type is unrelated.
            val resolution = runCatching { call.resolve().declaringType().qualifiedName }
            if (resolution.isFailure) {
                // A library's colour listeners are bound by Neo2612LibraryClientContracts without resolving them.
                if (Neo2612LibraryClientContracts.isLibrary(project)) continue
                val receiver = call.scope.map { runCatching { it.calculateResolvedType().describe() }.getOrNull() }.orElse(null)
                if (receiver != null && receiver !in owners && owners.none { receiver.startsWith("$it<") }) continue
            }
            // JavaParser may fail overload inference for a method reference followed by
            // Stream.toArray(ItemLike[]::new). Bind the single event descriptor first.
            val owner = resolution.getOrElse { failed ->
                val event = "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item"
                val declaration = runCatching {
                    call.scope.orElseThrow().calculateResolvedType().asReferenceType().typeDeclaration.orElseThrow()
                }.getOrNull()
                if (declaration?.qualifiedName != event || call.arguments.size != 2 ||
                    call.getArgument(0) !is MethodReferenceExpr || !nonAir.concreteItemMapArray(call.getArgument(1))) throw failed
                val registration = declaration.allMethods.singleOrNull { it.name == "register" }?.declaration ?: throw failed
                if (registration.declaringType().qualifiedName != event || registration.numberOfParams != 2 ||
                    !registration.hasVariadicParameter() || registration.getParam(0).type.describe() != "net.minecraft.client.color.item.ItemColor" ||
                    registration.getParam(1).type.describe() != "net.minecraft.world.level.ItemLike[]") throw failed
                event
            }
            if (owner == "net.minecraft.client.renderer.item.ItemProperties") {
                require(call.arguments.size == 3) { "Unsupported legacy property registration: $call" }
                val argument = call.getArgument(1)
                val property = identifier(clipboardInitializer(project, unit, argument) ?: argument, emptyMap(), 0)
                // The generated registry is keyed by property and item; a foreign-namespace property is
                // only this project's own when it is attached to an item this project registers.
                require(property.substringBefore(':') == id || projectItem(call.getArgument(0)) ||
                    nonAir.ownsRegisteredItem(call.getArgument(0))) {
                    "Cross-mod or vanilla property replacement needs a shared registry adapter: $property"
                }
                properties += property
                rewritten += call
                val fn = call.getArgument(2) as? ObjectCreationExpr
                val fnTypeName = fn?.type?.nameAsString
                val fnResolvedFqn = fn?.let { runCatching { it.type.resolve().asReferenceType().qualifiedName }.getOrNull() }
                val isLegacyPropFn = fn != null && fn.anonymousClassBody.isPresent && fnResolvedFqn in setOf(
                    "net.minecraft.client.renderer.item.ClampedItemPropertyFunction",
                    "net.minecraft.client.renderer.item.ItemPropertyFunction"
                )
                val isClamped = fnResolvedFqn == "net.minecraft.client.renderer.item.ClampedItemPropertyFunction"
                actions += {
                    call.setScope(StaticJavaParser.parseExpression(helpers))
                    call.setName("registerProperty")
                    if (isLegacyPropFn && fn != null) {
                        fn.setType(StaticJavaParser.parseClassOrInterfaceType("$helpers.PropertyFunction"))
                        for (m in fn.anonymousClassBody.orElseThrow().filterIsInstance<MethodDeclaration>()) {
                            if (m.nameAsString == "unclampedCall" && m.parameters.size == 4) {
                                m.setName("call")
                                if (isClamped) {
                                    for (ret in m.findAll(ReturnStmt::class.java)) {
                                        val retExpr = ret.expression.orElse(null) ?: continue
                                        ret.setExpression(
                                            MethodCallExpr(
                                                StaticJavaParser.parseExpression("net.minecraft.util.Mth"),
                                                "clamp",
                                                com.github.javaparser.ast.NodeList(
                                                    retExpr.clone(),
                                                    StaticJavaParser.parseExpression("0.0F"),
                                                    StaticJavaParser.parseExpression("1.0F")
                                                )
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        if (fnTypeName != null && unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == fnTypeName }) {
                            unit.imports.removeIf { !it.isStatic && it.nameAsString in setOf(
                                "net.minecraft.client.renderer.item.ClampedItemPropertyFunction",
                                "net.minecraft.client.renderer.item.ItemPropertyFunction"
                            ) }
                        }
                    }
                }
            } else if (owner == "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item") {
                // A library's item colour listeners are its own contract (Neo2612LibraryClientContracts).
                if (Neo2612LibraryClientContracts.isLibrary(project)) continue
                check(id.isNotEmpty())
                val method = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
                val parameter = method.parameters.singleOrNull {
                    val type = it.type.resolve()
                    type.isReferenceType && type.asReferenceType().qualifiedName == owner
                } ?: throw IllegalArgumentException("Color event must have one source-bound parameter: $method")
                val isMixinInject = method.annotations.any { it.nameAsString.substringAfterLast('.') == "Inject" }
                val targetEventType = if (isMixinInject) {
                    "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.ItemTintSources"
                } else {
                    "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent"
                }
                if (seenColorMethods.add(method)) {
                    val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }
                    // 1.21.1 RegisterColorHandlersEvent.Item.getBlockColors() was Minecraft's BlockColors; its
                    // getColor(state, null, null, i) is the block's colour without a level, which 26.1.2
                    // BlockTintSource.color(state) gives for the generated block colour layers.
                    fun isNull(expression: Expression): Boolean = when (expression) {
                        is NullLiteralExpr -> true
                        is CastExpr -> isNull(expression.expression)
                        is EnclosedExpr -> isNull(expression.inner)
                        else -> false
                    }
                    fun isStatelessGetColor(readCall: MethodCallExpr?): Boolean =
                        readCall != null && readCall.nameAsString == "getColor" && readCall.arguments.size == 4 &&
                            isNull(readCall.getArgument(1)) && isNull(readCall.getArgument(2))
                    val inlineReads = mutableListOf<Pair<NameExpr, MethodCallExpr>>()
                    val colorLocals = mutableListOf<Pair<NameExpr, com.github.javaparser.ast.body.VariableDeclarator>>()
                    val localReads = mutableListOf<MethodCallExpr>()
                    for (use in uses) {
                        val colors = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf {
                            it.scope.orElse(null) === use && it.nameAsString == "getBlockColors" && it.arguments.isEmpty()
                        } ?: continue
                        val directRead = (colors.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === colors }
                        if (directRead != null) {
                            require(isStatelessGetColor(directRead)) {
                                "Item colour reads 1.21.1 block colours other than getColor(state, null, null, tint): $method"
                            }
                            inlineReads += use to directRead
                            continue
                        }
                        val declarator = colors.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
                        val declExpr = declarator?.parentNode?.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr
                        val statement = declExpr?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                        require(declarator != null && declarator.initializer.orElse(null) === colors &&
                            declExpr?.variables?.size == 1 && statement?.parentNode?.orElse(null) === method.body.orElse(null) &&
                            method.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).none {
                                (it.target as? NameExpr)?.nameAsString == declarator.nameAsString
                            }) {
                            "Item colour reads 1.21.1 block colours other than getColor(state, null, null, tint): $method"
                        }
                        colorLocals += use to declarator
                        for (read in method.findAll(NameExpr::class.java).filter {
                            it.nameAsString == declarator.nameAsString && it.parentNode.orElse(null) !== declarator
                        }) {
                            val readCall = (read.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === read }
                            require(isStatelessGetColor(readCall)) {
                                "Item colour reads 1.21.1 block colours other than getColor(state, null, null, tint): $method"
                            }
                            localReads += readCall!!
                        }
                    }
                    require(uses.all { use ->
                        val parent = use.parentNode.orElse(null)
                        inlineReads.any { it.first === use } || colorLocals.any { it.first === use } ||
                            (parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "register")
                    }) { "Color event has non-registration behavior requiring an explicit lifecycle rule: $method" }
                    val allReads = inlineReads.map { it.second } + localReads
                    if (allReads.isNotEmpty() || colorLocals.isNotEmpty()) {
                        val tints = "com.modporter.generated.$id.v2612.client.LegacyBlockTints"
                        if (allReads.isNotEmpty()) needsBlockTints = true
                        actions += {
                            for (read in allReads) {
                                read.replace(MethodCallExpr(StaticJavaParser.parseExpression(tints), "color",
                                    com.github.javaparser.ast.NodeList(read.getArgument(0).clone(), read.getArgument(3).clone())))
                            }
                            for ((_, declarator) in colorLocals) {
                                declarator.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { it.remove() }
                            }
                            if (unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none {
                                    it.nameAsString == "BlockAndTintGetter" && !it.scope.isPresent
                                } && unit.findAll(NameExpr::class.java).none { it.nameAsString == "BlockAndTintGetter" }) {
                                unit.imports.removeIf {
                                    !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.world.level.BlockAndTintGetter"
                                }
                            }
                        }
                    }
                    boundEvents += parameter.type
                    actions += { parameter.setType(targetEventType) }
                }
                // The generated table never holds AIR, so its colours run only for non-empty stacks. If a block without a
                // registered BlockItem (asItem() == AIR) is passed together with an AIR-inert callback, skipping AIR preserves
                // the 1.21.1 behaviour; otherwise any AIR registration still fails closed.
                val inert = isAirInertItemColor(call.getArgument(0), projectUnits)
                val air = call.arguments.drop(1).filter { nonAir.reason(it) != null }
                val blocked = if (inert) air.filter { !nonAir.isBlockHolderWithoutItem(it) } else air
                require(blocked.isEmpty()) {
                    "1.21.1 item colour registration may resolve to minecraft:air (ItemColors#register stored asItem(), AIR for a block " +
                        "without a registered BlockItem, and getColor ran that colour for empty stacks): ${blocked.joinToString("; ") { nonAir.reason(it) ?: it.toString() }}"
                }
                val skipAir = inert && air.isNotEmpty()
                hasColors = true
                rewritten += call
                actions += {
                    call.setScope(StaticJavaParser.parseExpression(helpers))
                    call.setName(if (skipAir) "registerColorSkippingAir" else "registerColor")
                }
            }
        }
        // Any other use of the 1.21.1 item colour event (a class-literal listener, a lambda
        // parameter, a field) registers colours this rule does not transport.
        val stray = unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).firstOrNull { type ->
            type.nameAsString == "Item" && type.scope.map { it.nameAsString == "RegisterColorHandlersEvent" }.orElse(false) &&
                boundEvents.none { bound -> bound === type }
        }
        if (stray != null && !Neo2612LibraryClientContracts.isLibrary(project)) {
            check(id.isNotEmpty())
            throw IllegalArgumentException("Item colour event outside a source-bound handler parameter needs an explicit lifecycle rule: ${stray.parentNode.orElse(stray)}")
        }
        if (rewritten.isNotEmpty()) {
            val remaining = unit.findAll(NameExpr::class.java).filter { it.nameAsString == "ItemProperties" }
                .any { it.parentNode.orElse(null) !in rewritten }
            if (!remaining) unit.imports.filter { it.nameAsString == "net.minecraft.client.renderer.item.ItemProperties" }
                .forEach { imported -> actions += { imported.remove() } }
            actions += {
                for (simple in listOf("ClampedItemPropertyFunction", "ItemPropertyFunction")) {
                    if (unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none { it.nameAsString == simple } &&
                        unit.findAll(NameExpr::class.java).none { it.nameAsString == simple }
                    ) {
                        unit.imports.removeIf { !it.isStatic && it.nameAsString == "net.minecraft.client.renderer.item.$simple" }
                    }
                }
            }
        }
        return actions
    }

    fun generated(project: Path): Map<Path, String> {
        if (properties.isEmpty() && !hasColors) return emptyMap()
        val pkg = helpers.substringBeforeLast('.')
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyItemVisuals.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@MODID@", requireNotNull(modId))
            .replace("@LINKED_COLOR@", if (linkedColors.isEmpty()) "" else "\n            ColorFunction linked = linkedColor(stack.getItem());\n" +
                "            if (linked != null) {\n" +
                "                if (function != null) throw new IllegalStateException(\"1.21.1 item colour of \" + stack.getItem() + \" was registered by this mod and by a linked library; their order is not recorded\");\n" +
                "                function = linked;\n" +
                "            }")
            .replace("@LINKED_COLORS@", if (linkedColors.isEmpty()) "" else "\n\n    /** The colour linked libraries registered for the item through their 1.21.1 entry points, or null. */\n" +
                "    private static @Nullable ColorFunction linkedColor(Item item) {\n" +
                "        ColorFunction result = null;\n" +
                linkedColors.joinToString("") { table ->
                    "        {\n" +
                    "            $table.ItemColor color = $table.get(item);\n" +
                    "            if (color != null) {\n" +
                    "                if (result != null) throw new IllegalStateException(\"1.21.1 item colour of \" + item + \" was registered by two linked libraries\");\n" +
                    "                result = color::getColor;\n" +
                    "            }\n" +
                    "        }\n"
                } + "        return result;\n" +
                "    }")
            .replace("@SPAWN_EGG_COLOR@", spawnEggItem?.let { item ->
                "\n            // 1.21.1 NeoForge DeferredSpawnEggItem (EventPriority.HIGHEST) and vanilla ItemColors registered\n" +
                "            // FastColor.ARGB32.opaque(egg.getColor(layer)) before any mod handler, which replaced it for its items.\n" +
                "            if (function == null && stack.getItem() instanceof $item egg) return net.minecraft.util.ARGB.opaque(egg.getColor(layer));"
            } ?: "")
            .replace("@VANILLA_PROPERTIES@", vanilla.properties.joinToString(",\n        ") {
                "Map.entry(Identifier.parse(\"${it.id}\"), new VanillaProperty(Items.${it.itemField}, VanillaEvaluation.${it.evaluation}))"
            })
        return mapOf(project.resolve("src/main/java/${helpers.replace('.', '/')}.java") to text)
    }

    /** A linked provider writes models under the consuming mod's codecs, so it needs that mod's visual contract. */
    fun datagenContract(project: Path): Pair<Path, String>? {
        if (properties.isEmpty() && !hasColors) return null
        val file = project.resolve("src/main/resources/assets/${requireNotNull(modId)}/$DATAGEN_CONTRACT")
        val contract = buildJsonObject {
            putJsonArray("properties") { properties.sorted().forEach { add(it) } }
            put("colors", hasColors)
        }
        return file to "$contract\n"
    }

    companion object {
        internal const val DATAGEN_CONTRACT = "modporter/legacy_item_visuals.json"
    }

    /** The source initializer of a static final project field, or null for anything else. */
    private fun constantInitializer(expression: Expression): Expression? {
        if (expression !is NameExpr && expression !is FieldAccessExpr) return null
        val simple = if (expression is NameExpr) expression.nameAsString else (expression as FieldAccessExpr).nameAsString
        val declaration = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull() ?: return null
        if (!declaration.isField) return null
        val variable = when (val node = declaration.toAst().orElse(null)) {
            is VariableDeclarator -> node
            is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == simple }
            else -> null
        } ?: return null
        val field = variable.findAncestor(FieldDeclaration::class.java).orElse(null) ?: return null
        return if (field.isFinal && field.isStatic) variable.initializer.orElse(null) else null
    }

    /**
     * An item this project registers itself: `FIELD.get()` on a static final project field
     * initialized by a project DeferredRegister. Only this project's code can attach 1.21.1
     * properties to it, so a vanilla-named property on it replaces nobody else's definition.
     */
    private fun projectItem(expression: Expression): Boolean {
        if (expression !is MethodCallExpr || expression.nameAsString != "get" || expression.arguments.isNonEmpty) return false
        val initializer = constantInitializer(expression.scope.orElse(null) ?: return false) as? MethodCallExpr ?: return false
        // The holder's declaration can come from the solver's own parse, which carries no resolver:
        // bind its register field inside the same class and that field's type through its file imports.
        if (initializer.nameAsString !in setOf("register", "registerItem")) return false
        val register = initializer.scope.orElse(null) as? NameExpr ?: return false
        val owner = initializer.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return false
        val field = owner.getFieldByName(register.nameAsString).orElse(null) ?: return false
        if (!field.isStatic || !field.isFinal || field.variables.singleOrNull()?.initializer?.isPresent != true) return false
        val type = field.elementType as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: return false
        val written = type.nameWithScope
        val unit = field.findCompilationUnit().orElse(null) ?: return false
        val registries = "net.neoforged.neoforge.registries"
        return written == "$registries.DeferredRegister" || written.startsWith("$registries.DeferredRegister.") ||
            (written == "DeferredRegister" || written.startsWith("DeferredRegister.")) && unit.imports.any { imported ->
                !imported.isStatic && (imported.nameAsString == "$registries.DeferredRegister" || imported.isAsterisk && imported.nameAsString == registries)
            } && owner.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java).none { it.nameAsString == "DeferredRegister" }
    }

    private fun identifier(expression: Expression, arguments: Map<String, String>, depth: Int): String {
        require(depth < 12) { "Property identifier helper chain is too deep" }
        // A static final identifier constant is followed to its source initializer.
        if ((expression is NameExpr && expression.nameAsString !in arguments) || expression is FieldAccessExpr) {
            constantInitializer(expression)?.let { return identifier(it, arguments, depth + 1) }
        }
        require(expression is MethodCallExpr) { "Property identifier needs a proven constructor/helper: $expression" }
        val resolved = expression.resolve()
        if (resolved.declaringType().qualifiedName == "net.minecraft.resources.ResourceLocation") {
            return when (expression.nameAsString) {
                "fromNamespaceAndPath" -> string(expression.getArgument(0), arguments) + ":" + string(expression.getArgument(1), arguments)
                "parse", "withDefaultNamespace" -> string(expression.getArgument(0), arguments).let { if (':' in it) it else "minecraft:$it" }
                else -> throw IllegalArgumentException("Unsupported source identifier factory: $expression")
            }
        }
        val method = resolved.toAst().orElse(null) as? MethodDeclaration
            ?: throw IllegalArgumentException("Property identifier helper has no project source: $expression")
        require(method.isStatic && method.body.isPresent && method.body.get().statements.size == 1 && method.body.get().getStatement(0) is ReturnStmt) {
            "Property identifier helper must be a pure single return: $method"
        }
        val values = method.parameters.mapIndexed { index, parameter -> parameter.nameAsString to string(expression.getArgument(index), arguments) }.toMap()
        return identifier((method.body.get().getStatement(0) as ReturnStmt).expression.orElseThrow(), values, depth + 1)
    }

    /** A same-unit enum static ID initializer is constant for client property registration and datagen. */
    private fun clipboardInitializer(project: Path, unit: CompilationUnit, expression: Expression): Expression? {
        val access = expression as? FieldAccessExpr ?: return null
        if (access.nameAsString != "ID") return null
        val declaration = runCatching { access.resolve() }.getOrNull() ?: return null
        if (!declaration.isField) return null
        val owner = declaration.asField().declaringType().qualifiedName
        val enumDecl = unit.findAll(EnumDeclaration::class.java).singleOrNull { it.fullyQualifiedName.orElse(null) == owner } ?: return null
        val field = enumDecl.getFieldByName("ID").orElse(null) ?: return null
        if (!field.isStatic) return null
        return field.variables.singleOrNull()?.initializer?.orElse(null)
    }

    private fun string(expression: Expression, arguments: Map<String, String>): String = when (expression) {
        is StringLiteralExpr -> expression.asString()
        is BinaryExpr -> {
            require(expression.operator == BinaryExpr.Operator.PLUS)
            string(expression.left, arguments) + string(expression.right, arguments)
        }
        is NameExpr, is FieldAccessExpr -> {
            val simple = if (expression is NameExpr) expression.nameAsString else (expression as FieldAccessExpr).nameAsString
            arguments[simple] ?: run {
                val declaration = if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve()
                val node = declaration.toAst().orElse(null)
                val variable = when (node) {
                    is VariableDeclarator -> node
                    is FieldDeclaration -> node.variables.single { it.nameAsString == simple }
                    else -> throw IllegalArgumentException("Identifier constant has no source initializer: $expression")
                }
                val field = variable.findAncestor(FieldDeclaration::class.java).orElseThrow()
                require(field.isFinal && field.isStatic) { "Identifier namespace is mutable: $expression" }
                string(variable.initializer.orElseThrow(), arguments)
            }
        }
        // String#toLowerCase(Locale.ROOT) of a constant: locale-independent, the same JDK method at port time and in game.
        is MethodCallExpr -> {
            val resolved = runCatching { expression.resolve() }.getOrNull()
            val locale = expression.arguments.singleOrNull()?.let { argument ->
                runCatching { (if (argument is FieldAccessExpr) argument.resolve() else (argument as? NameExpr)?.resolve())?.let { it.isField &&
                    it.asField().declaringType().qualifiedName == "java.util.Locale" && it.name == "ROOT" } }.getOrNull()
            } == true
            require(resolved != null && resolved.declaringType().qualifiedName == "java.lang.String" && resolved.name == "toLowerCase" && locale &&
                expression.scope.isPresent) { "Identifier is not source-constant: $expression" }
            string(expression.scope.get(), arguments).lowercase(java.util.Locale.ROOT)
        }
        else -> throw IllegalArgumentException("Identifier is not source-constant: $expression")
    }

    private fun unwrapParens(expression: Expression): Expression = when (expression) {
        is EnclosedExpr -> unwrapParens(expression.inner)
        else -> expression
    }

    /** True when [expression] is an ItemColor callback proven to return opaque white / untinted (-1 or 0xFFFFFF) for AIR stacks. */
    private fun isAirInertItemColor(
        expression: Expression,
        units: List<CompilationUnit>,
        seen: MutableSet<MethodDeclaration> = hashSetOf()
    ): Boolean = when (val expr = unwrapParens(expression)) {
        is LambdaExpr -> {
            if (expr.parameters.size != 2) false
            else isAirInertBody(expr.body, expr.parameters[0].nameAsString)
        }
        is MethodReferenceExpr -> {
            val resolved = runCatching { expr.resolve() }.getOrNull()
            val decl = resolved?.let {
                runCatching { (it as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration)?.wrappedNode }.getOrNull()
            } ?: units.flatMap { it.findAll(MethodDeclaration::class.java) }.firstOrNull { m ->
                m.nameAsString == expr.identifier && m.parameters.size == 2 &&
                    expr.scope.toString().substringAfterLast('.') == m.findAncestor(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)
                        .map { it.nameAsString }.orElse("")
            }
            if (decl == null || decl.parameters.size != 2 || !seen.add(decl)) false
            else decl.body.map { isAirInertBody(it, decl.parameters[0].nameAsString) }.orElse(false)
        }
        else -> false
    }

    private fun isAirInertBody(body: com.github.javaparser.ast.stmt.Statement, stackParam: String): Boolean {
        if (body is com.github.javaparser.ast.stmt.ExpressionStmt) {
            val cond = unwrapParens(body.expression) as? ConditionalExpr ?: return false
            return (isNonAirItemGuard(cond.condition, stackParam, emptySet()) && isOpaqueWhiteDefault(cond.elseExpr)) ||
                (isNegatedNonAirGuard(cond.condition, stackParam, emptySet()) && isOpaqueWhiteDefault(cond.thenExpr))
        }
        val block = body as? com.github.javaparser.ast.stmt.BlockStmt ?: return false
        val itemAliases = mutableSetOf<String>()
        val stmts = block.statements
        var index = 0
        while (index < stmts.size) {
            val stmt = stmts[index]
            if (stmt is com.github.javaparser.ast.stmt.ExpressionStmt && stmt.expression is VariableDeclarationExpr) {
                val vde = stmt.expression as VariableDeclarationExpr
                val allAlias = vde.variables.all { v ->
                    val init = v.initializer.orElse(null)
                    if (init != null && isStackGetItem(init, stackParam, itemAliases)) {
                        itemAliases += v.nameAsString
                        true
                    } else false
                }
                if (allAlias) {
                    index++
                    continue
                }
            }
            break
        }
        if (index == stmts.size - 1 && stmts[index] is ReturnStmt) {
            val ret = unwrapParens((stmts[index] as ReturnStmt).expression.orElse(null) ?: return false)
            if (ret is ConditionalExpr) {
                return (isNonAirItemGuard(ret.condition, stackParam, itemAliases) && isOpaqueWhiteDefault(ret.elseExpr)) ||
                    (isNegatedNonAirGuard(ret.condition, stackParam, itemAliases) && isOpaqueWhiteDefault(ret.thenExpr))
            }
            return false
        }
        val first = stmts.getOrNull(index) as? com.github.javaparser.ast.stmt.IfStmt ?: return false
        if (isNegatedNonAirGuard(first.condition, stackParam, itemAliases) && returnsOpaqueWhite(first.thenStmt)) {
            return true
        }
        if (!isNonAirItemGuard(first.condition, stackParam, itemAliases)) return false
        val elseStmt = first.elseStmt.orElse(null)
        if (elseStmt != null) return returnsOpaqueWhite(elseStmt)
        val next = stmts.getOrNull(index + 1) ?: return false
        return index + 2 == stmts.size && returnsOpaqueWhite(next)
    }

    private fun returnsOpaqueWhite(stmt: com.github.javaparser.ast.stmt.Statement): Boolean = when (stmt) {
        is ReturnStmt -> stmt.expression.map { isOpaqueWhiteDefault(it) }.orElse(false)
        is com.github.javaparser.ast.stmt.BlockStmt -> stmt.statements.singleOrNull()?.let { returnsOpaqueWhite(it) } == true
        else -> false
    }

    private fun isOpaqueWhiteDefault(expression: Expression): Boolean = when (val expr = unwrapParens(expression)) {
        is UnaryExpr -> expr.operator == UnaryExpr.Operator.MINUS &&
            (unwrapParens(expr.expression) as? IntegerLiteralExpr)?.asNumber()?.toLong() == 1L
        is IntegerLiteralExpr -> expr.asNumber().toLong().toInt().let { it == -1 || it == 0xFFFFFF }
        is MethodCallExpr -> expr.nameAsString == "opaque" && expr.arguments.size == 1 && isOpaqueWhiteDefault(expr.getArgument(0))
        else -> false
    }

    private fun isStackGetItem(expr: Expression, stackParam: String, itemAliases: Set<String>): Boolean = when (val e = unwrapParens(expr)) {
        is NameExpr -> e.nameAsString in itemAliases
        is MethodCallExpr -> e.nameAsString == "getItem" && e.arguments.isEmpty() &&
            (e.scope.map { unwrapParens(it) }.orElse(null) as? NameExpr)?.nameAsString == stackParam
        else -> false
    }

    private fun isItemsAir(expr: Expression): Boolean {
        val fa = unwrapParens(expr) as? FieldAccessExpr ?: return false
        if (fa.nameAsString != "AIR") return false
        val resolved = runCatching { fa.resolve() }.getOrNull()
        return if (resolved != null && resolved.isField) {
            resolved.asField().declaringType().qualifiedName == "net.minecraft.world.item.Items"
        } else {
            fa.scope.toString().substringAfterLast('.') == "Items"
        }
    }

    private fun isBlockItemType(type: com.github.javaparser.ast.type.Type): Boolean {
        val cit = type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: return false
        val resolved = runCatching { cit.resolve().asReferenceType() }.getOrNull()
        if (resolved != null) {
            if (resolved.qualifiedName == "net.minecraft.world.item.BlockItem") return true
            return runCatching { resolved.allAncestors.any { it.qualifiedName == "net.minecraft.world.item.BlockItem" } }.getOrDefault(false)
        }
        return cit.nameAsString == "BlockItem" && cit.findCompilationUnit().map { cu ->
            cu.imports.any { !it.isStatic && (it.nameAsString == "net.minecraft.world.item.BlockItem" || (it.isAsterisk && it.nameAsString == "net.minecraft.world.item")) }
        }.orElse(false)
    }

    private fun isNonAirItemGuard(cond: Expression, stackParam: String, itemAliases: Set<String>): Boolean = when (val c = unwrapParens(cond)) {
        is BinaryExpr -> when (c.operator) {
            BinaryExpr.Operator.AND -> isNonAirItemGuard(c.left, stackParam, itemAliases) || isNonAirItemGuard(c.right, stackParam, itemAliases)
            BinaryExpr.Operator.NOT_EQUALS -> (isStackGetItem(c.left, stackParam, itemAliases) && isItemsAir(c.right)) ||
                (isStackGetItem(c.right, stackParam, itemAliases) && isItemsAir(c.left))
            else -> false
        }
        is InstanceOfExpr -> isStackGetItem(c.expression, stackParam, itemAliases) && isBlockItemType(c.type)
        is UnaryExpr -> c.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && isNegatedNonAirGuard(c.expression, stackParam, itemAliases)
        else -> false
    }

    private fun isNegatedNonAirGuard(cond: Expression, stackParam: String, itemAliases: Set<String>): Boolean = when (val c = unwrapParens(cond)) {
        is UnaryExpr -> c.operator == UnaryExpr.Operator.LOGICAL_COMPLEMENT && isNonAirItemGuard(c.expression, stackParam, itemAliases)
        is MethodCallExpr -> c.nameAsString == "isEmpty" && c.arguments.isEmpty() &&
            (c.scope.map { unwrapParens(it) }.orElse(null) as? NameExpr)?.nameAsString == stackParam
        is BinaryExpr -> c.operator == BinaryExpr.Operator.EQUALS &&
            ((isStackGetItem(c.left, stackParam, itemAliases) && isItemsAir(c.right)) ||
                (isStackGetItem(c.right, stackParam, itemAliases) && isItemsAir(c.left)))
        else -> false
    }
}
