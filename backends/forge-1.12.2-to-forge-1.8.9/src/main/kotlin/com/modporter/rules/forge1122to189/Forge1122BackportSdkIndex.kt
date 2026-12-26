package com.modporter.rules.forge1122to189

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.InnerClassesAttribute
import javassist.bytecode.SignatureAttribute
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile

/** Bytecode-only index of one Forge/Minecraft SDK jar or dependency library (zero reflection). */
internal class Forge1122BackportSdkIndex private constructor(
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
        val isFinal get() = flags and AccessFlag.FINAL != 0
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
        val isVarargs get() = flags and AccessFlag.VARARGS != 0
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
        ancestors(owner).firstNotNullOfOrNull { type ->
            methods[type]?.firstOrNull { it.name == name && it.params == params }
        }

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

    fun publicMethod(owner: String, name: String, params: String): Member? =
        findMethod(owner, name, params)?.takeIf { it.isPublic }

    fun publicField(owner: String, name: String): Member? =
        findField(owner, name)?.takeIf { it.isPublic }

    companion object {
        private val cache = HashMap<Path, Forge1122BackportSdkIndex>()

        @Synchronized
        fun of(jar: Path): Forge1122BackportSdkIndex =
            cache.getOrPut(jar.toAbsolutePath().normalize()) { load(jar) }

        fun combined(jars: List<Path>): Forge1122BackportSdkIndex {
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
            return Forge1122BackportSdkIndex(classes, methods, fields)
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

        private fun load(jar: Path): Forge1122BackportSdkIndex {
            val classes = HashMap<String, ClassInfo>()
            val methods = HashMap<String, MutableList<Member>>()
            val fields = HashMap<String, MutableList<Member>>()
            ZipFile(jar.toFile()).use { zip ->
                val entries = zip.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (!entry.name.endsWith(".class")) continue
                    val cf = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
                    val name = cf.name
                    val superName = cf.superclass?.takeIf { it != name }
                    val interfaces = cf.interfaces.toList()
                    val sig = (cf.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                    var outer: String? = null
                    val innerAttr = cf.getAttribute(InnerClassesAttribute.tag) as? InnerClassesAttribute
                    if (innerAttr != null) {
                        for (i in 0 until innerAttr.tableLength()) {
                            if (innerAttr.innerClass(i) == name && (innerAttr.accessFlags(i) and AccessFlag.STATIC) == 0) {
                                outer = innerAttr.outerClass(i)
                                break
                            }
                        }
                    }
                    classes[name] = ClassInfo(name, superName, interfaces, cf.accessFlags, sig, outer)
                    val mList = mutableListOf<Member>()
                    for (m in cf.methods) {
                        val mSig = (m.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                        mList += Member(name, m.name, m.descriptor, m.accessFlags, mSig)
                    }
                    if (mList.isNotEmpty()) methods[name] = mList
                    val fList = mutableListOf<Member>()
                    for (f in cf.fields) {
                        val fSig = (f.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                        fList += Member(name, f.name, f.descriptor, f.accessFlags, fSig)
                    }
                    if (fList.isNotEmpty()) fields[name] = fList
                }
            }
            return Forge1122BackportSdkIndex(classes, methods, fields)
        }
    }
}
