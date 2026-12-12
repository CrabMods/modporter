package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Preserve a uniquely captured Forge block provider and its actual old native item-copy consumer. */
internal object Forge1192BlockItemTagsDatagen : Pass {
    override val name = "Forge 1.19.2 native block-to-item tag copy ownership"
    override val order = 25
    private const val pack = "net.minecraft.data.PackOutput"
    private const val generator = "net.minecraft.data.DataGenerator"
    private const val event = "net.minecraftforge.data.event.GatherDataEvent"
    private const val forgeBlocks = "net.minecraftforge.common.data.BlockTagsProvider"
    private const val nativeBlocks = "net.minecraft.data.tags.BlockTagsProvider"
    private const val items = "net.minecraft.data.tags.ItemTagsProvider"
    private const val actualBlock = "net.minecraft.world.level.block.Block"
    private const val holder = "net.minecraft.core.HolderLookup"
    private const val future = "java.util.concurrent.CompletableFuture"
    private const val helper = "net.minecraftforge.common.data.ExistingFileHelper"

    private data class Unit(val path: Path, val text: String, val ast: CompilationUnit, val owner: ClassOrInterfaceDeclaration) {
        val pkg get() = ast.packageDeclaration.orElseThrow().nameAsString
        val name get() = owner.nameAsString
        val fqn get() = "$pkg.$name"
        fun import(fqn: String) = ast.imports.singleOrNull { !it.isStatic && !it.isAsterisk && it.nameAsString == fqn }
    }
    private data class Edit(val first: Int, val last: Int, val after: String)

    override fun analyze(projectDir: Path) = transfer(projectDir, false)
    override fun apply(projectDir: Path) = transfer(projectDir, true)

