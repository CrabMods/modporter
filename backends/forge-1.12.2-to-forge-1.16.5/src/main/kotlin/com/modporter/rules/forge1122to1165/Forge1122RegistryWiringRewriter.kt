package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BinaryExpr
import com.github.javaparser.ast.expr.ClassExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.Files
import java.nio.file.Path

internal data class TileEntityRegSpec(
    val tileFqn: String,
    val rlExpr: String,
    val blockFqns: Set<String>,
)

internal data class EntityRegSpec(
    val entityFqn: String,
    val rlExpr: String,
    val classification: String,
    val width: String,
    val height: String,
    val trackingRange: String,
    val updateFrequency: String,
    val sendsVelocity: String,
    val eggPrimary: String?,
    val eggSecondary: String?,
    val hasAttributes: Boolean,
    val typeFieldName: String = "TYPE",
)

internal data class ConcreteEntitySpec(
    val entityFqn: String,
    val classification: String,
    val width: String,
    val height: String,
    val hasAttributes: Boolean,
    val hasOwnCreateAttributes: Boolean,
    val typeFieldName: String = "TYPE",
    val defaultAttributeBaseExpr: String = "net.minecraft.entity.MobEntity.func_233666_p_()",
)

internal data class CustomAttributeRegSpec(
    val ownerFqn: String,
    val fieldName: String,
    val regPath: String,
)

/**
 * Cross-project 1.12.2 registration wiring -> 1.16.5 RegistryEvent + EntityAttributeCreationEvent
 * + ForgeSpawnEggItem + queued preInit/entity/renderer/biome-spawn helpers + obsolete ModelLoader cleanup.
 */
internal object Forge1122RegistryWiringRewriter {

    data class Collected(
        val tileEntities: MutableList<TileEntityRegSpec> = mutableListOf(),
        val entities: MutableList<EntityRegSpec> = mutableListOf(),
        val allConcreteEntities: MutableMap<String, ConcreteEntitySpec> = linkedMapOf(),
        val customAttributes: MutableList<CustomAttributeRegSpec> = mutableListOf(),
        val extraEggPaths: MutableSet<String> = linkedSetOf(),
        val blockToTile: MutableMap<String, MutableSet<String>> = mutableMapOf(),
        val entitySizes: MutableMap<String, Pair<String, String>> = mutableMapOf(),
        val entitySuperByFqn: MutableMap<String, String> = mutableMapOf(),
        val livingEntities: MutableSet<String> = mutableSetOf(),
        var usesQueuedRegistries: Boolean = false,
        var usesQueuedEntities: Boolean = false,
        var usesQueuedRenderers: Boolean = false,
        var usesBiomeSpawnQueue: Boolean = false,
        var usesQueuedTileEntities: Boolean = false,
        var usesQueuingRegistry: Boolean = false,
        var usesEntityLookup: Boolean = false,
        var usesCapabilityRegistration: Boolean = false,
        var usesDeferredCommonSetup: Boolean = false,
        var usesExternalCreativeTab: Boolean = false,
        var usesExternalMaxStackSize: Boolean = false,
        var usesExternalMaxDamage: Boolean = false,
        val allConcreteTiles: MutableSet<String> = linkedSetOf(),
        val directEntityFqns: MutableSet<String> = linkedSetOf(),
        val partEntityFqns: MutableSet<String> = linkedSetOf(),
        val staticSpawnClassifications: MutableMap<String, String> = mutableMapOf(),
        var legacyPreInitMethod: String? = null,
        var modInstanceField: String? = null,
    ) {
        fun needsRegistrar(): Boolean =
            tileEntities.isNotEmpty() ||
                entities.isNotEmpty() ||
                usesQueuedRegistries ||
                usesQueuedEntities ||
                usesQueuedRenderers ||
                usesBiomeSpawnQueue ||
                usesQueuedTileEntities ||
                usesQueuingRegistry ||
                usesEntityLookup ||
                usesCapabilityRegistration ||
                usesDeferredCommonSetup ||
                usesExternalCreativeTab ||
                usesExternalMaxStackSize ||
                usesExternalMaxDamage ||
                allConcreteTiles.isNotEmpty() ||
                customAttributes.isNotEmpty()
    }

    private fun isCapabilityManagerRegisterCall(call: MethodCallExpr): Boolean {
        if (call.nameAsString != "register" || call.arguments.size != 3) return false
        val scope = call.scope.orElse(null)?.toString()?.trim() ?: return false
        return scope == "CapabilityManager.INSTANCE" ||
            scope == "net.minecraftforge.common.capabilities.CapabilityManager.INSTANCE"
    }

    private val livingEntitySupers = setOf(
        "net.minecraft.entity.EntityLivingBase",
        "net.minecraft.entity.LivingEntity",
        "net.minecraft.entity.EntityLiving",
        "net.minecraft.entity.MobEntity",
        "net.minecraft.entity.EntityCreature",
        "net.minecraft.entity.CreatureEntity",
        "net.minecraft.entity.EntityAgeable",
        "net.minecraft.entity.AgeableEntity",
        "net.minecraft.entity.passive.EntityAnimal",
        "net.minecraft.entity.passive.AnimalEntity",
        "net.minecraft.entity.passive.EntityTameable",
        "net.minecraft.entity.passive.TameableEntity",
        "net.minecraft.entity.monster.EntityMob",
        "net.minecraft.entity.monster.MonsterEntity",
        "net.minecraft.entity.EntityFlying",
        "net.minecraft.entity.FlyingEntity",
        "net.minecraft.entity.passive.EntityAmbientCreature",
        "net.minecraft.entity.passive.AmbientEntity",
        "net.minecraft.entity.passive.EntityWaterMob",
        "net.minecraft.entity.passive.WaterMobEntity",
    )

    private val vanillaEntityTypes = listOf(
        "net.minecraft.entity.passive.CowEntity" to "net.minecraft.entity.EntityType.COW",
        "net.minecraft.entity.passive.ChickenEntity" to "net.minecraft.entity.EntityType.CHICKEN",
        "net.minecraft.entity.passive.PigEntity" to "net.minecraft.entity.EntityType.PIG",
        "net.minecraft.entity.passive.SheepEntity" to "net.minecraft.entity.EntityType.SHEEP",
        "net.minecraft.entity.passive.WolfEntity" to "net.minecraft.entity.EntityType.WOLF",
        "net.minecraft.entity.passive.CatEntity" to "net.minecraft.entity.EntityType.CAT",
        "net.minecraft.entity.passive.RabbitEntity" to "net.minecraft.entity.EntityType.RABBIT",
        "net.minecraft.entity.passive.BatEntity" to "net.minecraft.entity.EntityType.BAT",
        "net.minecraft.entity.passive.SquidEntity" to "net.minecraft.entity.EntityType.SQUID",
        "net.minecraft.entity.passive.horse.HorseEntity" to "net.minecraft.entity.EntityType.HORSE",
        "net.minecraft.entity.merchant.villager.VillagerEntity" to "net.minecraft.entity.EntityType.VILLAGER",
        "net.minecraft.entity.monster.ZombieEntity" to "net.minecraft.entity.EntityType.ZOMBIE",
        "net.minecraft.entity.monster.ZombifiedPiglinEntity" to "net.minecraft.entity.EntityType.ZOMBIFIED_PIGLIN",
        "net.minecraft.entity.monster.SkeletonEntity" to "net.minecraft.entity.EntityType.SKELETON",
        "net.minecraft.entity.monster.CreeperEntity" to "net.minecraft.entity.EntityType.CREEPER",
        "net.minecraft.entity.monster.SpiderEntity" to "net.minecraft.entity.EntityType.SPIDER",
        "net.minecraft.entity.monster.EndermanEntity" to "net.minecraft.entity.EntityType.ENDERMAN",
        "net.minecraft.entity.monster.SlimeEntity" to "net.minecraft.entity.EntityType.SLIME",
    )

