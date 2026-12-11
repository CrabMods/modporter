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

/** Rebind closed native ItemStack tag comparison, retaining Forge capability policy. */
internal class Forge1165ItemTagMatchPass(private val marker:Path, private val fullStack:Boolean=false, private val remainderOnly:Boolean=false, private val damageOnly:Boolean=false):Pass {
    private val selectedProfile=if(damageOnly)damageProfile else if(remainderOnly)remainderProfile else if(fullStack)fullProfile else profile
    private val targetOperation=if(fullStack)"matches" else "tagMatches"
    private val legacyOperation=if(fullStack)"areItemStacksEqual" else "areItemStackTagsEqual"
    override val name=if(damageOnly)"Forge typed owned native item durability" else if(remainderOnly)"Forge typed stock stack remainder" else if(fullStack)"Forge typed native complete stack matching" else "Forge typed native stack tag matching"
    override val order=99
    override val registeredRuleIds=setOf(selectedProfile)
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
            val stackName=if(old)"net.minecraft.item.ItemStack" else destStack
            val itemsName=if(old)"net.minecraft.item.Items" else destItems
            val itemName=if(old)"net.minecraft.item.Item" else "net.minecraft.world.item.Item"
            val likeName=if(old)"net.minecraft.util.IItemProvider" else "net.minecraft.world.level.ItemLike"
            val stack=requireNotNull(task.elements.getTypeElement(stackName))
            val items=requireNotNull(task.elements.getTypeElement(itemsName))
            val item=requireNotNull(task.elements.getTypeElement(itemName))
            val like=requireNotNull(task.elements.getTypeElement(likeName))
            val forgeStack=if(remainderOnly)requireNotNull(task.elements.getTypeElement("net.minecraftforge.common.extensions.IForgeItemStack"))else null
            require(forgeStack==null || (forgeStack.kind==ElementKind.INTERFACE && tr.getPath(forgeStack)==null &&
                task.types.isSubtype(stack.asType(),forgeStack.asType())))
            val legacyDamage=old && stack.enclosedElements.any { it.simpleName.contentEquals("setDamage") }
            val setDamage=if(legacyDamage)"setDamage" else "setDamageValue"
            val getDamage=if(legacyDamage)"getDamage" else "getDamageValue"
            val damageable=if(legacyDamage)"isDamageable" else "isDamageableItem"
            val damageOps=mapOf(setDamage to "setDamageValue",getDamage to "getDamageValue",damageable to "isDamageableItem",
                "getMaxDamage" to "getMaxDamage","isDamaged" to "isDamaged","hasTag" to "hasTag")
            val roles=setOf(stack,items,item,like)
            require(roles.all { tr.getPath(it)==null } && Modifier.FINAL in stack.modifiers &&
                task.types.isSubtype(item.asType(),like.asType()))
            val operation=if(old && stack.enclosedElements.any { it.simpleName.contentEquals(legacyOperation) })
                legacyOperation else targetOperation
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                data class Fact(val kind:String,val nodes:List<Tree>,val edits:List<Edit>)
                val locals=linkedMapOf<VariableElement,Pair<Fact,MethodTree>>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                fun range(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(selectedProfile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun unwrap(t:TreePath):TreePath {
                    var p=t
                    while(p.leaf is ParenthesizedTree)p=TreePath(p,(p.leaf as ParenthesizedTree).expression)
                    return p
                }
                fun namesOf(t:TypeElement)=setOf(t.qualifiedName.toString(),t.simpleName.toString())
                fun edit(t:Tree,oldSpelling:Set<String>,replacement:String):Edit?=range(t)?.let {
                    if(f.text.substring(it) in oldSpelling)Edit(it.first,it.last+1,replacement)else null
                }
                fun field(p:TreePath, owner:TypeElement, type:TypeElement, allowedNames:Set<String>,
                          destination:String):Fact? {
                    val t=p.leaf as? MemberSelectTree ?:return null
                    val e=tr.getElement(p) as? VariableElement ?:return null
                    val key=t.identifier.toString()
                    if(tr.getElement(TreePath(p,t.expression))!=owner || e.enclosingElement!=owner ||
                        e.kind!=ElementKind.FIELD || key !in allowedNames || !e.simpleName.contentEquals(key) ||
                        !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) ||
                        !task.types.isSameType(e.asType(),type.asType()))return null
                    val rename=edit(t,namesOf(owner).map { "$it.$key" }.toSet(),"$destination.$key") ?:return null
                    return Fact(key,listOf(t,t.expression),listOf(rename))
                }
                fun input(p0:TreePath):Fact? {
                    val p=unwrap(p0)
                    if(p.leaf is MemberSelectTree)return if(damageOnly)null else field(p,stack,stack,setOf("EMPTY"),destStack)
                    val c=p.leaf as? NewClassTree ?:return null
                    val e=tr.getElement(p) as? ExecutableElement ?:return null
                    val params=e.parameters.map { it.asType() }
                    if(e.enclosingElement!=stack || e.kind!=ElementKind.CONSTRUCTOR || Modifier.PUBLIC !in e.modifiers ||
                        c.classBody!=null || c.enclosingExpression!=null || c.typeArguments.isNotEmpty() ||
                        c.arguments.size !in 1..2 || params.size!=c.arguments.size ||
                        !task.types.isSameType(params[0],like.asType()) ||
                        (params.size==2 && (params[1].kind!=TypeKind.INT ||
                            tr.getTypeMirror(TreePath(p,c.arguments[1]))?.kind !in integers)))return null
                    val stock=field(unwrap(TreePath(p,c.arguments[0])),items,item,if(damageOnly)damageItems else if(remainderOnly)remainderItems else if(fullStack)fullItems else stockItems,destItems) ?:return null
                    if(remainderOnly && c.arguments.size==2 && ((c.arguments[1] as? LiteralTree)?.value as? Int)?.let { it in 1..65 } !=true)return null
                    if(damageOnly && c.arguments.size==2 && ((c.arguments[1] as? LiteralTree)?.value as? Int)?.let { it in 1..2 }!=true)return null
                    val rename=edit(c.identifier,namesOf(stack),destStack) ?:return null
                    return Fact("stock:${stock.kind}:${params.size}",stock.nodes+listOf(c.identifier),stock.edits+rename)
                }
                fun scope(p:TreePath):MethodTree? {
                    var q=p.parentPath
                    while(q!=null) {
                        when(val t=q.leaf) {
                            is MethodTree->return t
                            is LambdaExpressionTree,is ClassTree->return null
                        }
                        q=q.parentPath
                    }
                    return null
                }
                fun terminal(p:TreePath):Fact? {
                    val parent=p.parentPath ?:return null
                    val m=parent.leaf as? MemberSelectTree
                    if(m!=null) {
                        val inv=parent.parentPath?.leaf as? MethodInvocationTree ?:return null
                        val e=tr.getElement(parent) as? ExecutableElement ?:return null
                        if(m.expression!==p.leaf || inv.methodSelect!==m || inv.arguments.isNotEmpty() || inv.typeArguments.isNotEmpty() ||
                            e.enclosingElement!=stack || tr.getPath(e)!=null || e.parameters.isNotEmpty() ||
                            Modifier.PUBLIC !in e.modifiers || Modifier.STATIC in e.modifiers)return null
                        val s=e.simpleName.toString()
                        if(s=="getCount" && e.returnType.kind==TypeKind.INT ||
                            s in setOf("isEmpty","hasTag") && e.returnType.kind==TypeKind.BOOLEAN)
                            return Fact("scalar:"+s,emptyList(),emptyList())
                        return null
                    }
                    val op=parent.leaf as? BinaryTree ?:return null
                    if(op.kind !in setOf(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO))return null
                    val other=when {
                        op.leftOperand===p.leaf->op.rightOperand
                        op.rightOperand===p.leaf->op.leftOperand
                        else->return null
                    }
                    val s=field(unwrap(TreePath(parent,other)),stack,stack,setOf("EMPTY"),destStack) ?:return null
                    return s.copy(kind="empty-identity:"+op.kind.name+":"+(op.leftOperand===p.leaf))
                }
                fun damageTerm(p:TreePath,owner:VariableElement?):Boolean {
                    val q=unwrap(p);val t=q.leaf
                    if(tr.getTypeMirror(q)?.kind!=TypeKind.INT)return false
                    if((t as? LiteralTree)?.value is Int ||
                        t is UnaryTree && t.kind in setOf(Tree.Kind.UNARY_MINUS,Tree.Kind.UNARY_PLUS) &&
                        (t.expression as? LiteralTree)?.value is Int)return true
                    val e=tr.getElement(q) as? VariableElement
                    if(e!=null && e.enclosingElement.toString()=="java.lang.Integer" && tr.getPath(e)==null &&
                        e.simpleName.toString() in setOf("MIN_VALUE","MAX_VALUE") && e.constantValue is Int &&
                        t is MemberSelectTree && tr.getElement(TreePath(q,t.expression))==e.enclosingElement)return true
                    val binary=t as? BinaryTree ?:return false
                    if(owner==null || binary.kind!=Tree.Kind.PLUS || (binary.rightOperand as? LiteralTree)?.value!=1)return false
                    val left=unwrap(TreePath(q,binary.leftOperand))
                    val getter=left.leaf as? MethodInvocationTree ?:return false
                    val sel=getter.methodSelect as? MemberSelectTree ?:return false
                    val sp=TreePath(left,sel)
                    val b=tr.getElement(sp) as? ExecutableElement ?:return false
                    return sel.expression is IdentifierTree && tr.getElement(TreePath(sp,sel.expression))==owner &&
                        b.enclosingElement==stack && tr.getPath(b)==null && b.simpleName.contentEquals(getDamage) &&
                        b.returnType.kind==TypeKind.INT && b.parameters.isEmpty() &&
                        Modifier.PUBLIC in b.modifiers && Modifier.STATIC !in b.modifiers &&
                        getter.arguments.isEmpty() && getter.typeArguments.isEmpty()
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        if(remainderOnly || damageOnly) {
                            val p=currentPath
                            val e=tr.getElement(p) as? VariableElement
                            if(e!=null && task.types.isSameType(e.asType(),stack.asType())) {
                                val s=scope(p)
                                val v=t.initializer?.let { input(TreePath(p,it)) }
                                val typeEdit=edit(t.type,namesOf(stack),destStack)
                                if(e.kind==ElementKind.LOCAL_VARIABLE && Modifier.FINAL in e.modifiers &&
                                    t.modifiers.annotations.isEmpty() && s!=null && v!=null && typeEdit!=null &&
                                    tr.getElement(TreePath(p,t.type))==stack) {
                                    locals[e]=v to s
                                    allowed.add(t.type);allowed.addAll(v.nodes)
                                    hits.add(Hit(mark(t),"local:"+v.kind,if(old) v.edits+typeEdit else emptyList()))
                                } else hits.add(Hit(mark(t),null,emptyList()))
                            }
                        }
                        super.visitVariable(t,x)
                    }
                    override fun visitTypeParameter(t:TypeParameterTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        super.visitTypeParameter(t,x)
                    }
                    override fun visitImport(t:ImportTree,x:Unit) {
                        val n=t.qualifiedIdentifier.toString()
                        if(!t.isStatic && n.substringAfterLast('.')=="net")blocked=true
                        if(!t.isStatic && old && n in setOf(stackName,itemsName)) {
                            val r=range(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && roles.any { n.startsWith(it.qualifiedName.toString()+".") }) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val sp=TreePath(p,s)
                            val q=TreePath(sp,s.expression)
                            val e=tr.getElement(sp) as? ExecutableElement
                            if(damageOnly && s.identifier.toString() in damageOps &&
                                task.types.isSameType(tr.getTypeMirror(q),stack.asType())) {
                                val q0=unwrap(q)
                                val v=tr.getElement(q0) as? VariableElement
                                val local=if(q0.leaf is IdentifierTree)locals[v]?.takeIf { it.second===scope(p) }?.first else null
                                val direct=input(q0)
                                val name=s.identifier.toString()
                                val dest=damageOps.getValue(name)
                                val r=range(s)
                                val valid=e!=null && e.enclosingElement==stack && tr.getPath(e)==null &&
                                    Modifier.PUBLIC in e.modifiers && Modifier.STATIC !in e.modifiers && t.typeArguments.isEmpty() &&
                                    (if(name==setDamage) local!=null && e.returnType.kind==TypeKind.VOID &&
                                        e.parameters.map { it.asType().kind }==listOf(TypeKind.INT) &&
                                        t.arguments.singleOrNull()?.let { damageTerm(TreePath(p,it),v) }==true
                                    else e.parameters.isEmpty() && t.arguments.isEmpty() &&
                                        e.returnType.kind==if(name in setOf(getDamage,"getMaxDamage"))TypeKind.INT else TypeKind.BOOLEAN)
                                if(valid && (direct!=null || local!=null) && r!=null && f.text.substring(r).endsWith("."+name)) {
                                    if(local!=null)allowed.add(q0.leaf)
                                    if(direct!=null)allowed.addAll(direct.nodes)
                                    val rename=Edit(r.last+1-name.length,r.last+1,dest)
                                    hits.add(Hit(mark(t),dest+":"+(direct?:local)!!.kind,
                                        if(old)(direct?.edits?:emptyList())+listOfNotNull(rename.takeIf { name!=dest })else emptyList()))
                                } else hits.add(Hit(mark(t),null,emptyList()))
                            } else if(remainderOnly && s.identifier.toString() in setOf("hasContainerItem","getContainerItem") &&
                                task.types.isSameType(tr.getTypeMirror(q),stack.asType())) {
                                val q0=unwrap(q)
                                val direct=input(q0)
                                val local=if(q0.leaf is IdentifierTree)locals[tr.getElement(q0)]?.takeIf { it.second===scope(p) }?.first else null
                                val name=s.identifier.toString()
                                val result=if(name=="hasContainerItem" && e?.returnType?.kind==TypeKind.BOOLEAN)
                                    Fact("present",emptyList(),emptyList())
                                else if(name=="getContainerItem" && e!=null && task.types.isSameType(e.returnType,stack.asType()))terminal(p) else null
                                if(e!=null && e.enclosingElement==forgeStack && tr.getPath(e)==null &&
                                    e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.DEFAULT)) &&
                                    e.parameters.isEmpty() && t.typeArguments.isEmpty() && t.arguments.isEmpty() &&
                                    result!=null && (direct!=null || local!=null)) {
                                    if(local!=null)allowed.add(q0.leaf)
                                    if(direct!=null)allowed.addAll(direct.nodes)
                                    allowed.addAll(result.nodes)
                                    hits.add(Hit(mark(t),result.kind+":"+(direct?:local)!!.kind,
                                        if(old)(direct?.edits?:emptyList())+result.edits else emptyList()))
                                } else hits.add(Hit(mark(t),null,emptyList()))
                            } else if(!remainderOnly && !damageOnly && (tr.getElement(q)==stack || e?.enclosingElement==stack && Modifier.STATIC in e.modifiers)) {
                                val ins=t.arguments.map { input(TreePath(p,it)) }
                                val r=range(s)
                                if(tr.getElement(q)==stack && e?.enclosingElement==stack &&
                                    s.identifier.contentEquals(operation) && e.simpleName.contentEquals(operation) &&
                                    e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) &&
                                    e.parameters.size==2 && e.parameters.all { task.types.isSameType(it.asType(),stack.asType()) } &&
                                    e.returnType.kind==TypeKind.BOOLEAN && t.typeArguments.isEmpty() &&
                                    r!=null && f.text.substring(r) in namesOf(stack).map { "$it.$operation" } &&
                                    ins.size==2 && ins.none { it==null }) {
                                    val proof=ins.filterNotNull()
                                    allowed.add(s.expression);proof.forEach { allowed.addAll(it.nodes) }
                                    hits.add(Hit(mark(t),proof.joinToString(":"){it.kind},
                                        if(old)listOf(Edit(r.first,r.last+1,"$destStack.$targetOperation"))+proof.flatMap { it.edits } else emptyList()))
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
                }.scan(u,Unit)
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in roles || e in locals || e is VariableElement && e.enclosingElement in roles) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in setOf(stackName,itemsName) }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production item-tag-matching source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production item-tag-matching source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Item-tag-matching cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==selectedProfile) { "Expected item-tag-matching profile and two independently pinned stock SDKs" }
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
                return held(if(damageOnly) "Native item durability requires a fresh owned stock tool, integer literal or the same stack read-plus-one, and closed scalar use; breakage, hooks and escaping tags are held" else if(remainderOnly) "Stock stack remainder requires an owned registered vanilla stack and immediate primitive or EMPTY identity observation; borrowed stacks and custom item hooks are untouched" else "ItemStack $targetOperation requires proven nonnull, native fresh stack or EMPTY operands; dynamic or escaped stacks are not moved")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping item-tag-matching source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held(if(damageOnly) "Emitted durability did not preserve the exact stock primitive setter/getter and owned stack roles" else if(remainderOnly) "Emitted remainder did not preserve the same typed Forge stock contract" else "Emitted comparison did not bind native ItemStack.$targetOperation with the same proven stack operands")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Item-tag-matching proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(fullStack)"Rebind native full stack matching without dropping count, item, NBT or Forge compatibility"
                    else "Rebind closed native stack tag comparison without dropping Forge capability checks",it.before,it.after,Confidence.HIGH,selectedProfile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed item-tag-matching proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-item-tag-match-v1"
        const val damageProfile="forge-native-java-owned-stock-durability-v1"
        private val damageItems=setOf("FLINT_AND_STEEL","WOODEN_PICKAXE","LEATHER_BOOTS")
        const val remainderProfile="forge-native-java-owned-stock-crafting-remainder-v1"
        private val remainderItems=setOf("WATER_BUCKET","LAVA_BUCKET","MILK_BUCKET","HONEY_BOTTLE","DRAGON_BREATH",
            "MUSHROOM_STEW","RABBIT_STEW","BEETROOT_SOUP","PAPER","GLASS_BOTTLE","BUCKET","BOWL","AIR")
        const val fullProfile="forge-native-java-item-stack-match-v1"
        private const val destStack="net.minecraft.world.item.ItemStack"
        private const val destItems="net.minecraft.world.item.Items"
        private val integers=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
        // Exact inert vanilla items covered by the native witness. Other choices may supply their own capability behavior.
        private val stockItems=setOf("STICK","PAPER")
        private val fullItems=stockItems+setOf("IRON_SWORD","DIAMOND_SWORD")
    }
}
