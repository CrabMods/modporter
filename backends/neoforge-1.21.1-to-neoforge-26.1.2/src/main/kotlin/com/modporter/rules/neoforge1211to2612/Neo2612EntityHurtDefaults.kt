package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.TypeDeclaration
import com.github.javaparser.resolution.declarations.ResolvedMethodDeclaration
import com.github.javaparser.resolution.declarations.ResolvedReferenceTypeDeclaration
import com.modporter.core.pipeline.ReportNote
import java.nio.file.Path
import java.util.IdentityHashMap

/**
 * Restores the exact 1.21.1 `Entity#hurt(DamageSource, float)` default for project entity classes.
 *
 * Source `Entity#hurt` rejected `isInvulnerableTo(source)`, otherwise called `markHurt()`, and returned false on both
 * logical sides. Target 26.1.2 makes `hurt` final and dispatches to `hurtServer`/`hurtClient`. Only the topmost eligible
 * project class receives transported hooks, so its eligible project descendants inherit the same source contract.
 *
 * A target-native final `hurtServer` is classified before an override is emitted. `PrimedTnt` is the source-proven
 * exceptional owner: its final target hook returns false without the old invulnerability evaluation or `markHurt`.
 * Eligible project `PrimedTnt` subtypes therefore receive only `hurtClient`; a generated, target-sha-bound HEAD mixin
 * restores the source server body for those exact project subtype names. Other target-final owners fail closed.
 */