    private fun enclosingNestedFqn(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration): String {
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val parts = mutableListOf(cls.nameAsString)
        var cur: com.github.javaparser.ast.Node? = cls.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) parts.add(0, cur.nameAsString)
            cur = cur.parentNode.orElse(null)
        }
        val joined = parts.joinToString(".")
        return if (pkg.isEmpty()) joined else "$pkg.$joined"
    }

    private fun isPublicAccessibleType(cls: ClassOrInterfaceDeclaration): Boolean {
        if (!cls.isPublic) return false
        if (cls.isNestedType && !cls.isStatic) return false
        var cur: com.github.javaparser.ast.Node? = cls.parentNode.orElse(null)
        while (cur != null) {
            if (cur is ClassOrInterfaceDeclaration) {
                if (!cur.isPublic) return false
                if (cur.isNestedType && !cur.isStatic) return false
            }
            cur = cur.parentNode.orElse(null)
        }
        return true
    }

    private val numericSizeRegex = Regex("""^[+-]?(?:\d+\.?\d*|\.\d+)(?:[fFdD])?$""")

    private fun normalizeNumericSizeLiteral(expr: Expression): String? {
        var cur = expr
        while (cur is com.github.javaparser.ast.expr.EnclosedExpr) cur = cur.inner
        val raw = cur.toString().trim()
        if (!numericSizeRegex.matches(raw)) return null
        return when {
            raw.endsWith("f", ignoreCase = true) -> raw.dropLast(1) + "F"
            raw.endsWith("d", ignoreCase = true) -> raw.dropLast(1) + "F"
            '.' in raw -> "${raw}F"
            else -> "${raw}.0F"
        }
    }

    fun scanProject(
        units: List<Pair<Path, CompilationUnit>>,
        metadata: Forge1122ModMetadata,
        sdkContext: Forge1122SdkContext?,
    ): Collected {
        val state = Collected()
        val registrarFqn = "${Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)}.ModporterModBusRegistrations"
        val clsSuperList = LinkedHashMap<String, List<String>>()
        val clsNodeByFqn = LinkedHashMap<String, ClassOrInterfaceDeclaration>()
        val isAccessibleCls = LinkedHashMap<String, Boolean>()
        val entityFqns = LinkedHashSet<String>()
        val playerEntityFqns = LinkedHashSet<String>()
        val hasCreateAttributesFqns = LinkedHashSet<String>()
        val baseAttrFqns = setOf(
            "net.minecraft.entity.ai.attributes.RangedAttribute",
            "net.minecraft.entity.ai.attributes.BaseAttribute",
            "net.minecraft.entity.ai.attributes.Attribute",
            "net.minecraft.entity.ai.attributes.IAttribute",
        )
        val projectAttributeSubclasses = LinkedHashSet<String>()
        var attrSubChanged = true
        while (attrSubChanged) {
            attrSubChanged = false
            for ((_, cu) in units) {
                for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                    if (cls.isInterface) continue
                    val fqn = enclosingNestedFqn(cu, cls)
                    if (fqn in projectAttributeSubclasses) continue
                    val sups = (cls.extendedTypes + cls.implementedTypes).map {
                        Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it)
                    }
                    if (sups.any { it in baseAttrFqns || it in projectAttributeSubclasses }) {
                        projectAttributeSubclasses += fqn
                        attrSubChanged = true
                    }
                }
            }
        }
        val seenAttrPaths = LinkedHashSet<String>()

        for ((_, cu) in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.isInterface) continue
                if (cls.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).isPresent) continue
                if (cls.isNestedType && !cls.isStatic) continue
                val clsFqn = enclosingNestedFqn(cu, cls)
                val superNames = cls.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
                superNames.firstOrNull()?.let { state.entitySuperByFqn[clsFqn] = it }
                clsSuperList[clsFqn] = superNames
                clsNodeByFqn[clsFqn] = cls
                isAccessibleCls[clsFqn] = isPublicAccessibleType(cls)

                val isClientClass = pkg.endsWith(".client") || ".client." in ".$pkg." ||
                    cls.annotations.any { it.nameAsString.substringAfterLast('.') in setOf("SideOnly", "OnlyIn") && "CLIENT" in it.toString() }
                if (!isClientClass && isAccessibleCls[clsFqn] == true) {
                    for (field in cls.fields) {
                        if (!field.isStatic) continue
                        val fieldTypeFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, field.elementType)
                        if (fieldTypeFqn !in baseAttrFqns && fieldTypeFqn !in projectAttributeSubclasses) continue
                        for (v in field.variables) {
                            val init = v.initializer.orElse(null) ?: continue
                            if (init.isNullLiteralExpr) continue
                            val initStr = init.toString()
                            if ("SharedMonsterAttributes." in initStr || "Attributes." in initStr) continue
                            if (init.findAll(ObjectCreationExpr::class.java).isEmpty()) continue
                            val rawBase = "${cls.nameAsString}_${v.nameAsString}".lowercase()
                                .replace(Regex("[^a-z0-9_]+"), "_")
                                .trim('_')
                                .ifEmpty { "custom_attr" }
                            var regPath = rawBase
                            var suffix = 2
                            while (!seenAttrPaths.add(regPath)) {
                                regPath = "${rawBase}_$suffix"
                                suffix++
                            }
                            state.customAttributes += CustomAttributeRegSpec(clsFqn, v.nameAsString, regPath)
                        }
                    }
                }

                if (clsFqn == metadata.mainModClassFqn) {
                    val preInitCandidate = cls.methods.firstOrNull { m ->
                        val hasDistRestriction = m.annotations.any {
                            val n = it.nameAsString
                            n == "SideOnly" || n.endsWith(".SideOnly") || n == "OnlyIn" || n.endsWith(".OnlyIn")
                        }
                        !hasDistRestriction && (
                            m.nameAsString.equals("preInit", ignoreCase = true) ||
                                m.parameters.any { it.typeAsString.endsWith("FMLCommonSetupEvent") || it.typeAsString.endsWith("FMLPreInitializationEvent") }
                            )
                    }
                    state.legacyPreInitMethod = preInitCandidate?.nameAsString
                    val instCandidates = cls.fields.filter { f ->
                        f.isStatic && !f.isPrivate &&
                            f.elementType.asString().substringAfterLast('.') == cls.nameAsString
                    }.flatMap { it.variables.map { v -> v.nameAsString } }
                    state.modInstanceField = instCandidates.firstOrNull { it.equals("instance", ignoreCase = true) }
                        ?: instCandidates.firstOrNull()
                }

                // Record TileEntities constructed by this Block subclass
                if (superNames.any { it.contains("Block") || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.block.Block") == true }) {
                    for (createTe in cls.methods.filter { it.nameAsString in setOf("createTileEntity", "createNewTileEntity") }) {
                        for (creation in createTe.findAll(ObjectCreationExpr::class.java)) {
                            val createdFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, creation.type)
                            state.blockToTile.getOrPut(createdFqn) { linkedSetOf() }.add(clsFqn)
                        }
                    }
                }

                // Seed direct/known PartEntity, Player, Entity, Living, and attribute-declaring classes
                val isDirectPart = superNames.any {
                    it in setOf(
                        "net.minecraft.entity.MultiPartEntityPart",
                        "net.minecraftforge.entity.PartEntity",
                    ) || it in state.partEntityFqns ||
                        sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.entity.MultiPartEntityPart") == true ||
                        sdkContext?.sourceIndex?.isSubtype(it, "net.minecraftforge.entity.PartEntity") == true
                }
                if (isDirectPart) state.partEntityFqns += clsFqn
                if (Forge1122EntityAndRenderRewriter.isPlayerSubclass(superNames, sdkContext)) {
                    playerEntityFqns += clsFqn
                }
                if (!isDirectPart && Forge1122EntityAndRenderRewriter.isEntitySubclass(superNames, sdkContext) &&
                    !Forge1122EntityAndRenderRewriter.isPlayerSubclass(superNames, sdkContext)
                ) {
                    entityFqns += clsFqn
                }
                if (superNames.any {
                        it in livingEntitySupers ||
                            (Forge1122TypeAndMemberMap.fqnRenames[it] ?: it) in Forge1122EntityAndRenderRewriter.fallbackVanillaAttributeFactories ||
                            it in state.livingEntities ||
                            sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.entity.EntityLivingBase") == true ||
                            sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.entity.LivingEntity") == true
                    }
                ) {
                    state.livingEntities += clsFqn
                }
                if (cls.methods.any { it.nameAsString == "applyEntityAttributes" || it.nameAsString == "createAttributes" }) {
                    hasCreateAttributesFqns += clsFqn
                }
                for (ctor in cls.constructors) {
                    for (call in ctor.findAll(MethodCallExpr::class.java)) {
                        if (call.nameAsString == "setSize" && call.arguments.size == 2) {
                            val w = normalizeNumericSizeLiteral(call.getArgument(0))
                            val h = normalizeNumericSizeLiteral(call.getArgument(1))
                            if (w != null && h != null) {
                                state.entitySizes[clsFqn] = w to h
                            }
                        }
                    }
                }
            }
        }

        // Fixed-point inheritance propagation across multi-tier project entity hierarchies
        var hierarchyChanged = true
        while (hierarchyChanged) {
            hierarchyChanged = false
            for ((clsFqn, sups) in clsSuperList) {
                if (clsFqn !in state.partEntityFqns && sups.any { it in state.partEntityFqns }) {
                    state.partEntityFqns += clsFqn
                    hierarchyChanged = true
                }
                if (clsFqn !in playerEntityFqns && sups.any { it in playerEntityFqns }) {
                    playerEntityFqns += clsFqn
                    hierarchyChanged = true
                }
                if (clsFqn !in entityFqns && clsFqn !in state.partEntityFqns && clsFqn !in playerEntityFqns &&
                    sups.any { it in entityFqns }
                ) {
                    entityFqns += clsFqn
                    hierarchyChanged = true
                }
                if (clsFqn !in state.livingEntities && sups.any { it in state.livingEntities }) {
                    state.livingEntities += clsFqn
                    hierarchyChanged = true
                }
                if (clsFqn !in hasCreateAttributesFqns && sups.any { it in hasCreateAttributesFqns }) {
                    hasCreateAttributesFqns += clsFqn
                    hierarchyChanged = true
                }
            }
        }
        entityFqns.removeAll(state.partEntityFqns)
        entityFqns.removeAll(playerEntityFqns)

        for ((clsFqn, cls) in clsNodeByFqn) {
            if (cls.isAbstract || clsFqn !in entityFqns || clsFqn in state.partEntityFqns || clsFqn in playerEntityFqns) continue
            if (isAccessibleCls[clsFqn] != true) continue
            val superFqn = clsSuperList[clsFqn]?.firstOrNull()
            val isLiving = clsFqn in state.livingEntities
            val typeFieldName = Forge1122EntityAndRenderRewriter.entityTypeFieldName(cls)
            val size = state.entitySizes[clsFqn] ?: ("0.6F" to "1.8F")
            var walkSup: String? = superFqn
            val visitedSup = HashSet<String>()
            var extSuper: String? = null
            while (walkSup != null && visitedSup.add(walkSup)) {
                val nextSup = clsSuperList[walkSup]?.firstOrNull()
                if (nextSup != null) {
                    walkSup = nextSup
                } else if (walkSup in clsNodeByFqn) {
                    walkSup = null
                } else {
                    extSuper = walkSup
                    break
                }
            }
            val defaultBaseExpr = Forge1122EntityAndRenderRewriter.resolveVanillaAttributeFactoryExpr(extSuper, sdkContext)
            state.allConcreteEntities[clsFqn] = ConcreteEntitySpec(
                entityFqn = clsFqn,
                classification = inferClassification(superFqn, isLiving),
                width = size.first,
                height = size.second,
                hasAttributes = isLiving,
                hasOwnCreateAttributes = clsFqn in hasCreateAttributesFqns,
                typeFieldName = typeFieldName,
                defaultAttributeBaseExpr = defaultBaseExpr,
            )
        }

        // Second scan: detect direct vs helper-wrapped registrations, spawn eggs, biome spawns
        val eggHelperMethods = hashSetOf<String>()
        for ((_, cu) in units) {
            for (method in cu.findAll(MethodDeclaration::class.java)) {
                val callsEgg = method.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString == "registerEgg" ||
                        (it.nameAsString == "registerModEntity" && it.arguments.size == 10)
                }
                if (callsEgg) {
                    eggHelperMethods += method.nameAsString
                }
            }
        }
        // Transitive helper methods calling an eggHelperMethod alongside a ClassExpr
        for (pass in 1..2) {
            for ((_, cu) in units) {
                for (method in cu.findAll(MethodDeclaration::class.java)) {
                    if (method.findAll(MethodCallExpr::class.java).any { it.nameAsString in eggHelperMethods }) {
                        eggHelperMethods += method.nameAsString
                    }
                }
            }
        }

        // Record transitive TileEntity subclasses for dynamic GameRegistry.registerTileEntity(...)
        val tileSupers = mutableMapOf<String, List<String>>()
        for ((_, cu) in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.isInterface) continue
                val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
                tileSupers[clsFqn] = cls.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
            }
        }
        val tileClasses = hashSetOf("net.minecraft.tileentity.TileEntity")
        var grew = true
        while (grew) {
            grew = false
            for ((clsFqn, sups) in tileSupers) {
                if (clsFqn !in tileClasses && sups.any {
                        it in tileClasses || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.tileentity.TileEntity") == true
                    }
                ) {
                    tileClasses += clsFqn
                    grew = true
                }
            }
        }
        var livingGrew = true
        while (livingGrew) {
            livingGrew = false
            for ((clsFqn, sup) in state.entitySuperByFqn) {
                if (clsFqn !in state.livingEntities && sup in state.livingEntities) {
                    state.livingEntities += clsFqn
                    livingGrew = true
                }
            }
        }
        for ((clsFqn, spec) in state.allConcreteEntities.toMap()) {
            val isLiving = clsFqn in state.livingEntities
            if (spec.hasAttributes != isLiving) {
                state.allConcreteEntities[clsFqn] = spec.copy(hasAttributes = isLiving)
            }
        }
        for ((_, cu) in units) {
            val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.isInterface || cls.isAbstract) continue
                if (cls.isNestedType && !cls.isStatic) continue
                val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
                if (clsFqn in tileClasses && cls.fields.none { f -> f.variables.any { it.nameAsString == "TYPE" && "TileEntityType" !in f.elementType.asString() } }) {
                    state.allConcreteTiles += clsFqn
                }
            }
        }

        for ((_, cu) in units) {
            if (cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any {
                    it.identifier in setOf("setUnlocalizedName", "setTranslationKey")
                } ||
                cu.imports.any { it.nameAsString.endsWith(".EntityEntryBuilder") } ||
                cu.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "entityRenderMap" }
            ) {
                state.usesQueuedRegistries = true
            }
            for (call in cu.findAll(MethodCallExpr::class.java)) {
                val name = call.nameAsString
                val scopeName = call.scope.orElse(null)?.toString()?.substringAfterLast('.')
                when {
                    name == "registerTileEntity" && call.arguments.size == 2 -> {
                        val classArg = call.getArgument(0)
                        if (classArg is ClassExpr) {
                            val tileFqn = resolveClassExprFqn(cu, classArg)
                            val rlExpr = normalizeResourceLocationExpr(cu, call.getArgument(1), metadata.modId, registrarFqn)
                            state.tileEntities += TileEntityRegSpec(
                                tileFqn = tileFqn,
                                rlExpr = rlExpr,
                                blockFqns = state.blockToTile[tileFqn].orEmpty(),
                            )
                        } else {
                            state.usesQueuedTileEntities = true
                        }
                    }
                    name == "findRegistry" && call.arguments.size == 1 && (scopeName == "GameRegistry" || scopeName == null) -> {
                        state.usesQueuingRegistry = true
                        state.usesQueuedRegistries = true
                    }
                    name == "setCreativeTab" && call.arguments.size == 1 &&
                        !Forge1122BlockAndItemRewriter.isFunctionalOrSupplierCreativeTabArg(call.getArgument(0)) &&
                        call.scope.map {
                            it !is com.github.javaparser.ast.expr.ThisExpr
                        }.orElse(false) -> {
                        state.usesQueuedRegistries = true
                    }
                    name == "registerModEntity" && call.arguments.size in setOf(8, 10) -> {
                        val second = call.getArgument(1)
                        val staticPortable = second is ClassExpr &&
                            isStaticPortableExpr(cu, call.getArgument(0)) &&
                            isStaticPortableExpr(cu, call.getArgument(5)) &&
                            isStaticPortableExpr(cu, call.getArgument(6)) &&
                            isStaticPortableExpr(cu, call.getArgument(7)) &&
                            (call.arguments.size == 8 || (isStaticPortableExpr(cu, call.getArgument(8)) && isStaticPortableExpr(cu, call.getArgument(9))))
                        if (staticPortable) {
                            val entityFqn = resolveClassExprFqn(cu, second as ClassExpr)
                            if (entityFqn in state.partEntityFqns) continue
                            val rlExpr = normalizeResourceLocationExpr(cu, call.getArgument(0), metadata.modId, registrarFqn)
                            val size = state.entitySizes[entityFqn] ?: ("0.6F" to "1.8F")
                            val classification = inferClassification(state.entitySuperByFqn[entityFqn], entityFqn in state.livingEntities)
                            val egg1 = if (call.arguments.size == 10) call.getArgument(8).toString() else null
                            val egg2 = if (call.arguments.size == 10) call.getArgument(9).toString() else null
                            state.directEntityFqns += entityFqn
                            state.entities += EntityRegSpec(
                                entityFqn = entityFqn,
                                rlExpr = rlExpr,
                                classification = classification,
                                width = size.first,
                                height = size.second,
                                trackingRange = call.getArgument(5).toString(),
                                updateFrequency = call.getArgument(6).toString(),
                                sendsVelocity = call.getArgument(7).toString(),
                                eggPrimary = egg1,
                                eggSecondary = egg2,
                                hasAttributes = entityFqn in state.livingEntities,
                                typeFieldName = state.allConcreteEntities[entityFqn]?.typeFieldName ?: "TYPE",
                            )
                        } else {
                            state.usesQueuedEntities = true
                        }
                    }
                    name == "registerEgg" -> {
                        state.usesQueuedEntities = true
                    }
                    name == "addSpawn" && call.arguments.size >= 5 -> {
                        val firstArg = call.getArgument(0)
                        if (firstArg is ClassExpr) {
                            val entityFqn = resolveClassExprFqn(cu, firstArg)
                            val enumName = call.getArgument(4).toString().substringAfterLast('.')
                            if (enumName in setOf("MONSTER", "CREATURE", "AMBIENT", "WATER_CREATURE", "WATER_AMBIENT", "MISC")) {
                                state.staticSpawnClassifications[entityFqn] = enumName
                            }
                        }
                    }
                    name in eggHelperMethods && call.arguments.any { it is ClassExpr } -> {
                        call.arguments.firstOrNull { it.isStringLiteralExpr }?.let { lit ->
                            val raw = lit.asStringLiteralExpr().value.substringAfter(':').lowercase()
                            if (raw.isNotBlank()) state.extraEggPaths += raw
                        }
                    }
                    isCapabilityManagerRegisterCall(call) -> {
                        state.usesCapabilityRegistration = true
                    }
                    name == "runWhenRegistriesReady" && scopeName == "ModporterModBusRegistrations" -> {
                        state.usesDeferredCommonSetup = true
                    }
                    (name == "register" || name == "registerAll") && scopeName in setOf("BLOCKS", "ITEMS", "SOUND_EVENTS") -> {
                        val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val insideRegistryEvent = enclosing?.parameters?.any { "RegistryEvent" in it.typeAsString } == true
                        if (!insideRegistryEvent) {
                            state.usesQueuedRegistries = true
                        }
                    }
                    name == "registerEntityRenderingHandler" && call.arguments.size == 2 -> {
                        state.usesQueuedRenderers = true
                    }
                    name == "getSpawnableList" && call.arguments.size == 1 -> {
                        state.usesBiomeSpawnQueue = true
                    }
                    name == "getKey" && call.arguments.size == 1 && scopeName == "EntityList" -> {
                        state.usesEntityLookup = true
                    }
                    name in setOf("setCreativeTab", "setHardness", "setResistance") && call.scope.map { it !is com.github.javaparser.ast.expr.ThisExpr }.orElse(false) -> {
                        state.usesExternalCreativeTab = true
                    }
                    name == "setMaxStackSize" && call.scope.map { it !is com.github.javaparser.ast.expr.ThisExpr }.orElse(false) -> {
                        state.usesExternalMaxStackSize = true
                    }
                    name == "setMaxDamage" && call.arguments.size == 1 && (
                        call.scope.map { it !is com.github.javaparser.ast.expr.ThisExpr }.orElse(false) ||
                            call.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).isPresent ||
                            call.parentNode.orElse(null) !is ExpressionStmt ||
                            (call.parentNode.orElse(null) as? ExpressionStmt)?.parentNode?.orElse(null) !is com.github.javaparser.ast.stmt.BlockStmt ||
                            ((call.parentNode.orElse(null) as? ExpressionStmt)?.parentNode?.orElse(null) as? com.github.javaparser.ast.stmt.BlockStmt)?.parentNode?.orElse(null) !is com.github.javaparser.ast.body.ConstructorDeclaration
                        ) -> {
                        state.usesExternalMaxDamage = true
                    }
                    name == "create" && scopeName == "EntityEntryBuilder" -> {
                        state.usesQueuedRegistries = true
                    }
                    name in setOf("setUnlocalizedName", "setTranslationKey") && call.arguments.size == 1 &&
                        call.scope.map { it !is com.github.javaparser.ast.expr.ThisExpr }.orElse(false) &&
                        call.parentNode.orElse(null) !is ExpressionStmt -> {
                        state.usesQueuedRegistries = true
                    }
                }
            }
            if (cu.findAll(com.github.javaparser.ast.expr.MethodReferenceExpr::class.java).any { it.identifier == "setCreativeTab" }) {
                state.usesExternalCreativeTab = true
            }
        }

        if (state.usesQueuedEntities) {
            // Queueing entities relies on queued renderer / registry lifecycle cleanly
            state.usesQueuedRenderers = true
        }

        return state
    }

    fun rewriteUnitRegistrations(
        cu: CompilationUnit,
        metadata: Forge1122ModMetadata,
        collected: Collected,
    ): Boolean {
        var changed = false
        val helperPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val registrarFqn = "$helperPkg.ModporterModBusRegistrations"

        if (collected.customAttributes.isNotEmpty()) {
            for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (cls.isInterface) continue
                val clsFqn = enclosingNestedFqn(cu, cls)
                val attrFieldNames = collected.customAttributes.filter { it.ownerFqn == clsFqn }.map { it.fieldName }.toSet()
                if (attrFieldNames.isEmpty()) continue
                for (field in cls.fields) {
                    if (!field.isStatic) continue
                    if (field.variables.none { it.nameAsString in attrFieldNames }) continue
                    if (!field.isPublic) {
                        field.removeModifier(com.github.javaparser.ast.Modifier.Keyword.PRIVATE)
                        field.removeModifier(com.github.javaparser.ast.Modifier.Keyword.PROTECTED)
                        field.modifiers.add(0, com.github.javaparser.ast.Modifier.publicModifier())
                        changed = true
                    }
                }
            }
        }

        // Rewrite RegistryEvent.Register<EntityEntry> / raw RegistryEvent.Register<EntityType> parameter types
        for (method in cu.findAll(MethodDeclaration::class.java)) {
            for (param in method.parameters) {
                val pType = param.type as? com.github.javaparser.ast.type.ClassOrInterfaceType ?: continue
                if (pType.nameAsString == "Register" && pType.typeArguments.isPresent && pType.typeArguments.get().size == 1) {
                    val inner = pType.typeArguments.get()[0]
                    if (inner is com.github.javaparser.ast.type.ClassOrInterfaceType &&
                        inner.nameAsString in setOf("EntityEntry", "EntityType") &&
                        inner.typeArguments.isEmpty
                    ) {
                        pType.setTypeArguments(StaticJavaParser.parseType("net.minecraft.entity.EntityType<?>"))
                        changed = true
                    }
                }
            }
        }

        // Rewrite EntityRegistry.instance().lookupModSpawn(...) helper methods to zero-reflection lookup
        for (method in cu.findAll(MethodDeclaration::class.java).toList()) {
            val hasLookupModSpawn = method.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "lookupModSpawn"
            }
            if (hasLookupModSpawn && method.parameters.size >= 2) {
                val idParam = method.parameters.firstOrNull { it.typeAsString == "int" }?.nameAsString
                val worldParam = method.parameters.firstOrNull { it.typeAsString.substringAfterLast('.') == "World" }?.nameAsString
                if (idParam != null && worldParam != null) {
                    method.setBody(StaticJavaParser.parseBlock("{ return $registrarFqn.createEntityByModId($idParam, $worldParam); }"))
                    changed = true
                }
            }
        }

        // Remove duplicate modEventBus.addListener(this::<preInit> or lambda -> <preInit>) when ensureLegacyPreInit runs preInit at RegistryEvent<Block> HIGHEST
        if (collected.needsRegistrar() && (collected.usesQueuedRegistries || collected.usesQueuedEntities) && collected.legacyPreInitMethod != null) {
            val preName = collected.legacyPreInitMethod
            for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
                val call = stmt.expression as? MethodCallExpr ?: continue
                if (call.nameAsString != "addListener" || call.arguments.size != 1) continue
                val arg0 = call.getArgument(0)
                val targetsPreInit = (arg0 is com.github.javaparser.ast.expr.MethodReferenceExpr && arg0.identifier == preName) ||
                    (arg0 is com.github.javaparser.ast.expr.LambdaExpr &&
                        arg0.body.findAll(MethodCallExpr::class.java).any { it.nameAsString == preName })
                if (targetsPreInit) {
                    stmt.remove()
                    changed = true
                }
            }
        }

        for (call in cu.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            when (call.nameAsString) {
                "registerTileEntity" -> if (call.arguments.size == 2) {
                    if (call.getArgument(0) is ClassExpr && !collected.usesQueuedTileEntities) {
                        call.findAncestor(ExpressionStmt::class.java).ifPresent {
                            it.remove()
                            changed = true
                        }
                    } else {
                        val clsExpr = call.getArgument(0)
                        val nameExpr = normalizeResourceLocationExpr(cu, call.getArgument(1), metadata.modId, registrarFqn)
                        call.replace(StaticJavaParser.parseExpression("$registrarFqn.queueTileEntity($clsExpr, $nameExpr)"))
                        changed = true
                    }
                }
                "findRegistry" -> if (call.arguments.size == 1) {
                    val scopeStr = call.scope.orElse(null)?.toString()?.substringAfterLast('.')
                    if (scopeStr == "GameRegistry" || scopeStr == "ForgeRegistries") {
                        call.replace(StaticJavaParser.parseExpression("$registrarFqn.findQueuingRegistry(${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "registerModEntity" -> if (call.arguments.size in setOf(8, 10)) {
                    val second = call.getArgument(1)
                    val targetFqn = (second as? ClassExpr)?.let { resolveClassExprFqn(cu, it) }
                    if (targetFqn != null && targetFqn in collected.partEntityFqns) {
                        call.findAncestor(ExpressionStmt::class.java).ifPresent {
                            it.remove()
                            changed = true
                        }
                        continue
                    }
                    val staticDirect = second is ClassExpr &&
                        targetFqn in collected.directEntityFqns &&
                        isStaticPortableExpr(cu, call.getArgument(0)) &&
                        isStaticPortableExpr(cu, call.getArgument(5)) &&
                        isStaticPortableExpr(cu, call.getArgument(6)) &&
                        isStaticPortableExpr(cu, call.getArgument(7)) &&
                        (call.arguments.size == 8 || (isStaticPortableExpr(cu, call.getArgument(8)) && isStaticPortableExpr(cu, call.getArgument(9))))
                    if (staticDirect) {
                        call.findAncestor(ExpressionStmt::class.java).ifPresent {
                            it.remove()
                            changed = true
                        }
                    } else {
                        val rlExpr = call.getArgument(0)
                        val clsExpr = call.getArgument(1)
                        val idExpr = call.getArgument(3)
                        val rangeExpr = call.getArgument(5)
                        val freqExpr = call.getArgument(6)
                        val velExpr = call.getArgument(7)
                        val replacement = if (call.arguments.size == 10) {
                            "$registrarFqn.queueEntityWithEgg($rlExpr, $clsExpr, $idExpr, $rangeExpr, $freqExpr, $velExpr, ${call.getArgument(8)}, ${call.getArgument(9)})"
                        } else {
                            "$registrarFqn.queueEntity($rlExpr, $clsExpr, $idExpr, $rangeExpr, $freqExpr, $velExpr)"
                        }
                        call.replace(StaticJavaParser.parseExpression(replacement))
                        changed = true
                    }
                }
                "registerEgg" -> if (call.arguments.size == 3) {
                    val replacement = "$registrarFqn.queueSpawnEgg(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"
                    call.replace(StaticJavaParser.parseExpression(replacement))
                    changed = true
                }
                "register", "registerAll" -> {
                    if (isCapabilityManagerRegisterCall(call)) {
                        val factoryArg = call.getArgument(2)
                        val factoryExpr = if (factoryArg is ClassExpr) "${factoryArg.type}::new" else factoryArg.toString()
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "$registrarFqn.registerCapability(${call.getArgument(0)}, ${call.getArgument(1)}, $factoryExpr)"
                            )
                        )
                        changed = true
                    } else {
                        val scopeStr = call.scope.orElse(null)?.toString()
                        val queueMethod = when {
                            scopeStr?.endsWith("BLOCKS") == true -> if (call.nameAsString == "registerAll") "queueBlocks" else "queueBlock"
                            scopeStr?.endsWith("ITEMS") == true -> if (call.nameAsString == "registerAll") "queueItems" else "queueItem"
                            scopeStr?.endsWith("SOUND_EVENTS") == true -> "queueSound"
                            else -> null
                        }
                        if (queueMethod != null) {
                            val enclosing = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                            val insideRegistryEvent = enclosing?.parameters?.any { "RegistryEvent" in it.typeAsString } == true
                            if (!insideRegistryEvent) {
                                val args = call.arguments.joinToString(", ") { it.toString() }
                                call.replace(StaticJavaParser.parseExpression("$registrarFqn.$queueMethod($args)"))
                                changed = true
                            }
                        }
                    }
                }
                "setCustomStateMapper" -> {
                    val sc = call.scope.map { it.toString() }.orElse("")
                    if (!sc.endsWith("ModporterLegacyModels")) {
                        call.findAncestor(ExpressionStmt::class.java).ifPresent {
                            it.remove()
                            changed = true
                        }
                    }
                }
                "registerEntityRenderingHandler" -> {
                    if (call.arguments.size == 2) {
                        val replacement = "$registrarFqn.queueEntityRenderer(${call.getArgument(0)}, ${call.getArgument(1)})"
                        call.replace(StaticJavaParser.parseExpression(replacement))
                        changed = true
                    }
                }
                "getSpawnableList" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val replacement = "$registrarFqn.getMutableBiomeSpawnList(${call.scope.get()}, ${call.getArgument(0)})"
                    call.replace(StaticJavaParser.parseExpression(replacement))
                    changed = true
                }
                "create" -> if (call.arguments.isEmpty() && call.scope.map { it.toString().substringAfterLast('.') == "EntityEntryBuilder" }.orElse(false)) {
                    call.replace(StaticJavaParser.parseExpression("$registrarFqn.entityEntryBuilder()"))
                    changed = true
                }
                "put" -> if (call.arguments.size == 2 && call.scope.isPresent) {
                    val scopeFa = call.scope.get() as? FieldAccessExpr
                    if (scopeFa != null && scopeFa.nameAsString == "entityRenderMap") {
                        call.replace(StaticJavaParser.parseExpression("$registrarFqn.putEntityRenderer(${scopeFa.scope}, ${call.getArgument(0)}, ${call.getArgument(1)})"))
                        changed = true
                    }
                }
            }
        }

        // Biome SpawnListEntry -> MobSpawnInfo.Spawners
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            val tName = oce.type.nameWithScope
            if ((tName == "SpawnListEntry" || tName.endsWith(".SpawnListEntry")) && oce.arguments.size == 4) {
                val entityCls = oce.getArgument(0)
                val replacement = "$registrarFqn.createSpawner($entityCls, ${oce.getArgument(1)}, ${oce.getArgument(2)}, ${oce.getArgument(3)})"
                oce.replace(StaticJavaParser.parseExpression(replacement))
                changed = true
            }
        }
        for (be in cu.findAll(BinaryExpr::class.java).toList()) {
            if (be.findCompilationUnit().isEmpty) continue
            val leftFa = be.left as? FieldAccessExpr
            if (leftFa != null && leftFa.nameAsString == "entityClass" &&
                be.operator in setOf(BinaryExpr.Operator.EQUALS, BinaryExpr.Operator.NOT_EQUALS)
            ) {
                leftFa.setName("type")
                be.setRight(StaticJavaParser.parseExpression("$registrarFqn.entityTypeFor(${be.right})"))
                changed = true
            }
        }
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val assign = stmt.expression as? AssignExpr ?: continue
            val fa = assign.target as? FieldAccessExpr ?: continue
            if (fa.nameAsString in setOf("minGroupCount", "maxGroupCount", "itemWeight")) {
                // In 1.16.5 MobSpawnInfo.Spawners.minCount/maxCount and WeightedRandom.Item.itemWeight are final fields; drop in-place mutation statement
                stmt.remove()
                changed = true
            }
        }
        // Remove empty @SubscribeEvent ModelRegistryEvent methods cleanly
        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            for (method in cls.methods.toList()) {
                val takesModelRegistryEvent = method.parameters.any {
                    it.typeAsString.substringAfterLast('.') == "ModelRegistryEvent"
                }
                if (takesModelRegistryEvent && method.body.map { it.statements.isEmpty() }.orElse(false)) {
                    method.remove()
                    changed = true
                }
            }
        }

        val remainingBodyText = cu.types.joinToString("\n") { it.toString() }
        cu.imports.removeIf { imp ->
            when (imp.nameAsString) {
                "net.minecraftforge.client.model.ModelLoader",
                "net.minecraftforge.client.event.ModelRegistryEvent" ->
                    !Regex("\\b${Regex.escape(imp.name.identifier)}\\b").containsMatchIn(remainingBodyText)
                "net.minecraft.client.renderer.block.model.ModelResourceLocation",
                "net.minecraftforge.fml.common.registry.EntityRegistry",
                "net.minecraftforge.fml.common.registry.EntityRegistry.EntityRegistration",
                "net.minecraftforge.fml.common.registry.EntityEntry",
                "net.minecraftforge.fml.common.registry.EntityEntryBuilder",
                "net.minecraftforge.fml.common.ModContainer",
                "net.minecraftforge.registries.ForgeRegistries.EntityRegistration",
                "net.minecraft.entity.EntityList" -> true
                else -> false
            }
        }

        return changed
    }

    fun emitRegistrarIfNeeded(
        modDir: Path,
        metadata: Forge1122ModMetadata,
        collected: Collected,
        apply: Boolean,
    ): Pair<Path, String>? {
        if (!collected.needsRegistrar()) return null
        val pkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
        val sourceRoot = modDir.resolve("src/main/java")
        val targetPath = sourceRoot.resolve(pkg.replace('.', '/')).resolve("ModporterModBusRegistrations.java")

        val modIdAnnotationExpr = if (!metadata.modIdExpr.startsWith("\"") && metadata.mainModClassFqn != null && metadata.modIdExpr.count { it == '.' } < 2) {
            val simpleRef = metadata.modIdExpr.substringAfterLast('.')
            "${metadata.mainModClassFqn}.$simpleRef"
        } else {
            metadata.modIdExpr
        }

        val body = buildString {
            appendLine("package $pkg;")
            appendLine()
            appendLine("import java.util.ArrayList;")
            appendLine("import java.util.HashMap;")
            appendLine("import java.util.Iterator;")
            appendLine("import java.util.LinkedHashMap;")
            appendLine("import java.util.List;")
            appendLine("import java.util.Map;")
            appendLine("import java.util.function.Supplier;")
            appendLine("import net.minecraft.block.Block;")
            appendLine("import net.minecraft.entity.Entity;")
            appendLine("import net.minecraft.entity.EntityClassification;")
            appendLine("import net.minecraft.entity.EntityType;")
            appendLine("import net.minecraft.entity.MobEntity;")
            appendLine("import net.minecraft.item.Item;")
            appendLine("import net.minecraft.item.ItemGroup;")
            appendLine("import net.minecraft.tileentity.TileEntityType;")
            appendLine("import net.minecraft.util.ResourceLocation;")
            appendLine("import net.minecraft.util.SoundEvent;")
            appendLine("import net.minecraft.world.World;")
            appendLine("import net.minecraft.world.biome.Biome;")
            appendLine("import net.minecraft.world.biome.MobSpawnInfo;")
            appendLine("import net.minecraftforge.api.distmarker.Dist;")
            appendLine("import net.minecraftforge.api.distmarker.OnlyIn;")
            appendLine("import net.minecraftforge.common.ForgeSpawnEggItem;")
            appendLine("import net.minecraftforge.event.RegistryEvent;")
            appendLine("import net.minecraftforge.event.entity.EntityAttributeCreationEvent;")
            appendLine("import net.minecraftforge.event.world.BiomeLoadingEvent;")
            appendLine("import net.minecraftforge.eventbus.api.EventPriority;")
            appendLine("import net.minecraftforge.eventbus.api.SubscribeEvent;")
            appendLine("import net.minecraftforge.fml.DistExecutor;")
            appendLine("import net.minecraftforge.fml.common.Mod;")
            appendLine("import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;")
            appendLine("import net.minecraftforge.registries.ForgeRegistries;")
            appendLine()
            appendLine("@Mod.EventBusSubscriber(modid = $modIdAnnotationExpr, bus = Mod.EventBusSubscriber.Bus.MOD)")
            appendLine("public final class ModporterModBusRegistrations {")
            appendLine("    @FunctionalInterface")
            appendLine("    private interface EntityBuilderFn {")
            appendLine("        EntityType<?> build(ResourceLocation rl, int range, int freq, boolean vel, @javax.annotation.Nullable EntityClassification classificationOverride);")
            appendLine("    }")
            appendLine()
            appendLine("    private static final String OWN_MOD_ID = $modIdAnnotationExpr;")
            appendLine()
            appendLine("    public static ResourceLocation safeRl(String raw) {")
            appendLine("        if (raw == null || raw.isEmpty()) return new ResourceLocation(OWN_MOD_ID, \"unknown\");")
            appendLine("        int colon = raw.indexOf(':');")
            appendLine("        return colon >= 0 ? safeRl(raw.substring(0, colon), raw.substring(colon + 1)) : safeRl(OWN_MOD_ID, raw);")
            appendLine("    }")
            appendLine("    public static ResourceLocation safeRl(String ns, String path) {")
            appendLine("        String sNs = (ns == null ? \"\" : ns).toLowerCase(java.util.Locale.ROOT).replaceAll(\"[^a-z0-9._-]\", \"_\");")
            appendLine("        if (sNs.isEmpty()) sNs = OWN_MOD_ID;")
            appendLine("        String sPath = (path == null ? \"\" : path).toLowerCase(java.util.Locale.ROOT).replaceAll(\"[^a-z0-9/._-]\", \"_\");")
            appendLine("        if (sPath.isEmpty()) sPath = \"unknown\";")
            appendLine("        return new ResourceLocation(sNs, sPath);")
            appendLine("    }")
            appendLine("    public static ResourceLocation safeRl(ResourceLocation rl) {")
            appendLine("        return rl == null ? new ResourceLocation(OWN_MOD_ID, \"unknown\") : safeRl(rl.getNamespace(), rl.getPath());")
            appendLine("    }")
            appendLine()
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final List<Block> QUEUED_BLOCKS = (List<Block>) computeSharedList(\"modporter.1165.queuedBlocks\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final List<Item> QUEUED_ITEMS = (List<Item>) computeSharedList(\"modporter.1165.queuedItems\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final List<SoundEvent> QUEUED_SOUNDS = (List<SoundEvent>) computeSharedList(\"modporter.1165.queuedSounds\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final List<net.minecraft.fluid.Fluid> QUEUED_FLUIDS = (List<net.minecraft.fluid.Fluid>) computeSharedList(\"modporter.1165.queuedFluids\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final List<Object[]> QUEUED_DYNAMIC_TILES = (List<Object[]>) computeSharedList(\"modporter.1165.queuedDynamicTiles\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<Block, ItemGroup> BLOCK_TABS = (Map<Block, ItemGroup>) computeSharedMap(\"modporter.1165.blockTabs\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<Class<?>, Supplier<? extends net.minecraft.tileentity.TileEntity>> TILE_SUPPLIERS =")
            appendLine("        (Map<Class<?>, Supplier<? extends net.minecraft.tileentity.TileEntity>>) computeSharedMap(\"modporter.1165.tileSuppliers\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<Class<?>, java.util.function.Consumer<TileEntityType<?>>> TILE_TYPE_SETTERS =")
            appendLine("        (Map<Class<?>, java.util.function.Consumer<TileEntityType<?>>>) computeSharedMap(\"modporter.1165.tileTypeSetters\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final List<EntityType<?>> QUEUED_ENTITIES = (List<EntityType<?>>) computeSharedList(\"modporter.1165.queuedEntities\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final List<Object[]> QUEUED_EGGS = (List<Object[]>) computeSharedList(\"modporter.1165.queuedEggs\");")
            appendLine("    private static final List<Object[]> QUEUED_RENDERERS = new ArrayList<>();")
            appendLine("    private static final List<Object[]> QUEUED_TYPE_RENDERERS = new ArrayList<>();")
            appendLine("    private static final Map<Class<?>, EntityType<?>> REGISTERED_MOD_ENTITIES = new LinkedHashMap<>();")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<Class<?>, Object> SHARED_CLASS_RENDERERS =")
            appendLine("        (Map<Class<?>, Object>) computeSharedMap(\"modporter.1165.entityRenderersByClass\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<ResourceLocation, EntityType<?>> ENTITIES_BY_RL =")
            appendLine("        (Map<ResourceLocation, EntityType<?>>) computeSharedMap(\"modporter.1165.entitiesByRl\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<ResourceLocation, Boolean> EGGED_ENTITY_RLS =")
            appendLine("        (Map<ResourceLocation, Boolean>) computeSharedMap(\"modporter.1165.eggedEntityRls\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<Class<?>, EntityClassification> ENTITY_SPAWN_CLASSIFICATIONS =")
            appendLine("        (Map<Class<?>, EntityClassification>) computeSharedMap(\"modporter.1165.entitySpawnClassifications\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<ResourceLocation, java.util.function.Consumer<EntityClassification>> QUEUED_ENTITY_REBUILDERS =")
            appendLine("        (Map<ResourceLocation, java.util.function.Consumer<EntityClassification>>) computeSharedMap(\"modporter.1165.queuedEntityRebuilders\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<Class<?>, java.util.function.Consumer<EntityClassification>> QUEUED_ENTITY_REBUILDERS_BY_CLASS =")
            appendLine("        (Map<Class<?>, java.util.function.Consumer<EntityClassification>>) computeSharedMap(\"modporter.1165.queuedEntityRebuildersByClass\");")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<ResourceLocation, Class<?>> QUEUED_ENTITY_CLASS_BY_RL =")
            appendLine("        (Map<ResourceLocation, Class<?>>) computeSharedMap(\"modporter.1165.queuedEntityClassByRl\");")
            appendLine("    private static final Map<Integer, EntityType<?>> ENTITIES_BY_MOD_ID = new LinkedHashMap<>();")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    private static final Map<Class<?>, Supplier<EntityType<?>>> ENTITY_TYPES =")
            appendLine("        (Map<Class<?>, Supplier<EntityType<?>>>) computeSharedMap(\"modporter.1165.entityTypes\");")
            appendLine("    private static final Map<Class<?>, EntityBuilderFn> ENTITY_BUILDERS = new HashMap<>();")
            appendLine("    private static final Map<ResourceLocation, Map<EntityClassification, TrackedSpawnList>> BIOME_SPAWNS = new LinkedHashMap<>();")
            appendLine("    private static boolean legacyPreInitRan = false;")
            appendLine("    private static final Object CAPABILITY_LOCK = new Object();")
            appendLine("    private static volatile boolean capabilitiesReady = false;")
            appendLine("    private static final List<Runnable> QUEUED_CAPABILITIES = new ArrayList<>();")
            appendLine()
            appendLine("    @SuppressWarnings(\"rawtypes\")")
            appendLine("    private static Map computeSharedMap(String key) {")
            appendLine("        synchronized (System.getProperties()) {")
            appendLine("            Object existing = System.getProperties().get(key);")
            appendLine("            if (existing instanceof Map) return (Map) existing;")
            appendLine("            Map created = new java.util.concurrent.ConcurrentHashMap();")
            appendLine("            System.getProperties().put(key, created);")
            appendLine("            return created;")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    @SuppressWarnings(\"rawtypes\")")
            appendLine("    private static List computeSharedList(String key) {")
            appendLine("        synchronized (System.getProperties()) {")
            appendLine("            Object existing = System.getProperties().get(key);")
            appendLine("            if (existing instanceof List) return (List) existing;")
            appendLine("            List created = java.util.Collections.synchronizedList(new ArrayList());")
            appendLine("            System.getProperties().put(key, created);")
            appendLine("            return created;")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    private static boolean ownsNamespace(ResourceLocation rl) {")
            appendLine("        if (rl == null) return false;")
            appendLine("        String ns = rl.getNamespace();")
            appendLine("        return OWN_MOD_ID.equals(ns) || net.minecraftforge.fml.ModList.get() == null || net.minecraftforge.fml.ModList.get().getModFileById(ns) == null;")
            appendLine("    }")
            appendLine()
            appendLine("    private static <T> List<T> drainOwned(List<T> shared, java.util.function.Function<T, ResourceLocation> rlFn) {")
            appendLine("        List<T> owned = new ArrayList<>();")
            appendLine("        synchronized (shared) {")
            appendLine("            Iterator<T> it = shared.iterator();")
            appendLine("            while (it.hasNext()) {")
            appendLine("                T elem = it.next();")
            appendLine("                if (elem != null && ownsNamespace(rlFn.apply(elem))) {")
            appendLine("                    owned.add(elem);")
            appendLine("                    it.remove();")
            appendLine("                }")
            appendLine("            }")
            appendLine("        }")
            appendLine("        return owned;")
            appendLine("    }")
            appendLine()
            appendLine("    static {")
            for (tileFqn in collected.allConcreteTiles) {
                appendLine("        TILE_SUPPLIERS.put($tileFqn.class, $tileFqn::new);")
                appendLine("        TILE_TYPE_SETTERS.put($tileFqn.class, t -> $tileFqn.TYPE = (TileEntityType<$tileFqn>) t);")
            }
            for (spec in collected.allConcreteEntities.values) {
                val fqn = spec.entityFqn
                val tf = spec.typeFieldName
                appendLine("        ENTITY_TYPES.put($fqn.class, () -> $fqn.$tf);")
                appendLine("        ENTITY_BUILDERS.put($fqn.class, (rl, range, freq, vel, clsOverride) -> {")
                appendLine("            EntityClassification clsType = clsOverride != null ? clsOverride : EntityClassification.${spec.classification};")
                appendLine("            $fqn.$tf = (EntityType<$fqn>) EntityType.Builder.<$fqn>create($fqn::new, clsType)")
                appendLine("                .size(${spec.width}, ${spec.height}).setTrackingRange(range).setUpdateInterval(freq).setShouldReceiveVelocityUpdates(vel)")
                appendLine("                .build(rl.toString());")
                appendLine("            $fqn.$tf.setRegistryName(rl);")
                appendLine("            return $fqn.$tf;")
                appendLine("        });")
            }
            for ((clsFqn, etExpr) in vanillaEntityTypes) {
                appendLine("        ENTITY_TYPES.put($clsFqn.class, () -> $etExpr);")
            }
            appendLine("    }")
            appendLine()
            appendLine("    public static void ensureLegacyPreInit() {")
            appendLine("        if (legacyPreInitRan) return;")
            appendLine("        legacyPreInitRan = true;")
            val instField = collected.modInstanceField
            if (collected.legacyPreInitMethod != null && metadata.mainModClassFqn != null && instField != null &&
                (collected.usesQueuedRegistries || collected.usesQueuedEntities)
            ) {
                appendLine("        if (${metadata.mainModClassFqn}.$instField != null) {")
                appendLine("            ${metadata.mainModClassFqn}.$instField.${collected.legacyPreInitMethod}((net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent) null);")
                appendLine("        }")
            }
            appendLine("    }")
            appendLine()
            appendLine("    public static <T> void registerCapability(Class<T> type, net.minecraftforge.common.capabilities.Capability.IStorage<T> storage, java.util.concurrent.Callable<? extends T> factory) {")
            appendLine("        if (type == null || storage == null || factory == null) return;")
            appendLine("        boolean registerNow;")
            appendLine("        synchronized (CAPABILITY_LOCK) {")
            appendLine("            if (capabilitiesReady) {")
            appendLine("                registerNow = true;")
            appendLine("            } else {")
            appendLine("                QUEUED_CAPABILITIES.add(() -> net.minecraftforge.common.capabilities.CapabilityManager.INSTANCE.register(type, storage, factory));")
            appendLine("                registerNow = false;")
            appendLine("            }")
            appendLine("        }")
            appendLine("        if (registerNow) {")
            appendLine("            net.minecraftforge.common.capabilities.CapabilityManager.INSTANCE.register(type, storage, factory);")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    private static void flushQueuedCapabilities() {")
            appendLine("        List<Runnable> pending;")
            appendLine("        synchronized (CAPABILITY_LOCK) {")
            appendLine("            capabilitiesReady = true;")
            appendLine("            if (QUEUED_CAPABILITIES.isEmpty()) return;")
            appendLine("            pending = new ArrayList<>(QUEUED_CAPABILITIES);")
            appendLine("            QUEUED_CAPABILITIES.clear();")
            appendLine("        }")
            appendLine("        for (Runnable task : pending) {")
            appendLine("            task.run();")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    public static void queueBlock(Block block) { if (block != null) QUEUED_BLOCKS.add(block); }")
            appendLine("    public static void queueBlocks(Block... blocks) { for (Block b : blocks) queueBlock(b); }")
            appendLine("    public static void queueItem(Item item) { if (item != null) QUEUED_ITEMS.add(item); }")
            appendLine("    public static void queueItems(Item... items) { for (Item i : items) queueItem(i); }")
            appendLine("    public static void queueSound(SoundEvent sound) { if (sound != null) QUEUED_SOUNDS.add(sound); }")
            appendLine("    public static void setBlockCreativeTab(Block block, ItemGroup group) { if (block != null && group != null) BLOCK_TABS.put(block, group); }")
            appendLine("    @javax.annotation.Nullable public static ItemGroup getBlockCreativeTab(Block block) { return block != null ? BLOCK_TABS.get(block) : null; }")
            appendLine("    public static <T extends Block> T setCreativeTab(T block, ItemGroup group) { setBlockCreativeTab(block, group); return block; }")
            appendLine("    public static <T extends Item> T setCreativeTab(T item, ItemGroup group) { if (item != null) item.group = group; return item; }")
            appendLine("    public static <T extends Block> T setBlockHardness(T block, float hardness) { return block; }")
            appendLine("    public static <T extends Block> T setBlockResistance(T block, float resistance) { return block; }")
            appendLine("    public static <T extends Block> T setBlockLightLevel(T block, float level) { return block; }")
            appendLine("    public static <T extends Block> T setBlockTickRandomly(T block, boolean tick) { return block; }")
            appendLine("    public static <T extends Block> T setBlockLightOpacity(T block, int opacity) { return block; }")
            appendLine("    public static <T extends Block> T setBlockSoundType(T block, net.minecraft.block.SoundType sound) { return block; }")
            if (collected.usesExternalMaxStackSize) {
                appendLine("    public static <T extends Item> T setItemMaxStackSize(T item, int maxStackSize) { if (item != null) item.maxStackSize = maxStackSize; return item; }")
            }
            if (collected.usesExternalMaxDamage) {
                appendLine("    public static <T extends Item> T setItemMaxDamage(T item, int maxDamage) { if (item != null) item.maxDamage = maxDamage; return item; }")
            }
            appendLine("    public static <T> T noopTranslationKey(T target, String key) { return target; }")
            appendLine()
            appendLine("    public static void queueTileEntity(Class<? extends net.minecraft.tileentity.TileEntity> cls, ResourceLocation rl) {")
            appendLine("        if (cls != null && rl != null) QUEUED_DYNAMIC_TILES.add(new Object[]{cls, rl});")
            appendLine("    }")
            appendLine()
            appendLine("    public static void queueTileEntity(Class<? extends net.minecraft.tileentity.TileEntity> cls, String name) {")
            appendLine("        if (cls != null && name != null) {")
            appendLine("            ResourceLocation rl = ResourceLocation.tryCreate(name.contains(\":\") ? name : \"${metadata.modId}:\" + name);")
            appendLine("            if (rl != null) QUEUED_DYNAMIC_TILES.add(new Object[]{cls, rl});")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    @SuppressWarnings({\"unchecked\", \"rawtypes\"})")
            appendLine("    public static <V extends net.minecraftforge.registries.IForgeRegistryEntry<V>> net.minecraftforge.registries.IForgeRegistry<V> findQueuingRegistry(Class<V> type) {")
            appendLine("        net.minecraftforge.registries.IForgeRegistry<V> real = net.minecraftforge.fml.common.registry.GameRegistry.findRegistry(type);")
            appendLine("        if (type != (Class) Block.class && type != (Class) Item.class) return real;")
            appendLine("        return new net.minecraftforge.registries.IForgeRegistry<V>() {")
            appendLine("            @Override public ResourceLocation getRegistryName() { return real.getRegistryName(); }")
            appendLine("            @Override public Class<V> getRegistrySuperType() { return real.getRegistrySuperType(); }")
            appendLine("            @Override public void register(V value) {")
            appendLine("                if (value instanceof Block) queueBlock((Block) value);")
            appendLine("                else if (value instanceof Item) queueItem((Item) value);")
            appendLine("                else real.register(value);")
            appendLine("            }")
            appendLine("            @Override public void registerAll(V... values) { for (V v : values) register(v); }")
            appendLine("            @Override public boolean containsKey(ResourceLocation key) { return real.containsKey(key); }")
            appendLine("            @Override public boolean containsValue(V value) { return real.containsValue(value); }")
            appendLine("            @Override public boolean isEmpty() { return real.isEmpty(); }")
            appendLine("            @Override public V getValue(ResourceLocation key) { return real.getValue(key); }")
            appendLine("            @Override public ResourceLocation getKey(V value) { return real.getKey(value); }")
            appendLine("            @Override public ResourceLocation getDefaultKey() { return real.getDefaultKey(); }")
            appendLine("            @Override public java.util.Set<ResourceLocation> getKeys() { return real.getKeys(); }")
            appendLine("            @Override public java.util.Collection<V> getValues() { return real.getValues(); }")
            appendLine("            @Override public java.util.Set<java.util.Map.Entry<net.minecraft.util.RegistryKey<V>, V>> getEntries() { return real.getEntries(); }")
            appendLine("            @Override public <T> T getSlaveMap(ResourceLocation slaveMapName, Class<T> typeParam) { return real.getSlaveMap(slaveMapName, typeParam); }")
            appendLine("            @Override public Iterator<V> iterator() { return real.iterator(); }")
            appendLine("        };")
            appendLine("    }")
            appendLine()
            appendLine("    public static void queueEntity(ResourceLocation rl, Class<? extends Entity> cls, int modId, int range, int freq, boolean vel) {")
            appendLine("        if (rl == null || cls == null) return;")
            appendLine("        EntityBuilderFn fn = ENTITY_BUILDERS.get(cls);")
            appendLine("        if (fn == null) return;")
            appendLine("        EntityClassification spawnCls = ENTITY_SPAWN_CLASSIFICATIONS.get(cls);")
            appendLine("        EntityClassification initialOverride = spawnCls != null")
            appendLine("            ? spawnCls")
            appendLine("            : (Boolean.TRUE.equals(EGGED_ENTITY_RLS.get(rl)) ? null : EntityClassification.MISC);")
            appendLine("        EntityType<?> built = fn.build(rl, range, freq, vel, initialOverride);")
            appendLine("        QUEUED_ENTITIES.add(built);")
            appendLine("        REGISTERED_MOD_ENTITIES.put(cls, built);")
            appendLine("        ENTITIES_BY_RL.put(rl, built);")
            appendLine("        ENTITIES_BY_MOD_ID.put(modId, built);")
            appendLine("        java.util.function.Consumer<EntityClassification> rebuilder = requestedCls -> {")
            appendLine("            EntityClassification targetCls = requestedCls != null ? requestedCls : ENTITY_SPAWN_CLASSIFICATIONS.get(cls);")
            appendLine("            if (targetCls == null && !Boolean.TRUE.equals(EGGED_ENTITY_RLS.get(rl))) {")
            appendLine("                targetCls = EntityClassification.MISC;")
            appendLine("            }")
            appendLine("            EntityType<?> rebuilt = fn.build(rl, range, freq, vel, targetCls);")
            appendLine("            synchronized (QUEUED_ENTITIES) {")
            appendLine("                int idx = -1;")
            appendLine("                for (int i = 0; i < QUEUED_ENTITIES.size(); i++) {")
            appendLine("                    EntityType<?> existing = QUEUED_ENTITIES.get(i);")
            appendLine("                    if (existing != null && rl.equals(existing.getRegistryName())) {")
            appendLine("                        idx = i;")
            appendLine("                        break;")
            appendLine("                    }")
            appendLine("                }")
            appendLine("                if (idx >= 0) {")
            appendLine("                    QUEUED_ENTITIES.set(idx, rebuilt);")
            appendLine("                } else {")
            appendLine("                    QUEUED_ENTITIES.add(rebuilt);")
            appendLine("                }")
            appendLine("            }")
            appendLine("            REGISTERED_MOD_ENTITIES.put(cls, rebuilt);")
            appendLine("            ENTITIES_BY_RL.put(rl, rebuilt);")
            appendLine("            ENTITIES_BY_MOD_ID.put(modId, rebuilt);")
            appendLine("        };")
            appendLine("        QUEUED_ENTITY_REBUILDERS.put(rl, rebuilder);")
            appendLine("        QUEUED_ENTITY_REBUILDERS_BY_CLASS.put(cls, rebuilder);")
            appendLine("        QUEUED_ENTITY_CLASS_BY_RL.put(rl, cls);")
            appendLine("    }")
            appendLine()
            appendLine("    public static void queueEntityWithEgg(ResourceLocation rl, Class<? extends Entity> cls, int modId, int range, int freq, boolean vel, int p, int s) {")
            appendLine("        queueSpawnEgg(rl, p, s);")
            appendLine("        queueEntity(rl, cls, modId, range, freq, vel);")
            appendLine("    }")
            appendLine()
            appendLine("    public static void queueSpawnEgg(ResourceLocation rl, int primary, int secondary) {")
            appendLine("        if (rl == null) return;")
            appendLine("        EGGED_ENTITY_RLS.put(rl, Boolean.TRUE);")
            appendLine("        QUEUED_EGGS.add(new Object[]{rl, Integer.valueOf(primary), Integer.valueOf(secondary)});")
            appendLine("        java.util.function.Consumer<EntityClassification> rebuilder = QUEUED_ENTITY_REBUILDERS.get(rl);")
            appendLine("        if (rebuilder != null) rebuilder.accept(null);")
            appendLine("    }")
            appendLine()
            appendLine("    public static EntityType<?> entityTypeFor(Class<?> cls) {")
            appendLine("        if (cls == null) return null;")
            appendLine("        Supplier<EntityType<?>> s = ENTITY_TYPES.get(cls);")
            appendLine("        return s != null ? s.get() : null;")
            appendLine("    }")
            appendLine()
            appendLine("    public static MobSpawnInfo.Spawners createSpawner(Class<?> cls, int weight, int minCount, int maxCount) {")
            appendLine("        EntityType<?> et = entityTypeFor(cls);")
            appendLine("        return new MobSpawnInfo.Spawners(et != null ? et : EntityType.PIG, weight, minCount, maxCount);")
            appendLine("    }")
            appendLine()
            appendLine("    public static void visitRegisteredEntities(java.util.function.BiConsumer<ResourceLocation, Class<? extends Entity>> sink) {")
            appendLine("        for (Map.Entry<Class<?>, EntityType<?>> entry : REGISTERED_MOD_ENTITIES.entrySet()) {")
            appendLine("            ResourceLocation key = entry.getValue().getRegistryName();")
            appendLine("            if (key != null && Entity.class.isAssignableFrom(entry.getKey())) sink.accept(key, entry.getKey().asSubclass(Entity.class));")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    public static ResourceLocation getEntityKey(Class<?> cls) {")
            appendLine("        EntityType<?> et = entityTypeFor(cls);")
            appendLine("        return et != null ? EntityType.getKey(et) : null;")
            appendLine("    }")
            appendLine()
            appendLine("    public static Entity createEntityByModId(int id, World world) {")
            appendLine("        EntityType<?> et = ENTITIES_BY_MOD_ID.get(id);")
            appendLine("        return et != null ? et.create(world) : null;")
            appendLine("    }")
            appendLine()
            appendLine("    public static <T extends Entity> void queueEntityRenderer(Class<T> cls, net.minecraftforge.fml.client.registry.IRenderFactory<? super T> factory) {")
            appendLine("        if (cls != null && factory != null) {")
            appendLine("            QUEUED_RENDERERS.add(new Object[]{cls, factory});")
            appendLine("            SHARED_CLASS_RENDERERS.put(cls, factory);")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    public static <T extends Entity> void queueEntityRenderer(EntityType<T> entityType, net.minecraftforge.fml.client.registry.IRenderFactory<? super T> factory) {")
            appendLine("        if (entityType != null && factory != null) {")
            appendLine("            QUEUED_TYPE_RENDERERS.add(new Object[]{entityType, factory});")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    @OnlyIn(Dist.CLIENT)")
            appendLine("    @SuppressWarnings({\"unchecked\", \"rawtypes\"})")
            appendLine("    public static void putEntityRenderer(net.minecraft.client.renderer.entity.EntityRendererManager mgr, Class<?> cls, net.minecraft.client.renderer.entity.EntityRenderer<?> renderer) {")
            appendLine("        EntityType<?> et = entityTypeFor(cls);")
            appendLine("        if (mgr != null && et != null && renderer != null) {")
            appendLine("            mgr.register((EntityType) et, (net.minecraft.client.renderer.entity.EntityRenderer) renderer);")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    public static <E extends Entity> EntityEntryBuilderCompat<E> entityEntryBuilder() {")
            appendLine("        return new EntityEntryBuilderCompat<>();")
            appendLine("    }")
            appendLine()
            appendLine("    @SuppressWarnings({\"unchecked\", \"rawtypes\"})")
            appendLine("    public static final class EntityEntryBuilderCompat<E extends Entity> {")
            appendLine("        private Class<? extends Entity> entityCls;")
            appendLine("        private ResourceLocation idRl;")
            appendLine("        private int networkId;")
            appendLine("        private String entityName;")
            appendLine("        private int range = 64;")
            appendLine("        private int freq = 3;")
            appendLine("        private boolean vel = true;")
            appendLine("        private boolean hasEgg = false;")
            appendLine("        private int eggPrimary;")
            appendLine("        private int eggSecondary;")
            appendLine("        private EntityClassification spawnClassification;")
            appendLine("        private final List<Object[]> pendingSpawns = new ArrayList<>();")
            appendLine("        private java.util.function.Function<World, ? extends Entity> factoryFn;")
            appendLine("        public <T extends E> EntityEntryBuilderCompat<T> entity(Class<T> cls) { this.entityCls = cls; return (EntityEntryBuilderCompat<T>) this; }")
            appendLine("        public EntityEntryBuilderCompat<E> name(String name) { this.entityName = name; return this; }")
            appendLine("        public EntityEntryBuilderCompat<E> id(ResourceLocation rl, int networkId) { this.idRl = rl; this.networkId = networkId; return this; }")
            appendLine("        public EntityEntryBuilderCompat<E> id(String name, int networkId) { this.idRl = ResourceLocation.tryCreate(name != null && name.contains(\":\") ? name : OWN_MOD_ID + \":\" + (name != null ? name.toLowerCase(java.util.Locale.ROOT) : \"entity\")); this.networkId = networkId; return this; }")
            appendLine("        public EntityEntryBuilderCompat<E> tracker(int range, int updateFrequency, boolean sendVelocityUpdates) { this.range = range; this.freq = updateFrequency; this.vel = sendVelocityUpdates; return this; }")
            appendLine("        public EntityEntryBuilderCompat<E> egg(int primary, int secondary) { this.hasEgg = true; this.eggPrimary = primary; this.eggSecondary = secondary; return this; }")
            appendLine("        public EntityEntryBuilderCompat<E> spawn(EntityClassification type, int weight, int min, int max, Biome... biomes) {")
            appendLine("            if (type != null) this.spawnClassification = type;")
            appendLine("            if (biomes != null) {")
            appendLine("                for (Biome b : biomes) {")
            appendLine("                    if (b != null && type != null) this.pendingSpawns.add(new Object[]{type, Integer.valueOf(weight), Integer.valueOf(min), Integer.valueOf(max), b});")
            appendLine("                }")
            appendLine("            }")
            appendLine("            return this;")
            appendLine("        }")
            appendLine("        public EntityEntryBuilderCompat<E> spawn(EntityClassification type, int weight, int min, int max, Iterable<Biome> biomes) {")
            appendLine("            if (type != null) this.spawnClassification = type;")
            appendLine("            if (biomes != null) {")
            appendLine("                for (Biome b : biomes) {")
            appendLine("                    if (b != null && type != null) this.pendingSpawns.add(new Object[]{type, Integer.valueOf(weight), Integer.valueOf(min), Integer.valueOf(max), b});")
            appendLine("                }")
            appendLine("            }")
            appendLine("            return this;")
            appendLine("        }")
            appendLine("        public EntityEntryBuilderCompat<E> factory(java.util.function.Function<World, E> factory) { this.factoryFn = factory; return this; }")
            appendLine("        public EntityType<?> build() {")
            appendLine("            ResourceLocation rl = this.idRl != null ? this.idRl : new ResourceLocation(OWN_MOD_ID, (this.entityName != null ? this.entityName : \"entity\").toLowerCase(java.util.Locale.ROOT));")
            appendLine("            EntityBuilderFn fn = this.entityCls != null ? ENTITY_BUILDERS.get(this.entityCls) : null;")
            appendLine("            EntityClassification overrideCls = this.spawnClassification != null ? this.spawnClassification : (this.hasEgg ? null : EntityClassification.MISC);")
            appendLine("            EntityType<?> built;")
            appendLine("            if (fn != null) {")
            appendLine("                built = fn.build(rl, this.range, this.freq, this.vel, overrideCls);")
            appendLine("            } else {")
            appendLine("                java.util.function.Function<World, ? extends Entity> f = this.factoryFn;")
            appendLine("                built = EntityType.Builder.create((type, world) -> f != null ? f.apply(world) : null, overrideCls != null ? overrideCls : EntityClassification.MISC)")
            appendLine("                    .setTrackingRange(this.range).setUpdateInterval(this.freq).setShouldReceiveVelocityUpdates(this.vel)")
            appendLine("                    .build(rl.toString());")
            appendLine("                built.setRegistryName(rl);")
            appendLine("            }")
            appendLine("            if (this.entityCls != null) {")
            appendLine("                REGISTERED_MOD_ENTITIES.put(this.entityCls, built);")
            appendLine("                ENTITY_TYPES.putIfAbsent(this.entityCls, () -> built);")
            appendLine("            }")
            appendLine("            ENTITIES_BY_RL.put(rl, built);")
            appendLine("            ENTITIES_BY_MOD_ID.put(this.networkId, built);")
            appendLine("            if (this.hasEgg) {")
            appendLine("                queueSpawnEgg(rl, this.eggPrimary, this.eggSecondary);")
            appendLine("            }")
            appendLine("            for (Object[] sp : this.pendingSpawns) {")
            appendLine("                getMutableBiomeSpawnList((Biome) sp[4], (EntityClassification) sp[0]).add(new MobSpawnInfo.Spawners(built, ((Integer) sp[1]).intValue(), ((Integer) sp[2]).intValue(), ((Integer) sp[3]).intValue()));")
            appendLine("            }")
            appendLine("            return built;")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    public static List<MobSpawnInfo.Spawners> getMutableBiomeSpawnList(Biome biome, EntityClassification type) {")
            appendLine("        if (biome == null || biome.getRegistryName() == null) return new ArrayList<>();")
            appendLine("        Map<EntityClassification, TrackedSpawnList> byType = BIOME_SPAWNS.computeIfAbsent(biome.getRegistryName(), k -> new LinkedHashMap<>());")
            appendLine("        return byType.computeIfAbsent(type, t -> new TrackedSpawnList(biome.getMobSpawnInfo().getSpawners(t)));")
            appendLine("    }")
            appendLine()
            appendLine("    private static final class TrackedSpawnList extends ArrayList<MobSpawnInfo.Spawners> {")
            appendLine("        final List<EntityType<?>> removedTypes = new ArrayList<>();")
            appendLine("        final List<MobSpawnInfo.Spawners> added = new ArrayList<>();")
            appendLine("        TrackedSpawnList(List<MobSpawnInfo.Spawners> initial) { super(initial); }")
            appendLine("        @Override public boolean add(MobSpawnInfo.Spawners s) { added.add(s); return super.add(s); }")
            appendLine("        @Override public MobSpawnInfo.Spawners remove(int index) {")
            appendLine("            MobSpawnInfo.Spawners old = super.remove(index);")
            appendLine("            if (old != null && old.type != null) removedTypes.add(old.type);")
            appendLine("            return old;")
            appendLine("        }")
            appendLine("        @Override public Iterator<MobSpawnInfo.Spawners> iterator() {")
            appendLine("            Iterator<MobSpawnInfo.Spawners> base = super.iterator();")
            appendLine("            return new Iterator<MobSpawnInfo.Spawners>() {")
            appendLine("                MobSpawnInfo.Spawners last;")
            appendLine("                @Override public boolean hasNext() { return base.hasNext(); }")
            appendLine("                @Override public MobSpawnInfo.Spawners next() { last = base.next(); return last; }")
            appendLine("                @Override public void remove() { base.remove(); if (last != null && last.type != null) removedTypes.add(last.type); }")
            appendLine("            };")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            if (collected.usesDeferredCommonSetup) {
                appendLine("    private static final java.util.List<Runnable> QUEUED_COMMON_SETUP = java.util.Collections.synchronizedList(new java.util.ArrayList<>());")
                appendLine("    private static volatile boolean commonSetupReady = false;")
                appendLine()
                appendLine("    public static void runWhenRegistriesReady(Runnable task) {")
                appendLine("        if (task == null) return;")
                appendLine("        boolean runNow;")
                appendLine("        synchronized (QUEUED_COMMON_SETUP) {")
                appendLine("            if (commonSetupReady) {")
                appendLine("                runNow = true;")
                appendLine("            } else {")
                appendLine("                QUEUED_COMMON_SETUP.add(task);")
                appendLine("                runNow = false;")
                appendLine("            }")
                appendLine("        }")
                appendLine("        if (runNow) task.run();")
                appendLine("    }")
                appendLine()
            }
            appendLine("    @SubscribeEvent(priority = EventPriority.LOWEST)")
            appendLine("    public static void prepareLegacyPreInit(RegistryEvent.NewRegistry event) {")
            appendLine("        ensureLegacyPreInit();")
            appendLine("    }")
            appendLine()
            appendLine("    @SubscribeEvent(priority = EventPriority.HIGHEST)")
            appendLine("    public static void prepareLegacyRegistrations(RegistryEvent.Register<Block> event) {")
            appendLine("        ensureLegacyPreInit();")
            appendLine("        flushQueuedCapabilities();")
            appendLine("    }")
            appendLine()
            appendLine("    @SubscribeEvent(priority = EventPriority.HIGHEST)")
            appendLine("    public static void onCommonSetup(net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent event) {")
            appendLine("        ensureLegacyPreInit();")
            appendLine("        flushQueuedCapabilities();")
            if (collected.usesDeferredCommonSetup) {
                appendLine("        event.enqueueWork(() -> {")
                appendLine("            java.util.List<Runnable> pending;")
                appendLine("            synchronized (QUEUED_COMMON_SETUP) {")
                appendLine("                commonSetupReady = true;")
                appendLine("                pending = new java.util.ArrayList<>(QUEUED_COMMON_SETUP);")
                appendLine("                QUEUED_COMMON_SETUP.clear();")
                appendLine("            }")
                appendLine("            for (Runnable r : pending) r.run();")
                appendLine("        });")
            }
            appendLine("    }")
            appendLine()
            appendLine("    @SubscribeEvent")
            appendLine("    public static void registerBlocks(RegistryEvent.Register<Block> event) {")
            appendLine("        ensureLegacyPreInit();")
            appendLine("        for (Block b : drainOwned(QUEUED_BLOCKS, net.minecraftforge.registries.IForgeRegistryEntry::getRegistryName)) {")
            appendLine("            if (b.getRegistryName() != null && !event.getRegistry().containsKey(b.getRegistryName())) {")
            appendLine("                event.getRegistry().register(b);")
            appendLine("            }")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    @SubscribeEvent")
            appendLine("    public static void registerFluids(RegistryEvent.Register<net.minecraft.fluid.Fluid> event) {")
            appendLine("        ensureLegacyPreInit();")
            appendLine("        for (net.minecraft.fluid.Fluid f : drainOwned(QUEUED_FLUIDS, net.minecraftforge.registries.IForgeRegistryEntry::getRegistryName)) {")
            appendLine("            if (f.getRegistryName() != null && !event.getRegistry().containsKey(f.getRegistryName())) {")
            appendLine("                event.getRegistry().register(f);")
            appendLine("            }")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    @SubscribeEvent")
            appendLine("    public static void registerSounds(RegistryEvent.Register<SoundEvent> event) {")
            appendLine("        ensureLegacyPreInit();")
            appendLine("        for (SoundEvent s : drainOwned(QUEUED_SOUNDS, net.minecraftforge.registries.IForgeRegistryEntry::getRegistryName)) {")
            appendLine("            if (s.getRegistryName() != null && !event.getRegistry().containsKey(s.getRegistryName())) {")
            appendLine("                event.getRegistry().register(s);")
            appendLine("            }")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            if (collected.tileEntities.isNotEmpty() || collected.usesQueuedTileEntities || collected.allConcreteTiles.isNotEmpty()) {
                appendLine("    @SubscribeEvent")
                appendLine("    @SuppressWarnings({\"unchecked\", \"rawtypes\"})")
                appendLine("    public static void registerTileEntities(RegistryEvent.Register<TileEntityType<?>> event) {")
                appendLine("        ensureLegacyPreInit();")
                for ((teIdx, te) in collected.tileEntities.withIndex()) {
                    val filter = if (te.blockFqns.isNotEmpty()) {
                        te.blockFqns.joinToString(" || ") { "b instanceof $it" }
                    } else {
                        "true"
                    }
                    appendLine("        Block[] blocks_$teIdx = ForgeRegistries.BLOCKS.getValues().stream().filter(b -> $filter).toArray(Block[]::new);")
                    appendLine("        ${te.tileFqn}.TYPE = (TileEntityType<${te.tileFqn}>) TileEntityType.Builder.create(${te.tileFqn}::new, blocks_$teIdx).build(null).setRegistryName(${te.rlExpr});")
                    appendLine("        event.getRegistry().register(${te.tileFqn}.TYPE);")
                }
                appendLine("        Block[] allModBlocks = ForgeRegistries.BLOCKS.getValues().toArray(new Block[0]);")
                appendLine("        for (Object[] entry : drainOwned(QUEUED_DYNAMIC_TILES, e -> (ResourceLocation) e[1])) {")
                appendLine("            Class<?> cls = (Class<?>) entry[0];")
                appendLine("            ResourceLocation rl = (ResourceLocation) entry[1];")
                appendLine("            if (rl == null || event.getRegistry().containsKey(rl)) continue;")
                appendLine("            Supplier<? extends net.minecraft.tileentity.TileEntity> sup = TILE_SUPPLIERS.get(cls);")
                appendLine("            if (sup == null) continue;")
                appendLine("            TileEntityType<?> built = TileEntityType.Builder.create((Supplier) sup, allModBlocks).build(null);")
                appendLine("            built.setRegistryName(rl);")
                appendLine("            java.util.function.Consumer<TileEntityType<?>> setter = TILE_TYPE_SETTERS.get(cls);")
                appendLine("            if (setter != null) setter.accept(built);")
                appendLine("            event.getRegistry().register(built);")
                appendLine("        }")
                appendLine("    }")
                appendLine()
            }
            appendLine("    @SubscribeEvent")
            appendLine("    @SuppressWarnings(\"unchecked\")")
            appendLine("    public static void registerEntities(RegistryEvent.Register<EntityType<?>> event) {")
            appendLine("        ensureLegacyPreInit();")
            for (e in collected.entities) {
                val tf = e.typeFieldName
                val sym = e.entityFqn.replace('.', '_')
                appendLine("        ResourceLocation rl_$sym = ${e.rlExpr};")
                val staticSpawnCls = collected.staticSpawnClassifications[e.entityFqn]
                val clsArg = when {
                    e.classification == "MISC" -> "EntityClassification.MISC"
                    e.eggPrimary != null && e.eggSecondary != null -> "EntityClassification.${e.classification}"
                    staticSpawnCls != null -> "EntityClassification.$staticSpawnCls"
                    else -> {
                        appendLine("        EntityClassification cls_$sym = ENTITY_SPAWN_CLASSIFICATIONS.get(${e.entityFqn}.class);")
                        appendLine("        if (cls_$sym == null) cls_$sym = Boolean.TRUE.equals(EGGED_ENTITY_RLS.get(rl_$sym)) ? EntityClassification.${e.classification} : EntityClassification.MISC;")
                        "cls_$sym"
                    }
                }
                appendLine("        ${e.entityFqn}.$tf = (EntityType<${e.entityFqn}>) EntityType.Builder.<${e.entityFqn}>create(${e.entityFqn}::new, $clsArg)")
                appendLine("            .size(${e.width}, ${e.height})")
                appendLine("            .setTrackingRange(${e.trackingRange})")
                appendLine("            .setUpdateInterval(${e.updateFrequency})")
                appendLine("            .setShouldReceiveVelocityUpdates(${e.sendsVelocity})")
                appendLine("            .build(rl_$sym.toString())")
                appendLine("            .setRegistryName(rl_$sym);")
                appendLine("        event.getRegistry().register(${e.entityFqn}.$tf);")
                appendLine("        REGISTERED_MOD_ENTITIES.put(${e.entityFqn}.class, ${e.entityFqn}.$tf);")
                appendLine("        ENTITIES_BY_RL.put(rl_$sym, ${e.entityFqn}.$tf);")
            }
            appendLine("        for (EntityType<?> et : drainOwned(QUEUED_ENTITIES, net.minecraftforge.registries.IForgeRegistryEntry::getRegistryName)) {")
            appendLine("            ResourceLocation etRl = et.getRegistryName();")
            appendLine("            if (etRl != null) {")
            appendLine("                QUEUED_ENTITY_REBUILDERS.remove(etRl);")
            appendLine("                Class<?> etCls = QUEUED_ENTITY_CLASS_BY_RL.remove(etRl);")
            appendLine("                if (etCls != null) QUEUED_ENTITY_REBUILDERS_BY_CLASS.remove(etCls);")
            appendLine("                if (!event.getRegistry().containsKey(etRl)) {")
            appendLine("                    event.getRegistry().register(et);")
            appendLine("                }")
            appendLine("            }")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            if (collected.customAttributes.isNotEmpty()) {
                appendLine("    @SubscribeEvent")
                appendLine("    public static void registerAttributes(RegistryEvent.Register<net.minecraft.entity.ai.attributes.Attribute> event) {")
                appendLine("        ensureLegacyPreInit();")
                for (spec in collected.customAttributes) {
                    appendLine("        registerCustomAttribute(event, ${spec.ownerFqn}.${spec.fieldName}, \"${spec.regPath}\");")
                }
                appendLine("    }")
                appendLine()
                appendLine("    private static void registerCustomAttribute(")
                appendLine("        RegistryEvent.Register<net.minecraft.entity.ai.attributes.Attribute> event,")
                appendLine("        net.minecraft.entity.ai.attributes.Attribute attr,")
                appendLine("        String path")
                appendLine("    ) {")
                appendLine("        if (attr == null) return;")
                appendLine("        ResourceLocation rl = attr.getRegistryName();")
                appendLine("        if (rl == null) {")
                appendLine("            rl = new ResourceLocation(OWN_MOD_ID, path);")
                appendLine("            attr.setRegistryName(rl);")
                appendLine("        }")
                appendLine("        if (!event.getRegistry().containsKey(rl)) {")
                appendLine("            event.getRegistry().register(attr);")
                appendLine("        }")
                appendLine("    }")
                appendLine()
            }
            val allLiving = collected.allConcreteEntities.values.filter { it.hasAttributes }
            if (allLiving.isNotEmpty()) {
                appendLine("    @SubscribeEvent")
                appendLine("    public static void registerEntityAttributes(EntityAttributeCreationEvent event) {")
                for (spec in allLiving) {
                    val tf = spec.typeFieldName
                    val attrExpr = if (spec.hasOwnCreateAttributes) "${spec.entityFqn}.createAttributes().create()" else "${spec.defaultAttributeBaseExpr}.create()"
                    appendLine("        if (${spec.entityFqn}.$tf != null) event.put(${spec.entityFqn}.$tf, $attrExpr);")
                }
                appendLine("    }")
                appendLine()
            }
            val directEgged = collected.entities.filter { it.eggPrimary != null && it.eggSecondary != null }
            appendLine("    @SubscribeEvent")
            appendLine("    public static void registerItemsAndSpawnEggs(RegistryEvent.Register<Item> event) {")
            appendLine("        ensureLegacyPreInit();")
            appendLine("        List<Item> ownedItems = drainOwned(QUEUED_ITEMS, net.minecraftforge.registries.IForgeRegistryEntry::getRegistryName);")
            appendLine("        if (!BLOCK_TABS.isEmpty()) {")
            appendLine("            for (Item it : ownedItems) {")
            appendLine("                if (it instanceof net.minecraft.item.BlockItem) {")
            appendLine("                    ItemGroup g = BLOCK_TABS.remove(((net.minecraft.item.BlockItem) it).getBlock());")
            appendLine("                    if (g != null && it.group == null) it.group = g;")
            appendLine("                }")
            appendLine("            }")
            appendLine("        }")
            appendLine("        for (Item it : ownedItems) {")
            appendLine("            if (it.getRegistryName() != null && !event.getRegistry().containsKey(it.getRegistryName())) {")
            appendLine("                event.getRegistry().register(it);")
            appendLine("            }")
            appendLine("        }")
            for (e in directEgged) {
                val tf = e.typeFieldName
                appendLine("        ResourceLocation eggRl_${e.entityFqn.replace('.', '_')} = ${e.rlExpr};")
                appendLine("        event.getRegistry().register(new ForgeSpawnEggItem(() -> ${e.entityFqn}.$tf, ${e.eggPrimary}, ${e.eggSecondary}, new Item.Properties().group(ItemGroup.MISC)).setRegistryName(eggRl_${e.entityFqn.replace('.', '_')}.getNamespace(), eggRl_${e.entityFqn.replace('.', '_')}.getPath() + \"_spawn_egg\"));")
            }
            appendLine("        for (Object[] egg : drainOwned(QUEUED_EGGS, e -> (ResourceLocation) e[0])) {")
            appendLine("            ResourceLocation rl = (ResourceLocation) egg[0];")
            appendLine("            int primary = ((Integer) egg[1]).intValue();")
            appendLine("            int secondary = ((Integer) egg[2]).intValue();")
            appendLine("            ResourceLocation eggRl = new ResourceLocation(rl.getNamespace(), rl.getPath() + \"_spawn_egg\");")
            appendLine("            if (!event.getRegistry().containsKey(eggRl)) {")
            appendLine("                event.getRegistry().register(new ForgeSpawnEggItem(() -> {")
            appendLine("                    EntityType<?> t = ENTITIES_BY_RL.get(rl);")
            appendLine("                    return t != null ? t : ForgeRegistries.ENTITIES.getValue(rl);")
            appendLine("                }, primary, secondary, new Item.Properties().group(ItemGroup.MISC)).setRegistryName(eggRl));")
            appendLine("            }")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    @SubscribeEvent")
            appendLine("    public static void onClientSetup(FMLClientSetupEvent event) {")
            appendLine("        DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> ClientRendererRegistrar::drain);")
            appendLine("    }")
            appendLine()
            appendLine("    @OnlyIn(Dist.CLIENT)")
            appendLine("    private static final class ClientRendererRegistrar {")
            appendLine("        @SuppressWarnings({\"unchecked\", \"rawtypes\"})")
            appendLine("        static void drain() {")
            appendLine("            Map<Class<?>, net.minecraftforge.fml.client.registry.IRenderFactory<?>> registered = new LinkedHashMap<>();")
            appendLine("            for (Object[] pair : QUEUED_RENDERERS) {")
            appendLine("                Class<?> cls = (Class<?>) pair[0];")
            appendLine("                net.minecraftforge.fml.client.registry.IRenderFactory<?> factory = (net.minecraftforge.fml.client.registry.IRenderFactory<?>) pair[1];")
            appendLine("                if (cls != null && factory != null) {")
            appendLine("                    SHARED_CLASS_RENDERERS.put(cls, factory);")
            appendLine("                    EntityType<?> et = entityTypeFor(cls);")
            appendLine("                    if (et != null) {")
            appendLine("                        net.minecraftforge.fml.client.registry.RenderingRegistry.registerEntityRenderingHandler((EntityType) et, (net.minecraftforge.fml.client.registry.IRenderFactory) factory);")
            appendLine("                        registered.put(cls, factory);")
            appendLine("                    }")
            appendLine("                }")
            appendLine("            }")
            appendLine("            for (Object[] pair : QUEUED_TYPE_RENDERERS) {")
            appendLine("                EntityType<?> et = (EntityType<?>) pair[0];")
            appendLine("                net.minecraftforge.fml.client.registry.IRenderFactory<?> factory = (net.minecraftforge.fml.client.registry.IRenderFactory<?>) pair[1];")
            appendLine("                if (et != null && factory != null) {")
            appendLine("                    net.minecraftforge.fml.client.registry.RenderingRegistry.registerEntityRenderingHandler((EntityType) et, (net.minecraftforge.fml.client.registry.IRenderFactory) factory);")
            appendLine("                }")
            appendLine("            }")
            appendLine("            for (Map.Entry<Class<?>, EntityType<?>> entry : REGISTERED_MOD_ENTITIES.entrySet()) {")
            appendLine("                Class<?> entityCls = entry.getKey();")
            appendLine("                EntityType<?> et = entry.getValue();")
            appendLine("                if (entityCls == null || et == null || registered.containsKey(entityCls)) continue;")
            appendLine("                net.minecraftforge.fml.client.registry.IRenderFactory resolved = null;")
            appendLine("                for (Class<?> cur = entityCls.getSuperclass(); cur != null && Entity.class.isAssignableFrom(cur); cur = cur.getSuperclass()) {")
            appendLine("                    Object shared = SHARED_CLASS_RENDERERS.get(cur);")
            appendLine("                    if (shared instanceof net.minecraftforge.fml.client.registry.IRenderFactory) {")
            appendLine("                        resolved = (net.minecraftforge.fml.client.registry.IRenderFactory) shared;")
            appendLine("                        break;")
            appendLine("                    }")
            appendLine("                    if (cur == net.minecraft.entity.item.ExperienceOrbEntity.class) {")
            appendLine("                        resolved = (net.minecraftforge.fml.client.registry.IRenderFactory<net.minecraft.entity.item.ExperienceOrbEntity>) net.minecraft.client.renderer.entity.ExperienceOrbRenderer::new;")
            appendLine("                        break;")
            appendLine("                    }")
            appendLine("                    if (cur == net.minecraft.entity.item.ItemEntity.class) {")
            appendLine("                        resolved = (net.minecraftforge.fml.client.registry.IRenderFactory<net.minecraft.entity.item.ItemEntity>) mgr -> new net.minecraft.client.renderer.entity.ItemRenderer(mgr, net.minecraft.client.Minecraft.getInstance().getItemRenderer());")
            appendLine("                        break;")
            appendLine("                    }")
            appendLine("                }")
            appendLine("                if (resolved == null && net.minecraft.entity.IRendersAsItem.class.isAssignableFrom(entityCls)) {")
            appendLine("                    resolved = (net.minecraftforge.fml.client.registry.IRenderFactory<Entity>) mgr -> new net.minecraft.client.renderer.entity.SpriteRenderer(mgr, net.minecraft.client.Minecraft.getInstance().getItemRenderer());")
            appendLine("                }")
            appendLine("                if (resolved == null) {")
            appendLine("                    resolved = (net.minecraftforge.fml.client.registry.IRenderFactory<Entity>) mgr -> new net.minecraft.client.renderer.entity.EntityRenderer<Entity>(mgr) {")
            appendLine("                        @Override")
            appendLine("                        public ResourceLocation getEntityTexture(Entity entity) {")
            appendLine("                            return net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE;")
            appendLine("                        }")
            appendLine("                    };")
            appendLine("                }")
            appendLine("                net.minecraftforge.fml.client.registry.RenderingRegistry.registerEntityRenderingHandler((EntityType) et, (net.minecraftforge.fml.client.registry.IRenderFactory) resolved);")
            appendLine("                registered.put(entityCls, resolved);")
            appendLine("            }")
            appendLine("        }")
            appendLine("    }")
            appendLine()
            appendLine("    @Mod.EventBusSubscriber(modid = $modIdAnnotationExpr, bus = Mod.EventBusSubscriber.Bus.FORGE)")
            appendLine("    public static final class BiomeSpawnSubscribers {")
            appendLine("        @SubscribeEvent")
            appendLine("        public static void onBiomeLoading(BiomeLoadingEvent event) {")
            appendLine("            if (event.getName() == null) return;")
            appendLine("            Map<EntityClassification, TrackedSpawnList> byType = BIOME_SPAWNS.get(event.getName());")
            appendLine("            if (byType == null) return;")
            appendLine("            for (Map.Entry<EntityClassification, TrackedSpawnList> e : byType.entrySet()) {")
            appendLine("                List<MobSpawnInfo.Spawners> target = event.getSpawns().getSpawner(e.getKey());")
            appendLine("                TrackedSpawnList edits = e.getValue();")
            appendLine("                if (!edits.removedTypes.isEmpty()) target.removeIf(s -> edits.removedTypes.contains(s.type));")
            appendLine("                for (MobSpawnInfo.Spawners added : edits.added) {")
            appendLine("                    if (added.type != null) target.add(added);")
            appendLine("                }")
            appendLine("            }")
            appendLine("        }")
            appendLine("    }")
            appendLine("}")
        }

        if (apply) {
            Files.createDirectories(targetPath.parent)
            Files.writeString(targetPath, body, UTF_8)
        }
        return targetPath to body
    }

    fun emitSpawnEggItemModels(
        modDir: Path,
        metadata: Forge1122ModMetadata,
        collected: Collected,
        apply: Boolean,
    ): List<Pair<Path, String>> {
        val eggPaths = LinkedHashSet<String>()
        val trailingLiteral = Regex(""""([^"]+)"\s*\)\s*$""")
        for (e in collected.entities) {
            if (e.eggPrimary != null && e.eggSecondary != null) {
                trailingLiteral.find(e.rlExpr)?.groupValues?.get(1)?.substringAfter(':')?.lowercase()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { eggPaths += it }
            }
        }
        eggPaths += collected.extraEggPaths
        if (eggPaths.isEmpty()) return emptyList()

        val emitted = mutableListOf<Pair<Path, String>>()
        val itemModelJson = "{\n  \"parent\": \"minecraft:item/template_spawn_egg\"\n}\n"
        for (rawName in eggPaths) {
            val modelPath = modDir.resolve("src/main/resources/assets/${metadata.modId}/models/item/${rawName}_spawn_egg.json")
            if (Files.isRegularFile(modelPath)) continue
            if (apply) {
                Files.createDirectories(modelPath.parent)
                Files.writeString(modelPath, itemModelJson, UTF_8)
            }
            emitted += modelPath to itemModelJson
        }
        return emitted
    }

    private fun resolveClassExprFqn(cu: CompilationUnit, expr: ClassExpr): String {
        val t = expr.type
        if (t is com.github.javaparser.ast.type.ClassOrInterfaceType) {
            return Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, t)
        }
        return t.asString()
    }

    private fun isStaticPortableExpr(cu: CompilationUnit, expr: Expression): Boolean {
        val e = if (expr is com.github.javaparser.ast.expr.EnclosedExpr) expr.inner else expr
        return when (e) {
            is com.github.javaparser.ast.expr.LiteralExpr -> true
            is com.github.javaparser.ast.expr.UnaryExpr -> isStaticPortableExpr(cu, e.expression)
            is ObjectCreationExpr -> !e.anonymousClassBody.isPresent && e.arguments.all { isStaticPortableExpr(cu, it) }
            is com.github.javaparser.ast.expr.NameExpr -> {
                val n = e.nameAsString
                cu.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)
                    .any { it.isStatic && it.variables.any { v -> v.nameAsString == n } }
            }
            is FieldAccessExpr -> isStaticPortableExpr(cu, e.scope) ||
                e.scope.toString().firstOrNull()?.isUpperCase() == true
            else -> false
        }
    }

    private fun normalizeResourceLocationExpr(
        cu: CompilationUnit,
        expr: Expression,
        defaultModId: String = "minecraft",
        registrarFqn: String? = null,
    ): String {
        val unwrapped = generateSequence(expr) { (it as? com.github.javaparser.ast.expr.EnclosedExpr)?.inner }.last()
        val raw = unwrapped.toString()
        val rlPrefix = when {
            raw.startsWith("new ResourceLocation(") -> "new ResourceLocation"
            raw.startsWith("new net.minecraft.util.ResourceLocation(") -> "new net.minecraft.util.ResourceLocation"
            else -> null
        }
        if (rlPrefix != null) {
            val argsText = qualifyArgsIfLocal(cu, raw.removePrefix(rlPrefix))
            return if (registrarFqn != null) "$registrarFqn.safeRl$argsText" else "new net.minecraft.util.ResourceLocation$argsText"
        }
        if (expr is MethodCallExpr && !expr.scope.isPresent) {
            val isLocalStatic = cu.findAll(com.github.javaparser.ast.body.MethodDeclaration::class.java)
                .any { it.isStatic && it.nameAsString == expr.nameAsString && it.parameters.size == expr.arguments.size }
            if (isLocalStatic) {
                val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
                val primary = cu.types.firstOrNull { it.isPublic }?.nameAsString ?: cu.types.firstOrNull()?.nameAsString
                val owner = if (primary == null) "" else if (pkg.isEmpty()) primary else "$pkg.$primary"
                if (owner.isNotEmpty()) {
                    return "$owner.${expr.nameAsString}(${expr.arguments.joinToString(", ")})"
                }
            }
        }
        if (expr.isStringLiteralExpr) {
            val rawVal = expr.asStringLiteralExpr().value
            fun sanitizeSeg(s: String, allowSlash: Boolean): String {
                val pat = if (allowSlash) Regex("[^a-z0-9/._-]") else Regex("[^a-z0-9._-]")
                return s.lowercase(java.util.Locale.ROOT).replace(pat, "_").ifEmpty { "unknown" }
            }
            val colon = rawVal.indexOf(':')
            return if (colon >= 0) {
                val ns = sanitizeSeg(rawVal.substring(0, colon), allowSlash = false)
                val path = sanitizeSeg(rawVal.substring(colon + 1), allowSlash = true)
                "new net.minecraft.util.ResourceLocation(\"$ns\", \"$path\")"
            } else {
                val ns = sanitizeSeg(defaultModId, allowSlash = false)
                val path = sanitizeSeg(rawVal, allowSlash = true)
                "new net.minecraft.util.ResourceLocation(\"$ns\", \"$path\")"
            }
        }
        return raw
    }

    private fun qualifyArgsIfLocal(cu: CompilationUnit, parenArgs: String): String {
        var result = parenArgs
        for (imp in cu.imports.filter { !it.isStatic && !it.isAsterisk }) {
            val simple = imp.name.identifier
            result = result.replace(Regex("""(?<![\w.])${Regex.escape(simple)}\."""), "${imp.nameAsString}.")
        }
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val primary = cu.types.firstOrNull { it.isPublic }?.nameAsString
            ?: cu.types.firstOrNull()?.nameAsString
            ?: return result
        val owner = if (pkg.isEmpty()) primary else "$pkg.$primary"
        val modIdField = cu.findAll(com.github.javaparser.ast.body.FieldDeclaration::class.java)
            .filter { it.isStatic }
            .flatMap { it.variables }
            .firstOrNull { it.nameAsString == "MOD_ID" || it.nameAsString == "MODID" }
            ?.nameAsString ?: return result
        return result.replace(Regex("""(?<![\w.])$modIdField(?![\w.])"""), "$owner.$modIdField")
    }

    private fun inferClassification(superFqn: String?, isLiving: Boolean = true): String = when {
        !isLiving -> "MISC"
        superFqn == null -> "CREATURE"
        "Mob" in superFqn || "Monster" in superFqn || "Flying" in superFqn -> "MONSTER"
        "Water" in superFqn || "Squid" in superFqn -> "WATER_CREATURE"
        "Ambient" in superFqn || "Bat" in superFqn -> "AMBIENT"
        else -> "CREATURE"
    }
}
