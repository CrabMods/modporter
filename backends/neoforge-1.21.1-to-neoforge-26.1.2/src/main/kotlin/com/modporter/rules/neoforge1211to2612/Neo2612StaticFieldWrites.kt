package com.modporter.rules.neoforge1211to2612

import com.modporter.platforms.neoforge.neoForgeGradleProcess
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.AnnotationExpr
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.io.path.*

/** A static field by its binary owner (`pkg/Outer$Inner`) and name. */
data class StaticField(val owner: String, val name: String) {
    val display get() = owner.replace('/', '.').replace('$', '.') + "." + name
}

/**
 * Proof that a static field which is not final is never written after its owner's class initialization, so a value
 * computed from it once equals the value computed on every call. It covers the port's resolved 26.1.2 runtime closure
 * (every class file, including jar-in-jar archives) and the project's own sources (the classes they compile to):
 * - no `putstatic` of the field outside its owner's `<clinit>`;
 * - no `putstatic` of a same-named own field in a class that names the owner (a mixin `@Shadow @Mutable` write);
 * - no class that holds the field name as a string constant and either names the owner or uses a reflective
 *   write API (`Field.set*`, `MethodHandles.Lookup` static setters and var handles, `Unsafe.put*`,
 *   `ObfuscationReflectionHelper.setPrivateValue`), the identifiable reflective write paths;
 * - no source assignment to the field, no source string literal equal to its name, no source mixin naming the owner.
 * Any finding fails closed; the evidence becomes a report note.
 */
internal object Neo2612StaticFieldWrites {
    private val reflectiveWrites = mapOf(
        "java/lang/reflect/Field" to Regex("set(Boolean|Byte|Char|Short|Int|Long|Float|Double)?"),
        "java/lang/invoke/MethodHandles\$Lookup" to Regex("findStaticSetter|findStaticVarHandle|unreflectSetter|unreflectVarHandle"),
        "sun/misc/Unsafe" to Regex("put.*"),
        "jdk/internal/misc/Unsafe" to Regex("put.*"),
        "net/neoforged/fml/util/ObfuscationReflectionHelper" to Regex("setPrivateValue"))

    /** The closure half of the proof; [sources] is the number of project sources [sourceWrites] already cleared. */
    fun prove(fields: Collection<StaticField>, closure: List<Path>, sources: Int): List<ReportNote> {
        if (fields.isEmpty()) return emptyList()
        require(closure.isNotEmpty()) { "The 26.1.2 runtime closure is empty" }
        val findings = fields.associateWith { mutableListOf<String>() }
        val owners = fields.associateWith { mutableListOf<String>() }
        val naming = fields.associateWith { mutableListOf<String>() }
        val digest = MessageDigest.getInstance("SHA-256")
        var classes = 0
        for (artifact in closure.map { it.toAbsolutePath().normalize() }.distinct().sorted()) {
            require(artifact.exists()) { "26.1.2 runtime closure member is missing: $artifact" }
            val label = artifact.fileName.toString()
            fun visit(location: String, bytes: ByteArray) {
                classes++
                for (field in fields) {
                    // Every reference to the field (Fieldref, String constant) needs its name as a constant-pool UTF-8 entry.
                    if (!contains(bytes, field.name.toByteArray(Charsets.UTF_8))) continue
                    naming.getValue(field) += location
                    scanClass(field, location, bytes, owners.getValue(field), findings.getValue(field))
                }
            }
            if (artifact.isDirectory()) {
                Files.walk(artifact).use { paths -> paths.filter { it.isRegularFile() && it.extension == "class" }.sorted().toList() }.forEach { file ->
                    val bytes = file.readBytes()
                    digest.update(artifact.relativize(file).toString().replace('\\', '/').toByteArray()); digest.update(bytes)
                    visit("$label!/${artifact.relativize(file).toString().replace('\\', '/')}", bytes)
                }
            } else {
                val bytes = artifact.readBytes()
                digest.update(label.toByteArray()); digest.update(bytes)
                archive(label, bytes, ::visit)
            }
        }
        val notes = mutableListOf<ReportNote>()
        val closureDigest = digest.digest().joinToString("") { "%02x".format(it) }
        for (field in fields) {
            val found = owners.getValue(field)
            require(found.isNotEmpty()) { "${field.display} is not declared by any class of the 26.1.2 runtime closure (${closure.size} artifacts)" }
            require(findings.getValue(field).isEmpty()) {
                "${field.display} is not final and may be written after class initialization: ${findings.getValue(field).take(8).joinToString("; ")}"
            }
            notes += ReportNote("Static field immutability", "${field.display}: no putstatic outside ${field.owner}.<clinit>, no mixin shadow write and no " +
                "identifiable reflective write in ${closure.size} 26.1.2 runtime artifacts ($classes class files, closure sha256 ${closureDigest.take(16)}; " +
                "declared by ${found.joinToString()}; ${naming.getValue(field).size} classes name it) or in $sources project sources")
        }
        return notes
    }

