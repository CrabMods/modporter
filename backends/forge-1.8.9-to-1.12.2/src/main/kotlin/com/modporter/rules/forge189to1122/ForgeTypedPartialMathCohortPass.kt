package com.modporter.rules.forge189to1122

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.NameExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleExecution
import com.sun.source.tree.*
import com.sun.source.util.JavacTask
import com.sun.source.util.TreePath
import com.sun.source.util.TreePathScanner
import com.sun.source.util.Trees
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.io.IOException
import java.nio.file.attribute.PosixFileAttributeView
import java.util.jar.JarFile
import javax.lang.model.element.*
import javax.lang.model.type.TypeKind
import javax.tools.*

/** Closed primitive stock methods, verified independently of unresolved target calls elsewhere. */
internal class ForgeTypedPartialMathCohortPass(private val profileFile: Path, private val slots: Boolean = false) : Pass {
    override val order = Int.MIN_VALUE
    override val name = if (slots) "Forge pinned primitive math and slot coordinates (scoped)" else "Forge pinned primitive math cohort (scoped)"
    private val selected = if (slots) slotProfile else profile
    override val registeredRuleIds = setOf(selected)
    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private data class Range(val from: Int, val to: Int)
    private data class Edit(val at: Range, val after: String)
    private data class Use(val call: Range, val selector: Range, val method: String,
                           val arguments: List<TypeKind>, val line: Int)
    private data class UnitProof(val imports: List<Edit>, val uses: List<Use>)
    private data class Graph(val proof: Map<Path, UnitProof>, val errors: List<Diagnostic<out JavaFileObject>>)
    private data class Inputs(val old: List<Path>, val target: List<Path>)
    private class Held(val file: Path, val line: Int, message: String): IllegalArgumentException(message)

