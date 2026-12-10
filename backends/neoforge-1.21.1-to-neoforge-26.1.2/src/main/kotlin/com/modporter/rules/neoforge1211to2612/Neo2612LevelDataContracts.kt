package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import java.nio.file.Path

/**
 * Level data spawn and weather accessors (1.21.1 `world/level/storage/{LevelData,ServerLevelData,PrimaryLevelData,
 * DerivedLevelData}.java`; 26.1.2 the same files and `world/level/saveddata/WeatherData.java`).
 *
 * - `getSpawnPos()`/`getSpawnAngle()` became the components of `getRespawnData()` (`pos()`, `yaw()`) on every
 *   `LevelData`, so a call bound to `LevelData` becomes `getRespawnData().pos()` / `.yaw()`.
 * - Weather left level data for the server-wide `WeatherData` (`ServerLevel.getWeatherData()` is
 *   `MinecraftServer.getWeatherData()`). In 1.21.1 the server's overworld `PrimaryLevelData` held that weather,
 *   every other server level's `DerivedLevelData` read it and ignored writes. A weather call on the level data of a
 *   statically typed `ServerLevel` becomes a generated helper call that reproduces exactly that, and throws for any
 *   other level data (a mod's own `ServerLevelData`), whose 1.21.1 weather has no 26.1.2 owner. Receivers are
 *   `level.getLevelData()` itself or an effectively final local initialized by it, whose level expression is then
 *   captured once in a fresh local just before the declaration. Client level data (`Level` receivers) had a client
 *   weather flag that 26.1.2 no longer has and stays unmigrated.
 */
internal class Neo2612LevelDataContracts {
    private val users = mutableSetOf<Path>()

