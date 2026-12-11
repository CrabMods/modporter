package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.sun.source.tree.IdentifierTree
import com.sun.source.tree.ImportTree
import com.sun.source.tree.MemberReferenceTree
import com.sun.source.tree.MemberSelectTree
import com.sun.source.tree.MethodInvocationTree
import com.sun.source.tree.Tree
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import javax.lang.model.element.Element
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Move the native common translation facade without changing keys, format arguments, resources, or GUI locale. */
internal class ForgeLegacyTranslationFacadePass : Pass {
    override val name = "Forge common legacy translation facade"
    override val order = 2
    override fun analyze(projectDir: Path): PassResult = process(projectDir, false)
    override fun apply(projectDir: Path): PassResult = process(projectDir, true)

    private data class Source(val path: Path, val text: String, val unit: CompilationUnit) {
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()

        fun offset(range: Range, token: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != token.length) return null
            val start = starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            return start.takeIf { it >= 0 && text.startsWith(token, it) }
        }
    }
    private data class TypeScope(val source: Source, val type: ClassOrInterfaceDeclaration)
    private data class Edit(val offset: Int, val change: Change)

    private fun process(project: Path, write: Boolean): PassResult {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val sources = mutableListOf<Source>()
        val skipped = mutableListOf<String>()
        val errors = mutableListOf<String>()
        try {
            Files.walk(project).use { stream ->
                stream.filter { path ->
                    Files.isRegularFile(path, NOFOLLOW_LINKS) && path.fileName.toString().endsWith(".java") &&
                        project.relativize(path).none { it.toString() in ignored }
                }.sorted().forEach { path ->
                    val text = Files.readString(path)
                    val parsed = parser.parse(text)
                    val unit = parsed.result.orElse(null)
                    if (parsed.isSuccessful && unit != null) sources += Source(path, text, unit)
                    else skipped += "Unparsed Java prevents safe translation facade owner resolution: $path"
                }
            }
        } catch (failure: Exception) {
            return PassResult(name, emptyList(), errors = listOf("Could not inventory Java: ${failure.message}"))
        }
        if (skipped.isNotEmpty()) return PassResult(name, emptyList(), skipped = skipped)

        val classes = sources.flatMap { s ->
            s.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>().map { TypeScope(s, it) }
        }.groupBy { qualify(it.source.pkg, it.type.nameAsString) }
        if (sources.any { s -> s.unit.types.any {
                qualify(s.pkg, it.nameAsString) in setOf(owner, target)
            } }) return PassResult(name, emptyList(), skipped = listOf("Project declares a competing common translation facade owner"))
        val changes = mutableListOf<Change>()
        for (source in sources) {
            val unit = source.unit
            val imports = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.name.identifier == ownerSimple }
            if (imports.size != 1 || imports.single().nameAsString != owner ||
                unit.imports.any { (!it.isAsterisk && it.name.identifier == targetSimple) ||
                    (it.isStatic && (it.isAsterisk || it.name.identifier in protectedNames)) } ||
                hasCompetingName(unit)) continue
            val uses = unit.findAll(SimpleName::class.java).filter { it.identifier == ownerSimple }
            if (uses.isEmpty() || !uses.all { symbol ->
                val expr = symbol.parentNode.orElse(null) as? NameExpr ?: return@all false
                val call = expr.parentNode.orElse(null) as? MethodCallExpr ?: return@all false
                val decl = expr.findAncestor(TypeDeclaration::class.java).orElse(null) as? ClassOrInterfaceDeclaration
                    ?: return@all false
                call.scope.orElse(null) === expr && !call.typeArguments.isPresent && exactSignature(call) &&
                    decl.parentNode.orElse(null) === unit &&
                    generateSequence<Node>(expr.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                        .none { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } &&
                    safeHierarchy(TypeScope(source, decl), classes, mutableSetOf())
            }) continue

            val range = imports.single().name.range.orElse(null) ?: continue
            val offset = source.offset(range, owner) ?: continue
            val edits = mutableListOf(Edit(offset, Change(source.path, range.begin.line,
                "Relocate native common translation facade (not client resources I18n)",
                owner, target, Confidence.HIGH, rule)))
            for (symbol in uses) {
                val sr = symbol.range.orElse(null) ?: break
                val so = source.offset(sr, ownerSimple) ?: break
                edits += Edit(so, Change(source.path, sr.begin.line, "Keep exact native translation call",
                    ownerSimple, targetSimple, Confidence.HIGH, rule))
            }
            if (edits.size != uses.size + 1) continue
            if (write && edits.isNotEmpty()) {
                try {
                    var result = source.text
                    for ((offset, change) in edits.sortedByDescending { it.offset }) {
                        result = result.replaceRange(offset, offset + change.before.length, change.after)
                    }
                    Files.writeString(source.path, result)
                } catch (failure: Exception) {
                    errors += "Could not update ${source.path}: ${failure.message}"
                    continue
                }
            }
            changes += edits.map { it.change }
        }
        return PassResult(name, changes, errors, skipped)
    }

    private fun exactSignature(call: MethodCallExpr): Boolean = when (call.nameAsString) {
        "translateToLocal", "translateToFallback", "canTranslate" -> call.arguments.size == 1
        "translateToLocalFormatted" -> call.arguments.isNotEmpty()
        else -> false
    }

    private fun hasCompetingName(node: Node): Boolean =
        node.findAll(SimpleName::class.java).any {
            it.identifier == targetSimple ||
                (it.identifier == ownerSimple && it.parentNode.orElse(null) !is NameExpr)
        }

    private fun safeHierarchy(scope: TypeScope, classes: Map<String, List<TypeScope>>, chain: MutableSet<String>): Boolean {
        val fq = qualify(scope.source.pkg, scope.type.nameAsString)
        if (!chain.add(fq)) return false
        val result = !hasCompetingName(scope.type) && (scope.type.extendedTypes + scope.type.implementedTypes).all { parent ->
            val resolved = boundParent(scope.source, parent, classes) ?: return@all false
            val local = classes[resolved]
            if (local != null) local.size == 1 && safeHierarchy(local.single(), classes, chain)
            else resolved in knownPlatformRoots
        }
        chain.remove(fq)
        return result
    }

    private fun boundParent(source: Source, type: ClassOrInterfaceType, classes: Map<String, List<TypeScope>>): String? {
        val name = type.nameWithScope
        if (name.contains('.')) {
            val first = name.substringBefore('.')
            if (source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == first } ||
                source.unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString == first } ||
                qualify(source.pkg, first) in classes ||
                source.unit.imports.any { !it.isAsterisk && it.name.identifier == first }) return null
            return name.takeIf { it in classes || it in knownPlatformRoots }
        }
        if (source.unit.findAll(TypeDeclaration::class.java).any {
                it.nameAsString == name && it.parentNode.orElse(null) !== source.unit
            }) return null
        val imports = source.unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == name }
        if (imports.size == 1) return imports.single().nameAsString
        if (imports.isNotEmpty()) return null
        if (source.unit.imports.any { it.isAsterisk && !it.isStatic }) return null
        val local = qualify(source.pkg, name)
        return when {
            local in classes -> local
            name == "Object" -> "java.lang.Object"
            else -> null
        }
    }

    private fun qualify(pkg: String, simple: String) = if (pkg.isEmpty()) simple else "$pkg.$simple"

    internal companion object {
        const val owner = "net.minecraft.util.StatCollector"
        const val target = "net.minecraft.util.text.translation.I18n"
        private const val ownerSimple = "StatCollector"
        private const val targetSimple = "I18n"
        private const val rule = "forge189-common-translation-facade"
        private val protectedNames = setOf(ownerSimple, targetSimple)
        private val ignored = setOf(".git", ".gradle", "build")
        private val knownPlatformRoots = setOf("java.lang.Object", "net.minecraft.item.Item", "net.minecraft.item.ItemArmor",
            "net.minecraft.client.gui.Gui", "net.minecraft.client.gui.GuiButton", "net.minecraft.client.gui.GuiScreen",
            "net.minecraft.client.gui.inventory.GuiContainer", "net.minecraft.creativetab.CreativeTabs")
    }
}