    private fun run(raw: Path, write: Boolean): PassResult {
        val decisions = RuleExecution()
        val changes = mutableListOf<Change>()
        val details = "Exact selected stock sites only. Per-file atomic replacement, not a project transaction or target compile acceptance. Other rules and existing gates still run."
        fun result(errors: List<String> = emptyList()) = decisions.recordIn(
            PassResult(name, changes, errors = errors, notes = listOf(ReportNote("Primitive math scope", details))))
        return try {
            val root = raw.toAbsolutePath().normalize()
            val profilePath = profileFile.toAbsolutePath().normalize()
            require(!profilePath.startsWith(root)) { "Compiler profile must not be part of the mutable project" }
            val specification = Forge189SourcePreimage.capture(profilePath).text
            val inputs = verify(specification)
            val first = inventory(root)
            val originals = first.first
            if (originals.values.none { oldOwner in it } && (!slots || !hasSlotCue(originals.values))) return result()
            require(originals.values.none { "\\u" in it }) { "Escaped Java is outside partial stock attribution" }
            val old = scan(originals, inputs.old, true)
            if (slots && old.errors.isNotEmpty() && scan(originals, inputs.target, false, inspect = false).errors.isEmpty())
                return result() // Complete target-only attribution is an idempotent/no-write outcome, not a port claim.
            require(old.errors.isEmpty()) { "Old compiler rejected the complete physical Java input (${old.errors.size} errors)" }
            val editsByFile = linkedMapOf<Path, List<Edit>>()
            val after = originals.toMutableMap()
            val expected = linkedMapOf<Path, List<Use>>()
            old.proof.forEach { (file, proof) ->
                if (proof.uses.isEmpty()) return@forEach
                val text = originals.getValue(file)
                val edits = (proof.imports + proof.uses.map {
                    Edit(it.selector, rename(it.method))
                }).sortedBy { it.at.from }
                require(edits.zipWithNext().none { (a,b) -> a.at.to > b.at.from }) { "Overlapping stock math spans" }
                fun moved(x:Int) = x + edits.filter { it.at.to <= x }.sumOf { it.after.length - it.at.to + it.at.from }
                fun shifted(r:Range) = Range(moved(r.from), moved(r.to))
                expected[file] = proof.uses.map {
                    Use(shifted(it.call), shifted(it.selector), targetRole(it.method), it.arguments, it.line)
                }
                after[file] = StringBuilder(text).apply {
                    edits.asReversed().forEach { replace(it.at.from, it.at.to, it.after) }
                }.toString()
                editsByFile[file] = edits
            }
            if (editsByFile.isEmpty()) return result()
            val beforeTarget = scan(originals, inputs.target, false, inspect = false)
            val target = scan(after, inputs.target, false)
            val allowedErrors = setOf("compiler.err.cant.resolve.location", "compiler.err.cant.resolve.location.args")
            fun key(d: Diagnostic<out JavaFileObject>) = d.source?.toUri() to d.code
            fun counts(errors: List<Diagnostic<out JavaFileObject>>) = errors.groupingBy(::key).eachCount()
            val beforeErrors = counts(beforeTarget.errors)
            val afterErrors = counts(target.errors)
            require(afterErrors.all { (id,n) -> n <= (beforeErrors[id] ?: 0) } &&
                beforeErrors.all { (id,n) -> afterErrors[id] == n || id.second in allowedErrors }) {
                "Staging the partial math changes introduced or altered unrelated target diagnostics"
            }
            // A diagnostic may span a larger broken constructor while its preferred position identifies
            // that enclosing operation. The checked call and every argument already have exact types.
            for ((file, wanted) in expected) {
                val observed = target.proof[file]?.uses.orEmpty()
                require(observed.sortedBy { it.selector.from } == wanted.sortedBy { it.selector.from }) { "Staged target did not preserve exact math call sites and argument roles" }
                if (target.errors.any { d ->
                    d.source?.toUri() == file.toUri() && (d.position < 0 ||
                        wanted.any { d.position in it.call.from.toLong() until it.call.to.toLong() })
                }) throw Held(file, wanted.first().line, "Target compiler rejected an enclosing math call span")
            }
            val current = originals.toMutableMap()
            val snapshots = editsByFile.keys.associateWith { Forge189SourcePreimage.capture(it) }
            fun revalidate() {
                require(Forge189SourcePreimage.capture(profilePath).text == specification) { "Compiler manifest changed" }
                verify(specification)
                require(inventory(root) == (current to first.second)) { "Java or build input changed before write" }
            }
            revalidate()
            for (file in editsByFile.keys) {
                val revised = after.getValue(file)
                if (write) {
                    val snapshot = snapshots.getValue(file)
                    require(snapshot.text == current.getValue(file)) { "Captured source preimage changed" }
                    val tmp = Files.createTempFile(file.parent, ".forge-partial-math-", ".tmp")
                    try {
                        Files.writeString(tmp, revised)
                        Files.getFileAttributeView(file, PosixFileAttributeView::class.java, NOFOLLOW_LINKS)?.let {
                            Files.setPosixFilePermissions(tmp, it.readAttributes().permissions())
                        }
                        revalidate()
                        val fresh = Forge189SourcePreimage.capture(file)
                        require(fresh.key == snapshot.key && fresh.parentKey == snapshot.parentKey &&
                            fresh.bytes.contentEquals(snapshot.bytes)) { "Source identity changed before atomic write" }
                        Files.move(tmp, file, ATOMIC_MOVE, REPLACE_EXISTING)
                    } finally { Files.deleteIfExists(tmp) }
                    current[file] = revised
                }
                old.proof.getValue(file).uses.forEach { decisions.match(selected, file, it.line).accept() }
                changes += Change(file, 1, if (slots) "Relocate attributed stock primitive math and slot coordinates" else "Relocate attributed stock primitive math calls", originals.getValue(file), revised, Confidence.HIGH, selected)
            }
            result()
        } catch (e: Held) {
            decisions.match(selected,e.file,e.line).refuse(requireNotNull(e.message))
            result()
        } catch (e: IOException) {
            result(listOf("Physical primitive math cohort unavailable: ${e.javaClass.simpleName}"))
        } catch (e: IllegalArgumentException) {
            result(listOf(e.message ?: "Closed primitive math attribution was not established"))
        }
    }

    private fun hasSlotCue(sources:Collection<String>):Boolean {
        val names=slotFields.map { it.old }.toSet()
        val parser=JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
        return sources.any { text ->
            if (names.none { it in text }) return@any false
            val parsed=parser.parse(text)
            val unit=parsed.result.orElse(null)
            !parsed.isSuccessful || unit==null ||
                unit.findAll(FieldAccessExpr::class.java).any { it.nameAsString in names } ||
                unit.findAll(NameExpr::class.java).any { it.nameAsString in names }
        }
    }

