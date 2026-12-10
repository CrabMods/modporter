package com.modporter.rules.backport

import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.ProjectScopedPass
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.rules.RulePackProvider
import java.nio.file.Files
import java.nio.file.Path

/** The initial H1 rule pack. Service discovery does not make its PLANNED route executable. */
class NeoBackport1211RulePackProvider : RulePackProvider {
    override val id = "neoforge2612-neoforge1211"

    override fun create(context: MigrationContext, options: PipelineOptions): List<Pass> {
        require(context.route.id == "neoforge-26.1.2-to-neoforge-1.21.1" &&
            context.source.platform == "neoforge@26.1.2" && context.target.platform == "neoforge@1.21.1") {
            "Backport recipe rule applies only to NeoForge 26.1.2 -> NeoForge 1.21.1"
        }
        return listOf(NeoBackport1211RecipePass())
    }
}

internal class NeoBackport1211RecipePass(
    private val owned: NeoBackportStaticItemFactories.RecipeResultIdentity? = null,
) : ProjectScopedPass {
    override val name = "NeoForge 1.21.1 proven stock recipe carriers"
    override val order = 20
    override fun finishProject(projectDir: Path) = Unit
    override fun analyze(projectDir: Path) = process(projectDir, write = false)
    override fun apply(projectDir: Path) = process(projectDir, write = true)

    private fun process(projectDir: Path, write: Boolean): PassResult {
        return try {
            require(!write || owned == null) { "A stage-owned recipe result proof cannot leave the developer transaction" }
            val plan = NeoBackportRecipeIngredients.plan(projectDir, owned)
            if (plan.errors().isNotEmpty()) return PassResult(name, emptyList(), plan.errors())
            if (write) {
                for (edit in plan.edits()) {
                    require(!Files.isSymbolicLink(edit.file()) && Files.readString(edit.file()) == edit.before()) { "Recipe changed after planning: ${edit.file()}" }
                }
                for (edit in plan.edits()) Files.writeString(edit.file(), edit.after())
            }
            PassResult(name, plan.edits().map { edit ->
                Change(edit.file(), 1, "Use the native 1.21.1 carrier with proven item identities",
                    edit.before(), edit.after(), Confidence.HIGH, "neo2612to1211-recipe-ingredient")
            })
        } catch (e: Exception) {
            PassResult(name, emptyList(), listOf(e.message ?: "Cannot verify the recipe migration"))
        }
    }
}
