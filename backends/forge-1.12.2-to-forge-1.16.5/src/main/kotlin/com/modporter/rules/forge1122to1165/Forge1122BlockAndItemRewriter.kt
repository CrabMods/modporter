package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.NullLiteralExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForEachStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType

/**
 * Rewrites 1.12.2 Block, Item, ItemBlock, CreativeTabs, and TileEntity subclasses to
 * Forge 1.16.5 (`snapshot_20210309-1.16.5`) API contracts based on resolved superclass ancestry.
 */
internal object Forge1122BlockAndItemRewriter {

    internal val blockBaseClasses = setOf(
        "net.minecraft.block.Block",
        "net.minecraft.block.BlockContainer",
        "net.minecraft.block.ContainerBlock",
        "net.minecraft.block.BlockBush",
        "net.minecraft.block.BushBlock",
        "net.minecraft.block.BlockHorizontal",
        "net.minecraft.block.HorizontalBlock",
        "net.minecraft.block.BlockDirectional",
        "net.minecraft.block.DirectionalBlock",
        "net.minecraft.block.BlockSlab",
        "net.minecraft.block.SlabBlock",
        "net.minecraft.block.BlockStairs",
        "net.minecraft.block.StairsBlock",
        "net.minecraft.block.BlockLog",
        "net.minecraft.block.BlockRotatedPillar",
        "net.minecraft.block.RotatedPillarBlock",
        "net.minecraft.block.BlockWeb",
        "net.minecraft.block.WebBlock",
        "net.minecraft.block.BlockTNT",
        "net.minecraft.block.TNTBlock",
        "net.minecraft.block.BlockTorch",
        "ModporterLegacyWorldCompat.BlockTorch",
        "net.minecraft.block.BlockStructureVoid",
        "net.minecraft.block.StructureVoidBlock",
        "net.minecraft.block.BlockFire",
        "net.minecraft.block.FireBlock",
        "net.minecraft.block.BlockBed",
        "net.minecraft.block.BedBlock",
        "net.minecraft.block.BlockColored",
        "ModporterLegacyWorldCompat.BlockColored",
        "net.minecraft.block.BlockSapling",
        "net.minecraft.block.SaplingBlock",
        "ModporterLegacyWorldCompat.BlockSapling",
        "net.minecraft.block.BlockFalling",
        "net.minecraft.block.FallingBlock",
        "net.minecraftforge.fluids.BlockFluidClassic",
        "net.minecraftforge.fluids.BlockFluidBase",
        "net.minecraftforge.fluids.BlockFluidFinite",
        "ModporterLegacyFluids.BlockFluidClassic",
        "net.minecraft.block.BlockLeaves",
        "net.minecraft.block.LeavesBlock",
        "net.minecraft.block.BlockGrass",
        "net.minecraft.block.GrassBlock",
        "net.minecraft.block.BlockButton",
        "net.minecraft.block.AbstractButtonBlock",
        "net.minecraft.block.BlockButtonStone",
        "net.minecraft.block.StoneButtonBlock",
        "net.minecraft.block.BlockButtonWood",
        "net.minecraft.block.WoodButtonBlock",
        "net.minecraft.block.BlockPressurePlate",
        "net.minecraft.block.PressurePlateBlock",
        "net.minecraft.block.BlockBasePressurePlate",
        "net.minecraft.block.AbstractPressurePlateBlock",
        "net.minecraft.block.BlockFence",
        "net.minecraft.block.FenceBlock",
        "net.minecraft.block.BlockFenceGate",
        "net.minecraft.block.FenceGateBlock",
        "net.minecraft.block.BlockWall",
        "net.minecraft.block.WallBlock",
        "net.minecraft.block.BlockGlass",
        "net.minecraft.block.GlassBlock",
        "net.minecraft.block.BlockBreakable",
        "net.minecraft.block.BreakableBlock",
        "net.minecraft.block.BlockSand",
        "net.minecraft.block.SandBlock",
        "net.minecraft.block.BlockGravel",
        "net.minecraft.block.GravelBlock",
        "net.minecraft.block.BlockFlower",
        "net.minecraft.block.FlowerBlock",
        "net.minecraft.block.BlockOre",
        "net.minecraft.block.OreBlock",
        "net.minecraft.block.BlockCrops",
        "net.minecraft.block.CropsBlock",
        "net.minecraft.block.BlockDoor",
        "net.minecraft.block.DoorBlock",
        "net.minecraft.block.BlockTrapDoor",
        "net.minecraft.block.TrapDoorBlock",
        "net.minecraft.block.BlockPane",
        "net.minecraft.block.PaneBlock",
        "net.minecraft.block.BlockCarpet",
        "net.minecraft.block.CarpetBlock",
        "net.minecraft.block.BlockChest",
        "net.minecraft.block.ChestBlock",
        "net.minecraft.block.BlockLadder",
        "net.minecraft.block.LadderBlock",
        "net.minecraft.block.BlockVine",
        "net.minecraft.block.VineBlock",
        "net.minecraft.block.BlockRedstoneDiode",
        "net.minecraft.block.RedstoneDiodeBlock",
        "net.minecraft.block.BlockHopper",
        "net.minecraft.block.HopperBlock",
        "net.minecraft.block.BlockJukebox",
        "net.minecraft.block.JukeboxBlock",
        "net.minecraft.block.BlockAir",
        "net.minecraft.block.AirBlock",
        "net.minecraft.block.BlockLever",
        "net.minecraft.block.LeverBlock",
        "net.minecraft.block.BlockSnow",
        "net.minecraft.block.SnowBlock",
        "net.minecraft.block.BlockStandingSign",
        "net.minecraft.block.StandingSignBlock",
        "net.minecraft.block.BlockWallSign",
        "net.minecraft.block.WallSignBlock",
    )

    internal val itemBaseClasses = setOf(
        "net.minecraft.item.Item",
        "net.minecraft.item.ItemFood",
        "net.minecraft.item.ItemSword",
        "net.minecraft.item.SwordItem",
        "net.minecraft.item.ItemPickaxe",
        "net.minecraft.item.PickaxeItem",
        "net.minecraft.item.ItemAxe",
        "net.minecraft.item.AxeItem",
        "net.minecraft.item.ItemSpade",
        "net.minecraft.item.ShovelItem",
        "net.minecraft.item.ItemHoe",
        "net.minecraft.item.HoeItem",
        "net.minecraft.item.ItemArmor",
        "net.minecraft.item.ArmorItem",
        "net.minecraft.item.ItemBlock",
        "net.minecraft.item.BlockItem",
        "net.minecraft.item.ItemSeeds",
        "net.minecraft.item.ItemSeedFood",
        "net.minecraft.item.ItemCloth",
        "ModporterLegacyWorldCompat.ItemCloth",
        "net.minecraft.item.ItemSlab",
        "ModporterLegacyWorldCompat.ItemSlab",
        "net.minecraft.item.ItemRecord",
        "net.minecraft.item.MusicDiscItem",
    )

    fun resolveTypeFqn(cu: CompilationUnit, type: com.github.javaparser.ast.type.Type): String =
        if (type is com.github.javaparser.ast.type.ClassOrInterfaceType) resolveTypeFqn(cu, type) else type.asString()

