package com.modporter.rules.fabric262toneoforge262

import com.modporter.core.pipeline.RuleExecution

/**
 * Component API v1 refusal categories for `fabric@26.2 -> neoforge@26.2`.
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

/** Stable namespaced rule IDs (`fabric262-neo262.<category>.<name>`). */
internal object FabricToNeo262RuleIds {
    // Entrypoint & environment annotations
    const val ENTRYPOINT_INTERFACE = "fabric262-neo262.entrypoint.strip-initializer-interface"
    const val ENTRYPOINT_ENVIRONMENT = "fabric262-neo262.entrypoint.environment-annotation"
    const val ENTRYPOINT_BOOTSTRAP = "fabric262-neo262.entrypoint.generate-mod-bootstrap"
    const val ENTRYPOINT_CLIENT_BOOTSTRAP = "fabric262-neo262.entrypoint.generate-client-bootstrap"
    const val ENTRYPOINT_RUNTIME_BRIDGE = "fabric262-neo262.entrypoint.generate-runtime-bridge"

    // Loader APIs (FabricLoader / EnvType -> FMLLoader / FMLEnvironment / ModList / FMLPaths / Dist)
    const val LOADER_FABRIC_LOADER = "fabric262-neo262.loader.fabric-loader"
    const val LOADER_ENV_TYPE = "fabric262-neo262.loader.env-type"

    // Fabric API -> NeoForge 26.2 event & subsystem migrations
    const val API_SERVER_LIFECYCLE = "fabric262-neo262.api.server-lifecycle-events"
    const val API_ARRAY_EVENT = "fabric262-neo262.api.array-backed-event"
    const val API_TICK_EVENTS = "fabric262-neo262.api.tick-events"
    const val API_WORLD_ENTITY_EVENTS = "fabric262-neo262.api.world-entity-events"
    const val API_CONNECTION_EVENTS = "fabric262-neo262.api.connection-events"
    const val API_COMMANDS = "fabric262-neo262.api.command-registration"
    const val API_CREATIVE_TABS = "fabric262-neo262.api.creative-tabs"
    const val API_TOOLTIPS = "fabric262-neo262.api.item-tooltip"
    const val API_KEY_MAPPINGS = "fabric262-neo262.api.key-mappings"
    const val API_RESOURCE_RELOAD = "fabric262-neo262.api.resource-reload"
    const val API_SCREEN_EVENTS = "fabric262-neo262.api.screen-events"
    const val API_INTERACT_EVENTS = "fabric262-neo262.api.interaction-events"
    const val API_NETWORKING = "fabric262-neo262.api.networking"
    const val API_REGISTRY = "fabric262-neo262.api.registry-register"
    const val API_LOOT_TABLES = "fabric262-neo262.api.loot-tables"
    const val API_ENTITIES = "fabric262-neo262.api.entities"
    const val API_BIOME_MODIFICATIONS = "fabric262-neo262.api.biome-modifications"

    // Build & metadata
    const val BUILD_DATAGEN_CLEANUP = "fabric262-neo262.build.datagen-cleanup"
    const val BUILD_GRADLE_WRAPPER = "fabric262-neo262.build.gradle-wrapper"
    const val BUILD_SETTINGS_GRADLE = "fabric262-neo262.build.settings-gradle"
    const val BUILD_GRADLE_SCRIPT = "fabric262-neo262.build.moddev-gradle"
    const val BUILD_GRADLE_PROPERTIES = "fabric262-neo262.build.gradle-properties"
    const val METADATA_MODS_TOML = "fabric262-neo262.metadata.neoforge-mods-toml"
    const val METADATA_MIXIN_CONFIG = "fabric262-neo262.metadata.mixin-config"
    const val ACCESS_WIDENER = "fabric262-neo262.accesswidener.to-access-transformer"

    // Final validation & explicit refusals
    const val VALIDATE_NO_FABRIC_APIS = "fabric262-neo262.validate.no-residual-fabric-apis"
    const val VALIDATE_PORTABLE_MIXINS = "fabric262-neo262.validate.portable-mixins"
}
