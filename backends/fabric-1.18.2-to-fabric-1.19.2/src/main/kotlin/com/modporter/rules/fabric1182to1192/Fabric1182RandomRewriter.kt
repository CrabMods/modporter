package com.modporter.rules.fabric1182to1192

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Path

/**
 * SDK-backed migration of `java.util.Random` -> Yarn `net.minecraft.util.math.random.Random`
 * for Minecraft 1.19.2.
 *
 * Because Yarn's target type shares the simple name `Random` with `java.util.Random`,
 * all migrated nodes are initially emitted as qualified `net.minecraft.util.math.random.Random`
 * and then reconciled at the CU boundary:
 *  - If zero `java.util.Random` usages remain in the CU, `import java.util.Random;` is swapped to
 *    `import net.minecraft.util.math.random.Random;` and safe references are shortened to `Random`.
 *  - If `java.util.Random` is still used alongside MC `Random` in the same CU, `import java.util.Random;`
 *    is preserved and migrated MC references stay qualified to guarantee zero name collisions.
 */
internal object Fabric1182RandomRewriter {
    const val RULE_OVERRIDE_PARAM = "fabric.1182.random.override-param"
    const val RULE_CALL_ARG = "fabric.1182.random.call-arg"
    const val RULE_LOCAL_PROPAGATION = "fabric.1182.random.local-propagation"
    const val RULE_NEXT_FLOAT_BOUND = "fabric.1182.random.next-float-bound"
    const val RULE_MIXIN_TARGET = "fabric.1182.random.mixin-target"

    const val JAVA_RANDOM = "java.util.Random"
    const val MC_RANDOM = "net.minecraft.util.math.random.Random"
    private const val JAVA_RANDOM_DESC = "Ljava/util/Random;"
    private const val MC_RANDOM_DESC = "Lnet/minecraft/util/math/random/Random;"

    private val MIXIN_TARGET_RX = Regex("""^L([A-Za-z0-9_$/]+);([A-Za-z0-9_<>]+)(\([^)]*\).*)$""")

    /** Minimal fallback signatures used only when no SDK lock is attached (unit tests). */
    private val KNOWN_MC_RANDOM_OVERRIDES: Set<Pair<String, Int>> = setOf(
        "randomTick" to 4,
        "scheduledTick" to 4,
        "randomDisplayTick" to 4,
        "grow" to 4,
        "canGrow" to 4,
        "getQuads" to 3,
    )

    private val KNOWN_MC_RANDOM_CALL_POSITIONS: Map<Triple<String, String, Int>, Set<Int>> = mapOf(
        Triple("net.minecraft.util.math.MathHelper", "nextInt", 3) to setOf(0),
        Triple("net.minecraft.util.math.MathHelper", "nextFloat", 3) to setOf(0),
        Triple("net.minecraft.util.math.MathHelper", "nextDouble", 3) to setOf(0),
        Triple("net.minecraft.util.math.MathHelper", "nextBetween", 3) to setOf(0),
        Triple("net.minecraft.world.World", "addParticle", 7) to emptySet(),
    )

    fun rewrite(
        file: Path,
        cu: CompilationUnit,
        resolver: Fabric1182AstResolver,
        sdk: Fabric1182SdkContext,
        mark: (String, Int, String, String, String) -> Unit,
        refusals: MutableList<RuleRefusal>,
    ) {
        val targetIdx = sdk.targetIndex
        val sourceIdx = sdk.sourceIndex
        val promotedVarNames = linkedSetOf<String>()
        var anyMcRandomIntroduced = false

        fun isJavaRandomType(t: Type): Boolean =
            resolver.resolveTypeFqn(t)?.replace('$', '.') == JAVA_RANDOM

        fun isMcRandomType(t: Type): Boolean =
            resolver.resolveTypeFqn(t)?.replace('$', '.') == MC_RANDOM

        fun qualifiedMcRandomType(): ClassOrInterfaceType =
            resolver.buildQualifiedType(MC_RANDOM)

        fun qualifiedMcRandomExpr(): Expression =
            resolver.buildQualifiedExpr(MC_RANDOM)

        // 1. Mixin @At(target = "...Ljava/util/Random;...") -> Lnet/minecraft/util/math/random/Random;
        if (targetIdx != null) {
            for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                val annName = ann.nameAsString
                if (annName != "At" && annName != "org.spongepowered.asm.mixin.injection.At") continue
                for (pair in ann.pairs) {
                    if (pair.nameAsString != "target") continue
                    val strLit = pair.value as? StringLiteralExpr ?: continue
                    val raw = strLit.value
                    if (JAVA_RANDOM_DESC !in raw) continue
                    val m = MIXIN_TARGET_RX.matchEntire(raw) ?: continue
                    val ownerInternal = m.groupValues[1]
                    val methodName = m.groupValues[2]
                    val desc = m.groupValues[3]
                    val ownerBin = ownerInternal.replace('/', '.')
                    if (targetIdx.hasMethod(ownerBin, methodName, desc)) continue
                    val newDesc = desc.replace(JAVA_RANDOM_DESC, MC_RANDOM_DESC)
                    if (!targetIdx.hasMethod(ownerBin, methodName, newDesc)) continue
                    val updated = "L$ownerInternal;$methodName$newDesc"
                    strLit.setString(updated)
                    mark(
                        RULE_MIXIN_TARGET,
                        strLit.begin.map { it.line }.orElse(1),
                        "Update Mixin @At target descriptor java.util.Random -> net.minecraft.util.math.random.Random",
                        raw,
                        updated,
                    )
                }
            }
        }