    private fun archive(label: String, bytes: ByteArray, visit: (String, ByteArray) -> Unit) {
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.isDirectory) continue
                when {
                    entry.name.endsWith(".class") -> visit("$label!/${entry.name}", zip.readBytes())
                    // jar-in-jar libraries are loaded at runtime too
                    entry.name.endsWith(".jar") -> archive("$label!/${entry.name}", zip.readBytes(), visit)
                }
            }
        }
    }

    private fun scanClass(field: StaticField, location: String, bytes: ByteArray, owners: MutableList<String>, findings: MutableList<String>) {
        val file = runCatching { javassist.bytecode.ClassFile(DataInputStream(ByteArrayInputStream(bytes))) }.getOrElse {
            findings += "$location names ${field.name} but is not a readable class file"; return
        }
        val pool = file.constPool
        val self = file.name.replace('.', '/')
        if (self == field.owner && file.fields.map { it as javassist.bytecode.FieldInfo }
                .any { it.name == field.name && it.accessFlags and javassist.bytecode.AccessFlag.STATIC != 0 }) owners += location
        val ownerNamed = contains(bytes, field.owner.toByteArray()) || contains(bytes, field.owner.replace('/', '.').toByteArray())
        // A mixin can alias the field (`@Shadow @Mutable` own field, `@Accessor` setter) without naming it in a Fieldref:
        // its own field prints without an owner (javap `Field KEY_CODEC`). A mixin naming the owner and the field fails.
        val mixin = contains(bytes, "Lorg/spongepowered/asm/mixin/Mixin;".toByteArray())
        if (mixin && ownerNamed && self != field.owner) findings += "$location is a mixin that names ${field.owner} and ${field.name}"
        var stringConstant = false
        var reflective = false
        for (index in 1 until pool.size) {
            when (pool.getTag(index)) {
                javassist.bytecode.ConstPool.CONST_String -> if (pool.getStringInfo(index) == field.name) stringConstant = true
                javassist.bytecode.ConstPool.CONST_Methodref -> if (reflectiveWrites[pool.getMethodrefClassName(index).replace('.', '/')]
                        ?.matches(pool.getMethodrefName(index)) == true) reflective = true
                javassist.bytecode.ConstPool.CONST_InterfaceMethodref -> if (reflectiveWrites[pool.getInterfaceMethodrefClassName(index).replace('.', '/')]
                        ?.matches(pool.getInterfaceMethodrefName(index)) == true) reflective = true
            }
        }
        if (stringConstant && (reflective || (ownerNamed && self != field.owner))) findings += "$location holds the string \"${field.name}\" " +
            (if (reflective) "and uses a reflective write API" else "and names ${field.owner}")
        for (method in file.methods) {
            method as javassist.bytecode.MethodInfo
            val code = method.codeAttribute ?: continue
            val iterator = code.iterator()
            while (iterator.hasNext()) {
                val at = iterator.next()
                if (iterator.byteAt(at) != javassist.bytecode.Opcode.PUTSTATIC) continue
                val reference = iterator.u16bitAt(at + 1)
                val target = pool.getFieldrefClassName(reference).replace('.', '/')
                if (pool.getFieldrefName(reference) != field.name) continue
                val initializer = self == field.owner && method.name == "<clinit>"
                if (target == field.owner && !initializer) findings += "$location ${method.name}${method.descriptor} writes ${field.display}"
            }
        }
    }

    /** The source half of the proof, over the 1.21.1 sources the project's own classes compile from. */
    fun sourceWrites(field: StaticField, units: List<CompilationUnit>): List<String> {
        val findings = mutableListOf<String>()
        val simpleOwner = field.owner.substringAfterLast('/').substringAfterLast('$')
        val dotted = field.owner.replace('/', '.').replace('$', '.')
        fun location(node: com.github.javaparser.ast.Node) = (node.findAncestor(com.github.javaparser.ast.body.TypeDeclaration::class.java)
            .flatMap { it.fullyQualifiedName }.orElse("source")) + ":" + node.range.map { it.begin.line }.orElse(0)
        fun writes(target: com.github.javaparser.ast.expr.Expression): Boolean {
            val name = when (target) { is NameExpr -> target.nameAsString; is FieldAccessExpr -> target.nameAsString; else -> return false }
            if (name != field.name) return false
            // An unresolvable target with the field's name counts as a write.
            val resolved = runCatching { if (target is NameExpr) target.resolve() else (target as FieldAccessExpr).resolve() }.getOrNull() ?: return true
            return resolved.isField && resolved.asField().declaringType().qualifiedName == dotted
        }
        for (unit in units) {
            unit.findAll(AssignExpr::class.java).filter { writes(it.target) }.forEach { findings += "${location(it)} assigns ${field.display}" }
            unit.findAll(UnaryExpr::class.java).filter { it.operator in setOf(UnaryExpr.Operator.PREFIX_INCREMENT, UnaryExpr.Operator.PREFIX_DECREMENT,
                    UnaryExpr.Operator.POSTFIX_INCREMENT, UnaryExpr.Operator.POSTFIX_DECREMENT) && writes(it.expression) }
                .forEach { findings += "${location(it)} updates ${field.display}" }
            unit.findAll(StringLiteralExpr::class.java).filter { it.value == field.name }.forEach { findings += "${location(it)} names \"${field.name}\" in a string" }
            unit.findAll(AnnotationExpr::class.java).filter { it.nameAsString == "Mixin" || it.nameAsString.endsWith(".Mixin") }
                .filter { annotation -> annotation.toString().let { it.contains(dotted) || it.contains(field.owner) || Regex("\\b$simpleOwner\\b").containsMatchIn(it) } }
                .forEach { findings += "${location(it)} mixes into ${field.owner}" }
        }
        return findings
    }

    private fun contains(bytes: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || bytes.size < needle.size) return false
        outer@ for (start in 0..bytes.size - needle.size) {
            for (offset in needle.indices) if (bytes[start + offset] != needle[offset]) continue@outer
            return true
        }
        return false
    }
}

