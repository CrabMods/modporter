package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.github.javaparser.symbolsolver.javaparsermodel.declarations.JavaParserClassDeclaration
import java.io.DataInputStream
import java.nio.file.Path
import java.util.IdentityHashMap
import java.util.zip.ZipFile

/**
 * Model-generator types a consumer exchanges with a linked library (library round 6B: Sakura's SakuraBlockStateProvider
 * extends MMLib's AbstractBlockStateProvider).
 *
 * NeoForge 26.1.2 removed `net.neoforged.neoforge.client.model.generators`; a ported project gets generated replicas of it in
 * `com.modporter.generated.<owner>.v2612.datagen` (api-types.json `@MODID@` targets, Neo2612Datagen templates). A ported
 * library whose provider classes extend its own replicas (MMLib AbstractBlockStateProvider -> mysterious_mountain_lib
 * LegacyBlockStateProvider) hands those replica types to its subclasses: inherited builders return the library's
 * BlockModelBuilder and its helpers take the library's ModelFile and ConfiguredModel. A consumer class whose superclass chain
 * reaches such a replica therefore names the library's replicas throughout its unit; the consumer's own copies would be
 * distinct classes that neither convert to nor from the library's.
 *
 * The chain is followed through the consumer's own source classes (resolved on the 1.21.1 source classpath), then through the
 * 26.1.2 bytecode of the pinned port candidates, until it leaves them. A replica reached outside every pinned candidate, a
 * unit reaching the replicas of two libraries, an unreadable library class, or a model-generator type the library jar does
 * not ship fails closed. Units that reach no linked replica keep the project's own replicas.
 */
internal class Neo2612LinkedDatagenTypes(private val libraries: () -> List<Pair<List<String>, Path>>) {
    data class Owner(val id: String, val jar: Path)

    private val owners = IdentityHashMap<CompilationUnit, Owner?>()

    /** The linked library whose replicas [unit] inherits or receives through proven data generator callbacks. */
    fun owner(unit: CompilationUnit, includeCallbacks: Boolean = true): Owner? {
        if (owners.containsKey(unit)) return owners[unit]
        if (!usesGenerators(unit)) {
            owners[unit] = null
            return null
        }
        val linked = libraries()
        val owner = if (linked.isEmpty()) null else {
            val reached = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { !it.isInterface }
                .mapNotNull { chainOwner(linked, it, hashSetOf()) }.toSet() +
                if (includeCallbacks) callbackOwners(unit, linked) else emptySet()
            require(reached.size <= 1) {
                "A source unit receives model-generator types from several linked libraries: ${reached.joinToString { "${it.id} (${it.jar.fileName})" }}"
            }
            reached.singleOrNull()
        }
        owners[unit] = owner
        return owner
    }

    /** The target of model-generator rename [to] in a unit inheriting [owner]'s replicas. */
    fun target(owner: Owner, to: String): String = to.replace("@MODID@", owner.id)

    /** A replica the unit references must be a class of the pinned library jar. */
    fun requireShipped(owner: Owner, target: String) = require(ZipFile(owner.jar.toFile()).use { classEntry(it, target) != null }) {
        "Linked library ${owner.jar.fileName} ships no generated $target, which the model-generator API this unit inherits from it needs"
    }

    private fun jarOf(linked: List<Pair<List<String>, Path>>, name: String) =
        linked.firstOrNull { (prefixes, _) -> prefixes.any { name.startsWith(it) } }?.second

    /** Resolve linked library providers reached via imports, inferred lambda callbacks, or receiver calls. */
    private fun callbackOwners(unit: CompilationUnit, linked: List<Pair<List<String>, Path>>): Set<Owner> {
        val result = linkedSetOf<Owner>()
        fun recordType(qualifiedName: String) {
            if (jarOf(linked, qualifiedName) != null) {
                bytecodeOwner(linked, qualifiedName)?.let { result += it }
            }
        }
        for (imported in unit.imports) {
            if (!imported.isAsterisk && !imported.isStatic) recordType(imported.nameAsString)
        }
        for (lambda in unit.findAll(LambdaExpr::class.java)) {
            for (param in lambda.parameters) {
                val type = runCatching { param.resolve().type }.getOrNull() ?: continue
                if (type.isReferenceType) recordType(type.asReferenceType().qualifiedName)
            }
        }
        for (call in unit.findAll(MethodCallExpr::class.java)) {
            val scope = call.scope.orElse(null) ?: continue
            val type = runCatching { scope.calculateResolvedType() }.getOrNull() ?: continue
            if (type.isReferenceType) recordType(type.asReferenceType().qualifiedName)
        }
        return result
    }

