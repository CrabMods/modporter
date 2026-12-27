package com.modporter.rules.fabric2612toneoforge2612

import com.modporter.core.pipeline.RuleExecution

/**
 * Unified Rule Architecture v2 refusal categories for `fabric@26.1.2 -> neoforge@26.1.2`.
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

/** Stable namespaced rule IDs (`fabric2612-neo2612.<category>.<name>`). */
internal object FabricToNeo2612RuleIds {
    // Entrypoint & environment annotations
    const val ENTRYPOINT_INTERFACE = "fabric2612-neo2612.entrypoint.strip-initializer-interface"
    const val ENTRYPOINT_ENVIRONMENT = "fabric2612-neo2612.entrypoint.environment-annotation"
    const val ENTRYPOINT_BOOTSTRAP = "fabric2612-neo2612.entrypoint.generate-mod-bootstrap"
    const val ENTRYPOINT_CLIENT_BOOTSTRAP = "fabric2612-neo2612.entrypoint.generate-client-bootstrap"
    const val ENTRYPOINT_RUNTIME_BRIDGE = "fabric2612-neo2612.entrypoint.generate-runtime-bridge"

    // Loader APIs (FabricLoader / EnvType -> FMLLoader / FMLEnvironment / ModList / FMLPaths / Dist)
    const val LOADER_FABRIC_LOADER = "fabric2612-neo2612.loader.fabric-loader"
    const val LOADER_ENV_TYPE = "fabric2612-neo2612.loader.env-type"

    // Fabric API -> NeoForge 26.1.2 event & subsystem migrations
    const val API_SERVER_LIFECYCLE = "fabric2612-neo2612.api.server-lifecycle-events"
    const val API_ARRAY_EVENT = "fabric2612-neo2612.api.array-backed-event"
    const val API_TICK_EVENTS = "fabric2612-neo2612.api.tick-events"
    const val API_WORLD_ENTITY_EVENTS = "fabric2612-neo2612.api.world-entity-events"
    const val API_CONNECTION_EVENTS = "fabric2612-neo2612.api.connection-events"
    const val API_COMMANDS = "fabric2612-neo2612.api.command-registration"
    const val API_CREATIVE_TABS = "fabric2612-neo2612.api.creative-tabs"
    const val API_TOOLTIPS = "fabric2612-neo2612.api.item-tooltip"
    const val API_KEY_MAPPINGS = "fabric2612-neo2612.api.key-mappings"
    const val API_RESOURCE_RELOAD = "fabric2612-neo2612.api.resource-reload"
    const val API_SCREEN_EVENTS = "fabric2612-neo2612.api.screen-events"
    const val API_INTERACT_EVENTS = "fabric2612-neo2612.api.interaction-events"
    const val API_NETWORKING = "fabric2612-neo2612.api.networking"
    const val API_REGISTRY = "fabric2612-neo2612.api.registry-register"
    const val API_LOOT_TABLES = "fabric2612-neo2612.api.loot-tables"
    const val API_ENTITIES = "fabric2612-neo2612.api.entities"
    const val API_BIOME_MODIFICATIONS = "fabric2612-neo2612.api.biome-modifications"

    // Build & metadata
    const val BUILD_DATAGEN_CLEANUP = "fabric2612-neo2612.build.datagen-cleanup"
    const val BUILD_GRADLE_WRAPPER = "fabric2612-neo2612.build.gradle-wrapper"
    const val BUILD_SETTINGS_GRADLE = "fabric2612-neo2612.build.settings-gradle"
    const val BUILD_GRADLE_SCRIPT = "fabric2612-neo2612.build.moddev-gradle"
    const val BUILD_GRADLE_PROPERTIES = "fabric2612-neo2612.build.gradle-properties"
    const val METADATA_MODS_TOML = "fabric2612-neo2612.metadata.neoforge-mods-toml"
    const val METADATA_MIXIN_CONFIG = "fabric2612-neo2612.metadata.mixin-config"
    const val ACCESS_WIDENER = "fabric2612-neo2612.accesswidener.to-access-transformer"

    // Final validation & explicit refusals
    const val VALIDATE_NO_FABRIC_APIS = "fabric2612-neo2612.validate.no-residual-fabric-apis"
    const val VALIDATE_PORTABLE_MIXINS = "fabric2612-neo2612.validate.portable-mixins"
}
