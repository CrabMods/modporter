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
import javax.lang.model.type.DeclaredType
import javax.tools.Diagnostic
import javax.tools.DiagnosticCollector
import javax.tools.JavaFileObject
import javax.tools.SimpleJavaFileObject
import javax.tools.StandardLocation
import javax.tools.ToolProvider

/** Preserve verified native stock block-state transitions and scalar observations; do not move a world or mod block boundary. */
internal class Forge1165StockBlockStatePass(private val marker:Path, private val hardness:Boolean=false, private val exactFacingWaterlogged:Boolean=false):Pass {
    init { require(!(hardness && exactFacingWaterlogged)) }
    override val name=if(hardness)"Forge typed closed stock hardness" else if(exactFacingWaterlogged)"Forge typed stock facing and waterlogged state" else "Forge typed closed stock block state"
    override val order=99
    private val active=if(hardness)hardnessProfile else if(exactFacingWaterlogged)facingWaterloggedProfile else profile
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
            val oldBlock="net.minecraft.block"
            val newBlock="net.minecraft.world.level.block"
            val block=if(old)oldBlock else newBlock
            val statePackage=if(old)"net.minecraft.state" else newBlock+".state.properties"
            val registryProps=if(old)"net.minecraft.state.properties" else statePackage
            val blockStateName=if(old)oldBlock+".BlockState" else newBlock+".state.BlockState"
            val blockState=requireNotNull(task.elements.getTypeElement(blockStateName))
            val holder=requireNotNull(task.elements.getTypeElement(if(old)"net.minecraft.state.StateHolder" else newBlock+".state.StateHolder"))
            val stateBase=requireNotNull(task.elements.getTypeElement(if(old)oldBlock+".AbstractBlock.AbstractBlockState" else newBlock+".state.BlockBehaviour.BlockStateBase"))
            val blockType=requireNotNull(task.elements.getTypeElement(block+".Block"))
            val blocksName=block+".Blocks"
            val blocks=requireNotNull(task.elements.getTypeElement(blocksName))
            val propsName=registryProps+".BlockStateProperties"
            val props=requireNotNull(task.elements.getTypeElement(propsName))
            val farmName=block+if(old)".FarmlandBlock" else ".FarmBlock"
            val farm=requireNotNull(task.elements.getTypeElement(farmName))
            val railName=block+".PoweredRailBlock"
            val rail=requireNotNull(task.elements.getTypeElement(railName))
            val railEnumName=registryProps+".RailShape"
            val railEnum=requireNotNull(task.elements.getTypeElement(railEnumName))
            val rotName=if(old)"net.minecraft.util.Rotation" else newBlock+".Rotation"
            val mirrorName=if(old)"net.minecraft.util.Mirror" else newBlock+".Mirror"
            val rot=requireNotNull(task.elements.getTypeElement(rotName))
            val mir=requireNotNull(task.elements.getTypeElement(mirrorName))
            val enum=requireNotNull(task.elements.getTypeElement("java.lang.Enum"))
            val property=requireNotNull(task.elements.getTypeElement(statePackage+".Property"))
            val enumProperty=requireNotNull(task.elements.getTypeElement(statePackage+".EnumProperty"))
            val intProperty=requireNotNull(task.elements.getTypeElement(statePackage+".IntegerProperty"))
            val boolProperty=requireNotNull(task.elements.getTypeElement(statePackage+".BooleanProperty"))
            val posName=if(old)"net.minecraft.util.math.BlockPos" else "net.minecraft.core.BlockPos"
            val readerName=if(old)"net.minecraft.world.IBlockReader" else "net.minecraft.world.level.BlockGetter"
            val emptyName=if(old)"net.minecraft.world.EmptyBlockReader" else "net.minecraft.world.level.EmptyBlockGetter"
            val position=if(hardness)requireNotNull(task.elements.getTypeElement(posName)) else null
            val empty=if(hardness)requireNotNull(task.elements.getTypeElement(emptyName)) else null
            val hardnessMethod=if(hardness)stateBase.enclosedElements.filterIsInstance<ExecutableElement>().single { m ->
                m.simpleName.toString() in setOf("getBlockHardness","getDestroySpeed") &&
                    m.parameters.map { it.asType().toString() }==listOf(readerName,posName) &&
                    m.returnType.kind==TypeKind.FLOAT
            } else null
            val directionName=if(old)"net.minecraft.util.Direction" else "net.minecraft.core.Direction"
            val direction=if(exactFacingWaterlogged)requireNotNull(task.elements.getTypeElement(directionName)) else null
            val directionProperty=if(exactFacingWaterlogged)requireNotNull(task.elements.getTypeElement(statePackage+".DirectionProperty")) else null
            require(direction==null || tr.getPath(direction)==null && tr.getPath(directionProperty)==null)
            val moved=setOf(blockState,blocks,props,farm,rail,railEnum,rot,mir)+listOfNotNull(direction)+listOfNotNull(position,empty)
            require((moved+setOf(holder,stateBase,blockType,enum,property,enumProperty,intProperty,boolProperty)).all{tr.getPath(it)==null})
            val legacy=old && blockType.enclosedElements.any{it.simpleName.contentEquals("getDefaultState")}
            val getDefault=if(legacy)"getDefaultState" else "defaultBlockState"
            val get=if(legacy)"get" else "getValue"
            val set=if(legacy)"with" else "setValue"
            val cycle=if(legacy)"cycleValue" else "cycle"
            val toProperties=newBlock+".state.properties"
            val fromTo=mapOf(blockStateName to newBlock+".state.BlockState",blocksName to newBlock+".Blocks",
                propsName to toProperties+".BlockStateProperties",railEnumName to toProperties+".RailShape",
                farmName to newBlock+".FarmBlock",railName to newBlock+".PoweredRailBlock",
                rotName to newBlock+".Rotation",mirrorName to newBlock+".Mirror") +
                if(hardness)mapOf(posName to "net.minecraft.core.BlockPos",emptyName to "net.minecraft.world.level.EmptyBlockGetter") else if(exactFacingWaterlogged)mapOf(directionName to "net.minecraft.core.Direction") else emptyMap()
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
                data class Known(val nodes: List<Tree>, val edits: List<Edit>, val role:String,val shape:String)
                fun qualify(tree:Tree, from:String):Known? {
                    val r=span(tree)?:return null
                    if(f.text.substring(r) !in setOf(from,from.substringAfterLast('.')))return null
                    return Known(listOf(tree),if(old)listOf(Edit(r.first,r.last+1,fromTo.getValue(from)))else emptyList(),"","")
                }
                fun executable(p:TreePath,e:TypeElement):ExecutableElement? {
                    val m=tr.getElement(p) as? ExecutableElement?:return null
                    return m.takeIf{it.enclosingElement==e && Modifier.PUBLIC in it.modifiers && !it.isVarArgs && tr.getPath(it)==null}
                }
                fun erases(m:javax.lang.model.type.TypeMirror,e:TypeElement)=task.types.isSameType(task.types.erasure(m),task.types.erasure(e.asType()))
                fun unwrap(p:TreePath):TreePath {
                    var r=p
                    while(r.leaf is ParenthesizedTree)r=TreePath(r,(r.leaf as ParenthesizedTree).expression)
                    return r
                }
                fun renamed(t:MemberSelectTree,from:String,to:String):List<Edit>? {
                    val r=span(t)?:return null
                    if(!f.text.substring(r).endsWith("."+from))return null
                    return if(old && from!=to)listOf(Edit(r.last+1-from.length,r.last+1,to))else emptyList()
                }
                fun ownerOf(p:TreePath,t:MemberSelectTree)=tr.getElement(TreePath(p,t.expression)) as? TypeElement
                fun field(p:TreePath,t:MemberSelectTree,kind:ElementKind):VariableElement? {
                    val e=tr.getElement(p) as? VariableElement?:return null
                    return e.takeIf{it.kind==kind && it.enclosingElement==ownerOf(p,t) && tr.getPath(it)==null &&
                        it.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL))}
                }
                fun rootBlock(p0:TreePath):Known? {
                    val p=unwrap(p0)
                    val t=p.leaf as? MemberSelectTree?:return null
                    val e=field(p,t,ElementKind.FIELD)?:return null
                    val n=e.simpleName.toString()
                    if(e.enclosingElement!=blocks || n !in (if(hardness)hardnessBlocks else if(exactFacingWaterlogged)facingWaterloggedBlocks else stockBlocks) || !erases(e.asType(),blockType))return null
                    val q=qualify(t.expression,blocksName)?:return null
                    return Known(listOf(t)+q.nodes,q.edits,n,n)
                }
                fun enumValue(p0:TreePath,type:TypeElement,names:Set<String>):Known? {
                    val p=unwrap(p0)
                    val t=p.leaf as? MemberSelectTree?:return null
                    val e=field(p,t,ElementKind.ENUM_CONSTANT)?:return null
                    val n=e.simpleName.toString()
                    if(e.enclosingElement!=type || n !in names || !erases(e.asType(),type))return null
                    val q=qualify(t.expression,type.qualifiedName.toString())?:return null
                    return Known(listOf(t)+q.nodes,q.edits,"",n)
                }
                fun key(p0:TreePath,owner:String):Known? {
                    val p=unwrap(p0)
                    val t=p.leaf as? MemberSelectTree?:return null
                    val e=field(p,t,ElementKind.FIELD)?:return null
                    val n=e.simpleName.toString()
                    val ownerType=e.enclosingElement as? TypeElement ?:return null
                    val dest=when {
                        exactFacingWaterlogged && owner=="END_ROD" && ownerType==props && n=="FACING" &&
                            directionProperty!=null && erases(e.asType(),directionProperty) -> n
                        exactFacingWaterlogged && owner=="OAK_STAIRS" && ownerType==props && n=="WATERLOGGED" &&
                            erases(e.asType(),boolProperty) -> n
                        owner in setOf("REDSTONE_LAMP","FURNACE") && ownerType==props && n=="LIT" && erases(e.asType(),boolProperty) -> "LIT"
                        owner=="FARMLAND" && erases(e.asType(),intProperty) &&
                            (ownerType==farm && n=="MOISTURE" || ownerType==props && n==(if(legacy)"MOISTURE_0_7" else "MOISTURE")) -> "MOISTURE"
                        owner=="POWERED_RAIL" && erases(e.asType(),enumProperty) &&
                            (e.asType() as? DeclaredType)?.typeArguments?.singleOrNull()?.toString()==railEnumName &&
                            (ownerType==rail && n=="SHAPE" || ownerType==props && n=="RAIL_SHAPE_STRAIGHT") -> n
                        else -> return null
                    }
                    val q=qualify(t.expression,ownerType.qualifiedName.toString())?:return null
                    return Known(listOf(t)+q.nodes,q.edits+(renamed(t,n,dest)?:return null),owner,dest)
                }
                fun state(p0:TreePath,depth:Int):Known? {
                    if(depth>12)return null
                    val p=unwrap(p0)
                    val t=p.leaf as? MethodInvocationTree?:return null
                    val select=t.methodSelect as? MemberSelectTree?:return null
                    val receiver=TreePath(TreePath(p,select),select.expression)
                    if(t.typeArguments.isNotEmpty() || !erases(tr.getTypeMirror(p)?:return null,blockState))return null
                    val name=select.identifier.toString()
                    if(name==getDefault) {
                        val m=executable(p,blockType)?:return null
                        if(Modifier.STATIC in m.modifiers || Modifier.FINAL !in m.modifiers ||
                            !erases(m.returnType,blockState) || m.parameters.isNotEmpty() || t.arguments.isNotEmpty())return null
                        val b=rootBlock(receiver)?:return null
                        return b.copy(edits=b.edits+(renamed(select,name,"defaultBlockState")?:return null),shape=b.shape+"|default")
                    }
                    val b=state(receiver,depth+1)?:return null
                    if(name in setOf("rotate","mirror")) {
                        val m=executable(p,stateBase)?:return null
                        if(b.role!="POWERED_RAIL" || Modifier.STATIC in m.modifiers || !erases(m.returnType,blockState) ||
                            m.parameters.size!=1 || t.arguments.size!=1)return null
                        val (type,constants)=if(name=="rotate")rot to rotations else mir to mirrors
                        if(!erases(m.parameters[0].asType(),type))return null
                        val v=enumValue(TreePath(p,t.arguments.single()),type,constants)?:return null
                        return Known(b.nodes+v.nodes,b.edits+v.edits,b.role,b.shape+"|"+name+":"+v.shape)
                    }
                    if(name!=set && (name!=cycle || exactFacingWaterlogged))return null
                    val m=executable(p,holder)?:return null
                    if(Modifier.STATIC in m.modifiers || m.parameters.size!=(if(name==set)2 else 1) ||
                        t.arguments.size!=m.parameters.size || !erases(m.parameters[0].asType(),property))return null
                    val k=key(TreePath(p,t.arguments[0]),b.role)?:return null
                    val v=if(name==cycle)Known(emptyList(),emptyList(),"","cycle")else {
                        val data=unwrap(TreePath(p,t.arguments[1]))
                        when(b.role) {
                            "END_ROD" -> enumValue(data,requireNotNull(direction),directionConstants)?:return null
                            "FARMLAND" -> {
                                val i=(data.leaf as? LiteralTree)?.value as? Int?:return null
                                if(i !in 0..7 || tr.getTypeMirror(data)?.kind!=TypeKind.INT)return null
                                Known(emptyList(),emptyList(),"","n:"+i)
                            }
                            "POWERED_RAIL" -> enumValue(data,railEnum,shapes)?:return null
                            else -> {
                                if(tr.getTypeMirror(data)?.kind!=TypeKind.BOOLEAN)return null
                                Known(emptyList(),emptyList(),"","bool")
                            }
                        }
                    }
                    return Known(b.nodes+k.nodes+v.nodes,b.edits+k.edits+v.edits+
                        (renamed(select,name,if(name==cycle)"cycle" else "setValue")?:return null),
                        b.role,b.shape+"|"+k.shape+":"+v.shape)
                }
                fun value(p:TreePath,c:MethodInvocationTree,t:MemberSelectTree,role:String?):Known? {
                    if(!t.identifier.contentEquals(get) || c.arguments.size!=1 || c.typeArguments.isNotEmpty())return null
                    val m=executable(p,holder)?:return null
                    if(Modifier.STATIC in m.modifiers || m.parameters.size!=1 || !erases(m.parameters[0].asType(),property))return null
                    val b=state(TreePath(TreePath(p,t),t.expression),0)?:return null
                    if(role!=null && role!=b.role || role==null && b.role in setOf("POWERED_RAIL","END_ROD"))return null
                    val k=key(TreePath(p,c.arguments.single()),b.role)?:return null
                    val expected=when(b.role) {
                        "FARMLAND" -> "java.lang.Integer"
                        "POWERED_RAIL" -> railEnumName
                        "END_ROD" -> directionName
                        else -> "java.lang.Boolean"
                    }
                    if(tr.getTypeMirror(p)?.toString()!=expected)return null
                    return Known(b.nodes+k.nodes,b.edits+k.edits+(renamed(t,get,"getValue")?:return null),b.role,b.shape+"."+k.shape)
                }
                fun hardnessValue(p:TreePath,c:MethodInvocationTree,t:MemberSelectTree):Known? {
                    val native=hardnessMethod ?:return null
                    val positionType=position ?:return null
                    val emptyType=empty ?:return null
                    if(c.typeArguments.isNotEmpty() || c.arguments.size!=2 || executable(p,stateBase)!=native ||
                        !t.identifier.contentEquals(native.simpleName) || Modifier.STATIC in native.modifiers ||
                        tr.getTypeMirror(p)?.kind!=TypeKind.FLOAT)return null
                    val receiver=unwrap(TreePath(TreePath(p,t),t.expression))
                    val stock=state(receiver,0)?:return null
                    val rootShape=stock.role+"|default"
                    if(stock.shape!=rootShape) {
                        if(stock.shape==rootShape+"|LIT:bool" && stock.role=="FURNACE") {
                            val m=receiver.leaf as? MethodInvocationTree ?:return null
                            if((m.arguments.getOrNull(1) as? LiteralTree)?.value!=true)return null
                        } else if(stock.shape!=rootShape+"|MOISTURE:n:7" || stock.role!="FARMLAND") return null
                    }
                    val w=enumValue(TreePath(p,c.arguments[0]),emptyType,setOf("INSTANCE"))?:return null
                    val q=unwrap(TreePath(p,c.arguments[1]))
                    val coords=when(val piece=q.leaf) {
                        is NewClassTree -> {
                            val ctor=executable(q,positionType)?:return null
                            if(ctor.kind!=ElementKind.CONSTRUCTOR || ctor.parameters.map { it.asType().kind }!=List(3){TypeKind.INT} ||
                                piece.arguments.size!=3 || piece.arguments.any { tr.getTypeMirror(TreePath(q,it))?.kind!=TypeKind.INT } ||
                                piece.classBody!=null || piece.enclosingExpression!=null || piece.typeArguments.isNotEmpty())return null
                            qualify(piece.identifier,posName)?.copy(shape="new:III")?:return null
                        }
                        is MemberSelectTree -> {
                            val e=field(q,piece,ElementKind.FIELD)?:return null
                            if(e.enclosingElement!=positionType || !e.simpleName.contentEquals("ZERO") || !erases(e.asType(),positionType))return null
                            val v=qualify(piece.expression,posName)?:return null
                            Known(v.nodes+piece,v.edits,"","zero")
                        }
                        else -> return null
                    }
                    val change=renamed(t,native.simpleName.toString(),"getDestroySpeed")?:return null
                    return Known(stock.nodes+w.nodes+coords.nodes,stock.edits+w.edits+coords.edits+change,
                        stock.role,stock.shape+".hardness:"+coords.shape)
                }
                fun terminal(p:TreePath,c:MethodInvocationTree,t:MemberSelectTree):Known? {
                    if(hardness)return hardnessValue(p,c,t)
                    value(p,c,t,null)?.let { return it }
                    if(c.arguments.isNotEmpty() || c.typeArguments.isNotEmpty())return null
                    val name=t.identifier.toString()
                    if(name !in setOf("isAscending","name"))return null
                    val m=executable(p,if(name=="name")enum else railEnum)?:return null
                    if(Modifier.STATIC in m.modifiers || m.parameters.isNotEmpty() ||
                        if(name=="name")m.returnType.toString()!="java.lang.String" else m.returnType.kind!=TypeKind.BOOLEAN)return null
                    val q=unwrap(TreePath(TreePath(p,t),t.expression))
                    val read=q.leaf as? MethodInvocationTree?:return null
                    val s=read.methodSelect as? MemberSelectTree?:return null
                    if(exactFacingWaterlogged) return if(name=="name")value(q,read,s,"END_ROD")?.let{it.copy(shape=it.shape+".name")} else null
                    return value(q,read,s,"POWERED_RAIL")?.let{it.copy(shape=it.shape+"."+name)}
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
                        if(!t.isStatic && old && n in fromTo.keys) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && fromTo.keys.any { n.startsWith(it+".") }) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val found=terminal(currentPath,t,s)
                            if(found!=null) {
                                found.nodes.forEach { allowed.add(it) }
                                hits.add(Hit(mark(t),found.shape,found.edits))
                            } else if(hardness && (tr.getElement(currentPath)==hardnessMethod ||
                                s.identifier?.toString() in setOf("getBlockHardness","getDestroySpeed") &&
                                    tr.getTypeMirror(TreePath(TreePath(currentPath,s),s.expression))?.toString()==blockStateName)) {
                                blocked=true;hits.add(Hit(mark(t),null,emptyList()))
                            }
                        }
                        super.visitMethodInvocation(t,x)
                    }
                    override fun visitBinary(t:BinaryTree,x:Unit) {
                        if(!hardness && t.kind in setOf(Tree.Kind.EQUAL_TO,Tree.Kind.NOT_EQUAL_TO)) {
                            val left=state(TreePath(currentPath,t.leftOperand),0)
                            val right=state(TreePath(currentPath,t.rightOperand),0)
                            if(left!=null && right!=null) {
                                (left.nodes+right.nodes).forEach{allowed.add(it)}
                                hits.add(Hit(mark(t),left.shape+":"+t.kind+":"+right.shape,left.edits+right.edits))
                            }
                        }
                        super.visitBinary(t,x)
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
                    if((e in moved || e is VariableElement && e.enclosingElement in moved) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(old && hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString() in fromTo.keys } ?:
                        scanned.firstOrNull { it.leaf.toString() in fromTo.keys }?.leaf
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
                require(!Files.isSymbolicLink(f)) { "Redirected production stock-block-state source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production stock-block-state source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Stock-state cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==active) { "Expected selected stock-state profile and two independently pinned stock SDKs" }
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
                return held(if(hardness)"Closed stock hardness requires a proven native state, exact empty reader and fresh or ZERO position; open world and dynamic positions are held"
                    else "Stock-states require fresh exact stock locations or ZERO, bounded chain depth, primitive steps, exact enum constants and scalar/coordinate-tag observation; nullable or mutable inputs and open calls are held")
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedByDescending { it.start }
                require(edits.zipWithNext().all { (x,y) -> y.end <= x.start }) { "Overlapping stock-block-state source edits" }
                file.copy(text=edits.fold(file.text) { s,e -> s.replaceRange(e.start,e.end,e.replacement) })
            }
            val (b,targetValid)=check(output,new,false,RuleExecution())
            if (!targetValid || b.values.any { it.blocked || it.hits.any { r -> r.constant==null } } ||
                a.any { (p,u) -> u.hits.map { it.constant } !=
                    b.getValue(p).hits.map { it.constant } })
                return held("Emitted stock state did not rebind to equivalent target native state, property and observation")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Stock-state proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,if(hardness)"Preserve native stock hardness and caller operand evaluation"
                    else "Move a closed vanilla state property trace without changing canonical state, rotation, mirroring or observations",it.before,it.after,Confidence.HIGH,active)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed stock-block-state proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-stock-block-state-v1"
        const val facingWaterloggedProfile="forge-native-java-stock-facing-waterlogged-v1"
        private val facingWaterloggedBlocks=setOf("END_ROD","OAK_STAIRS")
        private val directionConstants=setOf("NORTH","SOUTH","EAST","WEST","UP","DOWN")
        const val hardnessProfile="forge-native-java-stock-block-hardness-v1"
        private val hardnessBlocks=setOf("AIR","STONE","DIRT","GLASS","BEDROCK","OBSIDIAN","WATER","FURNACE",
            "REDSTONE_LAMP","SAND","OAK_LOG","IRON_ORE","ICE","BARRIER","LAVA","FARMLAND","POWERED_RAIL","SNOW")
        private val stockBlocks=setOf("FARMLAND","POWERED_RAIL","REDSTONE_LAMP","FURNACE")
        private val shapes=setOf("NORTH_SOUTH","EAST_WEST","ASCENDING_EAST","ASCENDING_WEST","ASCENDING_NORTH","ASCENDING_SOUTH")
        private val rotations=setOf("NONE","CLOCKWISE_90","CLOCKWISE_180","COUNTERCLOCKWISE_90")
        private val mirrors=setOf("NONE","LEFT_RIGHT","FRONT_BACK")
    }
}
