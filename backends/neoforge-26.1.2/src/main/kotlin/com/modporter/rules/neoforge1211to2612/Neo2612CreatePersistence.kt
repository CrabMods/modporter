package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.TypeExpr
import java.nio.file.Path

/** Preserve the compound formats and native entity loads of the audited Create sources. */
internal class Neo2612CreatePersistence(private val project: Path, private val enabled: Boolean) {
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.nbt" }
    private val helper get() = "$pkg.LegacyCreatePersistence"

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (!enabled) return emptyList()
        val owner = unit.primaryType.orElse(null) ?: return emptyList()
        val name = owner.fullyQualifiedName.orElse("")
        if (name in ITEM_DATA_WRITERS) return listOf(blockEntityData(owner))
        return when (name) {
            "$CREATE.contraptions.Contraption" -> listOf(bounds(owner), palette(owner))
            "$CREATE.schematics.SchematicItem" -> listOf(catnip(owner, "writeVec3i"))
            "$CREATE.schematics.client.SchematicHandler" -> listOf(catnip(owner, "readVec3i"))
            "$CREATE.trains.entity.Carriage" -> listOf(restoreEntity(owner, "serialisedEntity", "level"))
            "$CREATE.schematics.cannon.LaunchedItem" -> listOf(restoreEntity(owner, "deferredTag", "world"))
            "$CREATE.schematics.SchematicProcessor" -> listOf(schematicEntity(owner))
            SPAWNER_CAPTURE_ITEM -> listOf(spawnData(unit, owner))
            else -> emptyList()
        }
    }

    fun generated(): Map<Path, String> = if (enabled) mapOf(
        project.resolve("src/main/java/${helper.replace('.', '/')}.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyCreatePersistence.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg)
    ) else emptyMap()

    private fun catnip(owner: TypeDeclaration<*>, name: String): () -> Unit {
        val call = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == name && it.scope.orElse(null)?.toString() == "NBTHelper" && it.arguments.size == 1
        }
        return { call.setScope(StaticJavaParser.parseExpression(helper)) }
    }

    private fun bounds(owner: TypeDeclaration<*>): () -> Unit {
        val read = catnip(owner, "readAABB")
        val write = catnip(owner, "writeAABB")
        return { read(); write() }
    }

    private fun palette(owner: TypeDeclaration<*>): () -> Unit {
        val writer = owner.getMethodsByName("writeBlocksCompound").single()
        val reader = owner.getMethodsByName("readBlocksCompound").single()
        val createWriter = writer.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "HashMapPalette" }
        val createReader = reader.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "HashMapPalette" }
        val resize = createWriter.getArgument(2).asLambdaExpr()
        for (creation in listOf(createWriter, createReader)) {
            require(creation.arguments.size == 3 &&
                creation.getArgument(0).toString() == "GameData.getBlockStateIDMap()" &&
                creation.getArgument(1).toString() == "16" &&
                creation.getArgument(2).toString() == resize.toString()) { "Create contraption palette constructor changed" }
        }
        require(resize.body.asBlockStmt().statements.single().toString() ==
            "throw new IllegalStateException(\"Palette Map index exceeded maximum\");")
        val id = writer.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "idFor" && it.scope.orElse(null)?.toString() == "palette" &&
                it.arguments.map(Any::toString) == listOf("block.state()")
        }
        return {
            for (creation in listOf(createWriter, createReader)) {
                creation.arguments.removeAt(2)
                creation.arguments.removeAt(0)
            }
            id.addArgument(resize)
        }
    }

    private fun blockEntityData(owner: TypeDeclaration<*>): () -> Unit {
        val call = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "setBlockEntityData" && it.scope.orElse(null)?.toString() == "net.minecraft.world.item.BlockItem"
        }
        require(call.arguments.size == 3 && call.getArgument(0).toString() == "stack" &&
            call.getArgument(1).toString() == "modporterBlockEntityTypeOf(stack)")
        return { call.setScope(StaticJavaParser.parseExpression(helper)) }
    }

    private fun restoreEntity(owner: TypeDeclaration<*>, tag: String, level: String): () -> Unit {
        val call = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "create" && it.scope.orElse(null)?.toString() == "EntityType" &&
                it.arguments.map(Any::toString) == listOf(tag, level)
        }
        return { call.setScope(StaticJavaParser.parseExpression(helper)).setName("createEntity") }
    }

    private fun sourceTypeLookup(owner: TypeDeclaration<*>, tag: String): MethodCallExpr =
        owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "by" && it.scope.orElse(null)?.toString() == "EntityType" &&
                it.arguments.map(Any::toString) == listOf(tag)
        }

    private fun schematicEntity(owner: TypeDeclaration<*>): () -> Unit {
        val lookup = sourceTypeLookup(owner, "info.nbt")
        val guard = owner.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "onlyOpCanSetNbt" && it.scope.orElse(null)?.toString() == "e" && it.arguments.isEmpty()
        }
        return {
            lookup.setScope(StaticJavaParser.parseExpression(helper)).setName("entityType")
            guard.setScope(StaticJavaParser.parseExpression("e.getType()"))
        }
    }

    private fun spawnData(unit: CompilationUnit, owner: TypeDeclaration<*>): () -> Unit {
        val lookup = sourceTypeLookup(owner, "e.entityToSpawn()")
        val wrapper = unit.imports.single { it.nameAsString == "net.minecraft.util.random.WeightedEntry.Wrapper" }
        val accessor = owner.findAll(MethodReferenceExpr::class.java).single {
            it.identifier == "data" && it.scope.toString() == "Wrapper"
        }
        return {
            lookup.setScope(StaticJavaParser.parseExpression(helper)).setName("entityType")
            wrapper.setName("net.minecraft.util.random.Weighted")
            accessor.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType("Weighted"))).setIdentifier("value")
        }
    }

    companion object {
        private const val CREATE = "com.simibubi.create.content"
        private const val SPAWNER_CAPTURE_ITEM = "$CREATE.processing.burner.BlazeBurnerBlockItem"

        fun ownsSpawnerWeights(unit: CompilationUnit): Boolean =
            unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) == SPAWNER_CAPTURE_ITEM

        private val ITEM_DATA_WRITERS = setOf(
            "$CREATE.logistics.redstoneRequester.RedstoneRequesterBlock",
            "$CREATE.logistics.packagerLink.LogisticallyLinkedBlockItem",
            "$CREATE.logistics.factoryBoard.FactoryPanelBlockItem",
            "$CREATE.redstone.displayLink.ClickToLinkBlockItem",
            "$CREATE.trains.track.TrackTargetingBlockItem"
        )
    }
}
