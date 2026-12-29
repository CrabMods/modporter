package com.modporter.rules.fabric1201to1192

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.ArrayInitializerExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.modporter.routes.MigrationContext
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

internal class Fabric1201To1192ValidationPass(
    private val sdk: Fabric1201To1192SdkContext,
) : Pass {
    override val name = "Fabric 1.20.1 -> 1.19.2 Validation"
    override val order = 30

    override val registeredRuleIds = setOf(
        Fabric1201To1192ProjectLayout.SOURCE_ROOTS,
        "fabric.b1201.validate-no-1201-only-apis",
        "fabric.b1201.validate-target-sdk-types",
        "fabric.b1201.validate-mixin-targets",
        "fabric.b1201.publish",
    )

    private val validatedMixinAnns = setOf(
        "Inject", "Redirect", "ModifyArg", "ModifyArgs", "ModifyVariable", "ModifyConstant",
        "Overwrite", "Invoker",
        "WrapOperation", "ModifyExpressionValue", "ModifyReturnValue", "WrapWithCondition", "WrapMethod",
    )

    private val forbiddenImports = setOf(
        "net.minecraft.registry.Registries",
        "net.minecraft.registry.RegistryKeys",
        "net.minecraft.client.gui.DrawContext",
        "net.fabricmc.fabric.api.itemgroup.v1.ItemGroupEvents",
        "net.fabricmc.fabric.api.itemgroup.v1.FabricItemGroup",
        "net.minecraft.entity.damage.DamageTypes",
        "net.minecraft.entity.damage.DamageType",
        "net.minecraft.entity.damage.DamageSources",
        "net.minecraft.block.BlockSetType",
        "net.minecraft.loot.context.LootContextParameterSet",
        "net.minecraft.registry.RegistryWrapper",
        "net.minecraft.registry.RegistryEntryLookup",
    )

    override fun isApplicable(projectDir: Path): Boolean = Fabric1201To1192ProjectLayout.isFabricProject(projectDir)

    override fun isApplicable(projectDir: Path, context: MigrationContext): Boolean =
        context.source.platform == "fabric@1.20.1" &&
            context.target.platform == "fabric@1.19.2" &&
            isApplicable(projectDir)

    override fun analyze(projectDir: Path): PassResult = execute(projectDir, write = false)
    override fun apply(projectDir: Path): PassResult = execute(projectDir, write = true)

    private fun isSdkNamespace(fqn: String): Boolean =
        fqn.startsWith("net.minecraft.") || fqn.startsWith("com.mojang.blaze3d.") || fqn.startsWith("net.fabricmc.fabric.")

    private fun execute(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.toAbsolutePath().normalize()
        val info = try {
            Fabric1201To1192ProjectLayout.inspect(root, sdk.inputs(root))
        } catch (invalid: Fabric1201To1192ProjectLayout.UnsupportedRoots) {
            return invalid.refuse(this, sdk)
        }
        val execution = RuleExecution()

        val srcDir = root.resolve("src")
        if (Files.isDirectory(srcDir)) {
            val ktFiles = Files.walk(srcDir).use { s ->
                s.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".kt") }.sorted().toList()
            }
            for (kt in ktFiles) {
                execution.match("fabric.b1201.validate-no-1201-only-apis", kt, 1).refuse(
                    "[UNSUPPORTED_LOADER_API] Kotlin mod source '${root.relativize(kt)}' is unsupported by the Java AST backport pass."
                )
            }
            if (ktFiles.isNotEmpty()) {
                sdk.hasPriorRefusal = true
                sdk.clearStagedWrites()
                return execution.recordIn(PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)).relativeLocations(root)
            }
        }

        val parser = JavaParser(
            ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
        )
        val parsed = linkedMapOf<Path, CompilationUnit>()
        for (file in info.allJavaFiles) {
            val sourceText = sdk.readEffectiveText(file)
            val result = parser.parse(sourceText)
            if (!result.isSuccessful || result.result.isEmpty) {
                execution.match("fabric.b1201.validate-no-1201-only-apis", file, 1).refuse(
                    "[NON_LOSSLESS_FEATURE] Failed to parse Java 17 AST during validation."
                )
                continue
            }
            parsed[file] = result.result.get()
        }
        val allTypes = Fabric1201To1192AstResolver.collectProjectTypes(parsed)
        val table = sdk.mappingTable
        val targetClasses = table.targetClasses
        val deletedMovedImports = sdk.classRenames.keys
        val validationKnownTypes = forbiddenImports + deletedMovedImports + targetClasses +
            table.sourceMinecraftClasses + table.sourceHierarchy.keys

        var hadFailure = false
        for ((file, cu) in parsed) {
            val resolver = Fabric1201To1192AstResolver(
                cu = cu,
                allTypes = allTypes,
                knownMethodReturnTypes = Fabric1201To1192AstResolver.YARN_1201_METHOD_RETURNS,
                knownFieldTypes = Fabric1201To1192AstResolver.YARN_1201_FIELD_TYPES,
                hierarchyParents = Fabric1201To1192AstResolver.YARN_1201_HIERARCHY,
                symbolSolverActive = false,
                knownTypeFqns = validationKnownTypes,
            )
            for (imp in cu.imports) {
                val fqn = imp.nameAsString
                val line = imp.begin.map { it.line }.orElse(1)
                if (imp.isAsterisk) {
                    if (fqn == "net.minecraft.item.trim" || fqn == "net.minecraft.resource.featuretoggle" ||
                        fqn in forbiddenImports || fqn in deletedMovedImports
                    ) {
                        hadFailure = true
                        execution.match("fabric.b1201.validate-no-1201-only-apis", file, line).refuse(
                            "[NON_LOSSLESS_FEATURE] 1.20.1-only or unmigrated wildcard import remains after backport: $fqn.*"
                        )
                    }
                    continue
                }
                if (imp.isStatic) {
                    val owner = fqn.substringBeforeLast('.', "")
                    if (owner in forbiddenImports || owner in deletedMovedImports ||
                        owner.startsWith("net.minecraft.item.trim.") || owner.startsWith("net.minecraft.resource.featuretoggle.")
                    ) {
                        hadFailure = true
                        execution.match("fabric.b1201.validate-no-1201-only-apis", file, line).refuse(
                            "[NON_LOSSLESS_FEATURE] 1.20.1-only or unmigrated static import remains after backport: $fqn"
                        )
                    }
                    continue
                }
                if (fqn in forbiddenImports || fqn in deletedMovedImports || fqn.startsWith("net.minecraft.item.trim.") || fqn.startsWith("net.minecraft.resource.featuretoggle.")) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-no-1201-only-apis", file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.20.1-only or unmigrated import remains after backport: $fqn"
                    )
                } else if (targetClasses.isNotEmpty() && isSdkNamespace(fqn) && fqn !in targetClasses && fqn !in allTypes) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-target-sdk-types", file, line).refuse(
                        "[MISSING_TARGET_SDK] Mapped Minecraft/Fabric type '$fqn' does not exist in target Fabric 1.19.2 Yarn SDK."
                    )
                }
            }
            for (t in cu.findAll(ClassOrInterfaceType::class.java)) {
                val parent = t.parentNode.orElse(null)
                if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === t) continue
                val fqn = resolver.resolveTypeFqn(t)?.replace('$', '.') ?: continue
                if (fqn in allTypes) continue
                val line = t.begin.map { it.line }.orElse(1)
                if (fqn in forbiddenImports || fqn in deletedMovedImports ||
                    fqn.startsWith("net.minecraft.item.trim.") || fqn.startsWith("net.minecraft.resource.featuretoggle.")
                ) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-no-1201-only-apis", file, line).refuse(
                        "[NON_LOSSLESS_FEATURE] 1.20.1-only type reference remains after backport: $fqn"
                    )
                } else if (targetClasses.isNotEmpty() && isSdkNamespace(fqn) && fqn !in targetClasses) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-target-sdk-types", file, line).refuse(
                        "[MISSING_TARGET_SDK] Minecraft/Fabric type '$fqn' does not exist in target Fabric 1.19.2 Yarn SDK."
                    )
                }
            }
            for (fa in cu.findAll(FieldAccessExpr::class.java)) {
                val line = fa.begin.map { it.line }.orElse(1)
                val fqn = resolver.resolveStaticTypeExpr(fa)?.replace('$', '.')
                if (fqn != null) {
                    if (fqn in forbiddenImports || fqn in deletedMovedImports) {
                        hadFailure = true
                        execution.match("fabric.b1201.validate-no-1201-only-apis", file, line).refuse(
                            "[NON_LOSSLESS_FEATURE] 1.20.1-only qualified static reference remains after backport: $fqn"
                        )
                    } else if (targetClasses.isNotEmpty() && isSdkNamespace(fqn) && fqn !in targetClasses && fqn !in allTypes) {
                        hadFailure = true
                        execution.match("fabric.b1201.validate-target-sdk-types", file, line).refuse(
                            "[MISSING_TARGET_SDK] Static type reference '$fqn' does not exist in target Fabric 1.19.2 Yarn SDK."
                        )
                    }
                    continue
                }
                val ownerFqn = resolver.resolveStaticTypeExpr(fa.scope)?.replace('$', '.') ?: continue
                if (ownerFqn in allTypes) continue
                if (targetClasses.isNotEmpty() && isSdkNamespace(ownerFqn) && ownerFqn !in targetClasses) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-target-sdk-types", file, line).refuse(
                        "[MISSING_TARGET_SDK] Static field owner '$ownerFqn' does not exist in target Fabric 1.19.2 Yarn SDK."
                    )
                } else if (table.targetFields.isNotEmpty() &&
                    isSdkNamespace(ownerFqn) &&
                    ownerFqn in targetClasses &&
                    "$ownerFqn.${fa.nameAsString}" !in targetClasses &&
                    !table.hasTargetField(ownerFqn, fa.nameAsString)
                ) {
                    hadFailure = true
                    execution.match("fabric.b1201.validate-target-sdk-types", file, line).refuse(
                        "[MISSING_TARGET_SDK] Static field '$ownerFqn.${fa.nameAsString}' does not exist in target Fabric 1.19.2 SDK bytecode."
                    )
                }
            }
            if (table.targetMethodDescriptors.isNotEmpty() || table.targetFields.isNotEmpty()) {
                if (validateMixinTargetsInCu(cu, file, resolver, table, execution)) {
                    hadFailure = true
                }
            }
        }
        val notes = if (!hadFailure && parsed.size == info.allJavaFiles.size) {
            execution.match("fabric.b1201.validate-no-1201-only-apis", root, 1).accept()
            if (targetClasses.isNotEmpty()) {
                execution.match("fabric.b1201.validate-target-sdk-types", root, 1).accept()
            }
            if (table.targetMethodDescriptors.isNotEmpty()) {
                execution.match("fabric.b1201.validate-mixin-targets", root, 1).accept()
            }
            listOf(ReportNote("Validation", "Verified zero 1.20.1-only imports, qualified/wildcard refs, missing target 1.19.2 SDK types, or broken Mixin target signatures across ${info.allJavaFiles.size} Java files."))
        } else emptyList()

        val passResult = execution.recordIn(PassResult(name, emptyList(), notes = notes, registeredRuleIds = registeredRuleIds))
        if (hadFailure || passResult.refusals.isNotEmpty() || passResult.errorCount > 0) {
            sdk.hasPriorRefusal = true
            sdk.clearStagedWrites()
        } else if (write && !sdk.hasPriorRefusal) {
            return sdk.publish(root, passResult.relativeLocations(root))
        } else if (!write) {
            sdk.clearStagedWrites()
        }
        return passResult.relativeLocations(root)
    }

    private fun isRemapDisabled(ann: AnnotationExpr): Boolean =
        ann is NormalAnnotationExpr && ann.pairs.any {
            it.nameAsString == "remap" && (it.value as? BooleanLiteralExpr)?.value == false
        }

    private fun isOptionalRequireZero(ann: AnnotationExpr): Boolean =
        ann is NormalAnnotationExpr && ann.pairs.any {
            it.nameAsString == "require" && it.value.toString().trim() == "0"
        }

    private fun extractAnnotationStringValue(ann: AnnotationExpr, key: String = "value"): String? = when (ann) {
        is SingleMemberAnnotationExpr -> if (key == "value") (ann.memberValue as? StringLiteralExpr)?.value else null
        is NormalAnnotationExpr -> (ann.pairs.firstOrNull { it.nameAsString == key }?.value as? StringLiteralExpr)?.value
        else -> null
    }

    private fun inferAccessorFieldName(methodName: String): String? {
        val rest = when {
            methodName.startsWith("get") && methodName.length > 3 -> methodName.substring(3)
            methodName.startsWith("set") && methodName.length > 3 -> methodName.substring(3)
            methodName.startsWith("is") && methodName.length > 2 -> methodName.substring(2)
            else -> return null
        }
        if (rest.length >= 2 && rest[0].isUpperCase() && rest[1].isUpperCase()) return rest
        return rest.replaceFirstChar { it.lowercaseChar() }
    }

    private fun parseMemberTarget(rawTarget: String): Pair<String, String>? {
        val clean = rawTarget.trim()
        if (clean.isEmpty() || "*" in clean || "?" in clean || "lambda$" in clean) return null
        if (clean.startsWith("L") && ";" in clean) {
            val semi = clean.indexOf(';')
            val owner = clean.substring(1, semi).replace('/', '.').replace('$', '.')
            val member = clean.substring(semi + 1)
            if (owner.isNotEmpty() && member.isNotEmpty()) return owner to member
        }
        val beforeSig = clean.substringBefore('(').substringBefore(':')
        val dotIdx = beforeSig.lastIndexOf('.')
        if (dotIdx > 0) {
            val owner = beforeSig.substring(0, dotIdx).replace('/', '.').replace('$', '.')
            val member = clean.substring(dotIdx + 1)
            if (owner.isNotEmpty() && member.isNotEmpty()) return owner to member
        }
        return null
    }

    private fun validateMixinTargetsInCu(
        cu: CompilationUnit,
        file: Path,
        resolver: Fabric1201To1192AstResolver,
        table: Fabric1201To1192MappingTable,
        execution: RuleExecution,
    ): Boolean {
        var failed = false
        for (td in cu.findAll(TypeDeclaration::class.java)) {
            val mixinAnn = td.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Mixin" } ?: continue
            if (isRemapDisabled(mixinAnn)) continue
            val allTargets = resolver.resolveMixinTargets(td).map { it.replace('$', '.') }
            if (allTargets.isEmpty()) continue
            val tdLine = td.begin.map { it.line }.orElse(1)
            if (table.targetClasses.isNotEmpty()) {
                for (tFqn in allTargets) {
                    if (isSdkNamespace(tFqn) && tFqn !in table.targetClasses) {
                        failed = true
                        execution.match("fabric.b1201.validate-mixin-targets", file, tdLine).refuse(
                            "[MISSING_TARGET_SDK] @Mixin target class '$tFqn' does not exist in target Fabric 1.19.2 SDK bytecode."
                        )
                    }
                }
            }
            val knownTargets = allTargets.filter { it in table.targetClasses }
            if (knownTargets.isEmpty()) continue

            // Validate @Shadow fields against every target class
            if (table.targetFields.isNotEmpty()) {
                for (fd in td.members.filterIsInstance<FieldDeclaration>()) {
                    val shadowAnn = fd.annotations.firstOrNull { it.nameAsString.substringAfterLast('.') == "Shadow" } ?: continue
                    if (isRemapDisabled(shadowAnn)) continue
                    val prefix = extractAnnotationStringValue(shadowAnn, "prefix") ?: "shadow$"
                    val line = fd.begin.map { it.line }.orElse(1)
                    for (v in fd.variables) {
                        val fieldName = v.nameAsString.removePrefix(prefix)
                        for (owner in knownTargets) {
                            if (!table.hasTargetField(owner, fieldName)) {
                                failed = true
                                execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                    "[NON_LOSSLESS_FEATURE] Mixin @Shadow field '$owner.$fieldName' does not exist in Fabric 1.19.2 SDK bytecode."
                                )
                            }
                        }
                    }
                }
            }

            // Validate methods: @Shadow, @Accessor, and injectors (@Inject, @Overwrite, @Invoker, MixinExtras, @At)
            for (md in td.members.filterIsInstance<MethodDeclaration>()) {
                val line = md.begin.map { it.line }.orElse(1)
                for (ann in md.annotations) {
                    val annName = ann.nameAsString.substringAfterLast('.')
                    if (isRemapDisabled(ann) || isOptionalRequireZero(ann)) continue

                    if (annName == "Shadow" && table.targetMethodDescriptors.isNotEmpty()) {
                        val prefix = extractAnnotationStringValue(ann, "prefix") ?: "shadow$"
                        val shadowName = md.nameAsString.removePrefix(prefix)
                        for (owner in knownTargets) {
                            val avail = table.lookupTargetMethodDescriptors(owner, shadowName, includeSupers = true)
                            if (avail.isEmpty()) {
                                failed = true
                                execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                    "[NON_LOSSLESS_FEATURE] Mixin @Shadow method '$owner.$shadowName' does not exist in Fabric 1.19.2 SDK bytecode."
                                )
                            } else if (avail.none { Fabric1201To1192MappingTable.countDescriptorParams(it) == md.parameters.size }) {
                                failed = true
                                execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                    "[NON_LOSSLESS_FEATURE] Mixin @Shadow method '$owner.$shadowName' expects ${md.parameters.size} parameter(s), which matches no Fabric 1.19.2 SDK overload ($avail)."
                                )
                            }
                        }
                        continue
                    }

                    if (annName == "Accessor" && table.targetFields.isNotEmpty()) {
                        val fieldName = extractAnnotationStringValue(ann, "value")
                            ?: inferAccessorFieldName(md.nameAsString)
                            ?: continue
                        for (owner in knownTargets) {
                            if (!table.hasTargetField(owner, fieldName)) {
                                failed = true
                                execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                    "[NON_LOSSLESS_FEATURE] Mixin @Accessor field '$owner.$fieldName' does not exist in Fabric 1.19.2 SDK bytecode."
                                )
                            }
                        }
                        continue
                    }

                    if (annName !in validatedMixinAnns) continue

                    if (table.targetMethodDescriptors.isNotEmpty()) {
                        val selectors: List<String> = when (annName) {
                            "Overwrite" -> listOf(md.nameAsString)
                            "Invoker" -> listOfNotNull(extractAnnotationStringValue(ann, "value"))
                            else -> {
                                val methodVal = (ann as? NormalAnnotationExpr)?.pairs?.firstOrNull { it.nameAsString == "method" }?.value
                                when (methodVal) {
                                    is StringLiteralExpr -> listOf(methodVal.value)
                                    is ArrayInitializerExpr -> methodVal.values.mapNotNull { (it as? StringLiteralExpr)?.value }
                                    else -> emptyList()
                                }
                            }
                        }
                        for (rawSel in selectors) {
                            val sel = rawSel.trim()
                            if (sel.isEmpty() || "*" in sel || "?" in sel || "lambda$" in sel) continue
                            val explicitOwnerAndMember = if (sel.startsWith("L") && ";" in sel) {
                                val semi = sel.indexOf(';')
                                val own = sel.substring(1, semi).replace('/', '.').replace('$', '.')
                                own to sel.substring(semi + 1)
                            } else null
                            val ownersToCheck = if (explicitOwnerAndMember != null) {
                                val own = explicitOwnerAndMember.first
                                if (own in table.targetClasses) listOf(own) else emptyList()
                            } else knownTargets
                            val memberPart = explicitOwnerAndMember?.second ?: sel
                            val methodName = memberPart.substringBefore('(').substringAfterLast('.')
                            if (methodName.isEmpty() || methodName == "<clinit>") continue
                            val explicitDesc = if ('(' in memberPart) memberPart.substring(memberPart.indexOf('(')) else null
                            val includeSupers = (annName == "Invoker")
                            for (owner in ownersToCheck) {
                                val avail = table.lookupTargetMethodDescriptors(owner, methodName, includeSupers = includeSupers)
                                if (explicitDesc != null) {
                                    if (explicitDesc !in avail) {
                                        failed = true
                                        execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                            "[NON_LOSSLESS_FEATURE] Mixin @$annName target '${owner}.${methodName}${explicitDesc}' does not exist in Fabric 1.19.2 SDK bytecode (available: ${avail.ifEmpty { setOf("<none>") }})."
                                        )
                                    }
                                } else if (avail.isEmpty()) {
                                    failed = true
                                    execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                        "[NON_LOSSLESS_FEATURE] Mixin @$annName target method '${owner}.${methodName}' does not exist in Fabric 1.19.2 SDK bytecode."
                                    )
                                } else if (annName == "Overwrite" || annName == "Invoker") {
                                    if (avail.none { Fabric1201To1192MappingTable.countDescriptorParams(it) == md.parameters.size }) {
                                        failed = true
                                        execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                            "[NON_LOSSLESS_FEATURE] Mixin @$annName method '${md.nameAsString}' has ${md.parameters.size} parameter(s), which matches no Fabric 1.19.2 SDK overload on '${owner}.${methodName}' ($avail)."
                                        )
                                    }
                                } else if (annName == "Inject") {
                                    val ciIdx = md.parameters.indexOfFirst { p ->
                                        val s = p.type.asString()
                                        s == "CallbackInfo" || s.startsWith("CallbackInfoReturnable") ||
                                            s.endsWith(".CallbackInfo") || s.contains(".CallbackInfoReturnable")
                                    }
                                    if (ciIdx > 0 && avail.none { Fabric1201To1192MappingTable.countDescriptorParams(it) == ciIdx }) {
                                        failed = true
                                        execution.match("fabric.b1201.validate-mixin-targets", file, line).refuse(
                                            "[NON_LOSSLESS_FEATURE] Mixin @Inject handler '${md.nameAsString}' expects $ciIdx target parameter(s) on '${owner}.${methodName}', which matches no Fabric 1.19.2 SDK overload ($avail)."
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Validate nested @At(value = "INVOKE" | "INVOKE_ASSIGN" | "INVOKE_STRING" | "FIELD", target = "...")
                    for (atAnn in ann.findAll(AnnotationExpr::class.java)) {
                        if (atAnn.nameAsString.substringAfterLast('.') != "At") continue
                        if (isRemapDisabled(atAnn)) continue
                        val atValue = extractAnnotationStringValue(atAnn, "value")?.trim() ?: continue
                        val atTarget = extractAnnotationStringValue(atAnn, "target")?.trim() ?: continue
                        val atLine = atAnn.begin.map { it.line }.orElse(line)
                        val parsedTarget = parseMemberTarget(atTarget) ?: continue
                        val (atOwner, atMember) = parsedTarget
                        if (table.targetClasses.isNotEmpty() && isSdkNamespace(atOwner) && atOwner !in table.targetClasses) {
                            failed = true
                            execution.match("fabric.b1201.validate-mixin-targets", file, atLine).refuse(
                                "[MISSING_TARGET_SDK] Mixin @At($atValue) target owner '$atOwner' does not exist in Fabric 1.19.2 SDK bytecode."
                            )
                            continue
                        }
                        if (atOwner !in table.targetClasses) continue
                        if (atValue.startsWith("INVOKE") && table.targetMethodDescriptors.isNotEmpty()) {
                            val mName = atMember.substringBefore('(')
                            if (mName.isEmpty() || mName == "<clinit>") continue
                            val mDesc = if ('(' in atMember) atMember.substring(atMember.indexOf('(')) else null
                            val avail = table.lookupTargetMethodDescriptors(atOwner, mName, includeSupers = true)
                            if (mDesc != null && mDesc !in avail) {
                                failed = true
                                execution.match("fabric.b1201.validate-mixin-targets", file, atLine).refuse(
                                    "[NON_LOSSLESS_FEATURE] Mixin @At($atValue) target '$atOwner.$mName$mDesc' does not exist in Fabric 1.19.2 SDK bytecode (available: ${avail.ifEmpty { setOf("<none>") }})."
                                )
                            } else if (mDesc == null && avail.isEmpty()) {
                                failed = true
                                execution.match("fabric.b1201.validate-mixin-targets", file, atLine).refuse(
                                    "[NON_LOSSLESS_FEATURE] Mixin @At($atValue) target method '$atOwner.$mName' does not exist in Fabric 1.19.2 SDK bytecode."
                                )
                            }
                        } else if (atValue == "FIELD" && table.targetFields.isNotEmpty()) {
                            val fName = atMember.substringBefore(':')
                            val fDesc = if (':' in atMember) atMember.substringAfter(':') else null
                            if (fName.isEmpty()) continue
                            if (!table.hasTargetField(atOwner, fName)) {
                                failed = true
                                execution.match("fabric.b1201.validate-mixin-targets", file, atLine).refuse(
                                    "[NON_LOSSLESS_FEATURE] Mixin @At(FIELD) target field '$atOwner.$fName' does not exist in Fabric 1.19.2 SDK bytecode."
                                )
                            } else if (fDesc != null) {
                                val actualDesc = table.lookupTargetFieldDescriptor(atOwner, fName)
                                if (actualDesc != null && actualDesc != fDesc) {
                                    failed = true
                                    execution.match("fabric.b1201.validate-mixin-targets", file, atLine).refuse(
                                        "[NON_LOSSLESS_FEATURE] Mixin @At(FIELD) target '$atOwner.$fName:$fDesc' does not match Fabric 1.19.2 SDK descriptor '$actualDesc'."
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        return failed
    }
}
