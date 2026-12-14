package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.TypeDeclaration
import com.modporter.core.pipeline.PassResult
import javassist.bytecode.AccessFlag
import javassist.bytecode.AnnotationsAttribute
import javassist.bytecode.ClassFile
import javassist.bytecode.NestHostAttribute
import javassist.bytecode.NestMembersAttribute
import javassist.bytecode.annotation.ArrayMemberValue
import javassist.bytecode.annotation.EnumMemberValue
import javassist.bytecode.annotation.StringMemberValue
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.jar.JarFile
import java.util.zip.ZipEntry

/**
 * H1 JavaFML owner/injection contract. Read bytes only; no loading, class
 * initialization, plugin discovery or execution. This is not a runtime receipt.
 *
 * FML 4.0.42: FMLJavaModLanguageProvider.loadMod filters by value and side;
 * FMLModContainer.constructMod requires a single public constructor with
 * distinct injectable types. @Mod.dist defaults to both physical sides.
 */
internal object H1JavaFml {
    private const val MOD = "net.neoforged.fml.common.Mod"
    private const val META = "META-INF/neoforge.mods.toml"
    private const val MIB = 1_048_576
    private val injectable = setOf(
        "net/neoforged/bus/api/IEventBus", "net/neoforged/fml/ModContainer",
        "net/neoforged/fml/javafmlmod/FMLModContainer", "net/neoforged/api/distmarker/Dist"
    )
    private val physical = setOf("CLIENT","DEDICATED_SERVER")

    internal data class Contract(val id: String, val toml: String, val owners: Set<String>,
                                 val entries: Map<String,Set<String>>, val packages: Set<String> = emptySet())

