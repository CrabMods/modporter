package com.modporter.rules.neoforge2612tofabric2612

import com.modporter.core.pipeline.PassResult
import com.modporter.core.pipeline.RuleExecution
import com.modporter.report.ReportPaths
import java.nio.file.Path

internal fun PassResult.safeDecisions(root: Path): PassResult = copy(
    refusals = refusals.map {
        val relative = if (it.file.startsWith(root)) root.relativize(it.file) else Path.of(ReportPaths.file(it.file))
        it.copy(file = relative, reason = ReportPaths.text(it.reason))
    },
)

/**
 * Unified Rule Architecture v2 refusal categories for `neoforge@26.1.2 -> fabric@26.1.2`.
 * Every refusal emitted by this component carries an explicit category prefix `[<CATEGORY>]`.
 */
internal enum class RefusalCategory {
    SHADOWED_OWNER,
    MISSING_TARGET_SDK,
    AMBIGUOUS_TARGET,
    NON_LOSSLESS_FEATURE,
    UNSUPPORTED_LOADER_API,
    EVALUATION_ORDER_UNSAFE,
}

internal fun RuleExecution.Match.refuse(category: RefusalCategory, detail: String) {
    refuse("[${category.name}] $detail")
}

internal fun taggedReason(category: RefusalCategory, detail: String): String =
    "[${category.name}] $detail"

/** Stable namespaced rule IDs (`neo2612-fabric2612.<category>.<name>`). */
internal object NeoToFabric2612RuleIds {
    // Entrypoint & environment
    const val ENTRYPOINT_MOD_ANNOTATION = "neo2612-fabric2612.entrypoint.strip-mod-annotation"
    const val ENTRYPOINT_EVENT_SUBSCRIBER = "neo2612-fabric2612.entrypoint.event-bus-subscriber"
    const val ENTRYPOINT_BOOTSTRAP = "neo2612-fabric2612.entrypoint.generate-fabric-bootstrap"
    const val ENTRYPOINT_CLIENT_BOOTSTRAP = "neo2612-fabric2612.entrypoint.generate-client-bootstrap"
    const val ENTRYPOINT_RUNTIME_BRIDGE = "neo2612-fabric2612.entrypoint.generate-runtime-bridge"

    // Loader APIs (FMLLoader / FMLEnvironment / ModList / FMLPaths / Dist -> FabricLoader / EnvType)
    const val LOADER_FML_LOADER = "neo2612-fabric2612.loader.fml-loader"
    const val LOADER_DIST = "neo2612-fabric2612.loader.dist"

    // NeoForge 26.1.2 -> Fabric 26.1.2 event, registry & subsystem migrations
    const val API_DEFERRED_REGISTER = "neo2612-fabric2612.api.deferred-register"
    const val API_REGISTER_EVENT = "neo2612-fabric2612.api.register-event"
    const val API_SERVER_LIFECYCLE = "neo2612-fabric2612.api.server-lifecycle-events"
    const val API_TICK_EVENTS = "neo2612-fabric2612.api.tick-events"
    const val API_WORLD_ENTITY_EVENTS = "neo2612-fabric2612.api.world-entity-events"
    const val API_CONNECTION_EVENTS = "neo2612-fabric2612.api.connection-events"
    const val API_COMMANDS = "neo2612-fabric2612.api.command-registration"
    const val API_CREATIVE_TABS = "neo2612-fabric2612.api.creative-tabs"
    const val API_TOOLTIPS = "neo2612-fabric2612.api.item-tooltip"
    const val API_KEY_MAPPINGS = "neo2612-fabric2612.api.key-mappings"
    const val API_RESOURCE_RELOAD = "neo2612-fabric2612.api.resource-reload"
    const val API_SCREEN_EVENTS = "neo2612-fabric2612.api.screen-events"
    const val API_INTERACT_EVENTS = "neo2612-fabric2612.api.interaction-events"
    const val API_LOOT_TABLES = "neo2612-fabric2612.api.loot-tables"
    const val API_ENTITIES = "neo2612-fabric2612.api.entities"
    const val API_BIOME_MODIFIERS = "neo2612-fabric2612.api.biome-modifiers"
    const val API_MOD_LIFECYCLE = "neo2612-fabric2612.api.mod-lifecycle-events"
    const val API_NETWORKING = "neo2612-fabric2612.api.networking"
    const val API_PARTICLES = "neo2612-fabric2612.api.particle-providers"
    const val API_BLOCK_COLORS = "neo2612-fabric2612.api.block-colors"
    const val API_CONFIG = "neo2612-fabric2612.api.config"
    const val API_TAGS = "neo2612-fabric2612.api.tags"

    // Build, metadata & access transformers
    const val BUILD_GRADLE_WRAPPER = "neo2612-fabric2612.build.gradle-wrapper"
    const val BUILD_SETTINGS_GRADLE = "neo2612-fabric2612.build.settings-gradle"
    const val BUILD_GRADLE_SCRIPT = "neo2612-fabric2612.build.fabric-loom-gradle"
    const val BUILD_GRADLE_PROPERTIES = "neo2612-fabric2612.build.gradle-properties"
    const val BUILD_DATAGEN_CLEANUP = "neo2612-fabric2612.build.datagen-cleanup"
    const val METADATA_FABRIC_MOD_JSON = "neo2612-fabric2612.metadata.fabric-mod-json"
    const val METADATA_MIXIN_CONFIG = "neo2612-fabric2612.metadata.mixin-config"
    const val ACCESS_TRANSFORMER = "neo2612-fabric2612.accesstransformer.to-access-widener"

    // Final strict validation & explicit refusals
    const val VALIDATE_NO_NEOFORGE_APIS = "neo2612-fabric2612.validate.no-residual-neoforge-apis"
    const val VALIDATE_PORTABLE_MIXINS = "neo2612-fabric2612.validate.portable-mixins"
}
