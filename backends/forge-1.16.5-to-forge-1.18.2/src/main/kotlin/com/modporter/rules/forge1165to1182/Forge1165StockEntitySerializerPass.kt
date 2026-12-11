package com.modporter.rules.forge1165to1182

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import javax.lang.model.element.ElementKind
import javax.lang.model.element.ExecutableElement
import javax.lang.model.element.Modifier
import javax.lang.model.element.TypeElement
import javax.lang.model.element.VariableElement
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider


/** Preserve exact stock immutable serializer copies and explicit unregistered accessor IDs. */
internal class Forge1165StockEntitySerializerPass(private val marker:Path):Pass {
    override val name="Forge typed stock immutable entity serializer"
    override val order=99
    override val registeredRuleIds=setOf(profile)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val start:Int,val end:Int,val replacement:String)
    private data class Hit(val match:RuleExecution.Match,val owner:String?,val edits:List<Edit>)
    private data class Row(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)
    private data class Result(val rows:Map<Path,Row>,val valid:Boolean)
    private fun inspect(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Result {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diag=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diag,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diag,listOf("-proc:none","--release",if(old)"8" else "17"),
                null,sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            fun stock(name:String):TypeElement {
                val native=requireNotNull(task.elements.getTypeElement(name))
                require(tr.getPath(native)==null) { "Authored source shadows native entity data serializer roles" }
                return native
            }
            val owner=if(old)oldOwner else targetOwner
            val cat=stock(owner)
            val serializer=stock(if(old)"net.minecraft.network.datasync.IDataSerializer" else "net.minecraft.network.syncher.EntityDataSerializer")
            val accessor=stock(if(old)"net.minecraft.network.datasync.DataParameter" else "net.minecraft.network.syncher.EntityDataAccessor")
            val types=mapOf("INT" to stock("java.lang.Integer"),"BOOLEAN" to stock("java.lang.Boolean"),"STRING" to stock("java.lang.String"))
            require(serializer.kind==ElementKind.INTERFACE && serializer.typeParameters.size==1 && accessor.kind==ElementKind.CLASS)
            val mcp=old && cat.enclosedElements.any { it.simpleName.contentEquals("VARINT") && it.kind==ElementKind.FIELD }
            val copy=if(mcp)"copyValue" else "copy"
            val create=if(mcp)"createKey" else "createAccessor"
            val roleNames=if(mcp)mapOf("VARINT" to "INT","BOOLEAN" to "BOOLEAN","STRING" to "STRING") else types.keys.associateWith { it }
            val carrier=serializer.typeParameters.single().asType()
            fun nativeMethod(e:ExecutableElement)=tr.getPath(e)==null && Modifier.PUBLIC in e.modifiers && Modifier.STATIC !in e.modifiers
            fun parameterized(t:javax.lang.model.type.TypeMirror,e:TypeElement,element:javax.lang.model.type.TypeMirror):Boolean =
                (t as? javax.lang.model.type.DeclaredType)?.let { it.asElement()==e && it.typeArguments.size==1 &&
                    task.types.isSameType(it.typeArguments.single(),element) }==true
            val result=linkedMapOf<Path,Row>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri());val pos=tr.sourcePositions
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>();val scanned=mutableListOf<TreePath>()
                val covered=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                data class Role(val name:String,val nodes:List<Tree>,val edits:List<Edit>)
                fun role(p:TreePath):Role? {
                    val node=p.leaf as? MemberSelectTree ?:return null
                    val child=TreePath(p,node.expression)
                    val f0=tr.getElement(p) as? VariableElement ?:return null
                    val name=node.identifier.toString()
                    val target=roleNames[name] ?:return null
                    if(f0.enclosingElement!=cat || tr.getPath(f0)!=null || f0.kind!=ElementKind.FIELD ||
                        !f0.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) ||
                        !parameterized(f0.asType(),serializer,types.getValue(target).asType()) || tr.getElement(child)!=cat)return null
                    val x=span(node) ?:return null
                    if(f.text.substring(x) !in setOf("$owner.$name",owner.substringAfterLast('.')+"."+name))return null
                    return Role(target,listOf(node,node.expression),listOf(Edit(x.first,x.last+1,"$targetOwner.$target")))
                }
                fun boundedId(t:Tree)=((t as? LiteralTree)?.value as? Int)?.takeIf { it in 0..254 }
                fun literal(p:TreePath,role:String):Boolean {
                    val t=p.leaf
                    val value=(t as? LiteralTree)?.value
                    return when(role) {
                        "INT" -> tr.getTypeMirror(p)?.kind==TypeKind.INT &&
                            (value is Int || t is UnaryTree && t.kind in setOf(Tree.Kind.UNARY_MINUS,Tree.Kind.UNARY_PLUS) &&
                                (t.expression as? LiteralTree)?.value is Int)
                        "BOOLEAN" -> value is Boolean && tr.getTypeMirror(p)?.kind==TypeKind.BOOLEAN
                        "STRING" -> value is String && value.length<=256
                        else -> false
                    }
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val q=t.qualifiedIdentifier.toString()
                        if(q.substringAfterLast('.')=="net")blocked=true
                        if(q==owner || q.startsWith(owner+".")) {
                            val r=span(t)
                            if(t.isStatic || q!=owner || r==null ||
                                !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(owner)+"[ \t]*;"))) {
                                blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                            } else if(old) imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitVariable(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val sel=t.methodSelect as? MemberSelectTree
                        if(sel!=null && sel.identifier.toString() in setOf(copy,create)) {
                            val sp=TreePath(p,sel)
                            val m=tr.getElement(sp) as? ExecutableElement
                            val n=sel.identifier.toString()
                            if(m?.enclosingElement==serializer) {
                                val rp=TreePath(sp,sel.expression);val r=role(rp)
                                val whole=span(sel)
                                val arg=t.arguments.singleOrNull()
                                val proof=if(r!=null && arg!=null && t.typeArguments.isEmpty() && nativeMethod(m) &&
                                    m.parameters.size==1 && whole!=null && f.text.substring(whole).endsWith("."+n)) {
                                    if(n==copy && task.types.isSameType(m.parameters[0].asType(),carrier) &&
                                        task.types.isSameType(m.returnType,carrier) &&
                                        task.types.isSameType(tr.getTypeMirror(p),types.getValue(r.name).asType()) &&
                                        literal(TreePath(p,arg),r.name)) "copy:"+r.name
                                    else if(n==create && Modifier.DEFAULT in m.modifiers && m.parameters[0].asType().kind==TypeKind.INT &&
                                        parameterized(m.returnType,accessor,carrier)) {
                                        val id=boundedId(arg)
                                        val next=p.parentPath
                                        val obs=next?.leaf as? MemberSelectTree
                                        val outer=next?.parentPath?.leaf as? MethodInvocationTree
                                        val e=next?.let { tr.getElement(it) } as? ExecutableElement
                                        if(id!=null && obs?.expression===t && outer?.methodSelect===obs && outer.arguments.isEmpty() &&
                                            outer.typeArguments.isEmpty() && e!=null && e.enclosingElement==accessor && nativeMethod(e) &&
                                            e.simpleName.contentEquals("getId") && e.returnType.kind==TypeKind.INT &&
                                            e.parameters.isEmpty()) "accessor-id:"+r.name+":"+id else null
                                    } else null
                                } else null
                                if(proof!=null && r!=null && whole!=null) {
                                    covered.addAll(r.nodes)
                                    val operation=if(n==copy)"copy" else "createAccessor"
                                    val edits=if(old)r.edits+listOfNotNull(Edit(whole.last+1-n.length,whole.last+1,operation).takeIf { n!=operation })else emptyList()
                                    hits.add(Hit(mark(t),proof,edits))
                                } else hits.add(Hit(mark(t),null,emptyList()))
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        scanned.add(currentPath);super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberSelect(t,x)
                    }
                    override fun visitMemberReference(t:MemberReferenceTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberReference(t,x)
                    }
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e==cat || e?.enclosingElement==cat || e==accessor || e==serializer) && p.leaf !in covered) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                result[f.file]=Row(hits,imports,blocked)
            }
            return Result(result,diag.diagnostics.none { it.kind==Diagnostic.Kind.ERROR })
        }
    }

    private fun cohort(root: Path): List<Snapshot> {
        require(root.toRealPath() == root)
        val src = root.resolve("src")
        val java = src.resolve("main/java")
        if (!Files.exists(src, NOFOLLOW_LINKS)) return emptyList()
        require(src.toRealPath() == src)
        var bytes = 0L
        return Files.walk(src).use { p ->
            p.sorted().filter { !it.startsWith(src.resolve("test")) }.map { f ->
                require(!Files.isSymbolicLink(f)) { "Redirected production stock serializer source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production stock serializer source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "stock serializer cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult = try {
        val markerText=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
        val pieces=markerText.removeSuffix("\n").split('\n')
        require(pieces.size==3 && pieces[0]==profile) { "Expected stock serializer profile and two pinned Forge SDKs" }
        val old=Path.of(pieces[1]);val target=Path.of(pieces[2])
        val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,target)
        val root=projectDir.toAbsolutePath().normalize()
        val input=cohort(root)
        if(input.isEmpty()) PassResult(name,emptyList())
        else {
            val ex=RuleExecution()
            val a=inspect(input,old,true,ex)
            val hits=a.rows.values.flatMap { it.hits }
            fun held(reason:String):PassResult {
                hits.forEach { it.match.refuse(reason) }
                return ex.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if(hits.isEmpty()) PassResult(name,emptyList())
            else if(!a.valid || a.rows.values.any { it.blocked } || hits.any { it.owner==null })
                held("Stock serializer needs an immediate immutable literal copy or explicit bounded accessor-id observation; registry allocation and public or custom serializers are not migrated")
            else {
                val output=input.map { f ->
                    val row=a.rows.getValue(f.file)
                    val edits=(if(row.hits.isEmpty())emptyList()else row.imports+row.hits.flatMap { it.edits })
                        .distinct().sortedByDescending { it.start }
                    require(edits.zipWithNext().all { (x,y) -> y.end<=x.start }) { "Overlapping stock serializer edits" }
                    f.copy(text=edits.fold(f.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
                }
                val b=inspect(output,target,false,RuleExecution())
                if(!b.valid || b.rows.values.any { it.blocked } || a.rows.any { (k,row) ->
                        row.hits.map { it.owner }!=b.rows.getValue(k).hits.map { it.owner }
                    }) held("Emitted serializer did not rebind to the same pinned native role or explicit observed id")
                else {
                    val plans=input.zip(output).filter { (x,y) -> x.text!=y.text }
                        .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
                    fun verify() {
                        verifySdk()
                        require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==input) {
                            "stock serializer proof input drift"
                        }
                    }
                    verify()
                    val io=if(write) Forge1165NamespaceWriteback().publish(plans,::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
                    a.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    ex.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                        Change(it.path,1,"Rebind native immutable serializer and preserve explicit accessor identity", it.before,it.after,Confidence.HIGH,profile)
                    },errors=io.errors))
                }
            }
        }
    } catch(e:Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message?:"stock serializer proof failed"))
    }

    companion object {
        const val profile="forge-native-java-stock-entity-serializer-values-v1"
        private const val oldOwner="net.minecraft.network.datasync.DataSerializers"
        private const val targetOwner="net.minecraft.network.syncher.EntityDataSerializers"
    }
}
