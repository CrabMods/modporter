package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Keep the legacy unpacking API and run native package acceptance atomically with the destination inventory. */
internal object Neo2612LegacyPackagerTransfers {
    private const val MODIFIABLE = "net.neoforged.neoforge.items.IItemHandlerModifiable"
    private const val BLOCK_ENTITY = "net.minecraft.world.level.block.entity.BlockEntity"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val TRANSFER = "net.neoforged.neoforge.transfer"
    private const val ITEM = "$TRANSFER.item.ItemResource"

    fun planEnum(type: EnumDeclaration, namespace: String): (() -> Unit)? {
        val bridge = "$namespace.LegacyItemHandler"
        val unpackInterface = type.implementedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
        } ?: return null
        if (!isUnpackingInterface(unpackInterface)) return null
        val orderType = orderContextType(unpackInterface) ?: return null
        val unpack = type.getMethodsByName("unpack").singleOrNull() ?: return null
        val bodyText = unpack.body.orElse(null)?.toString() ?: return null
        val body = when {
            unpack.body.get().statements.singleOrNull()?.toString() == "return true;" -> "return true;"
            bodyText.contains("insertItemStacked") -> defaultBody
            bodyText.contains("packagerMode = true") -> {
                val basinType = unpack.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java)
                    .firstOrNull { it.pattern.isPresent }?.type?.asString() ?: return null
                basinBody(basinType, unpackInterface.nameAsString)
            }
            bodyText.contains("checkCompletedRecipe") -> {
                val crafterType = unpack.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java)
                    .firstOrNull { it.pattern.isPresent }?.type?.asString() ?: return null
                val craftInfoElem = unpack.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                    .firstOrNull { it.nameAsString == "craftingContext" }
                    ?.type?.asClassOrInterfaceType()?.typeArguments?.orElse(null)?.singleOrNull()?.toString() ?: return null
                val invClass = unpack.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                    .firstOrNull { it.nameAsString == "inventories" }
                    ?.type?.asClassOrInterfaceType()?.typeArguments?.orElse(null)?.singleOrNull()?.toString() ?: return null
                crafterBody(bridge, crafterType, orderType, craftInfoElem, invClass)
            }
            else -> return null
        }
        return transactionalUnpack(type, orderType, body)
    }

    fun planClass(type: ClassOrInterfaceDeclaration, namespace: String): (() -> Unit)? {
        val bridge = "$namespace.LegacyItemHandler"
        if (isUnpackingInterface(type)) {
            val orderType = orderContextType(type) ?: return null
            return transactionalUnpack(type, orderType, "return false;", isDefault = true)
        }
        if (type.isInterface) return null
        if (isPackagerHandler(type)) return handler(type, bridge)
        if (isRepackagerBlockEntity(type)) return repackager(type, bridge)
        if (isPackagerBlockEntity(type)) return packager(type, bridge)
        return null
    }

    private fun isUnpackingInterface(type: ClassOrInterfaceDeclaration): Boolean {
        if (!type.isInterface) return false
        val unpack = type.getMethodsByName("unpack").singleOrNull() ?: return false
        return unpack.parameters.size == 7 &&
            type.getFieldByName("REGISTRY").isPresent &&
            type.getFieldByName("DEFAULT").isPresent
    }

    private fun orderContextType(iface: ClassOrInterfaceDeclaration): String? =
        iface.getMethodsByName("unpack").singleOrNull()?.getParameter(5)?.type?.asString()

    private fun isPackagerBlockEntity(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.getMethodsByName("modporterJournalPackage").isNotEmpty()) return false
        val isBe = runCatching { type.resolve().allAncestors.any { it.qualifiedName == BLOCK_ENTITY } }.getOrDefault(false)
        return isBe && type.getFieldByName("heldBox").isPresent &&
            type.getFieldByName("previouslyUnwrapped").isPresent &&
            type.getFieldByName("queuedExitingPackages").isPresent &&
            type.getFieldByName("animationTicks").isPresent &&
            type.getFieldByName("animationInward").isPresent &&
            type.getFieldByName("CYCLE").isPresent &&
            type.getMethodsByName("unwrapBox").isNotEmpty() &&
            type.getMethodsByName("triggerStockCheck").isNotEmpty()
    }

    private fun isRepackagerBlockEntity(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.getMethodsByName("modporterUnwrapBox").isNotEmpty()) return false
        val base = type.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
        } ?: return false
        return isPackagerBlockEntity(base) && type.getFieldByName("targetInventory").isPresent &&
            type.getMethodsByName("unwrapBox").isNotEmpty()
    }

    private fun isPackagerHandler(type: ClassOrInterfaceDeclaration): Boolean {
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(MODIFIABLE)) return false
        val beField = type.getFieldByName("blockEntity").orElse(null) ?: return false
        val validBe = runCatching {
            val decl = beField.getVariable(0).type.resolve().asReferenceType().typeDeclaration.orElse(null)
                ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
            decl != null && isPackagerBlockEntity(decl)
        }.getOrDefault(false)
        return validBe &&
            type.getMethodsByName("setStackInSlot").size == 1 &&
            type.getMethodsByName("insertItem").size == 1 &&
            type.getMethodsByName("insertItem").single().findAll(MethodCallExpr::class.java).any { it.nameAsString == "unwrapBox" }
    }

    private fun handler(type: ClassOrInterfaceDeclaration, bridge: String): (() -> Unit)? {
        val setter = type.getMethodsByName("setStackInSlot").single()
        val body = setter.body.orElse(null) ?: return null
        val assignment = setter.findAll(AssignExpr::class.java).singleOrNull { it.target.toString() == "blockEntity.heldBox" }
            ?: return null
        val write = assignment.parentNode.orElse(null) as? ExpressionStmt ?: return null
        val update = setter.findAll(MethodCallExpr::class.java).singleOrNull { it.nameAsString == "notifyUpdate" } ?: return null
        val legacyInsert = type.getMethodsByName("insertItem").single()
        return {
            type.addImplementedType(bridge)
            body.addStatement(body.statements.indexOf(write), StaticJavaParser.parseStatement("blockEntity.modporterJournalPackage();"))
            check(update.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(blockEntity::notifyUpdate)")))
            legacyInsert.addAnnotation(StaticJavaParser.parseAnnotation("@SuppressWarnings(\"deprecation\")"))
            val insertBody = legacyInsert.body.orElseThrow()
            insertBody.addStatement(0, StaticJavaParser.parseStatement("""
                var transaction = $TX.Transaction.getCurrentOpenedTransaction();
            """.trimIndent()))
            insertBody.addStatement(1, StaticJavaParser.parseStatement("""
                if (transaction != null) {
                    if (stack.isEmpty()) return stack;
                    int accepted;
                    try ($TX.Transaction attempt = $TX.Transaction.open(transaction)) {
                        accepted = insert(slot, $ITEM.of(stack), stack.getCount(), attempt);
                        if (!simulate) attempt.commit();
                    }
                    return accepted == 0 ? stack : stack.copyWithCount(stack.getCount() - accepted);
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override public int insert(int slot, $ITEM resource, int amount, $TX.TransactionContext transaction) {
                    if (slot != 0 || amount <= 0 || resource.isEmpty()) return 0;
                    if (!blockEntity.heldBox.isEmpty() || !blockEntity.queuedExitingPackages.isEmpty()) return 0;
                    ItemStack box = resource.toStack(1);
                    if (!isItemValid(slot, box)) return 0;
                    try ($TX.Transaction attempt = $TX.Transaction.open(transaction)) {
                        if (!blockEntity.modporterUnwrapBox(box, attempt)) return 0;
                        $bridge.afterCommit(blockEntity::triggerStockCheck);
                        attempt.commit();
                        return 1;
                    }
                }
            """.trimIndent()))
        }
    }

    private fun packager(type: TypeDeclaration<*>, bridge: String): (() -> Unit)? {
        val unwrap = type.getMethodsByName("unwrapBox").firstOrNull() ?: return null
        val packageHelper = unwrap.findAll(MethodCallExpr::class.java)
            .firstOrNull { it.nameAsString == "getContents" }?.scope?.orElse(null)?.toString() ?: return null
        val itemHelper = unwrap.findAll(MethodCallExpr::class.java)
            .firstOrNull { it.nameAsString == "getNonEmptyStacks" }?.scope?.orElse(null)?.toString() ?: return null
        val facingProp = unwrap.findAll(MethodCallExpr::class.java)
            .firstOrNull { it.nameAsString == "getOptionalValue" }?.getArgument(0)?.toString() ?: return null
        val orderType = unwrap.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
            .firstOrNull { it.nameAsString == "orderContext" }?.type?.asString() ?: return null
        val unpackIface = unwrap.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
            .firstOrNull { it.nameAsString == "handler" }?.type?.asString() ?: return null
        return {
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
            val data = parser.parseBodyDeclaration<RecordDeclaration>("""
                private record ModporterPackageState(ItemStack held, ItemStack unwrapped, int ticks, boolean inward) {}
            """.trimIndent())
            check(data.isSuccessful) { data.problems.joinToString("\n") }
            type.addMember(data.result.orElseThrow())
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private final $TX.SnapshotJournal<ModporterPackageState> modporterPackageJournal = new $TX.SnapshotJournal<>() {
                    @Override protected ModporterPackageState createSnapshot() {
                        return new ModporterPackageState(heldBox, previouslyUnwrapped, animationTicks, animationInward);
                    }
                    @Override protected void revertToSnapshot(ModporterPackageState saved) {
                        heldBox = saved.held();
                        previouslyUnwrapped = saved.unwrapped();
                        animationTicks = saved.ticks();
                        animationInward = saved.inward();
                    }
                };
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @SuppressWarnings("deprecation")
                void modporterJournalPackage() {
                    var transaction = $TX.Transaction.getCurrentOpenedTransaction();
                    if (transaction != null) modporterPackageJournal.updateSnapshots(transaction);
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                protected void modporterRecordUnpack(ItemStack box) {
                    modporterJournalPackage();
                    previouslyUnwrapped = box;
                    animationInward = true;
                    animationTicks = CYCLE;
                    $bridge.afterCommit(() -> {
                        computerBehaviour.prepareComputerEvent(new PackageEvent(box, "package_received"));
                        notifyUpdate();
                    });
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                protected boolean modporterUnwrapBox(ItemStack box, $TX.TransactionContext transaction) {
                    if (animationTicks > 0) return false;
                    Objects.requireNonNull(level);
                    ItemStackHandler contents = $packageHelper.getContents(box, getLevel().registryAccess());
                    List<ItemStack> items = $itemHelper.getNonEmptyStacks(contents);
                    if (items.isEmpty()) return true;
                    $orderType orderContext = $packageHelper.getOrderContext(box, getLevel().registryAccess());
                    Direction facing = getBlockState().getOptionalValue($facingProp).orElse(Direction.UP);
                    BlockPos target = worldPosition.relative(facing.getOpposite());
                    BlockState targetState = level.getBlockState(target);
                    $unpackIface handler = $unpackIface.REGISTRY.get(targetState);
                    if (handler == null) handler = $unpackIface.DEFAULT;
                    if (!handler.unpackTransactional(level, target, targetState, facing, items, orderContext, transaction)) return false;
                    modporterRecordUnpack(box);
                    return true;
                }
            """.trimIndent()))
        }
    }

    private fun repackager(type: ClassOrInterfaceDeclaration, bridge: String): (() -> Unit)? {
        val unwrap = type.getMethodsByName("unwrapBox").firstOrNull() ?: return null
        val voidHandlerClass = unwrap.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java)
            .firstNotNullOfOrNull { expr ->
                val decl = runCatching { expr.type.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
                decl?.takeIf { Neo2612ItemStorageContracts.isReadOnlySupplierHandler(it) }?.let { expr.type.resolve().asReferenceType().qualifiedName }
            } ?: return null
        val selfHandlerClass = unwrap.findAll(com.github.javaparser.ast.expr.InstanceOfExpr::class.java)
            .firstNotNullOfOrNull { expr ->
                val decl = runCatching { expr.type.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
                decl?.takeIf { isPackagerHandler(it) }?.let { expr.type.asString() }
            } ?: return null
        return {
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override protected boolean modporterUnwrapBox(ItemStack box, $TX.TransactionContext transaction) {
                    if (animationTicks > 0) return false;
                    IItemHandler target = targetInventory.getInventory();
                    if (!(target instanceof $TRANSFER.ResourceHandler<?>) || target instanceof $selfHandlerClass) return false;
                    var nativeTarget = $bridge.nativeOf(target);
                    var resource = $ITEM.of(box);
                    for (int slot = 0; slot < nativeTarget.size(); slot++) {
                        if (nativeTarget.insert(slot, resource, 1, transaction) == 1) {
                            modporterRecordUnpack(box);
                            return true;
                        }
                    }
                    if (!(target instanceof $voidHandlerClass)) return false;
                    modporterRecordUnpack(box);
                    return true;
                }
            """.trimIndent()))
        }
    }

    private fun transactionalUnpack(type: TypeDeclaration<*>, orderType: String, body: String, isDefault: Boolean = false): () -> Unit = {
        val declaration = if (isDefault) """
            /** Unpack atomically. A legacy-only implementation cannot accept a native transaction. */
            default
        """.trimIndent() else "@Override public"
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val method = parser.parseBodyDeclaration<MethodDeclaration>("""
            $declaration boolean unpackTransactional(Level level, BlockPos pos, BlockState state, Direction side,
                List<ItemStack> items, @Nullable $orderType orderContext, $TX.TransactionContext transaction) {
                $body
            }
        """.trimIndent())
        check(method.isSuccessful) { method.problems.joinToString("\n") }
        type.addMember(LexicalPreservingPrinter.setup(method.result.orElseThrow()))
    }

    private val defaultBody = """
        BlockEntity target = level.getBlockEntity(pos);
        if (target == null) return false;
        var inventory = level.getCapability(net.neoforged.neoforge.capabilities.Capabilities.Item.BLOCK, pos, state, target, side);
        if (inventory == null) return false;
        try ($TX.Transaction attempt = $TX.Transaction.open(transaction)) {
            for (ItemStack stack : items) {
                if (stack.isEmpty()) continue;
                if ($TRANSFER.ResourceHandlerUtil.insertStacking(inventory, $ITEM.of(stack), stack.getCount(), attempt) != stack.getCount())
                    return false;
            }
            attempt.commit();
            return true;
        }
    """.trimIndent()

    private fun basinBody(basinType: String, unpackIface: String) = """
        BlockEntity target = level.getBlockEntity(pos);
        if (!(target instanceof $basinType basin)) return false;
        boolean previous = basin.inputInventory.packagerMode;
        basin.inputInventory.packagerMode = true;
        try {
            return $unpackIface.DEFAULT.unpackTransactional(level, pos, state, side, items, orderContext, transaction);
        } finally {
            basin.inputInventory.packagerMode = previous;
        }
    """.trimIndent()

    private fun crafterBody(bridge: String, crafterType: String, orderType: String, craftInfoElem: String, invClass: String) = """
        if (!$orderType.hasCraftingInformation(orderContext))
            return DEFAULT.unpackTransactional(level, pos, state, side, items, null, transaction);
        BlockEntity target = level.getBlockEntity(pos);
        if (!(target instanceof $crafterType crafter)) return false;
        List<$craftInfoElem> crafting = orderContext.getCraftingInformation();
        List<$invClass> inventories = crafter.getInput().getInventories(level, pos);
        if (inventories.isEmpty()) return false;
        List<ItemStack> remaining = items.stream().map(ItemStack::copy).toList();
        try ($TX.Transaction attempt = $TX.Transaction.open(transaction)) {
            outer: for (int i = 0; i < Math.min(inventories.size(), crafting.size()); i++) {
                ItemStack wanted = crafting.get(i).stack;
                $invClass inventory = inventories.get(i);
                if (wanted.isEmpty() || !inventory.getStackInSlot(0).isEmpty()) continue;
                for (ItemStack stack : remaining) {
                    if (ItemStack.isSameItemSameComponents(stack, wanted) &&
                        inventory.insert(0, $ITEM.of(stack), 1, attempt) == 1) {
                        stack.shrink(1);
                        continue outer;
                    }
                }
            }
            for (ItemStack item : remaining) if (!item.isEmpty()) return false;
            $bridge.afterCommit(() -> crafter.checkCompletedRecipe(true));
            attempt.commit();
            return true;
        }
    """.trimIndent()
}
