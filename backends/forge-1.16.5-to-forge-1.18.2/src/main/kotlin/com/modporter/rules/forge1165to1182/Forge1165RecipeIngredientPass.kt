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

/** Rebind proven native Ingredient factory overloads without changing its item predicate. */
internal class Forge1165RecipeIngredientPass(private val marker:Path, private val listOnly:Boolean):Pass {
    constructor(marker:Path):this(marker,false)
    private val selectedProfile=if(listOnly)listProfile else profile
    override val name=if(listOnly)"Forge typed owned recipe ingredient list" else "Forge typed native recipe ingredient factories"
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
            val names=if(old)oldTypes else targetTypes
            val roles=names.map { requireNotNull(task.elements.getTypeElement(it)) }
            val (ingredient,stack,items,item,like)=roles
            require(roles.all { tr.getPath(it)==null } && Modifier.FINAL in stack.modifiers &&
                task.types.isSubtype(item.asType(),like.asType()))
            val listName=if(old)oldList else targetList
            val list=if(listOnly) requireNotNull(task.elements.getTypeElement(listName)).also { require(tr.getPath(it)==null) } else null
            val ownedTypes=setOf(ingredient,stack,items)+listOfNotNull(list)
            val migratedNames=names.take(3)+(if(listOnly)listOf(listName)else emptyList())
            val mcp=old && ingredient.enclosedElements.any { it.simpleName.contentEquals("fromItems") }
            val listFactory=if(mcp)"from" else "of"
            val itemsMethod=if(mcp)"fromItems" else "of"
            val stacksMethod=if(mcp)"fromStacks" else "of"
            val contentsMethod=if(mcp)"getMatchingStacks" else "getItems"
            val emptyMethod=if(mcp)"hasNoMatchingItems" else "isEmpty"
            val result=linkedMapOf<Path,Result>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri())
                val pos=tr.sourcePositions
                val hits=mutableListOf<Hit>()
                val imports=mutableListOf<Edit>()
                val scanned=mutableListOf<TreePath>()
                var blocked=u.packageName?.toString()?.let { it=="net" || it.startsWith("net.") }==true
                data class Fact(val kind:String,val nodes:List<Tree>,val edits:List<Edit>)
                data class Local(val method:MethodTree,val ordinal:Int)
                val locals=linkedMapOf<VariableElement,Local>()
                val observed=hashSetOf<VariableElement>()
                data class ListLocal(val method:MethodTree,val ordinal:Int,val length:Int)
                val lists=linkedMapOf<VariableElement,ListLocal>()
                val usedLists=hashSetOf<VariableElement>()
                val allowed=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
                val factories=java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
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
                fun whole(t:TreePath):TreePath {
                    var p=t
                    while((p.parentPath?.leaf as? ParenthesizedTree)?.expression===p.leaf)p=p.parentPath
                    return p
                }
                fun method(t:TreePath):MethodTree? {
                    var p:TreePath?=t
                    while(p!=null) {
                        when(val leaf=p.leaf) {
                            is MethodTree -> return leaf
                            is LambdaExpressionTree,is ClassTree -> return null
                        }
                        p=p.parentPath
                    }
                    return null
                }
                fun namesOf(t:TypeElement)=setOf(t.qualifiedName.toString(),t.simpleName.toString())
                fun edit(t:Tree,oldSpelling:Set<String>,replacement:String):Edit?=range(t)?.let {
                    if(f.text.substring(it) in oldSpelling)Edit(it.first,it.last+1,replacement)else null
                }
                fun field(p:TreePath, owner:TypeElement, type:TypeElement, allowedNames:Set<String>, destination:String):Fact? {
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
                fun stock(p:TreePath):Fact?=field(unwrap(p),items,item,stockItems,targetTypes[ITEMS])
                fun stackInput(p0:TreePath,allowEmpty:Boolean):Fact? {
                    val p=unwrap(p0)
                    if(p.leaf is MemberSelectTree)
                        return if(allowEmpty)field(p,stack,stack,setOf("EMPTY"),targetTypes[STACK]) else null
                    val c=p.leaf as? NewClassTree ?:return null
                    val e=tr.getElement(p) as? ExecutableElement ?:return null
                    val params=e.parameters.map { it.asType() }
                    if(e.enclosingElement!=stack || e.kind!=ElementKind.CONSTRUCTOR || Modifier.PUBLIC !in e.modifiers ||
                        c.classBody!=null || c.enclosingExpression!=null || c.typeArguments.isNotEmpty() ||
                        c.arguments.size !in 1..2 || params.size!=c.arguments.size ||
                        !task.types.isSameType(params[0],like.asType()) ||
                        (params.size==2 && (params[1].kind!=TypeKind.INT ||
                            tr.getTypeMirror(TreePath(p,c.arguments[1]))?.kind !in integers)))return null
                    val stock=stock(TreePath(p,c.arguments[0])) ?:return null
                    val rename=edit(c.identifier,namesOf(stack),targetTypes[STACK]) ?:return null
                    return Fact("stock:${stock.kind}:${params.size}",stock.nodes+listOf(c.identifier),stock.edits+rename)
                }
                fun factory(p0:TreePath):Fact? {
                    val p=unwrap(p0)
                    val c=p.leaf as? MethodInvocationTree ?:return null
                    val sel=c.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,sel)
                    val e=tr.getElement(sp) as? ExecutableElement ?:return null
                    val n=sel.identifier.toString()
                    if(e.enclosingElement!=ingredient || tr.getElement(TreePath(sp,sel.expression))!=ingredient ||
                        !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) || !e.isVarArgs ||
                        c.typeArguments.isNotEmpty() || c.arguments.size !in 1..16 ||
                        !task.types.isSameType(e.returnType,ingredient.asType()) || !e.simpleName.contentEquals(n))return null
                    val arg=(e.parameters.singleOrNull()?.asType() as? ArrayType)?.componentType ?:return null
                    val itemMode=task.types.isSameType(arg,like.asType())
                    val stackMode=task.types.isSameType(arg,stack.asType())
                    if(!((itemMode && n==itemsMethod)||(stackMode && n==stacksMethod)))return null
                    val direct=c.arguments.map {
                        if(itemMode)stock(TreePath(p,it)) ?:return null else stackInput(TreePath(p,it),false) ?:return null
                    }
                    val unchanged=n
                    val rename=edit(sel,namesOf(ingredient).map { "$it.$unchanged" }.toSet(),"${targetTypes[INGREDIENT]}.of")?:return null
                    return Fact(if(itemMode)"items" else "stacks",listOf(sel.expression,p.leaf)+direct.flatMap { it.nodes },
                        listOf(rename)+direct.flatMap { it.edits })
                }
                fun observation(p:TreePath,sel:MemberSelectTree,e:ExecutableElement):Fact? {
                    val c=p.leaf as? MethodInvocationTree ?:return null
                    if(e.enclosingElement!=ingredient || Modifier.PUBLIC !in e.modifiers || Modifier.STATIC in e.modifiers ||
                        e.isVarArgs || c.typeArguments.isNotEmpty() || !sel.identifier.contentEquals(e.simpleName))return null
                    val n=sel.identifier.toString()
                    val variant=when(n) {
                        "test" -> {
                            val arg=c.arguments.singleOrNull() ?:return null
                            if(e.returnType.kind!=TypeKind.BOOLEAN || e.parameters.singleOrNull()?.asType()?.let {
                                task.types.isSameType(it,stack.asType()) }!=true)return null
                            val f=stackInput(TreePath(p,arg),true) ?:return null
                            return Fact("test:"+f.kind,f.nodes,f.edits)
                        }
                        contentsMethod -> {
                            val array=e.returnType as? ArrayType ?:return null
                            val v=whole(p)
                            val membership=v.parentPath?.leaf as? MemberSelectTree ?:return null
                            if(membership.expression!==v.leaf || !membership.identifier.contentEquals("length") ||
                                !task.types.isSameType(array.componentType,stack.asType()))return null
                            "getItems"
                        }
                        emptyMethod -> {
                            if(e.returnType.kind!=TypeKind.BOOLEAN)return null
                            "isEmpty"
                        }
                        else -> return null
                    }
                    if(e.parameters.isNotEmpty() || c.arguments.isNotEmpty())return null
                    val r=range(sel) ?:return null
                    if(!f.text.substring(r).endsWith(".$n"))return null
                    return Fact(variant,emptyList(),if(n==variant)emptyList()else listOf(Edit(r.last+1-n.length,r.last+1,variant)))
                }
                fun listType(t:javax.lang.model.type.TypeMirror?):Boolean {
                    val dt=t as? DeclaredType ?:return false
                    return dt.asElement()==list && dt.typeArguments.singleOrNull()?.let {
                        task.types.isSameType(it,ingredient.asType())
                    }==true
                }
                fun listRoot(p0:TreePath):Pair<Fact,Int>? {
                    val p=unwrap(p0)
                    val c=p.leaf as? MethodInvocationTree ?:return null
                    val s=c.methodSelect as? MemberSelectTree ?:return null
                    val sel=TreePath(p,s)
                    val e=tr.getElement(sel) as? ExecutableElement ?:return null
                    if(list==null || e.enclosingElement!=list || tr.getPath(e)!=null ||
                        tr.getElement(TreePath(sel,s.expression))!=list || !e.simpleName.contentEquals(listFactory) ||
                        !e.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC)) || !e.isVarArgs ||
                        e.typeParameters.size!=1 || c.typeArguments.isNotEmpty() || c.arguments.size !in 2..17 ||
                        !listType(tr.getTypeMirror(p)) || e.parameters.size!=2)return null
                    val first=e.parameters[0].asType()
                    val tail=(e.parameters[1].asType() as? ArrayType)?.componentType ?:return null
                    if(first.kind!=TypeKind.TYPEVAR || !task.types.isSameType(first,tail))return null
                    val rest=c.arguments.drop(1).map { arg ->
                        val itemPath=TreePath(p,arg)
                        field(unwrap(itemPath),ingredient,ingredient,setOf("EMPTY"),targetTypes[INGREDIENT])
                            ?: factory(itemPath)?.takeIf { it.kind=="items" } ?:return null
                    }
                    val sentinel=field(unwrap(TreePath(p,c.arguments[0])),ingredient,ingredient,setOf("EMPTY"),targetTypes[INGREDIENT]) ?:return null
                    val q=edit(s,namesOf(list).map { "$it.$listFactory" }.toSet(),"$targetList.of") ?:return null
                    return Fact("list:"+rest.joinToString(","){it.kind},
                        listOf(s.expression,c)+sentinel.nodes+rest.flatMap{it.nodes},
                        listOf(q)+sentinel.edits+rest.flatMap{it.edits}) to rest.size
                }
                fun listReceiver(p0:TreePath,at:TreePath):Pair<VariableElement,ListLocal>? {
                    val p=unwrap(p0)
                    if(p.leaf !is IdentifierTree)return null
                    val v=tr.getElement(p) as? VariableElement ?:return null
                    val local=lists[v] ?:return null
                    return if(method(at)===local.method) v to local else null
                }
                fun lookup(raw:TreePath):Pair<ListLocal,Int>? {
                    val p=unwrap(raw)
                    val t=p.leaf as? MethodInvocationTree ?:return null
                    val s=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,s)
                    val q=TreePath(sp,s.expression)
                    val e=tr.getElement(sp) as? ExecutableElement ?:return null
                    if(e.enclosingElement!=list || tr.getPath(e)!=null || !e.simpleName.contentEquals("get") ||
                        Modifier.PUBLIC !in e.modifiers || Modifier.STATIC in e.modifiers || t.typeArguments.isNotEmpty() ||
                        e.parameters.singleOrNull()?.asType()?.kind!=TypeKind.INT ||
                        !task.types.isSameType(tr.getTypeMirror(p),ingredient.asType()))return null
                    val (v,local)=listReceiver(q,p) ?:return null
                    val slot=(t.arguments.singleOrNull() as? LiteralTree)?.value as? Int ?:return null
                    if(slot !in 0 until local.length)return null
                    allowed.add(unwrap(q).leaf);usedLists.add(v)
                    return local to slot
                }
                fun keep(k:Fact) {
                    k.nodes.forEach { if(it is MethodInvocationTree)factories.add(it)else allowed.add(it) }
                }
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitClass(t:ClassTree,x:Unit) {
                        if(t.simpleName.contentEquals("net"))blocked=true
                        super.visitClass(t,x)
                    }
                    override fun visitVariable(t:VariableTree,x:Unit) {
                        if(t.name.contentEquals("net"))blocked=true
                        val p=currentPath
                        val v=tr.getElement(p) as? VariableElement
                        if(listOnly && v?.kind==ElementKind.LOCAL_VARIABLE && listType(v.asType())) {
                            val initializer=t.initializer
                            val ld=t.type as? ParameterizedTypeTree
                            val m=method(p)
                            val fact=if(initializer!=null)listRoot(TreePath(p,initializer))else null
                            val argument=ld?.typeArguments?.singleOrNull()
                            val type=ld?.type?.let { edit(it,namesOf(requireNotNull(list)),targetList) }
                            val arg=argument?.let { edit(it,namesOf(ingredient),targetTypes[INGREDIENT]) }
                            if(m!=null && fact!=null && ld!=null && argument!=null && type!=null && arg!=null) {
                                val l=ListLocal(m,lists.size,fact.second)
                                lists[v]=l;allowed.add(ld.type);allowed.add(argument);keep(fact.first)
                                hits.add(Hit(mark(t),"list:${l.ordinal}:${l.length}:${fact.first.kind}",
                                    if(old)listOf(type,arg)+fact.first.edits else emptyList()))
                            } else hits.add(Hit(mark(t),null,emptyList()))
                        }
                        if(v?.kind==ElementKind.LOCAL_VARIABLE && task.types.isSameType(v.asType(),ingredient.asType())) {
                            val m=method(p)
                            val fac=t.initializer?.let { factory(TreePath(p,it)) }
                            val type=t.type?.let { edit(it,namesOf(ingredient),targetTypes[INGREDIENT]) }
                            if(!listOnly && m!=null && fac!=null && type!=null && tr.getElement(TreePath(p,t.type))==ingredient) {
                                val l=Local(m,locals.size)
                                locals[v]=l;allowed.add(t.type);keep(fac)
                                hits.add(Hit(mark(t),"local:${l.ordinal}:${fac.kind}",if(old)listOf(type)+fac.edits else emptyList()))
                            } else hits.add(Hit(mark(t),null,emptyList()))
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
                        if(!t.isStatic && old && n in migratedNames) {
                            val r=range(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \t]+"+Regex.escape(n)+"[ \t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && ownedTypes.any { n.startsWith(it.qualifiedName.toString()+".") }) {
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
                            if(listOnly && e!=null && e.enclosingElement==list && tr.getPath(e)==null &&
                                Modifier.PUBLIC in e.modifiers && Modifier.STATIC !in e.modifiers && e.parameters.isEmpty() &&
                                t.arguments.isEmpty() && t.typeArguments.isEmpty()) {
                                val n=e.simpleName.toString()
                                val local=listReceiver(q,p)
                                if(local!=null && (n=="size" && e.returnType.kind==TypeKind.INT || n=="clear" && e.returnType.kind==TypeKind.VOID)) {
                                    val (v,l)=local; allowed.add(unwrap(q).leaf);usedLists.add(v)
                                    hits.add(Hit(mark(t),"list:${l.ordinal}:$n",emptyList()))
                                }
                            }
                            if(tr.getElement(q)==ingredient || e?.enclosingElement==ingredient) {
                                if(t !in factories) {
                                    val receiver=unwrap(q)
                                    val v=tr.getElement(receiver) as? VariableElement
                                    val l=locals[v]?.takeIf { receiver.leaf is IdentifierTree && method(p)===it.method }
                                    val fac=factory(q)
                                    val obs=if(e!=null)observation(p,s,e)else null
                                    val slot=if(listOnly && obs?.kind?.startsWith("test:")==true)lookup(q)else null
                                    if(obs!=null && if(listOnly) slot!=null else l!=null || fac!=null) {
                                        val identity=if(slot!=null) "list:${slot.first.ordinal}:slot:${slot.second}"
                                            else if(fac!=null){ keep(fac);fac.kind }else {
                                            allowed.add(receiver.leaf);observed.add(requireNotNull(v));"local:${l?.ordinal}"
                                        }
                                        keep(obs)
                                        hits.add(Hit(mark(t),"$identity:${obs.kind}",if(old)(fac?.edits?:emptyList())+obs.edits else emptyList()))
                                    } else hits.add(Hit(mark(t),null,emptyList()))
                                }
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
                if(locals.keys.any { it !in observed } || lists.keys.any { it !in usedLists })blocked=true
                for(p in scanned) {
                    val e=tr.getElement(p)
                    if((e in ownedTypes || e in locals || e in lists || e is VariableElement && e.enclosingElement in ownedTypes) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in migratedNames }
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
                require(!Files.isSymbolicLink(f)) { "Redirected production recipe-ingredient source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production recipe-ingredient source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Recipe-ingredient cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==selectedProfile) { "Expected $selectedProfile and two independently pinned stock SDKs" }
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
                return held(if(listOnly) "Recipe ingredient list requires a closed stock sequence with the native EMPTY default and bounded local observations; registry and escaped collections remain untouched"
                    else "Recipe Ingredient requires a closed stock item or stack varargs factory and scalar test, size or emptiness observation; dynamic tags, zero arguments and escaped ingredients are not moved")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping recipe-ingredient source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted recipe Ingredient did not preserve the same native factory role and observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Recipe-ingredient proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(listOnly) "Rebind the native ingredient list and matching factories atomically, preserving the EMPTY reset sentinel"
                    else "Rebind stock Ingredient item or stack factories while retaining native recipe matching",it.before,it.after,Confidence.HIGH,selectedProfile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed recipe-ingredient proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-recipe-ingredient-v1"
        const val listProfile="forge-native-java-owned-recipe-ingredient-list-v1"
        private const val oldList="net.minecraft.util.NonNullList"
        private const val targetList="net.minecraft.core.NonNullList"
        private const val INGREDIENT=0
        private const val STACK=1
        private const val ITEMS=2
        private val oldTypes=listOf("net.minecraft.item.crafting.Ingredient","net.minecraft.item.ItemStack","net.minecraft.item.Items",
            "net.minecraft.item.Item","net.minecraft.util.IItemProvider")
        private val targetTypes=listOf("net.minecraft.world.item.crafting.Ingredient","net.minecraft.world.item.ItemStack","net.minecraft.world.item.Items",
            "net.minecraft.world.item.Item","net.minecraft.world.level.ItemLike")
        private val integers=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
        private val stockItems=setOf("PAPER","STICK","GRASS_BLOCK","DIRT","FILLED_MAP")
    }
}
