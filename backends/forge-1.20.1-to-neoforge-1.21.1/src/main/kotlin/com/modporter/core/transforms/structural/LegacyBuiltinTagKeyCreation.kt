package com.modporter.core.transforms.structural

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Position
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.mapping.TargetMembers

/** The stock Forge item/block tag managers create a tag key and require a non-null ID. */
internal object LegacyBuiltinTagKeyCreation {
    const val RULE_ID = "struct-native-tag-key-creation"
    private const val FORGE = "net.minecraftforge.registries.ForgeRegistries"
    private const val BUILTINS = "net.minecraft.core.registries.BuiltInRegistries"
    private const val REGISTRIES = "net.minecraft.core.registries.Registries"
    private const val TAG_KEY = "net.minecraft.tags.TagKey"
    private val unicodeEscape = Regex("""\\u+[0-9a-fA-F]{4}""")
    private data class Edit(val start: Int, val end: Int, val text: String)

    private fun knownPlatformShape(field: String): Boolean {
        val itemClass = if(field == "ITEM") "world/item/Item" else "world/level/block/Block"
        val expected = "Lnet/minecraft/resources/ResourceKey<Lnet/minecraft/core/Registry<Lnet/minecraft/$itemClass;>;>;"
        val method = TargetMembers.inheritedMethod(TAG_KEY, "create",
            "(Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/tags/TagKey;")
        return TargetMembers.fieldDescriptor(BUILTINS,field) == "Lnet/minecraft/core/DefaultedRegistry;" &&
            TargetMembers.fieldSignatures(REGISTRIES)[field] == expected &&
            method?.owner == TAG_KEY && method.access == "public" &&
            !TargetMembers.hasMethod("net.minecraft.core.Registry", "createTagKey")
    }

    fun shadows(declarations: ProjectSourceDeclarations, pkg: String): Boolean =
        listOf(FORGE,BUILTINS,REGISTRIES,TAG_KEY,"java.util.Objects",
            if(pkg.isEmpty()) "net" else "$pkg.net", if(pkg.isEmpty()) "java" else "$pkg.java")
            .any(declarations::declares)

    fun migrate(source: String, declarations: ProjectSourceDeclarations = ProjectSourceDeclarations.EMPTY): String {
        if (!source.contains("createTagKey") || !source.contains("tags") || unicodeEscape.containsMatchIn(source)) return source
        val parser=JavaParser(ParserConfiguration()
            .setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE)
            .setPreprocessUnicodeEscapes(false).setTabSize(1))
        val parsed=parser.parse(source)
        if (!parsed.isSuccessful) return source
        val unit=parsed.result.orElse(null) ?: return source
        val semantics=ExactJavaSemantics(unit)
        val declared = unit.findAll(TypeDeclaration::class.java).map { it.nameAsString }.toSet() +
            unit.findAll(TypeParameter::class.java).map { it.nameAsString }
        val rootNames = setOf("net", "java")
        if (rootNames.any { it in declared || semantics.hasValueDeclaration(it) } ||
            unit.findAll(InstanceOfExpr::class.java).any { it.pattern.isPresent } ||
            unit.imports.any { it.isStatic || it.isAsterisk || it.name.identifier in rootNames } ||
            shadows(declarations,unit.packageDeclaration.map {it.nameAsString}.orElse(""))) return source

        val starts=buildList {
            add(0)
            source.forEachIndexed { i,c ->
                if(c == '\n' || c == '\r' && source.getOrNull(i+1) != '\n') add(i+1)
            }
        }
        fun offset(p: Position): Int? {
            val begin=starts.getOrNull(p.line-1) ?: return null
            val next=starts.getOrNull(p.line) ?: source.length
            return (begin+p.column-1).takeIf { it in begin until next }
        }

        val inertJavaBases=setOf("java.lang.Object","java.lang.Record","java.lang.Enum",
            "java.util.function.Supplier","java.util.function.Predicate")

