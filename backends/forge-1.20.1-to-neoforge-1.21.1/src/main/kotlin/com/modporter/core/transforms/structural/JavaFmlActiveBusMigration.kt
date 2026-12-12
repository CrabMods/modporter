package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW

/**
 * Limited Java FML call-site plan over an already selected JavaFML module.
 * Binding is to the explicit owner import or original FQN, never mod identity. Reserve the original
 * public closure and preserve all surrounding invocation arguments, owner dispatch, timing and syntax.
 */
internal object LegacyJavaFmlRegistrationMigration {
    private const val SIMPLE = "FMLJavaModLoadingContext"
    private val owners = setOf(
        "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext",
        "net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext"
    )
    private val allowedDirectConsumers = setOf("register", "addListener")
    private val deferredRegisterOwners = setOf(
        "net.minecraftforge.registries.DeferredRegister",
        "net.neoforged.neoforge.registries.DeferredRegister"
    )
    internal const val HELPER_CLASS = "LegacyJavaFmlModBus"

    data class Rewrite(val java: String, val registrations: Int, val emptyRegistrations: Int)
    private data class Span(val start: Int, val end: Int)
    private data class Edit(val span: Span, val text: String)

    private fun parse(source: String): CompilationUnit? =
        JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
            .parse(source).takeIf { it.isSuccessful }?.result?.orElse(null)

    fun plan(source: String, helperPackage: String): Rewrite? {
        if (!source.contains(SIMPLE)) return null
        // Refuse javac's pre-tokenization escapes instead of making a byte-unsafe match.
        if (source.contains("\\u") || ('\r' in source && '\r' in source.replace("\r\n", ""))) return null
        val unit = parse(source) ?: return null
        if (unit.imports.any { it.isAsterisk }) return null
        // Existing source-phase native @Mod constructor injection is the owner here.
        if (unit.findAll(ClassOrInterfaceDeclaration::class.java).any { type ->
                type.annotations.any { it.nameAsString.substringAfterLast('.') == "Mod" }
            }) return null
        val imported = unit.imports.filter { !it.isStatic && it.nameAsString in owners }
        if (imported.size > 1) return null
        val actual = unit.findAll(MethodCallExpr::class.java).filter { getBus ->
            isScopedRegistration(getBus, unit) && isExactLegacyGetter(getBus, imported.size == 1, unit)
        }
        if (actual.isEmpty()) return null

        val lexical = SourceOffsets(source)
        val edits = mutableListOf<Edit>()
        var countEmpty = 0
        val generatedNames = unit.findAll(SimpleName::class.java).map(SimpleName::asString).toMutableSet()
        val helperFqn = "$helperPackage.$HELPER_CLASS.current()"
        // A fully qualified class use elsewhere is not a declaration of its first
        // segment. Reject explicit imports, types and values that can really shadow it.
        if (mayShadowPackageRoot(unit, helperPackage.substringBefore('.'))) return null
        fun fresh(stem: String): String = generateSequence(0, Int::inc)
            .map { "modporter${stem}$it" }.first { generatedNames.add(it) }

        for (old in actual) {
            val span = lexical.span(old) ?: return null
            val oldText = source.substring(span.start, span.end)
            if (oldText.filterNot(Char::isWhitespace) != old.toString().filterNot(Char::isWhitespace) ||
                containsComment(oldText)) continue
            val consumer = old.parentNode.orElse(null) as? MethodCallExpr
            val emptyArgument = consumer?.let { emptyClassRegistration(it, unit, old) }
            if (emptyArgument == null) {
                edits.add(Edit(span, helperFqn))
                continue
            }
            val statement = consumer.parentNode.orElse(null) as? ExpressionStmt ?: return null
            val literalSpan = lexical.span(emptyArgument) ?: return null
            val statementSpan = lexical.span(statement) ?: return null
            val literal = source.substring(literalSpan.start, literalSpan.end)
            val statementText = source.substring(statementSpan.start, statementSpan.end)
            val expectedStatement = consumer.toString() + ";"
            if (literal.filterNot(Char::isWhitespace) != emptyArgument.toString().filterNot(Char::isWhitespace) ||
                statementText.filterNot(Char::isWhitespace) != expectedStatement.filterNot(Char::isWhitespace)) continue
            // Unsupported empty shapes/formatting are not rewritten as ordinary register calls that would throw.
            if (containsComment(statementText) || mayShadowPackageRoot(unit, "java")) continue
            val bus = fresh("LegacyBus")
            val argument = fresh("LegacySubscriber")
            edits.add(Edit(statementSpan,
                "{ final var $bus = $helperFqn; final var $argument = $literal; java.util.Objects.requireNonNull($bus); }"))
            countEmpty++
        }
        // This proposal is atomic for the file. Preserve every old use rather than
        // emitting a partially migrated Java FML owner across unsupported call sites.
        val allUses = unit.findAll(SimpleName::class.java).count {
            it.asString() == SIMPLE && it.findAncestor(com.github.javaparser.ast.ImportDeclaration::class.java).isEmpty
        }
        if (edits.isEmpty() || edits.size != actual.size || allUses != actual.size) return null
        var output = apply(source, edits) ?: return null

        val outUnit = parse(output) ?: return null
        val remaining = outUnit.findAll(SimpleName::class.java).any {
            it.asString() == SIMPLE && it.findAncestor(com.github.javaparser.ast.ImportDeclaration::class.java).isEmpty
        }
        if (imported.size == 1 && !remaining) {
            val ins = outUnit.imports.singleOrNull { !it.isStatic && it.nameAsString in owners } ?: return null
            val toRemove = SourceOffsets(output).span(ins) ?: return null
            val importText = output.substring(toRemove.start, toRemove.end)
            if (containsComment(importText)) return null
            output = output.removeRange(toRemove.start, toRemove.end)
        }
        return Rewrite(output, edits.size, countEmpty)
    }

