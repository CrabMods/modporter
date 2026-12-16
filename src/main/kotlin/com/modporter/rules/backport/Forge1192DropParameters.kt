package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.TypePatternExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * The native two-argument block drop callback receives a populated builder
 * on both versions. Retype only that slot; leave user code and the native
 * super dispatch in place. Optional BLOCK_ENTITY and THIS_ENTITY
 * reads are direct map lookups. Required keys throw different exceptions,
 * so getParameter is not interchangeable. For direct callers, a fresh local
 * builder can be retargeted only along the exact, single-consumer flow.
 */
internal object Forge1192DropParameters : Pass {
    override val name = "Forge 1.19.2 block drop parameters"
    override val order = 108
    private const val ID = "forge1192-block-drop-parameters"
    override val registeredRuleIds = setOf(ID)

    private const val LOOT = "net.minecraft.world.level.storage.loot"
    private const val SOURCE = "$LOOT.LootParams"
    private const val TARGET = "$LOOT.LootContext"
    private const val KEYS = "$LOOT.parameters.LootContextParams"
    private const val BLOCK = "net.minecraft.world.level.block"
    private const val STATE = "$BLOCK.state.BlockState"
    private const val ENTITY = "$BLOCK.entity.BlockEntity"
    private const val ITEM = "net.minecraft.world.item.ItemStack"
    private const val LIST = "java.util.List"

    private const val BINDING = "Cannot prove the block, callback or loot parameter owner"
    private const val OWNER = "A project declaration or mixin can replace the block drop contract"
    private const val FAMILY = "A direct stock block with one exact public drop override is required"
    private const val BASE = "The drop callback needs a closed project superclass chain to a stock block"
    private const val USE = "Unsupported selector, alias or forwarding of the loot builder"
    private const val NAME = "The legacy LootContext name or another loot use is already in scope"
    private const val GRAPH = "A complete Java witness is required for block drop callbacks"
    private const val ARG = "A LootParams builder outside a proven block drop override needs a separate rule"
    private const val LINKAGE = "A project caller or subtype can change block drop dispatch"
    private const val TOKEN = "Cannot preserve exact source spans for block drop parameters"

    private const val LEVEL = "net.minecraft.server.level.ServerLevel"
    private const val POSITION = "net.minecraft.core.BlockPos"
    private const val VECTOR = "net.minecraft.world.phys.Vec3"
    private const val ACTOR = "net.minecraft.world.entity.Entity"
    private const val PLAYER = "net.minecraft.world.entity.player.Player"
    private const val LOCAL = "A drop builder must be constructed once from an explicit ServerLevel and consumed by its block state"

    private val localOwners = setOf(
        LEVEL, POSITION, VECTOR, ACTOR, PLAYER, "net.minecraft.world.level.Level",
        "net.minecraftforge.common.extensions.IForgeBlockState", "net.minecraftforge.common.extensions.IForgeLevel"
    )
    private val localNames = localOwners.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
    private val localDispatch = setOf("BlockState", "BlockStateBase", "ServerLevel")

    private val owners = setOf(
        SOURCE, TARGET, KEYS, "$LOOT.parameters.LootContextParam", STATE, ENTITY, LIST, ITEM, "java.lang.Override",
        "$BLOCK.Block", "$BLOCK.BaseEntityBlock", "$BLOCK.EntityBlock", "$BLOCK.state.BlockBehaviour",
        "net.minecraft.world.flag.FeatureElement", "net.minecraft.world.level.ItemLike",
        "net.minecraftforge.common.extensions.IForgeBlock"
    )
    private val reserved = owners.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
    private const val HORIZONTAL = "$BLOCK.HorizontalDirectionalBlock"
    private val stock = setOf("Block", "BaseEntityBlock", "HorizontalDirectionalBlock")
    private const val WATER = "$BLOCK.SimpleWaterloggedBlock"
    private val waterOwners = setOf(
        WATER, "$BLOCK.BucketPickup", "$BLOCK.LiquidBlockContainer",
        "net.minecraftforge.common.extensions.IForgeBucketPickup"
    )
    private val inherited = reserved + setOf("Entity", "HorizontalDirectionalBlock", "Builder", "SimpleWaterloggedBlock")
    private val mixinNames = reserved + setOf("Builder", "BlockStateBase")

