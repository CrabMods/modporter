package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter

/**
 * A 1.20.1 LevelReader noise lookup could ask for BIOMES without requiring a chunk.
 * In 1.21.1 a WorldGenRegion throws even for a non-required lookup when the current
 * generation step only permits STRUCTURE_STARTS. Keep the region's seeded biome
 * zoom. Read the best permitted chunk, falling back to native noise only when its
 * biome data isn't available. Never load a distant chunk through ServerLevel.
 */
internal fun StructuralRefactorPass.migrateGenerationBiomeReads(source: String): String {
    if ("getBiome" !in source || ("WorldGenLevel" !in source && "WorldGenRegion" !in source)) return source
    val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
    val unit = parser.parse(source).result.orElse(null) ?: return source
    val levels = setOf("net.minecraft.world.level.WorldGenLevel", "net.minecraft.server.level.WorldGenRegion")
    val imported = unit.imports.filter { !it.isStatic && !it.isAsterisk && it.nameAsString in levels }
        .map { it.name.identifier }.toSet()
    // JavaParser's structural hash changes as each call is rewritten.
    val hooks = java.util.IdentityHashMap<ClassOrInterfaceDeclaration, String>()
    LexicalPreservingPrinter.setup(unit)
    for (call in unit.findAll(MethodCallExpr::class.java)) {
        if (call.nameAsString != "getBiome" || call.arguments.size != 1) continue
        val receiver = call.scope.orElse(null) as? NameExpr ?: continue
        val method = call.findAncestor(MethodDeclaration::class.java).orElse(null) ?: continue
        if (method.nameAsString.startsWith("modporterGenerationBiome")) continue
        val parameter = method.parameters.singleOrNull { it.nameAsString == receiver.nameAsString } ?: continue
        val type = parameter.type.asString()
        if (type !in levels && type !in imported) continue
        val owner = method.parentNode.orElse(null) as? ClassOrInterfaceDeclaration ?: continue
        val helper = hooks.getOrPut(owner) {
            var name = "modporterGenerationBiome"
            while (owner.getMethodsByName(name).isNotEmpty()) name += "_"
            name
        }
        call.removeScope()
        call.setName(helper)
        call.arguments.addFirst(receiver.clone())
    }
    if (hooks.isEmpty()) return source
    for ((owner, helper) in hooks) {
        val hook = """
            private static net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome> $helper(
                    net.minecraft.world.level.WorldGenLevel world, net.minecraft.core.BlockPos pos) {
                if (!(world instanceof net.minecraft.server.level.WorldGenRegion)) {
                    return world.getBiome(pos);
                }
                var region = (net.minecraft.server.level.WorldGenRegion) world;
                return region.getBiomeManager().withDifferentSource((x, y, z) -> {
                    int sx = net.minecraft.core.QuartPos.toSection(x);
                    int sz = net.minecraft.core.QuartPos.toSection(z);
                    if (region.hasChunk(sx, sz)) {
                        var chunk = region.getChunk(sx, sz, net.minecraft.world.level.chunk.status.ChunkStatus.EMPTY, false);
                        if (chunk != null && chunk.getPersistedStatus().isOrAfter(net.minecraft.world.level.chunk.status.ChunkStatus.BIOMES)) {
                            return chunk.getNoiseBiome(x, y, z);
                        }
                    }
                    return region.getUncachedNoiseBiome(x, y, z);
                }).getBiome(pos);
            }
        """.trimIndent()
        owner.addMember(parser.parseMethodDeclaration(hook).result.orElseThrow())
    }
    return LexicalPreservingPrinter.print(unit)
}
