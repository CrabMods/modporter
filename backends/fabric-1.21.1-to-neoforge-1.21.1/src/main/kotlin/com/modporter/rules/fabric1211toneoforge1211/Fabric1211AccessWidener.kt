package com.modporter.rules.fabric1211toneoforge1211

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.jar.JarFile

/** Exact named class wideners and directly declared virtual method extension. */
internal object Fabric1211AccessWidener {
    const val RULE = "f2n.1211.api.named-access-widener"
    private const val AT = "META-INF/accesstransformer.cfg"
    private val ownerPattern = Regex("""net/minecraft/(?:[A-Za-z_][A-Za-z0-9_]*/)*[A-Za-z_][A-Za-z0-9_$]*""")
    private val identifier = Regex("""[A-Za-z_][A-Za-z0-9_$]*""")

    data class Plan(val input: Path, val output: Path, val text: String)

    fun plan(
        info: FabricToNeoForge1211ProjectLayout.ProjectInfo,
        sdk: FabricToNeoForge1211SdkContext,
        name: String,
    ): Plan {
        require(info.mappingMode == FabricToNeoForge1211ProjectLayout.MappingMode.YARN) { "requires Yarn named input" }
        require(name.split('/').all { it.matches(Regex("""[A-Za-z0-9_-][A-Za-z0-9_.-]*""")) } &&
            name.endsWith(".accesswidener")) { "unsafe or unsupported resource path" }
        val roots = info.resourceRoots.distinct()
        val candidates = roots.map { it.resolve(name) }.filter { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
        val input = candidates.singleOrNull() ?: error("missing or ambiguous widener")
        require(Files.isRegularFile(input) && input.toRealPath() == input.toAbsolutePath().normalize()) { "linked widener" }
        require(roots.none { Files.exists(it.resolve(AT), LinkOption.NOFOLLOW_LINKS) }) { "target AT already exists" }
        val output = info.primaryResourceRoot.resolve(AT)
        require(output.parent.toFile().canonicalFile.toPath() == output.parent.toAbsolutePath().normalize() &&
            !Files.isSymbolicLink(output.parent)) { "linked AT directory" }
        val pair = sdk.sdkPair ?: error("requires a paired SDK")
        val mappings = sdk.mappings
        require(mappings.loaded) { "missing paired mapping tables" }
        val text = JarFile(pair.source.toFile()).use { from ->
            JarFile(pair.target.toFile()).use { to ->
                convert(sdk.readProjectText(input), mappings, { classFile(from, it) }, { classFile(to, it) })
            }
        }
        return Plan(input, output, text)
    }

    private fun classFile(jar: JarFile, owner: String): ClassFile {
        val entry = jar.getJarEntry("$owner.class") ?: error("missing SDK class $owner")
        return DataInputStream(jar.getInputStream(entry)).use { ClassFile(it) }
    }

    internal fun convert(
        text: String,
        tables: FabricToNeoForge1211SdkContext.MappingTables,
        source: (String) -> ClassFile,
        target: (String) -> ClassFile,
    ): String {
        val lines = text.lineSequence().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
            .map { it.split(Regex("""\s+""")) }.toList()
        require(lines.firstOrNull() in listOf(listOf("accessWidener", "v1", "named"),
            listOf("accessWidener", "v2", "named"))) { "requires a named v1/v2 header" }
        require(lines.size > 1) { "empty widener" }
        val classes = linkedMapOf<String, Boolean>()
        val methods = linkedMapOf<String, String>()
        val origins = mutableMapOf<String, String>()
        for (row in lines.drop(1)) {
            val extend = row.first() == "extendable"
            val method = row.getOrNull(1) == "method"
            require((!method && row.size == 3 && row[1] == "class" && (extend || row[0] == "accessible")) ||
                (method && extend && row.size == 5)) { "unsupported directive " + row.take(2) }
            val owner = row[2]
            require(ownerPattern.matches(owner)) { "invalid binary owner $owner" }
            val dest = tables.yarnToMojangBinaryClass[owner] ?: error("unmapped owner $owner")
            require(ownerPattern.matches(dest)) { "invalid mapped owner" }
            require(origins.getOrPut(dest) { owner } == owner) { "ambiguous target $dest" }
            val before = source(owner)
            val after = target(dest)
            require(before.name == owner.replace('/', '.') && after.name == dest.replace('/', '.')) { "SDK owner mismatch" }
            if (extend) {
                for (type in listOf(before, after)) {
                    require(!type.isInterface && type.accessFlags and AccessFlag.ENUM == 0 &&
                        type.getAttribute("Record") == null && type.getAttribute("PermittedSubclasses") == null) {
                        "unsupported extension owner " + type.name
                    }
                }
            }
            // Fabric makes the owner public and non-final for an extendable method too.
            classes[after.name] = extend || classes[after.name] == true
            if (!method) continue
            val name = row[3]
            val desc = row[4]
            require(identifier.matches(name)) { "constructors and special methods are unsupported" }
            val src = before.methods.singleOrNull { it.name == name && it.descriptor == desc }
                ?: error("missing or ambiguous declared source method $owner.$name$desc")
            val key = Triple(before.name.replace('$', '.'), name, desc)
            val newName = tables.yarnMethodByDesc[key] ?: error("unmapped method $owner.$name$desc")
            require(identifier.matches(newName)) { "invalid target method" }
            for (type in Regex("""L(net/minecraft/[^;]+);""").findAll(desc)) {
                require(type.groupValues[1] in tables.yarnToMojangBinaryClass) { "unmapped descriptor type" }
            }
            val newDesc = tables.remapJvmDescriptor(desc)
            val dst = after.methods.singleOrNull { it.name == newName && it.descriptor == newDesc }
                ?: error("missing or ambiguous declared target method $dest.$newName$newDesc")
            val forbidden = AccessFlag.STATIC or AccessFlag.PRIVATE or AccessFlag.BRIDGE or AccessFlag.SYNTHETIC
            require((src.accessFlags or dst.accessFlags) and forbidden == 0) { "requires an ordinary virtual method" }
            val access = if (src.accessFlags and AccessFlag.PUBLIC != 0) "public" else "protected"
            require(access == "public" || dst.accessFlags and AccessFlag.PUBLIC == 0) { "incompatible method visibility" }
            val member = after.name + " $newName$newDesc"
            require(methods.put(member, "$access-f") == null) { "duplicate target method $member" }
        }
        return buildString {
            for ((owner, extend) in classes) appendLine((if (extend) "public-f " else "public ") + owner)
            for ((member, flags) in methods) appendLine("$flags $member")
        }
    }
}
