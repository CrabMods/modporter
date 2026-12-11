package com.modporter.rules.forge1122to1165

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.StringLiteralExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.RuleExecution
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Deliberately limited to actually type-checkable independent sources; never weakens closed attribution. */
internal class Forge1122ActionResultConstructorPass(
    private val oldAbi: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_ABI_ENV),
    private val targetAbi: String? = System.getenv(Forge1165NativeEntityReceiver.TARGET_ABI_ENV),
    private val dependencies: String? = System.getenv(Forge1122StatePropertiesPass.SOURCE_DEPENDENCIES_ENV),
) : ProjectScopedPass {
    override val name = "Forge 1.12.2 native ActionResult constructor"
    override val order = 96
    override val registeredRuleIds = setOf(RULE)
    override fun analyze(projectDir: Path) = run(projectDir,false)
    override fun apply(projectDir: Path) = run(projectDir,true)
    override fun finishProject(projectDir: Path) = Unit

    private fun run(project: Path, write: Boolean): PassResult {
        if (oldAbi==null || targetAbi==null) return PassResult(name,emptyList())
        val trace=RuleExecution()
        val changed=mutableListOf<Change>()
        val errors=mutableListOf<String>()
        try {
            val root=project.toRealPath().resolve("src/main/java")
            if (!Files.exists(root,NOFOLLOW_LINKS)) return PassResult(name,emptyList())
            require(root.toRealPath()==root && Files.isDirectory(root,NOFOLLOW_LINKS))
            val old=Path.of(oldAbi)
            val target=Path.of(targetAbi)
            val deps=PinnedSourceRoots.read(dependencies)
            val protected=mapOf("net.minecraft.util" to setOf("ActionResult","EnumActionResult","ActionResultType"))
            Forge1122NativeOwnerSourceGuard.check(root,protected)
            deps.forEach {Forge1122NativeOwnerSourceGuard.check(it.root,protected)}
            val parser=JavaParser(ParserConfiguration().setTabSize(1).setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_8))
            val inputs=Files.walk(root).use {p->
                p.filter {Files.isRegularFile(it,NOFOLLOW_LINKS) && it.fileName.toString().endsWith(".java")}.sorted().toList()
            }
            var verified=false
            for (input in inputs) {
                val before=Files.readAllBytes(input)
                val raw=before.decodeToString(throwOnInvalidSequence=true)
                if ("net.minecraft.util.ActionResult" !in raw || "newResult" !in raw) continue
                val match=trace.match(RULE,input,1)
                if (!verified) {
                    ActionResultNativeAbi.provePair(old,target)
                    verified=true
                }
                if (Forge1122NativeOwnerSourceGuard.hasUnicodeEscape(raw)) {
                    match.refuse("escaped input does not establish original ActionResult source ranges")
                    continue
                }
                val parsed=parser.parse(raw)
                val unit=parsed.result.orElse(null)
                val reflective=unit?.findAll(StringLiteralExpr::class.java)?.any {
                    it.asString() in setOf("newResult","EnumActionResult","net.minecraft.util.EnumActionResult","ActionResultType")
                } ?: false
                // The two predicates only admit syntax candidates. Native JavacTask gates below must
                // verify precisely all candidates and compare original with returned constructor types.
                val plan=if (parsed.isSuccessful && !reflective) unit?.let {
                    ActionResultFactoryTokenPlan.forDirectReturns(it,{true},{true})
                } else null
                if (plan==null) {
                    match.refuse("mixed enum ownership, reflective use, or unsupported factory call shape")
                    continue
                }
                val out=runCatching {EntityPositionTokenEdits.apply(raw,emptyList(),
                    plan.edits.map {Forge1122NativePlayerPositionAlias.Rename(it.range,it.old,it.replacement)})
                }.getOrNull()
                val filename=input.fileName.toString().removeSuffix(".java")
                val same=out!=null && deps.isEmpty() && inputs.size==1 && runCatching {
                    val source=ActionResultJavacPair.check(old,filename,raw,true)
                    val post=ActionResultJavacPair.check(target,filename,out,false)
                    source.size==plan.calls && post.size==plan.calls && source==post
                }.getOrDefault(false)
                if (!same || out==null) {
                    match.refuse("closed source or native constructor generic/operand binding is not proved")
                    continue
                }
                if (write) {
                    ActionResultNativeAbi.provePair(old,target)
                    require(input.toRealPath()==input && Files.readAllBytes(input).contentEquals(before))
                    val tmp=Files.createTempFile(input.parent,".modporter-action-result-",".stage")
                    try {
                        Files.writeString(tmp,out)
                        Files.setPosixFilePermissions(tmp,Files.getPosixFilePermissions(input,NOFOLLOW_LINKS))
                        require(input.toRealPath()==input && Files.readAllBytes(input).contentEquals(before))
                        Files.move(tmp,input,ATOMIC_MOVE,REPLACE_EXISTING)
                    } finally {Files.deleteIfExists(tmp)}
                }
                match.accept()
                changed+=Change(input,1,"Native generic ActionResult constructor (${plan.calls} calls)",
                    "ActionResult.newResult","new ActionResult<>",Confidence.HIGH,RULE)
            }
        } catch(e:Exception) {errors+=e.message ?: e.javaClass.simpleName}
        return trace.recordIn(PassResult(name,changed,errors=errors))
    }
    companion object {const val RULE="forge1122-1165.native-actionresult-constructor"}
}

