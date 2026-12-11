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
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.HexFormat
import java.util.jar.JarFile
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

/** Preserve exact owned VarInt/UUID wire order and native ByteBuf release, not a shared packet ABI. */
internal class Forge1165OwnedPacketPass(private val marker:Path, private val position:Boolean=false, private val resource:Boolean=false, private val shorts:Boolean=false, private val floats:Boolean=false):Pass {
    init { require(listOf(position,resource,shorts).count { it }<=1) }
    override val name=if(floats)"Forge typed owned big-endian float packet buffer" else if(shorts)"Forge typed owned big-endian short packet buffer" else if(resource)"Forge typed owned ResourceLocation packet buffer" else if(position)"Forge typed owned VarInt/BlockPos/UUID packet buffer" else "Forge typed owned VarInt/UUID packet buffer"
    private val active=if(floats) floatProfile else if(shorts) shortProfile else if(resource) resourceProfile else if(position) positionProfile else profile
    override val order=99
    override val registeredRuleIds=setOf(active)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val start:Int,val end:Int,val replacement:String)
    private data class Hit(val outcome:RuleExecution.Match,val constant:String?,val edits:List<Edit>)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)



    private fun check(sources:List<Snapshot>,sdk:Path,netty:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk,netty))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val raw=requireNotNull(task.elements.getTypeElement("io.netty.buffer.ByteBuf"))
            val allocator=requireNotNull(task.elements.getTypeElement("io.netty.buffer.Unpooled"))
            val uuid=requireNotNull(task.elements.getTypeElement("java.util.UUID"))
            val posName=if(old)"net.minecraft.util.math.BlockPos" else "net.minecraft.core.BlockPos"
            val vecName=if(old)"net.minecraft.util.math.vector.Vector3i" else "net.minecraft.core.Vec3i"
            val nativePos=if(position)requireNotNull(task.elements.getTypeElement(posName)) else null
            val vec=if(position)requireNotNull(task.elements.getTypeElement(vecName)) else null
            val idName=if(old)"net.minecraft.util.ResourceLocation" else "net.minecraft.resources.ResourceLocation"
            val nativeId=if(resource)requireNotNull(task.elements.getTypeElement(idName)) else null
            val string=requireNotNull(task.elements.getTypeElement("java.lang.String"))
            require((listOf(native,raw,allocator,uuid,string)+listOfNotNull(nativePos,vec,nativeId)).all { tr.getPath(it)==null })
            val legacy=old && native.enclosedElements.any{it.simpleName.contentEquals("writeUniqueId")}
            val uuidWrite=if(legacy)"writeUniqueId" else "writeUUID"
            val uuidRead=if(legacy)"readUniqueId" else "readUUID"
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(active,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                data class Origin(val variable:VariableElement,val writes:MutableList<String>,val reads:MutableList<String>,
                    val edit:MutableList<Edit>,val mark:RuleExecution.Match,val body:BlockTree,val onExit:BlockTree) {
                    var release=false
                    var escaped=false
                    val seen=mutableListOf<String>()
                }
                val origins=linkedMapOf<VariableElement,Origin>()
                val decoded=linkedMapOf<VariableElement,Origin>()
                fun allowPosType(t:Tree,o:Origin):Boolean {
                    val r=span(t) ?:return false
                    if(f.text.substring(r) !in setOf(posName,"BlockPos"))return false
                    if(old)o.edit.add(Edit(r.first,r.last+1,"net.minecraft.core.BlockPos"))
                    allowed.add(t)
                    return true
                }
                fun allowIdType(t:Tree,o:Origin):Boolean {
                    val r=span(t) ?:return false
                    if(f.text.substring(r) !in setOf(idName,"ResourceLocation"))return false
                    if(old)o.edit.add(Edit(r.first,r.last+1,"net.minecraft.resources.ResourceLocation"))
                    allowed.add(t)
                    return true
                }
                fun same(m:javax.lang.model.type.TypeMirror,e:TypeElement)=task.types.isSameType(m,e.asType())
                fun exactMethod(p:TreePath,owner:TypeElement):ExecutableElement? {
                    val m=tr.getElement(p) as? ExecutableElement?:return null
                    return m.takeIf{it.enclosingElement==owner && Modifier.PUBLIC in it.modifiers && !it.isVarArgs &&
                        it.typeParameters.isEmpty() && tr.getPath(it)==null}
                }
                fun unwrap(p:TreePath):TreePath {
                    var r=p
                    while(r.leaf is ParenthesizedTree)r=TreePath(r,(r.leaf as ParenthesizedTree).expression)
                    return r
                }
                fun freshUuid(p0:TreePath):Boolean {
                    val p=unwrap(p0)
                    val c=p.leaf as? NewClassTree?:return false
                    val m=exactMethod(p,uuid)?:return false
                    return m.kind==ElementKind.CONSTRUCTOR && m.parameters.map{it.asType().kind}==List(2){TypeKind.LONG} &&
                        c.classBody==null && c.enclosingExpression==null && c.typeArguments.isEmpty() &&
                        c.arguments.size==2 && c.arguments.all { tr.getTypeMirror(TreePath(p,it))?.kind in ints+TypeKind.LONG }
                }
                fun uuidIn(p0:TreePath):Boolean {
                    val p=unwrap(p0)
                    if(freshUuid(p))return true
                    val e=tr.getElement(p) as? VariableElement?:return false
                    if(p.leaf !is IdentifierTree || e.kind!=ElementKind.LOCAL_VARIABLE || Modifier.FINAL !in e.modifiers ||
                        !same(e.asType(),uuid))return false
                    val def=tr.getPath(e)?:return false
                    val t=def.leaf as? VariableTree?:return false
                    val init=t.initializer?:return false
                    return freshUuid(TreePath(def,init))
                }
                fun freshPos(p0:TreePath,o:Origin):Boolean {
                    val cls=nativePos ?:return false
                    val p=unwrap(p0)
                    val c=p.leaf as? NewClassTree ?:return false
                    val m=exactMethod(p,cls) ?:return false
                    return m.kind==ElementKind.CONSTRUCTOR && m.parameters.map { it.asType().kind }==List(3){TypeKind.INT} &&
                        c.classBody==null && c.enclosingExpression==null && c.typeArguments.isEmpty() &&
                        c.arguments.size==3 && c.arguments.all { tr.getTypeMirror(TreePath(p,it))?.kind==TypeKind.INT } &&
                        allowPosType(c.identifier,o)
                }
                fun freshId(p0:TreePath,o:Origin):Boolean {
                    val cls=nativeId ?:return false
                    val p=unwrap(p0)
                    val c=p.leaf as? NewClassTree ?:return false
                    val m=exactMethod(p,cls) ?:return false
                    val value=(c.arguments.singleOrNull() as? LiteralTree)?.value as? String ?:return false
                    return m.kind==ElementKind.CONSTRUCTOR && m.parameters.size==1 &&
                        same(m.parameters.single().asType(),string) && c.enclosingExpression==null &&
                        c.classBody==null && c.typeArguments.isEmpty() && value.length<=512 &&
                        resourceLiteral.matches(value) && allowIdType(c.identifier,o)
                }
                fun allocation(p:TreePath):Boolean {
                    val c=p.leaf as? MethodInvocationTree?:return false
                    val s=c.methodSelect as? MemberSelectTree?:return false
                    val m=exactMethod(p,allocator)?:return false
                    if(!m.simpleName.contentEquals("buffer") || Modifier.STATIC !in m.modifiers || !same(m.returnType,raw) ||
                        tr.getElement(TreePath(TreePath(p,s),s.expression))!=allocator || c.typeArguments.isNotEmpty() ||
                        c.arguments.size!=m.parameters.size)return false
                    return if(c.arguments.isEmpty())true else c.arguments.size==1 && m.parameters[0].asType().kind==TypeKind.INT &&
                        ((c.arguments[0] as? LiteralTree)?.value as? Int)?.let{it in 0..4096}==true
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitVariable(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && old && (n==owner || position && n==posName || resource && n==idName)) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && (n.startsWith(owner+".") || position && n.startsWith(posName+".") || resource && n.startsWith(idName+"."))) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitNewClass(t:NewClassTree,x:Unit) {
                        val p=currentPath
                        val m=exactMethod(p,native)
                        if(m?.kind==ElementKind.CONSTRUCTOR) {
                            val match=mark(t)
                            fun owned():Origin? {
                                if(m.parameters.size!=1 || !same(m.parameters[0].asType(),raw) ||
                                    t.arguments.size!=1 || t.classBody!=null || t.enclosingExpression!=null ||
                                    t.typeArguments.isNotEmpty() || !allocation(unwrap(TreePath(p,t.arguments[0]))))return null
                                val decl=p.parentPath?:return null
                                val d=decl.leaf as? VariableTree?:return null
                                val v=tr.getElement(decl) as? VariableElement?:return null
                                val scope=decl.parentPath?.leaf as? BlockTree?:return null
                                if(v.kind!=ElementKind.LOCAL_VARIABLE || d.initializer!==t || !same(v.asType(),native))return null
                                val i=scope.statements.indexOf(d)
                                val tryBlock=scope.statements.getOrNull(i+1) as? TryTree?:return null
                                val last=tryBlock.finallyBlock?:return null
                                if(i<0 || tryBlock.resources.isNotEmpty() || tryBlock.catches.isNotEmpty() || last.statements.size!=1)return null
                                val edits=mutableListOf<Edit>()
                                for(node in listOf(d.type,t.identifier)) {
                                    val r=span(node)?:return null
                                    if(f.text.substring(r) !in setOf(owner,owner.substringAfterLast('.')))return null
                                    if(old)edits.add(Edit(r.first,r.last+1,targetType))
                                    allowed.add(node)
                                }
                                return Origin(v,mutableListOf(),mutableListOf(),edits,match,tryBlock.block,last)
                            }
                            val o=owned()
                            if(o==null)hits.add(Hit(match,null,emptyList()))else origins[o.variable]=o
                        }
                        super.visitNewClass(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        scanned.add(currentPath);super.visitIdentifier(t,x)
                    }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        scanned.add(currentPath);super.visitMemberSelect(t,x)
                    }
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if(e==native && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                    val o=origins[e]?:continue
                    fun accept():Boolean {
                        val sel=p.parentPath?:return false
                        val m=sel.leaf as? MemberSelectTree?:return false
                        val call=sel.parentPath?:return false
                        val t=call.leaf as? MethodInvocationTree?:return false
                        val stmt=call.parentPath?:return false
                        if(m.expression!==p.leaf || t.methodSelect!==m || t.typeArguments.isNotEmpty())return false
                        val method=exactMethod(call,native)?:return false
                        val name=method.simpleName.toString()
                        val member=stmt.leaf
                        val block=stmt.parentPath?.leaf
                        if(t.arguments.size!=method.parameters.size || Modifier.STATIC in method.modifiers)return false
                        val logical=when(name) {
                            "writeVarInt",uuidWrite -> {
                                if(floats)return false
                                if(block!==o.body || member !is ExpressionStatementTree || member.expression!==t ||
                                    t.arguments.size!=1 || !same(method.returnType,native) || o.reads.isNotEmpty() || o.writes.size>=64)return false
                                val path=TreePath(call,t.arguments.single())
                                if(name=="writeVarInt" && (method.parameters[0].asType().kind!=TypeKind.INT || tr.getTypeMirror(path)?.kind !in ints) ||
                                    name==uuidWrite && (!same(method.parameters[0].asType(),uuid) || !uuidIn(path)))return false
                                (if(name=="writeVarInt")"int" else "uuid").also(o.writes::add)
                            }
                            "readVarInt",uuidRead -> {
                                if(floats)return false
                                if(block!==o.body || member !is VariableTree || member.initializer!==t || t.arguments.isNotEmpty() ||
                                    name=="readVarInt" && method.returnType.kind!=TypeKind.INT ||
                                    name==uuidRead && !same(method.returnType,uuid))return false
                                val code=if(name=="readVarInt")"int" else "uuid"
                                if(o.writes.getOrNull(o.reads.size)!=code)return false
                                o.reads.add(code);code
                            }
                            "writeFloat" -> {
                                if(!floats || block!==o.body || member !is ExpressionStatementTree || member.expression!==t ||
                                    t.arguments.size!=1 || !same(method.returnType,raw) || o.reads.isNotEmpty() || o.writes.size>=64 ||
                                    method.parameters.single().asType().kind!=TypeKind.FLOAT ||
                                    tr.getTypeMirror(TreePath(call,t.arguments.single()))?.kind!=TypeKind.FLOAT)return false
                                "float".also(o.writes::add)
                            }
                            "readFloat" -> {
                                if(!floats || block!==o.body || member !is VariableTree || member.initializer!==t ||
                                    t.arguments.isNotEmpty() || method.returnType.kind!=TypeKind.FLOAT ||
                                    tr.getElement(stmt)?.asType()?.kind!=TypeKind.FLOAT || o.writes.getOrNull(o.reads.size)!="float")return false
                                o.reads.add("float");"float"
                            }
                            "writeShort" -> {
                                if(!shorts || block!==o.body || member !is ExpressionStatementTree || member.expression!==t ||
                                    t.arguments.size!=1 || !same(method.returnType,raw) || o.reads.isNotEmpty() || o.writes.size>=64 ||
                                    method.parameters.single().asType().kind!=TypeKind.INT ||
                                    tr.getTypeMirror(TreePath(call,t.arguments.single()))?.kind !in ints)return false
                                "short".also(o.writes::add)
                            }
                            "readShort","readUnsignedShort" -> {
                                val resultKind=if(name=="readShort")TypeKind.SHORT else TypeKind.INT
                                if(!shorts || block!==o.body || member !is VariableTree || member.initializer!==t ||
                                    t.arguments.isNotEmpty() || method.returnType.kind!=resultKind ||
                                    tr.getElement(stmt)?.asType()?.kind!=resultKind || o.writes.getOrNull(o.reads.size)!="short")return false
                                o.reads.add("short");name
                            }
                            "writeResourceLocation" -> {
                                val cls=nativeId ?:return false
                                if(block!==o.body || member !is ExpressionStatementTree || member.expression!==t ||
                                    t.arguments.size!=1 || !same(method.returnType,native) || o.reads.isNotEmpty() || o.writes.size>=64 ||
                                    !same(method.parameters.single().asType(),cls) || !freshId(TreePath(call,t.arguments.single()),o))return false
                                "resource".also(o.writes::add)
                            }
                            "readResourceLocation" -> {
                                val cls=nativeId ?:return false
                                if(block!==o.body || member !is VariableTree || member.initializer!==t || t.arguments.isNotEmpty() ||
                                    !same(method.returnType,cls) || o.writes.getOrNull(o.reads.size)!="resource")return false
                                val v=tr.getElement(stmt) as? VariableElement ?:return false
                                if(v.kind!=ElementKind.LOCAL_VARIABLE || !same(v.asType(),cls) || !allowIdType(member.type,o))return false
                                decoded[v]=o;o.reads.add("resource");"resource"
                            }
                            "writeBlockPos" -> {
                                val cls=nativePos ?:return false
                                if(block!==o.body || member !is ExpressionStatementTree || member.expression!==t ||
                                    t.arguments.size!=1 || !same(method.returnType,native) || o.reads.isNotEmpty() || o.writes.size>=64 ||
                                    !same(method.parameters.single().asType(),cls) || !freshPos(TreePath(call,t.arguments.single()),o))return false
                                "position".also(o.writes::add)
                            }
                            "readBlockPos" -> {
                                val cls=nativePos ?:return false
                                if(block!==o.body || member !is VariableTree || member.initializer!==t || t.arguments.isNotEmpty() ||
                                    !same(method.returnType,cls) || o.writes.getOrNull(o.reads.size)!="position")return false
                                val v=tr.getElement(stmt) as? VariableElement ?:return false
                                if(v.kind!=ElementKind.LOCAL_VARIABLE || !same(v.asType(),cls) || !allowPosType(member.type,o))return false
                                decoded[v]=o;o.reads.add("position");"position"
                            }
                            "readerIndex","writerIndex","readableBytes" -> {
                                if(block!==o.body || member !is VariableTree || member.initializer!==t ||
                                    t.arguments.isNotEmpty() || method.returnType.kind!=TypeKind.INT)return false
                                name
                            }
                            "release" -> {
                                if(block!==o.onExit || member !is ExpressionStatementTree || member.expression!==t ||
                                    t.arguments.isNotEmpty() || method.returnType.kind!=TypeKind.BOOLEAN || o.release)return false
                                o.release=true;"release"
                            }
                            else -> return false
                        }
                        if(old && name in setOf("writeUniqueId","readUniqueId")) {
                            val r=span(m)?:return false
                            if(!f.text.substring(r).endsWith("."+name))return false
                            o.edit.add(Edit(r.last+1-name.length,r.last+1,if(name==uuidWrite)"writeUUID" else "readUUID"))
                        }
                        o.seen.add(when(name) {
                            "writeVarInt",uuidWrite,"writeBlockPos","writeResourceLocation","writeShort","writeFloat" -> "write:$logical"
                            "readVarInt",uuidRead,"readBlockPos","readResourceLocation","readShort","readUnsignedShort","readFloat" -> "read:$logical"
                            else -> logical
                        })
                        return true
                    }
                    if(!accept())o.escaped=true
                }
                val scalarReads=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Origin,Boolean>())
                if(position || resource)for(p in scanned) {
                    val e=tr.getElement(p)
                    if((position && e==nativePos || resource && e==nativeId) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                    val o=decoded[e] ?:continue
                    val s=p.parentPath?.leaf as? MemberSelectTree
                    val q=p.parentPath?.parentPath
                    val call=q?.leaf as? MethodInvocationTree
                    val method=q?.let { exactMethod(it,requireNotNull(if(resource)nativeId else vec)) }
                    val boundary=generateSequence(p) { it.parentPath }.map { it.leaf }.takeWhile { it!==o.body }.toList()
                    if(s?.expression!==p.leaf || call?.methodSelect!==s || method==null ||
                        method.simpleName.toString() !in (if(resource)setOf("toString") else coordinateNames) || Modifier.STATIC in method.modifiers ||
                        method.parameters.isNotEmpty() || (if(resource)!same(method.returnType,string) else method.returnType.kind!=TypeKind.INT) || call==null ||
                        call.typeArguments.isNotEmpty() || call.arguments.isNotEmpty() ||
                        !generateSequence(p) { it.parentPath }.any { it.leaf===o.body } ||
                        boundary.any { it is LambdaExpressionTree || it is ClassTree || it is MethodTree || it is TryTree })o.escaped=true
                    else scalarReads.add(o)
                }
                for(o in origins.values) {
                    val valid=!o.escaped && o.release && o.writes.isNotEmpty() && o.writes==o.reads &&
                        (!position || "position" in o.writes && o in scalarReads) &&
                        (!resource || "resource" in o.writes && o in scalarReads) && (!shorts || "short" in o.writes) && (!floats || "float" in o.writes)
                    hits.add(Hit(o.mark,if(valid)o.seen.joinToString("|")else null,o.edit))
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner } ?:
                        scanned.firstOrNull { it.leaf.toString()==owner }?.leaf
                    if(hint!=null) { blocked=true;hits.add(Hit(mark(hint),null,emptyList())) }
                }
                result[f.file]=Result(hits,imports,blocked)
            }
            return result to diagnostics.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production owned-varint-uuid-buffer source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production owned-varint-uuid-buffer source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Owned packet cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==5 && parts[0]==active) { "Expected owned packet profile, two stock SDKs and the corresponding pinned Mojang Netty libraries" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val oldNetty=Path.of(parts[3]);val newNetty=Path.of(parts[4])
            val pinOld=nettyProof(oldNetty,oldNettySha);val pinNew=nettyProof(newNetty,newNettySha)
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=check(before,old,oldNetty,true,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.constant==null })
                return held(if(floats)"Float buffer requires owned paired exact primitive float reads and writes with one finally release; other wire forms are held" else if(shorts)"Short buffer requires an owned packet, primitive int writes, matching exact signed or unsigned reads and one finally release; borrowed buffers and non-big-endian protocols are held" else if(resource)"ResourceLocation buffer requires fresh bounded literal IDs, matching owned wire reads and writes, in-scope string observation and one finally release; borrowed bytes are held" else if(position)"BlockPos buffer requires a freshly owned packet, fresh exact int coordinates, paired ordered reads/writes, immediate scalar read-back and one release; borrowed buffers or exported positions are held" else "Packet buffer must be freshly wrapped over a pinned native Unpooled allocation, match ordered writes/reads and release in its sole finally; no raw/shared buffer, escape or cursor mutation")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping owned-varint-uuid-buffer source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,newNetty,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted packet did not rebind to exact target ownership, primitive wire order and release")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk();pinOld();pinNew()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Owned packet proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(floats)"Preserve native big-endian raw float bits, order, cursor and release for an owned frame" else if(shorts)"Rebind an owned big-endian short frame while preserving truncation, signed read choice, cursor and release" else if(resource)"Rebind an owned ResourceLocation frame while preserving wire order, string value, cursor and release" else if(position)"Move an owned buffer while preserving the native packed BlockPos bytes, order, cursor and release" else "Move an owned native packet buffer while preserving VarInt/UUID byte order, cursor observations and release",it.before,it.after,Confidence.HIGH,active)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed owned-varint-uuid-buffer proof failed"))
        }
    }

    companion object {
        const val floatProfile="forge-native-java-owned-float-buffer-v1"
        const val shortProfile="forge-native-java-owned-short-buffer-v1"
        const val resourceProfile="forge-native-java-owned-resource-location-buffer-v1"
        private val coordinateNames=setOf("getX","getY","getZ")
        private val resourceLiteral=Regex("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+")
        const val positionProfile="forge-native-java-owned-packed-position-buffer-v1"
        const val profile="forge-native-java-owned-varint-uuid-buffer-v1"
        private const val oldType="net.minecraft.network.PacketBuffer"
        private const val targetType="net.minecraft.network.FriendlyByteBuf"
        private val ints=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
        // Mojang version metadata pins SHA1 d0626cd3108294d1d58c05859add27b4ef21f83b / b8266a3c93c1c051109f71d3449e5dcd5d60b333.
        private const val oldNettySha="972642d0037706485747d34ce50fd67a15f0ed3d8a781882d683824c9977bc86"
        private const val newNettySha="21e9d45194ee99b1415cc85463555417e494baf87c5d285877a7584328122f02"
        private data class Identity(val key:Any,val length:Long,val mtime:java.nio.file.attribute.FileTime)
        private fun nettyProof(path:Path,expected:String):()->Unit {
            fun stamp():Identity {
                require(path.isAbsolute && path.toRealPath()==path && Files.isRegularFile(path,NOFOLLOW_LINKS))
                val s=Files.readAttributes(path,BasicFileAttributes::class.java,NOFOLLOW_LINKS)
                return Identity(requireNotNull(s.fileKey()),s.size(),s.lastModifiedTime())
            }
            val before=stamp()
            require(before.length in 1..8_000_000)
            val verify={
                require(stamp()==before){"Packet Netty dependency changed"}
                val hash=MessageDigest.getInstance("SHA-256")
                Files.newInputStream(path,READ,NOFOLLOW_LINKS).use{
                    val bytes=ByteArray(65_536)
                    var seen=0L
                    while(true) {
                        val n=it.read(bytes)
                        if(n<0)break
                        seen+=n
                        require(seen<=before.length)
                        hash.update(bytes,0,n)
                    }
                    require(seen==before.length)
                }
                require(HexFormat.of().formatHex(hash.digest())==expected && stamp()==before){"Packet Netty dependency does not match the pinned role"}
                JarFile(path.toFile(),false).use{
                    val m=it.manifest?.mainAttributes
                    require(m?.getValue("Class-Path")==null && m?.getValue("Multi-Release")==null){"Indirect packet Netty artifacts are not accepted"}
                }
            }
            verify()
            return verify
        }
    }
}
