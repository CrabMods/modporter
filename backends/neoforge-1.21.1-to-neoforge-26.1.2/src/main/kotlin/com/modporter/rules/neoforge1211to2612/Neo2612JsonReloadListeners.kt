package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * 1.21.1 `SimpleJsonResourceReloadListener(Gson, String directory)` (1.21.1 `server/packs/resources/
 * SimpleJsonResourceReloadListener.java`) prepared a `Map<ResourceLocation, JsonElement>` of every JSON file under
 * `<directory>/`, read with `GsonHelper.fromJson(gson, reader, JsonElement.class)` (strict reader, `JSON data was null or empty`
 * for an empty file), logged and skipped unreadable files and threw on a duplicate id. 26.1.2 replaced it with a generic
 * codec listener (26.1.2 same file): it reads leniently (`JsonParser.parseReader`), drops files whose
 * `neoforge:conditions` fail and decodes through a codec. No 26.1.2 constructor keeps the 1.21.1 reading.
 *
 * A project subclass therefore extends a generated `LegacySimpleJsonResourceReloadListener` with the 1.21.1 constructor,
 * prepare step, `scanDirectory` and `getPreparedPath` (the strict reader is Gson's `LEGACY_STRICT`, as in
 * [Neo2612GsonContracts]); its `apply(Map<Identifier, JsonElement>, ...)` override keeps its 26.1.2
 * `SimplePreparableReloadListener` contract. A static `scanDirectory(manager, directory, gson, map)` call takes the same
 * body. Any other use of the 1.21.1 type would also cover vanilla listeners and fails closed.
 */
