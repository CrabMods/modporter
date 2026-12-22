package com.modporter.rules.forge1192to1201

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.FileRewriteContext
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_BLOCK_OVERRIDES
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_CONTAINER_AND_ITEMS
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_CREATIVE_TABS
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_DATA_PROVIDERS
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.RULE_LOOT_APIS
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.isSubtypeOf
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.resolveExprType
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.resolveTypeName
import com.modporter.rules.forge1192to1201.Forge1192SemanticRewriters.typeFqn

internal object Forge1192BlockLootRecipeRewriters {
    private val java17Parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))

    private val ARMOR_SLOT_TO_TYPE = mapOf(
        "HEAD" to "HELMET",
        "CHEST" to "CHESTPLATE",
        "LEGS" to "LEGGINGS",
        "FEET" to "BOOTS",
    )

    private val PACK_OUTPUT_DATA_PROVIDERS = setOf(
        "net.minecraftforge.client.model.generators.BlockModelProvider",
        "net.minecraftforge.client.model.generators.ItemModelProvider",
        "net.minecraftforge.client.model.generators.ModelProvider",
        "net.minecraftforge.client.model.generators.BlockStateProvider",
        "net.minecraftforge.common.data.LanguageProvider",
        "net.minecraftforge.common.data.SoundDefinitionsProvider",
        "net.minecraftforge.common.data.GlobalLootModifierProvider",
        "net.minecraftforge.common.data.ForgeBlockTagsProvider",
        "net.minecraftforge.common.data.BlockTagsProvider",
        "net.minecraftforge.common.data.DatapackBuiltinEntriesProvider",
        "net.minecraftforge.common.data.ParticleDescriptionProvider",
        "net.minecraftforge.common.data.SpriteSourceProvider",
        "net.minecraft.data.recipes.RecipeProvider",
        "net.minecraft.data.loot.LootTableProvider",
        "net.minecraft.data.advancements.AdvancementProvider",
        "net.minecraft.data.tags.TagsProvider",
        "net.minecraft.data.tags.BlockTagsProvider",
        "net.minecraft.data.tags.ItemTagsProvider",
        "net.minecraft.data.tags.FluidTagsProvider",
        "net.minecraft.data.tags.EntityTypeTagsProvider",
        "net.minecraft.data.tags.BiomeTagsProvider",
    )

    fun rewrite(ctx: FileRewriteContext) {
        rewriteItemAndBlockOverrides(ctx)
        rewriteLootApis(ctx)
        rewriteRecipeAndItemStackApis(ctx)
        rewriteArmorConstructors(ctx)
        rewriteDataProviderPackOutput(ctx)
        rewriteTagProviders1201(ctx)
        rewriteLootTableProviders1201(ctx)
        rewriteRecipeBuilderCategories1201(ctx)
        rewriteJei15Apis(ctx)
    }

    private fun rewriteItemAndBlockOverrides(ctx: FileRewriteContext) {
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val fqn = typeFqn(ctx.cu, td)
            if (isSubtypeOf(fqn, "net.minecraft.world.item.Item", ctx)) {
                for (md in td.methods) {
                    if (md.nameAsString == "getCreativeTabs" && md.parameters.isEmpty()) {
                        val ov = md.annotations.firstOrNull { it.nameAsString == "Override" }
                        if (ov != null) {
                            val decl = md.declarationAsString
                            ov.remove()
                            ctx.record(
                                ctx.lineOf(md),
                                "Remove @Override from deleted 1.20.1 IForgeItem#getCreativeTabs()",
                                "@Override $decl",
                                decl,
                                RULE_CREATIVE_TABS,
                            )
                        }
                    } else if (md.nameAsString == "onUsingTick" && md.parameters.size == 3 &&
                        td.methods.none { it.nameAsString == "onUseTick" && it.parameters.size == 4 }
                    ) {
                        val tIdx = ctx.sdkContext.targetIndex
                        if (tIdx != null &&
                            tIdx.findMethodByArity("net.minecraftforge.common.extensions.IForgeItem", "onUsingTick", 3).isEmpty() &&
                            tIdx.findMethodByArity("net.minecraft.world.item.Item", "onUseTick", 4).isNotEmpty()
                        ) {
                            val p0 = md.parameters[0]
                            val p1 = md.parameters[1]
                            val p2 = md.parameters[2]
                            if (p0.type.asString().substringAfterLast('.') == "ItemStack" &&
                                p1.type.asString().substringAfterLast('.') == "LivingEntity" &&
                                p2.type.asString() == "int"
                            ) {
                                val beforeSig = md.declarationAsString
                                val stackName = p0.nameAsString
                                val entityName = p1.nameAsString
                                val countName = p2.nameAsString
                                ctx.addImport("net.minecraft.world.level.Level")
                                md.setName("onUseTick")
                                md.setParameters(
                                    NodeList.nodeList(
                                        Parameter(StaticJavaParser.parseType("Level"), "level"),
                                        p1.clone(),
                                        p0.clone(),
                                        p2.clone(),
                                    ),
                                )
                                md.body.ifPresent { body ->
                                    for (sc in body.findAll(MethodCallExpr::class.java)) {
                                        if (sc.nameAsString == "onUsingTick" && sc.arguments.size == 3 &&
                                            sc.scope.orElse(null)?.toString() == "super"
                                        ) {
                                            sc.setName("onUseTick")
                                            val a0 = sc.arguments[0].clone()
                                            val a1 = sc.arguments[1].clone()
                                            val a2 = sc.arguments[2].clone()
                                            sc.setArguments(NodeList.nodeList(NameExpr("level"), a1, a0, a2))
                                        }
                                    }
                                }
                                ctx.record(
                                    ctx.lineOf(md),
                                    "Migrate deleted IForgeItem#onUsingTick($stackName, $entityName, $countName) to Item#onUseTick(Level, LivingEntity, ItemStack, int)",
                                    beforeSig,
                                    md.declarationAsString,
                                    RULE_CONTAINER_AND_ITEMS,
                                )
                            }
                        }
                    }
                }
            }
            if (isSubtypeOf(fqn, "net.minecraft.world.level.block.state.BlockBehaviour", ctx)) {
                for (md in td.methods) {
                    if (md.nameAsString == "isPossibleToRespawnInThis" && md.parameters.isEmpty()) {
                        val beforeSig = md.declarationAsString
                        ctx.addImport("net.minecraft.world.level.block.state.BlockState")
                        md.addParameter(Parameter(StaticJavaParser.parseType("BlockState"), "state"))
                        md.body.ifPresent { body ->
                            for (sc in body.findAll(MethodCallExpr::class.java)) {
                                if (sc.nameAsString == "isPossibleToRespawnInThis" &&
                                    sc.arguments.isEmpty() &&
                                    sc.scope.orElse(null)?.toString() == "super"
                                ) {
                                    sc.addArgument(NameExpr("state"))
                                }
                            }
                        }
                        ctx.record(
                            ctx.lineOf(md),
                            "Migrate 1.19.2 BlockBehaviour#isPossibleToRespawnInThis() to 1.20.1 (BlockState)",
                            beforeSig,
                            md.declarationAsString,
                            RULE_BLOCK_OVERRIDES,
                        )
                    } else if (md.nameAsString == "shouldCheckWeakPower" && md.parameters.size == 4) {
                        val p1 = md.parameters[1]
                        if (p1.type.asString().substringAfterLast('.') == "LevelReader") {
                            val beforeSig = md.declarationAsString
                            ctx.addImport("net.minecraft.world.level.SignalGetter")
                            p1.setType("SignalGetter")
                            ctx.record(
                                ctx.lineOf(md),
                                "Migrate IForgeBlock#shouldCheckWeakPower second parameter LevelReader -> SignalGetter",
                                beforeSig,
                                md.declarationAsString,
                                RULE_BLOCK_OVERRIDES,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun rewriteLootApis(ctx: FileRewriteContext) {
        val targetIdx = ctx.sdkContext.targetIndex
        val replacedBuilderTypes = mutableSetOf<String>()
        val builderSeeds = mutableMapOf<String, Expression>()

        // 1. Rewrite each non-copy-ctor `LootContext.Builder` type reference to `LootParams.Builder`
        val copyBuilderVars = ctx.cu.findAll(VariableDeclarator::class.java)
            .filter { vd ->
                val initOce = vd.initializer.orElse(null) as? ObjectCreationExpr
                val arg0Type = initOce?.arguments?.firstOrNull()?.let { resolveExprType(it, ctx) }
                arg0Type != null && (arg0Type.endsWith(".LootContext") || arg0Type.endsWith(".LootParams"))
            }
            .map { it.nameAsString }
            .toSet()
        for (t in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            val scope = t.scope.orElse(null) ?: continue
            if (t.nameAsString != "Builder") continue
            if (scope.asString() != "LootContext" && scope.asString() != "net.minecraft.world.level.storage.loot.LootContext") continue
            if (resolveTypeName(scope.asString(), ctx) != "net.minecraft.world.level.storage.loot.LootContext") continue
            val parent = t.parentNode.orElse(null)
            if (parent is ObjectCreationExpr && parent.type === t) {
                val arg0Type = parent.arguments.firstOrNull()?.let { resolveExprType(it, ctx) }
                val isCopyCtor = arg0Type != null && (arg0Type.endsWith(".LootContext") || arg0Type.endsWith(".LootParams"))
                if (isCopyCtor) continue
            } else if (parent is VariableDeclarator && parent.nameAsString in copyBuilderVars) {
                continue
            }
            val before = t.toString()
            ctx.addImport("net.minecraft.world.level.storage.loot.LootParams")
            t.setScope(StaticJavaParser.parseClassOrInterfaceType("LootParams"))
            replacedBuilderTypes += "builder"
            ctx.record(ctx.lineOf(t), "Migrate LootContext.Builder to 1.20.1 LootParams.Builder", before, t.toString(), RULE_LOOT_APIS)
        }
        // Also migrate variable types initialized from `new LootParams.Builder(...)`
        for (vd in ctx.cu.findAll(VariableDeclarator::class.java).toList()) {
            val ts = vd.type.asString()
            if (ts == "LootContext.Builder" || ts.endsWith(".LootContext.Builder")) {
                val initStr = vd.initializer.map { it.toString() }.orElse("")
                if ("LootParams.Builder" in initStr) {
                    ctx.addImport("net.minecraft.world.level.storage.loot.LootParams")
                    vd.setType("LootParams.Builder")
                    ctx.record(ctx.lineOf(vd), "Migrate LootContext.Builder variable to LootParams.Builder", ts, "LootParams.Builder", RULE_LOOT_APIS)
                }
            }
        }
        if (replacedBuilderTypes.isNotEmpty() && ctx.impMap["LootContext"] == "net.minecraft.world.level.storage.loot.LootContext") {
            val stillUsesLootContext = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "LootContext" } ||
                ctx.cu.findAll(FieldAccessExpr::class.java).any { it.scope.toString().endsWith("LootContext") } ||
                ctx.cu.findAll(MethodCallExpr::class.java).any { it.scope.orElse(null)?.toString()?.endsWith("LootContext") == true }
            if (!stillUsesLootContext) {
                ctx.removeImport("net.minecraft.world.level.storage.loot.LootContext")
            }
        }

        // 2. Strip deleted 1.20.1 LootParams.Builder#withRandom(RandomSource) and withOptionalRandomSeed(long) (remembering seed for LootTable#fill)
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "withRandom" && mc.nameAsString != "withOptionalRandomSeed") continue
            if (mc.arguments.size != 1) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeType = resolveExprType(scope, ctx)
            val isBuilderChain = (scopeType != null && (scopeType.endsWith("LootParams\$Builder") || scopeType.endsWith("LootParams.Builder"))) ||
                "LootParams.Builder" in scope.toString()
            if (!isBuilderChain) continue
            if (mc.nameAsString == "withOptionalRandomSeed") {
                mc.findAncestor(VariableDeclarator::class.java).ifPresent { vd ->
                    builderSeeds[vd.nameAsString] = mc.arguments[0].clone()
                }
            }
            val before = mc.toString()
            val stripped = scope.clone()
            mc.replace(stripped)
            ctx.record(ctx.lineOf(stripped), "Strip deleted 1.20.1 LootParams.Builder#${mc.nameAsString}(...)", before, stripped.toString(), RULE_LOOT_APIS)
        }

        // 3. Migrate 2-arg LootTable#fill(container, params) -> 3-arg fill(container, params, seed)
        val hasFill2 = targetIdx != null && targetIdx.findMethodByArity("net.minecraft.world.level.storage.loot.LootTable", "fill", 2).isNotEmpty()
        if (!hasFill2) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "fill" || mc.arguments.size != 2) continue
                val recv = mc.scope.orElse(null) ?: continue
                val recvType = resolveExprType(recv, ctx)
                if (recvType != "net.minecraft.world.level.storage.loot.LootTable") continue
                val paramsArg = mc.arguments[1]
                val seedExpr = (paramsArg as? MethodCallExpr)
                    ?.scope?.orElse(null)?.toString()
                    ?.let { builderSeeds[it] }
                    ?: StaticJavaParser.parseExpression("0L")
                val before = mc.toString()
                mc.addArgument(seedExpr.clone())
                ctx.record(ctx.lineOf(mc), "Migrate 2-arg LootTable#fill(container, params) to 1.20.1 3-arg fill(container, params, seed)", before, mc.toString(), RULE_LOOT_APIS)
            }
        }

        // 4. Migrate LootContext local variables initialized from LootParams.Builder#create(...)
        val lootParamsBuilderVars = ctx.cu.findAll(VariableDeclarator::class.java)
            .filter { vd ->
                val ts = vd.type.asString()
                ts == "LootParams.Builder" || ts.endsWith(".LootParams.Builder")
            }
            .map { it.nameAsString }
            .toSet()
        for (vd in ctx.cu.findAll(VariableDeclarator::class.java).toList()) {
            val tName = vd.type.asString().substringAfterLast('.')
            if (tName != "LootContext") continue
            val init = vd.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (init.nameAsString != "create") continue
            val sc = init.scope.orElse(null) ?: continue
            val isParamsBuilder = sc.toString() in lootParamsBuilderVars ||
                "LootParams.Builder" in sc.toString() ||
                resolveExprType(sc, ctx)?.endsWith("LootParams\$Builder") == true
            if (!isParamsBuilder) continue
            val before = vd.toString()
            ctx.addImport("net.minecraft.world.level.storage.loot.LootParams")
            vd.setType("LootParams")
            ctx.record(ctx.lineOf(vd), "Migrate LootContext local initialized from LootParams.Builder#create(...) to LootParams", before, vd.toString(), RULE_LOOT_APIS)
        }

        // 5. LootContext#getLootTable(rl) -> getLevel().getServer().getLootData().getLootTable(rl)
        val hasCtxGetLootTable = targetIdx != null && targetIdx.findMethodByArity("net.minecraft.world.level.storage.loot.LootContext", "getLootTable", 1).isNotEmpty()
        if (!hasCtxGetLootTable) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getLootTable" || mc.arguments.size != 1) continue
                val recv = mc.scope.orElse(null) ?: continue
                val recvType = resolveExprType(recv, ctx)
                if (recvType != "net.minecraft.world.level.storage.loot.LootContext" &&
                    recvType != "net.minecraft.world.level.storage.loot.LootParams"
                ) continue
                val before = mc.toString()
                val repl = StaticJavaParser.parseExpression<Expression>("$recv.getLevel().getServer().getLootData().getLootTable(${mc.arguments[0]})")
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate LootContext#getLootTable(...) to getLevel().getServer().getLootData().getLootTable(...)", before, repl.toString(), RULE_LOOT_APIS)
            }
        }

        // 6. new LootContext.Builder(oldCtx).create(LootContextParamSet) -> .create(oldCtx.getQueriedLootTableId())
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "create" || mc.arguments.size != 1) continue
            val oce = mc.scope.orElse(null) as? ObjectCreationExpr ?: continue
            if (oce.type.nameAsString != "Builder" || oce.type.scope.map { it.nameAsString }.orElse("") != "LootContext") continue
            if (oce.arguments.size != 1) continue
            val arg0Type = resolveExprType(mc.arguments[0], ctx) ?: continue
            if (!arg0Type.endsWith("LootContextParamSet")) continue
            val before = mc.toString()
            mc.setArgument(0, MethodCallExpr(oce.arguments[0].clone(), "getQueriedLootTableId"))
            ctx.record(ctx.lineOf(mc), "Migrate LootContext.Builder(ctx).create(ParamSet) to create(ctx.getQueriedLootTableId())", before, mc.toString(), RULE_LOOT_APIS)
        }

        // 7. `Map<LootContextParam<?>, Object> originParams = ctx.params; Set<...> s = Sets.difference(req, originParams.keySet()); return s.isEmpty();` -> `return req.stream().allMatch(ctx::hasParam);`
        for (md in ctx.cu.findAll(MethodDeclaration::class.java)) {
            val body = md.body.orElse(null) ?: continue
            val stmts = body.statements
            if (stmts.size != 3) continue
            val s0 = stmts[0] as? ExpressionStmt ?: continue
            val s1 = stmts[1] as? ExpressionStmt ?: continue
            val s2 = stmts[2] as? com.github.javaparser.ast.stmt.ReturnStmt ?: continue
            val v0 = (s0.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr)?.variables?.singleOrNull() ?: continue
            val init0 = v0.initializer.orElse(null) as? FieldAccessExpr ?: continue
            if (init0.nameAsString != "params") continue
            if (resolveExprType(init0.scope, ctx) != "net.minecraft.world.level.storage.loot.LootContext") continue
            val v1 = (s1.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr)?.variables?.singleOrNull() ?: continue
            val diffCall = v1.initializer.orElse(null) as? MethodCallExpr ?: continue
            if (diffCall.nameAsString != "difference" || diffCall.arguments.size != 2) continue
            if (diffCall.arguments[1].toString() != "${v0.nameAsString}.keySet()") continue
            val retExpr = s2.expression.orElse(null) as? MethodCallExpr ?: continue
            if (retExpr.nameAsString != "isEmpty" || retExpr.scope.orElse(null)?.toString() != v1.nameAsString) continue
            val reqExpr = diffCall.arguments[0]
            val ctxExpr = init0.scope
            val before = body.toString().trim()
            body.setStatements(NodeList(StaticJavaParser.parseStatement("return $reqExpr.stream().allMatch($ctxExpr::hasParam);")))
            ctx.record(ctx.lineOf(body), "Migrate LootContext#params map difference check to LootContext#hasParam", before, body.toString().trim(), RULE_LOOT_APIS)
        }

        // 8. Rewrite 1-arg LootTable#getRandomItems(LootContext) -> 2-arg void getRandomItems(LootContext, Consumer<ItemStack>)
        val hasGetRandomItemsLootCtx1 = targetIdx != null &&
            targetIdx.visibleMethod("net.minecraft.world.level.storage.loot.LootTable", "getRandomItems", "(Lnet/minecraft/world/level/storage/loot/LootContext;)") != null
        if (!hasGetRandomItemsLootCtx1) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getRandomItems" || mc.arguments.size != 1) continue
                val tableExpr = mc.scope.orElse(null) ?: continue
                val tableType = resolveExprType(tableExpr, ctx)
                val looksLikeTable = tableType == "net.minecraft.world.level.storage.loot.LootTable" ||
                    (tableExpr is MethodCallExpr && tableExpr.nameAsString == "getLootTable")
                if (!looksLikeTable) continue
                val arg0 = mc.arguments[0]
                if (resolveExprType(arg0, ctx) != "net.minecraft.world.level.storage.loot.LootContext") continue
                val parent = mc.parentNode.orElse(null)
                if (parent is ReturnStmt) {
                    val block = parent.parentNode.orElse(null) as? BlockStmt ?: continue
                    val idx = block.statements.indexOf(parent)
                    if (idx < 0) continue
                    val before = parent.toString().trim()
                    ctx.addImport("java.util.ArrayList")
                    ctx.addImport("java.util.List")
                    ctx.addImport("net.minecraft.world.item.ItemStack")
                    val s1 = StaticJavaParser.parseStatement("List<ItemStack> _mpLootItems = new ArrayList<>();")
                    val s2 = StaticJavaParser.parseStatement("$tableExpr.getRandomItems($arg0, _mpLootItems::add);")
                    val s3 = StaticJavaParser.parseStatement("return _mpLootItems;")
                    block.statements.set(idx, s1)
                    block.statements.add(idx + 1, s2)
                    block.statements.add(idx + 2, s3)
                    ctx.record(ctx.lineOf(s1), "Migrate LootTable#getRandomItems(LootContext) return to Consumer<ItemStack> collector", before, "$s1 $s2 $s3", RULE_LOOT_APIS)
                } else if (parent is VariableDeclarator) {
                    val vde = parent.parentNode.orElse(null) as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
                    val es = vde.parentNode.orElse(null) as? ExpressionStmt ?: continue
                    val block = es.parentNode.orElse(null) as? BlockStmt ?: continue
                    if (vde.variables.size != 1) continue
                    val idx = block.statements.indexOf(es)
                    if (idx < 0) continue
                    val varName = parent.nameAsString
                    val before = es.toString().trim()
                    ctx.addImport("java.util.ArrayList")
                    ctx.addImport("java.util.List")
                    ctx.addImport("net.minecraft.world.item.ItemStack")
                    val s1 = StaticJavaParser.parseStatement("List<ItemStack> $varName = new ArrayList<>();")
                    val s2 = StaticJavaParser.parseStatement("$tableExpr.getRandomItems($arg0, $varName::add);")
                    block.statements.set(idx, s1)
                    block.statements.add(idx + 1, s2)
                    ctx.record(ctx.lineOf(s1), "Migrate LootTable#getRandomItems(LootContext) local to Consumer<ItemStack> collector", before, "$s1 $s2", RULE_LOOT_APIS)
                }
            }
        }

        // 9. <server>.getLootTables().get(rl) -> <server>.getLootData().getLootTable(rl)
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "get" || mc.arguments.size != 1) continue
            val lootTablesCall = mc.scope.orElse(null) as? MethodCallExpr ?: continue
            if (lootTablesCall.nameAsString != "getLootTables" || lootTablesCall.arguments.isNotEmpty()) continue
            val serverExpr = lootTablesCall.scope.orElse(null) ?: continue
            val serverType = resolveExprType(serverExpr, ctx)
            val looksLikeServer = (serverType != null && isSubtypeOf(serverType, "net.minecraft.server.MinecraftServer", ctx)) ||
                serverExpr.toString().endsWith("getServer()") ||
                "getServer()" in serverExpr.toString()
            if (!looksLikeServer) continue
            val before = mc.toString()
            lootTablesCall.setName("getLootData")
            mc.setName("getLootTable")
            ctx.record(ctx.lineOf(mc), "Migrate MinecraftServer#getLootTables().get(...) to getLootData().getLootTable(...)", before, mc.toString(), RULE_LOOT_APIS)
        }
    }

    private fun rewriteRecipeAndItemStackApis(ctx: FileRewriteContext) {
        // 1. Update Recipe subclass overrides (getResultItem(), assemble(C)) BEFORE updating call sites
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val fqn = typeFqn(ctx.cu, td)
            if (!isSubtypeOf(fqn, "net.minecraft.world.item.crafting.Recipe", ctx)) continue
            for (md in td.methods) {
                if (md.nameAsString == "getResultItem" && md.parameters.isEmpty()) {
                    val beforeSig = md.declarationAsString
                    ctx.addImport("net.minecraft.core.RegistryAccess")
                    md.addParameter(Parameter(StaticJavaParser.parseType("RegistryAccess"), "registryAccess"))
                    ctx.record(ctx.lineOf(md), "Migrate 1.19.2 Recipe#getResultItem() override to getResultItem(RegistryAccess)", beforeSig, md.declarationAsString, RULE_CONTAINER_AND_ITEMS)
                } else if (md.nameAsString == "assemble" && md.parameters.size == 1) {
                    val beforeSig = md.declarationAsString
                    ctx.addImport("net.minecraft.core.RegistryAccess")
                    md.addParameter(Parameter(StaticJavaParser.parseType("RegistryAccess"), "registryAccess"))
                    ctx.record(ctx.lineOf(md), "Migrate 1.19.2 Recipe#assemble(C) override to assemble(C, RegistryAccess)", beforeSig, md.declarationAsString, RULE_CONTAINER_AND_ITEMS)
                }
            }
        }

        // 2. Migrate 0-arg Recipe#getResultItem() call sites -> getResultItem(RegistryAccess)
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getResultItem" || mc.arguments.isNotEmpty()) continue
            val recv = mc.scope.orElse(null)
            val recvType = when {
                recv == null || recv is ThisExpr -> mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { typeFqn(ctx.cu, it) }
                else -> resolveExprType(recv, ctx)
            } ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.world.item.crafting.Recipe", ctx)) continue
            val accessExpr = Forge1192EntityAndApiRewriters.inferRegistryAccessExpr(mc, ctx) ?: continue
            val before = mc.toString()
            mc.addArgument(accessExpr)
            ctx.record(ctx.lineOf(mc), "Add RegistryAccess argument to 1.20.1 Recipe#getResultItem()", before, mc.toString(), RULE_CONTAINER_AND_ITEMS)
        }

        // 3. Migrate 1-arg RecipeHolder#awardUsedRecipes(player) -> awardUsedRecipes(player, Collections.emptyList())
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "awardUsedRecipes" || mc.arguments.size != 1) continue
            val recv = mc.scope.orElse(null)
            val recvType = when {
                recv == null || recv is ThisExpr -> mc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { typeFqn(ctx.cu, it) }
                else -> resolveExprType(recv, ctx)
            } ?: continue
            if (!isSubtypeOf(recvType, "net.minecraft.world.inventory.RecipeHolder", ctx)) continue
            val before = mc.toString()
            ctx.addImport("java.util.Collections")
            mc.addArgument(StaticJavaParser.parseExpression("Collections.emptyList()"))
            ctx.record(ctx.lineOf(mc), "Add List<ItemStack> argument to 1.20.1 RecipeHolder#awardUsedRecipes(...)", before, mc.toString(), RULE_CONTAINER_AND_ITEMS)
        }

        // 4. ItemStack.isSame(a, b) -> ItemStack.isSameItem(a, b)
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "isSame" || mc.arguments.size != 2) continue
            val scopeStr = mc.scope.orElse(null)?.toString() ?: continue
            if (scopeStr != "ItemStack" && scopeStr != "net.minecraft.world.item.ItemStack") continue
            if (resolveTypeName(scopeStr, ctx) != "net.minecraft.world.item.ItemStack") continue
            val before = mc.toString()
            mc.setName("isSameItem")
            ctx.record(ctx.lineOf(mc), "Migrate ItemStack.isSame(a, b) to ItemStack.isSameItem(a, b)", before, mc.toString(), RULE_CONTAINER_AND_ITEMS)
        }

        // 5. SimpleRecipeSerializer -> SimpleCraftingRecipeSerializer
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val oldSimpleSerFqn = "net.minecraft.world.item.crafting.SimpleRecipeSerializer"
        val newSimpleSerFqn = "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer"
        if (!targetIndex.has(oldSimpleSerFqn) && targetIndex.has(newSimpleSerFqn)) {
            var replacedSer = false
            for (t in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
                val raw = t.nameWithScope.substringBefore('<')
                if (raw != "SimpleRecipeSerializer" && raw != oldSimpleSerFqn) continue
                if (resolveTypeName(raw, ctx) != oldSimpleSerFqn) continue
                val before = t.toString()
                ctx.addImport(newSimpleSerFqn)
                t.setName("SimpleCraftingRecipeSerializer")
                t.removeScope()
                replacedSer = true
                ctx.record(ctx.lineOf(t), "Migrate SimpleRecipeSerializer to SimpleCraftingRecipeSerializer", before, t.toString(), RULE_CONTAINER_AND_ITEMS)
            }
            if (replacedSer) {
                val stillUsed = ctx.cu.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == "SimpleRecipeSerializer" }
                if (!stillUsed) ctx.removeImport(oldSimpleSerFqn)
            }
        }

        // 6. CustomRecipe subclass 1-arg (ResourceLocation) constructor -> (ResourceLocation, CraftingBookCategory)
        val customRecipeFqn = "net.minecraft.world.item.crafting.CustomRecipe"
        val categoryFqn = "net.minecraft.world.item.crafting.CraftingBookCategory"
        if (targetIndex.constructors(customRecipeFqn).none { it.arity == 1 } &&
            targetIndex.constructors(customRecipeFqn).any {
                it.params == "(Lnet/minecraft/resources/ResourceLocation;Lnet/minecraft/world/item/crafting/CraftingBookCategory;)"
            }
        ) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.isInterface) continue
                val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) } ?: continue
                if (directSuper != customRecipeFqn) continue
                val alreadyHas2Arg = td.constructors.any { c ->
                    c.parameters.size == 2 &&
                        c.parameters[1].type.asString().substringAfterLast('.') == "CraftingBookCategory"
                }
                if (alreadyHas2Arg) continue
                for (ctor in td.constructors) {
                    if (ctor.parameters.size != 1) continue
                    val p0 = ctor.parameters[0]
                    if (resolveTypeName(p0.type.asString(), ctx) != "net.minecraft.resources.ResourceLocation") continue
                    val superCall = ctor.findAll(ExplicitConstructorInvocationStmt::class.java)
                        .singleOrNull { !it.isThis && it.arguments.size == 1 } ?: continue
                    val beforeSig = ctor.declarationAsString
                    ctx.addImport(categoryFqn)
                    ctor.addParameter(Parameter(StaticJavaParser.parseType("CraftingBookCategory"), "category"))
                    superCall.arguments.add(NameExpr("category"))
                    ctx.record(ctx.lineOf(ctor), "Add CraftingBookCategory parameter to 1.20.1 CustomRecipe subclass constructor", beforeSig, ctor.declarationAsString, RULE_CONTAINER_AND_ITEMS)
                }
            }
        }
    }

    private fun convertSlotToArmorType(slotExpr: Expression, ctx: FileRewriteContext): Expression? {
        if (slotExpr is FieldAccessExpr && slotExpr.scope.toString().substringAfterLast('.') == "EquipmentSlot") {
            val mapped = ARMOR_SLOT_TO_TYPE[slotExpr.nameAsString] ?: return null
            ctx.addImport("net.minecraft.world.item.ArmorItem")
            return StaticJavaParser.parseExpression("ArmorItem.Type.$mapped")
        }
        val slotType = resolveExprType(slotExpr, ctx)
        if (slotType != null && slotType != "net.minecraft.world.entity.EquipmentSlot") return null
        if (slotType == null && ctx.impMap["EquipmentSlot"] != "net.minecraft.world.entity.EquipmentSlot") return null
        ctx.addImport("net.minecraft.world.item.ArmorItem")
        return java17Parser.parseExpression<Expression>(
            "switch ($slotExpr) { case HEAD -> ArmorItem.Type.HELMET; case CHEST -> ArmorItem.Type.CHESTPLATE; case LEGS -> ArmorItem.Type.LEGGINGS; case FEET -> ArmorItem.Type.BOOTS; default -> throw new IllegalArgumentException(\"Unsupported armor slot: \" + $slotExpr); }"
        ).result.orElseThrow()
    }

    private fun rewriteArmorConstructors(ctx: FileRewriteContext) {
        // Direct subclasses of ArmorItem: super(material, slotExpr, properties) -> super(material, ArmorItem.Type..., properties)
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) } ?: continue
            if (directSuper != "net.minecraft.world.item.ArmorItem") continue
            for (ctor in td.constructors) {
                for (eci in ctor.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                    if (eci.isThis || eci.arguments.size != 3) continue
                    val converted = convertSlotToArmorType(eci.arguments[1], ctx) ?: continue
                    val before = eci.toString()
                    eci.setArgument(1, converted)
                    ctx.record(ctx.lineOf(eci), "Migrate ArmorItem super(..., EquipmentSlot, ...) to ArmorItem.Type", before, eci.toString(), RULE_CONTAINER_AND_ITEMS)
                }
            }
        }
        // Direct new ArmorItem(material, slotExpr, properties)
        for (oce in ctx.cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString != "ArmorItem" || oce.arguments.size != 3 || oce.anonymousClassBody.isPresent) continue
            val resolved = resolveTypeName(oce.type.nameWithScope, ctx)
            if (resolved != "net.minecraft.world.item.ArmorItem") continue
            val converted = convertSlotToArmorType(oce.arguments[1], ctx) ?: continue
            val before = oce.toString()
            oce.setArgument(1, converted)
            ctx.record(ctx.lineOf(oce), "Migrate new ArmorItem(..., EquipmentSlot, ...) to ArmorItem.Type", before, oce.toString(), RULE_CONTAINER_AND_ITEMS)
        }

        // ArmorMaterial implementations (enum or class): getDurabilityForSlot/getDefenseForSlot(EquipmentSlot) -> *ForType(ArmorItem.Type)
        for (td in ctx.cu.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)) {
            val fqn = typeFqn(ctx.cu, td)
            if (!isSubtypeOf(fqn, "net.minecraft.world.item.ArmorMaterial", ctx)) continue
            for (md in td.methods) {
                val targetName = when {
                    md.nameAsString == "getDurabilityForSlot" && md.parameters.size == 1 -> "getDurabilityForType"
                    md.nameAsString == "getDefenseForSlot" && md.parameters.size == 1 -> "getDefenseForType"
                    else -> null
                } ?: continue
                val param = md.parameters[0]
                if (resolveTypeName(param.type.asString(), ctx) != "net.minecraft.world.entity.EquipmentSlot") continue
                val pName = param.nameAsString
                val beforeSig = md.declarationAsString
                md.setName(targetName)
                param.setType("ArmorItem.Type")
                ctx.addImport("net.minecraft.world.item.ArmorItem")
                md.body.ifPresent { body ->
                    for (ne in body.findAll(NameExpr::class.java).toList()) {
                        if (ne.nameAsString != pName) continue
                        val p = ne.parentNode.orElse(null)
                        if (p is FieldAccessExpr && p.nameAsString == pName) continue
                        if (p is MethodCallExpr && p.nameAsString == pName && p.scope.isEmpty) continue
                        ne.replace(MethodCallExpr(NameExpr(pName), "getSlot"))
                    }
                }
                ctx.record(ctx.lineOf(md), "Migrate ArmorMaterial method to $targetName(ArmorItem.Type)", beforeSig, md.declarationAsString, RULE_CONTAINER_AND_ITEMS)
            }
        }

        // ArmorItem.slot field removed in 1.19.4 -> getType().getSlot()
        val targetIndex = ctx.sdkContext.targetIndex
        if (targetIndex != null &&
            targetIndex.findField("net.minecraft.world.item.ArmorItem", "slot") == null &&
            targetIndex.findMethodByArity("net.minecraft.world.item.ArmorItem", "getType", 0).isNotEmpty()
        ) {
            fun isShadowed(node: com.github.javaparser.ast.Node, name: String): Boolean {
                var cur: com.github.javaparser.ast.Node? = node
                while (cur != null) {
                    val curNode = cur ?: break
                    if (curNode is com.github.javaparser.ast.body.CallableDeclaration<*>) {
                        if (curNode.parameters.any { it.nameAsString == name }) return true
                        if (curNode.findAll(VariableDeclarator::class.java).any { it.nameAsString == name }) return true
                    }
                    if (curNode is ClassOrInterfaceDeclaration) {
                        if (curNode.fields.any { fd -> fd.variables.any { it.nameAsString == name } }) return true
                    }
                    cur = curNode.parentNode.orElse(null)
                }
                return false
            }
            for (fa in ctx.cu.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString != "slot") continue
                val scType = resolveExprType(fa.scope, ctx) ?: continue
                if (!isSubtypeOf(scType, "net.minecraft.world.item.ArmorItem", ctx)) continue
                val before = fa.toString()
                val repl = StaticJavaParser.parseExpression<Expression>("${fa.scope}.getType().getSlot()")
                fa.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate removed ArmorItem#slot field to getType().getSlot()", before, repl.toString(), RULE_CONTAINER_AND_ITEMS)
            }
            for (ne in ctx.cu.findAll(NameExpr::class.java).toList()) {
                if (ne.nameAsString != "slot") continue
                val parent = ne.parentNode.orElse(null)
                if (parent is FieldAccessExpr && parent.nameAsString == "slot") continue
                if (parent is MethodCallExpr && parent.nameAsString == "slot" && parent.scope.isEmpty) continue
                if (isShadowed(ne, "slot")) continue
                val enclosingCls = ne.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: continue
                var ownerArmorCls: ClassOrInterfaceDeclaration? = null
                var cur: ClassOrInterfaceDeclaration? = enclosingCls
                while (cur != null) {
                    val curCls = cur ?: break
                    if (isSubtypeOf(typeFqn(ctx.cu, curCls), "net.minecraft.world.item.ArmorItem", ctx)) {
                        ownerArmorCls = curCls
                        break
                    }
                    cur = curCls.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                }
                if (ownerArmorCls == null) continue
                val insideAnonOrInner = enclosingCls !== ownerArmorCls || ne.findAncestor(ObjectCreationExpr::class.java)
                    .map { it.anonymousClassBody.isPresent }.orElse(false)
                val exprText = if (insideAnonOrInner) "${ownerArmorCls.nameAsString}.this.getType().getSlot()" else "this.getType().getSlot()"
                val before = ne.toString()
                val repl = StaticJavaParser.parseExpression<Expression>(exprText)
                ne.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate removed ArmorItem#slot field to $exprText", before, repl.toString(), RULE_CONTAINER_AND_ITEMS)
            }
        }

        // ArmorMaterial#getDefenseForSlot / getDurabilityForSlot call sites -> *ForType(ArmorItem.Type)
        if (targetIndex != null &&
            targetIndex.findMethodByArity("net.minecraft.world.item.ArmorMaterial", "getDefenseForSlot", 1).isEmpty() &&
            targetIndex.findMethodByArity("net.minecraft.world.item.ArmorMaterial", "getDefenseForType", 1).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                val targetName = when {
                    mc.nameAsString == "getDefenseForSlot" && mc.arguments.size == 1 -> "getDefenseForType"
                    mc.nameAsString == "getDurabilityForSlot" && mc.arguments.size == 1 -> "getDurabilityForType"
                    else -> null
                } ?: continue
                val scope = mc.scope.orElse(null) ?: continue
                val scopeType = resolveExprType(scope, ctx) ?: continue
                if (!isSubtypeOf(scopeType, "net.minecraft.world.item.ArmorMaterial", ctx)) continue
                val arg = mc.arguments[0]
                val newArg = if (arg is MethodCallExpr && arg.nameAsString == "getSlot" && arg.arguments.isEmpty()) {
                    val inner = arg.scope.orElse(null)
                    if (inner is MethodCallExpr && inner.nameAsString == "getType" && inner.arguments.isEmpty()) {
                        inner.clone()
                    } else {
                        convertSlotToArmorType(arg, ctx) ?: continue
                    }
                } else {
                    convertSlotToArmorType(arg, ctx) ?: continue
                }
                val before = mc.toString()
                mc.setName(targetName)
                mc.setArgument(0, newArg)
                ctx.record(ctx.lineOf(mc), "Migrate ArmorMaterial#${before.substringAfter('.').substringBefore('(')} call site to $targetName", before, mc.toString(), RULE_CONTAINER_AND_ITEMS)
            }
        }
    }

    private fun rewriteJei15Apis(ctx: FileRewriteContext) {
        // 1. IIngredientManager#getIngredientType(arg) -> getIngredientTypeChecked(arg).orElseThrow()
        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.nameAsString != "getIngredientType" || mc.arguments.size != 1) continue
            val scope = mc.scope.orElse(null) ?: continue
            val scopeType = resolveExprType(scope, ctx)
            val isJeiMgr = (scopeType != null && isSubtypeOf(scopeType, "mezz.jei.api.runtime.IIngredientManager", ctx)) ||
                scope.toString().endsWith("getIngredientManager()")
            if (!isJeiMgr) continue
            val before = mc.toString()
            val checkedCall = MethodCallExpr(scope.clone(), "getIngredientTypeChecked", NodeList.nodeList(mc.arguments[0].clone()))
            val repl = MethodCallExpr(checkedCall, "orElseThrow")
            mc.replace(repl)
            ctx.record(ctx.lineOf(repl), "Migrate JEI IIngredientManager#getIngredientType to getIngredientTypeChecked(...).orElseThrow()", before, repl.toString(), RULE_CONTAINER_AND_ITEMS)
        }

        // 2. Remove @Override from deleted IGhostIngredientHandler#getTargets (3 params)
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val fqn = typeFqn(ctx.cu, td)
            if (!isSubtypeOf(fqn, "mezz.jei.api.gui.handlers.IGhostIngredientHandler", ctx)) continue
            for (md in td.methods) {
                if (md.nameAsString == "getTargets" && md.parameters.size == 3) {
                    val ov = md.annotations.firstOrNull { it.nameAsString == "Override" }
                    if (ov != null) {
                        val decl = md.declarationAsString
                        ov.remove()
                        ctx.record(ctx.lineOf(md), "Remove @Override from deleted JEI 15 IGhostIngredientHandler#getTargets", "@Override $decl", decl, RULE_CONTAINER_AND_ITEMS)
                    }
                }
            }
        }
    }

    private fun rewriteDataProviderPackOutput(ctx: FileRewriteContext) {
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) } ?: continue
            if (directSuper !in PACK_OUTPUT_DATA_PROVIDERS) continue
            for (ctor in td.findAll(ConstructorDeclaration::class.java)) {
                for (eci in ctor.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                    if (eci.isThis || eci.arguments.isEmpty()) continue
                    val arg0 = eci.arguments[0]
                    val arg0Type = resolveExprType(arg0, ctx)
                    val isDataGen = arg0Type == "net.minecraft.data.DataGenerator" ||
                        (arg0 is NameExpr && ctor.parameters.any {
                            it.nameAsString == arg0.nameAsString && it.type.asString().substringAfterLast('.') == "DataGenerator"
                        })
                    if (!isDataGen) continue
                    val before = eci.toString()
                    eci.setArgument(0, MethodCallExpr(arg0.clone(), "getPackOutput"))
                    ctx.record(ctx.lineOf(eci), "Migrate 1.19.2 DataProvider super(DataGenerator, ...) to generator.getPackOutput()", before, eci.toString(), RULE_DATA_PROVIDERS)
                }
            }
        }

        val targetIndex = ctx.sdkContext.targetIndex ?: return
        // DataProvider#run(CachedOutput) void -> CompletableFuture<?>
        if (targetIndex.findMethodByArity("net.minecraft.data.DataProvider", "run", 1)
                .singleOrNull()?.returnType == "Ljava/util/concurrent/CompletableFuture;"
        ) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.isInterface) continue
                if (!isSubtypeOf(typeFqn(ctx.cu, td), "net.minecraft.data.DataProvider", ctx)) continue
                for (md in td.methods) {
                    if (md.nameAsString != "run" || md.parameters.size != 1 || !md.type.isVoidType) continue
                    val beforeSig = md.declarationAsString
                    ctx.addImport("java.util.concurrent.CompletableFuture")
                    md.setType(StaticJavaParser.parseType("CompletableFuture<?>"))
                    md.thrownExceptions.removeIf { it.asString().substringAfterLast('.') == "IOException" }
                    md.body.ifPresent { body ->
                        for (cc in body.findAll(com.github.javaparser.ast.stmt.CatchClause::class.java)) {
                            val tryBody = cc.findAncestor(com.github.javaparser.ast.stmt.TryStmt::class.java)
                                .map { it.tryBlock.toString() }.orElse("")
                            if ("saveStable" in tryBody && cc.parameter.type.asString().substringAfterLast('.') == "IOException") {
                                cc.parameter.setType("Exception")
                            }
                        }
                        for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                            if (ret.expression.isPresent) continue
                            val enclosingMethod = ret.findAncestor(MethodDeclaration::class.java).orElse(null)
                            if (enclosingMethod !== md) continue
                            if (ret.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isPresent) continue
                            ret.setExpression(StaticJavaParser.parseExpression("CompletableFuture.completedFuture(null)"))
                        }
                        if (body.statements.lastOrNull() !is ReturnStmt) {
                            body.addStatement(StaticJavaParser.parseStatement("return CompletableFuture.completedFuture(null);"))
                        }
                    }
                    ctx.record(ctx.lineOf(md), "Migrate DataProvider#run(CachedOutput) return type from void to CompletableFuture<?>", beforeSig, md.declarationAsString, RULE_DATA_PROVIDERS)
                }
            }
        }

        // DataGenerator#getOutputFolder() -> getPackOutput().getOutputFolder()
        if (targetIndex.findMethodByArity("net.minecraft.data.DataGenerator", "getOutputFolder", 0).isEmpty() &&
            targetIndex.findMethodByArity("net.minecraft.data.DataGenerator", "getPackOutput", 0).isNotEmpty()
        ) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getOutputFolder" || mc.arguments.isNotEmpty()) continue
                val sc = mc.scope.orElse(null) ?: continue
                if (resolveExprType(sc, ctx) != "net.minecraft.data.DataGenerator") continue
                val before = mc.toString()
                mc.setScope(MethodCallExpr(sc.clone(), "getPackOutput"))
                ctx.record(ctx.lineOf(mc), "Migrate DataGenerator#getOutputFolder() to getPackOutput().getOutputFolder()", before, mc.toString(), RULE_DATA_PROVIDERS)
            }
        }
    }

    private fun rewriteTagProviders1201(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val oldBlockTagsFqn = "net.minecraft.data.tags.BlockTagsProvider"
        val newBlockTagsFqn = "net.minecraftforge.common.data.BlockTagsProvider"
        val itemTagsFqn = "net.minecraft.data.tags.ItemTagsProvider"
        val entityTypeTagsFqn = "net.minecraft.data.tags.EntityTypeTagsProvider"
        val fluidTagsFqn = "net.minecraft.data.tags.FluidTagsProvider"
        val biomeTagsFqn = "net.minecraft.data.tags.BiomeTagsProvider"
        if (targetIndex.has(oldBlockTagsFqn) || !targetIndex.has(newBlockTagsFqn)) return

        var replacedBlockTagsImport = false
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) } ?: continue
            val isBlockTagsSub = directSuper == oldBlockTagsFqn || directSuper == newBlockTagsFqn
            val isItemTagsSub = directSuper == itemTagsFqn
            val isOtherTagsSub = directSuper in setOf(entityTypeTagsFqn, fluidTagsFqn, biomeTagsFqn)
            if (!isBlockTagsSub && !isItemTagsSub && !isOtherTagsSub) continue

            if (directSuper == oldBlockTagsFqn) {
                replacedBlockTagsImport = true
                ctx.addImport(newBlockTagsFqn)
                val ext = td.extendedTypes[0]
                if (ext.nameWithScope == oldBlockTagsFqn) {
                    val before = ext.toString()
                    ext.replace(StaticJavaParser.parseClassOrInterfaceType("BlockTagsProvider"))
                    ctx.record(ctx.lineOf(td), "Migrate net.minecraft.data.tags.BlockTagsProvider to Forge BlockTagsProvider", before, "BlockTagsProvider", RULE_DATA_PROVIDERS)
                }
            }

            val clsFqn = typeFqn(ctx.cu, td)
            for (ctor in td.constructors) {
                for (eci in ctor.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                    if (eci.isThis || eci.arguments.isEmpty()) continue
                    val arg0 = eci.arguments[0]
                    val looksLikePackOutput = (arg0 is MethodCallExpr && arg0.nameAsString == "getPackOutput") ||
                        resolveExprType(arg0, ctx) == "net.minecraft.data.PackOutput"
                    if (!looksLikePackOutput) continue
                    val hasLookupArg = eci.arguments.size >= 2 &&
                        (resolveExprType(eci.arguments[1], ctx)?.contains("CompletableFuture") == true ||
                            ctor.parameters.any {
                                it.nameAsString == eci.arguments[1].toString() && "CompletableFuture" in it.type.asString()
                            })
                    if (hasLookupArg) continue

                    val existingLookupParam = ctor.parameters.firstOrNull { p ->
                        "CompletableFuture" in p.type.asString() && "HolderLookup" in p.type.asString()
                    }
                    val lookupParamName: String
                    if (existingLookupParam != null) {
                        lookupParamName = existingLookupParam.nameAsString
                    } else {
                        val dgIdx = ctor.parameters.indexOfFirst { p ->
                            val ts = p.type.asString().substringAfterLast('.')
                            ts == "DataGenerator" || ts == "PackOutput"
                        }
                        if (dgIdx < 0) continue
                        lookupParamName = "lookupProvider"
                        ctx.addImport("java.util.concurrent.CompletableFuture")
                        ctx.addImport("net.minecraft.core.HolderLookup")
                        val lookupParam = Parameter(
                            StaticJavaParser.parseType("CompletableFuture<HolderLookup.Provider>"),
                            lookupParamName,
                        )
                        val insertIdx = dgIdx + 1
                        ctor.parameters.add(insertIdx, lookupParam)
                        ctx.sdkContext.recordLookupProviderTagGen(ctx.project, clsFqn, insertIdx)
                    }

                    val before = eci.toString()
                    eci.arguments.add(1, NameExpr(lookupParamName))
                    if (isItemTagsSub && eci.arguments.size >= 3) {
                        val btArg = eci.arguments[2]
                        if (!(btArg is MethodCallExpr && btArg.nameAsString == "contentsGetter")) {
                            eci.setArgument(2, MethodCallExpr(btArg.clone(), "contentsGetter"))
                        }
                    }
                    ctx.record(ctx.lineOf(eci), "Add CompletableFuture<HolderLookup.Provider> to 1.20.1 TagsProvider super(...)", before, eci.toString(), RULE_DATA_PROVIDERS)
                }
            }

            for (md in td.methods) {
                if (md.nameAsString == "addTags" && md.parameters.isEmpty()) {
                    val beforeSig = md.declarationAsString
                    ctx.addImport("net.minecraft.core.HolderLookup")
                    md.addParameter(Parameter(StaticJavaParser.parseType("HolderLookup.Provider"), "provider"))
                    ctx.record(ctx.lineOf(md), "Migrate TagsProvider#addTags() to addTags(HolderLookup.Provider)", beforeSig, md.declarationAsString, RULE_DATA_PROVIDERS)
                }
            }
        }

        // Migrate 1.19.2 AdvancementProvider subclasses (super(output, helper) + registerAdvancements) to 1.20.1 AdvancementSubProvider
        val advProviderFqn = "net.minecraft.data.advancements.AdvancementProvider"
        val hasAdv2Arg = targetIndex.findMethodByArity(advProviderFqn, "<init>", 2).isNotEmpty()
        val hasAdv3Arg = targetIndex.findMethodByArity(advProviderFqn, "<init>", 3).isNotEmpty()
        if (!hasAdv2Arg && hasAdv3Arg) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.isInterface) continue
                val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) } ?: continue
                if (directSuper != advProviderFqn) continue
                val regMethod = td.methods.firstOrNull { it.nameAsString == "registerAdvancements" && it.parameters.size == 2 } ?: continue
                val ctor = td.constructors.firstOrNull() ?: continue
                val superStmt = ctor.findAll(ExplicitConstructorInvocationStmt::class.java).firstOrNull { !it.isThis && it.arguments.size == 2 } ?: continue
                val dgIdx = ctor.parameters.indexOfFirst { p ->
                    val ts = p.type.asString().substringAfterLast('.')
                    ts == "DataGenerator" || ts == "PackOutput"
                }
                if (dgIdx < 0) continue
                val clsFqn = typeFqn(ctx.cu, td)
                val lookupParamName = "lookupProvider"
                ctx.addImport("java.util.concurrent.CompletableFuture")
                ctx.addImport("java.util.List")
                ctx.addImport("net.minecraft.core.HolderLookup")
                ctx.addImport("net.minecraft.data.advancements.AdvancementSubProvider")
                ctor.parameters.add(
                    dgIdx + 1,
                    Parameter(StaticJavaParser.parseType("CompletableFuture<HolderLookup.Provider>"), lookupParamName),
                )
                ctx.sdkContext.recordLookupProviderTagGen(ctx.project, clsFqn, dgIdx + 1)
                val p0 = regMethod.parameters[0].nameAsString
                val p1 = regMethod.parameters[1].nameAsString
                val bodyStmts = regMethod.body.map { b -> b.statements.joinToString(" ") { it.toString() } }.orElse("")
                val subExpr = StaticJavaParser.parseExpression<Expression>(
                    "List.of((AdvancementSubProvider) (_mpReg, $p0) -> { ExistingFileHelper $p1 = null; $bodyStmts })"
                )
                val before = superStmt.toString()
                superStmt.setArguments(NodeList(superStmt.arguments[0].clone(), NameExpr(lookupParamName), subExpr))
                regMethod.remove()
                ctx.record(ctx.lineOf(superStmt), "Migrate AdvancementProvider subclass to 1.20.1 AdvancementSubProvider list", before, superStmt.toString(), RULE_DATA_PROVIDERS)
            }
        }

        // Update any remaining type/import references to old net.minecraft.data.tags.BlockTagsProvider
        if (ctx.impMap["BlockTagsProvider"] == oldBlockTagsFqn ||
            ctx.cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == oldBlockTagsFqn }
        ) {
            replacedBlockTagsImport = true
            ctx.addImport(newBlockTagsFqn)
            ctx.record(1, "Migrate import net.minecraft.data.tags.BlockTagsProvider to net.minecraftforge.common.data.BlockTagsProvider", oldBlockTagsFqn, newBlockTagsFqn, RULE_DATA_PROVIDERS)
        }
        for (t in ctx.cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.nameWithScope == oldBlockTagsFqn) {
                replacedBlockTagsImport = true
                ctx.addImport(newBlockTagsFqn)
                t.replace(StaticJavaParser.parseClassOrInterfaceType("BlockTagsProvider"))
                ctx.record(ctx.lineOf(t), "Migrate qualified BlockTagsProvider to Forge BlockTagsProvider", oldBlockTagsFqn, "BlockTagsProvider", RULE_DATA_PROVIDERS)
            }
        }
        if (replacedBlockTagsImport) {
            ctx.removeImport(oldBlockTagsFqn)
        }
    }

    private fun rewriteLootTableProviders1201(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val oldBlockLootFqn = "net.minecraft.data.loot.BlockLoot"
        val newBlockLootFqn = "net.minecraft.data.loot.BlockLootSubProvider"
        val lootTableProviderFqn = "net.minecraft.data.loot.LootTableProvider"
        val lootSubProviderFqn = "net.minecraft.data.loot.LootTableSubProvider"
        val oldSimpleSubProviders = setOf(
            "net.minecraft.data.loot.ChestLoot",
            "net.minecraft.data.loot.FishingLoot",
            "net.minecraft.data.loot.GiftLoot",
            "net.minecraft.data.loot.PiglinBarterLoot",
        )
        if (targetIndex.has(lootSubProviderFqn)) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.isInterface) continue
                val ext = td.extendedTypes.firstOrNull() ?: continue
                val extFqn = resolveTypeName(ext.nameWithScope, ctx) ?: continue
                if (extFqn in oldSimpleSubProviders && !targetIndex.has(extFqn)) {
                    val before = ext.toString()
                    td.extendedTypes.remove(ext)
                    if (td.implementedTypes.none { it.nameAsString.substringAfterLast('.') == "LootTableSubProvider" }) {
                        td.addImplementedType("LootTableSubProvider")
                    }
                    ctx.removeImport(extFqn)
                    ctx.addImport(lootSubProviderFqn)
                    ctx.record(ctx.lineOf(td), "Migrate deleted $before superclass to LootTableSubProvider", before, "implements LootTableSubProvider", RULE_LOOT_APIS)
                    for (md in td.methods) {
                        if (md.nameAsString == "accept" && md.parameters.size == 1 &&
                            md.parameters[0].type.asString().startsWith("BiConsumer") &&
                            td.methods.none { it.nameAsString == "generate" && it.parameters.size == 1 }
                        ) {
                            val beforeSig = md.declarationAsString
                            md.setName("generate")
                            ctx.record(ctx.lineOf(md), "Migrate $before#accept(...) to LootTableSubProvider#generate(...)", beforeSig, md.declarationAsString, RULE_LOOT_APIS)
                        }
                    }
                }
            }
        }
        if (targetIndex.has(oldBlockLootFqn) || !targetIndex.has(newBlockLootFqn)) return

        var replacedBlockLoot = false
        for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (td.isInterface) continue
            val directSuper = td.extendedTypes.firstOrNull()?.let { resolveTypeName(it.nameWithScope, ctx) } ?: continue
            if (directSuper == oldBlockLootFqn || directSuper == newBlockLootFqn) {
                if (directSuper == oldBlockLootFqn) {
                    replacedBlockLoot = true
                    ctx.addImport(newBlockLootFqn)
                    val ext = td.extendedTypes[0]
                    val before = ext.toString()
                    ext.replace(StaticJavaParser.parseClassOrInterfaceType("BlockLootSubProvider"))
                    ctx.record(ctx.lineOf(td), "Migrate BlockLoot superclass to BlockLootSubProvider", before, "BlockLootSubProvider", RULE_LOOT_APIS)
                }
                if (td.constructors.isEmpty()) {
                    ctx.addImport("java.util.Set")
                    ctx.addImport("net.minecraft.world.flag.FeatureFlags")
                    val ctor = td.addConstructor(Modifier.Keyword.PUBLIC)
                    ctor.body.addStatement(
                        ExplicitConstructorInvocationStmt(
                            false,
                            null,
                            NodeList.nodeList(
                                StaticJavaParser.parseExpression("Set.of()"),
                                StaticJavaParser.parseExpression("FeatureFlags.REGISTRY.allFlags()"),
                            ),
                        ),
                    )
                    ctx.record(ctx.lineOf(td), "Add 1.20.1 BlockLootSubProvider constructor calling super(Set.of(), FeatureFlags.REGISTRY.allFlags())", td.nameAsString, "public ${td.nameAsString}()", RULE_LOOT_APIS)
                }
                for (md in td.methods) {
                    if (md.nameAsString == "addTables" && md.parameters.isEmpty() &&
                        td.methods.none { it.nameAsString == "generate" && it.parameters.isEmpty() }
                    ) {
                        val beforeSig = md.declarationAsString
                        md.setName("generate")
                        ctx.record(ctx.lineOf(md), "Migrate BlockLoot#addTables() to BlockLootSubProvider#generate()", beforeSig, md.declarationAsString, RULE_LOOT_APIS)
                    }
                }
            } else if (directSuper == lootTableProviderFqn) {
                val getTablesMethod = td.methods.firstOrNull { md ->
                    md.nameAsString == "getTables" && md.parameters.isEmpty() &&
                        ("Pair" in md.type.asString() || "Consumer" in md.type.asString())
                }
                val returnExpr = getTablesMethod?.body?.orElse(null)
                    ?.findAll(ReturnStmt::class.java)?.singleOrNull()
                    ?.expression?.orElse(null)

                val referencedFieldName: String? = when (returnExpr) {
                    is NameExpr -> returnExpr.nameAsString
                    is FieldAccessExpr -> if (returnExpr.scope is ThisExpr) returnExpr.nameAsString else null
                    else -> null
                }
                val referencedFieldDecl: Pair<FieldDeclaration, VariableDeclarator>? = referencedFieldName?.let { fName ->
                    td.fields.firstNotNullOfOrNull { fd ->
                        fd.variables.firstOrNull { it.nameAsString == fName }?.let { fd to it }
                    }
                }
                val sourceExpr = referencedFieldDecl?.second?.initializer?.orElse(null) ?: returnExpr ?: continue
                val pairCalls = sourceExpr.findAll(MethodCallExpr::class.java).filter { mc ->
                    mc.nameAsString == "of" && mc.arguments.size == 2 &&
                        (mc.scope.orElse(null)?.toString()?.endsWith("Pair") == true)
                }
                if (pairCalls.isEmpty()) continue

                var updatedCtor = false
                for (ctor in td.constructors) {
                    for (eci in ctor.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                        if (eci.isThis || eci.arguments.size != 1) continue
                        val before = eci.toString()
                        val entries = pairCalls.joinToString(", ") { pc ->
                            "new LootTableProvider.SubProviderEntry(${pc.arguments[0]}, ${pc.arguments[1]})"
                        }
                        ctx.addImport("java.util.Set")
                        ctx.addImport("java.util.List")
                        eci.arguments.add(StaticJavaParser.parseExpression("Set.of()"))
                        eci.arguments.add(StaticJavaParser.parseExpression("List.of($entries)"))
                        updatedCtor = true
                        ctx.record(ctx.lineOf(eci), "Migrate 1.19.2 LootTableProvider super(packOutput) to 3-arg SubProviderEntry form", before, eci.toString(), RULE_LOOT_APIS)
                    }
                }
                if (updatedCtor && getTablesMethod != null) {
                    val beforeSig = getTablesMethod.declarationAsString
                    getTablesMethod.remove()
                    ctx.record(ctx.lineOf(td), "Remove obsolete 1.19.2 LootTableProvider#getTables() override", beforeSig, "", RULE_LOOT_APIS)
                    if (referencedFieldDecl != null) {
                        val stillReferenced = td.findAll(NameExpr::class.java).any { it.nameAsString == referencedFieldName } ||
                            td.findAll(FieldAccessExpr::class.java).any { it.nameAsString == referencedFieldName }
                        if (!stillReferenced) {
                            val (fd, vd) = referencedFieldDecl
                            if (fd.variables.size == 1) fd.remove() else vd.remove()
                        }
                    }
                }
            }
        }

        if (replacedBlockLoot || ctx.cu.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == oldBlockLootFqn }) {
            ctx.addImport(newBlockLootFqn)
            ctx.removeImport(oldBlockLootFqn)
        }
    }

    private fun rewriteRecipeBuilderCategories1201(ctx: FileRewriteContext) {
        val targetIndex = ctx.sdkContext.targetIndex ?: return
        val recipeProviderFqn = "net.minecraft.data.recipes.RecipeProvider"
        if (targetIndex.findMethodByArity(recipeProviderFqn, "buildCraftingRecipes", 1).isEmpty() &&
            targetIndex.findMethodByArity(recipeProviderFqn, "buildRecipes", 1).isNotEmpty()
        ) {
            for (td in ctx.cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (td.isInterface) continue
                if (!isSubtypeOf(typeFqn(ctx.cu, td), recipeProviderFqn, ctx)) continue
                val hasBuildRecipes = td.methods.any { it.nameAsString == "buildRecipes" && it.parameters.size == 1 }
                if (hasBuildRecipes) continue
                for (md in td.methods) {
                    if (md.nameAsString == "buildCraftingRecipes" && md.parameters.size == 1) {
                        val beforeSig = md.declarationAsString
                        md.setName("buildRecipes")
                        ctx.record(ctx.lineOf(md), "Migrate RecipeProvider#buildCraftingRecipes to buildRecipes", beforeSig, md.declarationAsString, RULE_DATA_PROVIDERS)
                    }
                }
            }
        }

        // <item>.getItemCategory().getRecipeFolderName() -> "misc"
        if (targetIndex.findMethodByArity("net.minecraft.world.item.Item", "getItemCategory", 0).isEmpty()) {
            for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString != "getRecipeFolderName" || mc.arguments.isNotEmpty()) continue
                val inner = mc.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString != "getItemCategory" || inner.arguments.isNotEmpty()) continue
                val before = mc.toString()
                val repl = com.github.javaparser.ast.expr.StringLiteralExpr("misc")
                mc.replace(repl)
                ctx.record(ctx.lineOf(repl), "Migrate removed Item#getItemCategory().getRecipeFolderName() to \"misc\"", before, repl.toString(), RULE_CONTAINER_AND_ITEMS)
            }
        }

        val shapedFqn = "net.minecraft.data.recipes.ShapedRecipeBuilder"
        val shapelessFqn = "net.minecraft.data.recipes.ShapelessRecipeBuilder"
        val categoryFqn = "net.minecraft.data.recipes.RecipeCategory"
        if (targetIndex.findMethodByArity(shapedFqn, "shaped", 1).isNotEmpty() || !targetIndex.has(categoryFqn)) return

        for (mc in ctx.cu.findAll(MethodCallExpr::class.java).toList()) {
            val expectedOwner = when (mc.nameAsString) {
                "shaped" -> shapedFqn
                "shapeless" -> shapelessFqn
                else -> continue
            }
            if (mc.arguments.size != 1 && mc.arguments.size != 2) continue
            val sc = mc.scope.orElse(null)?.toString() ?: continue
            val simple = expectedOwner.substringAfterLast('.')
            if (sc != expectedOwner && (sc != simple || ctx.impMap[simple] != expectedOwner)) continue
            val arg0 = mc.arguments[0]
            val arg0Str = arg0.toString()
            if (arg0Str.startsWith("RecipeCategory.") || arg0Str.startsWith("$categoryFqn.") ||
                resolveExprType(arg0, ctx) == categoryFqn
            ) {
                continue
            }
            val before = mc.toString()
            ctx.addImport(categoryFqn)
            mc.arguments.add(0, StaticJavaParser.parseExpression("RecipeCategory.MISC"))
            ctx.record(ctx.lineOf(mc), "Add RecipeCategory.MISC to 1.20.1 $simple.${mc.nameAsString}(...)", before, mc.toString(), RULE_CONTAINER_AND_ITEMS)
        }
    }
}
