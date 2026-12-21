package com.modporter.rules

import com.modporter.routes.MigrationContext
import java.util.ServiceLoader

/** Resolves capabilities of the registered and already selected rule pack implementations only. */
internal object OptInPortStages {
    fun provider(context: MigrationContext, stageId: String): OptInPortStageProvider {
        require(stageId.matches(Regex("[a-z][a-z0-9-]{0,63}"))) { "Invalid opt-in stage name" }
        val chosen=context.route.rulePacks.toSet()
        val selected=ServiceLoader.load(RulePackProvider::class.java).filter { it.id in chosen }.groupBy { it.id }
        val matches=chosen.mapNotNull { id ->
            val pack=RulePacks.descriptor(id)
            require(pack.from==context.source.platform && pack.to==context.target.platform) {
                "Selected rule pack applies to a different profile"
            }
            val group=selected[id].orEmpty()
            require(group.size==1) { "Expected one bundled implementation for selected rule pack $id; found ${group.size}" }
            (group.single() as? OptInPortStageProvider)?.takeIf { stageId in it.optInPortStages }
        }
        require(matches.size==1) {
            if (matches.isEmpty()) "Selected route packs do not support opt-in stage '$stageId'"
            else "Multiple selected rule packs declare opt-in stage '$stageId'"
        }
        return matches.single()
    }
}
