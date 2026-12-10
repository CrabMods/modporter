package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Migrate Flywheel baked/block/level model builders based on resolved argument types. */
internal class Neo2612FlywheelModels(private val project: Path, private val enabled: Boolean) {
    private val modelPkg by lazy {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) {
            "Flywheel model bridges require a mod_id or rootProject.name"
        }
        "com.modporter.generated.$owner.v2612.client.model"
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val actions = mutableListOf<() -> Unit>()

        // Two-arg BlockModelBuilder(BlockAndTintGetter, Iterable<BlockPos>) moved to LevelModelBuilder.
        val levelBuilders = unit.findAll(ObjectCreationExpr::class.java).filter { creation ->
            creation.type.nameAsString == "BlockModelBuilder" && creation.arguments.size == 2 &&
                runCatching { creation.type.resolve().asReferenceType().qualifiedName == TARGET }.getOrDefault(false) &&
                isBlockAndTintGetter(creation.getArgument(0))
        }
        if (levelBuilders.isNotEmpty()) {
            actions += {
                levelBuilders.forEach { build ->
                    val target = build.clone().setType(LEVEL_BUILDER)
                    check(build.replace(StaticJavaParser.parseExpression(target.toString())))
                }
                if (unit.findAll(ClassOrInterfaceType::class.java).none { it.nameAsString == "BlockModelBuilder" }) {
                    unit.imports.removeIf { it.nameAsString == TARGET }
                }
            }
        }

        // One-arg BakedModelBuilder(PartialModel | BakedModel) moved to BlockModelBuilder.
        val bakedImports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == SOURCE }
        val bakedBuilders = unit.findAll(ObjectCreationExpr::class.java).filter { creation ->
            creation.type.nameWithScope == "BakedModelBuilder" && creation.arguments.size == 1 &&
                runCatching { creation.type.resolve().asReferenceType().qualifiedName == SOURCE }.getOrDefault(false)
        }
        if (bakedBuilders.isNotEmpty()) {
            val wrappedBridgeInputs = mutableListOf<ObjectCreationExpr>()
            for (build in bakedBuilders) {
                val arg = build.arguments.single()
                val argType = runCatching { arg.calculateResolvedType() }.getOrNull()
                var fqn = argType?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                val ancestors = argType?.takeIf { it.isReferenceType }?.asReferenceType()?.typeDeclaration?.orElse(null)
                    ?.let { decl -> runCatching { decl.allAncestors.map { it.qualifiedName } }.getOrDefault(emptyList()) }
                    .orEmpty()
                if (fqn == null && arg is com.github.javaparser.ast.expr.MethodCallExpr && arg.nameAsString == "get" && arg.arguments.isEmpty()) {
                    val memberName = (arg.scope.orElse(null) as? com.github.javaparser.ast.expr.FieldAccessExpr)?.nameAsString
                    if (memberName != null) {
                        val memberType = unit.findAll(com.github.javaparser.ast.body.Parameter::class.java)
                            .filter { it.nameAsString == memberName && it.findAncestor(com.github.javaparser.ast.body.RecordDeclaration::class.java).isPresent }
                            .plus(unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).filter {
                                it.nameAsString == memberName && it.findAncestor(com.github.javaparser.ast.body.FieldDeclaration::class.java).isPresent
                            })
                            .mapNotNull { member ->
                                val t = when (member) {
                                    is com.github.javaparser.ast.body.Parameter -> member.type
                                    is com.github.javaparser.ast.body.VariableDeclarator -> member.type
                                    else -> return@mapNotNull null
                                }
                                runCatching { t.resolve() }.getOrNull()?.takeIf { it.isReferenceType }?.asReferenceType()?.qualifiedName
                            }
                            .distinct()
                            .singleOrNull()
                        if (memberType == PARTIAL_MODEL || memberType == BAKED_MODEL) {
                            fqn = memberType
                        }
                    }
                }
                when {
                    fqn == PARTIAL_MODEL || PARTIAL_MODEL in ancestors -> Unit
                    fqn == BAKED_MODEL || BAKED_MODEL in ancestors -> wrappedBridgeInputs += build
                    else -> throw IllegalArgumentException("Unsupported Flywheel BakedModelBuilder argument type ($fqn): $build")
                }
            }
            actions += {
                bakedImports.forEach { it.setName(TARGET) }
                bakedBuilders.forEach { build ->
                    build.setType("BlockModelBuilder")
                    if (build in wrappedBridgeInputs) {
                        val input = build.arguments.single()
                        val bridge = ObjectCreationExpr(
                            null,
                            StaticJavaParser.parseClassOrInterfaceType("$modelPkg.LegacyBlockModelBridge"),
                            NodeList(input.clone(), StaticJavaParser.parseExpression("net.minecraft.world.level.block.Blocks.AIR.defaultBlockState()"))
                        )
                        build.setArgument(0, bridge)
                    }
                }
            }
        }
        return actions
    }

    private fun isBlockAndTintGetter(expr: com.github.javaparser.ast.expr.Expression): Boolean {
        val resolved = runCatching { expr.calculateResolvedType() }.getOrNull() ?: return false
        if (!resolved.isReferenceType) return false
        val ref = resolved.asReferenceType()
        if (ref.qualifiedName == BLOCK_AND_TINT_GETTER) return true
        return runCatching {
            ref.typeDeclaration.orElse(null)?.allAncestors?.any { it.qualifiedName == BLOCK_AND_TINT_GETTER } == true
        }.getOrDefault(false)
    }

    companion object {
        const val SOURCE_API = "dev.engine-room.flywheel:flywheel-neoforge-api-1.21.1"
        const val TARGET_API = "dev.engine-room.flywheel:flywheel-neoforge:1.0.7-mc26.1-16:api"
        private const val SOURCE = "dev.engine_room.flywheel.lib.model.baked.BakedModelBuilder"
        private const val TARGET = "dev.engine_room.flywheel.lib.model.baked.BlockModelBuilder"
        private const val LEVEL_BUILDER = "dev.engine_room.flywheel.lib.model.baked.LevelModelBuilder"
        private const val PARTIAL_MODEL = "dev.engine_room.flywheel.lib.model.baked.PartialModel"
        private const val BAKED_MODEL = "net.minecraft.client.resources.model.BakedModel"
        private const val BLOCK_AND_TINT_GETTER = "net.minecraft.world.level.BlockAndTintGetter"
    }
}
