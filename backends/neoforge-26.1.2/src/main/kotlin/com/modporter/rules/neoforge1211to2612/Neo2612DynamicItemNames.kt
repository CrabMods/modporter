// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.SuperExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import java.nio.file.Path
import java.security.MessageDigest
import java.util.IdentityHashMap
import kotlin.io.path.readBytes

/** Preserve source-owned description dispatch when the native item getter became final. */
internal class Neo2612DynamicItemNames(private val project: Path, private val mixins: Neo2612GeneratedMixins) {
    private val owners = IdentityHashMap<CompilationUnit, MutableList<ClassOrInterfaceDeclaration>>()

    internal class NamePlan(val initial: (ExplicitConstructorInvocationStmt, Int) -> Expression, val rewrite: () -> Unit)

    fun bind(unit: CompilationUnit, owner: ClassOrInterfaceDeclaration, method: MethodDeclaration, returned: Expression): NamePlan? {
        val resolvedOwner = owner.resolve()
        val profile = PROFILES[resolvedOwner.qualifiedName] ?: return null
        val source = unit.storage.orElse(null)?.path ?: return null
        val hash = MessageDigest.getInstance("SHA-256").digest(source.readBytes()).joinToString("") { "%02x".format(it) }
        require(hash == profile) { "Dynamic item name source differs from the reviewed constructor and description: ${resolvedOwner.qualifiedName}" }
        require(resolvedOwner.allMethods.none { it.name == HOOK || it.name == "getDescriptionId" &&
            it.declaration.numberOfParams == 1 && it.declaration.declaringType().qualifiedName != ITEM }) {
            "Dynamic item name already has a source naming bridge: ${resolvedOwner.qualifiedName}"
        }
        require(Neo2612ModMetadata.modIdOrNull(project) == "create") { "Reviewed Create item names need the create mod id" }
        if (owners.isEmpty()) mixins.register(project, Neo2612GeneratedMixins.Mixin(
            name = "DynamicItemNameMixin",
            source = template("DynamicItemNameMixin").replace("@CONTRACT@", "$PACKAGE.LegacyDynamicItemName"),
            target = ITEM,
            targetSource = "net/minecraft/world/item/Item.java",
            targetSourceSha256 = "ef86298f06ad1b1db649e668d1eedaa7a703a07f2cab154994f3df76086f6885",
            family = "legacy dynamic item names"
        ))
        owners.getOrPut(unit) { mutableListOf() } += owner
        val capturedBurner = resolvedOwner.qualifiedName == BURNER
        val inherited = if (capturedBurner) returned.findAll(MethodCallExpr::class.java).single {
            it.nameAsString == "getDescriptionId" && it.scope.orElse(null) is SuperExpr
        } else null
        return NamePlan(
            initial = { invocation, index ->
                if (capturedBurner) {
                    val block = invocation.getArgument(0).asNameExpr().nameAsString
                    val properties = invocation.getArgument(index).asNameExpr().nameAsString
                    StaticJavaParser.parseExpression("capturedBlaze ? $block.getDescriptionId() : \"item.create.\" + $properties.effectiveModel().getPath()")
                } else returned.clone()
            },
            rewrite = {
                inherited?.setScope(MethodCallExpr(ThisExpr(), "getBlock"))
                method.setName(HOOK)
            }
        )
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> = owners[unit].orEmpty().map { owner ->
        { owner.addImplementedType(StaticJavaParser.parseClassOrInterfaceType("$PACKAGE.LegacyDynamicItemName")); Unit }
    }

    fun printed(unit: CompilationUnit, text: String): String = owners[unit].orEmpty().fold(text) { current, owner ->
        Neo2612PrintedSource.classHeader(owner, current)
    }

    fun generated(): Map<Path, String> = if (owners.isEmpty()) emptyMap() else mapOf(
        project.resolve("src/main/java/${PACKAGE.replace('.', '/')}/LegacyDynamicItemName.java") to
            template("LegacyDynamicItemName").replace("@PACKAGE@", PACKAGE)
    )

    private fun template(name: String): String = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template"))
        .bufferedReader().use { it.readText() }.replace("@HOOK@", HOOK)

    private companion object {
        const val ITEM = "net.minecraft.world.item.Item"
        const val PACKAGE = "com.modporter.generated.create.v2612.items"
        const val HOOK = "modporter\$create\$legacyDescriptionId"
        const val BURNER = "com.simibubi.create.content.processing.burner.BlazeBurnerBlockItem"
        val PROFILES = mapOf(
            "com.simibubi.create.content.logistics.box.PackageItem" to "9c933b41cc0d4ea470a3017dd91fc841195da207e6509e566a4edcbcca07b4a1",
            BURNER to "4a2fcea5b4b7d08faf1a5e6ca6005391b1a631124074328404749daacf033071"
        )
    }
}
