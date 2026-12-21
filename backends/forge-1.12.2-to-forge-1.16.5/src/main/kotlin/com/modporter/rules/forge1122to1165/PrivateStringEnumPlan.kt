package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.EnumDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.Range
import java.nio.file.Path

/** A closed filename-local token transaction. Native enum property/registry adaptations remain separate. */
internal object PrivateStringEnumPlan {
    const val OWNER="net.minecraft.util.IStringSerializable"
    const val OLD="getName"
    const val TARGET="getString"
    const val OLD_PROPERTY="net.minecraft.block.properties.PropertyEnum"
    const val TARGET_PROPERTY="net.minecraft.state.EnumProperty"

    fun mayTouch(raw:String):Boolean =
        "IStringSerializable" in raw && OLD in raw && Regex("\\bprivate\\s+(?:static\\s+)?enum\\b").containsMatchIn(raw)

    internal data class Edit(val offset:Int,val before:String,val after:String)
    internal data class Output(val text:String,val enums:Set<String>,val edits:List<Edit>)

    fun inspect(raw:String,filename:String,sourceAbi:Path,targetAbi:Path,verifiedGuava:Path?=null):Output? {
        if(Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw)) return null
        val p=JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        val parsed=p.parse(raw)
        if(!parsed.isSuccessful || parsed.result.isEmpty) return null
        val unit=parsed.result.orElseThrow()
        val nativeImport=unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString==OWNER }
        val declarations=unit.findAll(EnumDeclaration::class.java).filter {e->
            e.isPrivate && e.parentNode.orElse(null) is TypeDeclaration<*> && e.implementedTypes.size==1 &&
                e.implementedTypes.single().nameWithScope.let {it==OWNER || it=="IStringSerializable" && nativeImport}
        }
        if(declarations.isEmpty()) return null
        fun fqn(unit:CompilationUnit,own:EnumDeclaration):String {
            val parents=generateSequence(own as com.github.javaparser.ast.Node) {it.parentNode.orElse(null)}
                .filterIsInstance<TypeDeclaration<*>>().map {it.nameAsString}.toList().asReversed()
            val ns=unit.packageDeclaration.map {it.nameAsString}.orElse("")
            return (listOf(ns).filter(String::isNotEmpty)+parents).joinToString(".")
        }
        val ids=declarations.map {fqn(unit,it)}.toSet()
        require(ids.size==declarations.size)
        val propertyImport=unit.imports.singleOrNull {!it.isStatic && !it.isAsterisk && it.nameAsString==OLD_PROPERTY}
        fun prove(abi:Path,text:String,target:Boolean):List<PrivateStringEnumJavac.EnumShape> {
            val method=if(target)TARGET else OLD
            if(propertyImport==null) return PrivateStringEnumJavac.inspect(abi,filename,text,method,ids)
            val guava=requireNotNull(verifiedGuava) {"private native property compiler ABI not supplied"}
            return PrivateStringEnumJavac.inspectWithPrivateProperties(abi,filename,text,method,ids,
                if(target)TARGET_PROPERTY else OLD_PROPERTY,"create",listOf(guava))
        }
        val before=prove(sourceAbi,raw,false)
        val lines=mutableListOf(0)
        var cursor=0
        while(cursor<raw.length) {
            when(raw[cursor++]) {
                '\r' -> {if(raw.getOrNull(cursor)=='\n')cursor++;lines+=cursor}
                '\n' -> lines+=cursor
            }
        }
        fun at(span:Range):Int {
            require(span.begin.line==span.end.line)
            return lines[span.begin.line-1]+span.begin.column-1
        }
        val declarationsAt=declarations.map { e ->
            require(e.getMethodsByName(TARGET).isEmpty()) {"authored enum defines target getter already"}
            val v=e.getMethodsByName(OLD).single()
            require(v.isPublic && v.parameters.isEmpty())
            at(v.name.range.orElseThrow())
        }
        fun rawOriginal(offset:Int,name:String):Boolean = raw.regionMatches(offset,name,0,name.length) &&
            raw.getOrNull(offset-1)?.let {Character.isJavaIdentifierPart(it)}!=true &&
            raw.getOrNull(offset+name.length)?.let {Character.isJavaIdentifierPart(it)}!=true
        val edits=(declarationsAt+before.flatMap {it.concreteReads()}).map {at->Edit(at,OLD,TARGET)}.toMutableList()
        if(propertyImport!=null) {
            val fields=before.flatMap {it.registrations()}.map {it.field()}
            require(fields.isNotEmpty() && fields.toSet().size==fields.size)
            require(unit.imports.none {it.nameAsString==TARGET_PROPERTY})
            val tokens=mutableListOf<SimpleName>()
            val fieldTokens=mutableListOf<SimpleName>()
            fields.forEach { key ->
                val winner=unit.findAll(FieldDeclaration::class.java).flatMap {it.variables}
                    .single {it.nameAsString==key}
                fieldTokens+=winner.name
                val type=winner.type.asClassOrInterfaceType()
                require(type.nameWithScope=="PropertyEnum" && type.typeArguments.orElseThrow().size==1)
                tokens+=type.name
                val factory=winner.initializer.orElseThrow() as MethodCallExpr
                val scope=factory.scope.orElseThrow() as NameExpr
                require(scope.nameAsString=="PropertyEnum" && factory.nameAsString=="create")
                tokens+=scope.name
            }
            val all=unit.findAll(SimpleName::class.java)
            require(all.filter {it.identifier in fields}.all {n->fieldTokens.any {n===it}}) {
                "private EnumProperty has an unproved external/local consumer"
            }
            require(all.none {it.identifier=="EnumProperty"} && all.filter {it.identifier=="PropertyEnum"}
                .all {candidate->tokens.any {candidate===it}}) {"mixed EnumProperty roles"}
            edits+=Edit(at(propertyImport.name.range.orElseThrow()),OLD_PROPERTY,TARGET_PROPERTY)
            tokens.forEach {edits+=Edit(at(it.range.orElseThrow()),"PropertyEnum","EnumProperty")}
        }
        edits.sortBy {it.offset}
        require(edits.zipWithNext().all {(x,y)->x.offset+x.before.length<=y.offset})
        require(edits.all {rawOriginal(it.offset,it.before)})
        val updated=StringBuilder(raw).also {str->
            edits.asReversed().forEach {e->str.replace(e.offset,e.offset+e.before.length,e.after)}
        }.toString()
        val after=prove(targetAbi,updated,true)
        val oldShapes=before.associateBy {it.symbol()}
        val targetShapes=after.associateBy {it.symbol()}
        require(oldShapes.keys==targetShapes.keys)
        val oldReadOffsets=before.flatMap {it.concreteReads()}.sorted()
        val targetReadOffsets=after.flatMap {it.concreteReads()}.sorted()
        require(targetReadOffsets==oldReadOffsets.map {old->old+edits.filter {it.offset<old}.sumOf {it.after.length-it.before.length}}) {
            "target enum read attribution changed outside intended offsets"
        }
        require(oldShapes.all {(key,o)->val n=targetShapes.getValue(key)
            o.constants()==n.constants() && o.unchangedBody()==n.unchangedBody() && o.registrations()==n.registrations() &&
            o.concreteReads().size==n.concreteReads().size}) {
            "native enum values/body changed"
        }
        return Output(updated,ids,edits)
    }
}
