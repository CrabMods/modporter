package com.modporter.rules.forge1182to1192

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
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.Statement
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.routes.MigrationContext
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The target validates writes and uses a read-only view instead of copying.
 * Prove the exact always-true property and that neither builder nor map escapes. */
internal class ForgeFreshLocalModelData private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeFreshLocalModelData? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeFreshLocalModelData(output)
        }
    }

    override val name = "Forge fresh local model data"
    override val order = 15
    private val rule = "forge-fresh-local-model-data"
    override val registeredRuleIds = setOf(rule)
    private val dataPackage = "net.minecraftforge.client.model.data"
    private val oldType = "ModelDataMap"
    private val nextType = "ModelData"
    private val propertyType = "ModelProperty"
    private val old = "$dataPackage.$oldType"
    private val target = "$dataPackage.$nextType"
    private val property = "$dataPackage.$propertyType"
    private val directReads = mapOf("hasProperty" to "has", "getData" to "get")
    private val stock = setOf(old, "$old.Builder", target, "$target.Builder", property, "$dataPackage.IModelData",
        "$dataPackage.EmptyModelData")
    private val immutable = setOf("Integer", "Long", "Short", "Byte", "Float", "Double", "Boolean", "Character", "String")
    private val asciiIdent = Regex("[A-Za-z_][A-Za-z_0-9]*")
    private val alteredLayout = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
    private val mdkRuns = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
    private val resourceOnly = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")

    private class Hold : IllegalArgumentException()
    private fun requireProof(condition: Boolean) { if (!condition) throw Hold() }
    private data class Edit(val start: Int, val end: Int, val change: Change)

    override fun analyze(projectDir: Path) = migrate(projectDir, false)
    override fun apply(projectDir: Path) = migrate(projectDir, true)

    private fun migrate(project: Path, apply: Boolean): PassResult {
        val src = project.resolve("src")
        val main = src.resolve("main/java")
        if (listOf(src, main.parent, main).any(Files::isSymbolicLink))
            return PassResult(name, emptyList(), skipped = listOf("Java source root is a symbolic link"))
        if (!Files.isDirectory(main, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1))
        val owners by lazy { owners(project, src, main) }
        val changes = mutableListOf<Change>()
        val skipped = mutableListOf<String>()
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || !file.fileName.toString().endsWith(".java")) continue
                val source = Files.readString(file)
                if (old !in source) continue
                val edits = try {
                    val parsed = parser.parse(source)
                    requireProof(parsed.isSuccessful && !Regex("\\r(?!\\n)").containsMatchIn(source))
                    val unit = parsed.result.orElseThrow { Hold() }
                    if (unit.imports.none { it.nameAsString == old }) continue
                    requireProof(ForgeJavaLexicalLayout.stableEscapeLayout(source, unit))
                    prove(file, source, unit, owners ?: throw Hold())
                } catch (_: Hold) {
                    skipped += "${project.relativize(file)}: unproved fresh local ModelDataMap custody; model data left unchanged"
                    continue
                }
                if (apply) {
                    val out = StringBuilder(source)
                    for (edit in edits.asReversed()) out.replace(edit.start, edit.end, edit.change.after)
                    output.writeString(file, out.toString())
                }
                changes += edits.map { it.change }
            }
        }
        return PassResult(name, changes, skipped = skipped, acceptedMatches = changes.map { it.ruleId })
    }

    private fun owners(project: Path, src: Path, main: Path): Set<String>? {
        if (Files.exists(project.resolve("src/main/resources/META-INF/coremods.json"), NOFOLLOW_LINKS)) return null
        val generated = src.resolve("generated/java")
        val unexpectedFiles = try {
            Files.walk(src).use { paths -> paths.anyMatch {
                if (it.startsWith(src.resolve("main/resources")) || it.startsWith(src.resolve("generated/resources")))
                    return@anyMatch false
                Files.isSymbolicLink(it) || when (it.fileName.toString().substringAfterLast('.', "")) {
                    "java" -> !it.startsWith(main) && !it.startsWith(generated)
                    "kt", "kts", "groovy", "scala", "class" -> true
                    else -> false
                }
            } }
        } catch (_: Exception) { return null }
        if (unexpectedFiles) return null
        for (cfg in listOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts").map(project::resolve)) {
            if (Files.isSymbolicLink(cfg)) return null
            if (!Files.exists(cfg, NOFOLLOW_LINKS)) continue
            if (!Files.isRegularFile(cfg, NOFOLLOW_LINKS) || Files.size(cfg) > 262_144 ||
                Files.readString(cfg).lineSequence().map { it.trim() }.any {
                    !it.startsWith("//") && alteredLayout.containsMatchIn(it) && !mdkRuns.matches(it) && !resourceOnly.matches(it)
                }) return null
        }
        val engineTypes = stock.mapTo(mutableSetOf()) { it.substringAfterLast('.') } - "Builder"
        var transformed = false
        val names = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { unit ->
            if (unit.findAll(AnnotationExpr::class.java).any { a ->
                    a.name.identifier.javaLookupKey() == "Mixin" && engineTypes.any { it in a.toString() }
                }) transformed = true
        } ?: return null
        return if (transformed) null else names.mapTo(mutableSetOf()) { it.javaLookupKey() }
    }

    private fun prove(file: Path, source: String, u: CompilationUnit, owners: Set<String>): List<Edit> {
        requireProof(stock.none { sourceOwnsQualifiedType(owners, it) })
        val cls = u.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: throw Hold()
        requireProof(!cls.isInterface && cls.extendedTypes.isEmpty() && cls.implementedTypes.isEmpty() &&
            cls.parentNode.orElse(null) === u && asciiIdent.matches(cls.nameAsString))
        val namespace = u.packageDeclaration.orElseThrow { Hold() }.nameAsString
        val imports = u.imports.groupBy { it.name.identifier.javaLookupKey() }
        requireProof(u.imports.none { it.isAsterisk || it.isStatic } && imports.values.none { it.size > 1 } &&
            imports[oldType]?.singleOrNull()?.nameAsString == old &&
            imports[propertyType]?.singleOrNull()?.nameAsString == property && imports[nextType] == null)
        val reserved = immutable + setOf(oldType, nextType, propertyType)
        requireProof(u.findAll(TypeDeclaration::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(TypeParameter::class.java).none { it.nameAsString.javaLookupKey() in reserved } &&
            u.findAll(SimpleName::class.java).none { it.identifier.javaLookupKey() == nextType })
        // A boxed immutable role in this initial ordinary proof may not resolve
        // to a same-named class from an explicit/project-local declaration.
        val scalarKinds = immutable.filterTo(mutableSetOf()) { n ->
            (imports[n] == null || imports[n]?.singleOrNull()?.nameAsString == "java.lang.$n") &&
                !sourceOwnsQualifiedType(owners, "$namespace.$n") && !sourceOwnsQualifiedType(owners, "java.lang.$n")
        }
        val declarations = u.findAll(VariableDeclarator::class.java).filter { it.type.plain(oldType) }
        requireProof(declarations.isNotEmpty())
        val oldNodes = mutableListOf<SimpleName>()
        val edits = mutableListOf(edit(file, source, imports.getValue(oldType).single().name, old, target))
        for (local in declarations) {
            val method = local.findAncestor(MethodDeclaration::class.java).orElseThrow { Hold() }
            requireProof(method.parentNode.orElse(null) === cls)
            val main = method.body.orElseThrow { Hold() }
            val position = finalLocalPosition(local, main)
            requireProof(position >= 0 && asciiIdent.matches(local.nameAsString) && uniquelyNamed(method, local))
            val dataName = local.nameAsString
            val build = local.initializer.orElseThrow { Hold() }.call("build", 0)
            var cursor = build.scope.orElseThrow { Hold() }
            val seenKeys = mutableMapOf<String, MutableList<NameExpr>>()
            fun key(expr: Expression) {
                val use = expr as? NameExpr ?: throw Hold()
                val n = use.nameAsString
                requireProof(asciiIdent.matches(n) && n != dataName)
                val decls = method.findAll(VariableDeclarator::class.java)
                    .filter { it.nameAsString.javaLookupKey() == n }
                val decl = decls.singleOrNull() ?: throw Hold()
                requireProof(decl.nameAsString == n && uniquelyNamed(method, decl))
                val keyPos = finalLocalPosition(decl, main)
                requireProof(keyPos in 0 until position)
                val declared = decl.type as? ClassOrInterfaceType ?: throw Hold()
                val boxed = declared.typeArguments.orElse(null)?.singleOrNull() as? ClassOrInterfaceType ?: throw Hold()
                val scalar = boxed.nameAsString
                requireProof(declared.nameAsString == propertyType && declared.scope.isEmpty && declared.annotations.isEmpty() &&
                    boxed.plain(scalar) && scalar in scalarKinds)
                val ctor = decl.initializer.orElse(null) as? ObjectCreationExpr ?: throw Hold()
                val explicit = ctor.type.typeArguments.orElseThrow { Hold() }
                requireProof(ctor.type.nameAsString == propertyType && ctor.type.scope.isEmpty && ctor.type.annotations.isEmpty() &&
                    ctor.scope.isEmpty && ctor.anonymousClassBody.isEmpty && ctor.arguments.isEmpty() && ctor.typeArguments.isEmpty &&
                    (explicit.isEmpty() || explicit.singleOrNull().plain(scalar)))
                seenKeys.getOrPut(n) { mutableListOf() } += use
            }
            var stored = 0
            while (cursor is MethodCallExpr && cursor.nameAsString == "withInitial") {
                val binding = cursor.call("withInitial", 2)
                key(binding.arguments[0])
                edits += edit(file, source, binding.name, "withInitial", "with")
                stored++
                cursor = binding.scope.orElseThrow { Hold() }
            }
            val builder = cursor as? ObjectCreationExpr ?: throw Hold()
            val builderOwner = builder.type.scope.orElseThrow { Hold() }
            requireProof(stored > 0 && builder.arguments.isEmpty() && builder.typeArguments.isEmpty && builder.scope.isEmpty &&
                builder.anonymousClassBody.isEmpty && builderOwner.plain(oldType) && builder.type.nameAsString == "Builder" &&
                builder.type.annotations.isEmpty() && builder.type.typeArguments.isEmpty)
            oldNodes += builderOwner.name
            oldNodes += local.type.asClassOrInterfaceType().name
            edits += edit(file, source, builder, "new ModelDataMap.Builder()", "ModelData.builder()")
            edits += edit(file, source, local.type, oldType, nextType)

            val dataUses = method.findAll(NameExpr::class.java).filter { it.nameAsString.javaLookupKey() == dataName }
            requireProof(dataUses.isNotEmpty() && allUsesWitnessed(method, local.name, dataUses))
            for (use in dataUses) {
                val read = use.parentNode.orElse(null) as? MethodCallExpr ?: throw Hold()
                requireProof(use.nameAsString == dataName && read.scope.orElse(null) === use &&
                    read.arguments.size == 1 && read.typeArguments.isEmpty && afterLocal(read, main, position))
                val next = directReads[read.nameAsString] ?: throw Hold()
                key(read.arguments.single())
                edits += edit(file, source, read.name, read.nameAsString, next)
            }
            for ((name, sites) in seenKeys) {
                val declaration = method.findAll(VariableDeclarator::class.java)
                    .singleOrNull { it.nameAsString.javaLookupKey() == name } ?: throw Hold()
                requireProof(allUsesWitnessed(method, declaration.name, sites))
            }
        }
        val usedTypes = u.findAll(SimpleName::class.java).filter { it.identifier.javaLookupKey() == oldType }
        requireProof(usedTypes.size == oldNodes.size && usedTypes.all { a -> oldNodes.count { b -> a === b } == 1 })
        return edits.sortedBy { it.start }.also { all ->
            requireProof(all.zipWithNext().all { (a, b) -> a.end <= b.start })
        }
    }

    // A simple left-hand name in a method reference can be a TypeExpr in
    // JavaParser, not a NameExpr. An unproved spelling must still stop the edit.
    private fun allUsesWitnessed(method: MethodDeclaration, declaration: SimpleName, witnesses: List<NameExpr>): Boolean {
        val key = declaration.identifier.javaLookupKey()
        val names = method.findAll(SimpleName::class.java)
            .filter { it !== method.name && it.identifier.javaLookupKey() == key }
        return names.size == witnesses.size + 1 &&
            names.all { n -> n === declaration || witnesses.count { it.name === n } == 1 }
    }

    private fun uniquelyNamed(method: MethodDeclaration, v: VariableDeclarator): Boolean {
        val key = v.nameAsString.javaLookupKey()
        val matches = method.findAll(VariableDeclarator::class.java).filter { it.nameAsString.javaLookupKey() == key }
        return matches.singleOrNull() === v &&
            method.findAll(Parameter::class.java).none { it.nameAsString.javaLookupKey() == key }
    }

    private fun finalLocalPosition(v: VariableDeclarator, enclosing: BlockStmt): Int {
        val decl = v.parentNode.orElse(null) as? VariableDeclarationExpr ?: throw Hold()
        val statement = decl.parentNode.orElse(null) as? Statement ?: throw Hold()
        requireProof(decl.isFinal && decl.variables.singleOrNull() === v && decl.annotations.isEmpty() &&
            statement.isExpressionStmt && statement.parentNode.orElse(null) === enclosing)
        return enclosing.statements.indexOfFirst { it === statement }
    }

    private fun afterLocal(call: Node, block: BlockStmt, position: Int): Boolean {
        var current: Node? = call
        while (current != null && current.parentNode.orElse(null) !== block) {
            if (current is LambdaExpr || current is TypeDeclaration<*> || current is MethodDeclaration ||
                current is ObjectCreationExpr && current.anonymousClassBody.isPresent) return false
            current = current.parentNode.orElse(null)
        }
        return current is Statement && block.statements.indexOfFirst { it === current } > position
    }

    private fun Expression.call(name: String, count: Int): MethodCallExpr {
        val call = this as? MethodCallExpr ?: throw Hold()
        requireProof(call.nameAsString == name && call.arguments.size == count && call.typeArguments.isEmpty)
        return call
    }

    private fun Type?.plain(name: String): Boolean = this is ClassOrInterfaceType && nameAsString == name &&
        scope.isEmpty && typeArguments.isEmpty && annotations.isEmpty()

    private fun edit(file: Path, source: String, node: Node, from: String, to: String): Edit {
        val range = node.range.orElseThrow { Hold() }
        fun offset(line: Int, col: Int): Int {
            var start = 0
            repeat(line - 1) { start = source.indexOf('\n', start) + 1 }
            return start + col - 1
        }
        val start = offset(range.begin.line, range.begin.column)
        val end = offset(range.end.line, range.end.column) + 1
        requireProof(start >= 0 && end in start..source.length && source.substring(start, end) == from)
        return Edit(start, end, Change(file, range.begin.line, "Retain the closed local model data's identity-keyed reads",
            from, to, Confidence.HIGH, rule))
    }
}
