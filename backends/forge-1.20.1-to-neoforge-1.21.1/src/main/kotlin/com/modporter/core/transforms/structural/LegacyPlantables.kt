package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.modporter.core.pipeline.Change
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * Rejects unhandled block-oriented IPlantable contracts after the local survival rule.
 *
 * NeoForge's SpecialPlantable is an item placement transaction. It cannot stand in for arbitrary
 * IPlantable#getPlant results, and an ItemStack parameter is not proof that the stack represents
 * the block being queried. The target BlockState sustain hook also cannot reproduce custom legacy
 * IPlantable implementations without their complete source and call graph. Leaving these sources
 * unchanged is safer than silently narrowing them to vanilla BushBlock behavior.
 */
internal object LegacyPlantables {
    private val legacyTypes = setOf(
        "net.minecraftforge.common.IPlantable",
        "net.neoforged.neoforge.common.IPlantable"
    )

    private data class SourceUnit(
        val file: Path,
        val code: String,
        val unit: CompilationUnit
    )

    /**
     * A direct Block declaring a constant PLAINS/default-state pair, or a direct BushBlock
     * inheriting Forge's default pair. Match only the plant's own upward survival check.
     * Mirror LegacyPlantables.defaultCanSustainPlant when the target soil has no opinion.
     */
    fun simpleSurvival(source: String): String? {
        if ("canSustainPlant" !in source || "canSurvive" !in source ||
            ("IPlantable" !in source && "BushBlock" !in source) || "modporterSupportsPlant" in source) return null
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val parsed = parser.parse(source)
        if (!parsed.isSuccessful) return null
        val unit = parsed.result.orElseThrow()
        val owner = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
        val base = owner.extendedTypes.singleOrNull()?.asString() ?: return null
        val bush = base == "BushBlock"
        if (!bush && base != "Block") return null
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk }.map { it.nameAsString }.toSet()
        if (!imports.containsAll(listOf("net.minecraft.world.level.block.$base", "net.minecraft.core.BlockPos",
                "net.minecraft.core.Direction", "net.minecraft.world.level.block.state.BlockState",
                "net.minecraft.world.level.LevelReader", "net.minecraft.world.level.BlockGetter"))) return null
        if (owner.findAll(TypeDeclaration::class.java).size != 1 || owner.getMethodsByName("canSustainPlant").isNotEmpty()) return null
        val method = owner.getMethodsByName("canSurvive").singleOrNull() ?: return null
        if (method.isStatic || method.type.asString() != "boolean" ||
            method.parameters.map { it.type.asString() } != listOf("BlockState", "LevelReader", "BlockPos")) return null
        val body = method.body.orElse(null) ?: return null
        val level = method.getParameter(1).nameAsString
        val pos = method.getParameter(2).nameAsString
        val calls = owner.findAll(MethodCallExpr::class.java)
        if (calls.any { it.nameAsString in setOf("getPlant", "getPlantType") }) return null
        val call = calls.singleOrNull { it.nameAsString == "canSustainPlant" } ?: return null
        if (!body.isAncestorOf(call) || call.arguments.size != 4 || call.getArgument(0).toString() != level ||
            call.getArgument(2).toString() != "Direction.UP" || call.getArgument(3).toString() != "this") return null
        val scope = call.scope.orElse(null) ?: return null
        val soilPos = call.getArgument(1)
        val statement = call.parentNode.orElse(null)
        if (bush) {
            if (owner.implementedTypes.isNotEmpty() || owner.getMethodsByName("getPlant").isNotEmpty() ||
                owner.getMethodsByName("getPlantType").isNotEmpty() || statement !is ReturnStmt ||
                soilPos !is NameExpr || scope.toString() != "$level.getBlockState($soilPos)") return null
            val local = body.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == soilPos.nameAsString } ?: return null
            if (local.type.asString() != "BlockPos" || local.initializer.orElse(null)?.toString() != "$pos.below()") return null
        } else {
            val contract = owner.implementedTypes.singleOrNull() ?: return null
            if (contract.asString() !in legacyTypes && !(contract.asString() == "IPlantable" && imports.any { it in legacyTypes })) return null
            if (statement !is IfStmt || statement.condition !== call || scope !is NameExpr ||
                soilPos.toString() != "$pos.below()") return null
            val local = body.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == scope.nameAsString } ?: return null
            if (local.type.asString() != "BlockState" || local.initializer.orElse(null)?.toString() != "$level.getBlockState($soilPos)") return null
            val kind = owner.getMethodsByName("getPlantType").singleOrNull() ?: return null
            val plant = owner.getMethodsByName("getPlant").singleOrNull() ?: return null
            if (listOf(kind, plant).any { it.isStatic || !it.isPublic || !it.isAnnotationPresent("Override") ||
                    it.parameters.map { p -> p.type.asString() } != listOf("BlockGetter", "BlockPos") }) return null
            if (kind.type.asString() != "PlantType" || plant.type.asString() != "BlockState" ||
                kind.body.orElse(null)?.statements?.singleOrNull()?.toString() != "return PlantType.PLAINS;" ||
                plant.body.orElse(null)?.statements?.singleOrNull()?.toString() != "return defaultBlockState();") return null
            contract.remove()
            kind.remove()
            plant.annotations.removeIf { it.nameAsString == "Override" }
            unit.imports.removeIf { it.nameAsString in legacyTypes ||
                it.nameAsString in setOf("net.minecraftforge.common.PlantType", "net.neoforged.neoforge.common.PlantType") }
        }
        val plant = if (bush) """
            BlockState current = level.getBlockState(ground.above());
            BlockState plant = current.getBlock() == this ? current : defaultBlockState();
        """ else "BlockState plant = getPlant(level, ground.above());"
        val bushRule = if (bush) "if (mayPlaceOn(soil, level, ground)) return true;" else ""
        val helper = parser.parseBodyDeclaration<com.github.javaparser.ast.body.BodyDeclaration<*>>("""
            private boolean modporterSupportsPlant(BlockState soil, LevelReader level, BlockPos ground) {
                $plant
                var decision = soil.canSustainPlant(level, ground, Direction.UP, plant);
                if (!decision.isDefault()) return decision.isTrue();
                $bushRule
                return soil.is(net.minecraft.tags.BlockTags.DIRT) || soil.getBlock() == net.minecraft.world.level.block.Blocks.FARMLAND;
            }
        """).result.orElseThrow()
        call.replace(MethodCallExpr("modporterSupportsPlant").addArgument(scope.clone())
            .addArgument(level).addArgument(soilPos.clone()))
        owner.addMember(helper)
        return unit.toString()
    }

    @Suppress("UNUSED_PARAMETER")
    fun migrate(pass: StructuralRefactorPass, project: Path, dryRun: Boolean): List<Change> {
        val root = project.resolve("src/main/java")
        if (!java.nio.file.Files.isDirectory(root)) return emptyList()
        val parser = JavaParser(
            ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
        )
        val units = pass.walkJavaSourceRoots(root).use { paths ->
            paths.filter { it.toString().endsWith(".java") }
                .toList().mapNotNull { file ->
                    val source = file.readText()
                    val code = pass.maskJavaCommentsAndLiterals(source)
                    if (!Regex("""(?<![\w$])IPlantable(?![\w$])""").containsMatchIn(code)) {
                        return@mapNotNull null
                    }
                    val unit = parser.parse(source).result.orElse(null)
                        ?: error("Cannot verify IPlantable ownership in $file; source left unchanged")
                    SourceUnit(file, code, unit)
                }
        }
        if (units.isEmpty()) return emptyList()

        val projectTypes = units.flatMap { source ->
            val packageName = source.unit.packageDeclaration.map { it.nameAsString }.orElse("")
            source.unit.types.map { type ->
                if (packageName.isBlank()) type.nameAsString else "$packageName.${type.nameAsString}"
            }
        }.toSet()
        val legacyFiles = units.filter { source ->
            resolvesToRemovedType(source, "IPlantable", legacyTypes, projectTypes)
        }.map { it.file }
        if (legacyFiles.isEmpty()) return emptyList()

        error(
            "Lossless IPlantable migration is unavailable for ${legacyFiles.joinToString()}: " +
                "SpecialPlantable is item-based and cannot preserve arbitrary getPlant, " +
                "canSustainPlant, or custom implementation behavior; source left unchanged"
        )
    }

    private fun resolvesToRemovedType(
        source: SourceUnit,
        simpleName: String,
        removedTypes: Set<String>,
        projectTypes: Set<String>
    ): Boolean {
        if (removedTypes.any { source.code.contains(it) }) return true
        val imports = source.unit.imports.filter { !it.isStatic }
        if (imports.any { !it.isAsterisk && it.nameAsString in removedTypes }) return true
        if (imports.any { it.isAsterisk && removedTypes.any { removed -> removed.substringBeforeLast('.') == it.nameAsString } }) {
            return true
        }
        if (imports.any { !it.isAsterisk && it.name.identifier == simpleName }) return false
        if (source.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString == simpleName }) return false
        val packageName = source.unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val samePackageType = if (packageName.isBlank()) simpleName else "$packageName.$simpleName"
        if (samePackageType in projectTypes) return false

        // Earlier text normalization may already have removed the now-invalid Forge import. An
        // unresolved legacy simple name is evidence to stop, never evidence for a guessed rewrite.
        return Regex("""(?<![\w$])${Regex.escape(simpleName)}(?![\w$])""").containsMatchIn(source.code)
    }
}
