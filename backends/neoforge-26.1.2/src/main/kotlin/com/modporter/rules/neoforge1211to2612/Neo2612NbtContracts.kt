package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.*

/** Preserve the old numeric tag sentinel and single evaluation of the receiver/key/type. */
class Neo2612NbtContracts {
    private var helper: String? = null
    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "contains" && it.arguments.size == 2 }) {
            val resolved = call.resolve()
            if (resolved.declaringType().qualifiedName != "net.minecraft.nbt.CompoundTag") continue
            require(call.scope.isPresent)
            val properties = Properties().apply { project.resolve("gradle.properties").inputStream().use { load(it) } }
            val mod = properties.getProperty("mod_id") ?: properties.getProperty("modid")
            require(mod != null && mod.matches(Regex("[a-z][a-z0-9_]{1,63}")))
            helper = "com.modporter.generated.$mod.v2612.nbt.LegacyNbt"
            actions += {
                val arguments = NodeList<com.github.javaparser.ast.expr.Expression>()
                arguments.add(call.scope.orElseThrow().clone())
                call.arguments.forEach { arguments.add(it.clone()) }
                call.setScope(StaticJavaParser.parseExpression(helper))
                call.setArguments(arguments)
            }
        }
        return actions
    }
    fun generated(project: Path): Map<Path, String> {
        val qualified = helper ?: return emptyMap()
        val source = """
            // SPDX-License-Identifier: Apache-2.0
            package ${qualified.substringBeforeLast('.')};
            public final class LegacyNbt {
                private LegacyNbt() {}
                public static boolean contains(net.minecraft.nbt.CompoundTag tag, String key, int requestedType) {
                    net.minecraft.nbt.Tag value = tag.get(key);
                    int actualType = value == null ? 0 : value.getId();
                    return actualType == requestedType || requestedType == 99 && actualType >= 1 && actualType <= 6;
                }
            }
        """.trimIndent() + "\n"
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }
}