    private fun chainOwner(linked: List<Pair<List<String>, Path>>, type: ClassOrInterfaceDeclaration, visitedUnits: MutableSet<CompilationUnit>): Owner? {
        var declaration: ResolvedReferenceTypeDeclaration = runCatching { type.resolve() }.getOrElse {
            throw IllegalArgumentException("Cannot resolve ${type.nameAsString} to follow its superclass chain into linked libraries: ${it.message}")
        }
        val seen = mutableSetOf<String>()
        while (true) {
            val superclass = runCatching { declaration.asClass().superClass.orElse(null) }.getOrElse {
                throw IllegalArgumentException("Cannot resolve the superclass of ${declaration.qualifiedName} to follow it into linked libraries: ${it.message}")
            } ?: return null
            val name = superclass.qualifiedName
            if (!seen.add(name)) return null
            if (jarOf(linked, name) != null || REPLICA.matches(name)) return bytecodeOwner(linked, name)
            // Follow project superclasses both up their inheritance chain and into linked provider callbacks they expose.
            val projectSuper = superclass.typeDeclaration.orElse(null) as? JavaParserClassDeclaration ?: return null
            val superUnit = projectSuper.wrappedNode.findCompilationUnit().orElse(null)
            if (superUnit != null && visitedUnits.add(superUnit)) {
                val owners = callbackOwners(superUnit, linked)
                if (owners.isNotEmpty()) {
                    require(owners.size <= 1) {
                        "A source unit inherits model-generator types from several linked libraries: ${owners.joinToString { "${it.id} (${it.jar.fileName})" }}"
                    }
                    return owners.single()
                }
            }
            declaration = projectSuper
        }
    }

    private fun bytecodeOwner(linked: List<Pair<List<String>, Path>>, start: String): Owner? {
        var name = start
        val seen = mutableSetOf<String>()
        while (seen.add(name)) {
            val jar = jarOf(linked, name)
            REPLICA.matchEntire(name)?.let { match ->
                requireNotNull(jar) { "A superclass chain reaches generated $name, which no pinned port candidate's package prefixes cover" }
                return Owner(match.groupValues[1], jar)
            }
            if (jar == null) return null
            val file = runCatching {
                ZipFile(jar.toFile()).use { zip ->
                    classEntry(zip, name)?.let { entry -> zip.getInputStream(entry).use { javassist.bytecode.ClassFile(DataInputStream(it)) } }
                }
            }.getOrNull() ?: throw IllegalArgumentException("Linked library class $name is not readable in ${jar.fileName}")
            name = file.superclass ?: return null
        }
        return null
    }

    companion object {
        private const val GENERATORS = "net.neoforged.neoforge.client.model.generators"
        private val REPLICA = Regex("""com\.modporter\.generated\.([A-Za-z0-9_]+)\.v2612\.datagen\.[A-Za-z0-9_$.]+""")

        /** Whether a type rule is a model-generator replica rename this rule may retarget to a linked library. */
        fun retargets(from: String, to: String) = from.startsWith("$GENERATORS.") && to.startsWith("com.modporter.generated.@MODID@.v2612.datagen.")

        /** Whether [unit] imports model-generator types (single-type, nested or on demand). */
        fun usesGenerators(unit: CompilationUnit) = unit.imports.any { it.nameAsString == GENERATORS || it.nameAsString.startsWith("$GENERATORS.") }

        /** The class file entry of a source-qualified (possibly nested) type name. */
        fun classEntry(zip: ZipFile, qualified: String): java.util.zip.ZipEntry? {
            val parts = qualified.split('.')
            for (top in parts.size downTo 1) {
                val path = parts.take(top).joinToString("/") + parts.drop(top).joinToString("") { "$$it" } + ".class"
                zip.getEntry(path)?.let { return it }
            }
            return null
        }
    }
}
