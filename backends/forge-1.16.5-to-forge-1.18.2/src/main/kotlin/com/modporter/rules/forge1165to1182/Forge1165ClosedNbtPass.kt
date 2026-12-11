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
import javax.lang.model.type.ArrayType
import javax.lang.model.type.DeclaredType
import javax.lang.model.type.TypeKind
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Closed native NBT accesses; never changes a public save boundary. */
internal class Forge1165ClosedNbtPass(private val marker:Path, private val stringsOnly:Boolean, private val nestedOnly:Boolean = false, private val booleansOnly:Boolean = false, private val longsOnly:Boolean = false, private val intArraysOnly:Boolean = false,
    private val mixedPrimitives:Boolean = false, private val mixedTree:Boolean = false, private val floatingOnly:Boolean = false, private val bytesOnly:Boolean = false, private val intKindsOnly:Boolean = false, private val byteLongArraysOnly:Boolean = false, private val shortKindOnly:Boolean = false, private val keyViewOnly:Boolean = false):Pass {
    constructor(marker:Path):this(marker,false)
    init { require(listOf(stringsOnly,nestedOnly,booleansOnly,longsOnly,intArraysOnly,mixedPrimitives,mixedTree,floatingOnly,bytesOnly,intKindsOnly,byteLongArraysOnly,shortKindOnly,keyViewOnly).count { it }<=1) }
    private val nestedStructure get()=nestedOnly || mixedTree
    private val symbolicKinds get()=intKindsOnly || byteLongArraysOnly || shortKindOnly
    private val activeProfile=when {
        keyViewOnly -> keyViewProfile
        shortKindOnly -> shortKindProfile
        byteLongArraysOnly -> byteLongArrayProfile
        intKindsOnly -> intKindsProfile
        bytesOnly -> byteProfile
        floatingOnly -> floatingProfile
        mixedTree -> mixedTreeProfile
        mixedPrimitives -> mixedProfile
        intArraysOnly -> intArrayProfile
        longsOnly -> longProfile
        booleansOnly -> booleanProfile
        nestedOnly -> nestedProfile
        stringsOnly -> stringProfile
        else -> profile
    }
    override val name=when {
        keyViewOnly -> "Forge typed owned Compound NBT live key view"
        shortKindOnly -> "Forge typed owned signed Short NBT and byte kind observation"
        byteLongArraysOnly -> "Forge typed owned ByteArray and LongArray NBT"
        intKindsOnly -> "Forge typed owned integer NBT with exact native kind test"
        bytesOnly -> "Forge typed closed signed Byte NBT"
        floatingOnly -> "Forge typed closed Float and Double NBT"
        mixedTree -> "Forge typed mixed primitive NBT tree"
        mixedPrimitives -> "Forge typed mixed closed primitive NBT"
        intArraysOnly -> "Forge typed closed IntArray NBT"
        longsOnly -> "Forge typed closed Long NBT"
        booleansOnly -> "Forge typed closed Boolean NBT"
        nestedOnly -> "Forge typed closed nested compound NBT"
        stringsOnly -> "Forge typed closed String NBT"
        else -> "Forge typed closed integer and UUID NBT"
    }
    override val order=99
    override val registeredRuleIds=setOf(activeProfile)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val from:Int,val to:Int,val replacement:String)
    private data class Origin(val variable:VariableElement,val method:MethodTree,val edits:MutableList<Edit>) {
        val uses=mutableListOf<String>()
        var escaped=false
    }
    private data class ChildLink(val parent:VariableElement,val child:VariableElement,val key:String)
    private data class Hit(val mark:RuleExecution.Match,val origin:Origin?)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)
    private fun label(m:javax.lang.model.type.TypeMirror?):String? =
        ((m as? DeclaredType)?.asElement() as? TypeElement)?.qualifiedName?.toString() ?:m?.kind?.name
    private fun arrayOfKind(type:javax.lang.model.type.TypeMirror?,kind:TypeKind):Boolean =
        (type as? ArrayType)?.componentType?.kind==kind
    private fun arrayKind(name:String):TypeKind?= when(name) {
        "getIntArray","putIntArray" -> TypeKind.INT
        "getByteArray","putByteArray" -> TypeKind.BYTE
        "getLongArray","putLongArray" -> TypeKind.LONG
        else -> null
    }
    private fun ascent(p:TreePath)=generateSequence(p) { it.parentPath }.map { it.leaf }
    private fun unwrap(path:TreePath):TreePath {
        var p=path
        while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
        return p
    }

    private fun check(source:List<Snapshot>,sdk:Path,old:Boolean,trace:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler()) { "NBT rule needs a full JDK" }
        val d=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(d,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val byUri=source.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,d,listOf("-proc:none","--release",if(old)"8" else "17"),null,source.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==byUri.keys)
            val trees=Trees.instance(task)
            val owner=if(old)oldType else targetType
            val spellings=setOf(owner,owner.substringAfterLast('.'))
            val operations=when {
                keyViewOnly -> keyViewOperations + (if(old) mapOf("keySet" to "getAllKeys") else emptyMap())
                shortKindOnly -> shortKindOperations + (if(old) mapOf("getTagId" to "getTagType") else emptyMap())
                byteLongArraysOnly -> byteLongArrayOperations
                intKindsOnly -> intKindOperations
                bytesOnly -> byteOperations
                floatingOnly -> floatingOperations
                mixedTree -> nestedOperations+stringOperations+longOperations+booleanOperations
                mixedPrimitives -> (if(old)legacyOperations else targetOperations) +
                    stringOperations + longOperations + booleanOperations + intArrayOperations
                intArraysOnly -> intArrayOperations
                longsOnly -> longOperations
                booleansOnly -> booleanOperations
                nestedOnly -> nestedOperations
                stringsOnly -> stringOperations
                old -> legacyOperations
                else -> targetOperations
            }
            val nativeTag=if(old)"net.minecraft.nbt.INBT" else "net.minecraft.nbt.Tag"
            val results=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=byUri.getValue(u.sourceFile.toUri())
                val pos=trees.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                var blocked=u.packageName?.toString()?.let { it=="net.minecraft" || it.startsWith("net.minecraft.") ||
                    it=="java" || it.startsWith("java.") || (symbolicKinds || keyViewOnly) && it=="net" }==true
                val ownTypes=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val accepted=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val kindNodes=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                fun kindCovered(t:Tree) {
                    kindNodes.add(t)
                    if(t is MemberSelectTree)kindCovered(t.expression)
                }
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun edit(t:Tree, expected:Set<String>,replace:String):Edit?=span(t)?.let {
                    if(f.text.substring(it) in expected) Edit(it.first,it.last+1,replace) else null
                }
                fun note(t:Tree)=trace.match(activeProfile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun binary(m:ExecutableElement?,type:String):Boolean {
                    if(m==null || trees.getPath(m)!=null || Modifier.PUBLIC !in m.modifiers || Modifier.STATIC in m.modifiers)return false
                    val o=m.enclosingElement as? TypeElement ?:return false
                    return o.qualifiedName.contentEquals(type) && trees.getPath(o)==null
                }
                fun stockStringSet(type:javax.lang.model.type.TypeMirror?):Boolean {
                    val t=type as? DeclaredType ?:return false
                    val e=t.asElement() as? TypeElement ?:return false
                    return e.qualifiedName.contentEquals("java.util.Set") && trees.getPath(e)==null &&
                        t.typeArguments.singleOrNull()?.let { label(it)==stringType }==true
                }
                fun op(p:TreePath):String? {
                    val m=trees.getElement(p) as? ExecutableElement ?:return null
                    if(!binary(m,owner) || m.kind!=ElementKind.METHOD || m.isVarArgs || m.typeParameters.isNotEmpty())return null
                    val n=operations[m.simpleName.toString()] ?:return null
                    val sig=m.parameters.map { label(it.asType()) }+label(m.returnType)
                    if(n=="getAllKeys" && !stockStringSet(m.returnType))return null
                    val expected=when(n) {
                        "getCompound" -> listOf(stringType,owner)
                        "put" -> listOf(stringType,nativeTag,nativeTag)
                        else -> signatures[n]
                    }
                    arrayKind(n)?.let { kind ->
                        val type=if(n.startsWith("get"))m.returnType else m.parameters.getOrNull(1)?.asType()
                        if(!arrayOfKind(type,kind))return null
                    }
                    return n.takeIf { sig==expected }
                }
                fun literalString(t:Tree?):String?=(t as? LiteralTree)?.value as? String
                fun key(t:ExpressionTree?):String?=literalString(t)?.takeIf { !(stringsOnly || nestedStructure || booleansOnly || longsOnly || intArraysOnly || mixedPrimitives || floatingOnly || bytesOnly || symbolicKinds || keyViewOnly) || fitsModifiedUtf(it) }
                fun invariantKind(path:TreePath,origin:Origin):Int? {
                    val arg=unwrap(path)
                    val fieldPath=if(old)arg else {
                        val cast=arg.leaf as? TypeCastTree ?:return null
                        if(trees.getTypeMirror(arg)?.kind!=TypeKind.INT || cast.type.toString()!="int")return null
                        unwrap(TreePath(arg,cast.expression))
                    }
                    val t=fieldPath.leaf as? MemberSelectTree ?:return null
                    val field=trees.getElement(fieldPath) as? VariableElement ?:return null
                    val qualifier=TreePath(fieldPath,t.expression)
                    val declaring=field.enclosingElement as? TypeElement ?:return null
                    if(trees.getElement(qualifier)!=declaring || trees.getPath(declaring)!=null || trees.getPath(field)!=null)return null
                    val id=Forge1165NbtDiscriminatorPass.authenticatedTagKind(field,old) ?:return null
                    val ids=when {
                        shortKindOnly -> shortKindIds
                        byteLongArraysOnly -> byteLongArrayIds
                        else -> intKindIds
                    }
                    if(id !in ids)return null
                    val r=span(t) ?:return null
                    val raw=f.text.substring(span(t.expression) ?:return null)
                    val choices=if(old) setOf(oldKinds,"Constants.NBT","NBT") else setOf(newKinds)
                    if(raw !in choices || f.text.substring(r)!="$raw.${t.identifier}")return null
                    if(old)origin.edits.add(Edit(r.first,r.last+1,"((int) $newKinds.${t.identifier})"))
                    kindCovered(t)
                    return id
                }
                fun literalUuid(path:TreePath):Boolean {
                    val p=unwrap(path)
                    val node=p.leaf as? NewClassTree ?:return false
                    val ctor=trees.getElement(p) as? ExecutableElement ?:return false
                    return binary(ctor,uuidType) && ctor.kind==ElementKind.CONSTRUCTOR && node.classBody==null &&
                        node.typeArguments.isEmpty() && node.enclosingExpression==null && node.arguments.size==2 &&
                        ctor.parameters.map { it.asType().kind }==listOf(TypeKind.LONG,TypeKind.LONG) &&
                        node.arguments.all { trees.getTypeMirror(TreePath(p,it))?.kind in integerTypes }
                }
                fun nonNullUuid(path:TreePath):Boolean {
                    val p=unwrap(path)
                    if(literalUuid(p))return true
                    val leaf=p.leaf
                    if(leaf !is IdentifierTree && (leaf !is MemberSelectTree ||
                            (leaf.expression as? IdentifierTree)?.name?.contentEquals("this")!=true))return false
                    val v=trees.getElement(p) as? VariableElement ?:return false
                    if(Modifier.FINAL !in v.modifiers || label(v.asType())!=uuidType ||
                        v.kind!=ElementKind.LOCAL_VARIABLE)return false
                    val declaration=trees.getPath(v) ?:return false
                    val init=(declaration.leaf as? VariableTree)?.initializer ?:return false
                    return literalUuid(TreePath(declaration,init))
                }
                fun guarded(p:TreePath,orig:Origin,k:String):Boolean {
                    val use=p.parentPath ?:return false
                    val stmt=when(val t=use.leaf) {
                        is ReturnTree -> use.takeIf { t.expression===p.leaf }
                        is VariableTree -> use.takeIf { t.initializer===p.leaf }
                        is AssignmentTree -> use.parentPath?.takeIf { t.expression===p.leaf &&
                            (it.leaf as? ExpressionStatementTree)?.expression===t }
                        else -> null
                    } ?:return false
                    val enclosing=stmt.parentPath ?:return false
                    val thenPath=if(enclosing.leaf is BlockTree) {
                        if((enclosing.leaf as BlockTree).statements.firstOrNull()!==stmt.leaf)return false
                        enclosing
                    } else stmt
                    val branch=thenPath.parentPath ?:return false
                    val node=branch.leaf as? IfTree ?:return false
                    if(node.thenStatement!==thenPath.leaf)return false
                    val cond=unwrap(TreePath(branch,node.condition))
                    val call=cond.leaf as? MethodInvocationTree ?:return false
                    val select=call.methodSelect as? MemberSelectTree ?:return false
                    return call.typeArguments.isEmpty() && key(call.arguments.singleOrNull())==k &&
                        op(cond)=="hasUUID" && trees.getElement(TreePath(TreePath(cond,select),select.expression))==orig.variable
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
                        val v=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && v.substringAfterLast('.')=="net")blocked=true
                        if(symbolicKinds && old && v.startsWith(oldConstants) &&
                            (t.isStatic || v !in setOf(oldConstants,oldKinds)))blocked=true
                        if(old && !t.isStatic && (v==owner || symbolicKinds && v in setOf(oldConstants,oldKinds))) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(v)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                    }
                    override fun visitNewClass(t:NewClassTree,x:Unit) {
                        val p=currentPath
                        val ctor=trees.getElement(p) as? ExecutableElement
                        val nominal=(ctor?.enclosingElement as? TypeElement)?.qualifiedName?.toString()
                        if(nominal==owner || t.identifier.toString()==owner ||
                            (ctor==null && t.identifier.toString() in spellings && imports.isNotEmpty())) {
                            val matched=note(t)
                            fun fresh():Origin? {
                                if(ctor==null || !binary(ctor,owner) || ctor.kind!=ElementKind.CONSTRUCTOR ||
                                    ctor.parameters.isNotEmpty() || t.arguments.isNotEmpty() || t.classBody!=null ||
                                    t.enclosingExpression!=null || t.typeArguments.isNotEmpty())return null
                                val parent=p.parentPath ?:return null
                                val decl=parent.leaf as? VariableTree ?:return null
                                val v=trees.getElement(parent) as? VariableElement ?:return null
                                if(decl.initializer!==t || v.kind!=ElementKind.LOCAL_VARIABLE || label(v.asType())!=owner)return null
                                val method=ascent(parent).filterIsInstance<MethodTree>().firstOrNull() ?:return null
                                val edits=if(!old) emptyList() else listOf(
                                    edit(decl.type,spellings,targetType) ?:return null,
                                    edit(t.identifier,spellings,targetType) ?:return null,
                                )
                                ownTypes.add(decl.type);ownTypes.add(t.identifier)
                                return Origin(v,method,edits.toMutableList())
                            }
                            hits.add(Hit(matched,fresh()))
                        }
                        super.visitNewClass(t,x)
                    }
                }.scan(u,Unit)
                val locals=hits.mapNotNull { h->h.origin?.let { it.variable to it } }.toMap()
                val parents=linkedSetOf<VariableElement>()
                val primitiveLocals=linkedSetOf<VariableElement>()
                val links=mutableListOf<ChildLink>()
                fun sameMethod(p:TreePath,o:Origin):Boolean =
                    ascent(p).filter { it is LambdaExpressionTree || it is ClassTree || it is MethodTree }.firstOrNull()===o.method
                fun childArgument(p:TreePath,o:Origin):Boolean {
                    if(!sameMethod(p,o))return false
                    val callPath=p.parentPath?:return false
                    val call=callPath.leaf as? MethodInvocationTree ?:return false
                    val select=call.methodSelect as? MemberSelectTree ?:return false
                    if(op(callPath)!="put" || call.typeArguments.isNotEmpty() || call.arguments.size!=2 ||
                        call.arguments[1]!==p.leaf)return false
                    val enclosing=callPath.parentPath?.leaf as? ExpressionStatementTree ?:return false
                    if(enclosing.expression!==call || select.expression !is IdentifierTree)return false
                    val rx=TreePath(TreePath(callPath,select),select.expression)
                    val parent=locals[trees.getElement(rx)] ?:return false
                    if(parent===o || parent.method!==o.method)return false
                    val k=key(call.arguments[0])?:return false
                    o.uses.add("child:"+locals.keys.indexOf(parent.variable)+":"+k)
                    return true
                }
                fun nestedAccess(callPath:TreePath):String? {
                    val sel=callPath.parentPath?:return null
                    val use=sel.leaf as? MemberSelectTree ?:return null
                    val outer=sel.parentPath?:return null
                    val call=outer.leaf as? MethodInvocationTree ?:return null
                    if(use.expression!==callPath.leaf || call.methodSelect!==use || call.typeArguments.isNotEmpty())return null
                    val name=op(outer) ?:return null
                    if(name !in (if(mixedTree)treeChildOperations else nestedIntOperations))return null
                    val k=key(call.arguments.firstOrNull())?:return null
                    val primitive=when(name) {
                        "putInt" -> TypeKind.INT
                        "putLong" -> TypeKind.LONG
                        "putBoolean" -> TypeKind.BOOLEAN
                        else -> null
                    }
                    if(primitive!=null && trees.getTypeMirror(TreePath(outer,call.arguments[1]))?.kind!=primitive)return null
                    if(name=="putString" && literalString(unwrap(TreePath(outer,call.arguments[1])).leaf)?.let(::fitsModifiedUtf)!=true)
                        return null
                    val id=if(name=="contains")
                        ((call.arguments[1] as? LiteralTree)?.value as? Int)?.takeIf { it in treeTagIds } ?:return null
                    else null
                    accepted.add(call)
                    return if(id==null) "$name:$k" else "$name:$k:$id"
                }
                data class ArrayOrigin(val source:Origin,val ordinal:Int)
                val arrayLocals=linkedMapOf<VariableElement,ArrayOrigin>()
                data class ViewOrigin(val source:Origin,val ordinal:Int)
                val viewLocals=linkedMapOf<VariableElement,ViewOrigin>()
                fun full(p:TreePath):TreePath {
                    var x=p
                    while((x.parentPath?.leaf as? ParenthesizedTree)?.expression===x.leaf)x=x.parentPath
                    return x
                }
                fun observeViewMethod(p:TreePath,o:Origin):String? {
                    if(!sameMethod(p,o))return null
                    val sel=p.parentPath ?:return null
                    val s=sel.leaf as? MemberSelectTree ?:return null
                    val outer=sel.parentPath ?:return null
                    val call=outer.leaf as? MethodInvocationTree ?:return null
                    if(s.expression!==p.leaf || call.methodSelect!==s || call.typeArguments.isNotEmpty() ||
                        !stockStringSet(trees.getTypeMirror(p)))return null
                    val m=trees.getElement(sel) as? ExecutableElement ?:return null
                    if(!binary(m,"java.util.Set") || m.kind!=ElementKind.METHOD || m.isVarArgs ||
                        m.typeParameters.isNotEmpty())return null
                    val sig=m.parameters.map { label(it.asType()) }+label(m.returnType)
                    return when(val name=m.simpleName.toString()) {
                        "size" -> name.takeIf { sig==listOf("INT") && call.arguments.isEmpty() }
                        "isEmpty" -> name.takeIf { sig==listOf("BOOLEAN") && call.arguments.isEmpty() }
                        "clear" -> name.takeIf { sig==listOf("VOID") && call.arguments.isEmpty() }
                        "contains","remove" -> {
                            if(sig!=listOf("java.lang.Object","BOOLEAN"))return null
                            "$name:"+ (key(call.arguments.singleOrNull()) ?: return null)
                        }
                        else -> null
                    }
                }
                fun observeView(path:TreePath,o:Origin):String? {
                    val p=full(path)
                    observeViewMethod(p,o)?.let { return "direct:$it" }
                    val next=p.parentPath ?:return null
                    val d=next.leaf as? VariableTree ?:return null
                    val v=trees.getElement(next) as? VariableElement ?:return null
                    if(d.initializer!==p.leaf || v.kind!=ElementKind.LOCAL_VARIABLE ||
                        Modifier.FINAL !in v.modifiers || !stockStringSet(v.asType()) || !sameMethod(next,o))return null
                    val ordinal=viewLocals.size
                    viewLocals[v]=ViewOrigin(o,ordinal)
                    return "alias:$ordinal"
                }
                fun observeArray(path:TreePath,o:Origin,kind:TypeKind):String? {
                    val p=full(path)
                    val next=p.parentPath ?:return null
                    val field=next.leaf as? MemberSelectTree
                    if(field!=null && field.expression===p.leaf && field.identifier.contentEquals("length") &&
                        trees.getTypeMirror(next)?.kind==TypeKind.INT)return "length"
                    val d=next.leaf as? VariableTree ?:return null
                    val v=trees.getElement(next) as? VariableElement ?:return null
                    if(d.initializer!==p.leaf || v.kind!=ElementKind.LOCAL_VARIABLE ||
                        !arrayOfKind(v.asType(),kind) || !sameMethod(next,o))return null
                    val index=arrayLocals.size
                    arrayLocals[v]=ArrayOrigin(o,index)
                    return "alias:$index"
                }
                fun boundedIndex(path:TreePath,v:VariableElement,n:Int):Boolean {
                    var child=path
                    var p=child.parentPath
                    while(p!=null) {
                        val branch=p.leaf as? IfTree
                        if(branch!=null && branch.thenStatement===child.leaf) {
                            val cond=unwrap(TreePath(p,branch.condition))
                            val cmp=cond.leaf as? BinaryTree
                            if(cmp!=null && cmp.kind==Tree.Kind.GREATER_THAN) {
                                val lhs=unwrap(TreePath(cond,cmp.leftOperand))
                                val field=lhs.leaf as? MemberSelectTree
                                val floor=(unwrap(TreePath(cond,cmp.rightOperand)).leaf as? LiteralTree)?.value as? Int
                                if(field!=null && field.identifier.contentEquals("length") && floor!=null && floor>=n &&
                                    trees.getElement(unwrap(TreePath(lhs,field.expression)))==v)return true
                            }
                        }
                        if(p.leaf is LambdaExpressionTree || p.leaf is ClassTree || p.leaf is MethodTree)return false
                        child=p
                        p=p.parentPath
                    }
                    return false
                }
                object:TreePathScanner<Unit,Unit>() {
                    fun checkType(p:TreePath) {
                        val t=trees.getElement(p) as? TypeElement ?:return
                        if(old && t.qualifiedName.contentEquals(owner) && p.leaf !in ownTypes)blocked=true
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {}
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) {
                        checkType(currentPath)
                        super.visitMemberSelect(t,x)
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) {
                        val p=currentPath
                        checkType(p)
                        val variable=trees.getElement(p)
                        val view=if(keyViewOnly)viewLocals[variable] else null
                        if(view!=null) {
                            val proof=observeViewMethod(full(p),view.source)
                            if(proof==null)view.source.escaped=true
                            else view.source.uses.add("view:${view.ordinal}:$proof")
                        }
                        val intAlias=if(intArraysOnly || mixedPrimitives || byteLongArraysOnly)arrayLocals[variable] else null
                        if(intAlias!=null) {
                            val wrap=full(p)
                            val next=wrap.parentPath
                            val ts=next?.leaf
                            val proof=when {
                                !sameMethod(p,intAlias.source) -> null
                                ts is MemberSelectTree && ts.expression===wrap.leaf && ts.identifier.contentEquals("length") &&
                                    trees.getTypeMirror(next)?.kind==TypeKind.INT -> "length"
                                ts is ArrayAccessTree && ts.expression===wrap.leaf -> {
                                    val index=(unwrap(TreePath(next,ts.index)).leaf as? LiteralTree)?.value as? Int
                                    if(index!=null && index>=0 && boundedIndex(next,requireNotNull(variable) as VariableElement,index))"index:$index" else null
                                }
                                else -> null
                            }
                            if(proof==null)intAlias.source.escaped=true
                            else intAlias.source.uses.add("array:${intAlias.ordinal}:$proof")
                        }
                        val o=locals[variable]
                        if(o!=null) {
                            fun observe():Boolean {
                                if(nestedStructure && childArgument(p,o))return true
                                if(ascent(p).takeWhile { it!==o.method }.any { it is LambdaExpressionTree || it is ClassTree || it is MethodTree })return false
                                val sel=p.parentPath ?:return false
                                val s=sel.leaf as? MemberSelectTree ?:return false
                                val target=sel.parentPath ?:return false
                                val call=target.leaf as? MethodInvocationTree ?:return false
                                if(s.expression!==t || call.methodSelect!==s || call.typeArguments.isNotEmpty())return false
                                val after=op(target) ?:return false
                                val k=if(after=="getAllKeys") "" else key(call.arguments.firstOrNull()) ?:return false
                                var useFingerprint=after+":"+k
                                when(after) {
                                    "getAllKeys" -> useFingerprint+=":"+(observeView(target,o) ?:return false)
                                    "getIntArray","getByteArray","getLongArray" -> useFingerprint+=":"+
                                        (observeArray(target,o,requireNotNull(arrayKind(after))) ?:return false)
                                    "putIntArray","putByteArray","putLongArray" -> {
                                        val arrayPath=unwrap(TreePath(target,call.arguments[1]))
                                        val a=arrayPath.leaf as? NewArrayTree ?:return false
                                        val xs=a.initializers ?:return false
                                        val elementKind=requireNotNull(arrayKind(after))
                                        if(!arrayOfKind(trees.getTypeMirror(arrayPath),elementKind) || a.dimensions.isNotEmpty() ||
                                            xs.any { v ->
                                                val actual=trees.getTypeMirror(TreePath(arrayPath,v))?.kind
                                                if (elementKind==TypeKind.BYTE) actual!=TypeKind.BYTE
                                                else actual !in integerTypes || elementKind==TypeKind.INT && actual==TypeKind.LONG
                                            })return false
                                        useFingerprint+=":${xs.size}"
                                    }
                                    "put" -> {
                                        val statementPath=target.parentPath ?:return false
                                        val stmt=statementPath.leaf as? ExpressionStatementTree ?:return false
                                        if(mixedTree && statementPath.parentPath?.leaf!==o.method.body)return false
                                        if(stmt.expression!==call || call.arguments[1] !is IdentifierTree)return false
                                        val child=locals[trees.getElement(TreePath(target,call.arguments[1]))] ?:return false
                                        if(child===o || child.method!==o.method)return false
                                        parents.add(o.variable)
                                        links.add(ChildLink(o.variable,child.variable,k))
                                        useFingerprint+=":"+locals.keys.indexOf(child.variable)
                                    }
                                    "getCompound" -> {
                                        useFingerprint+=":"+(nestedAccess(target) ?:return false)
                                        parents.add(o.variable)
                                    }
                                    "putString" -> {
                                        val value=literalString(unwrap(TreePath(target,call.arguments[1])).leaf) ?:return false
                                        if(!fitsModifiedUtf(value))return false
                                    }
                                    "contains" -> {
                                        val id=if(symbolicKinds && !((byteLongArraysOnly || shortKindOnly) && call.arguments[1] is LiteralTree))
                                            invariantKind(TreePath(target,call.arguments[1]),o) ?:return false
                                            else (call.arguments[1] as? LiteralTree)?.value as? Int ?:return false
                                        if(shortKindOnly) {
                                            if(id !in shortKindIds)return false
                                            useFingerprint+=":$id"
                                        } else if(byteLongArraysOnly) {
                                            if (id !in byteLongArrayIds) return false
                                            useFingerprint+=":$id"
                                        } else if(intKindsOnly) {
                                            useFingerprint+=":$id"
                                        } else if(mixedTree) {
                                            if(id !in treeTagIds)return false
                                            useFingerprint+=":$id"
                                        } else if(mixedPrimitives) {
                                            if(id !in mixedTagIds)return false
                                            useFingerprint+=":$id"
                                        } else if(bytesOnly) {
                                            if(id !in setOf(1,99))return false
                                            useFingerprint+=":$id"
                                        } else if(floatingOnly) {
                                            if(id !in floatingTagIds)return false
                                            useFingerprint+=":$id"
                                        } else if(id!=(if(intArraysOnly)11 else if(longsOnly)4 else if(booleansOnly)1 else 8))return false
                                    }
                                    "putFloat", "putDouble" -> {
                                        val expected=if(after=="putFloat") TypeKind.FLOAT else TypeKind.DOUBLE
                                        if(trees.getTypeMirror(TreePath(target,call.arguments[1]))?.kind!=expected)return false
                                    }
                                    "putShort" -> if(trees.getTypeMirror(TreePath(target,call.arguments[1]))?.kind!=TypeKind.SHORT)return false
                                    "putLong" -> if(trees.getTypeMirror(TreePath(target,call.arguments[1]))?.kind!=TypeKind.LONG)return false
                                    "putByte" -> if(trees.getTypeMirror(TreePath(target,call.arguments[1]))?.kind!=TypeKind.BYTE)return false
                                    "putBoolean" -> if(trees.getTypeMirror(TreePath(target,call.arguments[1]))?.kind!=TypeKind.BOOLEAN)return false
                                    "putInt" -> {
                                        if(trees.getTypeMirror(TreePath(target,call.arguments[1]))?.kind!=TypeKind.INT)return false
                                        if(nestedOnly)primitiveLocals.add(o.variable)
                                    }
                                    "getInt" -> if(nestedOnly)primitiveLocals.add(o.variable)
                                    "putUUID" -> if(!nonNullUuid(TreePath(target,call.arguments[1])))return false
                                    "getUUID" -> if(!guarded(target,o,k))return false
                                }
                                val before=s.identifier.toString()
                                if(old && before!=after) {
                                    val r=span(s) ?:return false
                                    if(!f.text.substring(r).endsWith("."+before))return false
                                    o.edits.add(Edit(r.last+1-before.length,r.last+1,after))
                                }
                                o.uses.add(useFingerprint)
                                accepted.add(call)
                                return true
                            }
                            if(!observe())o.escaped=true
                        }
                        super.visitIdentifier(t,x)
                    }
                }.scan(u,Unit)
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        if(op(currentPath)!=null && t !in accepted)hits.add(Hit(note(t),null))
                        super.visitMethodInvocation(t,x)
                    }
                }.scan(u,Unit)
                if(symbolicKinds) object:TreePathScanner<Unit,Unit>() {
                    override fun visitImport(t:ImportTree,x:Unit) {}
                    private fun check(p:TreePath) {
                        val resolved=trees.getElement(p)
                        val q=when(resolved) {
                            is TypeElement -> resolved.qualifiedName.toString()
                            is VariableElement -> (resolved.enclosingElement as? TypeElement)?.qualifiedName?.toString()
                            else -> null
                        }
                        val owners=if(old)setOf(oldConstants,oldKinds)else setOf(newKinds)
                        if(q in owners && p.leaf !in kindNodes)blocked=true
                    }
                    override fun visitIdentifier(t:IdentifierTree,x:Unit) { check(currentPath);super.visitIdentifier(t,x) }
                    override fun visitMemberSelect(t:MemberSelectTree,x:Unit) { check(currentPath);super.visitMemberSelect(t,x) }
                }.scan(u,Unit)
                if(nestedStructure && hits.isNotEmpty()) {
                    val children=links.map { it.child }.toSet()
                    // Only a two-tier shape graph. No shared or repeated insertions, rebinding or cycles.
                    // The legacy nested-only selector also excludes parent primitive data.
                    if(parents.isEmpty() || links.size!=children.size || links.map { it.parent to it.key }.toSet().size!=links.size ||
                        parents.any { it in children || !mixedTree && it in primitiveLocals } ||
                        locals.keys.any { it !in parents && it !in children })blocked=true
                }
                results[f.file]=Result(hits,imports,blocked)
            }
            return results to d.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production NBT source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production NBT source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "NBT cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }






    private fun run(projectDir:Path,write:Boolean):PassResult {
        return try {
            val raw=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val values=raw.removeSuffix("\n").split('\n')
            require(values.size==3 && values[0]==activeProfile) { "Expected the selected closed native NBT profile plus two pinned SDKs" }
            val a=Path.of(values[1]);val b=Path.of(values[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(a,b)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if(before.isEmpty())return PassResult(name,emptyList())
            val trace=RuleExecution()
            val (old,valid)=check(before,a,true,trace)
            val hits=old.values.flatMap { it.hits }
            fun held(reason:String):PassResult {
                hits.forEach { it.mark.refuse(reason) }
                return trace.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if(hits.isEmpty())return PassResult(name,emptyList())
            if(!valid || old.values.any { it.blocked } || hits.any { it.origin?.let { c->
                c.escaped || c.uses.isEmpty() || keyViewOnly && c.uses.none { u->
                    u.startsWith("getAllKeys::direct:") || u.startsWith("view:")
                }
            }!=false })
                return held(when {
                    keyViewOnly -> "NBT key view requires a fresh owned native compound and order-independent Set operations; iterators, aliases that escape and borrowed tags remain untouched"
                    shortKindOnly -> "Signed Short NBT requires a fresh native compound, primitive short writes, literal keys, and exact kind tests; borrowed tags remain untouched"
                    byteLongArraysOnly -> "ByteArray/LongArray NBT requires fresh arrays and compound, exact native kind, and nonescaping bounded reads"
                    intKindsOnly -> "Integer NBT kind composition requires a fresh native compound, literal keys and exact type-qualified discriminator; borrowed tags remain untouched"
                    bytesOnly -> "Signed Byte NBT requires a fresh native local, literal Modified UTF keys, primitive byte writes and byte or numeric containment; escaping compounds and mixed shapes are held"
                    floatingOnly -> "Floating NBT requires a fresh native local, literal Modified UTF keys, exact primitive Float or Double writes and Float, Double or numeric containment; escaping compounds are held"
                    mixedTree -> "Mixed NBT trees require owned two-tier compounds, literal Modified UTF keys, single attachment and immediate typed child observations"
                    mixedPrimitives -> "Mixed NBT requires one closed native compound graph of primitive operations, exact tag IDs, literal Modified UTF keys, guarded UUID and bounded nonescaping array access"
                    intArraysOnly -> "IntArray NBT requires fresh compound and array values, literal keys, no array escape and explicit bounds before indexed access"
                    longsOnly -> "Long NBT requires a fresh native local, bounded literal key, primitive signed long writes and exact Long tag containment"
                    booleansOnly -> "Boolean NBT requires a fresh native local, bounded literal key, primitive Boolean writes and exact Byte tags for contains"
                    nestedOnly -> "Nested NBT requires fresh locals in a closed two-tier compound graph and immediate primitive child observations"
                    stringsOnly -> "String NBT requires a fresh native local, literal Modified UTF keys/values and, for contains, the exact String tag type"
                    else -> "NBT requires a fresh native local, literal keys, proven nonnull UUID writes and same-key hasUUID guards on reads"
                })
            val output=before.map { f->
                val group=old.getValue(f.file)
                val tags=group.hits.map { requireNotNull(it.origin) }
                val imports=if(tags.isEmpty())emptyList() else group.imports
                val edits=(imports+tags.flatMap { it.edits }).distinct().sortedByDescending { it.from }
                require(edits.zipWithNext().all { (x,y)->y.to<=x.from }) { "Overlapping NBT source edits" }
                f.copy(text=edits.fold(f.text) { s,e->s.replaceRange(e.from,e.to,e.replacement) })
            }
            val (now,targetValid)=check(output,b,false,RuleExecution())
            fun sig(r:Result)=r.hits.map { h->h.origin?.uses?.toList() }
            if(!targetValid || now.values.any { g->g.blocked || g.hits.any { it.origin?.escaped!=false } } ||
                old.any { (p,s)->sig(s)!=sig(now.getValue(p)) })
                return held("Target NBT operations or guard did not rebind to the exact native methods")
            val plans=before.zip(output).filter { (x,y)->x.text!=y.text }
                .map { (x,y)->Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(cohort(root)==before && Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==raw) {
                    "NBT input drift after verification"
                }
            }
            verify()
            val io=if(write)Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            old.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.mark.accept() }
            trace.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,when {
                    keyViewOnly -> "Rebind closed native compound key operations without copying or sorting the live Set"
                    shortKindOnly -> "Rebind owned Short NBT and exact discriminator with the original byte result"
                    byteLongArraysOnly -> "Rebind owned ByteArray/LongArray NBT and exact kind without copying its backing arrays"
                    intKindsOnly -> "Rebind owned integer compound and exact native discriminator in one transaction"
                    bytesOnly -> "Remap closed signed Byte NBT while retaining native tag type and signed payload"
                    floatingOnly -> "Remap closed native Float and Double NBT without changing primitive widths, native conversion or persistence"
                    mixedTree -> "Move a closed mixed NBT tree while preserving native attachment, detached defaults and typed parent/child data"
                    mixedPrimitives -> "Atomically move mixed primitive NBT operations while preserving typed keys, guarded UUIDs and live arrays"
                    intArraysOnly -> "Remap closed native IntArray NBT without replacing live backing arrays or changing tag type"
                    longsOnly -> "Remap exact closed native signed Long NBT without narrowing or changing the Long tag"
                    booleansOnly -> "Remap exact closed native Boolean NBT with Byte encoding"
                    nestedOnly -> "Remap closed stock nested compound references without changing attachment or detachment"
                    stringsOnly -> "Remap exact closed native String NBT"
                    else -> "Remap exact closed native integer and UUID NBT"
                },it.before,it.after,Confidence.HIGH,activeProfile)
            },errors=io.errors))
        } catch(e:Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "NBT source proof failed"))
        }
    }

    companion object {
        const val keyViewProfile="forge-native-java-owned-nbt-key-view-v1"
        private val keyViewOperations=listOf("putInt","getInt","getAllKeys").associateWith { it }
        const val shortKindProfile="forge-native-java-owned-short-nbt-kind-v1"
        private val shortKindIds=setOf(2,99)
        private val shortKindOperations=listOf("putShort","getShort","getTagType","contains").associateWith { it }
        const val byteLongArrayProfile="forge-native-java-owned-byte-long-nbt-arrays-v1"
        private val byteLongArrayIds=setOf(7,12)
        private val byteLongArrayOperations=listOf("putByteArray","getByteArray","putLongArray","getLongArray","contains").associateWith { it }
        const val intKindsProfile="forge-native-java-owned-int-nbt-discriminator-v1"
        private const val oldConstants="net.minecraftforge.common.util.Constants"
        private const val oldKinds="$oldConstants.NBT"
        private const val newKinds="net.minecraft.nbt.Tag"
        private val intKindIds=setOf(3,10,99)
        private val intKindOperations=listOf("putInt","getInt","contains").associateWith { it }
        const val floatingProfile="forge-native-java-closed-nbt-floating-v1"
        private val floatingTagIds=setOf(5,6,99)
        const val mixedTreeProfile="forge-native-java-closed-nbt-mixed-tree-v1"
        private val treeTagIds=setOf(1,3,4,8,10)
        private val nestedIntOperations=setOf("putInt","getInt")
        private val treeChildOperations=nestedIntOperations+setOf("putBoolean","getBoolean","putString","getString","putLong","getLong","contains")
        const val mixedProfile="forge-native-java-closed-nbt-mixed-primitives-v1"
        private val mixedTagIds=setOf(1,3,4,8,11)
        const val profile="forge-native-java-closed-nbt-int-uuid-v1"
        const val stringProfile="forge-native-java-closed-nbt-string-v1"
        const val longProfile="forge-native-java-closed-nbt-long-v1"
        const val intArrayProfile="forge-native-java-closed-nbt-int-array-v1"
        const val byteProfile="forge-native-java-closed-nbt-byte-v1"
        const val booleanProfile="forge-native-java-closed-nbt-boolean-v1"
        const val nestedProfile="forge-native-java-closed-nbt-nested-v1"

        private fun fitsModifiedUtf(value:String):Boolean {
            var size=0
            for(unit in value) {
                // DataOutput.writeUTF counts UTF-16 code units; NUL is two bytes and each surrogate three.
                size+=when(unit.code) {
                    in 1..0x7F -> 1
                    in 0..0x7FF -> 2
                    else -> 3
                }
                if(size>65535)return false
            }
            return true
        }

        private const val oldType="net.minecraft.nbt.CompoundNBT"
        private const val targetType="net.minecraft.nbt.CompoundTag"
        private const val uuidType="java.util.UUID"
        private const val stringType="java.lang.String"
        private val targetOperations=listOf("putInt","getInt","putUUID","getUUID","hasUUID").associateWith { it }
        private val stringOperations=listOf("putString","getString","contains").associateWith { it }
        private val intArrayOperations=listOf("putIntArray","getIntArray","contains").associateWith { it }
        private val byteOperations=listOf("putByte","getByte","contains").associateWith { it }
        private val floatingOperations=listOf("putFloat","getFloat","putDouble","getDouble","contains").associateWith { it }
        private val longOperations=listOf("putLong","getLong","contains").associateWith { it }
        private val booleanOperations=listOf("putBoolean","getBoolean","contains").associateWith { it }
        private val nestedOperations=listOf("put","getCompound","putInt","getInt").associateWith { it }
        private val legacyOperations=targetOperations+mapOf("putUniqueId" to "putUUID","getUniqueId" to "getUUID","hasUniqueId" to "hasUUID")
        private val signatures=mapOf(
            "getAllKeys" to listOf("java.util.Set"),
            "putShort" to listOf(stringType,"SHORT","VOID"),
            "getShort" to listOf(stringType,"SHORT"),
            "getTagType" to listOf(stringType,"BYTE"),
            "putByte" to listOf(stringType,"BYTE","VOID"),
            "getByte" to listOf(stringType,"BYTE"),
            "putFloat" to listOf(stringType,"FLOAT","VOID"),
            "getFloat" to listOf(stringType,"FLOAT"),
            "putDouble" to listOf(stringType,"DOUBLE","VOID"),
            "getDouble" to listOf(stringType,"DOUBLE"),
            "putByteArray" to listOf(stringType,"ARRAY","VOID"),
            "getByteArray" to listOf(stringType,"ARRAY"),
            "putLongArray" to listOf(stringType,"ARRAY","VOID"),
            "getLongArray" to listOf(stringType,"ARRAY"),
            "putIntArray" to listOf(stringType,"ARRAY","VOID"),
            "getIntArray" to listOf(stringType,"ARRAY"),
            "putLong" to listOf(stringType,"LONG","VOID"),
            "getLong" to listOf(stringType,"LONG"),
            "putBoolean" to listOf(stringType,"BOOLEAN","VOID"),
            "getBoolean" to listOf(stringType,"BOOLEAN"),
            "putString" to listOf(stringType,stringType,"VOID"),
            "getString" to listOf(stringType,stringType),
            "contains" to listOf(stringType,"INT","BOOLEAN"),
            "putInt" to listOf(stringType,"INT","VOID"),
            "getInt" to listOf(stringType,"INT"),
            "putUUID" to listOf(stringType,uuidType,"VOID"),
            "getUUID" to listOf(stringType,uuidType),
            "hasUUID" to listOf(stringType,"BOOLEAN"),
        )
        private val integerTypes=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG)
    }
}
