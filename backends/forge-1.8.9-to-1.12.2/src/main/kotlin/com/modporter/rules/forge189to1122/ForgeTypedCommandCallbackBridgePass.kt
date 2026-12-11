package com.modporter.rules.forge189to1122

import com.sun.source.tree.*
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import java.nio.file.Path
import javax.lang.model.element.*
import javax.lang.model.type.DeclaredType

/** Preserve the authored legacy command API and bridge genuine target ICommand dispatch. */
internal object ForgeTypedCommandCallbackBridge {
    private const val base="net.minecraft.command.CommandBase"
    private const val command="net.minecraft.command.ICommand"
    private const val sender="net.minecraft.command.ICommandSender"
    private const val server="net.minecraft.server.MinecraftServer"
    private const val failure="net.minecraft.command.CommandException"
    private const val string="java.lang.String"
    private const val strings="java.lang.String[]"
    private data class Slot(val old: String,val next: String,val result: String,
                            val args: List<String>,val serverArg: Boolean=false,val throwsCommand: Boolean=false) {
        val targetArgs: List<String> get() = (if(serverArg) listOf(server) else emptyList())+args
    }
    private val required=listOf(
        Slot("getCommandName","getName",string,emptyList()),
        Slot("getCommandUsage","getUsage",string,listOf(sender)),
        Slot("processCommand","execute","void",listOf(sender,strings),serverArg=true,throwsCommand=true))
    private val permission=Slot("canCommandSenderUseCommand","checkPermission","boolean",listOf(sender),serverArg=true)
    private val aliases=Slot("getCommandAliases","getAliases","java.util.List<java.lang.String>",emptyList())
    private val optional=listOf(permission,aliases)
    private val known=required+optional
    private val reflect=setOf("getMethod","getDeclaredMethod","getMethods","getDeclaredMethods",
        "findVirtual","findSpecial","findStatic","unreflect","unreflectSpecial")
    private data class Edit(val from: Int,val until: Int,val replacement: String)
    private data class Match(val type: String,val old: String,val sourceBody: String,val modifiers: Set<Modifier>)
    private data class Plan(val edits: List<Edit>,val matches: List<Match>,val lines: List<Int>)

    fun prepare(planner: ForgeTypedRegistryFieldPlanner, src: Map<Path,String>, old: Path, target: Path, write: Boolean):
        List<ForgeTypedRegistryFieldPlanner.Prepared> {
        require(src.values.none { "\\u" in it }) { "Unicode escapes are outside the exact command callback bridge" }
        val before=try {
            planner.analyze(src,listOf(old),"old") { graph ->
                val plans=graph.associate { it.file to inspect(it,src.getValue(it.file),false) }
                if(plans.values.any { it.matches.isNotEmpty() }) graph.forEach(::requireUnobservedBridgeNames)
                plans
            }
        } catch(failed: ForgeTypedRegistryFieldPlanner.AttributionFailure) {
            try { planner.analyze(src,listOf(target),"target") {} }
            catch (_: ForgeTypedRegistryFieldPlanner.AttributionFailure) { throw failed }
            return emptyList()
        }.filterValues { it.matches.isNotEmpty() }
        if(before.isEmpty()) return emptyList()
        require(!write || before.size==1) { "Command callback bridge writes only one guarded Java unit" }
        val staged=src.toMutableMap()
        before.forEach { (path,plan) ->
            val edits=plan.edits.sortedBy(Edit::from)
            require(edits.zipWithNext().none { (a,b) -> a.until>b.from }) { "Overlapping command callback edit ranges" }
            staged[path]=StringBuilder(src.getValue(path)).apply {
                edits.asReversed().forEach { replace(it.from,it.until,it.replacement) }
            }.toString()
        }
        planner.analyze(staged,listOf(target),"target") { graph ->
            graph.filter { it.file in before }.forEach { scope ->
                val got=inspect(scope,staged.getValue(scope.file),true)
                require(got.matches==before.getValue(scope.file).matches) {
                    "Target could not prove preserved public command bodies and exact native dispatch"
                }
            }
        }
        return before.map { (path,plan) ->
            ForgeTypedRegistryFieldPlanner.Prepared(path,staged.getValue(path),plan.lines)
        }
    }

