// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/** Trace a synchronous datapack callback through its project codec to a default item stack.
 * These stacks require the current reload's components, which 26.1 binds after listeners run. */
internal class Neo2612ComponentReloads {
    private val used = mutableSetOf<Path>()
    private val itemCodecs = mutableSetOf<Path>()

    // A project data codec can also read packs provided by downstream mods. Bind
    // only item registry decoders that immediately create a default item stack.
    fun itemNames(project: Path, unit: CompilationUnit): List<Pair<Node, () -> Unit>> {
        val actions = mutableListOf<Pair<Node, () -> Unit>>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "byNameCodec" || call.arguments.isNotEmpty() || !isItemRegistry(call.scope.orElse(null))) continue
            val mapping = call.parentNode.orElse(null) as? MethodCallExpr ?: continue
            if (mapping.scope.orElse(null) !== call || mapping.arguments.size != 2 ||
                mapping.nameAsString !in setOf("xmap", "comapFlatMap")) continue
            val decode = mapping.getArgument(0)
            val readsStack = when (decode) {
                is MethodReferenceExpr -> decode.identifier == "getDefaultInstance" && decode.scope.toString() == "Item"
                is LambdaExpr -> decode.parameters.size == 1 && decode.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString == "getDefaultInstance" && it.arguments.isEmpty() &&
                        it.scope.orElse(null)?.toString() == decode.getParameter(0).nameAsString
                }
                else -> false
            }
            if (!readsStack) continue
            val mod = Neo2612ModMetadata.supportOwner(project) ?: continue
            val owner = "com.modporter.generated.$mod.v2612.reload.LegacyItemNames"
            itemCodecs.add(project)
            actions += call to {
                val wrapper = MethodCallExpr(StaticJavaParser.parseExpression(owner), "decode")
                wrapper.addArgument(call.clone())
                call.replace(wrapper)
                Unit
            }
        }
        return actions
    }

    fun match(argument: Expression, event: String, types: TypeSolver): Boolean {
        val listener = argument as? ObjectCreationExpr ?: return false
        if (runCatching { listener.type.resolve().describe() }.getOrNull() !=
            "net.minecraft.server.packs.resources.ResourceManagerReloadListener") return false
        val callback = listener.anonymousClassBody.orElse(null)?.filterIsInstance<MethodDeclaration>()
            ?.singleOrNull { it.nameAsString == "onResourceManagerReload" && it.parameters.size == 1 } ?: return false
        val dispatch = callback.findAll(MethodCallExpr::class.java).singleOrNull {
            it.arguments.size == 2 && it.getArgument(0).toString() == callback.getParameter(0).nameAsString &&
                it.getArgument(1).toString() == "$event.getRegistryAccess()"
        } ?: return false
        val handler = runCatching { Neo2612Resolution.method(dispatch, types).toAst().orElse(null) as? MethodDeclaration }
            .getOrNull() ?: return false
        return consumesStackCodec(handler)
    }

    internal fun consumesStackCodec(handler: MethodDeclaration): Boolean {
        if (!handler.isStatic || handler.parameters.size != 2) return false
        val calls = handler.findAll(MethodCallExpr::class.java)
        if (calls.none { it.nameAsString == "listResources" &&
                it.scope.orElse(null)?.toString() == handler.getParameter(0).nameAsString }) return false
        return calls.any { parse ->
            val field = parse.scope.orElse(null) as? FieldAccessExpr
            parse.nameAsString == "parse" && parse.arguments.size == 2 && field != null &&
                parse.getArgument(0).findAll(MethodCallExpr::class.java).any {
                    it.nameAsString == "create" && it.scope.orElse(null)?.toString() == "RegistryOps" &&
                        it.arguments.lastOrNull()?.toString() == handler.getParameter(1).nameAsString
                } && buildsStack(field, mutableSetOf())
        }
    }

    private fun buildsStack(expr: FieldAccessExpr, seen: MutableSet<String>): Boolean {
        val field = runCatching { expr.resolve().asField() }.getOrNull() ?: return false
        val declaration = field.toAst().orElse(null)
        val variable = (declaration as? VariableDeclarator) ?: (declaration as? FieldDeclaration)
            ?.variables?.singleOrNull { it.nameAsString == field.name } ?: return false
        if (runCatching { field.type.asReferenceType().qualifiedName }.getOrNull() != "com.mojang.serialization.Codec" ||
            !seen.add(field.declaringType().qualifiedName + "." + field.name)) return false
        val value = variable.initializer.orElse(null) ?: return false
        val calls = value.findAll(MethodCallExpr::class.java)
        if (calls.any { it.nameAsString == "byNameCodec" && isItemRegistry(it.scope.orElse(null)) } &&
            (calls.any { it.nameAsString == "getDefaultInstance" && it.arguments.isEmpty() } ||
                value.findAll(MethodReferenceExpr::class.java).any { it.identifier == "getDefaultInstance" })) return true
        return value.findAll(FieldAccessExpr::class.java).any { buildsStack(it, seen) }
    }

    private fun isItemRegistry(expr: Expression?): Boolean {
        val access = expr as? FieldAccessExpr ?: return false
        return access.nameAsString == "ITEM" && runCatching {
            access.resolve().asField().declaringType().qualifiedName
        }.getOrNull() == "net.minecraft.core.registries.BuiltInRegistries"
    }

    fun register(project: Path, modId: String): String {
        used.add(project)
        return "com.modporter.generated.$modId.v2612.reload.ComponentReload"
    }

    fun generated(project: Path): Map<Path, String> {
        if (project !in used && project !in itemCodecs) return emptyMap()
        val modId = requireNotNull(Neo2612ModMetadata.supportOwner(project))
        val pkg = "com.modporter.generated.$modId.v2612.reload"
        fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg).replace("@MODID@", modId)
        val target = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        return buildMap {
            if (project in used) put(target.resolve("ComponentReload.java"), template("ComponentReload"))
            if (project in itemCodecs) {
                val cases = Neo2612RecipeData.itemRenames.entries.joinToString("\n") { (old, new) ->
                    require(old.startsWith("minecraft:") && new.startsWith("minecraft:"))
                    "case \"$old\", \"${old.substringAfter(':')}\" -> \"$new\";"
                }
                put(target.resolve("LegacyItemNames.java"), template("LegacyItemNames").replace("@RENAMES@", cases))
            }
        }
    }
}
