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
    fun callback(api: String, field: String, listener: String, method: String, descriptor: String, signature: String?)
    fun genericSubinterface(owner: String, base: String)
    fun getter(owner: String, name: String, descriptor: String)
    fun target(owner: String, member: String = "", descriptor: String = "", static: Boolean = false,
               signature: String? = null)
}

internal class SdkSymbols(sourceJars: List<Path>, targetJars: List<Path>) : Symbols {
    constructor(pair: SdkPair) : this(listOf(pair.source) + pair.sourceClasspath, listOf(pair.target) + pair.targetClasspath)
    private val source = Index(sourceJars)
    private val target = Index(targetJars)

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

    override fun genericSubinterface(owner: String, base: String) {
        val type = target.lookup(owner)
        val internal = base.replace('.', '/')
        require(type.isInterface && target.lookup(base).isInterface && type.parent == "java.lang.Object" &&
            type.interfaces == listOf(internal) &&
            type.signature == "<T:Ljava/lang/Object;>Ljava/lang/Object;L$internal<TT;>;") {
            "Expected $owner<T> to extend $base<T>"
        }
    }

    override fun target(owner: String, member: String, descriptor: String, static: Boolean, signature: String?) {
        val members = target.lookup(owner).members
        if (member.isEmpty()) {
            require(signature == null)
            return
        }
        val attributes = requireNotNull(members[Member(member, descriptor, static)]) {
            "Missing public target SDK member $owner.$member $descriptor (static=$static)"
        }
        require(signature == null || attributes.signature == signature) {
            "Unexpected generic signature for $owner.$member $descriptor"
        }
    }

    override fun callback(api: String, field: String, listener: String, method: String, descriptor: String, signature: String?) {
        val event = "net.fabricmc.fabric.api.event.Event"
        val erased = "Lnet/fabricmc/fabric/api/event/Event"
        val type = target.lookup(api)
        val binding = Member(field, "$erased;", true)
        require(type.members[binding]?.signature == "$erased<L${listener.replace('.', '/')};>;")
        val base = target.lookup(event)
        require(base.signature == "<T:Ljava/lang/Object;>Ljava/lang/Object;" &&
            base.members[Member("register", "(Ljava/lang/Object;)V", false)]?.signature == "(TT;)V")
        val callback = target.lookup(listener)
        require(callback.isInterface && callback.interfaces.isEmpty() && callback.signature == null)
        val sam = callback.members.entries.single { it.value.isAbstract && !it.key.static }
        require(sam.key == Member(method, descriptor, false) && sam.value.signature == signature)
    }

    private data class Member(val name: String, val descriptor: String, val static: Boolean)

    private data class Attributes(val signature: String?, val isAbstract: Boolean)
    private data class Definition(val parent: String, val members: Map<Member, Attributes>,
                                  val isInterface: Boolean, val interfaces: List<String>, val signature: String?)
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
            val access = input.readUnsignedShort()
            require(access and 1 != 0 &&
                names[classes[input.readUnsignedShort()]] == owner) { "Non-public or mismatched SDK class $owner" }
            val parent = requireNotNull(names[classes[input.readUnsignedShort()]]).replace('/', '.')
            val interfaces = List(input.readUnsignedShort()) {
                requireNotNull(names[classes[input.readUnsignedShort()]])
            }
            fun signature(): String? {
                var result: String? = null
                repeat(input.readUnsignedShort()) {
                    val name = requireNotNull(names[input.readUnsignedShort()])
                    val size = input.readInt().toLong() and 0xffffffffL
                    if (name == "Signature") {
                        require(size == 2L && result == null)
                        result = requireNotNull(names[input.readUnsignedShort()])
                    } else input.skipNBytes(size)
                }
                return result
            }
            val members = mutableMapOf<Member, Attributes>()
            repeat(2) { // fields, methods
                repeat(input.readUnsignedShort()) {
                    val flags = input.readUnsignedShort()
                    val name = requireNotNull(names[input.readUnsignedShort()])
                    val desc = requireNotNull(names[input.readUnsignedShort()])
                    val attributes = Attributes(signature(), flags and 0x400 != 0)
                    if (flags and 1 != 0) {
                        require(members.put(Member(name, desc, flags and 8 != 0), attributes) == null)
                    }
                }
            }
            return Definition(parent, members, access and 0x200 != 0, interfaces, signature())
        }
    }
}