/** Static fields the API pass relied on as immutable, with the number of project sources it already cleared. */
class Neo2612StaticFieldObligations {
    val fields = linkedSetOf<StaticField>()
    var sources = 0
    fun reset() { fields.clear(); sources = 0 }
}

/**
 * The closure half of [Neo2612StaticFieldWrites], after the access transformer pass: only then does the migrated
 * build configure (ModDevGradle validates the access transformers while it creates the game artifacts), so the
 * port's resolved 26.1.2 runtime classpath exists. A failure fails the port.
 */
class Neo2612StaticFieldProofPass(
    private val obligations: Neo2612StaticFieldObligations,
    private val targetRuntime: (Path) -> List<Path>
) : com.modporter.core.pipeline.ProjectScopedPass {
    override val name = "NeoForge 26.1.2 static field immutability"
    override val order = 2
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)
    override fun finishProject(projectDir: Path) = obligations.reset()

    private fun process(project: Path, write: Boolean): com.modporter.core.pipeline.PassResult {
        if (obligations.fields.isEmpty()) return com.modporter.core.pipeline.PassResult(name, emptyList())
        return try {
            require(write) { "the 26.1.2 runtime closure is resolved only in a port output project" }
            com.modporter.core.pipeline.PassResult(name, emptyList(),
                notes = Neo2612StaticFieldWrites.prove(obligations.fields, targetRuntime(project), obligations.sources))
        } catch (failure: Exception) {
            com.modporter.core.pipeline.PassResult(name, emptyList(), errors = listOf("Cannot prove static field immutability: ${failure.message}"))
        }
    }
}

