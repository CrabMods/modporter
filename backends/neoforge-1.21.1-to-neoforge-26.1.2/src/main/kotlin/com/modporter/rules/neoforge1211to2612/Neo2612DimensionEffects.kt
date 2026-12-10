package com.modporter.rules.neoforge1211to2612

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.file.Files
import java.nio.file.Path

/**
 * The 26.1.2 entry for the 1.21.1 `DimensionSpecialEffects#isFoggyAt(x, y)` of the current client level (round 12 lead decision 4),
 * for families that reproduce 1.21.1 code reading it (the RenderFog adapter: 1.21.1 LevelRenderer.java:952 computed the thick fog
 * flag as `effects.isFoggyAt(Mth.floor(camera x), Mth.floor(camera y)) || bossOverlay.shouldCreateWorldFog()`).
 *
 * 1.21.1 picked a level's effects by its dimension type's `effects` id (DimensionSpecialEffects#forType, NeoForge 21.1
 * DimensionSpecialEffectsManager#getForType); 26.1.2 removed the id, the effects and ClientLevel#effects. The generated client class
 * `com.modporter.generated.<modid>.v2612.client.LegacyDimensionEffects#isFoggyAt(ClientLevel level, int x, int y)` answers by the
 * level's dimension type key:
 * - the 1.21.1 vanilla types (BuiltinDimensionTypes): overworld and overworld_caves with OverworldEffects (false), the_nether with
 *   NetherEffects (true), the_end with EndEffects (false) (DimensionSpecialEffects.java);
 * - the dimension types the project declares (`src/<set>/resources/data/<ns>/dimension_type`, data generator output included) with
 *   the effects their 1.21.1 definition names (default `minecraft:overworld`, DimensionType.java:67); a type naming a mod's own
 *   effects needs that effects class's ported isFoggyAt and fails closed at port time until one is known;
 * - types of linked ModPorter libraries through the `dimensionEffects` entry of their client-contract manifests;
 * - any other type (another mod's) throws an IllegalStateException naming the type at runtime: the residual reported for the user.
 *
 * The same class answers the client family's other 1.21.1 reads of the level's effects and type (lead relay of client round 14):
 * `timeOfDay(ClientLevel, float): float` = 1.21.1 `Level#getTimeOfDay(partialTick)` (the fixed time of a fixed-time type: vanilla
 * nether 18000 and end 6000, a declared type's `fixed_time`; else the total ticks of the type's default clock, which carries the
 * 1.21.1 day time; 1.21.1 ignored the partial tick, LevelTimeAccess.java:12-14), `skyFogRuns(ClientLevel, Camera, float, boolean): int`
 * = how many times the level's ported renderSky override runs its sky fog setup this frame, -1 without an override (LevelRenderer
 * #renderSky's own rule applies), and `skyType(ClientLevel): String` = the effects' 1.21.1 SkyType name ("NONE", "NORMAL", "END";
 * a custom effects class's literal constructor argument). A declared type whose custom effects override renderSky fails closed at port
 * time until that renderer is ported (client round 14 contract, lead message of 2026-11-21).
 */
