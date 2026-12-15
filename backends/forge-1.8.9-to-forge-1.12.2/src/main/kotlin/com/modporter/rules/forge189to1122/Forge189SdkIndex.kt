package com.modporter.rules.forge189to1122

import javassist.bytecode.AccessFlag
import javassist.bytecode.AnnotationsAttribute
import javassist.bytecode.ClassFile
import javassist.bytecode.InnerClassesAttribute
import javassist.bytecode.SignatureAttribute
import javassist.bytecode.annotation.StringMemberValue
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile

/** Bytecode index of one Forge/Minecraft SDK jar or dependency library. */
internal class Forge189SdkIndex private constructor(
    val classes: Map<String, ClassInfo>,
    private val methods: Map<String, List<Member>>,
    private val fields: Map<String, List<Member>>
) {
    data class ClassInfo(
        val name: String,
        val superName: String?,
        val interfaces: List<String>,
        val flags: Int,
        val signature: String? = null,
        val outer: String? = null
    ) {
        var api: Pair<String, String>? = null
            internal set
        var modId: String? = null
            internal set
        val isInterface get() = flags and AccessFlag.INTERFACE != 0
        val isAbstract get() = flags and AccessFlag.ABSTRACT != 0
    }

    data class Member(
        val owner: String,
        val name: String,
        val desc: String,
        val flags: Int,
        val exceptions: List<String> = emptyList(),
        val signature: String? = null
    ) {
        var constantString: String? = null
            internal set
        val params get() = desc.substring(0, desc.indexOf(')') + 1)
        val isStatic get() = flags and AccessFlag.STATIC != 0
        val isAbstract get() = flags and AccessFlag.ABSTRACT != 0
        val isFinal get() = flags and AccessFlag.FINAL != 0
        val isPrivate get() = flags and AccessFlag.PRIVATE != 0
        val isPublic get() = flags and AccessFlag.PUBLIC != 0
        val isProtected get() = flags and AccessFlag.PROTECTED != 0
        val isVisible get() = flags and (AccessFlag.PUBLIC or AccessFlag.PROTECTED) != 0
        val isEnumConstant get() = flags and AccessFlag.ENUM != 0
        val isVarargs get() = flags and AccessFlag.VARARGS != 0
    }

    // Includes inherited declarations, non-public fields and enum constants. The index
    // is built from the same paired SDK and selected library classes as the solver.
    private val fieldNames by lazy(LazyThreadSafetyMode.PUBLICATION) {
        fields.values.flatMapTo(HashSet()) { members -> members.map { it.name } }
    }
    fun hasFieldName(name: String) = name in fieldNames

    fun has(name: String) = name in classes
    fun packages(): Set<String> = classes.keys.mapTo(HashSet()) { it.substringBeforeLast('.', "") }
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

    fun isSubtype(owner: String, ancestor: String) = ancestor in ancestors(owner)

    fun constructorParams(owner: String, params: String): String =
        classes[owner]?.outer?.let { "(L" + it.replace('.', '/') + ";" + params.removePrefix("(") } ?: params

    fun findMethod(owner: String, name: String, params: String): Member? =
        ancestors(owner).firstNotNullOfOrNull { type -> methods[type]?.firstOrNull { it.name == name && it.params == params } }

    fun findField(owner: String, name: String): Member? =
        ancestors(owner).firstNotNullOfOrNull { type -> fields[type]?.firstOrNull { it.name == name } }

    fun visibleMethod(owner: String, name: String, params: String): Member? = findMethod(owner, name, params)?.takeIf { it.isVisible }

    fun visibleField(owner: String, name: String): Member? = findField(owner, name)?.takeIf { it.isVisible }

    fun unimplemented(owner: String): List<Member> {
        val all = ancestors(owner)
        val concrete = all.flatMap { declaredMethods(it) }.filter { !it.isAbstract && !it.isStatic }
            .mapTo(HashSet()) { it.name + it.params }
        return all.flatMap { declaredMethods(it) }.filter { it.isAbstract && it.name + it.params !in concrete }
            .distinctBy { it.name + it.params }
    }

    companion object {
        private val cache = HashMap<Path, Forge189SdkIndex>()

        @Synchronized
        fun of(jar: Path): Forge189SdkIndex = cache.getOrPut(jar.toAbsolutePath().normalize()) { load(jar) }

        @Synchronized
        fun forgetTemporary(jar: Path) {
            cache.remove(jar.toAbsolutePath().normalize())
        }

        fun packages(jars: List<Path>): Set<String> = jars.flatMapTo(HashSet()) { of(it).packages() }

        fun combined(
            sdk: Path,
            libraries: List<Path>,
            packages: Set<String>,
            own: (String) -> Boolean,
            renamed: (String) -> String = { it }
        ): Forge189SdkIndex {
            val base = of(sdk)
            if (libraries.isEmpty()) return base
            val classes = HashMap(base.classes)
            val methods = HashMap(base.methods)
            val fields = HashMap(base.fields)
            for (jar in libraries) {
                val library = of(jar)
                for ((name, info) in library.classes) {
                    if (name in classes || own(name) || renamed(name).substringBeforeLast('.', "") !in packages) continue
                    classes[name] = info
                    library.methods[name]?.let { methods[name] = it }
                    library.fields[name]?.let { fields[name] = it }
                }
            }
            return Forge189SdkIndex(classes, methods, fields)
        }

        private fun load(jar: Path): Forge189SdkIndex {
            val classes = HashMap<String, ClassInfo>()
            val methods = HashMap<String, MutableList<Member>>()
            val fields = HashMap<String, MutableList<Member>>()
            ZipFile(jar.toFile()).use { zip ->
                for (entry in zip.entries()) {
                    if (!entry.name.endsWith(".class")) continue
                    val file = zip.getInputStream(entry).use { ClassFile(DataInputStream(it)) }
                    val name = file.name
                    val inner = file.getAttribute(InnerClassesAttribute.tag) as? InnerClassesAttribute
                    val outer = inner?.let { table ->
                        (0 until table.tableLength()).firstOrNull { table.innerClass(it) == name }?.let { i ->
                            table.outerClass(i)?.takeIf { table.accessFlags(i) and AccessFlag.STATIC == 0 }
                        }
                    }
                    val info = ClassInfo(
                        name,
                        file.superclass?.takeIf { name != "java.lang.Object" },
                        file.interfaces.toList(),
                        file.accessFlags,
                        (file.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature,
                        outer
                    )
                    val annotations = file.getAttribute(AnnotationsAttribute.visibleTag) as? AnnotationsAttribute
                    val mod = annotations?.getAnnotation("net.minecraftforge.fml.common.Mod")
                    info.modId = (mod?.getMemberValue("modid") as? StringMemberValue)?.value
                    val api = annotations?.getAnnotation("net.minecraftforge.fml.common.API")
                    val provider = (api?.getMemberValue("provides") as? StringMemberValue)?.value
                    val apiOwner = (api?.getMemberValue("owner") as? StringMemberValue)?.value
                    if (provider != null && apiOwner != null) info.api = apiOwner to provider
                    classes[name] = info
                    for (method in file.methods) {
                        methods.getOrPut(name) { mutableListOf() } += Member(
                            name, method.name, method.descriptor, method.accessFlags,
                            method.exceptionsAttribute?.exceptions?.toList().orEmpty(),
                            (method.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                        )
                    }
                    for (field in file.fields) {
                        val member = Member(
                            name, field.name, field.descriptor, field.accessFlags,
                            signature = (field.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                        )
                        if (member.isStatic && member.isFinal && field.descriptor == "Ljava/lang/String;" && field.constantValue != 0) {
                            member.constantString = file.constPool.getStringInfo(field.constantValue)
                        }
                        fields.getOrPut(name) { mutableListOf() } += member
                    }
                }
            }
            return Forge189SdkIndex(classes, methods, fields)
        }
    }
}
