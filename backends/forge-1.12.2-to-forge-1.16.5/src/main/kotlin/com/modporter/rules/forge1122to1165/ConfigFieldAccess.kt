package com.modporter.rules.forge1122to1165

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.CodeAttribute
import javassist.bytecode.ConstPool
import javassist.bytecode.Opcode
import java.io.DataInputStream

/** An already-approved binding must implement a direct getter and setter, not callbacks by name. */
internal sealed interface ConfigFieldAccess {
    interface Integer : ConfigFieldAccess {
        fun read(): Int
        fun write(value: Int)
    }
    interface Flag : ConfigFieldAccess {
        fun read(): Boolean
        fun write(value: Boolean)
    }
    interface Strings : ConfigFieldAccess {
        fun read(): Array<String>
        fun write(value: Array<String>)
    }
}

/**
 * The getter and setter must access exactly the same public static writable slot.
 * Check the compiled accessors before invoking either of them. The caller still
 * owns authorization of the loader, owner class and config key; this check
 * neither discovers arbitrary holders nor opens private members.
 */
internal class ConfigFieldProof(owner: Class<*>) {
    private val loader = requireNotNull(owner.classLoader) { "Expected an application config owner" }
    private val config = definition(owner).also { require(AccessFlag.isPublic(it.accessFlags)) }

    private fun definition(type: Class<*>): ClassFile {
        require(type.classLoader === loader) { "Config accessor crosses loader boundaries" }
        val path = type.name.replace('.', '/') + ".class"
        val entry = loader.getResources(path).asSequence().singleOrNull()
        require(entry != null && entry.protocol in setOf("file", "jar")) { "Expected one local config definition" }
        if (entry.protocol == "jar") require(entry.path.startsWith("file:")) { "Expected a local config archive" }
        return DataInputStream(entry.openStream().buffered()).use { bytes ->
            ClassFile(bytes).also {
                require(it.name == type.name && bytes.read() == -1) { "Unexpected config definition" }
            }
        }
    }

    fun verify(name: String, access: ConfigFieldAccess) {
        val type = when (access) {
            is ConfigFieldAccess.Integer -> "I"
            is ConfigFieldAccess.Flag -> "Z"
            is ConfigFieldAccess.Strings -> "[Ljava/lang/String;"
        }
        val slot = config.fields.singleOrNull { it.name == name }
        require(slot != null && slot.descriptor == type && AccessFlag.isPublic(slot.accessFlags) &&
            slot.accessFlags and (AccessFlag.STATIC or AccessFlag.FINAL) == AccessFlag.STATIC) {
            "Expected a matching mutable public static config field"
        }
        val adapter = definition(access.javaClass)
        val pool = adapter.constPool
        fun field(index: Int) {
            require(pool.getFieldrefClassName(index) == config.name &&
                pool.getFieldrefName(index) == name && pool.getFieldrefType(index) == type) {
                "Config accessor is bound to a different field"
            }
        }
        fun body(method: String, signature: String): CodeAttribute {
            val found = adapter.methods.singleOrNull { it.name == method && it.descriptor == signature }
            require(found != null && AccessFlag.isPublic(found.accessFlags) &&
                found.accessFlags and (AccessFlag.STATIC or AccessFlag.SYNCHRONIZED) == 0)
            return requireNotNull(found.codeAttribute).also { require(it.exceptionTable.size() == 0) }
        }
        val array = access is ConfigFieldAccess.Strings
        val get = body("read", "()$type")
        val reader = get.iterator()
        require(get.codeLength == 4 && reader.byteAt(0) == Opcode.GETSTATIC &&
            reader.byteAt(3) == (if (array) Opcode.ARETURN else Opcode.IRETURN)) {
            "Config getter must be a direct field read"
        }
        field(reader.u16bitAt(1))
        val set = body("write", "($type)V")
        val writer = set.iterator()
        val offset = set.codeLength - 5
        // A Kotlin @JvmField assignment can emit GETSTATIC Owner.Companion;
        // POP before PUTSTATIC. Only the same owner's final companion is valid;
        // the direct default read has already initialized that owner.
        val companion = offset in setOf(4, 10, 11)
        val prefix = if (companion) offset - 4 else offset
        if (prefix != 0) {
            // Kotlin inserts this mandatory parameter check for non-null arrays.
            // Plain Java adapters do not have it. Never allow arbitrary calls here.
            require(array && prefix in 6..7 && writer.byteAt(0) == Opcode.ALOAD_1)
            val constant = if (prefix == 6) {
                require(writer.byteAt(1) == Opcode.LDC)
                writer.byteAt(2)
            } else {
                require(writer.byteAt(1) == Opcode.LDC_W)
                writer.u16bitAt(2)
            }
            require(pool.getTag(constant) == ConstPool.CONST_String && writer.byteAt(prefix - 3) == Opcode.INVOKESTATIC)
            val guard = writer.u16bitAt(prefix - 2)
            require(pool.getMethodrefClassName(guard) == "kotlin.jvm.internal.Intrinsics" &&
                pool.getMethodrefName(guard) == "checkNotNullParameter" &&
                pool.getMethodrefType(guard) == "(Ljava/lang/Object;Ljava/lang/String;)V")
        }
        if (companion) {
            require(writer.byteAt(prefix) == Opcode.GETSTATIC && writer.byteAt(prefix + 3) == Opcode.POP)
            val ref = writer.u16bitAt(prefix + 1)
            val descriptor = "L" + config.name.replace('.', '/') + '$' + "Companion;"
            require(pool.getFieldrefClassName(ref) == config.name && pool.getFieldrefName(ref) == "Companion" &&
                pool.getFieldrefType(ref) == descriptor && config.fields.any {
                    it.name == "Companion" && it.descriptor == descriptor &&
                        it.accessFlags == (AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL)
                })
        }
        require(writer.byteAt(offset) == (if (array) Opcode.ALOAD_1 else Opcode.ILOAD_1) &&
            writer.byteAt(offset + 1) == Opcode.PUTSTATIC && writer.byteAt(offset + 4) == Opcode.RETURN) {
            "Config setter must be a direct field write"
        }
        field(writer.u16bitAt(offset + 2))
    }
}
