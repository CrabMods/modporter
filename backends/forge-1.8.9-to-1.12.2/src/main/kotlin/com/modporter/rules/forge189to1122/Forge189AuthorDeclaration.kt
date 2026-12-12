package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.io.ByteArrayInputStream
import java.net.URI
import java.nio.file.Path
import java.util.jar.JarFile
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType
import javax.lang.model.util.Elements
import javax.tools.*

/**
 * Optional ordinary project declaration for a bounded, otherwise self-contained source cohort.
 * An author release is an input, not a compiler authority. Never put it on either compiler path,
 * follow its manifest, synthesize symbols, execute code or admit a bundled platform class.
 */
internal class Forge189AuthorDeclaration private constructor(private val name: String, bytes: ByteArray) {
    private val declaration = object : SimpleJavaFileObject(
        URI.create("author:///" + name.replace('.', '/') + ".class"), JavaFileObject.Kind.CLASS) {
        override fun openInputStream() = ByteArrayInputStream(bytes)
    }
    private val pkg = name.substringBeforeLast('.')

    fun manager(base: StandardJavaFileManager): JavaFileManager {
        val location = StandardLocation.CLASS_PATH
        val kind = JavaFileObject.Kind.CLASS
        require(base.getJavaFileForInput(location, name, kind) == null) { "Declaration shadows a compiler input" }
        return object : ForwardingJavaFileManager<StandardJavaFileManager>(base) {
            override fun list(where: JavaFileManager.Location, packageName: String,
                              kinds: Set<JavaFileObject.Kind>, recurse: Boolean): Iterable<JavaFileObject> {
                val files = super.list(where, packageName, kinds, recurse)
                if (where != location || kind !in kinds || packageName != pkg) return files
                return files.toList() + declaration
            }
            override fun getJavaFileForInput(where: JavaFileManager.Location, className: String,
                                             requested: JavaFileObject.Kind): JavaFileObject? =
                if (where == location && className == name && requested == kind) declaration
                else super.getJavaFileForInput(where, className, requested)
            override fun inferBinaryName(where: JavaFileManager.Location, file: JavaFileObject): String? =
                if (file === declaration) name else super.inferBinaryName(where, file)
        }
    }

    /** A companion may only supply unrelated, directly selected public static fields. */
    fun trace(units: List<CompilationUnitTree>, trees: Trees, elements: Elements): List<String> {
        val owner = elements.getTypeElement(name)
        require(owner != null && owner.qualifiedName.contentEquals(name) && trees.getPath(owner) == null &&
            owner.nestingKind == NestingKind.TOP_LEVEL && owner.kind == ElementKind.CLASS &&
            Modifier.PUBLIC in owner.modifiers) { "Unresolved or shadowed project declaration" }
        val traces = mutableListOf<String>()
        for (unit in units) {
            val imported = unit.imports.singleOrNull { !it.isStatic && it.qualifiedIdentifier.toString() == name }
            val start = traces.size
            object : TreePathScanner<Unit, Unit>() {
                override fun visitImport(t: ImportTree, v: Unit?) {
                    require(t === imported || !t.qualifiedIdentifier.toString().startsWith("$name.")) {
                        "Static or nested companion imports are unsupported"
                    }
                }
                private fun check(t: ExpressionTree) {
                    if (trees.getElement(currentPath) != owner) return
                    val path = currentPath.parentPath
                    val field = trees.getElement(path) as? VariableElement
                    val type = (field?.asType() as? DeclaredType)?.asElement() as? TypeElement
                    require(imported != null && unit.packageName?.toString()?.substringBefore('.') == name.substringBefore('.') &&
                        t is IdentifierTree && (path.leaf as? MemberSelectTree)?.expression === t &&
                        field != null && field.kind == ElementKind.FIELD && field.enclosingElement == owner &&
                        field.modifiers.containsAll(setOf(Modifier.PUBLIC, Modifier.STATIC)) &&
                        field.constantValue == null && type != null && type != owner && trees.getPath(type) == null &&
                        field.asType().toString() == type.qualifiedName.toString()) { "Companion is not an unrelated direct field read" }
                    val site = path.parentPath.leaf
                    require(site is MemberSelectTree && site.expression === path.leaf ||
                        site is MethodInvocationTree && site.arguments.firstOrNull() === path.leaf) {
                        "Companion field writes or escapes are not supported"
                    }
                    val call = if (site is MemberSelectTree) path.parentPath.parentPath else path.parentPath
                    val target = trees.getElement(call) as? ExecutableElement
                    require(call.leaf is MethodInvocationTree && target != null && !target.isVarArgs &&
                        target.typeParameters.isEmpty() && target.enclosingElement != owner &&
                        trees.getPath(target.enclosingElement) == null) { "Unverified companion field consumer" }
                    val line = unit.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(unit, t))
                    traces += listOf(unit.sourceFile.toUri(), line, name, field.simpleName, field.asType(),
                        field.modifiers.map { it.name }.sorted(), target.enclosingElement, target, target.returnType).joinToString("|")
                }
                override fun visitIdentifier(t: IdentifierTree, v: Unit?) { check(t); super.visitIdentifier(t, v) }
                override fun visitMemberSelect(t: MemberSelectTree, v: Unit?) { check(t); super.visitMemberSelect(t, v) }
            }.scan(unit, null)
            require(imported == null || traces.size > start) { "Unused project declaration" }
        }
        require(traces.isNotEmpty()) { "No verified reads from the declaration" }
        return traces
    }

    companion object {
        const val version = "forge189-external-project-declaration-v1"
        fun read(jar: Path, name: String, digest: String): Forge189AuthorDeclaration {
            require(name.length <= 200 && name.matches(Regex("[a-zA-Z_][a-zA-Z0-9_]*(?:[.][a-zA-Z_][a-zA-Z0-9_]*)+")) &&
                name.substringBefore('.') !in setOf("java", "javax", "sun", "jdk") &&
                listOf("net.minecraft.", "net.minecraftforge.", "org.apache.", "org.lwjgl.", "io.netty.",
                    "com.google.", "com.mojang.", "com.sun.", "org.objectweb.", "com.modporter.").none(name::startsWith)) {
                "Expected an authored top-level binary class name"
            }
            val entryName = name.replace('.', '/') + ".class"
            val bytes = JarFile(jar.toFile(), false).use { file ->
                val entry = requireNotNull(file.entries().asSequence().singleOrNull { it.name == entryName }) {
                    "Missing or duplicate author declaration"
                }
                require(entry.size in 1..1048576) { "Oversized project declaration" }
                file.getInputStream(entry).use { it.readNBytes(1048577) }
            }
            require(bytes.size in 10..1048576 && ForgeObservedJavaInventory.sha256(bytes) == digest &&
                java.nio.ByteBuffer.wrap(bytes).int == 0xcafebabe.toInt() && bytes[6].toInt() == 0 &&
                bytes[7].toInt() in 45..52) {
                "Project declaration bytes do not match"
            }
            return Forge189AuthorDeclaration(name, bytes)
        }
    }
}
