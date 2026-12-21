package com.modporter.rules.forge1122to1165

import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.resolution.model.SymbolReference
import com.github.javaparser.symbolsolver.javassistmodel.JavassistFactory
import javassist.ClassPath
import javassist.ClassPool
import java.io.InputStream
import java.lang.module.ModuleFinder
import java.net.URI
import java.net.URL
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path

/**
 * Resolve host JDK signatures from the module image, never from the application
 * classpath. Keep the old java./javax. boundary: the pinned SDKs and approved
 * Java source roots, not the host, supply the game and third-party symbols.
 * Each solver belongs to one CombinedTypeSolver so graph-specific declarations
 * and their parents cannot cross project boundaries.
 */
internal class JdkClassFileTypeSolver : TypeSolver {
    private var enclosing: TypeSolver? = null
    private val pool = ClassPool(false).apply { insertClassPath(PlatformFiles) }

    override fun getParent(): TypeSolver? = enclosing

    override fun setParent(parent: TypeSolver) {
        require(parent !== this && enclosing == null) { "A JDK symbol solver belongs to a single graph" }
        enclosing = parent
    }

    override fun tryToSolveType(name: String): SymbolReference<ResolvedReferenceTypeDeclaration> {
        if (!name.startsWith("java.") && !name.startsWith("javax.")) return SymbolReference.unsolved()
        if (name.length > 512 || !name.split('.').all { component.matches(it) }) return SymbolReference.unsolved()
        var binary = name
        while ('.' in binary) {
            if (PlatformFiles.location(binary) != null) {
                return SymbolReference.solved(JavassistFactory.toTypeDeclaration(pool.get(binary), root))
            }
            // Source notation for a member type is e.g. java.util.Map.Entry.
            binary = binary.substringBeforeLast('.') + '$' + binary.substringAfterLast('.')
        }
        return SymbolReference.unsolved()
    }

    private object PlatformFiles : ClassPath {
        private val image = FileSystems.getFileSystem(URI.create("jrt:/"))
        private val modules = ModuleFinder.ofSystem().findAll()
            .flatMap { ref -> ref.descriptor().packages().map { pkg -> pkg to ref.descriptor().name() } }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, owners) -> owners.singleOrNull() }

        // A transitive JDK signature may refer to another package of the system
        // image. This private pool has no class loader, directory or JAR fallback.
        fun location(binary: String): Path? {
            val pkg = binary.substringBeforeLast('.', "")
            val module = modules[pkg] ?: return null
            val simple = binary.substringAfterLast('.')
            if (!component.matches(simple)) return null
            return image.getPath("/modules", module, pkg.replace('.', '/'), "$simple.class")
                .takeIf { Files.isRegularFile(it) }
        }

        override fun openClassfile(classname: String): InputStream? = location(classname)?.let { Files.newInputStream(it) }
        override fun find(classname: String): URL? = location(classname)?.toUri()?.toURL()
    }

    private companion object {
        val component = Regex("[A-Za-z_$][A-Za-z0-9_$]*")
    }
}
