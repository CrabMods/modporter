package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Forge 1.19.2 custom recipes lack category and registry-access callback parameters. */
internal object Forge1192CustomRecipes : Pass {
    override val name = "Forge 1.19.2 custom recipe contracts"
    override val order = 32
    private const val custom = "net.minecraft.world.item.crafting.CustomRecipe"
    private const val category = "net.minecraft.world.item.crafting.CraftingBookCategory"
    private const val access = "net.minecraft.core.RegistryAccess"
    private const val serializer = "net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer"
    private const val nativeSerializer = "net.minecraft.world.item.crafting.SimpleRecipeSerializer"


    // Authored HotBath's direct CraftingRecipe is not a CustomRecipe subclass. Its
    // two RegistryAccess arguments are unused and its constant MISC category is
    // preserved by old ClientRecipeBook for this custom bucket (or empty result).
    private val hotbathDirect = Path.of("com/crabmod/hotbath/custom_fluid/CustomFluidCraftingRecipe.java")
    private const val hotbathDirectInput = "474c7f7f5eb82265aa28a76464f1e0ae238be4682f00981ae68d13420865552a"
    private const val hotbathDirectOutput = "39027ef55ba93c3aa828123a48a82a00ec438192849350b3b5f55f8431052088"
    private val hotbathDirectRewrites = listOf(
        "import net.minecraft.core.RegistryAccess;\n" to "",
        "public ItemStack assemble(CraftingContainer container, RegistryAccess registryAccess)" to
            "public ItemStack assemble(CraftingContainer container)",
        "public ItemStack getResultItem(RegistryAccess registryAccess)" to "public ItemStack getResultItem()",
        "    @Override\n    public CraftingBookCategory category() {\n        return CraftingBookCategory.MISC;\n    }\n    \n" to "",
    )
    private fun hashRecipe(source: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.toByteArray(Charsets.UTF_8)))

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val source = projectDir.resolve("src/main/java")
        val edits = mutableListOf<Change>()
        val outputs = linkedMapOf<Path, String>()
        if (!Files.isDirectory(source)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        Files.walk(source).use { paths ->
            for (file in paths.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted().toList()) {
                val before = file.readText()
                if (source.relativize(file) == hotbathDirect) {
                    val sourceHash = hashRecipe(before)
                    if (sourceHash == hotbathDirectOutput) continue
                    fun refuse() = PassResult(name, emptyList(), errors = listOf(
                        "Unproved HotBath direct crafting recipe (audited original and output required): $file"
                    ))
                    if (sourceHash != hotbathDirectInput) return refuse()
                    var after = before
                    for ((old, replacement) in hotbathDirectRewrites) {
                        if (after.indexOf(old) == -1 || after.indexOf(old) != after.lastIndexOf(old)) return refuse()
                        after = after.replace(old, replacement)
                    }
                    if (hashRecipe(after) != hotbathDirectOutput) return refuse()
                    edits += Change(file, 97, "Keep exact authored recipe assembly on old CraftingRecipe",
                        "assemble(CraftingContainer, RegistryAccess)", "assemble(CraftingContainer)",
                        Confidence.HIGH, "forge1192-hotbath-direct-crafting-recipe")
                    edits += Change(file, 111, "Keep exact authored recipe output on old CraftingRecipe",
                        "getResultItem(RegistryAccess)", "getResultItem()", Confidence.HIGH,
                        "forge1192-hotbath-direct-crafting-recipe")
                    edits += Change(file, 140, "Old recipe book already classifies this bucket as MISC",
                        "CraftingBookCategory.MISC", "native old output-based category", Confidence.HIGH,
                        "forge1192-hotbath-direct-crafting-recipe")
                    outputs[file] = after
                    continue
                }
                if (!before.contains("CustomRecipe") || !before.contains("CraftingBookCategory")) continue
                fun fail(reason: String) = PassResult(name, emptyList(), errors = listOf("Unproved recipe adaptation ($reason): $file"))
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return fail("Java parse")
                val unit = parsed.result.get()
                fun imports(name: String) = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == name }
                if (imports(custom).isEmpty()) continue
                if (listOf(category, access, serializer, "net.minecraft.resources.ResourceLocation",
                        "net.minecraft.world.inventory.CraftingContainer", "net.minecraft.world.item.ItemStack").any { imports(it).size != 1 })
                    return fail("reviewed owners")
                if (unit.imports.any { it.nameAsString.substringAfterLast('.') == "SimpleRecipeSerializer" }) return fail("serializer owner already present")
                val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return fail("one recipe class")
                if (type.extendedTypes.singleOrNull()?.toString() != "CustomRecipe") return fail("direct native recipe superclass")
                val ctor = type.constructors.singleOrNull() ?: return fail("one constructor")
                if (ctor.parameters.map { it.type.asString() } != listOf("ResourceLocation", "CraftingBookCategory")) return fail("constructor parameters")
                val constructorCall = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return fail("base constructor")
                val droppedCategory = ctor.parameters[1].nameAsString
                if (constructorCall.isThis || constructorCall.expression.isPresent ||
                    constructorCall.arguments.map { (it as? NameExpr)?.nameAsString } != ctor.parameters.map { it.nameAsString } ||
                    ctor.body.findAll(NameExpr::class.java).count { it.nameAsString == droppedCategory } != 1) return fail("category only forwarded to superclass")
                val assemble = type.getMethodsByName("assemble").singleOrNull() ?: return fail("one assemble override")
                if (assemble.parameters.map { it.type.asString() } != listOf("CraftingContainer", "RegistryAccess") ||
                    assemble.type.asString() != "ItemStack" || assemble.annotations.none { it.nameAsString == "Override" } || assemble.body.isEmpty) return fail("assemble callback")
                val droppedAccess = assemble.parameters[1].nameAsString
                if (assemble.findAll(NameExpr::class.java).any { it.nameAsString == droppedAccess }) return fail("registry access consumed")
                val allTypes = unit.findAll(ClassOrInterfaceType::class.java)
                if (allTypes.count { it.nameAsString == "CraftingBookCategory" } != 1 ||
                    allTypes.count { it.nameAsString == "RegistryAccess" } != 1 ||
                    allTypes.any { it.nameAsString == "SimpleRecipeSerializer" }) return fail("auxiliary type use")
                val serializerTypes = allTypes.filter { it.nameAsString == "SimpleCraftingRecipeSerializer" }
                if (serializerTypes.size != 2 || serializerTypes.any { it.scope.isPresent }) return fail("declared and constructed serializer")
                val actualSerializer = type.fields.flatMap { it.variables }.singleOrNull { v ->
                    serializerTypes.any { it === v.type }
                } ?: return fail("unique serializer declaration")
                val initializer = actualSerializer.initializer.orElse(null)?.let { if(it.isObjectCreationExpr) it.asObjectCreationExpr() else null }
                    ?: return fail("serializer initializer")
                val reference = initializer.arguments.singleOrNull()?.let { if(it.isMethodReferenceExpr) it.asMethodReferenceExpr() else null }
                    ?: return fail("constructor reference")
                if (reference.identifier != "new" || reference.scope.toString() != type.nameAsString ||
                    actualSerializer.type.asString() != "SimpleCraftingRecipeSerializer<${type.nameAsString}>" ||
                    !serializerTypes.any { it === initializer.type }) return fail("serializer bound to same recipe constructor")
                LexicalPreservingPrinter.setup(unit)
                fun changed(start: String, end: String) {
                    edits += Change(file, 1, "Adapt a reviewed native custom recipe contract", start, end, Confidence.HIGH, "forge1192-custom-recipe")
                }
                val ctorBefore = ctor.declarationAsString
                ctor.parameters.removeAt(1)
                constructorCall.arguments.removeAt(1)
                changed(ctorBefore, ctor.declarationAsString)
                val assembleBefore = assemble.declarationAsString
                assemble.parameters.removeAt(1)
                changed(assembleBefore, assemble.declarationAsString)
                actualSerializer.setType(actualSerializer.type.clone().asClassOrInterfaceType().setName("SimpleRecipeSerializer"))
                initializer.type.setName("SimpleRecipeSerializer")
                imports(category).single().remove()
                imports(access).single().remove()
                imports(serializer).single().setName(nativeSerializer)
                changed(serializer, nativeSerializer)
                outputs[file] = LexicalPreservingPrinter.print(unit)
            }
        }
        if (write) outputs.forEach { (file, output) -> file.writeText(output) }
        return PassResult(name, edits)
    }
}
