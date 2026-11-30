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
    private val createSnapshot = Neo2612CreateSourceSnapshot()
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
        val nonAir by lazy { Neo2612NonAirItems(projectUnits) }
        // Only an actual item property or item colour registration needs the owning namespace: a
        // block colour handler in the same file (Registrate's BlockBuilder) is not this contract.
        val id by lazy { owner(project) }
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "register" }
        val rewritten = linkedSetOf<MethodCallExpr>()
        val boundEvents = mutableListOf<com.github.javaparser.ast.type.Type>()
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
            val owner = resolution.getOrThrow()
            if (owner == "net.minecraft.client.renderer.item.ItemProperties") {
                require(call.arguments.size == 3) { "Unsupported legacy property registration: $call" }
                val argument = call.getArgument(1)
                val property = identifier(clipboardInitializer(project, unit, argument) ?: argument, emptyMap(), 0)
                // The generated registry is keyed by property and item; a foreign-namespace property is
                // only this project's own when it is attached to an item this project registers.
                require(property.substringBefore(':') == id || projectItem(call.getArgument(0))) {
                    "Cross-mod or vanilla property replacement needs a shared registry adapter: $property"
                }
                properties += property
                rewritten += call
                actions += { call.setScope(StaticJavaParser.parseExpression(helpers)); call.setName("registerProperty") }
            } else if (owner == "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item") {
                // A library's item colour listeners are its own contract (Neo2612LibraryClientContracts).
                if (Neo2612LibraryClientContracts.isLibrary(project)) continue
                check(id.isNotEmpty())
                val method = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
                val parameter = method.parameters.singleOrNull {
                    val type = it.type.resolve()
                    type.isReferenceType && type.asReferenceType().qualifiedName == owner
                } ?: throw IllegalArgumentException("Color event must have one source-bound parameter: $method")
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
                val blockReads = uses.mapNotNull { use ->
                    val colors = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use && it.nameAsString == "getBlockColors" && it.arguments.isEmpty() }
                        ?: return@mapNotNull null
                    val read = (colors.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === colors && it.nameAsString == "getColor" && it.arguments.size == 4 &&
                        isNull(it.getArgument(1)) && isNull(it.getArgument(2)) }
                        ?: throw IllegalArgumentException("Item colour reads 1.21.1 block colours other than getColor(state, null, null, tint): $method")
                    use to read
                }
                require(uses.all { use ->
                    val parent = use.parentNode.orElse(null)
                    blockReads.any { it.first === use } || (parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "register")
                }) { "Color event has non-registration behavior requiring an explicit lifecycle rule: $method" }
                // The generated table never holds AIR (LegacyItemVisuals#registerColor rejects it), so its colours run only for
                // non-empty stacks; a registration that may resolve to AIR had a 1.21.1 empty-stack colour and fails closed here.
                val air = call.arguments.drop(1).mapNotNull { nonAir.reason(it) }
                require(air.isEmpty()) {
                    "1.21.1 item colour registration may resolve to minecraft:air (ItemColors#register stored asItem(), AIR for a block " +
                        "without a registered BlockItem, and getColor ran that colour for empty stacks): ${air.joinToString("; ")}"
                }
                for ((_, read) in blockReads) {
                    needsBlockTints = true
                    val tints = "com.modporter.generated.$id.v2612.client.LegacyBlockTints"
                    actions += { read.replace(MethodCallExpr(StaticJavaParser.parseExpression(tints), "color",
                        com.github.javaparser.ast.NodeList(read.getArgument(0).clone(), read.getArgument(3).clone()))) }
                }
                hasColors = true
                rewritten += call
                boundEvents += parameter.type
                val isMixinInject = method.annotations.any { it.nameAsString.substringAfterLast('.') == "Inject" }
                val targetEventType = if (isMixinInject) {
                    "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.ItemTintSources"
                } else {
                    "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent"
                }
                actions += {
                    parameter.setType(targetEventType)
                    call.setScope(StaticJavaParser.parseExpression(helpers)); call.setName("registerColor")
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

    /** The pinned client registration and datagen both use the clipboard enum's sole ID initializer. */
    private fun clipboardInitializer(project: Path, unit: CompilationUnit, expression: Expression): Expression? {
        val access = expression as? FieldAccessExpr ?: return null
        if (access.nameAsString != "ID") return null
        val owner = "com.simibubi.create.content.equipment.clipboard.ClipboardOverrides.ClipboardType"
        val declaration = runCatching { access.resolve() }.getOrNull() ?: return null
        if (!declaration.isField || declaration.asField().declaringType().qualifiedName != owner ||
            !createSnapshot.matches(project)) return null
        val clipboard = unit.findAll(EnumDeclaration::class.java).single { it.fullyQualifiedName.orElse(null) == owner }
        val field = clipboard.getFieldByName("ID").orElseThrow()
        require(field.isStatic)
        return field.variables.single().initializer.orElseThrow()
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
}