/**
 * The resolved 26.1.2 runtime classpath of the migrated build's mod module: its `runtimeClasspath` configuration,
 * resolved by the project's own Gradle entry after the build pass (never the module's own outputs, never compiled).
 * The passes hand over the mod module, which in a multi-project build is a subproject without a Gradle entry of its
 * own: Gradle runs from the build root ([buildRoot]) and the init script registers the task only in the project whose
 * directory is the module, so the resolved closure is the module's, never the root project's.
 */
internal object Neo2612TargetRuntime {
    /** Resolved closures by module and build-file fingerprint: the static field and coremod proofs share one resolution. */
    private val resolved = mutableMapOf<Pair<Path, String>, List<Path>>()

    fun resolve(project: Path, offline: Boolean): List<Path> {
        val key = project.toAbsolutePath().normalize() to buildFingerprint(buildRoot(project))
        resolved[key]?.let { return it }
        return resolveUncached(project, offline).also { resolved[key] = it }
    }

    /**
     * The root of the Gradle build containing [module]: the nearest directory at or up to two levels above it with a
     * settings file (Gradle's own search; [com.modporter.core.pipeline.GradleModLayout] finds mod modules at most two
     * levels below the root), else the module itself.
     */
    fun buildRoot(module: Path): Path {
        val dir = module.toAbsolutePath().normalize()
        return generateSequence(dir) { it.parent }.take(3).firstOrNull { candidate ->
            listOf("settings.gradle", "settings.gradle.kts").any { candidate.resolve(it).isRegularFile() }
        } ?: dir
    }

    /**
     * A multi-loader project can have an incompatible sibling plugin. Scope probes
     * to the recorded Gradle project, including its actual dependencies. Never infer
     * a Gradle path from a folder alone. The init scripts also verify the directory.
     */
    internal fun probeTask(root: Path, module: Path, name: String): List<String> {
        val target = module.toAbsolutePath().normalize()
        val manifest = root.resolve(".modporter/source-sdk/classpath-current.json")
        if (target == root || !target.startsWith(root) || !manifest.isRegularFile()) return listOf(name)
        val source = Json.parseToJsonElement(manifest.readText()).jsonObject
        val path = source["project"]?.jsonPrimitive?.content ?: return listOf(name)
        if (!Regex("""(?::[a-zA-Z0-9_][a-zA-Z0-9_.-]*)+""").matches(path)) return listOf(name)
        val expected = root.resolve(path.drop(1).replace(':', '/')).normalize()
        val bound = source["sourceRoots"]?.jsonArray?.any {
            Path.of(it.jsonPrimitive.content).toAbsolutePath().normalize().startsWith(target)
        } == true
        if (!bound || expected != target) return listOf(name)
        return listOf("--configure-on-demand", "--no-configuration-cache", "$path:$name")
    }

    /** The Gradle command resolving [module]'s runtime closure, run from the returned build root. */
    fun invocation(module: Path, init: Path, output: Path, javaHome: Path, offline: Boolean): ProcessBuilder {
        val root = buildRoot(module)
        val arguments = mutableListOf("--init-script", init.toAbsolutePath().toString())
        arguments += probeTask(root, module, "modporterTargetRuntimeClasspath")
        arguments += listOf(
            "-Dmodporter.targetRuntimeProject=${module.toAbsolutePath().normalize()}",
            "-Dmodporter.targetRuntimeOutput=${output.toAbsolutePath()}", "-Dorg.gradle.java.home=$javaHome", "--console=plain", "--no-daemon")
        if (offline) arguments += "--offline"
        return neoForgeGradleProcess(root, arguments, javaHome)
    }

