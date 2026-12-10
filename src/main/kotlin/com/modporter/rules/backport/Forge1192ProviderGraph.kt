package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration

/** Derives the complete visible project ancestry of a proved missing native/third-party provider. */
internal object Forge1192ProviderGraph {
    data class Owner(val fqn:String,val base:String?,val declarations:Set<Pair<String,Int>>)
    data class Snapshot(val roots:Set<String>,val descendants:Set<String>,val shadowed:Set<String>,val resolved:Map<String,Owner>)
    fun identify(sources:Map<String,String>,knownExternalTypes:Set<String>,providerOwner:String,
                 nativeSignatures:Map<String,Int>,verifiedWildcardNamespaces:Set<String>):Snapshot? {
        if(providerOwner !in knownExternalTypes || providerOwner in sources || sources.isEmpty())return null
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val units=linkedMapOf<String,Pair<CompilationUnit,ClassOrInterfaceDeclaration>>()
        for((k,v) in sources.toSortedMap()){
            val parsed=parser.parse(v).takeIf{it.isSuccessful}?.result?.orElse(null)?:return null
            val pkg=parsed.packageDeclaration.orElse(null)?.nameAsString?:return null
            val top=parsed.types.filterIsInstance<ClassOrInterfaceDeclaration>().filter{pkg+"."+it.nameAsString==k}.singleOrNull()
                ?: continue
            units[k]=parsed to top
        }
        val known=units.keys+knownExternalTypes
        val resolved=linkedMapOf<String,Owner>()
        for((key,unit) in units){
            val (cu,cls)=unit
            if(cls.extendedTypes.size>1)return null
            val ext=cls.extendedTypes.singleOrNull()
            val base=if(ext==null)null else {
                val written=ext.nameWithScope
                val direct=cu.imports.filter{!it.isStatic && !it.isAsterisk && it.name.identifier==written}.map{it.nameAsString}
                val wild=cu.imports.filter{!it.isStatic && it.isAsterisk}.map{it.nameAsString}.toSet()
                val pkg=key.substringBeforeLast('.')
                val candidates=when{
                    '.' in written -> listOf(written).filter{it in known}
                    direct.isNotEmpty() -> direct.filter{it in known}
                    else -> setOf("$pkg.$written","java.lang.$written").plus(wild.map{"$it.$written"}).filter{it in known}
                }.distinct()
                if(candidates.size>1)return null
                if(candidates.size==1 && direct.isEmpty() && '.' !in written && candidates.single().substringBeforeLast('.') in wild &&
                    !verifiedWildcardNamespaces.containsAll(wild))return null
                candidates.singleOrNull()
            }
            resolved[key]=Owner(key,base,cls.methods.map{it.nameAsString to it.parameters.size}.toSet())
        }
        val direct=resolved.values.filter{it.base==providerOwner}.map{it.fqn}.toSet()
        if(direct.isEmpty())return null
        val descendants=linkedSetOf<String>()
        val shadow=linkedSetOf<String>()
        for((name,o) in resolved){
            val path=linkedSetOf<String>()
            var p:Owner?=o;var reaches=false;var blocked=false
            while(p!=null){
                if(!path.add(p.fqn))return null
                if(p.declarations.any{(mn,argc)->nativeSignatures[mn]==argc})blocked=true
                if(p.base==providerOwner){reaches=true;break}
                p=p.base?.let(resolved::get)
            }
            if(reaches){descendants+=name;if(blocked)shadow+=name}
        }
        return Snapshot(direct,descendants,shadow,resolved)
    }

    data class Relocated(val owner:String,val source:String)
    fun relocate(template:String,templateOwner:String,graph:Snapshot,projectOwners:Set<String>):Relocated? {
        if(graph.roots.isEmpty()||!projectOwners.containsAll(graph.roots)||templateOwner in projectOwners)return null
        val asciiFqn=Regex("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
        if(!templateOwner.matches(asciiFqn)||graph.roots.any{!it.matches(asciiFqn)})return null
        val pj=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val unit=pj.parse(template).takeIf{it.isSuccessful}?.result?.orElse(null)?:return null
        val namespace=unit.packageDeclaration.orElse(null)?:return null
        val cls=unit.types.singleOrNull() as? ClassOrInterfaceDeclaration?:return null
        if(namespace.nameAsString+"."+cls.nameAsString!=templateOwner || !cls.isPublic)return null
        // The checked template is not a globally shared package in the compiled consumer.
        if(template.contains(templateOwner)||unit.imports.any{it.nameAsString.startsWith(namespace.nameAsString+".")})return null
        val anchor=graph.roots.minOrNull()!!.substringBeforeLast('.')
        val key=graph.roots.sorted().joinToString("\n")+"\n"+templateOwner
        val tail=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(key.toByteArray())).take(24)
        val pkg=anchor+".modportergen_"+tail
        val newOwner=pkg+"."+cls.nameAsString
        if(projectOwners.any{it==newOwner||it.substringBeforeLast('.')==pkg})return null
        val span=namespace.name.range.orElse(null)?:return null
        val lines=listOf(0)+template.indices.filter{template[it]=='\n'}.map{it+1}
        val a=lines[span.begin.line-1]+span.begin.column-1
        val b=lines[span.end.line-1]+span.end.column
        val result=template.replaceRange(a,b,pkg)
        val checked=pj.parse(result).takeIf{it.isSuccessful}?.result?.orElse(null)?:return null
        if(checked.packageDeclaration.orElse(null)?.nameAsString!=pkg)return null
        return Relocated(newOwner,result)
    }
}