    private fun isExactLegacyGetter(bus: MethodCallExpr, hasImport: Boolean, unit: CompilationUnit): Boolean {
        if (bus.nameAsString != "getModEventBus" || bus.arguments.isNotEmpty() || bus.typeArguments.isPresent) return false
        val get = bus.scope.orElse(null) as? MethodCallExpr ?: return false
        if (get.nameAsString != "get" || get.arguments.isNotEmpty() || get.typeArguments.isPresent) return false
        val owner = get.scope.orElse(null) ?: return false
        if (owner is NameExpr && owner.nameAsString == SIMPLE) {
            if (!hasImport) return false
            return unit.findAll(SimpleName::class.java).filter { it.asString() == SIMPLE }.all {
                it.parentNode.orElse(null) is NameExpr ||
                    it.findAncestor(com.github.javaparser.ast.ImportDeclaration::class.java).isPresent
            }
        }
        // Do not accept a value named "net" on a qualified owner.
        if (owner.toString() !in owners) return false
        return unit.findAll(SimpleName::class.java).filter { it.asString() == "net" }.all {
            it.parentNode.orElse(null) is NameExpr ||
                it.findAncestor(com.github.javaparser.ast.ImportDeclaration::class.java).isPresent
        }
    }

    private fun isScopedRegistration(bus: MethodCallExpr, unit: CompilationUnit): Boolean {
        val call = bus.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.nameAsString !in allowedDirectConsumers ||
            bus.findAncestor(CallableDeclaration::class.java).isEmpty) return false
        if (call.scope.orElse(null) === bus) {
            return call.arguments.isNotEmpty() && !call.typeArguments.isPresent
        }
        if (call.nameAsString != "register" || call.arguments.size != 1 ||
            call.arguments.single() !== bus || call.typeArguments.isPresent) return false
        val receiver = call.scope.orElse(null) as? NameExpr ?: return false
        val spelling = receiver.nameAsString
        val caller = call.findAncestor(CallableDeclaration::class.java).orElse(null) ?: return false
        // This narrow field form is only needed in direct static owner methods.
        // Local/anonymous definitions, implicit instance fields and parameter/local
        // shadows don't get transitively guessed.
        if (caller !is com.github.javaparser.ast.body.MethodDeclaration || !caller.isStatic ||
            caller.parameters.any { it.nameAsString == spelling } ||
            caller.typeParameters.any { it.nameAsString == spelling } ||
            caller.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == spelling } ||
            caller.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == spelling } ||
            call.findAncestor(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }.isPresent ||
            unit.imports.any { it.isStatic && it.name.identifier == spelling }) return false
        var scope = caller.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        while (true) {
            if (scope.isInterface || scope.extendedTypes.isNotEmpty() || scope.implementedTypes.isNotEmpty()) return false
            val fields = scope.members.filterIsInstance<com.github.javaparser.ast.body.FieldDeclaration>()
                .filter { field -> field.variables.any { it.nameAsString == spelling } }
            if (fields.isNotEmpty()) {
                val field = fields.singleOrNull() ?: return false
                if (!field.isStatic || !field.isFinal) return false
                val declared = field.variables.singleOrNull { it.nameAsString == spelling } ?: return false
                val type = declared.type as? ClassOrInterfaceType ?: return false
                // Only the stock imported type, with no mod-local type/type-parameter owners.
                return if (type.nameWithScope in deferredRegisterOwners) {
                    !mayShadowPackageRoot(unit, "net")
                } else {
                    type.nameAsString == "DeferredRegister" && type.scope.isEmpty &&
                        unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString in deferredRegisterOwners } == 1 &&
                        unit.findAll(TypeDeclaration::class.java).none { it.nameAsString == "DeferredRegister" } &&
                        unit.findAll(TypeParameter::class.java).none { it.nameAsString == "DeferredRegister" }
                }
            }
            // Java lexical member lookup traverses enclosing classes, not their
            // siblings' bodies, so Resources.Keys.X cannot shadow Registry.X here.
            scope = scope.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        }
    }

    private fun emptyClassRegistration(
        call: MethodCallExpr, unit: CompilationUnit, ownerBus: MethodCallExpr
    ): ClassExpr? {
        if (call.nameAsString != "register" || call.scope.orElse(null) !== ownerBus ||
            call.arguments.size != 1 || call.typeArguments.isPresent) return null
        val statement = call.parentNode.orElse(null) as? ExpressionStmt ?: return null
        if (statement.expression !== call) return null
        val literal = call.arguments.single() as? ClassExpr ?: return null
        val type = literal.type as? ClassOrInterfaceType ?: return null
        if (type.scope.isPresent || type.typeArguments.isPresent || type.annotations.isNotEmpty()) return null
        val shortName = type.nameAsString
        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        val declaration = unit.findAll(TypeDeclaration::class.java)
            .filter { it.nameAsString == shortName }.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        if (declaration.parentNode.orElse(null) !== enclosing || declaration.isInterface || !declaration.isStatic ||
            declaration.annotations.isNotEmpty() || declaration.typeParameters.isNotEmpty() ||
            declaration.extendedTypes.isNotEmpty() || declaration.implementedTypes.isNotEmpty() ||
            declaration.permittedTypes.isNotEmpty() || declaration.members.isNotEmpty()) return null
        if (unit.findAll(TypeParameter::class.java).any { it.nameAsString == shortName } ||
            call.findAncestor(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent }.isPresent) return null
        return literal
    }

    private fun mayShadowPackageRoot(unit: CompilationUnit, name: String): Boolean {
        if (unit.imports.any { it.name.identifier == name }) return true
        return unit.findAll(SimpleName::class.java).filter { it.asString() == name }.any {
            when (val parent = it.parentNode.orElse(null)) {
                is ClassOrInterfaceType,
                is NameExpr,
                is com.github.javaparser.ast.expr.FieldAccessExpr,
                is com.github.javaparser.ast.expr.MethodCallExpr -> false
                is com.github.javaparser.ast.expr.Name -> false
                else -> parent != null
            }
        }
    }

    private fun containsComment(s: String) = "//" in s || "/*" in s

    private fun apply(source: String, edits: List<Edit>): String? {
        var end = source.length
        val output = StringBuilder(source)
        for ((span, text) in edits.sortedByDescending { it.span.start }) {
            if (span.end > end) return null
            end = span.start
            output.replace(span.start, span.end, text)
        }
        return output.toString()
    }

    private class SourceOffsets(private val text: String) {
        private val lines = listOf(0) + text.indices.filter { text[it] == '\n' }.map { it + 1 }
        private fun offset(p: Position): Int? = lines.getOrNull(p.line - 1)?.let { it + p.column - 1 }
        fun span(node: Node): Span? {
            val range = node.range.orElse(null) ?: return null
            val start = offset(range.begin) ?: return null
            val end = (offset(range.end) ?: return null) + 1
            return if (start in 0 until end && end <= text.length) Span(start, end) else null
        }
    }
}