    private fun transfer(root: Path, write: Boolean): PassResult {
        val main = root.resolve("src/main/java")
        if (!Files.isDirectory(main)) return PassResult(name, emptyList())
        val content = Files.walk(main).use { p ->
            p.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(".java") }
                .sorted().toList().associateWith { it.readText() }
        }
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val edits = linkedMapOf<Path, MutableList<Edit>>()
        val changes = mutableListOf<Change>()
        fun reject(file: Path, why: String) = PassResult(name, emptyList(), errors = listOf("Unproved native block-to-item tag datagen ($why): $file"))
        fun parse(path: Path, source: String): Unit? {
            val result = parser.parse(source)
            val ast = result.result.orElse(null) ?: return null
            if (!result.isSuccessful || ast.packageDeclaration.isEmpty) return null
            val cls = ast.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return null
            val entry = Unit(path, source, ast, cls)
            return entry.takeIf { main.relativize(path).toString().replace('\\', '/') == entry.fqn.replace('.', '/') + ".java" }
        }
        fun position(u: Unit, node: Node): Pair<Int,Int>? {
            val range = node.range.orElse(null) ?: return null
            val lines = u.text.split('\n')
            val from = lines.take(range.begin.line - 1).sumOf { it.length + 1 } + range.begin.column - 1
            val to = lines.take(range.end.line - 1).sumOf { it.length + 1 } + range.end.column
            return (from to to).takeIf { from in 0 until to && to <= u.text.length }
        }
        fun edit(u: Unit, node: Node, after: String, expected: String): Boolean {
            val (from,to) = position(u,node) ?: return false
            if (u.text.substring(from,to).replace("\r\n","\n") != expected) return false
            edits.getOrPut(u.path) { mutableListOf() } += Edit(from,to,after)
            return true
        }
        fun drop(u: Unit, kept: Node, removed: Node): Boolean {
            val (_,anchor) = position(u,kept) ?: return false
            val (start,end) = position(u,removed) ?: return false
            if (anchor > start || !u.text.substring(anchor,start).matches(Regex("""\s*,\s*"""))) return false
            edits.getOrPut(u.path) { mutableListOf() } += Edit(anchor,end,"")
            return true
        }
        val blocks = mutableListOf<Unit>()
        val itemUnits = mutableListOf<Unit>()
        for ((file,sourceText) in content) {
            if (pack !in sourceText || forgeBlocks !in sourceText && items !in sourceText) continue
            val u=parse(file,sourceText) ?: return reject(file,"owned source file")
            val base=u.owner.extendedTypes.singleOrNull()?.asString()
            if (base=="BlockTagsProvider" && u.import(forgeBlocks)!=null) blocks+=u
            if (base=="ItemTagsProvider" && u.import(items)!=null) itemUnits+=u
        }
        if(blocks.isEmpty() && itemUnits.isEmpty()) return PassResult(name,emptyList())
        val block=blocks.singleOrNull() ?: return reject(main,"one unambiguous authored block provider")
        val item=itemUnits.singleOrNull() ?: return reject(main,"one unambiguous authored item copy provider")
        if(block.name==item.name) return reject(main,"distinct provider owners")
        val sourcePackages = content.keys.map { main.relativize(it.parent).toString().replace('\\', '/').replace('/', '.') }.toSet()
        fun resolves(u: Unit, p: Unit, creation: ObjectCreationExpr): Boolean {
            val type = creation.type.nameWithScope
            if (type == p.fqn) return true
            if (type != p.name) return false
            val explicit = u.ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier == p.name }
            if (explicit.isNotEmpty()) return explicit.singleOrNull()?.nameAsString == p.fqn
            if (u.pkg == p.pkg) return true
            val wildcard = u.ast.imports.filter { !it.isStatic && it.isAsterisk }.map { it.nameAsString }
            return p.pkg in wildcard && wildcard.all { it in sourcePackages } &&
                content.keys.count { it.fileName.toString() == "${p.name}.java" } == 1
        }
        for((u,isBlock) in listOf(block to true,item to false)){
            if(listOf(pack,holder,future,helper).any { u.import(it)==null } || u.import(generator)!=null ||
                u.import(nativeBlocks)!=null || (!isBlock && u.import(actualBlock)==null) ||
                u.ast.imports.any { it.isStatic && it.isAsterisk })
                return reject(u.path,"actual native constructor and import owners")
            if(u.ast.findAll(ObjectCreationExpr::class.java).any { it.type.nameAsString in setOf(block.name,item.name) } ||
                u.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                    it.identifier=="new" && it.scope.toString().substringAfterLast('.') in setOf(block.name,item.name)
                }) return reject(u.path,"other provider construction")
            val ctor=u.owner.constructors.singleOrNull() ?: return reject(u.path,"one provider constructor")
            val expected=if(isBlock) listOf("PackOutput","CompletableFuture<HolderLookup.Provider>","ExistingFileHelper")
                else listOf("PackOutput","CompletableFuture<HolderLookup.Provider>","CompletableFuture<TagLookup<Block>>","ExistingFileHelper")
            if(ctor.parameters.map { it.type.asString() }!=expected) return reject(u.path,"reviewed provider signature")
            val arg=ctor.parameters[0];val lookup=ctor.parameters[1];val helperArg=ctor.parameters.last()
            val callback=u.owner.getMethodsByName("addTags").singleOrNull() ?: return reject(u.path,"one native addTags callback")
            val cb=callback.parameters.singleOrNull()?.takeIf { it.type.asString()=="HolderLookup.Provider" }
                ?: return reject(u.path,"reviewed lookup callback argument")
            if(callback.isStatic || !callback.type.isVoidType || callback.annotations.none { it.nameAsString=="Override" } ||
                callback.body.isEmpty || callback.findAll(NameExpr::class.java).any { it.nameAsString==cb.nameAsString })
                return reject(u.path,"native callback must not consume lookup")
            val superCall=ctor.body.statements.singleOrNull() as? ExplicitConstructorInvocationStmt ?: return reject(u.path,"only native super")
            if(superCall.isThis || superCall.expression.isPresent || superCall.arguments.size!=(if(isBlock) 4 else 5) ||
                superCall.arguments[0].toString()!=arg.nameAsString || superCall.arguments[1].toString()!=lookup.nameAsString ||
                superCall.arguments.last().toString()!=helperArg.nameAsString ||
                listOf(arg,lookup,helperArg).any { arg0 -> u.ast.findAll(NameExpr::class.java).count { it.nameAsString==arg0.nameAsString }!=1 } ||
                u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="HolderLookup" }!=2 ||
                u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="PackOutput" }!=1 ||
                u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="CompletableFuture" }!=(if(isBlock) 1 else 2))
                return reject(u.path,"closed owner and passthrough")
            if(isBlock) {
                if(!edit(u,u.import(forgeBlocks)!!.name,nativeBlocks,forgeBlocks)) return reject(u.path,"exact native block tag owner")
            } else {
                val blockLookup=ctor.parameters[2]
                if(superCall.arguments[2].toString()!=blockLookup.nameAsString ||
                    u.ast.findAll(NameExpr::class.java).count { it.nameAsString==blockLookup.nameAsString }!=1 ||
                    u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString=="TagLookup" }!=1 ||
                    callback.findAll(MethodCallExpr::class.java).none { it.nameAsString=="copy" && it.arguments.size==2 } ||
                    !edit(u,blockLookup.type,"BlockTagsProvider","CompletableFuture<TagLookup<Block>>") ||
                    !edit(u,u.import(items)!!,"import $nativeBlocks;\nimport $items;","import $items;"))
                    return reject(u.path,"same native block lookup and actual copy callbacks")
            }
            if(!edit(u,u.import(pack)!!.name,generator,pack) || !drop(u,arg,lookup) ||
                !drop(u,superCall.arguments[0],superCall.arguments[1]) ||
                !edit(u,arg.type,"DataGenerator","PackOutput") || !edit(u,cb,"",cb.toString()) ||
                !edit(u,u.import(holder)!!,"","import $holder;") || !edit(u,u.import(future)!!,"","import $future;"))
                return reject(u.path,"exact reviewed provider adaptation")
            changes+=Change(u.path,ctor.range.orElseThrow().begin.line,
                "Keep authored entry ordering and optional or nested tags under the native old provider", "PackOutput + HolderLookup",
                "DataGenerator + native block tag provider",Confidence.HIGH,"forge1192-block-item-tags")
        }
        // A missing key in modern TagLookup and a missing raw old builder differ.
        // Require every copy source to be built unconditionally by this exact block callback.
        if(block.owner.getMethodsByName("tag").isNotEmpty() || item.owner.getMethodsByName("copy").isNotEmpty())
            return reject(main,"native tag/copy APIs are not shadowed")
        fun keyOwner(u:Unit,key:String):String? {
            if(!key.matches(Regex("""[A-Z][A-Za-z0-9_]*(\.[A-Za-z_$][A-Za-z0-9_$]*)+"""))) return null
            val simple=key.substringBefore('.')
            if(u.ast.findAll(VariableDeclarator::class.java).any { it.nameAsString==simple } ||
                u.ast.findAll(com.github.javaparser.ast.body.Parameter::class.java).any { it.nameAsString==simple })
                return null
            val imports=u.ast.imports.filter { !it.isStatic && !it.isAsterisk && it.name.identifier==simple }
            if(imports.size>1) return null
            val owner=imports.singleOrNull()?.nameAsString ?: "${u.pkg}.$simple"
            return owner.takeIf { q -> content.keys.any { main.relativize(it).toString().replace('\\','/')==q.replace('.','/')+".java" } }
        }
        val blockCallback=block.owner.getMethodsByName("addTags").single()
        val built=linkedSetOf<Pair<String,String>>()
        for (stmt in blockCallback.body.orElseThrow().statements.filterIsInstance<ExpressionStmt>()) {
            var call=stmt.expression as? MethodCallExpr
            while(call!=null) {
                if(call.nameAsString=="tag" && call.scope.orElse(null)?.toString()=="this") {
                    val arg=call.arguments.singleOrNull()?.toString()
                    if(arg!=null) keyOwner(block,arg)?.let { built+=it to arg }
                    break
                }
                call=call.scope.orElse(null) as? MethodCallExpr
            }
        }
        val itemCallback=item.owner.getMethodsByName("addTags").single()
        val copies=itemCallback.findAll(MethodCallExpr::class.java).filter { it.nameAsString=="copy" }
        if(copies.isEmpty() || copies.any { call ->
            val key=call.arguments.firstOrNull()?.toString()
            val owner=key?.let { keyOwner(item,it) }
            call.scope.orElse(null)?.toString()!="this" || call.arguments.size!=2 || key==null || owner==null ||
                (owner to key) !in built
        }) return reject(item.path,"every copied source key is built unconditionally in the same block provider")
        data class Found(val unit: Unit,val blockCall: ObjectCreationExpr?,val itemCall: ObjectCreationExpr?)
        val roots=mutableListOf<Found>()
        for((file,sourceText) in content){
            if(file==block.path || file==item.path || block.name !in sourceText && item.name !in sourceText) continue
            val u=parse(file,sourceText) ?: return reject(file,"prove all provider references")
            if(u.ast.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                    it.identifier=="new" && it.scope.toString().substringAfterLast('.') in setOf(block.name,item.name)
                }) return reject(file,"unproved constructor reference")
            val bn=u.ast.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString==block.name }
            val itn=u.ast.findAll(ObjectCreationExpr::class.java).filter { it.type.nameAsString==item.name }
            if(bn.isEmpty() && itn.isEmpty()) continue
            if(bn.size!=1 || itn.size!=1 || !resolves(u,block,bn.single()) || !resolves(u,item,itn.single()))
                return reject(file,"same unique owned block and item construction")
            roots+=Found(u,bn.single(),itn.single())
        }
        val (u,bc0,ic0)=roots.singleOrNull() ?: return reject(main,"one owned registration site for the pair")
        val bc=requireNotNull(bc0)
        val ic=requireNotNull(ic0)
        if(bc.anonymousClassBody.isPresent || ic.anonymousClassBody.isPresent ||
            listOf(pack,generator,event,holder,future,helper).any { u.import(it)==null }) return reject(u.path,"actual Forge launcher owners")
        val method=bc.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
            ?: return reject(u.path,"one Forge event handler")
        val e=method.parameters.singleOrNull()?.takeIf { it.type.asString()=="GatherDataEvent" }?.nameAsString
            ?: return reject(u.path,"actual Forge event owner")
        if(ic.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)!==method)
            return reject(u.path,"same event handler")
        val statements=method.body.orElse(null)?.statements ?: return reject(u.path,"one handler body")
        val local=statements.filterIsInstance<ExpressionStmt>().map { it.expression }
            .filter { it.isVariableDeclarationExpr }.flatMap { it.asVariableDeclarationExpr().variables }
        val bv=local.singleOrNull { it.initializer.orElse(null)===bc && it.type.asString()==block.name }
            ?: return reject(u.path,"unique captured block provider local")
        val bDecl=bv.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt
            ?: return reject(u.path,"native block declaration")
        val bRegister=statements.filterIsInstance<ExpressionStmt>().mapNotNull { it.expression as? MethodCallExpr }.singleOrNull {
            it.nameAsString=="addProvider" && it.arguments.size==2 &&
                (it.arguments[1] as? NameExpr)?.nameAsString==bv.nameAsString
        } ?: return reject(u.path,"one native block provider registration")
        val iRegister=ic.parentNode.orElse(null) as? MethodCallExpr ?: return reject(u.path,"one native item provider registration")
        val a=bRegister.parentNode.orElse(null) as? ExpressionStmt ?: return reject(u.path,"native block registration")
        val b=iRegister.parentNode.orElse(null) as? ExpressionStmt ?: return reject(u.path,"native item registration")
        if(statements.indexOf(bDecl)<0 || statements.indexOf(a)<=statements.indexOf(bDecl) ||
            statements.indexOf(b)<=statements.indexOf(a) || iRegister.nameAsString!="addProvider" ||
            iRegister.arguments.size!=2 || iRegister.arguments[1]!==ic)
            return reject(u.path,"native block before item registration order")
        val gen=(bRegister.scope.orElse(null) as? NameExpr)?.nameAsString ?: return reject(u.path,"actual native generator")
        val g=bRegister.arguments[0]
        val guard=if(g.isBooleanLiteralExpr) g.asBooleanLiteralExpr().value
           else g.toString()=="$e.includeServer()" || g.toString()=="$e.includeClient()"
        if(!guard || iRegister.scope.orElse(null)?.toString()!=gen || iRegister.arguments[0].toString()!=g.toString() ||
            method.findAll(NameExpr::class.java).count { it.nameAsString==bv.nameAsString }!=2)
            return reject(u.path,"same include gate and no other block provider use")
        if(bc.arguments.size!=3 || ic.arguments.size!=4 || ic.arguments[2].toString()!="${bv.nameAsString}.contentsGetter()" ||
            listOf(0,1).any { bc.arguments[it].toString()!=ic.arguments[it].toString() } ||
            bc.arguments[2].toString()!=ic.arguments[3].toString())
            return reject(u.path,"same captured provider and exact launcher inputs")
        val out=local.singleOrNull { it.nameAsString==bc.arguments[0].toString() && it.type.asString()=="PackOutput" &&
            it.initializer.orElse(null)?.toString()=="$gen.getPackOutput()" } ?: return reject(u.path,"exact PackOutput access")
        val lookup=local.singleOrNull { it.nameAsString==bc.arguments[1].toString() && it.type.asString()=="CompletableFuture<HolderLookup.Provider>" &&
            it.initializer.orElse(null)?.toString()=="$e.getLookupProvider()" } ?: return reject(u.path,"exact native lookup provenance")
        if(local.none { it.nameAsString==gen && it.type.asString()=="DataGenerator" && it.initializer.orElse(null)?.toString()=="$e.getGenerator()" } ||
           local.none { it.nameAsString==bc.arguments[2].toString() && it.type.asString()=="ExistingFileHelper" &&
                it.initializer.orElse(null)?.toString()=="$e.getExistingFileHelper()" })
            return reject(u.path,"same native helper and output")
        val generatorBinding = local.singleOrNull { it.nameAsString == gen }
        val helperBinding = local.singleOrNull { it.nameAsString == bc.arguments[2].toString() }
        if (!Forge1192DatagenOutputBinding.stable(method, bc, generatorBinding, out, lookup, helperBinding) ||
            !Forge1192DatagenOutputBinding.stable(method, ic, generatorBinding, out, lookup, helperBinding))
            return Forge1192DatagenOutputBinding.refuse(name, "forge1192-block-item-tags", u.path, bc)
        if(!edit(u,bc.arguments[0],gen,out.nameAsString) || !edit(u,ic.arguments[0],gen,out.nameAsString) ||
            !drop(u,bc.arguments[0],bc.arguments[1]) || !drop(u,ic.arguments[0],ic.arguments[1]) ||
            !edit(u,ic.arguments[2],bv.nameAsString,"${bv.nameAsString}.contentsGetter()"))
            return reject(u.path,"exact captured native constructor arguments")
        fun dropIfNoOther(localVar:VariableDeclarator, uses:Int, owners:List<Pair<String,String>>):Boolean {
            if(u.ast.findAll(NameExpr::class.java).count { it.nameAsString==localVar.nameAsString }!=uses ||
               owners.any { pair -> u.ast.findAll(ClassOrInterfaceType::class.java).count { it.nameAsString==pair.second }!=1 })
                return true
            val stmt=localVar.parentNode.orElse(null)?.parentNode?.orElse(null) as? ExpressionStmt ?: return false
            return edit(u,stmt,"",stmt.toString()) && owners.all { (qual,_) -> edit(u,u.import(qual)!!,"","import $qual;") }
        }
        if(!dropIfNoOther(out,2,listOf(pack to "PackOutput")) ||
            !dropIfNoOther(lookup,2,listOf(holder to "HolderLookup", future to "CompletableFuture")))
            return reject(u.path,"exact now-unused launcher variables")
        changes += Change(u.path,bDecl.range.orElseThrow().begin.line,
            "Pass the exact previously registered block provider to native ItemTagsProvider", "${bv.nameAsString}.contentsGetter()",
            bv.nameAsString,Confidence.HIGH,"forge1192-block-item-tags")
        // The modern item writer consumes the block writer's completion-backed
        // contentsGetter(), not a live provider reference. The target direct
        // lookup cannot reproduce completion, failure or snapshot semantics by
        // local AST shape and registration order alone.
        if (edits.isNotEmpty()) return reject(u.path,
            "modern block-to-item tag lookup waits for provider completion; direct legacy lookup is not proved equivalent")
        val output = linkedMapOf<Path, String>()
        for ((file, replacements) in edits) {
            val before = content.getValue(file)
            val ordered = replacements.sortedByDescending { it.first }
            if (ordered.zipWithNext().any { (a, b) -> b.last > a.first }) return reject(file, "overlapping owner edits")
            var updated = before
            for ((from, to, value) in ordered) updated = updated.replaceRange(from, to, value)
            if (parse(file, updated) == null) return reject(file, "generated Java parse")
            output[file] = updated
        }
        if (write) output.forEach { (file, update) -> file.writeText(update) }
        return PassResult(name, changes)
    }
}
