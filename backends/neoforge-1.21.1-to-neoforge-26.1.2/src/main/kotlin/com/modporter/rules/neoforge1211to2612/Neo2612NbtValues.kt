package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * `CompoundTag` array and UUID accessors (1.21.1 `nbt/CompoundTag.java`, `nbt/NbtUtils.java`; 26.1.2 `nbt/CompoundTag.java`).
 *
 * - `getByteArray`/`getIntArray`/`getLongArray(key)` returned the stored array of that exact tag type, else a new
 *   empty array; 26.1.2 returns `Optional` of the stored array under the same name and type test, so the call
 *   becomes `getXArray(key).orElseGet(() -> new x[0])`. The name is reused with another result type, so an unbindable
 *   call fails closed.
 * - `putUUID`/`getUUID`/`hasUUID(key)` and their `NbtUtils.createUUID`/`loadUUID` are gone; a generated helper
 *   reproduces the 1.21.1 bodies over the 26.1.2 `IntArrayTag` and `UUIDUtil` (four-int array, same type and length
 *   checks and messages). The receiver and arguments are passed in source order.
 */
internal class Neo2612NbtValues {
    private val users = mutableSetOf<Path>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        val staticUuidImports = mutableSetOf<String>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val array = ARRAYS[call.nameAsString]
            val uuid = call.nameAsString in UUIDS
            val standalone = NBT_UTILITY_PARAMETERS[call.nameAsString]
            if (array == null && !uuid && standalone == null) continue
            val expectedArgs = standalone?.size ?: if (call.nameAsString == "putUUID") 2 else 1
            if (call.arguments.size != expectedArgs) continue
            val sourceOwner = if (standalone == null) COMPOUND else NBT_UTILS
            val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(sourceOwner), types)) continue
                // The UUID/BlockPos accessors have no 26.1.2 name, so the target compiler rejects them unbound.
                if (uuid || standalone != null) continue
                throw IllegalArgumentException("Cannot bind $call, whose 26.1.2 name returns an Optional: ${failure.message}")
            }
            if (resolved.declaringType().qualifiedName != sourceOwner) continue
            if (standalone != null) {
                if (!resolved.isStatic || resolved.numberOfParams != standalone.size ||
                    standalone.indices.any { resolved.getParam(it).type.describe() != standalone[it] }) continue
                require(call.scope.map { it.toString() in setOf("NbtUtils", NBT_UTILS) }.orElse(true)) {
                    "Standalone NBT utility adapter cannot discard an evaluated receiver: $call"
                }
                users.add(project)
                val helper = helper(project)
                if (call.scope.isEmpty) staticUuidImports += "$NBT_UTILS.${call.nameAsString}"
                actions += call to { call.setScope(StaticJavaParser.parseExpression(helper)) }
                continue
            }
            if (resolved.getParam(0).type.describe() != "java.lang.String") continue
            val receiver = call.scope.orElse(null) ?: continue
            if (array != null) {
                actions += call to {
                    val placeholder = NullLiteralExpr()
                    call.replace(placeholder)
                    val empty = StaticJavaParser.parseExpression<Expression>("() -> new $array[0]")
                    placeholder.replace(MethodCallExpr(call, "orElseGet", NodeList<Expression>(empty)))
                }
            } else {
                users.add(project)
                val helper = helper(project)
                actions += call to {
                    val arguments = NodeList<Expression>(receiver)
                    call.arguments.toList().forEach { arguments.add(it) }
                    call.setScope(StaticJavaParser.parseExpression(helper))
                    call.setArguments(arguments)
                }
            }
        }
        for (imported in unit.imports.filter { it.isStatic && !it.isAsterisk && it.nameAsString in staticUuidImports }) {
            actions += imported to { imported.remove() }
        }
        return actions
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "NBT UUID adapter needs a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$owner.v2612.nbt.LegacyNbtUuids"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in users) return emptyMap()
        val qualified = helper(project)
        val name = qualified.substringAfterLast('.')
        val source = """
            |// SPDX-License-Identifier: Apache-2.0
            |package ${qualified.substringBeforeLast('.')};
            |
            |import java.util.UUID;
            |import net.minecraft.core.UUIDUtil;
            |import net.minecraft.nbt.CompoundTag;
            |import net.minecraft.nbt.IntArrayTag;
            |import net.minecraft.nbt.Tag;
            |
            |/** NeoForge 1.21.1 CompoundTag UUID accessors (CompoundTag.putUUID/getUUID/hasUUID, NbtUtils.createUUID/loadUUID). */
            |public final class $name {
            |    private $name() {
            |    }
            |
            |    public static void putUUID(CompoundTag tag, String key, UUID value) {
            |        tag.put(key, createUUID(value));
            |    }
            |
            |    public static UUID getUUID(CompoundTag tag, String key) {
            |        return loadUUID(tag.get(key));
            |    }
            |
            |    public static IntArrayTag createUUID(UUID value) {
            |        return new IntArrayTag(UUIDUtil.uuidToIntArray(value));
            |    }
            |
            |    public static UUID loadUUID(Tag value) {
            |        if (value.getType() != IntArrayTag.TYPE) {
            |            throw new IllegalArgumentException(
            |                "Expected UUID-Tag to be of type " + IntArrayTag.TYPE.getName() + ", but found " + value.getType().getName() + "."
            |            );
            |        }
            |        int[] data = ((IntArrayTag) value).getAsIntArray();
            |        if (data.length != 4) {
            |            throw new IllegalArgumentException("Expected UUID-Array to be of length 4, but found " + data.length + ".");
            |        }
            |        return UUIDUtil.uuidFromIntArray(data);
            |    }
            |
            |    public static boolean hasUUID(CompoundTag tag, String key) {
            |        Tag value = tag.get(key);
            |        return value != null && value.getType() == IntArrayTag.TYPE && ((IntArrayTag) value).getAsIntArray().length == 4;
            |    }
            |
            |    public static java.util.Optional<net.minecraft.core.BlockPos> readBlockPos(CompoundTag tag, String key) {
            |        return tag.getIntArray(key)
            |            .filter(data -> data.length == 3)
            |            .map(data -> new net.minecraft.core.BlockPos(data[0], data[1], data[2]));
            |    }
            |
            |    public static IntArrayTag writeBlockPos(net.minecraft.core.BlockPos pos) {
            |        return new IntArrayTag(new int[]{pos.getX(), pos.getY(), pos.getZ()});
            |    }
            |}
            |""".trimMargin()
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val COMPOUND = "net.minecraft.nbt.CompoundTag"
        private const val NBT_UTILS = "net.minecraft.nbt.NbtUtils"
        private val ARRAYS = mapOf("getByteArray" to "byte", "getIntArray" to "int", "getLongArray" to "long")
        private val UUIDS = setOf("putUUID", "getUUID", "hasUUID")
        private val NBT_UTILITY_PARAMETERS = mapOf(
            "createUUID" to listOf("java.util.UUID"),
            "loadUUID" to listOf("net.minecraft.nbt.Tag"),
            "readBlockPos" to listOf(COMPOUND, "java.lang.String"),
            "writeBlockPos" to listOf("net.minecraft.core.BlockPos")
        )
        val names = listOf(COMPOUND, NBT_UTILS)
    }
}
