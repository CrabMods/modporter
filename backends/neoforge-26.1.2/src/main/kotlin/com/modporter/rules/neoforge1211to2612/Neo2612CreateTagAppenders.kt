package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Path

/** Keep Create's raw tag builder and ordered entries on the target's key appender. */
internal class Neo2612CreateTagAppenders(private val project: Path, private val mixins: Neo2612GeneratedMixins) {
    private val source = Neo2612CreateSourceSnapshot()
    private val support by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.datagen.LegacyKeyTagAppender" }
    private var used = false

    fun sourceBase(unit: CompilationUnit): ClassOrInterfaceType? {
        if (unit.types.singleOrNull()?.fullyQualifiedName?.orElse(null) != TAG_GEN || !source.matches(project)) return null
        val appender = unit.findAll(ClassOrInterfaceDeclaration::class.java).single { it.nameAsString == "CreateTagAppender" }
        return appender.extendedTypes.single().also {
            require(it.resolve().asReferenceType().qualifiedName == "net.minecraft.data.tags.TagsProvider.TagAppender")
        }
    }

    fun plan(unit: CompilationUnit, base: ClassOrInterfaceType?): List<() -> Unit> {
        val owner = unit.types.singleOrNull()?.fullyQualifiedName?.orElse(null)
        if (owner == TAG_GENERATORS && source.matches(project)) {
            return unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "add" }
                .mapNotNull { call ->
                    val method = call.resolve()
                    if (method.declaringType().qualifiedName != "$TAG_GEN.CreateTagAppender") return@mapNotNull null
                    val argument = method.getParam(0).type
                    require(argument.isTypeVariable || argument.isArray && argument.asArrayType().componentType.isTypeVariable) {
                        "Create tag generator's appender does not receive registry values: $call"
                    }
                    val rename: () -> Unit = { call.setName("addValue") }
                    rename
                }
        }
        if (base == null) return emptyList()
        val nested = unit.findAll(ClassOrInterfaceDeclaration::class.java)
        val appender = nested.single { it.nameAsString == "CreateTagAppender" }
        val addValues = appender.getMethodsByName("add")
        require(addValues.size == 2 && addValues.all { it.parameters.single().typeAsString == "T" })
        val provider = nested.single { it.nameAsString == "CreateTagsProvider" }
        val rawTagBody = provider.getMethodsByName("getOrCreateRawBuilder").single().body.orElseThrow()
        val oldLookup = rawTagBody.findAll(MethodCallExpr::class.java).single { it.nameAsString == "addTag" }
        require(oldLookup.resolve().declaringType().qualifiedName == "com.tterrag.registrate.providers.RegistrateTagsProvider")
        val accessor = mixins.register(project, Neo2612GeneratedMixins.Mixin("LegacyTagBuilderAccess", template("LegacyTagBuilderAccess"),
            "net.minecraft.data.tags.TagsProvider", "net/minecraft/data/tags/TagsProvider.java",
            "b9d156716dcaa203e5e131f354108d1a02b8c262e8c633a8137c4b430e9485a8", family = "Create tag builder"))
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

    companion object {
        private const val TAG_GEN = "com.simibubi.create.foundation.data.TagGen"
        private const val TAG_GENERATORS = "com.simibubi.create.infrastructure.data.CreateRegistrateTags"
    }
}
