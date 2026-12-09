package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import java.nio.file.Path
import kotlin.io.path.readText

/** The checked-in forms of biome and feature codecs migrated by the Java datagen rules. */
internal object Neo2612WorldgenData {
    const val RULE = "neo2612-worldgen-codecs"
    private val biomeColors = setOf("fog_color", "sky_color", "water_fog_color")
    private val retainedColors = setOf("grass_color", "foliage_color", "water_color")
    private val oldGrass = setOf(JsonPrimitive("minecraft:single_piece_of_grass"), JsonPrimitive("single_piece_of_grass"))
    private val oldSeagrass = setOf(JsonPrimitive("minecraft:seagrass_simple"), JsonPrimitive("seagrass_simple"))
    private val normalSeagrass = JsonPrimitive("minecraft:seagrass_normal")
    private const val configurationPackage = "net.minecraft.world.level.levelgen.feature.configurations"
    private val migratedConfigurations = setOf("DiskConfiguration", "HugeMushroomFeatureConfiguration", "TreeConfiguration")

    fun biome(source: JsonObject, where: String, vanillaSeagrassIsOverridden: Boolean = false): JsonObject {
        val result = source.toMutableMap()
        val carvers = source["carvers"] as? JsonObject
        if (carvers != null && "type" !in carvers) {
            // The 1.21.1 ChunkStatusTasks CARVERS task ran the AIR step. Target generation reads the holder set directly.
            require(carvers.keys.all { it in setOf("air", "liquid") } &&
                (carvers["liquid"] == null || carvers["liquid"] == JsonArray(emptyList()))) {
                "Biome carver steps need a source-compatible holder set: $where"
            }
            result["carvers"] = carvers["air"] ?: JsonArray(emptyList())
        }
        if (!vanillaSeagrassIsOverridden) (source["features"] as? JsonArray)?.let { features ->
            result["features"] = JsonArray(features.map { step ->
                if (step !is JsonArray || step.none { it in oldSeagrass }) step
                else {
                    val hasNormal = normalSeagrass in step || JsonPrimitive("seagrass_normal") in step
                    JsonArray(step.mapNotNull { feature ->
                        if (feature !in oldSeagrass) feature else normalSeagrass.takeUnless { hasNormal }
                    })
                }
            })
        }
        val effects = source["effects"] as? JsonObject ?: return JsonObject(result)
        val remaining = effects.toMutableMap()
        val moved = linkedMapOf<String, JsonElement>()
        for (name in biomeColors) remaining.remove(name)?.let { moved["minecraft:visual/$name"] = color(it, where) }
        for (name in retainedColors) remaining[name]?.let { remaining[name] = color(it, where) }
        remaining.remove("particle")?.let { particle ->
            require(particle is JsonObject && particle.keys == setOf("options", "probability")) {
                "Biome ambient particle needs its original options and probability: $where"
            }
            moved["minecraft:visual/ambient_particles"] = JsonArray(listOf(
                JsonObject(mapOf("particle" to particle.getValue("options"), "probability" to particle.getValue("probability")))
            ))
        }
        val sounds = linkedMapOf<String, JsonElement>()
        remaining.remove("ambient_sound")?.let { sounds["loop"] = it }
        remaining.remove("mood_sound")?.let { sounds["mood"] = it }
        remaining.remove("additions_sound")?.let { sounds["additions"] = JsonArray(listOf(it)) }
        if (sounds.isNotEmpty()) moved["minecraft:audio/ambient_sounds"] = JsonObject(sounds)
        remaining.remove("music")?.let { music ->
            require(music is JsonObject) { "Biome background music needs a single source track: $where" }
            val defaultTrack = if (music["replace_current_music"] == JsonPrimitive(false)) music - "replace_current_music" else music
            moved["minecraft:audio/background_music"] = JsonObject(mapOf("default" to JsonObject(defaultTrack)))
        }
        if (moved.isNotEmpty()) {
            val attributes = source["attributes"] ?: JsonObject(emptyMap())
            require(attributes is JsonObject && moved.all { (name, value) -> attributes[name] == null || attributes[name] == value }) {
                "Biome effects and environment attributes disagree: $where"
            }
            result["attributes"] = JsonObject(attributes + moved)
        }
        result["effects"] = JsonObject(remaining)
        return JsonObject(result)
    }

