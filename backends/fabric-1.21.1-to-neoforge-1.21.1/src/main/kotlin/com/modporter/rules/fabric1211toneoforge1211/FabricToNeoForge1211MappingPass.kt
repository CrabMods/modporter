package com.modporter.rules.fabric1211toneoforge1211

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Name
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * AST + SDK-hierarchy + symbol-ownership pass converting Yarn-mapped Minecraft 1.21.1 sources
 * (classes, nested classes, overloaded methods, fields, overrides, method references, and
 * Mixin annotations/@Shadow/@Accessor/@Invoker targets) to Official Mojang 1.21.1 names
 * using the pinned Intermediary v2 + Yarn v2 + ProGuard mapping join.
 * Official Mojang-mapped Fabric 1.21.1 inputs pass through untouched (no-op).
 */
internal class FabricToNeoForge1211MappingPass(
    private val sdk: FabricToNeoForge1211SdkContext,
) : Pass {
    override val name = "Fabric 1.21.1 -> NeoForge 1.21.1 Yarn-to-Mojang Mapping"
    override val order = 10

    override val registeredRuleIds = setOf(
        "f2n.1211.mapping.class-rename",
        "f2n.1211.mapping.method-rename",
        "f2n.1211.mapping.field-rename",
        "f2n.1211.mapping.override-rename",
        "f2n.1211.mapping.method-ref-rename",
        "f2n.1211.mapping.mixin-target-remap",
        "f2n.1211.mapping.refusal-ambiguous-mode",
        "f2n.1211.mapping.refusal-missing-tables",
        "f2n.1211.mapping.refusal-ambiguous-member",
    )

    companion object {
        private val MIXIN_METHOD_SELECTOR_ANNOTATIONS = setOf(
            "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable",
            "ModifyConstant", "ModifyExpressionValue", "WrapOperation", "WrapWithCondition",
            "WrapMethod", "ModifyReturnValue", "ModifyReceiver",
        )
    }

    override fun isApplicable(projectDir: Path): Boolean =
        FabricToNeoForge1211ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.21.1" &&
            context.target.platform == "neoforge@1.21.1" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)

    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = FabricToNeoForge1211ProjectLayout.inspect(root)
        val changes = mutableListOf<Change>()
        val notes = mutableListOf<ReportNote>()
        val exec = RuleExecution()

        if (info.mappingMode == FabricToNeoForge1211ProjectLayout.MappingMode.AMBIGUOUS) {
            exec.match("f2n.1211.mapping.refusal-ambiguous-mode", root.resolve("build.gradle"), 1)
                .refuse("AMBIGUOUS_TARGET: build.gradle declares both Yarn and officialMojangMappings.")
            return exec.recordIn(PassResult(name, changes, notes = notes, registeredRuleIds = registeredRuleIds))
        }

        if (info.mappingMode == FabricToNeoForge1211ProjectLayout.MappingMode.OFFICIAL) {
            notes.add(ReportNote("Mapping", "Source project uses Official Mojang mappings; Yarn->Mojang pass is a no-op."))
            return exec.recordIn(PassResult(name, changes, notes = notes, registeredRuleIds = registeredRuleIds))
        }

        val tables = sdk.mappings
        if (!tables.loaded) {
            exec.match("f2n.1211.mapping.refusal-missing-tables", root.resolve("build.gradle"), 1)
                .refuse("MISSING_TARGET_SDK: Yarn->Mojang mapping tables are missing from --sdk-lock source classpath (need intermediary-1.21.1, yarn-1.21.1, mojang-client-mappings-1.21.1.txt).")
            return exec.recordIn(PassResult(name, changes, notes = notes, registeredRuleIds = registeredRuleIds))
        }

        val sourceSolver = sdk.createSourceSolver(info)
        val parserConfig = ParserConfiguration()
            .setCharacterEncoding(UTF_8)
            .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        if (sourceSolver != null) {
            parserConfig.setSymbolResolver(JavaSymbolSolver(sourceSolver))
        }
        val parser = JavaParser(parserConfig)

        for (javaFile in info.allJavaFiles) {
            val orig = javaFile.readText(UTF_8)
            val parseRes = parser.parse(orig)
            val cu = parseRes.result.orElse(null)
            if (cu == null) {
                notes.add(ReportNote("Mapping", "Skipped unparseable Java file ${javaFile.fileName} during mapping pass: ${parseRes.problems.firstOrNull()?.message}"))
                continue
            }

            var fileModified = false
            val explicitImports = linkedMapOf<String, String>() // simpleName -> original FQN
            val wildcardPackages = mutableListOf<String>()
            val staticMemberImports = linkedMapOf<String, String>() // member -> owner FQN

            for (imp in cu.imports) {
                val impName = imp.nameAsString
                when {
                    imp.isStatic && !imp.isAsterisk -> {
                        val dot = impName.lastIndexOf('.')
                        if (dot > 0) staticMemberImports[impName.substring(dot + 1)] = impName.substring(0, dot)
                    }
                    !imp.isStatic && imp.isAsterisk -> wildcardPackages.add(impName)
                    !imp.isStatic && !imp.isAsterisk -> explicitImports[impName.substringAfterLast('.')] = impName
                }
            }

            val localDeclaredTypeNames = cu.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet()

            fun resolveYarnTypeFromName(raw: String): String? {
                val clean = raw.trim().substringBefore('<')
                if (clean.contains('.')) {
                    if (tables.resolveClass(clean) != null) return clean
                    val head = clean.substringBefore('.')
                    val tail = clean.substringAfter('.')
                    val headImp = explicitImports[head]
                    if (headImp != null) {
                        val candidate = "$headImp.$tail"
                        if (tables.resolveClass(candidate) != null) return candidate
                    }
                    return null
                }
                if (clean in localDeclaredTypeNames) return null
                explicitImports[clean]?.let { imp ->
                    if (tables.resolveClass(imp) != null) return imp
                    return imp
                }
                for (pkg in wildcardPackages) {
                    val cand = "$pkg.$clean"
                    if (tables.resolveClass(cand) != null) return cand
                }
                return null
            }

            fun resolveTypeNodeYarnFqn(t: ClassOrInterfaceType): String? {
                val fullChain = buildTypeChain(t)
                if (fullChain.contains('.')) {
                    if (tables.resolveClass(fullChain) != null) return fullChain
                    val head = fullChain.substringBefore('.')
                    val tail = fullChain.substringAfter('.')
                    val headImp = explicitImports[head]
                    if (headImp != null) {
                        val cand = "$headImp.$tail"
                        if (tables.resolveClass(cand) != null) return cand
                    }
                } else {
                    resolveYarnTypeFromName(fullChain)?.let { return it }
                }
                return runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
            }

            fun findAstVarYarnType(anchor: Node, varName: String): String? {
                var cur: Node? = anchor.parentNode.orElse(null)
                while (cur != null) {
                    if (cur is CallableDeclaration<*>) {
                        val p = cur.parameters.firstOrNull { it.nameAsString == varName }
                        if (p != null && p.type is ClassOrInterfaceType) {
                            return resolveTypeNodeYarnFqn(p.type as ClassOrInterfaceType)
                        }
                    }
                    if (cur is com.github.javaparser.ast.stmt.BlockStmt) {
                        for (stmt in cur.statements) {
                            for (vd in stmt.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
                                if (vd.nameAsString == varName && vd.type is ClassOrInterfaceType) {
                                    return resolveTypeNodeYarnFqn(vd.type as ClassOrInterfaceType)
                                }
                            }
                        }
                    }
                    if (cur is TypeDeclaration<*>) {
                        for (fd in cur.members.filterIsInstance<FieldDeclaration>()) {
                            val vd = fd.variables.firstOrNull { it.nameAsString == varName }
                            if (vd != null && vd.type is ClassOrInterfaceType) {
                                return resolveTypeNodeYarnFqn(vd.type as ClassOrInterfaceType)
                            }
                        }
                    }
                    cur = cur.parentNode.orElse(null)
                }
                return null
            }

            fun resolveExprYarnType(expr: Expression): String? {
                // Check AST-declared local/param/field variable type first for NameExpr
                if (expr is NameExpr) {
                    findAstVarYarnType(expr, expr.nameAsString)?.takeIf { tables.resolveClass(it) != null }?.let { return it }
                }
                // Check static class reference
                val staticChain = extractStaticChain(expr)
                if (staticChain != null) {
                    resolveYarnTypeFromName(staticChain)?.takeIf { tables.resolveClass(it) != null }?.let { return it }
                }
                return runCatching { expr.calculateResolvedType().describe().substringBefore('<') }.getOrNull()
            }

            fun resolveMixinTargets(td: TypeDeclaration<*>): Set<String> {
                val out = linkedSetOf<String>()
                for (ann in td.annotations) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    if (annSimple != "Mixin") continue
                    fun collect(expr: Expression, isStringTarget: Boolean) {
                        when (expr) {
                            is ArrayInitializerExpr -> expr.values.forEach { collect(it, isStringTarget) }
                            is ClassExpr -> {
                                val type = expr.type
                                if (type is ClassOrInterfaceType) {
                                    resolveTypeNodeYarnFqn(type)?.let { out.add(it.replace('$', '.')) }
                                }
                            }
                            is StringLiteralExpr -> {
                                if (isStringTarget) {
                                    val norm = expr.value.trim().removePrefix("L").removeSuffix(";").replace('/', '.').replace('$', '.')
                                    if (norm.isNotEmpty()) out.add(norm)
                                }
                            }
                        }
                    }
                    when (ann) {
                        is SingleMemberAnnotationExpr -> collect(ann.memberValue, false)
                        is NormalAnnotationExpr -> {
                            for (p in ann.pairs) {
                                when (p.nameAsString) {
                                    "value" -> collect(p.value, false)
                                    "targets" -> collect(p.value, true)
                                }
                            }
                        }
                    }
                }
                return out
            }

            fun isKnownYarnOwner(ownerFqn: String): Boolean {
                val norm = ownerFqn.replace('$', '.')
                return tables.resolveClass(norm) != null ||
                    norm in tables.yarnMethodsByOwner ||
                    norm in tables.yarnClassToParents
            }

            // =========================================================================
            // PHASE 1: MethodCallExpr renames (BEFORE mutating imports/types!)
            // =========================================================================
            val pendingMethodRenames = mutableListOf<Pair<MethodCallExpr, String>>()
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val oldName = call.nameAsString
                val scopeOpt = call.scope
                val ownerFqn: String? = run {
                    // 1a. Try JavaSymbolSolver
                    val solverOwner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    if (solverOwner != null && isKnownYarnOwner(solverOwner)) return@run solverOwner
                    // 1b. Static class qualifier or expression type on scope
                    if (scopeOpt.isPresent) {
                        val sc = scopeOpt.get()
                        val scType = resolveExprYarnType(sc)
                        if (scType != null && isKnownYarnOwner(scType)) return@run scType
                    } else {
                        // 1c. Static import
                        val staticOwner = staticMemberImports[oldName]
                        if (staticOwner != null && isKnownYarnOwner(staticOwner)) return@run staticOwner
                        // 1d. Unqualified call inside a subclass or @Mixin
                        val encTd = call.findAncestor(TypeDeclaration::class.java).orElse(null)
                        if (encTd != null) {
                            val mixinTargets = resolveMixinTargets(encTd)
                            for (mt in mixinTargets) {
                                if (isKnownYarnOwner(mt)) return@run mt
                            }
                            if (encTd is ClassOrInterfaceDeclaration) {
                                for (sup in encTd.extendedTypes + encTd.implementedTypes) {
                                    val sfqn = resolveTypeNodeYarnFqn(sup)
                                    if (sfqn != null && isKnownYarnOwner(sfqn)) return@run sfqn
                                }
                            }
                        }
                    }
                    null
                }
                if (ownerFqn == null) continue
                val argTypes = call.arguments.map { arg ->
                    when {
                        arg.isNullLiteralExpr -> "null"
                        arg.isBooleanLiteralExpr -> "boolean"
                        arg.isCharLiteralExpr -> "char"
                        arg.isStringLiteralExpr -> "java.lang.String"
                        arg.isIntegerLiteralExpr -> "int"
                        arg.isLongLiteralExpr -> "long"
                        arg.isDoubleLiteralExpr -> {
                            val raw = arg.asDoubleLiteralExpr().value
                            if (raw.endsWith("f") || raw.endsWith("F")) "float" else "double"
                        }
                        else -> runCatching { arg.calculateResolvedType().describe().substringBefore('<') }.getOrNull()
                            ?: resolveExprYarnType(arg)
                    }
                }
                when (val res = tables.resolveMethodDetailed(ownerFqn, oldName, arity = call.arguments.size, argTypesDot = argTypes)) {
                    is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> {
                        if (res.mojangName != oldName) {
                            pendingMethodRenames.add(call to res.mojangName)
                        }
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.Ambiguous -> {
                        val line = call.begin.map { it.line }.orElse(1)
                        exec.match("f2n.1211.mapping.refusal-ambiguous-member", javaFile, line)
                            .refuse("AMBIGUOUS_TARGET: Overloaded Yarn method '$ownerFqn#$oldName(${call.arguments.size} args)' maps to multiple Mojang names ${res.candidates.sorted()}.")
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.NotFound -> {}
                }
            }

            // =========================================================================
            // PHASE 2: FieldAccessExpr & NameExpr field renames
            // =========================================================================
            val pendingFieldRenames = mutableListOf<Pair<FieldAccessExpr, String>>()
            val pendingNameFieldRenames = mutableListOf<Pair<NameExpr, String>>()

            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val chain = extractStaticChain(fa)
                // Do not treat fully-qualified class names (net.minecraft.util.Identifier) as field accesses!
                if (chain != null && tables.resolveClass(chain) != null) continue
                val oldName = fa.nameAsString
                val ownerFqn: String? = run {
                    val resolved = runCatching { fa.resolve() }.getOrNull()
                    if (resolved != null && resolved.isField) {
                        val dt = runCatching { resolved.asField().declaringType().qualifiedName }.getOrNull()
                        if (dt != null && isKnownYarnOwner(dt)) return@run dt
                    }
                    val scType = resolveExprYarnType(fa.scope)
                    if (scType != null && isKnownYarnOwner(scType)) return@run scType
                    null
                }
                if (ownerFqn == null) continue
                when (val res = tables.resolveFieldDetailed(ownerFqn, oldName)) {
                    is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> {
                        if (res.mojangName != oldName) pendingFieldRenames.add(fa to res.mojangName)
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.Ambiguous -> {
                        val line = fa.begin.map { it.line }.orElse(1)
                        exec.match("f2n.1211.mapping.refusal-ambiguous-member", javaFile, line)
                            .refuse("AMBIGUOUS_TARGET: Yarn field '$ownerFqn#$oldName' maps to multiple Mojang names ${res.candidates.sorted()}.")
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.NotFound -> {}
                }
            }

            for (ne in cu.findAll(NameExpr::class.java)) {
                val oldName = ne.nameAsString
                val ownerFqn: String? = run {
                    val resolved = runCatching { ne.resolve() }.getOrNull()
                    if (resolved != null && resolved.isField) {
                        val dt = runCatching { resolved.asField().declaringType().qualifiedName }.getOrNull()
                        if (dt != null && isKnownYarnOwner(dt)) return@run dt
                    }
                    val staticOwner = staticMemberImports[oldName]
                    if (staticOwner != null && isKnownYarnOwner(staticOwner)) return@run staticOwner
                    null
                }
                if (ownerFqn == null) continue
                when (val res = tables.resolveFieldDetailed(ownerFqn, oldName)) {
                    is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> {
                        if (res.mojangName != oldName) pendingNameFieldRenames.add(ne to res.mojangName)
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.Ambiguous -> {
                        val line = ne.begin.map { it.line }.orElse(1)
                        exec.match("f2n.1211.mapping.refusal-ambiguous-member", javaFile, line)
                            .refuse("AMBIGUOUS_TARGET: Yarn field '$ownerFqn#$oldName' maps to multiple Mojang names ${res.candidates.sorted()}.")
                    }
                    is FabricToNeoForge1211SdkContext.MemberResolution.NotFound -> {}
                }
            }

            // =========================================================================
            // PHASE 3: MethodReferenceExpr renames (e.g. MathHelper::floor, Identifier::of)
            // =========================================================================
            val pendingMethodRefRenames = mutableListOf<Pair<MethodReferenceExpr, String>>()
            for (mr in cu.findAll(MethodReferenceExpr::class.java)) {
                val oldName = mr.identifier
                if (oldName == "new") continue
                val ownerFqn = resolveExprYarnType(mr.scope)?.takeIf { isKnownYarnOwner(it) } ?: continue
                when (val res = tables.resolveMethodDetailed(ownerFqn, oldName)) {
                    is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> {
                        if (res.mojangName != oldName) pendingMethodRefRenames.add(mr to res.mojangName)
                    }
                    else -> {}
                }
            }

            // =========================================================================
            // PHASE 4: Override MethodDeclaration renames on MC subclasses/implementations
            // =========================================================================
            val pendingOverrideRenames = mutableListOf<Pair<MethodDeclaration, String>>()
            for (md in cu.findAll(MethodDeclaration::class.java)) {
                val parent = md.parentNode.orElse(null)
                val superFqns = linkedSetOf<String>()
                when (parent) {
                    is ClassOrInterfaceDeclaration -> {
                        if (resolveMixinTargets(parent).isNotEmpty()) continue // handled in Phase 5
                        for (sup in parent.extendedTypes + parent.implementedTypes) {
                            resolveTypeNodeYarnFqn(sup)?.takeIf { isKnownYarnOwner(it) }?.let { superFqns.add(it) }
                        }
                    }
                    is RecordDeclaration -> {
                        for (sup in parent.implementedTypes) {
                            resolveTypeNodeYarnFqn(sup)?.takeIf { isKnownYarnOwner(it) }?.let { superFqns.add(it) }
                        }
                    }
                    is ObjectCreationExpr -> {
                        resolveTypeNodeYarnFqn(parent.type)?.takeIf { isKnownYarnOwner(it) }?.let { superFqns.add(it) }
                    }
                }
                if (superFqns.isEmpty()) continue
                val paramTypes = md.parameters.map { p ->
                    val pt = p.type
                    if (pt is ClassOrInterfaceType) resolveTypeNodeYarnFqn(pt) ?: pt.nameAsString
                    else pt.asString()
                }
                for (sup in superFqns) {
                    val res = tables.resolveMethodDetailed(sup, md.nameAsString, arity = md.parameters.size, argTypesDot = paramTypes)
                    if (res is FabricToNeoForge1211SdkContext.MemberResolution.Unique && res.mojangName != md.nameAsString) {
                        pendingOverrideRenames.add(md to res.mojangName)
                        break
                    }
                }
            }

            // =========================================================================
            // PHASE 5: @Mixin @Shadow / @Accessor / @Invoker / @Inject / @At remapping
            // =========================================================================
            for (td in cu.findAll(TypeDeclaration::class.java)) {
                val mixinTargets = resolveMixinTargets(td)
                if (mixinTargets.isEmpty()) continue

                // 5a. Remap string targets in @Mixin(targets = "...")
                for (ann in td.annotations) {
                    if (ann.nameAsString.substringAfterLast('.') != "Mixin") continue
                    if (ann is NormalAnnotationExpr) {
                        for (pair in ann.pairs) {
                            if (pair.nameAsString == "targets") {
                                for (lit in pair.value.findAll(StringLiteralExpr::class.java)) {
                                    val raw = lit.value.trim()
                                    val slash = raw.contains('/')
                                    val norm = raw.replace('/', '.')
                                    val mapped = tables.resolveClass(norm)
                                    if (mapped != null) {
                                        val replacement = if (slash) mapped.replace('.', '/') else mapped
                                        if (replacement != raw) {
                                            val line = lit.begin.map { it.line }.orElse(1)
                                            lit.setString(replacement)
                                            changes.add(Change(javaFile, line, "Remap @Mixin targets string '$raw' -> '$replacement'", raw, replacement, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                                            exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                                            fileModified = true
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 5b. Remap @Shadow fields & methods + internal references inside this mixin class
                val renamedShadowFields = linkedMapOf<String, String>()
                val renamedShadowMethods = linkedMapOf<String, String>()
                for (member in td.members) {
                    if (member is FieldDeclaration && member.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" }) {
                        for (v in member.variables) {
                            val oldName = v.nameAsString
                            val mapped = mixinTargets.mapNotNull { tables.resolveField(it, oldName) }.distinct()
                            if (mapped.size == 1 && mapped.single() != oldName) {
                                val newName = mapped.single()
                                val line = v.begin.map { it.line }.orElse(1)
                                renamedShadowFields[oldName] = newName
                                v.setName(newName)
                                changes.add(Change(javaFile, line, "Remap @Shadow field '$oldName' -> '$newName'", oldName, newName, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                                exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                                fileModified = true
                            }
                        }
                    } else if (member is MethodDeclaration && member.annotations.any { it.nameAsString.substringAfterLast('.') == "Shadow" }) {
                        val oldName = member.nameAsString
                        val paramTypes = member.parameters.map { p ->
                            val pt = p.type
                            if (pt is ClassOrInterfaceType) resolveTypeNodeYarnFqn(pt) ?: pt.nameAsString
                            else pt.asString()
                        }
                        val mapped = mixinTargets.mapNotNull {
                            when (val r = tables.resolveMethodDetailed(it, oldName, arity = member.parameters.size, argTypesDot = paramTypes)) {
                                is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> r.mojangName
                                else -> null
                            }
                        }.distinct()
                        if (mapped.size == 1 && mapped.single() != oldName) {
                            val newName = mapped.single()
                            val line = member.begin.map { it.line }.orElse(1)
                            renamedShadowMethods[oldName] = newName
                            member.setName(newName)
                            changes.add(Change(javaFile, line, "Remap @Shadow method '$oldName' -> '$newName'", oldName, newName, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                            exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                            fileModified = true
                        }
                    } else if (member is MethodDeclaration) {
                        // 5c. @Accessor and @Invoker annotations
                        val accAnn = member.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Accessor" }
                        if (accAnn != null && remapAccessorAnnotation(accAnn, member, mixinTargets, tables, javaFile, changes, exec)) {
                            fileModified = true
                        }
                        val invAnn = member.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Invoker" }
                        if (invAnn != null && remapInvokerAnnotation(invAnn, member, mixinTargets, tables, javaFile, changes, exec)) {
                            fileModified = true
                        }
                    }
                }
                if (renamedShadowFields.isNotEmpty()) {
                    for (ne in td.findAll(NameExpr::class.java)) {
                        val mapped = renamedShadowFields[ne.nameAsString] ?: continue
                        ne.setName(mapped)
                        fileModified = true
                    }
                    for (fa in td.findAll(FieldAccessExpr::class.java)) {
                        if (fa.scope.isThisExpr) {
                            val mapped = renamedShadowFields[fa.nameAsString] ?: continue
                            fa.setName(mapped)
                            fileModified = true
                        }
                    }
                }
                if (renamedShadowMethods.isNotEmpty()) {
                    for (mc in td.findAll(MethodCallExpr::class.java)) {
                        if (mc.scope.isEmpty || mc.scope.map { it.isThisExpr }.orElse(false)) {
                            val mapped = renamedShadowMethods[mc.nameAsString] ?: continue
                            mc.setName(mapped)
                            fileModified = true
                        }
                    }
                    for (mr in td.findAll(MethodReferenceExpr::class.java)) {
                        val mapped = renamedShadowMethods[mr.identifier] ?: continue
                        mr.setIdentifier(mapped)
                        fileModified = true
                    }
                }

                // 5d. Remap Mixin @Inject/@Redirect/... `method` and @At `target` selector strings
                for (ann in td.findAll(AnnotationExpr::class.java)) {
                    val annSimple = ann.nameAsString.substringAfterLast('.')
                    if (annSimple in MIXIN_METHOD_SELECTOR_ANNOTATIONS && ann is NormalAnnotationExpr) {
                        for (pair in ann.pairs) {
                            if (pair.nameAsString == "method") {
                                for (lit in pair.value.findAll(StringLiteralExpr::class.java)) {
                                    val remapped = tables.remapMixinSelector(lit.value, mixinTargets) ?: continue
                                    val line = lit.begin.map { it.line }.orElse(1)
                                    val oldVal = lit.value
                                    lit.setString(remapped)
                                    changes.add(Change(javaFile, line, "Remap Mixin @$annSimple method selector '$oldVal' -> '$remapped'", oldVal, remapped, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                                    fileModified = true
                                }
                            }
                        }
                    } else if (annSimple == "At" && ann is NormalAnnotationExpr) {
                        for (pair in ann.pairs) {
                            if (pair.nameAsString == "target") {
                                for (lit in pair.value.findAll(StringLiteralExpr::class.java)) {
                                    val remapped = tables.remapMixinSelector(lit.value, mixinTargets) ?: continue
                                    val line = lit.begin.map { it.line }.orElse(1)
                                    val oldVal = lit.value
                                    lit.setString(remapped)
                                    changes.add(Change(javaFile, line, "Remap Mixin @At target '$oldVal' -> '$remapped'", oldVal, remapped, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                                    fileModified = true
                                }
                            }
                        }
                    }
                }
            }

            // Apply queued member renames
            for ((call, mapped) in pendingMethodRenames) {
                val old = call.nameAsString
                val line = call.begin.map { it.line }.orElse(1)
                call.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn method '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.method-rename"))
                exec.match("f2n.1211.mapping.method-rename", javaFile, line).accept()
                fileModified = true
            }
            for ((fa, mapped) in pendingFieldRenames) {
                val old = fa.nameAsString
                val line = fa.begin.map { it.line }.orElse(1)
                fa.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn field '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.field-rename"))
                exec.match("f2n.1211.mapping.field-rename", javaFile, line).accept()
                fileModified = true
            }
            for ((ne, mapped) in pendingNameFieldRenames) {
                val old = ne.nameAsString
                val line = ne.begin.map { it.line }.orElse(1)
                ne.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn field '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.field-rename"))
                exec.match("f2n.1211.mapping.field-rename", javaFile, line).accept()
                fileModified = true
            }
            for ((mr, mapped) in pendingMethodRefRenames) {
                val old = mr.identifier
                val line = mr.begin.map { it.line }.orElse(1)
                mr.setIdentifier(mapped)
                changes.add(Change(javaFile, line, "Map Yarn method ref '::$old' -> Mojang '::$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.method-ref-rename"))
                exec.match("f2n.1211.mapping.method-ref-rename", javaFile, line).accept()
                fileModified = true
            }
            for ((md, mapped) in pendingOverrideRenames) {
                val old = md.nameAsString
                val line = md.begin.map { it.line }.orElse(1)
                md.setName(mapped)
                changes.add(Change(javaFile, line, "Map Yarn override '$old' -> Mojang '$mapped'", old, mapped, Confidence.HIGH, "f2n.1211.mapping.override-rename"))
                exec.match("f2n.1211.mapping.override-rename", javaFile, line).accept()
                fileModified = true
            }

            // =========================================================================
            // PHASE 6: Rewrite Type References, Static Qualifiers, and Imports
            // =========================================================================
            val importedYarnToMoj = linkedMapOf<String, String>()
            val simpleNameToYarn = linkedMapOf<String, String>()
            val extraMojImports = linkedSetOf<String>()

            for (imp in cu.imports.toList()) {
                val impName = imp.nameAsString
                if (imp.isAsterisk) continue
                if (imp.isStatic) {
                    val lastDot = impName.lastIndexOf('.')
                    if (lastDot <= 0) continue
                    val owner = impName.substring(0, lastDot)
                    val member = impName.substring(lastDot + 1)
                    val mojOwner = tables.resolveClass(owner)
                    val mojMember = tables.resolveField(owner, member) ?: tables.resolveMethod(owner, member)
                    val newOwner = mojOwner ?: owner
                    val newMember = mojMember ?: member
                    val newImp = "$newOwner.$newMember"
                    if (newImp != impName) {
                        val line = imp.begin.map { it.line }.orElse(1)
                        imp.setName(newImp)
                        changes.add(Change(javaFile, line, "Map Yarn static import -> Mojang", impName, newImp, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                        exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                        fileModified = true
                    }
                    continue
                }
                val moj = tables.resolveClass(impName) ?: continue
                importedYarnToMoj[impName] = moj
                simpleNameToYarn[impName.substringAfterLast('.')] = impName
                if (moj != impName) {
                    val line = imp.begin.map { it.line }.orElse(1)
                    imp.setName(moj)
                    changes.add(Change(javaFile, line, "Map Yarn class import -> Mojang", impName, moj, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    fileModified = true
                }
            }

            // Expand wildcard Yarn package imports for any types used in this CU
            if (wildcardPackages.isNotEmpty()) {
                val referencedSimple = linkedSetOf<String>()
                cu.findAll(ClassOrInterfaceType::class.java).filter { it.scope.isEmpty }.forEach { referencedSimple.add(it.nameAsString) }
                cu.findAll(NameExpr::class.java).forEach { referencedSimple.add(it.nameAsString) }
                for (simple in referencedSimple) {
                    if (simple in simpleNameToYarn || simple in localDeclaredTypeNames) continue
                    for (pkg in wildcardPackages) {
                        val yarnCand = "$pkg.$simple"
                        val moj = tables.resolveClass(yarnCand)
                        if (moj != null) {
                            importedYarnToMoj[yarnCand] = moj
                            simpleNameToYarn[simple] = yarnCand
                            extraMojImports.add(moj)
                            break
                        }
                    }
                }
            }

            // 6a. Bottom-up ClassOrInterfaceType rewrites (handles generics + nested Outer.Inner atomically)
            val rootTypes = cu.findAll(ClassOrInterfaceType::class.java).filter { t ->
                val p = t.parentNode.orElse(null)
                if (p is ClassOrInterfaceType && p.scope.orElse(null) === t) return@filter false
                var anc = p
                while (anc != null) {
                    if (anc is ClassOrInterfaceType) return@filter false
                    anc = anc.parentNode.orElse(null)
                }
                true
            }
            for (rt in rootTypes) {
                if (rewriteTypeNodeBottomUp(rt, simpleNameToYarn, importedYarnToMoj, tables, javaFile, changes, exec)) {
                    fileModified = true
                }
            }

            // 6b. Qualified static-type FieldAccessExpr chains (e.g. net.minecraft.util.Identifier.of -> net.minecraft.resources.ResourceLocation...)
            val replacedExprs = mutableSetOf<Node>()
            for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (isInsideAny(fa, replacedExprs)) continue
                val chain = extractStaticChain(fa) ?: continue
                val yarnFqn = if (tables.resolveClass(chain) != null) chain
                else {
                    val head = chain.substringBefore('.')
                    val tail = chain.substringAfter('.')
                    val headYarn = simpleNameToYarn[head]
                    if (headYarn != null && tables.resolveClass("$headYarn.$tail") != null) "$headYarn.$tail" else null
                } ?: continue
                val mojFqn = tables.resolveClass(yarnFqn) ?: continue
                if (mojFqn == yarnFqn && chain == mojFqn) continue
                val line = fa.begin.map { it.line }.orElse(1)
                // If outer was imported (e.g. Item.Settings -> Item.Properties), keep short Outer.Inner
                val head = chain.substringBefore('.')
                val replacementExpr = if (head in simpleNameToYarn && mojFqn.count { it == '.' } >= 2) {
                    val headYarn = simpleNameToYarn.getValue(head)
                    val headMoj = importedYarnToMoj[headYarn]
                    if (headMoj != null && mojFqn.startsWith("$headMoj.")) {
                        val rel = mojFqn.removePrefix("$headMoj.")
                        buildQualifiedExpr("${headMoj.substringAfterLast('.')}.$rel")
                    } else {
                        buildQualifiedExpr(mojFqn)
                    }
                } else {
                    buildQualifiedExpr(mojFqn)
                }
                if (replacementExpr.toString() != fa.toString()) {
                    fa.replace(replacementExpr)
                    replacedExprs.add(fa)
                    changes.add(Change(javaFile, line, "Map Yarn qualified static type '$chain' -> '$replacementExpr'", chain, replacementExpr.toString(), Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    fileModified = true
                }
            }

            // 6c. Unqualified static class qualifier NameExprs (e.g., MathHelper.floor, Identifier.fromNamespaceAndPath, ItemStack::getItem)
            for (ne in cu.findAll(NameExpr::class.java).toList()) {
                if (isInsideAny(ne, replacedExprs)) continue
                val parent = ne.parentNode.orElse(null)
                val isStaticQualifier = when (parent) {
                    is MethodCallExpr -> parent.scope.orElse(null) === ne
                    is FieldAccessExpr -> parent.scope === ne
                    is MethodReferenceExpr -> parent.scope === ne
                    else -> false
                }
                if (!isStaticQualifier) continue
                val oldSimple = ne.nameAsString
                if (oldSimple in localDeclaredTypeNames) continue
                if (isShadowedByLocalVariable(ne, oldSimple)) continue
                val yarnFqn = simpleNameToYarn[oldSimple] ?: continue
                val mojFqn = importedYarnToMoj[yarnFqn] ?: continue
                val newSimple = mojFqn.substringAfterLast('.')
                if (newSimple != oldSimple) {
                    val line = ne.begin.map { it.line }.orElse(1)
                    ne.setName(newSimple)
                    changes.add(Change(javaFile, line, "Map Yarn class qualifier '$oldSimple' -> Mojang '$newSimple'", oldSimple, newSimple, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    fileModified = true
                }
            }

            // 6d. Add any expanded wildcard imports & remove Yarn wildcard imports whose package no longer exists in Mojang
            for (imp in extraMojImports) {
                cu.addImport(imp)
                fileModified = true
            }
            if (wildcardPackages.isNotEmpty() && extraMojImports.isNotEmpty()) {
                cu.imports.removeIf { imp ->
                    imp.isAsterisk && !imp.isStatic && imp.nameAsString.startsWith("net.minecraft.") &&
                        tables.yarnToMojangClass.keys.any { k -> k.startsWith(imp.nameAsString + ".") && tables.yarnToMojangClass[k]?.startsWith(imp.nameAsString + ".") == false }
                }
            }
            // Deduplicate imports cleanly
            val seenImports = linkedSetOf<String>()
            cu.imports.removeIf { imp -> !seenImports.add("${imp.isStatic}:${imp.isAsterisk}:${imp.nameAsString}") }

            if (fileModified && write) {
                javaFile.writeText(cu.toString(), UTF_8)
            }
        }

        return exec.recordIn(
            PassResult(
                passName = name,
                changes = changes,
                notes = notes,
                registeredRuleIds = registeredRuleIds,
            )
        )
    }

    private fun remapAccessorAnnotation(
        ann: AnnotationExpr,
        md: MethodDeclaration,
        mixinTargets: Set<String>,
        tables: FabricToNeoForge1211SdkContext.MappingTables,
        javaFile: Path,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): Boolean {
        val line = ann.begin.map { it.line }.orElse(1)
        when (ann) {
            is SingleMemberAnnotationExpr -> {
                val lit = ann.memberValue as? StringLiteralExpr ?: return false
                val oldField = lit.value
                val mapped = mixinTargets.mapNotNull { tables.resolveField(it, oldField) }.distinct()
                if (mapped.size == 1 && mapped.single() != oldField) {
                    lit.setString(mapped.single())
                    changes.add(Change(javaFile, line, "Remap @Accessor(\"$oldField\") -> \"${mapped.single()}\"", oldField, mapped.single(), Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                    return true
                }
            }
            is NormalAnnotationExpr -> {
                val valPair = ann.pairs.firstOrNull { it.nameAsString == "value" }
                val lit = valPair?.value as? StringLiteralExpr ?: return false
                val oldField = lit.value
                val mapped = mixinTargets.mapNotNull { tables.resolveField(it, oldField) }.distinct()
                if (mapped.size == 1 && mapped.single() != oldField) {
                    lit.setString(mapped.single())
                    changes.add(Change(javaFile, line, "Remap @Accessor(value=\"$oldField\") -> \"${mapped.single()}\"", oldField, mapped.single(), Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                    return true
                }
            }
            else -> {
                // Marker @Accessor — infer field name from getFoo/setFoo/isFoo
                val inferred = inferAccessorFieldName(md.nameAsString) ?: return false
                val mapped = mixinTargets.mapNotNull { tables.resolveField(it, inferred) }.distinct()
                if (mapped.size == 1 && mapped.single() != inferred) {
                    ann.replace(SingleMemberAnnotationExpr(Name("Accessor"), StringLiteralExpr(mapped.single())))
                    changes.add(Change(javaFile, line, "Pin @Accessor inferred field '$inferred' -> \"${mapped.single()}\"", "@Accessor", "@Accessor(\"${mapped.single()}\")", Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                    return true
                }
            }
        }
        return false
    }

    private fun remapInvokerAnnotation(
        ann: AnnotationExpr,
        md: MethodDeclaration,
        mixinTargets: Set<String>,
        tables: FabricToNeoForge1211SdkContext.MappingTables,
        javaFile: Path,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): Boolean {
        val line = ann.begin.map { it.line }.orElse(1)
        when (ann) {
            is SingleMemberAnnotationExpr -> {
                val lit = ann.memberValue as? StringLiteralExpr ?: return false
                val oldMethod = lit.value
                val mapped = tables.remapMixinSelector(oldMethod, mixinTargets) ?: return false
                lit.setString(mapped)
                changes.add(Change(javaFile, line, "Remap @Invoker(\"$oldMethod\") -> \"$mapped\"", oldMethod, mapped, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                return true
            }
            is NormalAnnotationExpr -> {
                val valPair = ann.pairs.firstOrNull { it.nameAsString == "value" }
                val lit = valPair?.value as? StringLiteralExpr ?: return false
                val oldMethod = lit.value
                val mapped = tables.remapMixinSelector(oldMethod, mixinTargets) ?: return false
                lit.setString(mapped)
                changes.add(Change(javaFile, line, "Remap @Invoker(value=\"$oldMethod\") -> \"$mapped\"", oldMethod, mapped, Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                return true
            }
            else -> {
                val inferred = inferInvokerMethodName(md.nameAsString) ?: return false
                val mapped = mixinTargets.mapNotNull {
                    when (val r = tables.resolveMethodDetailed(it, inferred, arity = md.parameters.size)) {
                        is FabricToNeoForge1211SdkContext.MemberResolution.Unique -> r.mojangName
                        else -> null
                    }
                }.distinct()
                if (mapped.size == 1 && mapped.single() != inferred) {
                    ann.replace(SingleMemberAnnotationExpr(Name("Invoker"), StringLiteralExpr(mapped.single())))
                    changes.add(Change(javaFile, line, "Pin @Invoker inferred method '$inferred' -> \"${mapped.single()}\"", "@Invoker", "@Invoker(\"${mapped.single()}\")", Confidence.HIGH, "f2n.1211.mapping.mixin-target-remap"))
                    exec.match("f2n.1211.mapping.mixin-target-remap", javaFile, line).accept()
                    return true
                }
            }
        }
        return false
    }

    private fun inferAccessorFieldName(methodName: String): String? {
        val stripped = when {
            methodName.startsWith("get") && methodName.length > 3 -> methodName.substring(3)
            methodName.startsWith("set") && methodName.length > 3 -> methodName.substring(3)
            methodName.startsWith("is") && methodName.length > 2 -> methodName.substring(2)
            else -> return null
        }
        return if (stripped.all { it.isUpperCase() || it == '_' || it.isDigit() }) stripped
        else stripped.replaceFirstChar { it.lowercaseChar() }
    }

    private fun inferInvokerMethodName(methodName: String): String? {
        val stripped = when {
            methodName.startsWith("invoke") && methodName.length > 6 -> methodName.substring(6)
            methodName.startsWith("call") && methodName.length > 4 -> methodName.substring(4)
            else -> return null
        }
        return stripped.replaceFirstChar { it.lowercaseChar() }
    }

    private fun rewriteTypeNodeBottomUp(
        t: ClassOrInterfaceType,
        simpleNameToYarn: Map<String, String>,
        importedYarnToMoj: Map<String, String>,
        tables: FabricToNeoForge1211SdkContext.MappingTables,
        javaFile: Path,
        changes: MutableList<Change>,
        exec: RuleExecution,
    ): Boolean {
        var modified = false
        // 1. Rewrite generic type arguments bottom-up FIRST
        t.typeArguments.ifPresent { args ->
            for (arg in args.toList()) {
                if (arg is ClassOrInterfaceType) {
                    if (rewriteTypeNodeBottomUp(arg, simpleNameToYarn, importedYarnToMoj, tables, javaFile, changes, exec)) {
                        modified = true
                    }
                } else {
                    val innerRoots = arg.findAll(ClassOrInterfaceType::class.java).filter { inner ->
                        val p = inner.parentNode.orElse(null)
                        if (p is ClassOrInterfaceType && p.scope.orElse(null) === inner) return@filter false
                        var anc = p
                        while (anc != null && anc !== arg) {
                            if (anc is ClassOrInterfaceType) return@filter false
                            anc = anc.parentNode.orElse(null)
                        }
                        true
                    }
                    for (inner in innerRoots) {
                        if (rewriteTypeNodeBottomUp(inner, simpleNameToYarn, importedYarnToMoj, tables, javaFile, changes, exec)) {
                            modified = true
                        }
                    }
                }
            }
        }

        // 2. Match full chain (e.g., Item.Settings, CustomPayload.Id, net.minecraft.util.Identifier)
        val fullChain = buildTypeChain(t)
        val line = t.begin.map { it.line }.orElse(1)
        if (t.scope.isEmpty) {
            val yarnFqn = simpleNameToYarn[fullChain]
            val mojFqn = yarnFqn?.let { importedYarnToMoj[it] }
            if (mojFqn != null) {
                val newSimple = mojFqn.substringAfterLast('.')
                if (newSimple != fullChain) {
                    t.setName(newSimple)
                    changes.add(Change(javaFile, line, "Map Yarn type '$fullChain' -> Mojang '$newSimple'", fullChain, newSimple, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    return true
                }
            }
            return modified
        }

        // Scoped type: check direct FQN match OR imported Outer.Inner match
        val directMoj = tables.resolveClass(fullChain)
        if (directMoj != null && directMoj != fullChain) {
            val replacement = buildQualifiedType(directMoj, t)
            t.replace(replacement)
            changes.add(Change(javaFile, line, "Map Yarn FQN type '$fullChain' -> Mojang '$directMoj'", fullChain, directMoj, Confidence.HIGH, "f2n.1211.mapping.class-rename"))
            exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
            return true
        }

        val head = fullChain.substringBefore('.')
        val tail = fullChain.substringAfter('.')
        val headYarn = simpleNameToYarn[head]
        if (headYarn != null) {
            val nestedYarn = "$headYarn.$tail"
            val nestedMoj = tables.resolveClass(nestedYarn)
            if (nestedMoj != null) {
                val headMoj = importedYarnToMoj[headYarn]
                val replacement = if (headMoj != null && nestedMoj.startsWith("$headMoj.")) {
                    val rel = nestedMoj.removePrefix("$headMoj.")
                    buildQualifiedType("${headMoj.substringAfterLast('.')}.$rel", t)
                } else {
                    buildQualifiedType(nestedMoj, t)
                }
                if (replacement.toString() != t.toString()) {
                    t.replace(replacement)
                    changes.add(Change(javaFile, line, "Map Yarn nested type '$fullChain' -> Mojang '${buildTypeChain(replacement)}'", fullChain, buildTypeChain(replacement), Confidence.HIGH, "f2n.1211.mapping.class-rename"))
                    exec.match("f2n.1211.mapping.class-rename", javaFile, line).accept()
                    return true
                }
                return modified
            }
        }

        // Recurse into scope if outer type didn't match as a combined nested class
        t.scope.ifPresent { sc ->
            if (rewriteTypeNodeBottomUp(sc, simpleNameToYarn, importedYarnToMoj, tables, javaFile, changes, exec)) {
                modified = true
            }
        }
        return modified
    }

    private fun buildTypeChain(t: ClassOrInterfaceType): String {
        val parts = mutableListOf(t.nameAsString)
        var sc = t.scope.orElse(null)
        while (sc != null) {
            parts.add(sc.nameAsString)
            sc = sc.scope.orElse(null)
        }
        return parts.asReversed().joinToString(".")
    }

    private fun buildQualifiedType(fqn: String, original: ClassOrInterfaceType): ClassOrInterfaceType {
        val parts = fqn.replace('$', '.').split('.')
        var current: ClassOrInterfaceType? = null
        for (part in parts) {
            current = ClassOrInterfaceType(current, part)
        }
        original.typeArguments.ifPresent { args ->
            current!!.setTypeArguments(NodeList(args.map { it.clone() }))
        }
        original.annotations.forEach { ann ->
            current!!.addAnnotation(ann.clone())
        }
        return current!!
    }

    private fun buildQualifiedExpr(fqn: String): Expression {
        val parts = fqn.replace('$', '.').split('.')
        var current: Expression = NameExpr(parts[0])
        for (i in 1 until parts.size) {
            current = FieldAccessExpr(current, parts[i])
        }
        return current
    }

    private fun extractStaticChain(expr: Expression): String? {
        val parts = mutableListOf<String>()
        var cur: Expression = expr
        while (cur is FieldAccessExpr) {
            parts.add(cur.nameAsString)
            cur = cur.scope
        }
        if (cur is NameExpr) {
            parts.add(cur.nameAsString)
            return parts.asReversed().joinToString(".")
        }
        return null
    }

    private fun isInsideAny(node: Node, replaced: Set<Node>): Boolean {
        var cur: Node? = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur in replaced) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun isShadowedByLocalVariable(ne: NameExpr, name: String): Boolean {
        var cur: Node? = ne.parentNode.orElse(null)
        while (cur != null) {
            if (cur is CallableDeclaration<*> && cur.parameters.any { it.nameAsString == name }) return true
            if (cur is TypeDeclaration<*>) {
                val hasField = cur.members.filterIsInstance<FieldDeclaration>()
                    .any { fd -> fd.variables.any { it.nameAsString == name } }
                if (hasField) return true
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }
}
