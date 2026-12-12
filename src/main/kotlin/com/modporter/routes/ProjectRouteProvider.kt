package com.modporter.routes

import java.nio.file.Path
import java.util.ServiceLoader

/** Projects with a whole-tree, atomic backend must not go through partial Pass writes. */
interface ProjectRouteProvider {
    val id: String
    fun run(context: MigrationContext, input: ProjectRouteInput): String
}

data class ProjectRouteInput(
    val source: Path,
    val output: Path?,
    val sdkLock: Path,
    val original: Path?,
    val dryRun: Boolean,
    val yarnClassPreflight: Path? = null,
    val firstBuildHandoff: ProjectBuildHandoff? = null,
    val qualifiedProjection: ProjectSourceProjection? = null,
)

/** Independently reviewed input for an optional, source-only projection. */
data class ProjectSourceProjection @JvmOverloads constructor(
    val profile: Path,
    val trustedProfileSha256: String,
    val intent: Path?,
    val trustedIntentSha256: String?,
    val evidence: ProjectSourceEvidence? = null,
)

/** Source-only verification, never first-hop build admission. */
data class ProjectSourceEvidence(
    val plan: Path,
    val toolchain: Path,
    val receipt: Path,
    val trustedReceiptSha256: String,
)

/** Optional independent build evidence; validation is the project provider's responsibility. */
data class ProjectBuildHandoff(
    val archive: Path,
    val receipt: Path,
    val trustedReceiptSha256: String,
)

object ProjectRouteProviders {
    fun get(context: MigrationContext): ProjectRouteProvider {
        val id = requireNotNull(context.route.projectProvider)
        val providers = ServiceLoader.load(ProjectRouteProvider::class.java).filter { it.id == id }.toList()
        require(providers.size == 1) { "Expected exactly one bundled project provider for $id; found ${providers.size}" }
        return providers.single()
    }
}
