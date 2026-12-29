package com.modporter.rules.neoforge262tofabric262

import com.modporter.registry.SdkPair
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.file.Path
import java.util.jar.JarFile
import java.util.zip.ZipInputStream

/** Binary names and exact JVM descriptors. Never resolve a missing symbol on the host JVM. */
internal interface Symbols {
    fun source(owner: String)
    fun getter(owner: String, name: String, descriptor: String)
    fun target(owner: String, member: String = "", descriptor: String = "", static: Boolean = false)
}

internal class SdkSymbols(pair: SdkPair) : Symbols {
    private val source = Index(listOf(pair.source) + pair.sourceClasspath)
    private val target = Index(listOf(pair.target) + pair.targetClasspath)

    override fun source(owner: String) { source.lookup(owner) }

    override fun getter(owner: String, name: String, descriptor: String) {
        val seen = mutableSetOf<String>()
        var current = owner
        while (current.startsWith("net.neoforged.") && seen.add(current)) {
            val type = source.lookup(current)
            if (Member(name, descriptor, false) in type.members) return
            current = type.parent
        }
        error("Missing public event getter")
    }

    override fun target(owner: String, member: String, descriptor: String, static: Boolean) {
        val members = target.lookup(owner).members
        require(member.isEmpty() || Member(member, descriptor, static) in members) {
            "Missing public target SDK member $owner.$member $descriptor (static=$static)"
        }
    }

    private data class Member(val name: String, val descriptor: String, val static: Boolean)

    private data class Definition(val parent: String, val members: Set<Member>)
    private class Index(private val jars: List<Path>) {
        private val classes = mutableMapOf<String, Definition>()
        private val nested by lazy {
            // Fabric API distributes its modules under META-INF/jars.
            buildMap<String, MutableList<ByteArray>> {
                for (path in jars) JarFile(path.toFile()).use { jar ->
                    for (module in jar.entries().asSequence().filter {
                        it.name.startsWith("META-INF/jars/") && it.name.endsWith(".jar")
                    }) {
                        ZipInputStream(jar.getInputStream(module)).use { zip ->
                            while (true) {
                                val entry = zip.nextEntry ?: break
                                if (entry.name.startsWith("net/fabricmc/") && entry.name.endsWith(".class")) {
                                    getOrPut(entry.name) { mutableListOf() }.add(zip.readBytes())
                                }
                            }
                        }
                    }
                }
            }
        }

        fun lookup(owner: String): Definition = classes.getOrPut(owner) {
            val internal = owner.replace('.', '/')
            val entry = "$internal.class"
            val hits = jars.mapNotNull { path ->
                JarFile(path.toFile()).use { jar ->
                    require(jar.entries().asSequence().count { it.name == entry } <= 1) { "Duplicate SDK class" }
                    jar.getJarEntry(entry)?.let { jar.getInputStream(it).use { stream -> stream.readBytes() } }
                }
            }.toMutableList()
            if (internal.startsWith("net/fabricmc/")) hits.addAll(nested[entry].orEmpty())
            require(hits.size == 1) { "Expected one SDK definition of $owner, found ${hits.size}" }
            readMembers(internal, hits.single())
        }
    }

    companion object {
        // Java 25 constant-pool reader, scoped to the public declarations used here.
        private fun readMembers(owner: String, bytes: ByteArray): Definition {
            val input = DataInputStream(ByteArrayInputStream(bytes))
            require(input.readInt() == 0xCAFEBABE.toInt()) { "Invalid class file for $owner" }
            input.readUnsignedShort()
            require(input.readUnsignedShort() in 45..69) { "Unsupported class version for $owner" }
            val count = input.readUnsignedShort()
            val names = arrayOfNulls<String>(count)
            val classes = IntArray(count)
            var slot = 1
            while (slot < count) {
                when (val tag = input.readUnsignedByte()) {
                    1 -> names[slot] = input.readUTF()
                    3, 4, 9, 10, 11, 12, 17, 18 -> input.skipNBytes(4)
                    5, 6 -> { input.skipNBytes(8); slot++ }
                    7 -> classes[slot] = input.readUnsignedShort()
                    8, 16, 19, 20 -> input.skipNBytes(2)
                    15 -> input.skipNBytes(3)
                    else -> error("Invalid constant pool tag $tag in $owner")
                }
                slot++
            }
            require(input.readUnsignedShort() and 1 != 0 &&
                names[classes[input.readUnsignedShort()]] == owner) { "Non-public or mismatched SDK class $owner" }
            val parent = requireNotNull(names[classes[input.readUnsignedShort()]]).replace('/', '.')
            input.skipNBytes(2L * input.readUnsignedShort())
            return Definition(parent, buildSet {
                repeat(2) { // fields, methods
                    repeat(input.readUnsignedShort()) {
                        val flags = input.readUnsignedShort()
                        val name = requireNotNull(names[input.readUnsignedShort()])
                        val desc = requireNotNull(names[input.readUnsignedShort()])
                        if (flags and 1 != 0) add(Member(name, desc, flags and 8 != 0))
                        repeat(input.readUnsignedShort()) {
                            input.readUnsignedShort()
                            input.skipNBytes(input.readInt().toLong() and 0xffffffffL)
                        }
                    }
                }
            })
        }
    }
}
