package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.Range
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.ImportDeclaration
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.Parameter
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.ArrayAccessExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.DoubleLiteralExpr
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.IntegerLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.SimpleName
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.github.javaparser.ast.expr.UnaryExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ForStmt
import com.github.javaparser.ast.type.ArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType
import com.github.javaparser.ast.type.TypeParameter
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Guard exact built-in World reads of a fresh typed position; this never rewrites a ray. */
internal class ForgeLegacyWorldBlockReadClosurePass(private val capabilityVerified:Boolean) : Pass {
    override val name = "Forge exact legacy world block reads from fresh native positions"
    override val order = 2
    override fun analyze(projectDir: Path) = process(projectDir, false)
    override fun apply(projectDir: Path) = process(projectDir, true)

    private data class UnitSource(val path: Path, val text: String, val unit: CompilationUnit,
                                  val preimage: Forge189SourcePreimage.Snapshot) {
        private val starts = listOf(0) + Regex("\\r\\n|\\r|\\n").findAll(text).map { it.range.last + 1 }.toList()
        fun at(range: Range, before: String): Int? {
            if (range.begin.line != range.end.line || range.end.column - range.begin.column + 1 != before.length) return null
            return starts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1)?.takeIf { text.startsWith(before, it) }
        }
    }
    private data class Edit(val offset: Int, val change: Change)

    data class PlannedEdit(val file:Path,val offset:Int,val change:Change)
    data class Plan(val result:PassResult,val edits:List<PlannedEdit>)
    fun plan(dir:Path):Plan {
        val out=mutableListOf<PlannedEdit>()
        return Plan(process(dir,false,out),out)
    }

    private fun process(project: Path, write: Boolean, output:MutableList<PlannedEdit>?=null): PassResult {
        if(!capabilityVerified) return PassResult(name,emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8).setTabSize(1))
        val errors = mutableListOf<String>()
        val sources = mutableListOf<UnitSource>()
        try {
            Files.walk(project).use { files ->
                files.filter { p -> Files.isRegularFile(p, NOFOLLOW_LINKS) && p.fileName.toString().endsWith(".java") &&
                    project.relativize(p).none { it.toString() in ignored } }.sorted().forEach { p ->
                    val preimage = Forge189SourcePreimage.capture(p)
                    val text = preimage.text
                    val read = parser.parse(text)
                    val u = read.result.orElse(null)
                    if (!read.isSuccessful || u == null) errors += "Unparsed Java prevents safe native world block read source inventory: $p"
                    else sources += UnitSource(p, text, u, preimage)
                }
            }
        } catch (failure: Exception) { return PassResult(name, emptyList(), errors = listOf("Could not inventory world block reads: ${failure.message}")) }
        if (errors.isNotEmpty()) return PassResult(name, emptyList(), errors = errors)
        if(sources.any { s ->
            s.unit.findAll(TypeDeclaration::class.java).any { it.nameAsString in reserved } ||
            s.unit.findAll(TypeParameter::class.java).any { it.nameAsString in reserved } ||
            s.unit.findAll(MethodDeclaration::class.java).any { it.nameAsString in dispatchNames } ||
            s.unit.findAll(StringLiteralExpr::class.java).any { it.asString() in dispatchNames || it.asString()==oldPos }
        }) return PassResult(name,emptyList())
        val changes=mutableListOf<Change>()
        for(s in sources){
            val u=s.unit
            val imported=exactImport(u,oldPos) ?: continue
            if(u.imports.any { it.isStatic||it.isAsterisk } ||
                u.findAll(VariableDeclarator::class.java).any { it.nameAsString in reserved } ||
                u.findAll(Parameter::class.java).any { it.nameAsString in reserved }) continue
            val names=u.findAll(SimpleName::class.java).filter { it.identifier=="BlockPos" }
            if(names.size!=2) continue
            val local=names.mapNotNull { n ->
                val t=n.parentNode.orElse(null) as? ClassOrInterfaceType ?: return@mapNotNull null
                (t.parentNode.orElse(null) as? VariableDeclarator)?.takeIf { it.type===t }
            }.singleOrNull()?:continue
            val valid=closed(u,local)?:continue
            if(names.none { it===valid.typeName }) continue
            val edits=mutableListOf<Edit>()
            fun add(at:Int,line:Int,before:String,after:String){
                edits+=Edit(at,Change(s.path,line,"Preserve the 1.8.9 finite X/Z world read",
                    before,after,Confidence.HIGH,"forge189-native-legacy-world-block-read"))
            }
            val where=imported.name.range.orElse(null)?:continue
            add(s.at(where,oldPos)?:continue,where.begin.line,oldPos,newPos)
            for(call in valid.reads){
                val recv=call.scope.orElse(null) as? NameExpr ?: break
                val r=recv.range.orElse(null)?:break
                val n=call.name.range.orElse(null)?:break
                val start=s.at(r,recv.nameAsString)?:break
                val method=s.at(n,"getBlockState")?:break
                if(r.begin.line!=n.end.line || method<=start)break
                val open=s.text.indexOf('(',method+"getBlockState".length)
                if(open<=method)break
                val prefix=s.text.substring(start,open+1)
                if(!Regex(Regex.escape(recv.nameAsString)+"""[ \t]*\.[ \t]*getBlockState[ \t]*\(""").matches(prefix))break
                add(start,r.begin.line,prefix,"$runtime.read(\"$abi\", ${recv.nameAsString}, ")
            }
            if(edits.size!=valid.reads.size+1)continue
            if(write)try {
                var after=s.text
                for((at,c) in edits.sortedByDescending { it.offset })after=after.replaceRange(at,at+c.before.length,c.after)
                if(!parser.parse(after).isSuccessful){errors+="Changed block-read source does not parse: ${s.path}";continue}
                Forge189SourcePreimage.replace(s.preimage,after)
            }catch(e:Exception){errors+="Could not update legacy block read ${s.path}: ${e.message}";continue}
            changes+=edits.map { it.change }
            output?.addAll(edits.map { PlannedEdit(s.path,it.offset,it.change) })
        }
        return PassResult(name,changes,errors)
    }
    private data class Closed(val typeName:SimpleName,val reads:List<MethodCallExpr>)
    private fun closed(u:CompilationUnit,local:VariableDeclarator):Closed? {
        val made=local.initializer.orElse(null) as? ObjectCreationExpr?:return null
        val declared=local.type as? ClassOrInterfaceType?:return null
        val method=local.findAncestor(MethodDeclaration::class.java).orElse(null)?:return null
        if(!plain(made.type,"BlockPos") || !plain(declared,"BlockPos") || made.anonymousClassBody.isPresent ||
           made.scope.isPresent || made.typeArguments.isPresent || made.arguments.size!=3 ||
           local.parentNode.orElse(null) !is VariableDeclarationExpr || !direct(local,method) ||
           method.parameters.any { it.nameAsString==local.nameAsString } ||
           method.findAll(VariableDeclarator::class.java).count { it.nameAsString==local.nameAsString }!=1) return null
        val y=made.arguments[1] as? FieldAccessExpr?:return null
        if(y.nameAsString!="posY" || !nativeFormal(u,method,y.scope,player))return null
        val n=(y.scope as? NameExpr)?.nameAsString ?:return null
        fun axis(e:Node,k:String):Boolean {
            val sum=e as? BinaryExpr
            val f=(sum?.left?:e) as? FieldAccessExpr?:return false
            return f.nameAsString==k && (f.scope as? NameExpr)?.nameAsString==n &&
                   (sum==null || (sum.operator in setOf(BinaryExpr.Operator.PLUS,BinaryExpr.Operator.MINUS) && offset(method,sum.right)))
        }
        if(!axis(made.arguments[0],"posX")||!axis(made.arguments[2],"posZ"))return null
        val reads=mutableListOf<MethodCallExpr>()
        for(use in method.findAll(NameExpr::class.java).filter { it.nameAsString==local.nameAsString }){
            if(!direct(use,method))return null
            var c=use.parentNode.orElse(null) as? MethodCallExpr?:return null
            var arg:Node=use
            if(c.scope.orElse(null)===use && c.nameAsString in setOf("up","down")){
                if(c.typeArguments.isPresent||c.arguments.size>1||c.arguments.any { it !is IntegerLiteralExpr })return null
                arg=c;c=c.parentNode.orElse(null) as? MethodCallExpr?:return null
            }
            if(c.typeArguments.isPresent||c.arguments.firstOrNull()!==arg)return null
            if(c.nameAsString=="getBlockState"&&c.arguments.size==1&&nativeFormal(u,method,c.scope.orElse(null),world))reads+=c
            else if(arg!==use||c.nameAsString!="moveToBlockPosAndAngles"||c.arguments.size!=3||
                !nativeMover(u,method,c.scope.orElse(null)))return null
        }
        return reads.takeIf { it.isNotEmpty() }?.let { Closed(made.type.name,it) }
    }
    private fun nativeMover(u:CompilationUnit,m:MethodDeclaration,expr:Node?):Boolean {
        if(movers.any { nativeFormal(u,m,expr,it) })return true
        val n=expr as? NameExpr?:return false
        val t=earlier(m,n)?.type as? ClassOrInterfaceType ?:return false
        val fq=movers.singleOrNull { it.substringAfterLast('.')==t.nameAsString } ?:return false
        return plain(t,t.nameAsString)&&exactImport(u,fq)!=null&&m.parameters.none { it.nameAsString==n.nameAsString }
    }
    private fun offset(m:MethodDeclaration,e:Node):Boolean=when(e){
        is IntegerLiteralExpr,is DoubleLiteralExpr -> true
        is UnaryExpr -> e.operator in unary && offset(m,e.expression)
        is BinaryExpr -> e.operator in binary && offset(m,e.left) && offset(m,e.right)
        is NameExpr -> {
            val t=earlier(m,e)?.type ?: m.parameters.singleOrNull { it.nameAsString==e.nameAsString }?.type
            (t as? PrimitiveType)?.type in scalar
        }
        is ArrayAccessExpr -> {
            val n=e.name as? NameExpr
            val t=n?.let { earlier(m,it)?.type } as? ArrayType
            (t?.componentType as? PrimitiveType)?.type==PrimitiveType.Primitive.INT && offset(m,e.index)
        }
        else -> false
    }
    private fun earlier(m:MethodDeclaration,n:NameExpr):VariableDeclarator? {
        val v=m.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString==n.nameAsString }?:return null
        val from=v.range.orElse(null)?.end?:return null
        val to=n.range.orElse(null)?.begin?:return null
        if(!from.isBefore(to))return null
        val d=v.parentNode.orElse(null) as? VariableDeclarationExpr?:return null
        val p=d.parentNode.orElse(null)
        val scope=when(p){
            is ExpressionStmt -> p.parentNode.orElse(null) as? BlockStmt
            is ForStmt -> p.takeIf { it.initialization.any { item -> item===d } }
            else -> null
        }?:return null
        return v.takeIf { generateSequence<Node>(n) { it.parentNode.orElse(null) }.any { it===scope } }
    }
    private fun nativeFormal(u:CompilationUnit,m:MethodDeclaration,n:Node?,fq:String)=
        Forge189TypedCallbackScope.bindsNativeFormal(u,m,n,fq)
    private fun plain(t:ClassOrInterfaceType,s:String)=t.nameAsString==s&&!t.scope.isPresent&&
        !t.typeArguments.isPresent&&t.annotations.isEmpty()
    private fun exactImport(u:CompilationUnit,fq:String):ImportDeclaration? =
        u.imports.filter { it.name.identifier==fq.substringAfterLast('.') }.singleOrNull()?.takeIf { it.nameAsString==fq }
    private fun direct(n:Node,m:MethodDeclaration)=generateSequence<Node>(n.parentNode.orElse(null)){it.parentNode.orElse(null)}
        .takeWhile { it!==m }.none { it is TypeDeclaration<*> || it is com.github.javaparser.ast.expr.LambdaExpr ||
                                 (it is ObjectCreationExpr && it.anonymousClassBody.isPresent) }
    companion object {
        const val abi="forge1122-legacy-world-block-state/1"
        private const val oldPos="net.minecraft.util.BlockPos"
        private const val newPos="net.minecraft.util.math.BlockPos"
        private const val runtime="com.modporter.runtime.forge1122.legacy.LegacyWorldBlockState"
        private const val world="net.minecraft.world.World"
        private const val player="net.minecraft.entity.player.EntityPlayer"
        private val ignored=setOf(".git",".gradle","build")
        private val dispatchNames=setOf("getBlockState","func_180495_p","moveToBlockPosAndAngles","func_174828_a")
        private val reserved=setOf("BlockPos","World","EntityPlayer","LegacyWorldBlockState")
        private val movers=setOf("net.minecraft.entity.Entity","net.minecraft.entity.EntityLiving",
            "net.minecraft.entity.EntityCreature",player)
        private val unary=setOf(UnaryExpr.Operator.PLUS,UnaryExpr.Operator.MINUS)
        private val binary=setOf(BinaryExpr.Operator.PLUS,BinaryExpr.Operator.MINUS,BinaryExpr.Operator.MULTIPLY)
        private val scalar=setOf(PrimitiveType.Primitive.BYTE,PrimitiveType.Primitive.SHORT,
            PrimitiveType.Primitive.INT,PrimitiveType.Primitive.FLOAT,PrimitiveType.Primitive.DOUBLE)
    }
}
