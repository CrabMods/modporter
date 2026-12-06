package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.type.ClassOrInterfaceType

/** Route Create's old shared tint views to common reads, the overlay SPI, or actual client rendering views. */
internal class Neo2612CreateTintViews(private val enabled: Boolean) {
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return emptyList()
        val name = owner.nameAsString
        val target = when (name) {
            in COMMON_READERS -> "net.minecraft.world.level.BlockGetter"
            "ConnectedGlassBlock" -> "net.minecraft.world.level.BlockAndLightGetter"
            in CLIENT_MODELS -> "net.minecraft.client.renderer.block.BlockAndTintGetter"
            else -> return emptyList()
        }
        val imported = unit.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == SOURCE }
            ?: return emptyList()
        val references = unit.findAll(ClassOrInterfaceType::class.java).filter {
            it.nameAsString == SIMPLE && (it.scope.isEmpty || it.toString() == SOURCE)
        }
        val wrapper = when (name) {
            "WrappedBlockAndTintGetter", "FilteredBlockAndTintGetter" -> "wrapped"
            "LegacyModelDataBlockAndTintGetter" -> "delegate"
            else -> null
        }
        val shade = wrapper?.let {
            owner.getMethodsByName("getShade").single().also { method ->
                require(method.parameters.size == 2 && method.body.orElseThrow().statements.single().toString() ==
                    "return $it.getShade(${method.getParameter(0).nameAsString}, ${method.getParameter(1).nameAsString});") {
                    "Create's tint wrapper changed its light delegation: $method"
                }
            }
        }
        return listOf({
            for (reference in references.filter { it.findCompilationUnit().orElse(null) === unit }) {
                if (reference.scope.isPresent || target.substringAfterLast('.') != SIMPLE) {
                    check(reference.replace(StaticJavaParser.parseClassOrInterfaceType(target)))
                }
            }
            if (imported.findCompilationUnit().orElse(null) === unit) {
                if (target.substringAfterLast('.') == SIMPLE && unit.imports.none { it !== imported && it.nameAsString == target })
                    imported.setName(target) else imported.remove()
            }
            if (shade != null) {
                shade.setName("cardinalLighting")
                shade.setType("net.minecraft.world.level.CardinalLighting")
                shade.parameters.clear()
                shade.setBody(StaticJavaParser.parseBlock("{ return $wrapper.cardinalLighting(); }"))
            }
        })
    }

    private companion object {
        const val SOURCE = "net.minecraft.world.level.BlockAndTintGetter"
        const val SIMPLE = "BlockAndTintGetter"
        val COMMON_READERS = setOf("FluidTransportBehaviour", "PumpBlockEntity", "StraightPipeBlockEntity", "FluidPipeBlockEntity",
            "FluidPipeBlock", "FactoryPanelBehaviour", "CrafterHelper", "GirderBlock")
        val CLIENT_MODELS = setOf("PipeAttachmentModel", "WrappedBlockAndTintGetter", "FluidTankModel", "LegacyModelDataBlockAndTintGetter",
            "FluidTankCTBehaviour", "ItemVaultCTBehaviour", "BrassTunnelCTBehaviour", "ContraptionVisual", "ActorVisual", "LinearChassisBlock",
            "TableClothModel", "TrapdoorCTBehaviour", "RoofBlockCTBehaviour", "BakedModelWrapperWithData", "WeatheredIronWindowPaneCTBehaviour",
            "WeatheredIronWindowCTBehaviour", "MetalScaffoldingCTBehaviour", "GirderCTBehaviour", "ConnectedGirderModel", "CrafterCTBehaviour",
            "EncasedCTBehaviour", "FilteredBlockAndTintGetter", "EncasedCogCTBehaviour", "CopycatModel", "FactoryPanelModel",
            "ConnectedTextureBehaviour", "GlassPaneCTBehaviour", "CTModel", "RotatedPillarCTBehaviour")
    }
}