internal class Neo2612JsonReloadListeners {
    private val users = mutableSetOf<Path>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val claimed = mutableListOf<ClassOrInterfaceType>()
        var rewritten = false
        for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            for (extended in declaration.extendedTypes) {
                if (extended.nameAsString != SIMPLE || qualified(extended) != LISTENER) continue
                require(!extended.typeArguments.isPresent) { "1.21.1 SimpleJsonResourceReloadListener takes no type arguments: $extended" }
                claimed += extended
                rewritten = true
                users.add(project)
                val helper = helper(project)
                actions += extended to { extended.replace(StaticJavaParser.parseClassOrInterfaceType(helper)) }
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "scanDirectory" || call.arguments.size != 4) continue
            val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(LISTENER), types)) continue
                throw IllegalArgumentException("Cannot bind $call, whose 1.21.1 JSON reading has no 26.1.2 overload: ${failure.message}")
            }
            if (resolved.declaringType().qualifiedName != LISTENER) continue
            val scope = call.scope.orElse(null)
            require(scope != null && scope.toString() in setOf(LISTENER, SIMPLE)) { "SimpleJsonResourceReloadListener.scanDirectory receiver is not its type name: $call" }
            users.add(project)
            rewritten = true
            val helper = helper(project)
            actions += call to { call.setScope(StaticJavaParser.parseExpression(helper)) }
        }
        val scanned = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "scanDirectory" }.mapNotNull { it.scope.orElse(null) }
        for (type in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (type.nameAsString != SIMPLE || claimed.any { it === type } || type.parentNode.orElse(null) is ClassOrInterfaceType) continue
            if (qualified(type) != LISTENER) continue
            throw IllegalArgumentException("Use of 1.21.1 SimpleJsonResourceReloadListener as a type needs its own transport: ${type.parentNode.orElse(type)}")
        }
        for (name in unit.findAll(NameExpr::class.java)) {
            if (name.nameAsString != SIMPLE || scanned.any { it === name }) continue
            throw IllegalArgumentException("Use of 1.21.1 SimpleJsonResourceReloadListener needs its own transport: ${name.parentNode.orElse(name)}")
        }
        require(unit.imports.none { it.isStatic && it.nameAsString.startsWith(LISTENER) }) { "Static import from SimpleJsonResourceReloadListener needs a transport" }
        // The single-type import goes once its last use is rewritten.
        unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == LISTENER }.forEach { imported ->
            if (rewritten) actions += imported to { imported.remove() }
        }
        return actions
    }

    private fun qualified(type: ClassOrInterfaceType): String? =
        runCatching { type.resolve().let { if (it.isReferenceType) it.asReferenceType().qualifiedName else null } }.getOrNull()

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "JSON reload listener base needs a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$owner.v2612.resources.LegacySimpleJsonResourceReloadListener"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in users) return emptyMap()
        val qualified = helper(project)
        val name = qualified.substringAfterLast('.')
        val source = """
            |// SPDX-License-Identifier: Apache-2.0
            |package ${qualified.substringBeforeLast('.')};
            |
            |import com.google.gson.Gson;
            |import com.google.gson.JsonElement;
            |import com.google.gson.JsonParseException;
            |import com.google.gson.Strictness;
            |import com.google.gson.stream.JsonReader;
            |import com.mojang.logging.LogUtils;
            |import java.io.IOException;
            |import java.io.Reader;
            |import java.util.HashMap;
            |import java.util.Map;
            |import net.minecraft.resources.FileToIdConverter;
            |import net.minecraft.resources.Identifier;
            |import net.minecraft.server.packs.resources.Resource;
            |import net.minecraft.server.packs.resources.ResourceManager;
            |import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
            |import net.minecraft.util.profiling.ProfilerFiller;
            |import org.slf4j.Logger;
            |
            |/**
            | * NeoForge 1.21.1 SimpleJsonResourceReloadListener: every directory/*.json file read strictly with the listener's Gson
            | * (GsonHelper.fromJson(gson, reader, JsonElement.class): setLenient(false) is LEGACY_STRICT), unreadable files logged.
            | */
            |public abstract class $name extends SimplePreparableReloadListener<Map<Identifier, JsonElement>> {
            |    private static final Logger LOGGER = LogUtils.getLogger();
            |    private final Gson gson;
            |    private final String directory;
            |
            |    public $name(Gson gson, String directory) {
            |        this.gson = gson;
            |        this.directory = directory;
            |    }
            |
            |    @Override
            |    protected Map<Identifier, JsonElement> prepare(ResourceManager manager, ProfilerFiller profiler) {
            |        Map<Identifier, JsonElement> map = new HashMap<>();
            |        scanDirectory(manager, this.directory, this.gson, map);
            |        return map;
            |    }
            |
            |    public static void scanDirectory(ResourceManager manager, String directory, Gson gson, Map<Identifier, JsonElement> output) {
            |        FileToIdConverter lister = FileToIdConverter.json(directory);
            |        for (Map.Entry<Identifier, Resource> entry : lister.listMatchingResources(manager).entrySet()) {
            |            Identifier location = entry.getKey();
            |            Identifier id = lister.fileToId(location);
            |            try (Reader reader = entry.getValue().openAsReader()) {
            |                JsonElement json = read(gson, reader);
            |                JsonElement previous = output.put(id, json);
            |                if (previous != null) {
            |                    throw new IllegalStateException("Duplicate data file ignored with ID " + id);
            |                }
            |            } catch (IllegalArgumentException | IOException | JsonParseException failure) {
            |                LOGGER.error("Couldn't parse data file {} from {}", id, location, failure);
            |            }
            |        }
            |    }
            |
            |    private static JsonElement read(Gson gson, Reader reader) {
            |        JsonElement json;
            |        try {
            |            JsonReader input = new JsonReader(reader);
            |            input.setStrictness(Strictness.LEGACY_STRICT);
            |            json = gson.getAdapter(JsonElement.class).read(input);
            |        } catch (IOException failure) {
            |            throw new JsonParseException(failure);
            |        }
            |        if (json == null) {
            |            throw new JsonParseException("JSON data was null or empty");
            |        }
            |        return json;
            |    }
            |
            |    protected Identifier getPreparedPath(Identifier location) {
            |        return location.withPath(this.directory + "/" + location.getPath() + ".json");
            |    }
            |}
            |""".trimMargin()
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val LISTENER = "net.minecraft.server.packs.resources.SimpleJsonResourceReloadListener"
        private const val SIMPLE = "SimpleJsonResourceReloadListener"
        val names = listOf(LISTENER)
    }
}
