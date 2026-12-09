// SPDX-License-Identifier: Apache-2.0
package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.platforms.SourceMask
import java.nio.file.Path
import kotlin.io.path.*

/**
 * Closed source calls from plain plants and native BushBlock subclasses.
 * Forge 47.2.0's Block patch checks mayPlaceOn for a BushBlock, then DIRT or FARMLAND
 * for PlantType.PLAINS. NeoForge 21.1.230 moves the soil override to TriState.
 */
internal object LegacyNativePlantSoil {
    private const val BLOCK = "net.minecraft.world.level.block.Block"
    private const val BUSH = "net.minecraft.world.level.block.BushBlock"
    private const val STATE = "net.minecraft.world.level.block.state.BlockState"
    private const val POS = "net.minecraft.core.BlockPos"
    private const val GETTER = "net.minecraft.world.level.BlockGetter"
    private const val READER = "net.minecraft.world.level.LevelReader"
    private const val DIRECTION = "net.minecraft.core.Direction"
    private val oldInterfaces = setOf("net.minecraftforge.common.IPlantable", "net.neoforged.neoforge.common.IPlantable")
    private val oldKinds = setOf("net.minecraftforge.common.PlantType", "net.neoforged.neoforge.common.PlantType")
    private val plantToken = Regex("""(?<![\w$])IPlantable(?![\w$])""")
    private val plantKindToken = Regex("""(?<![\w$])PlantType(?![\w$])""")
    private val getPlantKind = Regex("""(?<![\w$])getPlantType\s*\(""")
    private data class Input(val file: Path, val before: String, val masked: String, val ast: CompilationUnit)
    private data class Plant(
        val input: Input, val owner: ClassOrInterfaceDeclaration, val contract: ClassOrInterfaceType?,
        val plantState: MethodDeclaration?, val plantKind: MethodDeclaration?, val calls: List<MethodCallExpr>
    )

    fun migrate(project: Path, dryRun: Boolean): List<Change> {
        val source = project.resolve("src/main/java")
        if (!source.isDirectory()) return emptyList()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val files = StructuralRefactorPass().walkJavaSourceRoots(source).use { stream ->
            stream.filter { it.extension == "java" }.sorted().toList()
        }
        val maskedSources = mutableMapOf<Path, String>()
        val inputs = files.mapNotNull { file ->
            val before = file.readText()
            // Only classes declaring or calling this contract participate. Keep a masked view of the
            // other sources that can inherit or directly reference the removed legacy members.
            if (!before.contains("IPlantable") && !before.contains("canSustainPlant") &&
                !before.contains("extends") && !before.contains("getPlantType")) return@mapNotNull null
            val masked = SourceMask.mask(before)
            maskedSources[file] = masked
            if (!plantToken.containsMatchIn(masked) && !masked.contains("canSustainPlant")) return@mapNotNull null
            val ast = parser.parse(before).result.orElse(null) ?: return emptyList()
            Input(file, before, masked, ast)
        }
        val plants = inputs.flatMap { input ->
            input.ast.findAll(ClassOrInterfaceDeclaration::class.java)
                .filter { it.isTopLevelType && !it.isInterface }
                .mapNotNull { candidate(input, it) }
        }
        if (plants.isEmpty()) return emptyList()
        // An unhandled class, cast, call site or implementation stays with the existing guarded route.
        val plain = plants.filter { it.contract != null }
        for (input in inputs) {
            val local = plain.filter { it.input === input }
            val imports = input.ast.imports
            if (plantToken.findAll(input.masked).count() != local.size + imports.count { it.nameAsString in oldInterfaces } ||
                plantKindToken.findAll(input.masked).count() != 2 * local.size + imports.count { it.nameAsString in oldKinds }) return emptyList()
        }
        if (maskedSources.values.sumOf { getPlantKind.findAll(it).count() } != plain.size) return emptyList()
        for (plant in plain) {
            val child = Regex("""\bextends\s+(?:[\w$]+\.)*${Regex.escape(plant.owner.nameAsString)}\b""")
            if (maskedSources.values.any { child.containsMatchIn(it) }) return emptyList()
        }
        val planned = mutableListOf<Pair<Path, String>>()
        val changes = mutableListOf<Change>()
        for ((input, bound) in plants.groupBy { it.input }) {
            LexicalPreservingPrinter.setup(input.ast)
            for (plant in bound) apply(plant)
            if (bound.any { it.contract != null }) input.ast.imports.removeIf { it.nameAsString in oldInterfaces || it.nameAsString in oldKinds }
            val after = LexicalPreservingPrinter.print(input.ast)
            val reparsed = parser.parse(after)
            check(reparsed.isSuccessful && reparsed.result.orElseThrow() == input.ast) {
                "Legacy plant soil helper did not round-trip in ${input.file}: ${reparsed.problems}"
            }
            planned += input.file to after
            changes += Change(input.file, 1, "Preserve the native legacy plant soil fallback in the target tri-state hook",
                input.before, after, Confidence.HIGH, "legacy-native-plant-soil")
        }
        if (!dryRun) planned.forEach { (file, after) -> file.writeText(after) }
        return changes
    }

