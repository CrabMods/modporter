package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt

/** Bind the native slot API to the same child tanks as the source composite. */
internal object Neo2612LegacyCompositeFluids {
    private const val HANDLER = "net.neoforged.neoforge.fluids.capability.IFluidHandler"

    data class PlanResult(val actions: List<() -> Unit>, val mountedUsed: Boolean)

    fun plan(unit: CompilationUnit, bridge: String): PlanResult {
        val actions = mutableListOf<() -> Unit>()
        var mountedUsed = false

        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            if (isCombinedCompositeTank(type)) {
                actions += planCombinedComposite(type, bridge)
                continue
            }
            if (isGatedCompositeInner(type)) {
                actions += planGatedComposite(type)
                continue
            }
            if (isPortableFluidInner(type)) {
                actions += planPortable(type, bridge)
                continue
            }
            if (isBoilerFluidInner(type)) {
                actions += planBoiler(type, bridge)
                continue
            }
            if (isMountedFluidWrapperSubclass(type)) {
                actions += planMounted(type, bridge)
                mountedUsed = true
            }
        }
        return PlanResult(actions, mountedUsed)
    }

    private fun isCombinedCompositeTank(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.extendedTypes.isNotEmpty()) return false
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(HANDLER)) return false
        val hasArray = type.fields.any { f ->
            !f.isStatic && f.variables.any { v ->
                runCatching { v.type.resolve().let { it.isArray && it.asArrayType().componentType.describe() == HANDLER } }.getOrDefault(false)
            }
        }
        val hasIntCount = type.getFieldByName("tankCount").map { !it.isStatic && it.getVariable(0).type.asString() == "int" }.orElse(false)
        val hasVariety = type.getFieldByName("enforceVariety").map { !it.isStatic && it.getVariable(0).type.asString() == "boolean" }.orElse(false)
        return hasArray && hasIntCount && hasVariety &&
            type.getMethodsByName("getIndexForSlot").size == 1 &&
            type.getMethodsByName("getSlotFromIndex").size == 1 &&
            type.getMethodsByName("getHandlerFromIndex").size == 1
    }

    private fun planCombinedComposite(container: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val contract = container.implementedTypes.single()
        val arrayField = container.fields.first { f ->
            !f.isStatic && f.variables.any { v ->
                runCatching { v.type.resolve().let { it.isArray && it.asArrayType().componentType.describe() == HANDLER } }.getOrDefault(false)
            }
        }.variables.single().nameAsString
        val members = members(
            "LegacyCompositeFluidMembers",
            bridge,
            mapOf(
                "@SELF@" to container.nameAsString,
                "@ARRAY_FIELD@" to arrayField,
                "@COUNT_FIELD@" to "tankCount",
                "@VARIETY_GUARD@" to "enforceVariety"
            )
        )
        return {
            check(contract.replace(StaticJavaParser.parseClassOrInterfaceType(bridge)))
            members.forEach { container.addMember(it) }
        }
    }

    private fun isGatedCompositeInner(type: ClassOrInterfaceDeclaration): Boolean {
        val outer = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        val base = type.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
        } ?: return false
        if (!isCombinedCompositeTank(base)) return false
        return outer.getFieldByName("insertionAllowed").map { !it.isStatic && it.getVariable(0).type.asString() == "boolean" }.orElse(false) &&
            outer.getFieldByName("extractionAllowed").map { !it.isStatic && it.getVariable(0).type.asString() == "boolean" }.orElse(false)
    }

    private fun planGatedComposite(handler: ClassOrInterfaceDeclaration): () -> Unit = {
        handler.addMember(StaticJavaParser.parseMethodDeclaration(
            "@Override protected boolean allowsNativeInsertion() { return insertionAllowed; }"))
        handler.addMember(StaticJavaParser.parseMethodDeclaration(
            "@Override protected boolean allowsNativeExtraction() { return extractionAllowed; }"))
    }

    private fun isPortableFluidInner(type: ClassOrInterfaceDeclaration): Boolean {
        val outer = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (type.extendedTypes.isNotEmpty()) return false
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(HANDLER)) return false
        val keepAlive = type.getMethodsByName("keepAlive").singleOrNull() ?: return false
        val stmt = keepAlive.body.orElse(null)?.statements?.singleOrNull()?.toString() ?: return false
        if (stmt != "onContentTransferred();") return false
        val hasWrapped = type.fields.any { f ->
            f.variables.any { it.nameAsString == "wrapped" }
        }
        return hasWrapped && outer.getMethodsByName("isConnected").isNotEmpty() &&
            outer.getMethodsByName("canTransfer").isNotEmpty() &&
            outer.getMethodsByName("onContentTransferred").isNotEmpty()
    }

    private fun planPortable(owner: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val outer = owner.parentNode.orElseThrow() as ClassOrInterfaceDeclaration
        val contract = owner.implementedTypes.single()
        val keepAlive = owner.getMethodsByName("keepAlive").single()
        val members = members("LegacyPortableFluidMembers", bridge)
        return {
            check(contract.replace(StaticJavaParser.parseClassOrInterfaceType(bridge)))
            members.forEach { owner.addMember(it) }
            keepAlive.setBody(StaticJavaParser.parseBlock("""
                {
                    var transaction = net.neoforged.neoforge.transfer.transaction.Transaction.getCurrentOpenedTransaction();
                    if (transaction == null) onContentTransferred();
                    else new net.neoforged.neoforge.transfer.transaction.RootCommitJournal(
                        ${outer.nameAsString}.this::onContentTransferred).updateSnapshots(transaction);
                }
            """.trimIndent()))
        }
    }

    private fun isBoilerFluidInner(type: ClassOrInterfaceDeclaration): Boolean {
        val boiler = type.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (type.extendedTypes.isNotEmpty()) return false
        val impls = type.implementedTypes.mapNotNull { runCatching { it.resolve().asReferenceType().qualifiedName }.getOrNull() }
        if (impls != listOf(HANDLER)) return false
        val fill = type.getMethodsByName("fill").singleOrNull() ?: return false
        val guardedWrite = fill.body.orElse(null)?.statements?.filterIsInstance<IfStmt>()?.singleOrNull {
            it.condition.toString() == "action.execute()"
        } ?: return false
        if (guardedWrite.elseStmt.isPresent) return false
        val addition = (guardedWrite.thenStmt as? ExpressionStmt)?.expression as? AssignExpr ?: return false
        if (addition.operator != AssignExpr.Operator.PLUS) return false
        val fieldName = addition.target.toString()
        val supply = boiler.getFieldByName(fieldName).orElse(null)?.variables?.singleOrNull() ?: return false
        return !boiler.getFieldByName(fieldName).orElseThrow().isStatic && supply.type.asString() == "int"
    }

    private fun planBoiler(handler: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val boiler = handler.parentNode.orElseThrow() as ClassOrInterfaceDeclaration
        val contract = handler.implementedTypes.single()
        val fill = handler.getMethodsByName("fill").single()
        val guardedWrite = fill.body.orElseThrow().statements.filterIsInstance<IfStmt>().single {
            it.condition.toString() == "action.execute()"
        }
        val addition = (guardedWrite.thenStmt as ExpressionStmt).expression as AssignExpr
        val supplyName = addition.target.toString()
        val deltaExpr = addition.value.toString()
        val transaction = "net.neoforged.neoforge.transfer.transaction"
        val journal = StaticJavaParser.parseBodyDeclaration("""
            private final $transaction.SnapshotJournal<Integer> waterIntakeJournal = new $transaction.SnapshotJournal<>() {
                @Override protected Integer createSnapshot() { return $supplyName; }
                @Override protected void revertToSnapshot(Integer count) { $supplyName = count; }
            };
        """.trimIndent())
        return {
            check(contract.replace(StaticJavaParser.parseClassOrInterfaceType(bridge)))
            boiler.addMember(journal)
            guardedWrite.setThenStmt(StaticJavaParser.parseBlock("""
                {
                    var transaction = $transaction.Transaction.getCurrentOpenedTransaction();
                    if (transaction != null) waterIntakeJournal.updateSnapshots(transaction);
                    $supplyName += $deltaExpr;
                }
            """.trimIndent()))
        }
    }

    private fun isMountedFluidWrapperSubclass(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.isAbstract) return false
        val base = type.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().typeDeclaration.orElse(null)?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration }.getOrNull()
        } ?: return false
        if (!base.isAbstract) return false
        val wrappedField = base.getFieldByName("wrapped").orElse(null) ?: return false
        if (wrappedField.isStatic || !wrappedField.isFinal) return false
        val baseImplementsFluid = runCatching {
            base.resolve().allAncestors.any { it.qualifiedName == HANDLER }
        }.getOrDefault(false)
        if (!baseImplementsFluid) return false
        return listOf("fill", "drain").all { name -> type.getMethodsByName(name).isEmpty() } &&
            type.implementedTypes.none { it.nameAsString == "LegacyMountedFluidHandler" }
    }

    private fun planMounted(container: ClassOrInterfaceDeclaration, bridge: String): () -> Unit {
        val contract = bridge.substringBeforeLast('.') + ".LegacyMountedFluidHandler"
        return {
            container.addImplementedType(contract)
            container.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override public net.neoforged.neoforge.transfer.ResourceHandler<net.neoforged.neoforge.transfer.fluid.FluidResource>
                    mountedNativeStorage() { return $bridge.nativeOf(this.wrapped); }
            """.trimIndent()))
        }
    }

    private fun members(
        template: String,
        bridge: String,
        replacements: Map<String, String> = emptyMap()
    ): List<com.github.javaparser.ast.body.BodyDeclaration<*>> {
        var source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$template.java.template"))
            .bufferedReader().use { it.readText() }.replace("@BRIDGE@", bridge)
        for ((token, value) in replacements) {
            source = source.replace(token, value)
        }
        return StaticJavaParser.parseTypeDeclaration("class Bindings {\n$source\n}").members.toList()
    }
}