/**
 * Project-transaction owner for removed direct JavaFML bus lookup in known
 * synchronous registration code. No task, event, listener or loader metadata
 * is created here; the source helper reads only the already active Java FML.
 */
internal object JavaFmlActiveBusMigration {
    private const val RULE = "struct-legacy-javafml-active-bus"
    private const val HELPER = "LegacyJavaFmlModBus"
    private const val PRIVATE_PACKAGE_PREFIX = "com.modporter.generated"
    private val JAVA_KEYWORDS = setOf(
        "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
        "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
        "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
        "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
        "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null", "var", "yield",
        "record", "sealed", "permits", "open", "module", "requires", "exports", "opens", "to", "uses", "provides",
        "with", "transitive", "when"
    )

    fun planAndApply(
        module: Path,
        candidateSources: Map<Path, String>,
        dryRun: Boolean,
        analysisSources: Map<Path, String> = candidateSources
    ): List<Change> {
        if (candidateSources.none { (_, text) -> "FMLJavaModLoadingContext" in text }) return emptyList()
        val id = JavaFmlOwnedModDescriptor.read(module) ?: return emptyList()
        if (!id.matches(Regex("[a-z][a-z0-9_]{1,63}"))) return emptyList()
        // The reserved generated package is scoped to the source module, not an
        // admission rule or a stored mod-id/event-bus selector.
        val segment = if (id in JAVA_KEYWORDS) "mod_$id" else id
        val adapterPackage = "$PRIVATE_PACKAGE_PREFIX.$segment.compat"
        val root = module.resolve("src/main/java")
        if (!candidateSources.keys.all { JavaFmlOwnedModDescriptor.ordinaryOwnedFile(module, it) }) return emptyList()
        val ownershipProof = JavaFmlSynchronousEntryOwnersProof.verify(
            analysisSources.mapKeys { it.key.toString() },
            id,
            allowLegacyConstructor = dryRun
        ) ?: return emptyList()
        if (ownershipProof.held.isNotEmpty() || ownershipProof.admitted.isEmpty()) return emptyList()

        val helperFile = root.resolve(adapterPackage.replace('.', '/')).resolve("$HELPER.java")
        val helperText = adapterSource(adapterPackage)
        if (!safeGeneratedParent(module, helperFile)) return emptyList()
        if (candidateSources.any { (file, text) ->
                file != helperFile && text.contains("package $adapterPackage;") && text.contains("class $HELPER")
            }) return emptyList()
        val existingHelper = Files.exists(helperFile, NOFOLLOW_LINKS)
        if (existingHelper && (!JavaFmlOwnedModDescriptor.ordinaryOwnedFile(module, helperFile) ||
                Files.readString(helperFile) != helperText)) return emptyList()

        // Preflight every participant before touching any file. Unknown lexical
        // shape or site count cannot create a partly rewritten module.
        val staged = linkedMapOf<Path, LegacyJavaFmlRegistrationMigration.Rewrite>()
        for ((file, original) in candidateSources) {
            val wanted = ownershipProof.admitted[file.toString()] ?: continue
            if (!file.toAbsolutePath().normalize().startsWith(root.toAbsolutePath().normalize())) return emptyList()
            val result = LegacyJavaFmlRegistrationMigration.plan(original, adapterPackage) ?: return emptyList()
            if (result.registrations != wanted) return emptyList()
            staged[file] = result
        }
        if (staged.size != ownershipProof.admitted.size) return emptyList()
        // Any new phase providing a different source preimage must itself own that
        // preimage (analysis only). Non-live bytes are never installed here.
        if (!dryRun && analysisSources != candidateSources) return emptyList()
        if (!dryRun) {
            if (staged.any { (file, _) -> Files.readString(file) != candidateSources[file] }) return emptyList()
            if (!existingHelper) {
                Files.createDirectories(helperFile.parent)
                // Never overwrite a user file or stale generated contract.
                Files.writeString(helperFile, helperText, CREATE_NEW)
            }
            staged.forEach { (file, replacement) -> Files.writeString(file, replacement.java) }
        }
        val changes = staged.map { (source, rewrite) ->
            Change(
                file = source,
                line = 0,
                description = "Keep the active Java FML registration bus without retaining its removed context API",
                before = "${rewrite.registrations} legacy Java FML bus lookups",
                after = "${rewrite.registrations} active Java FML lookups; ${rewrite.emptyRegistrations} legacy empty subscriber no-ops",
                confidence = Confidence.HIGH,
                ruleId = RULE
            )
        }.toMutableList()
        if (!existingHelper) changes += Change(
            file = helperFile, line = 1,
            description = "Generate read-only current JavaFML container bus adapter",
            before = "(missing)",
            after = "$adapterPackage.$HELPER",
            confidence = Confidence.HIGH,
            ruleId = "$RULE-adapter"
        )
        return changes
    }

