package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Keep raw tag builders and ordered entries on the target's key appender. */
internal class Neo2612LegacyTagAppenders(private val project: Path, private val mixins: Neo2612GeneratedMixins) {
    private val support by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.datagen.LegacyKeyTagAppender" }
    private var used = false
    private val appenderOwners = mutableSetOf<String>()

    fun sourceBase(unit: CompilationUnit): ClassOrInterfaceType? {
        for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (type.isInterface) continue
            val base = type.extendedTypes.singleOrNull { ext ->
                runCatching { ext.resolve().asReferenceType().qualifiedName == TAG_APPENDER }.getOrDefault(false)
            } ?: continue
            val hasRegistrateRawBuilder = unit.findAll(ClassOrInterfaceDeclaration::class.java).any { cls ->
                cls.getMethodsByName("getOrCreateRawBuilder").singleOrNull()?.body?.map { body ->
                    body.findAll(MethodCallExpr::class.java).any { call ->
                        call.nameAsString == "addTag" &&
                            runCatching { call.resolve().declaringType().qualifiedName == REGISTRATE_TAGS }.getOrDefault(false)
                    }
                }?.orElse(false) == true
            }
            if (hasRegistrateRawBuilder) {
                type.fullyQualifiedName.orElse(null)?.let { appenderOwners += it }
                return base
            }
        }
        return null
    }

    fun plan(unit: CompilationUnit, base: ClassOrInterfaceType?): List<() -> Unit> {
        if (base == null) {
            return unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "add" }
                .mapNotNull { call ->
                    val method = runCatching { call.resolve() }.getOrNull() ?: return@mapNotNull null
                    val declOwner = method.declaringType().qualifiedName
                    val isLegacyAppender = declOwner in appenderOwners || runCatching {
                        method.declaringType().allAncestors.any { it.qualifiedName == TAG_APPENDER } &&
                            !declOwner.startsWith("net.minecraft.") && !declOwner.startsWith("net.neoforged.") &&
                            method.numberOfParams == 1 &&
                            method.getParam(0).type.let { it.isTypeVariable || (it.isArray && it.asArrayType().componentType.isTypeVariable) }
                    }.getOrDefault(false)
                    if (!isLegacyAppender) return@mapNotNull null
                    val rename: () -> Unit = { call.setName("addValue") }
                    rename
                }
        }

        val appender = base.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow()
        val addValues = appender.getMethodsByName("add").filter { it.parameters.size == 1 && it.getParameter(0).typeAsString == "T" }
        if (addValues.isEmpty()) return emptyList()
        val rawTagBody = unit.findAll(ClassOrInterfaceDeclaration::class.java).asSequence()
            .mapNotNull { it.getMethodsByName("getOrCreateRawBuilder").singleOrNull() }
            .firstOrNull()?.body?.orElse(null) ?: return emptyList()
        val oldLookup = rawTagBody.findAll(MethodCallExpr::class.java).singleOrNull {
            it.nameAsString == "addTag" &&
                runCatching { it.resolve().declaringType().qualifiedName == REGISTRATE_TAGS }.getOrDefault(false)
        } ?: return emptyList()

        val accessor = mixins.register(project, Neo2612GeneratedMixins.Mixin(
            "LegacyTagBuilderAccess",
            template("LegacyTagBuilderAccess"),
            "net.minecraft.data.tags.TagsProvider",
            "net/minecraft/data/tags/TagsProvider.java",
            "b9d156716dcaa203e5e131f354108d1a02b8c262e8c633a8137c4b430e9485a8",
            family = "legacy tag builder"
        ))
        used = true
        return listOf({
            check(base.replace(StaticJavaParser.parseClassOrInterfaceType("$support<T>")))
            // The target TagAppender<E,T> erases add(E) to add(Object), so the value overload needs a distinct name.
            addValues.forEach { it.setName("addValue") }
            val tag = oldLookup.getArgument(0)
            val receiver = oldLookup.scope.orElseThrow()
            rawTagBody.setStatement(0, StaticJavaParser.parseStatement(
                "return (($accessor) (Object) $receiver).modporter\$rawBuilder($tag);"))
        })
    }

    fun generated(): Map<Path, String> {
        if (!used) return emptyMap()
        val file = "src/main/java/" + support.replace('.', '/') + ".java"
        return mapOf(project.resolve(file) to template("LegacyKeyTagAppender").replace("@PACKAGE@", support.substringBeforeLast('.')))
    }

    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    private companion object {
        const val TAG_APPENDER = "net.minecraft.data.tags.TagsProvider.TagAppender"
        const val REGISTRATE_TAGS = "com.tterrag.registrate.providers.RegistrateTagsProvider"
    }
}
