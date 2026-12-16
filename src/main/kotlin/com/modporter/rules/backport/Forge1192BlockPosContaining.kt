package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumConstantDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.LongLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/** Map the two authentic BlockPos.containing factories to equivalent old constructors. */
internal object Forge1192BlockPosContaining : Pass {
    override val name = "Forge 1.19.2 native BlockPos coordinate construction"
    override val order = 47
    private const val blockPos = "net.minecraft.core.BlockPos"
    private const val blockItem = "net.minecraft.world.item.BlockItem"
    private const val position = "net.minecraft.core.Position"
    private const val textureParticle = "net.minecraft.client.particle.TextureSheetParticle"

    private const val entity = "net.minecraft.world.entity.Entity"
    private const val helper = "modporterFloorCoordinates"
    private const val positionHelper = "modporterFloorPosition"
    private const val id = "forge1192-blockpos-containing"

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun exactlyImported(unit: CompilationUnit, native: String) =
        unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == native } == 1 &&
            unit.imports.none { !it.isAsterisk && it.nameAsString != native &&
                it.nameAsString.substringAfterLast('.') == native.substringAfterLast('.') }

    // A sibling method's formal parameter cannot capture the package root
    // inserted in this method. Do not apply that exemption to members, nested
    // types, lambdas, locally declared parameters or the active method itself.
    private fun relevantParameters(unit: CompilationUnit, active: MethodDeclaration?): List<Parameter> {
        val all = unit.findAll(Parameter::class.java)
        if (active == null) return all
        val host = active.parentNode.orElse(null) ?: return all
        val kept = mutableListOf<Parameter>()
        for (parameter in all) {
            val enclosing = parameter.parentNode.orElse(null)
            if (parameter.nameAsString == "net" && enclosing is MethodDeclaration &&
                enclosing !== active && enclosing.parentNode.orElse(null) === host) continue
            kept.add(parameter)
        }
        return kept
    }

    private fun declaredNames(unit: CompilationUnit, active: MethodDeclaration? = null) =
        (unit.findAll(TypeDeclaration::class.java).map { it.nameAsString } +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString } +
            unit.findAll(VariableDeclarator::class.java).map { it.nameAsString } +
            relevantParameters(unit, active).map { it.nameAsString } +
            unit.findAll(TypePatternExpr::class.java).map { it.nameAsString }).toSet()

    // In plain and particle callers the inspected inherited lexical scope is
    // the inspected native TextureSheetParticle -> SingleQuadParticle -> Particle
    // ancestry, with no field/type named BlockPos. Do not guess external fields.
    private fun clearContainingScopes(call: MethodCallExpr, unit: CompilationUnit, names: Set<String>, particleAllowed: () -> Boolean): Boolean {
        var parent = call.parentNode.orElse(null)
        while (parent != null) {
            when (parent) {
                is ClassOrInterfaceDeclaration -> {
                    if (parent.isInterface || parent.implementedTypes.isNotEmpty()) return false
                    if (parent.extendedTypes.isNotEmpty() &&
                        !(parent.extendedTypes.singleOrNull()?.nameWithScope == "TextureSheetParticle" &&
                            particleAllowed() && "TextureSheetParticle" !in names && exactlyImported(unit, textureParticle))) return false
                }
                is TypeDeclaration<*>, is EnumConstantDeclaration -> return false
                is ObjectCreationExpr -> if (parent.anonymousClassBody.isPresent) return false
            }
            parent = parent.parentNode.orElse(null)
        }
        return true
    }

    // An exact outer type is not enough. The unqualified this must still name
    // that entity; nested declarations and anonymous receivers do not inherit
    // this proof. Both horizontal reads are final native ()D methods.
    private fun directEntity(
        unit: CompilationUnit, names: Set<String>, source: String,
    ): ClassOrInterfaceDeclaration? {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (type.isInterface || type.implementedTypes.isNotEmpty() || type.typeParameters.isNotEmpty() ||
            type.extendedTypes.singleOrNull()?.asString() != "Entity" ||
            !exactlyImported(unit, entity) || "Entity" in names || helper in source ||
            unit.imports.any { it.isAsterisk } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" } ||
            type.methods.any { it.nameAsString in setOf("getX", "getZ") && it.parameters.isEmpty() }
        ) return null
        return type
    }

    private fun entityAxes(call: MethodCallExpr, entityType: ClassOrInterfaceDeclaration): Boolean {
        if (call.arguments.size != 3) return false
        fun axis(i: Int, method: String): Boolean {
            val read = call.getArgument(i) as? MethodCallExpr ?: return false
            val thiz = read.scope.orElse(null) as? ThisExpr ?: return false
            return !thiz.typeName.isPresent && read.nameAsString == method &&
                read.arguments.isEmpty() && !read.typeArguments.isPresent
        }
        if (!axis(0, "getX") || !axis(2, "getZ")) return false
        var enclosing = call.parentNode.orElse(null)
        while (enclosing != null) {
            when (enclosing) {
                is MethodDeclaration -> return !enclosing.isStatic && enclosing.parentNode.orElse(null) === entityType
                is TypeDeclaration<*>, is EnumConstantDeclaration -> return false
                is ObjectCreationExpr -> if (enclosing.anonymousClassBody.isPresent) return false
            }
            enclosing = enclosing.parentNode.orElse(null)
        }
        return false
    }

    // Calling the native constructor in place of a factory can initialize the
    // class before argument evaluation. Keep the (DDD) call boundary, including
    // the middle argument's conversion, exceptions and writes before getZ().
    private val entityBridge = """
        |    private static BlockPos $helper(double x, double y, double z) {
        |        return new BlockPos(x, y, z);
        |    }
    """.trimMargin()

    private val positionBridge = """
        |    private static BlockPos $positionHelper($position value) {
        |        return new BlockPos(value);
        |    }
    """.trimMargin()

    private data class Edit(val start: Int, val end: Int, val replacement: String)


    // For the method parameter role, only Vec3 needs an
    // upcast. For an exact Position parameter javac -Xlint:cast rejects it.
    private const val vector = "net.minecraft.world.phys.Vec3"
    private fun coordinateParameter(call: MethodCallExpr, unit: CompilationUnit, names: Set<String>): String? {
        val argument = call.arguments.singleOrNull() as? NameExpr ?: return null
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (method.parentNode.orElse(null) !== top || top.isInterface || top.extendedTypes.isNotEmpty() ||
            top.implementedTypes.isNotEmpty() || unit.imports.any { it.isStatic || it.isAsterisk } ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return null
        val p = method.parameters.singleOrNull { it.nameAsString == argument.nameAsString } ?: return null
        if (p.isVarArgs || !p.type.isClassOrInterfaceType ||
            method.findAll(Parameter::class.java).any { it !== p && it.nameAsString == p.nameAsString } ||
            method.findAll(VariableDeclarator::class.java).any { it.nameAsString == p.nameAsString } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == p.nameAsString }) return null
        val type = p.type.asClassOrInterfaceType()
        if (type.typeArguments.isPresent) return null
        return listOf(position, vector).singleOrNull { native ->
            val leaf = native.substringAfterLast('.')
            leaf !in names && (type.nameWithScope == native ||
                (type.nameWithScope == leaf && exactlyImported(unit, native)))
        }
    }

    private const val container = "net.minecraft.world.level.block.entity.BaseContainerBlockEntity"
    private val containerOwners = setOf(
        container, "net.minecraft.world.level.block.entity.BlockEntity",
        "net.minecraftforge.common.capabilities.CapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilityProviderImpl",
        "net.minecraftforge.common.capabilities.ICapabilityProvider",
        "net.minecraftforge.common.capabilities.ICapabilitySerializable",
        "net.minecraftforge.common.extensions.IForgeBlockEntity",
        "net.minecraftforge.common.util.INBTSerializable",
        "net.minecraft.world.Container", "net.minecraft.world.Clearable",
        "net.minecraft.world.Nameable", "net.minecraft.world.MenuProvider",
        "net.minecraft.world.inventory.MenuConstructor", "java.lang.Object", vector,
    )

    // Importing the type does not establish the receiver of BlockPos.containing:
    // a field inherited from a project superclass wins in expression context.
    // Inspect both scopes, and stop at the reviewed native container family.
    private fun importedParent(unit: CompilationUnit, active: MethodDeclaration? = null): String? {
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (!type.isPublic || type.isInterface || type.typeParameters.isNotEmpty() ||
            type.annotations.isNotEmpty() || type.implementedTypes.isNotEmpty() ||
            unit.imports.any { it.isAsterisk || it.isStatic }) return null
        val base = type.extendedTypes.singleOrNull() ?: return null
        if (base.scope.isPresent || base.typeArguments.isPresent || base.annotations.isNotEmpty()) return null
        val names = declaredNames(unit, active)
        if (base.nameAsString in names || "BlockPos" in names || "net" in names ||
            "Position" in names || "Vec3" in names) return null
        return unit.imports.singleOrNull { it.nameAsString.substringAfterLast('.') == base.nameAsString }
            ?.nameAsString
    }

    private fun containerScope(
        source: Path, graph: Map<Path, String>, parser: JavaParser, unit: CompilationUnit,
        active: MethodDeclaration,
    ): Boolean {
        val parent = importedParent(unit, active) ?: return false
        if (parent == container) return true
        val path = source.resolve(parent.replace('.', '/') + ".java")
        val text = graph[path] ?: return false
        val simple = parent.substringAfterLast('.')
        val pkg = parent.substringBeforeLast('.', "")
        if (pkg.isEmpty() || "\\u" in text || text.any(Character::isIdentifierIgnorable)) return false
        val parsed = parser.parse(text)
        if (!parsed.isSuccessful || parsed.result.isEmpty) return false
        val owner = parsed.result.get()
        if (owner.packageDeclaration.orElse(null)?.nameAsString != pkg ||
            owner.types.singleOrNull()?.nameAsString != simple || importedParent(owner) != container) return false
        // A non-public duplicate can be declared in a differently named file.
        for ((other, code) in graph) {
            if (other == path || !other.fileName.toString().endsWith(".java")) continue
            if (simple !in code && "\\u" !in code && code.none(Character::isIdentifierIgnorable)) continue
            val scan = parser.parse(code)
            if (!scan.isSuccessful || scan.result.isEmpty || "\\u" in code ||
                code.any(Character::isIdentifierIgnorable)) return false
            val peer = scan.result.get()
            if (peer.packageDeclaration.orElse(null)?.nameAsString == pkg &&
                peer.types.any { it.nameAsString == simple }) return false
        }
        return true
    }

    // A bare, already-initialized local is not a poly expression. The only
    // native one-argument factory expects Position. Recreate that conversion
    // at the same statement, not where the value was originally produced.
    // In particular, never choose the old constructor reading Vec3 fields.
    private fun containerStatement(
        root: Path, source: Path, graph: Map<Path, String>, parser: JavaParser,
        unit: CompilationUnit, call: MethodCallExpr, before: String,
    ): ExpressionStmt? {
        val value = call.arguments.singleOrNull() as? NameExpr ?: return null
        val method = directCoordinateMethod(call) ?: return null
        if (method.parentNode.orElse(null) !== unit.types.singleOrNull() ||
            method.isStatic || method.annotations.isNotEmpty() || method.typeParameters.isNotEmpty() ||
            "modporterPositionValue" in before) return null
        val body = method.body.orElse(null) ?: return null
        val access = call.parentNode.orElse(null) as? MethodCallExpr
        if (access != null && (access.scope.orElse(null) !== call || access.nameAsString != "mutable" ||
                access.typeArguments.isPresent || access.arguments.isNotEmpty())) return null
        val initializer = access ?: call
        val result = initializer.parentNode.orElse(null) as? VariableDeclarator ?: return null
        if (result.initializer.orElse(null) !== initializer ||
            (!result.type.isVarType && (access != null || result.type.asString() != "BlockPos"))) return null
        val statement = standalone(result, body) ?: return null

        val name = value.nameAsString
        if (method.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return null
        val local = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == name }
            ?: return null
        val declaration = standalone(local, body) ?: return null
        val start = body.statements.indexOfFirst { it === declaration }
        if (start < 0 || start >= body.statements.indexOfFirst { it === statement }) return null
        val initial = local.initializer.orElse(null) ?: return null
        if (local.type.isVarType) {
            if (initial !is NameExpr && initial !is MethodCallExpr) return null
        } else {
            val explicit = local.type.asString()
            if (listOf(position, vector).none { it == explicit ||
                    (it.substringAfterLast('.') == explicit && exactlyImported(unit, it)) }) return null
        }
        if (!containerScope(source, graph, parser, unit, method) ||
            Forge1192NativeOwnerCensus.conflict(root, containerOwners) != null) return null
        return statement
    }

    private fun standalone(local: VariableDeclarator, body: BlockStmt): ExpressionStmt? {
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        if (declaration.variables.size != 1 || declaration.annotations.isNotEmpty()) return null
        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
        return statement.takeIf { it.parentNode.orElse(null) === body }
    }

    // In a Forge subscriber, do not add methods to an event handler's
    // declaring class. A stand-alone local is its own evaluation boundary:
    // complete this one native read in place before the constructor's NEW.
    private fun subscriberEyeStatement(
        root: Path, unit: CompilationUnit, method: MethodDeclaration?, call: MethodCallExpr,
        names: Set<String>, before: String,
    ): ExpressionStmt? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (method == null || method.parentNode.orElse(null) !== host || !method.isStatic ||
            method.annotations.isNotEmpty() || method.typeParameters.isNotEmpty() ||
            host.isInterface || host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || unit.imports.any { it.isAsterisk || it.isStatic } ||
            "modporterPositionValue" in before) return null
        val mod = "net.minecraftforge.fml.common.Mod"
        val subscribe = "net.minecraftforge.eventbus.api.SubscribeEvent"
        val marker = host.annotations.singleOrNull() ?: return null
        if (marker.nameAsString != "Mod.EventBusSubscriber" || "Mod" in names ||
            !exactlyImported(unit, mod)) return null
        for (annotation in unit.findAll(AnnotationExpr::class.java)) {
            if (annotation === marker) continue
            val listener = annotation.parentNode.orElse(null) as? MethodDeclaration ?: return null
            if (listener.parentNode.orElse(null) !== host || !listener.isStatic ||
                annotation.nameAsString != "SubscribeEvent" || !annotation.isMarkerAnnotationExpr ||
                "SubscribeEvent" in names || !exactlyImported(unit, subscribe)) return null
        }

        // Only an unshadowed exact Entity-family parameter and the zero-arg
        // final getter. Do not infer an overload, an alias or a field receiver.
        val get = call.arguments.singleOrNull() as? MethodCallExpr ?: return null
        if (get.nameAsString != "getEyePosition" || get.typeArguments.isPresent ||
            get.arguments.isNotEmpty()) return null
        val receiver = get.scope.orElse(null) as? NameExpr ?: return null
        val value = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: return null
        if (value.isVarArgs || !value.type.isClassOrInterfaceType) return null
        val type = value.type.asClassOrInterfaceType()
        val receivers = setOf(entity, "net.minecraft.world.entity.LivingEntity",
            "net.minecraft.world.entity.player.Player", "net.minecraft.server.level.ServerPlayer")
        if (type.typeArguments.isPresent || type.nameAsString in names ||
            receivers.none { it == type.nameWithScope ||
                (it.substringAfterLast('.') == type.nameWithScope && exactlyImported(unit, it)) }) return null

        val local = call.parentNode.orElse(null) as? VariableDeclarator ?: return null
        val declaration = local.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        val statement = declaration.parentNode.orElse(null) as? ExpressionStmt ?: return null
        if (local.initializer.orElse(null) !== call || local.type.asString() != "BlockPos" ||
            declaration.variables.size != 1 || declaration.annotations.isNotEmpty() ||
            statement.parentNode.orElse(null) !is BlockStmt) return null
        return statement.takeIf {
            Forge1192NativeOwnerCensus.conflict(root, receivers + setOf(vector, mod, subscribe)) == null
        }
    }

    // A wildcard by itself cannot establish an owner. Only consider a plain
    // record on a top-level interface, with no inherited user members in either
    // scope. A type in this package wins over the core star; a project peer can
    // also supply a competing type through the other admitted native package.
    private fun recordScope(
        projectDir: Path, unit: CompilationUnit, before: String, exact: Boolean,
    ): Boolean {
        val outer = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (!outer.isInterface || !outer.isPublic || outer.extendedTypes.isNotEmpty() ||
            outer.typeParameters.isNotEmpty() || outer.annotations.isNotEmpty() ||
            outer.members.none { it is RecordDeclaration } || helper in before) return false
        return localCoordinateScope(projectDir, unit, exact, setOf("net.minecraft.world.phys"), setOf("java.lang.Record"))
    }

    // A public instance method of a final direct BlockItem subclass runs
    // after that subclass has started initialization. The stock Item,
    // ItemLike, FeatureElement and IForgeItem chain contributes no BlockPos
    // value or type. An arbitrary subclass or extra interface could do so.
    private fun blockItemScope(
        projectDir: Path, unit: CompilationUnit, before: String, names: Set<String>, exact: Boolean,
    ): Boolean {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (host.isInterface || !host.isPublic || !host.isFinal || host.annotations.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            host.extendedTypes.singleOrNull()?.asString() != "BlockItem" || "BlockItem" in names ||
            !exactlyImported(unit, blockItem) || helper in before || "Override" in names ||
            unit.imports.any { !it.isAsterisk && it.name.identifier == "Override" }) return false
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        return localCoordinateScope(projectDir, unit, exact,
            setOf("net.minecraft.world.phys", "net.minecraft.world.item.context"), setOf(
                blockItem, "net.minecraft.world.item.Item", "net.minecraft.world.level.ItemLike",
                "net.minecraft.world.flag.FeatureElement", "net.minecraftforge.common.extensions.IForgeItem",
                "java.lang.Override", "$pkg.Override", "net.minecraft.core.Override",
                "net.minecraft.world.phys.Override", "net.minecraft.world.item.context.Override",
            ))
    }

    private fun localCoordinateScope(
        projectDir: Path, unit: CompilationUnit, exact: Boolean, otherStars: Set<String>, ancestry: Set<String>,
    ): Boolean {
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        for (imp in unit.imports) {
            if (imp.isStatic) return false
            if (imp.isAsterisk && imp.nameAsString != "net.minecraft.core" && imp.nameAsString !in otherStars)
                return false
            if (!imp.isAsterisk && imp.nameAsString.endsWith(".BlockPos") && imp.nameAsString != blockPos)
                return false
        }
        if (!exact && unit.imports.count { it.isAsterisk && it.nameAsString == "net.minecraft.core" } != 1)
            return false
        val owners = setOf(blockPos, "$pkg.BlockPos", "java.lang.BlockPos", "java.lang.Object") +
            otherStars.map { "$it.BlockPos" } + ancestry
        return Forge1192NativeOwnerCensus.conflict(projectDir, owners) == null
    }

    // Only locals declared directly in the method body: neither a deferred
    // lambda nor a nested class nor a conditional block. The helper lives
    // on the active class and retains the exact (DDD) argument context.
    private fun itemBridgeOwner(call: MethodCallExpr, unit: CompilationUnit): ClassOrInterfaceDeclaration? {
        if (call.arguments.size != 3) return null
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val method = directCoordinateMethod(call) ?: return null
        if (method.parentNode.orElse(null) !== host || method.isStatic || !method.isPublic ||
            method.typeParameters.isNotEmpty() || method.annotations.any {
                !it.isMarkerAnnotationExpr || it.nameAsString != "Override"
            }) return null
        val body = method.body.orElse(null) ?: return null
        val site = call.parentNode.orElse(null) as? VariableDeclarator ?: return null
        if (site.initializer.orElse(null) !== call || !site.type.isVarType || standalone(site, body) == null)
            return null
        return host
    }

    // Keep the (DDD) invocation conversion context, even for all-int or poly
    // expressions, and the order of exception-producing reads. Put the bridge
    // on the already initialized record, never on its enclosing interface.
    private fun recordBridgeOwner(call: MethodCallExpr, unit: CompilationUnit): RecordDeclaration? {
        if (call.arguments.size != 3) return null
        val method = directCoordinateMethod(call) ?: return null
        if (method.isStatic || !method.isPublic || method.typeParameters.isNotEmpty() ||
            method.annotations.isNotEmpty()) return null
        val host = method.parentNode.orElse(null) as? RecordDeclaration ?: return null
        if (host.parentNode.orElse(null) !== unit.types.singleOrNull() || host.implementedTypes.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || host.annotations.isNotEmpty()) return null
        val body = method.body.orElse(null) ?: return null
        when (val site = call.parentNode.orElse(null)) {
            is ReturnStmt -> if (site.parentNode.orElse(null) !== body || method.type.asString() != "BlockPos") return null
            is VariableDeclarator -> if (site.initializer.orElse(null) !== call || !site.type.isVarType ||
                standalone(site, body) == null) return null
            else -> return null
        }
        return host
    }

    // A single star import is not an ownership proof. Limit the SDK set to
    // namespaces with a known direct type inventory; any additional star
    // must be a real sibling package represented in this same source graph.
    private fun comparisonScope(
        project: Path, source: Path, graph: Map<Path, String>, parser: JavaParser,
        unit: CompilationUnit, names: Set<String>, before: String,
    ): Boolean {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        val reserved = setOf("net", "BlockPos", "GameTest", "GameTestHolder", "PrefixGameTestTemplate")
        if (host.isInterface || !host.isPublic || !host.isFinal || host.typeParameters.isNotEmpty() ||
            host.extendedTypes.isNotEmpty() || host.implementedTypes.isNotEmpty() ||
            reserved.any { it in names } || "modporterPositionValue" in before ||
            unit.findAll(AnnotationExpr::class.java).any { it.name.identifier == "Mixin" }) return false
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return false
        val parent = pkg.substringBeforeLast('.', "")
        val nativeStars = setOf(
            "net.minecraft.core", "net.minecraft.world.phys", "net.minecraft.world",
            "net.minecraft.world.item", "net.minecraft.world.level.block", "java.util",
            "net.minecraft.gametest.framework", "net.minecraftforge.gametest",
        )
        val stars = mutableSetOf<String>()
        for (imp in unit.imports) {
            if (imp.isStatic) return false
            if (!imp.isAsterisk) {
                if (imp.name.identifier in reserved) return false
                continue
            }
            val imported = imp.nameAsString
            if (!stars.add(imported)) return false
            if (imported in nativeStars) continue
            if (parent.isEmpty() || imported == pkg || imported.substringBeforeLast('.', "") != parent)
                return false
            val dir = source.resolve(imported.replace('.', '/'))
            if (graph.none { (path, text) ->
                if (path.parent != dir || !path.fileName.toString().endsWith(".java") ||
                    "\\u" in text || text.any(Character::isIdentifierIgnorable)) return@none false
                val result = parser.parse(text)
                if (!result.isSuccessful || result.result.isEmpty) return@none false
                val member = result.result.get()
                member.packageDeclaration.orElse(null)?.nameAsString == imported &&
                    member.types.any { it.isPublic && it.nameAsString + ".java" == path.fileName.toString() }
            }) return false
        }
        if ("net.minecraft.core" !in stars) return false
        if (host.annotations.any { "net.minecraftforge.gametest" !in stars ||
                it.nameAsString !in setOf("GameTestHolder", "PrefixGameTestTemplate") }) return false
        val owners = mutableSetOf(blockPos, position, vector, "java.lang.Object")
        for (area in stars + pkg + "java.lang") {
            for (name in reserved) owners.add("$area.$name")
        }
        return Forge1192NativeOwnerCensus.conflict(project, owners) == null
    }

    // Only the read of a simple, initialized local may precede the call.
    // Preserve the constructor and the virtual Position getter reads inside
    // equals, on the original side of every receiver and short circuit.
    private fun comparisonStatement(call: MethodCallExpr, unit: CompilationUnit): ExpressionStmt? {
        val value = call.arguments.singleOrNull() as? NameExpr ?: return null
        val method = directCoordinateMethod(call) ?: return null
        if (method.parentNode.orElse(null) !== unit.types.singleOrNull() || !method.isStatic ||
            (!method.isPublic && !method.isPrivate) || !method.type.isVoidType ||
            method.typeParameters.isNotEmpty() || method.annotations.any { it.nameAsString != "GameTest" ||
                unit.imports.none { imp -> imp.isAsterisk && imp.nameAsString == "net.minecraft.gametest.framework" }
            }) return null
        val equality = call.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (equality.nameAsString != "equals" || equality.typeArguments.isPresent || !equality.scope.isPresent ||
            equality.arguments.size != 1 || (equality.scope.get() !== call && equality.arguments.single() !== call))
            return null
        val binary = equality.parentNode.orElse(null) as? BinaryExpr
        if (binary != null && (binary.operator != BinaryExpr.Operator.AND || binary.left !== equality)) return null
        val test: Node = binary ?: equality
        val sink = test.parentNode.orElse(null) as? MethodCallExpr ?: return null
        if (sink.scope.orElse(null) !is NameExpr || sink.arguments.firstOrNull() !== test ||
            sink.typeArguments.isPresent) return null
        val statement = sink.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val body = statement.parentNode.orElse(null) as? BlockStmt ?: return null
        if (statement.expression !== sink || statement.findAll(AssignExpr::class.java).isNotEmpty() ||
            statement.findAll(MethodCallExpr::class.java).count { it.nameAsString == "containing" } != 1)
            return null
        val name = value.nameAsString
        if (method.findAll(Parameter::class.java).any { it.nameAsString == name } ||
            method.findAll(TypePatternExpr::class.java).any { it.nameAsString == name }) return null
        val local = method.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == name }
            ?: return null
        if (!local.type.isVarType || local.initializer.orElse(null) !is MethodCallExpr) return null
        val declaration = standalone(local, body) ?: return null
        val start = body.statements.indexOfFirst { it === declaration }
        return statement.takeIf { start >= 0 && start < body.statements.indexOfFirst { it === statement } }
    }

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val source = projectDir.resolve("src/main/java")
        val none = PassResult(name, emptyList())
        val input = Forge1192JavaSources.readSources(projectDir)
        val explicit = input.filterValues { blockPos in it && "containing" in it }
        val candidates = input.filter { (file, text) ->
            file in explicit || ("net.minecraft.core.*" in text && "BlockPos.containing" in text &&
                (blockItem in text || ("interface" in text && "record" in text) ||
                    ("static" in text && "equals" in text)))
        }
        if (candidates.isEmpty()) return none
        fun hold(path: Path, reason: String) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(id, path, 1, reason)))
        val first = explicit.keys.firstOrNull() ?: candidates.keys.first()
        val standard = Forge1192JavaSources.snapshotWithPeers(projectDir)
        val nested = if (standard == null) Forge1192JavaSources.coordinateWitness(projectDir) else null
        val graph = standard ?: nested?.java
            ?: return hold(first, "Unresolved native coordinate owner graph")
        if (graph.filterKeys { it.startsWith(source) } != input)
            return hold(first, "Coordinate inputs changed during inspection")

        // Attribute the actual package and top-level declaration across all
        // Java source sets. A foreign Position affects only the one-arg form.
        val blockConflict by lazy { Forge1192NativeOwnerCensus.conflict(projectDir, setOf(blockPos)) }
        val positionConflict by lazy { Forge1192NativeOwnerCensus.conflict(projectDir,
            if (nested == null) setOf(position) else setOf(position, vector)) }
        val particleConflict by lazy { Forge1192NativeOwnerCensus.conflict(projectDir, setOf(textureParticle)) }
        var particleParentsClear: Boolean? = null
        val entityConflict by lazy { Forge1192NativeOwnerCensus.conflict(projectDir, setOf(
            entity, "net.minecraftforge.common.capabilities.CapabilityProvider",
            "net.minecraftforge.common.extensions.IForgeEntity", "net.minecraft.world.Nameable",
            "net.minecraft.world.level.entity.EntityAccess", "net.minecraft.commands.CommandSource",
        )) }
        val changes = mutableListOf<Change>()
        val outputs = linkedMapOf<Path, String>()
        val unbound = mutableListOf<RuleRefusal>()
        var localValueRead = false
        var localBridgeRead = false
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        run {
            for ((file, before) in candidates) {
                fun fail() = PassResult(name, emptyList(), errors = listOf("Unproved native BlockPos factory tokens: $file"))
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return fail()
                val unit = parsed.result.get()
                val names = declaredNames(unit)
                if (before.any(Character::isIdentifierIgnorable) || "\\u" in before)
                    return hold(file, "Unproved encoded coordinate source")
                if ("BlockPos" in names || unit.imports.any { it.isAsterisk && it.isStatic }) continue
                val exact = exactlyImported(unit, blockPos)
                val recordEligible = recordScope(projectDir, unit, before, exact)
                val itemEligible = blockItemScope(projectDir, unit, before, names, exact)
                val comparisonEligible = !exact && !recordEligible && !itemEligible &&
                    comparisonScope(projectDir, source, graph, parser, unit, names, before)
                if (!exact && !recordEligible && !itemEligible && !comparisonEligible) continue
                val safeQualifiedImports = unit.imports.none {
                    it.isAsterisk || it.nameAsString.substringAfterLast('.') == "net"
                }
                val lines = listOf(0) + before.indices.filter { before[it] == '\n' }.map { it + 1 }
                fun offsets(node: Node): Pair<Int, Int>? {
                    val range = node.range.orElse(null) ?: return null
                    val start = (lines.getOrNull(range.begin.line - 1) ?: return null) + range.begin.column - 1
                    val end = (lines.getOrNull(range.end.line - 1) ?: return null) + range.end.column
                    val tokens = node.tokenRange.orElse(null) ?: return null
                    if (start !in 0 until end || end > before.length ||
                        !before.startsWith(tokens.begin.text, start) ||
                        !before.startsWith(tokens.end.text, end - tokens.end.text.length)) return null
                    return start to end
                }

                val type = directEntity(unit, names, before)
                var bridge: ClassOrInterfaceDeclaration? = null
                val localBridges = mutableListOf<TypeDeclaration<*>>()
                var positionReads = 0
                var positionOwner: ClassOrInterfaceDeclaration? = null
                val edits = mutableListOf<Edit>()
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != "containing" || call.typeArguments.isPresent ||
                        call.arguments.size !in setOf(1, 3)) continue
                    val owner = call.scope.orElse(null) as? NameExpr ?: continue
                    if (owner.nameAsString != "BlockPos") continue
                    val localHost: TypeDeclaration<*>? = when {
                        itemEligible -> itemBridgeOwner(call, unit)
                        recordEligible -> recordBridgeOwner(call, unit)
                        else -> null
                    }
                    val comparison = if (comparisonEligible) comparisonStatement(call, unit) else null
                    if (!exact && localHost == null && comparison == null) continue
                    val parameter = coordinateParameter(call, unit, names)
                    val statement = comparison ?: if (parameter == null)
                        containerStatement(projectDir, source, graph, parser, unit, call, before) else null
                    if (nested != null && parameter == null && statement == null && localHost == null) continue
                    val onEntity = type != null && entityAxes(call, type)
                    if (!onEntity && statement == null && localHost == null &&
                        !clearContainingScopes(call, unit, names) { particleConflict == null }) continue
                    val start = offsets(owner)?.first ?: return fail()
                    val end = offsets(call.name)?.second ?: return fail()
                    // Unknown spelling or intervening trivia is left intact.
                    if (start >= end || before.substring(start, end) != "BlockPos.containing") continue
                    val line = call.name.begin.orElse(null)?.line ?: return fail()
                    var viaPosition = false
                    var captured: String? = null
                    if (call.arguments.size == 1) {
                        if ((!safeQualifiedImports && comparison == null) || (statement == null && "net" in names)) continue
                        val conflict = positionConflict
                        if (conflict != null) {
                            // We know the requested factory, but not the owner of
                            // the Position used to select the target constructor.
                            // Nested graphs already report their own unresolved role.
                            if (nested == null) unbound += RuleRefusal(id, file, line,
                                "Cannot prove native Position owner: $conflict")
                            continue
                        }
                        val (argStart, argEnd) = offsets(call.arguments.single()) ?: return fail()
                        if (end >= argStart) return fail()
                        // A cast disambiguates Vec3, but unlike a method argument it
                        // does not target-type a generic call (e.g. one taking a lambda).
                        val method = directCoordinateMethod(call)
                        if (parameter == null) {
                            // An exact Position getter needs no cast, but it may have side effects.
                            // Evaluate it before the first active use of BlockPos, as in the factory.
                            val particleGetter = fixedPositionRead(unit, method, call, names)
                            if (particleGetter && particleParentsClear == null) {
                                particleParentsClear = Forge1192NativeOwnerCensus.conflict(projectDir, setOf(
                                    "net.minecraft.client.particle.SingleQuadParticle", "net.minecraft.client.particle.Particle",
                                )) == null
                            }
                            val host = directBridgeOwner(unit, method, before, positionHelper,
                                allowParticleGetter = particleGetter && particleParentsClear == true)
                            if (host != null) {
                                positionOwner = host
                                viaPosition = true
                            } else {
                                val boundary = statement ?: subscriberEyeStatement(
                                    projectDir, unit, method, call, names, before)
                                val at = boundary?.let { offsets(it)?.first }
                                val indent = at?.let { before.substring(before.lastIndexOf('\n', it - 1) + 1, it) }
                                if (at == null || indent == null || indent.any { it != ' ' && it != '\t' }) {
                                    unbound += RuleRefusal(id, file, line,
                                        "Cannot preserve Position invocation context in this scope")
                                    continue
                                }
                                val eol = if ("\r\n" in before) "\r\n" else "\n"
                                val read = before.substring(argStart, argEnd)
                                val slot = "modporterPositionValue${++positionReads}"
                                val modifier = if (statement == null) "" else "final "
                                if (statement != null) localValueRead = true
                                edits += Edit(at, at, "$modifier$position $slot = $read;$eol$indent")
                                edits += Edit(argStart, argEnd, slot)
                                captured = slot
                            }
                        } else if (parameter != position) {
                            // Select Position, never the overload reading Vec3 fields.
                            edits += Edit(argStart, argStart, "($position) (")
                            edits += Edit(argEnd, argEnd, ")")
                        }
                    }
                    var bridged = onEntity || localHost != null
                    if (localHost != null) {
                        if (localBridges.none { it === localHost }) localBridges += localHost
                        localBridgeRead = true
                    } else if (onEntity) {
                        entityConflict?.let { return hold(file, it) }
                        bridge = type ?: return fail()
                    } else if (call.arguments.size == 3) {
                        val method = directCoordinateMethod(call)
                        if (!directTriple(call, method)) {
                            val host = directBridgeOwner(unit, method, before, helper)
                                ?: particleAxisOwner(projectDir, unit, method, call, names, before)
                            if (host == null) {
                                unbound += RuleRefusal(id, file, line,
                                    "Cannot preserve three-double inference and evaluation order in this scope")
                                continue
                            }
                            bridge = host
                            bridged = true
                        }
                    }
                    edits += Edit(start, end, when {
                        viaPosition -> positionHelper
                        bridged -> helper
                        else -> "new BlockPos"
                    })
                    changes += Change(file, line, "Preserve native floor and coordinate reads",
                        if (call.arguments.size == 1) "BlockPos.containing(Position)" else "BlockPos.containing(x, y, z)",
                        when {
                            viaPosition -> "$positionHelper(value)"
                            captured != null -> "new BlockPos($captured)"
                            bridged -> "$helper(x, y, z)"
                            parameter == position -> "new BlockPos(value)"
                            call.arguments.size == 1 -> "new BlockPos((Position) value)"
                            else -> "new BlockPos(x, y, z)"
                        }, Confidence.HIGH, id)
                }
                if (edits.isEmpty()) continue
                val host = bridge ?: positionOwner
                if (host != null) {
                    if (positionOwner != null && positionOwner !== host) return fail()
                    val end = offsets(host)?.second ?: return fail()
                    if (end < 1 || before[end - 1] != '}') return fail()
                    val eol = if ("\r\n" in before) "\r\n" else "\n"
                    val helpers = when {
                        bridge == null -> positionBridge
                        positionOwner == null -> entityBridge
                        else -> entityBridge + "\n\n" + positionBridge
                    }
                    edits += Edit(end - 1, end - 1, eol + helpers.replace("\n", eol) + eol)
                }
                for (owner in localBridges) {
                    val end = offsets(owner)?.second ?: return fail()
                    if (end < 1 || before[end - 1] != '}') return fail()
                    val eol = if ("\r\n" in before) "\r\n" else "\n"
                    val prefix = before.substring(before.lastIndexOf('\n', end - 2) + 1, end - 1)
                    val indent = prefix.takeWhile { it == ' ' || it == '\t' }
                    val firstLine = if (indent == prefix) "" else eol + indent
                    edits += Edit(end - 1, end - 1, firstLine + entityBridge.replace("\n", eol + indent) + eol + indent)
                }
                val out = StringBuilder(before)
                var previous = before.length
                for (edit in edits.sortedWith(compareByDescending<Edit> { it.start }.thenByDescending { it.end })) {
                    if (edit.end > previous) return fail()
                    out.replace(edit.start, edit.end, edit.replacement)
                    previous = edit.start
                }
                val post = out.toString()
                if (!parser.parse(post).isSuccessful) return fail()
                outputs[file] = post
            }
        }
        if (outputs.isEmpty()) return if (nested == null || explicit.isEmpty())
            PassResult(name, emptyList(), refusals = unbound) else
            hold(first, "No direct native coordinate parameter proved in nested source graph")
        blockConflict?.let { return hold(first, it) }
        if (nested != null) {
            if (write && !Forge1192JavaSources.publishCoordinates(projectDir, nested, outputs))
                return hold(first, "Coordinate witnesses changed before publication")
            // Do not erase the original open-graph diagnostic for other roles.
            val pending = input.keys.firstOrNull { file ->
                val text = outputs[file] ?: input.getValue(file)
                "BlockPos" in text && "containing" in text
            }
            return PassResult(name, changes, refusals = if (pending == null) emptyList() else listOf(
                RuleRefusal(id, pending, 1, if (localValueRead || localBridgeRead)
                    "Nested coordinate graph retains a factory outside the proved coordinate roles"
                else "Nested coordinate proof covers only direct Position or Vec3 parameters")))
        }
        if (write && !Forge1192JavaSources.publishMainWithPeers(projectDir, graph, outputs))
            return hold(first, "Coordinate graph changed before publication")
        return PassResult(name, changes, refusals = unbound)
    }

    // A factory has one (DDD) target. The old constructors have both
    // (III) and (DDD). Even a legal generic argument can be inferred as
    // Integer instead of Double. Also, new can initialize BlockPos before
    // the first argument. Only direct, total primitive reads that force
    // (DDD) are safe to inline.
    private fun directCoordinateMethod(call: MethodCallExpr): MethodDeclaration? {
        var at = call.parentNode.orElse(null)
        while (at != null) {
            when (at) {
                is MethodDeclaration -> return at.takeIf { it.body.isPresent && it.body.get().isAncestorOf(call) }
                is TypeDeclaration<*>, is EnumConstantDeclaration, is LambdaExpr -> return null
                is ObjectCreationExpr -> if (at.anonymousClassBody.isPresent) return null
            }
            at = at.parentNode.orElse(null)
        }
        return null
    }

    private fun directTriple(call: MethodCallExpr, method: MethodDeclaration?): Boolean {
        var wide = false
        for (argument in call.arguments) {
            var value = argument
            while (true) {
                value = when (value) {
                    is EnclosedExpr -> value.inner
                    is UnaryExpr -> when (value.operator) {
                        UnaryExpr.Operator.PLUS, UnaryExpr.Operator.MINUS -> value.expression
                        else -> return false
                    }
                    else -> break
                }
            }
            when (value) {
                is DoubleLiteralExpr, is LongLiteralExpr -> wide = true
                is IntegerLiteralExpr -> Unit
                is NameExpr -> {
                    val simple = value.nameAsString
                    val param = method?.parameters?.singleOrNull { it.nameAsString == simple } ?: return false
                    if (param.isVarArgs || !param.type.isPrimitiveType) return false
                    when (param.type.asString()) {
                        "double", "float", "long" -> wide = true
                        "byte", "short", "char", "int" -> Unit
                        else -> return false
                    }
                }
                else -> return false
            }
        }
        return wide
    }

    // A current particle's coordinates are mutable protected doubles. Keep
    // their actual encounter order and finish every read before BlockPos is
    // initialized. The caller has already proved the explicit particle import
    // and ruled out an authored TextureSheetParticle or shadowed BlockPos.
    private fun particleAxisOwner(
        root: Path, unit: CompilationUnit, method: MethodDeclaration?, call: MethodCallExpr,
        names: Set<String>, before: String,
    ): ClassOrInterfaceDeclaration? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (method == null || method.isStatic || method.parentNode.orElse(null) !== host ||
            host.isInterface || host.extendedTypes.singleOrNull()?.asString() != "TextureSheetParticle" ||
            host.implementedTypes.isNotEmpty() || host.typeParameters.isNotEmpty() || helper in before ||
            unit.imports.any { it.isAsterisk || it.isStatic || it.name.identifier == "Override" } ||
            "Override" in names || unit.findAll(AnnotationExpr::class.java).any {
                !it.isMarkerAnnotationExpr || it.nameAsString != "Override" ||
                    it.parentNode.orElse(null) !is MethodDeclaration
            }) return null
        val axes = setOf("x", "y", "z")
        if (host.fields.any { f -> f.variables.any { it.nameAsString in axes } }) return null
        for (arg in call.arguments) {
            if (!arg.isFieldAccessExpr) return null
            val field = arg.asFieldAccessExpr()
            val self = field.scope as? ThisExpr ?: return null
            if (self.typeName.isPresent || field.typeArguments.isPresent || field.nameAsString !in axes) return null
        }
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
        return host.takeIf {
            Forge1192NativeOwnerCensus.conflict(root, setOf(
                "net.minecraft.client.particle.SingleQuadParticle", "net.minecraft.client.particle.Particle",
                "java.lang.Override", "$pkg.Override",
            )) == null
        }
    }

    // A direct method's own class is already active. Do not move a
    // first active use to an enclosing class, or let the new name bind
    // to some other member. The two signatures have independent names.
    private fun directBridgeOwner(
        unit: CompilationUnit, method: MethodDeclaration?, before: String, name: String,
        allowParticleGetter: Boolean = false,
    ): ClassOrInterfaceDeclaration? {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (method == null || method.parentNode.orElse(null) !== host || host.isInterface ||
            (host.extendedTypes.isNotEmpty() && !allowParticleGetter) || host.implementedTypes.isNotEmpty() ||
            host.typeParameters.isNotEmpty() || unit.imports.any { it.isAsterisk || it.isStatic } ||
            unit.findAll(AnnotationExpr::class.java).isNotEmpty() || name in before) return null
        return host
    }

    // clearContainingScopes has checked the native import. Admit only this one
    // inherited scope and a call to its own zero-argument, non-generic Position method.
    // An unknown return type or a caller nested under another type is not proof.
    private fun fixedPositionRead(
        unit: CompilationUnit, method: MethodDeclaration?, call: MethodCallExpr, names: Set<String>,
    ): Boolean {
        val host = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return false
        if (method == null || method.parentNode.orElse(null) !== host ||
            host.extendedTypes.singleOrNull()?.nameWithScope != "TextureSheetParticle") return false
        val arg = call.arguments.singleOrNull() as? MethodCallExpr ?: return false
        if (arg.scope.isPresent || arg.typeArguments.isPresent || arg.arguments.isNotEmpty()) return false
        val getter = host.methods.singleOrNull { it.nameAsString == arg.nameAsString } ?: return false
        if (getter.parameters.isNotEmpty() || getter.typeParameters.isNotEmpty() ||
            !getter.type.isClassOrInterfaceType || "Position" in names) return false
        val returned = getter.type.asClassOrInterfaceType()
        return !returned.typeArguments.isPresent && (returned.nameWithScope == position ||
            (returned.nameWithScope == "Position" && exactlyImported(unit, position)))
    }

    override val registeredRuleIds = setOf(id)
}