    private fun safeGeneratedParent(module: Path, helperFile: Path): Boolean {
        val root = module.toAbsolutePath().normalize()
        val dest = helperFile.toAbsolutePath().normalize()
        if (!dest.startsWith(root)) return false
        val canonical = root.toRealPath()
        var parent = dest.parent
        while (!Files.exists(parent, NOFOLLOW_LINKS)) {
            parent = parent.parent ?: return false
        }
        return Files.isDirectory(parent, NOFOLLOW_LINKS) &&
            parent.toRealPath() == canonical.resolve(root.relativize(parent))
    }

    private fun adapterSource(pkg: String): String = """
        package $pkg;

        import java.util.Objects;
        import net.neoforged.bus.api.IEventBus;
        import net.neoforged.fml.ModContainer;
        import net.neoforged.fml.ModLoadingContext;
        import net.neoforged.fml.javafmlmod.FMLModContainer;

        /** Source compatibility for an already-active JavaFML registration call. */
        public final class $HELPER {
            private $HELPER() {}

            public static IEventBus current() {
                ModLoadingContext context = ModLoadingContext.get();
                // The built-in loader reserves minecraft for its own container.
                // Avoid its fallback lookup when no Java scope is active.
                if ("minecraft".equals(context.getActiveNamespace())) {
                    throw new NullPointerException("No active Java mod loading context");
                }
                ModContainer active = context.getActiveContainer();
                if (!(active instanceof FMLModContainer javaMod)) {
                    throw new IllegalStateException("The active mod loading context is not Java FML");
                }
                return Objects.requireNonNull(javaMod.getEventBus(), "Active Java mod has no event bus");
            }
        }
    """.trimIndent() + "\n"
}
