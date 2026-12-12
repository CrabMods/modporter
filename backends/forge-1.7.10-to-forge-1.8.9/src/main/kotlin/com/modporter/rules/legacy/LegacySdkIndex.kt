package com.modporter.rules.legacy

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.AnnotationsAttribute
import javassist.bytecode.annotation.StringMemberValue
import javassist.bytecode.InnerClassesAttribute
import javassist.bytecode.SignatureAttribute
import java.io.DataInputStream
import java.nio.file.Path
import java.util.zip.ZipFile

/** Bytecode index of one SDK jar: class hierarchy, methods and fields by binary owner name. */
internal class LegacySdkIndex private constructor(
    val classes: Map<String, ClassInfo>,
    private val methods: Map<String, List<Member>>,
    private val fields: Map<String, List<Member>>
) {
    data class ClassInfo(
        val name: String, val superName: String?, val interfaces: List<String>, val flags: Int, val signature: String? = null,
        /** The enclosing class of a non-static member class, whose constructors take that instance first. */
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
        val owner: String, val name: String, val desc: String, val flags: Int,
        val exceptions: List<String> = emptyList(), val signature: String? = null
    ) {
        var constantString: String? = null
            internal set
        val params get() = desc.substring(0, desc.indexOf(')') + 1)
        val isStatic get() = flags and AccessFlag.STATIC != 0
        val isAbstract get() = flags and AccessFlag.ABSTRACT != 0
        val isFinal get() = flags and AccessFlag.FINAL != 0
        val isPrivate get() = flags and AccessFlag.PRIVATE != 0
        /** Visible to mod code: public, or protected for subclasses; mod code never shares an SDK package. */
        val isVisible get() = flags and (AccessFlag.PUBLIC or AccessFlag.PROTECTED) != 0
        val isEnumConstant get() = flags and AccessFlag.ENUM != 0
    }

    fun has(name: String) = name in classes
    fun packages(): Set<String> = classes.keys.mapTo(HashSet()) { it.substringBeforeLast('.', "") }
    fun declaredMethods(owner: String): List<Member> = methods[owner].orEmpty()
    fun declaredFields(owner: String): List<Member> = fields[owner].orEmpty()
    /** Enum constant names of [owner] in declaration (ordinal) order. */
    fun enumConstants(owner: String): List<String> = declaredFields(owner).filter { it.isEnumConstant }.map { it.name }

    /** The owner first, then its superclasses and interfaces, breadth first and without repeats. */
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

    /** Bytecode parameters of a constructor of [owner] declared with source parameters [params]. */
    fun constructorParams(owner: String, params: String): String =
        classes[owner]?.outer?.let { "(L" + it.replace('.', '/') + ";" + params.removePrefix("(") } ?: params

    fun findMethod(owner: String, name: String, params: String): Member? =
        ancestors(owner).firstNotNullOfOrNull { type -> methods[type]?.firstOrNull { it.name == name && it.params == params } }

    fun findField(owner: String, name: String): Member? =
        ancestors(owner).firstNotNullOfOrNull { type -> fields[type]?.firstOrNull { it.name == name } }

    /**
     * Parameter descriptors of [method] as the subclass [owner] binds its declaring class's type variables through
     * its superclasses (a renderer of one entity class); a variable left unbound keeps its erasure.
     */
    fun boundParams(owner: String, method: Member): List<String> {
        val erased = LegacyDerivedRules.split(method.params)
        val signature = method.signature ?: return erased
        val types = try {
            SignatureAttribute.toMethodSignature(signature).parameterTypes
        } catch (e: Exception) {
            return erased
        }
        if (types.size != erased.size) return erased
        val bindings = typeBindings(owner, method.owner)
        return types.mapIndexed { i, type ->
            (type as? SignatureAttribute.TypeVariable)?.let { bindings[it.name] } ?: erased[i]
        }
    }

    /** The type variables of [ancestor], bound to descriptors as [owner]'s superclass chain binds them. */
    private fun typeBindings(owner: String, ancestor: String): Map<String, String> {
        var bindings = emptyMap<String, String>()
        var current = owner
        while (current != ancestor) {
            val info = classes[current] ?: return emptyMap()
            val superName = info.superName ?: return emptyMap()
            val superParameters = classes[superName]?.signature?.let { signature ->
                runCatching { SignatureAttribute.toClassSignature(signature).parameters.map { it.name } }.getOrNull()
            }.orEmpty()
            val arguments = info.signature?.let { signature ->
                runCatching { SignatureAttribute.toClassSignature(signature).superClass.typeArguments }.getOrNull()
            }
            val outer = bindings
            bindings = if (arguments == null || arguments.size != superParameters.size) emptyMap() else
                superParameters.indices.mapNotNull { i ->
                    val argument = arguments[i]
                    if (argument.isWildcard) return@mapNotNull null
                    descriptor(argument.type, outer)?.let { superParameters[i] to it }
                }.toMap()
            current = superName
        }
        return bindings
    }

    private fun descriptor(type: SignatureAttribute.ObjectType?, bindings: Map<String, String>): String? = when (type) {
        is SignatureAttribute.TypeVariable -> bindings[type.name]
        is SignatureAttribute.ClassType -> "L" + binary(type).replace('.', '/') + ";"
        is SignatureAttribute.ArrayType -> null
        else -> null
    }

    private fun binary(type: SignatureAttribute.ClassType): String =
        type.declaringClass?.let { binary(it) + "$" + type.name } ?: type.name

    fun visibleMethod(owner: String, name: String, params: String): Member? = findMethod(owner, name, params)?.takeIf { it.isVisible }

    fun visibleField(owner: String, name: String): Member? = findField(owner, name)?.takeIf { it.isVisible }

    /** Abstract methods a concrete subclass of [owner] would still have to implement. */
    fun unimplemented(owner: String): List<Member> {
        val all = ancestors(owner)
        val concrete = all.flatMap { declaredMethods(it) }.filter { !it.isAbstract && !it.isStatic }
            .mapTo(HashSet()) { it.name + it.params }
        return all.flatMap { declaredMethods(it) }.filter { it.isAbstract && it.name + it.params !in concrete }
            .distinctBy { it.name + it.params }
    }

    companion object {
        private val cache = HashMap<Path, LegacySdkIndex>()

        @Synchronized
        fun of(jar: Path): LegacySdkIndex = cache.getOrPut(jar.toAbsolutePath().normalize()) { load(jar) }

        @Synchronized
        fun forgetTemporary(jar: Path) {
            cache.remove(jar.toAbsolutePath().normalize())
        }

        /** The packages of [jars], to pair a source library with the target release of the same API. */
        fun packages(jars: List<Path>): Set<String> = jars.flatMapTo(HashSet()) { of(it).packages() }

        /**
         * The SDK together with the library APIs a mod is ported across: classes of [libraries] whose package, as
         * [renamed] by the rules, is one of [packages] (the packages of the target releases, so an API that only one
         * version has stays out), except the mod's own copies ([own]). SDK classes win over library copies of them.
         */
        fun combined(sdk: Path, libraries: List<Path>, packages: Set<String>, own: (String) -> Boolean,
                     renamed: (String) -> String = { it }): LegacySdkIndex {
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
            return LegacySdkIndex(classes, methods, fields)
        }

        private fun load(jar: Path): LegacySdkIndex {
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
                    classes[name] = ClassInfo(name, file.superclass?.takeIf { name != "java.lang.Object" },
                        file.interfaces.toList(), file.accessFlags,
                        (file.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature, outer)
                    val annotations = file.getAttribute(AnnotationsAttribute.visibleTag) as? AnnotationsAttribute
                    val mod = annotations?.getAnnotation("net.minecraftforge.fml.common.Mod")
                        ?: annotations?.getAnnotation("cpw.mods.fml.common.Mod")
                    classes.getValue(name).modId = (mod?.getMemberValue("modid") as? StringMemberValue)?.value
                    val api = annotations?.getAnnotation("net.minecraftforge.fml.common.API")
                        ?: annotations?.getAnnotation("cpw.mods.fml.common.API")
                    val provider = (api?.getMemberValue("provides") as? StringMemberValue)?.value
                    val apiOwner = (api?.getMemberValue("owner") as? StringMemberValue)?.value
                    if (provider != null && apiOwner != null) classes.getValue(name).api = apiOwner to provider
                    for (method in file.methods) {
                        methods.getOrPut(name) { mutableListOf() } += Member(
                            name, method.name, method.descriptor, method.accessFlags,
                            method.exceptionsAttribute?.exceptions?.toList().orEmpty(),
                            (method.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
                        )
                    }
                    for (field in file.fields) {
                        val member = Member(name, field.name, field.descriptor, field.accessFlags,
                            signature = (field.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature)
                        if (member.isStatic && member.isFinal && field.descriptor == "Ljava/lang/String;" && field.constantValue != 0) {
                            member.constantString = file.constPool.getStringInfo(field.constantValue)
                        }
                        fields.getOrPut(name) { mutableListOf() } += member
                    }
                }
            }
            return LegacySdkIndex(classes, methods, fields)
        }
    }
}
