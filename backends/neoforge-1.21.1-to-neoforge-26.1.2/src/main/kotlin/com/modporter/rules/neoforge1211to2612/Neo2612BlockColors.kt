package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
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
        const val BLOCK_COLORS = "net.minecraft.client.color.block.BlockColors"
        const val EVENT = "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Block"
        const val COLOR = "net.minecraft.client.color.block.BlockColor"
        const val GETTER = "net.minecraft.world.level.BlockAndTintGetter"
        const val TARGET_GETTER = "net.minecraft.client.renderer.block.BlockAndTintGetter"
        /** The 1.21.1 vanilla client models use tintindex 0 and 1 (block/flowerbed_*). */
        const val VANILLA_MAX_TINT = 1
    }

    private fun isBlockColorsAccessor(decl: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Boolean {
        val ast = decl.toAst().orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        return isBlockColorsAccessorAst(ast)
    }

    private fun isBlockColorsAccessorAst(type: ClassOrInterfaceDeclaration): Boolean {
        if (!type.isInterface || type.methods.size != 1 || type.fields.isNotEmpty()) return false
        val mixinAnn = type.getAnnotationByName("Mixin").orElse(null) ?: return false
        val targetExpr = when (mixinAnn) {
            is SingleMemberAnnotationExpr -> mixinAnn.memberValue
            is NormalAnnotationExpr -> mixinAnn.pairs.singleOrNull { it.nameAsString == "value" }?.value
            else -> null
        } as? ClassExpr ?: return false
        val targetFqn = runCatching { targetExpr.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return false
        if (targetFqn != BLOCK_COLORS) return false
        val getter = type.methods.single()
        if (getter.parameters.isNotEmpty() || !getter.getAnnotationByName("Accessor").isPresent) return false
        val retType = runCatching { getter.type.resolve().asReferenceType() }.getOrNull() ?: return false
        if (retType.qualifiedName != "java.util.Map") return false
        val typeArgs = retType.typeParametersValues()
        return typeArgs.size == 2 &&
            typeArgs[0].isReferenceType && typeArgs[0].asReferenceType().qualifiedName == "net.minecraft.world.level.block.Block" &&
            typeArgs[1].isReferenceType && typeArgs[1].asReferenceType().qualifiedName == COLOR
    }

    fun retires(project: Path, unit: CompilationUnit, mixins: Neo2612GeneratedMixins): Boolean {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (!isBlockColorsAccessorAst(type)) return false
        val fqn = type.fullyQualifiedName.orElse(null) ?: return false
        val resourcesRoot = project.resolve("src/main/resources")
        if (resourcesRoot.isDirectory()) {
            Files.walk(resourcesRoot).use { stream ->
                stream.filter { it.isRegularFile() && it.fileName.toString().endsWith(".mixins.json") }.forEach { config ->
                    val pkg = Regex(""""package"\s*:\s*"([^"]+)"""").find(config.readText())?.groupValues?.get(1) ?: return@forEach
                    if (fqn.startsWith("$pkg.")) {
                        val rel = resourcesRoot.relativize(config).toString().replace('\\', '/')
                        mixins.retire(project, rel, fqn.removePrefix("$pkg."))
                    }
                }
            }
        }
        return true
    }

    private fun helper(project: Path) = "com.modporter.generated.${requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
        "Block colours need a literal owning mod_id; a library registers them for its consumers"
    }}.v2612.client.LegacyBlockTints"

    private fun describe(type: com.github.javaparser.ast.type.Type) = runCatching { type.resolve().describe() }.getOrNull()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver? = null): List<() -> Unit> {
        // A library's colour types and listeners are its own contract (Neo2612LibraryClientContracts).
        if (Neo2612LibraryClientContracts.isLibrary(project)) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        val lambdas = mutableListOf<Expression>()
        val colorReads = mutableListOf<MethodCallExpr>()
        val helper = runCatching { helper(project) }.getOrNull()
        for (method in unit.findAll(MethodDeclaration::class.java).filter { it.parameters.size == 1 && describe(it.getParameter(0).type) == EVENT }) {
            val parameter = method.getParameter(0)
            val uses = method.findAll(NameExpr::class.java).filter { it.nameAsString == parameter.nameAsString }
            val colorLocals = mutableListOf<com.github.javaparser.ast.body.VariableDeclarator>()
            val accessorInits = mutableListOf<Pair<Expression, String>>()
            val calls = uses.mapNotNull { use ->
                val call = (use.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === use }
                if (call != null && call.nameAsString == "getBlockColors" && call.arguments.isEmpty()) {
                    val unwrapped = generateSequence<Expression>(call) { e ->
                        (e.parentNode.orElse(null) as? EnclosedExpr)?.takeIf { it.inner === e }
                    }.last()
                    val cast = unwrapped.parentNode.orElse(null) as? CastExpr
                    val castOuter = cast?.let {
                        generateSequence<Expression>(it) { e ->
                            (e.parentNode.orElse(null) as? EnclosedExpr)?.takeIf { it.inner === e }
                        }.last()
                    }
                    val getter = castOuter?.parentNode?.orElse(null) as? MethodCallExpr
                    val accessorFqn = if (cast != null && getter != null && getter.scope.orElse(null) === castOuter && getter.arguments.isEmpty()) {
                        runCatching { cast.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
                            ?.takeIf { isBlockColorsAccessor(it) }
                            ?.qualifiedName
                    } else null
                    if (accessorFqn != null && getter != null) {
                        accessorInits += getter to accessorFqn
                        return@mapNotNull null
                    }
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
            // A BlockColors local is read only by getColor(state, level, pos, tintIndex) inside a registered colour handler
            // (runs at colour/render time after block colours initialize) or for a block this listener registers.
            val deferredHandlers = calls.map { it.getArgument(0) }
                .filter { it is LambdaExpr || (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }
            val registered = calls.flatMap { it.arguments.drop(1) }.map { it.toString() }.toSet()
            for (local in colorLocals) {
                for (read in method.findAll(NameExpr::class.java).filter { it.nameAsString == local.nameAsString && it.parentNode.orElse(null) !== local }) {
                    val call = (read.parentNode.orElse(null) as? MethodCallExpr)?.takeIf { it.scope.orElse(null) === read && it.nameAsString == "getColor" && it.arguments.size == 4 }
                    val state = call?.getArgument(0) as? MethodCallExpr
                    val block = state?.takeIf { it.nameAsString == "defaultBlockState" && it.arguments.isEmpty() }?.scope?.orElse(null)
                    val deferred = call != null && deferredHandlers.any { it.isAncestorOf(call) }
                    val vanillaBlock = block != null && ((block is FieldAccessExpr && block.scope.toString() in setOf("Blocks", "net.minecraft.world.level.block.Blocks")) ||
                        runCatching { (block as? com.github.javaparser.resolution.Resolvable<*>)?.resolve() as? com.github.javaparser.resolution.declarations.ResolvedValueDeclaration }
                            .getOrNull()?.takeIf { it.isField }?.asField()?.declaringType()?.qualifiedName == "net.minecraft.world.level.block.Blocks")
                    require(call != null && block != null && (block.toString() in registered || (deferred && vanillaBlock))) {
                        "Block colour event's BlockColors is read other than as getColor(state, level, pos, tint) on a block this listener colours or a vanilla block inside a registered handler: ${read.parentNode.orElse(read)}"
                    }
                    colorReads += call
                }
            }
            val listenerHelper = helper ?: helper(project)
            used = true; helperRequired = true
            actions += {
                for (read in colorReads) read.setScope(StaticJavaParser.parseExpression(listenerHelper))
                for (local in colorLocals) local.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).ifPresent { it.remove() }
                for ((getter, accessorFqn) in accessorInits) {
                    getter.replace(StaticJavaParser.parseExpression("$listenerHelper.blockColorsView(${parameter.nameAsString})"))
                    unit.imports.removeIf { !it.isAsterisk && it.nameAsString == accessorFqn }
                }
            }
            actions += { parameter.setType("net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.BlockTintSources") }
            for (call in calls) {
                val color = call.getArgument(0)
                if (color is LambdaExpr) lambdas += color
                actions += { color.replace(MethodCallExpr(StaticJavaParser.parseExpression(listenerHelper), "layers", com.github.javaparser.ast.NodeList(color.clone()))) }
            }
        }
        // Wrapper classes holding a final RegisterColorHandlersEvent.Block field initialized by a single-parameter
        // constructor whose only field uses are register(color, blocks) and getBlockColors().
        for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (owner.isInterface) continue
            val fieldDecl = owner.fields.singleOrNull { fd ->
                fd.isFinal && fd.variables.size == 1 && describe(fd.variables.single().type) == EVENT
            } ?: continue
            val fieldVar = fieldDecl.variables.single()
            val ctor = owner.constructors.singleOrNull { c ->
                c.parameters.size == 1 && describe(c.getParameter(0).type) == EVENT
            } ?: continue
            val ctorParam = ctor.getParameter(0)
            val fieldName = fieldVar.nameAsString
            val registerCalls = mutableListOf<MethodCallExpr>()
            var wrapperValid = true
            for (method in owner.methods) {
                for (use in method.findAll(NameExpr::class.java).filter { it.nameAsString == fieldName }) {
                    val parent = use.parentNode.orElse(null) as? MethodCallExpr
                    if (parent == null || parent.scope.orElse(null) !== use) { wrapperValid = false; break }
                    when {
                        parent.nameAsString == "register" && parent.arguments.size == 2 -> registerCalls += parent
                        parent.nameAsString == "getBlockColors" && parent.arguments.isEmpty() -> Unit
                        else -> { wrapperValid = false; break }
                    }
                }
                if (!wrapperValid) break
            }
            if (!wrapperValid || registerCalls.isEmpty()) continue
            val wrapperHelper = helper ?: helper(project)
            used = true; helperRequired = true
            val targetEvent = "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.BlockTintSources"
            actions += {
                fieldVar.setType(StaticJavaParser.parseClassOrInterfaceType(targetEvent))
                ctorParam.setType(StaticJavaParser.parseClassOrInterfaceType(targetEvent))
            }
            for (call in registerCalls) {
                val color = call.getArgument(0)
                if (color is LambdaExpr) lambdas += color
                actions += {
                    color.replace(MethodCallExpr(StaticJavaParser.parseExpression(wrapperHelper), "layers", com.github.javaparser.ast.NodeList(color.clone())))
                }
            }
        }
        // Standalone ((AccessorBlockColors) bcs).accessor() calls outside RegisterColorHandlersEvent listeners.
        val handledAccessorGetters = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>())
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.arguments.isNotEmpty() || call in handledAccessorGetters) continue
            val scope = call.scope.orElse(null) ?: continue
            val unwrappedScope = generateSequence<Expression>(scope) { e ->
                (e as? EnclosedExpr)?.inner
            }.last()
            val cast = unwrappedScope as? CastExpr ?: continue
            val accessorDecl = runCatching { cast.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull() ?: continue
            if (!isBlockColorsAccessor(accessorDecl)) continue
            val innerCall = generateSequence<Expression>(cast.expression) { e -> (e as? EnclosedExpr)?.inner }.last()
            // Listener-local `((AccessorBlockColors) event.getBlockColors()).accessor()` is already rewritten above.
            if (innerCall is MethodCallExpr && innerCall.nameAsString == "getBlockColors" && innerCall.arguments.isEmpty() &&
                call.findAncestor(MethodDeclaration::class.java).map { m ->
                    m.parameters.size == 1 && describe(m.getParameter(0).type) == EVENT
                }.orElse(false)
            ) continue
            val accessorFqn = accessorDecl.qualifiedName
            val viewHelper = helper ?: helper(project)
            used = true; helperRequired = true
            handledAccessorGetters += call
            actions += {
                val targetExpr = cast.expression.clone()
                call.replace(MethodCallExpr(StaticJavaParser.parseExpression(viewHelper), "blockColorsView", com.github.javaparser.ast.NodeList(targetExpr)))
                unit.imports.removeIf { !it.isStatic && !it.isAsterisk && it.nameAsString == accessorFqn }
            }
        }
        // Standalone 4-arg BlockColors#getColor(state, level, pos, tintIndex) calls outside listener colorLocals.
        fun isNullArg(expression: Expression): Boolean = when (expression) {
            is NullLiteralExpr -> true
            is CastExpr -> isNullArg(expression.expression)
            is EnclosedExpr -> isNullArg(expression.inner)
            else -> false
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getColor" || call.arguments.size != 4 || call in colorReads) continue
            if (isNullArg(call.getArgument(1)) && isNullArg(call.getArgument(2))) continue
            val inItemColorListener = call.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { m ->
                m.parameters.size == 1 && describe(m.getParameter(0).type) == "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item"
            } == true
            if (inItemColorListener) continue
            val scope = call.scope.orElse(null) ?: continue
            val ownerFqn = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                ?: types?.let { runCatching { Neo2612Resolution.receiverType(call, it).asReferenceType().qualifiedName }.getOrNull() }
                ?: runCatching { scope.calculateResolvedType().asReferenceType().qualifiedName }.getOrNull()
            if (ownerFqn != BLOCK_COLORS) continue
            val callHelper = helper ?: helper(project)
            used = true; helperRequired = true
            actions += {
                val replacement = MethodCallExpr(StaticJavaParser.parseExpression(callHelper), "getColor")
                    .addArgument(scope.clone())
                call.arguments.forEach { replacement.addArgument(it.clone()) }
                check(call.replace(replacement))
            }
        }
        // 1.21.1 BlockColor implementations and explicitly typed colour lambdas.
        val colorTypes = unit.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == "BlockColor" && describe(it) == COLOR }
        val getterTypes = mutableListOf<ClassOrInterfaceType>()
        for (type in colorTypes) {
            val typeHelper = helper ?: helper(project)
            used = true; helperRequired = true
            val owner = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            if (owner != null) owner.methods.filter { it.nameAsString == "getColor" && it.parameters.size == 4 }.forEach { method ->
                method.parameters.mapNotNull { (it.type as? ClassOrInterfaceType)?.takeIf { t -> describe(t) == GETTER } }.forEach { getterTypes += it }
            }
            actions += { type.replace(StaticJavaParser.parseClassOrInterfaceType("$typeHelper.BlockColor")) }
        }
        for (lambda in lambdas) (lambda as LambdaExpr).parameters.mapNotNull { (it.type as? ClassOrInterfaceType)?.takeIf { t -> describe(t) == GETTER } }.forEach { getterTypes += it }
        if (colorTypes.isNotEmpty()) {
            for (lambda in unit.findAll(LambdaExpr::class.java)) {
                if (lambda.parameters.size != 4) continue
                (lambda.getParameter(1).type as? ClassOrInterfaceType)?.takeIf { t -> describe(t) == GETTER }?.let { getterTypes += it }
            }
        }
        for (type in getterTypes) actions += { type.replace(StaticJavaParser.parseClassOrInterfaceType(TARGET_GETTER)) }
        if (colorTypes.isNotEmpty() || getterTypes.isNotEmpty() ||
            unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == COLOR }
        ) actions += {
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
