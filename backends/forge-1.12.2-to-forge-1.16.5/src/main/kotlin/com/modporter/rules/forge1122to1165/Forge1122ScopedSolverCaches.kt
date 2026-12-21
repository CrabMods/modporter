package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.cache.Cache
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.model.SymbolReference
import com.github.javaparser.symbolsolver.cache.GuavaCache
import com.github.javaparser.symbolsolver.resolution.typesolvers.CombinedTypeSolver
import com.github.javaparser.symbolsolver.resolution.typesolvers.JavaParserTypeSolver
import com.google.common.cache.CacheBuilder
import com.google.common.cache.Weigher
import java.nio.file.Path
import java.util.Optional

/** Per-run deterministic capacity; does not affect solver order, parser setup or source visibility. */
internal class Forge1122ScopedSolverCaches(
    private val maxCombined: Long = 384,
    private val maxFiles: Long = 96,
    private val maxDirectoryUnits: Long = 96,
    private val maxSourceTypes: Long = 128,
) : AutoCloseable {
    private val all = mutableListOf<Cache<*, *>>()

    fun root(elements: Iterable<TypeSolver>): CombinedTypeSolver =
        CombinedTypeSolver(CombinedTypeSolver.ExceptionHandlers.IGNORE_NONE, elements,
            counted<String, SymbolReference<ResolvedReferenceTypeDeclaration>>(maxCombined))

    fun source(path: Path): JavaParserTypeSolver {
        // JavaParserTypeSolver(Path) uses these parser defaults and BLEEDING_EDGE.
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE))
        val directories = GuavaCache.create(CacheBuilder.newBuilder()
            .maximumWeight(maxDirectoryUnits)
            .weigher(Weigher<Path, List<CompilationUnit>> { _, units -> units.size.coerceAtLeast(1) })
            .build<Path, List<CompilationUnit>>())
        all += directories
        return JavaParserTypeSolver(path, parser, counted<Path, Optional<CompilationUnit>>(maxFiles),
            directories, counted<String, SymbolReference<ResolvedReferenceTypeDeclaration>>(maxSourceTypes))
    }

    private fun <K : Any, V : Any> counted(max: Long): Cache<K, V> =
        GuavaCache.create(CacheBuilder.newBuilder().maximumSize(max).build<K, V>())
            .also { all += it }

    override fun close() {
        // JavaParserFacade may still own the root/leaf objects. Clear only our data entries.
        all.forEach { it.removeAll() }
        all.clear()
    }
}