        fun provesNoInheritedShadow(site: TypeDeclaration<*>, names: Set<String>): Boolean {
            val queue=ArrayDeque(declarations.supertypes(site) ?: return false)
            val seen=mutableSetOf<String>()
            while(queue.isNotEmpty()) {
                val type=queue.removeFirst()
                if(!seen.add(type)) continue
                val fromProject=declarations.type(type)
                if(fromProject == null) {
                    if(type !in inertJavaBases) return false
                    continue
                }
                if(fromProject.members.any {
                    it is FieldDeclaration && it.variables.any { field -> field.nameAsString in names } ||
                        it is TypeDeclaration<*> && it.nameAsString in names
                }) return false
                // A static import in an ancestor affects its own code, not inherited members.
                queue.addAll(declarations.supertypes(fromProject) ?: return false)
            }
            return true
        }

        fun ownerOf(field: FieldAccessExpr): String? {
            for (owner in listOf(FORGE,BUILTINS)) {
                val simple=owner.substringAfterLast('.')
                if (simple in declared || semantics.hasValueDeclaration(simple)) continue
                val sameNames=unit.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == simple }
                if (field.scope.toString() == simple && sameNames.singleOrNull()?.nameAsString == owner) return owner
                if (field.scope.toString() == owner) return owner
            }
            return null
        }
        val tokenPattern=Regex("""[A-Za-z_$][A-Za-z0-9_$]*(?:(?:[ \t\r\n]*\.[ \t\r\n]*)[A-Za-z_$][A-Za-z0-9_$]*)*[ \t\r\n]*\.[ \t\r\n]*tags[ \t\r\n]*\([ \t\r\n]*\)[ \t\r\n]*\.[ \t\r\n]*createTagKey[ \t\r\n]*\(""")
        val edits=mutableListOf<Edit>()
        for(call in unit.findAll(MethodCallExpr::class.java)) {
            if(call.nameAsString != "createTagKey" || call.arguments.size != 1 || call.typeArguments.isPresent) continue
            val tags=call.scope.orElse(null) as? MethodCallExpr ?: continue
            if(tags.nameAsString != "tags" || tags.arguments.isNotEmpty() || tags.typeArguments.isPresent) continue
            val field=tags.scope.orElse(null) as? FieldAccessExpr ?: continue
            val owner=ownerOf(field) ?: continue
            val targetField=when (owner to field.nameAsString) {
                FORGE to "ITEMS", BUILTINS to "ITEM" -> "ITEM"
                FORGE to "BLOCKS", BUILTINS to "BLOCK" -> "BLOCK"
                else -> continue
            }
            // With an open superclass/interface an inherited field can denote a simple or
            // package-root value even if the local compilation unit does not declare one.
            val ancestors=generateSequence(call.parentNode.orElse(null)) { it.parentNode.orElse(null) }.toList()
            val owned=ancestors.filterIsInstance<TypeDeclaration<*>>().singleOrNull() ?: continue
            if (ancestors.any { it is ObjectCreationExpr && it.anonymousClassBody.isPresent } ||
                !provesNoInheritedShadow(owned,rootNames + owner.substringAfterLast('.'))) continue
            if (!knownPlatformShape(targetField)) continue
            val begin=offset(call.range.orElse(null)?.begin ?: continue) ?: continue
            val last=offset(call.range.orElse(null)?.end ?: continue) ?: continue
            val nameEnd=offset(call.name.range.orElse(null)?.end ?: continue) ?: continue
            val open=source.indexOf('(',nameEnd+1)
            if(open <= nameEnd || open >= last || source.getOrNull(last) != ')' ||
                !tokenPattern.matches(source.substring(begin,open+1))) continue
            // Keep the caller's argument bytes exactly once. Match the Forge explicit null rejection
            // even if a target TagKey implementation would eventually reject null on its own.
            edits += Edit(begin,open+1,"$TAG_KEY.create($REGISTRIES.$targetField, java.util.Objects.requireNonNull(")
            edits += Edit(last,last,")")
        }
        if(edits.isEmpty()) return source
        val ordered=edits.sortedWith(compareBy(Edit::start,Edit::end))
        if(ordered.zipWithNext().any { (a,b) -> a.end>b.start || a.start==b.start }) return source
        var result=source
        ordered.asReversed().forEach { result=result.replaceRange(it.start,it.end,it.text) }
        return if(parser.parse(result).isSuccessful) result else source
    }
}
