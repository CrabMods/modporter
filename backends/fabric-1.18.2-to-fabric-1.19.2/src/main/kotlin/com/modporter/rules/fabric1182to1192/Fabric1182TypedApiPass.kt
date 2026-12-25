package com.modporter.rules.fabric1182to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * Type-safe JavaParser AST migration pass for Yarn Fabric 1.18.2 -> Fabric 1.19.2.
 * Every rule operates on parsed AST + JLS-resolved types/imports and respects
 * lexical shadowing, comments, and string literals. Unproven inheritance/type-test
 * shapes on merged Text subclasses emit explicit refusals.
 */
internal class Fabric1182TypedApiPass(
    private val sdk: Fabric1182SdkContext,
) : Pass {
    override val name = "Fabric 1.18.2 -> 1.19.2 Typed Java API"
    override val order = 20

    override val registeredRuleIds = setOf(
        "fabric.1182.text-component-factory",
        "fabric.1182.text-component-type",
        "fabric.1182.text-empty",
    )

    companion object {
        private val TEXT_CTOR_FACTORIES = mapOf(
            "net.minecraft.text.LiteralText" to "literal",
            "net.minecraft.text.TranslatableText" to "translatable",
            "net.minecraft.text.KeybindText" to "keybind",
            "net.minecraft.text.SelectorText" to "selector",
            "net.minecraft.text.ScoreText" to "score",
        )

        private val TEXT_SUBCLASSES_TO_MUTABLE = mapOf(
            "net.minecraft.text.LiteralText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.TranslatableText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.KeybindText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.SelectorText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.ScoreText" to "net.minecraft.text.MutableText",
            "net.minecraft.text.BaseText" to "net.minecraft.text.MutableText",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric1182ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.18.2" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = Fabric1182ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val accepted = mutableListOf<String>()

        if (info.mappingMode != Fabric1182ProjectLayout.MappingMode.YARN) {
            return PassResult(name, changes, refusals = refusals, registeredRuleIds = registeredRuleIds)
        }

        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        val sourceSolver = sdk.createSourceSolver(info)
        val hasSymbolSolver = sourceSolver != null
        if (sourceSolver != null) parserCfg.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        val parser = JavaParser(parserCfg)

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val res = parser.parse(file)
            if (!res.isSuccessful || res.result.isEmpty) {
                val msg = res.problems.joinToString("; ") { it.message }
                refusals.add(RuleRefusal("fabric.1182.text-component-factory", file, 1, "Failed to parse Java source: $msg"))
                continue
            }
            parsed[file] = res.result.get()
        }
        val allTypes = Fabric1182AstResolver.collectProjectTypes(parsed)

        for ((file, cu) in parsed) {
            var modified = false
            val resolver = Fabric1182AstResolver(
                cu = cu,
                allTypes = allTypes,
                typeSolver = sourceSolver,
                symbolSolverActive = hasSymbolSolver,
            )

            fun mark(ruleId: String, line: Int, desc: String, before: String, after: String) {
                modified = true
                accepted.add(ruleId)
                changes.add(Change(file, line.coerceAtLeast(1), desc, before, after, Confidence.HIGH, ruleId))
            }

            fun textScopeExpr(anchor: com.github.javaparser.ast.Node, wasQualified: Boolean): com.github.javaparser.ast.expr.Expression {
                val hasTextImport = cu.imports.any {
                    !it.isStatic && (it.nameAsString == "net.minecraft.text.Text" || (it.isAsterisk && it.nameAsString == "net.minecraft.text"))
                }
                val canShorten = !wasQualified && resolver.isSimpleNameSafeAt(
                    anchor,
                    "Text",
                    "net.minecraft.text.Text",
                    willImportTarget = true,
                    allowVarCollision = false,
                )
                return if (canShorten) {
                    if (!hasTextImport) ensureImport(cu, "net.minecraft.text.Text")
                    NameExpr("Text")
                } else {
                    resolver.buildQualifiedExpr("net.minecraft.text.Text")
                }
            }

            // Refuse subclassing or instanceof checks on removed Text concrete classes
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                for (ext in td.extendedTypes) {
                    val fqn = resolver.resolveTypeFqn(ext)?.replace('$', '.') ?: continue
                    if (fqn in TEXT_SUBCLASSES_TO_MUTABLE || fqn == "net.minecraft.text.NbtText" || fqn.startsWith("net.minecraft.text.NbtText.")) {
                        refusals.add(
                            RuleRefusal(
                                "fabric.1182.text-component-type",
                                file,
                                ext.begin.map { it.line }.orElse(1),
                                "Class '${td.nameAsString}' extends removed 1.18.2 Text class '$fqn'; MutableText is final/merged in 1.19.2 and cannot preserve subclassing."
                            )
                        )
                    }
                }
            }
            for (ioe in cu.findAll(InstanceOfExpr::class.java)) {
                val fqn = resolver.resolveTypeFqn(ioe.type)?.replace('$', '.') ?: continue
                if (fqn in TEXT_SUBCLASSES_TO_MUTABLE || fqn == "net.minecraft.text.NbtText" || fqn.startsWith("net.minecraft.text.NbtText.")) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.1182.text-component-type",
                            file,
                            ioe.begin.map { it.line }.orElse(1),
                            "instanceof check against removed 1.18.2 Text class '$fqn' has no lossless equivalent after merging into MutableText."
                        )
                    )
                }
            }

            // Rule: fabric.1182.text-component-factory (new LiteralText(...) -> Text.literal(...), etc.)
            for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
                val fqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                val line = oce.begin.map { it.line }.orElse(1)
                if (fqn == "net.minecraft.text.NbtText" || fqn.startsWith("net.minecraft.text.NbtText.")) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.1182.text-component-factory",
                            file,
                            line,
                            "NbtText constructor migration requires verified NbtDataSource overload matching in 1.19.2."
                        )
                    )
                    continue
                }
                val factory = TEXT_CTOR_FACTORIES[fqn] ?: continue
                if (oce.anonymousClassBody.isPresent) {
                    refusals.add(
                        RuleRefusal(
                            "fabric.1182.text-component-factory",
                            file,
                            line,
                            "Anonymous subclass of '$fqn' cannot be rewritten to Text.$factory(...)."
                        )
                    )
                    continue
                }
                val before = oce.toString()
                val scope = textScopeExpr(oce, oce.type.scope.isPresent)
                val call = MethodCallExpr(scope, factory, NodeList(oce.arguments.map { it.clone() }))
                oce.replace(call)
                mark(
                    "fabric.1182.text-component-factory",
                    line,
                    "Replace new ${fqn.substringAfterLast('.')}(...) with Text.$factory(...)",
                    before,
                    call.toString(),
                )
            }

            // Rule: fabric.1182.text-empty (LiteralText.EMPTY -> Text.empty())
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "EMPTY") continue
                val scopeFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (scopeFqn != "net.minecraft.text.LiteralText") continue
                val before = fa.toString()
                val scope = textScopeExpr(fa, fa.scope is FieldAccessExpr)
                val call = MethodCallExpr(scope, "empty")
                fa.replace(call)
                mark(
                    "fabric.1182.text-empty",
                    fa.begin.map { it.line }.orElse(1),
                    "Replace LiteralText.EMPTY with Text.empty()",
                    before,
                    call.toString(),
                )
            }

            // Rule: fabric.1182.text-component-type (skip files with structural refusals on those types)
            val fileHasTextTypeRefusal = refusals.any { it.file == file && it.ruleId == "fabric.1182.text-component-type" }
            if (!fileHasTextTypeRefusal) {
                var needsMutableTextImport = false
                val hadRemovedImport = cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString in TEXT_SUBCLASSES_TO_MUTABLE }
                val importedTargets = if (hadRemovedImport || cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.text.MutableText" }) {
                    setOf("net.minecraft.text.MutableText")
                } else {
                    emptySet()
                }
                val rewrittenTypes = resolver.rewriteTypeReferences(TEXT_SUBCLASSES_TO_MUTABLE, importedTargets) { fromFqn, toFqn, line ->
                    if (toFqn == "net.minecraft.text.MutableText") needsMutableTextImport = true
                    mark(
                        "fabric.1182.text-component-type",
                        line,
                        "Migrate $fromFqn type reference to $toFqn",
                        fromFqn,
                        toFqn,
                    )
                }
                if (needsMutableTextImport && hadRemovedImport) {
                    ensureImport(cu, "net.minecraft.text.MutableText")
                }
                // Remove obsolete Text subclass imports (add MutableText only if needed)
                for (imp in cu.imports.toList()) {
                    if (imp.isStatic || imp.isAsterisk) continue
                    val oldFqn = imp.nameAsString
                    if (oldFqn !in TEXT_SUBCLASSES_TO_MUTABLE) continue
                    val line = imp.begin.map { it.line }.orElse(1)
                    imp.remove()
                    mark(
                        "fabric.1182.text-component-type",
                        line,
                        "Remove obsolete 1.18.2 import $oldFqn",
                        oldFqn,
                        "(removed)",
                    )
                }
                if (rewrittenTypes > 0 && needsMutableTextImport && cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.text.MutableText" }) {
                    // Only import if at least one shortened MutableText reference exists
                    if (cu.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).any { it.nameAsString == "MutableText" && it.scope.isEmpty }) {
                        ensureImport(cu, "net.minecraft.text.MutableText")
                    }
                }
            }

            if (modified && write) {
                file.writeText(cu.toString())
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun ensureImport(cu: CompilationUnit, fqn: String) {
        if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }) {
            cu.addImport(fqn)
        }
    }
}
