package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.*

/**
 * 1.21.1 block colour handlers (RegisterColorHandlersEvent.Block) as 26.1.2 block tint sources.
 * The handler keeps its source shape and registers each source function through generated
 * per-tint-index adapters: color(state) is the function without a level, colorInWorld(state,
 * level, pos) the function in the level. 1.21.1 BlockColor implementations implement the
 * generated BlockColor with the 26.1.2 client BlockAndTintGetter.
 */
class Neo2612BlockColors {
    private var used = false
    var helperRequired = false
    /** Block tint tables of linked libraries (Neo2612LinkedClientContracts) whose registrations colour this mod's blocks. */
    private val linked = linkedSetOf<String>()
    private val ownedLinked = linkedMapOf<Neo2612GeneratedMixins.Owner, MutableSet<String>>()

    /** A linked library entry point registers a 1.21.1 block colour for this mod's blocks. */
    fun link(table: String, owner: Neo2612GeneratedMixins.Owner? = null) {
        if (owner == null) {
            linked += table
            used = true
        } else {
            require(owner.sourceSet != "main") { "The main mod has no separate block-tint owner" }
            ownedLinked.getOrPut(owner) { linkedSetOf() } += table
        }
    }

    private companion object {
        const val EVENT = "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Block"
        const val COLOR = "net.minecraft.client.color.block.BlockColor"
        const val GETTER = "net.minecraft.world.level.BlockAndTintGetter"
        const val TARGET_GETTER = "net.minecraft.client.renderer.block.BlockAndTintGetter"
        /** The 1.21.1 vanilla client models use tintindex 0 and 1 (block/flowerbed_*). */
        const val VANILLA_MAX_TINT = 1
    }

