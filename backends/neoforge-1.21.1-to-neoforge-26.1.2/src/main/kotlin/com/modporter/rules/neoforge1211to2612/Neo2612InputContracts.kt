package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.nio.file.Files
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.Properties
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/** Preserve the source window object when the native key API stops accepting its handle. */
internal object Neo2612InputContracts {
    private const val WINDOW = "com.mojang.blaze3d.platform.Window"
    private const val SCREEN = "net.minecraft.client.gui.screens.Screen"
    private const val CLIENT = "net.minecraft.client.Minecraft.getInstance()"
    private val MODIFIER_QUERIES = setOf("hasControlDown", "hasAltDown")

    fun englishLangPath(project: Path): Path? {
        val modId = Neo2612ModMetadata.modIdOrNull(project) ?: return null
        return project.resolve("src/generated/resources/assets/$modId/lang/en_us.json")
            .takeIf { Files.isRegularFile(it) }
    }

    fun planKeyCategories(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val modId = Neo2612ModMetadata.modIdOrNull(project) ?: return emptyList()
        val owner = unit.types.singleOrNull() ?: return emptyList()
        val register = owner.getMethodsByName("register").singleOrNull() ?: return emptyList()
        if (register.parameters.size != 1) return emptyList()
        val eventType = runCatching { register.getParameter(0).type.resolve().describe() }.getOrNull()
        if (eventType != null && eventType != "net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent") return emptyList()
        val constructor = register.findAll(ObjectCreationExpr::class.java).singleOrNull {
            it.type.nameAsString == "KeyMapping" && it.arguments.size == 3
        } ?: return emptyList()
        val eventName = register.getParameter(0).nameAsString
        val categoryExpr = constructor.getArgument(2).clone()
        val categoryKey = "key.category.$modId.controls"
        val active = owner.getMethodsByName("doesModifierAndCodeMatch").singleOrNull()
            ?.findAll(MethodCallExpr::class.java)
            ?.singleOrNull {
                it.nameAsString == "getActiveModifier" && it.scope.orElse(null)?.toString() == "KeyModifier" && it.arguments.isEmpty()
            }
        val lang = owner.getMethodsByName("provideLang").singleOrNull()?.takeIf { it.parameters.size == 1 }
        return listOf({
            val body = register.body.orElseThrow()
            body.addStatement(0, StaticJavaParser.parseStatement(
                """net.minecraft.client.KeyMapping.Category category = new net.minecraft.client.KeyMapping.Category(net.minecraft.resources.Identifier.fromNamespaceAndPath("$modId", "controls"));"""))
            body.addStatement(1, StaticJavaParser.parseStatement("$eventName.registerCategory(category);"))
            constructor.setArgument(2, NameExpr("category"))
            active?.let {
                check(it.replace(StaticJavaParser.parseExpression(
                    "KeyModifier.getActiveModifiers().stream().findFirst().orElse(KeyModifier.NONE)")))
            }
            lang?.let { provideLang ->
                val consumerName = provideLang.getParameter(0).nameAsString
                provideLang.body.orElseThrow().addStatement(0, StaticJavaParser.parseStatement(
                    """$consumerName.accept("$categoryKey", $categoryExpr);"""))
            }
        })
    }