        // 2. Overridden MC/FAPI methods whose 1.19.2 target parameter is net.minecraft.util.math.random.Random
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val parents = resolver.collectHierarchyFqns(cls, targetIdx ?: sourceIdx)
            for (md in cls.methods) {
                val randParams = md.parameters.withIndex().filter { (_, p) -> isJavaRandomType(p.type) }
                if (randParams.isEmpty()) continue
                val arity = md.parameters.size
                for ((idx, param) in randParams) {
                    val takesMcRandom = if (targetIdx != null) {
                        parents.any { owner ->
                            targetIdx.findMethodsByArity(owner, md.nameAsString, arity).any { sig ->
                                sig.paramTypes.getOrNull(idx) == MC_RANDOM_DESC
                            }
                        }
                    } else {
                        (md.nameAsString to arity) in KNOWN_MC_RANDOM_OVERRIDES &&
                            parents.any { it.startsWith("net.minecraft.") || it.startsWith("net.fabricmc.") }
                    }
                    if (takesMcRandom) {
                        val before = param.toString()
                        param.setType(qualifiedMcRandomType())
                        promotedVarNames.add(param.nameAsString)
                        anyMcRandomIntroduced = true
                        mark(
                            RULE_OVERRIDE_PARAM,
                            param.begin.map { it.line }.orElse(1),
                            "Migrate overridden parameter '${param.nameAsString}' in ${md.nameAsString} to $MC_RANDOM",
                            before,
                            param.toString(),
                        )
                    }
                }
            }
        }

        fun isMcRandomValueExpr(expr: Expression): Boolean {
            when (expr) {
                is NameExpr -> {
                    if (expr.nameAsString in promotedVarNames) return true
                    val enc = expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (enc != null && expr.nameAsString == "random") {
                        val parents = resolver.collectHierarchyFqns(enc, targetIdx ?: sourceIdx)
                        if (targetIdx != null) {
                            if (parents.any { targetIdx.findFieldDescriptor(it, "random") == MC_RANDOM_DESC }) return true
                        } else if (parents.any { it == "net.minecraft.entity.Entity" || it == "net.minecraft.world.World" }) {
                            return true
                        }
                    }
                }
                is FieldAccessExpr -> {
                    val scopeType = resolver.resolveExprType(expr.scope, targetIdx ?: sourceIdx)
                        ?: resolver.resolveStaticTypeExpr(expr.scope)
                    if (scopeType != null) {
                        val owners = resolver.expandHierarchy(scopeType, targetIdx ?: sourceIdx)
                        if (targetIdx != null && owners.any { targetIdx.findFieldDescriptor(it, expr.nameAsString) == MC_RANDOM_DESC }) {
                            return true
                        }
                        if (targetIdx == null && owners.any { (it to expr.nameAsString) in Fabric1182AstResolver.KNOWN_FIELD_TYPES }) {
                            return true
                        }
                    }
                }
                is MethodCallExpr -> {
                    val sc = expr.scope.orElse(null)
                    if (sc != null) {
                        val staticFqn = resolver.resolveStaticTypeExpr(sc)?.replace('$', '.')
                        if (staticFqn == MC_RANDOM && expr.nameAsString in setOf("create", "createLocal", "createThreadSafe")) {
                            return true
                        }
                        val scopeType = resolver.resolveExprType(sc, targetIdx ?: sourceIdx) ?: staticFqn
                        if (scopeType != null) {
                            if (targetIdx != null &&
                                targetIdx.findMethodsByArity(scopeType, expr.nameAsString, expr.arguments.size)
                                    .any { it.returnType == MC_RANDOM_DESC }
                            ) {
                                return true
                            }
                            if (targetIdx == null &&
                                expr.nameAsString == "getRandom" &&
                                expr.arguments.isEmpty() &&
                                (resolver.isSubtypeOf(scopeType, "net.minecraft.world.World", null) ||
                                    resolver.isSubtypeOf(scopeType, "net.minecraft.entity.Entity", null))
                            ) {
                                return true
                            }
                        }
                    }
                }
            }
            return false
        }

        fun findMcRandomCallArgs(): List<Pair<Node, Int>> {
            val hits = mutableListOf<Pair<Node, Int>>()
            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                if (mc.arguments.isEmpty()) continue
                val sc = mc.scope.orElse(null)
                val ownerType = if (sc != null) {
                    resolver.resolveStaticTypeExpr(sc)?.replace('$', '.')
                        ?: resolver.resolveExprType(sc, targetIdx ?: sourceIdx)?.replace('$', '.')
                } else {
                    mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                        resolver.collectHierarchyFqns(cls, targetIdx ?: sourceIdx).firstOrNull { it.startsWith("net.minecraft.") }
                    }
                } ?: continue
                if (targetIdx != null) {
                    val sigs = targetIdx.findMethodsByArity(ownerType, mc.nameAsString, mc.arguments.size)
                    val mcPositions = sigs.flatMap { sig ->
                        sig.paramTypes.withIndex().filter { it.value == MC_RANDOM_DESC }.map { it.index }
                    }.toSet()
                    val javaPositions = sigs.flatMap { sig ->
                        sig.paramTypes.withIndex().filter { it.value == JAVA_RANDOM_DESC }.map { it.index }
                    }.toSet()
                    for (idx in mcPositions - javaPositions) {
                        hits.add(mc to idx)
                    }
                } else {
                    KNOWN_MC_RANDOM_CALL_POSITIONS[Triple(ownerType, mc.nameAsString, mc.arguments.size)]?.forEach { idx ->
                        hits.add(mc to idx)
                    }
                }
            }
            if (targetIdx != null) {
                for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                    if (oce.arguments.isEmpty()) continue
                    val owner = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    val ctors = targetIdx.findConstructorsByArity(owner, oce.arguments.size)
                    val mcPos = ctors.flatMap { sig ->
                        sig.paramTypes.withIndex().filter { it.value == MC_RANDOM_DESC }.map { it.index }
                    }.toSet()
                    val javaPos = ctors.flatMap { sig ->
                        sig.paramTypes.withIndex().filter { it.value == JAVA_RANDOM_DESC }.map { it.index }
                    }.toSet()
                    for (idx in mcPos - javaPos) {
                        hits.add(oce to idx)
                    }
                }
            }
            return hits
        }

        // 3. Fixed-point propagation across locals, fields, SDK call args, and same-CU helpers
        for (iter in 0 until 4) {
            var progressed = false

            // 3a. Promote VariableDeclarators initialized from MC Random or already marked
            for (vd in cu.findAll(VariableDeclarator::class.java)) {
                if (!isJavaRandomType(vd.type)) continue
                val init = vd.initializer.orElse(null)
                if (vd.nameAsString in promotedVarNames || (init != null && isMcRandomValueExpr(init))) {
                    val before = vd.toString()
                    vd.setType(qualifiedMcRandomType())
                    promotedVarNames.add(vd.nameAsString)
                    anyMcRandomIntroduced = true
                    if (init is ObjectCreationExpr && isJavaRandomType(init.type) && init.anonymousClassBody.isEmpty) {
                        val createCall = MethodCallExpr(qualifiedMcRandomExpr(), "create", NodeList(init.arguments.map { it.clone() }))
                        init.replace(createCall)
                    }
                    mark(
                        RULE_LOCAL_PROPAGATION,
                        vd.begin.map { it.line }.orElse(1),
                        "Promote variable '${vd.nameAsString}' from java.util.Random to $MC_RANDOM",
                        before,
                        vd.toString(),
                    )
                    progressed = true
                }
            }

            // 3b. Arguments to SDK methods/ctors expecting MC Random
            for ((callNode, argIdx) in findMcRandomCallArgs()) {
                val args = when (callNode) {
                    is MethodCallExpr -> callNode.arguments
                    is ObjectCreationExpr -> callNode.arguments
                    else -> continue
                }
                if (argIdx !in args.indices) continue
                val arg = args[argIdx]
                when (arg) {
                    is ObjectCreationExpr -> {
                        if (isJavaRandomType(arg.type) && arg.anonymousClassBody.isEmpty && arg.arguments.size <= 1) {
                            val before = arg.toString()
                            val rep = MethodCallExpr(qualifiedMcRandomExpr(), "create", NodeList(arg.arguments.map { it.clone() }))
                            arg.replace(rep)
                            anyMcRandomIntroduced = true
                            mark(
                                RULE_CALL_ARG,
                                rep.begin.map { it.line }.orElse(1),
                                "Replace new java.util.Random(...) with $MC_RANDOM.create(...)",
                                before,
                                rep.toString(),
                            )
                            progressed = true
                        }
                    }
                    is NameExpr -> {
                        if (promotedVarNames.add(arg.nameAsString)) {
                            progressed = true
                        }
                    }
                    is FieldAccessExpr -> {
                        val fType = resolver.resolveExprType(arg, sourceIdx)?.replace('$', '.')
                        if (fType == JAVA_RANDOM && !isMcRandomValueExpr(arg)) {
                            refusals.add(
                                RuleRefusal(
                                    RULE_CALL_ARG,
                                    file,
                                    arg.begin.map { it.line }.orElse(1),
                                    "[NON_LOSSLESS_FEATURE] External java.util.Random field '$arg' passed where 1.19.2 requires $MC_RANDOM; cannot silently reseed RNG stream."
                                )
                            )
                        }
                    }
                }
            }

            // 3c. Same-CU helper method and constructor parameters
            val localMethodsByName = cu.findAll(MethodDeclaration::class.java).groupBy { it.nameAsString }
            val localCtorsByClass = cu.findAll(ConstructorDeclaration::class.java).groupBy { it.nameAsString }

            for (md in cu.findAll(MethodDeclaration::class.java)) {
                val body = md.body.orElse(null) ?: continue
                val usedNames = body.findAll(NameExpr::class.java).mapTo(HashSet()) { it.nameAsString }
                for (p in md.parameters) {
                    if (isJavaRandomType(p.type) && p.nameAsString in promotedVarNames && p.nameAsString in usedNames) {
                        val before = p.toString()
                        p.setType(qualifiedMcRandomType())
                        anyMcRandomIntroduced = true
                        mark(
                            RULE_LOCAL_PROPAGATION,
                            p.begin.map { it.line }.orElse(1),
                            "Propagate $MC_RANDOM to parameter '${p.nameAsString}' in ${md.nameAsString}",
                            before,
                            p.toString(),
                        )
                        progressed = true
                    }
                }
            }

            for (mc in cu.findAll(MethodCallExpr::class.java)) {
                val targets = localMethodsByName[mc.nameAsString]?.filter { it.parameters.size == mc.arguments.size } ?: continue
                for (target in targets) {
                    for (i in mc.arguments.indices) {
                        val p = target.parameters[i]
                        val arg = mc.arguments[i]
                        if (isJavaRandomType(p.type) && isMcRandomValueExpr(arg)) {
                            val before = p.toString()
                            p.setType(qualifiedMcRandomType())
                            promotedVarNames.add(p.nameAsString)
                            anyMcRandomIntroduced = true
                            mark(
                                RULE_LOCAL_PROPAGATION,
                                p.begin.map { it.line }.orElse(1),
                                "Upgrade helper parameter '${p.nameAsString}' in ${target.nameAsString} to $MC_RANDOM",
                                before,
                                p.toString(),
                            )
                            progressed = true
                        } else if (isMcRandomType(p.type) && arg is NameExpr) {
                            if (promotedVarNames.add(arg.nameAsString)) progressed = true
                        }
                    }
                }
            }

            for (oce in cu.findAll(ObjectCreationExpr::class.java)) {
                val ctors = localCtorsByClass[oce.type.nameAsString]?.filter { it.parameters.size == oce.arguments.size } ?: continue
                for (ctor in ctors) {
                    for (i in oce.arguments.indices) {
                        val p = ctor.parameters[i]
                        val arg = oce.arguments[i]
                        if (isJavaRandomType(p.type) && isMcRandomValueExpr(arg)) {
                            val before = p.toString()
                            p.setType(qualifiedMcRandomType())
                            promotedVarNames.add(p.nameAsString)
                            anyMcRandomIntroduced = true
                            mark(
                                RULE_LOCAL_PROPAGATION,
                                p.begin.map { it.line }.orElse(1),
                                "Upgrade constructor parameter '${p.nameAsString}' in ${ctor.nameAsString} to $MC_RANDOM",
                                before,
                                p.toString(),
                            )
                            progressed = true
                        }
                    }
                }
            }

            if (!progressed) break
        }

        // 4. Java 17 Random#nextFloat(bound) on a promoted MC Random -> (r.nextFloat() * (bound))
        if (anyMcRandomIntroduced || cu.imports.any { !it.isStatic && it.nameAsString == MC_RANDOM }) {
            for (mc in cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "nextFloat" || mc.arguments.size != 1) continue
                val sc = mc.scope.orElse(null) ?: continue
                val isMcRand = isMcRandomValueExpr(sc) ||
                    resolver.resolveExprType(sc, targetIdx ?: sourceIdx)?.replace('$', '.') == MC_RANDOM
                if (!isMcRand) continue
                val before = mc.toString()
                val bound = mc.arguments[0].clone()
                val rep = StaticJavaParser.parseExpression<Expression>("(${sc.clone()}.nextFloat() * ($bound))")
                mc.replace(rep)
                mark(
                    RULE_NEXT_FLOAT_BOUND,
                    rep.begin.map { it.line }.orElse(1),
                    "Adapt Java 17 Random#nextFloat(bound) for $MC_RANDOM",
                    before,
                    rep.toString(),
                )
            }
        }

        // 5. Reconcile imports safely because java.util.Random and net.minecraft.util.math.random.Random share simple name `Random`
        if (anyMcRandomIntroduced) {
            val remainingJavaRandomTypes = cu.findAll(ClassOrInterfaceType::class.java).any { t ->
                val p = t.parentNode.orElse(null)
                if (p is ClassOrInterfaceType && p.scope.orElse(null) === t) return@any false
                resolver.resolveTypeFqn(t)?.replace('$', '.') == JAVA_RANDOM
            }
            val remainingJavaRandomStatic = cu.findAll(NameExpr::class.java).any { ne ->
                ne.nameAsString == "Random" &&
                    ne.parentNode.orElse(null) is FieldAccessExpr &&
                    resolver.resolveStaticTypeExpr(ne)?.replace('$', '.') == JAVA_RANDOM
            }
            val canImportMcRandom = !remainingJavaRandomTypes && !remainingJavaRandomStatic &&
                cu.types.none { it.nameAsString == "Random" } &&
                cu.findAll(TypeDeclaration::class.java).none { it.nameAsString == "Random" }

            if (canImportMcRandom) {
                cu.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == JAVA_RANDOM }.forEach { it.remove() }
                if (cu.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == MC_RANDOM }) {
                    cu.addImport(MC_RANDOM)
                }
                // Shorten qualified net.minecraft.util.math.random.Random types & static expressions where safe
                for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                    val p = t.parentNode.orElse(null)
                    if (p is ClassOrInterfaceType && p.scope.orElse(null) === t) continue
                    if (t.scope.isPresent && resolver.extractTypeNameChain(t) == MC_RANDOM) {
                        val simple = ClassOrInterfaceType(null, "Random")
                        t.annotations.forEach { simple.addAnnotation(it.clone()) }
                        t.replace(simple)
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
                    if (resolver.extractQualifiedNameChain(fa) == MC_RANDOM) {
                        val p = fa.parentNode.orElse(null)
                        if (p is MethodCallExpr && p.scope.orElse(null) === fa && !resolver.isSimpleNameInVariableScope(fa, "Random")) {
                            fa.replace(NameExpr("Random"))
                        }
                    }
                }
            }
        }
    }
}
