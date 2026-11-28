package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt

/** Bind the native slot API to the same child tanks as the source composite. */
internal object Neo2612CreateCompositeFluids {
    private const val COMBINED = "com.simibubi.create.foundation.fluid.CombinedTankWrapper"
    private const val BEHAVIOUR = "com.simibubi.create.foundation.blockEntity.behaviour.fluid.SmartFluidTankBehaviour"
    private const val PORTABLE = "com.simibubi.create.content.contraptions.actors.psi.PortableFluidInterfaceBlockEntity"
    private const val BOILER = "com.simibubi.create.content.fluids.tank.BoilerData"
    private const val HANDLER = "net.neoforged.neoforge.fluids.capability.IFluidHandler"
    val mountedOwners = setOf(
        "com.simibubi.create.content.fluids.tank.storage.FluidTankMountedStorage",
        "com.simibubi.create.content.fluids.tank.storage.creative.CreativeFluidTankMountedStorage")
    val owners = setOf(COMBINED, BEHAVIOUR, PORTABLE, BOILER) + mountedOwners

    fun plan(unit: CompilationUnit, owner: String, bridge: String): () -> Unit {
        if (owner == PORTABLE) return portable(unit, bridge)
        if (owner == BOILER) return boiler(unit, bridge)
        if (owner in mountedOwners) return mounted(unit, bridge)
        if (owner == BEHAVIOUR) {
            val handler = unit.findAll(ClassOrInterfaceDeclaration::class.java)
                .single { it.fullyQualifiedName.orElse(null) == "$BEHAVIOUR.InternalFluidHandler" }
            require(handler.extendedTypes.single().resolve().describe() == COMBINED) {
                "Create fluid behaviour's slot handler changed its superclass"
            }
            return {
                handler.addMember(StaticJavaParser.parseMethodDeclaration(
                    "@Override protected boolean allowsNativeInsertion() { return insertionAllowed; }"))
                handler.addMember(StaticJavaParser.parseMethodDeclaration(
                    "@Override protected boolean allowsNativeExtraction() { return extractionAllowed; }"))
            }
        }
        val container = unit.getType(0).asClassOrInterfaceDeclaration()
        val contract = container.implementedTypes.single()
        require(contract.resolve().describe() == HANDLER && container.getFieldByName("itemHandler").isPresent &&
            container.getMethodsByName("getIndexForSlot").size == 1 && container.getMethodsByName("getSlotFromIndex").size == 1) {
            "Create combined fluid handler no longer exposes its original slot mapping"
        }
        val members = members("CreateCompositeFluidMembers", bridge)
        return {
            check(contract.replace(StaticJavaParser.parseClassOrInterfaceType(bridge)))
            members.forEach { container.addMember(it) }
        }
    }

    private fun boiler(unit: CompilationUnit, bridge: String): () -> Unit {
        val boiler = unit.getType(0).asClassOrInterfaceDeclaration()
        val handler = unit.findAll(ClassOrInterfaceDeclaration::class.java)
            .single { it.fullyQualifiedName.orElse(null) == "$BOILER.BoilerFluidHandler" }
        val contract = handler.implementedTypes.single()
        val fill = handler.getMethodsByName("fill").single()
        val guardedWrite = fill.body.orElseThrow().statements.filterIsInstance<IfStmt>().single {
            it.condition.toString() == "action.execute()"
        }
        val addition = (guardedWrite.thenStmt as ExpressionStmt).expression as AssignExpr
        val supply = boiler.getFieldByName("gatheredSupply").orElseThrow().variables.single()
        require(contract.resolve().describe() == HANDLER && supply.type.asString() == "int" &&
            !supply.resolve().asField().isStatic && addition.target.toString() == supply.nameAsString &&
            addition.operator == AssignExpr.Operator.PLUS && addition.value.toString() == "amount" &&
            guardedWrite.elseStmt.isEmpty) {
            "Create boiler's fluid intake no longer uses the shared water counter"
        }
        val transaction = "net.neoforged.neoforge.transfer.transaction"
        val journal = StaticJavaParser.parseBodyDeclaration("""
            private final $transaction.SnapshotJournal<Integer> waterIntakeJournal = new $transaction.SnapshotJournal<>() {
                @Override protected Integer createSnapshot() { return gatheredSupply; }
                @Override protected void revertToSnapshot(Integer count) { gatheredSupply = count; }
            };
        """.trimIndent())
        return {
            check(contract.replace(StaticJavaParser.parseClassOrInterfaceType(bridge)))
            boiler.addMember(journal)
            guardedWrite.setThenStmt(StaticJavaParser.parseBlock("""
                {
                    var transaction = $transaction.Transaction.getCurrentOpenedTransaction();
                    if (transaction != null) waterIntakeJournal.updateSnapshots(transaction);
                    gatheredSupply += amount;
                }
            """.trimIndent()))
        }
    }

    private fun mounted(unit: CompilationUnit, bridge: String): () -> Unit {
        val container = unit.getType(0).asClassOrInterfaceDeclaration()
        require(container.extendedTypes.single().resolve().asReferenceType().qualifiedName ==
            "com.simibubi.create.api.contraption.storage.fluid.WrapperMountedFluidStorage") {
            "Create mounted fluid storage changed its forwarding wrapper"
        }
        val contract = bridge.substringBeforeLast('.') + ".LegacyMountedFluidHandler"
        return {
            container.addImplementedType(contract)
            container.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override public net.neoforged.neoforge.transfer.ResourceHandler<net.neoforged.neoforge.transfer.fluid.FluidResource>
                    mountedNativeStorage() { return $bridge.nativeOf(this.wrapped); }
            """.trimIndent()))
        }
    }

    private fun portable(unit: CompilationUnit, bridge: String): () -> Unit {
        val owner = unit.findAll(ClassOrInterfaceDeclaration::class.java)
            .single { it.fullyQualifiedName.orElse(null) == "$PORTABLE.InterfaceFluidHandler" }
        val contract = owner.implementedTypes.single()
        val keepAlive = owner.getMethodsByName("keepAlive").single()
        require(contract.resolve().describe() == HANDLER && keepAlive.body.orElseThrow().statements.single().toString() == "onContentTransferred();") {
            "Create portable fluid interface changed its delegated transfer callback"
        }
        val members = members("CreatePortableFluidMembers", bridge)
        return {
            check(contract.replace(StaticJavaParser.parseClassOrInterfaceType(bridge)))
            members.forEach { owner.addMember(it) }
            keepAlive.setBody(StaticJavaParser.parseBlock("""
                {
                    var transaction = net.neoforged.neoforge.transfer.transaction.Transaction.getCurrentOpenedTransaction();
                    if (transaction == null) onContentTransferred();
                    else new net.neoforged.neoforge.transfer.transaction.RootCommitJournal(
                        PortableFluidInterfaceBlockEntity.this::onContentTransferred).updateSnapshots(transaction);
                }
            """.trimIndent()))
        }
    }

    private fun members(template: String, bridge: String): List<com.github.javaparser.ast.body.BodyDeclaration<*>> {
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$template.java.template"))
            .bufferedReader().use { it.readText() }.replace("@BRIDGE@", bridge)
        return StaticJavaParser.parseTypeDeclaration("class Bindings {\n$source\n}").members.toList()
    }
}
