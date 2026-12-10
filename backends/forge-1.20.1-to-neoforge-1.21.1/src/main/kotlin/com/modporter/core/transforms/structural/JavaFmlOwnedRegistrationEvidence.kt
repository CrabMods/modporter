package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.CallableDeclaration
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.ConstructorDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Tiny admission grammar; it is deliberately not a TOML reader/re-writer. */
internal object JavaFmlOwnedModDescriptor {
    private val topKey = Regex("""^([A-Za-z_][A-Za-z0-9_-]*)\s*=\s*(.*)$""")
    private val modId = Regex("[a-z][a-z0-9_]{1,63}")
    private val basicAtom = Regex("""^(?:"([^"\\]*)"|'([^']*)')\s*(?:#.*)?$""")
    private val tableLine = Regex("""^(?:\[\[[A-Za-z0-9_.-]+]]|\[[A-Za-z0-9_.-]+])\s*(?:#.*)?$""")
    // Only ordinary descriptor-leading metadata is needed. Statements this
    // admission grammar doesn't own before the first [[mods]] simply abstain.
    private val scalar = Regex("""^(?:"(?:[^"\\]|\\.)*"|'[^']*'|true|false|[0-9]+)\s*(?:#.*)?$""")

    fun read(module: Path): String? {
        val dir = module.resolve("src/main/resources/META-INF")
        val descriptors = listOf("mods.toml", "neoforge.mods.toml").map(dir::resolve)
            .filter { Files.exists(it, NOFOLLOW_LINKS) }
        val descriptor = descriptors.singleOrNull() ?: return null
        if (!ordinaryOwnedFile(module, descriptor)) return null
        return parse(Files.readString(descriptor))
    }

    fun parse(source: String): String? {
        if ('\r' in source.replace("\r\n", "")) return null
        var zone = Zone.TOP
        var multi: String? = null
        var foundEntry = false
        var loader: String? = null
        var owner: String? = null
        val topKeys = mutableSetOf<String>()
        val modKeys = mutableSetOf<String>()
        val ordinaryTables = mutableSetOf<String>()
        val additionalKeys = mutableSetOf<String>()
        for (raw in source.lineSequence()) {
            val line = raw.trim()
            if (multi != null) {
                val delimiter = multi
                val close = line.indexOf(delimiter)
                if (close < 0) continue
                if (!validMultilineEnd(line, delimiter, close)) return null
                multi = null
                continue
            }
            if (line.isEmpty() || line.startsWith('#')) continue
            if (line.startsWith('[')) {
                if (!tableLine.matches(line)) return null
                val header = line.substringBefore('#').trimEnd()
                if (header == "[[mods]]") {
                    if (foundEntry || zone != Zone.TOP) return null
                    foundEntry = true
                    zone = Zone.MOD
                } else {
                    if (!foundEntry) return null
                    val name = header.trim('[', ']')
                    if (name == "mods" || name.substringBefore('.') in topKeys ||
                        (!header.startsWith("[[") && !ordinaryTables.add(name))) return null
                    additionalKeys.clear()
                    zone = Zone.OTHER
                }
                continue
            }
            val keyValue = topKey.matchEntire(line) ?: return null
            val (key, value) = keyValue.destructured
            when (zone) {
                Zone.TOP -> {
                    if (!topKeys.add(key)) return null
                    if (key == "modLoader") loader = atom(value) ?: return null
                }
                Zone.MOD -> {
                    if (!modKeys.add(key)) return null
                    if (key == "modId") owner = atom(value)?.takeIf(modId::matches) ?: return null
                }
                Zone.OTHER -> {
                    // The loader declaration must not be masquerading as a table entry.
                    if (key == "modLoader" || !additionalKeys.add(key)) return null
                }
            }
            if (value.startsWith("\"\"\"") || value.startsWith("'''")) {
                val delimiter = value.take(3)
                // Skip actual multiline content, rather than parsing a fake top-level
                // loader or extra [[mods]] line inside it. Escaped closers abstain.
                val end = value.indexOf(delimiter, 3)
                if (end < 0) multi = delimiter
                else if (!validMultilineEnd(value, delimiter, end)) return null
            } else if (!scalar.matches(value)) {
                // Unknown arrays, quoted/dotted keys, unbounded escapes, and inline
                // TOML shape are not silently read as instance ownership.
                return null
            }
        }
        if (multi != null || !foundEntry || loader != "javafml") return null
        return owner
    }

    private fun validMultilineEnd(value: String, delimiter: String, close: Int): Boolean {
        if (delimiter.startsWith('"') && "\\" in value.substring(0, close)) return false
        val rest = value.substring(close + delimiter.length).trim()
        return rest.isEmpty() || rest.startsWith('#')
    }

    private fun atom(s: String): String? {
        val v = basicAtom.matchEntire(s) ?: return null
        return v.groups[1]?.value ?: v.groups[2]?.value
    }

    private enum class Zone { TOP, MOD, OTHER }

