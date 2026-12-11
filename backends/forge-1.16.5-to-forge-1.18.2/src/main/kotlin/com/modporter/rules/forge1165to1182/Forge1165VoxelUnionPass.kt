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

/** Rebind closed grid-aligned native OR without changing unoptimized shape combination to optimized join. */
internal class Forge1165VoxelUnionPass(private val marker:Path, private val compare:Boolean=false, private val optimizedList:Boolean=false,
    private val singletonIdentity:Boolean=false):Pass {
    private val selector=when { singletonIdentity -> singletonProfile; optimizedList -> optimizedProfile; compare -> compareProfile; else -> profile }
    override val name=if(singletonIdentity)"Forge typed owned voxel singleton identity" else if(optimizedList)"Forge typed congruent slab voxel decomposition" else "Forge typed unoptimized voxel union"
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

    private data class Operation(val tree:MethodInvocationTree,val path:TreePath,val select:TreePath,
        val receiver:TreePath,val method:ExecutableElement)
    private data class Segment(val trees:List<Tree>,val edits:List<Edit>,val domain:String)
    private fun type(t:javax.lang.model.type.TypeMirror?):TypeElement? =
        (t as? javax.lang.model.type.DeclaredType)?.asElement() as? TypeElement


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
            val names=if(old)oldNames else newNames
            val natives=names.map { requireNotNull(task.elements.getTypeElement(it)) }
            val (shapes,shape,operation,aabb)=natives
            require(natives.all { tr.getPath(it)==null } && operation.kind==ElementKind.INTERFACE &&
                listOf(shapes,shape,aabb).all { it.kind==ElementKind.CLASS })
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                val owned=linkedSetOf<VariableElement>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(selector,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun owner(p:TreePath,i:Int):Edit? {
                    val r=span(p.leaf)?:return null
                    if(tr.getElement(p)!=natives[i] || f.text.substring(r) !in setOf(names[i],names[i].substringAfterLast('.')))return null
                    return Edit(r.first,r.last+1,newNames[i])
                }
                fun resolve(p:TreePath):Operation? {
                    val t=p.leaf as? MethodInvocationTree ?:return null
                    val s=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,s)
                    val e=tr.getElement(sp) as? ExecutableElement ?:return null
                    if(Modifier.PUBLIC !in e.modifiers || t.typeArguments.isNotEmpty() || e.parameters.size!=t.arguments.size)return null
                    return Operation(t,p,sp,TreePath(sp,s.expression),e)
                }
                fun callName(x:Operation,n:String):Edit? {
                    val r=span(x.select.leaf)?:return null
                    val name=x.method.simpleName.toString()
                    val start=r.last+1-name.length
                    if(start<r.first || f.text.substring(start,r.last+1)!=name)return null
                    return Edit(start,r.last+1,n)
                }
                fun acceptedName(x:Operation,before:String,after:String):Boolean =
                    x.method.simpleName.contentEquals(after) || old && x.method.simpleName.contentEquals(before)
                fun number(p:TreePath,depth:Int=0):Double? {
                    if(depth>12)return null
                    val t=p.leaf
                    return when(t) {
                        is LiteralTree -> (t.value as? Number)?.toDouble()
                        is IdentifierTree -> ((tr.getElement(p) as? VariableElement)?.constantValue as? Number)?.toDouble()
                        is ParenthesizedTree -> number(TreePath(p,t.expression),depth+1)
                        is UnaryTree -> when(t.kind) {
                            Tree.Kind.UNARY_PLUS -> number(TreePath(p,t.expression),depth+1)
                            Tree.Kind.UNARY_MINUS -> number(TreePath(p,t.expression),depth+1)?.let { -it }
                            else -> null
                        }
                        is BinaryTree -> {
                            val k=tr.getTypeMirror(p)?.kind
                            val l=number(TreePath(p,t.leftOperand),depth+1) ?:return null
                            val r=number(TreePath(p,t.rightOperand),depth+1) ?:return null
                            if(t.kind!=Tree.Kind.DIVIDE || k !in setOf(TypeKind.FLOAT,TypeKind.DOUBLE) ||
                                l !in 0.0..16.0 || l%1.0!=0.0 || r!=16.0)return null
                            l/16.0
                        }
                        else -> null
                    }
                }
                fun operand(p:TreePath,eighthGrid:Boolean=false):Segment? {
                    val c=resolve(p)?:return null
                    val m=c.method
                    val o=owner(c.receiver,0)?:return null
                    if(m.enclosingElement!=shapes || Modifier.STATIC !in m.modifiers || type(m.returnType)!=shape)return null
                    if(m.simpleName.contentEquals("empty") && m.parameters.isEmpty())
                        return Segment(listOf(c.receiver.leaf),listOf(o),"empty")
                    if(eighthGrid && acceptedName(c,"fullCube","block") && m.parameters.isEmpty())
                        return Segment(listOf(c.receiver.leaf),listOf(o,callName(c,"block")?:return null),"full")
                    if(!acceptedName(c,"create","box") || m.parameters.map { it.asType().kind }!=List(6){TypeKind.DOUBLE})return null
                    val xyz=c.tree.arguments.map { number(TreePath(p,it)) ?:return null }
                    if(xyz.any { it !in 0.0..1.0 || it.toRawBits()==Long.MIN_VALUE || (it*(if(eighthGrid)8.0 else 16.0))%1.0!=0.0 } ||
                        (0..2).any { xyz[it]>=xyz[it+3] })return null
                    val rename=callName(c,"box")?:return null
                    return Segment(listOf(c.receiver.leaf),listOf(o,rename),xyz.joinToString(","))
                }
                fun identityEndpoint(p:TreePath):Pair<Segment,VariableElement?>? {
                    operand(p,eighthGrid=true)?.let { return it to null }
                    if(p.leaf !is IdentifierTree)return null
                    val v=tr.getElement(p) as? VariableElement ?:return null
                    val decl=tr.getPath(v) ?:return null
                    val t=decl.leaf as? VariableTree ?:return null
                    val init=t.initializer ?:return null
                    if(v.kind!=ElementKind.LOCAL_VARIABLE || Modifier.FINAL !in v.modifiers || type(v.asType())!=shape ||
                        decl.compilationUnit!=u || t.modifiers.annotations.isNotEmpty())return null
                    val edit=owner(TreePath(decl,t.type),1) ?:return null
                    val a=operand(TreePath(decl,init),eighthGrid=true) ?:return null
                    return Segment(a.trees+listOf(p.leaf,t.type),a.edits+edit,"owned:"+a.domain) to v
                }
                fun op(p:TreePath):Segment? {
                    val s=p.leaf as? MemberSelectTree ?:return null
                    val e=tr.getElement(p) as? VariableElement ?:return null
                    val q=TreePath(p,s.expression)
                    val o=owner(q,2)?:return null
                    if(e.enclosingElement!=operation || e.kind!=ElementKind.FIELD || e.simpleName.toString() !in (if(compare) compareOperations else setOf("OR")) ||
                        type(e.asType())!=operation || !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)))return null
                    return Segment(listOf(q.leaf,s),listOf(o),e.simpleName.toString())
                }
                fun next(p:TreePath):Operation? {
                    val s=p.parentPath?:return null
                    val c=s.parentPath?.let(::resolve)?:return null
                    if(c.select.leaf!==s.leaf || c.receiver.leaf!==p.leaf)return null
                    return c
                }
                fun terminal(p:TreePath,nonempty:Boolean):Segment? {
                    val c=next(p)?:return null
                    val m=c.method
                    if(m.enclosingElement!=shape || m.parameters.isNotEmpty() || Modifier.STATIC in m.modifiers)return null
                    if(m.simpleName.contentEquals("isEmpty") && m.returnType.kind==TypeKind.BOOLEAN)
                        return Segment(emptyList(),emptyList(),"isEmpty")
                    if(nonempty && acceptedName(c,"getBoundingBox","bounds") && type(m.returnType)==aabb) {
                        val pointer=c.path.parentPath?:return null
                        val field=pointer.leaf as? MemberSelectTree ?:return null
                        val v=tr.getElement(pointer) as? VariableElement ?:return null
                        if(field.expression===c.tree && v.enclosingElement==aabb && v.kind==ElementKind.FIELD &&
                            v.simpleName.toString() in boundsFields && v.asType().kind==TypeKind.DOUBLE &&
                            v.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL)) && Modifier.STATIC !in v.modifiers)
                            return Segment(listOf(field),listOf(callName(c,"bounds")?:return null),"bounds:"+v.simpleName)
                    }
                    return null
                }
                fun decomposedEnd(p:TreePath,left:Segment,right:Segment):Segment? {
                    if(!optimizedList)return null
                    val a=left.domain.split(',').mapNotNull { it.toDoubleOrNull() }
                    val b=right.domain.split(',').mapNotNull { it.toDoubleOrNull() }
                    if(a.size!=6 || b.size!=6 || (a+b).any { it*8.0%1.0!=0.0 })return null
                    val crosssections=listOf(
                        listOf(0.0,0.0,0.0,1.0,1.0,1.0),
                        listOf(.125,.25,.375,.875,.75,.625),
                        listOf(.25,.375,.125,.375,.5,.25))
                    val axis=(0..2).firstOrNull { i ->
                        (0..2).all { j -> i==j || a[j]==b[j] && a[j+3]==b[j+3] } &&
                            crosssections.any { section -> (0..2).all { j ->
                                i==j || a[j]==section[j] && a[j+3]==section[j+3]
                            } }
                    }?:return null
                    val size=if(a[axis+3]<b[axis] || b[axis+3]<a[axis])2 else 1
                    val optimize=next(p)?:return null
                    if(optimize.method.enclosingElement!=shape || !acceptedName(optimize,"simplify","optimize") ||
                        type(optimize.method.returnType)!=shape || optimize.method.parameters.isNotEmpty() ||
                        Modifier.STATIC in optimize.method.modifiers)return null
                    val boxes=next(optimize.path)?:return null
                    val list=requireNotNull(task.elements.getTypeElement("java.util.List"))
                    if(boxes.method.enclosingElement!=shape || !acceptedName(boxes,"toBoundingBoxList","toAabbs") ||
                        boxes.method.parameters.isNotEmpty() || Modifier.STATIC in boxes.method.modifiers ||
                        type(boxes.method.returnType)!=list ||
                        type((boxes.method.returnType as? javax.lang.model.type.DeclaredType)?.typeArguments?.singleOrNull())!=aabb)return null
                    val edits=listOf(callName(optimize,"optimize")?:return null,callName(boxes,"toAabbs")?:return null)
                    val observe=next(boxes.path)?:return null
                    val m=observe.method
                    if(Modifier.STATIC in m.modifiers || tr.getPath(m)!=null)return null
                    val domain="axis:"+axis+"/size:"+size
                    if(m.enclosingElement==list && m.simpleName.contentEquals("size") &&
                        m.returnType.kind==TypeKind.INT && m.parameters.isEmpty())
                        return Segment(emptyList(),edits,domain+"/list-size")
                    if(m.enclosingElement==list && m.simpleName.contentEquals("get") &&
                        m.parameters.map { it.asType().kind }==listOf(TypeKind.INT) &&
                        type(tr.getTypeMirror(observe.path))==aabb) {
                        val i=(observe.tree.arguments.single() as? LiteralTree)?.value as? Int?:return null
                        if(i !in 0 until size)return null
                        val gp=observe.path.parentPath?:return null
                        val f=gp.leaf as? MemberSelectTree?:return null
                        val e=tr.getElement(gp) as? VariableElement?:return null
                        if(f.expression!==observe.tree || e.enclosingElement!=aabb ||
                            e.simpleName.toString() !in boundsFields || e.asType().kind!=TypeKind.DOUBLE ||
                            !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL)) || Modifier.STATIC in e.modifiers)return null
                        return Segment(listOf(f),edits,domain+"/get:"+i+"/"+e.simpleName)
                    }
                    if(m.enclosingElement.toString()!="java.lang.Iterable" || !m.simpleName.contentEquals("forEach") ||
                        m.returnType.kind!=TypeKind.VOID || type(m.parameters.singleOrNull()?.asType())?.qualifiedName?.toString()!="java.util.function.Consumer")return null
                    val lambda=observe.tree.arguments.single() as? LambdaExpressionTree?:return null
                    val param=lambda.parameters.singleOrNull()?:return null
                    if(param.type?.let(::span)!=null)return null
                    val l=TreePath(observe.path,lambda)
                    val symbol=tr.getElement(TreePath(l,param)) as? VariableElement?:return null
                    if(type(symbol.asType())!=aabb)return null
                    val call=lambda.body as? MethodInvocationTree?:return null
                    val cp=TreePath(l,call)
                    val consumer=tr.getElement(cp) as? ExecutableElement?:return null
                    val consumerOwner=consumer.enclosingElement as? TypeElement?:return null
                    if(consumerOwner.qualifiedName.toString().isEmpty() || consumer.returnType.kind!=TypeKind.VOID ||
                        consumer.parameters.map { it.asType().kind }!=List(6){TypeKind.DOUBLE} ||
                        consumer.isVarArgs || call.arguments.size!=6 || call.typeArguments.isNotEmpty())return null
                    if(call.methodSelect !is IdentifierTree && (call.methodSelect as? MemberSelectTree)?.let {
                        tr.getElement(TreePath(TreePath(cp,it),it.expression)) is TypeElement && Modifier.STATIC in consumer.modifiers
                    }!=true)return null
                    val boundFields=mutableListOf<Tree>()
                    val namesRead=mutableListOf<String>()
                    for(arg in call.arguments) {
                        val ap=TreePath(cp,arg)
                        val fp=if(arg is BinaryTree && arg.kind==Tree.Kind.MULTIPLY) {
                            val factor=number(TreePath(ap,arg.rightOperand))?:return null
                            if(!factor.isFinite())return null
                            TreePath(ap,arg.leftOperand)
                        } else ap
                        val f=fp.leaf as? MemberSelectTree?:return null
                        val e=tr.getElement(fp) as? VariableElement?:return null
                        if(e.enclosingElement!=aabb || e.simpleName.toString() !in boundsFields ||
                            e.asType().kind!=TypeKind.DOUBLE || !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.FINAL)) ||
                            Modifier.STATIC in e.modifiers || tr.getElement(TreePath(fp,f.expression))!=symbol ||
                            f.expression !is IdentifierTree)return null
                        boundFields.add(f);namesRead.add(e.simpleName.toString())
                    }
                    if(namesRead.toSet()!=boundsFields)return null
                    // Javac supplies an inferred named AABB node after attribution, with no source span.
                    // It is neither rewritten nor treated as an authored explicit parameter type.
                    return Segment(boundFields+listOfNotNull(param.type),edits,domain+"/visit:"+consumerOwner.qualifiedName+"."+consumer.simpleName+":"+namesRead.joinToString(","))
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
                        if(!t.isStatic && old && n in names) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && names.any { n.startsWith(it+".") }) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitBinary(t:BinaryTree,x:Unit) {
                        if(singletonIdentity && t.kind in setOf(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO)) {
                            val p=currentPath
                            val l=TreePath(p,t.leftOperand);val r=TreePath(p,t.rightOperand)
                            if(type(tr.getTypeMirror(l))==shape || type(tr.getTypeMirror(r))==shape) {
                                val a=identityEndpoint(l);val b=identityEndpoint(r)
                                val directSingleton=setOf("full","empty")
                                if(a!=null && b!=null && (a.second==null && a.first.domain in directSingleton ||
                                    b.second==null && b.first.domain in directSingleton)) {
                                    val parts=listOf(a.first,b.first)
                                    parts.forEach { allowed.addAll(it.trees) }
                                    listOfNotNull(a.second,b.second).forEach { owned.add(it) }
                                    hits.add(Hit(mark(t),t.kind.name+":"+parts.joinToString(":"){it.domain},
                                        if(old)parts.flatMap { it.edits } else emptyList()))
                                } else hits.add(Hit(mark(t),null,emptyList()))
                            }
                        }
                        super.visitBinary(t,x)
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val c=resolve(p)
                        val previousName=if(compare)"compare" else "combine"
                        val emittedName=if(compare)"joinIsNotEmpty" else "joinUnoptimized"
                        if(!singletonIdentity && c?.method?.enclosingElement==shapes && acceptedName(c,previousName,emittedName)) {
                            val m=c.method
                            val o=owner(c.receiver,0)
                            val left=t.arguments.getOrNull(0)?.let { operand(TreePath(p,it)) }
                            val right=t.arguments.getOrNull(1)?.let { operand(TreePath(p,it)) }
                            val truth=t.arguments.getOrNull(2)?.let { op(TreePath(p,it)) }
                            val end=if(left!=null && right!=null && truth!=null) {
                                // 1.16.5 compares the reference before testing emptiness; 1.18.2 reverses those checks.
                                if(compare) {
                                    if(truth.domain=="AND" && left.domain=="empty" && right.domain=="empty") null
                                    else Segment(emptyList(),emptyList(),"boolean")
                                } else if(optimizedList)decomposedEnd(p,left,right)
                                else terminal(p,left.domain!="empty" || right.domain!="empty")
                            } else null
                            val rename=callName(c,emittedName)
                            if(o!=null && left!=null && right!=null && truth!=null && end!=null && rename!=null &&
                                Modifier.STATIC in m.modifiers && (if(compare) m.returnType.kind==TypeKind.BOOLEAN else type(m.returnType)==shape) &&
                                m.parameters.map { type(it.asType()) }==listOf(shape,shape,operation)) {
                                val segments=listOf(left,right,truth,end)
                                allowed.add(c.receiver.leaf);segments.forEach { allowed.addAll(it.trees) }
                                hits.add(Hit(mark(t),segments.joinToString(":"){it.domain},
                                    if(old)listOf(o,rename)+segments.flatMap { it.edits } else emptyList()))
                            } else hits.add(Hit(mark(t),null,emptyList()))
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
                    if((e in natives || e is VariableElement && (e.enclosingElement in natives || e in owned)) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in names } ?:
                        scanned.firstOrNull { it.leaf.toString() in names }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production voxel-union source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production voxel-union source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Voxel-union cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==selector) { "Expected voxel-union profile and two independently pinned stock SDKs" }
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
                return held(if(singletonIdentity) "Voxel identity requires a direct native singleton and an owned stock singleton or positive eighth-grid box; dynamic shape origin remains untouched"
                    else if(compare)
                    "Voxel nonemptiness needs closed stock grid or empty shapes and native AND or ONLY_SECOND; legacy AND on the same empty singleton differs on the target"
                    else if(optimizedList)"Ordered decomposition requires two positive congruent eighth-grid slabs and closed size, index or coordinate-only callback"
                    else "Unoptimized voxel union requires two known stock grid or empty shapes, binary OR, and only an emptiness test or a known-nonempty scalar bound; box decomposition is not equivalent")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping voxel-union source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held(if(singletonIdentity) "Emitted voxel identity did not preserve native domains and comparison order"
                    else if(compare) "Emitted voxel nonemptiness did not rebind to the same stock geometry and argument order"
                    else if(optimizedList)"Emitted decomposition did not rebind to the same typed ordered slab observation"
                    else "Emitted voxel union did not rebind to the same stock geometry and unoptimized scalar observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Voxel-union proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(singletonIdentity) "Preserve native voxel singleton identity and comparison order"
                    else if(compare) "Rebind native voxel nonemptiness without constructing a union or reordering operands"
                    else if(optimizedList)"Preserve explicit optimized ordered stock slab shape observation"
                    else "Rebind unoptimized native voxel OR and its scalar observation without simplifying or exposing shapes",it.before,it.after,Confidence.HIGH,selector)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed voxel-union proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-voxel-union-v1"
        const val compareProfile="forge-native-java-voxel-nonempty-v1"
        const val singletonProfile="forge-native-java-voxel-stock-singleton-identity-v1"
        const val optimizedProfile="forge-native-java-voxel-congruent-ordered-list-v1"
        private val compareOperations=setOf("AND","ONLY_SECOND")
        private val oldNames=listOf("net.minecraft.util.math.shapes.VoxelShapes","net.minecraft.util.math.shapes.VoxelShape",
            "net.minecraft.util.math.shapes.IBooleanFunction","net.minecraft.util.math.AxisAlignedBB")
        private val newNames=listOf("net.minecraft.world.phys.shapes.Shapes","net.minecraft.world.phys.shapes.VoxelShape",
            "net.minecraft.world.phys.shapes.BooleanOp","net.minecraft.world.phys.AABB")
        private val boundsFields=setOf("minX","minY","minZ","maxX","maxY","maxZ")
    }
}
