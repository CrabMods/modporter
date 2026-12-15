package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.BreakStmt
import com.github.javaparser.ast.stmt.ContinueStmt
import com.github.javaparser.ast.stmt.DoStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.stmt.SwitchStmt
import com.github.javaparser.ast.stmt.WhileStmt
import com.github.javaparser.ast.type.VoidType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/** Final FML normalization pass: updates @Mod version ranges and wraps non-void @SubscribeEvent handlers. */
internal class Forge189To1122FmlPass : ProjectScopedPass {
    override val name = "Forge 1.8.9 -> 1.12.2 FML metadata & event bridge"
    override val order = 120

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        val changes = mutableListOf<Change>()
        val writes = linkedMapOf<Path, String>()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))

        val allFiles = Forge189JavaLayout.javaFiles(project)
        val modelMarkers = listOf(
            "LegacyModels.addVariantName(",
            "LegacyModels.registerItemMesh(",
            "LegacyModels.registerItemModel(",
            "ModelBakery.registerItemVariants(",
            "LegacyModels.itemModelMesher("
        )
        val earlyClientEvents = setOf(
            "ModelBakeEvent",
            "TextureStitchEvent",
            "TextureStitchEvent.Pre",
            "TextureStitchEvent.Post",
            "ModelRegistryEvent"
        )
        var legacyModelsFqn: String? = null
        val modelRegMethods = HashSet<String>()
        val itemBlockRegMethods = HashSet<Pair<String, String>>()
        val modIdConstTargets = HashSet<Pair<String?, String>>()
        val earlyClientEventClasses = HashSet<String>()
        val candidateRegMethods = mutableListOf<Triple<String, String, String>>()
        for (file in allFiles) {
            val text = Files.readString(file)
            if (file.fileName.toString() == "LegacyModels.java") {
                val pkg = Regex("""(?m)^\s*package\s+([\w.]+)\s*;""").find(text)?.groupValues?.get(1)
                if (pkg != null && pkg.endsWith(".modporter1122")) {
                    legacyModelsFqn = "$pkg.LegacyModels"
                }
                continue
            }
            val hasModelMarker = modelMarkers.any { it in text }
            val hasItemBlockRegMarker = "LegacyGameRegistry.registerItem(" in text || "LegacyGameRegistry.registerBlock(" in text
            if ("@Mod" !in text && !hasModelMarker && !hasItemBlockRegMarker && "@SubscribeEvent" !in text && "EVENT_BUS" !in text) continue
            val cu = parser.parse(text).result.orElse(null) ?: continue
            if ("@Mod" in text) {
                for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                    if (ann.nameAsString !in setOf("Mod", "net.minecraftforge.fml.common.Mod")) continue
                    val v = ann.pairs.firstOrNull { it.nameAsString == "modid" }?.value ?: continue
                    when (v) {
                        is FieldAccessExpr -> {
                            val clsHint = (v.scope as? NameExpr)?.nameAsString ?: (v.scope as? FieldAccessExpr)?.nameAsString
                            modIdConstTargets += clsHint to v.nameAsString
                        }
                        is NameExpr -> {
                            val encl = ann.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.nameAsString
                            modIdConstTargets += encl to v.nameAsString
                        }
                    }
                }
            }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val directRegNames = cls.methods.filter { m ->
                    m.body.isPresent && m.body.get().toString().let { b ->
                        "LegacyGameRegistry.registerItem(" in b || "LegacyGameRegistry.registerBlock(" in b
                    }
                }.mapTo(HashSet()) { it.nameAsString }
                for (m in cls.methods) {
                    val isSub = m.annotations.any { it.nameAsString == "SubscribeEvent" || it.nameAsString.endsWith(".SubscribeEvent") }
                    if (isSub && m.parameters.size == 1) {
                        val t = m.getParameter(0).type.asString()
                        if (earlyClientEvents.any { t == it || t.endsWith(".$it") }) {
                            earlyClientEventClasses += cls.nameAsString
                        }
                    }
                    if (m.parameters.isEmpty() && m.body.isPresent) {
                        val isHandler = isSub || m.annotations.any {
                            it.nameAsString == "EventHandler" || it.nameAsString.endsWith(".EventHandler")
                        }
                        if (!isHandler) {
                            val mBodyText = m.body.get().toString()
                            val hasDirectReg = "LegacyGameRegistry.registerItem(" in mBodyText ||
                                "LegacyGameRegistry.registerBlock(" in mBodyText
                            val callsDirectReg = directRegNames.any { regName ->
                                m.body.get().findAll(MethodCallExpr::class.java).any { c ->
                                    c.nameAsString == regName && c.scope.map { it.toString() == "this" }.orElse(true)
                                }
                            }
                            val hasLaterInitWork = "EntityRegistry" in mBodyText || "getRenderManager(" in mBodyText ||
                                "getRenderItem(" in mBodyText || "addRecipe(" in mBodyText
                            if ((hasDirectReg || callsDirectReg) && !hasLaterInitWork) {
                                itemBlockRegMethods += cls.nameAsString to m.nameAsString
                            }
                        }
                        for (es in m.body.get().findAll(ExpressionStmt::class.java)) {
                            val call = es.expression as? MethodCallExpr ?: continue
                            if (call.nameAsString == "register" && call.arguments.size == 1 &&
                                call.scope.orElse(null)?.toString()?.endsWith("EVENT_BUS") == true) {
                                val target = when (val arg = call.getArgument(0)) {
                                    is ThisExpr -> cls.nameAsString
                                    is ObjectCreationExpr -> if (arg.arguments.isEmpty()) arg.type.nameAsString else null
                                    else -> null
                                }
                                if (target != null) candidateRegMethods += Triple(cls.nameAsString, m.nameAsString, target)
                            }
                        }
                    }
                }
            }
            if (!hasModelMarker) continue
            for (m in cu.findAll(MethodDeclaration::class.java)) {
                val isEventHandler = m.annotations.any {
                    it.nameAsString == "EventHandler" || it.nameAsString.endsWith(".EventHandler")
                }
                // Value-returning queries must run synchronously. A model lookup
                // in a getter does not turn it into a registration callback.
                if (isEventHandler || !m.type.isVoidType) continue
                val body = m.body.orElse(null) ?: continue
                val bodyText = body.toString()
                if (modelMarkers.any { it in bodyText }) {
                    modelRegMethods.add(m.nameAsString)
                }
            }
        }
        val earlyClientRegMethods = candidateRegMethods
            .filter { it.third in earlyClientEventClasses }
            .mapTo(HashSet()) { it.first to it.second }

        val depModIdRegex = Regex("""\b((?:(?:required|optional)-)?(?:before|after):)([A-Za-z0-9_.-]+)""")

        for (file in allFiles) {
            val source = Files.readString(file)
            val hasConstTarget = modIdConstTargets.any { (clsName, fieldName) ->
                fieldName in source && (clsName == null || clsName in source)
            }
            val hasEarlyRegTarget = earlyClientRegMethods.any { (clsName, methodName) ->
                methodName in source && clsName in source
            }
            val hasDeferredRenderTarget = legacyModelsFqn != null && modelRegMethods.isNotEmpty() &&
                ("getRenderManager(" in source || "entityRenderMap" in source ||
                    "getModelManager(" in source || "getBlockModelShapes(" in source)
            val hasIModelDefaultNull = "IModel" in source && "getDefaultState" in source && "return null" in source
            val hasRemovedGuiTexture = "textures/gui/achievement/achievement_background.png" in source
            if ("@Mod" !in source && "@SubscribeEvent" !in source && "EventHandler" !in source &&
                "Optional." !in source && "fml.common.Optional" !in source && !hasConstTarget && "EVENT_BUS" !in source &&
                !hasEarlyRegTarget && !hasDeferredRenderTarget && !hasIModelDefaultNull && !hasRemovedGuiTexture) continue
            val parsed = parser.parse(source)
            val cu = parsed.result.orElse(null) ?: continue
            val rightShift = cu.findAll(BinaryExpr::class.java).any {
                it.operator == BinaryExpr.Operator.SIGNED_RIGHT_SHIFT || it.operator == BinaryExpr.Operator.UNSIGNED_RIGHT_SHIFT
            }
            if (!rightShift) LexicalPreservingPrinter.setup(cu)
            val relative = project.relativize(file)
            var modified = false

            // 1. @Mod normalization (acceptedMinecraftVersions, lowercase modid & dependencies), @Mod.Instance, and @Optional
            val importsOptionalMethod = cu.imports.any {
                it.nameAsString == "net.minecraftforge.fml.common.Optional.Method" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common.Optional")
            }
            val importsOptionalInterface = cu.imports.any {
                it.nameAsString == "net.minecraftforge.fml.common.Optional.Interface" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraftforge.fml.common.Optional")
            }
            for (ann in cu.findAll(NormalAnnotationExpr::class.java)) {
                when {
                    ann.nameAsString in setOf("Mod", "net.minecraftforge.fml.common.Mod") -> {
                        val verPair = ann.pairs.firstOrNull { it.nameAsString == "acceptedMinecraftVersions" }
                        val verLit = verPair?.value as? StringLiteralExpr
                        if (verLit != null && "1.8.9" in verLit.asString() && "1.12.2" !in verLit.asString()) {
                            val prev = verLit.asString()
                            verLit.replace(StringLiteralExpr("[1.12.2]"))
                            changes += Change(relative, ann.begin.map { it.line }.orElse(1),
                                "Update @Mod acceptedMinecraftVersions to [1.12.2]", prev, "[1.12.2]", Confidence.HIGH, "forge189-1122-mod-mcversion")
                            modified = true
                        }
                        val idPair = ann.pairs.firstOrNull { it.nameAsString == "modid" }
                        val idLit = idPair?.value as? StringLiteralExpr
                        if (idLit != null && idLit.asString() != idLit.asString().lowercase()) {
                            val prev = idLit.asString()
                            val next = prev.lowercase()
                            idLit.replace(StringLiteralExpr(next))
                            changes += Change(relative, ann.begin.map { it.line }.orElse(1),
                                "Lowercase @Mod modid for 1.12.2", prev, next, Confidence.HIGH, "forge189-1122-mod-id-lowercase")
                            modified = true
                        }
                        val depPair = ann.pairs.firstOrNull { it.nameAsString == "dependencies" }
                        if (depPair != null) {
                            val literals = buildList {
                                (depPair.value as? StringLiteralExpr)?.let { add(it) }
                                addAll(depPair.value.findAll(StringLiteralExpr::class.java))
                            }.distinct()
                            for (lit in literals) {
                                val prev = lit.asString()
                                val next = depModIdRegex.replace(prev) { m ->
                                    "${m.groupValues[1]}${m.groupValues[2].lowercase()}"
                                }
                                if (next != prev) {
                                    lit.replace(StringLiteralExpr(next))
                                    changes += Change(relative, lit.begin.map { it.line }.orElse(1),
                                        "Lowercase dependency modid in @Mod dependencies", prev, next, Confidence.HIGH, "forge189-1122-mod-deps-lowercase")
                                    modified = true
                                }
                            }
                        }
                    }
                    ann.nameAsString in setOf("Mod.Instance", "net.minecraftforge.fml.common.Mod.Instance", "Instance") -> {
                        val instLit = ann.pairs.firstOrNull { it.nameAsString == "value" }?.value as? StringLiteralExpr
                        if (instLit != null && instLit.asString().isNotEmpty() && instLit.asString() != instLit.asString().lowercase()) {
                            val prev = instLit.asString()
                            val next = prev.lowercase()
                            instLit.replace(StringLiteralExpr(next))
                            changes += Change(relative, ann.begin.map { it.line }.orElse(1),
                                "Lowercase @Mod.Instance modid", prev, next, Confidence.HIGH, "forge189-1122-mod-instance-lowercase")
                            modified = true
                        }
                    }
                    ann.nameAsString.endsWith("Optional.Interface") ||
                        ann.nameAsString.endsWith("Optional.Method") ||
                        (ann.nameAsString == "Method" && importsOptionalMethod) ||
                        (ann.nameAsString == "Interface" && importsOptionalInterface) -> {
                        val optLit = ann.pairs.firstOrNull { it.nameAsString == "modid" }?.value as? StringLiteralExpr
                        if (optLit != null) {
                            val prev = optLit.asString()
                            if (prev != prev.lowercase() && '|' !in prev && !prev.endsWith("API")) {
                                val next = prev.lowercase()
                                optLit.replace(StringLiteralExpr(next))
                                changes += Change(relative, ann.begin.map { it.line }.orElse(1),
                                    "Lowercase @Optional modid for 1.12.2", prev, next, Confidence.HIGH, "forge189-1122-optional-modid-lowercase")
                                modified = true
                            }
                        }
                    }
                }
            }
            for (ann in cu.findAll(SingleMemberAnnotationExpr::class.java)) {
                if (ann.nameAsString in setOf("Mod.Instance", "net.minecraftforge.fml.common.Mod.Instance", "Instance")) {
                    val lit = ann.memberValue as? StringLiteralExpr ?: continue
                    val prev = lit.asString()
                    if (prev.isNotEmpty() && prev != prev.lowercase()) {
                        val next = prev.lowercase()
                        lit.replace(StringLiteralExpr(next))
                        changes += Change(relative, ann.begin.map { it.line }.orElse(1),
                            "Lowercase @Mod.Instance modid", prev, next, Confidence.HIGH, "forge189-1122-mod-instance-lowercase")
                        modified = true
                    }
                }
            }

            // 2. Strip obsolete @Mod.EventHandler from FMLMissingMappingsEvent bridges (LegacyMissingMappingsEvent), and lowercase @Mod modid constants
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                for (fd in cls.fields) {
                    if (!fd.isStatic || !fd.isFinal) continue
                    for (v in fd.variables) {
                        if ((cls.nameAsString to v.nameAsString) !in modIdConstTargets && (null to v.nameAsString) !in modIdConstTargets) continue
                        val init = v.initializer.orElse(null) as? StringLiteralExpr ?: continue
                        val prev = init.asString()
                        if (prev != prev.lowercase()) {
                            val next = prev.lowercase()
                            init.replace(StringLiteralExpr(next))
                            changes += Change(relative, v.begin.map { it.line }.orElse(1),
                                "Lowercase constant field used by @Mod modid", prev, next, Confidence.HIGH, "forge189-1122-mod-id-const-lowercase")
                            modified = true
                        }
                    }
                }
                for (method in cls.methods.toList()) {
                    val handlerAnn = method.annotations.firstOrNull {
                        it.nameAsString == "EventHandler" || it.nameAsString.endsWith(".EventHandler")
                    }
                    if (handlerAnn != null && method.parameters.size == 1 &&
                        method.getParameter(0).type.asString().endsWith("LegacyMissingMappingsEvent")) {
                        handlerAnn.remove()
                        changes += Change(relative, method.begin.map { it.line }.orElse(1),
                            "Remove obsolete @Mod.EventHandler on LegacyMissingMappingsEvent handler",
                            handlerAnn.toString(), "", Confidence.HIGH, "forge189-1122-legacy-missing-mappings")
                        modified = true
                    }
                    val subAnn = method.annotations.firstOrNull {
                        it.nameAsString == "SubscribeEvent" || it.nameAsString.endsWith(".SubscribeEvent")
                    } ?: continue
                    if (method.parameters.size != 1) continue
                    val handlerMethod = if (!method.type.isVoidType) {
                        val wrapperName = "${method.nameAsString}__modporterEvent"
                        if (cls.methods.any { it.nameAsString == wrapperName }) continue
                        val annCopy = subAnn.clone()
                        subAnn.remove()
                        val wrapper = MethodDeclaration()
                        wrapper.setPublic(true)
                        wrapper.setStatic(method.isStatic)
                        wrapper.setType(VoidType())
                        wrapper.setName(wrapperName)
                        wrapper.addAnnotation(annCopy)
                        val p = method.getParameter(0)
                        wrapper.addParameter(p.type.clone(), p.nameAsString)
                        val delegateCall = MethodCallExpr(null, method.nameAsString, NodeList<Expression>(NameExpr(p.nameAsString)))
                        wrapper.setBody(BlockStmt(NodeList(ExpressionStmt(delegateCall))))
                        cls.addMember(wrapper)
                        changes += Change(relative, method.begin.map { it.line }.orElse(1),
                            "Wrap non-void @SubscribeEvent method in void bridge", method.declarationAsString, wrapper.declarationAsString,
                            Confidence.HIGH, "forge189-1122-subscribe-void")
                        modified = true
                        wrapper
                    } else {
                        method
                    }
                    val hasSideOnly = cls.annotations.any {
                        it.nameAsString == "SideOnly" || it.nameAsString.endsWith(".SideOnly")
                    } || handlerMethod.annotations.any {
                        it.nameAsString == "SideOnly" || it.nameAsString.endsWith(".SideOnly")
                    }
                    if (!hasSideOnly && handlerMethod.parameters.size == 1) {
                        val rawParamType = handlerMethod.getParameter(0).type.asString().substringBefore('<')
                        val hasNonForgeTooltipImport = cu.imports.any {
                            !it.isStatic && !it.isAsterisk &&
                                it.nameAsString.endsWith(".ItemTooltipEvent") &&
                                it.nameAsString != "net.minecraftforge.event.entity.player.ItemTooltipEvent"
                        }
                        val isClientOnlyEvent =
                            ((rawParamType == "ItemTooltipEvent" && !hasNonForgeTooltipImport) ||
                                rawParamType == "net.minecraftforge.event.entity.player.ItemTooltipEvent") ||
                                rawParamType.startsWith("net.minecraftforge.client.event.") ||
                                cu.imports.any {
                                    !it.isStatic && it.nameAsString.startsWith("net.minecraftforge.client.event.") &&
                                        (it.isAsterisk || it.nameAsString.endsWith("." + rawParamType.substringBefore('.')))
                                }
                        if (isClientOnlyEvent) {
                            handlerMethod.addAnnotation(
                                StaticJavaParser.parseAnnotation("@net.minecraftforge.fml.relauncher.SideOnly(net.minecraftforge.fml.relauncher.Side.CLIENT)")
                            )
                            changes += Change(
                                relative,
                                handlerMethod.begin.map { it.line }.orElse(1),
                                "Annotate client-only @SubscribeEvent handler with @SideOnly(Side.CLIENT)",
                                handlerMethod.nameAsString,
                                "@SideOnly(Side.CLIENT) ${handlerMethod.nameAsString}",
                                Confidence.HIGH,
                                "forge189-1122-client-event-sideonly"
                            )
                            modified = true
                        }
                    }
                    if (handlerMethod.type.isVoidType && handlerMethod.parameters.size == 1 && handlerMethod.body.isPresent) {
                        val p = handlerMethod.getParameter(0)
                        val pType = p.type.asString()
                        val origBodyText = method.body.map { it.toString() }.orElse("")
                        val handlerBody = handlerMethod.body.get()
                        val handlerText = handlerBody.toString()
                        if ((pType == "FillBucketEvent" || pType.endsWith(".FillBucketEvent")) &&
                            "getTarget()" in origBodyText &&
                            "getTarget() == null" !in handlerText &&
                            "getTarget() != null" !in handlerText) {
                            val guardStmt = StaticJavaParser.parseStatement("if (${p.nameAsString}.getTarget() == null) { return; }")
                            handlerBody.addStatement(0, guardStmt)
                            changes += Change(relative, method.begin.map { it.line }.orElse(1),
                                "Guard 1.8.9 FillBucketEvent handler against nullable 1.12.2 target",
                                "", guardStmt.toString(), Confidence.HIGH, "forge189-1122-fill-bucket-null-target")
                            modified = true
                        }
                    }
                }
                val erasedGroups = cls.methods.filter { m ->
                    m.annotations.any { it.nameAsString == "SubscribeEvent" || it.nameAsString.endsWith(".SubscribeEvent") } &&
                        m.parameters.size == 1 &&
                        m.getParameter(0).type.let { it is com.github.javaparser.ast.type.ClassOrInterfaceType && it.typeArguments.isPresent }
                }.groupBy { m ->
                    val rawParam = m.getParameter(0).type.asString().substringBefore('<').substringAfterLast('.')
                    m.nameAsString to rawParam
                }
                if (erasedGroups.values.any { it.size > 1 }) {
                    val usedNames = cls.methods.mapTo(HashSet()) { it.nameAsString }
                    val directCalls = cls.findAll(MethodCallExpr::class.java).mapTo(HashSet()) { it.nameAsString }
                    for (group in erasedGroups.values) {
                        if (group.size <= 1) continue
                        for (m in group.drop(1)) {
                            if (m.nameAsString in directCalls) continue
                            val cit = m.getParameter(0).type as com.github.javaparser.ast.type.ClassOrInterfaceType
                            val typeArg = cit.typeArguments.orElse(null)?.firstOrNull()?.asString()?.substringBefore('<')?.substringAfterLast('.') ?: "Arg"
                            var candidate = "${m.nameAsString}__${typeArg}"
                            var idx = 2
                            while (candidate in usedNames) {
                                candidate = "${m.nameAsString}__${typeArg}_$idx"
                                idx++
                            }
                            usedNames += candidate
                            val prev = m.nameAsString
                            m.setName(candidate)
                            changes += Change(
                                relative,
                                m.begin.map { it.line }.orElse(1),
                                "Disambiguate overloaded @SubscribeEvent handler after generic type erasure",
                                prev,
                                candidate,
                                Confidence.HIGH,
                                "forge189-1122-subscribe-erasure-clash"
                            )
                            modified = true
                        }
                    }
                }

                // 3. Promote 0-arg init-phase item model/variant registration calls into preInit ModelRegistryEvent listener
                val hasModAnnotation = cls.annotations.any {
                    it.nameAsString == "Mod" || it.nameAsString == "net.minecraftforge.fml.common.Mod"
                }
                if (hasModAnnotation && legacyModelsFqn != null && modelRegMethods.isNotEmpty()) {
                    fun eventHandlerFor(suffix: String): MethodDeclaration? = cls.methods.firstOrNull { m ->
                        val hasEh = m.annotations.any { it.nameAsString == "EventHandler" || it.nameAsString.endsWith(".EventHandler") }
                        hasEh && m.parameters.size == 1 && m.getParameter(0).type.asString().endsWith(suffix) && m.body.isPresent
                    }
                    val preInitMethod = eventHandlerFor("FMLPreInitializationEvent")
                    val initMethod = eventHandlerFor("FMLInitializationEvent")
                    if (preInitMethod != null && initMethod != null) {
                        val preBody = preInitMethod.body.get()
                        val initBody = initMethod.body.get()
                        if ("onModelRegistry(" !in preBody.toString()) {
                            val preParam = preInitMethod.getParameter(0).nameAsString
                            val initLocals = HashSet<String>()
                            initLocals.add(initMethod.getParameter(0).nameAsString)
                            initBody.findAll(VariableDeclarator::class.java).forEach { initLocals.add(it.nameAsString) }
                            val toPromoteModels = mutableListOf<Pair<Int, ExpressionStmt>>()
                            for ((idx, stmt) in initBody.statements.withIndex()) {
                                val exprStmt = stmt as? ExpressionStmt ?: continue
                                val call = exprStmt.expression as? MethodCallExpr ?: continue
                                if (call.nameAsString !in modelRegMethods || !call.arguments.isEmpty()) continue
                                val scopeRoot = call.scope.orElse(null)?.let { s ->
                                    generateSequence(s) { (it as? FieldAccessExpr)?.scope }.lastOrNull()
                                }
                                if (scopeRoot is NameExpr && scopeRoot.nameAsString in initLocals) continue
                                toPromoteModels += idx to exprStmt
                            }
                            if (toPromoteModels.isNotEmpty()) {
                                val lastModelIdx = toPromoteModels.maxOf { it.first }
                                val toPromoteItemRegs = mutableListOf<ExpressionStmt>()
                                for (idx in 0 until lastModelIdx) {
                                    val exprStmt = initBody.statements[idx] as? ExpressionStmt ?: continue
                                    val call = exprStmt.expression as? MethodCallExpr ?: continue
                                    if (!call.arguments.isEmpty()) continue
                                    val scopeExpr = call.scope.orElse(null)
                                    val scopeRoot = scopeExpr?.let { s ->
                                        generateSequence(s) { (it as? FieldAccessExpr)?.scope }.lastOrNull()
                                    }
                                    if (scopeRoot is NameExpr && scopeRoot.nameAsString in initLocals) continue
                                    val ownerSimple = when (scopeExpr) {
                                        is NameExpr -> scopeExpr.nameAsString
                                        is FieldAccessExpr -> scopeExpr.nameAsString
                                        null -> cls.nameAsString
                                        else -> continue
                                    }
                                    if ((ownerSimple to call.nameAsString) in itemBlockRegMethods) {
                                        toPromoteItemRegs += exprStmt
                                    }
                                }
                                for (exprStmt in toPromoteItemRegs) {
                                    val stmtText = exprStmt.toString().trim()
                                    val lineNum = exprStmt.begin.map { it.line }.orElse(1)
                                    val cloned = exprStmt.clone()
                                    exprStmt.remove()
                                    if (stmtText !in preBody.toString()) {
                                        preBody.addStatement(cloned)
                                    }
                                    changes += Change(
                                        relative,
                                        lineNum,
                                        "Promote init-phase item/block registration before ModelRegistryEvent",
                                        stmtText,
                                        stmtText,
                                        Confidence.HIGH,
                                        "forge189-1122-promote-init-item-reg"
                                    )
                                    modified = true
                                }
                                for ((_, exprStmt) in toPromoteModels) {
                                    val callText = exprStmt.expression.toString()
                                    val lineNum = exprStmt.expression.begin.map { it.line }.orElse(1)
                                    exprStmt.remove()
                                    val hookStmt = StaticJavaParser.parseStatement(
                                        """
                                        if ($preParam.getSide().isClient()) {
                                            $legacyModelsFqn.onModelRegistry(new Runnable() {
                                                @Override
                                                public void run() {
                                                    $callText;
                                                }
                                            });
                                        }
                                        """.trimIndent()
                                    )
                                    preBody.addStatement(hookStmt)
                                    changes += Change(relative, lineNum,
                                        "Promote init-phase item model/variant registration into ModelRegistryEvent",
                                        callText, hookStmt.toString(), Confidence.HIGH, "forge189-1122-model-registry-event")
                                    modified = true
                                }
                            }
                        }
                    }
                }

                // 3b. Inside promoted ModelRegistryEvent helpers (and their transitive 0-arg helpers), defer RenderManager / ModelManager statements
                if (legacyModelsFqn != null && modelRegMethods.isNotEmpty()) {
                    val deferredTargetMethods = linkedSetOf<MethodDeclaration>()
                    for (m in cls.methods) {
                        if (!m.parameters.isEmpty() || !m.body.isPresent || m.thrownExceptions.isNotEmpty()) continue
                        if (!m.type.isVoidType || m.nameAsString !in modelRegMethods) continue
                        val isAnnotatedHandler = m.annotations.any {
                            it.nameAsString == "EventHandler" || it.nameAsString.endsWith(".EventHandler") ||
                                it.nameAsString == "SubscribeEvent" || it.nameAsString.endsWith(".SubscribeEvent")
                        }
                        if (!isAnnotatedHandler) deferredTargetMethods += m
                    }
                    var addedDeferredHelper = true
                    while (addedDeferredHelper) {
                        addedDeferredHelper = false
                        for (dm in deferredTargetMethods.toList()) {
                            for (c in dm.body.get().findAll(MethodCallExpr::class.java)) {
                                val s = c.scope.orElse(null)
                                if (!c.arguments.isEmpty() || (s != null && s.toString() != "this")) continue
                                val helper = cls.methods.firstOrNull { cand ->
                                    cand !in deferredTargetMethods && cand.type.isVoidType && cand.parameters.isEmpty() &&
                                        cand.body.isPresent && cand.thrownExceptions.isEmpty() &&
                                        cand.nameAsString == c.nameAsString &&
                                        cand.annotations.none { a ->
                                            a.nameAsString == "SubscribeEvent" || a.nameAsString.endsWith(".SubscribeEvent") ||
                                                a.nameAsString == "EventHandler" || a.nameAsString.endsWith(".EventHandler")
                                        }
                                }
                                if (helper != null && deferredTargetMethods.add(helper)) {
                                    addedDeferredHelper = true
                                }
                            }
                        }
                    }
                    for (m in deferredTargetMethods) {
                        val body = m.body.get()
                        val stmts = body.statements
                        val renderItemLocals = LinkedHashSet<String>()
                        val declaredBeforeOrOutside = HashSet<String>()
                        val deferredVars = HashSet<String>()
                        val mutatedVars = HashSet<String>()
                        for (stmt in stmts) {
                            for (ae in stmt.findAll(AssignExpr::class.java)) {
                                (ae.target as? NameExpr)?.let { mutatedVars += it.nameAsString }
                            }
                            for (ue in stmt.findAll(UnaryExpr::class.java)) {
                                (ue.expression as? NameExpr)?.let { mutatedVars += it.nameAsString }
                            }
                        }
                        val deferIndices = mutableListOf<Int>()
                        for (idx in 0 until stmts.size) {
                            val stmt = stmts[idx]
                            val stmtText = stmt.toString()
                            if ("onRenderManagerReady(" in stmtText) continue
                            if (stmt is ExpressionStmt && stmt.expression is VariableDeclarationExpr) {
                                val vde = stmt.expression as VariableDeclarationExpr
                                for (v in vde.variables) {
                                    val initText = v.initializer.map { it.toString() }.orElse("")
                                    if ("getRenderItem(" in initText && "getRenderManager(" !in initText) {
                                        renderItemLocals += v.nameAsString
                                    }
                                }
                            }
                            val usesDeferredVar = deferredVars.any { dv ->
                                stmt.findAll(NameExpr::class.java).any { it.nameAsString == dv }
                            }
                            if ("getRenderManager(" in stmtText || "entityRenderMap" in stmtText ||
                                "getModelManager(" in stmtText || "getBlockModelShapes(" in stmtText || usesDeferredVar) {
                                deferIndices += idx
                                if (stmt is ExpressionStmt && stmt.expression is VariableDeclarationExpr) {
                                    (stmt.expression as VariableDeclarationExpr).variables.forEach {
                                        deferredVars += it.nameAsString
                                    }
                                }
                            } else if (stmt is ExpressionStmt && stmt.expression is VariableDeclarationExpr) {
                                (stmt.expression as VariableDeclarationExpr).variables.forEach {
                                    declaredBeforeOrOutside += it.nameAsString
                                }
                            }
                        }
                        if (deferIndices.isEmpty()) continue
                        val nonEffectivelyFinalLocals = mutatedVars.intersect(declaredBeforeOrOutside) - renderItemLocals
                        val runs = mutableListOf<Pair<Int, Int>>()
                        var runStart = deferIndices[0]
                        var runPrev = deferIndices[0]
                        for (k in 1 until deferIndices.size) {
                            val cur = deferIndices[k]
                            if (cur == runPrev + 1) {
                                runPrev = cur
                            } else {
                                runs += runStart to runPrev
                                runStart = cur
                                runPrev = cur
                            }
                        }
                        runs += runStart to runPrev

                        for ((start, end) in runs.asReversed()) {
                            val runStmts = (start..end).map { stmts[it] }
                            fun hasBadJump(node: com.github.javaparser.ast.Node): Boolean {
                                if (node is ObjectCreationExpr && node.anonymousClassBody.isPresent) return false
                                if (node is LambdaExpr) return false
                                if (node is ReturnStmt) return true
                                val inLoopOrSwitch = node.findAncestor(ForStmt::class.java).isPresent ||
                                    node.findAncestor(ForEachStmt::class.java).isPresent ||
                                    node.findAncestor(WhileStmt::class.java).isPresent ||
                                    node.findAncestor(DoStmt::class.java).isPresent ||
                                    node.findAncestor(SwitchStmt::class.java).isPresent
                                if ((node is BreakStmt || node is ContinueStmt) && !inLoopOrSwitch) return true
                                return node.childNodes.any { hasBadJump(it) }
                            }
                            if (runStmts.any { hasBadJump(it) }) continue
                            val referencedNames = runStmts.flatMap { it.findAll(NameExpr::class.java) }.mapTo(HashSet()) { it.nameAsString }
                            if (nonEffectivelyFinalLocals.any { it in referencedNames }) continue

                            val innerLines = mutableListOf<String>()
                            for (riVar in renderItemLocals) {
                                if (riVar in referencedNames && runStmts.none { rs ->
                                        rs.findAll(VariableDeclarator::class.java).any { it.nameAsString == riVar }
                                    }) {
                                    innerLines += "net.minecraft.client.renderer.RenderItem $riVar = net.minecraft.client.Minecraft.getMinecraft().getRenderItem();"
                                }
                            }
                            runStmts.forEach { innerLines += it.toString().trim() }
                            val oldText = runStmts.joinToString("\n") { it.toString().trim() }
                            val lineNum = runStmts.first().begin.map { it.line }.orElse(1)
                            val wrappedStmt = StaticJavaParser.parseStatement(
                                """
                                $legacyModelsFqn.onRenderManagerReady(new Runnable() {
                                    @Override
                                    public void run() {
                                        ${innerLines.joinToString("\n        ")}
                                    }
                                });
                                """.trimIndent()
                            )
                            stmts[start].replace(wrappedStmt)
                            for (rmIdx in end downTo start + 1) {
                                stmts.removeAt(rmIdx)
                            }
                            changes += Change(
                                relative,
                                lineNum,
                                "Defer RenderManager entity renderer registration until RenderManager is initialized",
                                oldText,
                                wrappedStmt.toString(),
                                Confidence.HIGH,
                                "forge189-1122-defer-render-manager"
                            )
                            modified = true
                        }
                    }
                }

                // 4. Promote ModelBakeEvent / TextureStitchEvent / ModelRegistryEvent bus registrations from init -> preInit
                val preInitMethod = cls.methods.firstOrNull { m ->
                    m.body.isPresent && (
                        m.nameAsString.equals("preinit", ignoreCase = true) ||
                            (m.annotations.any { it.nameAsString == "EventHandler" || it.nameAsString.endsWith(".EventHandler") } &&
                                m.parameters.size == 1 && m.getParameter(0).type.asString().endsWith("FMLPreInitializationEvent"))
                        )
                }
                if (preInitMethod != null && (earlyClientEventClasses.isNotEmpty() || earlyClientRegMethods.isNotEmpty())) {
                    val initMethods = linkedSetOf<MethodDeclaration>()
                    for (m in cls.methods) {
                        if (m === preInitMethod || !m.body.isPresent) continue
                        val isInit = m.nameAsString.equals("init", ignoreCase = true) ||
                            m.nameAsString.equals("load", ignoreCase = true) ||
                            (m.annotations.any { it.nameAsString == "EventHandler" || it.nameAsString.endsWith(".EventHandler") } &&
                                m.parameters.size == 1 && m.getParameter(0).type.asString().endsWith("FMLInitializationEvent"))
                        if (isInit) initMethods += m
                    }
                    var addedHelper = true
                    while (addedHelper) {
                        addedHelper = false
                        for (im in initMethods.toList()) {
                            for (c in im.body.get().findAll(MethodCallExpr::class.java)) {
                                val s = c.scope.orElse(null)
                                if (!c.arguments.isEmpty() || (s != null && s.toString() != "this")) continue
                                val helper = cls.methods.firstOrNull { cand ->
                                    cand !== preInitMethod && cand !in initMethods && cand.body.isPresent &&
                                        cand.nameAsString == c.nameAsString && cand.parameters.isEmpty() &&
                                        cand.annotations.none { a ->
                                            a.nameAsString == "SubscribeEvent" || a.nameAsString.endsWith(".SubscribeEvent") ||
                                                a.nameAsString == "EventHandler" || a.nameAsString.endsWith(".EventHandler")
                                        }
                                }
                                if (helper != null && initMethods.add(helper)) {
                                    addedHelper = true
                                }
                            }
                        }
                    }
                    val preBody = preInitMethod.body.get()
                    for (m in initMethods) {
                        for (stmt in m.body.get().statements.toList()) {
                            val exprStmt = stmt as? ExpressionStmt ?: continue
                            val call = exprStmt.expression as? MethodCallExpr ?: continue
                            val isDirectBusReg = call.nameAsString == "register" && call.arguments.size == 1 &&
                                call.scope.orElse(null)?.toString()?.endsWith("EVENT_BUS") == true &&
                                when (val arg = call.getArgument(0)) {
                                    is ThisExpr -> cls.nameAsString in earlyClientEventClasses
                                    is ObjectCreationExpr -> arg.arguments.isEmpty() && arg.type.nameAsString in earlyClientEventClasses
                                    else -> false
                                }
                            val isHelperCall = call.arguments.isEmpty() &&
                                (call.scope.orElse(null) as? NameExpr)?.let { (it.nameAsString to call.nameAsString) in earlyClientRegMethods } == true
                            if (!isDirectBusReg && !isHelperCall) continue
                            val stmtText = stmt.toString().trim()
                            val lineNum = stmt.begin.map { it.line }.orElse(1)
                            val moved = stmt.clone()
                            stmt.remove()
                            if (stmtText !in preBody.toString()) {
                                preBody.addStatement(moved)
                            }
                            changes += Change(relative, lineNum,
                                "Promote ModelBakeEvent/TextureStitchEvent bus registration to preInit for 1.12.2",
                                stmtText, stmtText, Confidence.HIGH, "forge189-1122-early-client-event-bus")
                            modified = true
                        }
                    }
                }
            }

            // 5. Rewrite 1.8.9 IModel#getDefaultState() returning null to TRSRTransformation.identity() (1.12.2 checkNotNull)
            val importsIModel = cu.imports.any {
                it.nameAsString == "net.minecraftforge.client.model.IModel" ||
                    (it.isAsterisk && it.nameAsString == "net.minecraftforge.client.model")
            }
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val implementsIModel = cls.implementedTypes.any {
                    val tName = it.nameAsString
                    tName == "net.minecraftforge.client.model.IModel" || (importsIModel && tName == "IModel")
                }
                if (!implementsIModel) continue
                for (method in cls.methods) {
                    if (method.isAbstract || method.nameAsString != "getDefaultState" || !method.parameters.isEmpty()) continue
                    if (!method.type.asString().endsWith("IModelState")) continue
                    for (ret in method.findAll(ReturnStmt::class.java)) {
                        val expr = ret.expression.orElse(null)
                        if (expr is NullLiteralExpr) {
                            val lineNum = ret.begin.map { it.line }.orElse(1)
                            expr.replace(StaticJavaParser.parseExpression("net.minecraftforge.common.model.TRSRTransformation.identity()"))
                            changes += Change(
                                relative,
                                lineNum,
                                "Return TRSRTransformation.identity() instead of null from IModel.getDefaultState() for 1.12.2",
                                "return null;",
                                "return net.minecraftforge.common.model.TRSRTransformation.identity();",
                                Confidence.HIGH,
                                "forge189-1122-imodel-default-state"
                            )
                            modified = true
                        }
                    }
                }
            }

            // 6. Rewrite vanilla 1.8.9 GUI textures removed in 1.12.2 to their 1.12.2 equivalents
            for (lit in cu.findAll(StringLiteralExpr::class.java)) {
                val targetTex = when (lit.asString()) {
                    "textures/gui/achievement/achievement_background.png" -> "textures/gui/toasts.png"
                    "minecraft:textures/gui/achievement/achievement_background.png" -> "minecraft:textures/gui/toasts.png"
                    else -> continue
                }
                val lineNum = lit.begin.map { it.line }.orElse(1)
                val beforeStr = lit.toString()
                lit.replace(StringLiteralExpr(targetTex))
                changes += Change(
                    relative,
                    lineNum,
                    "Rewrite removed 1.8.9 vanilla GUI texture '$beforeStr' to '$targetTex' for 1.12.2",
                    beforeStr,
                    "\"$targetTex\"",
                    Confidence.HIGH,
                    "forge189-1122-vanilla-gui-texture"
                )
                modified = true
            }

            if (modified) {
                val after = if (cu.containsData(LexicalPreservingPrinter.NODE_TEXT_DATA)) {
                    runCatching { LexicalPreservingPrinter.print(cu) }.getOrElse { cu.toString() }
                } else cu.toString()
                if (after != source) writes[file] = after
            }
        }
        if (apply) writes.forEach { (file, text) -> Files.writeString(file, text, StandardCharsets.UTF_8) }
        return PassResult(name, changes)
    }
}