    fun ordinaryOwnedFile(module: Path, file: Path): Boolean {
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return false
        val root = module.toAbsolutePath().normalize()
        val rel = file.toAbsolutePath().normalize()
        return rel.startsWith(root) && file.toRealPath() == root.toRealPath().resolve(root.relativize(rel))
    }
}

/**
 * Conservative same-thread ownership analysis over the whole selected module. Admission metadata comes from the selected
 * JavaFML module and cannot broaden a loading scope or impersonate another entry.
 */
internal object JavaFmlSynchronousEntryOwnersProof {
    private const val LEGACY = "FMLJavaModLoadingContext"
    private val modAnnotations = setOf("net.minecraftforge.fml.common.Mod", "net.neoforged.fml.common.Mod")
    private val legacyTypes = setOf(
        "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext",
        "net.neoforged.fml.javafmlmod.FMLJavaModLoadingContext"
    )
    private val loaderBus = setOf("net.neoforged.bus.api.IEventBus")
    private val container = setOf("net.neoforged.fml.ModContainer")
    private data class UnitFile(val key: String, val unit: CompilationUnit)
    private data class Owner(val fqn: String, val file: UnitFile, val type: ClassOrInterfaceDeclaration)
    private data class Entry(val owner: Owner, val constructor: ConstructorDeclaration)
    data class Evidence(val admitted: Map<String, Int>, val provenEdges: Set<String>, val held: Map<String, Int>)