// Optional compiler proof for spellings the legacy facade pass cannot safely resolve by lexical scope.
internal class ForgeTypedCommonTranslationLookupPass(inputs: Path, formatted: Boolean = false, colorUnion: Boolean = false, explicitRendering: Boolean = false) :
    ForgeTypedRegistryFieldPass(inputs, schema, if (explicitRendering) renderedColorUnionProfile else if (colorUnion) colorUnionProfile else if (formatted) formattedProfile else profile, targetAuthority,
        explicitPlanner = { planner, sources, old, target, write -> Lookup.prepare(planner, sources, old, target, write, formatted || colorUnion, colorUnion, explicitRendering) },
        stagedOwner = ForgeLegacyTranslationFacadePass.target,
        explicitDescription = "Relocate only the verified common String translation lookup" to
            "Exact common facade bindings were verified on both sides. Resource and client locale lifecycle are separate.") {
    companion object {
        const val profile = "forge1122-typed-common-translation-lookup-v1"
        const val renderedColorUnionProfile = "forge1122-typed-common-rendered-color-union-v1"
        const val colorUnionProfile = "forge1122-typed-common-translated-color-union-v1"
        const val formattedProfile = "forge1122-typed-common-expanded-translation-format-v1"
        private const val targetAuthority = "99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema = TypedRegistryFieldSchema(ForgeLegacyTranslationFacadePass.owner, "", emptyList())
    }

    private object Lookup {
        private const val old = ForgeLegacyTranslationFacadePass.owner
        private const val target = ForgeLegacyTranslationFacadePass.target
        private const val method = "translateToLocal"
        private const val format = "translateToLocalFormatted"
        private data class Edit(val start: Int, val end: Int, val text: String)
        private data class Match(val start: Int, val line: Int, val edit: Edit, val method: String)
        private data class Plan(val matches: List<Match>, val imports: List<Edit>)
        private data class Combined(val edits: List<Edit>, val uses: List<Triple<Int, Int, String>>)

        fun prepare(planner: ForgeTypedRegistryFieldPlanner, sources: Map<Path, String>, oldSdk: Path,
                    targetSdk: Path, write: Boolean, formatted: Boolean, colorUnion: Boolean, explicitRendering: Boolean): List<ForgeTypedRegistryFieldPlanner.Prepared> {
            require(sources.values.none { "\\u" in it }) { "Escaped Java is outside the exact translation source profile" }
            val plans = try {
                planner.analyze(sources, listOf(oldSdk), "old") { graph ->
                    graph.associate { it.file to inspectCombined(it, sources.getValue(it.file), false, formatted, colorUnion, explicitRendering) }
                }
            } catch (failure: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
                try { planner.analyze(sources, listOf(targetSdk), "target") {} }
                catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failure }
                return emptyList()
            }.filterValues { it.uses.isNotEmpty() }
            if (plans.isEmpty()) return emptyList()
            require(!write || plans.size == 1) { "The exact translation lookup writes only one guarded Java unit" }
            val staged = sources.toMutableMap()
            val expected = plans.mapValues { (file, plan) ->
                val edits = plan.edits.sortedBy(Edit::start)
                require(edits.zipWithNext().none { (a, b) -> a.end > b.start }) { "Overlapping translation spans" }
                staged[file] = StringBuilder(sources.getValue(file)).apply {
                    edits.asReversed().forEach { replace(it.start, it.end, it.text) }
                }.toString()
                plan.uses.map { (offset, _, role) ->
                    (offset + edits.filter { it.start < offset }.sumOf { it.text.length - (it.end - it.start) }) to role
                }.sortedBy { it.first }
            }
            planner.analyze(staged, listOf(targetSdk), "target") { graph ->
                graph.filter { it.file in expected }.forEach { scope ->
                    val got = inspectCombined(scope, staged.getValue(scope.file), true, formatted, colorUnion, explicitRendering).uses.map { it.first to it.third }.sortedBy { it.first }
                    require(got == expected.getValue(scope.file)) { "Staged call did not bind the native common translation lookup" }
                }
            }
            return plans.map { (file, plan) ->
                ForgeTypedRegistryFieldPlanner.Prepared(file, staged.getValue(file), plan.uses.map { it.second })
            }
        }

        private fun inspectCombined(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String,
                                    staged: Boolean, formatted: Boolean, colorUnion: Boolean, explicitRendering: Boolean): Combined {
            val lookup = inspect(scope, source, staged, formatted, colorUnion)
            val color = if (colorUnion) ForgeTypedFormattingStringsPass.inspect(scope, source, staged, explicitRendering) else null
            if (colorUnion && (lookup.matches.isEmpty() || color?.uses.isNullOrEmpty())) {
                if (lookup.matches.isNotEmpty() || !color?.uses.isNullOrEmpty())
                    throw ForgeTypedRegistryFieldPlanner.HeldField(scope.file, 1,
                        "The translated color union requires both stock bindings in the same Java unit")
                return Combined(emptyList(), emptyList())
            }
            return Combined(lookup.imports + lookup.matches.map(Match::edit) +
                color?.edits.orEmpty().map { Edit(it.start, it.end, it.next) },
                lookup.matches.map { Triple(it.start, it.line, "translation:${it.method}") } +
                    color?.uses.orEmpty().map { Triple(it.offset, it.line, "color:${it.role}") })
        }

        private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope, source: String, staged: Boolean, formatted: Boolean, colorUnion: Boolean): Plan = with(scope) {
            val owner = if (staged) target else old
            val matches = mutableListOf<Match>()
            val imports = mutableListOf<Edit>()
            val legacyImports = if (staged) emptyList() else unit.imports.filter { imp ->
                val name = imp.qualifiedIdentifier.toString()
                name == old || imp.isStatic && name.startsWith("$old.")
            }
            fun start(t: Tree) = trees.sourcePositions.getStartPosition(unit, t).toInt()
            fun end(t: Tree) = trees.sourcePositions.getEndPosition(unit, t).toInt()
            fun line(t: Tree) = unit.lineMap.getLineNumber(start(t).toLong()).toInt()
            fun hold(t: Tree, reason: String): Nothing =
                throw ForgeTypedRegistryFieldPlanner.HeldField(file, line(t), reason)
            fun stock(e: Element?) = e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e) == null
            val modes = if (formatted) setOf(method, format) else setOf(method)
            fun boundMethod(e: ExecutableElement): Boolean {
                if (e.typeParameters.isNotEmpty() || e.modifiers != setOf(Modifier.PUBLIC, Modifier.STATIC) ||
                    e.returnType.toString() != "java.lang.String" || e.thrownTypes.isNotEmpty()) return false
                val params = e.parameters.map { it.asType().toString() }
                return when (e.simpleName.toString()) {
                    method -> !e.isVarArgs && params == listOf("java.lang.String")
                    format -> formatted && e.isVarArgs && params == listOf("java.lang.String", "java.lang.Object[]")
                    else -> false
                }
            }
            var hasExtendedSpelling = false
            val allowedOwners = mutableSetOf<Tree>()
            object : TreePathScanner<Unit, Unit>() {
                override fun visitImport(node: ImportTree, unused: Unit?) = Unit

                override fun visitMemberReference(node: MemberReferenceTree, unused: Unit?) {
                    val callee = trees.getElement(currentPath) as? ExecutableElement
                    if (callee != null && stock(callee.enclosingElement))
                        hold(node, "Legacy facade method references are outside the closed String lookup")
                    super.visitMemberReference(node, unused)
                }

                override fun visitMethodInvocation(node: MethodInvocationTree, unused: Unit?) {
                    val p = currentPath
                    val callee = trees.getElement(p) as? ExecutableElement
                    if (callee != null && stock(callee.enclosingElement)) {
                        val select = node.methodSelect
                        val chosen = callee.simpleName.toString()
                        val argumentShape = if (chosen == format) {
                            node.arguments.size >= 2 && node.arguments.all {
                                val type = trees.getTypeMirror(TreePath(p, it))
                                type.toString() == "java.lang.String" || type.kind.isPrimitive
                            } && trees.getTypeMirror(TreePath(p, node.arguments[0])).toString() == "java.lang.String"
                        } else node.arguments.size == 1
                        if (!boundMethod(callee) || !argumentShape || node.typeArguments.isNotEmpty())
                            hold(node, "Only the exact native String lookup or explicitly selected expanded common formatting is supported")
                        val a = start(select)
                        val b = end(select)
                        if (a < 0 || b <= a || b > source.length)
                            hold(node, "Missing exact translation selector span")
                        val spelling = source.substring(a, b)
                        when {
                            spelling == "$owner.$chosen" && select is MemberSelectTree -> {
                                hasExtendedSpelling = true
                                if (!stock(trees.getElement(TreePath(TreePath(p, select), select.expression))))
                                    hold(node, "The common facade must be type-qualified, not an evaluated receiver")
                                allowedOwners += select.expression
                            }
                            !staged && spelling == "StatCollector.$chosen" && select is MemberSelectTree &&
                                stock(trees.getElement(TreePath(TreePath(p, select), select.expression))) ->
                                allowedOwners += select.expression
                            !staged && spelling == chosen && select is IdentifierTree &&
                                legacyImports.any { it.isStatic && it.qualifiedIdentifier.toString() == "$old.$chosen" } ->
                                hasExtendedSpelling = true
                            else -> hold(node, "Only exact type-qualified or explicitly imported common lookup is supported")
                        }
                        matches += Match(a, line(node), Edit(a, b, "$target.$chosen"), chosen)
                    }
                    super.visitMethodInvocation(node, unused)
                }

                override fun visitIdentifier(node: IdentifierTree, unused: Unit?) {
                    if (!staged && stock(trees.getElement(currentPath)) && node !in allowedOwners)
                        hold(node, "Legacy facade type escapes the closed common lookup")
                    super.visitIdentifier(node, unused)
                }

                override fun visitMemberSelect(node: MemberSelectTree, unused: Unit?) {
                    if (!staged && stock(trees.getElement(currentPath)) && node !in allowedOwners)
                        hold(node, "Legacy facade type escapes the closed common lookup")
                    super.visitMemberSelect(node, unused)
                }
            }.scan(unit, null)
            if (!colorUnion && !hasExtendedSpelling && !(formatted && matches.any { it.method == format })) return Plan(emptyList(), emptyList())
            for (imp in legacyImports) {
                val name = imp.qualifiedIdentifier.toString()
                if ((imp.isStatic && modes.none { name == "$old.$it" }) || start(imp) < 0 || end(imp) > source.length ||
                    source.substring(start(imp), end(imp)) != if (imp.isStatic) "import static $name;" else "import $name;")
                    hold(imp, "Only explicit canonical common lookup imports can be removed")
                imports += Edit(start(imp), end(imp), "")
            }
            return Plan(matches, imports)
        }
    }
}

