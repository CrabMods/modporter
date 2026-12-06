package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.modporter.platforms.neoforge.ResolvedSourceModule
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile

/** Effect evidence for the pinned Create listener, including the fluid supplier graph of its source runtime. */
internal object Neo2612CreateDivingFog {
    fun supports(project: Path, method: MethodDeclaration, modules: () -> List<ResolvedSourceModule>): Boolean {
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
        if (owner?.fullyQualifiedName?.orElse(null) != "com.simibubi.create.foundation.events.ClientEvents" ||
            method.nameAsString != "getFogDensity" || !Neo2612CreateSourceSnapshot().matches(project)) return false
        return runCatching {
            val runtime = modules().filter { it.configuration == "runtimeClasspath" }.distinct()
            val archives = runtime.map { it.file }.distinct().associateWith { file ->
                val hasClasses = ZipFile(file.toFile()).use { zip ->
                    zip.entries().asSequence().any { it.name.endsWith(".class") && !it.name.endsWith("module-info.class") }
                }
                if (hasClasses) archiveDigest(file) else null
            }
            val identities = runtime.mapNotNull { module ->
                archives[module.file]?.let { "${module.key}:${module.version}:$it" }
            }.distinct().sorted()
            digest(identities.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)) == SOURCE_RUNTIME
        }.getOrDefault(false)
    }

    private fun digest(bytes: ByteArray): String =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun archiveDigest(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return HexFormat.of().formatHex(digest.digest())
    }

    val queries = setOf(
        "net.minecraft.world.item.Item#components()",
        "net.minecraft.core.component.DataComponentMap#has(net.minecraft.core.component.DataComponentType<?>)"
    )

    // The source runtime has no Architectury fluid providers. Its actual BaseFlowingFluid instances come from
    // the loader's fluids and the pinned AllFluids/Registrate factories. FluidBuilder.makeProperties supplies
    // the source registration handle and the flowing entry getter. A DeferredHolder may bind once to the
    // registered holder. Height reads the fluid above and state amount; Create's virtual fluids have no
    // height override. isSpectator likewise binds a client's PlayerInfo only while null.
    val memoizingQueries = setOf(
        "net.minecraft.world.level.material.FluidState#getHeight(net.minecraft.world.level.BlockGetter, net.minecraft.core.BlockPos)",
        "net.neoforged.neoforge.fluids.BaseFlowingFluid#getSource()",
        "net.minecraft.world.entity.Entity#isSpectator()"
    )

    private const val SOURCE_RUNTIME = "9e1ca890713507ece1c1732bfa55f7dcbe5c2879e1edbc56f51ebadf0e8be4e6"
}
