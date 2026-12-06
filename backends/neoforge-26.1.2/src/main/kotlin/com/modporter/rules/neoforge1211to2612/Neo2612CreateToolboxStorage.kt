package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Journal the compartment filters and synchronous slot arrangement of the audited Create toolbox. */
internal object Neo2612CreateToolboxStorage {
    const val TYPE = "com.simibubi.create.content.equipment.toolbox.ToolboxInventory"

    fun planMenu(unit: CompilationUnit): List<() -> Unit> {
        val menu = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (menu.fullyQualifiedName.orElse(null) != "com.simibubi.create.content.equipment.toolbox.ToolboxMenu") return emptyList()
        val notify = menu.getMethodsByName("quickMoveStack").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "onContentsChanged" && it.scope.orElse(null)?.toString() == "contentHolder.inventory" &&
                it.arguments.map(Any::toString) == listOf("index")
        }
        return listOf({ notify.setName("modporterMenuStackChanged") })
    }

    fun plan(type: ClassOrInterfaceDeclaration, direct: ClassOrInterfaceType, helper: String): () -> Unit {
        val changed = type.getMethodsByName("onContentsChanged").single()
        val baseChange = changed.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "onContentsChanged" && it.scope.orElse(null) is SuperExpr
        }
        val update = type.getMethodsByName("notifyUpdate").single().findAll(MethodCallExpr::class.java)
            .single { it.nameAsString == "notifyUpdate" }
        val mutators = listOf("inLimitedMode", "insertItem", "deserializeNBT").map { type.getMethodsByName(it).single() }
        val bridge = "${helper.substringBeforeLast('.')}.LegacyItemHandler"

        return {
            direct.replace(StaticJavaParser.parseClassOrInterfaceType(helper))
            changed.setName("onImmediateContentsChanged")
            baseChange.setName("onImmediateContentsChanged")
            update.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$bridge.afterCommit(blockEntity::notifyUpdate)"))
            for (method in mutators) method.body.orElseThrow().addStatement(0, StaticJavaParser.parseStatement("beforeAccess();"))

            // Quick-move shrinks the live stack. The explicit notification still settles the compartment
            // and goes through the same journal-aware callback as changes made through the handler.
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                void modporterMenuStackChanged(int slot) {
                    beforeAccess();
                    onContentsChanged(slot);
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private static final class ModporterToolboxSnapshot {
                    final java.util.List<ItemStack> filterList;
                    final java.util.List<ItemStack> filters;
                    final boolean settling;
                    final boolean limitedMode;

                    ModporterToolboxSnapshot(java.util.List<ItemStack> filterList, boolean settling, boolean limitedMode) {
                        this.filterList = filterList;
                        this.filters = new java.util.ArrayList<>(filterList);
                        this.settling = settling;
                        this.limitedMode = limitedMode;
                    }
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override protected Object captureStorageExtension() {
                    return new ModporterToolboxSnapshot(filters, settling, limitedMode);
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override protected void restoreStorageExtension(Object extension) {
                    ModporterToolboxSnapshot snapshot = (ModporterToolboxSnapshot) extension;
                    filters = snapshot.filterList;
                    filters.clear();
                    filters.addAll(snapshot.filters);
                    settling = snapshot.settling;
                    limitedMode = snapshot.limitedMode;
                }
            """.trimIndent()))
        }
    }
}
