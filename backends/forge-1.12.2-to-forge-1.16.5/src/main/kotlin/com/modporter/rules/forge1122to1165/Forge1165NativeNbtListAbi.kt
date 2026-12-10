package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.AccessSpecifier
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JarTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.ReflectionTypeSolver
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** Confirms only the actual named target NBT methods, not the compilation roots of a project. */
internal object Forge1165NativeNbtListAbi {
    private const val COMPOUND = "net.minecraft.nbt.CompoundNBT"
    private const val LIST = "net.minecraft.nbt.ListNBT"
    private const val STRING = "java.lang.String"
    private data class Contract(val owner: String, val method: String, val params: List<String>, val result: String)
    private val contracts = listOf(
        Contract(COMPOUND, "getCompound", listOf(STRING), COMPOUND),
        Contract(COMPOUND, "getInt", listOf(STRING), "int"),
        Contract(COMPOUND, "getList", listOf(STRING, "int"), LIST),
        Contract(COMPOUND, "getIntArray", listOf(STRING), "int[]"),
        Contract(COMPOUND, "getByteArray", listOf(STRING), "byte[]"),
        Contract(COMPOUND, "getByte", listOf(STRING), "byte"),
        Contract(COMPOUND, "putIntArray", listOf(STRING, "int[]"), "void"),
        Contract(COMPOUND, "putByteArray", listOf(STRING, "byte[]"), "void"),
        Contract(LIST, "getCompound", listOf("int"), COMPOUND),
        Contract(LIST, "size", emptyList(), "int"),
        Contract(LIST, "add", listOf("int", "net.minecraft.nbt.INBT"), "void"),
        Contract(COMPOUND, "put", listOf(STRING, "net.minecraft.nbt.INBT"), "net.minecraft.nbt.INBT"),
    )
    private val pins = setOf(
        "4989630b3ab57165bfcec6acd7a0a39cf716b2e13601fd4ee74b22a2a8cc24d8",
        "05789667ac7e0a807ca7b5e98917d95b5617d1bd7f0bdcab49b8d49fae01d2d2",
    )

    fun verify(input: String): Boolean {
        val path = Path.of(input).toRealPath()
        require(Files.isRegularFile(path)) { "Target native NBT ABI must be a regular JAR" }
        val hash = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { stream ->
            val buffer = ByteArray(65536)
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                hash.update(buffer, 0, n)
            }
        }
        require(HexFormat.of().formatHex(hash.digest()) in pins) { "Target named NBT ABI SHA-256 mismatch" }
        val solver = CombinedTypeSolver(JarTypeSolver(path), ReflectionTypeSolver())
        contracts.forEach { (owner, name, params, result) ->
            require(solver.solveType(owner).declaredMethods.any {
                it.name == name && !it.isStatic && it.accessSpecifier() == AccessSpecifier.PUBLIC &&
                    it.numberOfParams == params.size && it.returnType.describe() == result &&
                    params.indices.all { index -> it.getParam(index).type.describe() == params[index] }
            }) { "Exact public target NBT method not observed: $owner.$name(${params.joinToString()})" }
        }
        for (owner in listOf(LIST, COMPOUND)) {
            require(solver.solveType(owner).constructors.any { ctor ->
                ctor.numberOfParams == 0 && ctor.accessSpecifier() == AccessSpecifier.PUBLIC
            }) { "Exact public no-arg target NBT constructor not observed: $owner" }
        }
        return true
    }
}
