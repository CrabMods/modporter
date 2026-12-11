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

/** Rebind closed literal model geometry using the independently witnessed native ordered CPU path. */
internal class Forge1165OwnedModelPartPass(private val marker:Path, private val literalRotations:Boolean=false):Pass {
    private val selector=if(literalRotations)rotationProfile else profile
    override val name=if(literalRotations)"Forge typed owned literal model rotation" else "Forge typed owned ordered CPU model graph"
    override val order=99
    override val registeredRuleIds=setOf(selector)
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

    private data class Draft(val e:VariableElement,val name:String,val w:Int,val h:Int,var u:Int,var v:Int) {
        var pose:List<String>?=null
        val cubes=mutableListOf<Forge1165OwnedModelGraph.Cube>()
        val children=mutableListOf<String>()
        val angles=linkedMapOf<Int,String>()
    }
    private fun inspect(sources:List<Snapshot>, sdk:Path, old:Boolean, execution:RuleExecution):Pair<Map<Path,Result>,Boolean> {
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
                val symbol=requireNotNull(task.elements.getTypeElement(name))
                require(tr.getPath(symbol)==null) { "Authored model or library type shadows a pinned native CPU builder" }
                return symbol
            }
            val native=if(old)stock(oldOwner) else stock(targetOwner)
            if(!old) {
                val other=listOf("net.minecraft.client.model.geom.PartPose",
                    "net.minecraft.client.model.geom.builders.CubeListBuilder","net.minecraft.client.model.geom.builders.CubeDefinition",
                    "net.minecraft.client.model.geom.builders.CubeDeformation","java.util.List","java.util.Map",
                    "java.util.ArrayList","java.util.LinkedHashMap","java.util.Collections")
                other.forEach(::stock)
                require(Modifier.FINAL in native.modifiers)
                return emptyMap<Path,Result>() to diag.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
            }
            val isMcp=native.enclosedElements.any { it.simpleName.contentEquals("setRotationPoint") }
            val setter=if(isMcp)"setRotationPoint" else "setPos";val uv=if(isMcp)"setTextureOffset" else "texOffs"
            val coords=if(isMcp)mapOf("rotationPointX" to "x","rotationPointY" to "y","rotationPointZ" to "z")
                else mapOf("x" to "x","y" to "y","z" to "z")
            val nativeAngles=if(isMcp)listOf("rotateAngleX","rotateAngleY","rotateAngleZ") else listOf("xRot","yRot","zRot")
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri());val pos=tr.sourcePositions
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun src(t:Tree)=span(t)?.let { f.text.substring(it) }
                fun mark(t:Tree)=execution.match(selector,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>();val encountered=mutableListOf<TreePath>()
                val admitted=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val reserved=Regex("[A-Za-z_$][A-Za-z0-9_$]*").findAll(f.text).map { it.value }.toSet()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") || it=="java" || it.startsWith("java.") }==true
                data class Call(val recv:TreePath,val symbol:ExecutableElement,val tree:MethodInvocationTree)
                fun call(p:TreePath):Call? {
                    val a=p.leaf as? MethodInvocationTree ?:return null
                    val m=a.methodSelect as? MemberSelectTree ?:return null
                    val mp=TreePath(p,m)
                    val e=tr.getElement(mp) as? ExecutableElement ?:return null
                    if(e.enclosingElement!=native || tr.getPath(e)!=null || Modifier.PUBLIC !in e.modifiers || Modifier.STATIC in e.modifiers ||
                        a.arguments.size!=e.parameters.size || a.typeArguments.isNotEmpty() || e.isVarArgs)return null
                    return Call(TreePath(mp,m.expression),e,a)
                }
                fun literal(t:Tree):String? {
                    val direct=t as? LiteralTree
                    if(direct?.value is Number)return src(t)
                    val unary=t as? UnaryTree ?:return null
                    if(unary.kind !in setOf(Tree.Kind.UNARY_MINUS,Tree.Kind.UNARY_PLUS) || (unary.expression as? LiteralTree)?.value !is Number)return null
                    return src(t)?.replace(" ","")?.replace("\t","")
                }
                fun shape(m:MethodTree,p:TreePath):Pair<Edit,Set<Tree>>? {
                    val b=m.body ?:return null
                    val statements=b.statements
                    if(statements.size !in 4..512)return null
                    val bp=TreePath(p,b)
                    val local=linkedMapOf<VariableElement,Draft>()
                    val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                    fun origin(q:TreePath):Draft? {
                        if(q.leaf !is IdentifierTree)return null
                        return local[tr.getElement(q)]?.also { allowed.add(q.leaf) }
                    }
                    for(t in statements.dropLast(1)) {
                        val st=TreePath(bp,t)
                        if(t is VariableTree) {
                            val symbol=tr.getElement(st) as? VariableElement ?:return null
                            val ctor=t.initializer as? NewClassTree ?:return null
                            val ip=TreePath(st,ctor)
                            val e=tr.getElement(ip) as? ExecutableElement ?:return null
                            if(symbol.kind!=ElementKind.LOCAL_VARIABLE || symbol.modifiers!=setOf(Modifier.FINAL) ||
                                t.modifiers.annotations.isNotEmpty() || tr.getElement(TreePath(st,t.type))!=native ||
                                e.enclosingElement!=native || tr.getPath(e)!=null || e.kind!=ElementKind.CONSTRUCTOR ||
                                Modifier.PUBLIC !in e.modifiers || e.parameters.map{it.asType().kind}!=List(4){TypeKind.INT} ||
                                ctor.arguments.size!=4 || ctor.classBody!=null || ctor.typeArguments.isNotEmpty() ||
                                ctor.enclosingExpression!=null || tr.getElement(TreePath(ip,ctor.identifier))!=native)return null
                            val args=ctor.arguments.map { (it as? LiteralTree)?.value as? Int ?:return null }
                            local[symbol]=Draft(symbol,t.name.toString(),args[0],args[1],args[2],args[3])
                            allowed.add(t.type);allowed.add(ctor.identifier)
                        } else {
                            val expr=(t as? ExpressionStatementTree)?.expression ?:return null
                            val cp=TreePath(st,expr)
                            if(literalRotations && expr is AssignmentTree) {
                                val l=expr.variable as? MemberSelectTree ?:return null
                                val lp=TreePath(cp,l)
                                val e=tr.getElement(lp) as? VariableElement ?:return null
                                val axis=nativeAngles.indexOf(e.simpleName.toString())
                                if(axis<0 || e.enclosingElement!=native || tr.getPath(e)!=null || e.asType().kind!=TypeKind.FLOAT ||
                                    Modifier.PUBLIC !in e.modifiers || Modifier.STATIC in e.modifiers || Modifier.FINAL in e.modifiers)return null
                                val n=origin(TreePath(lp,l.expression)) ?:return null
                                val angle=literal(expr.expression) ?:return null
                                if(n.angles.put(axis,angle)!=null)return null
                                continue
                            }
                            val c=call(cp) ?:return null
                            val name=c.symbol.simpleName.toString()
                            var recv=c.recv
                            var assignedUV:List<Int>?=null
                            if(name=="addBox" && recv.leaf is MethodInvocationTree) {
                                val tex=call(recv) ?:return null
                                if(!tex.symbol.simpleName.contentEquals(uv) || tex.symbol.parameters.map{it.asType().kind}!=List(2){TypeKind.INT} ||
                                    task.types.asElement(tex.symbol.returnType)!=native)return null
                                assignedUV=tex.tree.arguments.map { (it as? LiteralTree)?.value as? Int ?:return null }
                                recv=tex.recv
                            }
                            val n=origin(recv) ?:return null
                            val args=c.tree.arguments
                            when(name) {
                                setter -> {
                                    if(n.pose!=null || c.symbol.returnType.kind!=TypeKind.VOID ||
                                        c.symbol.parameters.map { it.asType().kind }!=List(3){TypeKind.FLOAT})return null
                                    n.pose=args.map { literal(it) ?:return null }
                                }
                                uv -> {
                                    if(c.symbol.parameters.map { it.asType().kind }!=List(2){TypeKind.INT} ||
                                        task.types.asElement(c.symbol.returnType)!=native)return null
                                    n.u=(args[0] as? LiteralTree)?.value as? Int ?:return null
                                    n.v=(args[1] as? LiteralTree)?.value as? Int ?:return null
                                }
                                "addBox" -> {
                                    if(c.symbol.parameters.map { it.asType().kind }!=List(7){TypeKind.FLOAT}+TypeKind.BOOLEAN ||
                                        c.symbol.returnType.kind!=TypeKind.VOID)return null
                                    if(assignedUV!=null) { n.u=assignedUV[0];n.v=assignedUV[1] }
                                    val xyz=args.take(3).map { literal(it) ?:return null }
                                    val xyzSizes=args.drop(3).take(3).map { literal(it) ?:return null }
                                    val expand=literal(args[6]) ?:return null
                                    val mirror=(args[7] as? LiteralTree)?.value as? Boolean ?:return null
                                    n.cubes.add(Forge1165OwnedModelGraph.Cube(n.u,n.v,xyz,xyzSizes,expand,mirror))
                                }
                                "addChild" -> {
                                    if(task.types.asElement(c.symbol.parameters.singleOrNull()?.asType() ?:return null)!=native ||
                                        c.symbol.returnType.kind!=TypeKind.VOID)return null
                                    val child=origin(TreePath(cp,args.single())) ?:return null
                                    n.children.add(child.name)
                                }
                                else -> return null
                            }
                        }
                    }
                    val t=statements.last() as? ReturnTree ?:return null
                    val field=t.expression as? MemberSelectTree ?:return null
                    val qp=TreePath(TreePath(bp,t),field)
                    val e=tr.getElement(qp) as? VariableElement ?:return null
                    val xyz=coords[e.simpleName.toString()] ?:return null
                    if(e.enclosingElement!=native || tr.getPath(e)!=null || e.asType().kind!=TypeKind.FLOAT ||
                        Modifier.PUBLIC !in e.modifiers || Modifier.STATIC in e.modifiers)return null
                    val root=origin(TreePath(qp,field.expression)) ?:return null
                    if(local.size>64 || local.values.any { root.name in it.children })return null
                    // Every declared part must be one element of this rooted variant.
                    if(local.values.sumOf { it.children.size }!=local.size-1)return null
                    if(literalRotations && local.values.none { it.angles.isNotEmpty() })return null
                    val nodes=local.values.map { Forge1165OwnedModelGraph.Node(it.name,it.w,it.h,it.pose?:listOf("0.0F","0.0F","0.0F"),it.cubes,it.children,
                        it.angles.takeIf { a->a.isNotEmpty() }?.let { a->(0..2).map { j->a[j]?:"0.0F" } }) }
                    val emitted=Forge1165OwnedModelGraph.emit(nodes,reserved) ?:return null
                    val begin=span(statements.first())?.first ?:return null
                    val end=span(t)?.let { it.last+1 } ?:return null
                    val raw=f.text.substring(begin,end)
                    if("//" in raw || "/*" in raw || '\\' in raw)return null
                    return Edit(begin,end,emitted.code+"return "+root.name+"."+xyz+";") to allowed
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(n.substringAfterLast('.') in setOf("net","java","String"))blocked=true
                        if(n==oldOwner || n.startsWith(oldOwner+".")) {
                            val r=span(t)
                            if(t.isStatic || n!=oldOwner || r==null || src(t)?.matches(Regex("import[ \t]+"+Regex.escape(oldOwner)+"[ \t]*;"))!=true) {
                                blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                            } else imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.toString() in setOf("net","java","String"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.toString() in setOf("net","java","String"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.toString() in setOf("net","java"))blocked=true
                        super.visitVariable(t,x)
                    }
                    override fun visitMethod(t:MethodTree,x:Unit) {
                        shape(t,currentPath)?.let { (edit,allow)->
                            admitted.addAll(allow);hits.add(Hit(mark(t),"ordered-model",listOf(edit)))
                        }
                        super.visitMethod(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) { encountered.add(currentPath);super.visitIdentifier(t,x) }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) { encountered.add(currentPath);super.visitMemberSelect(t,x) }
                }.scan(u,Unit)
                for(p in encountered)if(tr.getElement(p)==native && p.leaf !in admitted) {
                    blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                }
                result[f.file]=Result(hits,imports,blocked)
            }
            return result to diag.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production model source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production model source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Owned model cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==selector) { "Expected ordered CPU model profile and two independently pinned stock SDKs" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=inspect(before,old,true,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.constant==null })
                return held("CPU model graphs require a rooted closed block of final local native parts, literal cuboids and offsets, ordered children and one primitive pose observation; animation and callbacks remain untouched")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping owned model edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (_,targetValid)=inspect(output,new,false,RuleExecution())
            if(!targetValid) return held("Emitted model graph did not attribute through the pinned native ModelPart, cube and ordered-map APIs")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Pose-stack proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind literal CPU model cubes, texture dimensions, offset pose and ordered descendants",it.before,it.after,Confidence.HIGH,selector)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Owned CPU model proof failed"))
        }
    }

    companion object {
        const val rotationProfile="forge-native-java-owned-model-literal-rotation-v1"
        const val profile="forge-native-java-owned-model-cube-tree-v1"
        private const val oldOwner="net.minecraft.client.renderer.model.ModelRenderer"
        private const val targetOwner="net.minecraft.client.model.geom.ModelPart"
            }
}