    /** Read-only admission shared with the fallback boolean-weather family before either planner mutates nodes. */
    fun ownsWeatherCall(call: MethodCallExpr, types: TypeSolver): Boolean {
        if (call.nameAsString !in WEATHER || call.arguments.size != (if (call.nameAsString.startsWith("set")) 1 else 0)) return false
        val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: return false
        if (!levelData(method)) return false
        val receiver = call.scope.orElse(null) ?: return false
        return levelOf(receiver, types) != null || localInitializedFromLevel(receiver, types) != null
    }

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val captures = java.util.IdentityHashMap<VariableDeclarator, String>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val spawn = SPAWN[call.nameAsString]
            val weather = call.nameAsString in WEATHER
            if (spawn == null && !weather) continue
            if (call.arguments.size != (if (call.nameAsString.startsWith("set")) 1 else 0)) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (!levelData(resolved)) continue
            val receiver = call.scope.orElse(null) ?: continue
            if (spawn != null) {
                actions += call to {
                    call.setName("getRespawnData")
                    val placeholder = NullLiteralExpr()
                    call.replace(placeholder)
                    placeholder.replace(MethodCallExpr(call, spawn))
                }
                continue
            }
            val direct = levelOf(receiver, types)
            if (direct != null) {
                users.add(project)
                val helper = helper(project)
                actions += call to {
                    val arguments = NodeList<Expression>(direct)
                    call.arguments.toList().forEach { arguments.add(it) }
                    call.setScope(StaticJavaParser.parseExpression(helper))
                    call.setArguments(arguments)
                }
                continue
            }
            val variable = localInitializedFromLevel(receiver, types) ?: continue
            users.add(project)
            val helper = helper(project)
            val fresh = captures.getOrPut(variable) { freshName(variable) }
            actions += call to {
                val arguments = NodeList<Expression>(NameExpr(fresh), receiver)
                call.arguments.toList().forEach { arguments.add(it) }
                call.setScope(StaticJavaParser.parseExpression(helper))
                call.setArguments(arguments)
            }
        }
        for ((variable, fresh) in captures) {
            val statement = variable.findAncestor(ExpressionStmt::class.java).orElseThrow()
            val block = statement.parentNode.orElseThrow() as BlockStmt
            val level = levelOf(variable.initializer.orElseThrow(), types)!!
            actions += block to {
                val placeholder = NameExpr(fresh)
                level.replace(placeholder)
                block.statements.add(block.statements.indexOf(statement), StaticJavaParser.parseStatement("var $fresh = modporterLevel;").also { captured ->
                    captured.findFirst(NameExpr::class.java) { it.nameAsString == "modporterLevel" }.orElseThrow().replace(level)
                })
            }
        }
        return actions
    }

    private fun levelData(method: ResolvedMethodDeclaration): Boolean = runCatching {
        val owner = method.declaringType()
        owner.qualifiedName == LEVEL_DATA || owner.allAncestors.any { it.qualifiedName == LEVEL_DATA }
    }.getOrDefault(false)

    /** The `ServerLevel` expression of `level.getLevelData()`, under casts and parentheses, or null. */
    private fun levelOf(expression: Expression, types: TypeSolver): Expression? {
        val inner = when (expression) {
            is EnclosedExpr -> return levelOf(expression.inner, types)
            is CastExpr -> return levelOf(expression.expression, types)
            is MethodCallExpr -> expression
            else -> return null
        }
        if (inner.nameAsString != "getLevelData" || inner.arguments.isNotEmpty()) return null
        val level = inner.scope.orElse(null) ?: return null
        val type = runCatching { Neo2612Resolution.type(level, types) }.getOrNull() ?: return null
        if (!type.isReferenceType) return null
        val declaration = type.asReferenceType().typeDeclaration.orElse(null) ?: return null
        val server = declaration.qualifiedName == SERVER_LEVEL || runCatching { declaration.allAncestors.any { it.qualifiedName == SERVER_LEVEL } }.getOrDefault(false)
        return if (server) level else null
    }

    /** An effectively final local in a block statement whose initializer is a `ServerLevel` level data read. */
    private fun localInitializedFromLevel(receiver: Expression, types: TypeSolver): VariableDeclarator? {
        val name = receiver as? NameExpr ?: return null
        val declaration = runCatching { name.resolve().toAst().orElse(null) }.getOrNull() ?: return null
        val variable = (declaration as? VariableDeclarator)
            ?: (declaration as? VariableDeclarationExpr)?.variables?.singleOrNull { it.nameAsString == name.nameAsString } ?: return null
        val expression = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        if (expression.variables.size != 1) return null
        val statement = expression.parentNode.orElse(null) as? ExpressionStmt ?: return null
        if (statement.parentNode.orElse(null) !is BlockStmt) return null
        val initializer = variable.initializer.orElse(null) ?: return null
        if (levelOf(initializer, types) == null) return null
        val scope = statement.parentNode.get()
        val reassigned = scope.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == variable.nameAsString } ||
            scope.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == variable.nameAsString && it.operator.name.contains("CREMENT") }
        return if (reassigned) null else variable
    }

    private fun freshName(variable: VariableDeclarator): String {
        val scope = variable.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).map { it as Node }
            .orElseGet { variable.findCompilationUnit().orElseThrow() }
        val used = scope.findAll(SimpleName::class.java).map { it.identifier }.toSet()
        var candidate = "modporterWeatherLevel"
        var suffix = 0
        while (candidate in used) candidate = "modporterWeatherLevel${++suffix}"
        return candidate
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "Level weather adapter needs a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$owner.v2612.level.LegacyLevelWeather"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in users) return emptyMap()
        val qualified = helper(project)
        val name = qualified.substringAfterLast('.')
        val accessors = buildString {
            for ((method, type) in listOf("isRaining" to "boolean", "isThundering" to "boolean", "getRainTime" to "int",
                    "getThunderTime" to "int", "getClearWeatherTime" to "int")) {
                append("""
                    |
                    |    public static $type $method(ServerLevel level) {
                    |        return $method(level, level.getLevelData());
                    |    }
                    |
                    |    public static $type $method(ServerLevel level, LevelData data) {
                    |        return weather(level, data).$method();
                    |    }
                    |""".trimMargin())
            }
            for ((method, type) in listOf("setRaining" to "boolean", "setThundering" to "boolean", "setRainTime" to "int",
                    "setThunderTime" to "int", "setClearWeatherTime" to "int")) {
                append("""
                    |
                    |    public static void $method(ServerLevel level, $type value) {
                    |        $method(level, level.getLevelData(), value);
                    |    }
                    |
                    |    public static void $method(ServerLevel level, LevelData data, $type value) {
                    |        WeatherData weather = weather(level, data);
                    |        if (!(data instanceof DerivedLevelData)) {
                    |            weather.$method(value);
                    |        }
                    |    }
                    |""".trimMargin())
            }
        }
        val source = """
            |// SPDX-License-Identifier: Apache-2.0
            |package ${qualified.substringBeforeLast('.')};
            |
            |import net.minecraft.server.level.ServerLevel;
            |import net.minecraft.world.level.saveddata.WeatherData;
            |import net.minecraft.world.level.storage.DerivedLevelData;
            |import net.minecraft.world.level.storage.LevelData;
            |
            |/**
            | * NeoForge 1.21.1 level-data weather: the server's overworld PrimaryLevelData held the server weather, and every
            | * other server level's DerivedLevelData read it and ignored writes. Other level data has no 26.1.2 weather owner.
            | */
            |public final class $name {
            |    private $name() {
            |    }
            |
            |    private static WeatherData weather(ServerLevel level, LevelData data) {
            |        if (data == level.getServer().getWorldData().overworldData() || data instanceof DerivedLevelData) {
            |            return level.getWeatherData();
            |        }
            |        throw new UnsupportedOperationException("Weather of " + data.getClass().getName() + " has no 26.1.2 owner");
            |    }
            |$accessors}
            |""".trimMargin()
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val LEVEL_DATA = "net.minecraft.world.level.storage.LevelData"
        private const val SERVER_LEVEL = "net.minecraft.server.level.ServerLevel"
        private val SPAWN = mapOf("getSpawnPos" to "pos", "getSpawnAngle" to "yaw")
        private val WEATHER = setOf("isRaining", "isThundering", "getRainTime", "getThunderTime", "getClearWeatherTime",
            "setRaining", "setThundering", "setRainTime", "setThunderTime", "setClearWeatherTime")
        val names = listOf(LEVEL_DATA, "net.minecraft.world.level.storage.ServerLevelData")
    }
}
