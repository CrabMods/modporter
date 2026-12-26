package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/**
 * Rewrites 1.21.1 `ContainerScreenEvent.Render.Background` references to a generated
 * `LegacyContainerScreenBackgroundEvent extends ContainerScreenEvent.Render`, fired by a client Mixin on
 * `AbstractContainerScreen#extractContents` right after background extraction and before foreground translation.
 */
internal class Neo2612ContainerScreenBackground(private val mixins: Neo2612GeneratedMixins) {
    private var used = false

    companion object {
        const val SOURCE = "net.neoforged.neoforge.client.event.ContainerScreenEvent.Render.Background"
        private const val TARGET_SOURCE = "net/minecraft/client/gui/screens/inventory/AbstractContainerScreen.java"
        private const val TARGET_SHA256 = "82059b8041944d9adccf3e70bd0f1a1b3db248762bd32dd2de196f245ae10c88"
    }

    private fun pkg(project: Path) = "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.client"
    private fun eventFqn(project: Path) = "${pkg(project)}.LegacyContainerScreenBackgroundEvent"
    private fun resource(name: String) = requireNotNull(
        javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")
    ).bufferedReader().use { it.readText() }

    fun plan(project: Path, unit: CompilationUnit): List<() -> Unit> {
        val matches = unit.findAll(ClassOrInterfaceType::class.java).filter { type ->
            type.nameAsString == "Background" &&
                runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull() == SOURCE
        }
        val imports = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString == SOURCE }
        if (matches.isEmpty() && imports.isEmpty()) return emptyList()
        val fqn = eventFqn(project)
        used = true
        mixins.register(
            project,
            Neo2612GeneratedMixins.Mixin(
                name = "LegacyContainerScreenBackgroundMixin",
                source = resource("LegacyContainerScreenBackgroundMixin.java.template").replace("@EVENT@", fqn),
                target = "net.minecraft.client.gui.screens.inventory.AbstractContainerScreen",
                targetSource = TARGET_SOURCE,
                targetSourceSha256 = TARGET_SHA256,
                side = Neo2612GeneratedMixins.Side.CLIENT,
                family = "legacy container screen background event"
            )
        )
        return listOf({
            for (type in matches) {
                type.replace(StaticJavaParser.parseClassOrInterfaceType(fqn))
            }
            for (imp in imports) {
                imp.remove()
            }
        })
    }

    fun generated(project: Path): Map<Path, String> {
        if (!used) return emptyMap()
        val p = pkg(project)
        val text = resource("LegacyContainerScreenBackgroundEvent.java.template").replace("@PACKAGE@", p)
        return mapOf(project.resolve("src/main/java/${p.replace('.', '/')}/LegacyContainerScreenBackgroundEvent.java") to text)
    }
}
