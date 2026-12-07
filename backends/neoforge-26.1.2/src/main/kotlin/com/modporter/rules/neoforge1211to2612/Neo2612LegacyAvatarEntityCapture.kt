package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.StringLiteralExpr
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText

/** Carry the actual 1.21.1 player into the corresponding 26.1.2 HumanoidModel setupAnim invocation. */
internal class Neo2612LegacyAvatarEntityCapture(
    private val project: Path,
    private val mixins: Neo2612GeneratedMixins,
    private val enabled: Boolean = true,
    units: List<CompilationUnit> = emptyList()
) {
    private data class Match(
        val mixinUnit: CompilationUnit,
        val mixinFqn: String,
        val mixinPkg: String,
        val mixinSimple: String,
        val ownerUnit: CompilationUnit,
        val ownerFqn: String,
        val ownerSimple: String,
        val beforeMethod: String,
        val afterMethod: String
    )

    private val modId by lazy { Neo2612ModMetadata.supportOwner(project) }

    private val match: Match? = if (!enabled) null else detect(units)

    private fun detect(units: List<CompilationUnit>): Match? {
        val unitsByFqn = units.mapNotNull { u -> u.types.singleOrNull()?.fullyQualifiedName?.orElse(null)?.let { it to u } }.toMap()
        for (unit in units) {
            val type = unit.types.singleOrNull() as? ClassOrInterfaceDeclaration ?: continue
            val isHumanoidMixin = type.annotations.any { ann ->
                ann.nameAsString == "Mixin" && (
                    ann.findAll(ClassExpr::class.java).any { it.typeAsString.substringAfterLast('.') == "HumanoidModel" } ||
                        ann.findAll(StringLiteralExpr::class.java).any { it.asString().substringAfterLast('.') == "HumanoidModel" }
                    )
            }
            if (!isHumanoidMixin) continue
            val injects = type.methods.filter { method ->
                method.annotations.any { it.nameAsString == "Inject" } &&
                    method.annotations.any { ann -> ann.findAll(StringLiteralExpr::class.java).any { it.asString().contains("setupAnim") } }
            }
            if (injects.size != 2) continue
            val headInject = injects.firstOrNull { m -> m.annotations.any { it.toString().contains("HEAD") } } ?: continue
            val tailInject = injects.firstOrNull { m -> m.annotations.any { it.toString().contains("RETURN") || it.toString().contains("TAIL") } } ?: continue
            val headCall = headInject.findAll(MethodCallExpr::class.java).firstOrNull { it.arguments.size == 2 && it.scope.isPresent } ?: continue
            val tailCall = tailInject.findAll(MethodCallExpr::class.java).firstOrNull { it.arguments.size == 2 && it.scope.isPresent } ?: continue
            val ownerFqn = runCatching { headCall.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            val tailOwnerFqn = runCatching { tailCall.resolve().declaringType().qualifiedName }.getOrNull() ?: continue
            if (ownerFqn != tailOwnerFqn) continue
            val ownerUnit = unitsByFqn[ownerFqn] ?: continue
            val mixinFqn = type.fullyQualifiedName.orElse(null) ?: continue
            return Match(
                mixinUnit = unit,
                mixinFqn = mixinFqn,
                mixinPkg = unit.packageDeclaration.map { it.nameAsString }.orElse(""),
                mixinSimple = type.nameAsString,
                ownerUnit = ownerUnit,
                ownerFqn = ownerFqn,
                ownerSimple = ownerFqn.substringAfterLast('.'),
                beforeMethod = headCall.nameAsString,
                afterMethod = tailCall.nameAsString
            )
        }
        return null
    }

    fun replacement(unit: CompilationUnit, before: String): String? {
        val m = match ?: return null
        if (unit !== m.mixinUnit && unit !== m.ownerUnit) return null
        return if (unit === m.mixinUnit) {
            val resourcesDir = project.resolve("src/main/resources")
            if (Files.isDirectory(resourcesDir)) {
                val mixinConfigs = Files.list(resourcesDir).use { stream ->
                    stream.filter { it.fileName.toString().endsWith(".mixins.json") }.toList()
                }
                if (mixinConfigs.isNotEmpty()) {
                    val count = mixinConfigs.count { configFile ->
                        val config = Json.parseToJsonElement(configFile.readText()).jsonObject
                        val pkgPrefix = config["package"]?.jsonPrimitive?.content.orEmpty()
                        val entries = config["client"]?.jsonArray?.map {
                            val rel = it.jsonPrimitive.content
                            if (pkgPrefix.isEmpty()) rel else "$pkgPrefix.$rel"
                        }.orEmpty()
                        m.mixinFqn in entries
                    }
                    require(count == 1) { "The humanoid pose mixin ${m.mixinFqn} must be registered once on the client" }
                }
            }
            val captureSource = template("LegacyAvatarEntityCapture")
                .replace("@OWNER_FQN@", m.ownerFqn)
                .replace("@OWNER_SIMPLE@", m.ownerSimple)
                .replace("@KEY_FIELD@", KEY_FIELD)
            mixins.register(project, Neo2612GeneratedMixins.Mixin(
                "LegacyAvatarEntityCapture", captureSource,
                "net.minecraft.client.renderer.entity.player.AvatarRenderer",
                "net/minecraft/client/renderer/entity/player/AvatarRenderer.java",
                "2cb94bed47c1d4ee83e4213e0adebab20eb0b61de031f91317f7183eaf66f7ee",
                Neo2612GeneratedMixins.Side.CLIENT, family = "avatar entity capture"
            ))
            template("LegacyAvatarHumanoidMixin")
                .replace("@PACKAGE@", m.mixinPkg)
                .replace("@CLASS@", m.mixinSimple)
                .replace("@OWNER_FQN@", m.ownerFqn)
                .replace("@OWNER_SIMPLE@", m.ownerSimple)
                .replace("@KEY_FIELD@", KEY_FIELD)
                .replace("@BEFORE_METHOD@", m.beforeMethod)
                .replace("@AFTER_METHOD@", m.afterMethod)
        } else {
            val classDecl = "public class ${m.ownerSimple} {"
            require(before.contains(classDecl) &&
                before.contains("import net.createmod.catnip.animation.AnimationTickHolder;") &&
                before.contains("import net.createmod.catnip.math.AngleHelper;"))
            before.replace("import net.createmod.catnip.animation.AnimationTickHolder;",
                "import net.createmod.catnip.api.client.animation.AnimationTickHolder;")
                .replace("import net.createmod.catnip.math.AngleHelper;", "import net.createmod.catnip.api.math.AngleHelper;")
                .replace(classDecl, """
                    $classDecl
                        public static final net.minecraft.util.context.ContextKey<net.minecraft.client.player.AbstractClientPlayer> $KEY_FIELD =
                            new net.minecraft.util.context.ContextKey<>(net.minecraft.resources.Identifier.fromNamespaceAndPath("$modId", "avatar_player"));
                """.trimIndent())
        }
    }

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }

    companion object {
        const val RULE = "neo2612-legacy-avatar-entity-capture"
        private const val KEY_FIELD = "MODPORTER_AVATAR_PLAYER"
    }
}
