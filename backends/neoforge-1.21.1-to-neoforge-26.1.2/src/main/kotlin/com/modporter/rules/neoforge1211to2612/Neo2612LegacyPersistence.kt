package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import java.nio.file.Path

/** Preserve legacy compound tag formats and native entity loads across source classes. */
internal class Neo2612LegacyPersistence(private val project: Path) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.nbt" }
    private val helper get() = "$pkg.LegacyPersistence"
    private var used = false

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()

        // Catnip NBTHelper AABB/Vec3i helpers -> LegacyPersistence.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString in CATNIP_NBT_METHODS &&
                call.scope.orElse(null)?.toString() in setOf("NBTHelper", CATNIP_NBT) &&
                call.arguments.size == 1) {
                used = true
                actions += { call.setScope(StaticJavaParser.parseExpression(helper)); Unit }
            }
        }

        // HashMapPalette(GameData.getBlockStateIDMap(), 16, resizeLambda) + palette.idFor(block.state()).
        planPalette(unit)?.let { actions += it }

        // BlockItem.setBlockEntityData(stack, modporterBlockEntityTypeOf(stack), data) -> LegacyPersistence.setBlockEntityData.
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "setBlockEntityData" &&
                call.scope.orElse(null)?.toString() == "net.minecraft.world.item.BlockItem" &&
                call.arguments.size == 3 &&
                call.getArgument(1).toString().startsWith("modporterBlockEntityTypeOf(")) {
                used = true
                actions += { call.setScope(StaticJavaParser.parseExpression(helper)); Unit }
            }
        }

        // EntityType.create(CompoundTag, LevelSubtype) -> LegacyPersistence.createEntity(tag, level).
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "create" &&
                call.scope.orElse(null)?.toString() in setOf("EntityType", "net.minecraft.world.entity.EntityType") &&
                call.arguments.size == 2 &&
                runCatching {
                    call.getArgument(0).calculateResolvedType().describe() == COMPOUND &&
                        isLevelType(call.getArgument(1))
                }.getOrDefault(false)
            ) {
                used = true
                actions += { call.setScope(StaticJavaParser.parseExpression(helper)).setName("createEntity"); Unit }
            }
        }

        // EntityType.by(tag) -> LegacyPersistence.entityType(tag), and e.onlyOpCanSetNbt() -> e.getType().onlyOpCanSetNbt().
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString == "by" &&
                call.scope.orElse(null)?.toString() == "EntityType" &&
                call.arguments.size == 1 &&
                runCatching { call.getArgument(0).calculateResolvedType().describe() == COMPOUND }.getOrDefault(false)) {
                used = true
                actions += { call.setScope(StaticJavaParser.parseExpression(helper)).setName("entityType"); Unit }
            }
            if (call.nameAsString == "onlyOpCanSetNbt" && call.arguments.isEmpty() && call.scope.isPresent &&
                runCatching { call.scope.get().calculateResolvedType().asReferenceType().qualifiedName == ENTITY }.getOrDefault(false)) {
                actions += { call.setScope(StaticJavaParser.parseExpression("${call.scope.get()}.getType()")); Unit }
            }
        }

        // WeightedEntry.Wrapper -> Weighted, Wrapper::data -> Weighted::value.
        val wrapperImport = unit.imports.singleOrNull { it.nameAsString == "net.minecraft.util.random.WeightedEntry.Wrapper" }
        if (wrapperImport != null) {
            val accessors = unit.findAll(MethodReferenceExpr::class.java).filter {
                it.identifier == "data" && it.scope.toString() == "Wrapper"
            }
            if (accessors.isNotEmpty()) {
                actions += {
                    wrapperImport.setName("net.minecraft.util.random.Weighted")
                    accessors.forEach { it.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType("Weighted"))).setIdentifier("value") }
                }
            }
        }

        return actions
    }

    fun generated(): Map<Path, String> = if (used) mapOf(
        project.resolve("src/main/java/${helper.replace('.', '/')}.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyPersistence.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    ) else emptyMap()

    private fun planPalette(unit: CompilationUnit): (() -> Unit)? {
        val owner = unit.primaryType.orElse(null) as? TypeDeclaration<*> ?: return null
        val writer = owner.getMethodsByName("writeBlocksCompound").singleOrNull() ?: return null
        val reader = owner.getMethodsByName("readBlocksCompound").singleOrNull() ?: return null
        val createWriter = writer.findAll(ObjectCreationExpr::class.java).singleOrNull { it.type.nameAsString == "HashMapPalette" } ?: return null
        val createReader = reader.findAll(ObjectCreationExpr::class.java).singleOrNull { it.type.nameAsString == "HashMapPalette" } ?: return null
        if (createWriter.arguments.size != 3 || createReader.arguments.size != 3) return null
        val resize = createWriter.getArgument(2).let { if (it.isLambdaExpr) it.asLambdaExpr() else return null }
        if (createWriter.getArgument(0).toString() != "GameData.getBlockStateIDMap()" ||
            createReader.getArgument(0).toString() != "GameData.getBlockStateIDMap()" ||
            createWriter.getArgument(2).toString() != createReader.getArgument(2).toString()) return null
        val id = writer.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "idFor" && it.scope.orElse(null)?.toString() == "palette" && it.arguments.size == 1
        } ?: return null
        return {
            for (creation in listOf(createWriter, createReader)) {
                creation.arguments.removeAt(2)
                creation.arguments.removeAt(0)
            }
            id.addArgument(resize)
        }
    }

    private fun isLevelType(expr: com.github.javaparser.ast.expr.Expression): Boolean {
        val resolved = runCatching { expr.calculateResolvedType().asReferenceType() }.getOrNull() ?: return false
        return resolved.qualifiedName == LEVEL ||
            runCatching { resolved.allAncestors.any { it.qualifiedName == LEVEL } }.getOrDefault(false)
    }

    private companion object {
        const val CATNIP_NBT = "net.createmod.catnip.nbt.NBTHelper"
        const val COMPOUND = "net.minecraft.nbt.CompoundTag"
        const val LEVEL = "net.minecraft.world.level.Level"
        const val ENTITY = "net.minecraft.world.entity.Entity"
        val CATNIP_NBT_METHODS = setOf("readAABB", "writeAABB", "readVec3i", "writeVec3i")
    }
}
