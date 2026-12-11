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

/** Rebind pinned stock Material identities and distinct native boolean flags. */

internal class Forge1165StockMaterialFlagsPass(private val marker:Path):Pass {
    override val name="Forge typed stock material flags"
    override val order=99
    override val registeredRuleIds=setOf(profile)
    override fun analyze(projectDir:Path)=run(projectDir,false)
    override fun apply(projectDir:Path)=run(projectDir,true)

    private data class Snapshot(val file:Path,val text:String) {
        fun asInput()=object:SimpleJavaFileObject(file.toUri(),JavaFileObject.Kind.SOURCE) {
            override fun getCharContent(ignoreEncodingErrors:Boolean)=text
        }
    }
    private data class Edit(val start:Int,val end:Int,val replacement:String,val targetSelector:Boolean=false)
    private data class Hit(val outcome:RuleExecution.Match,val constant:String?,val edits:List<Edit>)
    private data class Result(val hits:List<Hit>,val imports:List<Edit>,val blocked:Boolean)



    private fun check(sources:List<Snapshot>,sdk:Path,ex:RuleExecution):Pair<Map<Path,Result>,Boolean> {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val index=sources.associateBy { it.file.toUri() }
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release","8"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList();task.analyze()
            require(units.map { it.sourceFile.toUri() }.toSet()==index.keys)
            val tr=Trees.instance(task)
            val owner=oldType
            val native=requireNotNull(task.elements.getTypeElement(owner))
            require(native.kind==ElementKind.CLASS && tr.getPath(native)==null)
            // Each SDK is authenticated before attribution. The old dialects assign different fields to SNOW.
            val mcp=native.enclosedElements.any { it.kind==ElementKind.METHOD && it.simpleName.contentEquals("blocksMovement") }
            val readMap=if(mcp)stockMcp else stockMcp.values.associateWith { it }
            val methodMap=if(mcp)canonicalMethods+mapOf("blocksMovement" to "blocksMotion","isOpaque" to "isSolidBlocking") else canonicalMethods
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
                fun mark(t:Tree)=ex.match(profile,f.file,u.lineMap.getLineNumber(pos.getStartPosition(u,t).coerceAtLeast(0)).toInt())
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
                        if(!t.isStatic && n==owner) {
                            val r=span(t)
                            if(r==null || !f.text.substring(r).matches(Regex("import[ \\t]+"+Regex.escape(n)+"[ \\t]*;")))blocked=true
                            else imports.add(Edit(r.first,r.last+1,""))
                        }
                        if(t.isStatic && n.startsWith(owner+".")) {
                            hits.add(Hit(mark(t),null,emptyList()));blocked=true
                        }
                    }
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val p=currentPath
                        val s=t.methodSelect as? MemberSelectTree
                        if(s!=null) {
                            val sp=TreePath(p,s)
                            val q=TreePath(sp,s.expression)
                            val field=s.expression as? MemberSelectTree
                            val fOwner=field?.let { TreePath(q,it.expression) }
                            val fElement=tr.getElement(q) as? VariableElement
                            val e=tr.getElement(sp) as? ExecutableElement
                            if(e?.enclosingElement==native || fElement?.enclosingElement==native) {
                                val selector=span(s)
                                val sourceMethod=s.identifier.toString()
                                val sourceField=field?.identifier?.toString()
                                val method=methodMap[sourceMethod]
                                val material=readMap[sourceField]
                                if(e?.enclosingElement==native && selector!=null && method!=null && material!=null &&
                                    field!=null && fOwner!=null && tr.getElement(fOwner)==native &&
                                    fElement?.enclosingElement==native && fElement.kind==ElementKind.FIELD &&
                                    fElement.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) &&
                                    task.types.isSameType(fElement.asType(),native.asType()) &&
                                    f.text.substring(selector) in setOf("$owner.$sourceField.$sourceMethod","Material.$sourceField.$sourceMethod") &&
                                    e.simpleName.contentEquals(sourceMethod) && Modifier.PUBLIC in e.modifiers &&
                                    Modifier.STATIC !in e.modifiers && e.parameters.isEmpty() && !e.isVarArgs &&
                                    e.returnType.kind==TypeKind.BOOLEAN && t.typeArguments.isEmpty() && t.arguments.isEmpty()) {
                                    allowed.add(field);allowed.add(field.expression)
                                    val operation="$material.$method"
                                    hits.add(Hit(mark(t),operation,listOf(
                                        Edit(selector.first,selector.last+1,"$targetOwner.$operation", true),
                                    )))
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
                    if((e==native || e is VariableElement && e.enclosingElement==native) && p.leaf !in allowed) {
                        blocked=true;hits.add(Hit(mark(p.leaf),null,emptyList()))
                    }
                }
                if(hits.isEmpty() && diagnostics.diagnostics.any {
                    it.kind==Diagnostic.Kind.ERROR && it.source?.toUri()==u.sourceFile.toUri()
                }) {
                    val hint=u.imports.firstOrNull { !it.isStatic && it.qualifiedIdentifier.toString()==owner } ?:
                        scanned.firstOrNull { it.leaf.toString()==owner }?.leaf
                    if(hint!=null) { blocked=true;hits.add(Hit(mark(hint),null,emptyList())) }
                }
                result[f.file]=Result(hits,imports,blocked)
            }
            return result to diagnostics.diagnostics.none { it.kind==Diagnostic.Kind.ERROR }
        }
    }

    private fun verifyTarget(sources:List<Snapshot>,sdk:Path,selectors:Map<Path,Map<Int,String>>):Boolean {
        val compiler=requireNotNull(ToolProvider.getSystemJavaCompiler())
        val diagnostics=DiagnosticCollector<JavaFileObject>()
        compiler.getStandardFileManager(diagnostics,null,Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH,listOf(sdk))
            val task=compiler.getTask(null,fm,diagnostics,listOf("-proc:none","--release","17"),null,
                sources.map { it.asInput() }) as JavacTask
            val units=task.parse().toList()
            task.analyze()
            if(diagnostics.diagnostics.any { it.kind==Diagnostic.Kind.ERROR }) return false
            val tr=Trees.instance(task)
            val native=requireNotNull(task.elements.getTypeElement(targetOwner))
            if(native.kind!=ElementKind.CLASS || tr.getPath(native)!=null) return false
            val input=sources.associateBy { it.file.toUri() }
            if(units.map { it.sourceFile.toUri() }.toSet()!=input.keys) return false
            for(u in units) {
                val f=input.getValue(u.sourceFile.toUri())
                val expected=selectors.getValue(f.file)
                val bound=linkedMapOf<Int,String>()
                if(expected.isEmpty()) continue
                object:TreePathScanner<Unit,Unit>() {
                    override fun visitMethodInvocation(t:MethodInvocationTree,x:Unit) {
                        val at=tr.sourcePositions.getStartPosition(u,t.methodSelect).toInt()
                        val method=expected[at]
                        if(method!=null) {
                            val path=currentPath
                            val s=t.methodSelect as? MemberSelectTree
                            val sp=TreePath(path,t.methodSelect)
                            val e=tr.getElement(sp) as? ExecutableElement
                            val field=s?.expression as? MemberSelectTree
                            val q=field?.let { TreePath(sp,it) }
                            val v=q?.let { tr.getElement(it) } as? VariableElement
                            if(s!=null && field!=null && q!=null && tr.getElement(TreePath(q,field.expression))==native &&
                                v?.enclosingElement==native && v.kind==ElementKind.FIELD &&
                                v.modifiers.containsAll(setOf(Modifier.PUBLIC,Modifier.STATIC,Modifier.FINAL)) &&
                                task.types.isSameType(v.asType(),native.asType()) &&
                                e?.enclosingElement==native && "${v.simpleName}.${e.simpleName}"==method &&
                                Modifier.PUBLIC in e.modifiers && Modifier.STATIC !in e.modifiers &&
                                e.parameters.isEmpty() && !e.isVarArgs && t.arguments.isEmpty() &&
                                e.returnType.kind==TypeKind.BOOLEAN)
                                bound[at]=method
                        }
                        super.visitMethodInvocation(t,x)
                    }
                }.scan(u,Unit)
                if(bound!=expected) return false
            }
            return true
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
                require(!Files.isSymbolicLink(f)) { "Redirected production stock-material-flags source: $f" }
                if (!Files.isRegularFile(f, NOFOLLOW_LINKS)) return@map null
                val name = f.fileName.toString()
                require(name != "module-info.java" && !name.endsWith(".kt") && (!name.endsWith(".java") || f.startsWith(java))) {
                    "Unmodeled production stock-material-flags source: $f"
                }
                if (!name.endsWith(".java")) return@map null
                bytes += Files.size(f)
                require(bytes <= 12_582_912) { "Stock-material-flags cohort exceeds inventory limit" }
                Snapshot(f, Forge1165TranslatableConstructorPass.readNativeInput(f, 2_097_152))
            }.filter { it != null }.map { requireNotNull(it) }.toList()
        }
    }




    private fun run(projectDir: Path, write: Boolean): PassResult {
        return try {
            val markerText = Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)
            val parts=markerText.removeSuffix("\n").split('\n')
            require(parts.size==3 && parts[0]==profile) { "Expected stock-material-flags profile and two independently pinned stock SDKs" }
            val old=Path.of(parts[1]); val new=Path.of(parts[2])
            val verifySdk=Forge1165TranslatableConstructorPass.openNativeValuePair(old,new)
            val root=projectDir.toAbsolutePath().normalize()
            val before=cohort(root)
            if (before.isEmpty()) return PassResult(name,emptyList())
            val execution=RuleExecution()
            val (a, oldValid)=check(before,old,execution)
            val hits=a.values.flatMap { it.hits }
            fun held(reason: String): PassResult {
                hits.forEach { it.outcome.refuse(reason) }
                return execution.recordIn(PassResult(name,emptyList(),skipped=listOf(reason)))
            }
            if (hits.isEmpty()) return PassResult(name,emptyList())
            if (!oldValid || a.values.any { it.blocked } || hits.any { it.constant==null })
                return held("Stock Material flags require a pinned native constant and exact boolean accessor; dynamic receivers, removed constants and unrelated uses stay held")
            val positions=linkedMapOf<Path,Map<Int,String>>()
            val output=before.map { file ->
                val entry=a.getValue(file.file)
                val edits=(if (entry.hits.isEmpty()) emptyList() else entry.imports+entry.hits.flatMap { it.edits })
                    .distinct().sortedBy { it.start }
                require(edits.zipWithNext().all { (x,y) -> x.end<=y.start && x.start!=y.start }) { "Overlapping stock material flags source edits" }
                var offset=0
                val selectors=linkedMapOf<Int,String>()
                for(e in edits) {
                    if(e.targetSelector) selectors[e.start+offset]=e.replacement.removePrefix("$targetOwner.")
                    offset+=e.replacement.length-(e.end-e.start)
                }
                positions[file.file]=selectors
                file.copy(text=edits.asReversed().fold(file.text) { text,e -> text.replaceRange(e.start,e.end,e.replacement) })
            }
            if (!verifyTarget(output,new,positions))
                return held("Emitted stock material flags did not rebind to the same native Material role and boolean accessor")
            val plans=before.zip(output).filter { (x,y) -> x.text!=y.text }
                .map { (x,y) -> Forge1165NamespaceWriteback.Plan(x.file,x.text,y.text) }
            fun verify() {
                verifySdk()
                require(Forge1165TranslatableConstructorPass.readNativeInput(marker,16384)==markerText && cohort(root)==before) {
                    "Stock-material-flags proof input drift"
                }
            }
            verify()
            val io=if (write) Forge1165NamespaceWriteback().publish(plans,::verify)
                else Forge1165NamespaceWriteback.Outcome(plans.map { it.path }.toSet(),emptyList())
            a.filterKeys { it in io.written }.values.flatMap { it.hits }.forEach { it.outcome.accept() }
            execution.recordIn(PassResult(name,plans.filter { it.path in io.written }.map {
                Change(it.path,1,"Rebind exact native Material role and its existing boolean flag without conflating solidity and blocking",it.before,it.after,Confidence.HIGH,profile)
            },errors=io.errors))
        } catch (e: Exception) {
            PassResult(name,emptyList(),errors=listOf(e.message ?: "Typed stock-material-flags proof failed"))
        }
    }

    companion object {
        const val profile="forge-native-java-stock-material-flags-v1"
        private const val oldType="net.minecraft.block.material.Material"
        private const val targetOwner="net.minecraft.world.level.material.Material"
        private val canonicalMethods=setOf("isLiquid","isSolid","blocksMotion","isFlammable","isReplaceable","isSolidBlocking").associateWith { it }
        // MCP snapshot 20210309 -> 1.16.5 joined SRG/obfuscated field -> Mojang official field.
        // All entries were observed byte-for-byte across the exact stock roles. CORAL is absent in 1.18.2.
        private val stockMcp=mapOf(
            "AIR" to "AIR", "ANVIL" to "HEAVY_METAL", "BAMBOO" to "BAMBOO", "BAMBOO_SAPLING" to "BAMBOO_SAPLING",
            "BARRIER" to "BARRIER", "BUBBLE_COLUMN" to "BUBBLE_COLUMN", "CACTUS" to "CACTUS", "CAKE" to "CAKE",
            "CARPET" to "CLOTH_DECORATION", "CLAY" to "CLAY", "DRAGON_EGG" to "EGG", "EARTH" to "DIRT",
            "FIRE" to "FIRE", "GLASS" to "GLASS", "GOURD" to "VEGETABLE", "ICE" to "ICE", "IRON" to "METAL",
            "LAVA" to "LAVA", "LEAVES" to "LEAVES", "MISCELLANEOUS" to "DECORATION",
            "NETHER_PLANTS" to "REPLACEABLE_FIREPROOF_PLANT", "NETHER_WOOD" to "NETHER_WOOD", "OCEAN_PLANT" to "WATER_PLANT",
            "ORGANIC" to "GRASS", "PACKED_ICE" to "ICE_SOLID", "PISTON" to "PISTON", "PLANTS" to "PLANT", "PORTAL" to "PORTAL",
            "REDSTONE_LIGHT" to "BUILDABLE_GLASS", "ROCK" to "STONE", "SAND" to "SAND", "SEA_GRASS" to "REPLACEABLE_WATER_PLANT",
            "SHULKER" to "SHULKER_SHELL", "SNOW" to "TOP_SNOW", "SNOW_BLOCK" to "SNOW", "SPONGE" to "SPONGE",
            "STRUCTURE_VOID" to "STRUCTURAL_AIR", "TALL_PLANTS" to "REPLACEABLE_PLANT", "TNT" to "EXPLOSIVE",
            "WATER" to "WATER", "WEB" to "WEB", "WOOD" to "WOOD", "WOOL" to "WOOL",
        )
    }
}
