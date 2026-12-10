package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import java.nio.file.Path

/** Legacy JSON recipe fluid reload precedes the native fluid component binding fence. */
internal class Neo2612LegacyFluidRecipes(private val project: Path) {
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val owner = unit.primaryType.orElse(null) as? ClassOrInterfaceDeclaration ?: return emptyList()
        val typeFqn = recipeFluidType(project)
        val edit = matchFluidStackIngredient(owner, typeFqn) ?: matchProcessingSerializer(owner, typeFqn) ?: return emptyList()
        used = true
        return listOf(edit)
    }

    private fun matchFluidStackIngredient(owner: ClassOrInterfaceDeclaration, typeFqn: String): (() -> Unit)? {
        val isPredicate = owner.implementedTypes.any {
            runCatching { it.resolve().asReferenceType().qualifiedName == "java.util.function.Predicate" }.getOrDefault(false)
        }
        if (!isPredicate) return null
        val stackIngredient = owner.members.filterIsInstance<ClassOrInterfaceDeclaration>().singleOrNull { decl ->
            decl.getMethodsByName("readInternal").any {
                it.parameters.size == 1 && it.getParameter(0).typeAsString == "JsonObject"
            } && decl.getFieldByName("fluid").isPresent && decl.getFieldByName("tagToMatch").isPresent
        } ?: return null
        val read = stackIngredient.getMethodsByName("readInternal").single { it.parameters.single().typeAsString == "JsonObject" }
        val stmts = read.body.orElse(null)?.statements ?: return null
        if (stmts.size != 3) return null
        val decl = stmts[0].asExpressionStmt().expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: return null
        val stackVar = decl.variables.singleOrNull() ?: return null
        val initCall = stackVar.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (initCall.nameAsString != "deserializeFluidStack" || initCall.arguments.size != 1 ||
            initCall.getArgument(0).toString() != read.getParameter(0).nameAsString) return null
        if (stmts[1].toString() != "fluid = ${stackVar.nameAsString}.getFluid();") return null
        if (!stmts[2].toString().startsWith("tagToMatch = ${stackVar.nameAsString}.getOrDefault(")) return null
        val jsonParam = read.getParameter(0).nameAsString
        return {
            read.setBody(StaticJavaParser.parseBlock("""
                {
                    var decoded = $typeFqn.parse($jsonParam);
                    fluid = decoded.ingredientFluid();
                    tagToMatch = decoded.ingredientTag();
                }
            """.trimIndent()))
        }
    }

    private fun matchProcessingSerializer(owner: ClassOrInterfaceDeclaration, typeFqn: String): (() -> Unit)? {
        val isSerializer = owner.implementedTypes.any {
            runCatching { it.resolve().asReferenceType().qualifiedName == "net.minecraft.world.item.crafting.RecipeSerializer" }.getOrDefault(false)
        }
        if (!isSerializer) return null
        val read = owner.getMethodsByName("readFromJson").singleOrNull() ?: return null
        val fluids = read.findAll(VariableDeclarator::class.java).singleOrNull {
            it.nameAsString == "fluidResults" && it.typeAsString == "NonNullList<FluidStack>" &&
                it.initializer.map { init -> init.toString() == "NonNullList.create()" }.orElse(false)
        } ?: return null
        val deserialize = read.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "deserializeFluidStack" && it.arguments.size == 1 &&
                runCatching { it.resolve().declaringType().qualifiedName != "net.neoforged.neoforge.fluids.FluidStack" }.getOrDefault(true)
        } ?: return null
        val jsonArg = deserialize.getArgument(0).clone()
        val outputs = read.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "withFluidOutputs" && (it.arguments.singleOrNull() as? NameExpr)?.nameAsString == "fluidResults"
        } ?: return null
        return {
            fluids.setType("java.util.List<$typeFqn>").setInitializer("new java.util.ArrayList<>()")
            check(deserialize.replace(StaticJavaParser.parseExpression<MethodCallExpr>("$typeFqn.parse($jsonArg)")))
            outputs.setArgument(0, StaticJavaParser.parseExpression("$typeFqn.outputs(fluidResults)"))
        }
    }

    fun generated(project: Path = this.project): Map<Path, String> {
        if (!used) return emptyMap()
        val modId = Neo2612Datagen().modId(project)
        val pkg = recipePackage(project)
        val snbt = "com.modporter.generated.$modId.v2612.nbt.LegacyRecipeSnbt"
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyRecipeFluid.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)
            .replace("@SNBT@", snbt)
        return mapOf(project.resolve("src/main/java/${recipeFluidType(project).replace('.', '/')}.java") to source)
    }

    private fun recipePackage(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.recipes"
    private fun recipeFluidType(project: Path) = "${recipePackage(project)}.LegacyRecipeFluid"
}
