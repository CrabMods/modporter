package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Restore the native data-generator owner for a closed set of local providers. */
internal object Forge1192DataProviders : Pass {
    override val name = "Forge 1.19.2 native data providers"
    override val order = 33
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val recipes = "net.minecraft.data.recipes.RecipeProvider"
    private const val models = "net.minecraftforge.client.model.generators.ItemModelProvider"
    private const val category = "net.minecraft.data.recipes.RecipeCategory"
    private const val builder = "net.minecraft.data.recipes.ShapedRecipeBuilder"
    private const val serializer = "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer"
    private const val nativeSerializer = "net.minecraft.world.item.crafting.SimpleRecipeSerializer"

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val java = projectDir.resolve("src/main/java")
        if (!Files.isDirectory(java)) return PassResult(name, emptyList())
        val files = Files.walk(java).use { p ->
            p.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(".java") }
                .sorted().toList()
        }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val pending = linkedMapOf<Path,String>()
        val providers = linkedSetOf<Pair<String, String>>()
        val launchers = linkedSetOf<Pair<String, String>>()
        fun reject(path: Path, why: String) =
            PassResult(name, emptyList(), errors = listOf("Unproved native datagen source ($why): $path"))
        val sources = files.associateWith { it.readText() }
        for ((file, before) in sources) {
            if (!before.contains("import $pack;")) continue
            val parsed = parser.parse(before)
            if (!parsed.isSuccessful || parsed.result.isEmpty) return reject(file, "Java parse")
            val unit = parsed.result.get()
            val packageName = unit.packageDeclaration.orElse(null)?.nameAsString ?: return reject(file, "source package")
            fun imports(owner: String) = unit.imports.count { !it.isStatic && !it.isAsterisk && it.nameAsString == owner }
            if (imports(pack) != 1) return reject(file, "PackOutput owner")
            val type = unit.types.singleOrNull()?.takeIf { it.isClassOrInterfaceDeclaration }?.asClassOrInterfaceDeclaration()
                ?: return reject(file, "one local class")
            val providerOwner = listOf(recipes, models).filter {
                imports(it) == 1 && type.extendedTypes.singleOrNull()?.nameAsString == it.substringAfterLast('.')
            }.singleOrNull()
            var after = before
            fun one(a: String, b: String): Boolean {
                if (after.indexOf(a) < 0 || after.indexOf(a) != after.lastIndexOf(a)) return false
                after = after.replace(a,b)
                return true
            }
            if (providerOwner != null) {
                if (imports(generator) != 0) return reject(file, "unambiguous DataGenerator owner")
                val ctor = type.constructors.singleOrNull() ?: return reject(file,"one constructor")
                val arg = ctor.parameters.firstOrNull()?.takeIf { it.type.asString() == "PackOutput" }?.nameAsString
                    ?: return reject(file, "PackOutput constructor argument")
                val sr = ctor.body.statements.singleOrNull()?.takeIf { it.isExplicitConstructorInvocationStmt }
                    ?.asExplicitConstructorInvocationStmt() ?: return reject(file,"single native super call")
                if (sr.isThis || sr.arguments.firstOrNull()?.toString() != arg ||
                    type.findAll(NameExpr::class.java).count { it.nameAsString == arg } != 1)
                    return reject(file,"PackOutput solely forwarded")
                if (!one("import $pack;","import $generator;") || !one("PackOutput $arg","DataGenerator $arg"))
                    return reject(file, "exact owner and constructor edits")
                if (providerOwner == recipes) {
                    if (imports(category) != 1 || imports(builder) != 1 || imports(serializer) != 1 ||
                        type.getMethodsByName("buildRecipes").singleOrNull()?.let { it.parameters.size == 1 && it.annotations.any { n -> n.nameAsString == "Override" } } != true)
                        return reject(file, "native recipe generator ownership")
                    val qualified = type.findAll(MethodCallExpr::class.java).filter {
                        it.nameAsString == "shaped" && it.scope.orElse(null)?.toString() == "ShapedRecipeBuilder"
                    }
                    if (qualified.isEmpty() || qualified.any { it.arguments.size != 2 ||
                        it.arguments[0].toString() !in setOf("RecipeCategory.TOOLS", "RecipeCategory.MISC") ||
                        !it.arguments[1].isNameExpr } ||
                        Regex("""\bRecipeCategory\.""").findAll(before).count() != qualified.size)
                        return reject(file, "closed native shaped factory uses")
                    if (!one("import $category;\n","") || !one("import $serializer;","import $nativeSerializer;") ||
                        !one("SimpleCraftingRecipeSerializer<?>","SimpleRecipeSerializer<?>") ||
                        !one("void buildRecipes(","void buildCraftingRecipes("))
                        return reject(file, "exact callback and serializer uses")
                    for (call in qualified)
                        if (!one("shaped(${call.arguments[0]}, ${call.arguments[1]})","shaped(${call.arguments[1]})"))
                            return reject(file,"one exact shaped call")
                }
                if (Regex("""\bPackOutput\b""").containsMatchIn(after)) return reject(file,"remaining PackOutput")
                if (!providers.add(packageName to type.nameAsString)) return reject(file, "duplicate local provider")
            } else {
                if (imports(generator) != 1 || imports("net.minecraftforge.data.event.GatherDataEvent") != 1)
                    return reject(file,"native gather event owners")
                val methods = type.methods.filter { it.parameters.singleOrNull()?.type?.asString() == "GatherDataEvent" }
                val method = methods.singleOrNull() ?: return reject(file,"one GatherDataEvent callback")
                val declarations = method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                val output = declarations.singleOrNull { it.type.asString() == "PackOutput" }
                    ?: return reject(file,"one PackOutput local")
                val getter = output.initializer.orElse(null)?.takeIf { it.isMethodCallExpr }?.asMethodCallExpr()
                    ?: return reject(file,"getPackOutput initializer")
                val gen = getter.scope.orElse(null)?.takeIf { it.isNameExpr }?.asNameExpr()?.nameAsString
                    ?: return reject(file,"local DataGenerator receiver")
                if (getter.nameAsString != "getPackOutput" || getter.arguments.isNotEmpty() ||
                    declarations.count { it.nameAsString == gen && it.type.asString() == "DataGenerator" } != 1)
                    return reject(file,"one getPackOutput on native local")
                val calls = method.findAll(ObjectCreationExpr::class.java).filter {
                    it.arguments.firstOrNull()?.toString() == output.nameAsString
                }
                if (calls.isEmpty() || calls.size != method.findAll(NameExpr::class.java).count { it.nameAsString == output.nameAsString } ||
                    calls.any { call ->
                        val parent = call.parentNode.orElse(null) as? MethodCallExpr
                        parent?.nameAsString != "addProvider" || parent.scope.orElse(null)?.toString() != gen ||
                            parent.arguments.size != 2 || parent.arguments[0].toString() != "true" ||
                            parent.arguments[1] !== call || call.type.scope.isPresent
                    }) return reject(file,"all PackOutput uses are local provider constructions")
                if (!one("import $pack;\n","") ||
                    !one("        PackOutput ${output.nameAsString} = $gen.getPackOutput();\n",""))
                    return reject(file,"exact local declaration")
                for (call in calls) if (!one("new ${call.type.nameAsString}(${output.nameAsString}",
                        "new ${call.type.nameAsString}($gen")) return reject(file,"exact provider construction")
                calls.forEach { launchers.add(packageName to it.type.nameAsString) }
            }
            pending[file] = after
        }
        if (pending.isNotEmpty()) {
            if (launchers.isEmpty() || launchers != providers) return reject(java,"same-package closed provider graph")
        }
        val edits = pending.map { (file,_) ->
            Change(file,1,"Restore reviewed native Forge data-generator contracts",
                "PackOutput","DataGenerator",Confidence.HIGH,"forge1192-datagen-provider")
        }
        if (write) pending.forEach { (file, source) -> file.writeText(source) }
        return PassResult(name, edits)
    }
}
