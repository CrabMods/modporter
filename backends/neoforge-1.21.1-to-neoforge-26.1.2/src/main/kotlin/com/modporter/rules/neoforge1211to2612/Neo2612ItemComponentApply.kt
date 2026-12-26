package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * Preserves 1.21.1 `ItemStack#applyComponents(DataComponentMap)` behavior on 26.1.2 where item prototypes
 * unconditionally include `DataComponents.ITEM_MODEL` and a default `DataComponents.ITEM_NAME`.
 */
internal class Neo2612ItemComponentApply(
    private val project: Path,
    private val types: TypeSolver
) {
    private var used = false
    private val pkg get() = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.items"

    private fun resource(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name"))
            .bufferedReader().use { it.readText() }

    /** Plans rewrites for `ItemStack#applyComponents(DataComponentMap)` calls and fails closed on unprovable forms. */
    fun plan(unit: CompilationUnit): List<() -> Unit> {
        val pkgName = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        val typeName = unit.primaryTypeName.orElse("")
        if (pkgName == pkg && typeName == "LegacyItemComponents") return emptyList()

        val actions = mutableListOf<() -> Unit>()
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            if (call.nameAsString != "applyComponents" || call.arguments.size != 1) continue
            val method = runCatching { Neo2612Resolution.method(call, types) }.getOrNull() ?: continue
            if (method.declaringType().qualifiedName != ITEM_STACK || method.numberOfParams != 1 ||
                method.getParam(0).type.erasure().describe() != DATA_COMPONENT_MAP
            ) {
                continue
            }
            val receiver = call.scope.orElse(null)
                ?: throw IllegalArgumentException("Implicit ItemStack#applyComponents receiver needs explicit stack target: $call")

            val arg = call.getArgument(0) as? MethodCallExpr
            val source = if (arg != null && arg.nameAsString == "getComponents" && arg.arguments.isEmpty() &&
                arg.scope.isPresent &&
                runCatching { Neo2612Resolution.method(arg, types).declaringType().qualifiedName }.getOrNull() == ITEM_STACK
            ) {
                arg.scope.orElseThrow()
            } else {
                null
            }

            used = true
            if (source != null) {
                actions += {
                    call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyItemComponents"))
                    call.setName("applyComponentsFromStack")
                    call.setArguments(NodeList(receiver, source))
                    Unit
                }
            } else {
                actions += {
                    call.setScope(StaticJavaParser.parseExpression("$pkg.LegacyItemComponents"))
                    call.arguments.addFirst(receiver)
                    Unit
                }
            }
        }

        for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
            if (reference.identifier != "applyComponents") continue
            val resolved = runCatching { reference.resolve() }.getOrNull()
            if (resolved == null) {
                if (!Neo2612Resolution.cannotBeOwnedBy(reference, setOf(ITEM_STACK), types)) {
                    throw IllegalArgumentException(
                        "ItemStack#applyComponents method reference could not be proven safe: $reference"
                    )
                }
                continue
            }
            if (resolved.declaringType().qualifiedName == ITEM_STACK && resolved.numberOfParams == 1 &&
                resolved.getParam(0).type.erasure().describe() == DATA_COMPONENT_MAP
            ) {
                throw IllegalArgumentException(
                    "ItemStack#applyComponents(DataComponentMap) method reference needs explicit component filter transport: $reference"
                )
            }
        }
        return actions
    }

    /** Returns the generated `LegacyItemComponents` helper file if any call site matched. */
    fun generated(): Map<Path, String> =
        if (!used) {
            emptyMap()
        } else {
            mapOf(
                project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyItemComponents.java") to
                    resource("LegacyItemComponents.java.template").replace("@PACKAGE@", pkg)
            )
        }

    companion object {
        private const val ITEM_STACK = "net.minecraft.world.item.ItemStack"
        private const val DATA_COMPONENT_MAP = "net.minecraft.core.component.DataComponentMap"
        val names = listOf("applyComponents")
    }
}
