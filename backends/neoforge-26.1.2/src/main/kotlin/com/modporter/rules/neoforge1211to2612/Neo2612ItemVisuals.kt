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

/** Preserve the registered source callbacks; data definitions select them through target codecs. */
class Neo2612ItemVisuals {
    val properties = linkedSetOf<String>()
    var hasColors = false
        private set
    private var modId: String? = null
    private val helpers get() = "com.modporter.generated.${requireNotNull(modId)}.v2612.client.LegacyItemVisuals"
    val propertyType get() = "${requireNotNull(modId)}:modporter_legacy_property"
    val tintType get() = "${requireNotNull(modId)}:modporter_legacy_tint"

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val imports = unit.imports.map { it.nameAsString }
        if (imports.none { it.contains("ItemProperties") || it.contains("RegisterColorHandlersEvent") }) return actions
        val metadata = Properties().apply { project.resolve("gradle.properties").inputStream().use { load(it) } }
        val id = metadata.getProperty("mod_id") ?: metadata.getProperty("modid")
        require(id != null && id.matches(Regex("[a-z][a-z0-9_]{1,63}"))) { "Item visual codecs need a literal owning mod_id" }
        require(modId == null || modId == id)
        modId = id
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
