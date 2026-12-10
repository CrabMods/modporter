// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.InstanceOfExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.expr.StringLiteralExpr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/** Preserve player-only arm-pose hooks on PlayerRenderer mixins and active BOW poses on matched items. */
internal class Neo2612LegacyArmPoses(project: Path, units: List<CompilationUnit>) {
    private data class Match(
        val unit: CompilationUnit,
        val fqn: String,
        val pkg: String,
        val simpleName: String,
        val customInterfaceFqn: String,
        val customInterfaceSimple: String,
        val customMethodName: String,
        val bowItems: List<Pair<String, String>>
    )

    private val match: Match? = units.asSequence().mapNotNull { unit ->
        val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: return@mapNotNull null
        val isPlayerRendererMixin = type.annotations.any { ann ->
            ann.nameAsString == "Mixin" && (
                ann.findAll(com.github.javaparser.ast.expr.ClassExpr::class.java).any {
                    it.typeAsString.substringAfterLast('.') == "PlayerRenderer"
                } || ann.findAll(StringLiteralExpr::class.java).any {
                    it.asString().substringAfterLast('.') == "PlayerRenderer"
                }
            )
        }
        if (!isPlayerRendererMixin) return@mapNotNull null
        val inject = type.methods.singleOrNull { method ->
            method.annotations.any { it.nameAsString == "Inject" } &&
                method.annotations.any { ann ->
                    ann.findAll(StringLiteralExpr::class.java).any { it.asString().contains("getArmPose") }
                }
        } ?: return@mapNotNull null
        val check = inject.findAll(InstanceOfExpr::class.java).firstOrNull { expr ->
            expr.expression.toString().endsWith(".getItem()")
        } ?: return@mapNotNull null
        val interfaceRef = runCatching { check.type.resolve().asReferenceType() }.getOrNull() ?: return@mapNotNull null
        val interfaceDecl = interfaceRef.typeDeclaration.orElse(null) ?: return@mapNotNull null
        if (!interfaceDecl.isInterface) return@mapNotNull null
        val call = inject.findAll(MethodCallExpr::class.java).firstOrNull { methodCall ->
            runCatching { methodCall.resolve().declaringType().qualifiedName }.getOrNull() == interfaceRef.qualifiedName
        } ?: return@mapNotNull null
        val fqn = type.fullyQualifiedName.orElse(null) ?: return@mapNotNull null
        val pkg = unit.packageDeclaration.map { it.nameAsString }.orElse("")
        Match(
            unit = unit,
            fqn = fqn,
            pkg = pkg,
            simpleName = type.nameAsString,
            customInterfaceFqn = interfaceRef.qualifiedName,
            customInterfaceSimple = interfaceRef.qualifiedName.substringAfterLast('.'),
            customMethodName = call.nameAsString,
            bowItems = bowPoseItems(units)
        )
    }.singleOrNull()

    private val bowItemFqns = match?.bowItems?.map { it.first }?.toSet().orEmpty()

    private val targetSource = match?.let { detected ->
        val resourcesDir = project.resolve("src/main/resources")
        if (Files.isDirectory(resourcesDir)) {
            val mixinConfigs = Files.list(resourcesDir).use { stream ->
                stream.filter { it.fileName.toString().endsWith(".mixins.json") }.toList()
            }
            if (mixinConfigs.isNotEmpty()) {
                val registered = mixinConfigs.count { configFile ->
                    val config = Json.parseToJsonElement(configFile.readText()).jsonObject
                    val pkgPrefix = config["package"]?.jsonPrimitive?.content.orEmpty()
                    val fullNames = config["client"]?.jsonArray?.map {
                        val rel = it.jsonPrimitive.content
                        if (pkgPrefix.isEmpty()) rel else "$pkgPrefix.$rel"
                    }.orEmpty()
                    detected.fqn in fullNames
                }
                require(registered == 1) {
                    "The avatar arm pose mixin ${detected.fqn} must be registered once on the client"
                }
            }
        }
        val imports = (listOf(detected.customInterfaceFqn) + detected.bowItems.map { it.first })
            .distinct().sorted().joinToString("\n") { "import $it;" }
        val hasExtra = if (detected.bowItems.isEmpty()) "" else detected.bowItems.joinToString("") { " || stack.getItem() instanceof ${it.second}" }
        val bowBranches = if (detected.bowItems.isEmpty()) "" else detected.bowItems.joinToString("") { (_, simple) ->
            "        if (!stack.isEmpty() && stack.getItem() instanceof $simple && player.getUsedItemHand() == hand\n" +
                "            && player.getUseItemRemainingTicks() > 0 && stack.getUseAnimation() == ItemUseAnimation.BOW) {\n" +
                "            return ArmPose.BOW_AND_ARROW;\n" +
                "        }\n"
        }
        requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyAvatarArmPoses.java.template"))
            .bufferedReader().use { it.readText() }
            .replace("@PACKAGE@", detected.pkg)
            .replace("@IMPORTS@", imports)
            .replace("@CLASS@", detected.simpleName)
            .replace("@CUSTOM_ARM_POSE_SIMPLE@", detected.customInterfaceSimple)
            .replace("@CUSTOM_ARM_POSE_METHOD@", detected.customMethodName)
            .replace("@POSE_HAS_EXTRA@", hasExtra)
            .replace("@POSE_BOW_BRANCH@", bowBranches)
    }

    fun replacement(unit: CompilationUnit): String? = targetSource.takeIf { unit === match?.unit }

    fun preservesBowPose(owner: String): Boolean = targetSource != null && owner in bowItemFqns

    companion object {
        const val RULE = "neo2612-legacy-avatar-arm-poses"

        private fun bowPoseItems(units: List<CompilationUnit>): List<Pair<String, String>> = units.asSequence()
            .flatMap { it.types.asSequence().filterIsInstance<ClassOrInterfaceDeclaration>() }
            .filter { decl ->
                runCatching { decl.resolve().allAncestors.any { it.qualifiedName == "net.minecraft.world.item.Item" } }.getOrDefault(false) &&
                    decl.methods.any { method ->
                        method.nameAsString == "getUseAnimation" &&
                            method.findAll(ReturnStmt::class.java).any { ret ->
                                ret.expression.map { it.toString().endsWith("UseAnim.BOW") }.orElse(false)
                            }
                    }
            }
            .mapNotNull { decl -> decl.fullyQualifiedName.orElse(null)?.let { it to decl.nameAsString } }
            .distinctBy { it.first }
            .sortedBy { it.first }
            .toList()
    }
}
