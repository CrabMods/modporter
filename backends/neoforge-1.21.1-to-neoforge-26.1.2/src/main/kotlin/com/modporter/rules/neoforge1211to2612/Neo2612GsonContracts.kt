package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * `GsonHelper` reads with an explicit leniency flag (1.21.1 `util/GsonHelper.java`): `fromJson`/`fromNullableJson`
 * over a `String` or `Reader` with a `Class` or `TypeToken` and a trailing `boolean lenient`. 26.1.2 removed these
 * overloads. A generated helper reproduces the 1.21.1 bodies; `JsonReader.setLenient(b)` is
 * `setStrictness(b ? LENIENT : LEGACY_STRICT)` in the 26.1.2 Gson 2.13.2 (`com.google.gson.stream.JsonReader`), so the
 * helper states that strictness directly. The call keeps its arguments and order; only its static receiver changes.
 */
internal class Neo2612GsonContracts {
    private val users = mutableSetOf<Path>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString !in NAMES || call.arguments.size != 4) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (resolved.declaringType().qualifiedName != GSON_HELPER || resolved.getParam(3).type.describe() != "boolean") continue
            val scope = call.scope.orElse(null)
            // A static import or a qualified receiver both name the type without evaluation effects.
            require(scope == null || scope.toString() in setOf(GSON_HELPER, "GsonHelper")) { "GsonHelper receiver is not its type name: $call" }
            users.add(project)
            val helper = helper(project)
            actions += call to { call.setScope(StaticJavaParser.parseExpression(helper)) }
        }
        return actions
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "GsonHelper adapter needs a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$owner.v2612.util.LegacyGsonHelper"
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
            |import com.google.gson.JsonParseException;
            |import com.google.gson.Strictness;
            |import com.google.gson.reflect.TypeToken;
            |import com.google.gson.stream.JsonReader;
            |import java.io.IOException;
            |import java.io.Reader;
            |import java.io.StringReader;
            |
            |/** NeoForge 1.21.1 GsonHelper reads with an explicit leniency flag (setLenient(false) is LEGACY_STRICT). */
            |public final class $name {
            |    private $name() {
            |    }
            |
            |    private static JsonReader reader(Reader reader, boolean lenient) {
            |        JsonReader json = new JsonReader(reader);
            |        json.setStrictness(lenient ? Strictness.LENIENT : Strictness.LEGACY_STRICT);
            |        return json;
            |    }
            |
            |    public static <T> T fromNullableJson(Gson gson, Reader reader, Class<T> type, boolean lenient) {
            |        try {
            |            return gson.getAdapter(type).read(reader(reader, lenient));
            |        } catch (IOException failure) {
            |            throw new JsonParseException(failure);
            |        }
            |    }
            |
            |    public static <T> T fromJson(Gson gson, Reader reader, Class<T> type, boolean lenient) {
            |        T result = fromNullableJson(gson, reader, type, lenient);
            |        if (result == null) {
            |            throw new JsonParseException("JSON data was null or empty");
            |        }
            |        return result;
            |    }
            |
            |    public static <T> T fromNullableJson(Gson gson, Reader reader, TypeToken<T> type, boolean lenient) {
            |        try {
            |            return gson.getAdapter(type).read(reader(reader, lenient));
            |        } catch (IOException failure) {
            |            throw new JsonParseException(failure);
            |        }
            |    }
            |
            |    public static <T> T fromJson(Gson gson, Reader reader, TypeToken<T> type, boolean lenient) {
            |        T result = fromNullableJson(gson, reader, type, lenient);
            |        if (result == null) {
            |            throw new JsonParseException("JSON data was null or empty");
            |        }
            |        return result;
            |    }
            |
            |    public static <T> T fromNullableJson(Gson gson, String string, TypeToken<T> type, boolean lenient) {
            |        return fromNullableJson(gson, new StringReader(string), type, lenient);
            |    }
            |
            |    public static <T> T fromJson(Gson gson, String string, Class<T> type, boolean lenient) {
            |        return fromJson(gson, new StringReader(string), type, lenient);
            |    }
            |
            |    public static <T> T fromNullableJson(Gson gson, String string, Class<T> type, boolean lenient) {
            |        return fromNullableJson(gson, new StringReader(string), type, lenient);
            |    }
            |
            |    public static <T> T fromJson(Gson gson, String string, TypeToken<T> type, boolean lenient) {
            |        return fromJson(gson, new StringReader(string), type, lenient);
            |    }
            |}
            |""".trimMargin()
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val GSON_HELPER = "net.minecraft.util.GsonHelper"
        private val NAMES = setOf("fromJson", "fromNullableJson")
        val names = listOf(GSON_HELPER)
    }
}
