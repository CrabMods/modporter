package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Journal the compartment filters and synchronous slot arrangement of a compartment-filtered toolbox storage. */
internal object Neo2612LegacyToolboxStorage {
    private const val STORAGE = "net.neoforged.neoforge.items.ItemStackHandler"
    private const val STACK = "net.minecraft.world.item.ItemStack"

    fun isToolboxStorage(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.isInterface) return false
        val direct = type.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().qualifiedName == STORAGE }.getOrDefault(false)
        } ?: false
        if (!direct) return false
        val hasFilters = type.getFieldByName("filters").map {
            !it.isStatic && runCatching {
                val ref = it.getVariable(0).type.resolve().asReferenceType()
                ref.qualifiedName == "java.util.List" && ref.typeParametersValues().singleOrNull()?.describe() == STACK
            }.getOrDefault(false)
        }.orElse(false)
        val hasSettling = type.getFieldByName("settling").map { !it.isStatic && it.getVariable(0).type.asString() == "boolean" }.orElse(false)
        val hasLimited = type.getFieldByName("limitedMode").map { !it.isStatic && it.getVariable(0).type.asString() == "boolean" }.orElse(false)
        return hasFilters && hasSettling && hasLimited &&
            type.getFieldByName("blockEntity").isPresent &&
            type.getMethodsByName("inLimitedMode").size == 1 &&
            type.getMethodsByName("insertItem").size == 1 &&
            type.getMethodsByName("deserializeNBT").size == 1 &&
            type.getMethodsByName("onContentsChanged").size == 1 &&
            type.getMethodsByName("notifyUpdate").size == 1
    }

    fun planMenu(unit: CompilationUnit): List<() -> Unit> {
        val menu = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        if (menu.isInterface) return emptyList()
        val quickMove = menu.getMethodsByName("quickMoveStack").singleOrNull() ?: return emptyList()
        val notify = quickMove.findAll(MethodCallExpr::class.java).singleOrNull { call ->
            if (call.nameAsString != "onContentsChanged" || call.arguments.size != 1) return@singleOrNull false
            val scope = call.scope.orElse(null) as? FieldAccessExpr ?: return@singleOrNull false
            runCatching {
                val decl = scope.calculateResolvedType().asReferenceType().typeDeclaration.orElse(null)
                    ?.toAst()?.orElse(null) as? ClassOrInterfaceDeclaration
                decl != null && isToolboxStorage(decl)
            }.getOrDefault(false)
        } ?: return emptyList()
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

            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                void modporterMenuStackChanged(int slot) {
                    beforeAccess();
                    onContentsChanged(slot);
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseBodyDeclaration("""
                private static final class ModporterToolboxSnapshot {
                    final java.util.List<$STACK> filterList;
                    final java.util.List<$STACK> filters;
                    final boolean settling;
                    final boolean limitedMode;

                    ModporterToolboxSnapshot(java.util.List<$STACK> filterList, boolean settling, boolean limitedMode) {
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
