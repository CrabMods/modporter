package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * `StateHolder.getValues()` (1.21.1 `world/level/block/state/StateHolder.java`) returned the state's property map, a
 * `Reference2ObjectArrayMap` in property declaration order. 26.1.2 keeps the name but returns a
 * `Stream<Property.Value<?>>` over the same properties in the same order (`propertyKeys`/`propertyValues`). A
 * generated helper rebuilds the map from that stream (identity keys, same order) as an unmodifiable view: every read
 * of the 1.21.1 map is reproduced, and a write, which in 1.21.1 corrupted the shared state, now throws. The name is
 * reused with another result type, so an unbindable call that could be a state fails closed.
 */
internal class Neo2612StateValues {
    private val users = mutableSetOf<Path>()

    fun plan(project: Path, unit: CompilationUnit, types: TypeSolver): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "getValues" || call.arguments.isNotEmpty()) continue
            val resolved = try { Neo2612Resolution.method(call, types) } catch (failure: RuntimeException) {
                if (Neo2612Resolution.cannotBeOwnedBy(call, setOf(STATE_HOLDER), types)) continue
                throw IllegalArgumentException("Cannot bind $call, whose 26.1.2 name returns a property value stream: ${failure.message}")
            }
            val owner = resolved.declaringType()
            if (owner.qualifiedName != STATE_HOLDER && runCatching { owner.allAncestors.none { it.qualifiedName == STATE_HOLDER } }.getOrDefault(true)) continue
            users.add(project)
            val helper = helper(project)
            actions += call to {
                val receiver: Expression = call.scope.orElse(null) ?: ThisExpr()
                call.setScope(StaticJavaParser.parseExpression(helper))
                call.setName("values")
                call.setArguments(NodeList(receiver))
            }
        }
        return actions
    }

    private fun helper(project: Path): String {
        val owner = requireNotNull(Neo2612ModMetadata.supportOwner(project)) { "State values adapter needs a literal owning mod_id or rootProject.name" }
        return "com.modporter.generated.$owner.v2612.block.LegacyStateValues"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in users) return emptyMap()
        val qualified = helper(project)
        val name = qualified.substringAfterLast('.')
        val source = """
            |// SPDX-License-Identifier: Apache-2.0
            |package ${qualified.substringBeforeLast('.')};
            |
            |import it.unimi.dsi.fastutil.objects.Reference2ObjectArrayMap;
            |import java.util.Collections;
            |import java.util.Map;
            |import net.minecraft.world.level.block.state.StateHolder;
            |import net.minecraft.world.level.block.state.properties.Property;
            |
            |/** NeoForge 1.21.1 StateHolder.getValues(): the property map in declaration order, keyed by property identity. */
            |public final class $name {
            |    private $name() {
            |    }
            |
            |    public static Map<Property<?>, Comparable<?>> values(StateHolder<?, ?> state) {
            |        Reference2ObjectArrayMap<Property<?>, Comparable<?>> values = new Reference2ObjectArrayMap<>();
            |        state.getValues().forEach(value -> values.put(value.property(), value.value()));
            |        return Collections.unmodifiableMap(values);
            |    }
            |}
            |""".trimMargin()
        return mapOf(project.resolve("src/main/java/${qualified.replace('.', '/')}.java") to source)
    }

    companion object {
        private const val STATE_HOLDER = "net.minecraft.world.level.block.state.StateHolder"
        val names = listOf(STATE_HOLDER)
    }
}
