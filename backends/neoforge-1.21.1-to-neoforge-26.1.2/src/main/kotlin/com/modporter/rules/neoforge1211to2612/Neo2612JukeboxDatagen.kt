// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.GradleModLayout
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.io.path.*

/** Source-bound canonical jukebox-song data, contributed to the shared native datagen registry bootstrap. */
internal class Neo2612JukeboxDatagen(private val project: Path, units: List<CompilationUnit>) {
    private data class ResourceRoot(val path: Path, val generated: Boolean)
    private data class SongFile(val key: String, val file: Path, val root: ResourceRoot)
    private data class Song(val key: String, val sound: String, val translate: String, val seconds: Float, val comparator: Int)

    private val module = GradleModLayout.modModule(project)
    private val modId: String by lazy {
        requireNotNull(Neo2612ModMetadata.modIdOrNull(project)) {
            "Jukebox datagen lookup needs one literal project mod id"
        }
    }
    private val legacyRecordHelper: String by lazy { "com.modporter.generated.$modId.compat.LegacyRecordItems" }
    private val sourceTypes = units.flatMap { unit ->
        unit.findAll(ClassOrInterfaceDeclaration::class.java).mapNotNull { it.fullyQualifiedName.orElse(null) }
    }.toSet()
    private val songs: List<Song>
    private val used: Boolean

    init {
        // Only static project resources contribute to this bootstrap. Song keys supplied
        // by runtime packs still use the native Item.Properties API, and projects whose
        // own DatapackBuiltinEntriesProvider/RegistrySetBuilder already registers
        // Registries.JUKEBOX_SONG into src/generated/resources own that bootstrap natively.
        val files = songFiles()
        val nativeDatagenOwned = files.isNotEmpty() && files.all { it.root.generated } && hasSourceJukeboxBootstrap(units)
        val referenced = if (files.isEmpty() || nativeDatagenOwned) emptySet() else sourceSongKeys(units)
        if (referenced.isEmpty()) {
            songs = emptyList()
            used = false
        } else {
            val available = files.mapTo(linkedSetOf()) { it.key }
            val matched = referenced.intersect(available)
            if (matched.isEmpty()) {
                songs = emptyList()
                used = false
            } else {
                val missing = referenced.filter { it.substringBefore(':') == modId && it !in available }
                require(missing.isEmpty()) {
                    "Source jukeboxPlayable keys owned by $modId have no canonical src/main/resources jukebox_song data: ${missing.sorted().joinToString()}"
                }
                val duplicates = files.groupBy { it.key }.filterValues { it.size != 1 }
                require(duplicates.isEmpty()) {
                    "Jukebox songs occur in more than one resource root: " + duplicates.entries.sortedBy { it.key }
                        .joinToString { (key, values) -> "$key (${values.joinToString { it.file.toString() }})" }
                }
                require(files.none { it.root.generated }) {
                    "Canonical jukebox songs must stay in src/main/resources; src/generated is HashCache-owned: " +
                        files.filter { it.root.generated }.joinToString { it.file.toString() }
                }
                val roots = files.map { it.root.path.toAbsolutePath().normalize() }.distinct()
                require(roots.size == 1) {
                    "Jukebox songs are split across different static resource roots: ${roots.joinToString()}"
                }
                songs = files.sortedBy { it.key }.map(::song)
                used = true
            }
        }
    }

    fun bootstrap(): Neo2612DatagenRegistryBootstrap? {
        if (!used) return null
        val source = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/JukeboxRegistryBootstrap.java.fragment"))
            .bufferedReader().use { it.readText() }
            .replace("@SONGS@", songs.joinToString("\n") { entry(it) })
        return Neo2612DatagenRegistryBootstrap("JUKEBOX_SONG", "bootstrapJukeboxSongs", source, listOf(
            ReportNote("Jukebox-song datagen lookup",
                "Canonical static jukebox-song JSON supplies real sound-event holders and exact source song data to the shared datagen registry lookup.")
        ))
    }

    private fun hasSourceJukeboxBootstrap(units: List<CompilationUnit>): Boolean = units.any { unit ->
        unit.findAll(MethodCallExpr::class.java).any { call ->
            call.nameAsString == "add" && call.arguments.size == 2 &&
                methodOwner(call) == "net.minecraft.core.RegistrySetBuilder" &&
                qualifiedField(call.getArgument(0)) == "$REGISTRIES.JUKEBOX_SONG"
        }
    }

