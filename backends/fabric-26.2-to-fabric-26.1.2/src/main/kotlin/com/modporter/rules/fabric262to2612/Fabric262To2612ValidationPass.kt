package com.modporter.rules.fabric262to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Path

/**
 * Post-migration AST + paired-SDK verification pass confirming zero 26.2-only or unmigrated
 * 26.2 types remain imported or referenced after Fabric 26.2 -> Fabric 26.1.2 backporting.
 */
internal class Fabric262To2612ValidationPass(
    private val sdk: Fabric262To2612SdkContext,
) : Pass {
    override val name = "Fabric 26.2 -> 26.1.2 Validation"
    override val order = 40

    override val registeredRuleIds = setOf(
        Fabric262To2612ProjectLayout.SOURCE_ROOTS,
        RULE_VALIDATE_NO_262_ONLY_APIS,
    )

    companion object {
        const val RULE_VALIDATE_NO_262_ONLY_APIS = "fabric-26.2-to-fabric-26.1.2.validate.no-262-only-apis"

        val KNOWN_262_ONLY_TYPES: Set<String> = setOf(
            "com.mojang.blaze3d.platform.BlendFactor",
            "com.mojang.blaze3d.pipeline.BindGroupLayout",
            "com.mojang.blaze3d.textures.GpuFormat",
            "net.minecraft.client.gui.Hud",
            "net.minecraft.world.entity.EntityTypes",
            "net.minecraft.world.entity.EntitySpawnRequest",
            "net.minecraft.world.level.block.entity.BlockEntityTypes",
            "net.minecraft.tags.BlockItemTags",
            "net.minecraft.world.level.block.ColorCollection",
            "net.minecraft.world.level.block.WeatheringCopperCollection",
            "net.minecraft.world.level.block.SpeleothemBlock",
            "net.minecraft.world.entity.monster.cubemob.AbstractCubeMob",
            "net.minecraft.network.protocol.game.ServerboundSpectatorActionPacket",
            "net.minecraft.commands.arguments.TeamColorArgument",
            "net.minecraft.advancements.predicates.entity.CubeMobPredicate",
            "net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionEvents",
            "java.lang.StableValue",
            "java.util.concurrent.StructuredTaskScope",
        )

        private val SDK_PREFIXES = listOf(
            "net.minecraft.",
            "com.mojang.blaze3d.",
            "net.fabricmc.fabric.",
        )
    }

    private val forbiddenTypes: Set<String> by lazy {
        Fabric262To2612RuleTables.classRenames.keys + KNOWN_262_ONLY_TYPES
    }

    override fun isApplicable(projectDir: Path): Boolean = Fabric262To2612ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@26.2" &&
            context.target.platform == "fabric@26.1.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun isMissingInTargetSdk(fqn: String): Boolean {
        val dot = fqn.replace('$', '.')
        if (dot in forbiddenTypes) return true
        if (SDK_PREFIXES.none { dot.startsWith(it) }) return false
        if (sdk.sourceClassIndex.isEmpty() || sdk.targetClassIndex.isEmpty()) return false
        return sdk.hasClassInSourceSdk(dot) && !sdk.hasClassInTargetSdk(dot)
    }

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val inputs = sdk.inputs(root)
        val info = try {
            Fabric262To2612ProjectLayout.inspect(root, inputs)
        } catch (invalid: Fabric262To2612ProjectLayout.UnsupportedRoots) {
            return invalid.refuse(this, sdk)
        }
        val exec = RuleExecution()
        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21)
        )

        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val normFile = file.toAbsolutePath().normalize()
            val stagedText = sdk.stagedWrites[normFile]
            val result = if (stagedText != null) {
                Fabric262To2612ProjectLayout.parseJavaSource(parser, stagedText)
            } else {
                Fabric262To2612ProjectLayout.parseJavaSource(parser, inputs.readText(file))
            }
            if (!result.isSuccessful || result.result.isEmpty) {
                exec.match(RULE_VALIDATE_NO_262_ONLY_APIS, file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Failed to parse Java AST during validation."
                )
                continue
            }
            parsed[file] = result.result.get()
        }

        val allTypes = Fabric262To2612AstResolver.collectProjectTypes(parsed)
        var foundViolation = false

        for ((file, cu) in parsed) {
            val resolver = Fabric262To2612AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownTypeFqns = forbiddenTypes,
                sdk = sdk,
            )
            val reported = mutableSetOf<Pair<Int, String>>()
            fun report(line: Int, fqn: String, kind: String) {
                if (reported.add(line to fqn)) {
                    val category = if (fqn in KNOWN_262_ONLY_TYPES || fqn in Fabric262To2612RuleTables.classRenames.keys) {
                        "[NON_LOSSLESS_FEATURE]"
                    } else {
                        "[MISSING_TARGET_SDK]"
                    }
                    exec.match(RULE_VALIDATE_NO_262_ONLY_APIS, file, line).refuse(
                        "$category 26.2-only or unmigrated $kind remains after backport: $fqn"
                    )
                    foundViolation = true
                }
            }

            for (imp in cu.imports) {
                if (imp.isAsterisk) continue
                val line = imp.begin.map { it.line }.orElse(1)
                val checkFqn = if (imp.isStatic) imp.nameAsString.substringBeforeLast('.', "") else imp.nameAsString
                if (checkFqn.isNotEmpty() && isMissingInTargetSdk(checkFqn)) {
                    report(line, checkFqn, if (imp.isStatic) "static import owner" else "import")
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                if (t.scope.isEmpty) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (isMissingInTargetSdk(fqn)) {
                    report(t.begin.map { it.line }.orElse(1), fqn, "qualified type reference")
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.') ?: continue
                if (isMissingInTargetSdk(fqn)) {
                    report(fa.begin.map { it.line }.orElse(1), fqn, "static type reference")
                }
            }
            if (sdk.sourceClassIndex.isNotEmpty() && sdk.targetClassIndex.isNotEmpty()) {
                val reportedMethods = mutableSetOf<Pair<Int, String>>()
                for (mc in cu.findAll(MethodCallExpr::class.java)) {
                    val sc = mc.scope.orElse(null) ?: continue
                    // If calling `this.m(...)` and the enclosing class or anonymous class declares `m`, it resolves to the local declaration, not the SDK supertype.
                    if (sc is com.github.javaparser.ast.expr.ThisExpr && sc.typeName.isEmpty) {
                        var cur: com.github.javaparser.ast.Node? = mc.parentNode.orElse(null)
                        var declaredLocally = false
                        while (cur != null) {
                            if (cur is com.github.javaparser.ast.expr.ObjectCreationExpr && cur.anonymousClassBody.isPresent) {
                                declaredLocally = cur.anonymousClassBody.get()
                                    .filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>()
                                    .any { it.nameAsString == mc.nameAsString && it.parameters.size == mc.arguments.size }
                                break
                            }
                            if (cur is com.github.javaparser.ast.body.TypeDeclaration<*>) {
                                declaredLocally = cur.methods.any {
                                    it.nameAsString == mc.nameAsString && it.parameters.size == mc.arguments.size
                                }
                                break
                            }
                            cur = cur.parentNode.orElse(null)
                        }
                        if (declaredLocally) continue
                    }
                    val recvFqn = (resolver.resolveExprType(sc) ?: resolver.resolveStaticTypeExpr(sc))
                        ?.replace('$', '.')
                        ?: continue
                    if (SDK_PREFIXES.none { recvFqn.startsWith(it) }) continue
                    if (!sdk.hasClassInSourceSdk(recvFqn) || !sdk.hasClassInTargetSdk(recvFqn)) continue
                    val mName = mc.nameAsString
                    val arity = mc.arguments.size
                    if (sdk.hasMethodInSourceHierarchy(recvFqn, mName) && !sdk.hasMethodInTargetHierarchy(recvFqn, mName)) {
                        val line = mc.begin.map { it.line }.orElse(1)
                        val key = "$recvFqn.$mName"
                        if (reportedMethods.add(line to key)) {
                            exec.match(RULE_VALIDATE_NO_262_ONLY_APIS, file, line).refuse(
                                "[MISSING_TARGET_SDK] 26.2-only SDK method '$key' does not exist in Minecraft/Fabric 26.1.2 SDK."
                            )
                            foundViolation = true
                        }
                    } else if (
                        sdk.hasMethodWithArityInSourceHierarchy(recvFqn, mName, arity) &&
                        !sdk.hasMethodWithArityInTargetHierarchy(recvFqn, mName, arity)
                    ) {
                        val line = mc.begin.map { it.line }.orElse(1)
                        val key = "$recvFqn.$mName/$arity"
                        if (reportedMethods.add(line to key)) {
                            exec.match(RULE_VALIDATE_NO_262_ONLY_APIS, file, line).refuse(
                                "[NON_LOSSLESS_FEATURE] 26.2 SDK method '$recvFqn.$mName($arity args)' has an incompatible arity/signature in Minecraft/Fabric 26.1.2 SDK."
                            )
                            foundViolation = true
                        }
                    }
                }

                // Paired-SDK @Override verification on anonymous and named subclasses of SDK types
                val cuPkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val typeResolvers = mutableMapOf<CompilationUnit, Fabric262To2612AstResolver>()
                typeResolvers[cu] = resolver

                fun resolveParamTypeWith(
                    r: Fabric262To2612AstResolver,
                    param: com.github.javaparser.ast.body.Parameter,
                ): String? {
                    val rawType = param.type
                    val base: String? = when (rawType) {
                        is com.github.javaparser.ast.type.PrimitiveType -> rawType.type.asString()
                        is com.github.javaparser.ast.type.ArrayType -> {
                            val elem = rawType.elementType
                            val elemStr = if (elem is com.github.javaparser.ast.type.PrimitiveType) {
                                elem.type.asString()
                            } else {
                                r.resolveTypeFqn(elem)?.replace('$', '.')
                            }
                            elemStr?.let { it + "[]".repeat(rawType.arrayLevel) }
                        }
                        else -> r.resolveTypeFqn(rawType)?.replace('$', '.')
                    }
                    return if (param.isVarArgs && base != null) "$base[]" else base
                }

                fun nonSdkSupersProvideOverride(
                    nonSdkSupers: List<String>,
                    mName: String,
                    expectedParams: List<String?>,
                ): Boolean {
                    val queue = ArrayDeque<String>()
                    val visited = mutableSetOf<String>()
                    queue.addAll(nonSdkSupers)
                    while (queue.isNotEmpty() && visited.size < 64) {
                        val cur = queue.removeFirst()
                        if (!visited.add(cur)) continue
                        if (cur.startsWith("java.")) {
                            if (sdk.jdkClassHasOverridableMethod(cur.replace('.', '/'), mName, expectedParams)) {
                                return true
                            }
                            continue
                        }
                        if (SDK_PREFIXES.any { cur.startsWith(it) }) {
                            if (sdk.hasOverridableMethodInTargetHierarchy(cur, mName, expectedParams, cuPkg)) {
                                return true
                            }
                            continue
                        }
                        val td = allTypes[cur]
                        if (td == null) {
                            // Unindexed external third-party library supertype: cannot disprove it declares the override
                            return true
                        }
                        val ownerCu = td.findCompilationUnit().orElse(null)
                        val ownerResolver = if (ownerCu != null) {
                            typeResolvers.getOrPut(ownerCu) {
                                Fabric262To2612AstResolver(
                                    cu = ownerCu,
                                    allTypes = allTypes,
                                    knownTypeFqns = forbiddenTypes,
                                    sdk = sdk,
                                )
                            }
                        } else resolver
                        val ownerPkg = ownerCu?.packageDeclaration?.map { it.nameAsString }?.orElse("") ?: ""
                        val isInterface = td is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration && td.isInterface
                        for (om in td.methods) {
                            if (om.nameAsString != mName || om.parameters.size != expectedParams.size) continue
                            if (om.isStatic || om.isPrivate || om.isFinal) continue
                            val accessible = isInterface || om.isPublic || om.isProtected || ownerPkg == cuPkg
                            if (!accessible) continue
                            val omParams = om.parameters.map { resolveParamTypeWith(ownerResolver, it) }
                            val matches = expectedParams.indices.all { i ->
                                val e = expectedParams[i]
                                val a = omParams[i]
                                e == null || a == null || e == a || a == "java.lang.Object"
                            }
                            if (matches) return true
                        }
                        if (td is com.github.javaparser.ast.body.ClassOrInterfaceDeclaration) {
                            for (st in td.extendedTypes + td.implementedTypes) {
                                ownerResolver.resolveTypeFqn(st)?.replace('$', '.')?.let { queue.add(it) }
                            }
                        }
                    }
                    return false
                }

                fun checkOverrides(
                    superFqns: List<String>,
                    methods: List<com.github.javaparser.ast.body.MethodDeclaration>,
                ) {
                    val sdkSupers = superFqns.filter { fqn ->
                        SDK_PREFIXES.any { fqn.startsWith(it) } &&
                            sdk.hasClassInSourceSdk(fqn) &&
                            sdk.hasClassInTargetSdk(fqn)
                    }
                    if (sdkSupers.isEmpty()) return
                    val nonSdkSupers = superFqns.filter { fqn -> SDK_PREFIXES.none { fqn.startsWith(it) } }
                    for (md in methods) {
                        val hasOverride = md.annotations.any {
                            it.nameAsString == "Override" || it.nameAsString == "java.lang.Override"
                        }
                        if (!hasOverride) continue
                        val mName = md.nameAsString
                        val expectedParams = md.parameters.map { resolveParamTypeWith(resolver, it) }
                        val srcOwner = sdkSupers.firstOrNull {
                            sdk.hasOverridableMethodInSourceHierarchy(it, mName, expectedParams, cuPkg)
                        } ?: continue
                        val existsInAnyTargetSdk = sdkSupers.any {
                            sdk.hasOverridableMethodInTargetHierarchy(it, mName, expectedParams, cuPkg)
                        }
                        if (!existsInAnyTargetSdk && !nonSdkSupersProvideOverride(nonSdkSupers, mName, expectedParams)) {
                            val line = md.begin.map { it.line }.orElse(1)
                            val sigDesc = expectedParams.joinToString(",") { it ?: "?" }
                            val key = "override:$srcOwner.$mName($sigDesc)"
                            if (reportedMethods.add(line to key)) {
                                exec.match(RULE_VALIDATE_NO_262_ONLY_APIS, file, line).refuse(
                                    "[MISSING_TARGET_SDK] @Override method '$srcOwner.$mName($sigDesc)' does not exist with compatible descriptor and accessibility in Minecraft/Fabric 26.1.2 SDK."
                                )
                                foundViolation = true
                            }
                        }
                    }
                }
                for (oce in cu.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)) {
                    val body = oce.anonymousClassBody.orElse(null) ?: continue
                    val createdFqn = resolver.resolveTypeFqn(oce.type)?.replace('$', '.') ?: continue
                    checkOverrides(
                        listOf(createdFqn),
                        body.filterIsInstance<com.github.javaparser.ast.body.MethodDeclaration>(),
                    )
                }
                for (cid in cu.findAll(com.github.javaparser.ast.body.ClassOrInterfaceDeclaration::class.java)) {
                    val superFqns = (cid.extendedTypes + cid.implementedTypes)
                        .mapNotNull { resolver.resolveTypeFqn(it)?.replace('$', '.') }
                    if (superFqns.isNotEmpty()) {
                        checkOverrides(superFqns, cid.methods)
                    }
                }

                // Paired-SDK field verification on shared SDK classes (e.g., 26.2-only ParticleTypes/Blocks/Items fields)
                fun checkSdkField(ownerFqn: String, fieldName: String, line: Int) {
                    if (SDK_PREFIXES.none { ownerFqn.startsWith(it) }) return
                    if (!sdk.hasClassInSourceSdk(ownerFqn) || !sdk.hasClassInTargetSdk(ownerFqn)) return
                    if (sdk.hasFieldInSourceHierarchy(ownerFqn, fieldName) &&
                        !sdk.hasFieldInTargetHierarchy(ownerFqn, fieldName)
                    ) {
                        val key = "field:$ownerFqn.$fieldName"
                        if (reportedMethods.add(line to key)) {
                            exec.match(RULE_VALIDATE_NO_262_ONLY_APIS, file, line).refuse(
                                "[MISSING_TARGET_SDK] 26.2-only SDK field '$ownerFqn.$fieldName' does not exist in Minecraft/Fabric 26.1.2 SDK."
                            )
                            foundViolation = true
                        }
                    }
                }
                for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                    if (resolver.resolveStaticTypeExpr(fa) != null) continue
                    val ownerFqn = (resolver.resolveStaticTypeExpr(fa.scope) ?: resolver.resolveExprType(fa.scope))
                        ?.replace('$', '.')
                        ?: continue
                    checkSdkField(ownerFqn, fa.nameAsString, fa.begin.map { it.line }.orElse(1))
                }
                for (ne in cu.findAll(com.github.javaparser.ast.expr.NameExpr::class.java)) {
                    val parent = ne.parentNode.orElse(null)
                    if (parent is FieldAccessExpr && parent.scope === ne) continue
                    if (parent is MethodCallExpr && parent.scope.orElse(null) === ne) continue
                    if (resolver.findDeclaredVariableType(ne, ne.nameAsString) != null) continue
                    val ownerFqn = resolver.staticImportOwnerFor(ne.nameAsString)?.replace('$', '.') ?: continue
                    checkSdkField(ownerFqn, ne.nameAsString, ne.begin.map { it.line }.orElse(1))
                }
            }
        }

        val notes = if (!foundViolation && parsed.size == info.allJavaFiles.size) {
            exec.match(RULE_VALIDATE_NO_262_ONLY_APIS, root, 1).accept()
            listOf(
                ReportNote(
                    "Validation",
                    "Verified zero 26.2-only or unmigrated imports/references across ${info.allJavaFiles.size} Java files (sdkPairPresent=${sdk.sdkPair != null})."
                )
            )
        } else emptyList()

        val result = exec.recordIn(
            PassResult(
                name,
                emptyList(),
                notes = notes,
                registeredRuleIds = registeredRuleIds,
            )
        )
        try {
            if (result.refusals.isNotEmpty() || result.errors.isNotEmpty()) {
                sdk.hasPriorRefusal = true
            } else if (sdk.deferFlush && write && !sdk.hasPriorRefusal) {
                val retained = inputs.commit(sdk.stagedWrites.mapValues { it.value.toByteArray() })
                if (retained > 0) return result.copy(notes = result.notes + ReportNote(
                    "Cleanup warning", "Project committed. $retained temporary file(s) retained. See the private log."
                ))
            }
        } finally {
            sdk.discard()
        }
        return result
    }
}
