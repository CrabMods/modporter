package com.modporter.rules.forge1182to1192

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.core.pipeline.ReportNote
import com.modporter.core.pipeline.RuleRefusal
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** Read-only evidence before lexical passes. Java binary compatibility is not supplied by a script name. */
internal class ForgeOriginalCraftTweakerIDataReview(private val evidence: String) : ProjectScopedPass {
    private val rule = "forge-crafttweaker-idata-zen-boundary-review"
    override val name = "Forge original CraftTweaker IData boundary review"
    override val order = -1
    override val abortOnErrors = false
    override val registeredRuleIds: Set<String> = setOf(rule)
    override fun finishProject(projectDir: Path) {}
    override fun analyze(projectDir: Path) = inspect(projectDir)
    override fun apply(projectDir: Path) = inspect(projectDir)

    private fun inspect(project: Path): PassResult {
        val root = project.resolve("src/main/java").toAbsolutePath().normalize()
        if (!Files.isDirectory(root, NOFOLLOW_LINKS)) return PassResult(name, emptyList())
        return try {
            val row = evidence.split('\t')
            require(row.size == 4 && row[0].matches(Regex("[0-9a-f]{64}")) && row[2].matches(Regex("[0-9a-f]{64}"))) {
                "Invalid explicit CraftTweaker IData review manifests"
            }
            val oldPath=Path.of(row[1])
            val targetPath=Path.of(row[3])
            val old=CraftTweakerIDataClasspath.admit(oldPath,row[0],true)
            val target=CraftTweakerIDataClasspath.admit(targetPath,row[2],false)
            val graph=HistoricJavaAttribution.freezeAnchored(root)
            val findings=HistoricJavaAttribution.compile(root,old,graph,true,
                "Original CraftTweaker IData source did not compile against the exact vendor input",
                TypedCraftTweakerIDataReview::inspect)
            require(old==CraftTweakerIDataClasspath.admit(oldPath,row[0],true) &&
                target==CraftTweakerIDataClasspath.admit(targetPath,row[2],false) &&
                graph==HistoricJavaAttribution.freezeAnchored(root)) { "IData compiler or source bytes changed" }
            val notes = if (findings.isEmpty()) emptyList() else listOf(
                ReportNote(name,"Reviewed ${findings.size} exact historical IData parameter site(s), " +
                    "${findings.count { it.exactCompoundConsumer() }} with the native ZenScript CompoundTag value shape. " +
                    "Read only; no old Java binary ABI or complete vendor behavior is assumed."))
            PassResult(name,emptyList(),notes=notes,refusals=findings.map {
                val file=root.resolve(it.file()).normalize()
                require(file.startsWith(root))
                RuleRefusal(rule,file,it.line(),it.reason())
            })
        } catch (ex: Exception) {
            PassResult(name,emptyList(),errors=listOf(ex.message ?: "CraftTweaker IData source review failed"))
        }
    }
}
