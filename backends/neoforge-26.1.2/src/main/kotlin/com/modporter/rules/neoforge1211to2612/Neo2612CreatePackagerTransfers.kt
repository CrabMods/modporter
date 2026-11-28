package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/** Keep the legacy unpacking API and run native package acceptance atomically with the destination inventory. */
internal object Neo2612CreatePackagerTransfers {
    private const val CREATE = "com.simibubi.create."
    private const val CONTENT = CREATE + "content.logistics.packager."
    private const val UNPACKING = CREATE + "api.packager.unpacking."
    private const val IMPL = CREATE + "impl.unpacking."
    private const val PACKAGER = CONTENT + "PackagerBlockEntity"
    private const val REPACKAGER = CONTENT + "repackager.RepackagerBlockEntity"
    private const val HANDLER = CONTENT + "PackagerItemHandler"
    private const val API = UNPACKING + "UnpackingHandler"
    private const val VOIDING = UNPACKING + "VoidingUnpackingHandler"
    private const val DEFAULT = IMPL + "DefaultUnpackingHandler"
    private const val BASIN = IMPL + "BasinUnpackingHandler"
    private const val CRAFTER = IMPL + "CrafterUnpackingHandler"
    private const val TX = "net.neoforged.neoforge.transfer.transaction"
    private const val TRANSFER = "net.neoforged.neoforge.transfer"
    private const val ITEM = TRANSFER + ".item.ItemResource"
    val sourceTypes = setOf(PACKAGER, REPACKAGER, HANDLER, API, VOIDING, DEFAULT, BASIN, CRAFTER)

    fun plan(type: TypeDeclaration<*>, owner: String, namespace: String): () -> Unit {
        val bridge = "$namespace.LegacyItemHandler"
        return when (owner) {
            HANDLER -> handler(type as ClassOrInterfaceDeclaration, bridge)
            PACKAGER -> packager(type, bridge)
            REPACKAGER -> repackager(type, bridge)
            API -> transactionalUnpack(type, "return false;", isDefault = true)
            VOIDING -> transactionalUnpack(type, "return true;")
            DEFAULT -> transactionalUnpack(type, defaultBody)
            BASIN -> transactionalUnpack(type, basinBody)
            CRAFTER -> transactionalUnpack(type, crafterBody(bridge))
            else -> error("Unexpected packager type $owner")
        }
    }

    private fun handler(type: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val setter = type.getMethodsByName("setStackInSlot").single()
        val body = setter.body.orElseThrow()
        val assignment = setter.findAll(AssignExpr::class.java).single { it.target.toString() == "blockEntity.heldBox" }
        val write = assignment.parentNode.orElseThrow() as ExpressionStmt
        val update = setter.findAll(MethodCallExpr::class.java).single { it.nameAsString == "notifyUpdate" }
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

    private fun packager(type: TypeDeclaration<*>, bridge: String): () -> Unit = {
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
                ItemStackHandler contents = PackageItem.getContents(box, getLevel().registryAccess());
                List<ItemStack> items = ItemHelper.getNonEmptyStacks(contents);
                if (items.isEmpty()) return true;
                PackageOrderWithCrafts orderContext = PackageItem.getOrderContext(box, getLevel().registryAccess());
                Direction facing = getBlockState().getOptionalValue(PackagerBlock.FACING).orElse(Direction.UP);
                BlockPos target = worldPosition.relative(facing.getOpposite());
                BlockState targetState = level.getBlockState(target);
                UnpackingHandler handler = UnpackingHandler.REGISTRY.get(targetState);
                if (handler == null) handler = UnpackingHandler.DEFAULT;
                if (!handler.unpackTransactional(level, target, targetState, facing, items, orderContext, transaction)) return false;
                modporterRecordUnpack(box);
                return true;
            }
        """.trimIndent()))
    }

    private fun repackager(type: TypeDeclaration<*>, bridge: String): () -> Unit = {
        type.addMember(StaticJavaParser.parseMethodDeclaration("""
            @Override protected boolean modporterUnwrapBox(ItemStack box, $TX.TransactionContext transaction) {
                if (animationTicks > 0) return false;
                IItemHandler target = targetInventory.getInventory();
                if (!(target instanceof $TRANSFER.ResourceHandler<?>) || target instanceof PackagerItemHandler) return false;
                var nativeTarget = $bridge.nativeOf(target);
                var resource = $ITEM.of(box);
                for (int slot = 0; slot < nativeTarget.size(); slot++) {
                    if (nativeTarget.insert(slot, resource, 1, transaction) == 1) {
                        modporterRecordUnpack(box);
                        return true;
                    }
                }
                if (!(target instanceof BottomlessItemHandler)) return false;
                modporterRecordUnpack(box);
                return true;
            }
        """.trimIndent()))
    }

    private fun transactionalUnpack(type: TypeDeclaration<*>, body: String, isDefault: Boolean = false): () -> Unit = {
        val declaration = if (isDefault) """
            /** Unpack atomically. A legacy-only implementation cannot accept a native transaction. */
            default
        """.trimIndent() else "@Override public"
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
        val method = parser.parseBodyDeclaration<MethodDeclaration>("""
            $declaration boolean unpackTransactional(Level level, BlockPos pos, BlockState state, Direction side,
                List<ItemStack> items, @Nullable PackageOrderWithCrafts orderContext, $TX.TransactionContext transaction) {
                $body
            }
        """.trimIndent())
        check(method.isSuccessful) { method.problems.joinToString("\n") }
        // The lexical printer cannot synthesize a default modifier on a newly inserted member.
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

    private val basinBody = """
        BlockEntity target = level.getBlockEntity(pos);
        if (!(target instanceof BasinBlockEntity basin)) return false;
        boolean previous = basin.inputInventory.packagerMode;
        basin.inputInventory.packagerMode = true;
        try {
            return UnpackingHandler.DEFAULT.unpackTransactional(level, pos, state, side, items, orderContext, transaction);
        } finally {
            basin.inputInventory.packagerMode = previous;
        }
    """.trimIndent()

    private fun crafterBody(bridge: String) = """
        if (!PackageOrderWithCrafts.hasCraftingInformation(orderContext))
            return DEFAULT.unpackTransactional(level, pos, state, side, items, null, transaction);
        BlockEntity target = level.getBlockEntity(pos);
        if (!(target instanceof MechanicalCrafterBlockEntity crafter)) return false;
        List<BigItemStack> crafting = orderContext.getCraftingInformation();
        List<Inventory> inventories = crafter.getInput().getInventories(level, pos);
        if (inventories.isEmpty()) return false;
        List<ItemStack> remaining = items.stream().map(ItemStack::copy).toList();
        try ($TX.Transaction attempt = $TX.Transaction.open(transaction)) {
            outer: for (int i = 0; i < Math.min(inventories.size(), crafting.size()); i++) {
                ItemStack wanted = crafting.get(i).stack;
                Inventory inventory = inventories.get(i);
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