    /** The runtime closure an init-script record names, which must be [module]'s own. */
    fun closure(record: String, module: Path): List<Path> {
        val document = Json.parseToJsonElement(record).jsonObject
        require(document.getValue("schema").jsonPrimitive.content == "modporter.target-runtime-classpath.v1")
        val resolvedDir = Path.of(document.getValue("projectDir").jsonPrimitive.content).toAbsolutePath().normalize()
        require(resolvedDir.toRealPath() == module.toAbsolutePath().normalize().toRealPath()) {
            "26.1.2 runtime classpath resolution answered for ${document["project"]} at $resolvedDir instead of the mod module $module"
        }
        return document.getValue("runtimeClasspath").jsonArray.map { Path.of(it.jsonPrimitive.content) }
    }

    /** The build scripts, settings and properties of every module (outside build outputs and sources). */
    private fun buildFingerprint(project: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val skipped = setOf("build", ".gradle", ".modporter", "src", "run", "runs", ".git")
        val names = Regex("""(build|settings)\.gradle(\.kts)?|gradle\.properties|.*\.versions\.toml""")
        val files = mutableListOf<Path>()
        Files.walkFileTree(project, object : java.nio.file.SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: java.nio.file.attribute.BasicFileAttributes) =
                if (dir != project && dir.fileName.toString() in skipped) java.nio.file.FileVisitResult.SKIP_SUBTREE else java.nio.file.FileVisitResult.CONTINUE
            override fun visitFile(file: Path, attrs: java.nio.file.attribute.BasicFileAttributes): java.nio.file.FileVisitResult {
                if (names.matches(file.fileName.toString())) files.add(file)
                return java.nio.file.FileVisitResult.CONTINUE
            }
        })
        for (file in files.sorted()) {
            digest.update(project.relativize(file).toString().replace('\\', '/').toByteArray()); digest.update(file.readBytes())
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun resolveUncached(project: Path, offline: Boolean): List<Path> {
        val javaHome = javaHome(25)
        val stage = project.resolve(".modporter/target-runtime")
        stage.createDirectories()
        val init = stage.resolve("resolve.init.gradle")
        init.writeBytes(requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/target-runtime-classpath.init.gradle")).use { it.readBytes() })
        val output = stage.resolve("runtime-classpath.json")
        if (output.exists()) output.deleteExisting()
        val log = stage.resolve("resolve.log")
        val builder = invocation(project, init, output, javaHome, offline)
            .redirectErrorStream(true).redirectOutput(log.toFile())
        val process = builder.start()
        if (!process.waitFor(1200, TimeUnit.SECONDS)) {
            process.descendants().forEach { it.destroy() }
            process.destroy()
            error("26.1.2 runtime classpath resolution timed out; see $log")
        }
        require(process.exitValue() == 0 && output.exists()) { "26.1.2 runtime classpath resolution failed; see $log" }
        return closure(output.readText(), project)
    }

    fun javaHome(release: Int): Path {
        val candidates = listOfNotNull(System.getenv("MODPORTER_JAVA_${release}_HOME"), System.getenv("MODPORTER_BENCHMARK_JAVA${release}_HOME"),
            System.getenv("JAVA_HOME_${release}_X64"), System.getenv("JAVA_HOME"), System.getProperty("java.home"),
            System.getenv("ProgramFiles")?.let { "$it/Java/jdk-$release" }).map { Path.of(it) }
        return candidates.firstOrNull { home ->
            val file = home.resolve("release")
            file.isRegularFile() && Properties().apply { file.inputStream().use { load(it) } }
                .getProperty("JAVA_VERSION", "").trim('"').let { it == "$release" || it.startsWith("$release.") }
        } ?: throw IllegalArgumentException("Resolving the 26.1.2 runtime closure needs Java $release; set MODPORTER_JAVA_${release}_HOME")
    }
}