    private fun helper(project: Path) = "com.modporter.generated.${requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
        "Block colours need a literal owning mod_id; a library registers them for its consumers"
    }}.v2612.client.LegacyBlockTints"

    private fun describe(type: com.github.javaparser.ast.type.Type) = runCatching { type.resolve().describe() }.getOrNull()

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        // A library's colour types and listeners are its own contract (Neo2612LibraryClientContracts).
        if (Neo2612LibraryClientContracts.isLibrary(project)) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        val lambdas = mutableListOf<Expression>()
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.parameters.size == 1 && describe(it.getParameter(0).type) == EVENT }) {
            val parameter = method.getParameter(0)
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }
            val colorLocals = mutableListOf<com.github.javaparser.ast.body.VariableDeclarator>()
            val calls = uses.mapNotNull { use ->
                val call = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use }
                if (call != null && call.nameAsString == "getBlockColors" && call.arguments.isEmpty()) {
                    // 1.21.1 RegisterColorHandlersEvent.Block#getBlockColors: the client's BlockColors, held by a local of the listener.
                    val declarator = call.parentNode.orElse(null) as? com.github.javaparser.ast.body.VariableDeclarator
                    val statement = declarator?.parentNode?.orElse(null)?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt
                    require(declarator != null && declarator.initializer.orElse(null) === call && statement != null &&
                        (declarator.parentNode.get() as VariableDeclarationExpr).variables.size == 1 && statement.parentNode.orElse(null) === method.body.orElse(null)) {
                        "Block colour event's BlockColors is not held by a single local of the listener body: $call"
                    }
                    colorLocals += declarator
                    return@mapNotNull null
                }
                call?.takeIf { it.nameAsString == "register" && it.arguments.isNotEmpty() }
                    ?: throw IllegalArgumentException("Block colour event has non-registration behavior requiring an explicit lifecycle rule: $method")
            }
            // A BlockColors local is read only by getColor(state, level, pos, tintIndex) of a block this listener registers a
            // colour for: 1.21.1 BlockColors#getColor called that block's registered BlockColor with the same arguments.
            val registered = calls.flatMap { it.arguments.drop(1) }.map { it.toString() }.toSet()
            val colorReads = mutableListOf<MethodCallExpr>()
            for (local in colorLocals) {
                for (read in method.findAll(NameExpr::class.java).filter { it.nameAsString == local.nameAsString && it.parentNode.orElse(null) !== local }) {
                    val call = (read.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === read && it.nameAsString == "getColor" && it.arguments.size == 4 }
                    val state = call?.getArgument(0) as? MethodCallExpr
                    val block = state?.takeIf { it.nameAsString == "defaultBlockState" && it.arguments.isEmpty() }?.scope?.orElse(null)
                    require(call != null && block != null && block.toString() in registered) {
                        "Block colour event's BlockColors is read other than as getColor(defaultBlockState of a block this listener colours, level, pos, tint): " +
                            "${read.parentNode.orElse(read)}; 1.21.1 BlockColors held other mods' and vanilla colours, which 26.1.2 tint sources do not reproduce"
                    }
                    colorReads += call
                }
            }
            val helper = helper(project)
            used = true; helperRequired = true
            actions += {
                for (read in colorReads) read.setScope(StaticJavaParser.parseExpression(helper))
                for (local in colorLocals) local.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { it.remove() }
            }
            actions += { parameter.setType("net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.BlockTintSources") }
            for (call in calls) {
                val color = call.getArgument(0)
                if (color is LambdaExpr) lambdas += color
                actions += { color.replace(MethodCallExpr(StaticJavaParser.parseExpression(helper), "layers", com.github.javaparser.ast.NodeList(color.clone()))) }
            }
        }
        // 1.21.1 BlockColor implementations and explicitly typed colour lambdas.
        val colorTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "BlockColor" && describe(it) == COLOR }
        val getterTypes = mutableListOf<ClassOrInterfaceType>()
        for (type in colorTypes) {
            val helper = helper(project)
            used = true; helperRequired = true
            val owner = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            if (owner != null) owner.methods.filter { it.nameAsString == "getColor" && it.parameters.size == 4 }.forEach { method ->
                method.parameters.mapNotNull { (it.type as? ClassOrInterfaceType)?.takeIf { type -> describe(type) == GETTER } }.forEach { getterTypes += it }
            }
            actions += { type.replace(StaticJavaParser.parseClassOrInterfaceType("$helper.BlockColor")) }
        }
        for (lambda in lambdas) (lambda as LambdaExpr).parameters.mapNotNull { (it.type as? ClassOrInterfaceType)?.takeIf { type -> describe(type) == GETTER } }.forEach { getterTypes += it }
        for (type in getterTypes) actions += { type.replace(StaticJavaParser.parseClassOrInterfaceType(TARGET_GETTER)) }
        if (colorTypes.isNotEmpty() || getterTypes.isNotEmpty()) actions += {
            for (imported in unit.imports.filter { it.nameAsString == COLOR || it.nameAsString == GETTER }.toList()) {
                val simple = imported.nameAsString.substringAfterLast('.')
                if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == simple && !it.scope.isPresent } &&
                    unit.findAll(NameExpr::class.java).none { it.nameAsString == simple }) imported.remove()
            }
        }
        return actions
    }

    /** Every tintindex of the project's models and the 1.21.1 vanilla models gets a layer. */
    private fun layers(project: Path, sourceSet: String = "main"): Int {
        val roots = listOf(project.resolve("src/$sourceSet/resources"), project.resolve("src/generated/resources")).filter { it.resolve("assets").isDirectory() }
        val pattern = Regex(""""tintindex"\s*:\s*(\d+)""")
        val projectMax = roots.maxOfOrNull { root ->
            Files.walk(root.resolve("assets")).use { files -> files.filter { it.isRegularFile() && it.extension == "json" && it.toString().replace('\\', '/').contains("/models/") }
                .toList().maxOfOrNull { file -> pattern.findAll(file.readText()).maxOfOrNull { it.groupValues[1].toInt() } ?: -1 } ?: -1 }
        } ?: -1
        return maxOf(projectMax, VANILLA_MAX_TINT) + 1
    }

    fun generated(project: Path, required: Boolean): Map<Path, String> {
        val sourceSetLinks = ownedLinked.map { (owner, tables) ->
            require(Neo2612ModMetadata.sourceSetOwner(project, owner.sourceSet) == owner && Neo2612ModMetadata.namespaceOwner(project, owner.modId) == owner) {
                "Block-tint owner ${owner.modId} in src/${owner.sourceSet} is no longer unique"
            }
            val pkg = "com.modporter.generated.${owner.modId}.v2612.client"
            val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyOwnedBlockTintLinks.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@MODID@", owner.modId)
                .replace("@LINKS@", tables.joinToString("\n") { "        $it.link(\"${owner.modId}\", ${layers(project, owner.sourceSet)});" })
            project.resolve("src/${owner.sourceSet}/java/${pkg.replace('.', '/')}/LegacyOwnedBlockTintLinks.java") to source
        }.toMap()
        if (!helperRequired && !required && linked.isEmpty()) return sourceSetLinks
        val helper = helper(project)
        val modId = requireNotNull(Neo2612ModMetadata.modIdOrNull(project))
        val text = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyBlockTints.java.template")).bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", helper.substringBeforeLast('.')).replace("@LAYERS@", layers(project).toString())
            // Linked libraries register on this mod's bus at normal priority; the layer count is linked first.
            .replace("@SUBSCRIBER@", if (linked.isEmpty()) "" else "@net.neoforged.fml.common.EventBusSubscriber(modid = \"$modId\", value = net.neoforged.api.distmarker.Dist.CLIENT)\n")
            .replace("@EXTENDS@", if (linked.isEmpty()) "" else "extends " + linked.joinToString(", ") { "$it.BlockColor" } + " ")
            .replace("@LINK@", if (linked.isEmpty()) "" else "\n\n    /** The tint layer count of this mod's blocks for the linked libraries' 1.21.1 block colour registrations. */\n" +
                "    @net.neoforged.bus.api.SubscribeEvent(priority = net.neoforged.bus.api.EventPriority.HIGHEST)\n" +
                "    public static void linkLibraries(net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.BlockTintSources event) {\n" +
                linked.joinToString("") { "        $it.link(\"$modId\", LAYERS);\n" } + "    }")
        return sourceSetLinks + (project.resolve("src/main/java/${helper.replace('.', '/')}.java") to text)
    }
}
