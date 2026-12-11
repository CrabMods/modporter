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


/** Rebind factory-owned primitive integer property observations; never widen registry-facing state types. */
internal class Forge1165OwnedIntegerPropertyPass(private val marker:Path):Pass {
    override val name="Forge typed native owned IntegerProperty"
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
            fun stock(name:String):TypeElement=requireNotNull(task.elements.getTypeElement(name)).also { require(tr.getPath(it)==null) }
            val owner=if(old)oldOwner else targetOwner
            val native=stock(owner);val collection=stock("java.util.Collection");val optional=stock("java.util.Optional")
            val integer=stock("java.lang.Integer");val string=stock("java.lang.String");val obj=stock("java.lang.Object")
            val mcp=old && native.enclosedElements.any { it.simpleName.contentEquals("getAllowedValues") }
            val values=if(mcp)"getAllowedValues" else "getPossibleValues"
            val parse=if(mcp)"parseValue" else "getValue"
            fun integerGeneric(t:javax.lang.model.type.TypeMirror,d:TypeElement):Boolean {
                val dt=t as? javax.lang.model.type.DeclaredType ?:return false
                return dt.asElement()==d && dt.typeArguments.singleOrNull()?.let{ task.types.isSameType(it,integer.asType()) }==true
            }
            val result=linkedMapOf<Path,Row>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri());val pos=tr.sourcePositions
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun unwrap(p:TreePath):TreePath {
                    var q=p
                    while(q.leaf is ParenthesizedTree)q=TreePath(q,(q.leaf as ParenthesizedTree).expression)
                    return q
                }
                fun method(p:TreePath)=generateSequence(p){it.parentPath}.map{it.leaf}
                    .firstOrNull { it is MethodTree || it is LambdaExpressionTree || it is ClassTree } as? MethodTree
                data class Call(val path:TreePath,val node:MethodInvocationTree,val select:MemberSelectTree,val scope:TreePath,val m:ExecutableElement)
                fun call(raw:TreePath,declaring:TypeElement,static:Boolean=false):Call? {
                    val p=unwrap(raw)
                    val t=p.leaf as? MethodInvocationTree ?:return null
                    val s=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,s)
                    val m=tr.getElement(sp) as? ExecutableElement ?:return null
                    if(m.enclosingElement!=declaring || tr.getPath(m)!=null || Modifier.PUBLIC !in m.modifiers ||
                        (Modifier.STATIC in m.modifiers)!=static || m.isVarArgs || m.typeParameters.isNotEmpty() ||
                        t.typeArguments.isNotEmpty() || m.parameters.size!=t.arguments.size)return null
                    return Call(p,t,s,TreePath(sp,s.expression),m)
                }
                data class Known(val nodes:List<Tree>,val local:VariableElement?,val edits:List<Edit>,val shape:String)
                fun typeEdit(t:Tree):Edit? {
                    val r=span(t) ?:return null
                    if(f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return null
                    return Edit(r.first,r.last+1,targetOwner)
                }
                fun factory(p:TreePath):Known? {
                    val c=call(p,native,true) ?:return null
                    val m=c.m
                    if(!m.simpleName.contentEquals("create") || tr.getElement(c.scope)!=native ||
                        !task.types.isSameType(m.returnType,native.asType()) || m.parameters.size!=3 ||
                        !task.types.isSameType(m.parameters[0].asType(),string.asType()) ||
                        m.parameters.drop(1).map{it.asType().kind}!=listOf(TypeKind.INT,TypeKind.INT))return null
                    val ns=c.node.arguments.map { (it as? LiteralTree)?.value }
                    val label=ns[0] as? String ?:return null
                    val low=ns[1] as? Int ?:return null
                    val high=ns[2] as? Int ?:return null
                    if(!label.matches(Regex("[a-z0-9_]{1,64}")) || low !in 0..4095 || high !in (low+1)..4096 ||
                        high-low>256)return null
                    val e=typeEdit(c.scope.leaf) ?:return null
                    return Known(listOf(c.scope.leaf,c.select),null,if(old)listOf(e)else emptyList(),"range:$low:$high")
                }
                fun property(raw:TreePath):Known? {
                    val p=unwrap(raw)
                    factory(p)?.let { return it }
                    val id=p.leaf as? IdentifierTree ?:return null
                    val v=tr.getElement(p) as? VariableElement ?:return null
                    val d=tr.getPath(v) ?:return null
                    val decl=d.leaf as? VariableTree ?:return null
                    if(v.kind!=ElementKind.LOCAL_VARIABLE || method(p)==null || method(p)!==method(d) ||
                        !task.types.isSameType(v.asType(),native.asType()))return null
                    val e=typeEdit(decl.type) ?:return null
                    val known=factory(TreePath(d,decl.initializer ?:return null)) ?:return null
                    return Known(known.nodes+listOf(decl.type,id),v,known.edits+if(old)listOf(e)else emptyList(),known.shape)
                }
                fun observed(p:TreePath):Known? {
                    val collectionCall=call(p,collection)
                    val optionalCall=call(p,optional)
                    val c=collectionCall ?: optionalCall ?:return null
                    val n=c.m.simpleName.toString()
                    val inner=call(c.scope,native) ?:return null
                    val root=property(inner.scope) ?:return null
                    val shape:String; val newer:String; val older:String
                    if(collectionCall!=null) {
                        if(!inner.m.simpleName.contentEquals(values) || inner.m.parameters.isNotEmpty() ||
                            !integerGeneric(inner.m.returnType,collection))return null
                        if(n=="size" && c.m.parameters.isEmpty() && c.m.returnType.kind==TypeKind.INT)shape="size"
                        else if(n=="contains" && c.m.parameters.singleOrNull()?.let { task.types.isSameType(it.asType(),obj.asType()) }==true &&
                            c.m.returnType.kind==TypeKind.BOOLEAN &&
                            tr.getTypeMirror(TreePath(c.path,c.node.arguments.single()))?.kind==TypeKind.INT)shape="contains"
                        else return null
                        older=values;newer="getPossibleValues"
                    } else {
                        if(!inner.m.simpleName.contentEquals(parse) || inner.m.parameters.singleOrNull()?.let {
                                task.types.isSameType(it.asType(),string.asType()) }!=true ||
                            !integerGeneric(inner.m.returnType,optional) ||
                            ((inner.node.arguments.single() as? LiteralTree)?.value as? String)?.length?.let { it<=64 }!=true)
                            return null
                        if(n=="isPresent" && c.m.parameters.isEmpty() && c.m.returnType.kind==TypeKind.BOOLEAN)shape="present"
                        else if(n=="orElse" && c.m.parameters.singleOrNull()?.asType()?.kind==TypeKind.TYPEVAR &&
                            c.m.returnType.kind==TypeKind.TYPEVAR && task.types.isSameType(tr.getTypeMirror(c.path),integer.asType()) &&
                            tr.getTypeMirror(TreePath(c.path,c.node.arguments.single()))?.kind==TypeKind.INT)shape="orElse"
                        else return null
                        older=parse;newer="getValue"
                    }
                    val r=span(inner.select) ?:return null
                    if(!f.text.substring(r).endsWith("."+older))return null
                    val e=if(old && older!=newer)listOf(Edit(r.last+1-older.length,r.last+1,newer))else emptyList()
                    return root.copy(nodes=root.nodes+inner.select,edits=root.edits+e,shape=root.shape+":"+shape)
                }
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>();val scanned=mutableListOf<TreePath>()
                val locals=linkedSetOf<VariableElement>()
                val covered=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val q=t.qualifiedIdentifier.toString()
                        if(q.substringAfterLast('.')=="net")blocked=true
                        if(old && (q==owner || q.startsWith(owner+"."))) {
                            val r=span(t)
                            if(t.isStatic || q!=owner || r==null ||
                                !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(owner)+"[ \t]*;"))) {
                                blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                            } else imports.add(Edit(r.first,r.last+1,""))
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
                        val obs=observed(currentPath)
                        if(obs!=null) {
                            obs.local?.let(locals::add);covered.addAll(obs.nodes)
                            hits.add(Hit(mark(t),obs.shape,obs.edits))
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
                    if((e==native || e is VariableElement && e in locals) && p.leaf !in covered) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production owned IntegerProperty source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production owned IntegerProperty source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "owned IntegerProperty cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult = try {
        val markerText=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
        val pieces=markerText.removeSuffix("\n").split('\n')
        require(pieces.size==3 && pieces[0]==profile) { "Expected owned IntegerProperty profile and two pinned Forge SDKs" }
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
                held("Integer property observations require a bounded literal factory range, exact stock binding and nonescaping scalar membership or parse results")
            else {
                val output=input.map { f ->
                    val row=a.rows.getValue(f.file)
                    val edits=(if(row.hits.isEmpty())emptyList()else row.imports+row.hits.flatMap { it.edits })
                        .distinct().sortedByDescending { it.start }
                    require(edits.zipWithNext().all { (x,y) -> y.end<=x.start }) { "Overlapping owned IntegerProperty edits" }
                    f.copy(text=edits.fold(f.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
                }
                val b=inspect(output,target,false,RuleExecution())
                if(!b.valid || b.rows.values.any { it.blocked } || a.rows.any { (k,row) ->
                        row.hits.map { it.owner }!=b.rows.getValue(k).hits.map { it.owner }
                    }) held("Emitted owned IntegerProperty did not rebind to the same typed integer property observation")
                else {
                    val plans=input.zip(output).filter { (x,y) -> x.text!=y.text }
                        .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
                    fun verify() {
                        verifySdk()
                        require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==input) {
                            "owned IntegerProperty proof input drift"
                        }
                    }
                    verify()
                    val io=if(write) Forge1165NamespaceWriteback().publish(plans,::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
                    a.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    ex.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                        Change(it.path,1,"Rebind native integer property bounds or parsing without changing values or evaluation", it.before,it.after,Confidence.HIGH,profile)
                    },errors=io.errors))
                }
            }
        }
    } catch(e:Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message?:"owned IntegerProperty proof failed"))
    }

    companion object {
        const val profile="forge-native-java-owned-integer-property-v1"
        private const val oldOwner="net.minecraft.state.IntegerProperty"
        private const val targetOwner="net.minecraft.world.level.block.state.properties.IntegerProperty"
    }
}