    private fun candidate(input: Input, owner: ClassOrInterfaceDeclaration): Plant? {
        val parent = owner.extendedTypes.singleOrNull() ?: return null
        val bush = isType(input, parent.asString(), BUSH)
        if (!bush && !isType(input, parent.asString(), BLOCK)) return null
        val contract = owner.implementedTypes.singleOrNull { type -> oldInterfaces.any { isType(input, type.asString(), it) } }
        val getPlant = owner.getMethodsByName("getPlant").singleOrNull()
        val getKind = owner.getMethodsByName("getPlantType").singleOrNull()
        if (bush) {
            if (contract != null || getPlant != null || getKind != null) return null
        } else {
            if (contract == null || getPlant == null || getKind == null) return null
            if (listOf(getPlant, getKind).any { it.isStatic || !hasParams(input, it, GETTER, POS) }) return null
            val state = onlyReturn(getPlant) as? MethodCallExpr ?: return null
            val kind = onlyReturn(getKind) as? FieldAccessExpr ?: return null
            if (state.nameAsString != "defaultBlockState" || state.arguments.isNotEmpty() ||
                state.scope.orElse(null)?.let { it !is ThisExpr || it.typeName.isPresent } == true ||
                !isType(input, getPlant.typeAsString, STATE) || kind.nameAsString != "PLAINS" ||
                oldKinds.none { isType(input, kind.scope.toString(), it) && isType(input, getKind.typeAsString, it) }) return null
        }
        val survives = owner.getMethodsByName("canSurvive").singleOrNull { hasParams(input, it, STATE, READER, POS) } ?: return null
        val calls = owner.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "canSustainPlant" }
        if (calls.isEmpty() || calls.any { !boundSustainCall(input, survives, it) }) return null
        return Plant(input, owner, contract, getPlant, getKind, calls)
    }

    private fun boundSustainCall(input: Input, survives: MethodDeclaration, call: MethodCallExpr): Boolean {
        if (call.findAncestor(MethodDeclaration::class.java).orElse(null) !== survives || call.arguments.size != 4 ||
            call.getArgument(0).toString() != survives.getParameter(1).nameAsString ||
            call.getArgument(3).let { it !is ThisExpr || it.typeName.isPresent }) return false
        val face = call.getArgument(2) as? FieldAccessExpr ?: return false
        if (face.nameAsString != "UP" || !isType(input, face.scope.toString(), DIRECTION)) return false
        val soil = call.scope.orElse(null)
        return when (soil) {
            is NameExpr -> survives.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == soil.nameAsString }
                ?.let { isType(input, it.typeAsString, STATE) } == true
            is MethodCallExpr -> soil.nameAsString == "getBlockState" && soil.arguments.size == 1 &&
                soil.scope.orElse(null)?.toString() == survives.getParameter(1).nameAsString
            else -> false
        }
    }

    private fun apply(plant: Plant) {
        val owner = plant.owner
        val name = generateSequence("modporterSustainsPlant") { it + "_" }
            .first { owner.getMethodsByName(it).isEmpty() }
        val currentPlant = if (plant.contract != null) "getPlant(level, pos.relative(facing))"
            else "placedPlant.getBlock() == this ? placedPlant : defaultBlockState()"
        val readPlaced = if (plant.contract == null) "var placedPlant = level.getBlockState(pos.relative(facing));" else ""
        val bushFallback = if (plant.contract == null) "mayPlaceOn(soil, level, pos) || " else ""
        owner.addMember(StaticJavaParser.parseMethodDeclaration("""
            private boolean $name($STATE soil, $GETTER level, $POS pos, $DIRECTION facing) {
                $readPlaced
                var decision = soil.canSustainPlant(level, pos, facing, $currentPlant);
                if (!decision.isDefault()) return decision.isTrue();
                return ${bushFallback}soil.is(net.minecraft.tags.BlockTags.DIRT) ||
                    soil.is(net.minecraft.world.level.block.Blocks.FARMLAND);
            }
        """.trimIndent()))
        for (call in plant.calls) {
            val replacement = MethodCallExpr(name).addArgument(call.scope.orElseThrow().clone())
            call.arguments.take(3).forEach { replacement.addArgument(it.clone()) }
            check(call.replace(replacement)) { "Could not retain the proven plant-soil call in ${plant.input.file}" }
        }
        plant.contract?.remove()
        plant.plantKind?.remove()
        plant.plantState?.annotations?.removeIf { it.nameAsString in setOf("Override", "java.lang.Override") }
    }

    private fun hasParams(input: Input, method: MethodDeclaration, vararg expected: String): Boolean =
        method.parameters.size == expected.size &&
            expected.indices.all { i -> isType(input, method.getParameter(i).typeAsString, expected[i]) }

    private fun onlyReturn(method: MethodDeclaration) =
        (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)

    private fun isType(input: Input, name: String, qualified: String): Boolean =
        name == qualified || name == qualified.substringAfterLast('.') &&
            input.ast.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == qualified } &&
            input.ast.findAll(ClassOrInterfaceDeclaration::class.java).none { it.nameAsString == name }
}
