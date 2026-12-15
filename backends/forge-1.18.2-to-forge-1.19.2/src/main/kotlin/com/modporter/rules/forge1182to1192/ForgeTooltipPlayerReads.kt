package com.modporter.rules.forge1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.ast.expr.UnaryExpr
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

/** The old and target stock tooltip getters both return the stored, nullable Player.
 * A subscribed parameter or a subclass is not proof of the stock virtual receiver. */
internal class ForgeTooltipPlayerReads private constructor(private val output: ForwardOutput) : Pass {
    companion object {
        fun select(context: MigrationContext, output: ForwardOutput, claimed: Boolean): ForgeTooltipPlayerReads? {
            if (claimed || !context.allowExperimental || context.route.id != "forge-1.18.2-to-forge-1.19.2" ||
                "forge1182-forge1192" !in context.route.rulePacks || context.source.platform != "forge@1.18.2" ||
                context.target.platform != "forge@1.19.2") return null
            return ForgeTooltipPlayerReads(output)
        }
    }

    override val name = "Forge stock tooltip player reads"
    override val order = 15
    private val rule = "forge-stock-tooltip-player-read"
    override val registeredRuleIds = setOf(rule)
    private val tooltip = "net.minecraftforge.event.entity.player.ItemTooltipEvent"
    private val factory = "net.minecraftforge.event.ForgeEventFactory"
    private val eventName = "ItemTooltipEvent"
    private val factoryName = "ForgeEventFactory"
    private val stock = setOf(tooltip, factory, "net.minecraftforge.event.entity.player.PlayerEvent",
        "net.minecraftforge.event.entity.living.LivingEvent", "net.minecraftforge.event.entity.EntityEvent")