    private fun sourceSongKeys(units: List<CompilationUnit>): Set<String> {
        val result = linkedSetOf<String>()
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "jukeboxPlayable") continue
            val owner = methodOwner(call)
            val properties = owner == ITEM_PROPERTIES || owner == null && call.scope.map(::itemPropertiesChain).orElse(false)
            if (!properties) continue
            require(call.arguments.size == 1) { "Item.Properties#jukeboxPlayable does not have one song key: $call" }
            val argument = call.getArgument(0)
            val legacyKey = legacyRecordKeyParameter(argument)
            if (legacyKey != null) {
                result += legacyRecordSongKeys(legacyKey, units)
            } else {
                songKey(argument, Collections.newSetFromMap(IdentityHashMap()))?.let(result::add)
            }
        }
        return result
    }

    /** The first-hop RecordItem bridge is the one reviewed transparent parameter transport. */
    private fun legacyRecordKeyParameter(expression: Expression): Parameter? {
        val name = unwrap(expression) as? NameExpr ?: return null
        val method = name.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            ?.fullyQualifiedName?.orElse(null) ?: return null
        if (owner != legacyRecordHelper || method.nameAsString != "create" || method.parameters.size != 5) return null
        require(method.isStatic) { "$legacyRecordHelper#create must remain static" }
        val signature = method.parameters.map { parameter ->
            runCatching { parameter.type.resolve().describe() }.getOrElse {
                throw IllegalArgumentException("Cannot bind reviewed $legacyRecordHelper#create parameter ${parameter.nameAsString}", it)
            }
        }
        require(signature == LEGACY_RECORD_SIGNATURE) {
            "$legacyRecordHelper#create no longer has the reviewed comparator/sound/properties/ticks/key signature: $signature"
        }
        val key = method.getParameter(4)
        if (name.nameAsString != key.nameAsString) return null
        val declaration = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()
        require(declaration == null || declaration === key) { "Legacy record jukebox key is shadowed: $name" }
        return key
    }

    private fun legacyRecordSongKeys(key: Parameter, units: List<CompilationUnit>): Set<String> {
        val declaration = key.findAncestor(MethodDeclaration::class.java).orElseThrow()
        val calls = units.asSequence().flatMap { it.findAll(MethodCallExpr::class.java).asSequence() }
            .filter { legacyRecordHelperCall(it, declaration) }.toList()
        require(calls.isNotEmpty()) { "$legacyRecordHelper jukebox key has no bound create call sites" }
        val result = linkedSetOf<String>()
        for (call in calls) {
            require(call.arguments.size == 5) { "$legacyRecordHelper#create call does not have five reviewed arguments: $call" }
            songKey(call.getArgument(4), Collections.newSetFromMap(IdentityHashMap()))?.let(result::add)
        }
        return result
    }

    private fun legacyRecordHelperCall(call: MethodCallExpr, declaration: MethodDeclaration): Boolean {
        if (call.nameAsString != "create") return false
        val resolved = runCatching { call.resolve() }.getOrNull()
        if (resolved != null) {
            if (resolved.declaringType().qualifiedName != legacyRecordHelper) return false
            val source = resolved.toAst().orElse(null)
            return source === declaration || resolved.qualifiedSignature == declaration.resolve().qualifiedSignature
        }
        val unit = call.findCompilationUnit().orElse(null) ?: return false
        val scope = call.scope.orElse(null)
        if (scope != null) {
            val written = scope.toString()
            if (written == legacyRecordHelper) return true
            if (written != legacyRecordHelper.substringAfterLast('.')) return false
            return unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == legacyRecordHelper } ||
                unit.packageDeclaration.map { it.nameAsString == legacyRecordHelper.substringBeforeLast('.') }.orElse(false)
        }
        return unit.imports.any { import ->
            import.isStatic && (import.isAsterisk && import.nameAsString == legacyRecordHelper ||
                !import.isAsterisk && import.nameAsString == "$legacyRecordHelper.create")
        }
    }

    private fun itemPropertiesChain(expression: Expression): Boolean {
        val value = unwrap(expression)
        if (itemProperties(value)) return true
        return when (value) {
            is ObjectCreationExpr -> itemPropertiesType(value.type)
            is MethodCallExpr -> {
                val owner = methodOwner(value)
                (owner == null || owner == ITEM_PROPERTIES) && value.scope.map(::itemPropertiesChain).orElse(false)
            }
            is NameExpr -> (runCatching { value.resolve().toAst().orElse(null) }.getOrNull() as? Parameter)
                ?.type?.let { it as? ClassOrInterfaceType }?.let(::itemPropertiesType) == true
            else -> false
        }
    }

    private fun itemPropertiesType(type: ClassOrInterfaceType): Boolean {
        if (runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == ITEM_PROPERTIES) return true
        val written = type.nameWithScope
        if (written == ITEM_PROPERTIES) return true
        val unit = type.findCompilationUnit().orElse(null) ?: return false
        return when (written) {
            "Item.Properties" -> unit.imports.any {
                !it.isStatic && (it.isAsterisk && it.nameAsString == "net.minecraft.world.item" ||
                    !it.isAsterisk && it.nameAsString == "net.minecraft.world.item.Item")
            }
            "Properties" -> unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == ITEM_PROPERTIES }
            else -> false
        }
    }

    private fun songFiles(): List<SongFile> {
        val roots = listOf(
            ResourceRoot(module.resolve("src/main/resources"), false),
            ResourceRoot(module.resolve("src/generated/resources"), true)
        )
        val result = mutableListOf<SongFile>()
        for (root in roots) {
            val data = root.path.resolve("data")
            if (!data.isDirectory()) continue
            Files.list(data).use { namespaces -> namespaces.filter { it.isDirectory() }.sorted().toList() }.forEach { namespace ->
                val folder = namespace.resolve("jukebox_song")
                if (!folder.isDirectory()) return@forEach
                require(namespace.name.matches(NAMESPACE)) { "Invalid jukebox-song namespace directory: $namespace" }
                Files.walk(folder).use { walk -> walk.filter { it.isRegularFile() && it.extension == "json" }.sorted().toList() }
                    .forEach { file ->
                        val relative = folder.relativize(file).invariantSeparatorsPathString.removeSuffix(".json")
                        require(relative.matches(PATH)) { "Invalid jukebox-song resource path: $file" }
                        result += SongFile("${namespace.name}:$relative", file, root)
                    }
            }
        }
        return result
    }

    private fun song(value: SongFile): Song {
        val document = runCatching { Json.parseToJsonElement(value.file.readText()).jsonObject }.getOrElse {
            throw IllegalArgumentException("Jukebox song ${value.key} is not a JSON object: ${value.file}", it)
        }
        require(document.keys == SONG_FIELDS) {
            "Jukebox song ${value.key} has conditional, missing, or unrecognized fields ${document.keys}: ${value.file}"
        }
        val sound = literalString(document.getValue("sound_event"), "sound_event", value)
        val description = document.getValue("description") as? JsonObject
            ?: throw IllegalArgumentException("Jukebox song ${value.key} description is not a literal translate object: ${value.file}")
        require(description.keys == setOf("translate")) {
            "Jukebox song ${value.key} description is conditional or complex: ${value.file}"
        }
        val translate = literalString(description.getValue("translate"), "description.translate", value)
        require(translate.matches(TRANSLATION)) { "Jukebox song ${value.key} has an invalid translate key $translate: ${value.file}" }
        val secondsPrimitive = document.getValue("length_in_seconds") as? JsonPrimitive
            ?: throw IllegalArgumentException("Jukebox song ${value.key} length_in_seconds is not numeric: ${value.file}")
        require(!secondsPrimitive.isString) { "Jukebox song ${value.key} length_in_seconds is a string: ${value.file}" }
        val decimal = secondsPrimitive.content.toBigDecimalOrNull()
            ?: throw IllegalArgumentException("Jukebox song ${value.key} length_in_seconds is not a decimal number: ${value.file}")
        require(decimal > BigDecimal.ZERO) { "Jukebox song ${value.key} length_in_seconds is not positive: ${value.file}" }
        val seconds = decimal.toFloat()
        require(seconds.isFinite() && seconds > 0F) { "Jukebox song ${value.key} length_in_seconds is outside target float range: ${value.file}" }
        val comparatorPrimitive = document.getValue("comparator_output") as? JsonPrimitive
            ?: throw IllegalArgumentException("Jukebox song ${value.key} comparator_output is not numeric: ${value.file}")
        require(!comparatorPrimitive.isString) { "Jukebox song ${value.key} comparator_output is a string: ${value.file}" }
        val comparator = try {
            comparatorPrimitive.content.toBigDecimal().intValueExact()
        } catch (failure: ArithmeticException) {
            throw IllegalArgumentException("Jukebox song ${value.key} comparator_output is not an exact integer: ${value.file}", failure)
        } catch (failure: NumberFormatException) {
            throw IllegalArgumentException("Jukebox song ${value.key} comparator_output is not an exact integer: ${value.file}", failure)
        }
        require(comparator in 0..15) { "Jukebox song ${value.key} comparator_output is outside 0..15: ${value.file}" }
        return Song(value.key, identifier(sound, "sound_event of ${value.key}"), translate, seconds, comparator)
    }

    private fun literalString(element: JsonElement, field: String, song: SongFile): String {
        val primitive = element as? JsonPrimitive
            ?: throw IllegalArgumentException("Jukebox song ${song.key} $field is not a literal string: ${song.file}")
        require(primitive.isString) { "Jukebox song ${song.key} $field is not a literal string: ${song.file}" }
        return primitive.content
    }

    private fun songKey(expression: Expression, visited: MutableSet<VariableDeclarator>): String? {
        val value = unwrap(expression)
        if (value is NameExpr || value is FieldAccessExpr) {
            val field = sourceField(value)
            if (field == null) {
                val owner = staticFieldOwner(value)
                    ?: throw IllegalArgumentException("Jukebox song key is not a bound static final field: $value")
                require(owner !in sourceTypes) { "Source-owned jukebox song key has no readable static final declaration: $value" }
                return null
            }
            require(visited.add(field)) { "Recursive jukebox song key field: $value" }
            return songKey(field.initializer.orElseThrow { IllegalArgumentException("Jukebox song key field has no initializer: $field") }, visited)
                .also { visited.remove(field) }
        }
        val call = value as? MethodCallExpr
            ?: throw IllegalArgumentException("Jukebox song key is not ResourceKey.create(...): $value")
        require(call.nameAsString == "create" && call.arguments.size == 2 && methodOwner(call) == RESOURCE_KEY) {
            "Jukebox song key is not a bound ResourceKey.create(registry, id): $call"
        }
        require(qualifiedField(call.getArgument(0)) == "$REGISTRIES.JUKEBOX_SONG") {
            "jukeboxPlayable key is not in Registries.JUKEBOX_SONG: $call"
        }
        return identifier(call.getArgument(1), Collections.newSetFromMap(IdentityHashMap()))
    }

    private fun identifier(expression: Expression, visited: MutableSet<VariableDeclarator>): String {
        val value = unwrap(expression)
        if (value is NameExpr || value is FieldAccessExpr) {
            val field = sourceField(value)
                ?: throw IllegalArgumentException("Jukebox identifier is not a static final source field: $value")
            require(visited.add(field)) { "Recursive jukebox identifier field: $value" }
            return identifier(field.initializer.orElseThrow { IllegalArgumentException("Jukebox identifier field has no initializer: $field") }, visited)
                .also { visited.remove(field) }
        }
        val call = value as? MethodCallExpr
            ?: throw IllegalArgumentException("Jukebox identifier is not a bound Identifier factory: $value")
        require(methodOwner(call) in IDENTIFIERS) { "Jukebox identifier factory is not net.minecraft.resources.Identifier: $call" }
        val id = when (call.nameAsString) {
            "parse" -> {
                require(call.arguments.size == 1) { "Identifier.parse does not have one literal argument: $call" }
                stringValue(call.getArgument(0), Collections.newSetFromMap(IdentityHashMap()))
            }
            "fromNamespaceAndPath" -> {
                require(call.arguments.size == 2) { "Identifier.fromNamespaceAndPath does not have two literal arguments: $call" }
                val namespace = stringValue(call.getArgument(0), Collections.newSetFromMap(IdentityHashMap()))
                val path = stringValue(call.getArgument(1), Collections.newSetFromMap(IdentityHashMap()))
                "$namespace:$path"
            }
            "withDefaultNamespace" -> {
                require(call.arguments.size == 1) { "Identifier.withDefaultNamespace does not have one literal argument: $call" }
                "minecraft:${stringValue(call.getArgument(0), Collections.newSetFromMap(IdentityHashMap()))}"
            }
            else -> throw IllegalArgumentException("Unsupported jukebox Identifier factory: $call")
        }
        return identifier(id, "jukeboxPlayable")
    }

    private fun stringValue(expression: Expression, visited: MutableSet<VariableDeclarator>): String {
        return when (val value = unwrap(expression)) {
            is StringLiteralExpr -> value.asString()
            is BinaryExpr -> {
                require(value.operator == BinaryExpr.Operator.PLUS) { "Jukebox string expression is not literal concatenation: $value" }
                stringValue(value.left, visited) + stringValue(value.right, visited)
            }
            is NameExpr, is FieldAccessExpr -> {
                val field = sourceField(value)
                    ?: throw IllegalArgumentException("Jukebox string is not a static final source field: $value")
                require(visited.add(field)) { "Recursive jukebox string field: $value" }
                stringValue(field.initializer.orElseThrow { IllegalArgumentException("Jukebox string field has no initializer: $field") }, visited)
                    .also { visited.remove(field) }
            }
            else -> throw IllegalArgumentException("Jukebox string is not literal or a static final source field: $value")
        }
    }

    private fun sourceField(expression: Expression): VariableDeclarator? = runCatching {
        val resolved = when (expression) {
            is NameExpr -> expression.resolve()
            is FieldAccessExpr -> expression.resolve()
            else -> return null
        }
        if (!resolved.isField || !resolved.asField().isStatic) return null
        val node = resolved.toAst().orElse(null)
        val variable = when (node) {
            is VariableDeclarator -> node
            is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == resolved.name }
            else -> null
        } ?: return null
        val declaration = variable.parentNode.orElse(null) as? FieldDeclaration ?: return null
        if (declaration.isStatic && declaration.isFinal) variable else null
    }.getOrNull()

    private fun staticFieldOwner(expression: Expression): String? = runCatching {
        val resolved = when (val value = unwrap(expression)) {
            is NameExpr -> value.resolve()
            is FieldAccessExpr -> value.resolve()
            else -> return null
        }
        if (!resolved.isField || !resolved.asField().isStatic) null else resolved.asField().declaringType().qualifiedName
    }.getOrNull()

    private fun qualifiedField(expression: Expression): String? = runCatching {
        val value = unwrap(expression)
        val resolved = when (value) {
            is NameExpr -> value.resolve()
            is FieldAccessExpr -> value.resolve()
            else -> return null
        }
        if (!resolved.isField || !resolved.asField().isStatic) null
        else "${resolved.asField().declaringType().qualifiedName}.${resolved.name}"
    }.getOrNull()

    private fun itemProperties(expression: Expression): Boolean =
        runCatching { expression.calculateResolvedType().describe() }.getOrNull() == ITEM_PROPERTIES

    private fun methodOwner(call: MethodCallExpr): String? =
        runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()

    private fun unwrap(expression: Expression): Expression =
        if (expression is EnclosedExpr) unwrap(expression.inner) else expression

    private fun identifier(value: String, label: String): String {
        val result = if (':' in value) value else "minecraft:$value"
        require(result.matches(IDENTIFIER)) { "$label has an invalid identifier: $value" }
        return result
    }

    private fun entry(song: Song): String =
        "        registerJukeboxSong(context, \"${javaString(song.key)}\", \"${javaString(song.sound)}\", " +
            "\"${javaString(song.translate)}\", ${java.lang.Float.toString(song.seconds)}F, ${song.comparator});"

    private fun javaString(value: String): String = value
        .replace("\\", "\\\\").replace("\"", "\\\"").replace("\r", "\\r").replace("\n", "\\n")


    private companion object {
        const val ITEM_PROPERTIES = "net.minecraft.world.item.Item.Properties"
        const val RESOURCE_KEY = "net.minecraft.resources.ResourceKey"
        const val REGISTRIES = "net.minecraft.core.registries.Registries"
        val LEGACY_RECORD_SIGNATURE = listOf(
            "int", "java.lang.Object", ITEM_PROPERTIES, "int",
            "net.minecraft.resources.ResourceKey<net.minecraft.world.item.JukeboxSong>"
        )
        val IDENTIFIERS = setOf("net.minecraft.resources.Identifier", "net.minecraft.resources.ResourceLocation")
        val SONG_FIELDS = setOf("sound_event", "description", "length_in_seconds", "comparator_output")
        val NAMESPACE = Regex("[a-z0-9_.-]+")
        val PATH = Regex("[a-z0-9/._-]+")
        val IDENTIFIER = Regex("[a-z0-9_.-]+:[a-z0-9/._-]+")
        val TRANSLATION = Regex("[A-Za-z0-9_.-]+")
    }
}
