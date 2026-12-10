package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.CastExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.EnclosedExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import java.nio.file.Path

/** Preserve no-shadow font wrappers through the target's deferred glyph preparation. */
internal class Neo2612LegacyNoShadowFont(
    private val project: Path,
    private val enabled: Boolean = true,
    private val mixins: Neo2612GeneratedMixins
) {
    private val modId by lazy { Neo2612ModMetadata.modIdOrNull(project) }

    fun retires(unit: CompilationUnit): Boolean {
        if (!enabled) return false
        val type = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return false
        if (!type.isInterface) return false
        val mixin = type.getAnnotationByName("Mixin").orElse(null) ?: return false
        val targetsFont = mixin.findAll(ClassExpr::class.java).any {
            runCatching { it.type.resolve().asReferenceType().qualifiedName == FONT }.getOrDefault(false)
        }
        if (!targetsFont || type.methods.size != 1) return false
        val accessor = type.methods.single()
        if (accessor.getAnnotationByName("Accessor").orElse(null)?.toString() != "@Accessor(\"fonts\")") return false
        val fqn = type.fullyQualifiedName.orElse(null) ?: return false
        val ownerMod = modId ?: return false
        val entry = if (".mixin." in fqn) fqn.substringAfter(".mixin.") else type.nameAsString
        mixins.retire(project, "$ownerMod.mixins.json", entry)
        return true
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val wrapper = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val extendsFont = wrapper.extendedTypes.singleOrNull()?.let {
            runCatching { it.resolve().describe() == FONT }.getOrDefault(false)
        } ?: false
        if (!extendsFont) return emptyList()
        val constructor = wrapper.constructors.singleOrNull() ?: return emptyList()
        val superCall = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return emptyList()
        if (superCall.isThis || superCall.arguments.size != 2 || superCall.getArgument(1).toString() != "false") return emptyList()
        val fontArg = superCall.getArgument(0) as? MethodCallExpr ?: return emptyList()
        var scopeExpr: Expression? = fontArg.scope.orElse(null)
        while (scopeExpr is EnclosedExpr) scopeExpr = scopeExpr.inner
        val castScope = scopeExpr as? CastExpr ?: return emptyList()
        if (castScope.expression.toString() != "wrapped") return emptyList()
        val resolvedAccessor = runCatching { fontArg.resolve().toAst().orElse(null) }.getOrNull()
        val accessorOwner = runCatching { fontArg.resolve().declaringType().qualifiedName }.getOrNull()
        val isFontsAccessor = (resolvedAccessor as? com.github.javaparser.ast.body.MethodDeclaration)
            ?.getAnnotationByName("Accessor")?.orElse(null)?.toString() == "@Accessor(\"fonts\")"
        if (!isFontsAccessor) return emptyList()

        val immediate = wrapper.getMethodsByName("drawInBatch")
        require(immediate.size == 4 && immediate.all { method ->
            val call = method.body.orElseThrow().statements.single().asReturnStmt().expression.orElseThrow().asMethodCallExpr()
            call.nameAsString == "drawInBatch" && call.scope.orElseThrow().toString() == "wrapped" && call.getArgument(4).toString() == "false"
        }) { "Legacy no-shadow font no longer delegates its source draw calls" }
        val outline = wrapper.getMethodsByName("drawInBatch8xOutline").single()
        val height = wrapper.getMethodsByName("wordWrapHeight").single { it.getParameter(0).typeAsString == "String" }
        val accessorImport = unit.imports.firstOrNull { it.nameAsString == accessorOwner }
        val matrix = unit.imports.single { it.nameAsString == "org.joml.Matrix4f" }
        return listOf({
            superCall.setArguments(NodeList(StaticJavaParser.parseExpression<Expression>("wrapped.provider")))
            immediate.forEach { check(it.remove()) }
            accessorImport?.remove()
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
        const val FONT = "net.minecraft.client.gui.Font"
    }
}