    private enum class Proof { OTHER, UNKNOWN, EXACT }
    private data class Edit(val offset: Int, val change: Change)
    private data class ImportProof(val event: Boolean, val factory: Boolean)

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
        fun hold(file: Path) {
            skipped += "${project.relativize(file)}: unproved stock nullable tooltip receiver; player read left unchanged"
        }
        Files.walk(main).use { paths ->
            for (file in paths.sorted().toList()) {
                if (!file.fileName.toString().endsWith(".java") || !Files.isRegularFile(file, NOFOLLOW_LINKS)) continue
                val text = Files.readString(file)
                if ("getPlayer" !in text || tooltip !in text && factory !in text) continue
                val parsed = parser.parse(text)
                if (!parsed.isSuccessful || Regex("\\r(?!\\n)").containsMatchIn(text)) {
                    hold(file)
                    continue
                }
                val unit = parsed.result.orElseThrow()
                if (unit.imports.none { it.nameAsString == tooltip || it.nameAsString == factory }) continue
                val imports = importProof(unit)
                if (imports == null) {
                    hold(file)
                    continue
                }
                val members = unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier.javaLookupKey() == "getPlayer" }
                if (members.any { refersToTooltipGetter(it, unit, imports) }) {
                    hold(file)
                    continue
                }
                val calls = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString.javaLookupKey() == "getPlayer" }
                    .mapNotNull { call -> call.scope.orElse(null)?.let { call to receiver(it, call, unit, imports) } }
                    .filter { it.second != Proof.OTHER }
                if (calls.isEmpty()) continue
                val projectOwners = owners
                if (projectOwners == null || stock.any { sourceOwnsQualifiedType(projectOwners, it) } ||
                    calls.any { (call, proof) ->
                        proof != Proof.EXACT || hasUnprovedInheritedQualifier(call) || call.nameAsString != "getPlayer" ||
                            call.arguments.isNotEmpty() || call.typeArguments.isPresent
                    } || !ForgeJavaLexicalLayout.stableEscapeLayout(text, unit)) {
                    hold(file)
                    continue
                }
                val edits = calls.mapNotNull { (call, _) ->
                    val r = call.name.range.orElse(null) ?: return@mapNotNull null
                    var line = 0
                    repeat(r.begin.line - 1) { line = text.indexOf('\n', line) + 1 }
                    val at = line + r.begin.column - 1
                    if (r.end.line != r.begin.line || r.end.column - r.begin.column != "getPlayer".lastIndex ||
                        !text.startsWith("getPlayer", at)) return@mapNotNull null
                    Edit(at, Change(file, r.begin.line, "Read the same nullable player from the stock tooltip event",
                        "getPlayer", "getEntity", Confidence.HIGH, rule))
                }
                if (edits.size != calls.size || edits.map { it.offset }.toSet().size != edits.size) {
                    hold(file)
                    continue
                }
                if (apply) {
                    val out = StringBuilder(text)
                    for (edit in edits.sortedByDescending { it.offset })
                        out.replace(edit.offset, edit.offset + edit.change.before.length, edit.change.after)
                    output.writeString(file, out.toString())
                }
                changes += edits.sortedBy { it.offset }.map { it.change }
            }
        }
        return PassResult(name, changes, skipped = skipped, acceptedMatches = changes.map { it.ruleId })
    }

    private fun owners(project: Path, src: Path, main: Path): Set<String>? {
        if (Files.exists(project.resolve("src/main/resources/META-INF/coremods.json"), NOFOLLOW_LINKS)) return null
        val generated = src.resolve("generated/java")
        val unknown = try {
            Files.walk(src).use { paths ->
                paths.anyMatch { file ->
                    if (listOf("main/resources", "generated/resources", "test").any { file.startsWith(src.resolve(it)) })
                        return@anyMatch false
                    Files.isSymbolicLink(file) || when (file.fileName.toString().substringAfterLast('.', "")) {
                        "java" -> !file.startsWith(main) && !file.startsWith(generated)
                        "kt", "kts", "scala", "groovy", "class" -> true
                        else -> false
                    }
                }
            }
        } catch (_: Exception) {
            return null
        }
        if (unknown) return null
        for (file in listOf("settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts").map(project::resolve)) {
            if (Files.isSymbolicLink(file)) return null
            if (!Files.exists(file, NOFOLLOW_LINKS)) continue
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS) || Files.size(file) > 262_144 ||
                hasUnknownBuildLayout(Files.readString(file))) return null
        }
        var transformsStock = false
        val names = sourceOwnersWithCallbackUses(project, main, null, mutableSetOf()) { unit ->
            if (unit.findAll(AnnotationExpr::class.java).any { annotation ->
                    annotation.name.identifier == "Mixin" && stock.any { fqn ->
                        fqn.substringAfterLast('.') in annotation.toString()
                    }
                }) transformsStock = true
        } ?: return null
        return if (transformsStock) null else names.mapTo(mutableSetOf()) { it.javaLookupKey() }
    }

    private fun hasUnknownBuildLayout(text: String): Boolean {
        val runInputs = Regex("""source[ \t]+sourceSets[ \t]*\.[ \t]*main[ \t]*;?""")
        val generatedResources = Regex("""sourceSets[ \t]*\.[ \t]*main[ \t]*\.[ \t]*resources[ \t]*\{[ \t]*srcDir[ \t]+(['"])src/generated/resources/?\1[ \t]*}[ \t]*;?""")
        val layout = Regex("""\b(?:include|includeBuild|sourceSets|sourceDirectorySet|setSrcDirs|srcDirs|srcDir)\b|\bapply[ \t]+from[ \t]*:""")
        return text.lineSequence().map { it.trim() }.any { line ->
            !line.startsWith("//") && layout.containsMatchIn(line) &&
                !runInputs.matches(line) && !generatedResources.matches(line)
        }
    }

    private fun importProof(unit: CompilationUnit): ImportProof? {
        if (unit.imports.any { it.isAsterisk || it.isStatic }) return null
        fun exact(fqn: String) = unit.imports.singleOrNull {
            it.name.identifier.javaLookupKey() == fqn.substringAfterLast('.')
        }?.nameAsString == fqn
        val names = setOf(eventName, factoryName)
        if (unit.findAll(TypeDeclaration::class.java).any { it.nameAsString.javaLookupKey() in names } ||
            unit.findAll(TypeParameter::class.java).any { it.nameAsString.javaLookupKey() in names } ||
            unit.findAll(VariableDeclarator::class.java).any { it.nameAsString.javaLookupKey() in names } ||
            unit.findAll(Parameter::class.java).any { it.nameAsString.javaLookupKey() in names }) return null
        return ImportProof(exact(tooltip), exact(factory))
    }

    private fun plainEvent(t: Type): Boolean = t is ClassOrInterfaceType &&
        t.nameAsString == eventName && t.scope.isEmpty && t.typeArguments.isEmpty && t.annotations.isEmpty()

    private fun Expression.inner(): Expression = if (this is EnclosedExpr) inner.inner() else this

    private fun producer(expr: Expression, imports: ImportProof): Proof = when (val x = expr.inner()) {
        is ObjectCreationExpr -> if (!imports.event || !plainEvent(x.type)) Proof.OTHER
            else if (x.scope.isEmpty && x.anonymousClassBody.isEmpty && x.typeArguments.isEmpty && x.arguments.size == 4)
                Proof.EXACT else Proof.UNKNOWN
        is MethodCallExpr -> if (!imports.factory || x.nameAsString != "onItemTooltip" ||
                (x.scope.orElse(null) as? NameExpr)?.nameAsString != factoryName) Proof.OTHER
            else if (x.typeArguments.isEmpty && x.arguments.size == 4) Proof.EXACT else Proof.UNKNOWN
        else -> Proof.OTHER
    }

    private fun refersToTooltipGetter(reference: MethodReferenceExpr, unit: CompilationUnit, imports: ImportProof): Boolean {
        val scope = reference.scope.inner()
        // The parser represents a bare name before :: as a TypeExpr even when Java binds it to a local.
        val type = (scope as? TypeExpr)?.type as? ClassOrInterfaceType
            ?: return receiver(scope, reference, unit, imports) != Proof.OTHER
        if (type.nameWithScope.javaLookupKey() == tooltip ||
            type.scope.isEmpty && imports.event && type.nameAsString.javaLookupKey() == eventName) return true
        return type.scope.isEmpty && type.typeArguments.isEmpty && type.annotations.isEmpty() &&
            namedReceiver(type.nameAsString, reference, unit, imports) != Proof.OTHER
    }

    private fun receiver(expr: Expression, call: Node, unit: CompilationUnit, imports: ImportProof): Proof {
        val root = producer(expr, imports)
        if (root != Proof.OTHER) return root
        val variable = expr.inner() as? NameExpr ?: return Proof.OTHER
        return namedReceiver(variable.nameAsString, call, unit, imports)
    }

    private fun namedReceiver(rawName: String, call: Node, unit: CompilationUnit, imports: ImportProof): Proof {
        val name = rawName.javaLookupKey()
        val enclosing = generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }
            .firstOrNull { it is CallableDeclaration<*> } ?: unit
        val notOther = imports.event && enclosing.findAll(Parameter::class.java).any { declaration ->
            declaration.nameAsString.javaLookupKey() == name && plainEvent(declaration.type)
        }
        val matching = enclosing.findAll(VariableDeclarator::class.java).filter { it.nameAsString.javaLookupKey() == name }
        val field = imports.event && unit.findAll(FieldDeclaration::class.java).any { f ->
            f.variables.any { it.nameAsString.javaLookupKey() == name && plainEvent(it.type) }
        }
        val suspicious = notOther || field || matching.any { imports.event && plainEvent(it.type) ||
            it.initializer.map { init -> producer(init, imports) != Proof.OTHER }.orElse(false) }
        if (!suspicious) return Proof.OTHER
        // Keep the first proof in one lexical block. No nested callable, field,
        // alias, re-assignment or competing declaration can supply the receiver.
        val use = call.findAncestor(Statement::class.java).orElse(null) ?: return Proof.UNKNOWN
        val block = use.parentNode.orElse(null) as? BlockStmt ?: return Proof.UNKNOWN
        if (!(use.isReturnStmt || use.isExpressionStmt) || suspiciousNested(call, use)) return Proof.UNKNOWN
        val useIndex = block.statements.indexOfFirst { it === use }
        if (useIndex < 0) return Proof.UNKNOWN
        val candidates = block.statements.take(useIndex).mapNotNull { statement ->
            if (!statement.isExpressionStmt) null
            else statement.asExpressionStmt().expression.takeIf { it.isVariableDeclarationExpr }?.asVariableDeclarationExpr()
        }.flatMap { it.variables }.filter { it.nameAsString == rawName }
        val declaration = candidates.singleOrNull() ?: return Proof.UNKNOWN
        if (rawName != name || matching.count { it === declaration } != 1 || matching.size != 1 || notOther ||
            !((imports.event && plainEvent(declaration.type)) || declaration.type.isVarType)) return Proof.UNKNOWN
        val a = block.findAll(AssignExpr::class.java).any { e -> (e.target.inner() as? NameExpr)?.nameAsString?.javaLookupKey() == name }
        val u = block.findAll(UnaryExpr::class.java).any { e ->
            e.operator in setOf(UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.PREFIX_INCREMENT,
                UnaryExpr.Operator.POSTFIX_DECREMENT, UnaryExpr.Operator.PREFIX_DECREMENT) &&
                (e.expression.inner() as? NameExpr)?.nameAsString?.javaLookupKey() == name
        }
        if (a || u) return Proof.UNKNOWN
        val init = declaration.initializer.orElse(null) ?: return Proof.UNKNOWN
        return if (producer(init, imports) == Proof.EXACT) Proof.EXACT else Proof.UNKNOWN
    }

    private fun suspiciousNested(call: Node, statement: Statement): Boolean {
        var current = call.parentNode.orElse(null)
        while (current != null && current !== statement) {
            if (current is LambdaExpr || current is TypeDeclaration<*> ||
                current is ObjectCreationExpr && current.anonymousClassBody.isPresent) return true
            current = current.parentNode.orElse(null)
        }
        return current == null
    }
}
