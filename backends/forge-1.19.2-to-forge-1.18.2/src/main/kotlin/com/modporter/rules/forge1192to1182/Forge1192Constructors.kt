package com.modporter.rules.forge1192to1182

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.resolution.declarations.ResolvedConstructorDeclaration
import com.modporter.core.pipeline.RuleRefusal
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_AMBIGUOUS_TARGET
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.CAT_EVALUATION_ORDER_UNSAFE
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.matchesTypeRef
import com.modporter.rules.forge1192to1182.Forge1192BackportNameResolution.refusal
import java.nio.file.Path

/** An exact binding is necessary but does not make a renderer, RNG or holder lookup disposable. */
internal object Forge1192Constructors {
    private const val HAND = "net.minecraft.client.renderer.entity.layers.ItemInHandLayer"
    private const val INPUT = "net.minecraft.commands.arguments.item.ItemInput"
    private const val SOUND = "net.minecraft.client.resources.sounds.AbstractSoundInstance"
    private const val TICK = "net.minecraft.client.resources.sounds.AbstractTickableSoundInstance"
    private val sounds = setOf("net/minecraft/sounds/SoundEvent", "net/minecraft/resources/ResourceLocation").map {
        "(L$it;Lnet/minecraft/sounds/SoundSource;Lnet/minecraft/util/RandomSource;)V"
    }.toSet()
    private val shapes = mapOf(
        HAND to setOf("(Lnet/minecraft/client/renderer/entity/RenderLayerParent;Lnet/minecraft/client/renderer/ItemInHandRenderer;)V"),
        INPUT to setOf("(Lnet/minecraft/core/Holder;Lnet/minecraft/nbt/CompoundTag;)V"),
        SOUND to sounds,
        TICK to sounds,
    )

    fun check(file: Path, cu: CompilationUnit, sdk: Forge1192BackportSdkContext, imports: Map<String, String>,
              stars: Set<String>, refusals: MutableList<RuleRefusal>) {
        fun inspect(node: Node, type: String, count: Int, holderLookup: Boolean,
                    resolve: () -> ResolvedConstructorDeclaration) {
            val expected = shapes.keys.singleOrNull { matchesTypeRef(type, it, imports, stars) } ?: return
            if (expected == INPUT && !holderLookup) return
            if (count != (if (expected == HAND || expected == INPUT) 2 else 3)) return
            val resolved = runCatching { resolve() }.getOrNull()
            if (resolved != null && resolved.declaringType().qualifiedName != expected) return
            val descriptor = resolved?.let { ctor ->
                runCatching {
                    (0 until ctor.numberOfParams).joinToString("", "(", ")V") { ctor.getParam(it).type.toDescriptor() }
                }.getOrNull()
            }
            val exact = descriptor != null && descriptor in shapes.getValue(expected) &&
                sdk.sourceIndex?.constructors(expected)?.singleOrNull { it.desc == descriptor } != null
            refusals += refusal(Forge1192ClientAndGameplayRewriters.RULE_GAMEPLAY_APIS, file, node,
                if (exact) CAT_EVALUATION_ORDER_UNSAFE else CAT_AMBIGUOUS_TARGET,
                if (exact) "Cannot discard constructor argument effects or explicit values for $expected$descriptor"
                else "Unproved constructor owner or descriptor for $expected")
        }
        for (creation in cu.findAll(ObjectCreationExpr::class.java)) {
            val first = creation.arguments.firstOrNull() as? MethodCallExpr
            inspect(creation, creation.type.nameWithScope, creation.arguments.size,
                first?.nameAsString == "builtInRegistryHolder") { creation.resolve() }
        }
        for (call in cu.findAll(ExplicitConstructorInvocationStmt::class.java)) {
            if (call.isThis) continue
            val parent = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                ?.extendedTypes?.singleOrNull() ?: continue
            inspect(call, parent.nameWithScope, call.arguments.size, false) { call.resolve() }
        }
    }
}
