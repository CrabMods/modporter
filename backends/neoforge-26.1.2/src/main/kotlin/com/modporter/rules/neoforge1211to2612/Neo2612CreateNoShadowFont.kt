package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.Expression
import java.nio.file.Path

/** Preserve the font delegate used by Create's text fields through the target's deferred glyph preparation. */
internal class Neo2612CreateNoShadowFont(private val project: Path, private val enabled: Boolean,
                                        private val mixins: Neo2612GeneratedMixins) {
    fun retires(unit: CompilationUnit): Boolean {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != ACCESSOR) return false
        val accessor = unit.primaryType.orElseThrow().getMethodsByName("create\$getFonts").single()
        require(accessor.getAnnotationByName("Accessor").orElseThrow().toString() == "@Accessor(\"fonts\")")
        mixins.retire(project, "create.mixins.json", "accessor.FontAccessor")
        return true
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled || unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) != OWNER) return emptyList()
        val wrapper = unit.getClassByName("NoShadowFontWrapper").orElseThrow()
        require(wrapper.extendedTypes.single().resolve().describe() == "net.minecraft.client.gui.Font")
        val constructor = wrapper.constructors.single()
        val superCall = constructor.body.getStatement(0).asExplicitConstructorInvocationStmt()
        require(!superCall.isThis && superCall.arguments.map(Any::toString) == listOf("((FontAccessor) wrapped).create\$getFonts()", "false"))
        val immediate = wrapper.getMethodsByName("drawInBatch")
        require(immediate.size == 4 && immediate.all { method ->
            val call = method.body.orElseThrow().statements.single().asReturnStmt().expression.orElseThrow().asMethodCallExpr()
            call.nameAsString == "drawInBatch" && call.scope.orElseThrow().toString() == "wrapped" && call.getArgument(4).toString() == "false"
        }) { "Create's no-shadow font no longer delegates its source draw calls" }
        val outline = wrapper.getMethodsByName("drawInBatch8xOutline").single()
        val height = wrapper.getMethodsByName("wordWrapHeight").single { it.getParameter(0).typeAsString == "String" }
        val accessor = unit.imports.single { it.nameAsString == ACCESSOR }
        val matrix = unit.imports.single { it.nameAsString == "org.joml.Matrix4f" }
        return listOf({
            superCall.setArguments(NodeList(StaticJavaParser.parseExpression<Expression>("wrapped.provider")))
            immediate.forEach { check(it.remove()) }
            accessor.remove()
            matrix.setName("org.joml.Matrix4fc")
            outline.getParameter(5).setType("Matrix4fc")
            height.setBody(StaticJavaParser.parseBlock("""{
                return 9 * wrapped.getSplitter().splitLines(pStr, pMaxWidth, net.minecraft.network.chat.Style.EMPTY).size();
            }"""))
            wrapper.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public Font.PreparedText prepareText(String text, float x, float y, int color, boolean shadow, int background) {
                    return wrapped.prepareText(text, x, y, color, false, background);
                }
            """.trimIndent()))
            wrapper.addMember(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public Font.PreparedText prepareText(FormattedCharSequence text, float x, float y, int color,
                        boolean shadow, boolean includeEmpty, int background) {
                    return wrapped.prepareText(text, x, y, color, false, includeEmpty, background);
                }
            """.trimIndent()))
        })
    }

    private companion object {
        const val OWNER = "com.simibubi.create.content.trains.station.NoShadowFontWrapper"
        const val ACCESSOR = "com.simibubi.create.foundation.mixin.accessor.FontAccessor"
    }
}
