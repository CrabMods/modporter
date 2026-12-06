package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path

/** Create's JSON recipe reload precedes the native fluid component binding fence. */
internal class Neo2612CreateFluidRecipes(private val enabled: Boolean) {
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val edit = when (owner.fullyQualifiedName.orElse(null)) {
            "com.simibubi.create.foundation.fluid.FluidIngredient" -> ingredient(owner)
            "com.simibubi.create.content.processing.recipe.ProcessingRecipeSerializer" -> output(owner)
            else -> return emptyList()
        }
        used = true
        return listOf(edit)
    }

    private fun ingredient(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val stackIngredient = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>()
            .single { it.nameAsString == "FluidStackIngredient" }
        val read = stackIngredient.getMethodsByName("readInternal").single { it.parameters.single().typeAsString == "JsonObject" }
        val original = read.body.orElseThrow().statements.map(Any::toString)
        require(original.size == 3 && original[0] == "FluidStack stack = FluidHelper.deserializeFluidStack(json);" &&
            original[1] == "fluid = stack.getFluid();" &&
            original[2] == "tagToMatch = stack.getOrDefault(net.minecraft.core.component.DataComponents.CUSTOM_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag();")
        return {
            read.setBody(StaticJavaParser.parseBlock("""
                {
                    var decoded = $TYPE.parse(json);
                    fluid = decoded.ingredientFluid();
                    tagToMatch = decoded.ingredientTag();
                }
            """.trimIndent()))
        }
    }

    private fun output(owner: ClassOrInterfaceDeclaration): () -> Unit {
        val read = owner.getMethodsByName("readFromJson").single()
        val fluids = read.findAll(VariableDeclarator::class.java).single { it.nameAsString == "fluidResults" }
        require(fluids.typeAsString == "NonNullList<FluidStack>" && fluids.initializer.orElseThrow().toString() == "NonNullList.create()")
        val deserialize = read.findAll(MethodCallExpr::class.java).single {
            it.toString() == "FluidHelper.deserializeFluidStack(jsonObject)"
        }
        val outputs = read.findAll(MethodCallExpr::class.java).single { it.nameAsString == "withFluidOutputs" }
        require(outputs.arguments.single().toString() == "fluidResults")
        return {
            fluids.setType("java.util.List<$TYPE>").setInitializer("new java.util.ArrayList<>()")
            check(deserialize.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$TYPE.parse(jsonObject)")))
            outputs.setArgument(0, StaticJavaParser.parseExpression("$TYPE.outputs(fluidResults)"))
        }
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/CreateRecipeFluid.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", PACKAGE)
            .replace("@SNBT@", "com.modporter.generated.create.v2612.nbt.LegacyRecipeSnbt")
        return mapOf(project.resolve("src/main/java/${TYPE.replace('.', '/')}.java") to source)
    }

    private companion object {
        const val PACKAGE = "com.modporter.generated.create.v2612.recipes"
        const val TYPE = "$PACKAGE.CreateRecipeFluid"
    }
}
