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

/** Preserve typed, immutable vanilla position step chains and their scalar observations. */
internal class Forge1165BlockNeighborPass(private val marker:Path):Pass {
    override val name="Forge typed closed native BlockPos neighbor chain"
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
    private data class Hit(val outcome:RuleExecution.Match,val constant:String?,val edits:List<Edit>)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)



    private fun check(sources:List<Snapshot>,sdk:Path,old:Boolean,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release",if(old)"8" else "17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val native=requireNotNull(task.elements.getTypeElement(owner))
            val dirName=if(old)"net.minecraft.util.Direction" else "net.minecraft.core.Direction"
            val utilName=if(old)"net.minecraft.nbt.NBTUtil" else "net.minecraft.nbt.NbtUtils"
            val tagName=if(old)"net.minecraft.nbt.CompoundNBT" else "net.minecraft.nbt.CompoundTag"
            val dir=requireNotNull(task.elements.getTypeElement(dirName))
            val util=requireNotNull(task.elements.getTypeElement(utilName))
            val tag=requireNotNull(task.elements.getTypeElement(tagName))
            val owners=setOf(native,dir,util,tag)
            require(dir.kind==ElementKind.ENUM && owners.all { tr.getPath(it)==null })
            val targetDir="net.minecraft.core.Direction"
            val targetUtil="net.minecraft.nbt.NbtUtils"
            val legacy=old && native.enclosedElements.any { it.simpleName.contentEquals("up") }
            val packed=if(legacy)"toLong" else "asLong"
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
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                data class Known(val nodes: List<Tree>, val edits: List<Edit>, val shape: String)
                fun qualifier(tree:Tree, from:String, to:String):Known? {
                    val range=span(tree) ?:return null
                    if(f.text.substring(range) !in setOf(from,from.substringAfterLast('.')))return null
                    return Known(listOf(tree),if(old)listOf(Edit(range.first,range.last+1,to))else emptyList(),"")
                }
                fun executable(p:TreePath,e:TypeElement):ExecutableElement? {
                    val m=tr.getElement(p) as? ExecutableElement ?:return null
                    return m.takeIf { it.enclosingElement==e && Modifier.PUBLIC in it.modifiers && !it.isVarArgs &&
                        it.typeParameters.isEmpty() && tr.getPath(it)==null }
                }
                fun integral(p:TreePath,e:ExpressionTree)=tr.getTypeMirror(TreePath(p,e))?.kind in ints
                fun unwrap(p:TreePath):TreePath=if(p.leaf is ParenthesizedTree)
                    unwrap(TreePath(p,(p.leaf as ParenthesizedTree).expression)) else p
                fun dirConstant(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val t=p.leaf as? MemberSelectTree ?:return null
                    val e=tr.getElement(p) as? VariableElement ?:return null
                    if(e.kind!=ElementKind.ENUM_CONSTANT || e.enclosingElement!=dir || e.simpleName.toString() !in directions ||
                        tr.getElement(TreePath(p,t.expression))!=dir)return null
                    val q=qualifier(t.expression,dirName,targetDir) ?:return null
                    return Known(listOf(t)+q.nodes,q.edits,e.simpleName.toString())
                }
                fun receiver(p0:TreePath,depth:Int):Known? {
                    if(depth>12)return null
                    val p=unwrap(p0)
                    when(val t=p.leaf) {
                        is NewClassTree -> {
                            val m=executable(p,native) ?:return null
                            val kind=m.parameters.map { it.asType().kind }.distinct().singleOrNull()
                            if(m.kind!=ElementKind.CONSTRUCTOR || kind !in listOf(TypeKind.INT,TypeKind.DOUBLE) ||
                                m.parameters.size!=3 || t.arguments.size!=3 || t.typeArguments.isNotEmpty() ||
                                t.classBody!=null || t.enclosingExpression!=null ||
                                !t.arguments.all { tr.getTypeMirror(TreePath(p,it))?.kind in (if(kind==TypeKind.INT)ints else numbers) })return null
                            val q=qualifier(t.identifier,owner,targetType) ?:return null
                            return Known(q.nodes,q.edits,"new:$kind")
                        }
                        is MemberSelectTree -> {
                            val e=tr.getElement(p) as? VariableElement ?:return null
                            if(e.kind!=ElementKind.FIELD || e.enclosingElement!=native || !e.simpleName.contentEquals("ZERO") ||
                                !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) ||
                                !task.types.isSameType(e.asType(),native.asType()) || tr.getElement(TreePath(p,t.expression))!=native)return null
                            val q=qualifier(t.expression,owner,targetType) ?:return null
                            return Known(listOf(t)+q.nodes,q.edits,"zero")
                        }
                        is MethodInvocationTree -> {
                            val q=t.methodSelect as? MemberSelectTree ?:return null
                            val m=executable(p,native) ?:return null
                            if(Modifier.STATIC in m.modifiers || !task.types.isSameType(m.returnType,native.asType()) ||
                                t.typeArguments.isNotEmpty() || t.arguments.size!=m.parameters.size)return null
                            val name=m.simpleName.toString()
                            val n=when(name) {
                                if(legacy)"up" else "above" -> "above"
                                if(legacy)"down" else "below" -> "below"
                                if(legacy)"offset" else "relative" -> "relative"
                                "north","south","east","west" -> name
                                else -> return null
                            }
                            val ss=TreePath(p,q)
                            val base=receiver(TreePath(ss,q.expression),depth+1) ?:return null
                            val dirPart=if(n=="relative") {
                                if(t.arguments.size !in 1..2 || !task.types.isSameType(m.parameters[0].asType(),dir.asType()) ||
                                    t.arguments.size==2 && (m.parameters[1].asType().kind!=TypeKind.INT || !integral(p,t.arguments[1])))return null
                                dirConstant(TreePath(p,t.arguments[0])) ?:return null
                            } else {
                                if(t.arguments.size>1 || t.arguments.size==1 &&
                                    (m.parameters[0].asType().kind!=TypeKind.INT || !integral(p,t.arguments[0])))return null
                                Known(emptyList(),emptyList(),"")
                            }
                            val span=span(q) ?:return null
                            if(!f.text.substring(span).endsWith("."+name))return null
                            val rename=if(old && n!=name)listOf(Edit(span.last+1-name.length,span.last+1,n))else emptyList()
                            return Known(base.nodes+dirPart.nodes,base.edits+dirPart.edits+rename,
                                base.shape+"|"+n+":"+t.arguments.size+":"+dirPart.shape)
                        }
                        else -> return null
                    }
                }
                fun terminal(p:TreePath,t:MethodInvocationTree,s:MemberSelectTree):Known? {
                    if(t.typeArguments.isNotEmpty())return null
                    val q=TreePath(TreePath(p,s),s.expression)
                    val name=s.identifier.toString()
                    if(name=="getInt" && t.arguments.size==1) {
                        val axis=(t.arguments[0] as? LiteralTree)?.value as? String ?:return null
                        if(axis !in setOf("X","Y","Z"))return null
                        val get=executable(p,tag) ?:return null
                        if(Modifier.STATIC in get.modifiers || get.returnType.kind!=TypeKind.INT ||
                            get.parameters.map { it.asType().toString() }!=listOf("java.lang.String"))return null
                        val writer=q.leaf as? MethodInvocationTree ?:return null
                        val r=writer.methodSelect as? MemberSelectTree ?:return null
                        val m=executable(q,util) ?:return null
                        if(tr.getElement(TreePath(TreePath(q,r),r.expression))!=util ||
                            !m.simpleName.contentEquals("writeBlockPos") || Modifier.STATIC !in m.modifiers ||
                            m.parameters.size!=1 || !task.types.isSameType(m.parameters[0].asType(),native.asType()) ||
                            !task.types.isSameType(m.returnType,tag.asType()) || writer.arguments.size!=1 ||
                            writer.typeArguments.isNotEmpty())return null
                        val typ=qualifier(r.expression,utilName,targetUtil) ?:return null
                        val a=receiver(TreePath(q,writer.arguments.single()),0) ?:return null
                        return Known(a.nodes+typ.nodes,a.edits+typ.edits,a.shape+"|nbt:"+axis)
                    }
                    if(name !in setOf("getX","getY","getZ",packed) || t.arguments.isNotEmpty())return null
                    val m=tr.getElement(p) as? ExecutableElement ?:return null
                    val receiver=receiver(q,0) ?:return null
                    val baseName=if(old)"net.minecraft.util.math.vector.Vector3i" else "net.minecraft.core.Vec3i"
                    val declaring=m.enclosingElement as? TypeElement ?:return null
                    if(Modifier.PUBLIC !in m.modifiers || Modifier.STATIC in m.modifiers || m.parameters.isNotEmpty() ||
                        tr.getPath(m)!=null ||
                        if(name==packed) declaring!=native || m.returnType.kind!=TypeKind.LONG
                        else declaring.qualifiedName.toString() !in setOf(owner,baseName) || m.returnType.kind!=TypeKind.INT)return null
                    val end=span(s) ?:return null
                    if(!f.text.substring(end).endsWith("."+name))return null
                    val rename=if(old && name==packed && packed!="asLong")
                        listOf(Edit(end.last+1-name.length,end.last+1,"asLong"))else emptyList()
                    return Known(receiver.nodes,receiver.edits+rename,receiver.shape+"|"+(if(name==packed)"packed" else name))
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
                        if(!t.isStatic && old && n in setOf(owner,dirName,utilName)) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && listOf(owner,dirName,utilName).any { n.startsWith(it+".") }) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val found=terminal(currentPath,t,s)
                            if(found!=null && found.shape.split('|').any { it.substringBefore(':') in moves }) {
                                found.nodes.forEach { allowed.add(it) }
                                hits.add(Hit(mark(t),found.shape,found.edits))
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
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in owners || e is VariableElement && e.enclosingElement in owners) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in setOf(owner,dirName,utilName) } ?:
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
                require(!Files.isSymbolicLink(f)) { "Redirected production block-neighbor source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production block-neighbor source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Block neighbor cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected block-neighbor profile and two independently pinned stock SDKs" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=check(before,old,true,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.constant==null })
                return held("Block neighbors require fresh exact stock locations or ZERO, bounded chain depth, primitive steps, exact enum constants and scalar/coordinate-tag observation; nullable or mutable inputs and open calls are held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping block-neighbor source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted block-neighbor chain did not rebind to the exact target coordinate operations")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Block neighbor proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Move closed stock BlockPos steps and their scalar observation without changing overflow, order or the NBT axis",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed block-neighbor proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-block-neighbor-v1"
        private const val oldType="net.minecraft.util.math.BlockPos"
        private const val targetType="net.minecraft.core.BlockPos"
        private val ints=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
        private val numbers=ints+setOf(TypeKind.LONG,TypeKind.FLOAT,TypeKind.DOUBLE)
        private val moves=setOf("above","below","relative","north","south","east","west")
        private val directions=setOf("DOWN","UP","NORTH","SOUTH","WEST","EAST")
    }
}