class Neo2612DimensionEffects(private val units: () -> List<com.github.javaparser.ast.CompilationUnit> = { emptyList() },
                               private val linked: () -> List<ClientContractManifest> = { emptyList() }) {
    private val constants by lazy { constantEffects(units()) }
    private val requested = mutableSetOf<Path>()

    /** Pre-computes custom dimension effects from the unmutated 1.21.1 compilation units before source rewrites run. */
    fun prepare() {
        constants
    }

    private fun key(project: Path) = project.toAbsolutePath().normalize()

    /** The qualified name of [project]'s generated class. */
    fun className(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client.$CLASS"

    /**
     * Requests [project]'s generated entry and returns the qualified static method to call as `<method>(clientLevel, x, y)` with 1.21.1's arguments; throws
     * [IllegalArgumentException] when a dimension type the project declares names effects whose isFoggyAt is not proven.
     */
    fun isFoggyAt(project: Path): String {
        declared(project, constants)
        requested.add(key(project))
        return "${className(project)}.isFoggyAt"
    }

    /** The report note for a site that calls the entry. */
    fun note(project: Path): String = "1.21.1 DimensionSpecialEffects#isFoggyAt of the client level's effects is answered by ${className(project)}" +
        "#isFoggyAt (round 12 lead decision 4): by the level's dimension type for the vanilla types, the project's own types and linked library " +
        "types; another mod's dimension type without a linked dimensionEffects entry throws an IllegalStateException naming it at runtime " +
        "(residual reported to the user)"

    /** The generated class, when a family requested the entry. */
    fun generated(project: Path): Map<Path, String> {
        if (key(project) !in requested) return emptyMap()
        val name = className(project)
        val pkg = name.substringBeforeLast('.')
        val own = declared(project, constants)
        val foggy = (VANILLA + own.filterValues { it.foggy != null }.mapValues { it.value.foggy!! }).toSortedMap()
        val fixed = (VANILLA_FIXED_TIMES + own.filterValues { it.fixedTime != null }.mapValues { it.value.fixedTime!! }).filterKeys { it in own || it in VANILLA }.toSortedMap()
        val sky = (VANILLA_SKY_TYPES + own.mapValues { it.value.skyType }).toSortedMap()
        val runs = (VANILLA.keys.associateWith { -1 } + own.filterValues { it.skyFogFormula == null }.mapValues { it.value.skyFogRuns }).toSortedMap()
        val formulaSkyRuns = own.entries.filter { it.value.skyFogFormula == "starBrightnessPositive" }
        val customSkyRuns = formulaSkyRuns.joinToString("") { (id, _) ->
            "        if (type.equals(\"$id\")) {\n" +
                "            return modporter\$starBrightness(level, partialTick) > 0.0F ? 1 : 0;\n        }\n"
        }
        val customSkyHelpers = if (formulaSkyRuns.isEmpty()) "" else "\n\n    /** 1.21.1 ClientLevel#getStarBrightness of the 1.21.1 time of day. */\n" +
            "    private static float modporter\$starBrightness(ClientLevel level, float partialTick) {\n" +
            "        int index = (int) (timeOfDay(level, partialTick) * (float) (Math.PI * 2) * 10430.378F + 16384.0F) & 65535;\n" +
            "        float cos = (float) Math.sin((double) index * Math.PI * 2.0 / 65536.0);\n" +
            "        float f = Math.max(0.0F, Math.min(1.0F, 1.0F - (cos * 2.0F + 0.25F)));\n" +
            "        return f * f * 0.5F;\n" +
            "    }"
        val dynamic = own.entries.filter { it.value.foggy == null && it.value.foggyBody != null }
        val customImports = linkedSetOf<String>()
        val customCases = StringBuilder()
        val customHelpers = StringBuilder()
        val baseImports = setOf("java.util.Map", "net.minecraft.client.Camera", "net.minecraft.client.multiplayer.ClientLevel",
            "net.minecraft.core.Holder", "net.minecraft.world.clock.WorldClock")
        dynamic.forEachIndexed { index, (id, entry) ->
            val body = entry.foggyBody!!
            customImports += body.imports.filter { it !in baseImports }
            val helperName = "modporter\$foggy$index"
            customCases.append("        if (type.equals(\"$id\")) {\n")
                .append("            return $helperName(x, y);\n")
                .append("        }\n")
            customHelpers.append("\n    private static boolean $helperName(int ${body.params.first}, int ${body.params.second}) ")
                .append(body.body)
                .append("\n")
        }
        val importBlock = customImports.sorted().joinToString("\n") { "import $it;" }.let { if (it.isEmpty()) "" else "\n$it" }
        val linkedTypes = linked().mapNotNull { it.dimensionEffects }.flatMap { entry -> entry.types.filter { it !in sky }.map { it to entry.table } }
            .groupBy({ it.second }, { it.first }).toSortedMap()
        // Types of linked libraries go to their own generated class, which answers all three reads for them.
        fun cases(call: String) = linkedTypes.entries.joinToString("") { (table, types) ->
            "        if (${types.distinct().sorted().joinToString(" || ") { "type.equals(\"$it\")" }}) {\n" +
                "            return $table.$call;\n        }\n"
        }
        fun entries(values: Map<String, String>) = values.entries.joinToString(",\n        ", "\n        ") { "Map.entry(\"${it.key}\", ${it.value})" }
        val source = template().replace("@PACKAGE@", pkg)
            .replace("@IMPORTS@", importBlock)
            .replace("@FOGGY@", entries(foggy.mapValues { it.value.toString() }))
            .replace("@FIXED@", if (fixed.isEmpty()) "" else entries(fixed.mapValues { "${it.value}L" }))
            .replace("@CUSTOM_FOGGY@", customCases.toString())
            .replace("@LINKED_FOGGY@", cases("isFoggyAt(level, x, y)"))
            .replace("@LINKED_TIME@", cases("timeOfDay(level, partialTick)"))
            .replace("@SKY_RUNS@", entries(runs.mapValues { it.value.toString() }))
            .replace("@CUSTOM_SKY_RUNS@", customSkyRuns)
            .replace("@LINKED_RUNS@", cases("skyFogRuns(level, camera, partialTick, foggy)"))
            .replace("@SKY_TYPES@", entries(sky.mapValues { "\"${it.value}\"" }))
            .replace("@LINKED_SKY@", cases("skyType(level)"))
            .replace("@CUSTOM_FOGGY_HELPERS@", customHelpers.toString())
            .replace("@CUSTOM_SKY_HELPERS@", customSkyHelpers)
            .replace("@MODID@", Neo2612Datagen().modId(project))
        return mapOf(project.resolve("src/main/java/${pkg.replace('.', '/')}/$CLASS.java") to source)
    }

    private fun template(): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$CLASS.java.template")) {
        "Missing template $CLASS"
    }.bufferedReader().use { it.readText() }

    companion object {
        const val CLASS = "LegacyDimensionEffects"

        /** 1.21.1 vanilla dimension types (BuiltinDimensionTypes, DimensionTypes) and their effects' isFoggyAt. */
        val VANILLA: Map<String, Boolean> = mapOf("minecraft:overworld" to false, "minecraft:overworld_caves" to false,
            "minecraft:the_nether" to true, "minecraft:the_end" to false)

        /** 1.21.1 vanilla effects (BuiltinDimensionTypes.*_EFFECTS) and their isFoggyAt (DimensionSpecialEffects.java). */
        val VANILLA_EFFECTS: Map<String, Boolean> = mapOf("minecraft:overworld" to false, "minecraft:the_nether" to true, "minecraft:the_end" to false)

        /**
         * The dimension types [project] declares and the 1.21.1 isFoggyAt of the effects each names; a type whose effects are not
         * vanilla, or whose `effects` is not an id, fails closed.
         */
        internal fun declared(project: Path, custom: Map<String, CustomEffects> = emptyMap()): Map<String, Own> {
            val errors = mutableListOf<String>()
            val result = sortedMapOf<String, Own>()
            for ((kind, id, file) in Neo2612LevelInternals.declaredDimensionFiles(project)) {
                if (kind != "dimension_type") continue
                val json = runCatching { Json.parseToJsonElement(Files.readString(file)) as JsonObject }.getOrNull()
                if (json == null) { errors += "$id ($file) is not a JSON object"; continue }
                val effects = when (val value = json["effects"]) {
                    null -> "minecraft:overworld"
                    is JsonPrimitive -> value.takeIf { it.isString }?.content?.let { if (':' in it) it else "minecraft:$it" }
                    else -> null
                }
                val registered = effects?.let { custom[it] }
                val foggy = effects?.let { VANILLA_EFFECTS[it] } ?: registered?.foggy
                val skyType = effects?.let { VANILLA_EFFECTS_SKY[it] } ?: registered?.skyType
                val fixedTime = when (val value = json["fixed_time"]) {
                    null -> null
                    is JsonPrimitive -> value.takeUnless { it.isString }?.content?.toLongOrNull()
                        ?: run { errors += "$id ($file) has a fixed_time that is not an integer: $value"; null }
                    else -> run { errors += "$id ($file) has a fixed_time that is not an integer: $value"; null }
                }
                when {
                    registered?.renderSky != null && registered.skyFogRuns == null && registered.skyFogFormula == null -> errors += "$id ($file) names the 1.21.1 dimension effects $effects, registered as " +
                        "${registered.type}, whose renderSky override (${registered.renderSky}) decides the frame's sky fog setup runs: only its ported " +
                        "renderSky can answer them (custom dimension effects)"
                    (foggy != null || registered?.foggyBody != null) && skyType == null -> errors += "$id ($file) names the 1.21.1 dimension effects $effects, registered as " +
                        "${registered?.type}, whose SkyType is not proven (the constructor must pass a literal SkyType to DimensionSpecialEffects)"
                    foggy != null || registered?.foggyBody != null -> result[id] = Own(foggy, fixedTime, skyType!!, registered?.foggyBody, registered?.skyFogRuns ?: -1, registered?.skyFogFormula)
                    registered != null -> errors += "$id ($file) names the 1.21.1 dimension effects $effects, registered as ${registered.type}, whose " +
                        "isFoggyAt is not a constant answer (${registered.reason}): only its ported effects class can answer it (custom dimension effects)"
                    else -> errors += "$id ($file) names the 1.21.1 dimension effects ${effects ?: json["effects"]}, which no proven " +
                        "RegisterDimensionSpecialEffectsEvent#register of the project registers"
                }
            }
            require(errors.isEmpty()) { "1.21.1 DimensionSpecialEffects#isFoggyAt (round 12 lead decision 4): ${errors.joinToString("; ")}" }
            return result
        }

        /** Static-like extracted `isFoggyAt(int, int)` body when it uses no instance state of the effects class. */
        internal class FoggyBody(val params: Pair<String, String>, val body: String, val imports: Set<String>)

        /** A declared type's 1.21.1 isFoggyAt (null when backed by [foggyBody]), fixed time, SkyType name, and proven sky fog run count (-1 without renderSky) or formula. */
        internal data class Own(val foggy: Boolean?, val fixedTime: Long?, val skyType: String, val foggyBody: FoggyBody? = null, val skyFogRuns: Int = -1, val skyFogFormula: String? = null)

        /** 1.21.1 vanilla fixed-time types (BuiltinDimensionTypes: the nether at 18000, the end at 6000). */
        val VANILLA_FIXED_TIMES: Map<String, Long> = mapOf("minecraft:the_nether" to 18000L, "minecraft:the_end" to 6000L)

        /** 1.21.1 vanilla effects' SkyType (DimensionSpecialEffects.java: OverworldEffects NORMAL, NetherEffects NONE, EndEffects END). */
        val VANILLA_EFFECTS_SKY: Map<String, String> = mapOf("minecraft:overworld" to "NORMAL", "minecraft:the_nether" to "NONE", "minecraft:the_end" to "END")

        /** 1.21.1 vanilla dimension types' effects SkyType. */
        val VANILLA_SKY_TYPES: Map<String, String> = mapOf("minecraft:overworld" to "NORMAL", "minecraft:overworld_caves" to "NORMAL",
            "minecraft:the_nether" to "NONE", "minecraft:the_end" to "END")

        /**
         * A project's 1.21.1 custom effects: the registered class, its constant isFoggyAt or why it has none, and the project class
         * declaring a NeoForge 21.1 renderSky override (IDimensionSpecialEffectsExtension#renderSky), if any.
         */
        internal class CustomEffects(val type: String, val foggy: Boolean?, val reason: String?, val renderSky: String? = null,
                                     val skyType: String? = null, val foggyBody: FoggyBody? = null, val skyFogRuns: Int? = null,
                                     val skyFogFormula: String? = null)

        private const val REGISTER_EVENT = "net.neoforged.neoforge.client.event.RegisterDimensionSpecialEffectsEvent"
        private const val EFFECTS = "net.minecraft.client.renderer.DimensionSpecialEffects"
        /** The 1.21.1 vanilla effects classes and their isFoggyAt (DimensionSpecialEffects.java). */
        private val VANILLA_CLASSES = mapOf("$EFFECTS.OverworldEffects" to false, "$EFFECTS.NetherEffects" to true, "$EFFECTS.EndEffects" to false)

        /**
         * The effects the project registers through NeoForge 21.1 `RegisterDimensionSpecialEffectsEvent#register(ResourceLocation,
         * DimensionSpecialEffects)` under a proven id ([Neo2612DimensionTypes.locationValue]), with the instance's class when the
         * value is `new C(...)` or a static final field initialized with one. Its isFoggyAt is constant when the method C declares
         * or inherits from a project superclass is one `return` of a boolean literal or of `f.isFoggyAt(...)` on a final field `f`
         * of C initialized with a new vanilla effects instance, or when C extends a vanilla effects class without overriding it.
         */
        internal fun constantEffects(units: List<com.github.javaparser.ast.CompilationUnit>): Map<String, CustomEffects> {
            val result = sortedMapOf<String, CustomEffects>()
            for (call in units.flatMap { it.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java) }) {
                if (call.nameAsString != "register" || call.arguments.size != 2 || !call.scope.isPresent) continue
                val event = runCatching { call.scope.get().calculateResolvedType().erasure().describe() }.getOrNull()
                if (event != REGISTER_EVENT) continue
                val id = Neo2612DimensionTypes.locationValue(call.getArgument(0)) ?: continue
                val value = call.getArgument(1)
                val creation = value as? com.github.javaparser.ast.expr.ObjectCreationExpr
                    ?: Neo2612DimensionTypes.constantInitializer(value) as? com.github.javaparser.ast.expr.ObjectCreationExpr
                if (creation == null || creation.anonymousClassBody.isPresent) {
                    result[id] = CustomEffects(value.toString(), null, "the registered value is not a proven `new C(...)`"); continue
                }
                val type = runCatching { creation.type.resolve().asReferenceType().typeDeclaration.orElse(null) }.getOrNull()
                result[id] = if (type == null) CustomEffects(creation.typeAsString, null, "its class does not resolve")
                else foggy(type, creation.typeAsString).let {
                    val renderSkyOwner = renderSkyOwner(type)
                    val resolvedSkyType = skyType(creation, type)
                    val skyRuns = if (renderSkyOwner != null) {
                        if (resolvedSkyType != null) provenSkyFogRuns(type) else null
                    } else -1
                    val skyFormula = if (renderSkyOwner != null && resolvedSkyType != null && skyRuns == null) provenSkyFogFormula(type) else null
                    CustomEffects(it.type, it.foggy, it.reason, renderSkyOwner, resolvedSkyType, it.foggyBody, skyRuns, skyFormula)
                }
            }
            return result
        }

        private val VANILLA_SKY_CLASSES = mapOf("$EFFECTS.OverworldEffects" to "NORMAL", "$EFFECTS.NetherEffects" to "NONE", "$EFFECTS.EndEffects" to "END")

        /**
         * The 1.21.1 SkyType of `new C(args)`: a vanilla effects class's own, or C's single constructor of that arity whose first
         * statement is `super(...)` of DimensionSpecialEffects's five-argument constructor (cloudLevel, hasGround, skyType,
         * forceBrightLightmap, constantAmbientLight) with a literal `SkyType.X` third argument, or a parameter the creation passes a
         * literal for, or `super()` of a vanilla effects class. Anything else is unproven.
         */
        private fun skyType(creation: com.github.javaparser.ast.expr.ObjectCreationExpr,
                            start: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): String? {
            VANILLA_SKY_CLASSES[start.qualifiedName]?.let { return it }
            val declaration = (start as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration)?.wrappedNode ?: return null
            val constructor = declaration.constructors.filter { it.parameters.size == creation.arguments.size }.singleOrNull() ?: return null
            val call = constructor.body.statements.firstOrNull() as? com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt ?: return null
            if (call.isThis) return null
            val parent = runCatching { (start as com.github.javaparser.resolution.declarations.ResolvedClassDeclaration).superClass.orElse(null)
                ?.typeDeclaration?.orElse(null)?.qualifiedName }.getOrNull() ?: return null
            VANILLA_SKY_CLASSES[parent]?.let { return it.takeIf { call.arguments.isEmpty() } }
            if (parent != EFFECTS || call.arguments.size != 5) return null
            fun literal(expression: com.github.javaparser.ast.expr.Expression) = (expression as? com.github.javaparser.ast.expr.FieldAccessExpr)
                ?.takeIf { it.scope.toString().substringAfterLast('.') == "SkyType" && it.nameAsString in setOf("NONE", "NORMAL", "END") }?.nameAsString
            val argument = call.getArgument(2)
            literal(argument)?.let { return it }
            val index = (argument as? com.github.javaparser.ast.expr.NameExpr)?.let { name -> constructor.parameters.indexOfFirst { it.nameAsString == name.nameAsString } }
                ?: return null
            return if (index < 0) null else literal(creation.getArgument(index))
        }

        /** The first project class from [start] upwards declaring the NeoForge 21.1 eight-parameter `renderSky` override. */
        private fun renderSkyOwner(start: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): String? {
            var current: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = start
            while (current != null) {
                val declaration = (current as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration)?.wrappedNode ?: return null
                if (declaration.methods.any { it.nameAsString == "renderSky" && it.parameters.size == 8 && !it.isStatic }) return current.qualifiedName
                current = runCatching { (current as com.github.javaparser.resolution.declarations.ResolvedClassDeclaration).superClass.orElse(null)
                    ?.typeDeclaration?.orElse(null) }.getOrNull()
            }
            return null
        }

        /** Proven top-level `setupFog.run()` count in a ported 1.21.1 `renderSky` override (directly or via single top-level static helper call). */
        private fun provenSkyFogRuns(start: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): Int? {
            var current: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = start
            var method: com.github.javaparser.ast.body.MethodDeclaration? = null
            while (current != null && method == null) {
                val declaration = (current as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration)?.wrappedNode ?: return null
                method = declaration.methods.firstOrNull { it.nameAsString == "renderSky" && it.parameters.size == 8 && !it.isStatic }
                if (method == null) {
                    current = runCatching { (current as com.github.javaparser.resolution.declarations.ResolvedClassDeclaration).superClass.orElse(null)
                        ?.typeDeclaration?.orElse(null) }.getOrNull()
                }
            }
            val body = method?.body?.orElse(null) ?: return null
            val setupParam = method.getParameter(7).nameAsString
            fun topLevelRuns(block: com.github.javaparser.ast.stmt.BlockStmt, param: String): Int? {
                val uses = block.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).filter { it.nameAsString == param }
                var count = 0
                for (stmt in block.statements) {
                    if (stmt is com.github.javaparser.ast.stmt.ReturnStmt || stmt is com.github.javaparser.ast.stmt.ThrowStmt) {
                        return if (stmt.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).any { it.nameAsString == param }) null else break
                    }
                    if (stmt is com.github.javaparser.ast.stmt.ExpressionStmt) {
                        val call = stmt.expression as? com.github.javaparser.ast.expr.MethodCallExpr
                        val scope = call?.scope?.orElse(null) as? com.github.javaparser.ast.expr.NameExpr
                        if (call != null && call.nameAsString == "run" && call.arguments.isEmpty() && scope != null && scope.nameAsString == param) {
                            count++
                            continue
                        }
                    }
                    if (stmt.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).any { it.nameAsString == param }) return null
                }
                return if (count == uses.size) count else null
            }
            topLevelRuns(body, setupParam)?.let { if (it > 0 || body.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).none { n -> n.nameAsString == setupParam }) return it }
            val uses = body.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).filter { it.nameAsString == setupParam }
            val singleUse = uses.singleOrNull() ?: return null
            val call = singleUse.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodCallExpr ?: return null
            val argIdx = call.arguments.indexOfFirst { it === singleUse }
            if (argIdx < 0) return null
            val callStmt = call.parentNode.orElse(null)
            val isTopLevel = (callStmt is com.github.javaparser.ast.stmt.ReturnStmt && callStmt.parentNode.orElse(null) === body) ||
                (callStmt is com.github.javaparser.ast.stmt.ExpressionStmt && callStmt.parentNode.orElse(null) === body)
            if (!isTopLevel) return null
            val helperMethod = (runCatching { call.resolve() }.getOrNull()
                as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserMethodDeclaration)?.wrappedNode ?: return null
            if (!helperMethod.isStatic && !helperMethod.isPrivate && !helperMethod.isFinal) return null
            val helperBody = helperMethod.body.orElse(null) ?: return null
            if (argIdx >= helperMethod.parameters.size) return null
            return topLevelRuns(helperBody, helperMethod.getParameter(argIdx).nameAsString)
        }

        /**
         * Proves a guarded `setupFog.run()` formula when `renderSky` gates its single `setupFog.run()` under
         * shader-presence guards and `<level>.getStarBrightness(<partialTick>) > 0.0F`.
         */
        private fun provenSkyFogFormula(start: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration): String? {
            var current: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = start
            var method: com.github.javaparser.ast.body.MethodDeclaration? = null
            while (current != null && method == null) {
                val declaration = (current as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration)?.wrappedNode ?: return null
                method = declaration.methods.firstOrNull { it.nameAsString == "renderSky" && it.parameters.size == 8 && !it.isStatic }
                if (method == null) {
                    current = runCatching { (current as com.github.javaparser.resolution.declarations.ResolvedClassDeclaration).superClass.orElse(null)
                        ?.typeDeclaration?.orElse(null) }.getOrNull()
                }
            }
            val body = method?.body?.orElse(null) ?: return null
            val levelParam = method.getParameter(0).nameAsString
            val partialTickParam = method.getParameter(2).nameAsString
            val setupParam = method.getParameter(7).nameAsString
            val setupUse = body.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).filter { it.nameAsString == setupParam }.singleOrNull() ?: return null
            val runCall = setupUse.parentNode.orElse(null) as? com.github.javaparser.ast.expr.MethodCallExpr ?: return null
            if (runCall.nameAsString != "run" || runCall.arguments.isNotEmpty() || runCall.scope.orElse(null) !== setupUse) return null
            val runStmt = runCall.parentNode.orElse(null) as? com.github.javaparser.ast.stmt.ExpressionStmt ?: return null

            fun unwrap(expr: com.github.javaparser.ast.expr.Expression): com.github.javaparser.ast.expr.Expression =
                if (expr is com.github.javaparser.ast.expr.EnclosedExpr) unwrap(expr.inner) else expr
            fun isStarBrightnessCall(expr: com.github.javaparser.ast.expr.Expression): Boolean {
                val call = unwrap(expr) as? com.github.javaparser.ast.expr.MethodCallExpr ?: return false
                if (call.nameAsString != "getStarBrightness" || call.arguments.size != 1) return false
                val scope = unwrap(call.scope.orElse(null) ?: return false) as? com.github.javaparser.ast.expr.NameExpr ?: return false
                val arg = unwrap(call.getArgument(0)) as? com.github.javaparser.ast.expr.NameExpr ?: return false
                return scope.nameAsString == levelParam && arg.nameAsString == partialTickParam
            }
            fun isZeroLiteral(expr: com.github.javaparser.ast.expr.Expression): Boolean = when (val inner = unwrap(expr)) {
                is com.github.javaparser.ast.expr.DoubleLiteralExpr -> inner.asDouble() == 0.0
                is com.github.javaparser.ast.expr.IntegerLiteralExpr -> inner.asNumber().toDouble() == 0.0
                else -> false
            }
            fun isShaderGuard(expr: com.github.javaparser.ast.expr.Expression): Boolean {
                val binary = unwrap(expr) as? com.github.javaparser.ast.expr.BinaryExpr ?: return false
                if (binary.operator != com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS) return false
                val call = when {
                    unwrap(binary.left) is com.github.javaparser.ast.expr.NullLiteralExpr -> unwrap(binary.right)
                    unwrap(binary.right) is com.github.javaparser.ast.expr.NullLiteralExpr -> unwrap(binary.left)
                    else -> return false
                } as? com.github.javaparser.ast.expr.MethodCallExpr ?: return false
                if (call.arguments.isNotEmpty()) return false
                val scope = call.scope.orElse(null)?.toString()?.substringAfterLast('.')
                return (scope == "RenderSystem" && call.nameAsString == "getShader") ||
                    (scope == "GameRenderer" && call.nameAsString == "getPositionShader")
            }

            val conditions = mutableListOf<com.github.javaparser.ast.expr.Expression>()
            val enclosingBlocks = mutableListOf<Pair<com.github.javaparser.ast.stmt.BlockStmt, com.github.javaparser.ast.stmt.Statement>>()
            var child: com.github.javaparser.ast.Node = runStmt
            while (child !== body) {
                val parent = child.parentNode.orElse(null) ?: return null
                when (parent) {
                    is com.github.javaparser.ast.stmt.BlockStmt -> {
                        val childStmt = child as? com.github.javaparser.ast.stmt.Statement ?: return null
                        val idx = parent.statements.indexOfFirst { it === childStmt }
                        if (idx < 0) return null
                        val prior = parent.statements.subList(0, idx)
                        if (prior.any {
                                it is com.github.javaparser.ast.stmt.ReturnStmt ||
                                    it is com.github.javaparser.ast.stmt.ThrowStmt ||
                                    it is com.github.javaparser.ast.stmt.BreakStmt ||
                                    it is com.github.javaparser.ast.stmt.ContinueStmt ||
                                    it is com.github.javaparser.ast.stmt.WhileStmt ||
                                    it is com.github.javaparser.ast.stmt.DoStmt ||
                                    it is com.github.javaparser.ast.stmt.ForStmt ||
                                    it is com.github.javaparser.ast.stmt.ForEachStmt
                            }) return null
                        enclosingBlocks += parent to childStmt
                    }
                    is com.github.javaparser.ast.stmt.IfStmt -> {
                        if (parent.elseStmt.isPresent || parent.thenStmt !== child) return null
                        conditions += parent.condition
                    }
                    else -> return null
                }
                child = parent
            }
            if (conditions.isEmpty()) return null

            fun isStarBrightnessVar(expr: com.github.javaparser.ast.expr.Expression): Boolean {
                if (isStarBrightnessCall(expr)) return true
                val name = (unwrap(expr) as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString ?: return false
                val mutated = body.findAll(com.github.javaparser.ast.expr.AssignExpr::class.java).any {
                    (it.target as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString == name
                } || body.findAll(com.github.javaparser.ast.expr.UnaryExpr::class.java).any {
                    (it.expression as? com.github.javaparser.ast.expr.NameExpr)?.nameAsString == name
                }
                if (mutated) return false
                for ((block, beforeStmt) in enclosingBlocks) {
                    val idx = block.statements.indexOfFirst { it === beforeStmt }
                    for (stmt in block.statements.subList(0, idx).asReversed()) {
                        val declExpr = (stmt as? com.github.javaparser.ast.stmt.ExpressionStmt)?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr ?: continue
                        val declarator = declExpr.variables.lastOrNull { it.nameAsString == name } ?: continue
                        return declarator.initializer.orElse(null)?.let(::isStarBrightnessCall) == true
                    }
                }
                return false
            }

            fun isStarPositiveGuard(expr: com.github.javaparser.ast.expr.Expression): Boolean {
                val binary = unwrap(expr) as? com.github.javaparser.ast.expr.BinaryExpr ?: return false
                return when (binary.operator) {
                    com.github.javaparser.ast.expr.BinaryExpr.Operator.GREATER -> isStarBrightnessVar(binary.left) && isZeroLiteral(binary.right)
                    com.github.javaparser.ast.expr.BinaryExpr.Operator.LESS -> isZeroLiteral(binary.left) && isStarBrightnessVar(binary.right)
                    else -> false
                }
            }

            fun splitAnd(expr: com.github.javaparser.ast.expr.Expression): List<com.github.javaparser.ast.expr.Expression> {
                val inner = unwrap(expr)
                return if (inner is com.github.javaparser.ast.expr.BinaryExpr && inner.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.AND) {
                    splitAnd(inner.left) + splitAnd(inner.right)
                } else listOf(inner)
            }

            val conjuncts = conditions.flatMap(::splitAnd)
            var hasStar = false
            for (c in conjuncts) {
                if (isStarPositiveGuard(c)) hasStar = true
                else if (!isShaderGuard(c)) return null
            }
            return if (hasStar) "starBrightnessPositive" else null
        }

        private fun foggy(start: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration, name: String): CustomEffects {
            var current: com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration? = start
            while (current != null) {
                VANILLA_CLASSES[current.qualifiedName]?.let { return CustomEffects(name, it, null) }
                val declaration = (current as? com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration)?.wrappedNode
                    ?: return CustomEffects(name, null, "${current.qualifiedName} is not project source")
                val method = declaration.methods.firstOrNull { it.nameAsString == "isFoggyAt" && it.parameters.size == 2 &&
                    it.parameters.all { parameter -> parameter.typeAsString == "int" } }
                if (method != null) return constantBody(declaration, method)?.let { CustomEffects(name, it, null) }
                    ?: staticLikeBody(declaration, method)?.let { CustomEffects(name, null, null, foggyBody = it) }
                    ?: CustomEffects(name, null, "${current.qualifiedName}#isFoggyAt reads more than a constant")
                current = runCatching { (current as com.github.javaparser.resolution.declarations.ResolvedClassDeclaration).superClass.orElse(null)
                    ?.typeDeclaration?.orElse(null) }.getOrNull()
            }
            return CustomEffects(name, null, "its isFoggyAt is not found")
        }

        private fun staticLikeBody(owner: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration,
                                   method: com.github.javaparser.ast.body.MethodDeclaration): FoggyBody? {
            val body = method.body.orElse(null) ?: return null
            if (body.findAll(com.github.javaparser.ast.expr.ThisExpr::class.java).isNotEmpty()) return null
            if (body.findAll(com.github.javaparser.ast.expr.SuperExpr::class.java).isNotEmpty()) return null
            if (body.findAll(com.github.javaparser.ast.expr.MethodCallExpr::class.java).any { !it.scope.isPresent }) return null
            val ownerMembers = (owner.fields.flatMap { it.variables }.map { it.nameAsString } +
                owner.methods.map { it.nameAsString }).toSet()
            val localNames = (method.parameters.map { it.nameAsString } +
                body.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).map { it.nameAsString } +
                body.findAll(com.github.javaparser.ast.expr.TypePatternExpr::class.java).map { it.nameAsString }).toSet()
            if (body.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).any {
                    it.nameAsString in ownerMembers && it.nameAsString !in localNames &&
                        it.parentNode.orElse(null).let { p -> p !is com.github.javaparser.ast.expr.MethodCallExpr || p.scope.orElse(null) === it }
                }) return null
            val unit = owner.findCompilationUnit().orElse(null) ?: return null
            val skippedImports = setOf(EFFECTS, "com.mojang.blaze3d.vertex.PoseStack")
            val bodyText = body.toString()
            val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString !in skippedImports }
                .map { it.nameAsString }
                .filter { imp -> Regex("\\b${Regex.escape(imp.substringAfterLast('.'))}\\b").containsMatchIn(bodyText) }
                .toSet()
            return FoggyBody(method.getParameter(0).nameAsString to method.getParameter(1).nameAsString, bodyText, imports)
        }

        private fun constantBody(owner: com.github.javaparser.ast.body.ClassOrInterfaceDeclaration, method: com.github.javaparser.ast.body.MethodDeclaration): Boolean? {
            val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? com.github.javaparser.ast.stmt.ReturnStmt)?.expression?.orElse(null) ?: return null
            if (returned is com.github.javaparser.ast.expr.BooleanLiteralExpr) return returned.value
            val delegate = returned as? com.github.javaparser.ast.expr.MethodCallExpr ?: return null
            if (delegate.nameAsString != "isFoggyAt" || delegate.arguments.size != 2) return null
            val field = when (val scope = delegate.scope.orElse(null)) {
                is com.github.javaparser.ast.expr.NameExpr -> scope.nameAsString
                is com.github.javaparser.ast.expr.FieldAccessExpr -> scope.nameAsString.takeIf { scope.scope is com.github.javaparser.ast.expr.ThisExpr }
                else -> null
            } ?: return null
            // A final field of this class: no other assignment, and no local or parameter of that name in the method.
            if (method.parameters.any { it.nameAsString == field } ||
                method.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == field }) return null
            val declarator = owner.fields.filter { it.isFinal }.flatMap { it.variables }.singleOrNull { it.nameAsString == field } ?: return null
            val creation = declarator.initializer.orElse(null) as? com.github.javaparser.ast.expr.ObjectCreationExpr ?: return null
            if (creation.anonymousClassBody.isPresent) return null
            val type = runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() ?: return null
            return VANILLA_CLASSES[type]
        }
    }
}
