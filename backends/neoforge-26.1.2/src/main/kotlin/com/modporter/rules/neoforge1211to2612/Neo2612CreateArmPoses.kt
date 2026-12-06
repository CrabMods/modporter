// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Path
import kotlin.io.path.readText

/** Preserve Create's player-only arm-pose hook and the package's active BOW pose. */
internal class Neo2612CreateArmPoses(project: Path, units: List<CompilationUnit>) {
    private val sourceMixin = units.singleOrNull {
        it.types.singleOrNull()?.fullyQualifiedName?.orElse(null) == MIXIN_NAME
    }?.takeIf { Neo2612CreateSourceSnapshot().matches(project) }

    private val targetSource = sourceMixin?.let {
        val config = Json.parseToJsonElement(project.resolve("src/main/resources/create.mixins.json").readText()).jsonObject
        require(config.getValue("package").jsonPrimitive.content == "com.simibubi.create.foundation.mixin" &&
            config.getValue("client").jsonArray.count { it.jsonPrimitive.content == "client.PlayerRendererMixin" } == 1) {
            "The reviewed Create arm pose hook must be registered once on the client"
        }
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/CreateAvatarArmPoses.java.template"))
            .bufferedReader().use { template -> template.readText() }
    }

    fun replacement(unit: CompilationUnit): String? = targetSource.takeIf { unit === sourceMixin }

    fun preservesBowPose(owner: String): Boolean = targetSource != null && owner == PACKAGE_ITEM

    companion object {
        const val RULE = "neo2612-create-avatar-arm-poses"
        private const val MIXIN_NAME = "com.simibubi.create.foundation.mixin.client.PlayerRendererMixin"
        private const val PACKAGE_ITEM = "com.simibubi.create.content.logistics.box.PackageItem"
    }
}