    fun categoryLanguage(project: Path, before: String): String {
        val modId = requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
            "Key category language update needs a literal mod_id or neoforge.mods.toml modId"
        }
        val displayName = displayName(project, modId)
        val key = "key.category.$modId.controls"
        val existing = Json.parseToJsonElement(before).jsonObject[key]
        if (existing != null) {
            require(existing == JsonPrimitive(displayName)) { "Key category $key already has a different English label" }
            return before
        }
        val firstProperty = before.indexOf('"')
        require(firstProperty >= 0) { "Generated English language file has no entries" }
        val lineEnding = if ("\r\n" in before) "\r\n" else "\n"
        return before.substring(0, firstProperty) + "${JsonPrimitive(key)}: ${JsonPrimitive(displayName)},$lineEnding  " +
            before.substring(firstProperty)
    }

    private fun displayName(project: Path, modId: String): String {
        val toml = project.resolve("src/main/resources/META-INF/neoforge.mods.toml")
        if (toml.isRegularFile()) {
            val raw = Regex("""(?m)^\s*displayName\s*=\s*"([^"]+)"""").find(toml.readText())?.groupValues?.get(1)
            if (raw != null && !raw.contains("\${")) return raw
        }
        var directory: Path? = project.toAbsolutePath().normalize()
        while (directory != null) {
            val propsFile = directory.resolve("gradle.properties")
            if (propsFile.isRegularFile()) {
                val props = Properties().apply { propsFile.toFile().inputStream().use { load(it) } }
                val name = props.getProperty("mod_name")?.trim()
                if (!name.isNullOrEmpty()) return name
            }
            if (listOf("settings.gradle", "settings.gradle.kts").any { directory!!.resolve(it).isRegularFile() }) break
            directory = directory.parent
        }
        return modId.replaceFirstChar { it.uppercaseChar() }
    }

    private fun windowHandle(expression: Expression): MethodCallExpr? = (expression as? MethodCallExpr)?.takeIf { handle ->
        handle.nameAsString == "getWindow" && handle.arguments.isEmpty() && handle.scope.isPresent &&
            handle.resolve().declaringType().qualifiedName == WINDOW
    }

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        // A handle held in a local keeps its single source evaluation: the window object is
        // captured once in a fresh local declared right before it, and key queries use that.
        val captured = IdentityHashMap<VariableDeclarator, String>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "isKeyDown" && it.arguments.size == 2 }) {
            if (call.resolve().declaringType().qualifiedName != "com.mojang.blaze3d.platform.InputConstants") continue
            val argument = call.getArgument(0)
            val direct = windowHandle(argument)
            if (direct != null) {
                val window = direct.scope.orElseThrow()
                actions += { call.setArgument(0, window.clone()) }
                continue
            }
            if (argument is MethodCallExpr) throw IllegalArgumentException("Key query uses a computed native handle without its window contract: $call")
            val variable = (argument as? NameExpr)?.let { name -> runCatching { name.resolve().toAst().orElse(null) }.getOrNull() }?.let { node ->
                (node as? VariableDeclarationExpr)?.variables?.singleOrNull { it.nameAsString == argument.nameAsString } ?: node as? VariableDeclarator
            } ?: throw IllegalArgumentException("Key query needs a source-bound window object: $call")
            val declaration = variable.parentNode.orElse(null) as? VariableDeclarationExpr
            val statement = declaration?.parentNode?.orElse(null) as? ExpressionStmt
            val block = statement?.parentNode?.orElse(null) as? BlockStmt
            val handle = variable.initializer.orElse(null)?.let(::windowHandle)
            val scope = generateSequence(block as Node?) { it.parentNode.orElse(null) }.firstOrNull { it is com.github.javaparser.ast.body.CallableDeclaration<*> || it is com.github.javaparser.ast.expr.LambdaExpr }
            require(handle != null && declaration?.variables?.size == 1 && block != null && scope != null &&
                scope.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == variable.nameAsString } &&
                scope.findAll(UnaryExpr::class.java).none { (it.expression as? NameExpr)?.nameAsString == variable.nameAsString }) {
                "Key query needs a source-bound window object: $call"
            }
            val local = captured.getOrPut(variable) {
                val names = scope!!.findAll(NameExpr::class.java).map { it.nameAsString }.toSet() +
                    scope.findAll(VariableDeclarator::class.java).map { it.nameAsString }
                var fresh = "modporterWindow"
                while (fresh in names) fresh += "_"
                val windowExpression = handle!!.scope.orElseThrow()
                actions += {
                    block!!.statements.addBefore(StaticJavaParser.parseStatement("$WINDOW $fresh = ${windowExpression};"), statement)
                    handle.setScope(NameExpr(fresh))
                }
                fresh
            }
            actions += { call.setArgument(0, NameExpr(local)) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.arguments.isEmpty() && it.nameAsString in MODIFIER_QUERIES }) {
            val resolved = try {
                Neo2612Resolution.method(call, types)
            } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(SCREEN), types)) continue
                throw failure
            }
            if (!resolved.isStatic || resolved.declaringType().qualifiedName != SCREEN) continue
            call.scope.ifPresent { qualifier ->
                val name = qualifier.toString()
                require(name in setOf("Screen", SCREEN) &&
                    !JavaParserFactory.getContext(qualifier, types).solveSymbol(name.substringBefore('.')).isSolved) {
                    "Legacy screen modifier query has an evaluated receiver: $call"
                }
            }
            val target = if (call.nameAsString == "hasControlDown") {
                // 1.21.1 checked Command on macOS. Minecraft#hasControlDown in 26.1.2 checks literal Ctrl.
                val glfw = "org.lwjgl.glfw.GLFW"
                val input = "com.mojang.blaze3d.platform.InputConstants"
                "net.minecraft.client.input.InputQuirks.REPLACE_CTRL_KEY_WITH_CMD_KEY ? " +
                    "$input.isKeyDown($CLIENT.getWindow(), $glfw.GLFW_KEY_LEFT_SUPER) || " +
                    "$input.isKeyDown($CLIENT.getWindow(), $glfw.GLFW_KEY_RIGHT_SUPER) : $CLIENT.hasControlDown()"
            } else "$CLIENT.hasAltDown()"
            val replacement = EnclosedExpr(StaticJavaParser.parseExpression(target))
            actions += { check(call.replace(replacement)) { "Screen modifier query left its source expression: $call" } }
        }
        for (imported in unit.imports.filter {
            it.isStatic && !it.isAsterisk && it.nameAsString.substringBeforeLast('.') == SCREEN &&
                it.nameAsString.substringAfterLast('.') in MODIFIER_QUERIES
        }) {
            actions += { imported.remove() }
        }
        return actions
    }
}
