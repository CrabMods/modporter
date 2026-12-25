package com.modporter.rules.forge1192to1182

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.InnerClassesAttribute
import javassist.bytecode.SignatureAttribute
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile

/** Bytecode-only index of one Forge/Minecraft SDK jar or dependency library (zero reflection). */
internal class Forge1192BackportSdkIndex private constructor(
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
        val isPublic get() = flags and AccessFlag.PUBLIC != 0
        val isProtected get() = flags and AccessFlag.PROTECTED != 0
        val isFinal get() = flags and AccessFlag.FINAL != 0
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
    fun declaredMethods(owner: String): List<Member> = methods[owner].orEmpty()
    fun declaredFields(owner: String): List<Member> = fields[owner].orEmpty()

    fun vanillaFieldIds(owner: String, fieldDescriptor: String): Set<String> =
        declaredFields(owner)
            .filter { it.isPublic && it.isStatic && it.isFinal && it.desc == fieldDescriptor }
            .mapTo(LinkedHashSet()) { it.name.lowercase() }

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

    fun isSubtype(sub: String, ancestor: String): Boolean {
        val binSub = resolveBinaryName(sub) ?: sub
        val binAnc = resolveBinaryName(ancestor) ?: ancestor
        if (binSub == binAnc) return true
        return binAnc in ancestors(binSub)
    }

    fun findMethod(owner: String, name: String, params: String): Member? =
        ancestors(owner).firstNotNullOfOrNull { type -> methods[type]?.firstOrNull { it.name == name && it.params == params } }

    fun findMethodsByName(owner: String, name: String): List<Member> =
        ancestors(owner).flatMap { type -> methods[type].orEmpty().filter { it.name == name } }

    fun findMethodByArity(owner: String, name: String, arity: Int): List<Member> =
        ancestors(owner).flatMap { type -> methods[type].orEmpty().filter { it.name == name && it.arity == arity } }

    fun constructors(owner: String): List<Member> =
        declaredMethods(owner).filter { it.name == "<init>" }

    fun findField(owner: String, name: String): Member? =
        ancestors(owner).firstNotNullOfOrNull { type -> fields[type]?.firstOrNull { it.name == name } }

    fun visibleMethod(owner: String, name: String, params: String): Member? =
        findMethod(owner, name, params)?.takeIf { it.isVisible }

    fun visibleField(owner: String, name: String): Member? =
        findField(owner, name)?.takeIf { it.isVisible }

    companion object {
        private val cache = HashMap<Path, Forge1192BackportSdkIndex>()

        @Synchronized
        fun of(jar: Path): Forge1192BackportSdkIndex =
            cache.getOrPut(jar.toAbsolutePath().normalize()) { load(jar) }

        fun combined(jars: List<Path>): Forge1192BackportSdkIndex {
            val classes = HashMap<String, ClassInfo>()
            val methods = HashMap<String, MutableList<Member>>()
            val fields = HashMap<String, MutableList<Member>>()
            for (jar in jars) {
                val idx = of(jar)
                for ((k, v) in idx.classes) classes.putIfAbsent(k, v)
                for ((k, v) in idx.methods) methods.getOrPut(k) { mutableListOf() }.addAll(v)
                for ((k, v) in idx.fields) fields.getOrPut(k) { mutableListOf() }.addAll(v)
            }
            return Forge1192BackportSdkIndex(classes, methods, fields)
        }

        private fun load(jar: Path): Forge1192BackportSdkIndex {
            val classes = HashMap<String, ClassInfo>(8192)
            val methods = HashMap<String, List<Member>>(8192)
            val fields = HashMap<String, List<Member>>(8192)
            ZipFile(jar.toFile()).use { zf ->
                val entries = zf.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.isDirectory || !entry.name.endsWith(".class") || entry.name == "module-info.class") continue
                    if (entry.name.startsWith("META-INF/versions/")) continue
                    val cf = zf.getInputStream(entry).use { DataInputStream(it).use { dis -> ClassFile(dis) } }
                    val owner = cf.name.replace('/', '.')
                    val innerAttr = cf.getAttribute(InnerClassesAttribute.tag) as? InnerClassesAttribute
                    var outer: String? = null
                    if (innerAttr != null) {
                        for (i in 0 until innerAttr.tableLength()) {
                            if (innerAttr.innerClass(i) == cf.name) {
                                outer = innerAttr.outerClass(i)?.replace('/', '.')
                                break
                            }
                        }
                    }
                    val sig = (cf.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                    classes[owner] = ClassInfo(
                        name = owner,
                        superName = cf.superclass?.takeIf { it.isNotEmpty() }?.replace('/', '.'),
                        interfaces = cf.interfaces.map { it.replace('/', '.') },
                        flags = cf.accessFlags,
                        signature = sig,
                        outer = outer,
                    )
                    methods[owner] = cf.methods.map { m ->
                        val mSig = (m.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                        Member(owner, m.name, m.descriptor, m.accessFlags, mSig)
                    }
                    fields[owner] = cf.fields.map { f ->
                        val fSig = (f.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                        Member(owner, f.name, f.descriptor, f.accessFlags, fSig)
                    }
                }
            }
            return Forge1192BackportSdkIndex(classes, methods, fields)
        }

        fun descriptorArity(desc: String): Int {
            var i = 1
            var count = 0
            while (i < desc.length && desc[i] != ')') {
                while (desc[i] == '[') i++
                if (desc[i] == 'L') {
                    val semi = desc.indexOf(';', i)
                    if (semi < 0) break
                    i = semi + 1
                } else {
                    i++
                }
                count++
            }
            return count
        }
    }
}
