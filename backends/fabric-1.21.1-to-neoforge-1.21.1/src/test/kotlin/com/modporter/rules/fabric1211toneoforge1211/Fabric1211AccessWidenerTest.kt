package com.modporter.rules.fabric1211toneoforge1211

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.MethodInfo
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails

class Fabric1211AccessWidenerTest {
    private val src = "net/minecraft/test/Source"
    private val dst = "net/minecraft/test/Target"
    private val inner = "\$Child"
    private val desc = "(DD)L$src$inner;"
    private val mapped = "(DD)L$dst$inner;"
    private val header = "accessWidener v1 named\n"
    private val call = "extendable method $src select $desc"
    private val tables = FabricToNeoForge1211SdkContext.MappingTables.EMPTY.copy(
        yarnToMojangBinaryClass = mapOf(src to dst, src + inner to dst + inner),
        yarnMethodByDesc = mapOf(Triple(src.replace('/', '.'), "select", desc) to "find"),
        loaded = true,
    )

    private fun type(owner: String, name: String, descriptor: String, flags: Int): ClassFile {
        val cf = ClassFile(false, owner.replace('/', '.'), null)
        cf.addMethod(MethodInfo(cf.constPool, name, descriptor).apply { accessFlags = flags })
        return cf
    }

    private fun convert(
        input: String,
        flags: Int = AccessFlag.PROTECTED or AccessFlag.FINAL,
        destination: String = mapped,
    ): String = Fabric1211AccessWidener.convert(input, tables,
        { type(it, "select", desc, flags) },
        { type(it, "find", destination, flags) },
    )

    @Test
    fun preservesBinaryClassAndMappedMethodDescriptor() {
        val result = convert(header + "accessible class $src$inner # nested\n$call")
        assertEquals("public net.minecraft.test.Target$inner\npublic-f net.minecraft.test.Target\n" +
            "protected-f net.minecraft.test.Target find$mapped\n", result)
    }

    @Test
    fun combinesClassExtensionAndKeepsPublicMethodPublic() {
        val result = convert("accessWidener v2 named\naccessible class $src\nextendable class $src\n$call",
            flags = AccessFlag.PUBLIC)
        assertEquals("public-f net.minecraft.test.Target\npublic-f net.minecraft.test.Target find$mapped\n", result)
    }

    @Test
    fun rejectsMissingTypesAndDifferentParametersOrReturnType() {
        for (bad in listOf("accessible class net/minecraft/test/Missing", call.replace("(DD)", "(D)"),
            call.replace(desc, "(DD)V"), call.replace("select", "selectOther"))) {
            assertFails { convert(header + bad) }
        }
        assertFails { convert(header + call, destination = "(DD)V") }
        assertFails { convert(header + call, destination = mapped.replace("(DD)", "(D)")) }
    }

    @Test
    fun rejectsUnsafeOrPartiallyTranslatableWideners() {
        for (bad in listOf("mutable field $src value I", "transitive-accessible class $src",
            "extendable method $src <init> ()V", "accessible class ../invalid", call)) {
            assertFails { convert(header + call + "\n" + bad) }
        }
        assertFails { convert("accessWidener v2 intermediary\n$call") }
        assertFails { convert(header + call, flags = AccessFlag.STATIC) }
        assertFails { convert(header + call, flags = AccessFlag.PRIVATE) }
        assertFails { convert(header + call, flags = AccessFlag.BRIDGE) }
    }
}
