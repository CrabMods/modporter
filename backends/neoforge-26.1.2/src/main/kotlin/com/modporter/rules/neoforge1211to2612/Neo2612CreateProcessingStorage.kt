package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.RecordDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** The saw and crusher own their processing timers separately from the inherited inventory slots. */
internal object Neo2612CreateProcessingStorage {
    const val TYPE = "com.simibubi.create.content.processing.recipe.ProcessingInventory"
    const val CRUSHER = "com.simibubi.create.content.kinetics.crusher.CrushingWheelControllerBlockEntity"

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
                private static void modporterProcessingInserted(java.util.function.Consumer<ItemStack> callback, ItemStack inserted) {
                    $bridge.afterCommit(() -> callback.accept(inserted));
                }
            """.trimIndent()))
        }
    }
}