    fun feature(value: JsonElement, where: String, vanillaGrassIsOverridden: Boolean,
                featureCodecs: Map<String, String> = emptyMap()): JsonElement = when (value) {
        is JsonArray -> JsonArray(value.map { feature(it, where, vanillaGrassIsOverridden, featureCodecs) })
        is JsonObject -> {
            val fields = value.mapValues { (_, child) ->
                feature(child, where, vanillaGrassIsOverridden, featureCodecs)
            }.toMutableMap()
            if (!vanillaGrassIsOverridden && fields["feature"] in oldGrass && fields["placement"] is JsonArray) {
                fields["feature"] = JsonPrimitive("minecraft:grass")
            }
            if (fields.keys.all { it in setOf("Name", "Properties") } &&
                fields["Name"] in setOf(JsonPrimitive("minecraft:chain"), JsonPrimitive("chain"))) {
                fields["Name"] = JsonPrimitive("minecraft:iron_chain")
            }
            val type = (fields["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val id = if (type != null && ':' !in type) "minecraft:$type" else type
            val config = fields["config"] as? JsonObject
            if (config != null) {
                val codec = when (id) {
                    "minecraft:huge_brown_mushroom", "minecraft:huge_red_mushroom" -> "HugeMushroomFeatureConfiguration"
                    "minecraft:disk" -> "DiskConfiguration"
                    "minecraft:tree" -> "TreeConfiguration"
                    else -> featureCodecs[id]
                }
                when {
                    codec == "TreeConfiguration" && ("dirt_provider" in config || "force_dirt" in config) ->
                        fields["config"] = tree(config, where)
                    codec == "HugeMushroomFeatureConfiguration" && "can_place_on" !in config ->
                        fields["config"] = JsonObject(config + ("can_place_on" to mushroomGround()))
                    codec == "DiskConfiguration" -> {
                        val provider = config["state_provider"] as? JsonObject
                        if (provider != null && "type" !in provider && provider["rules"] is JsonArray &&
                            provider.keys.all { it in setOf("rules", "fallback") }) {
                            fields["config"] = JsonObject(config + ("state_provider" to JsonObject(
                                provider + ("type" to JsonPrimitive("minecraft:rule_based_state_provider"))
                            )))
                        }
                    }
                }
            }
            JsonObject(fields)
        }
        else -> value
    }

    /** Feature registrations whose constructor passes a native configuration codec directly. */
    fun featureCodecs(project: Path): Map<String, String> {
        val modId = Neo2612ModMetadata.modIdOrNull(project) ?: return emptyMap()
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val files = Neo2612SourceSets.conventionalJavaRoots(project).take(1).flatMap { Neo2612SourceSets.javaFiles(it) }
        val units = files.mapNotNull { path ->
                val text = path.readText()
                if ("Registries.FEATURE" in text || "static final String" in text && "\"$modId\"" in text)
                    parser.parse(text).result.orElse(null) else null
            }
        val modConstants = units.flatMap { unit ->
            unit.findAll(ClassOrInterfaceDeclaration::class.java).flatMap { owner ->
                owner.fields.filter { it.isStatic && it.isFinal }.flatMap { it.variables }.filter {
                    it.type.asString() in setOf("String", "java.lang.String") &&
                        (it.initializer.orElse(null) as? StringLiteralExpr)?.asString() == modId
                }.map { owner.nameAsString + "." + it.nameAsString }
            }
        }
        val result = linkedMapOf<String, String>()
        for (unit in units) for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val registers = owner.fields.flatMap { it.variables }.filter { register ->
                val create = register.initializer.orElse(null) as? MethodCallExpr ?: return@filter false
                if (create.nameAsString != "create" || create.arguments.size != 2 ||
                    create.scope.orElse(null)?.toString() !in setOf("DeferredRegister", "net.neoforged.neoforge.registries.DeferredRegister") ||
                    create.getArgument(0).toString() !in setOf("Registries.FEATURE", "net.minecraft.core.registries.Registries.FEATURE")) return@filter false
                val namespace = create.getArgument(1)
                (namespace as? StringLiteralExpr)?.asString() == modId ||
                    modConstants.count { it == namespace.toString() } == 1
            }.map(VariableDeclarator::getNameAsString).toSet()
            if (registers.isEmpty()) continue
            for (field in owner.fields.flatMap { it.variables }) {
                val register = field.initializer.orElse(null) as? MethodCallExpr ?: continue
                if (register.nameAsString != "register" || register.arguments.size != 2 ||
                    register.scope.orElse(null)?.toString() !in registers) continue
                val name = (register.getArgument(0) as? StringLiteralExpr)?.asString() ?: continue
                val factory = register.getArgument(1) as? LambdaExpr ?: continue
                val constructor = (factory.body as? ExpressionStmt)?.expression as? ObjectCreationExpr ?: continue
                val codec = constructor.arguments.singleOrNull() as? FieldAccessExpr ?: continue
                val configuration = codec.scope.toString().substringAfterLast('.')
                if (codec.nameAsString != "CODEC" || configuration !in migratedConfigurations ||
                    !bindsType(unit, codec.scope.toString(), "$configurationPackage.$configuration",
                        files.none { it.fileName.toString() == "$configuration.java" })) continue
                val id = "$modId:$name"
                require(result.putIfAbsent(id, configuration)?.let { it == configuration } != false) {
                    "Conflicting feature configuration codecs for $id"
                }
            }
        }
        return result
    }

    private fun bindsType(unit: CompilationUnit, name: String, qualified: String, allowWildcard: Boolean): Boolean =
        name == qualified || name == qualified.substringAfterLast('.') &&
            unit.imports.any { !it.isStatic && ((!it.isAsterisk && it.nameAsString == qualified) ||
                (allowWildcard && it.isAsterisk && it.nameAsString == qualified.substringBeforeLast('.'))) }

    private fun mushroomGround(): JsonObject {
        val tags = listOf("minecraft:dirt", "minecraft:huge_brown_mushroom_can_place_on").map { tag ->
            JsonObject(mapOf("type" to JsonPrimitive("minecraft:matching_block_tag"), "tag" to JsonPrimitive(tag)))
        }
        return JsonObject(mapOf("type" to JsonPrimitive("minecraft:any_of"), "predicates" to JsonArray(tags)))
    }

    private fun color(value: JsonElement, where: String): JsonElement {
        if (value is JsonPrimitive && value.isString) return value
        val number = (value as? JsonPrimitive)?.intOrNull
        require(number != null && number in 0..0xffffff) { "Biome color requires a 24-bit RGB integer: $where" }
        return JsonPrimitive("#" + number.toString(16).padStart(6, '0'))
    }

    private fun tree(config: JsonObject, where: String): JsonObject {
        val dirt = config["dirt_provider"] ?: JsonObject(mapOf(
            "type" to JsonPrimitive("minecraft:simple_state_provider"),
            "state" to JsonObject(mapOf("Name" to JsonPrimitive("minecraft:dirt")))
        ))
        val force = config["force_dirt"]?.let {
            (it as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.booleanOrNull
                ?: throw IllegalArgumentException("Tree force_dirt must be boolean: $where")
        } ?: false
        val dirtRule = JsonObject(mapOf(
            "type" to JsonPrimitive("minecraft:not"),
            "predicate" to JsonObject(mapOf(
                "type" to JsonPrimitive("minecraft:matching_block_tag"),
                "tag" to JsonPrimitive("minecraft:cannot_replace_below_tree_trunk")
            ))
        ))
        val belowTrunk = if (force) dirt else JsonObject(mapOf(
            "type" to JsonPrimitive("minecraft:rule_based_state_provider"),
            "rules" to JsonArray(listOf(JsonObject(mapOf("if_true" to dirtRule, "then" to dirt))))
        ))
        require(config["below_trunk_provider"] == null || config["below_trunk_provider"] == belowTrunk) {
            "Tree dirt provider contradicts the existing below-trunk provider: $where"
        }
        return JsonObject(config - "dirt_provider" - "force_dirt" + ("below_trunk_provider" to belowTrunk))
    }
}
