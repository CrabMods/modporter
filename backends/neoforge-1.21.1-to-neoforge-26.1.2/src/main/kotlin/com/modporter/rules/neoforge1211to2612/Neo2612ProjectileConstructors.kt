package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * The old item-projectile constructors left the default synced stack alone. Target overloads with an ItemStack call
 * virtual setItem, introducing a copy and a callback after construction. Retain the two old overloads on a generated
 * abstract base, using the unchanged native two-argument constructor and the source position/owner sequence.
 *
 * Source ThrowableItemProjectile c8ba33f3f1b11eb7ee6f739ced3e5ff3d620dfc117a857d60b357d02735be63b and
 * ThrowableProjectile e25c1d89e173e519550c65b03960c700be68084915a24946ddd9ab7c2ad5fa81;
 * target ThrowableItemProjectile 2525b01240f3eef946d56de1710e6ddbd0f792971988d3047f5a4f874dfa655d.
 * Only named direct subclasses change their base; other references still name the native target class.
 */
internal class Neo2612ProjectileConstructors(private val project: Path, units: List<CompilationUnit>) {
    private val late = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val pkg by lazy { "com.modporter.generated.${Neo2612Datagen().modId(project)}.v2612.entity" }
    private var used = false

    init {
        for (unit in units) {
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                if (creation.arguments.size !in setOf(3, 5)) continue
                if (runCatching { creation.type.resolve().asReferenceType().qualifiedName }.getOrNull() != SOURCE) continue
                throw IllegalArgumentException("Anonymous or direct legacy item-projectile construction needs its own base transport: $creation")
            }
            for (owner in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                val base = owner.extendedTypes.singleOrNull() ?: continue
                if (runCatching { base.resolve().asReferenceType().qualifiedName }.getOrNull() != SOURCE) continue
                require(!Neo2612EntityRendering.isMixinUnit(unit)) { "Item-projectile mixin superclass cannot gain a generated constructor base: $owner" }
                require(base.typeArguments.isEmpty) { "Legacy item-projectile base is not generic: $base" }
                used = true
                late.getOrPut(unit) { mutableListOf() } += {
                    // Other planners retain the original declaration and may have replaced this type with its native target.
                    owner.extendedTypes[0] = StaticJavaParser.parseClassOrInterfaceType("$pkg.LegacyThrowableItemProjectile")
                }
            }
        }
    }

    fun lateActions(unit: CompilationUnit): List<() -> Unit> = late[unit].orEmpty()
    fun generated(): Map<Path, String> = if (!used) emptyMap() else mapOf(
        project.resolve("src/main/java/${pkg.replace('.', '/')}/LegacyThrowableItemProjectile.java") to
            requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/LegacyThrowableItemProjectile.java.template"))
                .bufferedReader().use { it.readText() }.replace("@PACKAGE@", pkg))
    fun notes(): List<ReportNote> = if (!used) emptyList() else listOf(ReportNote("Item projectile constructors",
        "Legacy item-projectile subclasses keep the source default synced stack, position and owner initialization order. " +
            "The generated base calls the unchanged native two-argument constructor; it does not introduce a setItem callback or stack copy."))

    companion object { const val SOURCE = "net.minecraft.world.entity.projectile.ThrowableItemProjectile" }
}
