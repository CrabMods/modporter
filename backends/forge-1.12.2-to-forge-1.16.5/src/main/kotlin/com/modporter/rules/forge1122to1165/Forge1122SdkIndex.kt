package com.modporter.rules.forge1122to1165

import javassist.bytecode.AccessFlag
import javassist.bytecode.AnnotationsAttribute
import javassist.bytecode.ClassFile
import javassist.bytecode.InnerClassesAttribute
import javassist.bytecode.SignatureAttribute
import javassist.bytecode.annotation.ClassMemberValue
import javassist.bytecode.annotation.EnumMemberValue
import javassist.bytecode.annotation.StringMemberValue
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile

/** Bytecode index of Forge 1.12.2 or 1.16.5 SDK + classpath JARs without reflection or class loading. */
internal class Forge1122SdkIndex private constructor(
    val classes: Map<String, ClassInfo>,
    private val methods: Map<String, List<Member>>,
    private val fields: Map<String, List<Member>>,
) {
    var fallbackIndex: Forge1122SdkIndex? = null
    data class ClassInfo(
        val name: String,
        val superName: String?,
        val interfaces: List<String>,
        val flags: Int,
        val signature: String? = null,
        val outer: String? = null,
    ) {
        var modId: String? = null
            internal set
        var clientOnly: Boolean = false
            internal set
        val isInterface: Boolean get() = flags and AccessFlag.INTERFACE != 0
        val isAbstract: Boolean get() = flags and AccessFlag.ABSTRACT != 0
    }

    data class Member(
        val owner: String,
        val name: String,
        val desc: String,
        val flags: Int,
        val signature: String? = null,
    ) {
        val params: String get() = desc.substring(0, desc.indexOf(')') + 1)
        val isStatic: Boolean get() = flags and AccessFlag.STATIC != 0
        val isAbstract: Boolean get() = flags and AccessFlag.ABSTRACT != 0
        val isFinal: Boolean get() = flags and AccessFlag.FINAL != 0
        val isPrivate: Boolean get() = flags and AccessFlag.PRIVATE != 0
        val isVisible: Boolean get() = flags and (AccessFlag.PUBLIC or AccessFlag.PROTECTED) != 0
        val isEnumConstant: Boolean get() = flags and AccessFlag.ENUM != 0
    }

    private fun resolveKey(name: String): String {
        if (name in classes) return name
        var cur = name
        while ('.' in cur) {
            val idx = cur.lastIndexOf('.')
            cur = cur.substring(0, idx) + '$' + cur.substring(idx + 1)
            if (cur in classes) return cur
        }
        return name
    }

    fun hasClass(name: String): Boolean =
        resolveKey(name) in classes || (fallbackIndex?.hasClass(name) == true)

    fun packages(): Set<String> = classes.keys.mapTo(HashSet()) { it.substringBeforeLast('.', "") }
    fun declaredMethods(owner: String): List<Member> =
        methods[resolveKey(owner)] ?: fallbackIndex?.declaredMethods(owner).orEmpty()

    fun declaredFields(owner: String): List<Member> =
        fields[resolveKey(owner)] ?: fallbackIndex?.declaredFields(owner).orEmpty()

    fun enumConstants(owner: String): List<String> = declaredFields(owner).filter { it.isEnumConstant }.map { it.name }

    fun ancestors(owner: String): List<String> {
        val seen = LinkedHashSet<String>()
        val queue = ArrayDeque(listOf(resolveKey(owner)))
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            if (!seen.add(next)) continue
            val fbKey = fallbackIndex?.resolveKey(next)
            val info = classes[next] ?: (if (fbKey != null) fallbackIndex?.classes?.get(fbKey) else null) ?: continue
            info.superName?.let { queue.add(resolveKey(it)) }
            info.interfaces.forEach { queue.add(resolveKey(it)) }
        }
        return seen.toList()
    }

    fun isSubtype(owner: String, ancestor: String): Boolean {
        val anc = ancestors(owner)
        if (resolveKey(ancestor) in anc) return true
        if (hasClass(ancestor)) return false
        val mapped = Forge1122TypeAndMemberMap.fqnRenames[ancestor]?.let(::resolveKey)
        return mapped != null && mapped in anc
    }

    fun findMethod(owner: String, name: String, params: String? = null): Member? =
        ancestors(owner).firstNotNullOfOrNull { type ->
            declaredMethods(type).firstOrNull { it.name == name && (params == null || it.params == params) }
        }

    fun findStaticZeroArgMethodReturning(owner: String, returnDescriptor: String): Member? {
        val wantedDesc = "()$returnDescriptor"
        val seen = HashSet<String>()
        var cur: String? = resolveKey(owner)
        while (cur != null && seen.add(cur)) {
            val hit = declaredMethods(cur).firstOrNull { m ->
                m.isStatic && (m.flags and AccessFlag.PUBLIC) != 0 && m.desc == wantedDesc
            }
            if (hit != null) return hit
            val fbKey = fallbackIndex?.resolveKey(cur)
            val info = classes[cur] ?: (if (fbKey != null) fallbackIndex?.classes?.get(fbKey) else null) ?: break
            cur = info.superName?.let(::resolveKey)
        }
        return null
    }

    fun findField(owner: String, name: String): Member? =
        ancestors(owner).firstNotNullOfOrNull { type -> declaredFields(type).firstOrNull { it.name == name } }

    fun isClientOnlyClass(name: String): Boolean {
        var cur = resolveKey(name)
        var foundAny = false
        while (true) {
            val local = classes[cur]
            val fb = fallbackIndex?.let { it.classes[it.resolveKey(cur)] }
            if (local != null || fb != null) foundAny = true
            if (local?.clientOnly == true || fb?.clientOnly == true) return true
            if ('$' in cur) cur = cur.substringBeforeLast('$') else break
        }
        if (foundAny) return false
        return name.startsWith("net.minecraft.client.") ||
            name.startsWith("com.mojang.blaze3d.") ||
            name in setOf(
                "net.minecraft.entity.IRendersAsItem",
                "net.minecraft.entity.IChargeableMob",
                "net.minecraft.item.IItemPropertyGetter",
            )
    }

    companion object {
        fun load(jars: List<Path>): Forge1122SdkIndex {
            val classes = HashMap<String, ClassInfo>(8192)
            val methods = HashMap<String, MutableList<Member>>(8192)
            val fields = HashMap<String, MutableList<Member>>(8192)
            for (jar in jars) {
                ZipFile(jar.toFile()).use { zip ->
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        if (entry.isDirectory || !entry.name.endsWith(".class") || entry.name == "module-info.class") {
                            continue
                        }
                        if (entry.name.startsWith("META-INF/")) continue
                        val cf = DataInputStream(zip.getInputStream(entry).buffered()).use { ClassFile(it) }
                        val name = cf.name
                        if (name in classes) continue
                        var outer: String? = null
                        val innerAttr = cf.getAttribute(InnerClassesAttribute.tag) as? InnerClassesAttribute
                        if (innerAttr != null) {
                            for (i in 0 until innerAttr.tableLength()) {
                                if (innerAttr.innerClass(i) == name &&
                                    innerAttr.accessFlags(i) and AccessFlag.STATIC == 0
                                ) {
                                    outer = innerAttr.outerClass(i)
                                    break
                                }
                            }
                        }
                        val sig = (cf.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                        val info = ClassInfo(
                            name = name,
                            superName = cf.superclass,
                            interfaces = cf.interfaces.toList(),
                            flags = cf.accessFlags,
                            signature = sig,
                            outer = outer,
                        )
                        val annAttr = cf.getAttribute(AnnotationsAttribute.visibleTag) as? AnnotationsAttribute
                        val invisAnnAttr = cf.getAttribute(AnnotationsAttribute.invisibleTag) as? AnnotationsAttribute
                        annAttr?.getAnnotation("net.minecraftforge.fml.common.Mod")?.let { ann ->
                            val value = ann.getMemberValue("modid") ?: ann.getMemberValue("value")
                            (value as? StringMemberValue)?.value?.let { info.modId = it }
                        }
                        val onlyInAnn = annAttr?.getAnnotation("net.minecraftforge.api.distmarker.OnlyIn")
                            ?: invisAnnAttr?.getAnnotation("net.minecraftforge.api.distmarker.OnlyIn")
                        if (onlyInAnn != null) {
                            val distVal = (onlyInAnn.getMemberValue("value") as? EnumMemberValue)?.value
                            val ifaceVal = (onlyInAnn.getMemberValue("_interface") as? ClassMemberValue)?.value
                            if (distVal == "CLIENT" && (ifaceVal == null || ifaceVal == "java.lang.Object")) {
                                info.clientOnly = true
                            }
                        }
                        classes[name] = info
                        val mList = ArrayList<Member>(cf.methods.size)
                        for (m in cf.methods) {
                            val mSig = (m.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                            mList.add(Member(name, m.name, m.descriptor, m.accessFlags, mSig))
                        }
                        methods[name] = mList
                        val fList = ArrayList<Member>(cf.fields.size)
                        for (f in cf.fields) {
                            val fSig = (f.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                            fList.add(Member(name, f.name, f.descriptor, f.accessFlags, fSig))
                        }
                        fields[name] = fList
                    }
                }
            }
            return Forge1122SdkIndex(classes, methods, fields)
        }
    }
}
