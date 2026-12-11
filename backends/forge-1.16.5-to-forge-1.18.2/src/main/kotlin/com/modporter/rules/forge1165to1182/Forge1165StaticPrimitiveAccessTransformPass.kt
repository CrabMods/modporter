package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.sun.source.util.JavacTask
import com.sun.source.util.Trees
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import javax.lang.model.element.ElementKind
import javax.lang.model.element.Modifier
import javax.lang.model.util.ElementFilter
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Rebind public-only compiler access to exact native mutable static primitive fields. No runtime/render validation. */
internal class Forge1165StaticPrimitiveAccessTransformPass(private val marker:Path):Pass {
    override val name="Forge typed static primitive access transformer"
    override val order=99
    override val registeredRuleIds=setOf(profile)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Rule(val line:Int,val owner:String,val sourceField:String,val range:IntRange)
    private data class Physical(val key:Any,val length:Long,val modified:java.nio.file.attribute.FileTime)
    private fun identity(p:Path,limit:Long):Physical {
        require(p.isAbsolute && p.toRealPath()==p && Files.isRegularFile(p,NOFOLLOW_LINKS)) { "Expected physical access-transform input" }
        val a=Files.readAttributes(p,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
        require(a.size() in 1..limit) {"Access-transform input bound exceeded"}
        return Physical(requireNotNull(a.fileKey()),a.size(),a.lastModifiedTime())
    }
    private fun exactInput(p:Path,sha:String,size:Long):()->Unit {
        val stamp=identity(p,size)
        return {
            require(identity(p,size)==stamp) {"Access-transform input identity drift"}
            val d=MessageDigest.getInstance("SHA-256")
            Files.newInputStream(p,READ,NOFOLLOW_LINKS).use { f ->
                val buffer=ByteArray(65_536)
                var total=0L
                while(true) {
                    val count=f.read(buffer)
                    if(count<0)break
                    total+=count
                    require(total<=stamp.length)
                    d.update(buffer,0,count)
                }
                require(total==stamp.length)
            }
            require(HexFormat.of().formatHex(d.digest())==sha && identity(p,size)==stamp) {
                "Access-transform input does not match its independently pinned official producer"
            }
        }.also { it() }
    }
    private fun readMaps(p:Path,owners:Set<String>,target:Boolean):Map<String,Map<String,String>> {
        val content=Forge1165TranslatableConstructorPass.readNativeInput(p,8_000_000)
        val result=linkedMapOf<String,MutableMap<String,String>>()
        var owner:String?=null
        for(line in content.lineSequence()) {
            if(!line.startsWith('\t')) {
                val pieces=line.split(' ')
                val className=pieces[0].replace('/','.')
                owner=className.takeIf { pieces.size==2 && pieces[0]==pieces[1] && className in owners }
                if(owner!=null)require(result.put(owner,linkedMapOf())==null)
                continue
            }
            val map=result[owner]?:continue
            if(line.startsWith("\t\t"))continue
            val words=line.substring(1).split(' ')
            if(words.size==2 && (if(target)targetId else oldId).matches(words[0])) {
                require(javaName.matches(words[1]) && map.put(words[0],words[1])==null)
            }
        }
        return result
    }
    private fun fieldTypes(sdk:Path,requests:Map<String,Set<String>>,old:Boolean):Map<Pair<String,String>,String> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val source=object:SimpleJavaFileObject(URI.create("string:///TypedAccessTransformProbe.java"),JavaFileObject.Kind.SOURCE) {
                override fun getCharContent(ignoreEncodingErrors:Boolean)="final class TypedAccessTransformProbe {}"
            }
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,listOf(source)) as JavacTask
            task.parse().toList()
            task.analyze()
            if(diagnostics.diagnostics.any { it.kind==Diagnostic.Kind.ERROR })return emptyMap()
            val trees=Trees.instance(task)
            val result=linkedMapOf<Pair<String,String>,String>()
            for((owner,names) in requests) {
                val cls=task.elements.getTypeElement(owner)?:continue
                if(cls.kind!=ElementKind.CLASS || trees.getPath(cls)!=null || task.elements.getBinaryName(cls).toString()!=owner)continue
                for(f in ElementFilter.fieldsIn(cls.enclosedElements)) {
                    val n=f.simpleName.toString()
                    if(n in names && f.kind==ElementKind.FIELD && f.enclosingElement==cls && trees.getPath(f)==null &&
                        f.modifiers==setOf(Modifier.PRIVATE,Modifier.STATIC) && f.asType().kind.isPrimitive) {
                        require(result.put(owner to n,f.asType().kind.name)==null)
                    }
                }
            }
            return result
        }
    }
    private fun parse(text:String):Pair<List<Rule>,Int?> {
        val values=mutableListOf<Rule>()
        var off=0
        var lineNo=0
        for(raw in text.splitToSequence('\n')) {
            val line=raw.removeSuffix("\r")
            lineNo++
            if(line.trim(' ','\t').let { it.isNotEmpty() && !it.startsWith('#') }) {
                val match=directive.matchEntire(line)?:return values to lineNo
                val member=requireNotNull(match.groups[2])
                values.add(Rule(lineNo,match.groupValues[1],member.value,member.range.first+off..member.range.last+off))
                if(values.size>128)return values to lineNo
            }
            off+=raw.length+1
        }
        if(values.distinctBy { it.owner to it.sourceField }.size!=values.size)return values to values.last().line
        return values to null
    }
    private fun run(rootDir:Path,write:Boolean):PassResult {
        return try {
            val root=rootDir.toAbsolutePath().normalize()
            require(root.toRealPath()==root)
            val path=root.resolve("src/main/resources/META-INF/accesstransformer.cfg")
            if(!Files.exists(path,NOFOLLOW_LINKS))return PassResult(name,emptyList())
            val before=Forge1165TranslatableConstructorPass.readNativeInput(path,131_072)
            val markerBefore=Forge1165TranslatableConstructorPass.readNativeInput(marker,16_384)
            val lines=markerBefore.removeSuffix("\n").split('\n')
            require(lines.size==5 && lines[0]==profile){"Expected profile, SDK pair and directional official field-map pair"}
            val (old,new,oldMap,newMap)=lines.drop(1).map(Path::of)
            val sdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val oldRole=exactInput(old,officialOldSha,20_000_000)
            val sourceMap=exactInput(oldMap,oldMapSha,8_000_000)
            val targetMap=exactInput(newMap,newMapSha,8_000_000)
            val (rules,unsupported)=parse(before)
            val execution=RuleExecution()
            val matches=rules.map { execution.match(profile,path,it.line) }.toMutableList()
            fun hold(reason:String):PassResult {
                matches.forEach { it.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if(unsupported!=null) {
                if(rules.none { it.line==unsupported })matches.add(execution.match(profile,path,unsupported))
                return hold("Access-transform file is not an atomic public-only field cohort; modifiers, methods and mixed directives are held")
            }
            if(rules.isEmpty())return PassResult(name,emptyList())
            val owners=rules.map { it.owner }.toSet()
            val a=readMaps(oldMap,owners,false)
            val b=readMaps(newMap,owners,true)
            val rebound=rules.map { rule ->
                val logical=a[rule.owner]?.get(rule.sourceField)
                    ?:return hold("Source static primitive access field is not in the pinned official owner map")
                val next=b[rule.owner]?.entries?.filter { it.value==logical }?.singleOrNull()?.key
                    ?:return hold("Target static primitive access field has no unique same-owner native binding")
                Triple(rule,logical,next)
            }
            val requests=rebound.groupBy { it.first.owner }.mapValues { x -> x.value.map { it.second }.toSet() }
            val oldFields=fieldTypes(old,requests,true)
            val newFields=fieldTypes(new,requests,false)
            if(rebound.any { (rule,logical,_) -> (rule.owner to logical).let { oldFields[it]==null || oldFields[it]!=newFields[it] } })
                return hold("Access-transform field must retain exact private, nonfinal, static primitive shape on both authentic endpoints")
            val next=rebound.asReversed().fold(before) { t,(r,_,id) -> t.replaceRange(r.range,id) }
            fun verify() {
                sdk();oldRole();sourceMap();targetMap()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16_384)==markerBefore &&
                    Forge1165TranslatableConstructorPass.readNativeInput(path,131_072)==before) {
                    "Access-transform proof input drift"
                }
            }
            verify()
            val plans=listOf(Forge1165NamespaceWriteback.Plan(path,before,next))
            val io=if(write)Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(setOf(path),emptyList())
            if(path in io.written)matches.forEach { it.accept() }
            val changes=if(path !in io.written)emptyList() else listOf(
                Change(path,1,"Rebind compiler access to the same native static primitive fields; runtime validation is separate",before,next,Confidence.HIGH,profile))
            execution.recordIn(PassResult(name,changes,errors=io.errors))
        } catch(e:Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Static primitive access-transform proof failed"))
        }
    }
    companion object {
        const val profile="forge-native-static-primitive-at-v1"
        private const val officialOldSha="f5a7d9495860c44d6c33e54d3251b91f861994ec999f14fe4b4298e49c2fe88c"
        private const val oldMapSha="7472d6c7ba160131e1d35107bc96af2b8ff90a30f73be0f18956896616fdf270"
        private const val newMapSha="17161b701085fa6cae3947c9aab68f00ce5aa6bedd184f7fdc8b95f991cb18fb"
        private val oldId=Regex("field_[A-Za-z0-9_]+")
        private val targetId=Regex("f_[0-9]+_")
        private val javaName=Regex("[A-Za-z_][A-Za-z0-9_]*")
        private val directive=Regex("""[ \t]*public[ \t]+([a-zA-Z_][a-zA-Z0-9_]*(?:\.[a-zA-Z_][a-zA-Z0-9_]*)+)[ \t]+(field_[A-Za-z0-9_]+)[ \t]*(?:#.*)?""")
    }
}
