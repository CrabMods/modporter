package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MemberValuePair
import com.github.javaparser.ast.expr.NormalAnnotationExpr
import com.github.javaparser.ast.expr.SingleMemberAnnotationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.rules.neoforge2612to1211.NeoBackportItemPredicateOwner.Edit

/** Both explodeCreeper bodies have one server-side explosion with these six
 * arguments. 1.21.1 discards the returned Explosion. Only ModifyArgs is
 * independent of the receiver and return type at this invocation. */
internal object NeoBackportExplosionInjection {
    private const val MIXIN = "org.spongepowered.asm.mixin"
    const val CREEPER = "net.minecraft.world.entity.monster.Creeper"
    const val CALLER = "explodeCreeper"
    private const val ARGS = "(Lnet/minecraft/world/entity/Entity;DDDFLnet/minecraft/world/level/Level\$ExplosionInteraction;)"
    const val SOURCE = "Lnet/minecraft/server/level/ServerLevel;explode${ARGS}V"
    const val TARGET = "Lnet/minecraft/world/level/Level;explode${ARGS}Lnet/minecraft/world/level/Explosion;"
    const val SECTION = "backport-creeper-explosion-arguments"

    fun edits(source: String, unit: CompilationUnit, starts: List<Int>, resolved: Boolean): List<Edit> {
        if ("ServerLevel;explode" !in source) return emptyList()
        val edits = mutableListOf<Edit>()
        for (literal in unit.findAll(StringLiteralExpr::class.java)) {
            if (literal.asString() != SOURCE) continue
            val target = literal.parentNode.orElse(null) as? MemberValuePair ?: continue
            if (target.nameAsString != "target") continue
            val at = target.parentNode.orElse(null) as? NormalAnnotationExpr ?: continue
            if (at.name.identifier != "At") continue
            require(resolved) { "Source classpath required for explosion injection" }
            if (at.resolve().qualifiedName != "$MIXIN.injection.At") continue
            val pair = at.parentNode.orElse(null) as? MemberValuePair
            val injector = pair?.parentNode?.orElse(null) as? NormalAnnotationExpr
            val method = injector?.parentNode?.orElse(null) as? MethodDeclaration
            val owner = method?.parentNode?.orElse(null) as? ClassOrInterfaceDeclaration
            val mixin = owner?.annotations?.singleOrNull() as? SingleMemberAnnotationExpr
            require(pair != null && injector != null && method != null && mixin != null &&
                mixin.resolve().qualifiedName == "$MIXIN.Mixin" &&
                mixin.memberValue.isClassExpr && mixin.memberValue.asClassExpr().type.resolve().describe() == CREEPER &&
                method.type.isVoidType && !method.isStatic && method.annotations.size == 1 &&
                method.parameters.singleOrNull()?.type?.resolve()?.describe() == "$MIXIN.injection.invoke.arg.Args" &&
                injector.resolve().qualifiedName == "$MIXIN.injection.ModifyArgs" && pair.nameAsString == "at" &&
                injector.onlyOtherLiteral("method", CALLER) && at.onlyOtherLiteral("value", "INVOKE")) {
                "Unproved Creeper explosion argument injection"
            }
            val pos = literal.begin.orElseThrow()
            val offset = starts[pos.line - 1] + pos.column - 1
            require(source.startsWith("\"$SOURCE\"", offset)) { "Noncanonical explosion descriptor" }
            edits += Edit(offset, "\"$SOURCE\"", "\"$TARGET\"")
        }
        require(edits.size <= 1) { "Multiple explosion argument injections" }
        return edits
    }

    private fun NormalAnnotationExpr.onlyOtherLiteral(key: String, expected: String): Boolean {
        val value = pairs.singleOrNull { it.nameAsString == key }?.value
        return pairs.size == 2 && value is StringLiteralExpr && value.asString() == expected
    }
}
