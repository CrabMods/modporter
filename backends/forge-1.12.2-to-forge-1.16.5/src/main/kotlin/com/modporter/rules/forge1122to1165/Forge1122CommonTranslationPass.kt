package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier.Keyword
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.ReportNote
import com.modporter.rules.forge1122to1165.CommonTranslationAbi.Companion.SOURCE
import com.modporter.rules.forge1122to1165.CommonTranslationAbi.Companion.TARGET
import com.modporter.rules.forge1122to1165.Forge1122NativePlayerPositionAlias.Rename
import java.nio.file.Path

/** Whole forwarding classes only. Never replace a common lookup with the client-only I18n API. */
internal class Forge1122CommonTranslationPass(
    private val mode: String,
    private val abi: CommonTranslationAbi = CommonTranslationAbi(),
    private val sources: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
    private val successors: String? = System.getenv(CommonTranslationDependency.ENV),
) : Forge1122ProjectResourcesPass() {
    override val name = "Forge 1.12.2 common translation forwarders"
    override val order = 108
    override val scopes = listOf(Scope(RULE, "src/main/java", ::prepare))

    private fun prepare(module: Path): Plan {
        require(mode == MODE) { "Set $ENV to $MODE for the stock common language profile" }
        require(System.getenv(PinnedSourceBinaryAbi.ENV) == null) { "Binary translation owners need separate attribution" }
        val root = module.toRealPath().resolve("src/main/java")
        val old = abi.verify()
        val dependency = if (sources != null || successors != null)
            CommonTranslationDependency(sources, successors, module) else null
        fun guard() {
            require(abi.verify() == old)
            dependency?.verify()
        }
        val batch = inspectRoot(root, old, ::guard)
        if (dependency != null) {
            val producer = inspectRoot(dependency.legacyRoot, old, ::guard, consumer = root)
            val sites = dependency.bind(old, producer, batch)
            return Plan.observedSources(batch, ReportNote("Common translation consumer",
                "$sites direct call(s) attributed to the external source and exact projected successor. " +
                    "No caller edit. This checks linkage inputs, not a Forge build or pack load."))
        }
        return Plan.sources(batch, ReportNote("Common translation forwarders",
            "Stock 1.16.5 MCP 20210309 client/server API only. Preserves key lookup and formatting for equal " +
                "dictionary values. Pack order, key renames, customized maps and Forge SDK linkage are separate."))
    }

    private fun inspectRoot(root: Path, old: Path, guard: () -> Unit, consumer: Path? = null): NativeSubscriptionCohort {
        val batch = NativeSubscriptionCohort(root, guard)
        fun config() = ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8)
        val parser = JavaParser(config().setPreprocessUnicodeEscapes(true).setSymbolResolver(JavaSymbolSolver(
            CombinedTypeSolver(JarTypeSolver(old), JavaParserTypeSolver(root, config()), JdkClassFileTypeSolver()))))
        val syntax = JavaParser(config())
        val protected = mutableMapOf(
            SOURCE.substringBeforeLast('.') to setOf("I18n"),
            TARGET.substringBeforeLast('.') to setOf("LanguageMap"),
            "java.lang" to setOf("String", "Object", "SuppressWarnings"),
            "java.util" to setOf("IllegalFormatException"),
        )
        for (path in batch.paths) {
            val bytes = batch.read(path)
            val before = bytes.decodeToString(throwOnInvalidSequence = true)
            val escaped = Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(before)
            require(before.none(Character::isIdentifierIgnorable)) { "Ignorable identifier character in $path" }
            if (!escaped && "I18n" !in before && "translation" !in before) continue
            val parsed = parser.parse(before)
            require(parsed.isSuccessful) { "Cannot establish translation ownership: $path" }
            val unit = parsed.result.orElseThrow()
            val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
            if (unit.imports.none { it.nameAsString == SOURCE || it.nameAsString.startsWith("$SOURCE.") ||
                    it.isAsterisk && it.nameAsString == SOURCE.substringBeforeLast('.') } &&
                !unit.toString().contains(SOURCE) && pkg != SOURCE.substringBeforeLast('.')) continue
            require(!escaped && pkg.isNotEmpty() && path.parent == root.resolve(pkg.replace('.', '/'))) {
                "Noncanonical translation source: $path"
            }
            protected[pkg] = protected[pkg].orEmpty() + RESERVED
            val edits = inspect(unit, path, before)
            val after = EntityPositionTokenEdits.apply(before, emptyList(), edits)
            require(syntax.parse(after).isSuccessful) { "Invalid migrated language source: $path" }
            batch.stage(path, bytes, after, edits.map { edit ->
                Change(path, edit.span.begin.line, "Use the common language map and preserve the legacy formatter",
                    edit.old, edit.target, Confidence.HIGH, RULE)
            })
        }
        Forge1122NativeOwnerSourceGuard.check(root, protected)
        // A consumer can add a top-level type in the producer's package, in an
        // unrelated directory. For example a package peer named java makes the
        // generated java.util.IllegalFormatException refer to the wrong type.
        if (consumer != null) Forge1122NativeOwnerSourceGuard.check(consumer, protected)
        return batch
    }

    private fun inspect(unit: CompilationUnit, path: Path, source: String): List<Rename> {
        val newline = when {
            "\r\n" in source -> "\r\n"
            '\r' in source -> "\r"
            else -> "\n"
        }
        val lines = source.lines()
        val imp = unit.imports.singleOrNull()
        require(imp != null && !imp.isStatic && !imp.isAsterisk && imp.nameAsString == SOURCE) {
            "Expected the sole explicit common I18n import: $path"
        }
        val type = unit.types.singleOrNull()?.takeIf { it.isClassOrInterfaceDeclaration }?.asClassOrInterfaceDeclaration()
        require(type != null && !type.isInterface && type.extendedTypes.isEmpty() && type.implementedTypes.isEmpty() &&
            type.typeParameters.isEmpty() && type.nameAsString + ".java" == path.fileName.toString() &&
            type.members.isNotEmpty() && type.members.all { it is MethodDeclaration } &&
            type.annotations.all { it.tokenRange.orElseThrow().toString() == "@SuppressWarnings(\"deprecation\")" }) {
            "Expected a closed translation forwarding class: $path"
        }
        val edits = mutableListOf(Rename(imp.name.range.orElseThrow(), SOURCE, TARGET))
        for (method in type.methods) {
            require(method.modifiers.map { it.keyword }.toSet() == setOf(Keyword.PUBLIC, Keyword.STATIC) &&
                method.typeParameters.isEmpty() && method.annotations.isEmpty() && method.thrownExceptions.isEmpty() &&
                method.typeAsString == "String" && method.type.resolve().describe() == "java.lang.String" &&
                !method.receiverParameter.isPresent) { "Non-forwarding translation method: $path" }
            val statement = method.body.orElseThrow().statements.singleOrNull() as? ReturnStmt
            val call = statement?.expression?.orElse(null) as? MethodCallExpr
            require(call != null && (call.scope.orElse(null) as? NameExpr)?.nameAsString == "I18n" &&
                !call.typeArguments.isPresent && call.nameAsString in METHODS) { "Unsupported common I18n use: $path" }
            val formatted = call.nameAsString == "translateToLocalFormatted"
            val params = method.parameters
            require(params.size == (if (formatted) 2 else 1) && call.arguments.size == params.size &&
                params.map { it.nameAsString }.distinct().size == params.size &&
                params.withIndex().all { (i, p) ->
                    val expected = if (i == 0) "String" else "Object"
                    p.nameAsString !in RESERVED && p.annotations.isEmpty() && p.varArgsAnnotations.isEmpty() &&
                        p.typeAsString == expected && p.type.resolve().describe() == "java.lang.$expected" &&
                        p.isVarArgs == (i == 1) && (call.arguments[i] as? NameExpr)?.nameAsString == p.nameAsString
                }) { "Translation arguments are not forwarded unmodified: $path" }
            val binding = call.resolve()
            require(binding.declaringType().qualifiedName == SOURCE && binding.isStatic &&
                binding.toDescriptor() == METHODS.getValue(call.nameAsString)) { "Unproved I18n owner or overload: $path" }
            val token = statement.tokenRange.orElseThrow().toString()
            require("//" !in token && "/*" !in token) { "Translation return has embedded comments: $path" }
            val span = statement.range.orElseThrow()
            val indent = lines[span.begin.line - 1].takeWhile { it == ' ' || it == '\t' }
            val pad = if ('\t' in indent) "\t" else "    "
            val start = if (span.begin.column == indent.length + 1) indent else indent + pad
            val replacement = body(params[0].nameAsString, params.getOrNull(1)?.nameAsString, pad)
            edits += Rename(span, token, replacement.joinToString(newline + start))
        }
        return edits
    }

    private fun body(key: String, args: String?, pad: String) = buildList {
        val lookup = "$key == null ? null : language.func_230503_a_($key)"
        add("final LanguageMap language = LanguageMap.getInstance();")
        add("synchronized (language) {")
        if (args == null) {
            add(pad + "return $lookup;")
        } else {
            // Lookup happens outside the format handler. Preserve null Object[], the
            // default FORMAT locale and caller argument identity, order and exceptions.
            add(pad + "final String template = $lookup;")
            add(pad + "try {")
            add(pad + pad + "return String.format(template, $args);")
            add(pad + "} catch (java.util.IllegalFormatException failure) {")
            add(pad + pad + "return \"Format error: \" + template;")
            add(pad + "}")
        }
        add("}")
    }

    companion object {
        const val ENV = "MODPORTER_FORGE1122_COMMON_TRANSLATION"
        const val MODE = "stock-mcp-20210309"
        const val RULE = "forge1122-1165.common-translation-forwarders"
        private val RESERVED = setOf("String", "Object", "I18n", "LanguageMap", "java", "SuppressWarnings",
            "language", "template", "failure")
        private val METHODS = mapOf(
            "translateToLocal" to "(Ljava/lang/String;)Ljava/lang/String;",
            "translateToLocalFormatted" to "(Ljava/lang/String;[Ljava/lang/Object;)Ljava/lang/String;",
        )
    }
}