    fun inferExprTypeFqn(cu: CompilationUnit, expr: com.github.javaparser.ast.expr.Expression): String? {
        runCatching { expr.calculateResolvedType().describe() }.getOrNull()?.let { return it }
        if (expr is com.github.javaparser.ast.expr.NameExpr) {
            val ident = expr.nameAsString
            expr.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { m ->
                m.parameters.firstOrNull { it.nameAsString == ident }?.let { return resolveTypeFqn(cu, it.type) }
                m.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                    .firstOrNull { it.nameAsString == ident }
                    ?.let { return resolveTypeFqn(cu, it.type) }
            }
            expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                cls.fields.flatMap { it.variables }
                    .firstOrNull { it.nameAsString == ident }
                    ?.let { return resolveTypeFqn(cu, it.type) }
            }
        } else if (expr is FieldAccessExpr && expr.scope is ThisExpr) {
            val ident = expr.nameAsString
            expr.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.let { cls ->
                cls.fields.flatMap { it.variables }
                    .firstOrNull { it.nameAsString == ident }
                    ?.let { return resolveTypeFqn(cu, it.type) }
            }
        }
        return null
    }

    fun isBlockReceiver(
        cu: CompilationUnit,
        scope: com.github.javaparser.ast.expr.Expression,
        sdkContext: Forge1122SdkContext?,
        projectBlockFqns: Set<String> = emptySet(),
    ): Boolean {
        val typeFqn = inferExprTypeFqn(cu, scope)
        if (typeFqn != null) {
            return typeFqn == "net.minecraft.block.Block" ||
                typeFqn == "Block" ||
                typeFqn in projectBlockFqns ||
                sdkContext?.sourceIndex?.isSubtype(typeFqn, "net.minecraft.block.Block") == true
        }
        val s = scope.toString().lowercase()
        return "block" in s && "item" !in s
    }

    fun resolveTypeFqn(cu: CompilationUnit, ext: com.github.javaparser.ast.type.ClassOrInterfaceType): String {
        runCatching { ext.resolve().asReferenceType().qualifiedName }.getOrNull()?.let { return it }
        if (ext.scope.isPresent) return ext.nameWithScope
        val imp = cu.imports.firstOrNull { !it.isStatic && !it.isAsterisk && it.name.identifier == ext.nameAsString }
        if (imp != null) return imp.nameAsString
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val isStd = ext.nameAsString in setOf("Object", "String", "Integer", "Long", "Double", "Float", "Boolean", "Void", "Throwable", "Exception", "Enum")
        return if (pkg.isNotEmpty() && !isStd) "$pkg.${ext.nameAsString}" else ext.nameWithScope
    }

    fun rewriteUnit(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
        metadata: Forge1122ModMetadata? = null,
        projectTileFqns: Set<String> = emptySet(),
        projectBlockFqns: Set<String> = emptySet(),
        projectItemFqns: Set<String> = emptySet(),
        projectBlockItemFqns: Set<String> = emptySet(),
        projectWorldSavedDataFqns: Set<String> = emptySet(),
        projectTileGetTypeFqns: Set<String> = emptySet(),
        projectHorizontalBlockFqns: Set<String> = emptySet(),
        projectTickableInterfaceFqns: Set<String> = emptySet(),
        projectStringListParamMethods: Map<Pair<String, Int>, Set<Int>> = emptyMap(),
        onNeedsWorldCompat: (() -> Unit)? = null,
        onItemGroupSetterUsed: (() -> Unit)? = null,
        projectRotatedPillarFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val compatPkg = metadata?.let {
            sdkContext?.bridgePackage("ModporterLegacyWorldCompat", Forge1122ConfigAndLegacyFmlRewriter.helperPackage(it))
                ?: Forge1122ConfigAndLegacyFmlRewriter.helperPackage(it)
        }
        val enumCompatPkg = metadata?.let {
            sdkContext?.bridgePackage("ModporterLegacyBlockEnums", Forge1122ConfigAndLegacyFmlRewriter.helperPackage(it))
                ?: Forge1122ConfigAndLegacyFmlRewriter.helperPackage(it)
        }
        val isTileWithLegacyGetType = projectTileGetTypeFqns.any {
            val shortPkg = it.substringBeforeLast('.', "")
            shortPkg == pkg
        }
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
            if (cls.isInterface) {
                if (clsFqn in projectTickableInterfaceFqns || cls.extendedTypes.any { it.nameAsString in setOf("ITickable", "ITickableTileEntity") }) {
                    for (m in cls.methods) {
                        if (m.nameAsString == "update" && m.parameters.isEmpty()) {
                            m.setName("tick")
                            changed = true
                        }
                    }
                }
                continue
            }
            val superNames = cls.extendedTypes.map { ext -> resolveTypeFqn(cu, ext) }
            if (clsFqn in projectBlockFqns || isBlockSubclass(superNames, sdkContext)) {
                if (rewriteBlockClass(cu, cls, clsFqn, superNames, projectBlockFqns, projectHorizontalBlockFqns, compatPkg, projectStringListParamMethods, onNeedsWorldCompat, enumCompatPkg, projectRotatedPillarFqns)) changed = true
            } else if (clsFqn in projectItemFqns || isItemSubclass(superNames, sdkContext)) {
                if (rewriteItemClass(cu, cls, superNames, sdkContext, clsFqn, projectBlockItemFqns, compatPkg, projectStringListParamMethods, onNeedsWorldCompat)) changed = true
            } else if (clsFqn in projectTileFqns || isTileEntitySubclass(superNames, sdkContext)) {
                if (rewriteTileEntityClass(cu, cls, projectTileFqns)) changed = true
            } else if (isCreativeTabsSubclass(superNames)) {
                if (rewriteItemGroupClass(cu, cls, metadata)) changed = true
            }
            if (clsFqn in projectWorldSavedDataFqns || superNames.any {
                    it == "net.minecraft.world.storage.WorldSavedData" ||
                        sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.world.storage.WorldSavedData") == true
                }
            ) {
                if (rewriteWorldSavedDataClass(cls)) changed = true
            }
            if (rewriteCapabilityProviderMethods(cls)) changed = true
            for (oce in cls.findAll(ObjectCreationExpr::class.java).toList()) {
                val anon = oce.anonymousClassBody.orElse(null) ?: continue
                val oceSimple = oce.type.nameAsString
                val oceFqn = resolveTypeFqn(cu, oce.type)
                val isAnonItem = oceSimple in setOf("Item", "ItemBlock", "BlockItem", "TallBlockItem", "ItemSeeds", "BlockNamedItem") ||
                    oceSimple.endsWith("BlockItem") || oceSimple.startsWith("ItemBlock") ||
                    oceFqn in projectItemFqns || oceFqn in projectBlockItemFqns
                val isAnonBlockItem = oceSimple in setOf("ItemBlock", "BlockItem", "TallBlockItem") ||
                    oceSimple.endsWith("BlockItem") || oceSimple.startsWith("ItemBlock") || oceFqn in projectBlockItemFqns
                if (isAnonItem) {
                    for (m in anon.filterIsInstance<MethodDeclaration>()) {
                        if (m.nameAsString == "addInformation" && m.parameters.size == 4 &&
                            "ITextComponent" !in m.getParameter(2).typeAsString
                        ) {
                            val listName = m.getParameter(2).nameAsString
                            m.getParameter(0).setType("net.minecraft.item.ItemStack")
                            m.getParameter(1).setType("net.minecraft.world.World")
                            m.getParameter(2).setType("java.util.List<net.minecraft.util.text.ITextComponent>")
                            m.getParameter(3).setType("net.minecraft.client.util.ITooltipFlag")
                            m.body.ifPresent { body ->
                                for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                                    if (c.nameAsString == "add" && c.arguments.size == 1 && c.scope.map { it.toString() == listName }.orElse(false)) {
                                        val arg = c.getArgument(0)
                                        val argStr = arg.toString()
                                        if ("TextComponent" !in argStr || ".getString()" in argStr || arg is com.github.javaparser.ast.expr.BinaryExpr) {
                                            c.setArgument(0, StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($argStr)"))
                                        }
                                    } else if (c.nameAsString == "addAll" && c.arguments.size == 1 && c.scope.map { it.toString() == listName }.orElse(false)) {
                                        val argStr = c.getArgument(0).toString()
                                        if ("ITextComponent" !in argStr && ("StringTextComponent" !in argStr || ".getString()" in argStr)) {
                                            c.setArgument(0, StaticJavaParser.parseExpression("($argStr).stream().map(modporterLine -> new net.minecraft.util.text.StringTextComponent(String.valueOf(modporterLine))).collect(java.util.stream.Collectors.toList())"))
                                        }
                                    }
                                }
                            }
                            changed = true
                        }
                    }
                }
                if (isAnonBlockItem) {
                    val hasOwnBlock = anon.filterIsInstance<com.github.javaparser.ast.body.FieldDeclaration>().any { f -> f.variables.any { it.nameAsString == "block" } }
                    if (!hasOwnBlock) {
                        for (fa in anon.flatMap { it.findAll(FieldAccessExpr::class.java) }.toList()) {
                            if (fa.findCompilationUnit().isEmpty) continue
                            if (fa.nameAsString == "block" && fa.scope is ThisExpr) {
                                val p = fa.parentNode.orElse(null)
                                if (p !is AssignExpr || p.target !== fa) {
                                    fa.replace(StaticJavaParser.parseExpression("this.getBlock()"))
                                    changed = true
                                }
                            }
                        }
                    }
                }
            }
            if (cls.implementedTypes.any { it.nameAsString in setOf("IBlockAccess", "IBlockReader") }) {
                if (rewriteBlockReaderImpl(cls)) changed = true
            }
            if (cls.implementedTypes.any {
                    it.nameAsString in setOf("IInventory", "ISidedInventory") ||
                        sdkContext?.sourceIndex?.isSubtype(resolveTypeFqn(cu, it), "net.minecraft.inventory.IInventory") == true
                }
            ) {
                if (rewriteInventoryImpl(cls)) changed = true
            }
            if (cls.implementedTypes.any { it.nameAsString in setOf("IItemHandler", "IItemHandlerModifiable") }) {
                if (rewriteItemHandlerImpl(cls)) changed = true
            }
            if (cls.implementedTypes.any { it.nameAsString == "IResource" }) {
                if (rewriteResourceImpl(cls)) changed = true
            }
            if (superNames.any { it == "net.minecraft.inventory.Slot" || it == "net.minecraft.inventory.container.Slot" || it == "Slot" }) {
                for (method in cls.methods) {
                    if (method.nameAsString == "isHere" && method.parameters.size == 2) {
                        if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    }
                }
            }
            if (superNames.any { it in setOf("net.minecraft.client.resources.AbstractResourcePack", "net.minecraft.resources.ResourcePack", "AbstractResourcePack", "ResourcePack") } ||
                cls.implementedTypes.any { it.nameAsString in setOf("IResourcePack", "net.minecraft.resources.IResourcePack", "net.minecraft.client.resources.IResourcePack") }
            ) {
                val extendsResourcePack = superNames.any { it in setOf("net.minecraft.client.resources.AbstractResourcePack", "net.minecraft.resources.ResourcePack", "AbstractResourcePack", "ResourcePack") }
                if (rewriteResourcePackImpl(cls, extendsResourcePack)) changed = true
            }
            if (superNames.any { it in setOf("net.minecraft.potion.Potion", "net.minecraft.potion.Effect", "Potion", "Effect") }) {
                val extraEffectMethods = mutableListOf<MethodDeclaration>()
                for (method in cls.methods) {
                    when (method.nameAsString) {
                        "hasStatusIcon" -> if (method.parameters.isEmpty()) {
                            if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                        }
                        "renderInventoryEffect" -> if (method.parameters.size == 4 && method.getParameter(0).typeAsString == "int") {
                            method.annotations.removeIf { it.nameAsString == "Override" }
                            if (cls.methods.none { it.nameAsString == "renderInventoryEffect" && it.parameters.size == 6 }) {
                                extraEffectMethods += StaticJavaParser.parseBodyDeclaration(
                                    """
                                    @Override
                                    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
                                    public void renderInventoryEffect(net.minecraft.potion.EffectInstance effect, net.minecraft.client.gui.DisplayEffectsScreen<?> gui, com.mojang.blaze3d.matrix.MatrixStack mStack, int x, int y, float z) {
                                        this.renderInventoryEffect(x, y, effect, net.minecraft.client.Minecraft.getInstance());
                                    }
                                    """.trimIndent()
                                ) as MethodDeclaration
                            }
                            changed = true
                        }
                        "renderHUDEffect" -> if (method.parameters.size == 5 && method.getParameter(0).typeAsString == "int") {
                            method.annotations.removeIf { it.nameAsString == "Override" }
                            if (cls.methods.none { it.nameAsString == "renderHUDEffect" && it.parameters.size == 7 }) {
                                extraEffectMethods += StaticJavaParser.parseBodyDeclaration(
                                    """
                                    @Override
                                    @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
                                    public void renderHUDEffect(net.minecraft.potion.EffectInstance effect, net.minecraft.client.gui.AbstractGui gui, com.mojang.blaze3d.matrix.MatrixStack mStack, int x, int y, float z, float alpha) {
                                        this.renderHUDEffect(x, y, effect, net.minecraft.client.Minecraft.getInstance(), alpha);
                                    }
                                    """.trimIndent()
                                ) as MethodDeclaration
                            }
                            changed = true
                        }
                    }
                }
                extraEffectMethods.forEach { cls.addMember(it) }
            }
            if (superNames.any { it in setOf("net.minecraftforge.fluids.FluidTank", "net.minecraftforge.fluids.capability.templates.FluidTank", "FluidTank") }) {
                for (ctor in cls.constructors) {
                    val sup = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (sup != null && !sup.isThis && sup.arguments.size == 2) {
                        val stackArg = sup.getArgument(0).clone()
                        val capArg = sup.getArgument(1).clone()
                        sup.setArguments(NodeList(capArg))
                        if (stackArg.toString() != "null") {
                            ctor.body.statements.add(1, StaticJavaParser.parseStatement("if ($stackArg != null) this.setFluid($stackArg);"))
                        }
                        changed = true
                    }
                }
                val referencesTile = cls.fields.none { f -> f.variables.any { it.nameAsString == "tile" } } && (
                    cls.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "tile" && it.scope is ThisExpr } ||
                        cls.findAll(NameExpr::class.java).any { ne ->
                            if (ne.nameAsString != "tile") return@any false
                            val p = ne.parentNode.orElse(null)
                            if ((p is FieldAccessExpr && p.name === ne) || (p is MethodCallExpr && p.name === ne)) return@any false
                            val shadowed = ne.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { m ->
                                m.parameters.any { it.nameAsString == "tile" } ||
                                    m.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == "tile" }
                            } == true || ne.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)?.let { c ->
                                c.parameters.any { it.nameAsString == "tile" } ||
                                    c.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == "tile" }
                            } == true
                            !shadowed
                        }
                    )
                if (referencesTile) {
                    cls.addField("net.minecraft.tileentity.TileEntity", "tile", Modifier.Keyword.PROTECTED)
                        .addAnnotation("javax.annotation.Nullable")
                    changed = true
                }
                if (cls.methods.none { it.nameAsString == "setTileEntity" && it.parameters.size == 1 } &&
                    (referencesTile || cls.fields.any { f -> f.variables.any { it.nameAsString == "tile" } })
                ) {
                    val m = cls.addMethod("setTileEntity", Modifier.Keyword.PUBLIC)
                    m.addParameter("net.minecraft.tileentity.TileEntity", "tile")
                    m.setBody(StaticJavaParser.parseBlock("{ this.tile = tile; }"))
                    changed = true
                }
                for (method in cls.methods) {
                    if (method.nameAsString == "canFillFluidType" && method.parameters.size == 1) {
                        method.setName("isFluidValid")
                        changed = true
                    }
                }
                for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString in setOf("canFillFluidType", "canDrainFluidType") &&
                        call.arguments.size <= 1 &&
                        call.scope.map { it.toString() == "super" }.orElse(false)
                    ) {
                        call.replace(StaticJavaParser.parseExpression("true"))
                        changed = true
                    } else if (call.nameAsString == "canFill" && call.arguments.isEmpty() &&
                        call.scope.map { it is ThisExpr }.orElse(true)
                    ) {
                        call.replace(StaticJavaParser.parseExpression("true"))
                        changed = true
                    }
                }
            }
            if (cls.implementedTypes.any { it.nameAsString == "IItemColor" || it.nameWithScope == "net.minecraft.client.renderer.color.IItemColor" }) {
                for (method in cls.methods) {
                    if (method.nameAsString == "colorMultiplier" && method.parameters.size == 2) {
                        method.setName("getColor")
                        changed = true
                    }
                }
            }
            if (cls.implementedTypes.any { it.nameAsString == "IBlockColor" || it.nameWithScope == "net.minecraft.client.renderer.color.IBlockColor" }) {
                for (method in cls.methods) {
                    if (method.nameAsString == "colorMultiplier" && method.parameters.size == 4) {
                        method.setName("getColor")
                        method.getParameter(1).setType("net.minecraft.world.IBlockDisplayReader")
                        changed = true
                    }
                }
            }
            for (oce in cls.findAll(ObjectCreationExpr::class.java)) {
                val anon = oce.anonymousClassBody.orElse(null) ?: continue
                val tName = oce.type.nameAsString
                if (tName == "IItemColor" || oce.type.nameWithScope == "net.minecraft.client.renderer.color.IItemColor") {
                    for (member in anon) {
                        val method = member as? MethodDeclaration ?: continue
                        if (method.nameAsString == "colorMultiplier" && method.parameters.size == 2) {
                            method.setName("getColor")
                            changed = true
                        }
                    }
                } else if (tName == "IBlockColor" || oce.type.nameWithScope == "net.minecraft.client.renderer.color.IBlockColor") {
                    for (member in anon) {
                        val method = member as? MethodDeclaration ?: continue
                        if (method.nameAsString == "colorMultiplier" && method.parameters.size == 4) {
                            method.setName("getColor")
                            method.getParameter(1).setType("net.minecraft.world.IBlockDisplayReader")
                            changed = true
                        }
                    }
                }
            }
            if (superNames.any {
                    it in setOf(
                        "net.minecraft.client.renderer.tileentity.TileEntityItemStackRenderer",
                        "net.minecraft.client.renderer.tileentity.ItemStackTileEntityRenderer",
                        "TileEntityItemStackRenderer",
                        "ItemStackTileEntityRenderer",
                    )
                }
            ) {
                var hasTwoArgRenderByItem = false
                var hasOneArgRenderByItem = false
                for (method in cls.methods) {
                    if (method.nameAsString == "renderByItem") {
                        if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                        if (method.parameters.size == 2) hasTwoArgRenderByItem = true
                        if (method.parameters.size == 1) hasOneArgRenderByItem = true
                    }
                }
                if (cls.methods.none { it.nameAsString == "func_239207_a_" && it.parameters.size == 6 }) {
                    val m = cls.addMethod("func_239207_a_", Modifier.Keyword.PUBLIC)
                    m.addAnnotation("Override")
                    m.addParameter("net.minecraft.item.ItemStack", "stack")
                    m.addParameter("net.minecraft.client.renderer.model.ItemCameraTransforms.TransformType", "transformType")
                    m.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStack")
                    m.addParameter("net.minecraft.client.renderer.IRenderTypeBuffer", "buffer")
                    m.addParameter("int", "combinedLight")
                    m.addParameter("int", "combinedOverlay")
                    m.body.ifPresent { b ->
                        val callStmt = when {
                            hasTwoArgRenderByItem -> "this.renderByItem(stack, 1.0F);"
                            hasOneArgRenderByItem -> "this.renderByItem(stack);"
                            else -> "super.func_239207_a_(stack, transformType, matrixStack, buffer, combinedLight, combinedOverlay);"
                        }
                        b.addStatement(StaticJavaParser.parseStatement(callStmt))
                    }
                    changed = true
                }
            }
        }
        // Handle anonymous CreativeTabs / ItemGroup subclasses and custom anonymous Material subclasses
        for (creation in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (!creation.anonymousClassBody.isPresent) continue
            val typeFqn = resolveTypeFqn(cu, creation.type)
            if (typeFqn == "net.minecraft.creativetab.CreativeTabs" || typeFqn == "net.minecraft.item.ItemGroup" || creation.type.nameAsString == "CreativeTabs") {
                for (member in creation.anonymousClassBody.get()) {
                    val m = member as? MethodDeclaration ?: continue
                    if (m.nameAsString == "getTabIconItem") {
                        m.setName("createIcon")
                        m.setType("net.minecraft.item.ItemStack")
                        changed = true
                    } else if (m.nameAsString == "displayAllRelevantItems") {
                        m.setName("fill")
                        m.findAll(MethodCallExpr::class.java)
                            .filter { it.nameAsString == "displayAllRelevantItems" }
                            .forEach { it.setName("fill") }
                        changed = true
                    }
                }
            } else if ((typeFqn == "net.minecraft.block.material.Material" || creation.type.nameAsString == "Material") && creation.arguments.size == 1) {
                val colorArg = creation.getArgument(0)
                val methods = creation.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()
                val builder = StringBuilder("new net.minecraft.block.material.Material.Builder($colorArg)")
                for (m in methods) {
                    val retFalse = m.findAll(ReturnStmt::class.java).any { it.expression.map { e -> e.toString() == "false" }.orElse(false) }
                    val retTrue = m.findAll(ReturnStmt::class.java).any { it.expression.map { e -> e.toString() == "true" }.orElse(false) }
                    when (m.nameAsString) {
                        "blocksMovement" -> if (retFalse) builder.append(".doesNotBlockMovement()")
                        "blocksLight", "isOpaque", "isSolid" -> if (retFalse) builder.append(".notSolid()")
                        "isReplaceable" -> if (retTrue) builder.append(".replaceable()")
                        "isLiquid" -> if (retTrue) builder.append(".liquid()")
                    }
                }
                builder.append(".build()")
                creation.replace(StaticJavaParser.parseExpression(builder.toString()))
                changed = true
            } else if (typeFqn in projectBlockFqns || isBlockSubclass(listOf(typeFqn), sdkContext)) {
                val removedAnonBlockOverrides = setOf(
                    "getStateFromMeta", "getMetaFromState", "rotateBlock", "getValidRotations",
                    "damageDropped", "quantityDropped", "quantityDroppedWithBonus", "getItemDropped",
                    "getExpDrop", "canSilkHarvest", "setSoundType", "isSideSolid", "canRenderInLayer",
                    "blocksLight", "getSelectedBoundingBox", "getCollisionBoundingBox",
                    "addCollisionBoxToList", "collisionRayTrace", "isFullBlock", "getDrops", "getActualState",
                    "canPlaceBlockOnSide", "canPlaceBlockAt", "getExtendedState", "getBlockLayer", "getRenderLayer", "getRenderType", "recolorBlock",
                    "isPassable", "getLightOpacity", "getPackedLightmapCoords", "getBlockHardness",
                    "doesSideBlockRendering", "canSustainLeaves", "getEnchantPowerBonus", "getExplosionResistance",
                    "getFlammability", "getFireSpreadSpeed", "isFlammable", "isBurning", "isFireSource",
                    "isFertile", "dropBlockAsItemWithChance", "getLightValue", "isBlockNormalCube",
                    "getItemBurnTime", "tickRate", "isReplaceable", "shouldSideBeRendered",
                    "getMapColor", "getMaterialColor", "getBlockFaceShape", "getMaterial",
                    "requiresUpdates", "beginLeavesDecay", "createBlockState", "checkAndDropBlock", "canBlockStay", "canHarvestBlock",
                )
                for (member in creation.anonymousClassBody.get()) {
                    val m = member as? MethodDeclaration ?: continue
                    if (m.nameAsString in removedAnonBlockOverrides && m.annotations.removeIf { it.nameAsString == "Override" }) {
                        changed = true
                    }
                }
            } else if ((typeFqn == "net.minecraft.item.ItemBlock" || typeFqn == "net.minecraft.item.BlockItem" ||
                    creation.type.nameAsString in setOf("ItemBlock", "BlockItem")) &&
                creation.arguments.size == 1
            ) {
                creation.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.item.BlockItem"))
                creation.addArgument(StaticJavaParser.parseExpression("new net.minecraft.item.Item.Properties()"))
                for (member in creation.anonymousClassBody.get()) {
                    val m = member as? MethodDeclaration ?: continue
                    if (m.nameAsString in setOf("getMetadata", "getSubItems", "getUnlocalizedName", "getTranslationKey", "getHasSubtypes", "itemInteractionForEntity")) {
                        m.annotations.removeIf { it.nameAsString == "Override" }
                    }
                }
                changed = true
            }
        }
        // Rewrite `new ItemFood(...)` (+ `.setPotionEffect(...)`), `new Item()`, and `new ItemBlock(b)`
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "setHasSubtypes" && call.arguments.size == 1) {
                val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    val sc = call.scope.orElse(null)
                    val sType = sc?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() ?: inferExprTypeFqn(cu, it) }
                    if (sc == null || sType in itemBaseClasses || sType in projectItemFqns || sType in projectBlockItemFqns ||
                        sc.toString().lowercase().let { "item" in it }
                    ) {
                        stmt.remove()
                        changed = true
                        continue
                    }
                }
            }
            if (call.nameAsString == "setPotionEffect" && call.arguments.size in 1..2) {
                var target = call.scope.orElse(null)
                while (target is EnclosedExpr) target = target.inner
                val oce = target as? ObjectCreationExpr
                if (oce != null && (oce.type.nameAsString == "ItemFood" || resolveTypeFqn(cu, oce.type) == "net.minecraft.item.ItemFood")) {
                    val expr = buildFoodItemExpr(oce, call.getArgument(0), call.arguments.getOrNull(1))
                    call.replace(StaticJavaParser.parseExpression(expr))
                    changed = true
                }
            }
        }
        for (creation in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (creation.findCompilationUnit().isEmpty || creation.anonymousClassBody.isPresent) continue
            val typeFqn = resolveTypeFqn(cu, creation.type)
            if ((typeFqn == "net.minecraft.item.ItemBlock" || typeFqn == "net.minecraft.item.BlockItem" || creation.type.nameAsString == "ItemBlock") &&
                creation.arguments.size == 1
            ) {
                creation.addArgument(StaticJavaParser.parseExpression("new net.minecraft.item.Item.Properties()"))
                changed = true
            } else if ((typeFqn in setOf("net.minecraft.item.ItemDoor", "net.minecraft.item.TallBlockItem") ||
                    creation.type.nameAsString in setOf("ItemDoor", "TallBlockItem")) &&
                creation.arguments.size == 1
            ) {
                creation.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.item.TallBlockItem"))
                creation.addArgument(StaticJavaParser.parseExpression("new net.minecraft.item.Item.Properties()"))
                changed = true
            } else if ((typeFqn == "net.minecraft.item.ItemStack" || creation.type.nameAsString == "ItemStack") &&
                creation.arguments.size == 1
            ) {
                val arg = creation.getArgument(0)
                val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                    ?: inferExprTypeFqn(cu, arg)
                val isNbtArg = aType in setOf("net.minecraft.nbt.NBTTagCompound", "net.minecraft.nbt.CompoundNBT") ||
                    (aType == null && ("tag" in arg.toString().lowercase() || "nbt" in arg.toString().lowercase() ||
                        arg.toString().endsWith("readCompoundTag()") || ".getCompound(" in arg.toString()))
                if (isNbtArg) {
                    creation.replace(StaticJavaParser.parseExpression("net.minecraft.item.ItemStack.read($arg)"))
                    changed = true
                }
            } else if ((typeFqn == "net.minecraft.item.Item" || creation.type.nameAsString == "Item") && creation.arguments.isEmpty()) {
                creation.replace(StaticJavaParser.parseExpression("new net.minecraft.item.Item(new net.minecraft.item.Item.Properties())"))
                changed = true
            } else if ((typeFqn == "net.minecraft.item.ItemFood" || creation.type.nameAsString == "ItemFood") && creation.arguments.size in 2..3) {
                val expr = buildFoodItemExpr(creation, null, null)
                creation.replace(StaticJavaParser.parseExpression(expr))
                changed = true
            }
        }
        // Rewrite Item metadata branch checks `if (item.getHasSubtypes()) ... else ...`
        for (ifStmt in cu.findAll(IfStmt::class.java).toList()) {
            if (ifStmt.findCompilationUnit().isEmpty) continue
            val condCall = ifStmt.condition as? MethodCallExpr
            if (condCall != null && condCall.nameAsString == "getHasSubtypes") {
                val elseStmt = ifStmt.elseStmt.orElse(null)
                if (elseStmt != null) {
                    if (elseStmt is BlockStmt && ifStmt.parentNode.orElse(null) is BlockStmt) {
                        val parentBlock = ifStmt.parentNode.get() as BlockStmt
                        val idx = parentBlock.statements.indexOf(ifStmt)
                        if (idx >= 0) {
                            elseStmt.statements.reversed().forEach { s -> parentBlock.statements.add(idx + 1, s.clone()) }
                            ifStmt.remove()
                        }
                    } else {
                        ifStmt.replace(elseStmt.clone())
                    }
                } else {
                    ifStmt.remove()
                }
                changed = true
            }
        }
        val registrarFqn = metadata?.let { "${Forge1122ConfigAndLegacyFmlRewriter.helperPackage(it)}.ModporterModBusRegistrations" }
        // Unwrap trailing `.setUnlocalizedName(...)`/`.setTranslationKey(...)` without dropping side-effectful scopes like `setRegistryName(...)`
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            var cur = stmt.expression as? MethodCallExpr ?: continue
            var unwrapped = false
            while (cur.nameAsString in setOf("setUnlocalizedName", "setTranslationKey")) {
                val sc = cur.scope.orElse(null)
                if (sc is MethodCallExpr) {
                    stmt.setExpression(sc.clone())
                    cur = stmt.expression as MethodCallExpr
                    unwrapped = true
                } else if (sc is ObjectCreationExpr || sc is AssignExpr) {
                    stmt.setExpression(sc.clone())
                    unwrapped = true
                    break
                } else {
                    if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                    unwrapped = true
                    break
                }
            }
            if (unwrapped) changed = true
        }
        // Rewrite standalone `item.setCreativeTab(tab)` and `disableStats` outside constructors
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val call = stmt.expression as? MethodCallExpr ?: continue
            val scope = call.scope.orElse(null)
            when (call.nameAsString) {
                "registerItemVariants" -> {
                    stmt.remove()
                    changed = true
                }
                "disableStats" -> if (call.arguments.isEmpty() && (scope == null || scope is ThisExpr)) {
                    stmt.remove()
                    changed = true
                }
                "setCreativeTab" -> if (call.arguments.size == 1 && (scope == null || scope is ThisExpr)) {
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    if (encCls != null && call.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).isEmpty) {
                        stmt.remove()
                        changed = true
                    }
                } else if (call.arguments.size == 1 && scope != null && scope !is ThisExpr && !isFunctionalOrSupplierCreativeTabArg(call.getArgument(0))) {
                    val isSuper = scope is com.github.javaparser.ast.expr.SuperExpr
                    val receiverExpr = if (isSuper) "this" else scope.toString()
                    val encCls = if (isSuper) call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) else null
                    val encPkg = if (isSuper) cu.packageDeclaration.map { it.nameAsString }.orElse("") else ""
                    val encFqn = encCls?.let { if (encPkg.isEmpty()) it.nameAsString else "$encPkg.${it.nameAsString}" }
                    val superFqns = encCls?.extendedTypes?.map { resolveTypeFqn(cu, it) }.orEmpty()
                    val isBlock = if (isSuper) {
                        encFqn in projectBlockFqns || superFqns.any {
                            it == "net.minecraft.block.Block" || it == "Block" || it in projectBlockFqns ||
                                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.block.Block") == true
                        }
                    } else {
                        isBlockReceiver(cu, scope, sdkContext, projectBlockFqns)
                    }
                    val sType = if (isSuper) encFqn else runCatching { scope.calculateResolvedType().describe() }.getOrNull() ?: inferExprTypeFqn(cu, scope)
                    val isItem = if (isSuper) {
                        encFqn in projectItemFqns || superFqns.any {
                            it == "net.minecraft.item.Item" || it == "Item" || it in projectItemFqns ||
                                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.Item") == true
                        }
                    } else {
                        sType == "net.minecraft.item.Item" ||
                            (sType != null && (sType in projectItemFqns || sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.item.Item") == true))
                    }
                    if (isBlock && registrarFqn != null) {
                        stmt.replace(StaticJavaParser.parseStatement("$registrarFqn.setBlockCreativeTab($receiverExpr, ${call.getArgument(0)});"))
                        onItemGroupSetterUsed?.invoke()
                        changed = true
                    } else if (isItem) {
                        stmt.replace(StaticJavaParser.parseStatement("$receiverExpr.group = ${call.getArgument(0)};"))
                        onItemGroupSetterUsed?.invoke()
                        changed = true
                    } else if (registrarFqn != null) {
                        stmt.replace(StaticJavaParser.parseStatement("$registrarFqn.setCreativeTab($receiverExpr, ${call.getArgument(0)});"))
                        onItemGroupSetterUsed?.invoke()
                        changed = true
                    }
                }
            }
        }
        // Project-wide call rewrites (Block/TileEntity/ItemUse/ForgeHooks/BlockReader 1.12 -> 1.16.5), bottom-up so chained `.setHardness/.setResistance/.setMaxStackSize` wrap before `.setCreativeTab`
        for (call in cu.findAll(MethodCallExpr::class.java).toList().asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scopeExpr = call.scope.orElse(null)
            when (call.nameAsString) {
                "isSideSolid" -> if (call.arguments.size == 3 && scopeExpr != null) {
                    val p = call.getArgument(0)
                    val d = call.getArgument(1)
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    if (sType == "net.minecraft.block.state.IBlockState" || "state" in scopeExpr.toString().lowercase()) {
                        // state.isSideSolid(world, pos, side) -> state.isSolidSide(world, pos, side)
                        call.setName("isSolidSide")
                        changed = true
                    } else {
                        // world.isSideSolid(pos, side, _default) -> world.getBlockState(pos).isSolidSide(world, pos, side)
                        call.replace(StaticJavaParser.parseExpression("$scopeExpr.getBlockState($p).isSolidSide($scopeExpr, $p, $d)"))
                        changed = true
                    }
                } else if (call.arguments.size == 4 && scopeExpr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).isSolidSide(${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)})"))
                    changed = true
                }
                "isAssociatedBlock" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                    call.replace(StaticJavaParser.parseExpression("(($scopeExpr) == (${call.getArgument(0)}))"))
                    changed = true
                }
                "isOpaqueCube" -> if (call.arguments.isEmpty() && scopeExpr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    if (sType == "net.minecraft.block.state.IBlockState" || "state" in scopeExpr.toString().lowercase()) {
                        call.setName("isSolid")
                        changed = true
                    }
                }
                "neighborChanged" -> if (call.arguments.size == 4 && scopeExpr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    if (sType == "net.minecraft.block.state.IBlockState" || "state" in scopeExpr.toString().lowercase()) {
                        call.addArgument("false")
                        changed = true
                    }
                }
                "writeToNBT" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr.toString() != "super") {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: inferExprTypeFqn(cu, scopeExpr)
                    val isTe = sType == "net.minecraft.tileentity.TileEntity" || "te" == scopeExpr.toString().lowercase() ||
                        (sType != null && sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.tileentity.TileEntity") == true)
                    val isStack = sType == "net.minecraft.item.ItemStack" ||
                        (sType == null && "stack" in scopeExpr.toString().lowercase() && "fluid" !in scopeExpr.toString().lowercase())
                    if (isTe || isStack) {
                        call.setName("write")
                        changed = true
                    }
                }
                "readFromNBT" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr.toString() != "super") {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    if (sType == "net.minecraft.tileentity.TileEntity" || "te" == scopeExpr.toString().lowercase() ||
                        (sType != null && sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.tileentity.TileEntity") == true)
                    ) {
                        call.setName("read")
                        call.arguments.add(0, StaticJavaParser.parseExpression("$scopeExpr.getBlockState()"))
                        changed = true
                    }
                }
                "canHarvestBlock" -> if (scopeExpr != null && call.arguments.size == 3 && scopeExpr.toString().substringAfterLast('.') == "IForgeBlock" ||
                    (scopeExpr != null && call.arguments.size == 3 && (".getBlock()" in scopeExpr.toString() || "block" in scopeExpr.toString().lowercase()))
                ) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                    if (sType == null || sType == "net.minecraft.block.Block" || sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.block.Block") == true) {
                        val a0 = call.getArgument(0)
                        val a1 = call.getArgument(1)
                        val a2 = call.getArgument(2)
                        call.replace(StaticJavaParser.parseExpression("$scopeExpr.getDefaultState().canHarvestBlock($a0, $a1, $a2)"))
                        changed = true
                    }
                } else if (scopeExpr?.toString()?.substringAfterLast('.') == "ForgeHooks" && call.arguments.size == 4) {
                    val first = call.getArgument(0)
                    if (first is MethodCallExpr && first.nameAsString == "getBlock" && first.arguments.isEmpty() && first.scope.isPresent) {
                        call.setArgument(0, first.scope.get().clone())
                        changed = true
                    }
                }
                "removedByPlayer" -> if (scopeExpr != null && call.arguments.size == 5) {
                    val w = call.getArgument(1)
                    val p = call.getArgument(2)
                    call.addArgument(StaticJavaParser.parseExpression("$w.getFluidState($p)"))
                    changed = true
                }
                "onBlockActivated" -> if (scopeExpr != null && call.arguments.size == 9) {
                    val w = call.getArgument(0)
                    val pos = call.getArgument(1)
                    val st = call.getArgument(2)
                    val pl = call.getArgument(3)
                    val hand = call.getArgument(4)
                    val side = call.getArgument(5)
                    val hx = call.getArgument(6)
                    val hy = call.getArgument(7)
                    val hz = call.getArgument(8)
                    val brt = "new net.minecraft.util.math.BlockRayTraceResult(new net.minecraft.util.math.vector.Vector3d($pos.getX() + $hx, $pos.getY() + $hy, $pos.getZ() + $hz), $side, $pos, false)"
                    call.replace(StaticJavaParser.parseExpression("$st.onBlockActivated($w, $pl, $hand, $brt).isSuccessOrConsume()"))
                    changed = true
                }
                "onItemUse", "onItemUseFirst" -> if (scopeExpr != null && call.arguments.size == 8) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: inferExprTypeFqn(cu, scopeExpr)
                    val enclosingFqn = call.findAncestor(ClassOrInterfaceDeclaration::class.java)
                        .flatMap { it.fullyQualifiedName }
                        .orElse(null)
                    val inItemSubclass = enclosingFqn != null && (
                        enclosingFqn in projectItemFqns ||
                            sdkContext?.sourceIndex?.isSubtype(enclosingFqn, "net.minecraft.item.Item") == true
                        )
                    val isSuperOrThisItem = (scopeExpr is com.github.javaparser.ast.expr.SuperExpr || scopeExpr is ThisExpr) && inItemSubclass
                    val isItemOrStackCall = isSuperOrThisItem ||
                        sType == "net.minecraft.item.ItemStack" ||
                        sType == "net.minecraft.item.Item" ||
                        (sType != null && sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.item.Item") == true) ||
                        (sType == null && ("stack" in scopeExpr.toString().lowercase() || "item" in scopeExpr.toString().lowercase()))
                    if (isItemOrStackCall) {
                        val pl = call.getArgument(0)
                        val w = call.getArgument(1)
                        val pos = call.getArgument(2)
                        val isFirst = call.nameAsString == "onItemUseFirst"
                        val isStackReceiver = scopeExpr !is com.github.javaparser.ast.expr.SuperExpr &&
                            scopeExpr !is ThisExpr &&
                            (sType == "net.minecraft.item.ItemStack" || (sType == null && "stack" in scopeExpr.toString().lowercase()))
                        val handLast = isFirst && !isStackReceiver
                        val hand = if (handLast) call.getArgument(7) else call.getArgument(3)
                        val side = if (handLast) call.getArgument(3) else call.getArgument(4)
                        val hx = if (handLast) call.getArgument(4) else call.getArgument(5)
                        val hy = if (handLast) call.getArgument(5) else call.getArgument(6)
                        val hz = if (handLast) call.getArgument(6) else call.getArgument(7)
                        val stackExpr = if (isStackReceiver) "$scopeExpr" else "$pl.getHeldItem($hand)"
                        val brt = "new net.minecraft.util.math.BlockRayTraceResult(new net.minecraft.util.math.vector.Vector3d(($pos).getX() + ($hx), ($pos).getY() + ($hy), ($pos).getZ() + ($hz)), $side, $pos, false)"
                        val ctx = "new net.minecraft.item.ItemUseContext($w, $pl, $hand, $stackExpr, $brt)"
                        call.arguments.clear()
                        if (isFirst && !isStackReceiver) {
                            call.addArgument(StaticJavaParser.parseExpression<Expression>(stackExpr))
                        }
                        call.addArgument(StaticJavaParser.parseExpression<Expression>(ctx))
                        changed = true
                    }
                }
                "isItemStackDamageable" -> if (call.arguments.isEmpty() && scopeExpr != null) {
                    call.setName("isDamageable")
                    changed = true
                }
                "isItemEnchantable" -> if (call.arguments.isEmpty() && scopeExpr != null) {
                    call.setName("isEnchantable")
                    changed = true
                }
                "splitStack" -> if (call.arguments.size == 1 && scopeExpr != null) {
                    call.setName("split")
                    changed = true
                }
                "setStackDisplayName" -> if (call.arguments.size == 1 && scopeExpr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: inferExprTypeFqn(cu, scopeExpr)
                    if (sType == "net.minecraft.item.ItemStack" ||
                        (sType == null && ("stack" in scopeExpr.toString().lowercase() || "held" in scopeExpr.toString().lowercase()))
                    ) {
                        call.setName("setDisplayName")
                        call.setArgument(0, StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent(${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "setTranslatableName" -> if (call.arguments.size == 1 && scopeExpr != null) {
                    call.setName("setDisplayName")
                    call.setArgument(0, StaticJavaParser.parseExpression("new net.minecraft.util.text.TranslationTextComponent(${call.getArgument(0)})"))
                    changed = true
                }
                "getMetadata", "getItemDamage" -> if (scopeExpr != null) {
                    if (call.arguments.isEmpty()) {
                        val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                            ?: inferExprTypeFqn(cu, scopeExpr)
                        if (sType == "net.minecraft.item.ItemStack" || (sType == null && "stack" in scopeExpr.toString().lowercase())) {
                            call.setName("getDamage")
                            changed = true
                        }
                    } else if (call.arguments.size == 1 && call.nameAsString == "getMetadata") {
                        val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                            ?: inferExprTypeFqn(cu, scopeExpr)
                        if (sType in setOf("net.minecraft.item.Item", "net.minecraft.item.ItemBlock", "net.minecraft.item.BlockItem") ||
                            (sType != null && (sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.item.Item") == true ||
                                sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.item.Item") == true)) ||
                            "itemblock" in scopeExpr.toString().lowercase() ||
                            ".getItem()" in scopeExpr.toString()
                        ) {
                            call.replace(StaticJavaParser.parseExpression("0"))
                            changed = true
                        }
                    }
                }
                "getBlockById" -> if (call.arguments.size == 1 && scopeExpr?.toString()?.substringAfterLast('.') == "Block") {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.block.Block.getStateById(${call.getArgument(0)}).getBlock()"))
                    changed = true
                }
                "getIdFromBlock" -> if (call.arguments.size == 1 && scopeExpr?.toString()?.substringAfterLast('.') == "Block") {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.block.Block.getStateId((${call.getArgument(0)}).getDefaultState())"))
                    changed = true
                }
                "setCreativeTab" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr !is ThisExpr && registrarFqn != null && !isFunctionalOrSupplierCreativeTabArg(call.getArgument(0))) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.setCreativeTab($scopeExpr, ${call.getArgument(0)})"))
                    onItemGroupSetterUsed?.invoke()
                    changed = true
                }
                "setHardness" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr !is ThisExpr && registrarFqn != null) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.setBlockHardness($scopeExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "setResistance" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr !is ThisExpr && registrarFqn != null) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.setBlockResistance($scopeExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "setSoundType" -> if (call.arguments.size == 1 && scopeExpr != null && registrarFqn != null &&
                    (scopeExpr !is ThisExpr || call.parentNode.orElse(null) !is ExpressionStmt)
                ) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.setBlockSoundType($scopeExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "setLightLevel" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr !is ThisExpr && registrarFqn != null &&
                    call.getArgument(0) !is com.github.javaparser.ast.expr.LambdaExpr &&
                    "Properties" !in scopeExpr.toString() &&
                    isBlockReceiver(cu, scopeExpr, sdkContext, projectBlockFqns)
                ) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.setBlockLightLevel($scopeExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "setTickRandomly" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr !is ThisExpr && registrarFqn != null) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.setBlockTickRandomly($scopeExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "setLightOpacity" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr !is ThisExpr && registrarFqn != null) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.setBlockLightOpacity($scopeExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "setMaxStackSize" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr !is ThisExpr && registrarFqn != null) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.setItemMaxStackSize($scopeExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "setMaxDamage" -> if (call.arguments.size == 1 && registrarFqn != null &&
                    ((scopeExpr != null && scopeExpr !is ThisExpr) ||
                        call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).isPresent ||
                        call.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.ExpressionStmt ||
                        (call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt)?.parentNode?.orElse(null) !is com.github.javaparser.ast.stmt.BlockStmt ||
                        ((call.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt)?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt)?.parentNode?.orElse(null) !is com.github.javaparser.ast.body.ConstructorDeclaration)
                ) {
                    val targetExpr = scopeExpr?.toString() ?: "this"
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.setItemMaxDamage($targetExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "isExceptionBlockForAttaching", "isExceptBlockForAttachWithPiston", "isExceptBlockForAttaching" -> if (call.arguments.size == 1 &&
                    (scopeExpr == null || scopeExpr is ThisExpr || scopeExpr.toString().substringAfterLast('.') == "Block")
                ) {
                    val encCls = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val isLocalMethod = scopeExpr == null && encCls?.methods?.any { it.nameAsString == call.nameAsString && it.parameters.size == 1 } == true
                    if (!isLocalMethod && compatPkg != null) {
                        call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.cannotAttach(${call.getArgument(0)})"))
                        onNeedsWorldCompat?.invoke()
                        changed = true
                    }
                }
                "getStateFromMeta" -> if (call.arguments.size == 1 && scopeExpr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: inferExprTypeFqn(cu, scopeExpr)
                    if (sType == "net.minecraft.block.Block" || sType in projectBlockFqns ||
                        (sType != null && sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.block.Block") == true) ||
                        (sType == null && ("block" in scopeExpr.toString().lowercase() || scopeExpr.toString().substringAfterLast('.') in projectBlockFqns.map { it.substringAfterLast('.') }))
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$scopeExpr.getDefaultState()"))
                        changed = true
                    }
                }
                "getMetaFromState" -> if (call.arguments.size == 1 && scopeExpr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: inferExprTypeFqn(cu, scopeExpr)
                    if (sType == "net.minecraft.block.Block" || (sType != null && sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.block.Block") == true) ||
                        (sType == null && "block" in scopeExpr.toString().lowercase())
                    ) {
                        call.replace(StaticJavaParser.parseExpression("0"))
                        changed = true
                    }
                }
                "quantityDropped" -> if (call.arguments.size == 3 && scopeExpr != null && "block" in scopeExpr.toString().lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("1"))
                    changed = true
                }
                "getItemDropped" -> if (call.arguments.size == 3 && scopeExpr != null && "block" in scopeExpr.toString().lowercase()) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).getBlock().asItem()"))
                    changed = true
                }
                "onBlockDestroyedByPlayer" -> if (call.arguments.size == 3 && scopeExpr != null) {
                    call.setName("onPlayerDestroy")
                    changed = true
                }
                "isReplaceable" -> if (call.arguments.size == 2 && scopeExpr != null) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).getBlockState(${call.getArgument(1)}).getMaterial().isReplaceable()"))
                    changed = true
                }
                "mayPlace" -> if (call.arguments.size == 5 && scopeExpr != null) {
                    val blk = call.getArgument(0)
                    val pos = call.getArgument(1)
                    val ent = call.getArgument(4)
                    call.replace(StaticJavaParser.parseExpression("$scopeExpr.placedBlockCollides(($blk).getDefaultState(), $pos, ($ent) == null ? net.minecraft.util.math.shapes.ISelectionContext.dummy() : net.minecraft.util.math.shapes.ISelectionContext.forEntity($ent))"))
                    changed = true
                }
                "getMapColor" -> if (call.arguments.size == 3 && scopeExpr != null) {
                    call.replace(StaticJavaParser.parseExpression("$scopeExpr.getMaterialColor()"))
                    changed = true
                }
                "getOpacity", "getLightOpacity" -> if (call.arguments.size == 2 && scopeExpr != null) {
                    val w = call.getArgument(0)
                    val pos = call.getArgument(1)
                    val sc = scopeExpr.toString()
                    if (sc.endsWith(".getBlock()")) {
                        val stExpr = sc.removeSuffix(".getBlock()")
                        call.replace(StaticJavaParser.parseExpression("($stExpr).getOpacity($w, $pos)"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("($w).getBlockState($pos).getOpacity($w, $pos)"))
                    }
                    changed = true
                }
                "canPlaceBlockAt" -> if (call.arguments.size == 2 && scopeExpr != null) {
                    val sc = if (scopeExpr is com.github.javaparser.ast.expr.SuperExpr || scopeExpr is ThisExpr) "$scopeExpr" else "($scopeExpr)"
                    call.replace(StaticJavaParser.parseExpression("$sc.getDefaultState().isValidPosition(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "isLeaves" -> if (call.arguments.size == 3 && scopeExpr != null) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).isIn(net.minecraft.tags.BlockTags.LEAVES)"))
                    changed = true
                }
                "isWood" -> if (call.arguments.size == 2 && scopeExpr != null) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).getBlockState(${call.getArgument(1)}).isIn(net.minecraft.tags.BlockTags.LOGS)"))
                    changed = true
                }
                "isToolEffective" -> if (call.arguments.size == 2 && scopeExpr != null) {
                    val a0 = call.getArgument(0)
                    val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                    if (a0.isStringLiteralExpr || a0Type == "java.lang.String") {
                        call.replace(StaticJavaParser.parseExpression("$scopeExpr.isToolEffective(${call.getArgument(1)}, net.minecraftforge.common.ToolType.get($a0))"))
                        changed = true
                    }
                }
                "onBlockExploded" -> if (call.arguments.size == 3 && scopeExpr != null) {
                    val w = call.getArgument(0); val pos = call.getArgument(1); val exp = call.getArgument(2)
                    call.replace(StaticJavaParser.parseExpression("$scopeExpr.onBlockExploded(($w).getBlockState($pos), $w, $pos, $exp)"))
                    changed = true
                }
                "onBlockClicked" -> if (call.arguments.size == 3 && scopeExpr != null) {
                    val w = call.getArgument(0); val pos = call.getArgument(1); val pl = call.getArgument(2)
                    val encMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (scopeExpr.toString() == "super" && encMethod?.nameAsString == "onBlockClicked" && encMethod.parameters.size == 4) {
                        val stParam = encMethod.getParameter(0).nameAsString
                        call.replace(StaticJavaParser.parseExpression("super.onBlockClicked($stParam, $w, $pos, $pl)"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("$scopeExpr.onBlockClicked(($w).getBlockState($pos), $w, $pos, $pl)"))
                    }
                    changed = true
                }
                "onEntityCollision", "onEntityCollidedWithBlock" -> if (call.arguments.size == 4 && scopeExpr != null) {
                    val a0 = call.getArgument(0); val a2 = call.getArgument(2)
                    val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val a2Type = runCatching { a2.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val a0IsState = a0Type.substringAfterLast('.') in setOf("IBlockState", "BlockState") || ("state" in a0.toString().lowercase() && "world" !in a0.toString().lowercase())
                    val a2IsState = a2Type.substringAfterLast('.') in setOf("IBlockState", "BlockState") || "state" in a2.toString().lowercase()
                    if (!a0IsState && a2IsState) {
                        call.setName("onEntityCollision")
                        call.setArguments(NodeList(a2.clone(), a0.clone(), call.getArgument(1).clone(), call.getArgument(3).clone()))
                        changed = true
                    }
                }
                "withProperty", "with" -> if (call.arguments.size == 2 && scopeExpr != null) {
                    val p0 = call.getArgument(0).toString()
                    if (p0.endsWith("BlockTallGrass.TYPE") || p0.endsWith("TallGrassBlock.TYPE")) {
                        call.replace(scopeExpr.clone())
                        changed = true
                    }
                }
                "getForgeRarity" -> if (call.arguments.size == 1 && scopeExpr != null) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).getRarity()"))
                    changed = true
                }
                "onEntityItemUpdate" -> if (call.arguments.size == 1 && scopeExpr != null) {
                    val sc = scopeExpr.toString()
                    val stackExpr = if (sc.endsWith(".getItem()")) sc.removeSuffix(".getItem()") else "(${call.getArgument(0)}).getItem()"
                    call.replace(StaticJavaParser.parseExpression("$scopeExpr.onEntityItemUpdate($stackExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "getStateForPlacement" -> if (call.arguments.size in setOf(8, 9) && scopeExpr != null) {
                    val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (scopeExpr.toString() == "super" && enclosing?.nameAsString == "getStateForPlacement" &&
                        enclosing.parameters.size == 1 && "BlockItemUseContext" in enclosing.getParameter(0).typeAsString
                    ) {
                        val ctxArg: Expression = StaticJavaParser.parseExpression(enclosing.getParameter(0).nameAsString)
                        call.setArguments(NodeList<Expression>().apply { add(ctxArg) })
                        changed = true
                    } else if (call.arguments.size == 9) {
                        val w = call.getArgument(0)
                        val pos = call.getArgument(1)
                        val side = call.getArgument(2)
                        val hx = call.getArgument(3)
                        val hy = call.getArgument(4)
                        val hz = call.getArgument(5)
                        val pl = call.getArgument(7)
                        val hand = call.getArgument(8)
                        val brt = "new net.minecraft.util.math.BlockRayTraceResult(new net.minecraft.util.math.vector.Vector3d(($pos).getX() + ($hx), ($pos).getY() + ($hy), ($pos).getZ() + ($hz)), $side, $pos, false)"
                        val playerExpr = "(($pl) instanceof net.minecraft.entity.player.PlayerEntity ? (net.minecraft.entity.player.PlayerEntity) ($pl) : null)"
                        call.replace(StaticJavaParser.parseExpression("$scopeExpr.getStateForPlacement(new net.minecraft.item.BlockItemUseContext(new net.minecraft.item.ItemUseContext($w, $playerExpr, $hand, ($pl).getHeldItem($hand), $brt)))"))
                        changed = true
                    }
                }
                "isInvalid" -> if (call.arguments.isEmpty() && scopeExpr != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: inferExprTypeFqn(cu, scopeExpr)
                    val isTe = sType == "net.minecraft.tileentity.TileEntity" ||
                        (sType != null && (sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.tileentity.TileEntity") == true || sType in projectTileFqns)) ||
                        scopeExpr.toString().lowercase() in setOf("te", "owner", "tile", "tileentity")
                    if (isTe) {
                        call.setName("isRemoved")
                        changed = true
                    }
                }
                "getType" -> if (call.arguments.isEmpty() && scopeExpr != null && projectTileGetTypeFqns.isNotEmpty()) {
                    val insideTileTypeGetter = call.findAncestor(MethodDeclaration::class.java)
                        .map { it.nameAsString == "getType" && it.parameters.isEmpty() && "TileEntityType" in it.typeAsString }
                        .orElse(false)
                    if (!insideTileTypeGetter) {
                        val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                            ?: inferExprTypeFqn(cu, scopeExpr)
                        val matchesLegacyTile = (sType != null && (sType in projectTileGetTypeFqns || projectTileGetTypeFqns.any { sdkContext?.sourceIndex?.isSubtype(sType, it) == true })) ||
                            (sType == null && isTileWithLegacyGetType && scopeExpr.toString().lowercase() in setOf("te", "tile", "owner"))
                        if (matchesLegacyTile) {
                            call.setName("getLegacyTileType")
                            changed = true
                        }
                    }
                }
                "getName", "hasCustomName", "getDisplayName", "getField", "setField", "getFieldCount" -> if (scopeExpr != null && scopeExpr.toString() !in setOf("this", "super")) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: inferExprTypeFqn(cu, scopeExpr)
                    val isTileReceiver = sType in projectTileFqns ||
                        sdkContext?.sourceIndex?.isSubtype(sType.orEmpty(), "net.minecraft.tileentity.TileEntity") == true
                    if (call.nameAsString == "getDisplayName" && call.arguments.isEmpty() && isTileReceiver &&
                        call.findAncestor(com.github.javaparser.ast.expr.CastExpr::class.java).isEmpty
                    ) {
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "((($scopeExpr) instanceof net.minecraft.util.INameable) ? ((net.minecraft.util.INameable) ($scopeExpr)).getDisplayName() : new net.minecraft.util.text.StringTextComponent(\"\"))"
                            )
                        )
                        changed = true
                    } else if (sType in setOf("net.minecraft.inventory.IInventory", "net.minecraft.inventory.ISidedInventory")) {
                        when (call.nameAsString) {
                            "getName" -> if (call.arguments.isEmpty()) { call.replace(StaticJavaParser.parseExpression("\"\"")); changed = true }
                            "hasCustomName" -> if (call.arguments.isEmpty()) { call.replace(StaticJavaParser.parseExpression("false")); changed = true }
                            "getDisplayName" -> if (call.arguments.isEmpty()) { call.replace(StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent(\"\")")); changed = true }
                            "getField" -> if (call.arguments.size == 1) { call.replace(StaticJavaParser.parseExpression("0")); changed = true }
                            "setField" -> if (call.arguments.size == 2) {
                                call.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                                    if (stmt.expression === call) {
                                        if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                                        changed = true
                                    }
                                }
                            }
                            "getFieldCount" -> if (call.arguments.isEmpty()) {
                                val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                                if (stmt != null && stmt.expression === call) {
                                    if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                                    changed = true
                                } else {
                                    call.replace(StaticJavaParser.parseExpression("0")); changed = true
                                }
                            }
                        }
                    }
                }
                "isItemFuel" -> if (call.arguments.size == 1 && scopeExpr?.toString()?.substringAfterLast('.') in setOf("TileEntityFurnace", "FurnaceTileEntity")) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.tileentity.AbstractFurnaceTileEntity.isFuel(${call.getArgument(0)})"))
                    changed = true
                }
                "getInputStreamByName" -> if (call.arguments.size == 1 && scopeExpr != null) {
                    call.setName("getInputStream")
                    changed = true
                }
                "hasResourceName" -> if (call.arguments.size == 1 && scopeExpr != null) {
                    call.setName("resourceExists")
                    changed = true
                }
                "getNextID" -> if (call.arguments.isEmpty() && scopeExpr?.toString()?.substringAfterLast('.') in setOf("CreativeTabs", "ItemGroup")) {
                    call.replace(StaticJavaParser.parseExpression("-1"))
                    changed = true
                }
                "setUnlocalizedName", "setTranslationKey" -> if (call.arguments.size == 1 && scopeExpr != null && scopeExpr !is ThisExpr && registrarFqn != null) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.noopTranslationKey($scopeExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "getTileEntityItemStackRenderer" -> if (call.arguments.isEmpty() && scopeExpr != null) {
                    call.setName("getItemStackTileEntityRenderer")
                    changed = true
                }
                "setTileEntityItemStackRenderer" -> if (call.arguments.size == 1 && scopeExpr != null && metadata != null) {
                    val modelsPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
                    call.replace(StaticJavaParser.parseExpression("$modelsPkg.ModporterLegacyModels.setItemStackRenderer($scopeExpr, ${call.getArgument(0)})"))
                    changed = true
                }
                "getMaxItemUseDuration" -> if (call.arguments.size == 1) {
                    call.setName("getUseDuration")
                    changed = true
                }
                "isValidArmor" -> if (call.arguments.size == 3) {
                    call.setName("canEquip")
                    changed = true
                }
                "getCreativeTab" -> if (call.arguments.isEmpty() && scopeExpr != null && registrarFqn != null) {
                    val sType = runCatching { scopeExpr.calculateResolvedType().describe() }.getOrNull()
                        ?: inferExprTypeFqn(cu, scopeExpr)
                    val sStr = scopeExpr.toString()
                    if (sType == "net.minecraft.block.Block" ||
                        sType in projectBlockFqns ||
                        sdkContext?.sourceIndex?.isSubtype(sType.orEmpty(), "net.minecraft.block.Block") == true ||
                        (sType == null && "block" in sStr.lowercase() && "item" !in sStr.lowercase())
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$registrarFqn.getBlockCreativeTab($scopeExpr)"))
                        changed = true
                    }
                }
                "getBlockType" -> if (call.arguments.isEmpty()) {
                    val scopeStr = scopeExpr?.toString()
                    val encTe = scopeStr in setOf(null, "this", "super") &&
                        call.findAncestor(ClassOrInterfaceDeclaration::class.java).map { c ->
                            c.extendedTypes.any { it.nameAsString in setOf("TileEntity") || resolveTypeFqn(cu, it) in projectTileFqns }
                        }.orElse(false)
                    val sType = scopeExpr?.let { runCatching { it.calculateResolvedType().describe() }.getOrNull() ?: inferExprTypeFqn(cu, it) }
                    if (encTe || sType in projectTileFqns ||
                        sdkContext?.sourceIndex?.isSubtype(sType.orEmpty(), "net.minecraft.tileentity.TileEntity") == true ||
                        (scopeStr != null && ("tile" in scopeStr.lowercase() || scopeStr.endsWith("te", ignoreCase = true)))
                    ) {
                        val prefix = if (scopeStr == null) "this." else "$scopeStr."
                        call.replace(StaticJavaParser.parseExpression("${prefix}getBlockState().getBlock()"))
                        changed = true
                    }
                }
            }
        }
        // Upgrade any CU method taking or returning legacy attribute-modifier Multimap -> Multimap<Attribute, AttributeModifier>
        for (method in cu.findAll(MethodDeclaration::class.java)) {
            if (isLegacyAttributeModifierMultimapMethod(method)) {
                upgradeAttributeModifierMultimapMethod(method)
                changed = true
            }
        }
        // Slot#getSlotTexture() removed in 1.16.5; strip @Override and expand ArmorItem.EMPTY_SLOT_NAMES
        for (method in cu.findAll(MethodDeclaration::class.java)) {
            if (method.nameAsString == "getSlotTexture" && method.parameters.isEmpty()) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) {
                    changed = true
                }
            }
        }
        for (aa in cu.findAll(com.github.javaparser.ast.expr.ArrayAccessExpr::class.java).toList()) {
            if (aa.findCompilationUnit().isEmpty) continue
            val fa = aa.name as? FieldAccessExpr ?: continue
            if (fa.nameAsString == "EMPTY_SLOT_NAMES" && fa.scope.toString().substringAfterLast('.') in setOf("ItemArmor", "ArmorItem")) {
                aa.setName(
                    StaticJavaParser.parseExpression(
                        "(new String[]{\"item/empty_armor_slot_boots\", \"item/empty_armor_slot_leggings\", \"item/empty_armor_slot_chestplate\", \"item/empty_armor_slot_helmet\"})"
                    )
                )
                changed = true
            }
        }
        val declaresArmorMatType = cu.findAll(ClassOrInterfaceDeclaration::class.java).any { it.nameAsString == "ArmorMaterial" } ||
            cu.findAll(com.github.javaparser.ast.body.EnumDeclaration::class.java).any { it.nameAsString == "ArmorMaterial" }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val sc = fa.scope.toString()
            if (sc in setOf(
                    "ItemArmor.ArmorMaterial",
                    "ArmorItem.ArmorMaterial",
                    "net.minecraft.item.ItemArmor.ArmorMaterial",
                    "net.minecraft.item.ArmorItem.ArmorMaterial",
                ) || (!declaresArmorMatType && sc == "ArmorMaterial" && fa.nameAsString in setOf("LEATHER", "CHAIN", "IRON", "GOLD", "DIAMOND", "TURTLE", "NETHERITE"))
            ) {
                fa.replace(StaticJavaParser.parseExpression("net.minecraft.item.ArmorMaterial.${fa.nameAsString}"))
                changed = true
            }
        }
        for (bin in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (bin.findCompilationUnit().isEmpty) continue
            if (bin.operator !in setOf(com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS, com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS)) continue
            val (faceCall, shapeExpr) = when {
                bin.left is MethodCallExpr && (bin.left as MethodCallExpr).nameAsString == "getBlockFaceShape" -> bin.left as MethodCallExpr to bin.right
                bin.right is MethodCallExpr && (bin.right as MethodCallExpr).nameAsString == "getBlockFaceShape" -> bin.right as MethodCallExpr to bin.left
                else -> null
            } ?: continue
            val faceScope = faceCall.scope.orElse(null) ?: continue
            val shapeTail = shapeExpr.toString().trim()
            if (faceCall.arguments.size == 3 && (shapeTail.endsWith("BlockFaceShape.SOLID") || shapeTail.endsWith("BlockVoxelShape.SOLID") || shapeTail.endsWith("BlockVoxelShape.FULL"))) {
                val solidCall = "$faceScope.isSolidSide(${faceCall.getArgument(0)}, ${faceCall.getArgument(1)}, ${faceCall.getArgument(2)})"
                val rep = if (bin.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) "!($solidCall)" else solidCall
                bin.replace(StaticJavaParser.parseExpression(rep))
                changed = true
            }
        }
        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val scopeExpr = call.scope.orElse(null)
            if (call.nameAsString == "getBlockFaceShape" && call.arguments.size == 3 && scopeExpr != null && scopeExpr !is com.github.javaparser.ast.expr.SuperExpr) {
                call.replace(StaticJavaParser.parseExpression("($scopeExpr.isSolidSide(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}) ? net.minecraft.util.BlockVoxelShape.FULL : net.minecraft.util.BlockVoxelShape.CENTER)"))
                changed = true
            }
        }
        for (mr in cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).toList()) {
            if (mr.findCompilationUnit().isEmpty) continue
            if (mr.identifier in setOf("getItemDamage", "getMetadata") && mr.scope.toString().substringAfterLast('.') == "ItemStack") {
                mr.setIdentifier("getDamage")
                changed = true
            } else if (mr.identifier == "isItemFuel" && mr.scope.toString().substringAfterLast('.') in setOf("TileEntityFurnace", "FurnaceTileEntity")) {
                mr.replace(StaticJavaParser.parseExpression("net.minecraft.tileentity.AbstractFurnaceTileEntity::isFuel"))
                changed = true
            } else if (mr.identifier == "setCreativeTab" && registrarFqn != null) {
                onItemGroupSetterUsed?.invoke()
                mr.replace(StaticJavaParser.parseExpression("(net.minecraft.item.ItemGroup modporterTab) -> $registrarFqn.setCreativeTab(${mr.scope}, modporterTab)"))
                changed = true
            } else if (mr.identifier in setOf("setHardness", "setResistance") && isBlockReceiver(cu, mr.scope, sdkContext, projectBlockFqns)) {
                mr.replace(StaticJavaParser.parseExpression("modporterVal -> {}"))
                changed = true
            } else if (mr.identifier in setOf("setUnlocalizedName", "setTranslationKey") && registrarFqn != null) {
                val scopeText = mr.scope.toString().trim()
                val simple = scopeText.substringAfterLast('.')
                val isTypeRef = mr.scope is com.github.javaparser.ast.expr.TypeExpr &&
                    simple.firstOrNull()?.isUpperCase() == true &&
                    cu.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).none { it.nameAsString == simple } &&
                    cu.findAll(com.github.javaparser.ast.body.Parameter::class.java).none { it.nameAsString == simple }
                val rep = if (isTypeRef) {
                    "$registrarFqn::noopTranslationKey"
                } else {
                    "(String modporterKey) -> $registrarFqn.noopTranslationKey(${mr.scope}, modporterKey)"
                }
                mr.replace(StaticJavaParser.parseExpression(rep))
                changed = true
            }
        }

        // Handle reflective BlockItem(Block) dynamic factory calls when cls == BlockItem.class in 1.16.5 (requires Item.Properties)
        for (method in cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java).toList()) {
            if (method.parameters.any { "Class<? extends" in it.typeAsString && ("BlockItem" in it.typeAsString || "ItemBlock" in it.typeAsString) } &&
                method.parameters.any { it.typeAsString.substringAfterLast('.') == "Block" }
            ) {
                val clsParam = method.parameters.first { "BlockItem" in it.typeAsString || "ItemBlock" in it.typeAsString }.nameAsString
                val blkParam = method.parameters.first { it.typeAsString.substringAfterLast('.') == "Block" }.nameAsString
                if (!method.type.isVoidType) {
                    val guardText = "if ((Class<?>) $clsParam == net.minecraft.item.BlockItem.class) return new net.minecraft.item.BlockItem($blkParam, new net.minecraft.item.Item.Properties());"
                    method.body.ifPresent { body ->
                        if (guardText !in body.toString()) {
                            body.addStatement(0, StaticJavaParser.parseStatement(guardText))
                            changed = true
                        }
                    }
                } else {
                    for (call in method.findAll(MethodCallExpr::class.java).toList()) {
                        if (call.nameAsString == "newInstance" && call.arguments.size == 1 && clsParam in call.toString()) {
                            call.replace(StaticJavaParser.parseExpression("((Class<?>) $clsParam == net.minecraft.item.BlockItem.class ? new net.minecraft.item.BlockItem($blkParam, new net.minecraft.item.Item.Properties()) : $call)"))
                            changed = true
                        }
                    }
                }
            }
        }
        return changed
    }

    private fun buildFoodItemExpr(
        foodCtor: ObjectCreationExpr,
        potionEffect: Expression?,
        probability: Expression?,
    ): String {
        val hunger = foodCtor.arguments.getOrNull(0)?.toString() ?: "1"
        val saturation = foodCtor.arguments.getOrNull(1)?.toString() ?: "0.5F"
        val isMeat = foodCtor.arguments.getOrNull(2)?.toString()
        return buildString {
            append("new net.minecraft.item.Item(new net.minecraft.item.Item.Properties().food(new net.minecraft.item.Food.Builder()")
            append(".hunger(").append(hunger).append(")")
            append(".saturation(").append(saturation).append(")")
            if (isMeat == "true") append(".meat()")
            if (potionEffect != null) {
                val prob = probability?.toString() ?: "1.0F"
                append(".effect(() -> ").append(potionEffect).append(", ").append(prob).append(")")
            }
            append(".build()))")
        }
    }

    private fun isBlockSubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any { s ->
            s in blockBaseClasses || sdkContext?.sourceIndex?.isSubtype(s, "net.minecraft.block.Block") == true
        }

    private fun isItemSubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any { s ->
            s in itemBaseClasses || sdkContext?.sourceIndex?.isSubtype(s, "net.minecraft.item.Item") == true
        }

    private fun isTileEntitySubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any { s ->
            s in setOf(
                "net.minecraft.tileentity.TileEntity",
                "net.minecraft.tileentity.TileEntityLockable",
                "net.minecraft.tileentity.LockableTileEntity",
                "net.minecraft.tileentity.TileEntityLockableLoot",
                "net.minecraft.tileentity.LockableLootTileEntity",
                "net.minecraft.tileentity.TileEntityChest",
                "net.minecraft.tileentity.ChestTileEntity",
                "net.minecraft.tileentity.TileEntityHopper",
                "net.minecraft.tileentity.HopperTileEntity",
                "net.minecraft.tileentity.TileEntityDispenser",
                "net.minecraft.tileentity.DispenserTileEntity",
                "net.minecraft.tileentity.TileEntityFurnace",
                "net.minecraft.tileentity.FurnaceTileEntity",
                "net.minecraft.tileentity.TileEntityBed",
                "net.minecraft.tileentity.BedTileEntity",
                "net.minecraft.tileentity.FurnaceTileEntity",
                "net.minecraft.tileentity.TileEntityBrewingStand",
                "net.minecraft.tileentity.BrewingStandTileEntity",
                "net.minecraft.tileentity.TileEntityEnderChest",
                "net.minecraft.tileentity.EnderChestTileEntity",
                "net.minecraft.tileentity.TileEntityBeacon",
                "net.minecraft.tileentity.BeaconTileEntity",
                "net.minecraft.tileentity.TileEntitySign",
                "net.minecraft.tileentity.SignTileEntity",
                "net.minecraft.tileentity.TileEntityMobSpawner",
                "net.minecraft.tileentity.MobSpawnerTileEntity",
            ) || sdkContext?.sourceIndex?.isSubtype(s, "net.minecraft.tileentity.TileEntity") == true
        }

    private fun isCreativeTabsSubclass(supers: List<String>): Boolean =
        supers.any { it == "net.minecraft.creativetab.CreativeTabs" || it == "net.minecraft.item.ItemGroup" || it == "CreativeTabs" }

    private fun rewriteBlockClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        clsFqn: String = "",
        superNames: List<String> = emptyList(),
        projectBlockFqns: Set<String> = emptySet(),
        projectHorizontalBlockFqns: Set<String> = emptySet(),
        compatPkg: String? = null,
        projectStringListParamMethods: Map<Pair<String, Int>, Set<Int>> = emptyMap(),
        onNeedsWorldCompat: (() -> Unit)? = null,
        enumCompatPkg: String? = null,
        projectRotatedPillarFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false

        val superSimple = cls.extendedTypes.firstOrNull()?.nameAsString
        val isBedSub = cls.extendedTypes.any { it.nameAsString in setOf("BlockBed", "BedBlock") }
        val isSignSub = superSimple in setOf("BlockStandingSign", "StandingSignBlock", "BlockWallSign", "WallSignBlock")
        val isPressurePlateSub = superSimple in setOf("BlockPressurePlate", "PressurePlateBlock")
        val isChestSub = superSimple in setOf("BlockChest", "ChestBlock")
        val isHorizontalSub = isBedSub || clsFqn in projectHorizontalBlockFqns ||
            cls.extendedTypes.any { it.nameAsString in setOf("BlockHorizontal", "HorizontalBlock", "BlockTrapDoor", "TrapDoorBlock") } ||
            superNames.any { it.substringAfterLast('.') in setOf("BlockHorizontal", "HorizontalBlock", "BlockTrapDoor", "TrapDoorBlock") }
        val isTntSub = cls.extendedTypes.any { it.nameAsString in setOf("BlockTNT", "TNTBlock") }
        val superIsVanillaBlock = superSimple != null && blockBaseClasses.any { it.substringAfterLast('.') == superSimple }
        if (isChestSub && enumCompatPkg != null) {
            val chestTypeFqn = "$enumCompatPkg.ModporterLegacyBlockEnums.LegacyChestType"
            for (t in cls.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).toList()) {
                val ts = t.toString()
                if (ts == "Type" || ts == "ChestBlock.Type" || ts == "BlockChest.Type" ||
                    ts == "net.minecraft.block.ChestBlock.Type" || ts == "net.minecraft.block.BlockChest.Type"
                ) {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType(chestTypeFqn))
                    changed = true
                }
            }
            cu.imports.removeIf { imp ->
                imp.nameAsString in setOf("net.minecraft.block.ChestBlock.Type", "net.minecraft.block.BlockChest.Type")
            }
        }
        val zeroArgSuperDefaultMaterial = when (superSimple) {
            "BlockWeb", "WebBlock" -> "net.minecraft.block.material.Material.WEB" to listOf("doesNotBlockMovement()", "hardnessAndResistance(4.0F)")
            "BlockTNT", "TNTBlock" -> "net.minecraft.block.material.Material.TNT" to listOf("zeroHardnessAndResistance()", "sound(net.minecraft.block.SoundType.PLANT)")
            "BlockBush", "BushBlock" -> "net.minecraft.block.material.Material.PLANTS" to listOf("doesNotBlockMovement()", "zeroHardnessAndResistance()", "sound(net.minecraft.block.SoundType.PLANT)")
            "BlockStructureVoid", "StructureVoidBlock" -> "net.minecraft.block.material.Material.STRUCTURE_VOID" to listOf("doesNotBlockMovement()", "noDrops()")
            "BlockFire", "FireBlock" -> "net.minecraft.block.material.Material.FIRE" to listOf("doesNotBlockMovement()", "zeroHardnessAndResistance()")
            "BlockLeaves", "LeavesBlock" -> "net.minecraft.block.material.Material.LEAVES" to listOf("hardnessAndResistance(0.2F)", "tickRandomly()", "sound(net.minecraft.block.SoundType.PLANT)", "notSolid()")
            "BlockLog", "BlockRotatedPillar", "RotatedPillarBlock" -> "net.minecraft.block.material.Material.WOOD" to listOf("hardnessAndResistance(2.0F)", "sound(net.minecraft.block.SoundType.WOOD)")
            "BlockGrass", "GrassBlock" -> "net.minecraft.block.material.Material.ORGANIC" to listOf("tickRandomly()", "hardnessAndResistance(0.6F)", "sound(net.minecraft.block.SoundType.PLANT)")
            "BlockOre", "OreBlock" -> "net.minecraft.block.material.Material.ROCK" to listOf("hardnessAndResistance(3.0F, 3.0F)")
            "BlockSand", "SandBlock", "BlockFalling", "FallingBlock" -> "net.minecraft.block.material.Material.SAND" to listOf("hardnessAndResistance(0.5F)", "sound(net.minecraft.block.SoundType.SAND)")
            "BlockButtonStone", "StoneButtonBlock" -> "net.minecraft.block.material.Material.MISCELLANEOUS" to listOf("doesNotBlockMovement()", "hardnessAndResistance(0.5F)")
            "BlockButtonWood", "WoodButtonBlock" -> "net.minecraft.block.material.Material.MISCELLANEOUS" to listOf("doesNotBlockMovement()", "hardnessAndResistance(0.5F)", "sound(net.minecraft.block.SoundType.WOOD)")
            "BlockVine", "VineBlock" -> "net.minecraft.block.material.Material.TALL_PLANTS" to listOf("doesNotBlockMovement()", "tickRandomly()", "hardnessAndResistance(0.2F)", "sound(net.minecraft.block.SoundType.PLANT)")
            "BlockMobSpawner", "SpawnerBlock" -> "net.minecraft.block.material.Material.ROCK" to listOf("hardnessAndResistance(5.0F)", "sound(net.minecraft.block.SoundType.METAL)", "notSolid()")
            "BlockHopper", "HopperBlock" -> "net.minecraft.block.material.Material.IRON" to listOf("hardnessAndResistance(3.0F, 4.8F)", "sound(net.minecraft.block.SoundType.METAL)", "notSolid()")
            "BlockJukebox", "JukeboxBlock" -> "net.minecraft.block.material.Material.WOOD" to listOf("hardnessAndResistance(2.0F, 6.0F)", "sound(net.minecraft.block.SoundType.WOOD)")
            "BlockAir", "AirBlock" -> "net.minecraft.block.material.Material.AIR" to listOf("doesNotBlockMovement()", "noDrops()", "setAir()")
            "BlockLadder", "LadderBlock" -> "net.minecraft.block.material.Material.MISCELLANEOUS" to listOf("hardnessAndResistance(0.4F)", "sound(net.minecraft.block.SoundType.LADDER)", "notSolid()")
            "BlockLever", "LeverBlock" -> "net.minecraft.block.material.Material.MISCELLANEOUS" to listOf("doesNotBlockMovement()", "hardnessAndResistance(0.5F)", "sound(net.minecraft.block.SoundType.WOOD)")
            "BlockSnow", "SnowBlock" -> "net.minecraft.block.material.Material.SNOW" to listOf("tickRandomly()", "hardnessAndResistance(0.1F)", "sound(net.minecraft.block.SoundType.SNOW)")
            else -> null
        }
        if ((zeroArgSuperDefaultMaterial != null || isSignSub) && cls.constructors.isEmpty()) {
            val synCtor = cls.addConstructor(Modifier.Keyword.PUBLIC)
            if (isSignSub) {
                synCtor.body.addStatement(
                    StaticJavaParser.parseExplicitConstructorInvocationStmt(
                        "super(net.minecraft.block.AbstractBlock.Properties.create(net.minecraft.block.material.Material.WOOD).doesNotBlockMovement().hardnessAndResistance(1.0F).sound(net.minecraft.block.SoundType.WOOD), net.minecraft.block.WoodType.OAK);"
                    )
                )
            } else {
                val propStr = buildString {
                    append("net.minecraft.block.AbstractBlock.Properties.create(")
                    append(zeroArgSuperDefaultMaterial!!.first)
                    append(")")
                    for (c in zeroArgSuperDefaultMaterial.second) append('.').append(c)
                }
                synCtor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super($propStr);"))
            }
            changed = true
        }
        if (cls.isAbstract && blockBaseClasses.any { it.substringAfterLast('.') == superSimple } &&
            cls.constructors.none { it.parameters.size == 1 && "Properties" in it.getParameter(0).typeAsString } &&
            cls.fields.none { !it.isStatic && it.isFinal && it.variables.any { v -> !v.initializer.isPresent } }
        ) {
            val fwd = cls.addConstructor(Modifier.Keyword.PROTECTED)
            fwd.addParameter("net.minecraft.block.AbstractBlock.Properties", "modporterProps")
            fwd.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(modporterProps);"))
            changed = true
        }
        val rewrittenPropCtors = mutableListOf<Triple<com.github.javaparser.ast.body.ConstructorDeclaration, String, List<com.github.javaparser.ast.stmt.Statement>>>()
        val isLeavesSub = superSimple in setOf("BlockLeaves", "LeavesBlock") ||
            superNames.any { it.substringAfterLast('.') in setOf("BlockLeaves", "LeavesBlock") }
        val isRotatedPillarSub = clsFqn in projectRotatedPillarFqns ||
            superSimple in setOf("BlockLog", "BlockRotatedPillar", "RotatedPillarBlock") ||
            superNames.any { it in projectRotatedPillarFqns || it.substringAfterLast('.') in setOf("BlockLog", "BlockRotatedPillar", "RotatedPillarBlock") }
        val isFallingSub = superSimple in setOf("BlockFalling", "FallingBlock") ||
            superNames.any { it.substringAfterLast('.') in setOf("BlockFalling", "FallingBlock") }
        if (isFallingSub && cls.fields.none { f -> f.variables.any { it.nameAsString == "fallInstantly" } } &&
            (cls.findAll(NameExpr::class.java).any { it.nameAsString == "fallInstantly" } ||
                cls.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "fallInstantly" && it.scope is ThisExpr })
        ) {
            cls.addField("boolean", "fallInstantly", Modifier.Keyword.PROTECTED, Modifier.Keyword.STATIC)
                .variables.first().setInitializer("false")
            changed = true
        }
        val isSlabSub = superSimple in setOf("BlockSlab", "SlabBlock")
        val isBushSub = superSimple in setOf("BlockBush", "BushBlock")
        val isBreakableOrGlass = superSimple in setOf("BlockBreakable", "BreakableBlock", "BlockGlass", "GlassBlock")
        for (ctor in cls.constructors) {
            val body = ctor.body
            val stmts = body.statements
            val propChain = mutableListOf<String>()
            var superStmt = stmts.firstOrNull() as? ExplicitConstructorInvocationStmt
            var materialArg: String? = null
            var basePropsPrefix: String? = null
            var stairsStateExpr: String? = null
            var buttonWoodenExpr: String? = null
            var pressurePlateSensExpr: String? = null
            var chestTypeExpr: String? = null
            if (superStmt != null && !superStmt.isThis && superStmt.arguments.size in 1..2) {
                val firstArg = superStmt.getArgument(0)
                val firstType = runCatching { firstArg.calculateResolvedType().describe() }.getOrNull()
                val isFirstMaterial = firstType == "net.minecraft.block.material.Material" || firstArg.toString().startsWith("Material.") ||
                    ctor.parameters.firstOrNull()?.let { it.typeAsString.substringAfterLast('.') == "Material" && it.nameAsString == firstArg.toString() } == true
                if (isPressurePlateSub && superStmt.arguments.size == 2 && isFirstMaterial) {
                    materialArg = firstArg.toString()
                    pressurePlateSensExpr = superStmt.getArgument(1).toString()
                } else if (isChestSub && superStmt.arguments.size == 1 && !isFirstMaterial) {
                    chestTypeExpr = firstArg.toString()
                    basePropsPrefix = "net.minecraft.block.AbstractBlock.Properties.create(net.minecraft.block.material.Material.WOOD).hardnessAndResistance(2.5F).sound(net.minecraft.block.SoundType.WOOD)"
                } else if (isFirstMaterial) {
                    if (superStmt.arguments.size == 2) {
                        val secondArg = superStmt.getArgument(1)
                        val secondType = runCatching { secondArg.calculateResolvedType().describe() }.getOrNull()
                        val isSoundArg = secondType?.endsWith("SoundType") == true ||
                            secondArg.toString().startsWith("SoundType.") ||
                            ctor.parameters.any { it.nameAsString == secondArg.toString() && it.typeAsString.substringAfterLast('.') == "SoundType" }
                        val isBoolArg = secondArg is BooleanLiteralExpr || secondType == "boolean" ||
                            secondArg.toString() in setOf("true", "false") ||
                            ctor.parameters.any { it.nameAsString == secondArg.toString() && it.typeAsString == "boolean" }
                        if (!superIsVanillaBlock) {
                            // Project block superclass retains its own 2-arg (Material, extra) constructor
                        } else if (isSoundArg) {
                            materialArg = firstArg.toString()
                            propChain += "sound($secondArg)"
                        } else if (isBoolArg) {
                            materialArg = firstArg.toString()
                            if (isBreakableOrGlass && "notSolid()" !in propChain) {
                                propChain += "notSolid()"
                            }
                        } else {
                            materialArg = "$firstArg, $secondArg"
                        }
                    } else {
                        materialArg = firstArg.toString()
                    }
                } else if (superSimple in setOf("BlockStairs", "StairsBlock") && superStmt.arguments.size == 1) {
                    stairsStateExpr = firstArg.toString()
                    basePropsPrefix = "net.minecraft.block.AbstractBlock.Properties.from(($stairsStateExpr).getBlock())"
                } else if (superSimple in setOf("BlockButton", "AbstractButtonBlock") && superStmt.arguments.size == 1) {
                    buttonWoodenExpr = firstArg.toString()
                    basePropsPrefix = "net.minecraft.block.AbstractBlock.Properties.create(net.minecraft.block.material.Material.MISCELLANEOUS).doesNotBlockMovement().hardnessAndResistance(0.5F)"
                } else if (superSimple in setOf("BlockFenceGate", "FenceGateBlock") && superStmt.arguments.size == 1) {
                    basePropsPrefix = "net.minecraft.block.AbstractBlock.Properties.create(net.minecraft.block.material.Material.WOOD).hardnessAndResistance(2.0F, 3.0F).sound(net.minecraft.block.SoundType.WOOD)"
                } else if (superSimple in setOf("BlockWall", "WallBlock") && superStmt.arguments.size == 1) {
                    basePropsPrefix = "net.minecraft.block.AbstractBlock.Properties.from($firstArg)"
                }
            } else if (isBedSub && (superStmt == null || (!superStmt.isThis && superStmt.arguments.isEmpty()))) {
                if (superStmt == null) {
                    val syn = StaticJavaParser.parseExplicitConstructorInvocationStmt("super();")
                    stmts.add(0, syn)
                    superStmt = syn
                }
                materialArg = "net.minecraft.block.material.Material.WOOL"
            } else if (isSignSub && (superStmt == null || (!superStmt.isThis && superStmt.arguments.isEmpty()))) {
                if (superStmt == null) {
                    val syn = StaticJavaParser.parseExplicitConstructorInvocationStmt("super();")
                    stmts.add(0, syn)
                    superStmt = syn
                }
                materialArg = "net.minecraft.block.material.Material.WOOD"
                propChain += listOf("doesNotBlockMovement()", "hardnessAndResistance(1.0F)", "sound(net.minecraft.block.SoundType.WOOD)")
            } else if (zeroArgSuperDefaultMaterial != null && (superStmt == null || (!superStmt.isThis && superStmt.arguments.isEmpty()))) {
                if (superStmt == null) {
                    val syn = StaticJavaParser.parseExplicitConstructorInvocationStmt("super();")
                    stmts.add(0, syn)
                    superStmt = syn
                }
                materialArg = zeroArgSuperDefaultMaterial.first
                propChain += zeroArgSuperDefaultMaterial.second
            }

            if ((materialArg != null || basePropsPrefix != null) && superStmt != null) {
                val toRemove = mutableListOf<com.github.javaparser.ast.stmt.Statement>()
                var hardnessExpr: String? = null
                var resistanceExpr: String? = null
                for (stmt in stmts.drop(1)) {
                    val exprStmt = stmt as? ExpressionStmt ?: continue
                    val assign = exprStmt.expression as? AssignExpr
                    if (assign != null && assign.operator == AssignExpr.Operator.ASSIGN) {
                        val tStr = assign.target.toString().removePrefix("this.")
                        when (tStr) {
                            "lightValue" -> {
                                propChain += "setLightLevel((state) -> ${assign.value})"
                                toRemove += stmt
                                continue
                            }
                            "useNeighborBrightness" -> {
                                toRemove += stmt
                                continue
                            }
                        }
                    }
                    val expr = exprStmt.expression as? MethodCallExpr ?: continue
                    val scope = expr.scope.orElse(null)
                    if (scope != null && scope !is ThisExpr) continue
                    when (expr.nameAsString) {
                        "setHardness" -> {
                            hardnessExpr = expr.arguments.firstOrNull()?.toString()
                            toRemove += stmt
                        }
                        "setResistance" -> {
                            resistanceExpr = expr.arguments.firstOrNull()?.toString()
                            toRemove += stmt
                        }
                        "setBlockUnbreakable" -> {
                            propChain += "hardnessAndResistance(-1.0F, 3600000.0F)"
                            toRemove += stmt
                        }
                        "setSoundType" -> {
                            expr.arguments.firstOrNull()?.let { propChain += "sound($it)" }
                            toRemove += stmt
                        }
                        "setLightLevel" -> {
                            expr.arguments.firstOrNull()?.let { arg ->
                                propChain += "setLightLevel((state) -> Math.min(15, Math.round(($arg) * 15.0F)))"
                            }
                            toRemove += stmt
                        }
                        "setTickRandomly" -> {
                            if (expr.arguments.firstOrNull()?.toString() != "false") {
                                propChain += "tickRandomly()"
                            }
                            toRemove += stmt
                        }
                        "setHarvestLevel" -> {
                            val args = expr.arguments
                            if (args.size >= 2) {
                                propChain += "harvestTool(net.minecraftforge.common.ToolType.get(${args[0]}))"
                                propChain += "harvestLevel(${args[1]})"
                            }
                            toRemove += stmt
                        }
                        "setLightOpacity" -> {
                            val opArg = expr.arguments.firstOrNull()?.toString()?.trim()
                            if (opArg != null && opArg != "15" && opArg != "255") {
                                propChain += "notSolid()"
                            }
                            toRemove += stmt
                        }
                        "setUnlocalizedName", "setTranslationKey", "setCreativeTab", "disableStats" -> {
                            toRemove += stmt
                        }
                        "setDefaultState" -> {
                            // keep state assignment; update getDefaultState inside later
                        }
                    }
                }
                if (hardnessExpr != null || resistanceExpr != null) {
                    val h = hardnessExpr ?: "1.0F"
                    val r = resistanceExpr ?: h
                    propChain += "hardnessAndResistance($h, $r)"
                }
                val builderExpr = buildString {
                    if (basePropsPrefix != null) {
                        append(basePropsPrefix)
                    } else {
                        append("net.minecraft.block.AbstractBlock.Properties.create(")
                        append(materialArg)
                        append(")")
                    }
                    for (call in propChain) {
                        append('.').append(call)
                    }
                }
                if (isBedSub && superStmt.arguments.isEmpty()) {
                    superStmt.setArguments(
                        NodeList.nodeList(
                            StaticJavaParser.parseExpression("net.minecraft.item.DyeColor.RED"),
                            StaticJavaParser.parseExpression(builderExpr),
                        )
                    )
                } else if (isSignSub && superStmt.arguments.isEmpty()) {
                    superStmt.setArguments(
                        NodeList.nodeList(
                            StaticJavaParser.parseExpression(builderExpr),
                            StaticJavaParser.parseExpression("net.minecraft.block.WoodType.OAK"),
                        )
                    )
                } else if (stairsStateExpr != null) {
                    superStmt.setArguments(
                        NodeList.nodeList(
                            StaticJavaParser.parseExpression("() -> $stairsStateExpr"),
                            StaticJavaParser.parseExpression(builderExpr),
                        )
                    )
                } else if (buttonWoodenExpr != null) {
                    superStmt.setArguments(
                        NodeList.nodeList(
                            StaticJavaParser.parseExpression(buttonWoodenExpr),
                            StaticJavaParser.parseExpression(builderExpr),
                        )
                    )
                } else if (pressurePlateSensExpr != null) {
                    superStmt.setArguments(
                        NodeList.nodeList(
                            StaticJavaParser.parseExpression(pressurePlateSensExpr),
                            StaticJavaParser.parseExpression(builderExpr),
                        )
                    )
                } else if (chestTypeExpr != null) {
                    superStmt.setArguments(
                        NodeList.nodeList(
                            StaticJavaParser.parseExpression(builderExpr),
                            StaticJavaParser.parseExpression("() -> net.minecraft.tileentity.TileEntityType.CHEST"),
                        )
                    )
                    if (enumCompatPkg != null) {
                        body.statements.add(
                            1,
                            StaticJavaParser.parseStatement("$enumCompatPkg.ModporterLegacyBlockEnums.registerChestType(this, $chestTypeExpr);")
                        )
                    }
                } else {
                    superStmt.setArguments(NodeList.nodeList(StaticJavaParser.parseExpression<Expression>(builderExpr)))
                }
                toRemove.forEach { it.remove() }
                if (!cls.isFinal && ctor.parameters.firstOrNull()?.typeAsString?.substringAfterLast('.') == "Material") {
                    val matParamName = ctor.getParameter(0).nameAsString
                    val remStmts = body.statements.drop(1).map { it.clone() }
                    val matUsedInRest = remStmts.any { st -> st.findAll(NameExpr::class.java).any { it.nameAsString == matParamName } }
                    if (!matUsedInRest) {
                        rewrittenPropCtors += Triple(ctor, matParamName, remStmts)
                    }
                }
                changed = true
            }

            // Strip any remaining legacy Block setter calls & useNeighborBrightness assignments anywhere in constructors
            val obsoleteCtorCalls = setOf(
                "setHarvestLevel", "setSoundType", "setLightOpacity", "setTickRandomly",
                "setHardness", "setResistance", "setLightLevel", "setBlockUnbreakable",
                "setCreativeTab", "setUnlocalizedName", "setTranslationKey", "disableStats",
            )
            for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                val ex = stmt.expression
                val dropStmt = when (ex) {
                    is MethodCallExpr -> ex.nameAsString in obsoleteCtorCalls &&
                        ex.scope.map { it is ThisExpr }.orElse(true)
                    is AssignExpr -> ex.target.toString().substringAfterLast('.') == "useNeighborBrightness"
                    else -> false
                }
                if (dropStmt) {
                    if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove()
                    else stmt.replace(BlockStmt())
                    changed = true
                }
            }
        }
        for ((origCtor, _, remStmts) in rewrittenPropCtors) {
            if (cls.constructors.none { "AbstractBlock.Properties" in it.parameters.firstOrNull()?.typeAsString.orEmpty() && it.parameters.size == origCtor.parameters.size }) {
                val overload = cls.addConstructor(origCtor.modifiers.firstOrNull()?.keyword ?: Modifier.Keyword.PUBLIC)
                overload.addParameter("net.minecraft.block.AbstractBlock.Properties", "modporterProps")
                origCtor.parameters.drop(1).forEach { overload.addParameter(it.clone()) }
                val overloadSuper = when {
                    isPressurePlateSub -> "super(net.minecraft.block.PressurePlateBlock.Sensitivity.EVERYTHING, modporterProps);"
                    isChestSub -> "super(modporterProps, () -> net.minecraft.tileentity.TileEntityType.CHEST);"
                    else -> "super(modporterProps);"
                }
                overload.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt(overloadSuper))
                remStmts.forEach { overload.body.addStatement(it) }
                changed = true
            }
        }

        if (isTntSub) {
            for (ne in cls.findAll(NameExpr::class.java).toList()) {
                if (ne.findCompilationUnit().isEmpty) continue
                val p = ne.parentNode.orElse(null)
                if (p is FieldAccessExpr && p.name === ne) continue
                if (p is MethodCallExpr && p.name === ne) continue
                if (ne.nameAsString == "EXPLODE" && cls.fields.none { f -> f.variables.any { it.nameAsString == "EXPLODE" } }) {
                    ne.setName("UNSTABLE")
                    changed = true
                }
            }
            for (method in cls.methods) {
                if (method.nameAsString == "explode" && method.parameters.size == 4) {
                    val pWorld = method.getParameter(0).nameAsString
                    val pPos = method.getParameter(1).nameAsString
                    val pState = method.getParameter(2).nameAsString
                    val pIgniter = method.getParameter(3).nameAsString
                    method.setName("catchFire")
                    method.parameters.clear()
                    method.addParameter("net.minecraft.block.BlockState", pState)
                    method.addParameter("net.minecraft.world.World", pWorld)
                    method.addParameter("net.minecraft.util.math.BlockPos", pPos)
                    method.addParameter("net.minecraft.util.Direction", "face")
                    method.addParameter("net.minecraft.entity.LivingEntity", pIgniter)
                    changed = true
                }
            }
        }

        // Remove removed `this.hasTileEntity = ...` field writes and rewrite `hasTileEntity` reads inside Block subclasses
        for (assign in cls.findAll(AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            val t = assign.target.toString().removePrefix("this.")
            if (t == "hasTileEntity") {
                val stmt = assign.findAncestor(com.github.javaparser.ast.stmt.ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === assign) {
                    stmt.remove()
                    changed = true
                }
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "hasTileEntity") continue
            val parent = fa.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === fa) continue
            if (fa.scope !is ThisExpr) continue
            val m = fa.findAncestor(MethodDeclaration::class.java).orElse(null)
            val stateParam = m?.parameters?.firstOrNull { it.typeAsString.substringAfterLast('.') in setOf("IBlockState", "BlockState") }?.nameAsString
            val repl = if (stateParam != null) "hasTileEntity($stateParam)" else "hasTileEntity(getDefaultState())"
            fa.replace(StaticJavaParser.parseExpression(repl))
            changed = true
        }
        for (ne in cls.findAll(NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty || ne.nameAsString != "hasTileEntity") continue
            val p = ne.parentNode.orElse(null)
            if (p is MethodCallExpr && p.name === ne) continue
            val m = ne.findAncestor(MethodDeclaration::class.java).orElse(null)
            val stateParam = m?.parameters?.firstOrNull { it.typeAsString.substringAfterLast('.') in setOf("IBlockState", "BlockState") }?.nameAsString
            val repl = if (stateParam != null) "hasTileEntity($stateParam)" else "hasTileEntity(getDefaultState())"
            ne.replace(StaticJavaParser.parseExpression(repl))
            changed = true
        }

        // Convert block methods
        val removedOverrideBlockMethods = setOf(
            "getStateFromMeta", "getMetaFromState", "rotateBlock", "getValidRotations",
            "damageDropped", "quantityDropped", "quantityDroppedWithBonus", "getItemDropped",
            "getExpDrop", "canSilkHarvest", "setSoundType", "isSideSolid", "canRenderInLayer",
            "blocksLight", "getSelectedBoundingBox", "getCollisionBoundingBox",
            "addCollisionBoxToList", "collisionRayTrace", "isFullBlock", "getDrops", "getActualState",
            "canPlaceBlockOnSide", "canPlaceBlockAt", "getExtendedState", "getBlockLayer", "getRenderLayer", "getRenderType", "recolorBlock",
            "isPassable", "getLightOpacity", "getPackedLightmapCoords", "getBlockHardness",
            "doesSideBlockRendering", "canSustainLeaves", "getEnchantPowerBonus", "getExplosionResistance",
            "getFlammability", "getFireSpreadSpeed", "isFlammable", "isBurning", "isFireSource",
            "isFertile", "dropBlockAsItemWithChance", "getLightValue", "isBlockNormalCube",
            "getItemBurnTime", "tickRate", "isReplaceable", "shouldSideBeRendered",
            "getMapColor", "getMaterialColor", "getBlockFaceShape", "getMaterial",
            "requiresUpdates", "grow",
            "getTranslationKey", "getUnlocalizedName", "getVariantProperty", "getTypeForItem",
            "canSustainBush", "playClickSound", "playReleaseSound", "onSheared",
            "canPlaceTorchOnTop", "isTopSolid", "isBeaconBase", "getWoodType",
            "causesSuffocation", "isCollidable", "isTranslucent", "canCollideCheck",
            "isNormalCube", "canCreatureSpawn", "isEntityInsideMaterial",
            "beginLeavesDecay", "createBlockState", "checkAndDropBlock", "canBlockStay", "canHarvestBlock",
            "canBeConnectedTo", "isWood", "hasCustomBreakingProgress", "canAttachTo", "generateTree",
            "getSilkTouchDrop", "getAiPathNodeType", "onEndFalling",
        )
        val hasOwnHalfField = cls.fields.any { f -> f.variables.any { it.nameAsString == "HALF" } }
        val hasOwnLogAxisField = cls.fields.any { f -> f.variables.any { it.nameAsString == "LOG_AXIS" } }
        for (ne in cls.findAll(NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty) continue
            val p = ne.parentNode.orElse(null)
            if (p is MethodCallExpr && p.name === ne) continue
            when (ne.nameAsString) {
                "FULL_BLOCK_AABB" -> {
                    ne.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.AxisAlignedBB(0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D)"))
                    changed = true
                }
                "NULL_AABB" -> {
                    ne.replace(StaticJavaParser.parseExpression("((net.minecraft.util.math.AxisAlignedBB) null)"))
                    changed = true
                }
                "blockSoundType" -> {
                    ne.setName("soundType")
                    changed = true
                }
                "blockState" -> {
                    val shadowed = ne.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { m ->
                        m.parameters.any { it.nameAsString == "blockState" } ||
                            m.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == "blockState" }
                    } == true
                    if (!shadowed) {
                        ne.setName("stateContainer")
                        changed = true
                    }
                }
                "FACING" -> if (isHorizontalSub && cls.fields.none { f -> f.variables.any { it.nameAsString == "FACING" } }) {
                    ne.setName("HORIZONTAL_FACING")
                    changed = true
                }
                "DECAYABLE", "CHECK_DECAY" -> if (isLeavesSub && cls.fields.none { f -> f.variables.any { it.nameAsString == ne.nameAsString } }) {
                    ne.replace(StaticJavaParser.parseExpression("net.minecraft.block.LeavesBlock.PERSISTENT"))
                    changed = true
                }
                "LOG_AXIS" -> if (isRotatedPillarSub && !hasOwnLogAxisField) {
                    ne.replace(StaticJavaParser.parseExpression("net.minecraft.block.RotatedPillarBlock.AXIS"))
                    changed = true
                }
                "HALF" -> if (isSlabSub && !hasOwnHalfField) {
                    ne.replace(StaticJavaParser.parseExpression("net.minecraft.block.SlabBlock.TYPE"))
                    changed = true
                }
                "blockHardness" -> {
                    val neParent = ne.parentNode.orElse(null)
                    val encCallable = ne.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                    val shadowed = encCallable?.parameters?.any { it.nameAsString == "blockHardness" } == true ||
                        encCallable?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.any { it.nameAsString == "blockHardness" } == true
                    if (!(neParent is AssignExpr && neParent.target === ne) && !(neParent is FieldAccessExpr && neParent.name === ne) &&
                        cls.fields.none { f -> f.variables.any { it.nameAsString == "blockHardness" } } && !shadowed
                    ) {
                        ne.replace(StaticJavaParser.parseExpression("1.0F"))
                        changed = true
                    }
                }
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            val parent = fa.parentNode.orElse(null)
            if (fa.nameAsString in setOf("DECAYABLE", "CHECK_DECAY") && isLeavesSub && fa.scope.toString().substringAfterLast('.') in setOf("this", "super", "BlockLeaves", "LeavesBlock")) {
                fa.replace(StaticJavaParser.parseExpression("net.minecraft.block.LeavesBlock.PERSISTENT"))
                changed = true
                continue
            }
            if (fa.nameAsString == "LOG_AXIS" && isRotatedPillarSub && !hasOwnLogAxisField && fa.scope.toString().substringAfterLast('.') in setOf("this", "super", "BlockLog", "BlockRotatedPillar", "RotatedPillarBlock")) {
                fa.replace(StaticJavaParser.parseExpression("net.minecraft.block.RotatedPillarBlock.AXIS"))
                changed = true
                continue
            }
            if (fa.nameAsString in setOf("X", "Y", "Z", "NONE") &&
                (fa.scope.toString().substringAfterLast('.') in setOf("EnumAxis", "BlockLogEnumAxis") || ".EnumAxis" in fa.scope.toString() || ".BlockLogEnumAxis" in fa.scope.toString())
            ) {
                val mappedAxis = if (fa.nameAsString == "NONE") "Y" else fa.nameAsString
                fa.replace(StaticJavaParser.parseExpression("net.minecraft.util.Direction.Axis.$mappedAxis"))
                changed = true
                continue
            }
            if (fa.nameAsString in setOf("BOTTOM", "TOP") &&
                (fa.scope.toString().substringAfterLast('.') in setOf("EnumBlockHalf", "SlabType"))
            ) {
                fa.replace(StaticJavaParser.parseExpression("net.minecraft.state.properties.SlabType.${fa.nameAsString}"))
                changed = true
                continue
            }
            if (fa.nameAsString == "HALF" && isSlabSub && !hasOwnHalfField && fa.scope.toString().substringAfterLast('.') in setOf("this", "super", "BlockSlab", "SlabBlock")) {
                fa.replace(StaticJavaParser.parseExpression("net.minecraft.block.SlabBlock.TYPE"))
                changed = true
                continue
            }
            if (fa.nameAsString == "blockSoundType" && (fa.scope is ThisExpr || fa.scope.toString() == "super")) {
                fa.setName("soundType")
                changed = true
                continue
            }
            if (fa.nameAsString == "blockState" && (fa.scope is ThisExpr || fa.scope.toString() == "super")) {
                fa.setName("stateContainer")
                changed = true
                continue
            }
            if (isHorizontalSub && fa.nameAsString == "FACING" && fa.scope is ThisExpr && cls.fields.none { f -> f.variables.any { it.nameAsString == "FACING" } }) {
                fa.setName("HORIZONTAL_FACING")
                changed = true
                continue
            }
            if (fa.nameAsString in setOf("HEAD", "FOOT") && (fa.scope.toString() == "EnumPartType" || fa.scope.toString().endsWith(".EnumPartType"))) {
                fa.replace(StaticJavaParser.parseExpression("net.minecraft.state.properties.BedPart.${fa.nameAsString}"))
                changed = true
                continue
            }
            if (parent is AssignExpr && parent.target === fa) continue
            if (fa.scope is ThisExpr && fa.nameAsString in setOf("lightOpacity", "lightValue", "blockHardness")) {
                val rep = if (fa.nameAsString == "blockHardness") "1.0F" else "0"
                fa.replace(StaticJavaParser.parseExpression(rep))
                changed = true
            }
        }
        for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
            val assign = stmt.expression as? AssignExpr ?: continue
            val tName = assign.target.toString().removePrefix("this.")
            if (tName in setOf("fullBlock", "useNeighborBrightness")) {
                if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove()
                else stmt.replace(BlockStmt())
                changed = true
            }
        }
        // Lighting workers must not request neighboring chunks through a shape
        // calculation when the legacy block explicitly has no solid volume.
        val transparent = listOf("isOpaqueCube", "isFullCube").all { name ->
            cls.methods.singleOrNull { it.nameAsString == name && it.parameters.size == 1 && !it.isStatic }
                ?.body?.orElse(null)?.statements?.singleOrNull()?.toString() == "return false;"
        }
        val neighborShape = cls.methods.any { m ->
            m.nameAsString in setOf("getBoundingBox", "getShape") && m.parameters.size >= 3 &&
                m.findAll(MethodCallExpr::class.java).any { call ->
                    call.nameAsString == "getBlockState" && call.scope.orElse(null)?.toString() == m.getParameter(1).nameAsString &&
                        call.arguments.singleOrNull()?.let { it.isMethodCallExpr && it.asMethodCallExpr().nameAsString == "offset" } == true
                }
        }
        if (transparent && neighborShape && cls.methods.none { it.nameAsString in setOf("propagatesSkylightDown", "getLightOpacity", "getOpacity") } &&
            cls.methods.any { m -> m.nameAsString == "getCollisionBoundingBox" && m.parameters.size == 3 &&
                m.body.orElse(null)?.statements?.singleOrNull()?.toString() in setOf("return NULL_AABB;", "return null;",
                    "return ((net.minecraft.util.math.AxisAlignedBB) null);") }) {
            cls.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override public boolean propagatesSkylightDown(net.minecraft.block.BlockState state,
                        net.minecraft.world.IBlockReader reader, net.minecraft.util.math.BlockPos pos) {
                    return state.getFluidState().isEmpty();
                }
            """.trimIndent()))
            changed = true
        }
        val pendingMethods = mutableListOf<MethodDeclaration>()
        for (method in cls.methods.toList()) {
            val isIGrowableGrow = method.nameAsString == "grow" &&
                method.parameters.size == 4 &&
                method.getParameter(0).typeAsString.substringAfterLast('.') in setOf("World", "ServerWorld") &&
                method.getParameter(1).typeAsString.substringAfterLast('.') == "Random" &&
                method.getParameter(2).typeAsString.substringAfterLast('.') == "BlockPos" &&
                method.getParameter(3).typeAsString.substringAfterLast('.') in setOf("IBlockState", "BlockState")
            if (method.nameAsString in removedOverrideBlockMethods && !isIGrowableGrow) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            }
            if (method.nameAsString in setOf("canRenderInLayer", "getBlockLayer", "getRenderLayer")) {
                if (method.annotations.none { it.nameAsString in setOf("OnlyIn", "SideOnly") || it.nameAsString.endsWith(".OnlyIn") || it.nameAsString.endsWith(".SideOnly") }) {
                    method.addAnnotation(StaticJavaParser.parseAnnotation("@net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)"))
                    changed = true
                }
            }
            if (method.nameAsString == "getSlipperiness" && method.parameters.size == 4 &&
                method.getParameter(1).typeAsString.substringAfterLast('.') in setOf("IBlockReader", "IBlockAccess")
            ) {
                method.getParameter(1).setType("net.minecraft.world.IWorldReader")
                changed = true
            }
            if (method.nameAsString == "shouldSideBeRendered" && !method.isStatic && method.parameters.size == 4) {
                method.setName("legacyShouldSideBeRendered")
                changed = true
            } else if (method.nameAsString == "getMapColor" && method.parameters.size == 3) {
                method.setName("getMaterialColor")
                method.annotations.removeIf { it.nameAsString == "Override" }
                changed = true
            } else if (method.nameAsString == "getSubBlocks" && method.parameters.size == 2) {
                method.setName("fillItemGroup")
                changed = true
            } else if (method.nameAsString == "isShearable" && method.parameters.size == 3 &&
                method.getParameter(1).typeAsString.substringAfterLast('.') in setOf("IBlockAccess", "IBlockReader")
            ) {
                method.getParameter(1).setType("net.minecraft.world.World")
                changed = true
            } else if (method.nameAsString == "onSheared" && method.parameters.size == 4) {
                method.parameters.add(0, com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("net.minecraft.entity.player.PlayerEntity"), "modporterPlayer").apply {
                    addMarkerAnnotation("javax.annotation.Nullable")
                })
                if (method.getParameter(2).typeAsString.substringAfterLast('.') in setOf("IBlockAccess", "IBlockReader")) {
                    method.getParameter(2).setType("net.minecraft.world.World")
                }
                changed = true
            } else if (method.nameAsString == "canGrow" && method.parameters.size == 4 &&
                method.getParameter(0).typeAsString.substringAfterLast('.') == "World"
            ) {
                method.getParameter(0).setType("net.minecraft.world.IBlockReader")
                changed = true
            } else if (method.nameAsString == "getLootTable" && method.parameters.isEmpty()) {
                val ownLootField = cls.fields.firstOrNull { f -> f.variables.any { it.nameAsString == "lootTable" } }
                val singleRet = method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt
                val retStr = singleRet?.expression?.orElse(null)?.toString()?.trim()
                if (ownLootField != null && retStr in setOf("this.lootTable", "lootTable")) {
                    if (ownLootField.variables.size == 1) {
                        ownLootField.remove()
                    } else {
                        ownLootField.variables.removeIf { it.nameAsString == "lootTable" }
                    }
                    method.remove()
                    changed = true
                    continue
                }
            } else if (method.nameAsString in setOf("onEntityCollidedWithBlock", "onEntityCollision") && method.parameters.size == 4 &&
                method.getParameter(0).typeAsString.substringAfterLast('.') == "World"
            ) {
                val pW = method.getParameter(0).nameAsString
                val pPos = method.getParameter(1).nameAsString
                val pSt = method.getParameter(2).nameAsString
                val pEnt = method.getParameter(3).nameAsString
                method.setName("onEntityCollision")
                method.parameters.clear()
                method.addParameter("net.minecraft.block.BlockState", pSt)
                method.addParameter("net.minecraft.world.World", pW)
                method.addParameter("net.minecraft.util.math.BlockPos", pPos)
                method.addParameter("net.minecraft.entity.Entity", pEnt)
                method.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString in setOf("onEntityCollidedWithBlock", "onEntityCollision") && it.arguments.size == 4 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                    .forEach { c ->
                        c.setName("onEntityCollision")
                        c.setArguments(NodeList(c.getArgument(2).clone(), c.getArgument(0).clone(), c.getArgument(1).clone(), c.getArgument(3).clone()))
                    }
                changed = true
            } else if (method.nameAsString in setOf("updateTick", "randomTick") && method.parameters.size == 4 &&
                method.getParameter(0).typeAsString.substringAfterLast('.') !in setOf("IBlockState", "BlockState")
            ) {
                val isUpdate = method.nameAsString == "updateTick"
                val pW = method.getParameter(0).nameAsString
                val pPos = method.getParameter(1).nameAsString
                val pSt = method.getParameter(2).nameAsString
                val pRand = method.getParameter(3).nameAsString
                if (isUpdate) method.setName("tick")
                method.parameters.clear()
                method.addParameter("net.minecraft.block.BlockState", pSt)
                method.addParameter("net.minecraft.world.server.ServerWorld", pW)
                method.addParameter("net.minecraft.util.math.BlockPos", pPos)
                method.addParameter("java.util.Random", pRand)
                method.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString in setOf("updateTick", "randomTick", "tick") && it.arguments.size == 4 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                    .forEach { c ->
                        if (c.nameAsString == "updateTick") c.setName("tick")
                        c.setArguments(NodeList(c.getArgument(2).clone(), c.getArgument(0).clone(), c.getArgument(1).clone(), c.getArgument(3).clone()))
                    }
                changed = true
            } else if (method.nameAsString == "getLightValue" && method.parameters.size == 3 &&
                method.getParameter(0).typeAsString.substringAfterLast('.') in setOf("BlockState", "IBlockState") &&
                method.getParameter(1).typeAsString.substringAfterLast('.') in setOf("IBlockReader", "IBlockAccess") &&
                method.getParameter(2).typeAsString.substringAfterLast('.') == "BlockPos" &&
                method.typeAsString == "int" && !method.isStatic &&
                method.parameters.none { it.nameAsString == "lightValue" } &&
                cls.fields.none { f -> f.variables.any { it.nameAsString == "lightValue" } } &&
                cls.extendedTypes.any { resolveTypeFqn(cu, it) == "net.minecraft.block.Block" } &&
                method.body.orElse(null)?.statements?.singleOrNull()?.toString() == "return lightValue;"
            ) {
                val state = method.getParameter(0).nameAsString
                method.setBody(StaticJavaParser.parseBlock("{ return $state.getLightValue(); }"))
                changed = true
            } else if (method.nameAsString in setOf("onPlayerDestroy", "onBlockDestroyedByPlayer") &&
                method.parameters.size == 3 && method.typeAsString == "void" && !method.isStatic &&
                method.getParameter(0).typeAsString.substringAfterLast('.') == "World" &&
                method.getParameter(1).typeAsString.substringAfterLast('.') == "BlockPos" &&
                method.getParameter(2).typeAsString.substringAfterLast('.') in setOf("IBlockState", "BlockState") &&
                (method.nameAsString == "onPlayerDestroy" || method.annotations.any { it.nameAsString == "Override" })
            ) {
                val legacyName = method.nameAsString == "onBlockDestroyedByPlayer"
                if (legacyName) method.setName("onPlayerDestroy")
                val pParam = method.getParameter(0)
                val pW = pParam.nameAsString
                val pPos = method.getParameter(1).nameAsString
                val pSt = method.getParameter(2).nameAsString
                method.getParameter(2).setType("net.minecraft.block.BlockState")
                val needsWorldCast = legacyName || passesParamToWorldCallback(method, pW, cls)
                pParam.setType("net.minecraft.world.IWorld")
                if (needsWorldCast) {
                    pParam.setName("modporterWorld")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onPlayerDestroy" && it.arguments.size == 3 && it.scope.map { s -> s.toString() == "super" }.orElse(false) && it.getArgument(0).toString() == pW }
                        .forEach { it.setArgument(0, NameExpr("modporterWorld")) }
                    method.body.ifPresent { b ->
                        b.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.world.World $pW = (net.minecraft.world.World) modporterWorld;"))
                        b.statements.add(0, StaticJavaParser.parseStatement("if (!(modporterWorld instanceof net.minecraft.world.World)) { super.onPlayerDestroy(modporterWorld, $pPos, $pSt); return; }"))
                    }
                }
                changed = true
            } else if (method.nameAsString == "getItem" && method.parameters.size == 3 &&
                method.getParameter(0).typeAsString.substringAfterLast('.') == "World"
            ) {
                val pParam = method.getParameter(0)
                val pW = pParam.nameAsString
                val pPos = method.getParameter(1).nameAsString
                val pSt = method.getParameter(2).nameAsString
                method.getParameter(2).setType("net.minecraft.block.BlockState")
                val needsWorldCast = passesParamToWorldCallback(method, pW, cls)
                pParam.setType("net.minecraft.world.IBlockReader")
                if (needsWorldCast) {
                    pParam.setName("modporterReader")
                    method.body.ifPresent { b ->
                        b.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.world.World $pW = (net.minecraft.world.World) modporterReader;"))
                        b.statements.add(0, StaticJavaParser.parseStatement("if (!(modporterReader instanceof net.minecraft.world.World)) return super.getItem(modporterReader, $pPos, $pSt);"))
                    }
                }
                changed = true
            } else if (method.nameAsString == "withRotation" && method.parameters.size == 2) {
                method.setName("rotate")
                changed = true
            } else if (method.nameAsString == "withMirror" && method.parameters.size == 2) {
                method.setName("mirror")
                changed = true
            } else if (method.nameAsString == "getPlayerRelativeBlockHardness" && method.parameters.size == 4 &&
                method.getParameter(2).typeAsString.substringAfterLast('.') == "World"
            ) {
                val pParam = method.getParameter(2)
                val pW = pParam.nameAsString
                val needsWorldCast = passesParamToWorldCallback(method, pW, cls)
                pParam.setType("net.minecraft.world.IBlockReader")
                if (needsWorldCast) {
                    pParam.setName("modporterReader")
                    val st = method.getParameter(0).nameAsString
                    val pl = method.getParameter(1).nameAsString
                    val pos = method.getParameter(3).nameAsString
                    method.body.ifPresent { b ->
                        b.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.world.World $pW = (net.minecraft.world.World) modporterReader;"))
                        b.statements.add(0, StaticJavaParser.parseStatement("if (!(modporterReader instanceof net.minecraft.world.World)) return super.getPlayerRelativeBlockHardness($st, $pl, modporterReader, $pos);"))
                    }
                }
                changed = true
            } else if (method.nameAsString == "isLadder" && method.parameters.size == 4 &&
                method.getParameter(1).typeAsString.substringAfterLast('.') in setOf("IBlockAccess", "IBlockReader")
            ) {
                method.getParameter(1).setType("net.minecraft.world.IWorldReader")
                changed = true
            } else if (method.nameAsString == "removedByPlayer" && method.parameters.size == 5) {
                method.addParameter("net.minecraft.fluid.FluidState", "fluid")
                changed = true
            } else if (method.nameAsString == "onBlockDestroyedByExplosion" && method.parameters.size == 3) {
                method.setName("onExplosionDestroy")
                changed = true
            } else if (method.nameAsString == "onLanded" && method.parameters.size == 2 &&
                method.getParameter(0).typeAsString.substringAfterLast('.') == "World"
            ) {
                val pParam = method.getParameter(0)
                val pW = pParam.nameAsString
                val needsWorldCast = passesParamToWorldCallback(method, pW, cls)
                pParam.setType("net.minecraft.world.IBlockReader")
                if (needsWorldCast) {
                    pParam.setName("modporterReader")
                    val ent = method.getParameter(1).nameAsString
                    method.body.ifPresent { b ->
                        b.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.world.World $pW = (net.minecraft.world.World) modporterReader;"))
                        b.statements.add(0, StaticJavaParser.parseStatement("if (!(modporterReader instanceof net.minecraft.world.World)) { super.onLanded(modporterReader, $ent); return; }"))
                    }
                }
                changed = true
            } else if (method.nameAsString == "getSoundType" && method.parameters.size == 4 &&
                method.getParameter(1).typeAsString.substringAfterLast('.') == "World"
            ) {
                val pParam = method.getParameter(1)
                val pW = pParam.nameAsString
                val needsWorldCast = passesParamToWorldCallback(method, pW, cls)
                pParam.setType("net.minecraft.world.IWorldReader")
                if (needsWorldCast) {
                    pParam.setName("modporterReader")
                    val st = method.getParameter(0).nameAsString
                    val pos = method.getParameter(2).nameAsString
                    val ent = method.getParameter(3).nameAsString
                    method.body.ifPresent { b ->
                        b.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.world.World $pW = (net.minecraft.world.World) modporterReader;"))
                        b.statements.add(0, StaticJavaParser.parseStatement("if (!(modporterReader instanceof net.minecraft.world.World)) return super.getSoundType($st, modporterReader, $pos, $ent);"))
                    }
                }
                changed = true
            }
            if (method.annotations.none { it.nameAsString == "Override" } || method.nameAsString != "setSoundType") {
                if (cls.methods.none { it.nameAsString == "getBoundingBox" && it.parameters.size == 3 }) {
                    for (c in method.findAll(MethodCallExpr::class.java).toList()) {
                        if (c.nameAsString == "getBoundingBox" && c.arguments.size == 3 &&
                            c.scope.map { it is ThisExpr }.orElse(true)
                        ) {
                            c.replace(
                                StaticJavaParser.parseExpression(
                                    "this.getShape(${c.getArgument(0)}, ${c.getArgument(1)}, ${c.getArgument(2)}, net.minecraft.util.math.shapes.ISelectionContext.dummy()).getBoundingBox()"
                                )
                            )
                            changed = true
                        }
                    }
                }
                for (stmt in method.findAll(ExpressionStmt::class.java).toList()) {
                    val c = stmt.expression as? MethodCallExpr ?: continue
                    if (c.nameAsString == "setSoundType" && c.arguments.size == 1 && !c.scope.isPresent) {
                        stmt.remove()
                        changed = true
                    }
                }
            }
            when (method.nameAsString) {
                "createBlockState" -> {
                    method.setName("fillStateContainer")
                    method.setType("void")
                    method.parameters.clear()
                    method.addParameter(
                        StaticJavaParser.parseType("net.minecraft.state.StateContainer.Builder<net.minecraft.block.Block, net.minecraft.block.BlockState>"),
                        "builder",
                    )
                    val arrayFieldNames = cls.fields
                        .filter { f -> f.elementType.isArrayType || f.variables.any { v -> v.type.isArrayType } }
                        .flatMap { it.variables }
                        .mapTo(HashSet()) { it.nameAsString }
                    fun replaceWithBuilderAdds(ret: ReturnStmt, props: List<Expression>, includeSuperFill: Boolean = false) {
                        val flatProps = props.flatMap { p ->
                            if (p is com.github.javaparser.ast.expr.ArrayCreationExpr) {
                                p.initializer.orElse(null)?.values?.map { it.clone() } ?: emptyList()
                            } else {
                                listOf(p)
                            }
                        }
                        if (flatProps.isEmpty() && !includeSuperFill) {
                            if (ret.parentNode.orElse(null) is BlockStmt) ret.remove() else ret.replace(BlockStmt())
                            return
                        }
                        val arrProps = flatProps.filter {
                            val t = runCatching { it.calculateResolvedType().describe() }.getOrNull().orEmpty()
                            it.toString().trim() in arrayFieldNames || t.endsWith("[]")
                        }
                        val scalarProps = flatProps.filterNot { it in arrProps }
                        val stmts = mutableListOf<String>()
                        if (includeSuperFill) stmts += "super.fillStateContainer(builder);"
                        arrProps.forEach { stmts += "builder.add($it);" }
                        if (scalarProps.isNotEmpty()) stmts += "builder.add(${scalarProps.joinToString(", ")});"
                        val block = StaticJavaParser.parseBlock("{ ${stmts.joinToString(" ")} }")
                        if (stmts.size == 1 && ret.parentNode.orElse(null) is BlockStmt) {
                            ret.replace(StaticJavaParser.parseStatement(stmts.first()))
                        } else if (ret.parentNode.orElse(null) is BlockStmt) {
                            val blk = ret.parentNode.get() as BlockStmt
                            val idx = blk.statements.indexOf(ret)
                            blk.statements.removeAt(idx)
                            block.statements.forEachIndexed { offset, st -> blk.statements.add(idx + offset, st) }
                        } else {
                            ret.replace(block)
                        }
                    }
                    for (ret in method.findAll(ReturnStmt::class.java).toList()) {
                        val retExpr = ret.expression.orElse(null) ?: continue
                        if (retExpr is ObjectCreationExpr) {
                            if (retExpr.type.nameAsString.endsWith("ExtendedBlockState") && retExpr.arguments.size >= 2) {
                                val listedArg = retExpr.getArgument(1)
                                val elems = (listedArg as? com.github.javaparser.ast.expr.ArrayCreationExpr)
                                    ?.initializer?.orElse(null)?.values?.map { it.clone() }
                                when {
                                    elems != null -> replaceWithBuilderAdds(ret, elems)
                                    else -> replaceWithBuilderAdds(ret, listOf(listedArg))
                                }
                            } else {
                                replaceWithBuilderAdds(ret, retExpr.arguments.drop(1))
                            }
                        } else if (retExpr is MethodCallExpr && retExpr.nameAsString == "build" && retExpr.arguments.isEmpty()) {
                            val collectedProps = mutableListOf<Expression>()
                            var curExpr: Expression? = retExpr.scope.orElse(null)
                            var isStateBuilder = false
                            while (curExpr is MethodCallExpr) {
                                if (curExpr.nameAsString == "add") {
                                    val filtered = curExpr.arguments.filter { "OBJProperty" !in it.toString() && "Unlisted" !in it.toString() }
                                    collectedProps.addAll(0, filtered.map { it.clone() })
                                }
                                curExpr = curExpr.scope.orElse(null)
                            }
                            if (curExpr is ObjectCreationExpr && curExpr.type.nameAsString in setOf("Builder", "StateContainer.Builder", "BlockStateContainer.Builder")) {
                                isStateBuilder = true
                            } else if ("StateContainer.Builder" in retExpr.toString() || "BlockStateContainer.Builder" in retExpr.toString()) {
                                isStateBuilder = true
                            }
                            if (isStateBuilder) {
                                replaceWithBuilderAdds(ret, collectedProps)
                            }
                        } else if (retExpr is MethodCallExpr && (retExpr.arguments.any { arg ->
                                val inner = (arg as? com.github.javaparser.ast.expr.CastExpr)?.expression ?: arg
                                inner is MethodCallExpr && inner.nameAsString == "createBlockState" &&
                                    inner.scope.map { s -> s.toString() == "super" }.orElse(false)
                            } || retExpr.findFirst(ObjectCreationExpr::class.java).map { oce ->
                                oce.type.nameAsString.endsWith("ExtendedBlockState") ||
                                    oce.type.nameAsString in setOf("BlockStateContainer", "StateContainer")
                            }.orElse(false))) {
                            val nestedOce = retExpr.findFirst(ObjectCreationExpr::class.java).orElse(null)
                            if (nestedOce != null && nestedOce.arguments.size >= 2) {
                                val listedArg = nestedOce.getArgument(1)
                                val elems = (listedArg as? com.github.javaparser.ast.expr.ArrayCreationExpr)
                                    ?.initializer?.orElse(null)?.values?.map { it.clone() }
                                replaceWithBuilderAdds(ret, elems ?: listOf(listedArg))
                            } else {
                                val propArgs = retExpr.arguments.drop(1).filter { a ->
                                    val s = a.toString()
                                    "Unlisted" !in s && "unlisted" !in s.lowercase()
                                }
                                replaceWithBuilderAdds(ret, propArgs, includeSuperFill = true)
                            }
                        }
                    }
                    changed = true
                }
                "onBlockActivated" -> {
                    if (method.parameters.size == 9) {
                        val pWorld = method.getParameter(0).nameAsString
                        val pPos = method.getParameter(1).nameAsString
                        val pState = method.getParameter(2).nameAsString
                        val pPlayer = method.getParameter(3).nameAsString
                        val pHand = method.getParameter(4).nameAsString
                        val pSide = method.getParameter(5).nameAsString
                        val pHx = method.getParameter(6).nameAsString
                        val pHy = method.getParameter(7).nameAsString
                        val pHz = method.getParameter(8).nameAsString
                        val pHit = "hit"
                        method.setType("net.minecraft.util.ActionResultType")
                        method.parameters.clear()
                        method.addParameter("net.minecraft.block.BlockState", pState)
                        method.addParameter("net.minecraft.world.World", pWorld)
                        method.addParameter("net.minecraft.util.math.BlockPos", pPos)
                        method.addParameter("net.minecraft.entity.player.PlayerEntity", pPlayer)
                        method.addParameter("net.minecraft.util.Hand", pHand)
                        method.addParameter("net.minecraft.util.math.BlockRayTraceResult", pHit)
                        method.body.ifPresent { body ->
                            val names = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                            val inserts = mutableListOf<String>()
                            if (pSide in names) inserts += "final net.minecraft.util.Direction $pSide = $pHit.getFace();"
                            if (pHx in names) inserts += "final float $pHx = (float) ($pHit.getHitVec().x - $pPos.getX());"
                            if (pHy in names) inserts += "final float $pHy = (float) ($pHit.getHitVec().y - $pPos.getY());"
                            if (pHz in names) inserts += "final float $pHz = (float) ($pHit.getHitVec().z - $pPos.getZ());"
                            inserts.reversed().forEach { s -> body.addStatement(0, StaticJavaParser.parseStatement(s)) }
                        }
                        for (ret in method.findAll(ReturnStmt::class.java)) {
                            val expr = ret.expression.orElse(null)?.toString() ?: continue
                            when {
                                expr == "true" -> ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.ActionResultType.SUCCESS"))
                                expr == "false" -> ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.ActionResultType.PASS"))
                                "ActionResultType." !in expr -> ret.setExpression(StaticJavaParser.parseExpression("(($expr) ? net.minecraft.util.ActionResultType.SUCCESS : net.minecraft.util.ActionResultType.PASS)"))
                            }
                        }
                        changed = true
                    }
                }
                "neighborChanged" -> if (method.parameters.size == 5) {
                    method.addParameter("boolean", "isMoving")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "neighborChanged" && it.arguments.size == 5 }
                        .forEach { it.addArgument("isMoving") }
                    changed = true
                }
                "onBlockClicked" -> if (method.parameters.size == 3 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') !in setOf("BlockState", "IBlockState")
                ) {
                    method.parameters.add(0, com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("net.minecraft.block.BlockState"), "modporterState"))
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onBlockClicked" && it.arguments.size == 3 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup -> sup.arguments.add(0, StaticJavaParser.parseExpression("modporterState")) }
                    changed = true
                }
                "onBlockExploded" -> if (method.parameters.size == 3 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') !in setOf("BlockState", "IBlockState")
                ) {
                    method.parameters.add(0, com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("net.minecraft.block.BlockState"), "modporterState"))
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onBlockExploded" && it.arguments.size == 3 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup -> sup.arguments.add(0, StaticJavaParser.parseExpression("modporterState")) }
                    changed = true
                }
                "onBlockAdded" -> if (!method.isStatic && !method.isPrivate &&
                    method.parameters.size == 3 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') == "World"
                ) {
                    val pW = method.getParameter(0).nameAsString
                    val pPos = method.getParameter(1).nameAsString
                    val pState = method.getParameter(2).nameAsString
                    val declaredLocals = method.body.map { body ->
                        body.findAll(VariableDeclarator::class.java).map { it.nameAsString }.toSet()
                    }.orElse(emptySet())
                    val oldStateParam = if ("oldState" in declaredLocals) "modporterOldState" else "oldState"
                    val isMovingParam = if ("isMoving" in declaredLocals) "modporterIsMoving" else "isMoving"
                    method.parameters.clear()
                    method.addParameter("net.minecraft.block.BlockState", pState)
                    method.addParameter("net.minecraft.world.World", pW)
                    method.addParameter("net.minecraft.util.math.BlockPos", pPos)
                    method.addParameter("net.minecraft.block.BlockState", oldStateParam)
                    method.addParameter("boolean", isMovingParam)
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onBlockAdded" && it.arguments.size == 3 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { c ->
                            c.setArguments(NodeList(c.getArgument(2).clone(), c.getArgument(0).clone(), c.getArgument(1).clone(), StaticJavaParser.parseExpression(oldStateParam), StaticJavaParser.parseExpression(isMovingParam)))
                        }
                    if (method.type.isVoidType) {
                        method.body.ifPresent { body ->
                            body.addStatement(
                                0,
                                StaticJavaParser.parseStatement(
                                    "if ($oldStateParam != null && $oldStateParam.getBlock() == $pState.getBlock()) { super.onBlockAdded($pState, $pW, $pPos, $oldStateParam, $isMovingParam); return; }"
                                )
                            )
                        }
                    }
                    changed = true
                }
                "getPickBlock" -> if (method.parameters.size == 5 && method.getParameter(2).typeAsString.substringAfterLast('.') == "World") {
                    method.getParameter(2).setType("net.minecraft.world.IBlockReader")
                    changed = true
                }
                "onNeighborChange" -> if (method.parameters.size == 3) {
                    val pW = method.getParameter(0).nameAsString
                    val pPos = method.getParameter(1).nameAsString
                    val pNeb = method.getParameter(2).nameAsString
                    method.parameters.clear()
                    method.addParameter("net.minecraft.block.BlockState", "state")
                    method.addParameter("net.minecraft.world.IWorldReader", pW)
                    method.addParameter("net.minecraft.util.math.BlockPos", pPos)
                    method.addParameter("net.minecraft.util.math.BlockPos", pNeb)
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onNeighborChange" && it.arguments.size == 3 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup -> sup.arguments.add(0, StaticJavaParser.parseExpression("state")) }
                    changed = true
                }
                "getBoundingBox" -> {
                    if (method.parameters.size == 3) {
                        val pState = method.getParameter(0).nameAsString
                        val pSource = method.getParameter(1).nameAsString
                        val pPos = method.getParameter(2).nameAsString
                        val usesBlockReader = method.body.map { body ->
                            body.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).any { ref ->
                                if (ref.nameAsString != pSource) return@any false
                                val parentCall = ref.parentNode.orElse(null) as? MethodCallExpr
                                val isSuperForward = parentCall != null &&
                                    parentCall.nameAsString in setOf("getBoundingBox", "getShape") &&
                                    parentCall.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                                !isSuperForward
                            }
                        }.orElse(false)
                        method.setName("getShape")
                        method.setType("net.minecraft.util.math.shapes.VoxelShape")
                        method.parameters.clear()
                        method.addParameter("net.minecraft.block.BlockState", pState)
                        method.addParameter("net.minecraft.world.IBlockReader", pSource)
                        method.addParameter("net.minecraft.util.math.BlockPos", pPos)
                        method.addParameter("net.minecraft.util.math.shapes.ISelectionContext", "context")
                        for (ret in method.findAll(ReturnStmt::class.java)) {
                            val expr = ret.expression.orElse(null) ?: continue
                            if (expr is ObjectCreationExpr && expr.type.nameAsString == "AxisAlignedBB" && expr.arguments.size == 6) {
                                val a = expr.arguments
                                ret.setExpression(
                                    StaticJavaParser.parseExpression(
                                        "net.minecraft.util.math.shapes.VoxelShapes.create(${a[0]}, ${a[1]}, ${a[2]}, ${a[3]}, ${a[4]}, ${a[5]})"
                                    )
                                )
                            } else if ("VoxelShapes" !in expr.toString()) {
                                val s = expr.toString().trim()
                                if (s == "((net.minecraft.util.math.AxisAlignedBB) null)" || s == "NULL_AABB" || s == "null") {
                                    ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.math.shapes.VoxelShapes.empty()"))
                                } else {
                                    ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.math.shapes.VoxelShapes.create($expr)"))
                                }
                            }
                        }
                        if (usesBlockReader && cls.methods.none { it.nameAsString == "isVariableOpacity" && it.parameters.isEmpty() }) {
                            cls.addMember(
                                StaticJavaParser.parseBodyDeclaration(
                                    "@Override public boolean isVariableOpacity() { return true; }"
                                )
                            )
                        }
                        changed = true
                    }
                }
                "randomDisplayTick" -> if (method.parameters.size == 4) {
                    method.setName("animateTick")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "randomDisplayTick" && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("animateTick") }
                    changed = true
                }
                "addInformation" -> if (method.parameters.size == 4) {
                    val listName = method.getParameter(2).nameAsString
                    method.getParameter(0).setType("net.minecraft.item.ItemStack")
                    method.getParameter(1).setType("net.minecraft.world.IBlockReader")
                    method.getParameter(2).setType("java.util.List<net.minecraft.util.text.ITextComponent>")
                    method.getParameter(3).setType("net.minecraft.client.util.ITooltipFlag")
                    method.body.ifPresent { body ->
                        for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.nameAsString == "add" && c.arguments.size == 1 && c.scope.map { it.toString() == listName }.orElse(false)) {
                                val arg = c.getArgument(0)
                                val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                                val argStr = arg.toString()
                                val isConcat = arg is com.github.javaparser.ast.expr.BinaryExpr &&
                                    arg.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS
                                if (isConcat || aType == "java.lang.String" || (aType != "net.minecraft.util.text.ITextComponent" && ("TextComponent" !in argStr || ".getString()" in argStr))) {
                                    c.setArgument(0, StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($argStr)"))
                                }
                            } else if (c.nameAsString == "addAll" && c.arguments.size == 1 && c.scope.map { it.toString() == listName }.orElse(false)) {
                                val argStr = c.getArgument(0).toString()
                                if ("ITextComponent" !in argStr && ("StringTextComponent" !in argStr || ".getString()" in argStr)) {
                                    c.setArgument(0, StaticJavaParser.parseExpression("($argStr).stream().map(modporterLine -> new net.minecraft.util.text.StringTextComponent(String.valueOf(modporterLine))).collect(java.util.stream.Collectors.toList())"))
                                }
                            } else if (c.nameAsString != "addInformation" && c.scope.isPresent && compatPkg != null) {
                                val strParamIdxs = projectStringListParamMethods[c.nameAsString to c.arguments.size]
                                if (strParamIdxs != null) {
                                    for (idx in strParamIdxs) {
                                        if (idx < c.arguments.size && c.getArgument(idx).toString() == listName && "asStringTooltipList(" !in c.getArgument(idx).toString()) {
                                            c.setArgument(idx, StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.asStringTooltipList($listName)"))
                                            onNeedsWorldCompat?.invoke()
                                        }
                                    }
                                }
                            }
                        }
                        prependPreSetupCapabilityGuards(method, body)
                    }
                    changed = true
                }
                "isOpaqueCube", "isFullCube" -> {
                    if (method.parameters.size == 1 && method.typeAsString == "boolean") {
                        method.remove()
                        changed = true
                    }
                }
                "hasTileEntity" -> {
                    if (method.parameters.size == 1) {
                        method.getParameter(0).setType("net.minecraft.block.BlockState")
                        changed = true
                    }
                }
                "createTileEntity" -> {
                    if (method.parameters.size == 2) {
                        val pWorld = method.getParameter(0).nameAsString
                        val pState = method.getParameter(1).nameAsString
                        method.parameters.clear()
                        method.addParameter("net.minecraft.block.BlockState", pState)
                        method.addParameter("net.minecraft.world.IBlockReader", pWorld)
                        method.body.ifPresent { body ->
                            buildConditionalHasTileEntityMethod(cls, pState, body, readerParamName = pWorld)
                                ?.let(pendingMethods::add)
                        }
                        changed = true
                    }
                }
                "createNewTileEntity" -> {
                    if (method.parameters.size == 2 && !method.isStatic) {
                        val pWorld = method.getParameter(0).nameAsString
                        val pMeta = method.getParameter(1).nameAsString
                        val body = method.body.orElse(null)
                        val usesStateFromMeta = body != null && body.findAll(MethodCallExpr::class.java).any { c ->
                            c.nameAsString == "getStateFromMeta" && c.arguments.size == 1 &&
                                (c.scope.orElse(null)?.toString() in setOf(null, "this", "super"))
                        }
                        val canReturnNull = body != null && body.findAll(ReturnStmt::class.java).any {
                            it.expression.orElse(null) is NullLiteralExpr
                        }
                        val hasExplicitCreateTile = cls.methods.any {
                            it.nameAsString == "createTileEntity" && it.parameters.size == 2
                        }
                        method.parameters.clear()
                        method.addParameter("net.minecraft.world.IBlockReader", "modporterReader")
                        if ((usesStateFromMeta || canReturnNull) && !hasExplicitCreateTile && body != null) {
                            val createBody = body.clone()
                            for (c in createBody.findAll(MethodCallExpr::class.java).toList()) {
                                val sc = c.scope.orElse(null)?.toString()
                                if (c.nameAsString == "getStateFromMeta" && c.arguments.size == 1 && sc in setOf(null, "this", "super")) {
                                    c.replace(NameExpr("modporterState"))
                                }
                            }
                            val refs = createBody.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                            val inserts = mutableListOf<String>()
                            if (pWorld in refs) inserts += "final net.minecraft.world.World $pWorld = modporterReader instanceof net.minecraft.world.World ? (net.minecraft.world.World) modporterReader : null;"
                            if (pMeta in refs) inserts += "final int $pMeta = 0;"
                            inserts.reversed().forEach { createBody.addStatement(0, StaticJavaParser.parseStatement(it)) }
                            val createTileMethod = MethodDeclaration()
                                .addModifier(Modifier.Keyword.PUBLIC)
                                .setType(StaticJavaParser.parseType("net.minecraft.tileentity.TileEntity"))
                                .setName("createTileEntity")
                            createTileMethod.addAnnotation("Override")
                            createTileMethod.addParameter("net.minecraft.block.BlockState", "modporterState")
                            createTileMethod.addParameter("net.minecraft.world.IBlockReader", "modporterReader")
                            createTileMethod.setBody(createBody)
                            pendingMethods += createTileMethod
                            buildConditionalHasTileEntityMethod(cls, "modporterState", createBody, worldVarToDrop = pWorld)
                                ?.let(pendingMethods::add)
                            val delegatingBody = BlockStmt()
                            delegatingBody.addStatement(StaticJavaParser.parseStatement("return createTileEntity(this.getDefaultState(), modporterReader);"))
                            method.setBody(delegatingBody)
                        } else {
                            method.body.ifPresent { b ->
                                val refs = b.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                                val inserts = mutableListOf<String>()
                                if (pWorld in refs) inserts += "final net.minecraft.world.World $pWorld = modporterReader instanceof net.minecraft.world.World ? (net.minecraft.world.World) modporterReader : null;"
                                if (pMeta in refs) inserts += "final int $pMeta = 0;"
                                inserts.reversed().forEach { b.addStatement(0, StaticJavaParser.parseStatement(it)) }
                            }
                        }
                        changed = true
                    }
                }
                "getStateForPlacement" -> if (method.parameters.size in setOf(8, 9)) {
                    val pWorld = method.getParameter(0).nameAsString
                    val pPos = method.getParameter(1).nameAsString
                    val pSide = method.getParameter(2).nameAsString
                    val pHx = method.getParameter(3).nameAsString
                    val pHy = method.getParameter(4).nameAsString
                    val pHz = method.getParameter(5).nameAsString
                    val pMeta = method.getParameter(6).nameAsString
                    val pPlacer = method.getParameter(7).nameAsString
                    val pHand = if (method.parameters.size == 9) method.getParameter(8).nameAsString else null
                    method.parameters.clear()
                    method.addParameter("net.minecraft.item.BlockItemUseContext", "context")
                    method.body.ifPresent { body ->
                        val refs = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                        val stmts = mutableListOf<String>()
                        if (pWorld in refs) stmts += "net.minecraft.world.World $pWorld = context.getWorld();"
                        if (pPos in refs) stmts += "net.minecraft.util.math.BlockPos $pPos = context.getPos();"
                        if (pSide in refs) stmts += "net.minecraft.util.Direction $pSide = context.getFace();"
                        if (pHx in refs) stmts += "float $pHx = (float) (context.getHitVec().x - context.getPos().getX());"
                        if (pHy in refs) stmts += "float $pHy = (float) (context.getHitVec().y - context.getPos().getY());"
                        if (pHz in refs) stmts += "float $pHz = (float) (context.getHitVec().z - context.getPos().getZ());"
                        if (pMeta in refs) stmts += "int $pMeta = 0;"
                        if (pPlacer in refs) stmts += "net.minecraft.entity.LivingEntity $pPlacer = context.getPlayer();"
                        if (pHand != null && pHand in refs) stmts += "net.minecraft.util.Hand $pHand = context.getHand();"
                        stmts.reversed().forEach { body.addStatement(0, StaticJavaParser.parseStatement(it)) }
                    }
                    changed = true
                }
                "getRenderLayer" -> {
                    // In 1.16.5 render layer is registered on client via RenderTypeLookup.setRenderLayer(...)
                    method.remove()
                    changed = true
                }
                "breakBlock" -> {
                    method.setName("onReplaced")
                    if (!method.isStatic && !method.isPrivate && method.parameters.size == 3) {
                        val w = method.getParameter(0).nameAsString
                        val pos = method.getParameter(1).nameAsString
                        val state = method.getParameter(2).nameAsString
                        val declaredLocals = method.body.map { body ->
                            body.findAll(VariableDeclarator::class.java).map { it.nameAsString }.toSet()
                        }.orElse(emptySet())
                        val newStateParam = if ("newState" in declaredLocals) "modporterNewState" else "newState"
                        val isMovingParam = if ("isMoving" in declaredLocals) "modporterIsMoving" else "isMoving"
                        method.parameters.clear()
                        method.addParameter("net.minecraft.block.BlockState", state)
                        method.addParameter("net.minecraft.world.World", w)
                        method.addParameter("net.minecraft.util.math.BlockPos", pos)
                        method.addParameter("net.minecraft.block.BlockState", newStateParam)
                        method.addParameter("boolean", isMovingParam)
                        if (method.type.isVoidType) {
                            method.body.ifPresent { body ->
                                body.addStatement(
                                    0,
                                    StaticJavaParser.parseStatement(
                                        "if ($newStateParam != null && $state.getBlock() == $newStateParam.getBlock()) { super.onReplaced($state, $w, $pos, $newStateParam, $isMovingParam); return; }"
                                    )
                                )
                            }
                        }
                    }
                    changed = true
                }
                "playClickOnSound", "playClickOffSound" -> if (method.parameters.size == 2 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') == "World" &&
                    superSimple in setOf("BlockBasePressurePlate", "AbstractPressurePlateBlock")
                ) {
                    method.getParameter(0).setType("net.minecraft.world.IWorld")
                    changed = true
                }
                "grow" -> if (method.parameters.size == 4 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') == "World" &&
                    method.getParameter(1).typeAsString.substringAfterLast('.') == "Random" &&
                    method.getParameter(2).typeAsString.substringAfterLast('.') == "BlockPos" &&
                    method.getParameter(3).typeAsString.substringAfterLast('.') in setOf("IBlockState", "BlockState")
                ) {
                    method.getParameter(0).setType("net.minecraft.world.server.ServerWorld")
                    changed = true
                }
            }
        }
        if (isLeavesSub) {
            for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.findCompilationUnit().isEmpty) continue
                if (mc.nameAsString == "with" && mc.arguments.size == 2 &&
                    mc.getArgument(0).toString() == "net.minecraft.block.LeavesBlock.PERSISTENT"
                ) {
                    val inner = mc.scope.orElse(null) as? MethodCallExpr
                    if (inner != null && inner.nameAsString == "with" && inner.arguments.size == 2 &&
                        inner.getArgument(0).toString() == "net.minecraft.block.LeavesBlock.PERSISTENT" &&
                        inner.scope.isPresent
                    ) {
                        mc.setScope(inner.scope.get().clone())
                        changed = true
                    }
                }
            }
        }
        if (isRotatedPillarSub) {
            for (sw in cls.findAll(com.github.javaparser.ast.stmt.SwitchStmt::class.java)) {
                val selStr = sw.selector.toString()
                if ("AXIS" in selStr || "LOG_AXIS" in selStr) {
                    if (sw.entries.removeIf { e -> e.labels.any { l -> l.toString() == "NONE" } }) {
                        changed = true
                    }
                }
            }
        }
        if (superSimple in setOf("BlockButton", "AbstractButtonBlock") &&
            cls.methods.none { it.nameAsString == "getSoundEvent" && it.parameters.size == 1 }
        ) {
            val m = cls.addMethod("getSoundEvent", Modifier.Keyword.PROTECTED)
            m.addAnnotation("Override")
            m.setType("net.minecraft.util.SoundEvent")
            m.addParameter("boolean", "isOn")
            m.body.ifPresent {
                it.addStatement(StaticJavaParser.parseStatement("return isOn ? net.minecraft.util.SoundEvents.BLOCK_STONE_BUTTON_CLICK_ON : net.minecraft.util.SoundEvents.BLOCK_STONE_BUTTON_CLICK_OFF;"))
            }
            changed = true
        }
        if (isSlabSub &&
            cls.methods.none { it.nameAsString == "isDouble" && it.parameters.isEmpty() } &&
            cls.findAll(MethodCallExpr::class.java).any { it.nameAsString == "isDouble" && it.arguments.isEmpty() }
        ) {
            val m = cls.addMethod("isDouble", Modifier.Keyword.PUBLIC)
            m.setType("boolean")
            m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return false;")) }
            changed = true
        }
        if (isBushSub &&
            cls.methods.any { it.nameAsString == "canSustainBush" && it.parameters.size == 1 } &&
            cls.methods.none { it.nameAsString == "isValidGround" && it.parameters.size == 3 }
        ) {
            val m = cls.addMethod("isValidGround", Modifier.Keyword.PROTECTED)
            m.addAnnotation("Override")
            m.setType("boolean")
            m.addParameter("net.minecraft.block.BlockState", "state")
            m.addParameter("net.minecraft.world.IBlockReader", "worldIn")
            m.addParameter("net.minecraft.util.math.BlockPos", "pos")
            m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return this.canSustainBush(state);")) }
            changed = true
        }
        if (pendingMethods.isNotEmpty()) {
            pendingMethods.forEach { cls.addMember(it) }
            changed = true
        }

        // Replace `canSilkHarvest(...)` / `harvesters.set(...)` / `dropBlockAsItem(...)` / `super.breakBlock(...)`
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            val sStr = call.scope.orElse(null)?.toString()
            when (call.nameAsString) {
                "canSustainBush" -> if (call.arguments.size == 1 && sStr == "super") {
                    val enc = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (enc?.nameAsString == "isValidGround" && enc.parameters.size == 3) {
                        call.replace(StaticJavaParser.parseExpression("super.isValidGround(${call.getArgument(0)}, ${enc.getParameter(1).nameAsString}, ${enc.getParameter(2).nameAsString})"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("super.isValidGround(${call.getArgument(0)}, null, null)"))
                    }
                    changed = true
                    continue
                }
                "canPlaceBlockAt" -> if (sStr == "super" || sStr?.endsWith(".super") == true) {
                    call.replace(StaticJavaParser.parseExpression("true"))
                    changed = true
                } else if (call.arguments.size == 2 && (sStr == null || sStr == "this")) {
                    call.replace(StaticJavaParser.parseExpression("this.getDefaultState().isValidPosition(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                    continue
                } else if (call.arguments.size == 2 && sStr != null) {
                    call.replace(StaticJavaParser.parseExpression("($sStr).getDefaultState().isValidPosition(${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                    continue
                }
                "canBlockStay" -> if (call.arguments.size == 3 && sStr in setOf(null, "this", "super")) {
                    val superIsProject = superNames.any { it in projectBlockFqns }
                    val canRewrite = (sStr == "super" && !superIsProject) ||
                        (sStr in setOf(null, "this") && !superIsProject && cls.methods.none { it.nameAsString == "canBlockStay" && it.parameters.size == 3 })
                    if (canRewrite) {
                        val prefix = if (sStr == "super") "super." else "this."
                        val w = call.getArgument(0)
                        val p = call.getArgument(1)
                        val st = call.getArgument(2)
                        call.replace(StaticJavaParser.parseExpression("${prefix}isValidPosition($st, $w, $p)"))
                        changed = true
                        continue
                    }
                }
                "tickRate" -> if (call.arguments.size == 1 && sStr == "super") {
                    call.replace(StaticJavaParser.parseExpression("10"))
                    changed = true
                    continue
                }
                "quantityDropped" -> if (call.arguments.size == 3 && (sStr == null || sStr == "this") &&
                    cls.methods.none { it.nameAsString == "quantityDropped" && it.parameters.size == 3 }
                ) {
                    call.replace(StaticJavaParser.parseExpression("1"))
                    changed = true
                    continue
                }
                "breakBlock" -> if (call.arguments.size == 3) {
                    val args = call.arguments
                    val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val nsArg = encM?.parameters?.firstOrNull { it.nameAsString == "newState" || it.nameAsString == "modporterNewState" }?.nameAsString
                        ?: "net.minecraft.block.Blocks.AIR.getDefaultState()"
                    val mvArg = encM?.parameters?.firstOrNull { it.nameAsString == "isMoving" || it.nameAsString == "modporterIsMoving" }?.nameAsString
                        ?: "false"
                    call.setName("onReplaced")
                    call.setArguments(NodeList(args[2].clone(), args[0].clone(), args[1].clone(), StaticJavaParser.parseExpression(nsArg), StaticJavaParser.parseExpression(mvArg)))
                    changed = true
                }
                "canSilkHarvest" -> if (call.arguments.size == 4 && sStr in setOf(null, "this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("true"))
                    changed = true
                }
                "dropBlockAsItem" -> if (call.arguments.size == 4 && sStr in setOf(null, "this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.block.Block.spawnDrops(${call.getArgument(2)}, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                    changed = true
                }
                "randomTick" -> if (call.arguments.size == 4 && sStr in setOf(null, "this", "super")) {
                    val a0 = call.getArgument(0)
                    val a1 = call.getArgument(1)
                    val a2 = call.getArgument(2)
                    val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    fun resolveArgSimple(e: Expression): String {
                        val d = runCatching { e.calculateResolvedType().describe() }.getOrNull()
                            ?: inferExprTypeFqn(cu, e)
                        if (d != null) return d.substringAfterLast('.')
                        val ident = e.toString().substringBefore('(').trim()
                        return encM?.parameters?.firstOrNull { it.nameAsString == ident }?.typeAsString?.substringAfterLast('.')
                            ?: encM?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.firstOrNull { it.nameAsString == ident }?.typeAsString?.substringAfterLast('.')
                            ?: ""
                    }
                    val t0 = resolveArgSimple(a0)
                    val t1 = resolveArgSimple(a1)
                    val t2 = resolveArgSimple(a2)
                    val already1165 = t0 in setOf("BlockState", "IBlockState") || t1 in setOf("ServerWorld", "World") || t2 == "BlockPos"
                    if (!already1165) {
                        val c0 = a0.clone()
                        val c1 = a1.clone()
                        val c2 = a2.clone()
                        val c3 = call.getArgument(3).clone()
                        call.setArguments(NodeList(c2, StaticJavaParser.parseExpression("($c0 instanceof net.minecraft.world.server.ServerWorld ? (net.minecraft.world.server.ServerWorld) $c0 : null)"), c1, c3))
                        changed = true
                    }
                }
                "isOpaqueCube" -> if (call.arguments.size == 1 && sStr != null && sStr !in setOf("this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).isSolid()"))
                    changed = true
                }
                "set" -> if (call.arguments.size == 1 && sStr == "harvesters") {
                    call.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) {
                            stmt.remove()
                            changed = true
                        }
                    }
                }
                "rayTrace" -> if (call.arguments.size == 4 && sStr in setOf(null, "this", "super")) {
                    val pos = call.getArgument(0)
                    val start = call.getArgument(1)
                    val end = call.getArgument(2)
                    val box = call.getArgument(3)
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.util.math.AxisAlignedBB.rayTrace(java.util.Collections.singleton($box), $start, $end, $pos)"))
                    changed = true
                }
                "shouldSideBeRendered" -> if (call.arguments.size == 4 && sStr == "super") {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.block.Block.shouldSideBeRendered(${call.arguments.joinToString(", ")})"))
                    changed = true
                }
                "onBlockDestroyedByExplosion" -> if (call.arguments.size == 3 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.setName("onExplosionDestroy")
                    changed = true
                }
                "canPlaceBlockOnSide" -> if (sStr == "super" || sStr?.endsWith(".super") == true) {
                    call.replace(StaticJavaParser.parseExpression("true"))
                    changed = true
                }
                "getSelectedBoundingBox" -> if (call.arguments.size == 3 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.AxisAlignedBB(0.0D, 0.0D, 0.0D, 1.0D, 1.0D, 1.0D).offset(${call.getArgument(2)})"))
                    changed = true
                }
                "getPackedLightmapCoords" -> if (call.arguments.size == 3 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.replace(StaticJavaParser.parseExpression("15728880"))
                    changed = true
                }
                "getExplosionResistance" -> if (call.arguments.size == 4 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.replace(StaticJavaParser.parseExpression("0.0F"))
                    changed = true
                } else if (call.arguments.size == 1 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.replace(StaticJavaParser.parseExpression("super.getExplosionResistance()"))
                    changed = true
                }
                "getActualState" -> if (call.arguments.size == 3 &&
                    ((sStr == "super" || sStr?.endsWith(".super") == true) ||
                        (sStr in setOf(null, "this") && !superNames.any { it in projectBlockFqns } && cls.methods.none { it.nameAsString == "getActualState" && it.parameters.size == 3 }))
                ) {
                    call.replace(call.getArgument(0).clone())
                    changed = true
                }
                "getStateForPlacement" -> if (call.arguments.size in setOf(8, 9) &&
                    sStr in setOf(null, "this", "super") &&
                    !(sStr in setOf(null, "this") && cls.methods.any { it.nameAsString == "getStateForPlacement" && it.parameters.size in setOf(8, 9) }) &&
                    !(sStr == "super" && superNames.any { it in projectBlockFqns })
                ) {
                    val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (encM?.nameAsString == "getStateForPlacement" && encM.parameters.size == 1) {
                        val ctxName = encM.getParameter(0).nameAsString
                        call.setArguments(NodeList.nodeList(StaticJavaParser.parseExpression<Expression>(ctxName)))
                        call.setScope(com.github.javaparser.ast.expr.SuperExpr())
                        changed = true
                    }
                }
                "collisionRayTrace" -> if (call.arguments.size == 5 &&
                    (sStr == "super" || sStr?.endsWith(".super") == true) &&
                    !superNames.any { it in projectBlockFqns }
                ) {
                    val st = call.getArgument(0)
                    val w = call.getArgument(1)
                    val pos = call.getArgument(2)
                    val s = call.getArgument(3)
                    val e = call.getArgument(4)
                    call.replace(StaticJavaParser.parseExpression("($st).getShape($w, $pos).rayTrace($s, $e, $pos)"))
                    changed = true
                }
                "getSilkTouchDrop" -> if (call.arguments.size == 1 &&
                    !superNames.any { it in projectBlockFqns } &&
                    ((sStr == "super" || sStr?.endsWith(".super") == true) ||
                        (sStr in setOf(null, "this") && cls.methods.none { it.nameAsString == "getSilkTouchDrop" && it.parameters.size == 1 }))
                ) {
                    call.replace(StaticJavaParser.parseExpression("new net.minecraft.item.ItemStack(this)"))
                    changed = true
                }
                "isEntityInsideMaterial" -> if (sStr == "super" || sStr?.endsWith(".super") == true) {
                    call.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
                "getBlockHardness" -> if (call.arguments.size == 3 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.replace(StaticJavaParser.parseExpression("1.0F"))
                    changed = true
                }
                "canCollideCheck" -> if (call.arguments.size == 2 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.replace(StaticJavaParser.parseExpression("true"))
                    changed = true
                }
                "getNameForObject" -> if (call.arguments.size == 1 && sStr in setOf("REGISTRY", "this.REGISTRY")) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.registries.ForgeRegistries.BLOCKS.getKey(${call.getArgument(0)})"))
                    changed = true
                }
                "getFlammability" -> if (call.arguments.size == 3 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.replace(StaticJavaParser.parseExpression("0"))
                    changed = true
                }
                "dropBlockAsItemWithChance" -> if (sStr == "super" || sStr?.endsWith(".super") == true) {
                    call.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) { stmt.remove(); changed = true }
                    }
                }
                "addCollisionBoxToList" -> if (call.arguments.size == 4 && sStr in setOf(null, "this", "super")) {
                    val pArg = call.getArgument(0)
                    val boxArg = call.getArgument(1)
                    val listArg = call.getArgument(2)
                    val shapeBox = call.getArgument(3)
                    call.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) {
                            stmt.replace(StaticJavaParser.parseStatement("{ net.minecraft.util.math.AxisAlignedBB _ab = ($shapeBox).offset($pArg); if (_ab.intersects($boxArg)) $listArg.add(_ab); }"))
                            changed = true
                        }
                    }
                } else if (call.arguments.size == 7 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) { stmt.remove(); changed = true }
                    }
                }
                "getItemDropped" -> if (sStr == "super" || sStr?.endsWith(".super") == true ||
                    (sStr in setOf(null, "this") && cls.methods.none { it.nameAsString == "getItemDropped" })
                ) {
                    call.replace(StaticJavaParser.parseExpression("this.asItem()"))
                    changed = true
                }
                "getDrops" -> if (call.arguments.size == 4 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    call.replace(StaticJavaParser.parseExpression("java.util.Collections.emptyList()"))
                    changed = true
                } else if (call.arguments.size == 5 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call) {
                        if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove()
                        else stmt.replace(BlockStmt())
                        changed = true
                    }
                }
                "getMapColor" -> if (call.arguments.size == 3 && sStr !in setOf(null, "this", "super")) {
                    call.replace(StaticJavaParser.parseExpression("$sStr.getMaterialColor()"))
                    changed = true
                }
                "getOpacity" -> if (call.arguments.size == 2 && sStr != null) {
                    val w = call.getArgument(0)
                    val pos = call.getArgument(1)
                    if (sStr.endsWith(".getBlock()")) {
                        val stExpr = sStr.removeSuffix(".getBlock()")
                        call.replace(StaticJavaParser.parseExpression("($stExpr).getOpacity($w, $pos)"))
                    } else {
                        call.replace(StaticJavaParser.parseExpression("($w).getBlockState($pos).getOpacity($w, $pos)"))
                    }
                    changed = true
                }
                "withRotation" -> if (call.arguments.size == 1 && call.scope.isPresent && sStr !in setOf("this", "super")) {
                    call.setName("rotate")
                    changed = true
                } else if (call.arguments.size == 2 && sStr in setOf(null, "this", "super")) {
                    call.setName("rotate")
                    changed = true
                }
                "withMirror" -> if (call.arguments.size == 1 && call.scope.isPresent && sStr !in setOf("this", "super")) {
                    call.setName("mirror")
                    changed = true
                } else if (call.arguments.size == 2 && sStr in setOf(null, "this", "super")) {
                    call.setName("mirror")
                    changed = true
                }
                "getBlockLayer" -> if (sStr == "super" || sStr?.endsWith(".super") == true) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.renderer.RenderType.getSolid()"))
                    changed = true
                }
                "setSoundType" -> if (call.arguments.size == 1 && (sStr == "super" || sStr?.endsWith(".super") == true)) {
                    val parentStmt = call.parentNode.orElse(null) as? ExpressionStmt
                    if (parentStmt != null && parentStmt.expression === call) {
                        if (parentStmt.parentNode.orElse(null) is BlockStmt) {
                            parentStmt.remove()
                        } else {
                            parentStmt.replace(BlockStmt())
                        }
                    } else {
                        call.replace(StaticJavaParser.parseExpression("this"))
                    }
                    changed = true
                }
                "getBlockState" -> if (call.arguments.isEmpty() && (sStr == null || sStr == "this" || sStr == "super")) {
                    call.setName("getStateContainer")
                    changed = true
                }
                "getStateFromMeta" -> if (call.arguments.size == 1 && (sStr == null || sStr == "this" || sStr == "super")) {
                    call.replace(StaticJavaParser.parseExpression("this.getDefaultState()"))
                    changed = true
                }
            }
        }

        return changed
    }

    /** Synthesizes `hasTileEntity(BlockState)` when a 1.12.2 tile factory can return `null`. */
    private fun buildConditionalHasTileEntityMethod(
        cls: ClassOrInterfaceDeclaration,
        stateParamName: String,
        createBody: BlockStmt,
        readerParamName: String? = null,
        worldVarToDrop: String? = null,
    ): MethodDeclaration? {
        if (cls.methods.any { it.nameAsString == "hasTileEntity" && it.parameters.size == 1 }) return null
        if (createBody.findAll(ReturnStmt::class.java).none { it.expression.orElse(null) is NullLiteralExpr }) return null
        val clonedBody = createBody.clone()
        for (ret in clonedBody.findAll(ReturnStmt::class.java)) {
            val expr = ret.expression.orElse(null) ?: continue
            when (expr) {
                is NullLiteralExpr -> ret.setExpression(BooleanLiteralExpr(false))
                is ObjectCreationExpr -> ret.setExpression(BooleanLiteralExpr(true))
                else -> ret.setExpression(StaticJavaParser.parseExpression("($expr) != null"))
            }
        }
        if (worldVarToDrop != null) {
            val worldDecl = clonedBody.statements.firstOrNull { stmt ->
                stmt.toString().contains("World $worldVarToDrop = modporterReader")
            }
            if (worldDecl != null) {
                worldDecl.remove()
                val stillUsesWorld = clonedBody.findAll(NameExpr::class.java).any { it.nameAsString == worldVarToDrop }
                if (stillUsesWorld) clonedBody.addStatement(0, worldDecl)
            }
            if (clonedBody.findAll(NameExpr::class.java).any { it.nameAsString == "modporterReader" }) {
                clonedBody.addStatement(0, StaticJavaParser.parseStatement("final net.minecraft.world.IBlockReader modporterReader = null;"))
            }
        }
        if (readerParamName != null && clonedBody.findAll(NameExpr::class.java).any { it.nameAsString == readerParamName }) {
            clonedBody.addStatement(0, StaticJavaParser.parseStatement("final net.minecraft.world.IBlockReader $readerParamName = null;"))
        }
        return MethodDeclaration()
            .addModifier(Modifier.Keyword.PUBLIC)
            .setType(StaticJavaParser.parseType("boolean"))
            .setName("hasTileEntity")
            .apply {
                addAnnotation("Override")
                addParameter("net.minecraft.block.BlockState", stateParamName)
                setBody(clonedBody)
            }
    }

    private fun passesParamToWorldCallback(
        method: MethodDeclaration,
        paramName: String,
        cls: ClassOrInterfaceDeclaration? = null,
    ): Boolean =
        method.body.map { body ->
            body.findAll(MethodCallExpr::class.java).any { c ->
                c.scope.orElse(null)?.toString() != "super" &&
                    c.arguments.any { it.toString() == paramName } &&
                    (
                        (
                            cls != null && c.scope.map { it is ThisExpr }.orElse(true) &&
                                cls.methods.any { m ->
                                    m.nameAsString == c.nameAsString &&
                                        m.parameters.size == c.arguments.size &&
                                        c.arguments.indices.any { idx ->
                                            c.arguments[idx].toString() == paramName &&
                                                m.parameters[idx].typeAsString.substringAfterLast('.') == "World"
                                        }
                                }
                            ) ||
                            c.arguments.any { rawArg ->
                                var arg: Expression = rawArg
                                while (arg is EnclosedExpr || arg is com.github.javaparser.ast.expr.CastExpr) {
                                    if (arg is com.github.javaparser.ast.expr.CastExpr && "World" in arg.type.asString()) return@any true
                                    arg = if (arg is EnclosedExpr) arg.inner else (arg as com.github.javaparser.ast.expr.CastExpr).expression
                                }
                                when (arg) {
                                    is ObjectCreationExpr -> arg.type.nameAsString.contains("World") ||
                                        arg.anonymousClassBody.orElse(null)?.filterIsInstance<MethodDeclaration>().orEmpty().any { m ->
                                            m.parameters.any { p -> p.typeAsString.substringAfterLast('.') == "World" }
                                        }
                                    is com.github.javaparser.ast.expr.LambdaExpr -> arg.parameters.any { p -> p.typeAsString.substringAfterLast('.') == "World" }
                                    else -> false
                                }
                            }
                        )
            }
        }.orElse(false)

    private fun rewriteBlockReaderImpl(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        val removedIBlockAccessMethods = setOf("getCombinedLight", "getStrongPower", "isAirBlock", "getBiome", "isSideSolid", "getWorldType")
        for (method in cls.methods) {
            if (method.nameAsString in removedIBlockAccessMethods && method.annotations.removeIf { it.nameAsString == "Override" }) {
                changed = true
            }
        }
        if (cls.methods.none { it.nameAsString == "getFluidState" && it.parameters.size == 1 }) {
            val m = cls.addMethod("getFluidState", Modifier.Keyword.PUBLIC)
            m.addAnnotation("Override")
            m.setType("net.minecraft.fluid.FluidState")
            m.addParameter("net.minecraft.util.math.BlockPos", "pos")
            m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return net.minecraft.fluid.Fluids.EMPTY.getDefaultState();")) }
            changed = true
        }
        return changed
    }

    private fun rewriteInventoryImpl(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        val removed = setOf("getName", "hasCustomName", "getDisplayName", "getField", "setField", "getFieldCount")
        for (method in cls.methods) {
            if (method.nameAsString in removed && method.annotations.removeIf { it.nameAsString == "Override" }) {
                changed = true
            }
        }
        return changed
    }

    private fun rewriteItemHandlerImpl(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        if (!cls.isAbstract && cls.methods.none { it.nameAsString == "isItemValid" && it.parameters.size == 2 }) {
            val m = cls.addMethod("isItemValid", Modifier.Keyword.PUBLIC)
            m.addAnnotation("Override")
            m.setType("boolean")
            m.addParameter("int", "slot")
            m.addParameter("net.minecraft.item.ItemStack", "stack")
            m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return true;")) }
            changed = true
        }
        return changed
    }

    private fun rewriteResourceImpl(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        for (method in cls.methods) {
            when (method.nameAsString) {
                "getResourceLocation" -> if (method.parameters.isEmpty()) { method.setName("getLocation"); changed = true }
                "getResourcePackName" -> if (method.parameters.isEmpty()) { method.setName("getPackName"); changed = true }
                "hasMetadata" -> {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getMetadata" -> if (method.parameters.size == 1 && "String" in method.getParameter(0).typeAsString) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
            }
        }
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            when (call.nameAsString) {
                "getResourceLocation" -> if (call.arguments.isEmpty()) { call.setName("getLocation"); changed = true }
                "getResourcePackName" -> if (call.arguments.isEmpty()) { call.setName("getPackName"); changed = true }
                "hasMetadata" -> if (call.arguments.isEmpty()) { call.replace(StaticJavaParser.parseExpression("false")); changed = true }
                "getMetadata" -> if (call.arguments.size == 1 && call.scope.isPresent) { call.replace(StaticJavaParser.parseExpression("null")); changed = true }
            }
        }
        if (cls.methods.none { it.nameAsString == "getMetadata" && it.parameters.size == 1 && "IMetadataSectionSerializer" in it.getParameter(0).typeAsString }) {
            val m = cls.addMethod("getMetadata", Modifier.Keyword.PUBLIC)
            m.addAnnotation("Override")
            m.setTypeParameters(NodeList(StaticJavaParser.parseTypeParameter("T")))
            m.setType("T")
            m.addParameter("net.minecraft.resources.data.IMetadataSectionSerializer<T>", "serializer")
            m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return null;")) }
            changed = true
        }
        return changed
    }

    private fun rewriteResourcePackImpl(cls: ClassOrInterfaceDeclaration, extendsResourcePack: Boolean = true): Boolean {
        var changed = false
        for (method in cls.methods.toList()) {
            when (method.nameAsString) {
                "getInputStreamByName" -> if (method.parameters.size == 1) {
                    method.setName("getInputStream")
                    changed = true
                }
                "getInputStream" -> if (!extendsResourcePack && method.parameters.size == 1 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') == "ResourceLocation"
                ) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "hasResourceName" -> if (method.parameters.size == 1) {
                    method.setName("resourceExists")
                    changed = true
                }
                "resourceExists" -> if (!extendsResourcePack && method.parameters.size == 1 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') == "ResourceLocation"
                ) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getResourceDomains" -> if (method.parameters.isEmpty()) {
                    method.setName("getResourceNamespaces")
                    method.addParameter("net.minecraft.resources.ResourcePackType", "modporterPackType")
                    changed = true
                }
                "getPackName" -> if (method.parameters.isEmpty()) {
                    method.setName("getName")
                    changed = true
                }
                "getPackImage", "getPackMetadata" -> {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
            }
        }
        if (!extendsResourcePack && !cls.isAbstract) {
            if (cls.methods.none { it.nameAsString == "getRootResourceStream" && it.parameters.size == 1 }) {
                val m = cls.addMethod("getRootResourceStream", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("java.io.InputStream")
                m.addParameter("String", "fileName")
                m.addThrownException(StaticJavaParser.parseClassOrInterfaceType("java.io.IOException"))
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return null;")) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "getResourceStream" && it.parameters.size == 2 }) {
                val hasOneArgStream = cls.methods.any { it.nameAsString == "getInputStream" && it.parameters.size == 1 && it.getParameter(0).typeAsString.substringAfterLast('.') == "ResourceLocation" }
                val m = cls.addMethod("getResourceStream", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("java.io.InputStream")
                m.addParameter("net.minecraft.resources.ResourcePackType", "type")
                m.addParameter("net.minecraft.util.ResourceLocation", "location")
                m.addThrownException(StaticJavaParser.parseClassOrInterfaceType("java.io.IOException"))
                val retStmt = if (hasOneArgStream) "return this.getInputStream(location);" else "return null;"
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement(retStmt)) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "resourceExists" && it.parameters.size == 2 }) {
                val hasOneArgExists = cls.methods.any { it.nameAsString == "resourceExists" && it.parameters.size == 1 && it.getParameter(0).typeAsString.substringAfterLast('.') == "ResourceLocation" }
                val m = cls.addMethod("resourceExists", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("boolean")
                m.addParameter("net.minecraft.resources.ResourcePackType", "type")
                m.addParameter("net.minecraft.util.ResourceLocation", "location")
                val retStmt = if (hasOneArgExists) "return this.resourceExists(location);" else "return false;"
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement(retStmt)) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "getMetadata" && it.parameters.size == 1 }) {
                val m = cls.addMethod("getMetadata", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setTypeParameters(NodeList(StaticJavaParser.parseTypeParameter("T")))
                m.setType("T")
                m.addParameter("net.minecraft.resources.data.IMetadataSectionSerializer<T>", "deserializer")
                m.addThrownException(StaticJavaParser.parseClassOrInterfaceType("java.io.IOException"))
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return null;")) }
                changed = true
            }
        }
        val hasOwnResourcePackFile = cls.fields.any { f -> f.variables.any { it.nameAsString == "resourcePackFile" } }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString == "resourcePackFile" && (fa.scope.toString() == "super" || (!hasOwnResourcePackFile && fa.scope.toString() == "this"))) {
                fa.setName("file")
                changed = true
            }
        }
        if (!hasOwnResourcePackFile) {
            for (ne in cls.findAll(NameExpr::class.java).toList()) {
                val p = ne.parentNode.orElse(null)
                if (ne.nameAsString == "resourcePackFile" && !(p is FieldAccessExpr && p.name === ne) && !(p is MethodCallExpr && p.name === ne)) {
                    ne.setName("file")
                    changed = true
                }
            }
        }
        if (!cls.isAbstract) {
            if (cls.methods.none { it.nameAsString == "getAllResourceLocations" && it.parameters.size == 5 }) {
                val m = cls.addMethod("getAllResourceLocations", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("java.util.Collection<net.minecraft.util.ResourceLocation>")
                m.addParameter("net.minecraft.resources.ResourcePackType", "type")
                m.addParameter("String", "namespaceIn")
                m.addParameter("String", "pathIn")
                m.addParameter("int", "maxDepthIn")
                m.addParameter("java.util.function.Predicate<String>", "filterIn")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return java.util.Collections.emptyList();")) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "close" && it.parameters.isEmpty() }) {
                val m = cls.addMethod("close", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("void")
                changed = true
            }
        }
        return changed
    }

    private fun rewriteItemClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        superNames: List<String> = emptyList(),
        sdkContext: Forge1122SdkContext? = null,
        clsFqn: String = "",
        projectBlockItemFqns: Set<String> = emptySet(),
        compatPkg: String? = null,
        projectStringListParamMethods: Map<Pair<String, Int>, Set<Int>> = emptyMap(),
        onNeedsWorldCompat: (() -> Unit)? = null,
    ): Boolean {
        var changed = false
        if (cu.imports.any { it.nameAsString == "java.util.Properties" }) {
            for (t in cls.findAll(ClassOrInterfaceType::class.java).toList()) {
                val parent = t.parentNode.orElse(null)
                if (parent is ClassOrInterfaceType && parent.scope.orElse(null) === t) continue
                if (parent is com.github.javaparser.ast.expr.TypeExpr) continue
                if (!t.scope.isPresent && t.nameAsString == "Properties") {
                    t.replace(StaticJavaParser.parseClassOrInterfaceType("java.util.Properties"))
                    changed = true
                }
            }
        }
        val isBlockItem = clsFqn in projectBlockItemFqns || superNames.any {
            it in setOf("net.minecraft.item.ItemBlock", "net.minecraft.item.BlockItem") ||
                it in projectBlockItemFqns ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemBlock") == true
        }
        val isArmorItem = superNames.any {
            it in setOf("net.minecraft.item.ItemArmor", "net.minecraft.item.ArmorItem") ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemArmor") == true
        }
        val isSwordItem = superNames.any {
            it in setOf("net.minecraft.item.ItemSword", "net.minecraft.item.SwordItem") ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemSword") == true
        }
        val isPickaxeItem = superNames.any {
            it in setOf("net.minecraft.item.ItemPickaxe", "net.minecraft.item.PickaxeItem") ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemPickaxe") == true
        }
        val isAxeItem = superNames.any {
            it in setOf("net.minecraft.item.ItemAxe", "net.minecraft.item.AxeItem") ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemAxe") == true
        }
        val isHoeItem = superNames.any {
            it in setOf("net.minecraft.item.ItemHoe", "net.minecraft.item.HoeItem") ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemHoe") == true
        }
        val isShovelItem = superNames.any {
            it in setOf("net.minecraft.item.ItemSpade", "net.minecraft.item.ShovelItem") ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemSpade") == true
        }
        val isMusicDisc = superNames.any {
            it in setOf("net.minecraft.item.ItemRecord", "net.minecraft.item.MusicDiscItem") ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemRecord") == true
        }
        val usesDyeableArmorContract = isArmorItem && (
            cls.methods.any { it.nameAsString in setOf("hasColor", "getColor", "setColor", "removeColor", "hasOverlay") } ||
                cls.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString in setOf("hasColor", "getColor", "setColor", "removeColor") &&
                        it.scope.map { s -> s.toString() == "super" }.orElse(false)
                }
            )
        if (usesDyeableArmorContract) {
            cls.extendedTypes.replaceAll { ext ->
                if (ext.nameAsString in setOf("ItemArmor", "ArmorItem") ||
                    ext.nameWithScope in setOf("net.minecraft.item.ItemArmor", "net.minecraft.item.ArmorItem")
                ) {
                    StaticJavaParser.parseClassOrInterfaceType("net.minecraft.item.DyeableArmorItem")
                } else ext
            }
            changed = true
        }
        val wasItemFood = !isArmorItem && superNames.any {
            it == "net.minecraft.item.ItemFood" || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemFood") == true
        }
        val wasItemSeeds = cls.extendedTypes.any { it.nameAsString in setOf("ItemSeeds", "BlockNamedItem") } ||
            superNames.any {
                it == "net.minecraft.item.ItemSeeds" || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.item.ItemSeeds") == true
            }
        if (wasItemSeeds &&
            cls.implementedTypes.none { it.nameAsString == "IPlantable" } &&
            (cls.methods.any { it.nameAsString in setOf("getPlantType", "getPlant") } ||
                cls.findAll(MethodCallExpr::class.java).any { it.nameAsString == "canSustainPlant" && it.arguments.lastOrNull()?.toString() == "this" })
        ) {
            cls.addImplementedType("net.minecraftforge.common.IPlantable")
            changed = true
        }
        val immediateSuper = superNames.firstOrNull()
        val isDirectVanillaItemParent = immediateSuper != null && (immediateSuper in itemBaseClasses || immediateSuper.startsWith("net.minecraft.item."))
        val parentCtorHasProps = isDirectVanillaItemParent || (immediateSuper != null && sdkContext?.targetIndex?.declaredMethods(immediateSuper)?.filter { it.name == "<init>" }?.any {
            "Item\$Properties" in it.desc || "Item.Properties" in it.desc
        } == true)
        for (ext in cls.extendedTypes) {
            if (ext.nameAsString == "ItemFood") {
                ext.setName("net.minecraft.item.Item")
                changed = true
            } else if (ext.nameAsString == "ItemBlock") {
                ext.setName("net.minecraft.item.BlockItem")
                changed = true
            }
        }

        var propHelperIdx = 0
        val propHelpersToAdd = mutableListOf<String>()
        for (ctor in cls.constructors) {
            val stmts = ctor.body.statements
            val propChain = mutableListOf<String>()
            val toRemove = mutableListOf<com.github.javaparser.ast.stmt.Statement>()
            var foodAlwaysEdible = false
            for (stmt in stmts.toList()) {
                val exprStmt = stmt as? ExpressionStmt ?: continue
                val assign = exprStmt.expression as? AssignExpr
                if (assign != null) {
                    val targetName = assign.target.toString().removePrefix("this.")
                    if (targetName == "maxStackSize") {
                        propChain += "maxStackSize(${assign.value})"
                        toRemove += stmt
                        continue
                    }
                }
                val expr = exprStmt.expression as? MethodCallExpr ?: continue
                val scope = expr.scope.orElse(null)
                if (scope != null && scope !is ThisExpr) continue
                when (expr.nameAsString) {
                    "setMaxStackSize" -> {
                        expr.arguments.firstOrNull()?.let { propChain += "maxStackSize($it)" }
                        toRemove += stmt
                    }
                    "setMaxDamage" -> {
                        expr.arguments.firstOrNull()?.let { propChain += "defaultMaxDamage($it)" }
                        toRemove += stmt
                    }
                    "setCreativeTab" -> {
                        expr.arguments.firstOrNull()?.let { propChain += "group($it)" }
                        toRemove += stmt
                    }
                    "setNoRepair" -> {
                        propChain += "setNoRepair()"
                        toRemove += stmt
                    }
                    "setContainerItem" -> {
                        expr.arguments.firstOrNull()?.let { propChain += "containerItem($it)" }
                        toRemove += stmt
                    }
                    "setAlwaysEdible" -> {
                        foodAlwaysEdible = true
                        toRemove += stmt
                    }
                    "setUnlocalizedName", "setTranslationKey", "setHasSubtypes", "setFull3D" -> {
                        toRemove += stmt
                    }
                    "setHarvestLevel" -> {
                        val args = expr.arguments
                        if (args.size >= 2) {
                            propChain += "addToolType(net.minecraftforge.common.ToolType.get(${args[0]}), ${args[1]})"
                        }
                        toRemove += stmt
                    }
                    "addPropertyOverride" -> if (expr.arguments.size == 2) {
                        val rlArg = expr.getArgument(0)
                        val rawGetter = expr.getArgument(1)
                        val getterArg = rawGetter as? ObjectCreationExpr
                        val lambdaArg = rawGetter as? com.github.javaparser.ast.expr.LambdaExpr
                        val applyMethod = getterArg?.anonymousClassBody?.orElse(null)
                            ?.filterIsInstance<MethodDeclaration>()
                            ?.firstOrNull { it.nameAsString == "apply" && it.parameters.size == 3 }
                        if (applyMethod != null && applyMethod.body.isPresent) {
                            val p0 = applyMethod.getParameter(0).nameAsString
                            val p1 = applyMethod.getParameter(1).nameAsString
                            val p2 = applyMethod.getParameter(2).nameAsString
                            val bodyStr = applyMethod.body.get().toString()
                            val usedCtorParams = ctor.parameters.filter { cp ->
                                val n = cp.nameAsString
                                n !in setOf(p0, p1, p2) && (
                                    rlArg.findAll(NameExpr::class.java).any { it.nameAsString == n } ||
                                        applyMethod.body.get().findAll(NameExpr::class.java).any { it.nameAsString == n }
                                    )
                            }
                            val helperName = "modporterRegisterProperty_${propHelperIdx++}"
                            val formalParams = usedCtorParams.joinToString(", ") { "${it.typeAsString} ${it.nameAsString}" }
                            val callArgs = usedCtorParams.joinToString(", ") { it.nameAsString }
                            propHelpersToAdd += """
                                @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
                                private void $helperName($formalParams) {
                                    net.minecraft.item.ItemModelsProperties.registerProperty(this, $rlArg, new net.minecraft.item.IItemPropertyGetter() {
                                        @Override
                                        public float call(net.minecraft.item.ItemStack $p0, net.minecraft.client.world.ClientWorld $p1, net.minecraft.entity.LivingEntity $p2) $bodyStr
                                    });
                                }
                            """.trimIndent()
                            val replacement = "net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> () -> this.$helperName($callArgs));"
                            stmt.replace(StaticJavaParser.parseStatement(replacement))
                            changed = true
                        } else if (lambdaArg != null && lambdaArg.parameters.size == 3) {
                            val lamClone = lambdaArg.clone()
                            val paramNames = lamClone.parameters.map { it.nameAsString }.toSet()
                            if (lamClone.parameters.any { it.type is com.github.javaparser.ast.type.UnknownType }) {
                                lamClone.getParameter(0).setType("net.minecraft.item.ItemStack")
                                lamClone.getParameter(1).setType("net.minecraft.client.world.ClientWorld")
                                lamClone.getParameter(2).setType("net.minecraft.entity.LivingEntity")
                            } else if (lamClone.getParameter(1).typeAsString.substringAfterLast('.') == "World") {
                                lamClone.getParameter(1).setType("net.minecraft.client.world.ClientWorld")
                            }
                            val usedCtorParams = ctor.parameters.filter { cp ->
                                val n = cp.nameAsString
                                n !in paramNames && (
                                    rlArg.findAll(NameExpr::class.java).any { it.nameAsString == n } ||
                                        lamClone.body.findAll(NameExpr::class.java).any { it.nameAsString == n }
                                    )
                            }
                            val helperName = "modporterRegisterProperty_${propHelperIdx++}"
                            val formalParams = usedCtorParams.joinToString(", ") { "${it.typeAsString} ${it.nameAsString}" }
                            val callArgs = usedCtorParams.joinToString(", ") { it.nameAsString }
                            propHelpersToAdd += """
                                @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
                                private void $helperName($formalParams) {
                                    net.minecraft.item.ItemModelsProperties.registerProperty(this, $rlArg, $lamClone);
                                }
                            """.trimIndent()
                            val replacement = "net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> () -> this.$helperName($callArgs));"
                            stmt.replace(StaticJavaParser.parseStatement(replacement))
                            changed = true
                        }
                    }
                }
            }
            val hasDamageProp = propChain.any { it.startsWith("defaultMaxDamage(") || it.startsWith("maxDamage(") }
            val effectiveProps = if (hasDamageProp) propChain.filterNot { it.startsWith("maxStackSize(") } else propChain
            val superStmt = stmts.firstOrNull() as? ExplicitConstructorInvocationStmt
            if (wasItemFood && superStmt != null && !superStmt.isThis && superStmt.arguments.size in setOf(2, 3)) {
                val a0 = superStmt.getArgument(0)
                val sat = if (superStmt.arguments.size == 3) superStmt.getArgument(1).toString() else "0.6F"
                val wolf = superStmt.arguments.last().toString()
                val foodBuilder = buildString {
                    append("new net.minecraft.item.Food.Builder().hunger($a0).saturation($sat)")
                    if (wolf == "true") append(".meat()")
                    if (foodAlwaysEdible) append(".setAlwaysEdible()")
                    append(".build()")
                }
                val propsExpr = buildString {
                    append("new net.minecraft.item.Item.Properties()")
                    effectiveProps.forEach { append('.').append(it) }
                    append(".food(").append(foodBuilder).append(')')
                }
                superStmt.setArguments(NodeList.nodeList(StaticJavaParser.parseExpression<Expression>(propsExpr)))
                changed = true
            } else if (parentCtorHasProps && superStmt != null && !superStmt.isThis) {
                val propsExpr = buildString {
                    append("new net.minecraft.item.Item.Properties()")
                    effectiveProps.forEach { append('.').append(it) }
                }
                if (superStmt.arguments.isEmpty()) {
                    superStmt.setArguments(NodeList.nodeList(StaticJavaParser.parseExpression<Expression>(propsExpr)))
                    changed = true
                } else if (isArmorItem && superStmt.arguments.size == 3) {
                    val origMat = superStmt.getArgument(0).toString()
                    val isEnumConstantRef = origMat.startsWith("ArmorMaterial.") ||
                        origMat.startsWith("ItemArmor.ArmorMaterial.") ||
                        origMat.startsWith("ArmorItem.ArmorMaterial.") ||
                        ('.' !in origMat && origMat.all { it.isUpperCase() || it == '_' } && ctor.parameters.none { it.nameAsString == origMat })
                    val matArg = if (isEnumConstantRef) {
                        StaticJavaParser.parseExpression<Expression>("net.minecraft.item.ArmorMaterial.${origMat.substringAfterLast('.')}")
                    } else {
                        superStmt.getArgument(0).clone()
                    }
                    val slotArg = superStmt.getArgument(2).clone()
                    val armorProps = buildString {
                        append("new net.minecraft.item.Item.Properties()")
                        effectiveProps.forEach { append('.').append(it) }
                        if (effectiveProps.none { it.startsWith("group(") }) {
                            append(".group(net.minecraft.item.ItemGroup.COMBAT)")
                        }
                    }
                    superStmt.setArguments(NodeList(matArg, slotArg, StaticJavaParser.parseExpression<Expression>(armorProps)))
                    changed = true
                } else if (isSwordItem && superStmt.arguments.size == 1) {
                    val matArg = superStmt.getArgument(0).clone()
                    superStmt.setArguments(NodeList(matArg, StaticJavaParser.parseExpression("3"), StaticJavaParser.parseExpression("-2.4F"), StaticJavaParser.parseExpression<Expression>(propsExpr)))
                    changed = true
                } else if (isPickaxeItem && superStmt.arguments.size == 1) {
                    val matArg = superStmt.getArgument(0).clone()
                    superStmt.setArguments(NodeList(matArg, StaticJavaParser.parseExpression("1"), StaticJavaParser.parseExpression("-2.8F"), StaticJavaParser.parseExpression<Expression>(propsExpr)))
                    changed = true
                } else if (isAxeItem && superStmt.arguments.size == 1) {
                    val matArg = superStmt.getArgument(0).clone()
                    superStmt.setArguments(NodeList(matArg, StaticJavaParser.parseExpression("6.0F"), StaticJavaParser.parseExpression("-3.1F"), StaticJavaParser.parseExpression<Expression>(propsExpr)))
                    changed = true
                } else if (isAxeItem && superStmt.arguments.size == 3) {
                    superStmt.addArgument(StaticJavaParser.parseExpression<Expression>(propsExpr))
                    changed = true
                } else if (isHoeItem && superStmt.arguments.size == 1) {
                    val matArg = superStmt.getArgument(0).clone()
                    superStmt.setArguments(NodeList(matArg, StaticJavaParser.parseExpression("0"), StaticJavaParser.parseExpression("-1.0F"), StaticJavaParser.parseExpression<Expression>(propsExpr)))
                    changed = true
                } else if (isShovelItem && superStmt.arguments.size == 1) {
                    val matArg = superStmt.getArgument(0).clone()
                    superStmt.setArguments(NodeList(matArg, StaticJavaParser.parseExpression("1.5F"), StaticJavaParser.parseExpression("-3.0F"), StaticJavaParser.parseExpression<Expression>(propsExpr)))
                    changed = true
                } else if (isMusicDisc && superStmt.arguments.size == 2) {
                    val soundArg = superStmt.getArgument(1).clone()
                    superStmt.setArguments(NodeList(StaticJavaParser.parseExpression("1"), soundArg, StaticJavaParser.parseExpression<Expression>(propsExpr)))
                    changed = true
                } else if (wasItemSeeds && superStmt.arguments.size == 2) {
                    superStmt.setArguments(NodeList(superStmt.getArgument(0).clone(), StaticJavaParser.parseExpression<Expression>(propsExpr)))
                    changed = true
                } else if (toRemove.isNotEmpty() || (isBlockItem && superStmt.arguments.size == 1)) {
                    val lastArgType = runCatching { superStmt.arguments.last().calculateResolvedType().describe() }.getOrNull()
                    if (lastArgType != "net.minecraft.item.Item.Properties" && lastArgType != "net.minecraft.item.Item\$Properties") {
                        superStmt.addArgument(StaticJavaParser.parseExpression(propsExpr))
                        changed = true
                    }
                }
            } else if (parentCtorHasProps && superStmt == null) {
                val propsExpr = buildString {
                    append("new net.minecraft.item.Item.Properties()")
                    effectiveProps.forEach { append('.').append(it) }
                }
                ctor.body.addStatement(0, StaticJavaParser.parseExplicitConstructorInvocationStmt("super($propsExpr);"))
                changed = true
            }
            if (toRemove.isNotEmpty()) {
                toRemove.forEach { it.remove() }
                changed = true
            }
            for (stmt in ctor.body.findAll(ExpressionStmt::class.java).toList()) {
                val expr = stmt.expression as? MethodCallExpr ?: continue
                if (expr.nameAsString in setOf("setCreativeTab", "setUnlocalizedName", "setTranslationKey") &&
                    expr.arguments.size == 1 && expr.scope.map { it is ThisExpr }.orElse(true)
                ) {
                    if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                    changed = true
                }
            }
            for (stmt in ctor.body.findAll(ExpressionStmt::class.java).toList()) {
                val expr = stmt.expression as? MethodCallExpr ?: continue
                if (expr.nameAsString != "addPropertyOverride" || expr.arguments.size != 2) continue
                val scope = expr.scope.orElse(null)
                if (scope != null && scope !is ThisExpr) continue
                val rlArg = expr.getArgument(0)
                val rawGetter = expr.getArgument(1)
                val getterArg = rawGetter as? ObjectCreationExpr
                val lambdaArg = rawGetter as? com.github.javaparser.ast.expr.LambdaExpr
                val applyMethod = getterArg?.anonymousClassBody?.orElse(null)
                    ?.filterIsInstance<MethodDeclaration>()
                    ?.firstOrNull { it.nameAsString == "apply" && it.parameters.size == 3 }
                if (applyMethod != null && applyMethod.body.isPresent) {
                    val p0 = applyMethod.getParameter(0).nameAsString
                    val p1 = applyMethod.getParameter(1).nameAsString
                    val p2 = applyMethod.getParameter(2).nameAsString
                    val bodyStr = applyMethod.body.get().toString()
                    val usedCtorParams = ctor.parameters.filter { cp ->
                        val n = cp.nameAsString
                        n !in setOf(p0, p1, p2) && (
                            rlArg.findAll(NameExpr::class.java).any { it.nameAsString == n } ||
                                applyMethod.body.get().findAll(NameExpr::class.java).any { it.nameAsString == n }
                            )
                    }
                    val helperName = "modporterRegisterProperty_${propHelperIdx++}"
                    val formalParams = usedCtorParams.joinToString(", ") { "${it.typeAsString} ${it.nameAsString}" }
                    val callArgs = usedCtorParams.joinToString(", ") { it.nameAsString }
                    propHelpersToAdd += """
                        @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
                        private void $helperName($formalParams) {
                            net.minecraft.item.ItemModelsProperties.registerProperty(this, $rlArg, new net.minecraft.item.IItemPropertyGetter() {
                                @Override
                                public float call(net.minecraft.item.ItemStack $p0, net.minecraft.client.world.ClientWorld $p1, net.minecraft.entity.LivingEntity $p2) $bodyStr
                            });
                        }
                    """.trimIndent()
                    val replacement = "net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> () -> this.$helperName($callArgs));"
                    stmt.replace(StaticJavaParser.parseStatement(replacement))
                    changed = true
                } else if (lambdaArg != null && lambdaArg.parameters.size == 3) {
                    val lamClone = lambdaArg.clone()
                    val paramNames = lamClone.parameters.map { it.nameAsString }.toSet()
                    if (lamClone.parameters.any { it.type is com.github.javaparser.ast.type.UnknownType }) {
                        lamClone.getParameter(0).setType("net.minecraft.item.ItemStack")
                        lamClone.getParameter(1).setType("net.minecraft.client.world.ClientWorld")
                        lamClone.getParameter(2).setType("net.minecraft.entity.LivingEntity")
                    } else if (lamClone.getParameter(1).typeAsString.substringAfterLast('.') == "World") {
                        lamClone.getParameter(1).setType("net.minecraft.client.world.ClientWorld")
                    }
                    val usedCtorParams = ctor.parameters.filter { cp ->
                        val n = cp.nameAsString
                        n !in paramNames && (
                            rlArg.findAll(NameExpr::class.java).any { it.nameAsString == n } ||
                                lamClone.body.findAll(NameExpr::class.java).any { it.nameAsString == n }
                            )
                    }
                    val helperName = "modporterRegisterProperty_${propHelperIdx++}"
                    val formalParams = usedCtorParams.joinToString(", ") { "${it.typeAsString} ${it.nameAsString}" }
                    val callArgs = usedCtorParams.joinToString(", ") { it.nameAsString }
                    propHelpersToAdd += """
                        @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
                        private void $helperName($formalParams) {
                            net.minecraft.item.ItemModelsProperties.registerProperty(this, $rlArg, $lamClone);
                        }
                    """.trimIndent()
                    val replacement = "net.minecraftforge.fml.DistExecutor.unsafeRunWhenOn(net.minecraftforge.api.distmarker.Dist.CLIENT, () -> () -> this.$helperName($callArgs));"
                    stmt.replace(StaticJavaParser.parseStatement(replacement))
                    changed = true
                }
            }
        }
        if (parentCtorHasProps && cls.constructors.isEmpty()) {
            val added = cls.addConstructor(Modifier.Keyword.PUBLIC)
            added.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(new net.minecraft.item.Item.Properties());"))
            changed = true
        }
        val clsUsesEnumSwitch = cls.findAll(com.github.javaparser.ast.stmt.SwitchStmt::class.java).isNotEmpty()
        for (ctor in cls.constructors) {
            for (param in ctor.parameters) {
                if (param.typeAsString in setOf("ArmorMaterial", "ItemArmor.ArmorMaterial", "ArmorItem.ArmorMaterial", "net.minecraft.item.ItemArmor.ArmorMaterial", "net.minecraft.item.ArmorMaterial")) {
                    val pName = param.nameAsString
                    val usesEnumMethods = ctor.body.findAll(MethodCallExpr::class.java).any {
                        it.scope.map { s -> s.toString() == pName }.orElse(false) && it.nameAsString in setOf("ordinal", "name")
                    }
                    if (!usesEnumMethods && !clsUsesEnumSwitch) {
                        param.setType("net.minecraft.item.IArmorMaterial")
                        changed = true
                    }
                }
            }
        }
        for (src in propHelpersToAdd) {
            cls.addMember(StaticJavaParser.parseBodyDeclaration(src))
            changed = true
        }

        if (isBlockItem) {
            val hasOwnBlockField = cls.fields.any { f -> f.variables.any { it.nameAsString == "block" } }
            for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                if (fa.nameAsString == "block" && fa.scope is ThisExpr && !hasOwnBlockField) {
                    val parent = fa.parentNode.orElse(null)
                    if (parent !is AssignExpr || parent.target !== fa) {
                        fa.replace(StaticJavaParser.parseExpression("this.getBlock()"))
                        changed = true
                    }
                }
            }
            if (!hasOwnBlockField) {
                for (ne in cls.findAll(NameExpr::class.java).toList()) {
                    if (ne.findCompilationUnit().isEmpty || ne.nameAsString != "block") continue
                    val p = ne.parentNode.orElse(null)
                    if (p is FieldAccessExpr && p.name === ne) continue
                    if (p is MethodCallExpr && p.name === ne) continue
                    if (p is AssignExpr && p.target === ne) continue
                    val encCallable = ne.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null)
                    val isStaticContext = (encCallable as? MethodDeclaration)?.isStatic == true
                    val inExplicitCtor = ne.findAncestor(ExplicitConstructorInvocationStmt::class.java).isPresent
                    val shadowed = encCallable?.parameters?.any { it.nameAsString == "block" } == true ||
                        encCallable?.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)?.any { it.nameAsString == "block" } == true
                    if (!shadowed && !isStaticContext && !inExplicitCtor) {
                        ne.replace(StaticJavaParser.parseExpression("this.getBlock()"))
                        changed = true
                    }
                }
            }
            for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                if (call.nameAsString == "placeBlockAt" && call.arguments.size == 9) {
                    val stack = call.getArgument(0)
                    val pl = call.getArgument(1)
                    val w = call.getArgument(2)
                    val pos = call.getArgument(3)
                    val side = call.getArgument(4)
                    val hx = call.getArgument(5)
                    val hy = call.getArgument(6)
                    val hz = call.getArgument(7)
                    val state = call.getArgument(8)
                    val brt = "new net.minecraft.util.math.BlockRayTraceResult(new net.minecraft.util.math.vector.Vector3d(($pos).getX() + ($hx), ($pos).getY() + ($hy), ($pos).getZ() + ($hz)), $side, $pos, false)"
                    call.replace(StaticJavaParser.parseExpression("this.placeBlock(new net.minecraft.item.BlockItemUseContext(new net.minecraft.item.ItemUseContext($w, $pl, net.minecraft.util.Hand.MAIN_HAND, $stack, $brt)), $state)"))
                    changed = true
                }
            }
        }
        // Strip removed super.onFoodEaten(...) when direct superclass doesn't define onFoodEaten
        if (wasItemFood || isDirectVanillaItemParent) {
            for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
                val c = stmt.expression as? MethodCallExpr ?: continue
                if (c.nameAsString == "onFoodEaten" && c.scope.map { it.toString() == "super" }.orElse(false)) {
                    if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                    changed = true
                }
            }
        }

        for (ne in cls.findAll(NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty) continue
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            if (ne.nameAsString == "itemRand") {
                ne.setName("random")
                changed = true
            }
        }
        val removedItemOverrides = setOf(
            "getMetadata", "onFoodEaten", "getItemBurnTime", "hasOverlay", "canPlaceBlockOnSide",
            "isFull3D", "getShareTag", "hasCustomProperties", "placeBlockAt", "getCreativeTab",
            "getUnlocalizedNameInefficiently", "getHealAmount", "getSaturationModifier",
            "shouldRotateAroundWhenRendering", "getMapData", "createMapDataPacket", "isArrow",
            "onFillBucket",
        )
        val hasOwnGetMetadata = cls.methods.any { it.nameAsString == "getMetadata" && it.parameters.size == 1 && !it.annotations.any { a -> a.nameAsString == "Override" } }
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (!hasOwnGetMetadata && call.nameAsString == "getMetadata" && call.arguments.size == 1 &&
                call.scope.map { it is ThisExpr || it.toString() == "super" }.orElse(true) &&
                call.arguments[0].toString() != "stack" && call.arguments[0].toString() != "itemstack"
            ) {
                // Only unwrap when inside same Item class and arg is damage int expression
                val a0Str = call.getArgument(0).toString()
                if ("getDamage" in a0Str || "getItemDamage" in a0Str || "meta" in a0Str.lowercase() || call.getArgument(0).isIntegerLiteralExpr) {
                    call.replace(call.getArgument(0).clone())
                    changed = true
                }
            }
        }
        for (method in cls.methods) {
            if ((method.nameAsString in removedItemOverrides || (method.nameAsString == "isRepairable" && method.parameters.isEmpty())) &&
                method.annotations.removeIf { it.nameAsString == "Override" }
            ) {
                changed = true
            }
            when (method.nameAsString) {
                "getItemUseAction" -> {
                    method.setName("getUseAction")
                    changed = true
                }
                "setDamage" -> if (compatPkg != null && !method.isStatic && method.parameters.size == 2 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') == "ItemStack" &&
                    method.getParameter(1).typeAsString == "int" &&
                    method.typeAsString == "void"
                ) {
                    method.body.ifPresent { body ->
                        if ("enterItemSetDamage(" !in body.toString()) {
                            val pStack = method.getParameter(0).nameAsString
                            val pDamage = method.getParameter(1).nameAsString
                            val ownerClass = cls.nameAsString
                            val origStmts = body.statements.map { it.clone() }
                            body.statements.clear()
                            body.addStatement(
                                StaticJavaParser.parseStatement(
                                    "if (!$compatPkg.ModporterLegacyWorldCompat.enterItemSetDamage($ownerClass.class, $pStack)) { super.setDamage($pStack, $pDamage); return; }"
                                )
                            )
                            val tryStmt = com.github.javaparser.ast.stmt.TryStmt()
                            val tryBlk = BlockStmt()
                            origStmts.forEach { tryBlk.addStatement(it) }
                            val finBlk = BlockStmt()
                            finBlk.addStatement(
                                StaticJavaParser.parseStatement(
                                    "$compatPkg.ModporterLegacyWorldCompat.exitItemSetDamage($ownerClass.class, $pStack);"
                                )
                            )
                            tryStmt.setTryBlock(tryBlk)
                            tryStmt.setFinallyBlock(finBlk)
                            body.addStatement(tryStmt)
                            onNeedsWorldCompat?.invoke()
                            changed = true
                        }
                    }
                }
                "itemInteractionForEntity" -> if (method.parameters.size == 4 && method.typeAsString == "boolean") {
                    method.setType("net.minecraft.util.ActionResultType")
                    method.body.ifPresent { body ->
                        for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                            val expr = ret.expression.orElse(null) ?: continue
                            when (expr.toString().trim()) {
                                "true" -> ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.ActionResultType.SUCCESS"))
                                "false" -> ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.ActionResultType.PASS"))
                                else -> ret.setExpression(StaticJavaParser.parseExpression("(($expr) ? net.minecraft.util.ActionResultType.SUCCESS : net.minecraft.util.ActionResultType.PASS)"))
                            }
                        }
                    }
                    changed = true
                }
                "onItemUse" -> if (method.parameters.size == 8) {
                    val pPlayer = method.getParameter(0).nameAsString
                    val pWorld = method.getParameter(1).nameAsString
                    val pPos = method.getParameter(2).nameAsString
                    val pHand = method.getParameter(3).nameAsString
                    val pSide = method.getParameter(4).nameAsString
                    val pHx = method.getParameter(5).nameAsString
                    val pHy = method.getParameter(6).nameAsString
                    val pHz = method.getParameter(7).nameAsString
                    method.setType("net.minecraft.util.ActionResultType")
                    method.parameters.clear()
                    method.addParameter("net.minecraft.item.ItemUseContext", "context")
                    method.body.ifPresent { body ->
                        val refs = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                        val stmts = mutableListOf<String>()
                        if (pPlayer in refs) stmts += "net.minecraft.entity.player.PlayerEntity $pPlayer = context.getPlayer();"
                        if (pWorld in refs) stmts += "net.minecraft.world.World $pWorld = context.getWorld();"
                        if (pPos in refs) stmts += "net.minecraft.util.math.BlockPos $pPos = context.getPos();"
                        if (pHand in refs) stmts += "net.minecraft.util.Hand $pHand = context.getHand();"
                        if (pSide in refs) stmts += "net.minecraft.util.Direction $pSide = context.getFace();"
                        if (pHx in refs) stmts += "float $pHx = (float) (context.getHitVec().x - context.getPos().getX());"
                        if (pHy in refs) stmts += "float $pHy = (float) (context.getHitVec().y - context.getPos().getY());"
                        if (pHz in refs) stmts += "float $pHz = (float) (context.getHitVec().z - context.getPos().getZ());"
                        stmts.reversed().forEach { body.addStatement(0, StaticJavaParser.parseStatement(it)) }
                    }
                    changed = true
                }
                "onItemUseFirst" -> if (method.parameters.size == 8) {
                    val pPlayer = method.getParameter(0).nameAsString
                    val pWorld = method.getParameter(1).nameAsString
                    val pPos = method.getParameter(2).nameAsString
                    val pSide = method.getParameter(3).nameAsString
                    val pHx = method.getParameter(4).nameAsString
                    val pHy = method.getParameter(5).nameAsString
                    val pHz = method.getParameter(6).nameAsString
                    val pHand = method.getParameter(7).nameAsString
                    method.setType("net.minecraft.util.ActionResultType")
                    method.parameters.clear()
                    method.addParameter("net.minecraft.item.ItemStack", "modporterStack")
                    method.addParameter("net.minecraft.item.ItemUseContext", "context")
                    method.body.ifPresent { body ->
                        val refs = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                        val stmts = mutableListOf<String>()
                        if (pPlayer in refs) stmts += "net.minecraft.entity.player.PlayerEntity $pPlayer = context.getPlayer();"
                        if (pWorld in refs) stmts += "net.minecraft.world.World $pWorld = context.getWorld();"
                        if (pPos in refs) stmts += "net.minecraft.util.math.BlockPos $pPos = context.getPos();"
                        if (pHand in refs) stmts += "net.minecraft.util.Hand $pHand = context.getHand();"
                        if (pSide in refs) stmts += "net.minecraft.util.Direction $pSide = context.getFace();"
                        if (pHx in refs) stmts += "float $pHx = (float) (context.getHitVec().x - context.getPos().getX());"
                        if (pHy in refs) stmts += "float $pHy = (float) (context.getHitVec().y - context.getPos().getY());"
                        if (pHz in refs) stmts += "float $pHz = (float) (context.getHitVec().z - context.getPos().getZ());"
                        stmts.reversed().forEach { body.addStatement(0, StaticJavaParser.parseStatement(it)) }
                    }
                    changed = true
                }
                "doesSneakBypassUse" -> if (method.parameters.size == 4) {
                    method.getParameter(0).setType("net.minecraft.item.ItemStack")
                    method.getParameter(1).setType("net.minecraft.world.IWorldReader")
                    method.getParameter(2).setType("net.minecraft.util.math.BlockPos")
                    method.getParameter(3).setType("net.minecraft.entity.player.PlayerEntity")
                    changed = true
                }
                "isValidArmor" -> if (method.parameters.size == 3) {
                    method.setName("canEquip")
                    changed = true
                }
                "getArmorModel" -> if (method.parameters.size == 4) {
                    if (method.typeParameters.isEmpty()) {
                        method.addTypeParameter("A extends net.minecraft.client.renderer.entity.model.BipedModel<?>")
                    }
                    method.setType("A")
                    method.getParameter(2).setType("net.minecraft.inventory.EquipmentSlotType")
                    method.getParameter(3).setType("A")
                    val modelParamName = method.getParameter(3).nameAsString
                    method.body.ifPresent { body ->
                        for (assign in body.findAll(AssignExpr::class.java).toList()) {
                            if (assign.operator == AssignExpr.Operator.ASSIGN &&
                                assign.target.toString() == modelParamName &&
                                assign.value.toString() != "null" &&
                                assign.value !is com.github.javaparser.ast.expr.CastExpr
                            ) {
                                assign.setValue(StaticJavaParser.parseExpression("(A) (${assign.value})"))
                            }
                        }
                        for (fa in body.findAll(FieldAccessExpr::class.java).toList()) {
                            if (fa.nameAsString == "isRiding" && fa.scope.toString() == modelParamName) {
                                fa.setName("isSitting")
                            }
                        }
                        for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                            val expr = ret.expression.orElse(null) ?: continue
                            if (expr.toString() != "null" && !expr.isCastExpr) {
                                ret.setExpression(StaticJavaParser.parseExpression("(A) ($expr)"))
                            }
                        }
                    }
                    changed = true
                }
                "renderHelmetOverlay" -> if (method.parameters.size == 4 &&
                    method.getParameter(2).typeAsString.substringAfterLast('.') == "ScaledResolution"
                ) {
                    val resParam = method.getParameter(2)
                    val resType = resParam.type.clone()
                    val resName = resParam.nameAsString
                    val p0 = method.getParameter(0).clone()
                    val p1 = method.getParameter(1).clone()
                    val p3 = method.getParameter(3).clone()
                    method.parameters.clear()
                    method.addParameter(p0)
                    method.addParameter(p1)
                    method.addParameter("int", "modporterWidth")
                    method.addParameter("int", "modporterHeight")
                    method.addParameter(p3)
                    method.body.ifPresent { body ->
                        body.addStatement(0, StaticJavaParser.parseStatement("final $resType $resName = new $resType(net.minecraft.client.Minecraft.getInstance());"))
                    }
                    changed = true
                }
                "getSubItems" -> if (method.parameters.size == 2) {
                    method.setName("fillItemGroup")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "getSubItems" && it.arguments.size == 2 }
                        .forEach { it.setName("fillItemGroup") }
                    changed = true
                }
                "onItemRightClick" -> {
                    if (method.parameters.size == 3) {
                        method.setType("net.minecraft.util.ActionResult<net.minecraft.item.ItemStack>")
                        method.getParameter(0).setType("net.minecraft.world.World")
                        method.getParameter(1).setType("net.minecraft.entity.player.PlayerEntity")
                        method.getParameter(2).setType("net.minecraft.util.Hand")
                        changed = true
                    }
                }
                "addInformation" -> {
                    if (method.parameters.size == 4) {
                        val listName = method.getParameter(2).nameAsString
                        method.getParameter(0).setType("net.minecraft.item.ItemStack")
                        method.getParameter(1).setType("net.minecraft.world.World")
                        method.getParameter(2).setType("java.util.List<net.minecraft.util.text.ITextComponent>")
                        method.getParameter(3).setType("net.minecraft.client.util.ITooltipFlag")
                        val calledHelpers = mutableMapOf<String, MutableSet<Int>>()
                        method.body.ifPresent { body ->
                            for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                                if (c.nameAsString == "add" && c.arguments.size == 1 && c.scope.map { it.toString() == listName }.orElse(false)) {
                                    val arg = c.getArgument(0)
                                    val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                                    val argStr = arg.toString()
                                    val isConcat = arg is com.github.javaparser.ast.expr.BinaryExpr &&
                                        arg.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS
                                    if (isConcat || aType == "java.lang.String" || (aType != "net.minecraft.util.text.ITextComponent" && ("TextComponent" !in argStr || ".getString()" in argStr))) {
                                        c.setArgument(0, StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($argStr)"))
                                    }
                                } else if (c.nameAsString == "addAll" && c.arguments.size == 1 && c.scope.map { it.toString() == listName }.orElse(false)) {
                                    val argStr = c.getArgument(0).toString()
                                    if ("ITextComponent" !in argStr && ("StringTextComponent" !in argStr || ".getString()" in argStr)) {
                                        c.setArgument(0, StaticJavaParser.parseExpression("($argStr).stream().map(modporterLine -> new net.minecraft.util.text.StringTextComponent(String.valueOf(modporterLine))).collect(java.util.stream.Collectors.toList())"))
                                    }
                                } else if (!c.scope.isPresent) {
                                    c.arguments.forEachIndexed { idx, arg ->
                                        if (arg.toString() == listName) {
                                            calledHelpers.getOrPut(c.nameAsString) { mutableSetOf() } += idx
                                        }
                                    }
                                } else if (c.nameAsString != "addInformation" && compatPkg != null) {
                                    val strParamIdxs = projectStringListParamMethods[c.nameAsString to c.arguments.size]
                                    if (strParamIdxs != null) {
                                        for (idx in strParamIdxs) {
                                            if (idx < c.arguments.size && c.getArgument(idx).toString() == listName && "asStringTooltipList(" !in c.getArgument(idx).toString()) {
                                                c.setArgument(idx, StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.asStringTooltipList($listName)"))
                                                onNeedsWorldCompat?.invoke()
                                            }
                                        }
                                    }
                                }
                            }
                            prependPreSetupCapabilityGuards(method, body)
                        }
                        for (helper in cls.methods) {
                            val paramIndices = calledHelpers[helper.nameAsString] ?: continue
                            for (idx in paramIndices) {
                                val hp = helper.parameters.getOrNull(idx) ?: continue
                                if ("List<String>" in hp.typeAsString || "List<java.lang.String>" in hp.typeAsString) {
                                    hp.setType("java.util.List<net.minecraft.util.text.ITextComponent>")
                                    val hParam = hp.nameAsString
                                    helper.body.ifPresent { hb ->
                                        for (c in hb.findAll(MethodCallExpr::class.java).toList()) {
                                            if (c.nameAsString == "add" && c.arguments.size == 1 && c.scope.map { it.toString() == hParam }.orElse(false)) {
                                                val a = c.getArgument(0)
                                                val aStr = a.toString()
                                                val isConcat = a is com.github.javaparser.ast.expr.BinaryExpr &&
                                                    a.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.PLUS
                                                if (isConcat || "TextComponent" !in aStr || aStr.trimEnd(')').endsWith(".getString()")) {
                                                    c.setArgument(0, StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($aStr)"))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        changed = true
                    }
                }
                "onUpdate" -> if (method.parameters.size == 5 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') == "ItemStack" &&
                    method.getParameter(1).typeAsString.substringAfterLast('.') == "World"
                ) {
                    method.setName("inventoryTick")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onUpdate" && it.arguments.size == 5 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("inventoryTick") }
                    changed = true
                }
                "onArmorTick" -> if (method.parameters.size == 3 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') == "World"
                ) {
                    val p0 = method.getParameter(0).clone()
                    val p1 = method.getParameter(1).clone()
                    val p2 = method.getParameter(2).clone()
                    method.parameters.clear()
                    method.addParameter(p2)
                    method.addParameter(p0)
                    method.addParameter(p1)
                    changed = true
                }
                "getMaxItemUseDuration" -> if (method.parameters.size == 1) {
                    method.setName("getUseDuration")
                    changed = true
                }
                "onEntitySwing" -> if (method.parameters.size == 2 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') != "ItemStack"
                ) {
                    val p0 = method.getParameter(0).clone()
                    val p1 = method.getParameter(1).clone()
                    method.parameters.clear()
                    method.addParameter(p1)
                    method.addParameter(p0)
                    changed = true
                }
                "onEntityItemUpdate" -> if (method.parameters.size == 1) {
                    method.parameters.add(0, com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("net.minecraft.item.ItemStack"), "modporterStack"))
                    changed = true
                }
                "getColor" -> if (method.parameters.size == 1 && !usesDyeableArmorContract && !superNames.any { "Dyeable" in it }) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) {
                        changed = true
                    }
                }
                "getUnlocalizedName" -> {
                    method.setName("getTranslationKey")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "getUnlocalizedName" && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("getTranslationKey") }
                    changed = true
                }
                "getItemStackDisplayName" -> if (method.parameters.size == 1) {
                    method.setName("getDisplayName")
                    method.setType("net.minecraft.util.text.ITextComponent")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "getUnlocalizedNameInefficiently" }
                        .forEach { it.setName("getTranslationKey") }
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "getItemStackDisplayName" && it.arguments.size == 1 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .toList()
                        .forEach { sup -> sup.replace(StaticJavaParser.parseExpression("super.getDisplayName(${sup.getArgument(0)}).getString()")) }
                    method.findAll(ReturnStmt::class.java).toList().forEach { ret ->
                        ret.expression.ifPresent { expr ->
                            val exprStr = expr.toString()
                            if ("TextComponent" !in exprStr || ".getString()" in exprStr || expr is com.github.javaparser.ast.expr.BinaryExpr) {
                                ret.setExpression(StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($expr)"))
                            }
                        }
                    }
                    changed = true
                }
                "canDestroyBlockInCreative", "getRecordNameLocal", "getForgeRarity" -> {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getContainerItem" -> if (method.parameters.isEmpty()) {
                    method.annotations.removeIf { it.nameAsString == "Override" }
                    method.setName("getLegacyContainerItem")
                    changed = true
                }
                "getItemAttributeModifiers", "getAttributeModifiers" -> {
                    if (method.nameAsString == "getItemAttributeModifiers" && method.parameters.size == 1) {
                        method.setName("getAttributeModifiers")
                        changed = true
                    }
                    if (isLegacyAttributeModifierMultimapMethod(method)) {
                        upgradeAttributeModifierMultimapMethod(method)
                        changed = true
                    }
                    for (supCall in method.findAll(MethodCallExpr::class.java).toList()) {
                        if (supCall.nameAsString !in setOf("getItemAttributeModifiers", "getAttributeModifiers") ||
                            supCall.arguments.size !in setOf(1, 2) ||
                            !supCall.scope.map { it is com.github.javaparser.ast.expr.SuperExpr }.orElse(false)
                        ) continue
                        if (supCall.nameAsString == "getItemAttributeModifiers") {
                            supCall.setName("getAttributeModifiers")
                            changed = true
                        }
                        val parentCall = supCall.parentNode.orElse(null) as? MethodCallExpr
                        val alreadyMutableCopy = parentCall != null &&
                            parentCall.nameAsString == "create" &&
                            parentCall.scope.map { it.toString().endsWith("HashMultimap") }.orElse(false)
                        if (!alreadyMutableCopy) {
                            supCall.replace(StaticJavaParser.parseExpression("com.google.common.collect.HashMultimap.create($supCall)"))
                            changed = true
                        }
                    }
                }
                else -> {
                    if (isLegacyAttributeModifierMultimapMethod(method)) {
                        upgradeAttributeModifierMultimapMethod(method)
                        changed = true
                    }
                }
            }
            // Rewrite `this.rayTrace`, `isInCreativeTab`, `getMetadata(int)` inside Item methods
            for (call in method.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString == "rayTrace" && call.arguments.size == 3) {
                    val fluidArg = call.getArgument(2).toString()
                    val fluidMode = if (fluidArg == "true") {
                        "net.minecraft.util.math.RayTraceContext.FluidMode.SOURCE_ONLY"
                    } else {
                        "net.minecraft.util.math.RayTraceContext.FluidMode.NONE"
                    }
                    call.setArgument(2, StaticJavaParser.parseExpression(fluidMode))
                    call.scope.ifPresent { if (it is ThisExpr) call.removeScope() }
                    changed = true
                } else if (call.nameAsString == "getUnlocalizedNameInefficiently") {
                    call.setName("getTranslationKey")
                    changed = true
                } else if (call.nameAsString == "getItemStackDisplayName" && call.arguments.size == 1 &&
                    call.scope.map { it is ThisExpr || it is com.github.javaparser.ast.expr.SuperExpr }.orElse(true) &&
                    cls.methods.none { it.nameAsString == "getItemStackDisplayName" && it.parameters.size == 1 }
                ) {
                    val prefix = call.scope.map { "$it." }.orElse("this.")
                    call.replace(StaticJavaParser.parseExpression("${prefix}getDisplayName(${call.getArgument(0)}).getString()"))
                    changed = true
                } else if (call.nameAsString == "isInCreativeTab" && call.arguments.size == 1) {
                    call.setName("isInGroup")
                    changed = true
                } else if (call.nameAsString == "getMetadata" && call.arguments.size == 1 && !call.scope.isPresent) {
                    call.replace(StaticJavaParser.parseExpression("0"))
                    changed = true
                } else if (call.nameAsString == "getNameForObject" && call.arguments.size == 1 &&
                    call.scope.orElse(null)?.toString() in setOf("REGISTRY", "this.REGISTRY")
                ) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(${call.getArgument(0)})"))
                    changed = true
                } else if (call.nameAsString == "findAmmo" && call.arguments.size == 1 &&
                    (!call.scope.isPresent || call.scope.get() is ThisExpr) &&
                    cls.methods.none { it.nameAsString == "findAmmo" && it.parameters.size == 1 }
                ) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).findAmmo(new net.minecraft.item.ItemStack(this))"))
                    changed = true
                } else if (call.nameAsString == "getNameForObject" && call.arguments.size == 1 &&
                    call.scope.map { it.toString() in setOf("REGISTRY", "this.REGISTRY") }.orElse(false)
                ) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(${call.getArgument(0)})"))
                    changed = true
                }
            }
        }
        if (isArmorItem && cls.fields.none { f -> f.variables.any { it.nameAsString == "armorType" } }) {
            for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.scope is ThisExpr && fa.nameAsString == "armorType") {
                    fa.setName("slot")
                    changed = true
                }
            }
            for (ne in cls.findAll(NameExpr::class.java).toList()) {
                if (ne.nameAsString != "armorType") continue
                val p = ne.parentNode.orElse(null)
                if ((p is MethodCallExpr && p.name === ne) || (p is FieldAccessExpr && p.name === ne)) continue
                val shadowed = ne.findAncestor(MethodDeclaration::class.java).orElse(null)?.let { md ->
                    md.parameters.any { it.nameAsString == "armorType" } ||
                        md.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == "armorType" }
                } == true
                if (!shadowed) {
                    ne.setName("slot")
                    changed = true
                }
            }
        }
        val directExtendsBlockNamed = cls.extendedTypes.any {
            it.nameAsString in setOf("ItemSeeds", "BlockNamedItem", "ItemSeedFood", "ItemBlockSpecial") ||
                it.nameWithScope in setOf(
                    "net.minecraft.item.ItemSeeds",
                    "net.minecraft.item.BlockNamedItem",
                    "net.minecraft.item.ItemSeedFood",
                    "net.minecraft.item.ItemBlockSpecial",
                )
        }
        val directExtendsBlockItem = cls.extendedTypes.any {
            it.nameAsString in setOf("ItemBlock", "BlockItem", "TallBlockItem") ||
                it.nameWithScope in setOf(
                    "net.minecraft.item.ItemBlock",
                    "net.minecraft.item.BlockItem",
                    "net.minecraft.item.TallBlockItem",
                )
        }
        val hasNullSuperBlockArg = cls.constructors.any { ctor ->
            val firstSuper = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            firstSuper != null && !firstSuper.isThis && firstSuper.arguments.firstOrNull()?.isNullLiteralExpr == true
        }
        if (!cls.isInterface && (directExtendsBlockNamed || ((isBlockItem || directExtendsBlockItem) && hasNullSuperBlockArg))) {
            val existingFill = cls.methods.firstOrNull { it.nameAsString == "fillItemGroup" && it.parameters.size == 2 }
            if (existingFill == null) {
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        """
                        @Override
                        public void fillItemGroup(net.minecraft.item.ItemGroup group, net.minecraft.util.NonNullList<net.minecraft.item.ItemStack> items) {
                            if (this.getBlock() == null) {
                                if (this.isInGroup(group)) {
                                    items.add(new net.minecraft.item.ItemStack(this));
                                }
                                return;
                            }
                            super.fillItemGroup(group, items);
                        }
                        """.trimIndent(),
                    ),
                )
                changed = true
            } else {
                existingFill.body.ifPresent { body ->
                    for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                        val call = stmt.expression as? MethodCallExpr ?: continue
                        if (call.nameAsString == "fillItemGroup" &&
                            call.arguments.size == 2 &&
                            call.scope.orElse(null) is SuperExpr &&
                            !stmt.findAncestor(IfStmt::class.java).map { "getBlock()" in it.condition.toString() }.orElse(false)
                        ) {
                            stmt.replace(
                                StaticJavaParser.parseStatement(
                                    """
                                    if (this.getBlock() == null) {
                                        if (this.isInGroup(${call.getArgument(0)})) {
                                            (${call.getArgument(1)}).add(new net.minecraft.item.ItemStack(this));
                                        }
                                    } else {
                                        $call;
                                    }
                                    """.trimIndent(),
                                ),
                            )
                            changed = true
                        }
                    }
                }
            }
            val existingInfo = cls.methods.firstOrNull { it.nameAsString == "addInformation" && it.parameters.size == 4 }
            if (existingInfo == null) {
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        """
                        @Override
                        @net.minecraftforge.api.distmarker.OnlyIn(net.minecraftforge.api.distmarker.Dist.CLIENT)
                        public void addInformation(net.minecraft.item.ItemStack stack, @javax.annotation.Nullable net.minecraft.world.World worldIn, java.util.List<net.minecraft.util.text.ITextComponent> tooltip, net.minecraft.client.util.ITooltipFlag flagIn) {
                            if (this.getBlock() == null) {
                                return;
                            }
                            super.addInformation(stack, worldIn, tooltip, flagIn);
                        }
                        """.trimIndent(),
                    ),
                )
                changed = true
            } else {
                existingInfo.body.ifPresent { body ->
                    for (stmt in body.findAll(ExpressionStmt::class.java).toList()) {
                        val call = stmt.expression as? MethodCallExpr ?: continue
                        if (call.nameAsString == "addInformation" &&
                            call.arguments.size == 4 &&
                            call.scope.orElse(null) is SuperExpr &&
                            !stmt.findAncestor(IfStmt::class.java).map { "getBlock()" in it.condition.toString() }.orElse(false)
                        ) {
                            stmt.replace(
                                StaticJavaParser.parseStatement(
                                    """
                                    if (this.getBlock() != null) {
                                        $call;
                                    }
                                    """.trimIndent(),
                                ),
                            )
                            changed = true
                        }
                    }
                }
            }
            if (cls.methods.none { it.nameAsString == "addToBlockToItemMap" && it.parameters.size == 2 }) {
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        """
                        @Override
                        public void addToBlockToItemMap(java.util.Map<net.minecraft.block.Block, net.minecraft.item.Item> blockToItemMap, net.minecraft.item.Item itemIn) {
                            if (this.getBlock() == null) {
                                return;
                            }
                            super.addToBlockToItemMap(blockToItemMap, itemIn);
                        }
                        """.trimIndent(),
                    ),
                )
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "removeFromBlockToItemMap" && it.parameters.size == 2 }) {
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        """
                        @Override
                        public void removeFromBlockToItemMap(java.util.Map<net.minecraft.block.Block, net.minecraft.item.Item> blockToItemMap, net.minecraft.item.Item itemIn) {
                            if (this.getBlock() == null) {
                                return;
                            }
                            super.removeFromBlockToItemMap(blockToItemMap, itemIn);
                        }
                        """.trimIndent(),
                    ),
                )
                changed = true
            }
            if (!directExtendsBlockNamed && hasNullSuperBlockArg && cls.methods.none { it.nameAsString == "getTranslationKey" && it.parameters.isEmpty() }) {
                cls.addMember(
                    StaticJavaParser.parseBodyDeclaration(
                        """
                        @Override
                        public String getTranslationKey() {
                            return this.getBlock() == null ? this.getDefaultTranslationKey() : super.getTranslationKey();
                        }
                        """.trimIndent(),
                    ),
                )
                changed = true
            }
        }
        return changed
    }

    /** The 1.16 chunk reader loads NBT before assigning a world, then calls validate.
     * Move only the dependent read, leaving the base coordinates and other state alone. */
    private fun deferWorldBoundTileRead(cls: ClassOrInterfaceDeclaration): Boolean {
        val create = cls.methods.singleOrNull { it.nameAsString == "setWorldCreate" && it.parameters.size == 1 &&
            it.getParameter(0).typeAsString.substringAfterLast('.') == "World" && !it.isStatic } ?: return false
        val bind = create.body.orElse(null)?.statements?.singleOrNull()?.takeIf { it.isExpressionStmt }
            ?.asExpressionStmt()?.expression as? MethodCallExpr ?: return false
        if (bind.scope.isPresent || bind.arguments.size != 1 || bind.getArgument(0).toString() != create.getParameter(0).nameAsString) return false
        val validate = cls.methods.singleOrNull { it.nameAsString == "validate" && it.parameters.isEmpty() && !it.isStatic } ?: return false
        val setup = validate.body.orElse(null) ?: return false
        if (setup.statements.map { it.toString() } != listOf("super.validate();", "${bind.nameAsString}(world);")) return false
        val initialize = cls.methods.singleOrNull { it.nameAsString == bind.nameAsString && it.parameters.size == 1 &&
            it.isPrivate && !it.isStatic && it.getParameter(0).typeAsString.substringAfterLast('.') == "World" } ?: return false
        val read = cls.methods.singleOrNull { it.nameAsString == "read" && it.parameters.size == 2 &&
            it.getParameter(0).typeAsString == "net.minecraft.block.BlockState" && it.getParameter(1).typeAsString == "net.minecraft.nbt.CompoundNBT" } ?: return false
        val body = read.body.orElse(null) ?: return false
        val tag = read.getParameter(1).nameAsString
        if (body.statements.size != 2 || body.statements[0].toString() != "super.read(state, $tag);" ||
            !body.statements[1].isExpressionStmt) return false
        val load = body.statements[1].asExpressionStmt().expression as? MethodCallExpr ?: return false
        val access = load.scope.orElse(null) as? MethodCallExpr ?: return false
        if (access.scope.isPresent || access.arguments.isNotEmpty() || load.arguments.size != 1 ||
            load.getArgument(0).toString() != tag) return false
        val getter = cls.methods.singleOrNull { it.nameAsString == access.nameAsString && it.parameters.isEmpty() } ?: return false
        val returned = getter.body.orElse(null)?.statements?.lastOrNull()?.takeIf { it.isReturnStmt }
            ?.asReturnStmt()?.expression?.orElse(null) as? NameExpr ?: return false
        val field = returned.nameAsString
        if (cls.fields.none { f -> !f.isStatic && f.variables.any { it.nameAsString == field && !it.initializer.isPresent } } ||
            initialize.findAll(AssignExpr::class.java).none { it.target.toString() == "this.$field" } ||
            cls.toString().contains("modporterPendingRead")) return false
        cls.addMember(StaticJavaParser.parseBodyDeclaration("private net.minecraft.nbt.CompoundNBT modporterPendingRead;"))
        body.statements[1].replace(StaticJavaParser.parseStatement(
            "if (this.$field == null && this.world == null) { this.modporterPendingRead = $tag.copy(); } else { $load; }"))
        setup.addStatement(StaticJavaParser.parseStatement("""
            if (this.modporterPendingRead != null) {
                $access.${load.nameAsString}(this.modporterPendingRead);
                this.modporterPendingRead = null;
            }
        """.trimIndent()))
        return true
    }

    private fun rewriteTileEntityClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        projectTileFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val teName = cls.nameAsString
        val directSuperFqn = cls.extendedTypes.firstOrNull()?.let { resolveTypeFqn(cu, it) }
        val extendsProjectTile = directSuperFqn != null && directSuperFqn in projectTileFqns
        val hasUninitializedFinalFields = cls.fields.any { f ->
            !f.isStatic && f.isFinal && f.variables.any { !it.initializer.isPresent }
        }
        if (cls.fields.none { it.variables.any { v -> v.nameAsString == "TYPE" } }) {
            cls.addField("net.minecraft.tileentity.TileEntityType<$teName>", "TYPE", Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
            changed = true
        }
        if (!cls.isAbstract && cls.methods.none { it.nameAsString == "getType" && it.parameters.isEmpty() }) {
            val getTypeMethod = cls.addMethod("getType", Modifier.Keyword.PUBLIC)
            getTypeMethod.addAnnotation("Override")
            getTypeMethod.setType("net.minecraft.tileentity.TileEntityType<?>")
            getTypeMethod.setBody(StaticJavaParser.parseBlock("{ return TYPE != null ? TYPE : super.getType(); }"))
            changed = true
        }
        val directSuperSimple = cls.extendedTypes.firstOrNull()?.nameAsString?.substringAfterLast('.')
        val zeroArgOnlySuperTe = directSuperSimple in setOf(
            "TileEntityHopper", "HopperTileEntity",
            "TileEntityFurnace", "FurnaceTileEntity",
            "TileEntityBrewingStand", "BrewingStandTileEntity",
            "TileEntityEnderChest", "EnderChestTileEntity",
            "TileEntityBeacon", "BeaconTileEntity",
            "TileEntitySign", "SignTileEntity",
            "TileEntityBed", "BedTileEntity",
        )
        if (directSuperSimple in setOf(
                "TileEntityHopper", "HopperTileEntity",
                "TileEntityChest", "ChestTileEntity",
                "TileEntityFurnace", "FurnaceTileEntity",
                "TileEntityBrewingStand", "BrewingStandTileEntity",
                "TileEntityBeacon", "BeaconTileEntity",
                "TileEntityLockable", "TileEntityLockableLoot", "LockableTileEntity", "LockableLootTileEntity",
            )
        ) {
            for (m in cls.methods) {
                if (m.nameAsString == "getName" && m.parameters.isEmpty() && m.typeAsString.substringAfterLast('.') == "String") {
                    m.setType("net.minecraft.util.text.ITextComponent")
                    m.body.ifPresent { b ->
                        for (ret in b.findAll(com.github.javaparser.ast.stmt.ReturnStmt::class.java).toList()) {
                            val expr = ret.expression.orElse(null) ?: continue
                            if (!expr.isNullLiteralExpr && "TextComponent" !in expr.toString()) {
                                ret.setExpression(StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($expr)"))
                            }
                        }
                    }
                    for (otherM in cls.methods) {
                        if (otherM === m) continue
                        for (mc in otherM.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "getName" && mc.arguments.isEmpty() && mc.scope.map { it is ThisExpr }.orElse(true)) {
                                val pOce = mc.parentNode.orElse(null) as? ObjectCreationExpr
                                if (pOce != null && pOce.type.nameAsString.substringAfterLast('.') in setOf("StringTextComponent", "TranslationTextComponent", "TextComponentString", "TextComponentTranslation") &&
                                    pOce.arguments.firstOrNull() === mc
                                ) {
                                    mc.replace(StaticJavaParser.parseExpression("$mc.getString()"))
                                }
                            }
                        }
                    }
                    changed = true
                }
            }
        }
        val typeCtor = cls.constructors.firstOrNull { it.parameters.size == 1 && "TileEntityType" in it.getParameter(0).typeAsString }
        val zeroArgCtor = cls.constructors.firstOrNull { it.parameters.isEmpty() }
        if (zeroArgOnlySuperTe) {
            for (c in cls.constructors) {
                val firstStmt = c.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (firstStmt != null && !firstStmt.isThis && firstStmt.arguments.size == 1) {
                    firstStmt.replace(StaticJavaParser.parseExplicitConstructorInvocationStmt("super();"))
                    changed = true
                }
            }
        }
        if (typeCtor == null) {
            val added = cls.addConstructor(Modifier.Keyword.PUBLIC)
            added.addParameter("net.minecraft.tileentity.TileEntityType<?>", "tileEntityTypeIn")
            added.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt(if (zeroArgOnlySuperTe) "super();" else "super(tileEntityTypeIn);"))
            val firstZero = zeroArgCtor?.body?.statements?.firstOrNull() as? ExplicitConstructorInvocationStmt
            if (zeroArgCtor != null && (firstZero == null || (!firstZero.isThis && firstZero.arguments.isEmpty()))) {
                val tail = zeroArgCtor.body.statements.toList().let { if (firstZero != null) it.drop(1) else it }
                tail.forEach { added.body.addStatement(it.clone()) }
                if (!extendsProjectTile) {
                    zeroArgCtor.body.statements.clear()
                    zeroArgCtor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("this(TYPE);"))
                }
            }
            val assignedInAdded = added.body.findAll(AssignExpr::class.java)
                .mapNotNull { (it.target as? NameExpr)?.nameAsString ?: (it.target as? FieldAccessExpr)?.takeIf { f -> f.scope is ThisExpr }?.nameAsString }
                .toSet()
            for (f in cls.fields) {
                if (f.isStatic || !f.isFinal) continue
                for (v in f.variables) {
                    if (v.initializer.isPresent || v.nameAsString in assignedInAdded) continue
                    val defVal = when (v.typeAsString.substringAfterLast('.')) {
                        "boolean" -> "false"
                        "byte", "short", "int", "long", "float", "double" -> "0"
                        "char" -> "'\\0'"
                        else -> "null"
                    }
                    added.body.addStatement(StaticJavaParser.parseStatement("this.${v.nameAsString} = $defVal;"))
                }
            }
            changed = true
        }
        if (zeroArgCtor != null) {
            if (!extendsProjectTile) {
                val firstStmt = zeroArgCtor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (firstStmt == null) {
                    zeroArgCtor.body.addStatement(0, StaticJavaParser.parseExplicitConstructorInvocationStmt("this(TYPE);"))
                    changed = true
                } else if (!firstStmt.isThis && firstStmt.arguments.isEmpty() && !zeroArgOnlySuperTe) {
                    firstStmt.replace(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(TYPE);"))
                    changed = true
                } else if (!firstStmt.isThis && zeroArgOnlySuperTe) {
                    zeroArgCtor.body.statements.clear()
                    zeroArgCtor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("this(TYPE);"))
                    changed = true
                }
            }
        } else {
            val addedZero = cls.addConstructor(Modifier.Keyword.PUBLIC)
            addedZero.body.addStatement(
                StaticJavaParser.parseExplicitConstructorInvocationStmt(
                    if (extendsProjectTile && !hasUninitializedFinalFields) "super();" else "this(TYPE);"
                )
            )
            changed = true
        }
        val isDirectTileSubclass = cls.extendedTypes.any { it.nameAsString == "TileEntity" }
        if (isDirectTileSubclass) {
            for (c in cls.constructors) {
                if (c === typeCtor || c === zeroArgCtor) continue
                val firstStmt = c.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (firstStmt == null) {
                    c.body.addStatement(0, StaticJavaParser.parseExplicitConstructorInvocationStmt("super(TYPE);"))
                    changed = true
                } else if (!firstStmt.isThis && firstStmt.arguments.isEmpty()) {
                    firstStmt.replace(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(TYPE);"))
                    changed = true
                }
            }
        }

        val isLockable = cls.extendedTypes.any { it.nameAsString in setOf("TileEntityLockable", "LockableTileEntity", "TileEntityLockableLoot", "LockableLootTileEntity") }
        val isLockableLoot = cls.extendedTypes.any { it.nameAsString in setOf("TileEntityLockableLoot", "LockableLootTileEntity") }
        val implementsNamedContainer = cls.implementedTypes.any { "INamedContainerProvider" in it.nameAsString }
        val removedTileOverrides = setOf("shouldRefresh", "setWorldCreate", "shouldRenderInPass", "hasFastRenderer", "setWorld", "getName")
        var renamedLockableGetName = false
        for (method in cls.methods) {
            if (method.nameAsString in removedTileOverrides && method.annotations.removeIf { it.nameAsString == "Override" }) {
                changed = true
            }
            if (isLockable && method.nameAsString == "getName" && method.parameters.isEmpty() && method.typeAsString.substringAfterLast('.') == "String") {
                method.annotations.removeIf { it.nameAsString == "Override" }
                method.setName("getLegacyName")
                renamedLockableGetName = true
                changed = true
            }
            if (isLockable && method.nameAsString in setOf("setCustomName", "createContainer", "getGuiID")) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            }
            if (!implementsNamedContainer && method.nameAsString == "getDisplayName" && method.parameters.isEmpty()) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            }
            if (method.nameAsString == "getType" && method.parameters.isEmpty() && "TileEntityType" !in method.typeAsString) {
                method.annotations.removeIf { it.nameAsString == "Override" }
                method.setName("getLegacyTileType")
                changed = true
            }
            when (method.nameAsString) {
                "onChunkUnload" -> if (method.parameters.isEmpty()) {
                    method.setName("onChunkUnloaded")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onChunkUnload" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("onChunkUnloaded") }
                    changed = true
                }
                "invalidate" -> if (method.parameters.isEmpty()) {
                    method.setName("remove")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "invalidate" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("remove") }
                    changed = true
                }
                "update" -> if (method.parameters.isEmpty()) {
                    method.setName("tick")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "update" && it.arguments.isEmpty() && it.scope.map { s -> s is com.github.javaparser.ast.expr.SuperExpr }.orElse(false) }
                        .forEach { it.setName("tick") }
                    if (cls.implementedTypes.none { it.nameAsString in setOf("ITickable", "ITickableTileEntity") }) {
                        cls.addImplementedType("net.minecraft.tileentity.ITickableTileEntity")
                    }
                    changed = true
                }
                "handleUpdateTag" -> if (method.parameters.size == 1) {
                    val pTag = method.getParameter(0).nameAsString
                    method.parameters.clear()
                    method.addParameter("net.minecraft.block.BlockState", "state")
                    method.addParameter("net.minecraft.nbt.CompoundNBT", pTag)
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "handleUpdateTag" && it.arguments.size == 1 && it.scope.map { s -> s.toString() in setOf("super", "this") }.orElse(true) }
                        .forEach { sup ->
                            val arg0 = sup.getArgument(0).clone()
                            sup.setArguments(NodeList(StaticJavaParser.parseExpression("state"), arg0))
                        }
                    changed = true
                }
                "readFromNBT" -> {
                    if (method.parameters.size == 1) {
                        val pNbt = method.getParameter(0).nameAsString
                        method.setName("read")
                        method.parameters.clear()
                        method.addParameter("net.minecraft.block.BlockState", "state")
                        method.addParameter("net.minecraft.nbt.CompoundNBT", pNbt)
                        method.findAll(MethodCallExpr::class.java)
                            .filter { it.scope.map { s -> s.toString() == "super" }.orElse(false) && it.nameAsString == "readFromNBT" }
                            .forEach { call ->
                                call.setName("read")
                                call.setArguments(NodeList(StaticJavaParser.parseExpression("state"), call.getArgument(0).clone()))
                            }
                        changed = true
                    }
                }
                "writeToNBT" -> {
                    if (method.parameters.size == 1) {
                        method.setName("write")
                        method.setType("net.minecraft.nbt.CompoundNBT")
                        method.getParameter(0).setType("net.minecraft.nbt.CompoundNBT")
                        method.findAll(MethodCallExpr::class.java)
                            .filter { it.scope.map { s -> s.toString() == "super" }.orElse(false) && it.nameAsString == "writeToNBT" }
                            .forEach { it.setName("write") }
                        changed = true
                    }
                }
            }
        }
        if (deferWorldBoundTileRead(cls)) changed = true
        // Rewrite remaining super.readFromNBT(tag) or unqualified readFromNBT(tag) inside any TileEntity method (e.g. handleUpdateTag / onDataPacket)
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "readFromNBT" && call.arguments.size == 1 && call.scope.map { it.toString() in setOf("super", "this") }.orElse(true)) {
                val m = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                val stateArg = m?.parameters?.firstOrNull { it.nameAsString == "state" }?.nameAsString ?: "getBlockState()"
                call.setName("read")
                call.arguments.add(0, StaticJavaParser.parseExpression(stateArg))
                changed = true
            } else if (call.nameAsString == "writeToNBT" && call.arguments.size == 1 && call.scope.map { it.toString() in setOf("super", "this") }.orElse(true)) {
                call.setName("write")
                changed = true
            } else if (call.nameAsString == "setWorld" && call.arguments.size == 1 && call.scope.map { it.toString() == "super" }.orElse(false)) {
                call.setName("setWorldAndPos")
                call.addArgument("this.pos")
                changed = true
            } else if (call.nameAsString == "getBlockType" && call.arguments.isEmpty() && !call.scope.isPresent) {
                call.replace(StaticJavaParser.parseExpression("getBlockState().getBlock()"))
                changed = true
            } else if (renamedLockableGetName && call.nameAsString == "getName" && call.arguments.isEmpty() &&
                (!call.scope.isPresent || call.scope.get() is ThisExpr)
            ) {
                call.setName("getLegacyName")
                changed = true
            }
        }
        if (isLockable) {
            for (oce in cls.findAll(ObjectCreationExpr::class.java).toList()) {
                if (oce.findCompilationUnit().isEmpty) continue
                if (oce.type.nameAsString in setOf("ContainerChest", "ChestContainer") && oce.arguments.size == 3) {
                    val inv = oce.getArgument(0)
                    val te = oce.getArgument(1)
                    oce.replace(StaticJavaParser.parseExpression("(($te).getSizeInventory() > 27 ? net.minecraft.inventory.container.ChestContainer.createGeneric9X6(0, $inv, $te) : net.minecraft.inventory.container.ChestContainer.createGeneric9X3(0, $inv, $te))"))
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.inventory.ContainerChest" }
                    changed = true
                }
            }
            if (cls.methods.none { it.nameAsString == "getDefaultName" && it.parameters.isEmpty() }) {
                val m = cls.addMethod("getDefaultName", Modifier.Keyword.PROTECTED)
                m.addAnnotation("Override")
                m.setType("net.minecraft.util.text.ITextComponent")
                val expr = if (renamedLockableGetName) "new net.minecraft.util.text.TranslationTextComponent(getLegacyName())" else "new net.minecraft.util.text.TranslationTextComponent(\"container.chest\")"
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return $expr;")) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "createMenu" && it.parameters.size == 2 }) {
                val m = cls.addMethod("createMenu", Modifier.Keyword.PROTECTED)
                m.addAnnotation("Override")
                m.setType("net.minecraft.inventory.container.Container")
                m.addParameter("int", "id")
                m.addParameter("net.minecraft.entity.player.PlayerInventory", "player")
                val hasCreateContainer = cls.methods.any { it.nameAsString == "createContainer" && it.parameters.size == 2 }
                val retExpr = if (hasCreateContainer) {
                    "createContainer(player, player.player)"
                } else {
                    "this.getSizeInventory() > 27 ? net.minecraft.inventory.container.ChestContainer.createGeneric9X6(id, player, this) : net.minecraft.inventory.container.ChestContainer.createGeneric9X3(id, player, this)"
                }
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return $retExpr;")) }
                changed = true
            }
            if (isLockableLoot) {
                val itemsField = cls.fields.firstOrNull { f ->
                    "NonNullList" in f.commonType.asString() && "ItemStack" in f.commonType.asString()
                }?.variables?.firstOrNull()?.nameAsString
                if (itemsField != null) {
                    if (cls.methods.none { it.nameAsString == "getItems" && it.parameters.isEmpty() }) {
                        val m = cls.addMethod("getItems", Modifier.Keyword.PROTECTED)
                        m.addAnnotation("Override")
                        m.setType("net.minecraft.util.NonNullList<net.minecraft.item.ItemStack>")
                        m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return this.$itemsField;")) }
                        changed = true
                    }
                    if (cls.methods.none { it.nameAsString == "setItems" && it.parameters.size == 1 }) {
                        val m = cls.addMethod("setItems", Modifier.Keyword.PROTECTED)
                        m.addAnnotation("Override")
                        m.setType("void")
                        m.addParameter("net.minecraft.util.NonNullList<net.minecraft.item.ItemStack>", "itemsIn")
                        m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("this.$itemsField = itemsIn;")) }
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun rewriteWorldSavedDataClass(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        for (method in cls.methods) {
            when (method.nameAsString) {
                "readFromNBT" -> if (method.parameters.size == 1) {
                    method.setName("read")
                    method.getParameter(0).setType("net.minecraft.nbt.CompoundNBT")
                    changed = true
                }
                "writeToNBT" -> if (method.parameters.size == 1) {
                    method.setName("write")
                    method.setType("net.minecraft.nbt.CompoundNBT")
                    method.getParameter(0).setType("net.minecraft.nbt.CompoundNBT")
                    changed = true
                }
            }
        }
        return changed
    }

    private fun rewriteCapabilityProviderMethods(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        for (method in cls.methods) {
            when (method.nameAsString) {
                "hasCapability" -> if (method.parameters.size == 2 && "Capability" in method.getParameter(0).typeAsString) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) {
                        changed = true
                    }
                }
                "getCapability" -> if (method.parameters.size == 2 &&
                    "Capability" in method.getParameter(0).typeAsString &&
                    "LazyOptional" !in method.typeAsString
                ) {
                    val origType = method.typeAsString.trim()
                    method.setType("net.minecraftforge.common.util.LazyOptional<$origType>")
                    method.body.ifPresent { body ->
                        for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.nameAsString == "cast" && c.arguments.size == 1 && c.scope.isPresent) {
                                c.replace(StaticJavaParser.parseExpression("((${origType}) (Object) (${c.getArgument(0)}))"))
                            }
                        }
                        fun isSuperGetCap(e: Expression): Boolean =
                            e is MethodCallExpr && e.nameAsString == "getCapability" && e.arguments.size in 1..2
                        fun wrapCapBranch(e: Expression): String {
                            val s = e.toString().trim()
                            if (s == "null") return "net.minecraftforge.common.util.LazyOptional.empty()"
                            if (isSuperGetCap(e)) return s
                            val inner = if (e is com.github.javaparser.ast.expr.CastExpr && e.typeAsString.trim() == origType) {
                                e.expression.toString()
                            } else {
                                s
                            }
                            return "net.minecraftforge.common.util.LazyOptional.of(() -> ($inner)).cast()"
                        }
                        for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                            val encLambda = ret.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null)
                            val encAnon = ret.findAncestor(ObjectCreationExpr::class.java).orElse(null)
                            val encMethod = ret.findAncestor(MethodDeclaration::class.java).orElse(null)
                            if (encMethod !== method || (encLambda != null && encLambda.findAncestor(MethodDeclaration::class.java).orElse(null) === method) ||
                                (encAnon != null && encAnon.findAncestor(MethodDeclaration::class.java).orElse(null) === method)
                            ) {
                                continue
                            }
                            val expr = ret.expression.orElse(null) ?: continue
                            val exprStr = expr.toString().trim()
                            when {
                                exprStr == "null" -> ret.setExpression(StaticJavaParser.parseExpression("net.minecraftforge.common.util.LazyOptional.empty()"))
                                isSuperGetCap(expr) -> Unit
                                expr is com.github.javaparser.ast.expr.ConditionalExpr && (isSuperGetCap(expr.thenExpr) || isSuperGetCap(expr.elseExpr)) -> {
                                    val newCond = "${expr.condition} ? ${wrapCapBranch(expr.thenExpr)} : ${wrapCapBranch(expr.elseExpr)}"
                                    ret.setExpression(StaticJavaParser.parseExpression(newCond))
                                }
                                else -> {
                                    val blk = BlockStmt()
                                    blk.addStatement(StaticJavaParser.parseStatement("final $origType modporterCap = $exprStr;"))
                                    blk.addStatement(StaticJavaParser.parseStatement("return modporterCap != null ? net.minecraftforge.common.util.LazyOptional.of(() -> modporterCap) : net.minecraftforge.common.util.LazyOptional.empty();"))
                                    ret.replace(blk)
                                }
                            }
                        }
                        val capParamName = method.getParameter(0).nameAsString
                        if ("$capParamName == null" !in body.toString()) {
                            body.addStatement(0, StaticJavaParser.parseStatement("if ($capParamName == null) { return net.minecraftforge.common.util.LazyOptional.empty(); }"))
                        }
                    }
                    changed = true
                }
            }
        }
        return changed
    }

    private fun rewriteItemGroupClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        metadata: Forge1122ModMetadata?,
    ): Boolean {
        var changed = false
        for (ctor in cls.constructors) {
            val sup = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            if (sup != null && !sup.isThis && sup.arguments.size == 2) {
                sup.setArguments(NodeList(sup.getArgument(1).clone()))
                changed = true
            }
        }
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "getNextID" && call.arguments.isEmpty()) {
                call.replace(StaticJavaParser.parseExpression("-1"))
                changed = true
            }
        }
        for (method in cls.methods) {
            if (method.nameAsString == "getTabIconItem") {
                method.setName("createIcon")
                method.setType("net.minecraft.item.ItemStack")
                changed = true
            } else if (method.nameAsString == "getIconItemStack" && method.parameters.isEmpty()) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            } else if (method.nameAsString == "displayAllRelevantItems" && method.parameters.size == 1) {
                method.setName("fill")
                val listName = method.getParameter(0).nameAsString
                method.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString == "displayAllRelevantItems" }
                    .forEach { it.setName("fill") }
                for (loop in method.findAll(ForEachStmt::class.java).toList()) {
                    if ("ENTITY_EGGS" in loop.iterable.toString()) {
                        val modIdCheck = metadata?.modId?.let { "\"$it\".equals(spawnEgg.getRegistryName().getNamespace())" } ?: "true"
                        val replacement = """for (net.minecraft.item.Item spawnEgg : net.minecraftforge.registries.ForgeRegistries.ITEMS.getValues()) {
    if (spawnEgg instanceof net.minecraftforge.common.ForgeSpawnEggItem && spawnEgg.getRegistryName() != null && $modIdCheck) {
        $listName.add(new net.minecraft.item.ItemStack(spawnEgg));
    }
}"""
                        loop.replace(StaticJavaParser.parseStatement(replacement))
                    }
                }
                changed = true
            }
        }
        cu.imports.removeIf { imp ->
            imp.nameAsString in setOf(
                "net.minecraft.entity.EntityList",
                "net.minecraft.item.ItemMonsterPlacer",
            )
        }
        return changed
    }

    private fun isLegacyAttributeModifierMultimapMethod(method: MethodDeclaration): Boolean {
        fun isStringKeyedMultimap(typeStr: String): Boolean {
            val compact = typeStr.replace(" ", "")
            return "Multimap<String," in compact || "Multimap<java.lang.String," in compact
        }
        fun isRawMultimap(typeStr: String): Boolean =
            '<' !in typeStr &&
                typeStr.trim().substringAfterLast('.') in setOf(
                    "Multimap",
                    "HashMultimap",
                    "LinkedHashMultimap",
                    "ArrayListMultimap",
                )

        if (method.parameters.any { isStringKeyedMultimap(it.typeAsString) } || isStringKeyedMultimap(method.typeAsString)) {
            return true
        }
        val usesRawMultimap = isRawMultimap(method.typeAsString) || method.parameters.any { isRawMultimap(it.typeAsString) }
        if (!usesRawMultimap) return false
        if (method.nameAsString in setOf("getAttributeModifiers", "getItemAttributeModifiers")) {
            return true
        }
        val bodyText = method.body.map { it.toString() }.orElse("")
        return "AttributeModifier" in bodyText ||
            "SharedMonsterAttributes" in bodyText ||
            "Attributes." in bodyText ||
            "getAttributeModifiers" in bodyText ||
            "getItemAttributeModifiers" in bodyText
    }

    private fun upgradeAttributeModifierMultimapMethod(method: MethodDeclaration) {
        val concreteMultimaps = setOf("HashMultimap", "LinkedHashMultimap", "ArrayListMultimap")
        val vanillaAttributeNameConstants = mapOf(
            "generic.maxHealth" to "MAX_HEALTH",
            "generic.followRange" to "FOLLOW_RANGE",
            "generic.knockbackResistance" to "KNOCKBACK_RESISTANCE",
            "generic.movementSpeed" to "MOVEMENT_SPEED",
            "generic.flyingSpeed" to "FLYING_SPEED",
            "generic.attackDamage" to "ATTACK_DAMAGE",
            "generic.attackKnockback" to "ATTACK_KNOCKBACK",
            "generic.attackSpeed" to "ATTACK_SPEED",
            "generic.armor" to "ARMOR",
            "generic.armorToughness" to "ARMOR_TOUGHNESS",
            "generic.luck" to "LUCK",
        )
        fun rewriteMultimapType(t: com.github.javaparser.ast.type.Type): com.github.javaparser.ast.type.Type {
            val s = t.asString().trim()
            val compact = s.replace(" ", "")
            val base = s.substringBefore('<').substringAfterLast('.')
            if ("Multimap<String," in compact || "Multimap<java.lang.String," in compact) {
                val targetName = if (base in concreteMultimaps) base else "Multimap"
                return StaticJavaParser.parseType("com.google.common.collect.$targetName<net.minecraft.entity.ai.attributes.Attribute, net.minecraft.entity.ai.attributes.AttributeModifier>")
            }
            if ('<' !in s && (base == "Multimap" || base in concreteMultimaps)) {
                return StaticJavaParser.parseType("com.google.common.collect.$base<net.minecraft.entity.ai.attributes.Attribute, net.minecraft.entity.ai.attributes.AttributeModifier>")
            }
            return t
        }
        method.setType(rewriteMultimapType(method.type))
        for (p in method.parameters) {
            p.setType(rewriteMultimapType(p.type))
        }
        for (vd in method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)) {
            vd.setType(rewriteMultimapType(vd.type))
        }
        for (call in method.findAll(MethodCallExpr::class.java).toList()) {
            if (call.typeArguments.isPresent && call.typeArguments.get().size == 2 &&
                call.typeArguments.get()[0].asString().substringAfterLast('.') == "String" &&
                call.scope.map { it.toString().substringAfterLast('.') in (concreteMultimaps + "MultimapBuilder") }.orElse(false)
            ) {
                call.setTypeArguments(
                    StaticJavaParser.parseType("net.minecraft.entity.ai.attributes.Attribute"),
                    call.typeArguments.get()[1].clone(),
                )
            }
            if (call.nameAsString in setOf("put", "get", "remove", "removeAll", "containsKey") && call.arguments.isNotEmpty()) {
                when (val arg0 = call.getArgument(0)) {
                    is MethodCallExpr -> {
                        if (arg0.arguments.isEmpty() && arg0.nameAsString in setOf("getAttributeName", "getName") && arg0.scope.isPresent) {
                            call.setArgument(0, arg0.scope.get().clone())
                        }
                    }
                    is com.github.javaparser.ast.expr.StringLiteralExpr -> {
                        val attrConst = vanillaAttributeNameConstants[arg0.asString()]
                        if (attrConst != null) {
                            call.setArgument(0, StaticJavaParser.parseExpression("net.minecraft.entity.ai.attributes.Attributes.$attrConst"))
                        }
                    }
                }
            }
        }
    }

    private fun prependPreSetupCapabilityGuards(method: MethodDeclaration, body: BlockStmt) {
        val localNames = buildSet {
            method.parameters.forEach { add(it.nameAsString) }
            body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).forEach { add(it.nameAsString) }
        }
        val guardedCaps = LinkedHashSet<String>()
        for (mc in body.findAll(MethodCallExpr::class.java)) {
            if (mc.nameAsString !in setOf("getCapability", "hasCapability") || mc.arguments.size !in 1..2) continue
            val capArg = mc.getArgument(0)
            if (capArg is FieldAccessExpr || (capArg is com.github.javaparser.ast.expr.NameExpr && capArg.nameAsString !in localNames)) {
                val capStr = capArg.toString().trim()
                if (capStr.isNotEmpty() && capStr != "null") {
                    guardedCaps += capStr
                }
            }
        }
        val bodyText = body.toString()
        for (capStr in guardedCaps.toList().asReversed()) {
            if ("$capStr == null" !in bodyText && "null == $capStr" !in bodyText) {
                body.addStatement(0, StaticJavaParser.parseStatement("if ($capStr == null) { return; }"))
            }
        }
    }

    internal fun isFunctionalOrSupplierCreativeTabArg(expr: Expression): Boolean =
        expr is com.github.javaparser.ast.expr.MethodReferenceExpr ||
            expr is com.github.javaparser.ast.expr.LambdaExpr ||
            runCatching { expr.calculateResolvedType().describe() }.getOrNull()?.contains("Supplier") == true
}
