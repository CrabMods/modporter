package com.modporter.rules.forge1192to1201

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.CodeIterator
import javassist.bytecode.InnerClassesAttribute
import javassist.bytecode.Opcode
import javassist.bytecode.SignatureAttribute
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile

/** Bytecode-only index of one Forge/Minecraft SDK jar or dependency library (zero reflection). */
internal class Forge1192SdkIndex private constructor(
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

    companion object {
        private val cache = HashMap<Path, Forge1192SdkIndex>()

        @Synchronized
        fun of(jar: Path): Forge1192SdkIndex =
            cache.getOrPut(jar.toAbsolutePath().normalize()) { load(jar) }

        fun combined(jars: List<Path>, catalogPrefixes: Set<String> = emptySet()): Forge1192SdkIndex {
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
            return Forge1192SdkIndex(classes, methods, fields, catalogPrefixes)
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

        private fun load(jar: Path): Forge1192SdkIndex {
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
            return Forge1192SdkIndex(classes, methods, fields)
        }

        /**
         * Resolves the local-variable slot written immediately after an invocation of
         * `(invokeOwnerInternal, invokeName, invokeDesc)` inside a uniquely matched method
         * of [targetClassBinaryName]. Returns `null` if the class, method, or store site is
         * missing or ambiguous (strictly fail-closed, zero reflection).
         */
        fun resolveInvokeAssignSlot(
            jars: List<Path>,
            targetClassBinaryName: String,
            methodSpec: String,
            invokeOwnerInternal: String,
            invokeName: String,
            invokeDesc: String,
        ): Int? {
            val entryPath = "${targetClassBinaryName.replace('.', '/')}.class"
            val classFile = jars.firstNotNullOfOrNull { jar ->
                ZipFile(jar.toFile()).use { zip ->
                    val entry = zip.getEntry(entryPath) ?: return@use null
                    zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
                }
            } ?: return null

            val specName = methodSpec.substringBefore('(')
            val specDesc = if ('(' in methodSpec) methodSpec.substring(methodSpec.indexOf('(')) else null
            val matchingMethods = classFile.methods.filter { m ->
                m.name == specName && (specDesc == null || m.descriptor == specDesc)
            }
            if (matchingMethods.size != 1) return null
            val codeAttr = matchingMethods[0].codeAttribute ?: return null
            val cp = classFile.constPool
            val iter: CodeIterator = codeAttr.iterator()
            val matchedSlots = mutableListOf<Int>()

            while (iter.hasNext()) {
                val pos = iter.next()
                val op = iter.byteAt(pos)
                val callMatches = when (op) {
                    Opcode.INVOKEVIRTUAL, Opcode.INVOKESPECIAL, Opcode.INVOKESTATIC -> {
                        val cpIdx = iter.u16bitAt(pos + 1)
                        val owner = cp.getMethodrefClassName(cpIdx)?.replace('.', '/')
                        owner == invokeOwnerInternal &&
                            cp.getMethodrefName(cpIdx) == invokeName &&
                            cp.getMethodrefType(cpIdx) == invokeDesc
                    }
                    Opcode.INVOKEINTERFACE -> {
                        val cpIdx = iter.u16bitAt(pos + 1)
                        val owner = cp.getInterfaceMethodrefClassName(cpIdx)?.replace('.', '/')
                        owner == invokeOwnerInternal &&
                            cp.getInterfaceMethodrefName(cpIdx) == invokeName &&
                            cp.getInterfaceMethodrefType(cpIdx) == invokeDesc
                    }
                    else -> false
                }
                if (!callMatches || !iter.hasNext()) continue
                val nextPos = iter.next()
                val nextOp = iter.byteAt(nextPos)
                val slot = when (nextOp) {
                    Opcode.ISTORE, Opcode.LSTORE, Opcode.FSTORE, Opcode.DSTORE, Opcode.ASTORE -> iter.byteAt(nextPos + 1)
                    in Opcode.ISTORE_0..Opcode.ISTORE_3 -> nextOp - Opcode.ISTORE_0
                    in Opcode.LSTORE_0..Opcode.LSTORE_3 -> nextOp - Opcode.LSTORE_0
                    in Opcode.FSTORE_0..Opcode.FSTORE_3 -> nextOp - Opcode.FSTORE_0
                    in Opcode.DSTORE_0..Opcode.DSTORE_3 -> nextOp - Opcode.DSTORE_0
                    in Opcode.ASTORE_0..Opcode.ASTORE_3 -> nextOp - Opcode.ASTORE_0
                    Opcode.WIDE -> when (iter.byteAt(nextPos + 1)) {
                        Opcode.ISTORE, Opcode.LSTORE, Opcode.FSTORE, Opcode.DSTORE, Opcode.ASTORE -> iter.u16bitAt(nextPos + 2)
                        else -> null
                    }
                    else -> null
                } ?: continue
                matchedSlots += slot
            }
            return matchedSlots.singleOrNull()
        }

        data class ForwardingOverload(
            val newDescriptor: String,
            val addedParamDescriptors: List<String>,
        )

        fun parseParamDescriptors(methodDesc: String): List<String>? {
            if (!methodDesc.startsWith('(')) return null
            val end = methodDesc.indexOf(')')
            if (end < 0) return null
            val params = mutableListOf<String>()
            var i = 1
            while (i < end) {
                val start = i
                while (i < end && methodDesc[i] == '[') i++
                if (i >= end) return null
                when (methodDesc[i]) {
                    'B', 'C', 'D', 'F', 'I', 'J', 'S', 'Z' -> i++
                    'L' -> {
                        val semi = methodDesc.indexOf(';', i + 1)
                        if (semi < 0 || semi >= end || semi == i + 1) return null
                        i = semi + 1
                    }
                    else -> return null
                }
                params += methodDesc.substring(start, i)
            }
            return params
        }

        private fun collectInvokes(
            method: javassist.bytecode.MethodInfo,
            cp: javassist.bytecode.ConstPool,
        ): List<Triple<String, String, String>> {
            val codeAttr = method.codeAttribute ?: return emptyList()
            val iter: CodeIterator = codeAttr.iterator()
            val invokes = mutableListOf<Triple<String, String, String>>()
            while (iter.hasNext()) {
                val pos = iter.next()
                when (iter.byteAt(pos)) {
                    Opcode.INVOKEVIRTUAL, Opcode.INVOKESPECIAL, Opcode.INVOKESTATIC -> {
                        val cpIdx = iter.u16bitAt(pos + 1)
                        val owner = cp.getMethodrefClassName(cpIdx)?.replace('.', '/') ?: continue
                        val name = cp.getMethodrefName(cpIdx) ?: continue
                        val desc = cp.getMethodrefType(cpIdx) ?: continue
                        invokes += Triple(owner, name, desc)
                    }
                    Opcode.INVOKEINTERFACE -> {
                        val cpIdx = iter.u16bitAt(pos + 1)
                        val owner = cp.getInterfaceMethodrefClassName(cpIdx)?.replace('.', '/') ?: continue
                        val name = cp.getInterfaceMethodrefName(cpIdx) ?: continue
                        val desc = cp.getInterfaceMethodrefType(cpIdx) ?: continue
                        invokes += Triple(owner, name, desc)
                    }
                }
            }
            return invokes
        }

        /**
         * Resolves a pure single-call forwarding overload inside [targetClassBinaryName] when
         * the explicit [methodSpec] no longer contains `(invokeOwnerInternal, invokeName, invokeDesc)`
         * and instead delegates solely to a same-owner, same-name overload whose parameter list
         * strictly extends the original parameters. Strictly fail-closed (zero reflection).
         */
        fun resolveForwardingInvokeOverload(
            jars: List<Path>,
            targetClassBinaryName: String,
            methodSpec: String,
            invokeOwnerInternal: String,
            invokeName: String,
            invokeDesc: String,
        ): ForwardingOverload? {
            if ('(' !in methodSpec || ')' !in methodSpec) return null
            val specName = methodSpec.substringBefore('(')
            val specDesc = methodSpec.substring(methodSpec.indexOf('('))
            val ownerInternal = targetClassBinaryName.replace('.', '/')
            val entryPath = "$ownerInternal.class"
            val classFile = jars.firstNotNullOfOrNull { jar ->
                ZipFile(jar.toFile()).use { zip ->
                    val entry = zip.getEntry(entryPath) ?: return@use null
                    zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
                }
            } ?: return null

            val origMethod = classFile.methods.singleOrNull { it.name == specName && it.descriptor == specDesc }
                ?: return null
            val cp = classFile.constPool
            val origInvokes = collectInvokes(origMethod, cp)
            if (Triple(invokeOwnerInternal, invokeName, invokeDesc) in origInvokes) return null
            if (origInvokes.size != 1) return null

            val (delOwner, delName, delDesc) = origInvokes.single()
            if (delOwner != ownerInternal || delName != specName || delDesc == specDesc) return null
            if (specDesc.substringAfter(')') != delDesc.substringAfter(')')) return null

            val origParams = parseParamDescriptors(specDesc) ?: return null
            val delParams = parseParamDescriptors(delDesc) ?: return null
            if (delParams.size <= origParams.size || delParams.take(origParams.size) != origParams) return null

            val delMethod = classFile.methods.singleOrNull { it.name == specName && it.descriptor == delDesc }
                ?: return null
            val delInvokes = collectInvokes(delMethod, cp)
            if (Triple(invokeOwnerInternal, invokeName, invokeDesc) !in delInvokes) return null

            return ForwardingOverload(delDesc, delParams.drop(origParams.size))
        }
    }
}
