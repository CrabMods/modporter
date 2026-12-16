package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.ConstPool
import javassist.bytecode.Opcode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.DataInputStream
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

/**
 * Migrates Forge 1.16.5 resource pack metadata (`pack_format` 6 -> 8, `forge:data_pack_format` 9)
 * and 1.16.5 data JSON schemas (loot tables, worldgen, tags) to Forge 1.18.2.
 */
internal class Forge1165To1182ResourcePass(
    private val sdkContext: Forge1165SdkContext,
) : ProjectScopedPass {
    override val name = "Forge 1.16.5 -> 1.18.2 Resource & Data JSON Migration"
    override val order = 20
    internal data class RecipeSerializerSchema(
        val name: String,
        val jsonObjectArrayValueKeys: Set<String> = emptySet(),
    )

    companion object {
        const val RULE_PACK_MCMETA = "forge1165-1182.pack-mcmeta"
        const val RULE_LOOT_JSON = "forge1165-1182.loot-json"
        const val RULE_WORLDGEN_JSON = "forge1165-1182.worldgen-json"
        const val RULE_RECIPE_JSON = "forge1165-1182.recipe-json"
        const val RULE_PATCHOULI_BOOK_JSON = "forge1165-1182.patchouli-book-json"
        const val RULE_COREMOD_JS = "forge1165-1182.coremod-js"
        private val prettyJson = Json { prettyPrint = true }

        internal fun migratePatchouliBookJson(source: String, relDataPath: String): String {
            val normalized = relDataPath.replace('\\', '/').trimStart('/')
            if ("/patchouli_books/" !in "/$normalized") return source
            val namespace = normalized.substringBefore('/')
            if (namespace.isBlank() || namespace == normalized) return source
            val targetKey = when {
                "/entries/" in "/$normalized" -> "category"
                "/categories/" in "/$normalized" -> "parent"
                else -> return source
            }
            val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull() ?: return source
            val value = (parsed[targetKey] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return source
            if (value.isBlank() || ':' in value) return source
            val updatedMap = LinkedHashMap<String, JsonElement>(parsed)
            updatedMap[targetKey] = JsonPrimitive("$namespace:$value")
            return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updatedMap)) + "\n"
        }

        internal fun migrateRecipeJson(
            source: String,
            schemas: Map<String, Map<String, RecipeSerializerSchema>>,
            ownModIds: Set<String> = emptySet(),
        ): String {
            val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull() ?: return source
            val typeStr = (parsed["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return source
            if (':' !in typeStr) return source
            val ns = typeStr.substringBefore(':')
            val path = typeStr.substringAfter(':')
            val nsSchemas = schemas[ns].orEmpty()

            val updatedMap = LinkedHashMap<String, JsonElement>(parsed)
            var changed = false

            if (nsSchemas.isNotEmpty()) {
                var targetSchema: RecipeSerializerSchema? = null
                var newType: String? = null
                if (path in nsSchemas) {
                    targetSchema = nsSchemas.getValue(path)
                } else {
                    val stems = path.split('_', '-', '/').filter { it.length >= 4 }
                    val matches = nsSchemas.keys.filter { cand -> stems.any { stem -> stem in cand } }
                    if (matches.size == 1) {
                        val matchedKey = matches.single()
                        targetSchema = nsSchemas.getValue(matchedKey)
                        newType = "$ns:$matchedKey"
                    }
                }
                if (targetSchema != null) {
                    if (newType != null) {
                        updatedMap["type"] = JsonPrimitive(newType)
                        changed = true
                    }
                    for (objKey in targetSchema.jsonObjectArrayValueKeys) {
                        val subObj = updatedMap[objKey] as? JsonObject ?: continue
                        if (subObj.values.any { it is JsonPrimitive && it.isString }) {
                            val newSub = LinkedHashMap<String, JsonElement>(subObj.size)
                            for ((k, v) in subObj) {
                                newSub[k] = if (v is JsonPrimitive && v.isString) JsonArray(listOf(v)) else v
                            }
                            updatedMap[objKey] = JsonObject(newSub)
                            changed = true
                        }
                    }
                }
            }

            if (ns !in setOf("minecraft", "forge") && ns !in ownModIds && ns !in schemas.keys && ownModIds.isNotEmpty()) {
                val condObj = JsonObject(
                    mapOf(
                        "type" to JsonPrimitive("forge:mod_loaded"),
                        "modid" to JsonPrimitive(ns),
                    )
                )
                val existingConds = updatedMap["conditions"]
                if (existingConds == null) {
                    updatedMap["conditions"] = JsonArray(listOf(condObj))
                    changed = true
                } else if (existingConds is JsonArray) {
                    val alreadyHas = existingConds.any { el ->
                        val o = el as? JsonObject ?: return@any false
                        (o["type"] as? JsonPrimitive)?.content == "forge:mod_loaded" &&
                            (o["modid"] as? JsonPrimitive)?.content == ns
                    }
                    if (!alreadyHas) {
                        updatedMap["conditions"] = JsonArray(existingConds + condObj)
                        changed = true
                    }
                }
            }

            if (!changed) return source
            return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(updatedMap)) + "\n"
        }
    }

    override val registeredRuleIds = setOf(
        RULE_PACK_MCMETA,
        RULE_LOOT_JSON,
        RULE_WORLDGEN_JSON,
        RULE_RECIPE_JSON,
        RULE_PATCHOULI_BOOK_JSON,
        RULE_COREMOD_JS,
    )

    private val catalogRecipeSerializers: Map<String, Map<String, RecipeSerializerSchema>> by lazy {
        val targetIndex = sdkContext.targetIndex ?: return@lazy emptyMap()
        val byNs = LinkedHashMap<String, MutableMap<String, RecipeSerializerSchema>>()
        val recipeSigRegex = Regex("""RecipeSerializer<L([^;<>]+);""")
        val innerClassRegex = Regex("""L([^;<>]+);""")
        for (cand in sdkContext.verifiedCandidates) {
            val file = cand.artifact.toFile()
            if (!file.isFile) continue
            val prefixes = cand.entry.packagePrefixes.ifEmpty {
                listOf(cand.entry.sourceModule.substringBefore(':').substringBeforeLast('.', "") + ".")
            }.filter { it.isNotBlank() && it != "." }
            val classes = prefixes.flatMap { targetIndex.classesUnderPrefix(it) }.distinct()
            ZipFile(file).use { zip ->
                val modId = runCatching {
                    val entry = zip.getEntry("META-INF/mods.toml") ?: return@runCatching null
                    val text = zip.getInputStream(entry).bufferedReader(UTF_8).readText()
                    var inMods = false
                    for (line in text.lines()) {
                        val trimmed = line.trim()
                        if (trimmed.startsWith("[[")) {
                            inMods = trimmed == "[[mods]]"
                        } else if (inMods) {
                            Regex("""^modId\s*=\s*["']([^"']+)["']""").find(trimmed)?.let {
                                return@runCatching it.groupValues[1]
                            }
                        }
                    }
                    null
                }.getOrNull() ?: return@use

                val map = byNs.getOrPut(modId) { linkedMapOf() }
                val zipEntries = zip.entries()
                while (zipEntries.hasMoreElements()) {
                    val ze = zipEntries.nextElement()
                    if (ze.isDirectory) continue
                    val entryName = ze.name
                    if (entryName.startsWith("data/") && "/recipes/" in entryName && entryName.endsWith(".json")) {
                        val parsed = runCatching {
                            zip.getInputStream(ze).bufferedReader(UTF_8).use {
                                Json.parseToJsonElement(it.readText()) as? JsonObject
                            }
                        }.getOrNull() ?: continue
                        val typeStr = (parsed["type"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
                        if (':' !in typeStr) continue
                        val rNs = typeStr.substringBefore(':')
                        val rPath = typeStr.substringAfter(':')
                        if (rNs == modId) {
                            map.putIfAbsent(rPath, RecipeSerializerSchema(rPath))
                        }
                    }
                }

                for (cls in classes) {
                    val matchingFields = targetIndex.declaredFields(cls).filter { field ->
                        if (!field.isStatic) return@filter false
                        val sig = field.signature ?: field.desc
                        "RecipeSerializer" in sig || innerClassRegex.findAll(sig).any { m ->
                            val fqn = m.groupValues[1].replace('/', '.')
                            fqn != "net.minecraftforge.registries.RegistryObject" &&
                                targetIndex.has(fqn) &&
                                targetIndex.isSubtype(fqn, "net.minecraft.world.item.crafting.RecipeSerializer")
                        }
                    }
                    if (matchingFields.isEmpty()) continue
                    val registeredNames = extractStaticFieldRegisterNames(zip, cls)
                    for (field in matchingFields) {
                        val sig = field.signature ?: field.desc
                        val serializerName = registeredNames[field.name]
                            ?: field.name.takeIf { it == it.uppercase() && it.any(Char::isLetter) }?.lowercase()
                            ?: continue
                        val recipeInternal = recipeSigRegex.find(sig)?.groupValues?.get(1)
                        val serializerClasses = if (recipeInternal != null) {
                            val byFromJson = classes.filter { candidateCls ->
                                targetIndex.declaredMethods(candidateCls).any { m ->
                                    m.name == "fromJson" &&
                                        m.params == "(Lnet/minecraft/resources/ResourceLocation;Lcom/google/gson/JsonObject;)" &&
                                        m.returnType == "L$recipeInternal;"
                                }
                            }
                            byFromJson.ifEmpty {
                                listOf("${recipeInternal.replace('/', '.')}\$Serializer").filter { targetIndex.has(it) }
                            }
                        } else {
                            val rawDesc = field.desc
                            val fromRaw = if (rawDesc.startsWith("L") && rawDesc.endsWith(";")) {
                                val rawCls = rawDesc.substring(1, rawDesc.length - 1).replace('/', '.')
                                if (targetIndex.declaredMethods(rawCls).any { m ->
                                        m.name == "fromJson" &&
                                            m.params == "(Lnet/minecraft/resources/ResourceLocation;Lcom/google/gson/JsonObject;)"
                                    }
                                ) {
                                    listOf(rawCls)
                                } else {
                                    emptyList()
                                }
                            } else {
                                emptyList()
                            }
                            fromRaw.ifEmpty {
                                innerClassRegex.findAll(sig)
                                    .map { it.groupValues[1].replace('/', '.') }
                                    .filter { fqn ->
                                        fqn != "net.minecraftforge.registries.RegistryObject" &&
                                            targetIndex.has(fqn) &&
                                            targetIndex.isSubtype(fqn, "net.minecraft.world.item.crafting.RecipeSerializer") &&
                                            targetIndex.declaredMethods(fqn).any { m ->
                                                m.name == "fromJson" &&
                                                    m.params == "(Lnet/minecraft/resources/ResourceLocation;Lcom/google/gson/JsonObject;)"
                                            }
                                    }
                                    .distinct()
                                    .toList()
                            }
                        }
                        val arrayKeys = linkedSetOf<String>()
                        for (serializerCls in serializerClasses) {
                            arrayKeys += extractJsonObjectArrayValueKeys(zip, serializerCls)
                        }
                        val prev = map[serializerName]
                        map[serializerName] = RecipeSerializerSchema(
                            serializerName,
                            (prev?.jsonObjectArrayValueKeys ?: emptySet()) + arrayKeys,
                        )
                    }
                }
            }
        }
        byNs
    }

    internal fun extractStaticFieldRegisterNames(zip: ZipFile, className: String): Map<String, String> = runCatching {
        val entry = zip.getEntry("${className.replace('.', '/')}.class") ?: return@runCatching emptyMap()
        val cf = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
        val cp = cf.constPool
        val clinit = cf.methods.firstOrNull { it.name == "<clinit>" } ?: return@runCatching emptyMap()
        val codeAttr = clinit.codeAttribute ?: return@runCatching emptyMap()
        val iter = codeAttr.iterator()
        val out = linkedMapOf<String, String>()
        var lastString: String? = null
        var pendingRegisteredName: String? = null
        while (iter.hasNext()) {
            val pos = iter.next()
            val op = iter.byteAt(pos)
            when (op) {
                Opcode.LDC -> {
                    val idx = iter.byteAt(pos + 1)
                    if (cp.getTag(idx) == ConstPool.CONST_String) {
                        lastString = cp.getStringInfo(idx)
                    }
                }
                Opcode.LDC_W -> {
                    val idx = iter.u16bitAt(pos + 1)
                    if (cp.getTag(idx) == ConstPool.CONST_String) {
                        lastString = cp.getStringInfo(idx)
                    }
                }
                Opcode.INVOKEVIRTUAL, Opcode.INVOKEINTERFACE, Opcode.INVOKESTATIC -> {
                    val idx = iter.u16bitAt(pos + 1)
                    val (mName, mDesc) = if (op == Opcode.INVOKEINTERFACE) {
                        cp.getInterfaceMethodrefName(idx) to cp.getInterfaceMethodrefType(idx)
                    } else {
                        cp.getMethodrefName(idx) to cp.getMethodrefType(idx)
                    }
                    if (
                        mName.startsWith("register") &&
                        mDesc.startsWith("(Ljava/lang/String;") &&
                        mDesc.indexOf("Ljava/lang/String;", 1) < 0 &&
                        lastString != null
                    ) {
                        pendingRegisteredName = lastString
                    }
                }
                Opcode.PUTSTATIC -> {
                    val idx = iter.u16bitAt(pos + 1)
                    val fName = cp.getFieldrefName(idx)
                    if (pendingRegisteredName != null) {
                        out[fName] = pendingRegisteredName
                    }
                    pendingRegisteredName = null
                    lastString = null
                }
            }
        }
        out
    }.getOrDefault(emptyMap())

    internal fun extractJsonObjectArrayValueKeys(zip: ZipFile, className: String): Set<String> = runCatching {
        val entry = zip.getEntry("${className.replace('.', '/')}.class") ?: return@runCatching emptySet()
        val cf = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
        val cp = cf.constPool
        val keys = linkedSetOf<String>()
        for (method in cf.methods) {
            if (method.name != "fromJson") continue
            if (!method.descriptor.startsWith("(Lnet/minecraft/resources/ResourceLocation;Lcom/google/gson/JsonObject;)")) continue
            if ((method.accessFlags and AccessFlag.BRIDGE) != 0) continue
            val codeAttr = method.codeAttribute ?: continue
            val iter = codeAttr.iterator()
            var lastString: String? = null
            var currentObjKey: String? = null
            while (iter.hasNext()) {
                val pos = iter.next()
                when (iter.byteAt(pos)) {
                    Opcode.LDC -> {
                        val idx = iter.byteAt(pos + 1)
                        if (cp.getTag(idx) == ConstPool.CONST_String) {
                            lastString = cp.getStringInfo(idx)
                        }
                    }
                    Opcode.LDC_W -> {
                        val idx = iter.u16bitAt(pos + 1)
                        if (cp.getTag(idx) == ConstPool.CONST_String) {
                            lastString = cp.getStringInfo(idx)
                        }
                    }
                    Opcode.INVOKEVIRTUAL, Opcode.INVOKESTATIC -> {
                        val idx = iter.u16bitAt(pos + 1)
                        val owner = cp.getMethodrefClassName(idx)
                        val mName = cp.getMethodrefName(idx)
                        val mDesc = cp.getMethodrefType(idx)
                        if (mName == "getAsJsonObject" && ("JsonObject" in owner || "GsonHelper" in owner) && "Ljava/lang/String;" in mDesc) {
                            currentObjKey = lastString
                        } else if ((mName == "getAsJsonArray" || mName == "convertToJsonArray") && currentObjKey != null) {
                            keys += currentObjKey
                        }
                    }
                }
            }
        }
        keys
    }.getOrDefault(emptySet())

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, apply: Boolean): PassResult {
        if (sdkContext.sdkPair == null) {
            return PassResult(name, emptyList(), registeredRuleIds = registeredRuleIds)
        }
        val changes = mutableListOf<Change>()
        val roots = Forge1165JavaLayout.resourceRoots(project)
        val ownModIds = linkedSetOf<String>()
        sdkContext.detectModId(project)?.takeIf { it.isNotBlank() }?.let { ownModIds += it }
        for (root in roots) {
            val modsToml = root.resolve("META-INF/mods.toml")
            if (Files.isRegularFile(modsToml)) {
                var inMods = false
                for (line in Files.readString(modsToml, UTF_8).lines()) {
                    val trimmed = line.trim()
                    if (trimmed.startsWith("[[")) {
                        inMods = trimmed == "[[mods]]"
                    } else if (inMods) {
                        Regex("""^modId\s*=\s*["']([^"']+)["']""").find(trimmed)?.groupValues?.get(1)?.takeIf { it.isNotBlank() }?.let {
                            ownModIds += it
                        }
                    }
                }
            }
        }

        for (root in roots) {
            val mcmeta = root.resolve("pack.mcmeta")
            if (Files.isRegularFile(mcmeta)) {
                val before = Files.readString(mcmeta, UTF_8)
                val after = rewritePackMcmeta(before)
                if (after != before) {
                    changes += Change(project.relativize(mcmeta), 1, "Update pack.mcmeta to resource pack_format 8 and data pack format 9",
                        "6", "8 / 9", Confidence.HIGH, RULE_PACK_MCMETA)
                    if (apply) Files.writeString(mcmeta, after, UTF_8)
                }
            }

            val coremodsJson = root.resolve("META-INF/coremods.json")
            if (Files.isRegularFile(coremodsJson)) {
                val cmObj = runCatching { Json.parseToJsonElement(Files.readString(coremodsJson, UTF_8)) as? JsonObject }.getOrNull()
                val jsPaths = cmObj?.values?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.orEmpty()
                for (relJs in jsPaths) {
                    val jsFile = root.resolve(relJs).normalize()
                    if (!Files.isRegularFile(jsFile)) continue
                    val before = Files.readString(jsFile, UTF_8)
                    val after = migrateCoreModJs(
                        before,
                        sdkContext.mappings,
                        sdkContext.targetIndex,
                        sdkContext.sdkPair?.source,
                        sdkContext.sdkPair?.target,
                    )
                    if (after != before) {
                        changes += Change(project.relativize(jsFile), 1, "Remap Forge JS CoreMod targets, SRG members, descriptors & add null guards for 1.18.2",
                            "1.16.5 CoreMod", "1.18.2 CoreMod", Confidence.HIGH, RULE_COREMOD_JS)
                        if (apply) Files.writeString(jsFile, after, UTF_8)
                    }
                }
            }

            val dataDir = root.resolve("data")
            if (Files.isDirectory(dataDir)) {
                Files.walk(dataDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".json") }
                        .sorted()
                        .forEach { file ->
                            val rel = dataDir.relativize(file).toString().replace('\\', '/')
                            val before = Files.readString(file, UTF_8)
                            var after = before
                            if ("/loot_tables/" in "/$rel") {
                                val updated = migrateLootTableJson(after)
                                if (updated != after) {
                                    changes += Change(project.relativize(file), 1, "Update 1.16.5 loot table JSON schema to 1.18.2",
                                        "1.16.5 loot", "1.18.2 loot", Confidence.HIGH, RULE_LOOT_JSON)
                                    after = updated
                                }
                            }
                            if ("/worldgen/" in "/$rel" || "/dimension_type/" in "/$rel") {
                                val updated = migrateWorldgenJson(after)
                                if (updated != after) {
                                    changes += Change(project.relativize(file), 1, "Update 1.16.5 worldgen/dimension_type JSON for 1.18.2",
                                        "1.16.5 worldgen", "1.18.2 worldgen", Confidence.HIGH, RULE_WORLDGEN_JSON)
                                    after = updated
                                }
                            }
                            if ("/recipes/" in "/$rel") {
                                val updated = migrateRecipeJson(after, ownModIds)
                                if (updated != after) {
                                    changes += Change(project.relativize(file), 1, "Update external recipe serializer schema or add forge:mod_loaded condition for 1.18.2",
                                        "1.16.5 recipe", "1.18.2 recipe", Confidence.HIGH, RULE_RECIPE_JSON)
                                    after = updated
                                }
                            }
                            if ("/patchouli_books/" in "/$rel") {
                                val updated = migratePatchouliBookJson(after, rel)
                                if (updated != after) {
                                    changes += Change(project.relativize(file), 1, "Qualify Patchouli book category/parent ResourceLocation with book namespace for 1.18.2",
                                        "unqualified", "namespaced", Confidence.HIGH, RULE_PATCHOULI_BOOK_JSON)
                                    after = updated
                                }
                            }
                            if (apply && after != before) {
                                Files.writeString(file, after, UTF_8)
                            }
                        }
                }
            }
        }
        return PassResult(name, changes, registeredRuleIds = registeredRuleIds)
    }

    internal fun rewritePackMcmeta(source: String): String {
        val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull() ?: return source
        val pack = parsed["pack"] as? JsonObject ?: return source
        val newPack = LinkedHashMap<String, JsonElement>(pack)
        var changed = false
        val pf = (pack["pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        if (pf == null || pf < 8) {
            newPack["pack_format"] = JsonPrimitive(8)
            changed = true
        }
        val rf = (pack["forge:resource_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        if (rf != null && rf < 8) {
            newPack["forge:resource_pack_format"] = JsonPrimitive(8)
            changed = true
        }
        val df = (pack["forge:data_pack_format"] as? JsonPrimitive)?.content?.toIntOrNull()
        if (df == null || df < 9) {
            newPack["forge:data_pack_format"] = JsonPrimitive(9)
            changed = true
        }
        if (!changed) return source
        val updated = JsonObject(parsed + ("pack" to JsonObject(newPack)))
        return prettyJson.encodeToString(JsonObject.serializer(), updated) + "\n"
    }

    private fun migrateLootTableJson(source: String): String {
        // Normalize 1.16.5 copy_nbt source string -> 1.18.2 object or valid form if needed; keep valid JSON intact
        val parsed = runCatching { Json.parseToJsonElement(source) }.getOrNull() ?: return source
        var modified = false
        fun transform(el: JsonElement): JsonElement = when (el) {
            is JsonArray -> JsonArray(el.map(::transform))
            is JsonObject -> {
                val map = LinkedHashMap<String, JsonElement>()
                for ((k, v) in el) {
                    map[k] = transform(v)
                }
                val fn = (map["function"] as? JsonPrimitive)?.content
                if (fn == "minecraft:copy_nbt" || fn == "copy_nbt") {
                    val src = map["source"]
                    if (src is JsonPrimitive && src.isString) {
                        modified = true
                        map["source"] = JsonObject(mapOf("type" to JsonPrimitive("minecraft:context"), "target" to src))
                    }
                }
                JsonObject(map)
            }
            else -> el
        }
        val result = transform(parsed)
        return if (modified) prettyJson.encodeToString(JsonElement.serializer(), result) + "\n" else source
    }

    private fun migrateWorldgenJson(source: String): String {
        val parsed = runCatching { Json.parseToJsonElement(source) as? JsonObject }.getOrNull() ?: return source
        // 1. dimension_type requires min_y, height (multiple of 16 >= logical_height), and #-prefixed infiniburn tag
        if ("logical_height" in parsed || "infiniburn" in parsed) {
            val map = LinkedHashMap<String, JsonElement>(parsed)
            var changed = false
            if ("min_y" !in map) {
                map["min_y"] = JsonPrimitive(0)
                changed = true
            }
            if ("height" !in map) {
                val lh = (map["logical_height"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 256
                val h = if (lh <= 256) 256 else ((lh + 15) / 16) * 16
                map["height"] = JsonPrimitive(h)
                changed = true
            }
            val inf = (map["infiniburn"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (!inf.isNullOrBlank() && !inf.startsWith("#")) {
                map["infiniburn"] = JsonPrimitive("#$inf")
                changed = true
            }
            if (changed) {
                return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(map)) + "\n"
            }
            return source
        }
        // 2. worldgen/noise_settings: add 1.18.2 NoiseSettings fields (min_y, terrain_shaper), noise_router, surface_rule & remove 1.16 keys
        val noiseObj = parsed["noise"] as? JsonObject
        if (noiseObj != null && "default_block" in parsed && ("noise_router" !in parsed || "surface_rule" !in parsed)) {
            val map = LinkedHashMap<String, JsonElement>(parsed)
            val seaLevel = (parsed["sea_level"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 63
            val noiseMap = LinkedHashMap<String, JsonElement>(noiseObj)
            val minY = (noiseMap["min_y"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0
            if ("min_y" !in noiseMap) noiseMap["min_y"] = JsonPrimitive(minY)
            if ("height" !in noiseMap) noiseMap["height"] = JsonPrimitive(256)
            noiseMap.remove("random_density_offset")
            noiseMap.remove("density_factor")
            noiseMap.remove("density_offset")
            noiseMap.remove("simplex_surface_noise")
            if ("terrain_shaper" !in noiseMap) {
                noiseMap["terrain_shaper"] = JsonObject(
                    mapOf(
                        "offset" to JsonPrimitive(0.0),
                        "factor" to JsonPrimitive(1.0),
                        "jaggedness" to JsonPrimitive(0.0),
                    )
                )
            }
            map["noise"] = JsonObject(noiseMap)
            map.remove("bedrock_roof_position")
            map.remove("bedrock_floor_position")
            map.remove("structures")
            if ("aquifers_enabled" !in map) map["aquifers_enabled"] = JsonPrimitive(false)
            if ("ore_veins_enabled" !in map) map["ore_veins_enabled"] = JsonPrimitive(false)
            if ("legacy_random_source" !in map) map["legacy_random_source"] = JsonPrimitive(true)
            if ("noise_router" !in map) {
                val finalDensity = JsonObject(
                    mapOf(
                        "type" to JsonPrimitive("minecraft:y_clamped_gradient"),
                        "from_y" to JsonPrimitive(minY),
                        "to_y" to JsonPrimitive(seaLevel + 24),
                        "from_value" to JsonPrimitive(1.0),
                        "to_value" to JsonPrimitive(-1.0),
                    )
                )
                val routerMap = linkedMapOf<String, JsonElement>(
                    "barrier" to JsonPrimitive(0.0),
                    "fluid_level_floodedness" to JsonPrimitive(0.0),
                    "fluid_level_spread" to JsonPrimitive(0.0),
                    "lava" to JsonPrimitive(0.0),
                    "temperature" to JsonPrimitive(0.0),
                    "vegetation" to JsonPrimitive(0.0),
                    "continents" to JsonPrimitive(0.0),
                    "erosion" to JsonPrimitive(0.0),
                    "depth" to JsonPrimitive(0.0),
                    "ridges" to JsonPrimitive(0.0),
                    "initial_density_without_jaggedness" to finalDensity,
                    "final_density" to finalDensity,
                    "vein_toggle" to JsonPrimitive(0.0),
                    "vein_ridged" to JsonPrimitive(0.0),
                    "vein_gap" to JsonPrimitive(0.0),
                )
                map["noise_router"] = JsonObject(routerMap)
            }
            if ("surface_rule" !in map) {
                val defBlock = parsed["default_block"]!!
                map["surface_rule"] = JsonObject(
                    mapOf(
                        "type" to JsonPrimitive("minecraft:block"),
                        "result_state" to defBlock,
                    )
                )
            }
            return prettyJson.encodeToString(JsonObject.serializer(), JsonObject(map)) + "\n"
        }
        return source
    }

    private fun migrateRecipeJson(source: String, ownModIds: Set<String> = emptySet()): String =
        Companion.migrateRecipeJson(source, catalogRecipeSerializers, ownModIds)

    internal fun migrateCoreModJs(
        source: String,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex?,
        sourceJar: Path? = null,
        targetJar: Path? = null,
    ): String {
        val nl = if ("\r\n" in source) "\r\n" else "\n"
        val rawLines = source.lines()

        data class CoreModTargetSpec(
            val oldClass: String,
            val oldMethod: String?,
            val oldDesc: String?,
            val targetCls: String,
            val newMojName: String?,
            val newDesc: String?,
        )

        // First pass: collect target class and enclosing target method metadata per line
        val targetSpecByLine = arrayOfNulls<CoreModTargetSpec>(rawLines.size)
        var currentSpec: CoreModTargetSpec? = null
        val classRegex = Regex("""["']class["']\s*:\s*["']([^"']+)["']""")
        val methodNameRegex = Regex("""["']methodName["']\s*:\s*['"]([^'"]+)['"]""")
        val methodDescRegex = Regex("""["']methodDesc["']\s*:\s*['"]([^'"]+)['"]""")
        for (idx in rawLines.indices) {
            val cm = classRegex.find(rawLines[idx])
            if (cm != null) {
                val oldCls = cm.groupValues[1]
                val targetCls = mappings.mapClassName(oldCls, targetIndex)
                var oldMethod: String? = null
                var oldDesc: String? = null
                for (w in (idx - 4).coerceAtLeast(0)..(idx + 5).coerceAtMost(rawLines.lastIndex)) {
                    if (w != idx && classRegex.containsMatchIn(rawLines[w])) break
                    if (oldMethod == null) oldMethod = methodNameRegex.find(rawLines[w])?.groupValues?.get(1)
                    if (oldDesc == null) oldDesc = methodDescRegex.find(rawLines[w])?.groupValues?.get(1)
                }
                val newDescGuess = oldDesc?.let { mappings.remapJvmDescriptor(it, targetIndex) }
                val (newMojName, newDesc) = if (oldMethod != null && newDescGuess != null && targetIndex != null) {
                    val arity = Forge1165SdkIndex.descriptorArity(newDescGuess)
                    val cands = mappings.mapMethod(targetCls, oldMethod, arity, targetIndex)
                    val chosen = cands.firstOrNull { it.desc == newDescGuess } ?: cands.singleOrNull()
                    (chosen?.mojName ?: oldMethod) to (chosen?.desc ?: newDescGuess)
                } else {
                    oldMethod to newDescGuess
                }
                currentSpec = CoreModTargetSpec(oldCls, oldMethod, oldDesc, targetCls, newMojName, newDesc)
            }
            targetSpecByLine[idx] = currentSpec
        }

        val slotRemapCache = HashMap<CoreModTargetSpec, Map<Pair<Char, Int>, Int>>()

        // Collect paired methodName / methodDesc near each other for accurate SRG resolution
        val outLines = ArrayList<String>(rawLines.size + 8)
        var i = 0
        while (i < rawLines.size) {
            var line = rawLines[i]
            val spec = targetSpecByLine[i]
            val targetCls = spec?.targetCls

            // 1. Remap "class": "net.minecraft...."
            line = Regex("""(["']class["']\s*:\s*)(['"])([^'"]+)\2""").replace(line) { m ->
                val q = m.groupValues[2]
                val mapped = mappings.mapClassName(m.groupValues[3], targetIndex)
                "${m.groupValues[1]}$q$mapped$q"
            }

            // 2. Remap "methodName": "func_..." using sibling "methodDesc" on adjacent lines
            val mNameMatch = Regex("""(["']methodName["']\s*:\s*)(['"])([^'"]+)\2""").find(line)
            if (mNameMatch != null) {
                val oldName = mNameMatch.groupValues[3]
                val nearbyDesc = (-2..2).firstNotNullOfOrNull { off ->
                    val idx = i + off
                    if (idx in rawLines.indices) {
                        methodDescRegex.find(rawLines[idx])?.groupValues?.get(1)
                    } else null
                }
                val newDesc = nearbyDesc?.let { mappings.remapJvmDescriptor(it, targetIndex) }
                val newSrg = if (targetCls != null && targetIndex != null && newDesc != null) {
                    val arity = Forge1165SdkIndex.descriptorArity(newDesc)
                    val cands = mappings.mapMethod(targetCls, oldName, arity, targetIndex)
                    val exact = cands.firstOrNull { it.desc == newDesc } ?: cands.singleOrNull()
                    exact?.srgName ?: mappings.remapSrgMethod(oldName, targetCls, arity, targetIndex)
                } else {
                    mappings.remapSrgMethod(oldName, targetCls, null, targetIndex)
                }
                if (newSrg != null && newSrg != oldName) {
                    val q = mNameMatch.groupValues[2]
                    line = line.replaceFirst(mNameMatch.value, "${mNameMatch.groupValues[1]}$q$newSrg$q")
                }
            }

            // 3. Remap "methodDesc": "(L...;)..."
            line = Regex("""(["']methodDesc["']\s*:\s*)(['"])([^'"]+)\2""").replace(line) { m ->
                val q = m.groupValues[2]
                val rawDesc = m.groupValues[3]
                val oldNameNear = (-2..2).firstNotNullOfOrNull { off ->
                    val idx = i + off
                    if (idx in rawLines.indices) {
                        methodNameRegex.find(rawLines[idx])?.groupValues?.get(1)
                    } else null
                }
                val remappedDesc = mappings.remapJvmDescriptor(rawDesc, targetIndex)
                val finalDesc = if (oldNameNear != null && targetCls != null && targetIndex != null) {
                    val arity = Forge1165SdkIndex.descriptorArity(remappedDesc)
                    val cands = mappings.mapMethod(targetCls, oldNameNear, arity, targetIndex)
                    (cands.firstOrNull { it.desc == remappedDesc } ?: cands.singleOrNull())?.desc ?: remappedDesc
                } else {
                    remappedDesc
                }
                "${m.groupValues[1]}$q$finalDesc$q"
            }

            // 4. Remap ASMAPI.mapMethod("func_...") using optional owner literal on same line
            line = Regex("""ASMAPI\.mapMethod\(\s*(['"])(func_[^'"]+)\1\s*\)""").replace(line) { m ->
                val q = m.groupValues[1]
                val oldSrg = m.groupValues[2]
                val ownerInLine = Regex("""['"]((?:net|com)/[^'"]+)['"]""").find(line)?.groupValues?.get(1)?.let {
                    mappings.mapClassName(it.replace('/', '.'), targetIndex)
                }
                val newSrg = mappings.remapSrgMethod(oldSrg, ownerInLine, null, targetIndex) ?: oldSrg
                "ASMAPI.mapMethod($q$newSrg$q)"
            }

            // 5. Remap ASMAPI.mapField("field_...") using optional owner literal on same line
            line = Regex("""ASMAPI\.mapField\(\s*(['"])(field_[^'"]+)\1\s*\)""").replace(line) { m ->
                val q = m.groupValues[1]
                val oldSrg = m.groupValues[2]
                val ownerInLine = Regex("""['"]((?:net|com)/[^'"]+)['"]""").find(line)?.groupValues?.get(1)?.let {
                    mappings.mapClassName(it.replace('/', '.'), targetIndex)
                }
                val newSrg = mappings.remapSrgField(oldSrg, ownerInLine, targetIndex) ?: oldSrg
                "ASMAPI.mapField($q$newSrg$q)"
            }

            // 6. Remap descriptor string literals "(L...;)..." and "Lnet/minecraft/...;"
            line = Regex("""(['"])((?:\([^'"]*\)|L(?:net/minecraft|com/mojang|net/minecraftforge)/[^'"]+;)[^'"]*)\1""").replace(line) { m ->
                val q = m.groupValues[1]
                val remapped = mappings.remapJvmDescriptor(m.groupValues[2], targetIndex)
                "$q$remapped$q"
            }

            // 7. Remap internal slash class names inside string literals "net/minecraft/..." / "com/mojang/..." / "net/minecraftforge/..."
            line = Regex("""(['"])((?:net/minecraft|com/mojang|net/minecraftforge)/[A-Za-z0-9_/${'$'}]+)\1""").replace(line) { m ->
                val q = m.groupValues[1]
                val oldDot = m.groupValues[2].replace('/', '.')
                val mappedSlash = mappings.mapClassName(oldDot, targetIndex).replace('.', '/')
                "$q$mappedSlash$q"
            }

            // 7b. Remap non-parameter local variable slots in VarInsnNode when target method locals shifted between 1.16.5 and 1.18.2
            if (spec != null && spec.oldMethod != null && spec.oldDesc != null &&
                spec.newMojName != null && spec.newDesc != null &&
                targetIndex != null && sourceJar != null && targetJar != null &&
                "VarInsnNode" in line
            ) {
                val slotRemap = slotRemapCache.getOrPut(spec) {
                    computeCoreModLocalSlotRemap(
                        oldClass = spec.oldClass,
                        oldMethod = spec.oldMethod,
                        oldDesc = spec.oldDesc,
                        targetCls = spec.targetCls,
                        newMojName = spec.newMojName,
                        newDesc = spec.newDesc,
                        mappings = mappings,
                        targetIndex = targetIndex,
                        sourceJar = sourceJar,
                        targetJar = targetJar,
                    )
                }
                if (slotRemap.isNotEmpty()) {
                    line = Regex("""(new\s+VarInsnNode\s*\(\s*(?:ASMAPI\.)?Opcodes\.(I|F|D|L|A)(?:LOAD|STORE)\s*,\s*)(\d+)(\s*\))""").replace(line) { m ->
                        val cat = if (m.groupValues[2] == "L") 'J' else m.groupValues[2][0]
                        val oldSlot = m.groupValues[3].toIntOrNull()
                        val mappedSlot = if (oldSlot != null) slotRemap[cat to oldSlot] else null
                        if (mappedSlot != null && mappedSlot != oldSlot) {
                            "${m.groupValues[1]}$mappedSlot${m.groupValues[4]}"
                        } else {
                            m.value
                        }
                    }
                }
            }

            outLines += line

            // 8. Add null guard after `[var ]x = ASMAPI.findFirst*(...);` (allowing `;` inside descriptor strings) if not already guarded
            val findMatch = Regex("""^([ \t]*)(?:var\s+)?([A-Za-z_][A-Za-z0-9_]*)\s*=\s*ASMAPI\.findFirst(?:MethodCall|Field|Instruction)[A-Za-z]*\s*\(.*;\s*$""").find(line)
            if (findMatch != null) {
                val indent = findMatch.groupValues[1]
                val varName = findMatch.groupValues[2]
                val nextLine = rawLines.getOrNull(i + 1)?.trim().orEmpty()
                if (!nextLine.startsWith("if ($varName == null)") && !nextLine.startsWith("if($varName==null)")) {
                    outLines += "${indent}if ($varName == null) { return methodNode; }"
                }
            }
            i++
        }
        return outLines.joinToString(nl)
    }

    private fun readClassFileFromJar(jarPath: Path, fqn: String): ClassFile? {
        if (!Files.isRegularFile(jarPath)) return null
        val entryName = fqn.replace('.', '/') + ".class"
        return runCatching {
            ZipFile(jarPath.toFile()).use { zf ->
                val entry = zf.getEntry(entryName) ?: return@use null
                DataInputStream(zf.getInputStream(entry)).use { ClassFile(it) }
            }
        }.getOrNull()
    }

    private fun methodParamSlotCount(accessFlags: Int, desc: String): Int {
        var slots = if ((accessFlags and AccessFlag.STATIC) != 0) 0 else 1
        var i = desc.indexOf('(') + 1
        val end = desc.indexOf(')')
        while (i in 1 until end) {
            when (desc[i]) {
                'D', 'J' -> { slots += 2; i++ }
                'L' -> { slots += 1; i = desc.indexOf(';', i) + 1 }
                '[' -> {
                    slots += 1
                    while (i < end && desc[i] == '[') i++
                    i = if (i < end && desc[i] == 'L') desc.indexOf(';', i) + 1 else i + 1
                }
                else -> { slots += 1; i++ }
            }
        }
        return slots
    }

    private class VarStoreFingerprints(
        val fp3: MutableMap<Pair<Char, Int>, MutableSet<String>> = LinkedHashMap(),
        val fp2: MutableMap<Pair<Char, Int>, MutableSet<String>> = LinkedHashMap(),
        val fp1: MutableMap<Pair<Char, Int>, MutableSet<String>> = LinkedHashMap(),
    )

    private fun computeCoreModLocalSlotRemap(
        oldClass: String,
        oldMethod: String,
        oldDesc: String,
        targetCls: String,
        newMojName: String,
        newDesc: String,
        mappings: Forge1165To1182Mappings,
        targetIndex: Forge1165SdkIndex,
        sourceJar: Path,
        targetJar: Path,
    ): Map<Pair<Char, Int>, Int> {
        val srcCf = readClassFileFromJar(sourceJar, oldClass) ?: return emptyMap()
        val dstCf = readClassFileFromJar(targetJar, targetCls) ?: return emptyMap()

        val srcNames = buildList {
            if (!oldMethod.startsWith("func_")) add(oldMethod)
            addAll(mappings.findSourceMcpMethodNames(targetCls, newMojName, newDesc, targetIndex))
            add(newMojName)
        }.distinct()
        val arity16 = Forge1165SdkIndex.descriptorArity(oldDesc)
        val srcMethod = srcCf.methods.firstOrNull { it.name in srcNames && it.descriptor == oldDesc }
            ?: srcCf.methods.filter { it.name in srcNames && Forge1165SdkIndex.descriptorArity(it.descriptor) == arity16 }.singleOrNull()
            ?: return emptyMap()
        val dstMethod = dstCf.methods.firstOrNull { it.name == newMojName && it.descriptor == newDesc }
            ?: return emptyMap()

        val srcParamSlots = methodParamSlotCount(srcMethod.accessFlags, srcMethod.descriptor)
        val dstParamSlots = methodParamSlotCount(dstMethod.accessFlags, dstMethod.descriptor)
        if (srcParamSlots != dstParamSlots) return emptyMap()

        fun extractFingerprints(cf: ClassFile, m: javassist.bytecode.MethodInfo, isSource: Boolean): VarStoreFingerprints {
            val out = VarStoreFingerprints()
            val ca = m.codeAttribute ?: return out
            val cp = cf.constPool
            val ci = ca.iterator()
            val win = ArrayDeque<String>(6)

            fun pushTok(tok: String) {
                if (win.size >= 4) win.removeFirst()
                win.addLast(tok)
            }

            fun decodeConst(idx: Int): String? = when (cp.getTag(idx)) {
                ConstPool.CONST_Integer -> "C:I:${cp.getIntegerInfo(idx)}"
                ConstPool.CONST_Float -> "C:F:${cp.getFloatInfo(idx)}"
                ConstPool.CONST_Long -> "C:J:${cp.getLongInfo(idx)}"
                ConstPool.CONST_Double -> "C:D:${cp.getDoubleInfo(idx)}"
                ConstPool.CONST_String -> "C:S:${cp.getStringInfo(idx)}"
                else -> null
            }

            fun recordStore(cat: Char, slot: Int) {
                if (slot < srcParamSlots || win.isEmpty()) {
                    win.clear()
                    return
                }
                val key = cat to slot
                val toks = win.toList()
                val n = toks.size
                if (n >= 3) {
                    val s3 = toks.subList(n - 3, n)
                    if (s3.any { it.startsWith("F:") || it.startsWith("M:") || it.startsWith("C:") }) {
                        out.fp3.getOrPut(key) { LinkedHashSet() } += s3.joinToString("|")
                    }
                }
                if (n >= 2) {
                    val s2 = toks.subList(n - 2, n)
                    if (s2.any { it.startsWith("F:") || it.startsWith("M:") || it.startsWith("C:") }) {
                        out.fp2.getOrPut(key) { LinkedHashSet() } += s2.joinToString("|")
                    }
                }
                val last = toks.last()
                if (last.startsWith("F:") || last.startsWith("M:")) {
                    out.fp1.getOrPut(key) { LinkedHashSet() } += last
                }
                win.clear()
            }

            fun normField(idx: Int): String {
                val rawOwner = cp.getFieldrefClassName(idx).replace('/', '.')
                val rawName = cp.getFieldrefName(idx)
                return if (isSource) {
                    val o18 = mappings.mapClassName(rawOwner, targetIndex)
                    val f18 = mappings.mapField(o18, rawName, targetIndex)?.mojName ?: rawName
                    "F:$o18.$f18"
                } else {
                    "F:$rawOwner.$rawName"
                }
            }

            fun normMethod(idx: Int, isIface: Boolean): String {
                val rawOwner = (if (isIface) cp.getInterfaceMethodrefClassName(idx) else cp.getMethodrefClassName(idx)).replace('/', '.')
                val rawName = if (isIface) cp.getInterfaceMethodrefName(idx) else cp.getMethodrefName(idx)
                val rawDesc = if (isIface) cp.getInterfaceMethodrefType(idx) else cp.getMethodrefType(idx)
                return if (isSource) {
                    val o18 = mappings.mapClassName(rawOwner, targetIndex)
                    val ar = Forge1165SdkIndex.descriptorArity(rawDesc)
                    val d18 = mappings.remapJvmDescriptor(rawDesc, targetIndex)
                    val cands = mappings.mapMethod(o18, rawName, ar, targetIndex)
                    val m18 = (cands.firstOrNull { it.desc == d18 } ?: cands.singleOrNull())?.mojName ?: rawName
                    "M:$o18.$m18"
                } else {
                    "M:$rawOwner.$rawName"
                }
            }

            while (ci.hasNext()) {
                val pos = ci.next()
                when (val op = ci.byteAt(pos)) {
                    Opcode.ILOAD, Opcode.ILOAD_0, Opcode.ILOAD_1, Opcode.ILOAD_2, Opcode.ILOAD_3 -> pushTok("LOAD:I")
                    Opcode.FLOAD, Opcode.FLOAD_0, Opcode.FLOAD_1, Opcode.FLOAD_2, Opcode.FLOAD_3 -> pushTok("LOAD:F")
                    Opcode.DLOAD, Opcode.DLOAD_0, Opcode.DLOAD_1, Opcode.DLOAD_2, Opcode.DLOAD_3 -> pushTok("LOAD:D")
                    Opcode.LLOAD, Opcode.LLOAD_0, Opcode.LLOAD_1, Opcode.LLOAD_2, Opcode.LLOAD_3 -> pushTok("LOAD:J")
                    Opcode.ALOAD, Opcode.ALOAD_0, Opcode.ALOAD_1, Opcode.ALOAD_2, Opcode.ALOAD_3 -> pushTok("LOAD:A")

                    Opcode.ISTORE -> recordStore('I', ci.byteAt(pos + 1))
                    Opcode.ISTORE_0 -> recordStore('I', 0)
                    Opcode.ISTORE_1 -> recordStore('I', 1)
                    Opcode.ISTORE_2 -> recordStore('I', 2)
                    Opcode.ISTORE_3 -> recordStore('I', 3)
                    Opcode.FSTORE -> recordStore('F', ci.byteAt(pos + 1))
                    Opcode.FSTORE_0 -> recordStore('F', 0)
                    Opcode.FSTORE_1 -> recordStore('F', 1)
                    Opcode.FSTORE_2 -> recordStore('F', 2)
                    Opcode.FSTORE_3 -> recordStore('F', 3)
                    Opcode.DSTORE -> recordStore('D', ci.byteAt(pos + 1))
                    Opcode.DSTORE_0 -> recordStore('D', 0)
                    Opcode.DSTORE_1 -> recordStore('D', 1)
                    Opcode.DSTORE_2 -> recordStore('D', 2)
                    Opcode.DSTORE_3 -> recordStore('D', 3)
                    Opcode.LSTORE -> recordStore('J', ci.byteAt(pos + 1))
                    Opcode.LSTORE_0 -> recordStore('J', 0)
                    Opcode.LSTORE_1 -> recordStore('J', 1)
                    Opcode.LSTORE_2 -> recordStore('J', 2)
                    Opcode.LSTORE_3 -> recordStore('J', 3)
                    Opcode.ASTORE -> recordStore('A', ci.byteAt(pos + 1))
                    Opcode.ASTORE_0 -> recordStore('A', 0)
                    Opcode.ASTORE_1 -> recordStore('A', 1)
                    Opcode.ASTORE_2 -> recordStore('A', 2)
                    Opcode.ASTORE_3 -> recordStore('A', 3)

                    Opcode.WIDE -> {
                        val sub = ci.byteAt(pos + 1)
                        val slot = ci.u16bitAt(pos + 2)
                        when (sub) {
                            Opcode.ILOAD -> pushTok("LOAD:I")
                            Opcode.FLOAD -> pushTok("LOAD:F")
                            Opcode.DLOAD -> pushTok("LOAD:D")
                            Opcode.LLOAD -> pushTok("LOAD:J")
                            Opcode.ALOAD -> pushTok("LOAD:A")
                            Opcode.ISTORE -> recordStore('I', slot)
                            Opcode.FSTORE -> recordStore('F', slot)
                            Opcode.DSTORE -> recordStore('D', slot)
                            Opcode.LSTORE -> recordStore('J', slot)
                            Opcode.ASTORE -> recordStore('A', slot)
                        }
                    }

                    Opcode.GETFIELD, Opcode.GETSTATIC -> pushTok(normField(ci.u16bitAt(pos + 1)))
                    Opcode.INVOKEVIRTUAL, Opcode.INVOKESTATIC, Opcode.INVOKESPECIAL -> pushTok(normMethod(ci.u16bitAt(pos + 1), false))
                    Opcode.INVOKEINTERFACE -> pushTok(normMethod(ci.u16bitAt(pos + 1), true))

                    Opcode.LDC -> decodeConst(ci.byteAt(pos + 1))?.let(::pushTok)
                    Opcode.LDC_W, Opcode.LDC2_W -> decodeConst(ci.u16bitAt(pos + 1))?.let(::pushTok)
                    Opcode.DCONST_0 -> pushTok("C:D:0.0")
                    Opcode.DCONST_1 -> pushTok("C:D:1.0")
                    Opcode.FCONST_0 -> pushTok("C:F:0.0")
                    Opcode.FCONST_1 -> pushTok("C:F:1.0")
                    Opcode.FCONST_2 -> pushTok("C:F:2.0")
                    Opcode.LCONST_0 -> pushTok("C:J:0")
                    Opcode.LCONST_1 -> pushTok("C:J:1")
                    Opcode.ICONST_M1 -> pushTok("C:I:-1")
                    Opcode.ICONST_0 -> pushTok("C:I:0")
                    Opcode.ICONST_1 -> pushTok("C:I:1")
                    Opcode.ICONST_2 -> pushTok("C:I:2")
                    Opcode.ICONST_3 -> pushTok("C:I:3")
                    Opcode.ICONST_4 -> pushTok("C:I:4")
                    Opcode.ICONST_5 -> pushTok("C:I:5")
                    Opcode.BIPUSH -> pushTok("C:I:${ci.byteAt(pos + 1).toByte().toInt()}")
                    Opcode.SIPUSH -> pushTok("C:I:${ci.s16bitAt(pos + 1)}")

                    Opcode.DADD, Opcode.DSUB, Opcode.DMUL, Opcode.DDIV, Opcode.DREM, Opcode.DNEG,
                    Opcode.FADD, Opcode.FSUB, Opcode.FMUL, Opcode.FDIV, Opcode.FREM, Opcode.FNEG,
                    Opcode.IADD, Opcode.ISUB, Opcode.IMUL, Opcode.IDIV, Opcode.IREM, Opcode.INEG,
                    Opcode.LADD, Opcode.LSUB, Opcode.LMUL, Opcode.LDIV, Opcode.LREM, Opcode.LNEG,
                    Opcode.I2D, Opcode.F2D, Opcode.L2D, Opcode.D2F, Opcode.D2I, Opcode.D2L,
                    Opcode.I2F, Opcode.L2F, Opcode.F2I, Opcode.F2L, Opcode.I2L, Opcode.L2I ->
                        pushTok("OP:$op")

                    Opcode.PUTFIELD, Opcode.PUTSTATIC,
                    Opcode.GOTO, Opcode.GOTO_W, Opcode.RETURN, Opcode.IRETURN, Opcode.FRETURN,
                    Opcode.DRETURN, Opcode.LRETURN, Opcode.ARETURN, Opcode.ATHROW -> win.clear()
                }
            }
            return out
        }

        val srcFp = extractFingerprints(srcCf, srcMethod, isSource = true)
        val dstFp = extractFingerprints(dstCf, dstMethod, isSource = false)
        val allSrcKeys = (srcFp.fp3.keys + srcFp.fp2.keys + srcFp.fp1.keys).distinct()
        val allDstKeys = (dstFp.fp3.keys + dstFp.fp2.keys + dstFp.fp1.keys).distinct()

        val result = LinkedHashMap<Pair<Char, Int>, Int>()
        for (srcKey in allSrcKeys) {
            val cat = srcKey.first
            val dstSameCat = allDstKeys.filter { it.first == cat }
            val s3 = srcFp.fp3[srcKey].orEmpty()
            val m3 = if (s3.isNotEmpty()) dstSameCat.filter { k -> dstFp.fp3[k].orEmpty().any { it in s3 } } else emptyList()
            val chosen = when {
                m3.size == 1 -> m3.single()
                m3.isNotEmpty() -> null
                else -> {
                    val s2 = srcFp.fp2[srcKey].orEmpty()
                    val m2 = if (s2.isNotEmpty()) dstSameCat.filter { k -> dstFp.fp2[k].orEmpty().any { it in s2 } } else emptyList()
                    when {
                        m2.size == 1 -> m2.single()
                        m2.isNotEmpty() -> null
                        else -> {
                            val s1 = srcFp.fp1[srcKey].orEmpty()
                            val m1 = if (s1.isNotEmpty()) dstSameCat.filter { k -> dstFp.fp1[k].orEmpty().any { it in s1 } } else emptyList()
                            if (m1.size == 1) m1.single() else null
                        }
                    }
                }
            }
            if (chosen != null && chosen.second != srcKey.second) {
                result[srcKey] = chosen.second
            }
        }
        return result
    }
}
