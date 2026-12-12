package com.modporter.rules.forge1165to1182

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
 * Read platform declarations from the running JDK's modular image. The application
 * class path is intentionally absent, including for names under javax. A solver
 * belongs to exactly one binding universe, so old and new owners cannot leak.
 */
internal class Forge1165JdkTypeSolver : TypeSolver {
    private val pool = ClassPool(false).apply { appendClassPath(PlatformImage) }
    private var enclosing: TypeSolver? = null

    override fun getParent(): TypeSolver? = enclosing
    override fun setParent(parent: TypeSolver) {
        check(enclosing == null && parent !== this) { "A JDK symbol solver must have one distinct parent" }
        enclosing = parent
    }

    override fun tryToSolveType(name: String): SymbolReference<ResolvedReferenceTypeDeclaration> {
        val binary = PlatformImage.binaryName(name) ?: return SymbolReference.unsolved()
        val declaration = JavassistFactory.toTypeDeclaration(pool.get(binary), root)
        return SymbolReference.solved(declaration)
    }

    private object PlatformImage : ClassPath {
        private val image = FileSystems.getFileSystem(URI.create("jrt:/")).getPath("/modules")
        private val packages: Map<String, Path> = buildMap {
            for (reference in ModuleFinder.ofSystem().findAll()) {
                val module = reference.descriptor()
                for (pkg in module.packages()) {
                    if (!api(pkg)) continue
                    require(put(pkg, image.resolve(module.name())) == null) { "Ambiguous JDK package: $pkg" }
                }
            }
        }

        private fun api(name: String) = name.startsWith("java.") || name.startsWith("javax.")

        /** Try the longest package first, then translate nested source names to JVM '$'. */
        fun binaryName(name: String): String? {
            if (!api(name) || !name.split('.').all { part ->
                    part.isNotEmpty() && Character.isJavaIdentifierStart(part.first()) &&
                        part.all(Character::isJavaIdentifierPart)
                }) return null
            var cut = name.lastIndexOf('.')
            while (cut > 0) {
                val pkg = name.substring(0, cut)
                if (pkg in packages) {
                    val candidate = pkg + "." + name.substring(cut + 1).replace('.', '$')
                    if (entry(candidate) != null) return candidate
                }
                cut = name.lastIndexOf('.', cut - 1)
            }
            return null
        }

        private fun entry(binary: String): Path? {
            val root = packages[binary.substringBeforeLast('.', "")] ?: return null
            if (binary.any { it == '/' || it == '\\' || it == '\u0000' }) return null
            val path = root.resolve(binary.replace('.', '/') + ".class")
            return path.takeIf { Files.isRegularFile(it) }
        }

        override fun find(classname: String): URL? = entry(classname)?.toUri()?.toURL()
        override fun openClassfile(classname: String): InputStream? = entry(classname)?.let { Files.newInputStream(it) }
    }
}