internal class Neo2612EntityHurtDefaults(
    private val units: List<CompilationUnit>,
    private val project: Path? = null,
    private val mixins: Neo2612GeneratedMixins? = null
) {
    private data class Candidate(
        val declaration: ClassOrInterfaceDeclaration,
        val resolved: ResolvedReferenceTypeDeclaration,
        val unit: CompilationUnit
    )

    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private var primedTntBridge = false

    init {
        val candidates = mutableListOf<Candidate>()
        for (unit in units) for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (Neo2612EntityRendering.isMixinUnit(unit) || declaration.isInterface) continue
            val resolved = runCatching { declaration.resolve() }.getOrNull() ?: continue
            if (!isA(resolved, ENTITY)) continue
            val inheritedHurt = method(resolved, "hurt", listOf(DAMAGE_SOURCE, "float")) ?: continue
            if (inheritedHurt.declaringType().qualifiedName != ENTITY) continue

            val invulnerability = method(resolved, "isInvulnerableTo", listOf(DAMAGE_SOURCE))
            require(invulnerability != null && invulnerability.declaringType().qualifiedName == ENTITY) {
                "1.21.1 Entity#hurt called the virtual isInvulnerableTo(DamageSource), but ${resolved.qualifiedName} inherits/declares " +
                    "that method from ${invulnerability?.declaringType()?.qualifiedName ?: "an unresolved owner"}; 26.1.2 only exposes " +
                    "final isInvulnerableToBase, so the old default damage body cannot be transported"
            }
            val hooks = runCatching { resolved.allMethods.filter { it.name in HOOK_NAMES }.map { it.declaration.qualifiedSignature }.distinct() }
                .getOrElse { throw IllegalArgumentException("Cannot prove existing damage hooks for ${resolved.qualifiedName}: ${it.message}", it) }
            require(hooks.isEmpty()) {
                "${resolved.qualifiedName} already has a source/project ${HOOK_NAMES.joinToString("/")} hook; default damage migration would silently replace one side: ${hooks.joinToString()}"
            }
            candidates += Candidate(declaration, resolved, unit)
        }

        val candidateOwners = candidates.map { it.resolved.qualifiedName }.toSet()
        val primedGuards = mutableListOf<String>()
        for (candidate in candidates) {
            val inheritedFromProject = runCatching { candidate.resolved.allAncestors.any { it.qualifiedName in candidateOwners } }.getOrElse {
                throw IllegalArgumentException("Cannot prove project damage ancestors for ${candidate.resolved.qualifiedName}: ${it.message}", it)
            }
            if (inheritedFromProject) continue

            val finalOwners = runCatching {
                candidate.resolved.allAncestors.map { it.qualifiedName }.filter { it in TARGET_FINAL_HURT_SERVER }.distinct()
            }.getOrElse { throw IllegalArgumentException("Cannot prove target-final damage ancestors for ${candidate.resolved.qualifiedName}: ${it.message}", it) }
            require(finalOwners.size <= 1) {
                "${candidate.resolved.qualifiedName} reaches multiple 26.1.2 final hurtServer owners: ${finalOwners.joinToString()}"
            }
            val finalOwner = finalOwners.singleOrNull()
            require(finalOwner == null || finalOwner == PRIMED_TNT) {
                "${candidate.resolved.qualifiedName} inherits Entity#hurt in 1.21.1 but 26.1.2 $finalOwner has final hurtServer; " +
                    "no source-equivalent native bridge is defined, so an illegal override is refused"
            }
            if (finalOwner == PRIMED_TNT) {
                val explicitDescendants = explicitLegacyHurtDescendants(candidate.resolved)
                require(explicitDescendants.isEmpty()) {
                    "The guarded PrimedTnt bridge for ${candidate.resolved.qualifiedName} would also intercept project descendants " +
                        "with explicit 1.21.1 hurt overrides: ${explicitDescendants.joinToString()}"
                }
            }

            actions.getOrPut(candidate.unit) { mutableListOf() } += {
                if (finalOwner == null) candidate.declaration.addMember(StaticJavaParser.parseBodyDeclaration(SERVER))
                candidate.declaration.addMember(StaticJavaParser.parseBodyDeclaration(CLIENT))
            }
            if (finalOwner == PRIMED_TNT) primedGuards += binaryName(candidate.declaration)
        }

        if (primedGuards.isNotEmpty()) {
            val root = requireNotNull(project) { "PrimedTnt default damage transport needs the project root for its generated mixin" }
            val registry = requireNotNull(mixins) { "PrimedTnt default damage transport needs the generated-mixin registry" }
            require(!ClientContracts.isLibrary(root)) {
                "Library PrimedTnt subtypes need an exported single-owner runtime damage contract"
            }
            val namespace = Neo2612Datagen().modId(root).replace(Regex("[^A-Za-z0-9_]"), "_")
            registry.register(root, Neo2612GeneratedMixins.Mixin(
                name = "LegacyEntityDefaultPrimedTntMixin",
                source = primedTntMixin(namespace, primedGuards.distinct().sorted()),
                target = PRIMED_TNT,
                targetSource = PRIMED_TNT_SOURCE,
                targetSourceSha256 = PRIMED_TNT_SHA256,
                family = "1.21.1 inherited Entity damage default for final PrimedTnt"
            ))
            primedTntBridge = true
        }
    }

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()

    fun notes(): List<ReportNote> = if (!primedTntBridge) emptyList() else listOf(
        ReportNote(
            "Inherited entity damage defaults",
            "Eligible project PrimedTnt subtypes keep the 1.21.1 Entity invulnerability check and markHurt server side through " +
                "a generated 26.1.2 PrimedTnt mixin, while their source class carries the matching client hook. The mixin is " +
                "guarded by the exact source subtype names and PrimedTnt source sha256 $PRIMED_TNT_SHA256."
        )
    )

    private fun explicitLegacyHurtDescendants(owner: ResolvedReferenceTypeDeclaration): List<String> {
        val matches = mutableListOf<String>()
        for (unit in units) {
            if (Neo2612EntityRendering.isMixinUnit(unit)) continue
            for (declaration in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (declaration.isInterface) continue
                val resolved = runCatching { declaration.resolve() }.getOrElse {
                    throw IllegalArgumentException("Cannot resolve project damage descendant ${declaration.nameAsString}: ${it.message}", it)
                }
                if (resolved.qualifiedName == owner.qualifiedName || !isA(resolved, owner.qualifiedName)) continue
                val declared = runCatching {
                    resolved.declaredMethods.filter { method ->
                        method.name == "hurt" && method.numberOfParams == 2 &&
                            method.getParam(0).type.erasure().describe() == DAMAGE_SOURCE &&
                            method.getParam(1).type.erasure().describe() == "float"
                    }
                }.getOrElse {
                    throw IllegalArgumentException("Cannot prove declared hurt overrides for ${resolved.qualifiedName}: ${it.message}", it)
                }
                matches += declared.map { it.qualifiedSignature }
            }
        }
        return matches.distinct().sorted()
    }

    private fun method(type: ResolvedReferenceTypeDeclaration, name: String, parameters: List<String>): ResolvedMethodDeclaration? {
        val matches = runCatching {
            type.allMethods.map { it.declaration }.filter { method ->
                method.name == name && method.numberOfParams == parameters.size &&
                    (0 until method.numberOfParams).map { method.getParam(it).type.erasure().describe() } == parameters
            }.distinctBy { it.qualifiedSignature }
        }.getOrElse { throw IllegalArgumentException("Cannot prove inherited $name for ${type.qualifiedName}: ${it.message}", it) }
        require(matches.size <= 1) {
            "Inherited $name${parameters.joinToString(prefix = "(", postfix = ")")} is ambiguous for ${type.qualifiedName}: " +
                matches.joinToString { it.qualifiedSignature }
        }
        return matches.singleOrNull()
    }

    private fun binaryName(declaration: ClassOrInterfaceDeclaration): String {
        require(!declaration.isLocalClassDeclaration && named(declaration)) {
            "A local or anonymous PrimedTnt subtype has no stable generated-mixin guard name: ${declaration.nameAsString}"
        }
        val names = mutableListOf<String>()
        var current: Node? = declaration
        while (current != null) {
            if (current is TypeDeclaration<*>) names.add(0, current.nameAsString)
            current = current.parentNode.orElse(null)
        }
        val pkg = declaration.findCompilationUnit().orElseThrow().packageDeclaration.map { it.nameAsString }.orElse("")
        return (if (pkg.isEmpty()) "" else "$pkg.") + names.joinToString("\$")
    }

    private fun named(declaration: ClassOrInterfaceDeclaration): Boolean {
        var current: Node? = declaration.parentNode.orElse(null)
        while (current != null) {
            if (current is com.github.javaparser.ast.expr.ObjectCreationExpr && current.anonymousClassBody.isPresent) return false
            current = current.parentNode.orElse(null)
        }
        return true
    }

    private fun primedTntMixin(namespace: String, guards: List<String>): String {
        val guard = guards.joinToString(" ||\n            ") { "name.equals(\"$it\")" }
        return """
            // SPDX-License-Identifier: Apache-2.0
            package @PACKAGE@;

            import net.minecraft.server.level.ServerLevel;
            import net.minecraft.world.damagesource.DamageSource;
            import net.minecraft.world.entity.Entity;
            import net.minecraft.world.entity.EntityType;
            import net.minecraft.world.entity.item.PrimedTnt;
            import net.minecraft.world.level.Level;
            import org.spongepowered.asm.mixin.Mixin;
            import org.spongepowered.asm.mixin.Unique;
            import org.spongepowered.asm.mixin.injection.At;
            import org.spongepowered.asm.mixin.injection.Inject;
            import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

            /** Restores the inherited 1.21.1 Entity damage default only for source-proven project PrimedTnt subtypes. */
            @Mixin(PrimedTnt.class)
            abstract class LegacyEntityDefaultPrimedTntMixin extends Entity {
                protected LegacyEntityDefaultPrimedTntMixin(EntityType<?> type, Level level) {
                    super(type, level);
                }

                @Unique
                private static boolean modporter${'$'}$namespace${'$'}legacyEntityDefault(Entity entity) {
                    Class<?> type = entity.getClass();
                    while (type != null && type != PrimedTnt.class) {
                        String name = type.getName();
                        if ($guard) return true;
                        type = type.getSuperclass();
                    }
                    return false;
                }

                @Inject(
                    method = "hurtServer(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z",
                    at = @At("HEAD"),
                    cancellable = true
                )
                private void modporter${'$'}$namespace${'$'}legacyEntityDefaultHurt(
                    ServerLevel level, DamageSource source, float damage, CallbackInfoReturnable<Boolean> cir
                ) {
                    if (!modporter${'$'}$namespace${'$'}legacyEntityDefault(this)) return;
                    if (this.isInvulnerableToBase(source)) {
                        cir.setReturnValue(false);
                        return;
                    }
                    this.markHurt();
                    cir.setReturnValue(false);
                }
            }
        """.trimIndent() + "\n"
    }

    private fun isA(type: ResolvedReferenceTypeDeclaration, qualified: String): Boolean =
        type.qualifiedName == qualified || runCatching { type.allAncestors.any { it.qualifiedName == qualified } }.getOrDefault(false)

    companion object {
        private const val ENTITY = "net.minecraft.world.entity.Entity"
        private const val DAMAGE_SOURCE = "net.minecraft.world.damagesource.DamageSource"
        private const val PRIMED_TNT = "net.minecraft.world.entity.item.PrimedTnt"
        private const val PRIMED_TNT_SOURCE = "net/minecraft/world/entity/item/PrimedTnt.java"
        private const val PRIMED_TNT_SHA256 = "60d1d1bf3bb5e4628c814567be0bf40e4a3d088ac81b2157f79e215ef5a976eb"
        private val HOOK_NAMES = setOf("hurtServer", "hurtClient")

        /** Complete 26.1.2.126 source scan of declarations containing `final boolean hurtServer(...)`. */
        private val TARGET_FINAL_HURT_SERVER = setOf(
            "net.minecraft.world.entity.AreaEffectCloud",
            "net.minecraft.world.entity.Display",
            "net.minecraft.world.entity.Interaction",
            "net.minecraft.world.entity.Marker",
            "net.minecraft.world.entity.OminousItemSpawner",
            "net.minecraft.world.entity.ExperienceOrb",
            "net.minecraft.world.entity.LightningBolt",
            "net.minecraft.world.entity.boss.enderdragon.EndCrystal",
            "net.minecraft.world.entity.boss.enderdragon.EnderDragonPart",
            "net.minecraft.world.entity.item.FallingBlockEntity",
            "net.minecraft.world.entity.item.ItemEntity",
            PRIMED_TNT
        )

        private const val BODY = "{ if (this.isInvulnerableToBase(source)) { return false; } this.markHurt(); return false; }"
        private const val SERVER = "@Override public boolean hurtServer(net.minecraft.server.level.ServerLevel level, " +
            "net.minecraft.world.damagesource.DamageSource source, float damage) $BODY"
        private const val CLIENT = "@Override public boolean hurtClient(net.minecraft.world.damagesource.DamageSource source) $BODY"
    }
}