    /**
     * Capture the translated ordinary main source set before Gradle runs.
     * This binds the declared entrypoint names and sides, not method bodies.
     */
    internal fun capture(stage: Path, metadata: PassResult): Contract {
        val source = stage.resolve("src/main/java")
        require(Files.isDirectory(stage,NOFOLLOW_LINKS) && listOf("src","src/main","src/main/resources","src/main/resources/META-INF",
            "src/main/java").all { Files.isDirectory(stage.resolve(it),NOFOLLOW_LINKS) }) {
            "Ordinary main Java and metadata roots are required"
        }
        val resources = stage.resolve("src/main/resources")
        val id = metadata.notes.singleOrNull()?.takeIf { it.section == "backport-javafml-owner" }?.text
        val meta = metadata.changes.singleOrNull()
        require(id != null && id.matches(Regex("[a-z][a-z0-9_]{1,63}")) && meta != null &&
            metadata.errors.isEmpty() && metadata.skipped.isEmpty() && meta.file == resources.resolve(META) &&
            meta.ruleId == "backport-literal-mod-metadata" &&
            Files.isRegularFile(meta.file,NOFOLLOW_LINKS) && Files.size(meta.file) in 1..MIB.toLong() &&
            meta.after == Files.readString(meta.file)) {
            "Missing approved single JavaFML metadata owner"
        }
        val paths = Files.walk(source).use { it.limit(8193).toList() }
        require(paths.size <= 8192 && paths.none(Files::isSymbolicLink)) { "Linked or oversized Java source tree" }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21))
        val owners = mutableSetOf<String>()
        val packages = mutableSetOf<String>()
        val entries = mutableMapOf<String,Set<String>>()
        var remaining = 64L * MIB
        for (path in paths) {
            if (!path.fileName.toString().endsWith(".java") || Files.isDirectory(path,NOFOLLOW_LINKS)) continue
            require(Files.isRegularFile(path,NOFOLLOW_LINKS) && Files.size(path) <= MIB) { "Unbounded Java source" }
            remaining -= Files.size(path)
            require(remaining >= 0) { "Unbounded Java source set" }
            val unit = parser.parse(Files.readString(path)).also {
                require(it.isSuccessful) { "Java 21 syntax error while recording JavaFML owners: ${source.relativize(path)}" }
            }.result.orElseThrow()
            val prefix = unit.packageDeclaration.map { it.nameAsString + "." }.orElse("")
            if (path.fileName.toString() == "package-info.java") packages += prefix + "package-info"
            for (type in unit.types) {
                val name = prefix + type.nameAsString
                require(owners.add(name)) { "Duplicate Java declaration: $name" }
                declared(unit,type,id)?.let { entries[name] = it }
            }
        }
        require(entries.isNotEmpty()) { "No top-level JavaFML entrypoint declared" }
        return Contract(id,meta.after,owners,entries,packages)
    }

    internal fun declared(unit: CompilationUnit, type: TypeDeclaration<*>, id: String): Set<String>? {
        val marker = type.annotations.singleOrNull { a -> a.nameAsString == MOD || a.nameAsString == "Mod" &&
            unit.imports.any { i -> !i.isStatic && (i.isAsterisk && i.nameAsString == MOD.substringBeforeLast('.') ||
                !i.isAsterisk && i.nameAsString == MOD) } } ?: return null
        val value = if (marker.isSingleMemberAnnotationExpr) marker.asSingleMemberAnnotationExpr().memberValue
            else marker.asNormalAnnotationExpr().pairs.single { it.nameAsString == "value" }.value
        require(!value.isStringLiteralExpr || value.asStringLiteralExpr().asString() == id) {
            "Literal JavaFML source id differs from translated metadata"
        }
        if (marker.isSingleMemberAnnotationExpr) return physical
        val args = marker.asNormalAnnotationExpr().pairs
        require(args.count { it.nameAsString == "dist" } <= 1 && args.all { it.nameAsString in setOf("value","dist") })
        val dist = args.singleOrNull { it.nameAsString == "dist" }?.value ?: return physical
        val values = if (dist.isArrayInitializerExpr) dist.asArrayInitializerExpr().values.toList() else listOf(dist)
        val sides = values.map { argument ->
            val side = when {
                argument.isNameExpr -> argument.asNameExpr().nameAsString
                argument.isFieldAccessExpr -> argument.asFieldAccessExpr().nameAsString
                else -> error("Unbound JavaFML physical side")
            }
            require(side in physical)
            side
        }
        require(sides.isNotEmpty() && sides.distinct().size == sides.size)
        return sides.toSet()
    }

    private fun read(name: String, bytes: ByteArray): ClassFile =
        DataInputStream(bytes.inputStream()).use { input ->
            val file = ClassFile(input)
            require(file.name == name && file.majorVersion == 65 && file.minorVersion == 0 && input.read() == -1) {
                "Class does not match Java 21 target or declared path: $name"
            }
            file
        }

    private fun constructor(file: ClassFile): String {
        require(file.accessFlags and (AccessFlag.PUBLIC or AccessFlag.INTERFACE or AccessFlag.ABSTRACT or
            AccessFlag.ENUM or AccessFlag.ANNOTATION or AccessFlag.SYNTHETIC) == AccessFlag.PUBLIC) {
            "JavaFML entrypoint is not a concrete public class"
        }
        val ctor = requireNotNull(file.methods.singleOrNull { it.isConstructor && it.accessFlags and AccessFlag.PUBLIC != 0 }) {
            "JavaFML needs exactly one public constructor"
        }
        val descriptor = ctor.descriptor
        val args = descriptor.removePrefix("(").removeSuffix(")V")
        val types = if (args.isEmpty()) emptyList() else args.removeSuffix(";").split(';').map { it.removePrefix("L") }
        require(ctor.codeAttribute != null && ctor.accessFlags and
            (AccessFlag.STATIC or AccessFlag.ABSTRACT or AccessFlag.NATIVE) == 0 &&
            types.size == types.distinct().size && types.all { it in injectable } &&
            types.joinToString("", "(", ")V") { "L$it;" } == descriptor) {
            "Unknown or repeated JavaFML injection"
        }
        return descriptor
    }

    internal fun check(contract: Contract, output: Map<String,ByteArray>): String {
        require(contract.owners.isNotEmpty() && output.keys.containsAll(contract.owners)) {
            "Packaged classes do not cover every projected Java declaration"
        }
        require(contract.entries.isNotEmpty() && contract.owners.containsAll(contract.entries.keys)) {
            "No JavaFML entrypoint in projected top-level sources"
        }
        val entries = linkedMapOf<String,String>()
        val sides = mutableSetOf<String>()
        val children = mutableMapOf<String,String>()
        val parents = mutableMapOf<String,String>()
        for ((name,bytes) in output.toSortedMap()) {
            require(!name.startsWith("net.neoforged.") && !name.startsWith("net.minecraft.")) {
                "Project redefines loader or Minecraft class: $name"
            }
            val file = read(name,bytes)
            val host = file.getAttribute(NestHostAttribute.tag) as? NestHostAttribute
            val members = file.getAttribute(NestMembersAttribute.tag) as? NestMembersAttribute
            if (host == null) {
                require(name in contract.owners || name in contract.packages) { "Undeclared packaged class: $name" }
                if (members != null) for (i in 0 until members.numberOfClasses()) {
                    val member = file.constPool.getClassInfo(members.memberClass(i))
                    require(member.substringBeforeLast('.', "") == name.substringBeforeLast('.', "") &&
                        children.putIfAbsent(member,name) == null) { "Duplicate or foreign-package nest member" }
                }
            } else {
                require(members == null && name !in contract.owners && name !in contract.packages)
                parents[name] = file.constPool.getClassInfo(host.hostClassIndex())
            }
            val annotations = file.attributes.filterIsInstance<AnnotationsAttribute>()
            val mods = annotations.flatMap { it.annotations.toList() }.filter { it.typeName == MOD }
            if (mods.isEmpty()) continue
            require(mods.size == 1 && name in contract.entries && annotations.any { a ->
                a.name == AnnotationsAttribute.visibleTag && a.annotations.any { it.typeName == MOD }
            }) { "Hidden, unexpected or duplicate JavaFML entrypoint: $name" }
            val annotation = mods.single()
            require(annotation.memberNames.orEmpty().all { it == "value" || it == "dist" } &&
                (annotation.getMemberValue("value") as? StringMemberValue)?.value == contract.id) {
                "JavaFML @Mod owner differs from translated metadata: $name"
            }
            val dist = annotation.getMemberValue("dist")
            val applies = if (dist == null) physical else {
                val values = (dist as ArrayMemberValue).value.orEmpty().map { value ->
                    require(value is EnumMemberValue && value.type == "net.neoforged.api.distmarker.Dist" &&
                        value.value in physical) { "Unexpected JavaFML distribution" }
                    value.value
                }
                require(values.isNotEmpty() && values.distinct().size == values.size) { "Empty or duplicate JavaFML side" }
                values.toSet()
            }
            require(contract.entries.getValue(name) == applies) { "Packaged JavaFML distribution differs from source: $name" }
            sides.addAll(applies)
            entries[name] = constructor(file)
        }
        require(children == parents) { "Missing, unbound or mismatched Java 21 nest member" }
        require(entries.keys == contract.entries.keys && sides.isNotEmpty()) {
            "JavaFML top-level entrypoints or required physical sides are missing"
        }
        return "H1 JavaFML bytecode: owner=${contract.id}, classes=${output.size}, declarations=${contract.owners.size}, " +
            "entrypoints=${entries.size}, sides=${sides.sorted()}, unique public injections. Static checks only; not a launch."
    }

    /** Compare the final JAR to the pre-build proposal, never to mutable source files after Gradle. */
    internal fun artifact(path: Path, contract: Contract): String {
        require(Files.isRegularFile(path,NOFOLLOW_LINKS) && Files.size(path) in 1..(512L*MIB))
        return JarFile(path.toFile(),false).use { jar ->
            val names = java.util.TreeSet<String>()
            var metadataVerified = false
            var manifest: java.util.jar.Manifest? = null
            val output = hashMapOf<String,ByteArray>()
            var remaining = 64L * MIB
            fun bytes(e: ZipEntry): ByteArray {
                require(e.size in 1..MIB.toLong() && remaining >= e.size) { "Unbounded JavaFML entry: ${e.name}" }
                remaining -= e.size
                val data = jar.getInputStream(e).use { it.readNBytes(e.size.toInt() + 1) }
                require(data.size.toLong() == e.size && java.util.zip.CRC32().apply { update(data) }.value == e.crc) {
                    "Truncated or corrupt JavaFML entry: ${e.name}"
                }
                return data
            }
            val index = jar.entries()
            while (index.hasMoreElements()) {
                val entry = index.nextElement()
                val name = entry.name
                require(name.length in 1..1024 && names.size < 100_000 && names.add(name) &&
                    '\\' !in name && ':' !in name && name.removeSuffix("/").split('/').none { it in setOf("",".","..") } &&
                    !name.any(Char::isISOControl)) { "Ambiguous JAR entry" }
                // A directory can be implicit (only its descendants are present).
                // Neither enumeration order nor a bare path is metadata evidence.
                require(!name.startsWith("$META/",true) && !name.equals("META-INF",true)) {
                    "Ambiguous JavaFML metadata path"
                }
                require(!name.startsWith("META-INF/MANIFEST.MF/",true)) { "Ambiguous manifest path" }
                if (entry.isDirectory) {
                    require(entry.size == 0L) { "Unexpected payload on directory entry" }
                    continue
                }
                when {
                    name.equals(META,true) -> {
                        require(name == META && !metadataVerified &&
                            bytes(entry).contentEquals(contract.toml.toByteArray(Charsets.UTF_8))) {
                            "Packaged JavaFML metadata differs from approved translation"
                        }
                        metadataVerified = true
                    }
                    name.equals("META-INF/MANIFEST.MF",true) -> {
                        require(name == "META-INF/MANIFEST.MF") { "Ambiguous H1 manifest" }
                        manifest = java.util.jar.Manifest(bytes(entry).inputStream())
                    }
                    name.startsWith("META-INF/versions/",true) -> error("Versioned JAR entry is not supported")
                    name.endsWith(".class") -> {
                        require(!name.startsWith("META-INF/") && '.' !in name.removeSuffix(".class") &&
                            output.size < 32_768) { "Unexpected versioned or aliased class" }
                        output[name.removeSuffix(".class").replace('/','.')] = bytes(entry)
                    }
                }
            }
            // A file cannot double as an explicit or implicit directory.
            // Do this after enumeration: a child may precede its parent,
            // and unrelated lexicographic neighbours such as "A.class-" may intervene.
            for (file in names) if (!file.endsWith('/')) {
                val prefix = "$file/"
                require(names.ceiling(prefix)?.startsWith(prefix) != true) { "JAR file also names a directory: $file" }
            }
            require(metadataVerified) { "Missing translated JavaFML metadata" }
            val attrs = manifest?.mainAttributes
            require(attrs?.getValue("ModPorter-Inspection-Only") == null &&
                attrs?.getValue("Class-Path") == null && attrs?.getValue("Multi-Release")?.equals("true",true) != true) {
                "Inspection, external manifest class path or multi-release JAR is not an H1 producer"
            }
            check(contract,output)
        }
    }
}
