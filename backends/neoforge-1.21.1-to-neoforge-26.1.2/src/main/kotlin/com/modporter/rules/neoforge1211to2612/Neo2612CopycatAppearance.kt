package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import java.nio.file.Path

/** Copycat connectivity uses a light view and reads model data from the backing client level. */
internal object Neo2612CopycatAppearance {
    private const val OLD_VIEW = "net.minecraft.world.level.BlockAndTintGetter"
    private const val LIGHT_VIEW = "net.minecraft.world.level.BlockAndLightGetter"
    private const val OLD_REGION = "net.minecraft.client.renderer.chunk.RenderChunkRegion"
    private const val NEW_REGION = "net.minecraft.client.renderer.chunk.RenderSectionRegion"
    private const val CLIENT_LEVEL = "net.minecraft.client.multiplayer.ClientLevel"

    fun isCopycatBlock(owner: ClassOrInterfaceDeclaration): Boolean =
        owner.getMethodsByName("isIgnoredConnectivitySide").size == 1 &&
            owner.getMethodsByName("canConnectTexturesToward").size == 1

    fun plan(unit: CompilationUnit, project: Path? = null): List<() -> Unit> {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val name = owner.fullyQualifiedName.orElse(null) ?: return emptyList()
        val modId = project?.let {
            runCatching { Neo2612Datagen().modId(it) }.getOrNull() ?: Neo2612ModMetadata.supportOwner(it)
        } ?: return emptyList()
        val compatPrefix = "com.modporter.generated.$modId.compat"
        return when {
            name == "$compatPrefix.LegacyModelDataManagers" -> listOf(manager(owner))
            name == "$compatPrefix.LegacyRenderChunkRegionView" -> listOf(backingLevel(owner))
            name == "$compatPrefix.mixin.LegacyRenderChunkRegionAccessor" -> listOf(accessor(owner))
            isCopycatBlock(owner) -> listOf(block(owner, unit, modId))
            else -> emptyList()
        }
    }

    private fun block(owner: ClassOrInterfaceDeclaration, unit: CompilationUnit, modId: String): () -> Unit {
        val methods = owner.getMethodsByName("isIgnoredConnectivitySide") + owner.getMethodsByName("canConnectTexturesToward")
        require(methods.size == 2) { "Copycat connectivity declarations changed: ${owner.nameAsString}" }
        val views = methods.map { it.getParameter(0) } + owner.getMethodsByName("getAppearance").map { it.getParameter(1) }
        require(views.all { it.type.resolve().describe() == OLD_VIEW }) { "Copycat connectivity view changed: ${owner.nameAsString}" }
        val enchantPower = owner.getMethodsByName("getEnchantPowerBonus").singleOrNull()
        val enchantPowerBody = enchantPower?.let { method ->
            if (method.parameters.size == 3 &&
                method.getParameter(1).type.resolve().describe() == "net.minecraft.world.level.LevelReader" &&
                method.body.orElse(null)?.statements?.singleOrNull()?.toString() ==
                    "return getMaterial(level, pos).getEnchantPowerBonus(level, pos);") {
                StaticJavaParser.parseBlock("""
                    {
                        BlockState material = getMaterial(level, pos);
                        return material.getBlock().getEnchantPowerBonus(material, level, pos);
                    }
                """.trimIndent())
            } else null
        }
        val tint = owner.getMembers().filterIsInstance<ClassOrInterfaceDeclaration>()
            .singleOrNull { it.nameAsString == "WrappedBlockColor" }?.let { wrapper ->
                val color = wrapper.getMethodsByName("getColor").single()
                color.findAll(MethodCallExpr::class.java).single { it.nameAsString == "getColor" }.also { lookup ->
                    require(lookup.scope.orElseThrow().toString() == "Minecraft.getInstance().getBlockColors()" &&
                        lookup.arguments.map(Any::toString) == listOf("getMaterial(pLevel, pPos)", "pLevel", "pPos", "pTintIndex"))
                }
            }
        return {
            tint?.let { lookup ->
                val colors = lookup.scope.orElseThrow()
                lookup.setScope(StaticJavaParser.parseExpression("com.modporter.generated.$modId.v2612.client.LegacyBlockTints"))
                lookup.setName("colorInWorld").arguments.addFirst(colors)
            }
            if (enchantPower != null && enchantPowerBody != null) {
                enchantPower.getParameter(1).setType("BlockGetter")
                enchantPower.setBody(enchantPowerBody)
            }
            views.forEach { it.setType(LIGHT_VIEW) }
            if (unit.findAll(com.github.javaparser.ast.type.ClassOrInterfaceType::class.java).none {
                    it.nameAsString == "BlockAndTintGetter" && it.scope.isEmpty
                }) {
                unit.imports.filter { it.nameAsString == OLD_VIEW }.forEach { it.remove() }
            }
        }
    }

    private fun manager(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val resolver = owner.getMethodsByName("resolve").single()
        val view = resolver.parameters.single()
        require(view.type.resolve().describe() == OLD_VIEW && view.nameAsString == "getter") { "Copycat manager input changed" }
        val body = StaticJavaParser.parseBlock("""
                {
                    java.util.Objects.requireNonNull(getter, "getter");
                    if (getter instanceof LegacyModelDataManagerProvider)
                        return ((LegacyModelDataManagerProvider) getter).modporter${'$'}getLegacyModelDataManager();
                    if (getter instanceof $CLIENT_LEVEL)
                        return (($CLIENT_LEVEL) getter).getModelDataManager();
                    if (getter instanceof LegacyRenderChunkRegionView)
                        return java.util.Objects.requireNonNull(
                            ((LegacyRenderChunkRegionView) getter).modporter${'$'}getBackingLevel(),
                            "render region backing level").getModelDataManager();
                    return null;
                }
            """.trimIndent())
        return {
            view.setType(LIGHT_VIEW)
            resolver.setBody(body)
        }
    }

    private fun backingLevel(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val view = owner.methods.single()
        return {
            view.setType(CLIENT_LEVEL)
            owner.setJavadocComment("Client render region view used for the backing level's live model data.")
        }
    }

    private fun accessor(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val mixin = owner.annotations.single().findAll(StringLiteralExpr::class.java).single()
        require(mixin.asString() == OLD_REGION) { "Copycat region mixin target changed" }
        val legacy = owner.methods.single()
        return {
            mixin.setValue(NEW_REGION)
            legacy.setType(CLIENT_LEVEL)
        }
    }
}
