package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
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
    private var modId: String? = null
    private val helpers get() = "com.modporter.generated.${requireNotNull(modId)}.v2612.client.LegacyItemVisuals"
    val propertyType get() = "${requireNotNull(modId)}:modporter_legacy_property"
    val tintType get() = "${requireNotNull(modId)}:modporter_legacy_tint"

    private fun owner(project: Path): String {
        val metadata = Properties().apply { project.resolve("gradle.properties").inputStream().use { load(it) } }
        val id = metadata.getProperty("mod_id") ?: metadata.getProperty("modid")
        require(id != null && id.matches(Regex("[a-z][a-z0-9_]{1,63}"))) { "Item visual codecs need a literal owning mod_id" }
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

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val imports = unit.imports.map { it.nameAsString }
        if (imports.none { it.contains("ItemProperties") || it.contains("RegisterColorHandlersEvent") }) return actions
        val id = owner(project)
        val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "register" }
        val rewritten = linkedSetOf<MethodCallExpr>()
        for (call in calls) {
            val owner = call.resolve().declaringType().qualifiedName
            if (owner == "net.minecraft.client.renderer.item.ItemProperties") {
                require(call.arguments.size == 3) { "Unsupported legacy property registration: $call" }
                val property = identifier(call.getArgument(1), emptyMap(), 0)
                require(property.substringBefore(':') == id) { "Cross-mod or vanilla property replacement needs a shared registry adapter: $property" }
                properties += property
                rewritten += call
                actions += { call.setScope(StaticJavaParser.parseExpression(helpers)); call.setName("registerProperty") }
            } else if (owner == "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item") {
                val method = call.findAncestor(MethodDeclaration::class.java).orElseThrow()
                val parameter = method.parameters.singleOrNull {
                    val type = it.type.resolve()
                    type.isReferenceType && type.asReferenceType().qualifiedName == owner
                } ?: throw IllegalArgumentException("Color event must have one source-bound parameter: $method")
                val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }
                require(uses.all { use ->
                    val parent = use.parentNode.orElse(null)
                    parent is MethodCallExpr && parent.scope.orElse(null) === use && parent.nameAsString == "register"
                }) { "Color event has non-registration behavior requiring an explicit lifecycle rule: $method" }
                hasColors = true
                rewritten += call
                actions += {
                    parameter.setType("net.neoforged.fml.event.lifecycle.FMLClientSetupEvent")
                    call.setScope(StaticJavaParser.parseExpression(helpers)); call.setName("registerColor")
                }
            }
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
            .replace("@VANILLA_PROPERTIES@", vanilla.properties.joinToString(",\n        ") {
                "Map.entry(Identifier.parse(\"${it.id}\"), new VanillaProperty(Items.${it.itemField}, VanillaEvaluation.${it.evaluation}))"
            })
        return mapOf(project.resolve("src/main/java/${helpers.replace('.', '/')}.java") to text)
    }

    private fun identifier(expression: Expression, arguments: Map<String, String>, depth: Int): String {
        require(depth < 12) { "Property identifier helper chain is too deep" }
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
        else -> throw IllegalArgumentException("Identifier is not source-constant: $expression")
    }
}
