package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Processing inventories own their timers separately from the inherited inventory slots. */
internal object Neo2612LegacyProcessingStorage {
    private const val STORAGE = "net.neoforged.neoforge.items.ItemStackHandler"
    private const val STACK = "net.minecraft.world.item.ItemStack"

    fun isProcessingStorage(type: ClassOrInterfaceDeclaration): Boolean {
        if (type.isInterface) return false
        val direct = type.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().asReferenceType().qualifiedName == STORAGE }.getOrDefault(false)
        } ?: false
        if (!direct) return false
        val hasRemaining = type.getFieldByName("remainingTime").map { !it.isStatic && it.getVariable(0).type.asString() == "float" }.orElse(false)
        val hasDuration = type.getFieldByName("recipeDuration").map { !it.isStatic && it.getVariable(0).type.asString() == "float" }.orElse(false)
        val hasApplied = type.getFieldByName("appliedRecipe").map { !it.isStatic && it.getVariable(0).type.asString() == "boolean" }.orElse(false)
        val hasLimit = type.getFieldByName("limit").map { !it.isStatic && it.getVariable(0).type.asString() == "boolean" }.orElse(false)
        val hasCallback = type.getFieldByName("callback").map {
            !it.isStatic && runCatching { it.getVariable(0).type.resolve().describe() == "java.util.function.Consumer<$STACK>" }.getOrDefault(false)
        }.orElse(false)
        return hasRemaining && hasDuration && hasApplied && hasLimit && hasCallback &&
            type.getMethodsByName("withSlotLimit").size == 1 &&
            type.getMethodsByName("clear").size == 1 &&
            type.getMethodsByName("deserializeNBT").size == 1 &&
            type.getMethodsByName("insertItem").singleOrNull()?.findAll(MethodCallExpr::class.java)
                ?.count { it.nameAsString == "accept" && it.scope.orElse(null)?.toString() == "callback" } == 1
    }

    fun plan(type: ClassOrInterfaceDeclaration, direct: ClassOrInterfaceType, helper: String): () -> Unit {
        val callback = type.getMethodsByName("insertItem").single().findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "accept" && it.scope.orElse(null).toString() == "callback"
        }
        val journalBeforeWrites = listOf("clear", "deserializeNBT", "withSlotLimit").map { type.getMethodsByName(it).single() }
        val bridge = "${helper.substringBeforeLast('.')}.LegacyItemHandler"
        return {
            check(direct.replace(StaticJavaParser.parseClassOrInterfaceType(helper)))
            check(callback.replace(StaticJavaParser.parseExpression<MethodCallExpr>(
                "modporterProcessingInserted(callback, getStackInSlot(slot))"
            )))
            for (method in journalBeforeWrites) {
                method.body.orElseThrow().addStatement(0, StaticJavaParser.parseStatement("beforeAccess();"))
            }
            val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_25))
            val state = parser.parseBodyDeclaration<RecordDeclaration>("""
                private record ModporterProcessingState(float remaining, float duration, boolean applied, boolean limited) {}
            """.trimIndent())
            check(state.isSuccessful) { state.problems.joinToString("\n") }
            type.addMember(state.result.orElseThrow())
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override protected Object captureStorageExtension() {
                    return new ModporterProcessingState(remainingTime, recipeDuration, appliedRecipe, limit);
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override protected void restoreStorageExtension(Object extension) {
                    ModporterProcessingState saved = (ModporterProcessingState) extension;
                    remainingTime = saved.remaining();
                    recipeDuration = saved.duration();
                    appliedRecipe = saved.applied();
                    limit = saved.limited();
                }
            """.trimIndent()))
            type.addMember(StaticJavaParser.parseMethodDeclaration("""
                private static void modporterProcessingInserted(java.util.function.Consumer<$STACK> callback, $STACK inserted) {
                    $bridge.afterCommit(() -> callback.accept(inserted));
                }
            """.trimIndent()))
        }
    }
}
