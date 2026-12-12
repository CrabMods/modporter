package com.modporter.rules.forge1122to1165

import javassist.bytecode.AccessFlag
import javassist.bytecode.AnnotationDefaultAttribute
import javassist.bytecode.AnnotationsAttribute
import javassist.bytecode.ClassFile
import javassist.bytecode.annotation.ArrayMemberValue
import javassist.bytecode.annotation.BooleanMemberValue
import javassist.bytecode.annotation.EnumMemberValue
import javassist.bytecode.annotation.MemberValue
import java.io.DataInputStream
import java.nio.file.Path
import java.util.jar.Attributes
import java.util.jar.JarFile

/**
 * Read the two pinned class files as data. In particular, reading enum order
 * must not run the enum initializer or resolve the listener implementation.
 */
internal object NativeSubscriptionAbi {
    val priorities = listOf("HIGHEST", "HIGH", "NORMAL", "LOW", "LOWEST")

    fun verify(jar: Path, pkg: String) {
        JarFile(jar.toFile()).use { archive ->
            require(archive.manifest?.mainAttributes?.getValue(Attributes.Name.CLASS_PATH) == null) {
                "Native EventBus ABI cannot use an unpinned manifest classpath"
            }
            fun read(simple: String): ClassFile {
                val name = "$pkg.$simple"
                val resource = name.replace('.', '/') + ".class"
                val entry = archive.entries().asSequence().singleOrNull { it.name == resource }
                require(entry != null && entry.size in 1L..65536L) {
                    "Expected exactly one native EventBus definition of $resource"
                }
                return DataInputStream(archive.getInputStream(entry).buffered()).use { input ->
                    ClassFile(input).also { require(it.name == name && input.read() == -1) { "Wrong EventBus owner: $resource" } }
                }
            }
            val annotation = read("SubscribeEvent")
            val priority = read("EventPriority")
            require(annotation.accessFlags == (AccessFlag.PUBLIC or AccessFlag.ANNOTATION or
                AccessFlag.INTERFACE or AccessFlag.ABSTRACT) &&
                annotation.interfaces.toList() == listOf("java.lang.annotation.Annotation"))
            val descriptor = "L" + priority.name.replace('.', '/') + ";"
            require(priority.accessFlags and AccessFlag.ENUM != 0 && AccessFlag.isPublic(priority.accessFlags) &&
                priority.superclass == "java.lang.Enum")
            val constants = priority.fields.filter { it.accessFlags and AccessFlag.ENUM != 0 }
            require(constants.map { it.name } == priorities && constants.all {
                it.descriptor == descriptor && it.accessFlags ==
                    (AccessFlag.PUBLIC or AccessFlag.STATIC or AccessFlag.FINAL or AccessFlag.ENUM)
            }) { "Native EventBus priority constants or order differ" }

            fun MemberValue?.enum(type: String, value: String) =
                this is EnumMemberValue && this.type == type && this.value == value
            val visible = annotation.getAttribute(AnnotationsAttribute.visibleTag) as? AnnotationsAttribute
            fun value(name: String) = visible?.annotations
                ?.singleOrNull { it.typeName == "java.lang.annotation.$name" }?.getMemberValue("value")
            val target = value("Target") as? ArrayMemberValue
            require(value("Retention").enum("java.lang.annotation.RetentionPolicy", "RUNTIME") &&
                target?.value?.singleOrNull().enum("java.lang.annotation.ElementType", "METHOD")) {
                "Native subscription reachability differs"
            }
            require(annotation.methods.size == 2)
            fun default(name: String, result: String): MemberValue {
                val method = annotation.methods.single { it.name == name }
                require(method.accessFlags == (AccessFlag.PUBLIC or AccessFlag.ABSTRACT) &&
                    method.descriptor == "()$result") { "Unexpected native subscription signature: $name" }
                val attr = method.getAttribute(AnnotationDefaultAttribute.tag) as? AnnotationDefaultAttribute
                return requireNotNull(attr?.defaultValue) { "Missing native subscription default: $name" }
            }
            val canceled = default("receiveCanceled", "Z")
            require(default("priority", descriptor).enum(priority.name, "NORMAL") &&
                canceled is BooleanMemberValue && !canceled.value) {
                "Native subscription priority or cancellation default differs"
            }
        }
    }
}
