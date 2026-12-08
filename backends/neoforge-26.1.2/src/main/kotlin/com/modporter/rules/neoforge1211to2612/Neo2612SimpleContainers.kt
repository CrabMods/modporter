package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.resolution.TypeSolver
import java.nio.file.Path

/**
 * Migrates 1.21.1 `net.minecraft.world.ContainerListener` and `SimpleContainer` listener/NBT tag methods
 * (`addListener`, `removeListener`, `fromTag`, `createTag`) to generated 26.1.2 helpers.
 */
internal class Neo2612SimpleContainers(
    private val project: Path,
    private val mixins: Neo2612GeneratedMixins,
    private val requireLegacyNbt: (Path) -> String
) {
    private val pkg by lazy {
        "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.nbt"
    }
    private val listenerFqn by lazy { "$pkg.LegacyContainerListener" }
    private val helperFqn by lazy { "$pkg.LegacySimpleContainers" }
    private var usedHelper = false
    private var usedListener = false
    private var nbtHelperFqn: String? = null

    fun plan(unit: CompilationUnit, types: TypeSolver): List<() -> Unit> {
        val actions = mutableListOf<() -> Unit>()
        val hasOldListenerImport = unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == OLD_CONTAINER_LISTENER }
        var rewroteListenerInUnit = false
        for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
            if (t.nameAsString != "ContainerListener") continue
            val resolved = runCatching { t.resolve().asReferenceType().qualifiedName }.getOrNull()
            val scopeStr = t.scope.orElse(null)?.asString()
            val matches = resolved == OLD_CONTAINER_LISTENER ||
                scopeStr == "net.minecraft.world" ||
                (t.scope.isEmpty && hasOldListenerImport)
            if (!matches) continue
            usedListener = true
            rewroteListenerInUnit = true
            val parentImportCheck = listenerFqn
            actions += {
                if (t.scope.isPresent) {
                    t.setScope(StaticJavaParser.parseClassOrInterfaceType(pkg))
                    t.setName("LegacyContainerListener")
                } else {
                    t.setName("LegacyContainerListener")
                }
                check(parentImportCheck.isNotEmpty())
            }
        }
        if (hasOldListenerImport) {
            for (imp in unit.imports.toList()) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString == OLD_CONTAINER_LISTENER) {
                    actions += {
                        if (rewroteListenerInUnit) imp.setName(listenerFqn) else imp.remove()
                    }
                }
            }
        }

        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val name = call.nameAsString
            val expectedArity = when (name) {
                "addListener", "removeListener", "createTag" -> 1
                "fromTag" -> 2
                else -> continue
            }
            if (call.arguments.size != expectedArity) continue
            val resolved = runCatching { Neo2612Resolution.method(call, types) }.getOrNull()
            val declaringFqn = resolved?.declaringType()?.qualifiedName
            val scopeExpr = call.scope.orElse(null)
            val scopeFqn = when {
                declaringFqn != null -> declaringFqn
                scopeExpr != null -> runCatching { Neo2612Resolution.type(scopeExpr, types).describe() }.getOrNull()
                else -> call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    ?.let { runCatching { it.resolve() }.getOrNull() }
                    ?.takeIf { it.qualifiedName == SIMPLE_CONTAINER || it.allAncestors.any { a -> a.qualifiedName == SIMPLE_CONTAINER } }
                    ?.let { SIMPLE_CONTAINER }
            }
            if (scopeFqn != SIMPLE_CONTAINER) continue
            val receiver = scopeExpr ?: ThisExpr()
            usedHelper = true
            when (name) {
                "addListener", "removeListener" -> {
                    usedListener = true
                    ensureMixin()
                }
                "fromTag", "createTag" -> {
                    nbtHelperFqn = requireLegacyNbt(project)
                }
            }
            actions += {
                call.setScope(StaticJavaParser.parseExpression(helperFqn))
                call.arguments.addFirst(receiver.clone())
            }
        }
        if (usedListener && usedHelper) {
            ensureMixin()
        } else if (usedListener) {
            // Listener declared without addListener/removeListener only needs the interface unless registered.
        }
        return actions
    }

    private fun ensureMixin() {
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacySimpleContainerMixin",
                target = SIMPLE_CONTAINER,
                targetSource = "net/minecraft/world/SimpleContainer.java",
                targetSourceSha256 = "9a1faca8a4aa7fb724816e9a747ba6de4c0249a7d161aec0597b0ea6296e38b7",
                family = "legacy simple container listener dispatch",
                source = """
                    // SPDX-License-Identifier: Apache-2.0
                    package @PACKAGE@;

                    import net.minecraft.world.SimpleContainer;
                    import org.spongepowered.asm.mixin.Mixin;
                    import org.spongepowered.asm.mixin.injection.At;
                    import org.spongepowered.asm.mixin.injection.Inject;
                    import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

                    @Mixin(SimpleContainer.class)
                    public abstract class LegacySimpleContainerMixin {
                        @Inject(method = "setChanged()V", at = @At("TAIL"))
                        private void modporter${'$'}notifyListeners(CallbackInfo ci) {
                            $helperFqn.notifyChanged((SimpleContainer) (Object) this);
                        }
                    }
                """.trimIndent() + "\n"
            )
        )
    }

    fun generated(): Map<Path, String> {
        if (!usedListener && !usedHelper) return emptyMap()
        val result = linkedMapOf<Path, String>()
        val root = project.resolve("src/main/java/${pkg.replace('.', '/')}")
        if (usedListener || usedHelper) {
            result[root.resolve("LegacyContainerListener.java")] = readTemplate("LegacyContainerListener")
        }
        if (usedHelper) {
            val nbtFqn = nbtHelperFqn ?: requireLegacyNbt(project)
            result[root.resolve("LegacySimpleContainers.java")] = readTemplate("LegacySimpleContainers")
                .replace("@LEGACY_NBT@", nbtFqn)
        }
        return result
    }

    private fun readTemplate(name: String): String =
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", pkg)
            .replace("\r\n", "\n")

    private companion object {
        const val OLD_CONTAINER_LISTENER = "net.minecraft.world.ContainerListener"
        const val SIMPLE_CONTAINER = "net.minecraft.world.SimpleContainer"
    }
}
