package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.IfStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.ReportNote
import com.modporter.platforms.neoforge.ResolvedSourceModule
import kotlinx.serialization.json.*
import java.nio.file.Path
import java.security.MessageDigest
import java.util.zip.ZipFile

/**
 * Third-party library classes that the pinned 26.1.2 version of their library no longer ships
 * (`library-class-replicas.json`). A project referencing one gets a generated replica of the 1.21.1 class's complete
 * behaviour on 26.1.2 APIs, and api-types.json renames its references to the replica. The contract is keyed by the library
 * module, its exact 1.21.1 version and the sha256 of every replicated 1.21.1 class file, which the port checks against the
 * project's resolved 1.21.1 classpath; the target coordinate must be the one dependencies.json pins. A replica exists only
 * where every member is reproduced exactly; the uses that would reach a member path the replica does not reproduce
 * (listed per class) fail closed.
 */
class Neo2612LibraryReplicas(private val modules: () -> List<ResolvedSourceModule> = { emptyList() },
                             private val contract: () -> String = { bundled(RESOURCE) }) {
    companion object {
        const val RESOURCE = "/rules/neoforge1211to2612/library-class-replicas.json"
        private const val DEPENDENCIES = "/rules/neoforge1211to2612/dependencies.json"
        private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        fun bundled(resource: String): String = requireNotNull(Neo2612LibraryReplicas::class.java.getResourceAsStream(resource)) { "Missing $resource" }
            .bufferedReader().use { it.readText() }
    }

    /** One replicated 1.21.1 class. [replica] is null for a class folded into another replica (an anonymous class). */
    data class ReplicaClass(val name: String, val classSha256: String, val replica: String?, val side: String?, val template: String?,
                            val templateSha256: String?, val projectReferences: Boolean, val nonNullConstructorArguments: List<Int>,
                            val sealedMembers: List<String>, val clientExtensionsOwner: Boolean, val customItemRenderer: Boolean)

    data class Library(val module: String, val sourceVersion: String, val targetCoordinate: String, val license: String,
                       val classes: List<ReplicaClass>, val placeholders: Map<String, String>)

    private val libraries: List<Library> by lazy {
        val document = Json.parseToJsonElement(contract()).jsonObject
        require(document["from"]?.jsonPrimitive?.content == "neoforge@1.21.1" && document["to"]?.jsonPrimitive?.content == "neoforge@26.1.2")
        document.getValue("libraries").jsonArray.map { element ->
            val library = element.jsonObject
            fun text(node: JsonObject, key: String) = node[key]?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
            Library(text(library, "module")!!, text(library, "sourceVersion")!!, text(library, "targetCoordinate")!!, text(library, "license")!!,
                library.getValue("classes").jsonArray.map { it.jsonObject }.map { entry ->
                    ReplicaClass(text(entry, "name")!!, text(entry, "classSha256")!!, text(entry, "replica"), text(entry, "side"), text(entry, "template"),
                        text(entry, "templateSha256"), entry["projectReferences"]?.jsonPrimitive?.boolean == true,
                        entry["nonNullConstructorArguments"]?.jsonArray.orEmpty().map { it.jsonPrimitive.int },
                        entry["sealedMembers"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content },
                        entry["clientExtensionsOwner"]?.jsonPrimitive?.boolean == true, entry["customItemRenderer"]?.jsonPrimitive?.boolean == true)
                },
                library["placeholders"]?.jsonObject.orEmpty().mapValues { it.value.jsonPrimitive.content })
        }
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name")) { "Missing replica template $name" }
        .bufferedReader().use { it.readText() }

    /** The replicas one project needs, with the facts other families consume. */
    inner class Plan internal constructor(private val project: Path, private val used: List<Library>, val customRendererItems: Set<String>) {
        private val owner = Neo2612Datagen().modId(project)
        private val commonPackage = "com.modporter.generated.$owner.v2612.libraries"
        private val clientPackage = "com.modporter.generated.$owner.v2612.client.render"
        private fun packageOf(entry: ReplicaClass) = if (entry.side == "client") clientPackage else commonPackage
        private fun qualified(library: Library, replica: String): String =
            library.classes.first { it.replica == replica }.let { "${packageOf(it)}.$replica" }

        /** Replica items whose 1.21.1 initializeClient the 26.1.2 client extension event must call (LegacyItemRendererModel). */
        val itemExtensionOwners: List<String> get() = used.flatMap { library -> library.classes.filter { it.clientExtensionsOwner }.map { qualified(library, it.replica!!) } }

        val isEmpty: Boolean get() = used.isEmpty()

        fun generated(): Map<Path, String> = used.flatMap { library ->
            library.classes.filter { it.replica != null }.map { entry ->
                var text = template(entry.template!!)
                check(sha256(text.toByteArray()) == entry.templateSha256) { "Replica template ${entry.template} does not match its contract sha256" }
                text = text.replace("@PACKAGE@", packageOf(entry)).replace("@CLASS@", entry.replica!!).replace("@MODID@", owner)
                for ((key, replica) in library.placeholders) text = text.replace(key, qualified(library, replica))
                check(!Regex("@[A-Z_]+@").containsMatchIn(text)) { "Unrendered placeholder in replica ${entry.replica}" }
                project.resolve("src/main/java/${packageOf(entry).replace('.', '/')}/${entry.replica}.java") to text
            }
        }.toMap()

        fun notes(): List<ReportNote> = used.flatMap { library ->
            library.classes.filter { it.replica != null }.map { entry ->
                ReportNote("Library class replicas", "`${entry.name}` (${library.module}:${library.sourceVersion}, class sha256 ${entry.classSha256.take(16)}, " +
                    "${library.license}) is absent from the pinned ${library.targetCoordinate}; its 1.21.1 behaviour is the generated `${qualified(library, entry.replica!!)}`")
            }
        }
    }

    /** Whether [unit] names [name] (import, qualified name, or an imported simple name). */
    private fun references(unit: CompilationUnit, name: String): Boolean {
        val simple = name.substringAfterLast('.')
        val pkg = name.substringBeforeLast('.')
        // A single-type or static import of the class is a use in itself; a package wildcard needs a simple-name use.
        if (unit.imports.any { !it.isAsterisk && (it.nameAsString == name || it.isStatic && it.nameAsString.startsWith("$name.")) ||
                it.isAsterisk && it.isStatic && it.nameAsString == name }) return true
        if (unit.findAll(FieldAccessExpr::class.java).any { it.toString() == name || it.toString().startsWith("$name.") } ||
            unit.findAll(ClassOrInterfaceType::class.java).any { it.toString().substringBefore('<') == name }) return true
        if (unit.imports.none { it.isAsterisk && !it.isStatic && it.nameAsString == pkg }) return false
        return unit.findAll(NameExpr::class.java).any { it.nameAsString == simple } || unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString == simple }
    }

    private fun resolvedName(type: ClassOrInterfaceType): String? = runCatching { type.resolve().asReferenceType().qualifiedName }.getOrNull()

    /**
     * The replicas [units] need, or an [IllegalArgumentException] naming the use that cannot be reproduced exactly. A
     * library class without a replica entry is not this family's concern (the target compiler gates it).
     */
    fun plan(project: Path, units: List<CompilationUnit>): Plan {
        val used = mutableListOf<Library>()
        val customRenderers = linkedSetOf<String>()
        val pins by lazy {
            Json.parseToJsonElement(requireNotNull(javaClass.getResourceAsStream(DEPENDENCIES)).bufferedReader().use { it.readText() }).jsonObject
                .getValue("pins").jsonArray.associate { it.jsonObject.getValue("module").jsonPrimitive.content to it.jsonObject.getValue("coordinate").jsonPrimitive.content }
        }
        for (library in libraries) {
            // A folded (anonymous) class has no name a project can write.
            val referenced = library.classes.filter { entry -> entry.replica != null && units.any { references(it, entry.name) } }
            if (referenced.isEmpty()) continue
            for (entry in referenced) require(entry.projectReferences) {
                "${entry.name} (${library.module}:${library.sourceVersion}) is absent from ${library.targetCoordinate}; its replica is reproduced only as " +
                    "reached through ${library.classes.filter { it.projectReferences }.joinToString { it.name.substringAfterLast('.') }}, and a direct project use " +
                    "can reach a member path it does not reproduce"
            }
            require(pins[library.module] == library.targetCoordinate) {
                "Replica of ${library.module} classes assumes the pinned ${library.targetCoordinate}, but dependencies.json pins ${pins[library.module]}"
            }
            // The exact 1.21.1 classes: module version and class file hashes on the project's resolved source classpath.
            val (group, name) = library.module.split(':')
            val resolved = modules().filter { it.group == group && it.module == name }.map { it.version to it.file }.distinct()
            require(resolved.isNotEmpty()) { "Replica of ${library.module} classes needs the 1.21.1 module on the resolved source classpath" }
            for ((version, file) in resolved) {
                require(version == library.sourceVersion) { "Replica of ${library.module} classes was derived from ${library.sourceVersion}; the project resolves $version" }
                ZipFile(file.toFile()).use { jar ->
                    for (entry in library.classes) {
                        val bytes = jar.getEntry(entry.name.replace('.', '/') + ".class")?.let { jar.getInputStream(it).use { input -> input.readBytes() } }
                        require(bytes != null && sha256(bytes) == entry.classSha256) {
                            "Replica of ${entry.name} was derived from class sha256 ${entry.classSha256.take(16)}; ${file.fileName} " +
                                (if (bytes == null) "lacks the class" else "holds sha256 ${sha256(bytes).take(16)}")
                        }
                    }
                }
            }
            for (entry in referenced) checkUses(units, entry, customRenderers)
            used += library
        }
        if (used.isNotEmpty()) require(Neo2612ModMetadata.modIdOrNull(project) != null) { "Library class replicas need a literal owning mod_id for their generated package" }
        return Plan(project, used, customRenderers)
    }

    /** Constructor arguments that must be non-null and members no project class may override, per [entry]. */
    private fun checkUses(units: List<CompilationUnit>, entry: ReplicaClass, customRenderers: MutableSet<String>) {
        fun nonNull(expression: Expression) = expression is MethodReferenceExpr || expression is LambdaExpr || expression is ObjectCreationExpr
        fun argumentsProven(arguments: List<Expression>, site: Node) {
            for (index in entry.nonNullConstructorArguments) require(index < arguments.size && nonNull(arguments[index])) {
                "${entry.name.substringAfterLast('.')} argument ${index + 1} may be null, which 1.21.1 handed to a member path the replica does not reproduce: $site"
            }
        }
        // Project classes extending the library class, transitively.
        val subclasses = linkedSetOf<String>()
        var grown = true
        while (grown) {
            grown = false
            for (type in units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }) {
                val qualified = type.fullyQualifiedName.orElse(null) ?: continue
                if (qualified in subclasses) continue
                if (type.extendedTypes.any { resolvedName(it).let { name -> name == entry.name || name in subclasses } }) { subclasses += qualified; grown = true }
            }
        }
        if (entry.customItemRenderer) customRenderers += setOf(entry.name) + subclasses
        for (unit in units) {
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { it.fullyQualifiedName.orElse(null) in subclasses }) {
                type.methods.firstOrNull { it.nameAsString in entry.sealedMembers }?.let { method ->
                    throw IllegalArgumentException("${type.nameAsString} overrides ${entry.name.substringAfterLast('.')}#${method.nameAsString}, which the replica's " +
                        "reproduced member paths rely on: ${method.declarationAsString}")
                }
                for (constructor in type.constructors) for (call in constructor.findAll(ExplicitConstructorInvocationStmt::class.java)) {
                    if (call.isThis) continue
                    val parent = type.extendedTypes.singleOrNull()?.let(::resolvedName)
                    if (parent == entry.name) argumentsProven(call.arguments, call)
                }
            }
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                if (resolvedName(creation.type) != entry.name) continue
                creation.anonymousClassBody.orElse(null)?.filterIsInstance<MethodDeclaration>()?.firstOrNull { it.nameAsString in entry.sealedMembers }?.let { method ->
                    throw IllegalArgumentException("An anonymous ${entry.name.substringAfterLast('.')} overrides #${method.nameAsString}, which the replica relies on: $creation")
                }
                argumentsProven(creation.arguments, creation)
            }
            if (entry.nonNullConstructorArguments.isNotEmpty()) for (reference in unit.findAll(MethodReferenceExpr::class.java)) {
                if (reference.identifier != "new") continue
                val scope = reference.scope as? TypeExpr ?: continue
                val type = scope.type as? ClassOrInterfaceType ?: continue
                require(resolvedName(type) != entry.name && resolvedName(type) !in subclasses) {
                    "A constructor reference hides the ${entry.name.substringAfterLast('.')} arguments the replica needs non-null: $reference"
                }
            }
        }
    }

    /**
     * Blocks of the 1.21.1 entity-scene families (bed, banner, skull, shulker box) that the vanilla
     * BlockEntityWithoutLevelRenderer drew only when their item supplied no custom renderer: the [families] classes whose every
     * instance is the value of a registry holder (a static final field initialized by a call given `() -> new C(...)`) for
     * which some project creation of a [customRenderers] item takes that holder's block (`HOLDER.get()`, or a name under an
     * enclosing `if (name == HOLDER.get())`). The generated entity-scene model asserts the same at runtime.
     */
    fun entitySceneBlocks(units: List<CompilationUnit>, families: Set<String>, customRenderers: Set<String>): Set<String> {
        if (families.isEmpty() || customRenderers.isEmpty()) return emptySet()
        val declarations = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }
        fun subclasses(root: String): Set<String> {
            val found = linkedSetOf(root)
            var grown = true
            while (grown) {
                grown = false
                for (type in declarations) {
                    val qualified = type.fullyQualifiedName.orElse(null) ?: continue
                    if (qualified !in found && type.extendedTypes.any { resolvedName(it) in found }) { found += qualified; grown = true }
                }
            }
            return found
        }
        fun holderOf(site: Expression): String? {
            val lambda = when (val parent = site.parentNode.orElse(null)) {
                is LambdaExpr -> parent
                // An expression lambda's body is an expression statement.
                is ExpressionStmt -> parent.parentNode.orElse(null) as? LambdaExpr
                is ReturnStmt -> (parent.parentNode.orElse(null)?.parentNode?.orElse(null) as? LambdaExpr)
                    ?.takeIf { (it.body as? com.github.javaparser.ast.stmt.BlockStmt)?.statements?.size == 1 }
                else -> null
            }
            val argument: Expression = if (site is MethodReferenceExpr) site else lambda?.takeIf { it.parameters.isEmpty() } ?: return null
            val call = argument.parentNode.orElse(null) as? MethodCallExpr ?: return null
            if (call.arguments.none { it === argument }) return null
            val variable = call.parentNode.orElse(null) as? VariableDeclarator ?: return null
            val field = variable.parentNode.orElse(null) as? FieldDeclaration ?: return null
            if (!field.isStatic || !field.isFinal) return null
            val owner = field.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)?.fullyQualifiedName?.orElse(null) ?: return null
            return "$owner.${variable.nameAsString}"
        }
        val covered = coveredHolders(units, customRenderers)
        val proven = linkedSetOf<String>()
        for (family in families) {
            val classes = subclasses(family)
            val holders = linkedSetOf<String>()
            var bound = true
            for (unit in units) {
                for (creation in unit.findAll(ObjectCreationExpr::class.java).filter { resolvedName(it.type) in classes }) {
                    holderOf(creation)?.let { holders += it } ?: run { bound = false }
                }
                for (reference in unit.findAll(MethodReferenceExpr::class.java).filter { it.identifier == "new" }) {
                    val parentCall = reference.parentNode.orElse(null) as? MethodCallExpr
                    if (parentCall != null && parentCall.nameAsString == "simpleCodec" && parentCall.arguments.singleOrNull() === reference) continue
                    val type = ((reference.scope as? TypeExpr)?.type as? ClassOrInterfaceType) ?: continue
                    if (resolvedName(type) in classes) holderOf(reference)?.let { holders += it } ?: run { bound = false }
                }
            }
            if (bound && holders.isNotEmpty() && holders.all { it in covered }) proven += family
        }
        return proven
    }

    /**
     * The registration names of the registry holders (static final fields initialized by a call whose first argument is a
     * name literal, `register("name", ...)`) whose block some project creation of a [customRenderers] item takes. A model
     * of the same item path names an item that plausibly carries the replica's custom renderer; the generated item model
     * asserts at runtime that the rendered item has it.
     */
    fun customRendererHolderNames(units: List<CompilationUnit>, customRenderers: Set<String>): Set<String> {
        if (customRenderers.isEmpty()) return emptySet()
        val covered = coveredHolders(units, customRenderers)
        val names = linkedSetOf<String>()
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val owner = type.fullyQualifiedName.orElse(null) ?: continue
            for (field in type.fields.filter { it.isStatic && it.isFinal }) for (variable in field.variables) {
                if ("$owner.${variable.nameAsString}" !in covered) continue
                val call = variable.initializer.orElse(null) as? MethodCallExpr ?: continue
                (call.arguments.firstOrNull() as? StringLiteralExpr)?.let { names += it.asString() }
            }
        }
        return names
    }

    /** Registry holders (`Owner.FIELD`) whose block some project creation of a [customRenderers] item takes. */
    private fun coveredHolders(units: List<CompilationUnit>, customRenderers: Set<String>): Set<String> {
        fun holderRead(expression: Expression?): String? {
            val call = (expression as? EnclosedExpr)?.inner?.let { it as? MethodCallExpr } ?: expression as? MethodCallExpr ?: return null
            if (call.nameAsString != "get" || call.arguments.isNotEmpty()) return null
            val field = runCatching {
                when (val scope = call.scope.orElse(null)) {
                    is NameExpr -> scope.resolve()
                    is FieldAccessExpr -> scope.resolve()
                    else -> null
                }
            }.getOrNull() ?: return null
            if (!field.isField) return null
            return "${field.asField().declaringType().qualifiedName}.${field.name}"
        }
        // A local resolves to its declarator or to the declaration expression holding it.
        fun local(name: NameExpr): Node? = when (val node = runCatching { name.resolve().toAst().orElse(null) }.getOrNull()) {
            is VariableDeclarator, is Parameter -> node
            is VariableDeclarationExpr -> node.variables.singleOrNull { it.nameAsString == name.nameAsString }
            else -> null
        }
        fun reassigned(declaration: Node, scope: Node) = scope.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.let(::local) === declaration } ||
            scope.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.let(::local) === declaration }
        // Holders whose block some custom-renderer item creation takes.
        val covered = linkedSetOf<String>()
        for (unit in units) for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (resolvedName(creation.type) !in customRenderers || creation.arguments.isEmpty()) continue
            val block = creation.getArgument(0)
            holderRead(block)?.let { covered += it; return@let }
            val name = block as? NameExpr ?: continue
            val declaration = local(name) ?: continue
            val method = creation.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).orElse(null) ?: continue
            if (reassigned(declaration, method)) continue
            var child: Node = creation
            var parent = creation.parentNode.orElse(null)
            while (parent != null && parent !== method) {
                if (parent is IfStmt && parent.thenStmt === child) {
                    val condition = (parent.condition as? EnclosedExpr)?.inner ?: parent.condition
                    val equality = condition as? BinaryExpr
                    if (equality != null && equality.operator == BinaryExpr.Operator.EQUALS) {
                        val (left, right) = equality.left to equality.right
                        val holder = when {
                            left is NameExpr && local(left) === declaration -> holderRead(right)
                            right is NameExpr && local(right) === declaration -> holderRead(left)
                            else -> null
                        }
                        if (holder != null) covered += holder
                    }
                }
                child = parent
                parent = parent.parentNode.orElse(null)
            }
        }
        return covered
    }
}
