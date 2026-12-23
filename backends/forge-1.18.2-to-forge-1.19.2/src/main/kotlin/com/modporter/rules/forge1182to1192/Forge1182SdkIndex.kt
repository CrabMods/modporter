package com.modporter.rules.forge1182to1192

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.InnerClassesAttribute
import javassist.bytecode.SignatureAttribute
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile

/** Bytecode-only index of one Forge/Minecraft SDK jar or dependency library (zero reflection). */
internal class Forge1182SdkIndex private constructor(
    val classes: Map<String, ClassInfo>,
    private val methods: Map<String, List<Member>>,
    private val fields: Map<String, List<Member>>,
    val catalogPrefixes: Set<String> = emptySet(),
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
    ) {
        val params get() = desc.substring(0, desc.indexOf(')') + 1)
        val returnType get() = desc.substring(desc.indexOf(')') + 1)
        val arity: Int get() = descriptorArity(desc)
        val isStatic get() = flags and AccessFlag.STATIC != 0
        val isAbstract get() = flags and AccessFlag.ABSTRACT != 0
        val isFinal get() = flags and AccessFlag.FINAL != 0
        val isPrivate get() = flags and AccessFlag.PRIVATE != 0
        val isPublic get() = flags and AccessFlag.PUBLIC != 0
        val isProtected get() = flags and AccessFlag.PROTECTED != 0
        val isVisible get() = flags and (AccessFlag.PUBLIC or AccessFlag.PROTECTED) != 0
    }

    fun has(name: String): Boolean = name in classes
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
    fun superclassOf(owner: String): String? = classes[owner]?.superName
    fun constructors(owner: String): List<Member> = methods[owner].orEmpty().filter { it.name == "<init>" }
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

    fun visibleMethod(owner: String, name: String, params: String): Member? =
        findMethod(owner, name, params)?.takeIf { it.isVisible }

    fun visibleField(owner: String, name: String): Member? =
        findField(owner, name)?.takeIf { it.isVisible }

    fun findStaticFactoriesInPackage(pkg: String, desc: String): List<Member> {
        val prefix = "$pkg."
        val out = mutableListOf<Member>()
        for (cls in classes.keys) {
            if (!cls.startsWith(prefix) || '.' in cls.substring(prefix.length)) continue
            for (m in methods[cls].orEmpty()) {
                if (m.isPublic && m.isStatic && m.desc == desc) {
                    out += m
                }
            }
        }
        return out
    }

    companion object {
        private val cache = HashMap<Path, Forge1182SdkIndex>()

        @Synchronized
        fun of(jar: Path): Forge1182SdkIndex =
            cache.getOrPut(jar.toAbsolutePath().normalize()) { load(jar) }

        fun combined(jars: List<Path>, catalogPrefixes: Set<String> = emptySet()): Forge1182SdkIndex {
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
            return Forge1182SdkIndex(classes, methods, fields, catalogPrefixes)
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

        private fun load(jar: Path): Forge1182SdkIndex {
            val classes = HashMap<String, ClassInfo>()
            val methods = HashMap<String, MutableList<Member>>()
            val fields = HashMap<String, MutableList<Member>>()
            ZipFile(jar.toFile()).use { zip ->
                for (entry in zip.entries()) {
                    if (!entry.name.endsWith(".class") || entry.name.startsWith("META-INF/")) continue
                    val file = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
                    val name = file.name
                    val signature = (file.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                    val outer = (file.getAttribute(InnerClassesAttribute.tag) as? InnerClassesAttribute)?.let { attr ->
                        (0 until attr.tableLength())
                            .firstOrNull { attr.innerClass(it) == name }
                            ?.let { attr.outerClass(it) }
                    }
                    classes[name] = ClassInfo(
                        name = name,
                        superName = file.superclass,
                        interfaces = file.interfaces.toList(),
                        flags = file.accessFlags,
                        signature = signature,
                        outer = outer,
                    )
                    methods[name] = file.methods.map {
                        Member(
                            owner = name,
                            name = it.name,
                            desc = it.descriptor,
                            flags = it.accessFlags,
                            signature = (it.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature,
                        )
                    }.toMutableList()
                    fields[name] = file.fields.map {
                        Member(
                            owner = name,
                            name = it.name,
                            desc = it.descriptor,
                            flags = it.accessFlags,
                            signature = (it.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature,
                        )
                    }.toMutableList()
                }
            }
            return Forge1182SdkIndex(classes, methods, fields)
        }
    }
}