    private fun inventory(root: Path): Pair<Map<Path,String>,Map<Path,String>> {
        require(root.toRealPath() == root && Files.isDirectory(root, NOFOLLOW_LINKS)) { "Nonphysical project" }
        val units = linkedMapOf<Path,String>()
        val controls = linkedMapOf<Path,String>()
        var size = 0L
        Files.walk(root).use { files ->
            files.sorted().forEach { p ->
                require(!Files.isSymbolicLink(p)) { "Nonphysical source or repository link" }
                if (!Files.isRegularFile(p, NOFOLLOW_LINKS)) return@forEach
                val name = p.fileName.toString().lowercase(java.util.Locale.ROOT)
                val rel = root.relativize(p).joinToString("/")
                if (rel in ForgeObservedJavaInventory.controlNames) {
                    require(Files.size(p) <= 1048576) { "Build input too large for bounded comparison" }
                    controls[p] = ForgeObservedJavaInventory.sha256(Files.readAllBytes(p))
                } else {
                    require(name !in setOf("build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts",
                        "pom.xml") && !name.endsWith(".kt") && !name.endsWith(".scala") && !name.endsWith(".groovy")) {
                        "Alternate JVM/build source topology is outside the physical Java cohort"
                    }
                    if (name.endsWith(".java")) {
                        require(p.startsWith(root.resolve("src/main/java")) && units.size < 256) { "Alternate or oversized Java topology" }
                        size += Files.size(p)
                        require(size <= 4194304) { "Java cohort exceeds byte limit" }
                        units[p] = Forge189SourcePreimage.capture(p).text
                    }
                }
            }
        }
        require(!Files.exists(root.resolve("buildSrc"),NOFOLLOW_LINKS)) { "Alternate Gradle build source topology" }
        return units to controls
    }

    private fun scan(sources: Map<Path,String>, cp: List<Path>, old: Boolean, inspect: Boolean = true): Graph {
        val compiler = requireNotNull(ToolProvider.getSystemJavaCompiler()) { "Full JDK is required for the math cohort" }
        val diagnostic = DiagnosticCollector<JavaFileObject>()
        return compiler.getStandardFileManager(diagnostic, null, Charsets.UTF_8).use { fm ->
            fm.setLocationFromPaths(StandardLocation.SOURCE_PATH, emptyList<Path>())
            fm.setLocationFromPaths(StandardLocation.CLASS_PATH, cp)
            val keys = sources.keys.associateBy(Path::toUri)
            val objects = sources.map { (file,text) ->
                object:SimpleJavaFileObject(file.toUri(), JavaFileObject.Kind.SOURCE) {
                    override fun getCharContent(ignoreEncodingErrors:Boolean):CharSequence = text
                }
            }
            val task = compiler.getTask(null,fm,diagnostic,listOf("-proc:none","-source","8","-target","8","-Xmaxerrs","1000"),
                null, objects) as JavacTask
            val units = task.parse().toList()
            require(units.size == sources.size && units.map { it.sourceFile.toUri() }.toSet() == keys.keys &&
                diagnostic.diagnostics.none { it.kind == Diagnostic.Kind.ERROR }) { "Physical Java parse did not give an exact cohort" }
            require(units.none { u ->
                val pkg = u.packageName?.toString().orEmpty()
                listOf("net.minecraft","net.minecraftforge").any { pkg == it || pkg.startsWith("$it.") }
            }) { "Authored native namespace shadows the pinned compiler" }
            task.analyze()
            val errors = diagnostic.diagnostics.filter { it.kind == Diagnostic.Kind.ERROR }
            require(errors.size < 1000) { "Partial attribution diagnostic budget exceeded" }
            val trees = Trees.instance(task)
            Graph(if (!inspect || old && errors.isNotEmpty()) emptyMap() else units.associate { u ->
                val file = keys.getValue(u.sourceFile.toUri())
                file to inspectUnit(file, u, trees, sources.getValue(file), old)
            }, errors)
        }
    }

    private fun targetRole(role:String):String {
        if (!role.startsWith("slot:")) return methods.getValue(role)
        val (_, mode, name) = role.split(':')
        return "slot:$mode:${slotFields.single { it.old == name }.target}"
    }

    private fun rename(role:String):String =
        if (role.startsWith("slot:")) targetRole(role).substringAfterLast(':')
        else "MathHelper.${targetRole(role)}"