    fun verify(sources: Map<String, String>, metadataId: String, allowLegacyConstructor: Boolean = false): Evidence? {
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val units = sources.map { (key, source) ->
            val parsed = parser.parse(source)
            if (!parsed.isSuccessful) return null
            UnitFile(key, parsed.result.orElse(null) ?: return null)
        }
        val owners = linkedMapOf<String, Owner>()
        for (file in units) {
            val pkg = file.unit.packageDeclaration.orElse(null)?.nameAsString
            for (root in file.unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                fun record(node: ClassOrInterfaceDeclaration, namespace: String?): Boolean {
                    val fqn = if (namespace == null) node.nameAsString else "$namespace.${node.nameAsString}"
                    val owner = Owner(fqn, file, node)
                    if (owners.putIfAbsent(fqn, owner) != null) return false
                    return node.members.filterIsInstance<ClassOrInterfaceDeclaration>().all { record(it, fqn) }
                }
                if (!record(root, pkg)) return null
            }
        }
        // Literal/own string field only; no replacing metadata or treating it as an executable.
        val entries = owners.values.mapNotNull { candidate ->
            val annotation = candidate.type.annotations.singleOrNull {
                explicitType(it.nameAsString, candidate.file.unit, modAnnotations)
            } ?: return@mapNotNull null
            val value = if (annotation.isSingleMemberAnnotationExpr) annotation.asSingleMemberAnnotationExpr().memberValue
                else return@mapNotNull null
            val bound = when {
                value.isStringLiteralExpr -> value.asStringLiteralExpr().asString()
                value.isNameExpr || value.isFieldAccessExpr -> {
                    val field = if (value is FieldAccessExpr) {
                        if (value.scope !is NameExpr || value.scope.asNameExpr().nameAsString != candidate.type.nameAsString) return@mapNotNull null
                        value.nameAsString
                    } else value.asNameExpr().nameAsString
                    candidate.type.members.filterIsInstance<FieldDeclaration>()
                        .filter { it.isStatic && it.isFinal }
                        .flatMap { it.variables }
                        .singleOrNull { it.nameAsString == field && it.typeAsString == "String" }
                        ?.initializer?.orElse(null)?.takeIf { it.isStringLiteralExpr }?.asStringLiteralExpr()?.asString()
                }
                else -> null
            } ?: return null
            val ctor = candidate.type.constructors.filter { it.isPublic }.singleOrNull() ?: return null
            val parameterTypes = ctor.parameters.map { it.typeAsString }
            val native = parameterTypes.size == 2 && parameterTypes.toSet() == setOf("IEventBus", "ModContainer") &&
                explicitType("IEventBus", candidate.file.unit, loaderBus) &&
                explicitType("ModContainer", candidate.file.unit, container)
            val legacy = (parameterTypes.isEmpty() || (parameterTypes.size == 1 &&
                explicitType(parameterTypes.single(), candidate.file.unit, legacyTypes))) &&
                explicitType(annotation.nameAsString, candidate.file.unit, setOf("net.minecraftforge.fml.common.Mod"))
            if ((!native && !(allowLegacyConstructor && legacy)) || bound != metadataId || candidate.type.isInterface || candidate.type.parentNode.orElse(null) !== candidate.file.unit) return null
            Entry(candidate, ctor)
        }
        val root = entries.singleOrNull() ?: return null
        val packagePrefixShadows = setOf("com", "net", "java", LEGACY)
        if (owners.values.any { it.type.nameAsString in packagePrefixShadows } ||
            units.any { file ->
                file.unit.findAll(com.github.javaparser.ast.body.TypeDeclaration::class.java)
                    .any { it.nameAsString in packagePrefixShadows }
            }) return null
        val marked = owners.values.flatMap { o ->
            o.type.methods.flatMap { m ->
                immediateCalls(m).filter { call ->
                    isScopedGetter(call, o.file.unit)
                }.map { call -> Triple(o, m, call) }
            }
        }
        val visited = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<CallableDeclaration<*>, Boolean>())
        val edges = linkedSetOf<String>()
        fun enter(from: Owner, caller: CallableDeclaration<*>) {
            if (!visited.add(caller)) return
            for (call in immediateCalls(caller)) {
                // Only a unique, zero-argument direct static registration call can carry
                // this proof. Do not descend callbacks, virtual dispatch or supplier work.
                if (call.nameAsString != "register" || call.arguments.isNotEmpty() || call.typeArguments.isPresent)
                    continue
                val name = call.scope.orElse(null) as? NameExpr ?: continue
                val target = resolveProjectOwner(from, name, owners) ?: continue
                val candidates = target.type.methods.filter { it.nameAsString == call.nameAsString && it.parameters.isEmpty() }
                val callee = candidates.singleOrNull()?.takeIf { it.isStatic && it.body.isPresent } ?: continue
                edges.add("${from.fqn}#${caller.nameAsString} -> ${target.fqn}#${callee.nameAsString}")
                enter(target, callee)
            }
        }
        enter(root.owner, root.constructor)
        val admitted = marked.filter { (_, m, _) -> m in visited }.groupingBy { it.first.file.key }.eachCount()
        val held = marked.filterNot { (_, m, _) -> m in visited }.groupingBy { it.first.file.key }.eachCount()
        return Evidence(admitted, edges, held)
    }

    private fun explicitType(text: String, unit: CompilationUnit, owners: Set<String>): Boolean {
        if (text in owners) return true
        if (text.contains('.') || unit.imports.any { it.isAsterisk }) return false
        return unit.imports.count { !it.isStatic && !it.isAsterisk && it.name.identifier == text && it.nameAsString in owners } == 1
    }

    private fun immediatelyIn(call: MethodCallExpr, method: Node): Boolean {
        var n = call.parentNode.orElse(null)
        while (n != null && n !== method) {
            if (n is LambdaExpr || n is CallableDeclaration<*> ||
                (n is ObjectCreationExpr && n.anonymousClassBody.isPresent)) return false
            n = n.parentNode.orElse(null)
        }
        return n === method
    }

    private fun immediateCalls(declaration: CallableDeclaration<*>): List<MethodCallExpr> =
        declaration.findAll(MethodCallExpr::class.java).filter { immediatelyIn(it, declaration) }

    private fun isScopedGetter(call: MethodCallExpr, unit: CompilationUnit): Boolean {
        if (call.nameAsString != "getModEventBus" || call.arguments.isNotEmpty() || call.typeArguments.isPresent) return false
        val get = call.scope.orElse(null) as? MethodCallExpr ?: return false
        return get.nameAsString == "get" && get.arguments.isEmpty() && !get.typeArguments.isPresent &&
            explicitType(get.scope.orElse(null)?.toString() ?: return false, unit, legacyTypes)
    }

    private fun resolveProjectOwner(
        from: Owner,
        name: NameExpr,
        allOwners: Map<String, Owner>
    ): Owner? {
        val key = name.nameAsString
        val unit = from.file.unit
        if (unit.imports.any { it.isAsterisk } ||
            from.type.extendedTypes.isNotEmpty() || from.type.implementedTypes.isNotEmpty()) return null
        if (unit.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).any { it.nameAsString == key } ||
            unit.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString == key } ||
            unit.findAll(com.github.javaparser.ast.type.TypeParameter::class.java).any { it.nameAsString == key } ||
            unit.findAll(com.github.javaparser.ast.stmt.LocalClassDeclarationStmt::class.java)
                .any { it.classDeclaration.nameAsString == key }) return null
        val imports = unit.imports.filter { it.name.identifier == key }
        if (imports.any { it.isStatic } || imports.size > 1) return null
        val nested = allOwners["${from.fqn}.$key"]
        val pkg = unit.packageDeclaration.orElse(null)?.nameAsString
        val samePackage = allOwners[if (pkg == null) key else "$pkg.$key"]
        val imported = imports.singleOrNull()?.nameAsString?.let { allOwners[it] }
        val candidates = listOfNotNull(nested, samePackage, imported).distinctBy { it.fqn }
        if (imports.isNotEmpty() && imported == null) return null
        if (candidates.size != 1) return null
        val target = candidates.single()
        if (target.type.extendedTypes.isNotEmpty() || target.type.implementedTypes.isNotEmpty()) return null
        // Only class literals of owning lexical types are admitted; custom classpath
        // proof is a separate module-level condition of route use.
        if (target.type.parentNode.orElse(null) !is CompilationUnit && !target.type.isStatic) return null
        return target
    }
}
