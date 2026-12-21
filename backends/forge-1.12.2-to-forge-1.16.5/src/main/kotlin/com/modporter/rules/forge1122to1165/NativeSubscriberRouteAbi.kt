package com.modporter.rules.forge1122to1165

import javassist.bytecode.AccessFlag
import javassist.bytecode.AnnotationDefaultAttribute
import javassist.bytecode.AnnotationsAttribute
import javassist.bytecode.ClassFile
import javassist.bytecode.annotation.ArrayMemberValue
import javassist.bytecode.annotation.EnumMemberValue
import javassist.bytecode.annotation.MemberValue
import javassist.bytecode.annotation.StringMemberValue
import java.io.DataInputStream
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarFile

/**
 * Select a subscriber bus from the target event superclass chain, not a class-name suffix.
 * Reading a .class here must not cause event initialization, a plugin scan or a loader launch.
 */
internal object NativeSubscriberRouteAbi {
    const val OWNER = "net.minecraftforge.fml.common.Mod.EventBusSubscriber"
    const val OLD_SIDE = "net.minecraftforge.fml.relauncher.Side"
    const val DIST = "net.minecraftforge.api.distmarker.Dist"
    private const val SUBSCRIBER = "net.minecraftforge.fml.common.Mod\$EventBusSubscriber"
    private const val BUS = "$SUBSCRIBER\$Bus"
    private const val MARKER = "net.minecraftforge.fml.event.lifecycle.IModBusEvent"
    private const val LEGACY_EVENT = "net.minecraftforge.fml.common.eventhandler.Event"
    private const val TARGET_EVENT = "net.minecraftforge.eventbus.api.Event"

    enum class Bus { FORGE, MOD }

    /** Only this entry point admits target inputs to the production annotation transaction. */
    class Pins(
        private val original: Path,
        private val target: String?,
        private val markers: String?,
    ) {
        private val archives = StockClientArchives(null, null, null)

        fun verify(): Pair<Path, Path> {
            archives.checked(original.toString(),
                "af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d", "Forge 14.23.5.2859 client")
            val named = archives.checked(target,
                "895431a2b602762601c5fd051d201a18e6da7c87c81cc60740d9da1861e486b5", "Forge 36.2.42 subscriber target")
            val marker = archives.checked(markers,
                "46d9d0b4a42ab220a2baa25807bc7a076c2cb51594fa6c013c595f43b92956b3", "mergetool 1.0.9:api markers")
            return named to marker
        }

        fun bus(events: Set<String>): Bus {
            val (named, marker) = verify()
            return inspect(original, named, marker, events)
        }
    }

    private fun read(jar: JarFile, name: String): ClassFile {
        val resource = name.replace('.', '/') + ".class"
        val entry = requireNotNull(jar.getJarEntry(resource)) { "Missing native event declaration: $name" }
        require(entry.size in 1..262144)
        return DataInputStream(jar.getInputStream(entry).buffered()).use {
            ClassFile(it).also { type ->
                require(type.name == name && it.read() == -1 && AccessFlag.isPublic(type.accessFlags)) {
                    "Unexpected native event declaration: $name"
                }
            }
        }
    }

    private fun enumNames(jar: JarFile, name: String): List<String> {
        val type = read(jar, name)
        require(type.superclass == "java.lang.Enum" && type.accessFlags and AccessFlag.ENUM != 0)
        return type.fields.filter { it.accessFlags and AccessFlag.ENUM != 0 }.map { it.name }
    }

    private fun metadata(jar: JarFile, old: Boolean) {
        val type = read(jar, SUBSCRIBER)
        require(type.accessFlags and AccessFlag.ANNOTATION != 0 && type.methods.size == (if (old) 2 else 3))
        fun MemberValue?.matches(t: String, v: String) = this is EnumMemberValue && this.type == t && this.value == v
        val visible = type.getAttribute(AnnotationsAttribute.visibleTag) as AnnotationsAttribute
        fun value(name: String) = visible.annotations.single { it.typeName == "java.lang.annotation.$name" }
            .getMemberValue("value")
        require(value("Retention").matches("java.lang.annotation.RetentionPolicy", "RUNTIME"))
        val usage = value("Target") as ArrayMemberValue
        require(usage.value.single().matches("java.lang.annotation.ElementType", "TYPE"))
        fun default(name: String, descriptor: String): MemberValue {
            val method = type.methods.single { it.name == name }
            require(method.descriptor == "()$descriptor")
            val attribute = method.getAttribute(AnnotationDefaultAttribute.tag) as AnnotationDefaultAttribute
            return attribute.defaultValue
        }
        val side = if (old) OLD_SIDE else DIST
        val values = default("value", "[L" + side.replace('.', '/') + ";") as ArrayMemberValue
        require(values.value.size == 2 && values.value[0].matches(side, "CLIENT") &&
            values.value[1].matches(side, if (old) "SERVER" else "DEDICATED_SERVER"))
        require((default("modid", "Ljava/lang/String;") as StringMemberValue).value.isEmpty())
        if (!old) {
            require(default("bus", "L" + BUS.replace('.', '/') + ";").matches(BUS, "FORGE"))
            require(enumNames(jar, BUS) == listOf("FORGE", "MOD") && read(jar, MARKER).isInterface)
        }
    }

    private fun chain(jar: JarFile, event: String, terminal: String): Boolean {
        val seen = mutableSetOf<String>()
        var owner = event
        var mod = false
        while (owner != terminal) {
            require(owner.startsWith("net.minecraftforge.") && seen.size < 20 && seen.add(owner)) {
                "Unverified event lineage: $event"
            }
            val native = read(jar, owner)
            require(!native.isInterface && native.interfaces.all { it == MARKER }) {
                "Unverified event interface: $owner"
            }
            mod = mod || MARKER in native.interfaces
            owner = requireNotNull(native.superclass)
        }
        return mod
    }

    /** ABI comparison only. It cannot grant a production profile or write any source. */
    fun inspect(source: Path, target: Path, markers: Path, events: Set<String>): Bus {
        require(events.isNotEmpty())
        return JarFile(source.toFile()).use { old ->
            JarFile(target.toFile()).use { next ->
                JarFile(markers.toFile()).use { dist ->
                    for (jar in listOf(old, next, dist)) {
                        require(jar.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH) == null)
                    }
                    metadata(old, true)
                    metadata(next, false)
                    require(enumNames(old, OLD_SIDE) == listOf("CLIENT", "SERVER") &&
                        enumNames(dist, DIST) == listOf("CLIENT", "DEDICATED_SERVER"))
                    require(next.getJarEntry(DIST.replace('.', '/') + ".class") == null)
                    events.map { event ->
                        require(!chain(old, event, LEGACY_EVENT))
                        if (chain(next, event, TARGET_EVENT)) Bus.MOD else Bus.FORGE
                    }.distinct().singleOrNull() ?: error("One automatic subscriber would need two target buses")
                }
            }
        }
    }
}