    private data class Site(val unit: CompilationUnit, val line: Int, val owner: String?)
    private const val DEMAND = "Unproven on-demand owner or callback shape for a legacy drop override"
    // The SDKs share these direct package owners for the four signature
    // types below. Importing a package never imports a subpackage.
    private val knownPackages = setOf(
        "net.minecraft.core", "net.minecraft.world", "net.minecraft.world.item", "net.minecraft.world.level",
        BLOCK, "$BLOCK.entity", "$BLOCK.state", "$BLOCK.state.properties",
        "net.minecraft.world.phys", "net.minecraft.world.phys.shapes"
    )
    private val signatureTypes = setOf("$BLOCK.Block", "$BLOCK.EntityBlock", STATE, ITEM)
    private val roleNames = (signatureTypes + setOf(SOURCE, TARGET, LIST, "java.lang.Override"))
        .mapTo(mutableSetOf()) { it.substringAfterLast('.') }
    private data class OpenScope(val interfaces: Set<String>, val guards: Set<String>)

    private data class Plan(
        val type: String, val rendered: String, val changes: List<Change>, val local: Boolean,
        val witnesses: Set<String>, val guards: Set<String> = emptySet()
    )

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun explicit(unit: CompilationUnit, owner: String): Boolean {
        val imports = unit.imports.filter { it.name.identifier == owner.substringAfterLast('.') && !it.isAsterisk }
        return imports.size == 1 && !imports[0].isStatic && imports[0].nameAsString == owner
    }

    // An unrelated project LootParams or a comment is not a native use.
    // Conversely, even an unused native import does not exist on the target.
    private fun identify(unit: CompilationUnit): Site? {
        val direct = unit.imports.firstOrNull { it.nameAsString == SOURCE || it.nameAsString.startsWith("$SOURCE.") }
        if (direct != null) return Site(unit, direct.begin.get().line, direct.nameAsString)
        val types = unit.findAll(ClassOrInterfaceType::class.java)
        val star = unit.imports.firstOrNull { it.isAsterisk && !it.isStatic && it.nameAsString == LOOT }
        if (star != null && types.any { it.nameWithScope == "LootParams" })
            return Site(unit, star.begin.get().line, LOOT)
        val qualified = types.firstOrNull { it.nameWithScope == SOURCE } ?: return null
        return Site(unit, qualified.begin.get().line, null)
    }

