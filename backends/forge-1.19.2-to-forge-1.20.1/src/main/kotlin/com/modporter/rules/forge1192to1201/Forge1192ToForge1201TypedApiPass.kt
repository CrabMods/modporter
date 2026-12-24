package com.modporter.rules.forge1192to1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.symbolsolver.JavaSymbolSolver
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

/**
 * Type-aware JavaParser 17 AST migration pass for Forge 1.19.2 -> Forge 1.20.1.
 * Uses paired SDK bytecode indices (`Forge1192SdkIndex`) and `--port-catalog` candidates
 * with zero mod-specific logic and zero reflection fallbacks.
 */
internal class Forge1192ToForge1201TypedApiPass(
    private val sdkContext: Forge1192SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.19.2 -> 1.20.1 typed Java AST migration"
    override val order = 30
    override val registeredRuleIds = Forge1192SemanticRewriters.ALL_RULE_IDS

    override fun analyze(projectDir: Path) = run(projectDir, apply = false)
    override fun apply(projectDir: Path) = run(projectDir, apply = true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(
                passName = name,
                changes = emptyList(),
                errors = listOf("Typed AST migration requires --sdk-lock with valid 1.19.2 and 1.20.1 SDKs"),
                registeredRuleIds = registeredRuleIds,
            )
        }

        val javaFiles = Forge1192JavaLayout.javaFiles(project, includeTests = false)
        if (javaFiles.isEmpty()) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }

        val session = sdkContext.createSourceSolverSession(project) ?: return PassResult(
            passName = name,
            changes = emptyList(),
            errors = listOf("Typed AST migration requires --sdk-lock with valid 1.19.2 and 1.20.1 SDKs"),
            registeredRuleIds = registeredRuleIds,
        )
        return session.use { activeSession ->
            val parserConfig = ParserConfiguration()
                .setCharacterEncoding(UTF_8)
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17)
                .setSymbolResolver(JavaSymbolSolver(activeSession.solver))
            val parser = JavaParser(parserConfig)

            val parsed = mutableListOf<Triple<Path, String, CompilationUnit>>()
            val parseErrors = mutableListOf<String>()
            for (file in javaFiles) {
                val raw = Forge1192JavaLayout.readUtf8(file)
                val result = runCatching { parser.parse(raw) }.getOrNull()
                val cu = result?.result?.orElse(null)
                if (cu == null) {
                    parseErrors += "Failed to parse Java file: $file"
                    continue
                }
                parsed += Triple(file, raw, cu)
            }

            // Pre-scan all source class FQNs first so wildcard imports across files resolve accurately
            val sourceClassFqns = linkedSetOf<String>()
            for ((_, _, cu) in parsed) {
                for (td in cu.findAll(TypeDeclaration::class.java)) {
                    sourceClassFqns += Forge1192SemanticRewriters.typeFqn(cu, td)
                }
            }

            // Pre-scan source types and field/method signatures across the project
            val sourceHierarchy = linkedMapOf<String, List<String>>()
            val sourceFieldTypes = linkedMapOf<Pair<String, String>, String>()
            val sourceMethodReturnTypes = linkedMapOf<Pair<String, String>, String>()
            val sourcePoseStackParams = linkedMapOf<Triple<String, String, Int>, Set<Int>>()
            val sourceResourceLocationFields = linkedMapOf<String, MutableList<Pair<String, Boolean>>>()

            for ((_, _, cu) in parsed) {
                val impMap = Forge1192SemanticRewriters.buildImportMap(cu)
                for (td in cu.findAll(TypeDeclaration::class.java)) {
                    val fqn = Forge1192SemanticRewriters.typeFqn(cu, td)
                    val parents = mutableListOf<String>()
                    if (td is ClassOrInterfaceDeclaration) {
                        for (t in td.extendedTypes.toList() + td.implementedTypes.toList()) {
                            val resolved = resolveInitialType(t, impMap, cu, sourceClassFqns)
                            if (resolved != null) parents += resolved
                        }
                    } else if (td is EnumDeclaration) {
                        for (t in td.implementedTypes) {
                            val resolved = resolveInitialType(t, impMap, cu, sourceClassFqns)
                            if (resolved != null) parents += resolved
                        }
                    }
                    if (parents.isNotEmpty()) {
                        val targetIdx = sdkContext.targetIndex
                        if ("software.bernie.geckolib3.item.GeoArmorItem" in parents &&
                            "net.minecraft.world.item.ArmorItem" !in parents &&
                            targetIdx != null &&
                            !targetIdx.has("software.bernie.geckolib3.core.IAnimatable") &&
                            targetIdx.has("software.bernie.geckolib.core.animatable.GeoAnimatable")
                        ) {
                            parents += "net.minecraft.world.item.ArmorItem"
                        }
                        sourceHierarchy[fqn] = parents
                    }

                    for (fd in td.fields) {
                        val fType = (fd.commonType as? ClassOrInterfaceType)?.let { resolveInitialType(it, impMap, cu, sourceClassFqns) }
                            ?: fd.commonType.asString()
                        for (v in fd.variables) {
                            sourceFieldTypes[fqn to v.nameAsString] = fType
                            if (!fd.isPrivate && (fType == "net.minecraft.resources.ResourceLocation" || fType == "ResourceLocation")) {
                                sourceResourceLocationFields.getOrPut(fqn) { mutableListOf() } += (v.nameAsString to fd.isStatic)
                            }
                        }
                    }
                    for (md in td.methods) {
                        val rType = (md.type as? ClassOrInterfaceType)?.let { resolveInitialType(it, impMap, cu, sourceClassFqns) }
                            ?: md.type.asString()
                        sourceMethodReturnTypes[fqn to md.nameAsString] = rType
                        val psIdx = md.parameters.mapIndexedNotNull { i, p ->
                            if (p.type.asString().substringAfterLast('.') == "PoseStack") i else null
                        }.toSet()
                        if (psIdx.isNotEmpty()) {
                            sourcePoseStackParams[Triple(fqn, md.nameAsString, md.parameters.size)] = psIdx
                        }
                    }
                }
            }

            val defaultModId = sdkContext.detectModId(project)
            val changes = mutableListOf<Change>()
            val accepted = mutableListOf<String>()

            // Project-wide fixpoint discovery of methods needing PoseStack -> GuiGraphics
            val contexts = parsed.map { (file, raw, cu) ->
                file to (raw to Forge1192SemanticRewriters.FileRewriteContext(
                    project = project,
                    file = file,
                    cu = cu,
                    sdkContext = sdkContext,
                    defaultModId = defaultModId,
                    sourceHierarchy = sourceHierarchy,
                    sourceFieldTypes = sourceFieldTypes,
                    sourceMethodReturnTypes = sourceMethodReturnTypes,
                    sourceClassFqns = sourceClassFqns,
                    changes = changes,
                    accepted = accepted,
                    sourcePoseStackParams = sourcePoseStackParams,
                    sourceResourceLocationFields = sourceResourceLocationFields,
                ))
            }
            // Compute deterministic collision-free compat package for this project
            val modBasePkg = parsed.firstNotNullOfOrNull { (_, _, cu) ->
                val modCls = cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull { td ->
                    td.annotations.any { it.nameAsString == "Mod" || it.nameAsString.endsWith(".Mod") }
                }
                if (modCls != null) cu.packageDeclaration.map { it.nameAsString }.orElse("") else null
            } ?: parsed.mapNotNull { (_, _, cu) ->
                cu.packageDeclaration.map { it.nameAsString }.orElse(null)?.takeIf { it.isNotBlank() }
            }.minByOrNull { it.length }.orEmpty()
            val compatPkg = if (modBasePkg.isNotEmpty()) "$modBasePkg.modporter_compat" else "modporter_compat"
            sdkContext.setCompatPackage(project, compatPkg)

            val guiGraphicsTargets = computeGuiGraphicsTargets(contexts.map { it.second.second })
            val (propsTabHelpers, propsTabFields, itemRegisterForwarders) = discoverCreativeTabHelpersAndForwarders(contexts.map { it.second.second })
            val finalContexts = contexts.map { (file, pair) ->
                val (raw, baseCtx) = pair
                val ctx = Forge1192SemanticRewriters.FileRewriteContext(
                    project = baseCtx.project,
                    file = baseCtx.file,
                    cu = baseCtx.cu,
                    sdkContext = baseCtx.sdkContext,
                    defaultModId = baseCtx.defaultModId,
                    sourceHierarchy = baseCtx.sourceHierarchy,
                    sourceFieldTypes = baseCtx.sourceFieldTypes,
                    sourceMethodReturnTypes = baseCtx.sourceMethodReturnTypes,
                    sourceClassFqns = baseCtx.sourceClassFqns,
                    changes = baseCtx.changes,
                    accepted = baseCtx.accepted,
                    guiGraphicsTargets = guiGraphicsTargets,
                    sourcePoseStackParams = sourcePoseStackParams,
                    sourceResourceLocationFields = sourceResourceLocationFields,
                    propsTabHelpers = propsTabHelpers,
                    propsTabFields = propsTabFields,
                    itemRegisterForwarders = itemRegisterForwarders,
                )
                Forge1192SemanticRewriters.rewriteFile(ctx)
                Triple(file, raw, ctx)
            }

            propagateItemRenderingHelpers(finalContexts.map { it.third })
            wireLookupProviderTagGens(finalContexts.map { it.third }, project)
            pruneRemovedStitchListeners(finalContexts.map { it.third }, project)
            wireGeoArmorRenderers(finalContexts.map { it.third }, project)
            emitTrackedVoidForwarders(finalContexts.map { it.third })
            wireProjectCreativeTabsAndListeners(finalContexts.map { it.third }, defaultModId)

            for ((file, raw, ctx) in finalContexts) {
                Forge1192SemanticRewriters.applyImportEdits(ctx)
                if (ctx.modified && apply) {
                    val updated = ctx.cu.toString()
                    if (updated != raw) {
                        Files.writeString(file, updated, UTF_8)
                    }
                }
            }

            PassResult(
                passName = name,
                changes = changes,
                errors = parseErrors,
                acceptedMatches = accepted,
                registeredRuleIds = registeredRuleIds,
            )
        }
    }

    private fun resolveInitialType(
        t: ClassOrInterfaceType,
        impMap: Map<String, String>,
        cu: CompilationUnit,
        sourceClassFqns: Set<String> = emptySet(),
    ): String? {
        runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()?.let { return it }
        val raw = t.nameWithScope.substringBefore('<')
        if ('.' in raw) {
            val first = raw.substringBefore('.')
            impMap[first]?.let { return "$it.${raw.substringAfter('.')}" }
            if (raw.count { it == '.' } >= 2) return raw
        }
        impMap[raw]?.let { return it }
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val samePkg = if (pkg.isNotEmpty()) "$pkg.$raw" else raw
        if (samePkg in sourceClassFqns) return samePkg
        for (imp in cu.imports) {
            if (!imp.isAsterisk || imp.isStatic) continue
            val cand = "${imp.nameAsString}.$raw"
            if (cand in sourceClassFqns) return cand
            sdkContext.sourceIndex?.resolveBinaryName(cand)?.let { return it.replace('$', '.') }
            sdkContext.targetIndex?.resolveBinaryName(cand)?.let { return it.replace('$', '.') }
        }
        return if (pkg.isNotEmpty()) samePkg else null
    }

    private fun computeGuiGraphicsTargets(
        contexts: List<Forge1192SemanticRewriters.FileRewriteContext>,
    ): Map<Triple<String, String, Int>, Int> {
        val targets = linkedMapOf<Triple<String, String, Int>, Int>()
        val candidates = mutableListOf<Triple<Forge1192SemanticRewriters.FileRewriteContext, String, MethodDeclaration>>()
        for (ctx in contexts) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val ownerFqn = Forge1192SemanticRewriters.typeFqn(ctx.cu, td)
                val inGuiClass = Forge1192SemanticRewriters.isGuiClassFqn(ownerFqn, ctx)
                val isJeiCategory = Forge1192SemanticRewriters.isSubtypeOf(ownerFqn, "mezz.jei.api.recipe.category.IRecipeCategory", ctx)
                val isJeiDrawable = Forge1192SemanticRewriters.isSubtypeOf(ownerFqn, "mezz.jei.api.gui.drawable.IDrawable", ctx)
                for (md in td.methods) {
                    val hasPoseParam = md.parameters.any { it.type.asString().substringAfterLast('.') == "PoseStack" }
                    if (!hasPoseParam) continue
                    candidates += Triple(ctx, ownerFqn, md)

                    // JEI 15 IRecipeCategory#draw(T, IRecipeSlotsView, GuiGraphics, double, double)
                    if (isJeiCategory && md.nameAsString == "draw" && md.parameters.size == 5 &&
                        md.parameters[2].type.asString().substringAfterLast('.') == "PoseStack"
                    ) {
                        targets[Triple(ownerFqn, md.nameAsString, 5)] = 2
                        continue
                    }
                    // JEI 15 IDrawable#draw(GuiGraphics, int, int[, ...])
                    if (isJeiDrawable && md.nameAsString == "draw" && md.parameters.size in setOf(3, 7) &&
                        md.parameters[0].type.asString().substringAfterLast('.') == "PoseStack"
                    ) {
                        targets[Triple(ownerFqn, md.nameAsString, md.parameters.size)] = 0
                        continue
                    }

                    // Seed 1: Known GUI override methods (never match 10-arg RenderLayer#render!)
                    val knownIdx = Forge1192SemanticRewriters.GUI_GRAPHICS_SCREEN_METHODS[md.nameAsString]
                    val matchesGuiRenderArity = md.nameAsString != "render" ||
                        md.parameters.size == 4 ||
                        (md.parameters.size == 10 && Forge1192SemanticRewriters.isSubtypeOf(ownerFqn, "net.minecraft.client.gui.components.AbstractSelectionList\$Entry", ctx))
                    val inRenderLayer = Forge1192SemanticRewriters.isSubtypeOf(ownerFqn, "net.minecraft.client.renderer.entity.layers.RenderLayer", ctx)
                    if (knownIdx != null && matchesGuiRenderArity && !inRenderLayer && md.parameters.size > knownIdx &&
                        md.parameters[knownIdx].type.asString().substringAfterLast('.') == "PoseStack" &&
                        (inGuiClass || md.annotations.any { it.nameAsString == "Override" })
                    ) {
                        targets[Triple(ownerFqn, md.nameAsString, md.parameters.size)] = knownIdx
                        continue
                    }

                    // Seed 2: Direct GuiComponent / Screen / Font / blit / fill helpers in ANY class
                    for ((pIdx, p) in md.parameters.withIndex()) {
                        if (p.type.asString().substringAfterLast('.') != "PoseStack") continue
                        val pName = p.nameAsString
                        val usesGui = md.findAll(MethodCallExpr::class.java).any { call ->
                            val n = call.nameAsString
                            val scopeExpr = call.scope.orElse(null)
                            val scopeStr = scopeExpr?.toString()
                            val isScreenOrGuiScope = scopeExpr != null && Forge1192SemanticRewriters.isScreenOrGuiReceiver(scopeExpr, ctx)
                            when {
                                (scopeStr == "GuiComponent" || scopeStr == "net.minecraft.client.gui.GuiComponent" || scopeStr == "Screen" || isScreenOrGuiScope) &&
                                    call.arguments.firstOrNull()?.toString() == pName &&
                                    n in setOf("blit", "fill", "fillGradient", "drawString", "drawCenteredString", "hLine", "vLine", "renderTooltip", "renderToolTip", "renderComponentTooltip") -> true
                                (n == "draw" || n == "drawShadow") &&
                                    call.arguments.size == 5 &&
                                    call.arguments[0].toString() == pName &&
                                    scopeExpr != null &&
                                    (scopeStr == "font" || scopeStr?.endsWith(".font") == true || Forge1192SemanticRewriters.resolveExprType(scopeExpr, ctx) == "net.minecraft.client.gui.Font") -> true
                                scopeStr == pName &&
                                    n in setOf("blit", "fill", "fillGradient", "drawString", "drawCenteredString", "hLine", "vLine", "renderItem", "renderFakeItem", "renderItemDecorations", "renderTooltip", "renderToolTip", "renderComponentTooltip") -> true
                                inGuiClass && (scopeStr == null || scopeStr == "this" || scopeStr == "super") &&
                                    call.arguments.firstOrNull()?.toString() == pName &&
                                    n in Forge1192SemanticRewriters.GUI_DRAW_HELPER_NAMES -> true
                                n in Forge1192SemanticRewriters.ITEM_RENDERER_METHOD_NAMES && scopeExpr != null &&
                                    (scopeStr == "itemRenderer" || scopeStr == "itemrenderer" ||
                                        scopeStr?.endsWith(".itemRenderer") == true ||
                                        scopeStr?.endsWith("getItemRenderer()") == true ||
                                        Forge1192SemanticRewriters.resolveExprType(scopeExpr, ctx) == "net.minecraft.client.renderer.entity.ItemRenderer") -> true
                                else -> false
                            }
                        }
                        if (usesGui) {
                            targets[Triple(ownerFqn, md.nameAsString, md.parameters.size)] = pIdx
                            break
                        }
                    }
                }
            }
        }

        // Fixpoint propagation: callers AND superclass/subclass override families sharing PoseStack -> GuiGraphics
        fun targetInHierarchy(ctx: Forge1192SemanticRewriters.FileRewriteContext, owner: String, name: String, arity: Int): Int? {
            val visited = linkedSetOf<String>()
            val q = ArrayDeque(listOf(owner))
            while (q.isNotEmpty()) {
                val next = q.removeFirst()
                if (!visited.add(next)) continue
                targets[Triple(next, name, arity)]?.let { return it }
                ctx.sourceHierarchy[next]?.let(q::addAll)
            }
            return null
        }

        var iter = 0
        var changed = true
        while (changed && iter < 32) {
            changed = false
            iter++
            for ((ctx, ownerFqn, md) in candidates) {
                val key = Triple(ownerFqn, md.nameAsString, md.parameters.size)
                if (key in targets) continue
                // A) Bidirectional override hierarchy check: if any supertype OR subtype already migrated this (name, arity)
                val hierIdx = targetInHierarchy(ctx, ownerFqn, md.nameAsString, md.parameters.size)
                    ?: candidates.firstNotNullOfOrNull { (subCtx, subOwner, subMd) ->
                        if (subMd.nameAsString == md.nameAsString && subMd.parameters.size == md.parameters.size &&
                            Forge1192SemanticRewriters.isSubtypeOf(subOwner, ownerFqn, subCtx)
                        ) {
                            targets[Triple(subOwner, subMd.nameAsString, subMd.parameters.size)]
                        } else null
                    }
                if (hierIdx != null && md.parameters.size > hierIdx &&
                    md.parameters[hierIdx].type.asString().substringAfterLast('.') == "PoseStack"
                ) {
                    targets[key] = hierIdx
                    changed = true
                    continue
                }
                // B) Call-site propagation
                for ((pIdx, p) in md.parameters.withIndex()) {
                    if (p.type.asString().substringAfterLast('.') != "PoseStack") continue
                    val pName = p.nameAsString
                    val propagates = md.findAll(MethodCallExpr::class.java).any { call ->
                        val scope = call.scope.orElse(null)
                        val callOwner = when (scope) {
                            null, is ThisExpr -> ownerFqn
                            is SuperExpr -> ctx.sourceHierarchy[ownerFqn]?.firstOrNull()
                            else -> Forge1192SemanticRewriters.resolveExprType(scope, ctx)
                        } ?: return@any false
                        val tIdx = targetInHierarchy(ctx, callOwner, call.nameAsString, call.arguments.size) ?: return@any false
                        call.arguments.size > tIdx && call.arguments[tIdx].toString() == pName
                    }
                    if (propagates) {
                        targets[key] = pIdx
                        changed = true
                        break
                    }
                }
            }
        }
        return targets
    }

    private fun propagateItemRenderingHelpers(contexts: List<Forge1192SemanticRewriters.FileRewriteContext>) {
        // Record every helper in a GUI class that has no GuiGraphics/PoseStack param and calls ItemRenderer item-drawing methods
        data class HelperSpec(
            val ctx: Forge1192SemanticRewriters.FileRewriteContext,
            val td: ClassOrInterfaceDeclaration,
            val ownerFqn: String,
            val md: MethodDeclaration,
            val origArity: Int,
        )
        val helpers = mutableListOf<HelperSpec>()
        for (ctx in contexts) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val ownerFqn = Forge1192SemanticRewriters.typeFqn(ctx.cu, td)
                if (!Forge1192SemanticRewriters.isGuiClassFqn(ownerFqn, ctx)) continue
                for (md in td.methods) {
                    if (md.isStatic || md.annotations.any { it.nameAsString == "Override" }) continue
                    if (md.parameters.any { it.type.asString().substringAfterLast('.') in setOf("GuiGraphics", "PoseStack") }) continue
                    val callsItemRenderer = md.findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString in Forge1192SemanticRewriters.ITEM_RENDERER_METHOD_NAMES
                    }
                    if (callsItemRenderer) {
                        helpers += HelperSpec(ctx, td, ownerFqn, md, md.parameters.size)
                    }
                }
            }
        }
        if (helpers.isEmpty()) return

        for (h in helpers) {
            val callSites = mutableListOf<Triple<Forge1192SemanticRewriters.FileRewriteContext, MethodCallExpr, String>>()
            for (cCtx in contexts) {
                for (call in cCtx.cu.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString != h.md.nameAsString || call.arguments.size != h.origArity) continue
                    val scope = call.scope.orElse(null)
                    val enclosingTd = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val callOwner = when (scope) {
                        null, is ThisExpr -> enclosingTd?.let { Forge1192SemanticRewriters.typeFqn(cCtx.cu, it) }
                        else -> Forge1192SemanticRewriters.resolveExprType(scope, cCtx)
                    } ?: continue
                    if (callOwner != h.ownerFqn && !Forge1192SemanticRewriters.isSubtypeOf(callOwner, h.ownerFqn, cCtx)) continue
                    val enclosingMd = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val callerGfx = enclosingMd?.parameters
                        ?.firstOrNull { it.type.asString().substringAfterLast('.') == "GuiGraphics" }
                        ?.nameAsString ?: ""
                    callSites += Triple(cCtx, call, callerGfx)
                }
            }
            if (callSites.isEmpty() || callSites.any { it.third.isEmpty() }) continue

            val beforeSig = h.md.declarationAsString
            val existingNames = h.md.parameters.map { it.nameAsString }.toSet()
            val gfxName = if ("guiGraphics" !in existingNames) "guiGraphics" else "gfx"
            h.md.setParameters(
                NodeList(
                    listOf(Parameter(StaticJavaParser.parseType("GuiGraphics"), gfxName)) +
                        h.md.parameters.map { it.clone() }
                )
            )
            h.ctx.addImport("net.minecraft.client.gui.GuiGraphics")
            h.ctx.record(
                h.ctx.lineOf(h.md),
                "Prepend GuiGraphics parameter to item-rendering GUI helper ${h.md.nameAsString}",
                beforeSig,
                h.md.declarationAsString,
                Forge1192SemanticRewriters.RULE_GUI_GRAPHICS,
            )
            h.md.body.ifPresent { body ->
                Forge1192SemanticRewriters.rewriteGuiGraphicsBodyCalls(body, gfxName, h.td, h.md, h.ctx)
            }
            for ((cCtx, call, callerGfx) in callSites) {
                val beforeCall = call.toString()
                call.setArguments(
                    NodeList(listOf(NameExpr(callerGfx)) + call.arguments.map { it.clone() })
                )
                cCtx.record(
                    cCtx.lineOf(call),
                    "Pass GuiGraphics $callerGfx to migrated item-rendering helper ${h.md.nameAsString}",
                    beforeCall,
                    call.toString(),
                    Forge1192SemanticRewriters.RULE_GUI_GRAPHICS,
                )
            }
        }
    }

    private fun wireLookupProviderTagGens(
        contexts: List<Forge1192SemanticRewriters.FileRewriteContext>,
        project: Path,
    ) {
        val tagGenInsertIndices = sdkContext.lookupProviderTagGens(project)
        if (tagGenInsertIndices.isEmpty()) return
        for (ctx in contexts) {
            for (md in ctx.cu.findAll(MethodDeclaration::class.java)) {
                val evParam = md.parameters.firstOrNull { p ->
                    Forge1192SemanticRewriters.resolveTypeName(p.type.asString(), ctx) == "net.minecraftforge.data.event.GatherDataEvent"
                } ?: continue
                val evName = evParam.nameAsString
                for (oce in md.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)) {
                    val createdFqn = Forge1192SemanticRewriters.resolveTypeName(oce.type.nameWithScope, ctx) ?: continue
                    val insertIdx = tagGenInsertIndices[createdFqn] ?: continue
                    if (oce.arguments.any { "getLookupProvider()" in it.toString() }) continue
                    if (oce.arguments.size < insertIdx) continue
                    val before = oce.toString()
                    oce.arguments.add(insertIdx, MethodCallExpr(NameExpr(evName), "getLookupProvider"))
                    ctx.record(
                        ctx.lineOf(oce),
                        "Pass $evName.getLookupProvider() to migrated 1.20.1 TagsProvider constructor",
                        before,
                        oce.toString(),
                        Forge1192SemanticRewriters.RULE_DATA_PROVIDERS,
                    )
                }
            }
        }
    }

    private fun pruneRemovedStitchListeners(
        contexts: List<Forge1192SemanticRewriters.FileRewriteContext>,
        project: Path,
    ) {
        val removed = sdkContext.removedStitchListeners(project)
        if (removed.isEmpty()) return
        for (ctx in contexts) {
            for (stmt in ctx.cu.findAll(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).toList()) {
                val mc = stmt.expression as? MethodCallExpr ?: continue
                if (mc.nameAsString != "addListener" || mc.arguments.isEmpty()) continue
                val ref = mc.arguments.last() as? com.github.javaparser.ast.expr.MethodReferenceExpr ?: continue
                val ownerFqn = Forge1192SemanticRewriters.resolveTypeName(ref.scope.toString(), ctx) ?: continue
                if ((ownerFqn to ref.identifier) !in removed) continue
                val before = stmt.toString().trim()
                val line = ctx.lineOf(stmt)
                stmt.remove()
                ctx.record(line, "Remove event bus registration for deleted TextureStitchEvent.Pre listener $ownerFqn::${ref.identifier}", before, "", Forge1192SemanticRewriters.RULE_ATLAS_SPRITES)
            }
        }
    }

    private fun wireGeoArmorRenderers(
        contexts: List<Forge1192SemanticRewriters.FileRewriteContext>,
        project: Path,
    ) {
        val regs = sdkContext.geoArmorRenderers(project)
        if (regs.isEmpty()) return
        for (ctx in contexts) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val fqn = Forge1192SemanticRewriters.typeFqn(ctx.cu, td)
                val reg = regs[fqn] ?: continue
                val initExpr = "((java.util.function.Supplier<GeoArmorRenderer<?>>) (${reg.supplierExpr})).get()"
                var wired = false
                for (md in td.methods) {
                    if (md.nameAsString != "initializeClient") continue
                    for (getModelMd in md.findAll(MethodDeclaration::class.java)) {
                        if (getModelMd.nameAsString != "getHumanoidArmorModel" || getModelMd.parameters.size != 4) continue
                        val pEntity = getModelMd.parameters[0].nameAsString
                        val pStack = getModelMd.parameters[1].nameAsString
                        val pSlot = getModelMd.parameters[2].nameAsString
                        val pDefault = getModelMd.parameters[3].nameAsString
                        val beforeBody = getModelMd.body.map { it.toString() }.orElse("")
                        if ("modporterGeoArmorRenderer == null" in beforeBody && "IllegalStateException" !in beforeBody) {
                            wired = true
                            continue
                        }
                        val anonObj = getModelMd.findAncestor(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java).orElse(null)
                        if (anonObj != null && anonObj.anonymousClassBody.isPresent) {
                            val bodyList = anonObj.anonymousClassBody.get()
                            if (bodyList.none { it.toString().contains("modporterGeoArmorRenderer") }) {
                                bodyList.add(0, StaticJavaParser.parseBodyDeclaration("private GeoArmorRenderer<?> modporterGeoArmorRenderer;"))
                            }
                            getModelMd.setBody(
                                StaticJavaParser.parseBlock(
                                    "{\n" +
                                        "    if (this.modporterGeoArmorRenderer == null) {\n" +
                                        "        this.modporterGeoArmorRenderer = $initExpr;\n" +
                                        "    }\n" +
                                        "    this.modporterGeoArmorRenderer.prepForRender($pEntity, $pStack, $pSlot, $pDefault);\n" +
                                        "    return this.modporterGeoArmorRenderer;\n" +
                                        "}"
                                )
                            )
                            ctx.addImport("software.bernie.geckolib.renderer.GeoArmorRenderer")
                            for (imp in reg.imports) {
                                if (!imp.endsWith(".*")) ctx.addImport(imp)
                            }
                            ctx.record(
                                ctx.lineOf(getModelMd),
                                "Wire GeckoLib 4 GeoArmorRenderer supplier (${reg.supplierExpr}) into initializeClient",
                                beforeBody,
                                getModelMd.body.get().toString(),
                                Forge1192SemanticRewriters.RULE_GECKOLIB4,
                            )
                            wired = true
                        }
                    }
                }
                if (!wired && td.methods.none { it.nameAsString == "initializeClient" }) {
                    val method = StaticJavaParser.parseMethodDeclaration(
                        "@Override\n" +
                            "public void initializeClient(java.util.function.Consumer<IClientItemExtensions> consumer) {\n" +
                            "    consumer.accept(new IClientItemExtensions() {\n" +
                            "        private GeoArmorRenderer<?> modporterGeoArmorRenderer;\n" +
                            "        @Override\n" +
                            "        public HumanoidModel<?> getHumanoidArmorModel(LivingEntity livingEntity, ItemStack itemStack, EquipmentSlot equipmentSlot, HumanoidModel<?> original) {\n" +
                            "            if (this.modporterGeoArmorRenderer == null) {\n" +
                            "                this.modporterGeoArmorRenderer = $initExpr;\n" +
                            "            }\n" +
                            "            this.modporterGeoArmorRenderer.prepForRender(livingEntity, itemStack, equipmentSlot, original);\n" +
                            "            return this.modporterGeoArmorRenderer;\n" +
                            "        }\n" +
                            "    });\n" +
                            "}"
                    )
                    td.addMember(method)
                    ctx.addImport("net.minecraftforge.client.extensions.common.IClientItemExtensions")
                    ctx.addImport("net.minecraft.client.model.HumanoidModel")
                    ctx.addImport("net.minecraft.world.entity.LivingEntity")
                    ctx.addImport("net.minecraft.world.item.ItemStack")
                    ctx.addImport("net.minecraft.world.entity.EquipmentSlot")
                    ctx.addImport("software.bernie.geckolib.renderer.GeoArmorRenderer")
                    for (imp in reg.imports) {
                        if (imp.endsWith(".*")) {
                            ctx.cu.addImport(imp.removeSuffix(".*"), false, true)
                        } else {
                            ctx.addImport(imp)
                        }
                    }
                    ctx.record(
                        ctx.lineOf(td),
                        "Generate GeckoLib 4 initializeClient(...) with GeoArmorRenderer supplier (${reg.supplierExpr})",
                        "",
                        "initializeClient",
                        Forge1192SemanticRewriters.RULE_GECKOLIB4,
                    )
                }
            }
        }
    }

    private fun discoverCreativeTabHelpersAndForwarders(
        contexts: List<Forge1192SemanticRewriters.FileRewriteContext>,
    ): Triple<
        Map<Pair<String, String>, Forge1192SemanticRewriters.PropsTabBinding>,
        Map<Pair<String, String>, Forge1192SemanticRewriters.PropsTabBinding>,
        Map<Triple<String, String, Int>, Forge1192SemanticRewriters.ItemRegisterForwarder>,
    > {
        val propsHelpers = linkedMapOf<Pair<String, String>, Forge1192SemanticRewriters.PropsTabBinding>()
        val propsFields = linkedMapOf<Pair<String, String>, Forge1192SemanticRewriters.PropsTabBinding>()
        val forwarders = linkedMapOf<Triple<String, String, Int>, Forge1192SemanticRewriters.ItemRegisterForwarder>()

        fun isItemPropertiesType(raw: String, ctx: Forge1192SemanticRewriters.FileRewriteContext): Boolean {
            val clean = raw.substringBefore('<').trim()
            return clean == "Item.Properties" ||
                clean == "net.minecraft.world.item.Item.Properties" ||
                (clean == "Properties" && Forge1192SemanticRewriters.resolveTypeName("Item", ctx) == "net.minecraft.world.item.Item")
        }

        fun isSupplierOfItemParam(p: Parameter, md: MethodDeclaration, ctx: Forge1192SemanticRewriters.FileRewriteContext): Boolean {
            val ts = p.type.asString()
            if (!ts.startsWith("Supplier<") && !ts.startsWith("java.util.function.Supplier<")) return false
            val arg = ts.substringAfter('<').substringBeforeLast('>').trim().removePrefix("? extends ").trim()
            if (arg == "Item" || arg == "net.minecraft.world.item.Item" || arg == "BlockItem" || arg == "ForgeSpawnEggItem") return true
            val bound = md.typeParameters.firstOrNull { it.nameAsString == arg }?.typeBound?.firstOrNull()?.nameWithScope
            val candidate = bound ?: arg
            val resolved = Forge1192SemanticRewriters.resolveTypeName(candidate, ctx) ?: return false
            return resolved == "net.minecraft.world.item.Item" || Forge1192SemanticRewriters.isSubtypeOf(resolved, "net.minecraft.world.item.Item", ctx)
        }

        for (ctx in contexts) {
            val primaryClass = ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java).firstOrNull()
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.isInterface) continue
                val ownerFqn = Forge1192SemanticRewriters.typeFqn(ctx.cu, td)

                // 1. Static final Item.Properties fields with single unconditional .tab(...)
                for (fd in td.fields) {
                    if (!fd.isStatic || !fd.isFinal) continue
                    if (!isItemPropertiesType(fd.elementType.asString(), ctx)) continue
                    for (vd in fd.variables) {
                        val init = vd.initializer.orElse(null) ?: continue
                        if (init.findAll(com.github.javaparser.ast.expr.ConditionalExpr::class.java).isNotEmpty()) continue
                        val tabCalls = init.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "tab" && it.arguments.size == 1 }
                        if (tabCalls.size != 1) continue
                        val tabMc = tabCalls[0]
                        if (!Forge1192SemanticRewriters.isUnconditionalInside(tabMc, vd)) continue
                        val canon = Forge1192SemanticRewriters.qualifyTabExpr(tabMc.arguments[0], td, primaryClass, ctx, forCrossClassUse = true) ?: continue
                        propsFields[ownerFqn to vd.nameAsString] = Forge1192SemanticRewriters.PropsTabBinding(
                            localTabExpr = canon.first,
                            fqnTabExpr = canon.first,
                            isKey = canon.second,
                        )
                    }
                }

                // 2. Static 0-arg Item.Properties helper methods with single return and single unconditional .tab(...)
                val zeroArgByName = td.methods.filter { it.isStatic && it.parameters.isEmpty() }.groupBy { it.nameAsString }
                for ((mName, overloads) in zeroArgByName) {
                    val md = overloads.singleOrNull() ?: continue
                    if (!isItemPropertiesType(md.type.asString(), ctx)) continue
                    val body = md.body.orElse(null) ?: continue
                    val ret = body.statements.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt ?: continue
                    val retExpr = ret.expression.orElse(null) ?: continue
                    if (retExpr.findAll(com.github.javaparser.ast.expr.ConditionalExpr::class.java).isNotEmpty()) continue
                    val tabCalls = retExpr.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "tab" && it.arguments.size == 1 }
                    if (tabCalls.size != 1) continue
                    val tabMc = tabCalls[0]
                    val canon = Forge1192SemanticRewriters.qualifyTabExpr(tabMc.arguments[0], td, primaryClass, ctx, forCrossClassUse = true) ?: continue
                    propsHelpers[ownerFqn to mName] = Forge1192SemanticRewriters.PropsTabBinding(
                        localTabExpr = canon.first,
                        fqnTabExpr = canon.first,
                        isKey = canon.second,
                    )
                }

                // 3. Static ItemRegisterForwarder methods forwarding unconditionally to exactly 1 DeferredRegister<Item>.register(name, sup)
                for (md in td.methods) {
                    if (!md.isStatic) continue
                    val body = md.body.orElse(null) ?: continue
                    if (body.findAll(MethodCallExpr::class.java).any { it.nameAsString == "tab" && it.arguments.size == 1 }) continue
                    val retStr = md.type.asString()
                    val returnsRo = retStr.startsWith("RegistryObject<") || retStr.startsWith("net.minecraftforge.registries.RegistryObject<")
                    val isVoid = retStr == "void"
                    if (!returnsRo && !isVoid) continue
                    val nameIdx = md.parameters.indexOfFirst { it.type.asString() == "String" || it.type.asString() == "java.lang.String" }
                    val supIdx = md.parameters.indexOfFirst { isSupplierOfItemParam(it, md, ctx) }
                    if (nameIdx < 0 || supIdx < 0) continue
                    val nameParam = md.parameters[nameIdx].nameAsString
                    val supParam = md.parameters[supIdx].nameAsString
                    val itemRegs = body.findAll(MethodCallExpr::class.java).filter { call ->
                        call.nameAsString == "register" &&
                            call.arguments.size == 2 &&
                            call.scope.orElse(null)?.let { Forge1192SemanticRewriters.isItemDeferredRegister(it, td, ctx) } == true
                    }
                    val regCall = itemRegs.singleOrNull() ?: continue
                    val a0 = regCall.arguments[0] as? NameExpr ?: continue
                    val a1 = regCall.arguments[1] as? NameExpr ?: continue
                    if (a0.nameAsString != nameParam || a1.nameAsString != supParam) continue
                    if (!Forge1192SemanticRewriters.isUnconditionalInside(regCall, body)) continue
                    val vis = when {
                        md.isPublic -> "public"
                        md.isProtected -> "protected"
                        md.isPrivate -> "private"
                        else -> ""
                    }
                    forwarders[Triple(ownerFqn, md.nameAsString, md.parameters.size)] = Forge1192SemanticRewriters.ItemRegisterForwarder(
                        ownerFqn = ownerFqn,
                        ownerSimple = td.nameAsString,
                        methodName = md.nameAsString,
                        arity = md.parameters.size,
                        nameParamIdx = nameIdx,
                        supplierParamIdx = supIdx,
                        returnsRegistryObject = returnsRo,
                        visibility = vis,
                    )
                }
            }
        }
        return Triple(propsHelpers, propsFields, forwarders)
    }

    private fun emitTrackedVoidForwarders(
        contexts: List<Forge1192SemanticRewriters.FileRewriteContext>,
    ) {
        val requests = contexts.flatMap { it.pendingVoidForwarderRewrites }
        if (requests.isEmpty()) return

        val classByFqn = linkedMapOf<String, Pair<Forge1192SemanticRewriters.FileRewriteContext, ClassOrInterfaceDeclaration>>()
        for (ctx in contexts) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                classByFqn[Forge1192SemanticRewriters.typeFqn(ctx.cu, td)] = ctx to td
            }
        }

        val generatedHelpers = mutableSetOf<Pair<String, String>>()
        for (req in requests) {
            val fwd = req.forwarder
            val (ownerCtx, ownerCls) = classByFqn[fwd.ownerFqn] ?: continue
            val helperName = "modporterTrack_${fwd.methodName}_${fwd.arity}"
            val helperKey = fwd.ownerFqn to helperName
            if (generatedHelpers.add(helperKey)) {
                if (ownerCls.methods.none { it.nameAsString == helperName && it.parameters.size == fwd.arity + 1 }) {
                    val origMd = ownerCls.methods.firstOrNull {
                        it.isStatic && it.nameAsString == fwd.methodName && it.parameters.size == fwd.arity &&
                            it.body.orElse(null)?.findAll(MethodCallExpr::class.java)?.any { c ->
                                c.nameAsString == "register" && c.arguments.size == 2 &&
                                    (c.arguments[0] as? NameExpr)?.nameAsString == it.parameters[fwd.nameParamIdx].nameAsString &&
                                    (c.arguments[1] as? NameExpr)?.nameAsString == it.parameters[fwd.supplierParamIdx].nameAsString
                            } == true
                    } ?: continue
                    val cloned = origMd.clone()
                    cloned.setName(helperName)
                    val listParam = StaticJavaParser.parseParameter(
                        "java.util.List<net.minecraftforge.registries.RegistryObject<? extends net.minecraft.world.item.Item>> _mpTabList"
                    )
                    cloned.parameters.add(0, listParam)
                    val nameParam = origMd.parameters[fwd.nameParamIdx].nameAsString
                    val supParam = origMd.parameters[fwd.supplierParamIdx].nameAsString
                    val regCall = cloned.body.orElse(null)?.findAll(MethodCallExpr::class.java)?.singleOrNull { c ->
                        c.nameAsString == "register" && c.arguments.size == 2 &&
                            (c.arguments[0] as? NameExpr)?.nameAsString == nameParam &&
                            (c.arguments[1] as? NameExpr)?.nameAsString == supParam
                    } ?: continue
                    val wrapped = StaticJavaParser.parseExpression<com.github.javaparser.ast.expr.Expression>(
                        "modporterTrackTabItem(_mpTabList, $regCall)"
                    )
                    regCall.replace(wrapped)
                    Forge1192SemanticRewriters.ensureTrackItemHelperOnClass(ownerCls)
                    ownerCls.addMember(cloned)
                    ownerCtx.record(
                        ownerCtx.lineOf(cloned),
                        "Generate tab-tracking forwarder $helperName for ${fwd.methodName}(...)",
                        "",
                        helperName,
                        Forge1192SemanticRewriters.RULE_CREATIVE_TABS,
                    )
                }
            }
            val call = req.call
            if (call.parentNode.isEmpty) continue
            val before = call.toString()
            call.setName(helperName)
            call.arguments.add(0, NameExpr(req.trackerFieldName))
            req.ownerCuCtx.record(
                req.ownerCuCtx.lineOf(call),
                "Route ${fwd.methodName}(...) call through $helperName for 1.20.1 BuildCreativeModeTabContentsEvent",
                before,
                call.toString(),
                Forge1192SemanticRewriters.RULE_CREATIVE_TABS,
            )
        }
    }

    private fun wireProjectCreativeTabsAndListeners(
        contexts: List<Forge1192SemanticRewriters.FileRewriteContext>,
        defaultModId: String?,
    ) {
        val migratedTabSubclasses = mutableSetOf<String>()
        for (ctx in contexts) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.isInterface) continue
                val extendsTab = td.extendedTypes.any { it.nameAsString.substringAfterLast('.') == "CreativeModeTab" }
                if (!extendsTab) continue
                val callsBuilderSuper = td.constructors.any { ctor ->
                    ctor.body.statements.firstOrNull()?.toString()?.contains("CreativeModeTab.builder()") == true
                }
                if (callsBuilderSuper) {
                    migratedTabSubclasses += td.nameAsString
                    migratedTabSubclasses += Forge1192SemanticRewriters.typeFqn(ctx.cu, td)
                }
            }
        }
        val extraSubclassTabs = mutableListOf<Forge1192SemanticRewriters.ConvertedTabInfo>()
        if (migratedTabSubclasses.isNotEmpty()) {
            for (ctx in contexts) {
                for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    val ownerFqn = Forge1192SemanticRewriters.typeFqn(ctx.cu, td)
                    for (fd in td.fields) {
                        if (!fd.isStatic || fd.isPrivate) continue
                        for (vd in fd.variables) {
                            val init = vd.initializer.orElse(null) as? com.github.javaparser.ast.expr.ObjectCreationExpr ?: continue
                            val initName = init.type.nameWithScope
                            if (initName in migratedTabSubclasses || initName.substringAfterLast('.') in migratedTabSubclasses) {
                                val slug = vd.nameAsString.lowercase().replace(Regex("[^a-z0-9_./-]"), "_").ifBlank { "tab" }
                                extraSubclassTabs += Forge1192SemanticRewriters.ConvertedTabInfo("$ownerFqn.${vd.nameAsString}", slug)
                            }
                        }
                    }
                }
            }
        }
        val allTabs = contexts.flatMap { it.convertedCreativeTabs } + extraSubclassTabs
        val pendingTabs = contexts.flatMap { it.pendingCustomItemTabs }
        if (allTabs.isEmpty() && pendingTabs.isEmpty()) return

        var modCtx: Forge1192SemanticRewriters.FileRewriteContext? = null
        var modClass: ClassOrInterfaceDeclaration? = null
        for (ctx in contexts) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.annotations.any { it.nameAsString == "Mod" || it.nameAsString.endsWith(".Mod") }) {
                    modCtx = ctx
                    modClass = td
                    break
                }
            }
            if (modClass != null) break
        }
        val targetCtx = modCtx ?: return
        val targetClass = modClass ?: return
        val modId = defaultModId ?: return

        val ctor = targetClass.constructors.firstOrNull() ?: return
        val busExpr = Forge1192SemanticRewriters.findModBusExprInConstructor(ctor)
            ?: run {
                targetCtx.addImport("net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext")
                "FMLJavaModLoadingContext.get().getModEventBus()"
            }

        if (allTabs.isNotEmpty() && !targetCtx.cu.toString().contains("CREATIVE_MODE_TAB")) {
            val sb = StringBuilder()
            for (tab in allTabs.distinctBy { it.accessExpr }) {
                sb.append("    event.register(net.minecraft.core.registries.Registries.CREATIVE_MODE_TAB, helper -> helper.register(new ResourceLocation(\"")
                    .append(modId)
                    .append("\", \"")
                    .append(tab.keySlug)
                    .append("\"), ")
                    .append(tab.accessExpr)
                    .append("));\n")
            }
            val method = StaticJavaParser.parseMethodDeclaration(
                "private static void registerCreativeTabs(RegisterEvent event) {\n$sb}"
            )
            targetClass.addMember(method)
            targetCtx.addImport("net.minecraftforge.registries.RegisterEvent")
            targetCtx.addImport("net.minecraft.resources.ResourceLocation")
            ctor.body.addStatement(StaticJavaParser.parseStatement("$busExpr.addListener(${targetClass.nameAsString}::registerCreativeTabs);"))
            targetCtx.record(
                targetCtx.lineOf(targetClass),
                "Register migrated CreativeModeTab instances via RegisterEvent on mod event bus",
                "",
                "registerCreativeTabs",
                Forge1192SemanticRewriters.RULE_CREATIVE_TABS,
            )
        }

        for ((methodRef, _, _) in pendingTabs.distinct()) {
            val ctorText = ctor.body.toString()
            if (methodRef !in ctorText && methodRef !in targetCtx.cu.toString()) {
                ctor.body.addStatement(StaticJavaParser.parseStatement("$busExpr.addListener($methodRef);"))
                targetCtx.record(
                    targetCtx.lineOf(ctor),
                    "Wire BuildCreativeModeTabContentsEvent listener $methodRef on mod event bus",
                    "",
                    "$busExpr.addListener($methodRef);",
                    Forge1192SemanticRewriters.RULE_CREATIVE_TABS,
                )
            }
        }
    }
}