    private fun inspectUnit(file:Path, unit:CompilationUnitTree, trees:Trees,text:String, old:Boolean):UnitProof {
        val owner = if (old) oldOwner else newOwner
        val uses = mutableListOf<Use>()
        val imports = mutableListOf<Edit>()
        val admitted = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Tree,Boolean>())
        fun span(t:Tree):Range {
            val a = trees.sourcePositions.getStartPosition(unit,t).toInt()
            val b = trees.sourcePositions.getEndPosition(unit,t).toInt()
            require(a >= 0 && b in (a+1)..text.length) { "No physical math source span" }
            return Range(a,b)
        }
        fun line(t:Tree) = unit.lineMap.getLineNumber(trees.sourcePositions.getStartPosition(unit,t)).toInt()
        fun hold(t:Tree,why:String):Nothing = throw Held(file,line(t),why)
        fun stock(e:Element?) = e is TypeElement && e.qualifiedName.contentEquals(owner) && trees.getPath(e) == null
        fun literal(r:Range) = text.substring(r.from,r.to)
        fun slot(e:Element?):Boolean = slots && e is VariableElement && e.kind == ElementKind.FIELD &&
            e.enclosingElement is TypeElement && e.enclosingElement.toString() == slotOwner &&
            trees.getPath(e.enclosingElement) == null
        fun isCoordinate(e:Element?) = slot(e) &&
            slotFields.any { (if (old) it.old else it.target) == e?.simpleName.toString() }
        object:TreePathScanner<Unit,Unit>() {
            override fun visitIdentifier(t:IdentifierTree, v:Unit?) {
                if (isCoordinate(trees.getElement(currentPath))) hold(t,"Unqualified inherited stock slot coordinate")
                super.visitIdentifier(t,v)
            }
            override fun visitMemberSelect(t:MemberSelectTree,v:Unit?) {
                val e=trees.getElement(currentPath)
                if (isCoordinate(e)) {
                    val field=e as VariableElement
                    val raw=span(t)
                    val member=field.simpleName.toString()
                    val receiver=trees.getTypeMirror(TreePath(currentPath,t.expression))
                    var operand:Tree=t
                    var chain=currentPath.parentPath
                    while (chain?.leaf is ParenthesizedTree) {
                        operand=chain.leaf
                        chain=chain.parentPath
                    }
                    val p=chain?.leaf
                    val role=when {
                        p is CompoundAssignmentTree && p.variable === operand ->
                            hold(t,"Compound stock slot assignment is outside this selector")
                        p is UnaryTree && p.kind in mutationKinds ->
                            hold(t,"Increment/decrement of a stock slot coordinate is outside this selector")
                        p is AssignmentTree && p.variable === operand -> "write"
                        else -> "read"
                    }
                    val from=raw.to-member.length
                    if (field.modifiers != setOf(Modifier.PUBLIC) || field.asType().kind != TypeKind.INT ||
                        receiver?.toString() != slotOwner || from <= raw.from ||
                        text.substring(from-1,raw.to)!=".$member")
                        hold(t,"Stock slot coordinate must retain its exact typed receiver and field")
                    uses += Use(raw,Range(from,raw.to),"slot:$role:$member",emptyList(),line(t))
                }
                super.visitMemberSelect(t,v)
            }
            override fun visitImport(t:ImportTree,v:Unit?) {
                val q = t.qualifiedIdentifier
                if (old && q.toString().startsWith("$owner."))
                    hold(t,"Static native import is not a closed primitive math selector")
                if (old && !t.isStatic && q.toString()==owner) {
                    val r=span(q)
                    if(literal(r)!=owner) hold(t,"Noncanonical primitive math import")
                    imports += Edit(r,newOwner)
                }
            }
            override fun visitMethodInvocation(t:MethodInvocationTree,v:Unit?) {
                val bound = trees.getElement(currentPath) as? ExecutableElement
                if (bound != null && stock(bound.enclosingElement)) {
                    val name=bound.simpleName.toString()
                    val method=if(old) methods[name] else name
                    val p = when(method) {
                        "ceil","floor" -> listOf(TypeKind.FLOAT)
                        "clamp" -> List(3) { TypeKind.INT }
                        else -> hold(t,"Unsupported stock math descriptor in edited source unit")
                    }
                    val select=t.methodSelect as? MemberSelectTree ?: hold(t,"Unqualified native math call")
                    val root=TreePath(TreePath(currentPath,select),select.expression)
                    val r=span(select)
                    val args=t.arguments.map { trees.getTypeMirror(TreePath(currentPath,it))?.kind ?: TypeKind.ERROR }
                    val canWiden = if (p.first()==TypeKind.FLOAT) floatInputs else intInputs
                    if (bound.returnType.kind != TypeKind.INT || bound.parameters.map { it.asType().kind } != p ||
                        bound.modifiers != setOf(Modifier.PUBLIC,Modifier.STATIC) || bound.isVarArgs ||
                        args.size != p.size || args.any { it !in canWiden } || t.typeArguments.isNotEmpty() ||
                        !stock(trees.getElement(root)) || literal(r)!="MathHelper.$name")
                        hold(t,"Math invocation does not have the exact stock primitive role")
                    admitted.add(select.expression)
                    uses += Use(span(t),r,name,args,line(t))
                }
                super.visitMethodInvocation(t,v)
            }
        }.scan(unit,null)
        if (old && imports.isNotEmpty()) {
            if (uses.none { !it.method.startsWith("slot:") } || imports.size != 1) throw Held(file,1,"Unproved native math import")
            object:TreePathScanner<Unit,Unit>(){
                override fun visitImport(t:ImportTree,v:Unit?) = Unit
                private fun check(t:Tree) {
                    if (t !in admitted && stock(trees.getElement(currentPath))) hold(t,"Native math identity escapes the closed selector")
                }
                override fun visitIdentifier(t:IdentifierTree,v:Unit?){check(t);super.visitIdentifier(t,v)}
                override fun visitMemberSelect(t:MemberSelectTree,v:Unit?){check(t);super.visitMemberSelect(t,v)}
            }.scan(unit,null)
        }
        if (old && uses.any { !it.method.startsWith("slot:") } && imports.size!=1)
            throw Held(file,uses.first().line,"Native math calls must have the exact canonical import")
        return UnitProof(imports,uses)
    }

    private fun verify(specification:String):Inputs {
        val lines=specification.removeSuffix("\n").split('\n')
        require(lines.size==12 && lines.first()==selected && lines[3]==Forge189ClientCompilerLibraries.version) {
            "Expected exact pinned Forge SDKs and six ordered compiler-support inputs plus two Guava roles"
        }
        val p=lines.drop(1).mapIndexedNotNull { i,s -> if(i==2) null else Path.of(s) }
        val old=pin(p[0],oldSdk)
        val target=pin(p[1],targetSdk)
        val cps=Forge189ClientCompilerLibraries.verify(old,target,p.subList(2,5),p.subList(5,8))
        return Inputs(cps.first + listOf(pin(p[8],guavaOld)),cps.second + listOf(pin(p[9],guavaTarget)))
    }

    private fun pin(p:Path,sha:String):Path {
        require(p.isAbsolute && p.normalize()==p && p.toRealPath()==p && Files.isRegularFile(p,NOFOLLOW_LINKS) &&
            Files.size(p) <= 40000000) { "Noncanonical compiler input" }
        val digest=java.security.MessageDigest.getInstance("SHA-256")
        Files.newInputStream(p,NOFOLLOW_LINKS).use { stream ->
            val b=ByteArray(65536)
            while(true) {
                val n=stream.read(b)
                if (n<0) break
                digest.update(b,0,n)
            }
        }
        require(java.util.HexFormat.of().formatHex(digest.digest())==sha) { "Pinned math compiler input digest mismatch" }
        JarFile(p.toFile(),false).use { j ->
            val attrs=j.manifest?.mainAttributes
            require(attrs?.getValue("Class-Path")==null && attrs?.getValue("Multi-Release")==null &&
                j.getJarEntry("META-INF/INDEX.LIST")==null) { "Implicit compiler classpath is unsupported" }
        }
        return p
    }

    companion object {
        const val slotProfile="forge1122-typed-primitive-math-slot-cohort-v1"
        private const val slotOwner="net.minecraft.inventory.Slot"
        private val slotFields=ForgeTypedSlotPositionPass.slotPositions.fields
        private val mutationKinds=setOf(Tree.Kind.PREFIX_INCREMENT,Tree.Kind.POSTFIX_INCREMENT,
            Tree.Kind.PREFIX_DECREMENT,Tree.Kind.POSTFIX_DECREMENT)
        const val profile="forge1122-typed-partial-primitive-math-cohort-v1"
        private const val oldOwner="net.minecraft.util.MathHelper"
        private const val newOwner="net.minecraft.util.math.MathHelper"
        private const val oldSdk="0f96b578156f7508806de0cc8c26ddd2b3dbd41d28d913ad5531177626629192"
        private const val targetSdk="af1585360cf9bafa0f8c19feb587ada7a6a20362c022252edb0961c16551401d"
        private const val guavaOld="8c36a80ea613d0b6b8040a17cf837c5bbe3677bc1b06a058a6c174fdb787ebbc"
        private const val guavaTarget="972139718abc8a4893fa78cba8cf7b2c903f35c97aaf44fa3031b0669948b480"
        private val methods=mapOf("ceiling_float_int" to "ceil","floor_float" to "floor","clamp_int" to "clamp")
        private val intInputs=setOf(TypeKind.BYTE,TypeKind.SHORT,TypeKind.CHAR,TypeKind.INT)
        private val floatInputs=intInputs+setOf(TypeKind.LONG,TypeKind.FLOAT)
    }
}
