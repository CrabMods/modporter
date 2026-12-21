package com.modporter.rules.forge1122to1165

import javassist.bytecode.ClassFile
import javassist.bytecode.ConstPool
import java.io.DataInputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarFile
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Forge1122ClassfileBoundaryTest {
    @Test fun productionClassesHaveNoReflectiveMemberAccessOrHostClassLookup() {
        val root = Path.of(Forge1122To1165RulePackProvider::class.java.protectionDomain.codeSource.location.toURI())
        val prefix = "com/modporter/rules/forge1122to1165/"
        val seen = mutableSetOf<String>()
        val forbidden = sortedSetOf<String>()
        fun inspect(stream: InputStream) {
            val file = DataInputStream(stream.buffered()).use { ClassFile(it) }
            seen.add(file.name.substringAfterLast('.'))
            val pool = file.constPool
            for (index in 1 until pool.size) {
                // Examine resolved member references, not UTF-8 literals. The source
                // analyzer still has to recognize and hold reflective author code.
                val member = when (pool.getTag(index)) {
                    ConstPool.CONST_Methodref -> pool.getMethodrefClassName(index) to pool.getMethodrefName(index)
                    ConstPool.CONST_InterfaceMethodref -> pool.getInterfaceMethodrefClassName(index) to pool.getInterfaceMethodrefName(index)
                    else -> continue
                }
                val (owner, name) = member
                val unsafe = owner.startsWith("java.lang.reflect.") || owner.startsWith("kotlin.reflect.") ||
                    owner.endsWith(".ReflectionTypeSolver") || owner.endsWith(".ClassLoaderTypeSolver") ||
                    owner == "java.net.URLClassLoader" ||
                    owner == "java.lang.invoke.MethodHandles" && name in setOf("lookup", "privateLookupIn") ||
                    owner == "java.lang.ClassLoader" && name in setOf("loadClass", "defineClass") ||
                    owner == "java.lang.Class" && (name in setOf("forName", "newInstance", "getEnumConstants") ||
                        listOf("getDeclared", "getField", "getMethod", "getConstructor", "getAnnotation").any(name::startsWith))
                if (unsafe) forbidden.add(file.name + " -> " + owner + "." + name)
            }
        }
        if (Files.isDirectory(root)) {
            val roots = buildList {
                add(root)
                // Also inspect sibling compiled Java classes when Kotlin and Java outputs sit under build/classes/<lang>/main.
                val siblingJava = root.parent?.resolve("java")?.resolve(root.fileName)
                if (siblingJava != null && siblingJava != root && Files.isDirectory(siblingJava)) {
                    add(siblingJava)
                }
            }
            for (classRoot in roots) {
                val targetDir = classRoot.resolve(prefix)
                if (!Files.isDirectory(targetDir)) continue
                Files.walk(targetDir).use { files ->
                    files.filter { it.fileName.toString().endsWith(".class") }.forEach { inspect(Files.newInputStream(it)) }
                }
            }
        } else {
            JarFile(root.toFile()).use { archive ->
                archive.entries().asSequence().filter { it.name.startsWith(prefix) && it.name.endsWith(".class") }
                    .forEach { inspect(archive.getInputStream(it)) }
            }
        }
        assertTrue(seen.containsAll(listOf("Forge1122NativeEventAnnotationPass", "NativeSubscriptionAbi",
            "JdkClassFileTypeSolver", "Forge1122DirectConfigScope", "ConfigFieldProof")), "Expected the complete production output")
        assertTrue(forbidden.isEmpty(), forbidden.joinToString("\n"))
    }
}