    private fun masks(
        unit: CompilationUnit, forbidden: Set<String> = reserved, allowStars: Boolean = false
    ): Boolean =
        unit.imports.any { it.isStatic || it.isAsterisk && !allowStars ||
            it.name.identifier == "Override" && it.nameAsString != "java.lang.Override" } ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in forbidden } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in forbidden } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in forbidden } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in forbidden } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in forbidden }

    private fun nameIs(node: Node, expected: String) = node is NameExpr && node.nameAsString == expected

    // A direct member enum does not supply inherited members to the outer
    // block. Other nested declarations and per-constant classes stay out.
    private fun directShell(top: ClassOrInterfaceDeclaration): Boolean =
        top.findAll(TypeDeclaration::class.java).all { type ->
            type === top || type is EnumDeclaration && type.parentNode.orElse(null) === top &&
                type.entries.all { it.classBody.isEmpty() }
        }

    // An interface can contribute a type called LootContext, which wins over
    // a single-type import in the class body. Do not infer its members from
    // the spelling of the implements clause or from the declaration filename.
    private class Declarations(private val main: Path) {
        private val parents = mutableMapOf<String, Parent>()
        private val names = mutableSetOf<String>()
        private val types = mutableSetOf<String>()
        private val production = mutableSetOf<String>()
        private val publicTypes = mutableSetOf<String>()
        private val safe = mutableSetOf<String>()
        private val identifier = Regex("[A-Za-z_][A-Za-z0-9_]*")

        fun include(file: Path, text: String, unit: CompilationUnit) {
            val prefix = unit.packageDeclaration.map { it.nameAsString + "." }.orElse("")
            for (type in unit.types) {
                val name = type.nameAsString
                names += name
                val owner = prefix + name
                if (file.startsWith(main)) production += owner
                if (!types.add(owner)) {
                    publicTypes -= owner
                    safe -= owner
                    parents -= owner
                    continue
                }
                if (file != main.resolve(owner.replace('.', '/') + ".java") || unit.types.size != 1 ||
                    type !is ClassOrInterfaceDeclaration) continue
                if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) continue
                if (type.isPublic) publicTypes += owner
                if (directInterface(type)) safe += owner
                parent(type)?.let { edge(unit, it) }?.let { parents[owner] = it }
            }
        }

        // No erased-signature guessing. A project declaration that used to
        // overload getDrops with LootContext.Builder becomes the selected
        // override after migration, even when both versions compile.
        private data class Parent(val name: String, val owner: String)

        private fun parent(type: ClassOrInterfaceDeclaration): String? {
            if (type.isInterface || !type.isPublic ||
                type.modifiers.any { it.keyword != Modifier.Keyword.PUBLIC && it.keyword != Modifier.Keyword.ABSTRACT } ||
                type.annotations.isNotEmpty() || type.typeParameters.isNotEmpty() ||
                type.implementedTypes.isNotEmpty() || type.members.any { it is TypeDeclaration<*> } ||
                type.fields.any { field -> field.variables.any { it.nameAsString in inherited } } ||
                type.getMethodsByName("getDrops").isNotEmpty()) return null
            val edge = type.extendedTypes.singleOrNull() ?: return null
            return edge.nameAsString.takeIf {
                edge.scope.isEmpty && edge.typeArguments.isEmpty && edge.annotations.isEmpty()
            }
        }

        private fun project(owner: String): Boolean {
            if ('.' !in owner || owner.split('.').any { !identifier.matches(it) }) return false
            var prefix = owner
            while ('.' in prefix) {
                prefix = prefix.substringBeforeLast('.')
                if (prefix in types) return false
            }
            return true
        }

        private fun literalEmptyList(method: MethodDeclaration): Boolean {
            val ret = method.body.get().statements.singleOrNull() as? ReturnStmt ?: return false
            val call = ret.expression.orElse(null) as? MethodCallExpr ?: return false
            return call.nameAsString == "of" && call.arguments.isEmpty() && call.typeArguments.isEmpty &&
                nameIs(call.scope.orElse(null) ?: return false, "List")
        }

        private fun packageName(area: String): Boolean {
            if (area.split('.').any { !identifier.matches(it) }) return false
            var node = area
            while (true) {
                if (node in types) return false
                if ('.' !in node) return true
                node = node.substringBeforeLast('.')
            }
        }

        // Only the four signature types are admitted through SDK stars.
        // In particular, the inserted LootContext and the empty factory
        // are not inferred from a wildcard.
        //
        // A sibling package needs a top-level declaration in the same
        // production tree, not a coincidental path under a test directory.
        private fun demandPackages(unit: CompilationUnit, pkg: String): Set<String>? {
            val parent = pkg.substringBeforeLast('.', "")
            val stars = mutableSetOf<String>()
            for (edge in unit.imports) {
                if (edge.isStatic) return null
                if (!edge.isAsterisk) continue
                val area = edge.nameAsString
                if (!stars.add(area) || !packageName(area)) return null
                if (area in knownPackages) continue
                if (parent.isEmpty() || area == pkg || area.substringBeforeLast('.', "") != parent ||
                    publicTypes.none { it.substringBeforeLast('.', "") == area }) return null
            }
            return stars
        }

        fun onDemand(unit: CompilationUnit, top: ClassOrInterfaceDeclaration, method: MethodDeclaration): OpenScope? {
            if (!top.isPublic || !top.isFinal || top.annotations.isNotEmpty() ||
                top.members.any { it is TypeDeclaration<*> } || !literalEmptyList(method) ||
                masks(unit, allowStars = true) || !explicit(unit, SOURCE) || !explicit(unit, LIST)) return null
            val pkg = unit.packageDeclaration.orElse(null)?.nameAsString ?: return null
            if (!packageName(pkg) || pkg + "." + top.nameAsString !in publicTypes) return null
            val stars = demandPackages(unit, pkg) ?: return null
            if (unit.imports.any { !it.isAsterisk && (it.name.identifier == "LootContext" ||
                    it.name.identifier in roleNames && !project(it.nameAsString)) }) return null
            for (owner in signatureTypes) {
                val name = owner.substringAfterLast('.')
                if (unit.imports.any { !it.isAsterisk && it.name.identifier == name }) {
                    if (!explicit(unit, owner)) return null
                } else if (owner.substringBeforeLast('.') !in stars) return null
            }
            val guards = mutableSetOf<String>()
            for (area in stars + pkg + "java.lang") {
                for (name in roleNames) {
                    val q = "$area.$name"
                    if (q in production) return null
                    guards += q
                }
            }
            val interfaces = mutableSetOf<String>()
            for (edge in top.implementedTypes) {
                if (edge.typeArguments.isPresent || edge.annotations.isNotEmpty()) return null
                val name = edge.nameAsString
                val owner = when {
                    name == "EntityBlock" && edge.scope.isEmpty -> "$BLOCK.EntityBlock"
                    name in inherited -> return null
                    edge.scope.isEmpty && unit.imports.none { !it.isAsterisk && it.name.identifier == name } -> {
                        val local = "$pkg.$name"
                        if (local !in safe || !project(local)) return null
                        local
                    }
                    else -> resolve(unit, edge) ?: return null
                }
                if (!interfaces.add(owner)) return null
            }
            if ("$BLOCK.EntityBlock" !in interfaces) return null
            return OpenScope(interfaces, guards)
        }


        // Keep just the name and its import/package choice. Choosing a project
        // owner still requires all declarations, including later duplicates.
        private fun edge(unit: CompilationUnit, name: String): Parent? {
            if (unit.imports.any { it.isAsterisk || it.isStatic }) return null
            val imports = unit.imports.filter { it.name.identifier == name }
            val owner = if (imports.isEmpty()) {
                if (name in stock) return null // The stock root needs an explicit import.
                val pkg = unit.packageDeclaration.orElse(null) ?: return null
                pkg.nameAsString + "." + name
            } else imports.singleOrNull()?.nameAsString ?: return null
            return Parent(name, owner)
        }

        fun ancestry(start: CompilationUnit, first: String): Set<String>? {
            val chain = mutableSetOf<String>()
            var edge = edge(start, first) ?: return null
            while (edge.name !in stock) {
                if (edge.name in inherited || !project(edge.owner) || !chain.add(edge.owner)) return null
                edge = parents[edge.owner] ?: return null
            }
            if (edge.owner != "$BLOCK.${edge.name}") return null
            return chain + edge.owner
        }

        private fun directInterface(type: ClassOrInterfaceDeclaration): Boolean {
            if (!type.isInterface || !type.isPublic || type.modifiers.any { it.keyword != Modifier.Keyword.PUBLIC } ||
                type.annotations.isNotEmpty() || type.typeParameters.isNotEmpty() ||
                type.extendedTypes.isNotEmpty() || type.fields.isNotEmpty() ||
                type.getMethodsByName("getDrops").isNotEmpty()) return false
            return type.members.none { it is TypeDeclaration<*> && it.nameAsString in inherited }
        }

        fun resolve(unit: CompilationUnit, edge: ClassOrInterfaceType): String? {
            if (edge.findAll(ClassOrInterfaceType::class.java).any {
                    it.typeArguments.isPresent || it.annotations.isNotEmpty()
                }) return null
            val name = edge.nameAsString
            if (name == "SimpleWaterloggedBlock")
                return WATER.takeIf { edge.scope.isEmpty && explicit(unit, it) }
            if (name == "EntityBlock")
                return if (edge.scope.isEmpty && explicit(unit, "$BLOCK.EntityBlock"))
                    "$BLOCK.EntityBlock" else null
            if (name in inherited) return null
            val owner = if (edge.scope.isEmpty) {
                val imported = unit.imports.singleOrNull { it.name.identifier == name } ?: return null
                if (imported.isAsterisk || imported.isStatic) return null
                imported.nameAsString
            } else {
                val root = edge.nameWithScope.substringBefore('.')
                if (root in names || unit.imports.any { it.name.identifier == root } ||
                    unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == root }) return null
                edge.nameWithScope
            }
            return owner.takeIf { it in safe && project(it) }
        }
    }

    private fun optionalRead(call: MethodCallExpr, param: String, method: MethodDeclaration): String? {
        val receiver = call.scope.orElse(null) ?: return null
        if (!nameIs(receiver, param) || call.nameAsString != "getOptionalParameter" ||
            call.typeArguments.isPresent) return null
        val key = call.arguments.singleOrNull() as? FieldAccessExpr ?: return null
        if (!nameIs(key.scope, "LootContextParams")) return null
        val owner = when (key.nameAsString) {
            "BLOCK_ENTITY" -> ENTITY
            "THIS_ENTITY" -> ACTOR
            else -> return null
        }
        val variable = call.parentNode.orElse(null) as? VariableDeclarator ?: return null
        if (variable.initializer.orElse(null) !== call || variable.type.asString() != owner.substringAfterLast('.'))
            return null
        val local = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return null
        val statement = local.parentNode.orElse(null) as? ExpressionStmt ?: return null
        return owner.takeIf { local.variables.singleOrNull() === variable &&
            statement.parentNode.orElse(null) === method.body.orElse(null) }
    }

    private fun tail(call: MethodCallExpr, state: String, param: String, method: MethodDeclaration): Boolean {
        val receiver = call.scope.orElse(null) as? SuperExpr ?: return false
        val statement = call.parentNode.orElse(null) as? ReturnStmt ?: return false
        return !receiver.typeName.isPresent && !call.typeArguments.isPresent &&
            nameIs(call.arguments[0], state) && nameIs(call.arguments[1], param) &&
            statement.expression.orElse(null) === call &&
            method.body.get().statements.lastOrNull() === statement
    }

    private fun usage(unit: CompilationUnit, method: MethodDeclaration, witnesses: MutableSet<String>): String? {
        val builder = method.parameters[1].nameAsString
        val state = method.parameters[0].nameAsString
        val body = method.body.get()
        val seen = mutableListOf<SimpleName>()
        for (call in body.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getDrops" && call.arguments.size == 2) {
                if (!tail(call, state, builder, method)) return USE
                seen += call.arguments[1].asNameExpr().name
            } else {
                val owner = optionalRead(call, builder, method) ?: continue
                if (!explicit(unit, owner) || !explicit(unit, KEYS) ||
                    owner == ACTOR && masks(unit, setOf("Entity"))) return BINDING
                witnesses += owner
                seen += call.scope.get().asNameExpr().name
            }
        }
        // A method reference may use a type-shaped scope rather than a NameExpr.
        // Compare AST identity: structurally equal names are separate uses.
        val uses = body.findAll(SimpleName::class.java).filter { it.identifier == builder }
        return if (uses.size == seen.size && uses.all { use -> seen.any { it === use } }) null else USE
    }

    private fun declaredHere(statement: Statement): VariableDeclarator? {
        val expression = (statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr ?: return null
        if (expression.annotations.isNotEmpty()) return null
        return expression.variables.singleOrNull()?.takeIf { it.initializer.isPresent }
    }

    private fun qualifier(type: Type): SimpleName? {
        val builder = type as? ClassOrInterfaceType ?: return null
        val base = builder.scope.orElse(null) ?: return null
        if (builder.nameAsString != "Builder" || builder.typeArguments.isPresent ||
            base.typeArguments.isPresent || base.scope.isPresent ||
            builder.annotations.isNotEmpty() || base.annotations.isNotEmpty() ||
            base.nameAsString != "LootParams") return null
        return base.name
    }

    // A target builder also has a constructor taking LootContext. An untyped
    // null or a poly expression is not interchangeable with a ServerLevel.
    // Restrict the proof to the parameter list and earlier direct locals.
    private class Bindings(
        val unit: CompilationUnit, val method: MethodDeclaration, val locals: List<VariableDeclarator>
    ) {
        private fun typed(type: Type, owner: String) = type.annotations.isEmpty() &&
            type.asString() == owner.substringAfterLast('.') && explicit(unit, owner)

        fun has(name: String, owner: String): Boolean {
            val param = method.parameters.singleOrNull { it.nameAsString == name }
            val local = locals.singleOrNull { it.nameAsString == name }
            if (param != null) return local == null && !param.isVarArgs && param.annotations.isEmpty() &&
                typed(param.type, owner)
            return local != null && typed(local.type, owner)
        }

        // Inspect a typed local's producer without moving or inlining it.
        fun producer(value: Expression, owner: String): Expression? {
            if (value !is NameExpr) return value
            if (!has(value.nameAsString, owner)) return null
            return locals.singleOrNull { it.nameAsString == value.nameAsString }?.initializer?.orElse(null)
        }
    }

    private fun selector(value: Expression?, base: String, member: String): Boolean =
        value is FieldAccessExpr && nameIs(value.scope, base) && value.nameAsString == member &&
            !value.typeArguments.isPresent

    private fun unary(value: Expression?, base: String, method: String): String? {
        if (value !is MethodCallExpr || value.nameAsString != method || value.typeArguments.isPresent ||
            (value.scope.orElse(null) as? NameExpr)?.nameAsString != base) return null
        return (value.arguments.singleOrNull() as? NameExpr)?.nameAsString
    }

    // The same Map.put/remove behavior is known for these keys only. Keep
    // each value, including a nullable argument, at its original call site.
    private fun registrations(
        calls: List<MethodCallExpr>, scope: Bindings, level: String, position: String
    ): Boolean {
        if (calls.size !in 2..4) return false
        val keys = mutableListOf<String>()
        for ((i, call) in calls.withIndex()) {
            val method = if (i < 2) "withParameter" else "withOptionalParameter"
            if (call.nameAsString != method || call.arguments.size != 2 || call.typeArguments.isPresent) return false
            val key = (call.arguments[0] as? FieldAccessExpr)?.nameAsString ?: return false
            if (!selector(call.arguments[0], "LootContextParams", key)) return false
            keys += key
            val value = call.arguments[1]
            val valid = when (key) {
                "ORIGIN" -> unary(scope.producer(value, VECTOR), "Vec3", "atCenterOf") == position
                "TOOL" -> selector(scope.producer(value, ITEM), "ItemStack", "EMPTY")
                "THIS_ENTITY" -> value is NameExpr && (scope.has(value.nameAsString, PLAYER) ||
                    scope.has(value.nameAsString, ACTOR))
                "BLOCK_ENTITY" -> unary(scope.producer(value, ENTITY), level, "getBlockEntity") == position
                else -> false
            }
            if (!valid) return false
        }
        return keys.take(2) == listOf("ORIGIN", "TOOL") &&
            keys.drop(2) == listOf("THIS_ENTITY", "BLOCK_ENTITY").filter { it in keys }
    }

    private fun consumer(statement: Statement, method: MethodDeclaration): MethodCallExpr? {
        val value = if (statement is ReturnStmt) {
            if (method.type.asString() != "List<ItemStack>") return null
            statement.expression.orElse(null)
        } else {
            val local = declaredHere(statement) ?: return null
            if (local.type.asString() != "List<ItemStack>") return null
            local.initializer.orElse(null)
        }
        val call = value as? MethodCallExpr ?: return null
        return call.takeIf { it.nameAsString == "getDrops" && !it.typeArguments.isPresent }
    }

    private fun creation(unit: CompilationUnit, top: ClassOrInterfaceDeclaration): List<SimpleName>? {
        if (top.isInterface || top.extendedTypes.isNotEmpty() || top.implementedTypes.isNotEmpty() ||
            top.typeParameters.isNotEmpty() || unit.findAll(TypeDeclaration::class.java).size != 1 ||
            masks(unit, reserved + localNames) ||
            listOf(SOURCE, KEYS, LEVEL, POSITION, VECTOR, ITEM, LIST).any { !explicit(unit, it) } ||
            unit.imports.count { it.nameAsString == SOURCE || it.nameAsString.startsWith("$SOURCE.") } != 1)
            return null
        val names = unit.findAll(SimpleName::class.java)
        if (unit.findAll(Name::class.java).any { it.identifier == "LootContext" } ||
            names.any { it.identifier == "LootContext" }) return null
        val binding = unit.findAll(VariableDeclarator::class.java).singleOrNull { qualifier(it.type) != null }
            ?: return null
        val typed = qualifier(binding.type) ?: return null
        val method = top.methods.singleOrNull { candidate ->
            candidate.body.orElse(null)?.statements?.any { declaredHere(it) === binding } == true
        } ?: return null
        if (!method.isStatic || method.typeParameters.isNotEmpty() || method.receiverParameter.isPresent ||
            method.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) return null
        val statements = method.body.get().statements
        val at = statements.indexOfFirst { declaredHere(it) === binding }
        val scope = Bindings(unit, method, statements.take(at).mapNotNull { declaredHere(it) })
        val next = statements.getOrNull(at + 1) ?: return null
        val call = consumer(next, method) ?: return null
        val arg = call.arguments.singleOrNull() as? NameExpr ?: return null
        if (arg.nameAsString != binding.nameAsString || method.findAll(SimpleName::class.java).any {
                it.identifier == binding.nameAsString && it !== binding.name && it !== arg.name
            }) return null

        val calls = mutableListOf<MethodCallExpr>()
        var term = binding.initializer.get()
        while (term is MethodCallExpr) {
            calls += term
            term = term.scope.orElse(null) ?: return null
        }
        val ctor = term as? ObjectCreationExpr ?: return null
        if (ctor.scope.isPresent || ctor.typeArguments.isPresent) return null
        val created = qualifier(ctor.type) ?: return null
        if (names.any { it.identifier == "LootParams" && it !== typed && it !== created }) return null
        val level = (ctor.arguments.singleOrNull() as? NameExpr)?.nameAsString ?: return null
        if (!scope.has(level, LEVEL)) return null
        val receiver = call.scope.orElse(null) ?: return null
        val position = unary(scope.producer(receiver, STATE), level, "getBlockState") ?: return null
        if (!scope.has(position, POSITION) || !registrations(calls.asReversed(), scope, level, position)) return null
        return listOf(created, typed)
    }

    private fun plan(
        file: Path, text: String, site: Site, parser: JavaParser, declarations: Declarations, reject: (String) -> Nothing?
    ): Plan? {
        val unit = site.unit
        if (site.owner == LOOT) return reject(BINDING)
        if (site.owner != SOURCE) return reject(ARG)
        if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return reject(TOKEN)
        val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return reject(FAMILY)
        val drops = top.getMethodsByName("getDrops")
        if (drops.isEmpty()) {
            val parts = creation(unit, top) ?: return reject(LOCAL)
            return render(file, text, unit, top, parts, parser, reject)
        }
        val method = drops.singleOrNull() ?: return reject(FAMILY)
        val base = top.extendedTypes.singleOrNull() ?: return reject(FAMILY)
        val host = base.nameWithScope
        if (base.scope.isPresent ||
            base.typeArguments.isPresent || base.annotations.isNotEmpty() ||
            top.isInterface || top.typeParameters.isNotEmpty() || !directShell(top) ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            !method.isPublic || method.isStatic || method.body.isEmpty || method.receiverParameter.isPresent ||
            method.typeParameters.isNotEmpty() || method.parameters.size != 2 ||
            method.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() } ||
            method.annotations.singleOrNull()?.nameAsString != "Override" ||
            method.type.asString() != "List<ItemStack>" || method.parameters[0].type.asString() != "BlockState")
            return reject(FAMILY)
        val bound = if (host == "Block" && unit.imports.any {
                !it.isStatic && it.isAsterisk && it.nameAsString == BLOCK
            }) declarations.onDemand(unit, top, method) ?: return reject(DEMAND)
            else null
        val witnesses = mutableSetOf<String>()
        if (bound != null) witnesses += bound.interfaces else for (edge in top.implementedTypes) {
            val owner = declarations.resolve(unit, edge) ?: return reject(FAMILY)
            if (!witnesses.add(owner)) return reject(FAMILY)
        }
        if (host !in stock) {
            val chain = declarations.ancestry(unit, host) ?: return reject(BASE)
            witnesses += chain
        } else if (host == "HorizontalDirectionalBlock") witnesses += HORIZONTAL
        val qualifierName = qualifier(method.parameters[1].type) ?: return reject(FAMILY)
        val names = unit.findAll(SimpleName::class.java)
        if (unit.findAll(Name::class.java).any { it.identifier == "LootContext" } ||
            names.any { it.identifier == "LootContext" }) return reject(NAME)
        if (bound == null && (masks(unit, reserved + host) ||
            listOf(SOURCE, LIST, ITEM, STATE).any { !explicit(unit, it) } ||
            host in stock && !explicit(unit, "$BLOCK.$host")))
            return reject(BINDING)
        if (names.any { it.identifier == "LootParams" && it !== qualifierName } ||
            unit.imports.count { it.nameAsString == SOURCE || it.nameAsString.startsWith("$SOURCE.") } != 1)
            return reject(NAME)
        usage(unit, method, witnesses)?.let { return reject(it) }

        val plan = render(file, text, unit, top, listOf(qualifierName), parser, reject, witnesses)
        return if (bound == null) plan else plan?.copy(guards = bound.guards)
    }

    // Replace only the proven outer identifiers and their import, right to
    // left, against the original UTF-16 source. Keep every gap and argument.
    private fun render(
        file: Path, text: String, unit: CompilationUnit, top: ClassOrInterfaceDeclaration,
        qualifiers: List<SimpleName>, parser: JavaParser, reject: (String) -> Nothing?,
        witnesses: Set<String> = emptySet()
    ): Plan? {
        val local = qualifiers.size == 2
        val message = if (local) "Use the native drop builder and keep its registrations"
            else "Use the native drop callback's builder"
        val imported = unit.imports.single { it.nameAsString == SOURCE }.name
        val old = "LootParams"
        val offsets = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        val rewrites = mutableListOf<Change>()
        var output = text
        var end = text.length
        for (part in qualifiers + listOf<Node>(imported)) {
            val at = part.end.orElse(null) ?: return reject(TOKEN)
            val start = offsets.getOrNull(at.line - 1)?.plus(at.column - old.length) ?: return reject(TOKEN)
            if (start < 0 || start + old.length > end || !text.startsWith(old, start)) return reject(TOKEN)
            output = output.replaceRange(start, start + old.length, "LootContext")
            rewrites += Change(file, at.line, message, old, "LootContext",
                Confidence.HIGH, ID)
            end = start
        }
        if (!parser.parse(output).isSuccessful) return reject(TOKEN)
        return Plan(top.nameAsString, output, rewrites.asReversed(), local, witnesses)
    }

    // No AST node escapes the scan of a peer. Retain one record per parsed
    // file, in graph order: a mixin blocks before a caller in the same file,
    // but not before an earlier file's caller.
    private class Linkage(unit: CompilationUnit) {
        private val targets = mutableSetOf<String>()
        private val bases = mutableSetOf<String>()
        private var opaqueTarget = false
        private var caller = false

        init {
            unit.walk { node ->
                when (node) {
                    is AnnotationExpr -> if (node.name.identifier == "Mixin") {
                        val target = if (node.isSingleMemberAnnotationExpr)
                            node.asSingleMemberAnnotationExpr().memberValue as? ClassExpr else null
                        if (target == null) opaqueTarget = true
                        else targets += target.type.asString().split('.', '$')
                    }
                    is ClassOrInterfaceDeclaration -> node.extendedTypes.mapTo(bases) { it.nameAsString }
                    is ObjectCreationExpr -> if (node.anonymousClassBody.isPresent) bases += node.type.nameAsString
                    is MethodReferenceExpr -> if (node.identifier == "getDrops") caller = true
                    // Another direct block's super call cannot select our override.
                    is MethodCallExpr -> if (node.nameAsString == "getDrops" && node.arguments.size == 2 &&
                        (node.scope.orElse(null) as? SuperExpr)?.typeName?.isEmpty != true) caller = true
                }
            }
        }

        fun conflict(blocked: Set<String>, names: Set<String>): String? = when {
            opaqueTarget || targets.any { it in names } -> OWNER
            caller || bases.any { it in blocked } -> LINKAGE
            else -> null
        }
    }

    private fun linked(
        files: List<Linkage>, changed: Set<String>, local: Boolean, interfaces: Set<String>
    ): String? {
        val blocked = changed + "Builder" + if (local) localDispatch else emptySet()
        val names = blocked + mixinNames + interfaces
        return files.firstNotNullOfOrNull { it.conflict(blocked, names) }
    }

    private fun run(root: Path, write: Boolean): PassResult {
        val none = PassResult(name, emptyList())
        val input = Forge1192JavaSources.readSources(root)
        val candidates = input.filterValues { "LootParams" in it || "\\u" in it }
        if (candidates.isEmpty()) return none
        fun failure(path: Path, line: Int, why: String) =
            PassResult(name, emptyList(), refusals = listOf(RuleRefusal(ID, path, line, why)))
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
            .setTabSize(1).setPreprocessUnicodeEscapes(true))
        val sites = linkedMapOf<Path, Site>()
        for ((file, text) in candidates) {
            val parsed = parser.parse(text)
            if (!parsed.isSuccessful || parsed.result.isEmpty) {
                if ("LootParams" in text) return failure(file, 1, GRAPH)
                continue
            }
            identify(parsed.result.get())?.let { sites[file] = it }
        }
        if (sites.isEmpty()) return none
        val first = sites.entries.first()
        fun block(why: String) = failure(first.key, first.value.line, why)
        val conventional = Forge1192JavaSources.snapshotWithPeers(root)
        val nested = if (conventional == null) Forge1192JavaSources.coordinateWitness(root) else null
        val graph = conventional ?: nested?.java ?: return block(GRAPH)
        val main = root.resolve("src/main/java")
        if (graph.filterKeys { it.startsWith(main) } != input) return block(GRAPH)
        val declarations = Declarations(main)
        val links = mutableListOf<Linkage>()
        for ((file, text) in graph) {
            val unit = sites[file]?.unit ?: run {
                val parsed = parser.parse(text)
                if (parsed.isSuccessful) parsed.result.orElse(null) else null
            } ?: continue
            declarations.include(file, text, unit)
            links += Linkage(unit)
        }
        val watched = mutableSetOf<String>()
        val after = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val changed = mutableSetOf<String>()
        val native = owners.toMutableSet()
        var local = false
        for ((file, site) in sites) {
            val plan = plan(file, input.getValue(file), site, parser, declarations) { why ->
                refusals += RuleRefusal(ID, file, site.line, why)
                null
            } ?: continue
            if (plan.local) {
                local = true
                native += localOwners
            }
            native += plan.guards
            for (owner in plan.witnesses) {
                if (owner == HORIZONTAL || owner == ACTOR) native += owner
                if (owner == WATER) {
                    native += waterOwners
                    waterOwners.mapTo(watched) { it.substringAfterLast('.') }
                }
                // Entity is only a value type, never the receiver of a rewritten call.
                if (owner != ACTOR) watched += owner.substringAfterLast('.')
            }
            native += site.unit.packageDeclaration.map { it.nameAsString + ".Override" }.orElse("Override")
            after[file] = plan.rendered
            changes += plan.changes
            changed += plan.type
        }
        if (changes.isEmpty()) return PassResult(name, emptyList(), refusals = refusals)
        if (links.size != graph.size) return block(GRAPH)
        if (Forge1192NativeOwnerCensus.conflict(root, native) != null) return block(OWNER)
        linked(links, changed, local, watched)?.let { return block(it) }
        if (write) {
            val published = if (nested == null) Forge1192JavaSources.publishMainWithPeers(root, graph, after)
                else Forge1192JavaSources.publishCoordinates(root, nested, after)
            if (!published) return block(GRAPH)
        }
        return PassResult(name, changes, refusals = refusals)
    }
}
