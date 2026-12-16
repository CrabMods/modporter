package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ClassExpr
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
import com.github.javaparser.ast.type.ClassOrInterfaceType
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
 * super dispatch in place. Optional BLOCK_ENTITY reads are direct map
 * lookups on both versions. Missing required keys throw different exceptions,
 * so getParameter is not interchangeable.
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
    private const val USE = "Unsupported selector, alias or forwarding of the loot builder"
    private const val NAME = "The legacy LootContext name or another loot use is already in scope"
    private const val GRAPH = "A complete Java witness is required for block drop callbacks"
    private const val ARG = "A LootParams builder outside a proven block drop override needs a separate rule"
    private const val LINKAGE = "A project caller or subtype can change block drop dispatch"
    private const val TOKEN = "Cannot preserve exact source spans for block drop parameters"

    private val owners = setOf(
        SOURCE, TARGET, KEYS, "$LOOT.parameters.LootContextParam", STATE, ENTITY, LIST, ITEM, "java.lang.Override",
        "$BLOCK.Block", "$BLOCK.BaseEntityBlock", "$BLOCK.EntityBlock", "$BLOCK.state.BlockBehaviour",
        "net.minecraft.world.flag.FeatureElement", "net.minecraft.world.level.ItemLike",
        "net.minecraftforge.common.extensions.IForgeBlock"
    )
    private val reserved = owners.mapTo(mutableSetOf()) { it.substringAfterLast('.') }
    private val mixinNames = reserved + setOf("Builder", "BlockStateBase")

    private data class Site(val unit: CompilationUnit, val line: Int, val owner: String?)
    private data class Plan(val type: String, val rendered: String, val changes: List<Change>)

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

    private fun masks(unit: CompilationUnit): Boolean =
        unit.imports.any { it.isStatic || it.isAsterisk ||
            it.name.identifier == "Override" && it.nameAsString != "java.lang.Override" } ||
            unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString in reserved } ||
            unit.findAll(TypePatternExpr::class.java).any { it.nameAsString in reserved }

    private fun nameIs(node: Node, expected: String) = node is NameExpr && node.nameAsString == expected

    private fun optionalRead(call: MethodCallExpr, param: String, method: MethodDeclaration): Boolean {
        val receiver = call.scope.orElse(null) ?: return false
        if (!nameIs(receiver, param) || call.nameAsString != "getOptionalParameter" ||
            call.typeArguments.isPresent) return false
        val key = call.arguments.singleOrNull() as? FieldAccessExpr ?: return false
        if (!nameIs(key.scope, "LootContextParams") || key.nameAsString != "BLOCK_ENTITY") return false
        val variable = call.parentNode.orElse(null) as? VariableDeclarator ?: return false
        if (variable.initializer.orElse(null) !== call || variable.type.asString() != "BlockEntity") return false
        val local = variable.parentNode.orElse(null) as? VariableDeclarationExpr ?: return false
        val statement = local.parentNode.orElse(null) as? ExpressionStmt ?: return false
        return local.variables.singleOrNull() === variable &&
            statement.parentNode.orElse(null) === method.body.orElse(null)
    }

    private fun tail(call: MethodCallExpr, state: String, param: String, method: MethodDeclaration): Boolean {
        val receiver = call.scope.orElse(null) as? SuperExpr ?: return false
        val statement = call.parentNode.orElse(null) as? ReturnStmt ?: return false
        return !receiver.typeName.isPresent && !call.typeArguments.isPresent &&
            nameIs(call.arguments[0], state) && nameIs(call.arguments[1], param) &&
            statement.expression.orElse(null) === call &&
            method.body.get().statements.lastOrNull() === statement
    }

    private fun usage(unit: CompilationUnit, method: MethodDeclaration): String? {
        val builder = method.parameters[1].nameAsString
        val state = method.parameters[0].nameAsString
        val body = method.body.get()
        val seen = mutableListOf<SimpleName>()
        for (call in body.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "getDrops" && call.arguments.size == 2) {
                if (!tail(call, state, builder, method)) return USE
                seen += call.arguments[1].asNameExpr().name
            } else if (optionalRead(call, builder, method)) {
                if (!explicit(unit, ENTITY) || !explicit(unit, KEYS)) return BINDING
                seen += call.scope.get().asNameExpr().name
            }
        }
        // A method reference may use a type-shaped scope rather than a NameExpr.
        // Compare AST identity: structurally equal names are separate uses.
        val uses = body.findAll(SimpleName::class.java).filter { it.identifier == builder }
        return if (uses.size == seen.size && uses.all { use -> seen.any { it === use } }) null else USE
    }

    private fun plan(
        file: Path, text: String, site: Site, parser: JavaParser, reject: (String) -> Nothing?
    ): Plan? {
        val unit = site.unit
        if (site.owner == LOOT) return reject(BINDING)
        if (site.owner != SOURCE) return reject(ARG)
        if ("\\u" in text || text.any(Character::isIdentifierIgnorable)) return reject(TOKEN)
        val top = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return reject(FAMILY)
        val drops = top.getMethodsByName("getDrops")
        if (drops.isEmpty()) return reject(ARG)
        val method = drops.singleOrNull() ?: return reject(FAMILY)
        val base = top.extendedTypes.singleOrNull() ?: return reject(FAMILY)
        val host = base.nameWithScope
        if (host !in setOf("Block", "BaseEntityBlock") || base.typeArguments.isPresent ||
            top.isInterface || top.implementedTypes.isNotEmpty() || top.typeParameters.isNotEmpty() ||
            unit.findAll(TypeDeclaration::class.java).size != 1 ||
            unit.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent } ||
            !method.isPublic || method.isStatic || method.body.isEmpty || method.receiverParameter.isPresent ||
            method.typeParameters.isNotEmpty() || method.parameters.size != 2 ||
            method.parameters.any { it.isVarArgs || it.annotations.isNotEmpty() } ||
            method.annotations.singleOrNull()?.nameAsString != "Override" ||
            method.type.asString() != "List<ItemStack>" || method.parameters[0].type.asString() != "BlockState")
            return reject(FAMILY)
        val typed = method.parameters[1].type as? ClassOrInterfaceType ?: return reject(FAMILY)
        val qualifier = typed.scope.orElse(null) ?: return reject(FAMILY)
        if (typed.nameAsString != "Builder" || typed.typeArguments.isPresent ||
            qualifier.typeArguments.isPresent || qualifier.scope.isPresent ||
            typed.annotations.isNotEmpty() || qualifier.annotations.isNotEmpty() ||
            qualifier.nameAsString != "LootParams") return reject(FAMILY)
        val names = unit.findAll(SimpleName::class.java)
        if (unit.findAll(Name::class.java).any { it.identifier == "LootContext" } ||
            names.any { it.identifier == "LootContext" }) return reject(NAME)
        if (masks(unit) || listOf(SOURCE, LIST, ITEM, STATE, "$BLOCK.$host").any { !explicit(unit, it) })
            return reject(BINDING)
        if (names.any { it.identifier == "LootParams" && it !== qualifier.name } ||
            unit.imports.count { it.nameAsString == SOURCE || it.nameAsString.startsWith("$SOURCE.") } != 1)
            return reject(NAME)
        usage(unit, method)?.let { return reject(it) }

        // Edit just the two verified identifiers. Parser positions count tabs
        // as one; check both UTF-16 spans against the original source.
        val imported = unit.imports.single { it.nameAsString == SOURCE }.name
        val old = "LootParams"
        val offsets = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        val rewrites = mutableListOf<Change>()
        var output = text
        var end = text.length
        for (part in listOf<Node>(qualifier.name, imported)) {
            val at = part.end.orElse(null) ?: return reject(TOKEN)
            val start = offsets.getOrNull(at.line - 1)?.plus(at.column - old.length) ?: return reject(TOKEN)
            if (start < 0 || start + old.length > end || !text.startsWith(old, start)) return reject(TOKEN)
            output = output.replaceRange(start, start + old.length, "LootContext")
            rewrites += Change(file, at.line, "Use the native drop callback's builder", old, "LootContext",
                Confidence.HIGH, ID)
            end = start
        }
        if (!parser.parse(output).isSuccessful) return reject(TOKEN)
        return Plan(top.nameAsString, output, rewrites.asReversed())
    }

    private fun linked(units: Collection<CompilationUnit>, changed: Set<String>): String? {
        val names = changed + mixinNames
        for (unit in units) {
            for (annotation in unit.findAll(AnnotationExpr::class.java)) {
                if (annotation.name.identifier != "Mixin") continue
                if (!annotation.isSingleMemberAnnotationExpr) return OWNER
                val target = annotation.asSingleMemberAnnotationExpr().memberValue as? ClassExpr ?: return OWNER
                if (target.type.asString().split('.', '$').any { it in names }) return OWNER
            }
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java))
                if (type.extendedTypes.any { it.nameAsString in changed || it.nameAsString == "Builder" })
                    return LINKAGE
            for (creation in unit.findAll(ObjectCreationExpr::class.java))
                if (creation.anonymousClassBody.isPresent &&
                    (creation.type.nameAsString in changed || creation.type.nameAsString == "Builder"))
                    return LINKAGE
            if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == "getDrops" }) return LINKAGE
            // Another direct block's super call cannot select our override.
            // Do not change the contract out from under an unproven caller.
            if (unit.findAll(MethodCallExpr::class.java).any { call ->
                    call.nameAsString == "getDrops" && call.arguments.size == 2 &&
                        (call.scope.orElse(null) as? SuperExpr)?.typeName?.isEmpty != true
                }) return LINKAGE
        }
        return null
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
        val after = linkedMapOf<Path, String>()
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val changed = mutableSetOf<String>()
        val native = owners.toMutableSet()
        for ((file, site) in sites) {
            val plan = plan(file, input.getValue(file), site, parser) { why ->
                refusals += RuleRefusal(ID, file, site.line, why)
                null
            } ?: continue
            native += site.unit.packageDeclaration.map { it.nameAsString + ".Override" }.orElse("Override")
            after[file] = plan.rendered
            changes += plan.changes
            changed += plan.type
        }
        if (changes.isEmpty()) return PassResult(name, emptyList(), refusals = refusals)
        val units = graph.map { (file, text) ->
            sites[file]?.unit ?: run {
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return block(GRAPH)
                parsed.result.get()
            }
        }
        if (Forge1192NativeOwnerCensus.conflict(root, native) != null) return block(OWNER)
        linked(units, changed)?.let { return block(it) }
        if (write) {
            val published = if (nested == null) Forge1192JavaSources.publishMainWithPeers(root, graph, after)
                else Forge1192JavaSources.publishCoordinates(root, nested, after)
            if (!published) return block(GRAPH)
        }
        return PassResult(name, changes, refusals = refusals)
    }
}
