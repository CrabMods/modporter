package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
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
    fun owner(unit: CompilationUnit, createCallbacks: Boolean = false): Owner? {
        if (owners.containsKey(unit)) return owners[unit]
        if (!usesGenerators(unit)) {
            owners[unit] = null
            return null
        }
        val linked = libraries()
        val owner = if (linked.isEmpty()) null else {
            val reached = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { !it.isInterface }
                .mapNotNull { chainOwner(linked, it) }.toSet() +
                if (createCallbacks) createCallbackOwners(unit, linked) else emptyList()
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

    /** The pinned Create source passes its model generators through Registrate, including inferred callbacks and overrides of source members that transport those types. */
    private fun createCallbackOwners(unit: CompilationUnit, linked: List<Pair<List<String>, Path>>): List<Owner> {
        val providers = unit.imports.map { it.nameAsString }.filter { it in CREATE_PROVIDERS }.toMutableSet()
        if (unit.primaryType.flatMap { it.fullyQualifiedName }.orElse(null) in CREATE_INFERRED_CALLBACKS) providers += CREATE_BLOCKSTATE_PROVIDER
        return providers.mapNotNull { provider ->
            if (jarOf(linked, provider) == null) null else requireNotNull(bytecodeOwner(linked, provider)) {
                "Create's Registrate callback provider does not reach a linked model generator: $provider"
            }
        }
    }

    private fun chainOwner(linked: List<Pair<List<String>, Path>>, type: ClassOrInterfaceDeclaration): Owner? {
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
            // Only the project's own source classes are followed further; any other class is a platform type.
            declaration = superclass.typeDeclaration.orElse(null) as? JavaParserClassDeclaration ?: return null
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
        private const val CREATE_BLOCKSTATE_PROVIDER = "com.tterrag.registrate.providers.RegistrateBlockstateProvider"
        private val CREATE_PROVIDERS = setOf(CREATE_BLOCKSTATE_PROVIDER, "com.tterrag.registrate.providers.RegistrateItemModelProvider")
        private val CREATE_INFERRED_CALLBACKS = setOf(
            "com.simibubi.create.AllBlocks",
            "com.simibubi.create.foundation.data.BuilderTransformers",
            // Each override of AbstractDiodeGenerator#createModels shares its Registrate model types.
            "com.simibubi.create.content.redstone.diodes.BrassDiodeGenerator",
            "com.simibubi.create.content.redstone.diodes.PoweredLatchGenerator",
            "com.simibubi.create.content.redstone.diodes.ToggleLatchGenerator"
        )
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
