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


/** Rebind exact stock Direction selection with immediate nominally neutral observations. */
internal class Forge1165NearestDirectionPass(private val marker:Path, private val randomOnly:Boolean=false, private val planeOnly:Boolean=false):Pass {
    private val activeProfile=if(planeOnly)planeProfile else if(randomOnly)randomProfile else profile
    override val name=if(planeOnly)"Forge typed owned stock Direction Plane RNG" else if(randomOnly)"Forge typed owned stock Direction RNG" else "Forge typed native nearest Direction"
    override val order=99
    override val registeredRuleIds=setOf(activeProfile)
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
                val t=requireNotNull(task.elements.getTypeElement(name))
                require(tr.getPath(t)==null) { "Authored source shadows the stock Direction or JDK contract" }
                return t
            }
            val owner=if(old)oldOwner else targetOwner
            val direction=stock(owner);val axis=stock("$owner.Axis")
            val javaEnum=stock("java.lang.Enum");val string=stock("java.lang.String")
            val random=if(randomOnly || planeOnly)stock("java.util.Random") else null
            val plane=if(planeOnly)stock("$owner.Plane") else null
            require(plane==null || (plane.kind==ElementKind.ENUM && plane.enclosingElement==direction))
            require(direction.kind==ElementKind.ENUM && axis.kind==ElementKind.ENUM)
            require(direction.enclosedElements.filter { it.kind==ElementKind.ENUM_CONSTANT }
                .map { it.simpleName.toString() }==listOf("DOWN","UP","NORTH","SOUTH","WEST","EAST"))
            require(axis.enclosedElements.filter { it.kind==ElementKind.ENUM_CONSTANT }
                .map { it.simpleName.toString() }==listOf("X","Y","Z"))
            val sourceNearest=if(old && direction.enclosedElements.any { it.simpleName.contentEquals("getFacingFromVector") })
                "getFacingFromVector" else "getNearest"
            val sourceRandom=if(old && direction.enclosedElements.any { it.simpleName.contentEquals("getRandomDirection") })
                "getRandomDirection" else "getRandom"
            val methodName=if(planeOnly) {
                if(old && plane!!.enclosedElements.any { it.simpleName.contentEquals("random") }) "random" else "getRandomDirection"
            } else if(randomOnly)sourceRandom else sourceNearest
            val targetMethod=if(planeOnly)"getRandomDirection" else if(randomOnly)"getRandom" else "getNearest"
            val result=linkedMapOf<Path,Row>()
            for(u in units) {
                val f=index.getValue(u.sourceFile.toUri());val pos=tr.sourcePositions
                fun span(t:Tree):IntRange? {
                    val a=pos.getStartPosition(u,t);val b=pos.getEndPosition(u,t)
                    return if(a<0 || b<=a || b>f.text.length)null else a.toInt() until b.toInt()
                }
                fun mark(t:Tree)=ex.match(activeProfile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
                fun unwrap(p:TreePath):TreePath {
                    var q=p
                    while(q.leaf is ParenthesizedTree)q=TreePath(q,(q.leaf as ParenthesizedTree).expression)
                    return q
                }
                data class NativeCall(val node:MethodInvocationTree,val select:MemberSelectTree,val scope:TreePath,val symbol:ExecutableElement)
                fun call(raw:TreePath):NativeCall? {
                    val p=unwrap(raw)
                    val t=p.leaf as? MethodInvocationTree ?:return null
                    val s=t.methodSelect as? MemberSelectTree ?:return null
                    val sp=TreePath(p,s)
                    val e=tr.getElement(sp) as? ExecutableElement ?:return null
                    if(t.typeArguments.isNotEmpty() || tr.getPath(e)!=null || Modifier.PUBLIC !in e.modifiers ||
                        e.isVarArgs || e.typeParameters.isNotEmpty() || e.parameters.size!=t.arguments.size)return null
                    return NativeCall(t,s,TreePath(sp,s.expression),e)
                }
                data class Known(val nodes:List<Tree>,val edits:List<Edit>,val shape:String)
                fun freshRandom(argument:TreePath):Boolean {
                    val stock=requireNotNull(random)
                    fun fresh(raw:TreePath):Boolean {
                        val p=unwrap(raw)
                        val n=p.leaf as? NewClassTree ?:return false
                        val m=tr.getElement(p) as? ExecutableElement ?:return false
                        return m.enclosingElement==stock && tr.getPath(m)==null && m.kind==ElementKind.CONSTRUCTOR &&
                            Modifier.PUBLIC in m.modifiers && m.parameters.map { it.asType().kind }==listOf(TypeKind.LONG) &&
                            n.arguments.size==1 && n.typeArguments.isEmpty() && n.enclosingExpression==null &&
                            n.classBody==null && tr.getTypeMirror(TreePath(p,n.arguments.single()))?.kind in integral
                    }
                    if(fresh(argument))return true
                    val p=unwrap(argument)
                    if(p.leaf !is IdentifierTree)return false
                    val v=tr.getElement(p) as? VariableElement ?:return false
                    if(v.kind!=ElementKind.LOCAL_VARIABLE || Modifier.FINAL !in v.modifiers ||
                        !task.types.isSameType(v.asType(),stock.asType()))return false
                    val d=tr.getPath(v) ?:return false
                    val n=(d.leaf as? VariableTree)?.initializer ?:return false
                    return fresh(TreePath(d,n))
                }
                fun selection(raw:TreePath):Known? {
                    val p=unwrap(raw)
                    val c=call(p) ?:return null
                    val e=c.symbol
                    if(!e.simpleName.contentEquals(methodName) || !task.types.isSameType(e.returnType,direction.asType()))return null
                    var planeName:String?=null
                    val qual=if(planeOnly) {
                        if(e.enclosingElement!=plane || Modifier.STATIC in e.modifiers)return null
                        val pfield=c.scope.leaf as? MemberSelectTree ?:return null
                        val field=tr.getElement(c.scope) as? VariableElement ?:return null
                        val ptype=pfield.expression as? MemberSelectTree ?:return null
                        val path=TreePath(c.scope,ptype)
                        val outer=ptype.expression
                        if(field.kind!=ElementKind.ENUM_CONSTANT || field.enclosingElement!=plane ||
                            !task.types.isSameType(field.asType(),plane!!.asType()) || tr.getPath(field)!=null ||
                            field.simpleName.toString() !in setOf("HORIZONTAL","VERTICAL") ||
                            tr.getElement(path)!=plane || tr.getElement(TreePath(path,outer))!=direction)return null
                        planeName=field.simpleName.toString()
                        outer
                    } else {
                        if(e.enclosingElement!=direction || Modifier.STATIC !in e.modifiers || tr.getElement(c.scope)!=direction)return null
                        c.scope.leaf
                    }
                    val kind=if(randomOnly || planeOnly) {
                        val parameter=e.parameters.singleOrNull() ?:return null
                        if(!task.types.isSameType(parameter.asType(),requireNotNull(random).asType()) ||
                            !freshRandom(TreePath(p,c.node.arguments.single())))return null
                        if(planeOnly)"PLANE:$planeName" else "RANDOM"
                    } else {
                        if(c.node.arguments.size!=3)return null
                        val number=e.parameters.map{it.asType().kind}.distinct().singleOrNull() ?:return null
                        val allowed=when(number) {
                            TypeKind.DOUBLE -> numbers+TypeKind.DOUBLE
                            TypeKind.FLOAT -> numbers
                            else -> return null
                        }
                        if(c.node.arguments.any { tr.getTypeMirror(TreePath(p,it))?.kind !in allowed })return null
                        number.name
                    }
                    val q=span(qual)?:return null
                    val s=span(c.select)?:return null
                    if(f.text.substring(q) !in setOf(owner,"Direction") ||
                        !f.text.substring(s).endsWith("."+methodName))return null
                    val edits=if(!old)emptyList()else listOf(Edit(q.first,q.last+1,targetOwner))+
                        if(methodName==targetMethod)emptyList() else listOf(Edit(s.last+1-methodName.length,s.last+1,targetMethod))
                    return Known(listOf(qual,c.select,c.scope.leaf)+(if(planeOnly) listOf((c.scope.leaf as MemberSelectTree).expression) else emptyList()),edits,kind)
                }
                fun observed(raw:TreePath):Known? {
                    val c=call(raw) ?:return null
                    val e=c.symbol
                    if(e.enclosingElement!=javaEnum || !e.simpleName.contentEquals("name") || e.parameters.isNotEmpty() ||
                        Modifier.STATIC in e.modifiers || Modifier.FINAL !in e.modifiers ||
                        !task.types.isSameType(e.returnType,string.asType()))return null
                    if(task.types.isSameType(tr.getTypeMirror(c.scope),direction.asType())) {
                        val n=selection(c.scope) ?:return null
                        return n.copy(shape=n.shape+":direction-name")
                    }
                    if(!task.types.isSameType(tr.getTypeMirror(c.scope),axis.asType()))return null
                    val a=call(c.scope) ?:return null
                    val m=a.symbol
                    if(m.enclosingElement!=direction || !m.simpleName.contentEquals("getAxis") || m.parameters.isNotEmpty() ||
                        Modifier.STATIC in m.modifiers || !task.types.isSameType(m.returnType,axis.asType()))return null
                    val n=selection(a.scope) ?:return null
                    return n.copy(shape=n.shape+":axis-name")
                }
                val hits=mutableListOf<Hit>();val imports=mutableListOf<Edit>();val scanned=mutableListOf<TreePath>()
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
                        val k=observed(currentPath)
                        if(k!=null) {
                            covered.addAll(k.nodes)
                            hits.add(Hit(mark(t),k.shape,k.edits))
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
                    if((e==direction || e==axis || plane!=null && (e==plane || e?.enclosingElement==plane) || e is ExecutableElement && e.enclosingElement==direction &&
                        e.simpleName.toString() in setOf("getNearest","getFacingFromVector","getRandomDirection","getRandom")) && p.leaf !in covered) {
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
                require(!Files.isSymbolicLink(f)) { "Redirected production nearest Direction source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production nearest Direction source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "nearest Direction cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }





    private fun run(projectDir:Path,write:Boolean):PassResult = try {
        val markerText=Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
        val pieces=markerText.removeSuffix("\n").split('\n')
        require(pieces.size==3 && pieces[0]==activeProfile) { "Expected $activeProfile and two pinned Forge SDKs" }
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
                held(if(randomOnly || planeOnly) "Direction RNG requires an explicitly seeded stock Random and immediate enum-name observation; borrowed or subclass RNG and escaping enums remain untouched"
                    else "Nearest direction requires exact primitive overloads and an immediate Direction or Axis name observation; escaping enum values remain untouched")
            else {
                val output=input.map { f ->
                    val row=a.rows.getValue(f.file)
                    val edits=(if(row.hits.isEmpty())emptyList()else row.imports+row.hits.flatMap { it.edits })
                        .distinct().sortedByDescending { it.start }
                    require(edits.zipWithNext().all { (x,y) -> y.end<=x.start }) { "Overlapping nearest Direction edits" }
                    f.copy(text=edits.fold(f.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
                }
                val b=inspect(output,target,false,RuleExecution())
                if(!b.valid || b.rows.values.any { it.blocked } || a.rows.any { (k,row) ->
                        row.hits.map { it.owner }!=b.rows.getValue(k).hits.map { it.owner }
                    }) held("Emitted Direction selection did not rebind to the selected native overload and enum observation")
                else {
                    val plans=input.zip(output).filter { (x,y) -> x.text!=y.text }
                        .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
                    fun verify() {
                        verifySdk()
                        require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==input) {
                            "nearest Direction proof input drift"
                        }
                    }
                    verify()
                    val io=if(write) Forge1165NamespaceWriteback().publish(plans,::verify)
                        else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
                    a.rows.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.match.accept() }
                    ex.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                        Change(it.path,1,if(randomOnly || planeOnly) "Rebind the stock Direction RNG without replacement or extra draws"
                            else "Rebind exact nearest Direction or Axis observation without changing overload or evaluation",
                            it.before,it.after,Confidence.HIGH,activeProfile)
                    },errors=io.errors))
                }
            }
        }
    } catch(e:Exception) {
        PassResult(name,emptyList(),errors=listOf(e.message?:"nearest Direction proof failed"))
    }

    companion object {
        const val planeProfile="forge-native-java-owned-direction-plane-rng-v1"
        const val randomProfile="forge-native-java-owned-direction-rng-observation-v1"
        const val profile="forge-native-java-nearest-direction-observation-v1"
        private const val oldOwner="net.minecraft.util.Direction"
        private const val targetOwner="net.minecraft.core.Direction"
        private val integral=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT,TypeKind.LONG)
        private val numbers=integral+TypeKind.FLOAT
    }
}
