package com.modporter.rules.forge1122to1165

import javassist.bytecode.AccessFlag
import javassist.bytecode.ClassFile
import javassist.bytecode.MethodInfo
import javassist.bytecode.SignatureAttribute
import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.Attributes
import java.util.jar.JarFile

internal object ActionResultNativeAbi {
    const val WRAPPER = "net.minecraft.util.ActionResult"
    private const val OLD = "net.minecraft.util.EnumActionResult"
    private const val NEW = "net.minecraft.util.ActionResultType"
    private const val OBJECT = "Ljava/lang/Object;"
    private const val GENERIC = "<T:Ljava/lang/Object;>"
    private const val EXISTING = "Lnet/minecraft/util/ActionResult;"
    private const val OLD_SHA = "f0c78da010760ecf49df8ccde5d105a2a6a510c7770dc680a4ab1f1707579d2f"
    private const val NEW_SHA = "4989630b3ab57165bfcec6acd7a0a39cf716b2e13601fd4ee74b22a2a8cc24d8"

    fun provePair(old: Path, target: Path) {
        prove(old, OLD, OLD_SHA)
        prove(target, NEW, NEW_SHA)
    }

    private fun prove(path: Path, enumOwner: String, sha: String) {
        require(path.isAbsolute && path.toRealPath() == path && Files.isRegularFile(path, NOFOLLOW_LINKS))
        val md = MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path, NOFOLLOW_LINKS).use { inp ->
            val buf = ByteArray(65536)
            while (true) {
                val n = inp.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        require(HexFormat.of().formatHex(md.digest()) == sha) { "ActionResult ABI digest mismatch" }
        val descEnum = "L" + enumOwner.replace('.', '/') + ";"
        val ctorDesc = "($descEnum$OBJECT)V"

        JarFile(path.toFile()).use { jar ->
            require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH) == null)
            fun one(owner: String): ClassFile {
                val entry = owner.replace('.', '/') + ".class"
                require(jar.stream().filter { it.name == entry }.count() == 1L)
                return jar.getInputStream(jar.getJarEntry(entry)).use { ClassFile(DataInputStream(it)) }
                    .also { require(it.name == owner) }
            }

            val nativeEnum = one(enumOwner)
            require(nativeEnum.superclass == "java.lang.Enum" && nativeEnum.accessFlags and AccessFlag.ENUM != 0)
            for (name in setOf("SUCCESS", "PASS", "FAIL")) {
                val constant = nativeEnum.fields.single { it.name == name && it.descriptor == descEnum }
                val flags = AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL or AccessFlag.ENUM
                require(constant.accessFlags and flags == flags)
            }

            val wrapper = one(WRAPPER)
            require(wrapper.superclass == "java.lang.Object" && wrapper.methods.none { it.name == "<clinit>" })
            require((wrapper.getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature ==
                GENERIC + OBJECT)
            val constructor = wrapper.methods.single { it.name == "<init>" }
            require(constructor.descriptor == ctorDesc && constructor.accessFlags == AccessFlag.PUBLIC)
            require(constructor.generic() == "(${descEnum}TT;)V")
            val c = constructor.exact(intArrayOf(42,183,-1,-1,42,43,181,-1,-1,42,44,181,-1,-1,177))
            constructor.checkMethod(c.indexAt(2), "java.lang.Object", "<init>", "()V")
            val first = constructor.checkField(c.indexAt(7), WRAPPER, descEnum)
            val second = constructor.checkField(c.indexAt(12), WRAPPER, OBJECT)
            for ((key, type) in listOf(first to descEnum, second to OBJECT)) {
                val f = wrapper.fields.single { it.name == key && it.descriptor == type }
                require(f.accessFlags == (AccessFlag.PRIVATE or AccessFlag.FINAL))
            }
            fun getter(name: String, type: String, backing: String) {
                val m = wrapper.methods.single { it.name == name }
                require(m.accessFlags == AccessFlag.PUBLIC && m.descriptor == "()$type")
                val b = m.exact(intArrayOf(42,180,-1,-1,176))
                require(m.checkField(b.indexAt(2), WRAPPER, type) == backing)
            }
            getter("getType", descEnum, first)
            getter("getResult", OBJECT, second)

            if (enumOwner == OLD) {
                val f = wrapper.methods.single { it.name == "newResult" }
                require(f.accessFlags == (AccessFlag.PUBLIC or AccessFlag.STATIC))
                require(f.descriptor == "($descEnum$OBJECT)$EXISTING")
                require(f.generic() == "$GENERIC(${descEnum}TT;)Lnet/minecraft/util/ActionResult<TT;>;")
                val b = f.exact(intArrayOf(187,-1,-1,89,42,43,183,-1,-1,176))
                require(f.constPool.getClassInfo(b.indexAt(1)) == WRAPPER)
                f.checkMethod(b.indexAt(7), WRAPPER, "<init>", ctorDesc)
            } else require(wrapper.methods.none { it.name == "newResult" })
        }
    }

    private fun IntArray.indexAt(n: Int) = this[n] * 256 + this[n + 1]
    private fun MethodInfo.generic() = (getAttribute(SignatureAttribute.tag) as? SignatureAttribute)?.signature
    private fun MethodInfo.exact(pattern: IntArray): IntArray {
        val body = requireNotNull(codeAttribute)
        val b = body.code.map { it.toInt() and 255 }.toIntArray()
        require(b.size == pattern.size && body.exceptionTable.size() == 0 &&
            b.indices.all { pattern[it] < 0 || pattern[it] == b[it] })
        return b
    }
    private fun MethodInfo.checkMethod(cp: Int, owner: String, name: String, desc: String) =
        require(constPool.getMethodrefClassName(cp) == owner && constPool.getMethodrefName(cp) == name &&
            constPool.getMethodrefType(cp) == desc)

    private fun MethodInfo.checkField(cp: Int, owner: String, desc: String): String {
        require(constPool.getFieldrefClassName(cp) == owner && constPool.getFieldrefType(cp) == desc)
        return constPool.getFieldrefName(cp)
    }
}

