package com.modporter.rules.neoforge1211tofabric1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.writeText

/**
 * AST + symbol-ownership pass converting Mojang-mapped `net.minecraft.*` classes, methods,
 * fields, `@Override` declarations, and `@Inject`/`@Redirect`/`@ModifyArg` method targets
 * to Yarn 1.21.1 names strictly verified against the pinned SDK mapping join.
 * Never rewrites comments, non-Mixin string literals, or unrelated/shadowed user symbols.
 */
internal class NeoForgeToFabricMappingsPass(
    private val sdk: NeoForgeToFabricSdkContext,
) : Pass {
    override val name = "NeoForge 1.21.1 Mojang -> Fabric 1.21.1 Yarn Mappings"
    override val order = 30

    override val registeredRuleIds = setOf(
        "neo2fabric.map.class",
        "neo2fabric.map.method",
        "neo2fabric.map.field",
        "neo2fabric.map.override",
        "neo2fabric.map.mixin-target",
        "neo2fabric.map.ambiguous",
    )

    override fun isApplicable(projectDir: Path): Boolean =
        NeoForgeToFabricProjectLayout.isNeoForgeProject(projectDir) ||
            projectDir.toAbsolutePath().normalize().resolve("build.gradle").toFile().isFile

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "neoforge@1.21.1" &&
            context.target.platform == "fabric@1.21.1"

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = NeoForgeToFabricProjectLayout.inspect(root)
        val table = sdk.mappingTable
        val changes = mutableListOf<Change>()
        val refusals = mutableListOf<RuleRefusal>()
        val notes = mutableListOf<ReportNote>()
        val accepted = mutableListOf<String>()

        if (table.isEmpty) {
            notes.add(ReportNote("Mappings", "Mapping table empty (no paired --sdk-lock supplied with ProGuard + Intermediary + Yarn); skipped Mojang -> Yarn AST pass."))
            return PassResult(
            passName = name,
            changes = changes,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
        }

        val solver = sdk.createSourceSolver(info)
        val parserCfg = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        if (solver != null) {
            parserCfg.setSymbolResolver(JavaSymbolSolver(solver))
        }
        val parser = JavaParser(parserCfg)
        val srcIndex = sdk.sourceIndex

        fun supertypes(fqn: String): List<String> = srcIndex?.supertypesOf(fqn).orEmpty()

        for (javaFile in info.allJavaFiles) {
            val parseResult = parser.parse(javaFile)
            if (!parseResult.isSuccessful || parseResult.result.isEmpty) {
                refusals.add(
                    RuleRefusal(
                        "neo2fabric.map.ambiguous",
                        javaFile,
                        1,
                        "Failed to parse Java file during Mojang -> Yarn mapping pass."
                    )
                )
                continue
            }
            val cu = parseResult.result.get()
            var fileChanged = false

            // Collect explicit imports before mutating them so lexical resolution stays accurate
            val explicitImports = linkedMapOf<String, String>()
            for (imp in cu.imports) {
                if (!imp.isStatic && !imp.isAsterisk) {
                    val fqn = imp.nameAsString
                    explicitImports[fqn.substringAfterLast('.')] = fqn
                }
            }
            val pkgName = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            val localTopLevelNames = cu.types.map { it.nameAsString }.toSet()

            fun resolveDeclaredTypeSimple(simple: String): String? {
                if (simple in localTopLevelNames) return if (pkgName.isEmpty()) simple else "$pkgName.$simple"
                return explicitImports[simple]
            }

            fun resolveTypeFqn(type: ClassOrInterfaceType): String? {
                val full = type.nameWithScope
                if (full.contains('.')) {
                    if (full.startsWith("net.minecraft.")) return full
                    if (table.mapClass(full) != null) return full
                    return runCatching { type.resolve().describe() }.getOrNull()?.substringBefore('<')
                }
                return resolveDeclaredTypeSimple(full)
                    ?: runCatching { type.resolve().describe() }.getOrNull()?.substringBefore('<')
            }

            fun resolveExprOwner(expr: com.github.javaparser.ast.expr.Expression?): String? {
                if (expr == null) return null
                // Static receiver by NameExpr or FieldAccessExpr matching a known Mojang class
                if (expr is NameExpr) {
                    val candidate = resolveDeclaredTypeSimple(expr.nameAsString)
                    if (candidate != null && (candidate.startsWith("net.minecraft.") || table.mapClass(candidate) != null)) {
                        return candidate
                    }
                }
                val resolved = runCatching { expr.calculateResolvedType() }.getOrNull() ?: return null
                if (!resolved.isReferenceType) return null
                return resolved.asReferenceType().qualifiedName
            }

            // 1. Rewrite method calls whose receiver owner resolves to a Mojang class
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val oldName = call.nameAsString
                val owner = resolveExprOwner(call.scope.orElse(null))
                    ?: runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    ?: continue
                if (!owner.startsWith("net.minecraft.")) continue
                val mapped = table.resolveUniqueMethod(owner, oldName, call.arguments.size, supertypes(owner))
                    ?: continue
                if (mapped.yarnName != oldName) {
                    val line = call.begin.map { it.line }.orElse(1)
                    call.setName(mapped.yarnName)
                    fileChanged = true
                    changes.add(Change(javaFile, line, "Map Mojang method to Yarn ($owner)", oldName, mapped.yarnName, Confidence.HIGH, "neo2fabric.map.method"))
                    accepted.add("neo2fabric.map.method")
                }
            }

            // 2. Rewrite field accesses whose scope resolves to a Mojang class
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val oldName = fa.nameAsString
                val owner = resolveExprOwner(fa.scope) ?: continue
                if (!owner.startsWith("net.minecraft.")) continue
                val mapped = table.resolveUniqueField(owner, oldName, supertypes(owner)) ?: continue
                if (mapped.yarnName != oldName) {
                    val line = fa.begin.map { it.line }.orElse(1)
                    fa.setName(mapped.yarnName)
                    fileChanged = true
                    changes.add(Change(javaFile, line, "Map Mojang field to Yarn ($owner)", oldName, mapped.yarnName, Confidence.HIGH, "neo2fabric.map.field"))
                    accepted.add("neo2fabric.map.field")
                }
            }

            // 3. Rewrite method references (ClassName::methodName)
            for (mref in cu.findAll(MethodReferenceExpr::class.java)) {
                val oldName = mref.identifier
                val owner = resolveExprOwner(mref.scope) ?: continue
                if (!owner.startsWith("net.minecraft.")) continue
                val mapped = table.resolveUniqueMethod(owner, oldName, null, supertypes(owner)) ?: continue
                if (mapped.yarnName != oldName) {
                    val line = mref.begin.map { it.line }.orElse(1)
                    mref.setIdentifier(mapped.yarnName)
                    fileChanged = true
                    changes.add(Change(javaFile, line, "Map Mojang method ref to Yarn ($owner)", oldName, mapped.yarnName, Confidence.HIGH, "neo2fabric.map.method"))
                    accepted.add("neo2fabric.map.method")
                }
            }

            // 4. Rewrite @Override methods when enclosing class extends/implements a Mojang class
            for (td in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val parentFqns = (td.extendedTypes + td.implementedTypes)
                    .mapNotNull { resolveTypeFqn(it) }
                    .filter { it.startsWith("net.minecraft.") }
                if (parentFqns.isEmpty()) continue
                val allSupers = parentFqns.flatMap { listOf(it) + supertypes(it) }.distinct()
                for (method in td.methods) {
                    if (method.annotations.none { it.nameAsString == "Override" }) continue
                    val oldName = method.nameAsString
                    val mapped = allSupers.firstNotNullOfOrNull { sup ->
                        table.resolveUniqueMethod(sup, oldName, method.parameters.size)
                    } ?: continue
                    if (mapped.yarnName != oldName) {
                        val line = method.begin.map { it.line }.orElse(1)
                        method.setName(mapped.yarnName)
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Map @Override method to Yarn", oldName, mapped.yarnName, Confidence.HIGH, "neo2fabric.map.override"))
                        accepted.add("neo2fabric.map.override")
                    }
                }
            }

            // 5. Rewrite Mixin @Inject/@Redirect/@ModifyArg/@ModifyVariable method targets
            rewriteMixinTargets(cu, javaFile, table, ::resolveTypeFqn, ::supertypes, changes, accepted)?.let {
                if (it) fileChanged = true
            }

            // 6. Rewrite ClassOrInterfaceType references (including qualified names) and track simple-name renames
            val simpleRenames = linkedMapOf<String, String>()
            for (imp in cu.imports) {
                if (imp.isAsterisk) continue
                val fqn = imp.nameAsString
                if (!imp.isStatic) {
                    if (!fqn.startsWith("net.minecraft.")) continue
                    val yarnFqn = table.mapClass(fqn) ?: continue
                    if (yarnFqn != fqn) {
                        val oldSimple = fqn.substringAfterLast('.')
                        val newSimple = yarnFqn.substringAfterLast('.')
                        if (oldSimple != newSimple) simpleRenames[oldSimple] = newSimple
                        val line = imp.begin.map { it.line }.orElse(1)
                        imp.setName(yarnFqn)
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Map Mojang import to Yarn", fqn, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                        accepted.add("neo2fabric.map.class")
                    }
                } else {
                    val ownerFqn = fqn.substringBeforeLast('.')
                    val member = fqn.substringAfterLast('.')
                    if (!ownerFqn.startsWith("net.minecraft.")) continue
                    val yarnOwner = table.mapClass(ownerFqn) ?: ownerFqn
                    val yarnMember = table.resolveUniqueField(ownerFqn, member, supertypes(ownerFqn))?.yarnName
                        ?: table.resolveUniqueMethod(ownerFqn, member, null, supertypes(ownerFqn))?.yarnName
                        ?: member
                    val newFqn = "$yarnOwner.$yarnMember"
                    if (newFqn != fqn) {
                        val line = imp.begin.map { it.line }.orElse(1)
                        imp.setName(newFqn)
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Map Mojang static import to Yarn", fqn, newFqn, Confidence.HIGH, "neo2fabric.map.class"))
                        accepted.add("neo2fabric.map.class")
                    }
                }
            }

            // Rewrite type usages referencing renamed imports or qualified net.minecraft.* names
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                val full = t.nameWithScope
                if (full.contains('.') && full.startsWith("net.minecraft.")) {
                    val yarnFqn = table.mapClass(full) ?: continue
                    if (yarnFqn != full) {
                        val line = t.begin.map { it.line }.orElse(1)
                        val parsed = com.github.javaparser.StaticJavaParser.parseClassOrInterfaceType(yarnFqn)
                        t.setScope(parsed.scope.orElse(null))
                        t.setName(parsed.nameAsString)
                        fileChanged = true
                        changes.add(Change(javaFile, line, "Map qualified Mojang type to Yarn", full, yarnFqn, Confidence.HIGH, "neo2fabric.map.class"))
                        accepted.add("neo2fabric.map.class")
                    }
                } else if (t.scope.isEmpty) {
                    val newSimple = simpleRenames[t.nameAsString] ?: continue
                    if (t.nameAsString in localTopLevelNames) continue
                    t.setName(newSimple)
                    fileChanged = true
                }
            }

            // Rewrite NameExpr static receivers matching renamed Mojang imports (e.g. ResourceLocation.fromNamespaceAndPath -> Identifier.fromNamespaceAndPath)
            for (ne in cu.findAll(NameExpr::class.java)) {
                val newSimple = simpleRenames[ne.nameAsString] ?: continue
                if (ne.nameAsString in localTopLevelNames) continue
                val parent = ne.parentNode.orElse(null)
                if (parent is MethodCallExpr && parent.scope.orElse(null) === ne ||
                    parent is FieldAccessExpr && parent.scope === ne ||
                    parent is MethodReferenceExpr && parent.scope === ne ||
                    parent is com.github.javaparser.ast.expr.ClassExpr
                ) {
                    ne.setName(newSimple)
                    fileChanged = true
                }
            }

            // ClassExpr with nested/simple name was handled above; also cover ClassExpr wrapping renamed types
            for (ce in cu.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java)) {
                val ct = ce.type as? ClassOrInterfaceType ?: continue
                val newSimple = simpleRenames[ct.nameAsString] ?: continue
                if (ct.scope.isEmpty && ct.nameAsString !in localTopLevelNames) {
                    ct.setName(newSimple)
                    fileChanged = true
                }
            }

            if (fileChanged && write) {
                javaFile.writeText(cu.toString(), UTF_8)
            }
        }

        return PassResult(
            passName = name,
            changes = changes,
            notes = notes,
            refusals = refusals,
            acceptedMatches = accepted,
            registeredRuleIds = registeredRuleIds,
        )
    }

    private fun rewriteMixinTargets(
        cu: CompilationUnit,
        javaFile: Path,
        table: NeoForgeToFabricSdkContext.MappingTable,
        resolveTypeFqn: (ClassOrInterfaceType) -> String?,
        supertypes: (String) -> List<String>,
        changes: MutableList<Change>,
        accepted: MutableList<String>,
    ): Boolean? {
        var changed = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixinAnn = td.annotations.firstOrNull { it.nameAsString == "Mixin" } ?: continue
            val targetOwners = extractMixinTargets(mixinAnn, resolveTypeFqn)
                .filter { it.startsWith("net.minecraft.") }
            if (targetOwners.isEmpty()) continue
            val targetPool = targetOwners.flatMap { listOf(it) + supertypes(it) }.distinct()

            for (method in td.findAll(MethodDeclaration::class.java)) {
                for (ann in method.annotations) {
                    if (ann.nameAsString !in setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyConstant", "ModifyVariable", "WrapOperation")) continue
                    val methodPair = ann.asNormalAnnotationExprOrNull()?.pairs?.firstOrNull { it.nameAsString == "method" } ?: continue
                    val lit = methodPair.value as? StringLiteralExpr ?: continue
                    val raw = lit.value
                    val mapped = mapMixinMethodTarget(raw, targetPool, table)
                    if (mapped != null && mapped != raw) {
                        val line = lit.begin.map { it.line }.orElse(1)
                        lit.setValue(mapped)
                        changed = true
                        changes.add(Change(javaFile, line, "Map Mixin @${ann.nameAsString} method target to Yarn", raw, mapped, Confidence.HIGH, "neo2fabric.map.mixin-target"))
                        accepted.add("neo2fabric.map.mixin-target")
                    }
                }
            }
        }
        return changed
    }

    private fun AnnotationExpr.asNormalAnnotationExprOrNull() =
        if (this.isNormalAnnotationExpr) this.asNormalAnnotationExpr() else null

    private fun extractMixinTargets(
        mixinAnn: AnnotationExpr,
        resolveTypeFqn: (ClassOrInterfaceType) -> String?,
    ): List<String> {
        val expr = when {
            mixinAnn.isSingleMemberAnnotationExpr -> mixinAnn.asSingleMemberAnnotationExpr().memberValue
            mixinAnn.isNormalAnnotationExpr -> mixinAnn.asNormalAnnotationExpr().pairs.firstOrNull { it.nameAsString == "value" }?.value
            else -> null
        } ?: return emptyList()
        val items = if (expr.isArrayInitializerExpr) expr.asArrayInitializerExpr().values else listOf(expr)
        return items.mapNotNull { item ->
            if (item.isClassExpr) {
                val t = item.asClassExpr().type as? ClassOrInterfaceType ?: return@mapNotNull null
                resolveTypeFqn(t)
            } else null
        }
    }

    private fun mapMixinMethodTarget(
        raw: String,
        targetPool: List<String>,
        table: NeoForgeToFabricSdkContext.MappingTable,
    ): String? {
        val lparen = raw.indexOf('(')
        if (lparen < 0) {
            val mapped = targetPool.firstNotNullOfOrNull { owner ->
                table.resolveUniqueMethod(owner, raw, null)
            } ?: return null
            return mapped.yarnName
        }
        val methodName = raw.substring(0, lparen)
        val desc = raw.substring(lparen)
        val arity = NeoForgeToFabricSdkContext.MappingTable.countDescriptorParams(desc)
        val mapped = targetPool.firstNotNullOfOrNull { owner ->
            table.resolveUniqueMethod(owner, methodName, arity)
        }
        val yarnName = mapped?.yarnName ?: methodName
        val yarnDesc = table.mapDescriptor(desc)
        return "$yarnName$yarnDesc"
    }
}