    private fun requireUnobservedBridgeNames(scope: ForgeTypedRegistryFieldPlanner.Scope)=with(scope) {
        fun hold(t: Tree,reason: String): Nothing {
            val line=unit.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(unit,t)).toInt()
            throw ForgeTypedRegistryFieldPlanner.HeldField(file,line,reason)
        }
        fun check(t: Tree,p: TreePath) {
            val e=trees.getElement(p) as? ExecutableElement ?: return
            if (e.simpleName.toString() in reflect &&
                (e.enclosingElement as? TypeElement)?.qualifiedName?.toString() in setOf("java.lang.Class","java.lang.invoke.MethodHandles.Lookup")) {
                hold(t,"Cohort observes method names through reflection; native command bridge remains unproved")
            }
        }
        object : TreePathScanner<Unit,Unit>() {
            override fun visitMethodInvocation(t: MethodInvocationTree,u: Unit?) {
                check(t,TreePath(currentPath,t.methodSelect))
                super.visitMethodInvocation(t,u)
            }
            override fun visitMemberReference(t: MemberReferenceTree,u: Unit?) {
                check(t,currentPath)
                super.visitMemberReference(t,u)
            }
        }.scan(unit,null)
    }

    private fun inspect(scope: ForgeTypedRegistryFieldPlanner.Scope,text: String,staged: Boolean): Plan = with(scope) {
        val edits=mutableListOf<Edit>()
        val matches=mutableListOf<Match>()
        val lines=mutableListOf<Int>()
        fun elem(p: TreePath)=trees.getElement(p)
        fun pos(t: Tree)=trees.sourcePositions.getStartPosition(unit,t).toInt()
        fun end(t: Tree)=trees.sourcePositions.getEndPosition(unit,t).toInt()
        fun line(t: Tree)=unit.lineMap.getLineNumber(pos(t).toLong()).toInt()
        fun stock(e: Element?,name: String)=e is TypeElement && e.qualifiedName.contentEquals(name) && trees.getPath(e)==null
        fun hold(t: Tree,reason: String): Nothing=throw ForgeTypedRegistryFieldPlanner.HeldField(file,line(t),reason)
        fun signature(m: ExecutableElement,slot: Slot,target: Boolean)=
            m.returnType.toString()==slot.result && !m.isVarArgs && m.typeParameters.isEmpty() &&
                m.parameters.map { it.asType().toString() }==(if(target) slot.targetArgs else slot.args)
        fun nativeSlot(slot: Slot,target: Boolean): ExecutableElement? {
            val e=elements.getTypeElement(command)
            if(!stock(e,command)) return null
            return e.enclosedElements.filterIsInstance<ExecutableElement>().singleOrNull {
                it.simpleName.contentEquals(if(target) slot.next else slot.old) &&
                    it.modifiers==setOf(Modifier.PUBLIC,Modifier.ABSTRACT) && signature(it,slot,target)
            }
        }
        fun exactOverride(path: TreePath,mt: MethodTree): AnnotationTree? {
            val a=mt.modifiers.annotations.singleOrNull() ?: return null
            return a.takeIf { it.arguments.isEmpty() &&
                stock(elem(TreePath(TreePath(TreePath(path,mt.modifiers),a),a.annotationType)),"java.lang.Override") }
        }
        fun render(slot: Slot): String {
            val names=slot.args.indices.map { "modPorterArg$it" }
            val formal=(if(slot.serverArg) listOf("final $server modPorterServer") else emptyList())+
                slot.args.zip(names).map { (t,n) -> "final $t $n" }
            val thrown=if(slot.throwsCommand) " throws $failure" else ""
            val returned=if(slot.result=="void") "" else "return "
            return "\n    @java.lang.Override\n    public ${slot.result} ${slot.next}(${formal.joinToString(", ")})$thrown { "+
                "$returned"+"this.${slot.old}(${names.joinToString(", ")}); }\n"
        }
        for (cls in unit.typeDecls.filterIsInstance<ClassTree>()) {
            val tp=TreePath(TreePath(unit),cls)
            val author=elem(tp) as? TypeElement ?: continue
            if(!stock((author.superclass as? DeclaredType)?.asElement(),base)) continue
            val methods=author.enclosedElements.filterIsInstance<ExecutableElement>()
            if(methods.none { m -> required.any { it.old==m.simpleName.toString() } }) continue
            if(cls.kind!=Tree.Kind.CLASS || Modifier.FINAL !in author.modifiers || author.typeParameters.isNotEmpty() ||
                author.interfaces.isNotEmpty())
                hold(cls,"Expected a final direct native CommandBase class; open authorization inheritance is outside this proof")
            if(methods.any { m ->
                    m.simpleName.contentEquals("addTabCompletionOptions") || m.simpleName.contentEquals("getTabCompletions")
                })
                hold(cls,"Authored command tab completion has a different native position descriptor; preserve it until independently proved")
            val chosen=required+optional.filter { slot -> methods.any { it.simpleName.contentEquals(slot.old) } }
            if(!staged && methods.any { m -> known.any { m.simpleName.contentEquals(it.next) } })
                hold(cls,"Competing modern command callback is already declared")
            if(staged && methods.count { m -> known.any { m.simpleName.contentEquals(it.next) } }!=chosen.size)
                hold(cls,"Unexpected target command callback overload")
            for(slot in chosen) {
                val legacy=methods.singleOrNull { it.simpleName.contentEquals(slot.old) }
                    ?: hold(cls,"Each required legacy command callback must have one exact declaration: ${slot.old}")
                val lp=trees.getPath(legacy) ?: hold(cls,"Expected open authored legacy command source method")
                val lt=lp.leaf as? MethodTree ?: hold(cls,"No exact legacy command declaration")
                val body=lt.body ?: hold(lt,"Legacy command callback has no authored body")
                if(!signature(legacy,slot,false) || Modifier.PUBLIC !in legacy.modifiers ||
                    legacy.modifiers.any { it !in setOf(Modifier.PUBLIC,Modifier.FINAL,Modifier.SYNCHRONIZED) } ||
                    (if(slot.throwsCommand) legacy.thrownTypes.any { it.toString()!=failure } else legacy.thrownTypes.isNotEmpty()))
                    hold(lt,"Legacy command callback has an unproved dispatch descriptor or modifiers")
                val a=pos(body);val b=end(body)
                if(a<0 || b !in (a+1)..text.length) hold(lt,"No exact authored command body span")
                if(!staged) {
                    val native=nativeSlot(slot,false)
                    if(native==null || !elements.overrides(legacy,native,author))
                        hold(lt,"Legacy callback does not override the pinned native ICommand slot")
                    if(lt.modifiers.annotations.isNotEmpty()) {
                        val ann=exactOverride(lp,lt) ?: hold(lt,"Other command annotations are not migrated")
                        val l=pos(ann);val h=end(ann)
                        if(l<0 || h !in (l+1)..a) hold(lt,"No exact old command Override annotation range")
                        edits+=Edit(l,h,"")
                    }
                } else {
                    val bridge=methods.singleOrNull { it.simpleName.contentEquals(slot.next) }
                        ?: hold(lt,"Missing target command bridge")
                    val bp=trees.getPath(bridge) ?: hold(lt,"Missing target command bridge source")
                    val bt=bp.leaf as? MethodTree ?: hold(lt,"Unexpected target command bridge source")
                    val native=nativeSlot(slot,true)
                    val body2=bt.body ?: hold(bt,"Missing target command relay")
                    val st=body2.statements.singleOrNull() ?: hold(bt,"Target command relay must invoke the old method once")
                    val invocation=(if (slot.result=="void") (st as? ExpressionStatementTree)?.expression
                                    else (st as? ReturnTree)?.expression) as? MethodInvocationTree
                        ?: hold(bt,"Target command relay returned or executed an unproved expression")
                    val q=invocation.methodSelect as? MemberSelectTree ?: hold(bt,"Exact virtual legacy receiver required")
                    val ip=TreePath(TreePath(TreePath(bp,body2),st),invocation)
                    val ordinary=if(slot.serverArg) bridge.parameters.drop(1) else bridge.parameters
                    if(lt.modifiers.annotations.isNotEmpty() || native==null || !signature(bridge,slot,true) ||
                        bridge.modifiers!=setOf(Modifier.PUBLIC) || !elements.overrides(bridge,native,author) ||
                        exactOverride(bp,bt)==null || q.expression.toString()!="this" || elem(TreePath(ip,q))!=legacy ||
                        invocation.arguments.size!=ordinary.size ||
                        !invocation.arguments.zip(ordinary).all { (x,p) -> x is IdentifierTree && elem(TreePath(ip,x))==p })
                        hold(bt,"Target command relay does not preserve exact receiver, arguments, and native slot")
                }
                matches+=Match(author.qualifiedName.toString(),slot.old,text.substring(a,b),legacy.modifiers.toSet())
                lines+=line(lt)
            }
            if(!staged) {
                val tail=end(cls)-1
                if(tail !in text.indices || text[tail]!='}') hold(cls,"No exact native command class insertion point")
                edits+=Edit(tail,tail,chosen.joinToString("") { render(it) })
            }
        }
        return Plan(edits,matches,lines)
    }
}

internal class ForgeTypedCommandCallbackBridgePass(inputs: Path):
    ForgeTypedRegistryFieldPass(inputs,schema,profile,targetAuthority,explicitPlanner=ForgeTypedCommandCallbackBridge::prepare) {
    companion object {
        const val profile="forge1122-typed-native-command-callback-bridge-v1"
        private const val targetAuthority="99032fd3473bce1077ac0b04ebf06332e2a1549217343ed236debbec602163d1"
        private val schema=TypedRegistryFieldSchema("net.minecraft.command.CommandBase","",emptyList())
    }
}
