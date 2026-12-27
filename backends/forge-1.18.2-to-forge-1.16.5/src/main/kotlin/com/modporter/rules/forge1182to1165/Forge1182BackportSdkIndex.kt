package com.modporter.rules.forge1182to1165

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.InnerClassesAttribute
import javassist.bytecode.SignatureAttribute
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile

/** Bytecode-only index of one Forge/Minecraft SDK jar or dependency library (zero reflection). */
internal class Forge1182BackportSdkIndex private constructor(
    val classes: Map<String, ClassInfo>,
    private val methods: Map<String, List<Member>>,
    private val fields: Map<String, List<Member>>,
) {
    data class ClassInfo(
        val name: String,
        val superName: String?,
        val interfaces: List<String>,
        val flags: Int,
        val signature: String? = null,
        val outer: String? = null,
    ) {
        val isInterface get() = flags and AccessFlag.INTERFACE != 0
        val isAbstract get() = flags and AccessFlag.ABSTRACT != 0
        val isPublic get() = flags and AccessFlag.PUBLIC != 0
    }

    data class Member(
        val owner: String,
        val name: String,
        val desc: String,
        val flags: Int,
        val signature: String? = null,
        val intConstant: Int? = null,
    ) {
        val isVarArgs get() = flags and AccessFlag.VARARGS != 0
        val params get() = desc.substring(0, desc.indexOf(')') + 1)
        val returnType get() = desc.substring(desc.indexOf(')') + 1)
        val arity: Int get() = descriptorArity(desc)
        val isStatic get() = flags and AccessFlag.STATIC != 0
        val isPublic get() = flags and AccessFlag.PUBLIC != 0
        val isProtected get() = flags and AccessFlag.PROTECTED != 0
        val isVisible get() = flags and (AccessFlag.PUBLIC or AccessFlag.PROTECTED) != 0
    }

    private val packages: Set<String> = classes.keys.mapNotNullTo(HashSet()) { fqn ->
        fqn.substringBeforeLast('.', "").takeIf(String::isNotEmpty)
    }

    fun has(name: String): Boolean = name in classes
    fun hasPackage(pkg: String): Boolean = pkg in packages

    fun resolveBinaryName(name: String): String? {
        if (name in classes) return name
        var cand = name
        while (true) {
            val lastDot = cand.lastIndexOf('.')
            if (lastDot <= 0) return null
            cand = cand.substring(0, lastDot) + '$' + cand.substring(lastDot + 1)
            if (cand in classes) return cand
        }
    }

    fun hasSourceOrBinary(name: String): Boolean = resolveBinaryName(name) != null
    fun declaredMethods(owner: String): List<Member> = methods[owner].orEmpty()
    fun declaredFields(owner: String): List<Member> = fields[owner].orEmpty()

    fun ancestors(owner: String): List<String> {
        val seen = LinkedHashSet<String>()
        val queue = ArrayDeque(listOf(owner))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            val info = classes[next] ?: continue
            if (!seen.add(next)) continue
            info.superName?.let(queue::add)
            queue.addAll(info.interfaces)
        }
        return seen.toList()
    }

    fun isSubtype(owner: String, ancestor: String): Boolean = ancestor in ancestors(owner)

    fun findMethod(owner: String, name: String, params: String): Member? =
        ancestors(owner).firstNotNullOfOrNull { type -> methods[type]?.firstOrNull { it.name == name && it.params == params } }

    fun findMethodByArity(owner: String, name: String, arity: Int): List<Member> =
        ancestors(owner).flatMap { type -> methods[type].orEmpty().filter { it.name == name && it.arity == arity } }

    fun findMethodsByName(owner: String, name: String): List<Member> =
        ancestors(owner).flatMap { type -> methods[type].orEmpty().filter { it.name == name } }

    fun findField(owner: String, name: String): Member? =
        ancestors(owner).firstNotNullOfOrNull { type -> fields[type]?.firstOrNull { it.name == name } }

    companion object {
        private val cache = HashMap<Path, Forge1182BackportSdkIndex>()

        @Synchronized
        fun of(jar: Path): Forge1182BackportSdkIndex =
            cache.getOrPut(jar.toAbsolutePath().normalize()) { load(jar) }

        fun combined(jars: List<Path>): Forge1182BackportSdkIndex {
            val classes = HashMap<String, ClassInfo>()
            val methods = HashMap<String, MutableList<Member>>()
            val fields = HashMap<String, MutableList<Member>>()
            for (jar in jars) {
                val index = of(jar)
                for ((name, info) in index.classes) {
                    if (name !in classes) {
                        classes[name] = info
                        index.methods[name]?.let { methods[name] = it.toMutableList() }
                        index.fields[name]?.let { fields[name] = it.toMutableList() }
                    }
                }
            }
            return Forge1182BackportSdkIndex(classes, methods, fields)
        }

        fun descriptorArity(desc: String): Int {
            val end = desc.indexOf(')')
            if (!desc.startsWith("(") || end < 0) return 0
            var count = 0
            var i = 1
            while (i < end) {
                when (desc[i]) {
                    '[' -> i++
                    'L' -> {
                        val semi = desc.indexOf(';', i)
                        if (semi < 0) break
                        i = semi + 1
                        count++
                    }
                    else -> {
                        i++
                        count++
                    }
                }
            }
            return count
        }

        private fun load(jar: Path): Forge1182BackportSdkIndex {
            val classes = HashMap<String, ClassInfo>()
            val methods = HashMap<String, MutableList<Member>>()
            val fields = HashMap<String, MutableList<Member>>()
            ZipFile(jar.toFile()).use { zip ->
                for (entry in zip.entries()) {
                    if (!entry.name.endsWith(".class") || entry.name.startsWith("META-INF/")) continue
                    val file = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
                    val name = file.name
                    val inner = file.getAttribute(InnerClassesAttribute.tag) as? InnerClassesAttribute
                    val outer = inner?.let { table ->
                        (0 until table.tableLength()).firstOrNull { table.innerClass(it) == name }?.let { i ->
                            table.outerClass(i)?.takeIf { table.accessFlags(i) and AccessFlag.STATIC == 0 }
                        }
                    }
                    classes[name] = ClassInfo(
                        name = name,
                        superName = file.superclass?.takeIf { name != "java.lang.Object" },
                        interfaces = file.interfaces.toList(),
                        flags = file.accessFlags,
                        signature = (file.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature,
                        outer = outer,
                    )
                    val methodList = methods.getOrPut(name) { mutableListOf() }
                    for (method in file.methods) {
                        methodList += Member(
                            owner = name,
                            name = method.name,
                            desc = method.descriptor,
                            flags = method.accessFlags,
                            signature = (method.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature,
                        )
                    }
                    val fieldList = fields.getOrPut(name) { mutableListOf() }
                    for (field in file.fields) {
                        fieldList += Member(
                            owner = name,
                            name = field.name,
                            desc = field.descriptor,
                            flags = field.accessFlags,
                            intConstant = field.constantValue.takeIf {
                                it != 0 && (field.descriptor == "I" || field.descriptor == "B")
                            }?.let { file.constPool.getIntegerInfo(it) },
                            signature = (field.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature,
                        )
                    }
                }
            }
            return Forge1182BackportSdkIndex(classes, methods, fields)
        }
    }
}
