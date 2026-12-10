package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.TypeExpr
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Path

/** AIR was a valid LootItem in 1.21.1; target Item.CODEC rejects it, so give that entry its own native codec. */
internal class Neo2612AirLoot(
    private val project: Path,
    private val units: List<CompilationUnit>,
    private val types: TypeSolver,
    private val sourceModules: List<ResolvedSourceModule> = emptyList()
) {
    private val modId = Neo2612ModMetadata.modIdOrNull(project)
    private val pkg = supportPackage(Neo2612Datagen().modId(project))
    private val helper = "$pkg.LegacyAirLootItem"
    private val blockLoot = "net.minecraft.data.loot.BlockLootSubProvider"
    private var used = false
    private val sourceProviders = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { declaration ->
        runCatching { declaration.resolve().allAncestors.any { it.qualifiedName == blockLoot } }.getOrDefault(false)
    }.mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet()

    /** Registrate's inherited default block loot is outside the mod's sources. Keep itemless drops there too. */
    fun linkedRegistrateBlocks(mixins: Neo2612GeneratedMixins) {
        val id = modId ?: return
        if (sourceModules.none { it.key == "com.tterrag.registrate:Registrate" }) return
        val name = "RegistrateAirLootMixin"
        val template = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@HELPER@", helper)
            .replace("@MODID@", id)
        mixins.register(project, Neo2612GeneratedMixins.Mixin(name, template, blockLoot,
            "net/minecraft/data/loot/BlockLootSubProvider.java", "1db11fa1c69ab6619a5c351b3a4dfc46ff9de26ad97a207e79ecf2ae11bb6246",
            family = "default block loot from Registrate"))
        used = true
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> {
        if (modId == null) return emptyList()
        val actions = mutableListOf<() -> Unit>()
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val name = type.fullyQualifiedName.orElse(null) ?: continue
            if (name !in sourceProviders || type.isInterface) continue
            val resolved = type.resolve()
            if (resolved.allAncestors.any { it.qualifiedName in sourceProviders }) continue
            val implementations = resolved.allMethods.filter { it.name == "createSingleItemTable" && it.declaration.numberOfParams == 1 }
            if (implementations.isEmpty() || implementations.any { it.declaration.declaringType().qualifiedName != blockLoot }) continue
            used = true
            actions += { type.addMember(StaticJavaParser.parseMethodDeclaration("""
                @Override public net.minecraft.world.level.storage.loot.LootTable.Builder createSingleItemTable(net.minecraft.world.level.ItemLike drop) {
                    return net.minecraft.world.level.storage.loot.LootTable.lootTable().withPool(
                        this.applyExplosionCondition(drop, net.minecraft.world.level.storage.loot.LootPool.lootPool()
                            .setRolls(net.minecraft.world.level.storage.loot.providers.number.ConstantValue.exactly(1.0F))
                            .add($helper.lootTableItem(drop))));
                }
            """.trimIndent())) }
        }
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "lootTableItem" && it.arguments.size == 1 }) {
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != "net.minecraft.world.level.storage.loot.entries.LootItem") continue
            require(call.scope.isEmpty || typeScope(call.scope.orElseThrow())) {
                "Loot item factory qualifier needs evaluation-preserving transport: $call"
            }
            used = true
            actions += { call.setScope(StaticJavaParser.parseExpression(helper)) }
        }
        for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "lootTableItem" }) {
            val method = runCatching { reference.resolve() }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != "net.minecraft.world.level.storage.loot.entries.LootItem") continue
            require(typeScope(reference.scope)) { "Loot item factory reference needs a source type qualifier: $reference" }
            used = true
            actions += { reference.setScope(TypeExpr(StaticJavaParser.parseClassOrInterfaceType(helper))) }
        }
        if (actions.isNotEmpty()) require(!JavaParserFactory.getContext(unit, types).solveSymbol("com").isSolved) {
            "Legacy AIR loot target package is shadowed by a source value"
        }
        return actions
    }
    private fun typeScope(scope: Expression): Boolean {
        val context = JavaParserFactory.getContext(scope, types)
        val name = scope.toString()
        if (context.solveSymbol(name.substringBefore('.')).isSolved) return false
        val type = context.solveType(name)
        return type.isSolved && type.correspondingDeclaration.qualifiedName == "net.minecraft.world.level.storage.loot.entries.LootItem"
    }
    fun generated(): Map<Path, String> =
        if (!used) emptyMap() else mapOf(supportSource(project, requireNotNull(modId)))

    companion object {
        const val RESOURCE_RULE = "neo2612-loot-entry-resource"
        private fun supportPackage(modId: String) = "com.modporter.generated.$modId.v2612.loot"

        fun supportSource(project: Path, modId: String): Pair<Path, String> {
            val pkg = supportPackage(modId)
            val path = project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyAirLootItem.java")
            val template = requireNotNull(Neo2612AirLoot::class.java.getResourceAsStream(
                "/rules/neoforge1211to2612/LegacyAirLootItem.java.template"
            )).bufferedReader().use { it.readText() }
            return path to template.replace("@PACKAGE@", pkg).replace("@MODID@", modId)
        }

        /** Keep the entry's selection weight, functions and conditions while switching to the registered codec. */
        fun migrateResource(table: JsonElement, type: () -> String): JsonElement = when (table) {
            is JsonArray -> JsonArray(table.map { migrateResource(it, type) })
            is JsonObject -> JsonObject(table.mapValues { (key, value) ->
                if (key in setOf("entries", "children") && value is JsonArray) {
                    JsonArray(value.map { entry ->
                        val migrated = migrateResource(entry, type)
                        if (migrated !is JsonObject) migrated else when {
                            migrated["type"] in setOf(JsonPrimitive("item"), JsonPrimitive("minecraft:item")) &&
                                migrated["name"] in setOf(JsonPrimitive("air"), JsonPrimitive("minecraft:air")) ->
                                JsonObject(migrated - "name" + ("type" to JsonPrimitive(type())))
                            migrated["type"] in setOf(JsonPrimitive("loot_table"), JsonPrimitive("minecraft:loot_table")) &&
                                migrated["value"] in setOf(JsonPrimitive("empty"), JsonPrimitive("minecraft:empty")) ->
                                // The removed BuiltInLootTables.EMPTY reference emitted no stacks.
                                JsonObject(migrated - "value" + ("type" to JsonPrimitive("minecraft:empty")))
                            else -> migrated
                        }
                    })
                } else migrateResource(value, type)
            })
            else -> table
        }
    }
}
