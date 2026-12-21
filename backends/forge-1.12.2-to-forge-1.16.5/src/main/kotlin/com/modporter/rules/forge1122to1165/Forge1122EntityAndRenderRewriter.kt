package com.modporter.rules.forge1122to1165

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Modifier
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.NodeList
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.FieldDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.body.VariableDeclarator
import com.github.javaparser.ast.expr.AssignExpr
import com.github.javaparser.ast.expr.BooleanLiteralExpr
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.ThisExpr
import com.github.javaparser.ast.stmt.BlockStmt
import com.github.javaparser.ast.stmt.ExplicitConstructorInvocationStmt
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.stmt.ReturnStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.PrimitiveType

/**
 * Rewrites 1.12.2 Entity, AI Goals, EntityModel (`ModelBase`), MobRenderer (`RenderLiving`),
 * TileEntityRenderer (`TileEntitySpecialRenderer`), and Particle subclasses to 1.16.5
 * (`snapshot_20210309-1.16.5`) API contracts.
 */
internal object Forge1122EntityAndRenderRewriter {

    private val attributeMap = mapOf(
        "MAX_HEALTH" to "net.minecraft.entity.ai.attributes.Attributes.MAX_HEALTH",
        "FOLLOW_RANGE" to "net.minecraft.entity.ai.attributes.Attributes.FOLLOW_RANGE",
        "KNOCKBACK_RESISTANCE" to "net.minecraft.entity.ai.attributes.Attributes.KNOCKBACK_RESISTANCE",
        "MOVEMENT_SPEED" to "net.minecraft.entity.ai.attributes.Attributes.MOVEMENT_SPEED",
        "FLYING_SPEED" to "net.minecraft.entity.ai.attributes.Attributes.FLYING_SPEED",
        "ATTACK_DAMAGE" to "net.minecraft.entity.ai.attributes.Attributes.ATTACK_DAMAGE",
        "ATTACK_SPEED" to "net.minecraft.entity.ai.attributes.Attributes.ATTACK_SPEED",
        "ARMOR" to "net.minecraft.entity.ai.attributes.Attributes.ARMOR",
        "ARMOR_TOUGHNESS" to "net.minecraft.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS",
        "LUCK" to "net.minecraft.entity.ai.attributes.Attributes.LUCK",
    )

    private val glStateFactorTypes = setOf("SourceFactor", "DestFactor")

    internal val glResourceMethodNames = setOf(
        "glCreateProgram", "glCreateShader", "glLinkProgram", "glCompileShader",
        "glShaderSource", "glUseProgram", "glDeleteProgram", "glDeleteShader",
        "glGenBuffers", "glDeleteBuffers", "glGenBuffersARB",
        "glGenVertexArrays", "glDeleteVertexArrays",
        "glGenFramebuffers", "glDeleteFramebuffers", "glGenFramebuffersEXT",
        "glGenRenderbuffers",
        "glGenLists", "glNewList", "glDeleteLists",
        "glGenTextures", "glDeleteTextures",
        "glCreateProgramObjectARB", "glCreateShaderObjectARB",
    )

    internal val fallbackVanillaAttributeFactories = mapOf(
        "net.minecraft.entity.LivingEntity" to "registerAttributes",
        "net.minecraft.entity.MobEntity" to "func_233666_p_",
        "net.minecraft.entity.monster.MonsterEntity" to "func_234295_eP_",
        "net.minecraft.entity.monster.ZombieEntity" to "func_234342_eQ_",
        "net.minecraft.entity.monster.AbstractSkeletonEntity" to "registerAttributes",
        "net.minecraft.entity.monster.SpiderEntity" to "func_234305_eI_",
        "net.minecraft.entity.monster.CreeperEntity" to "registerAttributes",
        "net.minecraft.entity.monster.EndermanEntity" to "func_234287_m_",
        "net.minecraft.entity.monster.BlazeEntity" to "registerAttributes",
        "net.minecraft.entity.monster.GhastEntity" to "func_234290_eH_",
        "net.minecraft.entity.monster.VexEntity" to "registerAttributes",
        "net.minecraft.entity.monster.WitchEntity" to "func_234323_eI_",
        "net.minecraft.entity.passive.ParrotEntity" to "func_234213_eS_",
        "net.minecraft.entity.passive.BatEntity" to "func_234175_m_",
        "net.minecraft.entity.passive.BeeEntity" to "func_234182_eX_",
        "net.minecraft.entity.passive.WolfEntity" to "registerAttributes",
        "net.minecraft.entity.passive.CatEntity" to "func_234184_eY_",
        "net.minecraft.entity.passive.OcelotEntity" to "func_234201_eI_",
        "net.minecraft.entity.passive.ChickenEntity" to "func_234187_eI_",
        "net.minecraft.entity.passive.CowEntity" to "registerAttributes",
        "net.minecraft.entity.passive.PigEntity" to "func_234215_eI_",
        "net.minecraft.entity.passive.SheepEntity" to "registerAttributes",
        "net.minecraft.entity.passive.RabbitEntity" to "func_234224_eJ_",
        "net.minecraft.entity.passive.SquidEntity" to "func_234227_m_",
        "net.minecraft.entity.passive.IronGolemEntity" to "func_234200_m_",
        "net.minecraft.entity.passive.SnowGolemEntity" to "func_234226_m_",
        "net.minecraft.entity.passive.horse.AbstractHorseEntity" to "func_234237_fg_",
        "net.minecraft.entity.passive.horse.AbstractChestedHorseEntity" to "func_234234_eJ_",
        "net.minecraft.entity.passive.horse.LlamaEntity" to "func_234244_fu_",
        "net.minecraft.entity.passive.fish.AbstractFishEntity" to "func_234176_m_",
        "net.minecraft.entity.merchant.villager.VillagerEntity" to "registerAttributes",
        "net.minecraft.entity.player.PlayerEntity" to "func_234570_el_",
    )

    internal fun resolveVanillaAttributeFactoryExpr(superFqn: String?, sdkContext: Forge1122SdkContext?): String {
        if (superFqn.isNullOrBlank()) return "net.minecraft.entity.MobEntity.func_233666_p_()"
        val targetFqn = Forge1122TypeAndMemberMap.fqnRenames[superFqn] ?: superFqn
        if (sdkContext != null) {
            val member = sdkContext.targetIndex.findStaticZeroArgMethodReturning(
                targetFqn,
                "Lnet/minecraft/entity/ai/attributes/AttributeModifierMap\$MutableAttribute;",
            )
            if (member != null) {
                return "${member.owner.replace('$', '.')}.${member.name}()"
            }
        }
        val methodName = fallbackVanillaAttributeFactories[targetFqn]
        if (methodName != null) {
            return "$targetFqn.$methodName()"
        }
        return "net.minecraft.entity.MobEntity.func_233666_p_()"
    }

    fun rewriteUnit(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
        projectEntityFqns: Set<String> = emptySet(),
        metadata: Forge1122ModMetadata? = null,
        hasRegistrar: Boolean = false,
        projectParticleFqns: Set<String> = emptySet(),
        spriteRenderedEntitySimpleNames: Set<String> = emptySet(),
        projectTesrFqns: Set<String> = emptySet(),
        projectRendererFqns: Set<String> = emptySet(),
        projectLayerRendererFqns: Set<String> = emptySet(),
        projectPartEntityFqns: Set<String> = emptySet(),
        projectModelFqns: Set<String> = emptySet(),
        projectModelRendererFqns: Set<String> = emptySet(),
        projectBipedModelFqns: Set<String> = emptySet(),
        projectGoalFqns: Set<String> = emptySet(),
        projectEffectFqns: Set<String> = emptySet(),
        projectPathNavigatorFqns: Set<String> = emptySet(),
        projectMoveControllerFqns: Set<String> = emptySet(),
        projectTargetGoalFqns: Set<String> = emptySet(),
        projectThrowableFqns: Set<String> = emptySet(),
        projectEntityGetTypeFqns: Set<String> = emptySet(),
        projectFieldTypeFqns: Map<String, String> = emptyMap(),
        projectInterfaces: Map<String, ClassOrInterfaceDeclaration> = emptyMap(),
        projectUsesIsNonBoss: Boolean = false,
        projectAttrEntityFqns: Set<String> = emptySet(),
        projectEntitySupers: Map<String, String> = emptyMap(),
        projectInitialSpawnEntityFqns: Set<String> = emptySet(),
        projectGlResourceClasses: Set<String> = emptySet(),
        projectQuadrupedModelFqns: Set<String> = emptySet(),
        projectNodeProcessorFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val localPkg = metadata?.let { Forge1122ConfigAndLegacyFmlRewriter.helperPackage(it) } ?: pkgOfOrEmpty(cu)
        val modelCompatPkg = sdkContext?.bridgePackage("ModporterLegacyModels", localPkg) ?: localPkg
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val entityClassNames = HashSet<String>()
        val particleClassNames = HashSet<String>()

        for (cls in cu.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (cls.isInterface) continue
            val clsFqn = cls.fullyQualifiedName.orElse(if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}")
            val superNames = cls.extendedTypes.map { ext -> Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext) }
            when {
                clsFqn in projectEntityFqns || isEntitySubclass(superNames, sdkContext) -> {
                    entityClassNames += cls.nameAsString
                    val isPlayer = isPlayerSubclass(superNames, sdkContext)
                    val isPart = clsFqn in projectPartEntityFqns || superNames.any {
                        it in setOf(
                            "net.minecraft.entity.MultiPartEntityPart",
                            "ModporterLegacyWorldCompat.MultiPartEntityPart",
                            "net.minecraftforge.entity.PartEntity",
                            "MultiPartEntityPart",
                            "PartEntity",
                        ) || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.entity.MultiPartEntityPart") == true
                    }
                    val needsIRendersAsItem = cls.nameAsString in spriteRenderedEntitySimpleNames
                    val isThrowableSubclass = clsFqn in projectThrowableFqns || superNames.any {
                        it in setOf(
                            "net.minecraft.entity.projectile.EntityThrowable",
                            "net.minecraft.entity.projectile.ThrowableEntity",
                            "net.minecraft.entity.projectile.AbstractArrowEntity",
                            "net.minecraft.entity.projectile.ProjectileEntity",
                            "net.minecraft.entity.projectile.DamagingProjectileEntity",
                        )
                    }
                    if (rewriteEntityClass(cu, cls, sdkContext, skipTypeRegistration = isPlayer || isPart, needsIRendersAsItem = needsIRendersAsItem, projectEntityFqns = projectEntityFqns, projectInterfaces = projectInterfaces, projectUsesIsNonBoss = projectUsesIsNonBoss, isThrowableSubclass = isThrowableSubclass, projectEntityGetTypeFqns = projectEntityGetTypeFqns, projectAttrEntityFqns = projectAttrEntityFqns, projectEntitySupers = projectEntitySupers, projectInitialSpawnEntityFqns = projectInitialSpawnEntityFqns, projectGoalFqns = projectGoalFqns, projectFieldTypeFqns = projectFieldTypeFqns, projectPartEntityFqns = projectPartEntityFqns)) changed = true
                }
                isParticleSubclass(superNames, sdkContext) || clsFqn in projectParticleFqns -> {
                    particleClassNames += cls.nameAsString
                    if (rewriteParticleClass(cu, cls)) changed = true
                }
                superNames.any { it.substringAfterLast('.') in setOf("RenderSnowball", "SpriteRenderer") } -> {
                    for (m in cls.methods) {
                        if (m.nameAsString == "getStackToRender" && m.annotations.removeIf { it.nameAsString == "Override" }) {
                            changed = true
                        }
                    }
                    for (sup in cls.findAll(ExplicitConstructorInvocationStmt::class.java).toList()) {
                        if (!sup.isThis && sup.arguments.size == 3 && !sup.getArgument(1).toString().endsWith("F")) {
                            sup.arguments.removeAt(1)
                            changed = true
                        }
                    }
                }
                superNames.any { it.substringAfterLast('.') == "MouseHelper" } -> {
                    for (m in cls.methods) {
                        if (m.nameAsString == "mouseXYChange" && m.annotations.removeIf { it.nameAsString == "Override" }) {
                            changed = true
                        }
                    }
                }
                isAvoidGoalSubclass(superNames, sdkContext) -> {
                    if (rewriteAvoidGoalClass(cls)) changed = true
                    if (rewriteGoalClass(cls, isTargetGoal = clsFqn in projectTargetGoalFqns || superNames.any { it.substringAfterLast('.') in setOf("EntityAITarget", "TargetGoal", "EntityAINearestAttackableTarget", "NearestAttackableTargetGoal", "EntityAIHurtByTarget", "HurtByTargetGoal", "EntityAIOwnerHurtByTarget", "OwnerHurtByTargetGoal", "EntityAIOwnerHurtTarget", "OwnerHurtTargetGoal") })) changed = true
                }
                isGoalSubclass(superNames, sdkContext) || clsFqn in projectGoalFqns -> {
                    if (rewriteGoalClass(cls, isTargetGoal = clsFqn in projectTargetGoalFqns || superNames.any { it.substringAfterLast('.') in setOf("EntityAITarget", "TargetGoal", "EntityAINearestAttackableTarget", "NearestAttackableTargetGoal", "EntityAIHurtByTarget", "HurtByTargetGoal", "EntityAIOwnerHurtByTarget", "OwnerHurtByTargetGoal", "EntityAIOwnerHurtTarget", "OwnerHurtTargetGoal") })) changed = true
                }
                clsFqn in projectMoveControllerFqns || superNames.any { it.substringAfterLast('.') in setOf("EntityMoveHelper", "MovementController") } -> {
                    if (rewriteMovementControllerClass(cls)) changed = true
                }
                superNames.any { it.substringAfterLast('.') in setOf("EntityLookHelper", "LookController") } -> {
                    if (rewriteMovementControllerMembers(cls.members)) changed = true
                    for (m in cls.methods) {
                        if (m.nameAsString == "onUpdateLook" && m.parameters.isEmpty()) {
                            m.setName("tick")
                            m.findAll(MethodCallExpr::class.java)
                                .filter { it.nameAsString == "onUpdateLook" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                                .forEach { it.setName("tick") }
                            changed = true
                        }
                    }
                }
                isModelBaseSubclass(superNames, sdkContext) || clsFqn in projectModelFqns -> {
                    if (rewriteEntityModelClass(cu, cls, projectModelFqns, projectBipedModelFqns, modelCompatPkg, projectModelRendererFqns, sdkContext)) changed = true
                }
                superNames.any { it in setOf("net.minecraft.client.model.ModelRenderer", "net.minecraft.client.renderer.model.ModelRenderer", "ModelRenderer") ||
                    it.endsWith("ModelRenderer") } -> {
                    if (rewriteModelRendererSubclass(cu, cls, modelCompatPkg, isDirectModelRendererSuper = superNames.any {
                            it in setOf("net.minecraft.client.model.ModelRenderer", "net.minecraft.client.renderer.model.ModelRenderer", "ModelRenderer")
                        })) changed = true
                }
                isRendererSubclass(superNames, sdkContext) || clsFqn in projectRendererFqns -> {
                    if (rewriteRendererClass(cu, cls, projectLayerRendererFqns, modelCompatPkg, sdkContext, projectEntityFqns, projectEntitySupers)) changed = true
                }
                isTesrSubclass(superNames, sdkContext) || clsFqn in projectTesrFqns -> {
                    if (rewriteTileEntityRendererClass(cu, cls)) changed = true
                }
            }
            val iRenderExt = cls.extendedTypes.firstOrNull {
                it.nameAsString == "IRenderHandler" || it.nameWithScope == "net.minecraftforge.client.IRenderHandler"
            }
            if (iRenderExt != null) {
                cls.extendedTypes.remove(iRenderExt)
                if (cls.implementedTypes.none { it.nameAsString == "IRenderHandler" || it.nameWithScope == "net.minecraftforge.client.IRenderHandler" }) {
                    cls.implementedTypes.add(iRenderExt.clone())
                }
                for (m in cls.methods) {
                    if (m.nameAsString == "render" && m.parameters.size == 3) {
                        val p0 = m.getParameter(0).clone()
                        val p1 = m.getParameter(1).clone()
                        val p2 = m.getParameter(2).clone()
                        m.parameters.clear()
                        m.addParameter("int", "modporterTicks")
                        m.addParameter(p0)
                        m.addParameter(p1)
                        m.addParameter(p2)
                    }
                }
                changed = true
            }
            if (modelCompatPkg.isNotEmpty()) {
                val fontExt = cls.extendedTypes.firstOrNull {
                    it.nameAsString == "FontRenderer" || it.nameWithScope == "net.minecraft.client.gui.FontRenderer"
                }
                val hasLegacyFontCtorOrHook = cls.constructors.any { ctor ->
                    ctor.body.statements.firstOrNull()?.let { it as? ExplicitConstructorInvocationStmt }
                        ?.let { !it.isThis && it.arguments.size == 4 } == true
                } || cls.methods.any { it.nameAsString == "renderUnicodeChar" }
                if (fontExt != null && hasLegacyFontCtorOrHook) {
                    fontExt.replace(StaticJavaParser.parseClassOrInterfaceType("$modelCompatPkg.ModporterLegacyModels.LegacyFontRenderer"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
            }
            if (clsFqn in projectPathNavigatorFqns || superNames.any {
                    it in setOf(
                        "net.minecraft.pathfinding.PathNavigate",
                        "net.minecraft.pathfinding.PathNavigator",
                        "net.minecraft.pathfinding.PathNavigateGround",
                        "net.minecraft.pathfinding.GroundPathNavigator",
                        "PathNavigate",
                        "PathNavigator",
                    )
                }
            ) {
                if (rewritePathNavigatorClass(cls)) changed = true
            }
            if (clsFqn in projectNodeProcessorFqns || superNames.any {
                    it.substringAfterLast('.') in setOf("NodeProcessor", "WalkNodeProcessor", "FlyNodeProcessor", "SwimNodeProcessor") ||
                        it in projectNodeProcessorFqns
                }
            ) {
                if (rewriteNodeProcessorClass(cls, superNames)) changed = true
            }
            if (clsFqn in projectEffectFqns || superNames.any {
                    it in setOf("net.minecraft.potion.Potion", "net.minecraft.potion.Effect", "Potion", "Effect")
                }
            ) {
                if (rewriteEffectClass(cls)) changed = true
            }
            if (cls.implementedTypes.any { it.nameAsString in setOf("IParticleFactory") || it.nameWithScope == "net.minecraft.client.particle.IParticleFactory" }) {
                if (rewriteParticleFactoryClass(cls, modelCompatPkg)) changed = true
            }
            if (cls.implementedTypes.any { it.nameAsString == "LayerRenderer" || it.nameWithScope == "net.minecraft.client.renderer.entity.layers.LayerRenderer" }) {
                if (rewriteLayerRendererClass(cls)) changed = true
                for (c in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (c.nameAsString == "bindTexture" && c.arguments.size == 1 && c.scope.isPresent) {
                        val tail = c.scope.get().toString().substringAfterLast('.')
                        val declFqn = c.scope.get().let { sc ->
                            val enc = c.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            findDeclaredVarType(c, enc, sc)?.asString()?.substringBefore('<')
                        }
                        if ("render" in tail.lowercase() ||
                            declFqn?.substringAfterLast('.') in setOf("LivingRenderer", "MobRenderer", "EntityRenderer", "RenderLiving", "RenderLivingBase", "Render") ||
                            declFqn in projectRendererFqns
                        ) {
                            c.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getTextureManager().bindTexture(${c.getArgument(0)})"))
                            changed = true
                        }
                    }
                }
            } else if (clsFqn in projectLayerRendererFqns) {
                for (method in cls.methods) {
                    if (method.nameAsString in setOf("doRenderLayer", "shouldCombineTextures")) {
                        if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    }
                }
                for (c in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (c.nameAsString == "bindTexture" && c.arguments.size == 1 && c.scope.isPresent) {
                        val tail = c.scope.get().toString().substringAfterLast('.')
                        val declFqn = c.scope.get().let { sc ->
                            val enc = c.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                            findDeclaredVarType(c, enc, sc)?.asString()?.substringBefore('<')
                        }
                        if ("render" in tail.lowercase() ||
                            declFqn?.substringAfterLast('.') in setOf("LivingRenderer", "MobRenderer", "EntityRenderer", "RenderLiving", "RenderLivingBase", "Render") ||
                            declFqn in projectRendererFqns
                        ) {
                            c.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getTextureManager().bindTexture(${c.getArgument(0)})"))
                            changed = true
                        }
                    }
                }
            }
            if (guardOffThreadGlResourceMethods(cu, cls, projectGlResourceClasses)) changed = true
        }
        // Rewrite anonymous EntityModel & PartEntity & PathNavigator subclasses
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (!oce.anonymousClassBody.isPresent) continue
            if (oce.type.nameAsString in setOf("ModelBase", "EntityModel")) {
                if (rewriteAnonymousEntityModel(oce)) changed = true
            } else if (oce.type.nameAsString in setOf("Particle", "SpriteTexturedParticle") ||
                Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, oce.type) in projectParticleFqns ||
                projectParticleFqns.any { it.substringAfterLast('.') == oce.type.nameAsString }
            ) {
                for (m in oce.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()) {
                    if (m.nameAsString == "onUpdate" && m.parameters.isEmpty()) {
                        m.setName("tick")
                        m.findAll(MethodCallExpr::class.java)
                            .filter { it.nameAsString == "onUpdate" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                            .forEach { it.setName("tick") }
                        changed = true
                    }
                }
            } else if (oce.type.nameAsString in setOf("PartEntity", "MultiPartEntityPart") ||
                Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, oce.type) in projectPartEntityFqns ||
                projectPartEntityFqns.any { it.substringAfterLast('.') == oce.type.nameAsString }
            ) {
                for (m in oce.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()) {
                    if (upgradeProcessInitialInteractMethod(cu, m, sdkContext, projectEntityFqns + projectPartEntityFqns, projectFieldTypeFqns)) changed = true
                }
            } else if (oce.type.nameAsString in setOf("EntityMoveHelper", "MovementController", "EntityLookHelper", "LookController") ||
                Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, oce.type) in projectMoveControllerFqns ||
                projectMoveControllerFqns.any { it.substringAfterLast('.') == oce.type.nameAsString }
            ) {
                if (rewriteMovementControllerMembers(oce.anonymousClassBody.get())) changed = true
                if (oce.type.nameAsString in setOf("EntityLookHelper", "LookController")) {
                    for (m in oce.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()) {
                        if (m.nameAsString == "onUpdateLook" && m.parameters.isEmpty()) {
                            m.setName("tick")
                            m.findAll(MethodCallExpr::class.java)
                                .filter { it.nameAsString == "onUpdateLook" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                                .forEach { it.setName("tick") }
                            changed = true
                        }
                    }
                }
            } else if (oce.type.nameAsString in setOf(
                    "EntityAIBase", "Goal", "EntityAIMoveToBlock", "MoveToBlockGoal",
                    "EntityAITarget", "TargetGoal", "EntityAIAttackMelee", "MeleeAttackGoal",
                    "EntityAINearestAttackableTarget", "NearestAttackableTargetGoal",
                ) ||
                Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, oce.type) in projectGoalFqns ||
                projectGoalFqns.any { it.substringAfterLast('.') == oce.type.nameAsString }
            ) {
                val isTargetAnon = oce.type.nameAsString in setOf("EntityAITarget", "TargetGoal", "EntityAINearestAttackableTarget", "NearestAttackableTargetGoal")
                if (rewriteGoalMembers(oce.anonymousClassBody.get(), oce.type.nameAsString, isTargetAnon)) changed = true
            } else if (oce.type.nameAsString in setOf("NodeProcessor", "WalkNodeProcessor", "FlyNodeProcessor", "SwimNodeProcessor") ||
                Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, oce.type) in projectNodeProcessorFqns ||
                projectNodeProcessorFqns.any { it.substringAfterLast('.') == oce.type.nameAsString }
            ) {
                val superSimple = if (oce.type.nameAsString == "NodeProcessor") "NodeProcessor" else "WalkNodeProcessor"
                if (rewriteNodeProcessorMembers(superSimple, oce.anonymousClassBody.get())) changed = true
            } else if (oce.type.nameAsString in setOf(
                    "PathNavigate", "PathNavigator", "PathNavigateGround", "GroundPathNavigator",
                    "PathNavigateFlying", "FlyingPathNavigator", "PathNavigateSwimmer", "SwimmerPathNavigator",
                ) ||
                Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, oce.type) in projectPathNavigatorFqns ||
                projectPathNavigatorFqns.any { it.substringAfterLast('.') == oce.type.nameAsString }
            ) {
                for (m in oce.anonymousClassBody.get().filterIsInstance<MethodDeclaration>()) {
                    when (m.nameAsString) {
                        "getPathSearchRange", "canNavigate", "isDirectPathBetweenPoints", "getPathToEntityLiving" -> {
                            if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                        }
                        "getPathToPos" -> if (m.parameters.size == 1) {
                            if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                        }
                    }
                }
            }
        }

        if (rewriteProjectWideEntityAndGlNodes(cu, sdkContext, projectEntityFqns + projectPartEntityFqns, metadata, hasRegistrar, projectFieldTypeFqns, projectModelFqns, modelCompatPkg, projectEntityGetTypeFqns, projectLayerRendererFqns, projectQuadrupedModelFqns)) changed = true

        // If Particle subclasses exist in project or created here with World param, ensure ClientWorld cast
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString in setOf("RenderSnowball", "SpriteRenderer") && oce.arguments.size == 3) {
                val a0 = oce.getArgument(0).clone()
                val a2 = oce.getArgument(2).clone()
                oce.setArguments(NodeList(a0, a2))
                changed = true
                continue
            }
            if (oce.type.nameAsString in setOf("EntityAIFollowOwner", "EntityAIFollowOwnerFlying", "FollowOwnerGoal") && oce.arguments.size == 4) {
                oce.addArgument("false")
                changed = true
                continue
            }
            if (oce.type.nameAsString in setOf("EntityFlyHelper", "FlyingMovementController") && oce.arguments.size == 1) {
                oce.addArgument("20")
                oce.addArgument("false")
                changed = true
                continue
            }
            val typeSimple = oce.type.nameAsString
            val resolvedSuper = runCatching {
                sdkContext?.sourceIndex?.isSubtype(
                    oce.type.resolve().asReferenceType().qualifiedName,
                    "net.minecraft.client.particle.Particle",
                ) == true
            }.getOrDefault(false)
            val isParticleCtor = typeSimple in particleClassNames ||
                projectParticleFqns.any { it.substringAfterLast('.') == typeSimple } ||
                typeSimple.endsWith("FX") ||
                typeSimple.startsWith("FX") ||
                resolvedSuper
            if (isParticleCtor && oce.arguments.size >= 4) {
                val first = oce.getArgument(0)
                val firstType = runCatching { first.calculateResolvedType().describe() }.getOrNull()
                if (firstType == null || firstType == "net.minecraft.world.World") {
                    if ("ClientWorld" !in first.toString()) {
                        oce.setArgument(0, StaticJavaParser.parseExpression("((net.minecraft.client.world.ClientWorld) $first)"))
                        changed = true
                    }
                }
            }
        }

        return changed
    }

    internal val knownEntityBaseClasses = setOf(
        "net.minecraft.entity.Entity",
        "net.minecraft.entity.EntityLivingBase",
        "net.minecraft.entity.LivingEntity",
        "net.minecraft.entity.EntityLiving",
        "net.minecraft.entity.MobEntity",
        "net.minecraft.entity.player.EntityPlayer",
        "net.minecraft.entity.player.EntityPlayerMP",
        "net.minecraft.entity.player.PlayerEntity",
        "net.minecraft.entity.player.ServerPlayerEntity",
        "net.minecraft.client.entity.AbstractClientPlayer",
        "net.minecraft.client.entity.EntityPlayerSP",
        "net.minecraft.client.entity.EntityOtherPlayerMP",
        "net.minecraft.client.entity.player.AbstractClientPlayerEntity",
        "net.minecraft.client.entity.player.ClientPlayerEntity",
        "net.minecraft.client.entity.player.RemoteClientPlayerEntity",
        "net.minecraft.entity.EntityCreature",
        "net.minecraft.entity.CreatureEntity",
        "net.minecraft.entity.EntityAgeable",
        "net.minecraft.entity.AgeableEntity",
        "net.minecraft.entity.passive.EntityAnimal",
        "net.minecraft.entity.passive.AnimalEntity",
        "net.minecraft.entity.passive.EntityTameable",
        "net.minecraft.entity.passive.TameableEntity",
        "net.minecraft.entity.passive.EntityAmbientCreature",
        "net.minecraft.entity.passive.AmbientEntity",
        "net.minecraft.entity.passive.EntityWaterMob",
        "net.minecraft.entity.passive.WaterMobEntity",
        "net.minecraft.entity.monster.EntityMob",
        "net.minecraft.entity.monster.MonsterEntity",
        "net.minecraft.entity.EntityFlying",
        "net.minecraft.entity.FlyingEntity",
        "net.minecraft.entity.projectile.EntityThrowable",
        "net.minecraft.entity.projectile.ThrowableEntity",
        "net.minecraft.entity.projectile.EntityArrow",
        "net.minecraft.entity.projectile.AbstractArrowEntity",
        "net.minecraft.entity.projectile.EntityFireball",
        "net.minecraft.entity.projectile.DamagingProjectileEntity",
        "net.minecraft.entity.EntityAreaEffectCloud",
        "net.minecraft.entity.AreaEffectCloudEntity",
        "net.minecraft.entity.passive.AbstractHorse",
        "net.minecraft.entity.passive.horse.AbstractHorseEntity",
        "net.minecraft.entity.passive.EntityHorse",
        "net.minecraft.entity.passive.horse.HorseEntity",
        "net.minecraft.entity.item.EntityPainting",
        "net.minecraft.entity.item.PaintingEntity",
        "net.minecraft.entity.item.EntityItemFrame",
        "net.minecraft.entity.item.ItemFrameEntity",
        "net.minecraft.entity.item.EntityTNTPrimed",
        "net.minecraft.entity.item.TNTEntity",
        "net.minecraft.entity.EntityHanging",
        "net.minecraft.entity.item.HangingEntity",
        "net.minecraft.entity.monster.EntityShulker",
        "net.minecraft.entity.monster.ShulkerEntity",
        "net.minecraft.entity.passive.EntityParrot",
        "net.minecraft.entity.passive.ParrotEntity",
        "net.minecraft.entity.projectile.EntityEvokerFangs",
        "net.minecraft.entity.projectile.EvokerFangsEntity",
        "net.minecraft.entity.projectile.EntityPotion",
        "net.minecraft.entity.projectile.PotionEntity",
        "net.minecraft.entity.projectile.EntitySpectralArrow",
        "net.minecraft.entity.projectile.SpectralArrowEntity",
        "net.minecraft.entity.projectile.EntityLargeFireball",
        "net.minecraft.entity.projectile.FireballEntity",
        "net.minecraft.entity.projectile.EntitySmallFireball",
        "net.minecraft.entity.projectile.SmallFireballEntity",
        "net.minecraft.entity.effect.EntityLightningBolt",
        "net.minecraft.entity.effect.LightningBoltEntity",
        "net.minecraft.entity.MultiPartEntityPart",
        "ModporterLegacyWorldCompat.MultiPartEntityPart",
        "net.minecraftforge.entity.PartEntity",
    )

    internal val knownMobBaseClasses = setOf(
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
        "net.minecraft.entity.passive.EntityAmbientCreature",
        "net.minecraft.entity.passive.AmbientEntity",
        "net.minecraft.entity.passive.EntityWaterMob",
        "net.minecraft.entity.passive.WaterMobEntity",
        "net.minecraft.entity.monster.EntityMob",
        "net.minecraft.entity.monster.MonsterEntity",
        "net.minecraft.entity.EntityFlying",
        "net.minecraft.entity.FlyingEntity",
        "net.minecraft.entity.passive.AbstractHorse",
        "net.minecraft.entity.passive.horse.AbstractHorseEntity",
        "net.minecraft.entity.passive.EntityHorse",
        "net.minecraft.entity.passive.horse.HorseEntity",
        "net.minecraft.entity.monster.EntityShulker",
        "net.minecraft.entity.monster.ShulkerEntity",
        "net.minecraft.entity.passive.EntityParrot",
        "net.minecraft.entity.passive.ParrotEntity",
        "net.minecraft.entity.monster.EntitySlime",
        "net.minecraft.entity.monster.SlimeEntity",
        "net.minecraft.entity.monster.EntityGhast",
        "net.minecraft.entity.monster.GhastEntity",
        "net.minecraft.entity.monster.EntityGolem",
        "net.minecraft.entity.passive.GolemEntity",
        "net.minecraft.entity.monster.EntityIronGolem",
        "net.minecraft.entity.passive.IronGolemEntity",
        "net.minecraft.entity.monster.EntitySnowman",
        "net.minecraft.entity.passive.SnowGolemEntity",
        "net.minecraft.entity.passive.EntityVillager",
        "net.minecraft.entity.merchant.villager.VillagerEntity",
        "net.minecraft.entity.passive.EntityBat",
        "net.minecraft.entity.passive.BatEntity",
        "net.minecraft.entity.passive.EntitySquid",
        "net.minecraft.entity.passive.SquidEntity",
        "net.minecraft.entity.monster.EntityZombie",
        "net.minecraft.entity.monster.ZombieEntity",
        "net.minecraft.entity.monster.AbstractSkeleton",
        "net.minecraft.entity.monster.AbstractSkeletonEntity",
        "net.minecraft.entity.monster.EntitySpider",
        "net.minecraft.entity.monster.SpiderEntity",
        "net.minecraft.entity.monster.EntityCreeper",
        "net.minecraft.entity.monster.CreeperEntity",
        "net.minecraft.entity.monster.EntityEnderman",
        "net.minecraft.entity.monster.EndermanEntity",
        "net.minecraft.entity.monster.EntityBlaze",
        "net.minecraft.entity.monster.BlazeEntity",
        "net.minecraft.entity.monster.EntityVex",
        "net.minecraft.entity.monster.VexEntity",
        "net.minecraft.entity.monster.EntityWitch",
        "net.minecraft.entity.monster.WitchEntity",
        "net.minecraft.entity.passive.EntityWolf",
        "net.minecraft.entity.passive.WolfEntity",
        "net.minecraft.entity.passive.EntityOcelot",
        "net.minecraft.entity.passive.OcelotEntity",
        "net.minecraft.entity.passive.EntityChicken",
        "net.minecraft.entity.passive.ChickenEntity",
        "net.minecraft.entity.passive.EntityCow",
        "net.minecraft.entity.passive.CowEntity",
        "net.minecraft.entity.passive.EntityPig",
        "net.minecraft.entity.passive.PigEntity",
        "net.minecraft.entity.passive.EntitySheep",
        "net.minecraft.entity.passive.SheepEntity",
        "net.minecraft.entity.passive.EntityRabbit",
        "net.minecraft.entity.passive.RabbitEntity",
    )

    internal fun entityTypeFieldName(cls: ClassOrInterfaceDeclaration): String {
        val hasConflictingTypeField = cls.fields.any { f ->
            f.variables.any { v -> v.nameAsString == "TYPE" } &&
                "EntityType" !in f.elementType.asString() &&
                "TileEntityType" !in f.elementType.asString()
        }
        return if (hasConflictingTypeField) "MODPORTER_TYPE" else "TYPE"
    }

    internal fun isPlayerSubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any { s ->
            s in setOf(
                "net.minecraft.entity.player.EntityPlayer",
                "net.minecraft.entity.player.EntityPlayerMP",
                "net.minecraft.entity.player.PlayerEntity",
                "net.minecraft.entity.player.ServerPlayerEntity",
                "net.minecraft.client.entity.AbstractClientPlayer",
                "net.minecraft.client.entity.EntityPlayerSP",
                "net.minecraft.client.entity.EntityOtherPlayerMP",
                "net.minecraft.client.entity.player.AbstractClientPlayerEntity",
                "net.minecraft.client.entity.player.ClientPlayerEntity",
                "net.minecraft.client.entity.player.RemoteClientPlayerEntity",
                "net.minecraftforge.common.util.FakePlayer",
            ) || sdkContext?.sourceIndex?.isSubtype(s, "net.minecraft.entity.player.EntityPlayer") == true
        }

    internal fun isEntitySubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any { s ->
            if (s.startsWith("net.minecraft.entity.ai.")) return@any false
            if (s.startsWith("net.minecraft.tileentity.") || s.endsWith("TileEntity")) return@any false
            if (s in knownEntityBaseClasses || s == "net.minecraftforge.common.util.FakePlayer") return@any true
            if (sdkContext != null) {
                return@any sdkContext.sourceIndex.isSubtype(s, "net.minecraft.entity.Entity")
            }
            s.endsWith("Entity")
        }

    private fun isParticleSubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any {
            it in setOf(
                "net.minecraft.client.particle.Particle",
                "net.minecraft.client.particle.ParticleBreaking",
                "net.minecraft.client.particle.BreakingParticle",
                "net.minecraft.client.particle.SpriteTexturedParticle",
                "net.minecraft.client.particle.ParticleFlame",
                "net.minecraft.client.particle.FlameParticle",
                "net.minecraft.client.particle.TexturedParticle",
            ) || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.particle.Particle") == true
        }

    private fun isAvoidGoalSubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any {
            it == "net.minecraft.entity.ai.EntityAIAvoidEntity" ||
                it == "net.minecraft.entity.ai.goal.AvoidEntityGoal" ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.entity.ai.EntityAIAvoidEntity") == true
        }

    private fun isGoalSubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any {
            it in setOf(
                "net.minecraft.entity.ai.EntityAIBase",
                "net.minecraft.entity.ai.goal.Goal",
                "net.minecraft.entity.ai.EntityAITarget",
                "net.minecraft.entity.ai.goal.TargetGoal",
                "net.minecraft.entity.ai.EntityAINearestAttackableTarget",
                "net.minecraft.entity.ai.goal.NearestAttackableTargetGoal",
                "net.minecraft.entity.ai.EntityAIWander",
                "net.minecraft.entity.ai.goal.RandomWalkingGoal",
                "net.minecraft.entity.ai.goal.RandomSwimmingGoal",
                "net.minecraft.entity.ai.EntityAIHurtByTarget",
                "net.minecraft.entity.ai.goal.HurtByTargetGoal",
                "net.minecraft.entity.ai.EntityAIOwnerHurtByTarget",
                "net.minecraft.entity.ai.goal.OwnerHurtByTargetGoal",
                "net.minecraft.entity.ai.EntityAIOwnerHurtTarget",
                "net.minecraft.entity.ai.goal.OwnerHurtTargetGoal",
                "net.minecraft.entity.ai.EntityAIFollowOwner",
                "net.minecraft.entity.ai.goal.FollowOwnerGoal",
                "net.minecraft.entity.ai.EntityAIAttackMelee",
                "net.minecraft.entity.ai.goal.MeleeAttackGoal",
                "net.minecraft.entity.ai.EntityAINearestAttackableTarget",
                "net.minecraft.entity.ai.goal.NearestAttackableTargetGoal",
            ) || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.entity.ai.EntityAIBase") == true
        }

    private fun isModelBaseSubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any {
            it in setOf(
                "net.minecraft.client.model.ModelBase",
                "net.minecraft.client.model.ModelQuadruped",
                "net.minecraft.client.model.ModelBiped",
                "net.minecraft.client.model.ModelPlayer",
                "net.minecraft.client.model.ModelChicken",
                "net.minecraft.client.renderer.entity.model.EntityModel",
                "net.minecraft.client.renderer.entity.model.QuadrupedModel",
                "net.minecraft.client.renderer.entity.model.BipedModel",
                "net.minecraft.client.renderer.entity.model.PlayerModel",
                "net.minecraft.client.renderer.entity.model.ChickenModel",
            ) || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.model.ModelBase") == true
        }

    private fun isRendererSubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any {
            it in setOf(
                "net.minecraft.client.renderer.entity.RenderLiving",
                "net.minecraft.client.renderer.entity.RenderLivingBase",
                "net.minecraft.client.renderer.entity.RenderBiped",
                "net.minecraft.client.renderer.entity.MobRenderer",
                "net.minecraft.client.renderer.entity.LivingRenderer",
                "net.minecraft.client.renderer.entity.BipedRenderer",
                "net.minecraft.client.renderer.entity.Render",
                "net.minecraft.client.renderer.entity.RenderEntity",
                "net.minecraft.client.renderer.entity.EntityRenderer",
            ) || sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.renderer.entity.Render") == true
        }

    private fun isTesrSubclass(supers: List<String>, sdkContext: Forge1122SdkContext?): Boolean =
        supers.any {
            it == "net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer" ||
                sdkContext?.sourceIndex?.isSubtype(it, "net.minecraft.client.renderer.tileentity.TileEntitySpecialRenderer") == true
        }

    private fun pkgOfOrEmpty(cu: CompilationUnit): String = cu.packageDeclaration.map { it.nameAsString }.orElse("")

    private fun rewriteModelRendererSubclass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        modelCompatPkg: String,
        isDirectModelRendererSuper: Boolean,
    ): Boolean {
        var changed = false
        for (ctor in cls.constructors) {
            val sup = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: continue
            if (!sup.isThis && sup.arguments.size == 2) {
                val arg1 = sup.getArgument(1)
                val a1Type = runCatching { arg1.calculateResolvedType().describe() }.getOrNull()
                if (arg1.isNullLiteralExpr || arg1.isStringLiteralExpr || a1Type == "java.lang.String" ||
                    arg1.toString() == "name" || arg1.toString() == "boxName"
                ) {
                    sup.arguments.removeAt(1)
                    changed = true
                }
            }
        }
        for (m in cls.methods) {
            val keepRenderOverride = m.nameAsString == "render" && m.parameters.size in setOf(4, 8)
            if (!keepRenderOverride && m.nameAsString in setOf("addBox", "render", "renderWithRotation", "postRender", "setRotationPoint", "setRotationAngles", "setTextureOffset", "setTextureSize")) {
                if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            }
        }
        for (assign in cls.findAll(AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            val t = assign.target
            if (t is FieldAccessExpr && t.nameAsString == "isHidden" && assign.operator == AssignExpr.Operator.ASSIGN) {
                assign.replace(StaticJavaParser.parseExpression("${t.scope}.showModel = !(${assign.value})"))
                changed = true
            } else if (t is NameExpr && t.nameAsString == "isHidden" && assign.operator == AssignExpr.Operator.ASSIGN) {
                assign.replace(StaticJavaParser.parseExpression("this.showModel = !(${assign.value})"))
                changed = true
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "isHidden") continue
            val p = fa.parentNode.orElse(null)
            if (p is AssignExpr && p.target === fa) continue
            fa.replace(StaticJavaParser.parseExpression("(!${fa.scope}.showModel)"))
            changed = true
        }
        for (ne in cls.findAll(NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty || ne.nameAsString != "isHidden") continue
            val p = ne.parentNode.orElse(null)
            if ((p is FieldAccessExpr && p.name === ne) || (p is MethodCallExpr && p.name === ne)) continue
            if (p is AssignExpr && p.target === ne) continue
            ne.replace(StaticJavaParser.parseExpression("(!this.showModel)"))
            changed = true
        }
        if (isDirectModelRendererSuper) {
            for (fName in listOf("offsetX", "offsetY", "offsetZ")) {
                if (cls.fields.none { f -> f.variables.any { it.nameAsString == fName } }) {
                    cls.addField("float", fName, Modifier.Keyword.PUBLIC)
                    changed = true
                }
            }
        }
        if (cls.methods.none { it.nameAsString == "getBoxName" && it.parameters.isEmpty() } &&
            cls.fields.none { f -> f.variables.any { it.nameAsString == "boxName" } } &&
            cls.findAll(NameExpr::class.java).any { it.nameAsString == "boxName" }
        ) {
            cls.addFieldWithInitializer("String", "boxName", StaticJavaParser.parseExpression("\"\""), Modifier.Keyword.PUBLIC)
            changed = true
        }
        if (modelCompatPkg.isNotEmpty()) {
            for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
                if (call.findCompilationUnit().isEmpty) continue
                if (call.nameAsString == "render" && call.arguments.size == 1 && call.scope.isPresent) {
                    val sc = call.scope.get()
                    if (sc is ThisExpr || sc is com.github.javaparser.ast.expr.SuperExpr) continue
                    val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val unwrappedSc = generateSequence(sc) { (it as? com.github.javaparser.ast.expr.EnclosedExpr)?.inner }.last()
                    val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                        ?: findDeclaredVarType(call, cls, sc)?.asString()
                    if (sType?.substringAfterLast('.') == "ModelRenderer" ||
                        (encM != null && unwrappedSc is com.github.javaparser.ast.expr.CastExpr && "ModelRenderer" in unwrappedSc.typeAsString)
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.renderModelPart($sc, ${call.getArgument(0)})"))
                        cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun upgradeProcessInitialInteractMethod(
        cu: CompilationUnit,
        method: MethodDeclaration,
        sdkContext: Forge1122SdkContext?,
        projectEntityFqns: Set<String>,
        projectFieldTypeFqns: Map<String, String>,
    ): Boolean {
        if (method.nameAsString != "processInitialInteract" || method.parameters.size != 2) return false
        method.setType("net.minecraft.util.ActionResultType")
        method.getParameter(0).setType("net.minecraft.entity.player.PlayerEntity")
        method.getParameter(1).setType("net.minecraft.util.Hand")
        for (ret in method.findAll(ReturnStmt::class.java).toList()) {
            val expr = ret.expression.orElse(null) ?: continue
            val eStr = expr.toString()
            when {
                expr is BooleanLiteralExpr && expr.value -> {
                    ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.ActionResultType.SUCCESS"))
                }
                expr is BooleanLiteralExpr && !expr.value -> {
                    ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.ActionResultType.PASS"))
                }
                expr is MethodCallExpr && expr.nameAsString in setOf("processInteract", "processInitialInteract", "getEntityInteractionResult") && (
                    expr.scope.map { it is com.github.javaparser.ast.expr.SuperExpr || it is ThisExpr }.orElse(true) ||
                        runCatching { expr.calculateResolvedType().describe() }.getOrNull() == "net.minecraft.util.ActionResultType" ||
                        expr.scope.map { sc ->
                            isProjectEntityReceiver(cu, sc, expr, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                        }.orElse(false)
                    ) -> {
                    if (expr.nameAsString == "processInteract" && expr.scope.map { it.toString() == "super" }.orElse(false)) {
                        expr.setName("getEntityInteractionResult")
                    }
                }
                "ActionResultType" !in eStr -> {
                    ret.setExpression(StaticJavaParser.parseExpression("(($eStr) ? net.minecraft.util.ActionResultType.SUCCESS : net.minecraft.util.ActionResultType.PASS)"))
                }
            }
        }
        return true
    }

    private fun rewriteEntityClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        sdkContext: Forge1122SdkContext?,
        skipTypeRegistration: Boolean = false,
        needsIRendersAsItem: Boolean = false,
        projectEntityFqns: Set<String> = emptySet(),
        projectInterfaces: Map<String, ClassOrInterfaceDeclaration> = emptyMap(),
        projectUsesIsNonBoss: Boolean = false,
        isThrowableSubclass: Boolean = false,
        projectEntityGetTypeFqns: Set<String> = emptySet(),
        projectAttrEntityFqns: Set<String> = emptySet(),
        projectEntitySupers: Map<String, String> = emptyMap(),
        projectInitialSpawnEntityFqns: Set<String> = emptySet(),
        projectGoalFqns: Set<String> = emptySet(),
        projectFieldTypeFqns: Map<String, String> = emptyMap(),
        projectPartEntityFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val clsName = cls.nameAsString
        val clsFqn = cls.findCompilationUnit().flatMap { it.packageDeclaration }.map { "${it.nameAsString}.$clsName" }.orElse(clsName)
        val immediateSuper = cls.extendedTypes.firstOrNull()?.let { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
        val superIsProjectEntity = immediateSuper != null && (immediateSuper in projectEntityFqns ||
            projectEntityFqns.any { it.substringAfterLast('.') == immediateSuper.substringAfterLast('.') })

        // Strip removed marker interface `IAnimals`
        if (cls.implementedTypes.removeIf { it.nameAsString == "IAnimals" }) {
            changed = true
        }
        cu.imports.removeIf { it.nameAsString == "net.minecraft.entity.passive.IAnimals" }
        if (needsIRendersAsItem && cls.implementedTypes.none { it.nameAsString == "IRendersAsItem" }) {
            cls.addImplementedType("net.minecraft.entity.IRendersAsItem")
            if (cls.annotations.none { "IRendersAsItem" in it.toString() }) {
                cls.addAnnotation(
                    StaticJavaParser.parseAnnotation(
                        "@net.minecraftforge.api.distmarker.OnlyIn(value = net.minecraftforge.api.distmarker.Dist.CLIENT, _interface = net.minecraft.entity.IRendersAsItem.class)"
                    )
                )
            }
            if (cls.methods.none { it.nameAsString == "getItem" && it.parameters.isEmpty() }) {
                val m = cls.addMethod("getItem", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("net.minecraft.item.ItemStack")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return net.minecraft.item.ItemStack.EMPTY;")) }
            }
            changed = true
        }

        // Rewrite ByteBuf -> PacketBuffer on IEntityAdditionalSpawnData methods (including indirect subclasses)
        if (cls.implementedTypes.any { it.nameAsString == "IEntityAdditionalSpawnData" } ||
            cls.methods.any { it.nameAsString in setOf("writeSpawnData", "readSpawnData") && it.parameters.size == 1 && "ByteBuf" in it.getParameter(0).typeAsString }
        ) {
            for (method in cls.methods) {
                if (method.nameAsString in setOf("writeSpawnData", "readSpawnData") && method.parameters.size == 1) {
                    val pType = method.getParameter(0).typeAsString
                    if (pType == "ByteBuf" || pType == "io.netty.buffer.ByteBuf") {
                        method.getParameter(0).setType("net.minecraft.network.PacketBuffer")
                        changed = true
                    }
                }
            }
        }

        val typeFieldName = entityTypeFieldName(cls)
        val isNonStaticInnerEntity = cls.isNestedType && !cls.isStatic &&
            cls.parentNode.map { !(it is ClassOrInterfaceDeclaration && it.isInterface) }.orElse(true)
        val hasOwnStaticType = !skipTypeRegistration && !isNonStaticInnerEntity
        if (!skipTypeRegistration) {
            if (hasOwnStaticType && cls.fields.none { f -> f.variables.any { v -> v.nameAsString == typeFieldName } }) {
                cls.addField("net.minecraft.entity.EntityType<$clsName>", typeFieldName, Modifier.Keyword.PUBLIC, Modifier.Keyword.STATIC)
                changed = true
            }
            val typeFallbackExpr = if (hasOwnStaticType) typeFieldName else "(net.minecraft.entity.EntityType) null"

            // Constructor `(World world)` -> primary `(EntityType<? extends Cls> type, World world)` + delegate `(World world) { this(<typeFieldName>, world); }`
            // Plus any secondary constructors calling 1-arg `super(world)` -> `super(<typeFieldName>, world)`
            for (ctor in cls.constructors.toList()) {
                ctor.body.statements.removeIf { stmt ->
                    val expr = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                    expr != null && expr.nameAsString == "setSize" && expr.arguments.size == 2
                }
                val firstStmt = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (firstStmt != null && !firstStmt.isThis && immediateSuper in setOf("net.minecraft.entity.projectile.EntityFishHook", "net.minecraft.entity.projectile.FishingBobberEntity")) {
                    if (firstStmt.arguments.size == 2) {
                        val a0 = firstStmt.getArgument(0).clone()
                        val a1 = firstStmt.getArgument(1).clone()
                        val isWorldFirst = "world" in a0.toString().lowercase() || ctor.getParameter(0).typeAsString.substringAfterLast('.') == "World"
                        val playerExpr = if (isWorldFirst) a1 else a0
                        val worldExpr = if (isWorldFirst) a0 else a1
                        firstStmt.setArguments(NodeList(playerExpr, worldExpr, StaticJavaParser.parseExpression("0"), StaticJavaParser.parseExpression("0")))
                        changed = true
                    } else if (firstStmt.arguments.size == 3 && "EntityType" in ctor.parameters.firstOrNull()?.typeAsString.orEmpty()) {
                        val wArg = firstStmt.getArgument(1).clone()
                        val dummyPlayer = firstStmt.getArgument(2).clone()
                        firstStmt.setArguments(NodeList(dummyPlayer, wArg, StaticJavaParser.parseExpression("0"), StaticJavaParser.parseExpression("0")))
                        changed = true
                    }
                    continue
                }
                if (firstStmt != null && !firstStmt.isThis && immediateSuper in setOf("net.minecraft.entity.effect.EntityLightningBolt", "net.minecraft.entity.effect.LightningBoltEntity") && firstStmt.arguments.size == 6) {
                    val tArg = firstStmt.getArgument(0).clone()
                    val wArg = firstStmt.getArgument(1).clone()
                    val px = firstStmt.getArgument(2).clone()
                    val py = firstStmt.getArgument(3).clone()
                    val pz = firstStmt.getArgument(4).clone()
                    val ef = firstStmt.getArgument(5).clone()
                    firstStmt.setArguments(NodeList(tArg, wArg))
                    ctor.body.statements.add(1, StaticJavaParser.parseStatement("this.setPosition($px, $py, $pz);"))
                    ctor.body.statements.add(2, StaticJavaParser.parseStatement("this.setEffectOnly($ef);"))
                    changed = true
                    continue
                }
                if (firstStmt != null && !firstStmt.isThis && firstStmt.arguments.isNotEmpty() && "World" in ctor.parameters.firstOrNull()?.typeAsString.orEmpty()) {
                    val trailingSuperArgs = firstStmt.arguments.drop(1).map { it.clone() }
                    val isLightningSuper = immediateSuper in setOf(
                        "net.minecraft.entity.effect.EntityLightningBolt",
                        "net.minecraft.entity.effect.LightningBoltEntity",
                    ) && firstStmt.arguments.size in 5..6
                    val superMovesWorldToEnd = (immediateSuper in setOf(
                        "net.minecraft.entity.projectile.EntityFireball",
                        "net.minecraft.entity.projectile.DamagingProjectileEntity",
                    ) && firstStmt.arguments.size in setOf(5, 7)) || (immediateSuper in setOf(
                        "net.minecraft.entity.projectile.EntityThrowable",
                        "net.minecraft.entity.projectile.ThrowableEntity",
                        "net.minecraft.entity.projectile.EntityArrow",
                        "net.minecraft.entity.projectile.AbstractArrowEntity",
                    ) && firstStmt.arguments.size in setOf(2, 4))
                    val superPrependsEntityType = superMovesWorldToEnd || isLightningSuper || superIsProjectEntity || immediateSuper in setOf(
                        "net.minecraft.entity.EntityHanging",
                        "net.minecraft.entity.item.HangingEntity",
                        "net.minecraft.entity.projectile.EntityArrow",
                        "net.minecraft.entity.projectile.AbstractArrowEntity",
                        "net.minecraft.entity.projectile.EntityThrowable",
                        "net.minecraft.entity.projectile.ThrowableEntity",
                        "net.minecraft.entity.item.EntityMinecart",
                        "net.minecraft.entity.item.minecart.AbstractMinecartEntity",
                    )
                    val typeParamName = if (ctor.parameters.any { it.nameAsString == "type" }) "modporterEntityType" else "type"
                    if (ctor.parameters.size == 1 && ctor.getParameter(0).typeAsString.substringAfterLast('.') == "World") {
                        val worldName = ctor.getParameter(0).nameAsString
                        val typeParam = StaticJavaParser.parseType("net.minecraft.entity.EntityType<? extends $clsName>")
                        ctor.parameters.add(0, com.github.javaparser.ast.body.Parameter(typeParam, typeParamName))
                        val newArgs = NodeList<Expression>(StaticJavaParser.parseExpression(typeParamName), StaticJavaParser.parseExpression(worldName))
                        trailingSuperArgs.forEach { newArgs.add(it) }
                        firstStmt.setArguments(newArgs)
                        val delegateCtor = cls.addConstructor(Modifier.Keyword.PUBLIC)
                        delegateCtor.addParameter("net.minecraft.world.World", worldName)
                        delegateCtor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("this($typeFallbackExpr, $worldName);"))
                        changed = true
                    } else if (trailingSuperArgs.isEmpty() || superPrependsEntityType) {
                        if (!cls.hasModifier(Modifier.Keyword.FINAL) && cls.constructors.none { c -> c.parameters.size >= 2 && "EntityType" in c.getParameter(0).typeAsString && c.parameters.size == ctor.parameters.size + 1 }) {
                            val typeOverload = ctor.clone()
                            val clonedFirst = typeOverload.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                            val typeParam = StaticJavaParser.parseType("net.minecraft.entity.EntityType<? extends $clsName>")
                            typeOverload.parameters.add(0, com.github.javaparser.ast.body.Parameter(typeParam, typeParamName))
                            if (clonedFirst != null) {
                                val wArg = clonedFirst.getArgument(0).clone()
                                val ovArgs = if (isLightningSuper) {
                                    NodeList(StaticJavaParser.parseExpression(typeParamName), wArg)
                                } else if (superMovesWorldToEnd) {
                                    NodeList<Expression>().apply {
                                        add(StaticJavaParser.parseExpression(typeParamName))
                                        clonedFirst.arguments.drop(1).forEach { add(it.clone()) }
                                        add(wArg)
                                    }
                                } else {
                                    NodeList<Expression>(StaticJavaParser.parseExpression(typeParamName), wArg).apply {
                                        clonedFirst.arguments.drop(1).forEach { add(it.clone()) }
                                    }
                                }
                                clonedFirst.setArguments(ovArgs)
                                if (isLightningSuper) {
                                    typeOverload.body.statements.add(1, StaticJavaParser.parseStatement("this.setPosition(${trailingSuperArgs[0]}, ${trailingSuperArgs[1]}, ${trailingSuperArgs[2]});"))
                                    typeOverload.body.statements.add(2, StaticJavaParser.parseStatement("this.setEffectOnly(${trailingSuperArgs[3]});"))
                                }
                            }
                            cls.members.add(typeOverload)
                        }
                        val wArg = firstStmt.getArgument(0).clone()
                        val newArgs = if (isLightningSuper) {
                            NodeList(StaticJavaParser.parseExpression(typeFallbackExpr), wArg)
                        } else if (superMovesWorldToEnd) {
                            NodeList<Expression>().apply {
                                add(StaticJavaParser.parseExpression(typeFallbackExpr))
                                trailingSuperArgs.forEach { add(it) }
                                add(wArg)
                            }
                        } else {
                            NodeList<Expression>(StaticJavaParser.parseExpression(typeFallbackExpr), wArg).apply {
                                trailingSuperArgs.forEach { add(it) }
                            }
                        }
                        firstStmt.setArguments(newArgs)
                        if (isLightningSuper) {
                            ctor.body.statements.add(1, StaticJavaParser.parseStatement("this.setPosition(${trailingSuperArgs[0]}, ${trailingSuperArgs[1]}, ${trailingSuperArgs[2]});"))
                            ctor.body.statements.add(2, StaticJavaParser.parseStatement("this.setEffectOnly(${trailingSuperArgs[3]});"))
                        }
                        changed = true
                    }
                } else if (firstStmt != null && firstStmt.isThis && firstStmt.arguments.isNotEmpty() &&
                    ctor.parameters.size >= 2 && ctor.getParameter(0).typeAsString.substringAfterLast('.') == "World" &&
                    !cls.hasModifier(Modifier.Keyword.FINAL) &&
                    cls.constructors.none { c -> c.parameters.size == ctor.parameters.size + 1 && "EntityType" in c.getParameter(0).typeAsString }
                ) {
                    val typeParamName = if (ctor.parameters.any { it.nameAsString == "type" }) "modporterEntityType" else "type"
                    val typeOverload = ctor.clone()
                    val clonedFirst = typeOverload.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    val typeParam = StaticJavaParser.parseType("net.minecraft.entity.EntityType<? extends $clsName>")
                    typeOverload.parameters.add(0, com.github.javaparser.ast.body.Parameter(typeParam, typeParamName))
                    if (clonedFirst != null && clonedFirst.arguments.isNotEmpty()) {
                        val typeArg: Expression = StaticJavaParser.parseExpression(typeParamName)
                        val ovArgs = NodeList<Expression>().apply { add(typeArg) }
                        clonedFirst.arguments.forEach { ovArgs.add(it.clone()) }
                        clonedFirst.setArguments(ovArgs)
                    }
                    cls.members.add(typeOverload)
                    changed = true
                } else if (firstStmt != null && !firstStmt.isThis && firstStmt.arguments.size == 1 &&
                    immediateSuper in setOf(
                        "net.minecraft.entity.Entity",
                        "net.minecraft.entity.LivingEntity",
                        "net.minecraft.entity.EntityLivingBase",
                        "net.minecraft.entity.MobEntity",
                        "net.minecraft.entity.EntityLiving",
                        "net.minecraft.entity.CreatureEntity",
                        "net.minecraft.entity.EntityCreature",
                        "net.minecraft.entity.projectile.ProjectileEntity",
                    )
                ) {
                    val wArg = firstStmt.getArgument(0).clone()
                    firstStmt.setArguments(NodeList(StaticJavaParser.parseExpression(typeFallbackExpr), wArg))
                    changed = true
                }
            }
            if (cls.constructors.none { c ->
                c.parameters.size == 2 && "EntityType" in c.getParameter(0).typeAsString && c.getParameter(1).typeAsString.substringAfterLast('.') == "World"
            }) {
                // Drop `final` on uninitialized instance fields so synthesized `(EntityType, World)` ctor compiles
                for (f in cls.fields) {
                    if (f.isStatic || !f.isFinal) continue
                    if (f.variables.any { !it.initializer.isPresent }) {
                        f.removeModifier(Modifier.Keyword.FINAL)
                    }
                }
                val typeCtor = cls.addConstructor(Modifier.Keyword.PUBLIC)
                typeCtor.addParameter("net.minecraft.entity.EntityType<? extends $clsName>", "type")
                typeCtor.addParameter("net.minecraft.world.World", "world")
                if (immediateSuper in setOf("net.minecraft.entity.projectile.EntityFishHook", "net.minecraft.entity.projectile.FishingBobberEntity")) {
                    typeCtor.body.addStatement(
                        StaticJavaParser.parseExplicitConstructorInvocationStmt(
                            "super(new net.minecraft.entity.player.PlayerEntity(world, net.minecraft.util.math.BlockPos.ZERO, 0.0F, new com.mojang.authlib.GameProfile(java.util.UUID.randomUUID(), \"[FishHookDummy]\")) { @Override public boolean isSpectator() { return false; } @Override public boolean isCreative() { return false; } }, world, 0, 0);"
                        )
                    )
                } else {
                    typeCtor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(type, world);"))
                }
                changed = true
            }
            for (field in cls.fields) {
                if (field.isStatic || field.isFinal) continue
                val ft = field.commonType.asString().substringAfterLast('.')
                if (ft in setOf("IBlockState", "BlockState")) {
                    for (v in field.variables) {
                        if (!v.initializer.isPresent) {
                            v.setInitializer(StaticJavaParser.parseExpression("net.minecraft.block.Blocks.AIR.getDefaultState()"))
                            changed = true
                        }
                    }
                }
            }
            if (!cls.isAbstract && cls.methods.none { it.nameAsString == "createSpawnPacket" && it.parameters.isEmpty() }) {
                val sp = cls.addMethod("createSpawnPacket", Modifier.Keyword.PUBLIC)
                sp.addAnnotation("Override")
                sp.setType("net.minecraft.network.IPacket<?>")
                sp.body.ifPresent {
                    it.addStatement(StaticJavaParser.parseStatement("return net.minecraftforge.fml.network.NetworkHooks.getEntitySpawningPacket(this);"))
                }
                changed = true
            }
            val needsRegisterData = cls.methods.none { it.nameAsString in setOf("registerData", "entityInit") && it.parameters.isEmpty() } &&
                immediateSuper in setOf(
                    "net.minecraft.entity.Entity",
                    "net.minecraft.entity.projectile.EntityThrowable",
                    "net.minecraft.entity.projectile.ThrowableEntity",
                    "net.minecraft.entity.projectile.ProjectileEntity",
                    "net.minecraft.entity.effect.EntityLightningBolt",
                    "net.minecraft.entity.effect.LightningBoltEntity",
                )
            if (needsRegisterData) {
                val rd = cls.addMethod("registerData", Modifier.Keyword.PROTECTED)
                rd.addAnnotation("Override")
                rd.setBody(BlockStmt())
                changed = true
            }
        }

        // Preserve `aiSit` on TameableEntity if read in the class; otherwise strip obsolete writes.
        val hasOwnAiSit = cls.fields.any { f -> f.variables.any { it.nameAsString == "aiSit" } }
        if (!hasOwnAiSit) {
            val aiSitReads = cls.findAll(FieldAccessExpr::class.java).any {
                it.nameAsString == "aiSit" && (it.parentNode.orElse(null) as? AssignExpr)?.target !== it
            } || cls.findAll(NameExpr::class.java).any {
                val p = it.parentNode.orElse(null)
                it.nameAsString == "aiSit" && !(p is FieldAccessExpr && p.name === it) && !(p is MethodCallExpr && p.name === it) && (p as? AssignExpr)?.target !== it
            }
            if (aiSitReads) {
                cls.addField("net.minecraft.entity.ai.goal.SitGoal", "aiSit", Modifier.Keyword.PROTECTED)
                for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                    if (mc.nameAsString == "setSitting" && mc.arguments.size == 1 && mc.scope.orElse(null)?.toString() in setOf("aiSit", "this.aiSit")) {
                        mc.setScope(StaticJavaParser.parseExpression("this"))
                    }
                }
                changed = true
            } else {
                for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
                    val assign = stmt.expression as? AssignExpr ?: continue
                    if (assign.target.toString() in setOf("aiSit", "this.aiSit") && stmt.parentNode.orElse(null) is BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
            }
        }

        // Ensure copyDataFromOld overrides on Entity subclasses are public (1.16.5 visibility)
        for (m in cls.methods) {
            if (m.nameAsString == "copyDataFromOld" && m.parameters.size == 1 && !m.isPublic) {
                m.setModifier(Modifier.Keyword.PRIVATE, false)
                m.setModifier(Modifier.Keyword.PROTECTED, false)
                m.setModifier(Modifier.Keyword.PUBLIC, true)
                changed = true
            }
        }

        // Rewrite EntityFireball/ProjectileEntity `shootingEntity` and ThrowableEntity `thrower` field reads & writes -> `setShooter(...)` / `getShooter()`
        val superNamesEntity = cls.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
        val isProjectileOrThrowable = superNamesEntity.any { sup ->
            sup.substringAfterLast('.') in setOf(
                "ProjectileEntity", "IProjectile", "AbstractArrowEntity", "EntityArrow",
                "ThrowableEntity", "EntityThrowable", "DamagingProjectileEntity", "AbstractFireballEntity", "EntityFireball",
                "FireballEntity", "SmallFireballEntity", "EntitySmallFireball", "EntityLargeFireball",
            ) || sdkContext?.sourceIndex?.isSubtype(sup, "net.minecraft.entity.IProjectile") == true
        }
        for (shooterField in listOf("shootingEntity", "thrower")) {
            val hasOwnShooterField = cls.fields.any { f -> f.variables.any { it.nameAsString == shooterField } }
            val appliesToCls = shooterField == "thrower" || isProjectileOrThrowable
            if (!hasOwnShooterField && appliesToCls) {
                for (assign in cls.findAll(AssignExpr::class.java).toList()) {
                    if (assign.findCompilationUnit().isEmpty || assign.operator != AssignExpr.Operator.ASSIGN) continue
                    val tgt = assign.target
                    val pfx = when {
                        tgt is NameExpr && tgt.nameAsString == shooterField && !isShadowedByLocalOrParam(tgt, shooterField) -> "this."
                        tgt is FieldAccessExpr && tgt.nameAsString == shooterField && tgt.scope.toString() in setOf("this", "super") -> "${tgt.scope}."
                        else -> null
                    }
                    if (pfx != null) {
                        assign.replace(StaticJavaParser.parseExpression("${pfx}setShooter(${assign.value})"))
                        changed = true
                    }
                }
                for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.findCompilationUnit().isEmpty || fa.nameAsString != shooterField) continue
                    val p = fa.parentNode.orElse(null)
                    if (p is AssignExpr && p.target === fa) continue
                    if (fa.scope.toString() in setOf("this", "super")) {
                        fa.replace(StaticJavaParser.parseExpression("(${fa.scope}.getShooter() instanceof net.minecraft.entity.LivingEntity ? (net.minecraft.entity.LivingEntity) ${fa.scope}.getShooter() : null)"))
                        changed = true
                    }
                }
                for (ne in cls.findAll(NameExpr::class.java).toList()) {
                    if (ne.findCompilationUnit().isEmpty || ne.nameAsString != shooterField) continue
                    val p = ne.parentNode.orElse(null)
                    if (p is FieldAccessExpr && p.name === ne) continue
                    if (p is MethodCallExpr && p.name === ne) continue
                    if (p is AssignExpr && p.target === ne) continue
                    if (!isShadowedByLocalOrParam(ne, shooterField)) {
                        ne.replace(StaticJavaParser.parseExpression("(this.getShooter() instanceof net.minecraft.entity.LivingEntity ? (net.minecraft.entity.LivingEntity) this.getShooter() : null)"))
                        changed = true
                    }
                }
            }
        }
        if (cls.methods.none { it.nameAsString == "getThrower" && it.parameters.isEmpty() }) {
            for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "getThrower" && mc.arguments.isEmpty() && (!mc.scope.isPresent || mc.scope.get().toString() in setOf("this", "super"))) {
                    val pfx = if (mc.scope.isPresent) "${mc.scope.get()}." else "this."
                    mc.replace(StaticJavaParser.parseExpression("(${pfx}getShooter() instanceof net.minecraft.entity.LivingEntity ? (net.minecraft.entity.LivingEntity) ${pfx}getShooter() : null)"))
                    changed = true
                } else if (mc.nameAsString == "getAlwaysRenderNameTag" && mc.arguments.isEmpty() && mc.scope.map { it.toString() == "super" }.orElse(false)) {
                    mc.setName("isCustomNameVisible")
                    changed = true
                } else if (mc.nameAsString == "setAlwaysRenderNameTag" && mc.arguments.size == 1 && mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)) {
                    mc.setName("setCustomNameVisible")
                    changed = true
                }
            }
        }

        // Method contract upgrades on Entity subclasses
        for (method in cls.methods.toList()) {
            when (method.nameAsString) {
                "isNotColliding" -> if (method.parameters.isEmpty()) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "dealFireDamage" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) {
                        changed = true
                    }
                }
                "shouldDismountInWater" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "setSize" -> if (method.parameters.size == 2) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "shouldRenderInPass" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "handleWaterMovement" -> if (method.parameters.isEmpty()) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getCollisionBox" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "setCustomNameTag" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getMountedYOffset" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getCollisionBoundingBox" -> if (method.parameters.size <= 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getRenderSizeModifier", "getAlwaysRenderNameTag" -> if (method.parameters.isEmpty()) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getType" -> if (method.parameters.isEmpty() && "EntityType" !in method.typeAsString) {
                    method.annotations.removeIf { it.nameAsString == "Override" }
                    method.setName("getModEntityType")
                    for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
                        if (mc.nameAsString == "getType" && mc.arguments.isEmpty() &&
                            mc.scope.map { it.toString() == "this" }.orElse(true) &&
                            mc.findAncestor(MethodDeclaration::class.java).orElse(null) !== method ||
                            (mc.nameAsString == "getType" && mc.arguments.isEmpty() && mc.scope.map { it.toString() == "this" }.orElse(true))
                        ) {
                            mc.setName("getModEntityType")
                        }
                    }
                    changed = true
                }
                "dropEquipment" -> if (method.parameters.size == 2 && "boolean" in method.getParameter(0).typeAsString) {
                    val pHit = method.getParameter(0).nameAsString
                    val pLoot = method.getParameter(1).nameAsString
                    method.setName("dropSpecialItems")
                    method.parameters.clear()
                    method.addParameter("net.minecraft.util.DamageSource", "modporterDamageSource")
                    method.addParameter("int", pLoot)
                    method.addParameter("boolean", pHit)
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "dropEquipment" && it.arguments.size == 2 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup ->
                            sup.setName("dropSpecialItems")
                            sup.setArguments(NodeList(StaticJavaParser.parseExpression("modporterDamageSource"), sup.getArgument(1).clone(), sup.getArgument(0).clone()))
                        }
                    changed = true
                }
                "onEntityUpdate" -> if (method.parameters.isEmpty()) {
                    method.setName("baseTick")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onEntityUpdate" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("baseTick") }
                    changed = true
                }
                "setDead" -> if (method.parameters.isEmpty() && method.isPublic && cls.methods.none { it.nameAsString == "remove" && it.parameters.size == 1 }) {
                    method.setName("remove")
                    method.addParameter("boolean", "modporterKeepData")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString in setOf("setDead", "remove") && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup ->
                            sup.setName("remove")
                            sup.addArgument(StaticJavaParser.parseExpression("modporterKeepData"))
                        }
                    method.body.ifPresent { body ->
                        val originalBlock = com.github.javaparser.ast.stmt.BlockStmt(NodeList(body.statements.map { it.clone() }))
                        val elseBlock = com.github.javaparser.ast.stmt.BlockStmt(NodeList(StaticJavaParser.parseStatement("super.remove(modporterKeepData);")))
                        val guarded = com.github.javaparser.ast.stmt.IfStmt(
                            StaticJavaParser.parseExpression("!this.removed"),
                            originalBlock,
                            elseBlock,
                        )
                        body.statements.clear()
                        body.addStatement(guarded)
                    }
                    changed = true
                }
                "writeToNBTOptional" -> if (method.parameters.size == 1) {
                    method.setName("writeUnlessPassenger")
                    method.getParameter(0).setType("net.minecraft.nbt.CompoundNBT")
                    changed = true
                }
                "writeToNBTAtomically" -> if (method.parameters.size == 1) {
                    method.setName("writeUnlessRemoved")
                    method.getParameter(0).setType("net.minecraft.nbt.CompoundNBT")
                    changed = true
                }
                "writeToNBT" -> if (method.parameters.size == 1) {
                    method.setName("writeWithoutTypeId")
                    method.getParameter(0).setType("net.minecraft.nbt.CompoundNBT")
                    changed = true
                }
                "knockBack" -> if (method.parameters.size == 4) {
                    val pEnt = method.getParameter(0).nameAsString
                    val pStr = method.getParameter(1).nameAsString
                    val pX = method.getParameter(2).nameAsString
                    val pZ = method.getParameter(3).nameAsString
                    method.setName("applyKnockback")
                    method.parameters.clear()
                    method.addParameter("float", pStr)
                    method.addParameter("double", pX)
                    method.addParameter("double", pZ)
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "knockBack" && it.arguments.size == 4 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup ->
                            sup.setName("applyKnockback")
                            sup.setArguments(NodeList(sup.getArgument(1).clone(), sup.getArgument(2).clone(), sup.getArgument(3).clone()))
                        }
                    method.body.ifPresent { body ->
                        val usesAttacker = body.findAll(NameExpr::class.java).any { it.nameAsString == pEnt }
                        if (usesAttacker) {
                            body.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.entity.Entity $pEnt = null;"))
                        }
                    }
                    changed = true
                }
                "dropLoot" -> if (method.parameters.size == 3 && "DamageSource" in method.getParameter(2).typeAsString) {
                    val pHit = method.getParameter(0).nameAsString
                    val pLooting = method.getParameter(1).nameAsString
                    val pSrc = method.getParameter(2).nameAsString
                    method.parameters.clear()
                    method.addParameter("net.minecraft.util.DamageSource", pSrc)
                    method.addParameter("boolean", pHit)
                    method.body.ifPresent { body ->
                        body.findAll(MethodCallExpr::class.java).toList().forEach { mc ->
                            if (mc.nameAsString == "dropLoot" && mc.arguments.size == 3 && mc.scope.map { s -> s.toString() == "super" }.orElse(false)) {
                                mc.setArguments(NodeList(mc.getArgument(2).clone(), mc.getArgument(0).clone()))
                            } else if (mc.nameAsString == "dropEquipment" && mc.arguments.size == 2) {
                                mc.setName("dropSpecialItems")
                                mc.setArguments(NodeList(StaticJavaParser.parseExpression(pSrc), mc.getArgument(1).clone(), mc.getArgument(0).clone()))
                            }
                        }
                        body.statements.add(0, StaticJavaParser.parseStatement("final int $pLooting = net.minecraftforge.common.ForgeHooks.getLootingLevel(this, ($pSrc).getTrueSource(), $pSrc);"))
                    }
                    changed = true
                }
                "addPotionEffect" -> if (method.parameters.size == 1 && method.typeAsString == "void") {
                    method.setType("boolean")
                    method.body.ifPresent { body ->
                        body.findAll(ReturnStmt::class.java)
                            .filter { !it.expression.isPresent && it.findAncestor(MethodDeclaration::class.java).orElse(null) === method && it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).isEmpty }
                            .forEach { it.setExpression(StaticJavaParser.parseExpression("false")) }
                        val superRet = body.statements.lastOrNull() as? ExpressionStmt
                        val sc = superRet?.expression as? MethodCallExpr
                        if (sc != null && sc.nameAsString == "addPotionEffect" && sc.scope.map { s -> s.toString() == "super" }.orElse(false)) {
                            superRet.replace(StaticJavaParser.parseStatement("return $sc;"))
                        } else if (body.findAll(ReturnStmt::class.java).none { it.findAncestor(MethodDeclaration::class.java).orElse(null) === method }) {
                            body.addStatement(StaticJavaParser.parseStatement("return true;"))
                        }
                    }
                    changed = true
                }
                "getEyeHeight" -> if (method.parameters.isEmpty() && method.typeAsString == "float") {
                    val isNonLivingEntity = isThrowableSubclass || immediateSuper in setOf(
                        "net.minecraft.entity.Entity",
                        "net.minecraft.entity.projectile.EntityThrowable",
                        "net.minecraft.entity.projectile.ThrowableEntity",
                        "net.minecraft.entity.projectile.ProjectileEntity",
                        "net.minecraft.entity.item.HangingEntity",
                        "net.minecraft.entity.EntityHanging",
                        "net.minecraft.entity.item.minecart.AbstractMinecartEntity",
                        "net.minecraft.entity.EntityAreaEffectCloud",
                        "net.minecraft.entity.AreaEffectCloudEntity",
                        "net.minecraft.entity.effect.LightningBoltEntity",
                        "net.minecraft.entity.effect.EntityLightningBolt",
                        "net.minecraft.entity.MultiPartEntityPart",
                        "ModporterLegacyWorldCompat.MultiPartEntityPart",
                        "net.minecraftforge.entity.PartEntity",
                    )
                    method.removeModifier(Modifier.Keyword.PUBLIC)
                    if (!method.isProtected) method.addModifier(Modifier.Keyword.PROTECTED)
                    if (!isNonLivingEntity) method.setName("getStandingEyeHeight")
                    method.addParameter("net.minecraft.entity.Pose", "poseIn")
                    method.addParameter("net.minecraft.entity.EntitySize", "sizeIn")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "getEyeHeight" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup ->
                            if (!isNonLivingEntity) sup.setName("getStandingEyeHeight")
                            sup.addArgument("poseIn")
                            sup.addArgument("sizeIn")
                        }
                    changed = true
                }
                "processInitialInteract" -> if (upgradeProcessInitialInteractMethod(cu, method, sdkContext, projectEntityFqns + projectPartEntityFqns, projectFieldTypeFqns)) {
                    changed = true
                }
                "initEntityAI" -> {
                    method.setName("registerGoals")
                    changed = true
                }
                "entityInit" -> {
                    method.setName("registerData")
                    changed = true
                }
                "writeEntityToNBT", "writeToNBT" -> if (method.parameters.size == 1) {
                    method.setName("writeAdditional")
                    method.getParameter(0).setType("net.minecraft.nbt.CompoundNBT")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString in setOf("writeEntityToNBT", "writeToNBT") && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("writeAdditional") }
                    changed = true
                }
                "readEntityFromNBT", "readFromNBT" -> if (method.parameters.size == 1) {
                    method.setName("readAdditional")
                    method.getParameter(0).setType("net.minecraft.nbt.CompoundNBT")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString in setOf("readEntityFromNBT", "readFromNBT") && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("readAdditional") }
                    changed = true
                }
                "playStepSound" -> if (method.parameters.size == 2) {
                    method.getParameter(1).setType("net.minecraft.block.BlockState")
                    changed = true
                }
                "createChild" -> if (method.parameters.size == 1) {
                    val ageableName = method.getParameter(0).nameAsString
                    method.setType("net.minecraft.entity.AgeableEntity")
                    method.parameters.clear()
                    method.addParameter("net.minecraft.world.server.ServerWorld", "worldIn")
                    method.addParameter("net.minecraft.entity.AgeableEntity", ageableName)
                    changed = true
                }
                "fall" -> if (method.parameters.size == 2) {
                    method.setName("onLivingFall")
                    method.setType("boolean")
                    method.findAll(ExpressionStmt::class.java).toList().forEach { stmt ->
                        val c = stmt.expression as? MethodCallExpr ?: return@forEach
                        if (c.nameAsString == "fall" && c.scope.map { it.toString() == "super" }.orElse(false)) {
                            c.setName("onLivingFall")
                        }
                    }
                    val body = method.body.orElse(null)
                    if (body != null && body.findAll(ReturnStmt::class.java).isEmpty()) {
                        body.addStatement(StaticJavaParser.parseStatement("return false;"))
                    }
                    changed = true
                }
                "processInteract" -> if (method.parameters.size == 2) {
                    method.setName("getEntityInteractionResult")
                    method.setType("net.minecraft.util.ActionResultType")
                    method.getParameter(0).setType("net.minecraft.entity.player.PlayerEntity")
                    method.getParameter(1).setType("net.minecraft.util.Hand")
                    for (call in method.findAll(MethodCallExpr::class.java).toList()) {
                        if (call.findCompilationUnit().isEmpty) continue
                        if (call.nameAsString == "processInteract" && call.arguments.size == 2 &&
                            call.scope.map { it.toString() == "super" }.orElse(false)
                        ) {
                            call.setName("getEntityInteractionResult")
                            val p = call.parentNode.orElse(null)
                            if (p !is ReturnStmt) {
                                call.replace(StaticJavaParser.parseExpression("($call).isSuccessOrConsume()"))
                            }
                        }
                    }
                    for (ret in method.findAll(ReturnStmt::class.java).toList()) {
                        val expr = ret.expression.orElse(null) ?: continue
                        when {
                            expr is BooleanLiteralExpr && expr.value -> {
                                ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.ActionResultType.SUCCESS"))
                            }
                            expr is BooleanLiteralExpr && !expr.value -> {
                                ret.setExpression(StaticJavaParser.parseExpression("net.minecraft.util.ActionResultType.PASS"))
                            }
                            expr is MethodCallExpr && expr.nameAsString in setOf("processInteract", "getEntityInteractionResult") -> {
                                if (expr.nameAsString == "processInteract" && expr.scope.map { it.toString() == "super" }.orElse(false)) {
                                    expr.setName("getEntityInteractionResult")
                                }
                            }
                            "ActionResultType" !in expr.toString() -> {
                                ret.setExpression(StaticJavaParser.parseExpression("((${expr}) ? net.minecraft.util.ActionResultType.SUCCESS : net.minecraft.util.ActionResultType.PASS)"))
                            }
                        }
                    }
                    changed = true
                }
                "onInitialSpawn" -> if (method.parameters.size == 2) {
                    val diffName = method.getParameter(0).nameAsString
                    val dataName = method.getParameter(1).nameAsString
                    method.setType("net.minecraft.entity.ILivingEntityData")
                    method.parameters.clear()
                    method.addParameter("net.minecraft.world.IServerWorld", "worldIn")
                    method.addParameter("net.minecraft.world.DifficultyInstance", diffName)
                    method.addParameter("net.minecraft.entity.SpawnReason", "reason")
                    method.addParameter("net.minecraft.entity.ILivingEntityData", dataName)
                    method.addParameter("net.minecraft.nbt.CompoundNBT", "dataTag")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onInitialSpawn" && it.scope.map { s -> s.toString() == "super" }.orElse(false) && it.arguments.size == 2 }
                        .forEach { sup ->
                            sup.setArguments(
                                NodeList(
                                    StaticJavaParser.parseExpression("worldIn"),
                                    sup.getArgument(0).clone(),
                                    StaticJavaParser.parseExpression("reason"),
                                    sup.getArgument(1).clone(),
                                    StaticJavaParser.parseExpression("dataTag"),
                                )
                            )
                        }
                    changed = true
                }
                "getCanSpawnHere" -> if (method.parameters.isEmpty()) {
                    method.setName("canSpawn")
                    method.addParameter("net.minecraft.world.IWorld", "worldIn")
                    method.addParameter("net.minecraft.entity.SpawnReason", "spawnReasonIn")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString in setOf("getCanSpawnHere", "isNotColliding") && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup ->
                            sup.setName("canSpawn")
                            sup.setArguments(
                                NodeList(
                                    StaticJavaParser.parseExpression("worldIn"),
                                    StaticJavaParser.parseExpression("spawnReasonIn"),
                                )
                            )
                        }
                    changed = true
                }
                "getPositionEyes" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "getPositionEyes" && it.arguments.size == 1 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach {
                            it.setName("getEyePosition")
                            changed = true
                        }
                }
                "isEntityInvulnerable" -> if (method.parameters.size == 1) {
                    method.setName("isInvulnerableTo")
                    changed = true
                }
                "onStruckByLightning" -> if (method.parameters.size == 1) {
                    method.annotations.removeIf { it.nameAsString == "Override" }
                    changed = true
                }
                "clearActivePotions" -> if (method.parameters.isEmpty() && method.typeAsString == "void") {
                    method.setType("boolean")
                    method.body.ifPresent { body ->
                        for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                            if (ret.expression.isEmpty) {
                                ret.setExpression(StaticJavaParser.parseExpression("false"))
                            }
                        }
                        if (body.statements.lastOrNull() !is ReturnStmt) {
                            body.addStatement(StaticJavaParser.parseStatement("return false;"))
                        }
                    }
                    changed = true
                }
                "renderBrokenItemStack", "dismountEntity", "isInsideOfMaterial" -> {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "isRiding" -> if (method.parameters.isEmpty()) {
                    if (cls.methods.none { it.nameAsString == "isPassenger" && it.parameters.isEmpty() }) {
                        method.setName("isPassenger")
                    } else {
                        method.annotations.removeIf { it.nameAsString == "Override" }
                    }
                    changed = true
                }
                "setInWeb", "isNonBoss", "isSitting" -> if (method.parameters.isEmpty()) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getName" -> if (method.parameters.isEmpty() && method.typeAsString.substringAfterLast('.') == "String") {
                    method.setType("net.minecraft.util.text.ITextComponent")
                    method.body.ifPresent { body ->
                        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "getName" && mc.arguments.isEmpty() &&
                                mc.scope.map { it.toString() == "super" }.orElse(false)
                            ) {
                                val parentRet = mc.parentNode.orElse(null) as? ReturnStmt
                                if (parentRet == null || parentRet.expression.orElse(null) !== mc) {
                                    mc.replace(StaticJavaParser.parseExpression("super.getName().getString()"))
                                }
                            }
                        }
                        for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                            val expr = ret.expression.orElse(null) ?: continue
                            val eType = runCatching { expr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                            val unwrappedRet = generateSequence(expr) { (it as? com.github.javaparser.ast.expr.EnclosedExpr)?.inner }.last()
                            if (unwrappedRet is MethodCallExpr && unwrappedRet.nameAsString == "getString" && unwrappedRet.arguments.isEmpty() && unwrappedRet.scope.isPresent) {
                                val rec = generateSequence(unwrappedRet.scope.get()) { (it as? com.github.javaparser.ast.expr.EnclosedExpr)?.inner }.last()
                                if ("TextComponent" in rec.toString()) {
                                    ret.setExpression(rec.clone())
                                    continue
                                }
                            }
                            if (".getString()" in expr.toString() || ("ITextComponent" !in eType && "StringTextComponent" !in expr.toString() &&
                                    "TranslationTextComponent" !in expr.toString() && expr.toString() != "super.getName()")
                            ) {
                                ret.setExpression(StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($expr)"))
                            }
                        }
                    }
                    changed = true
                }
                "onKillEntity" -> if (method.parameters.size == 1 &&
                    method.getParameter(0).typeAsString.substringAfterLast('.') in setOf("EntityLivingBase", "LivingEntity")
                ) {
                    val p0 = method.getParameter(0).clone()
                    method.parameters.clear()
                    method.addParameter("net.minecraft.world.server.ServerWorld", "modporterWorld")
                    method.addParameter(p0)
                    method.body.ifPresent { body ->
                        for (mc in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (mc.nameAsString == "onKillEntity" && mc.arguments.size == 1 &&
                                mc.scope.map { it.toString() == "super" }.orElse(false)
                            ) {
                                mc.arguments.add(0, StaticJavaParser.parseExpression("modporterWorld"))
                            }
                        }
                    }
                    changed = true
                }
                "setSitting" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "setEntityOnShoulder" -> if (method.parameters.size == 1) {
                    method.setName("func_213439_d")
                    if (method.getParameter(0).typeAsString.substringAfterLast('.') in setOf("EntityPlayer", "PlayerEntity")) {
                        method.getParameter(0).setType("net.minecraft.entity.player.ServerPlayerEntity")
                    }
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "setEntityOnShoulder" && it.arguments.size == 1 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("func_213439_d") }
                    changed = true
                }
                "canDespawn" -> if (method.parameters.isEmpty()) {
                    method.annotations.removeIf { it.nameAsString == "Override" }
                    changed = true
                }
                "setSwingingArms" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "dropFewItems" -> if (method.parameters.size == 2) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    method.body.ifPresent { body ->
                        for (stmt in body.statements.toList()) {
                            val mc = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
                            if (mc.nameAsString == "dropFewItems" && mc.scope.map { it.toString() == "super" }.orElse(false)) {
                                stmt.remove()
                                changed = true
                            }
                        }
                    }
                }
                "getDropItem" -> if (method.parameters.isEmpty()) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getIsInvulnerable" -> if (method.parameters.isEmpty()) {
                    method.setName("isInvulnerable")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "getIsInvulnerable" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("isInvulnerable") }
                    changed = true
                }
                "getEntityBoundingBox" -> if (method.parameters.isEmpty()) {
                    if (cls.methods.none { it.nameAsString == "getBoundingBox" && it.parameters.isEmpty() }) {
                        method.setName("getBoundingBox")
                    } else {
                        method.annotations.removeIf { it.nameAsString == "Override" }
                    }
                    changed = true
                }
                "onHit" -> if (method.parameters.size == 1 && "RayTraceResult" in method.getParameter(0).typeAsString) {
                    method.setName("onImpact")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "onHit" && it.arguments.size == 1 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("onImpact") }
                    changed = true
                }
                "changeDimension" -> if (method.parameters.size == 1 && method.getParameter(0).typeAsString == "int") {
                    method.annotations.removeIf { it.nameAsString == "Override" }
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "changeDimension" && it.arguments.size == 1 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup -> sup.replace(StaticJavaParser.parseExpression("null")) }
                    changed = true
                }
                "setDropItemsWhenDead", "isValidLightLevel", "canAttackClass", "moveRelative", "canTrample",
                "onUpdateLook", "shouldMoveTo", "findEntityOnPath", "setLureSpeed", "setLuck", "getAngler",
                "handleHookRetraction", "dismountRidingEntity", "setSitting", "dropItemOrSelf" -> {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getLookHelper" -> if (method.parameters.isEmpty() && method.typeAsString.substringAfterLast('.') != "LookController") {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "despawnEntity" -> if (method.parameters.isEmpty()) {
                    if (cls.methods.none { it.nameAsString == "checkDespawn" && it.parameters.isEmpty() }) {
                        method.setName("checkDespawn")
                        method.modifiers.removeIf { it.keyword == Modifier.Keyword.PROTECTED || it.keyword == Modifier.Keyword.PRIVATE }
                        if (method.modifiers.none { it.keyword == Modifier.Keyword.PUBLIC }) {
                            method.modifiers.add(0, Modifier.publicModifier())
                        }
                    } else {
                        method.annotations.removeIf { it.nameAsString == "Override" }
                    }
                    changed = true
                }
                "getBrightnessForRender" -> if (method.parameters.isEmpty()) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getParticleType" -> if (method.parameters.isEmpty()) {
                    method.setName("getParticle")
                    changed = true
                }
                "pushOutOfBlocks" -> if (method.parameters.size == 3 && method.typeAsString == "boolean") {
                    method.setType("void")
                    method.body.ifPresent { body ->
                        for (ret in body.findAll(ReturnStmt::class.java).toList()) {
                            val expr = ret.expression.orElse(null)
                            if (expr != null && expr !is BooleanLiteralExpr && expr !is NameExpr && ret.parentNode.orElse(null) is BlockStmt) {
                                val blk = ret.parentNode.get() as BlockStmt
                                val idx = blk.statements.indexOf(ret)
                                blk.statements.add(idx, StaticJavaParser.parseStatement("$expr;"))
                            }
                            ret.removeExpression()
                        }
                    }
                    changed = true
                }
                "isShearable" -> if (method.parameters.size == 3 && method.getParameter(1).typeAsString.substringAfterLast('.') in setOf("IBlockAccess", "IBlockReader")) {
                    method.getParameter(1).setType("net.minecraft.world.World")
                    changed = true
                }
                "onSheared" -> if (method.parameters.size == 4) {
                    method.parameters.add(0, com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("net.minecraft.entity.player.PlayerEntity"), "modporterPlayer").apply {
                        addMarkerAnnotation("javax.annotation.Nullable")
                    })
                    if (method.getParameter(2).typeAsString.substringAfterLast('.') in setOf("IBlockAccess", "IBlockReader")) {
                        method.getParameter(2).setType("net.minecraft.world.World")
                    }
                    changed = true
                }
                "move" -> if (method.parameters.size == 4 && method.getParameter(0).typeAsString.substringAfterLast('.') == "MoverType") {
                    val mtName = method.getParameter(0).nameAsString
                    val mtType = method.getParameter(0).typeAsString
                    val vx = method.getParameter(1).nameAsString
                    val vy = method.getParameter(2).nameAsString
                    val vz = method.getParameter(3).nameAsString
                    method.parameters.clear()
                    method.addParameter(mtType, mtName)
                    method.addParameter("net.minecraft.util.math.vector.Vector3d", "modporterMoveVec")
                    method.body.ifPresent { body ->
                        for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.nameAsString == "move" && c.arguments.size == 4 && c.scope.map { it.toString() == "super" }.orElse(false)) {
                                val mt = c.getArgument(0).clone()
                                val vec = StaticJavaParser.parseExpression<Expression>("new net.minecraft.util.math.vector.Vector3d(${c.getArgument(1)}, ${c.getArgument(2)}, ${c.getArgument(3)})")
                                c.setArguments(NodeList(mt, vec))
                            }
                        }
                        body.statements.add(0, StaticJavaParser.parseStatement("double $vz = modporterMoveVec.z;"))
                        body.statements.add(0, StaticJavaParser.parseStatement("double $vy = modporterMoveVec.y;"))
                        body.statements.add(0, StaticJavaParser.parseStatement("double $vx = modporterMoveVec.x;"))
                    }
                    changed = true
                }
                "travel" -> if (method.parameters.size == 3 &&
                    method.parameters.all { it.typeAsString == "float" }
                ) {
                    val sName = method.getParameter(0).nameAsString
                    val vName = method.getParameter(1).nameAsString
                    val fName = method.getParameter(2).nameAsString
                    method.parameters.clear()
                    method.addParameter("net.minecraft.util.math.vector.Vector3d", "travelVector")
                    method.body.ifPresent { body ->
                        body.addStatement(0, StaticJavaParser.parseStatement("float $fName = (float) travelVector.z;"))
                        body.addStatement(0, StaticJavaParser.parseStatement("float $vName = (float) travelVector.y;"))
                        body.addStatement(0, StaticJavaParser.parseStatement("float $sName = (float) travelVector.x;"))
                        for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                            when {
                                c.nameAsString == "moveRelative" && c.arguments.size == 4 -> {
                                    val newExpr = "new net.minecraft.util.math.vector.Vector3d(${c.getArgument(0)}, ${c.getArgument(1)}, ${c.getArgument(2)})"
                                    val fric = c.getArgument(3).clone()
                                    c.setArguments(NodeList(fric, StaticJavaParser.parseExpression(newExpr)))
                                }
                                c.nameAsString == "travel" && c.arguments.size == 3 -> {
                                    val newExpr = "new net.minecraft.util.math.vector.Vector3d(${c.getArgument(0)}, ${c.getArgument(1)}, ${c.getArgument(2)})"
                                    c.setArguments(NodeList.nodeList(StaticJavaParser.parseExpression<Expression>(newExpr)))
                                }
                                c.nameAsString == "getSlipperiness" && c.arguments.size == 4 -> {
                                    val scopeCall = c.scope.orElse(null) as? MethodCallExpr
                                    if (scopeCall != null && scopeCall.nameAsString == "getBlock") {
                                        scopeCall.scope.ifPresent { blockStateExpr ->
                                            c.setScope(blockStateExpr.clone())
                                            c.setArguments(
                                                NodeList(
                                                    c.getArgument(1).clone(),
                                                    c.getArgument(2).clone(),
                                                    c.getArgument(3).clone(),
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    changed = true
                }
            }
        }
        for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
            val scStr = mc.scope.map { it.toString() }.orElse(null)
            if (scStr !in setOf(null, "this", "super")) continue
            when (mc.nameAsString) {
                "writeEntityToNBT" -> if (mc.arguments.size == 1) {
                    mc.setName("writeAdditional")
                    changed = true
                }
                "readEntityFromNBT" -> if (mc.arguments.size == 1) {
                    mc.setName("readAdditional")
                    changed = true
                }
                "onHit" -> if (mc.arguments.size == 1) {
                    val isProj = cls.extendedTypes.any { it.nameAsString in setOf("EntityThrowable", "ThrowableEntity", "EntityArrow", "AbstractArrowEntity", "EntityFireball", "DamagingProjectileEntity", "ProjectileEntity") } ||
                        cls.methods.any { it.nameAsString == "onImpact" && it.parameters.size == 1 }
                    if (isProj) {
                        mc.setName("onImpact")
                        changed = true
                    }
                }
            }
        }

        if (clsFqn in projectInitialSpawnEntityFqns) {
            val seenSpawnSupers = HashSet<String>()
            var walkSpawnSuper: String? = immediateSuper
            var ancestorHasInitialSpawn = false
            while (walkSpawnSuper != null && seenSpawnSupers.add(walkSpawnSuper)) {
                if (walkSpawnSuper in projectInitialSpawnEntityFqns) {
                    ancestorHasInitialSpawn = true
                    break
                }
                walkSpawnSuper = projectEntitySupers[walkSpawnSuper]
            }
            for (m in cls.methods) {
                if (m.isStatic || m.isPrivate || m.isAbstract) continue
                val isInitTarget = (m.nameAsString == "onInitialSpawn" && m.parameters.size == 5) ||
                    (m.nameAsString == "readAdditional" && m.parameters.size == 1)
                if (isInitTarget) {
                    m.body.ifPresent { body ->
                        if (body.statements.none { "modporterSpawnInitialized" in it.toString() }) {
                            body.addStatement(0, StaticJavaParser.parseStatement("this.modporterSpawnInitialized = true;"))
                            changed = true
                        }
                    }
                }
            }
            if (!ancestorHasInitialSpawn) {
                if (cls.fields.none { f -> f.variables.any { it.nameAsString == "modporterSpawnInitialized" } }) {
                    cls.addFieldWithInitializer(
                        PrimitiveType.booleanType(),
                        "modporterSpawnInitialized",
                        BooleanLiteralExpr(false),
                        Modifier.Keyword.PROTECTED,
                    )
                    changed = true
                }
                if (cls.methods.none { it.nameAsString == "readAdditional" && it.parameters.size == 1 }) {
                    val readM = cls.addMethod("readAdditional", Modifier.Keyword.PUBLIC)
                    readM.addAnnotation("Override")
                    readM.addParameter("net.minecraft.nbt.CompoundNBT", "compound")
                    readM.body.ifPresent { body ->
                        body.addStatement(StaticJavaParser.parseStatement("this.modporterSpawnInitialized = true;"))
                        body.addStatement(StaticJavaParser.parseStatement("super.readAdditional(compound);"))
                    }
                    changed = true
                }
                if (cls.methods.none { it.nameAsString == "onAddedToWorld" && it.parameters.isEmpty() }) {
                    val addedM = cls.addMethod("onAddedToWorld", Modifier.Keyword.PUBLIC)
                    addedM.addAnnotation("Override")
                    addedM.body.ifPresent { body ->
                        body.addStatement(StaticJavaParser.parseStatement("super.onAddedToWorld();"))
                        body.addStatement(
                            StaticJavaParser.parseStatement(
                                "net.minecraft.entity.EntityType<?> modporterEntityType = ((net.minecraft.entity.Entity) this).getType();"
                            )
                        )
                        body.addStatement(
                            StaticJavaParser.parseStatement(
                                "if (this.world instanceof net.minecraft.world.IServerWorld && !this.world.isRemote && !this.modporterSpawnInitialized && modporterEntityType != null && modporterEntityType.getClassification() != net.minecraft.entity.EntityClassification.MISC) { this.modporterSpawnInitialized = true; this.onInitialSpawn((net.minecraft.world.IServerWorld) this.world, this.world.getDifficultyForLocation(this.getPosition()), net.minecraft.entity.SpawnReason.MOB_SUMMONED, null, null); }"
                            )
                        )
                    }
                    changed = true
                }
            }
        }

        // Convert `applyEntityAttributes()` -> public static AttributeModifierMap.MutableAttribute createAttributes()
        val applyMethod = cls.methods.firstOrNull { it.nameAsString == "applyEntityAttributes" }
        if (applyMethod != null) {
            val hasSuperAttr = applyMethod.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "applyEntityAttributes" && it.scope.orElse(null) is com.github.javaparser.ast.expr.SuperExpr
            }
            val attrSpecs = LinkedHashMap<String, Expression?>()
            if (!hasSuperAttr && immediateSuper in setOf(
                    "net.minecraft.entity.monster.EntityMob",
                    "net.minecraft.entity.monster.MonsterEntity",
                )
            ) {
                attrSpecs.putIfAbsent("net.minecraft.entity.ai.attributes.Attributes.ATTACK_DAMAGE", null)
            }
            fun resolveAttrExpr(arg: Expression): String? {
                val rawStr = arg.toString().trim()
                val simpleName = rawStr.substringAfterLast('.')
                attributeMap[simpleName]?.let { return it }
                if (rawStr.startsWith("SharedMonsterAttributes.") ||
                    rawStr.startsWith("Attributes.") ||
                    rawStr.startsWith("net.minecraft.entity.SharedMonsterAttributes.") ||
                    rawStr.startsWith("net.minecraft.entity.ai.attributes.Attributes.")
                ) {
                    return null
                }
                val applyLocals = applyMethod.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                    .map { it.nameAsString }
                    .toSet()
                val nonStaticClsFields = cls.fields
                    .filter { !it.isStatic }
                    .flatMap { it.variables }
                    .map { it.nameAsString }
                    .toSet()
                val hasInvalidRef = arg.findAll(ThisExpr::class.java).isNotEmpty() ||
                    arg.findAll(MethodCallExpr::class.java).any { !it.scope.isPresent || it.scope.get() is ThisExpr } ||
                    arg.findAll(NameExpr::class.java).any { ne ->
                        val p = ne.parentNode.orElse(null)
                        val isCallName = p is MethodCallExpr && p.name === ne
                        val isFieldMember = p is FieldAccessExpr && p.name === ne
                        !isCallName && !isFieldMember && (ne.nameAsString in applyLocals || ne.nameAsString in nonStaticClsFields)
                    }
                return if (hasInvalidRef) null else rawStr
            }
            for (call in applyMethod.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString == "registerAttribute" && call.arguments.size == 1) {
                    val targetAttr = resolveAttrExpr(call.getArgument(0)) ?: continue
                    attrSpecs.putIfAbsent(targetAttr, null)
                }
            }
            for (call in applyMethod.findAll(MethodCallExpr::class.java)) {
                if (call.nameAsString != "setBaseValue" || call.arguments.size != 1) continue
                val attrScope = call.scope.orElse(null) as? MethodCallExpr ?: continue
                if (attrScope.nameAsString !in setOf("getEntityAttribute", "getAttribute", "registerAttribute") ||
                    attrScope.arguments.size != 1
                ) continue
                val targetAttr = resolveAttrExpr(attrScope.getArgument(0)) ?: continue
                val valueExpr = call.getArgument(0).clone()
                val hasInstanceRef = valueExpr.findAll(ThisExpr::class.java).isNotEmpty() ||
                    valueExpr.findAll(MethodCallExpr::class.java).any { !it.scope.isPresent || it.scope.get() is ThisExpr } ||
                    valueExpr.findAll(NameExpr::class.java).any { ne ->
                        val p = ne.parentNode.orElse(null)
                        val isCallName = p is MethodCallExpr && p.name === ne
                        val isFieldMember = p is FieldAccessExpr && p.name === ne
                        !isCallName && !isFieldMember && (
                            cls.fields.any { f -> !f.isStatic && f.variables.any { v -> v.nameAsString == ne.nameAsString } } ||
                                (ne.nameAsString.firstOrNull()?.isLowerCase() == true && p !is FieldAccessExpr)
                            )
                    }
                if (hasInstanceRef) {
                    attrSpecs.putIfAbsent(targetAttr, null)
                } else {
                    attrSpecs[targetAttr] = valueExpr
                }
            }

            val factoryMethod = MethodDeclaration(
                NodeList(Modifier.publicModifier(), Modifier.staticModifier()),
                StaticJavaParser.parseType("net.minecraft.entity.ai.attributes.AttributeModifierMap.MutableAttribute"),
                "createAttributes",
            )
            val body = BlockStmt()
            var curSuper: String? = immediateSuper
            val seenSupers = HashSet<String>()
            var resolvedBase: String? = null
            var extSuper: String? = null
            while (curSuper != null && seenSupers.add(curSuper)) {
                if (hasSuperAttr && curSuper in projectAttrEntityFqns) {
                    resolvedBase = "$curSuper.createAttributes()"
                    break
                }
                val nextSup = projectEntitySupers[curSuper]
                if (nextSup != null) {
                    curSuper = nextSup
                } else if (curSuper in projectEntityFqns) {
                    curSuper = null
                } else {
                    extSuper = curSuper
                    break
                }
            }
            val baseExpr = resolvedBase ?: resolveVanillaAttributeFactoryExpr(extSuper, sdkContext)
            val chain = StringBuilder(baseExpr)
            for ((attr, valueExpr) in attrSpecs) {
                if (valueExpr == null) {
                    chain.append(".createMutableAttribute(").append(attr).append(")")
                } else {
                    chain.append(".createMutableAttribute(").append(attr).append(", ").append(valueExpr).append(")")
                }
            }
            body.addStatement(StaticJavaParser.parseStatement("return $chain;"))
            factoryMethod.setBody(body)
            applyMethod.replace(factoryMethod)
            changed = true
        }

        // AI TemptGoal Set<Item> -> Ingredient + EntityMoveHelper/LookHelper + Entity.tasks/targetTasks -> goalSelector/targetSelector
        for (oce in cls.findAll(ObjectCreationExpr::class.java).toList()) {
            val tName = oce.type.nameAsString
            if ((tName == "EntityAITempt" || tName == "TemptGoal") && oce.arguments.size == 4) {
                val itemArgIdx = if (oce.getArgument(2).toString() in setOf("true", "false")) 3 else 2
                val argExpr = oce.getArgument(itemArgIdx)
                val argType = runCatching { argExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                if ("Ingredient" !in argType && "Ingredient." !in argExpr.toString()) {
                    val isCollection = "Set" in argType || "List" in argType || "Collection" in argType || "Iterable" in argType ||
                        (argType.isEmpty() && argExpr is NameExpr && argExpr.nameAsString.lowercase().let { it.endsWith("items") || "set" in it })
                    val repExpr = if (isCollection) {
                        "net.minecraft.item.crafting.Ingredient.fromItems($argExpr.toArray(new net.minecraft.item.Item[0]))"
                    } else {
                        "net.minecraft.item.crafting.Ingredient.fromItems($argExpr)"
                    }
                    oce.setArgument(itemArgIdx, StaticJavaParser.parseExpression(repExpr))
                    changed = true
                }
            }
        }
        val declaredEntityFieldNames = cls.fields.flatMap { it.variables }.map { it.nameAsString }.toSet()
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            when (fa.nameAsString) {
                "tasks" -> if (fa.scope is ThisExpr || fa.scope is com.github.javaparser.ast.expr.SuperExpr) {
                    fa.setName("goalSelector")
                    changed = true
                }
                "targetTasks" -> if (fa.scope is ThisExpr || fa.scope is com.github.javaparser.ast.expr.SuperExpr) {
                    fa.setName("targetSelector")
                    changed = true
                }
                "moveHelper" -> if (isEntityReceiver(fa.scope, fa, cls, sdkContext)) {
                    fa.setName("moveController")
                    changed = true
                }
            }
        }
        for (ne in cls.findAll(NameExpr::class.java).toList()) {
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            if (isShadowedByLocalOrParam(ne, ne.nameAsString)) continue
            when (ne.nameAsString) {
                "tasks" -> if ("tasks" !in declaredEntityFieldNames) {
                    ne.setName("goalSelector")
                    changed = true
                }
                "targetTasks" -> if ("targetTasks" !in declaredEntityFieldNames) {
                    ne.setName("targetSelector")
                    changed = true
                }
                "moveHelper" -> if ("moveHelper" !in declaredEntityFieldNames) {
                    ne.setName("moveController")
                    changed = true
                }
            }
        }
        val usesRandomYawVelocity = "randomYawVelocity" !in declaredEntityFieldNames && (
            cls.findAll(NameExpr::class.java).any { ne ->
                ne.nameAsString == "randomYawVelocity" &&
                    (ne.parentNode.orElse(null) as? FieldAccessExpr)?.name !== ne &&
                    (ne.parentNode.orElse(null) as? MethodCallExpr)?.name !== ne &&
                    !isShadowedByLocalOrParam(ne, "randomYawVelocity")
            } || cls.findAll(FieldAccessExpr::class.java).any { fa ->
                fa.nameAsString == "randomYawVelocity" && (fa.scope is ThisExpr || fa.scope is com.github.javaparser.ast.expr.SuperExpr)
            }
        )
        if (usesRandomYawVelocity) {
            cls.addFieldWithInitializer("float", "randomYawVelocity", StaticJavaParser.parseExpression("0.0F"), Modifier.Keyword.PROTECTED)
            changed = true
        }
        // Rewrite 3-arg Entity `dropLoot(wasHit, looting, source)` -> `dropLoot(source, wasHit)` and `isEntityInvulnerable` / `getEntityBoundingBox` / `getPositionEyes` / `dropItem`
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            when (call.nameAsString) {
                "dropItem" -> if (call.arguments.size == 2 && (!call.scope.isPresent || call.scope.get().toString() in setOf("this", "super"))) {
                    val a0 = call.getArgument(0)
                    val a1 = call.getArgument(1)
                    val a1Type = runCatching { a1.calculateResolvedType().describe() }.getOrNull()
                    val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                    val isBooleanFlag = a1 is BooleanLiteralExpr || a1Type == "boolean" || a1.toString() in setOf("true", "false")
                    val isStackArg = a0Type?.substringAfterLast('.') == "ItemStack" || ".copy()" in a0.toString()
                    if (!isBooleanFlag && !isStackArg) {
                        val stackExpr = "new net.minecraft.item.ItemStack($a0, $a1)"
                        call.setName("entityDropItem")
                        call.setArguments(NodeList(listOf(StaticJavaParser.parseExpression(stackExpr))))
                        changed = true
                    }
                }
                "dropLoot" -> if (call.arguments.size == 3) {
                    val scopeOk = !call.scope.isPresent || call.scope.get().toString() in setOf("this", "super")
                    if (scopeOk) {
                        call.setArguments(NodeList(call.getArgument(2).clone(), call.getArgument(0).clone()))
                        changed = true
                    }
                }
                "isEntityInvulnerable" -> if (call.arguments.size == 1 && (!call.scope.isPresent || call.scope.get().toString() in setOf("this", "super"))) {
                    call.setName("isInvulnerableTo")
                    changed = true
                }
                "getEntityBoundingBox" -> if (call.arguments.isEmpty() && (!call.scope.isPresent || call.scope.get().toString() in setOf("this", "super"))) {
                    call.setName("getBoundingBox")
                    changed = true
                }
                "getPositionEyes" -> if (call.arguments.size == 1 && (!call.scope.isPresent || call.scope.get().toString() in setOf("this", "super"))) {
                    call.setName("getEyePosition")
                    changed = true
                }
            }
        }

        // 4-arg Entity.move(MoverType, x, y, z) -> 2-arg Entity.move(MoverType, new Vector3d(x, y, z))
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "move" && call.arguments.size == 4 &&
                isEntityReceiver(call.scope.orElse(null), call, cls, sdkContext)
            ) {
                val mt = call.getArgument(0).clone()
                val vec = StaticJavaParser.parseExpression<Expression>(
                    "new net.minecraft.util.math.vector.Vector3d(${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)})"
                )
                call.setArguments(NodeList(mt, vec))
                changed = true
            }
        }

        // Compound/plain assignments to Entity.motionX/Y/Z on true Entity receivers
        for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val assign = stmt.expression as? AssignExpr ?: continue
            val (scopeExpr, axisName) = extractReceiverAndField(assign.target) ?: continue
            if (axisName !in setOf("motionX", "motionY", "motionZ")) continue
            if (scopeExpr == null && assign.target is NameExpr && isShadowedByLocalOrParam(assign.target, axisName)) continue
            if (!isEntityReceiver(scopeExpr, assign, cls, sdkContext)) continue
            val recv = scopeExpr?.toString() ?: "this"
            if (assign.operator == AssignExpr.Operator.ASSIGN && assign.value is AssignExpr) {
                val chained = unwrapChainedMotionAssign(assign, scopeExpr)
                if (chained != null) {
                    val (mx, my, mz) = chained
                    stmt.replace(StaticJavaParser.parseStatement("$recv.setMotion($mx, $my, $mz);"))
                    changed = true
                    continue
                }
            }
            val v = assign.value.toString()
            val newStmt = when (assign.operator) {
                AssignExpr.Operator.PLUS -> when (axisName) {
                    "motionX" -> "$recv.setMotion($recv.getMotion().add($v, 0.0D, 0.0D));"
                    "motionY" -> "$recv.setMotion($recv.getMotion().add(0.0D, $v, 0.0D));"
                    else -> "$recv.setMotion($recv.getMotion().add(0.0D, 0.0D, $v));"
                }
                AssignExpr.Operator.MINUS -> when (axisName) {
                    "motionX" -> "$recv.setMotion($recv.getMotion().subtract($v, 0.0D, 0.0D));"
                    "motionY" -> "$recv.setMotion($recv.getMotion().subtract(0.0D, $v, 0.0D));"
                    else -> "$recv.setMotion($recv.getMotion().subtract(0.0D, 0.0D, $v));"
                }
                AssignExpr.Operator.MULTIPLY -> when (axisName) {
                    "motionX" -> "$recv.setMotion($recv.getMotion().mul($v, 1.0D, 1.0D));"
                    "motionY" -> "$recv.setMotion($recv.getMotion().mul(1.0D, $v, 1.0D));"
                    else -> "$recv.setMotion($recv.getMotion().mul(1.0D, 1.0D, $v));"
                }
                AssignExpr.Operator.ASSIGN -> when (axisName) {
                    "motionX" -> "$recv.setMotion($v, $recv.getMotion().y, $recv.getMotion().z);"
                    "motionY" -> "$recv.setMotion($recv.getMotion().x, $v, $recv.getMotion().z);"
                    else -> "$recv.setMotion($recv.getMotion().x, $recv.getMotion().y, $v);"
                }
                else -> null
            }
            if (newStmt != null) {
                stmt.replace(StaticJavaParser.parseStatement(newStmt))
                changed = true
            }
        }

        // Convert plain writes to `width` / `height` inside this Entity class to EntitySize override helpers (zero reflection)
        var rewroteWidthOrHeight = false
        for (assign in cls.findAll(AssignExpr::class.java).toList()) {
            if (assign.findCompilationUnit().isEmpty) continue
            if (assign.operator != AssignExpr.Operator.ASSIGN) continue
            val (scopeExpr, fieldName) = extractReceiverAndField(assign.target) ?: continue
            if (fieldName !in setOf("width", "height")) continue
            if (scopeExpr != null && scopeExpr !is ThisExpr) continue
            if (scopeExpr == null && assign.target is NameExpr && isShadowedByLocalOrParam(assign.target, fieldName)) continue
            if (assign.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) !== cls) continue
            val setterName = if (fieldName == "width") "modporterSetWidth" else "modporterSetHeight"
            assign.replace(StaticJavaParser.parseExpression("this.$setterName((float) (${assign.value}))"))
            rewroteWidthOrHeight = true
            changed = true
        }
        if (rewroteWidthOrHeight) {
            if (cls.fields.none { f -> f.variables.any { it.nameAsString == "modporterOverrideWidth" } }) {
                cls.addField("Float", "modporterOverrideWidth", Modifier.Keyword.PRIVATE)
            }
            if (cls.fields.none { f -> f.variables.any { it.nameAsString == "modporterOverrideHeight" } }) {
                cls.addField("Float", "modporterOverrideHeight", Modifier.Keyword.PRIVATE)
            }
            if (cls.methods.none { it.nameAsString == "modporterSetWidth" && it.parameters.size == 1 }) {
                val mw = cls.addMethod("modporterSetWidth", Modifier.Keyword.PROTECTED, Modifier.Keyword.FINAL)
                mw.setType("float")
                mw.addParameter("float", "w")
                mw.body.ifPresent {
                    it.addStatement(StaticJavaParser.parseStatement("this.modporterOverrideWidth = w;"))
                    it.addStatement(StaticJavaParser.parseStatement("this.recalculateSize();"))
                    it.addStatement(StaticJavaParser.parseStatement("return w;"))
                }
            }
            if (cls.methods.none { it.nameAsString == "modporterSetHeight" && it.parameters.size == 1 }) {
                val mh = cls.addMethod("modporterSetHeight", Modifier.Keyword.PROTECTED, Modifier.Keyword.FINAL)
                mh.setType("float")
                mh.addParameter("float", "h")
                mh.body.ifPresent {
                    it.addStatement(StaticJavaParser.parseStatement("this.modporterOverrideHeight = h;"))
                    it.addStatement(StaticJavaParser.parseStatement("this.recalculateSize();"))
                    it.addStatement(StaticJavaParser.parseStatement("return h;"))
                }
            }
            if (cls.methods.none { it.nameAsString == "getSize" && it.parameters.size == 1 }) {
                val gs = cls.addMethod("getSize", Modifier.Keyword.PUBLIC)
                gs.addAnnotation("Override")
                gs.setType("net.minecraft.entity.EntitySize")
                gs.addParameter("net.minecraft.entity.Pose", "poseIn")
                gs.body.ifPresent {
                    it.addStatement(StaticJavaParser.parseStatement("net.minecraft.entity.EntitySize base = super.getSize(poseIn);"))
                    it.addStatement(StaticJavaParser.parseStatement("float w = this.modporterOverrideWidth != null ? this.modporterOverrideWidth : base.width;"))
                    it.addStatement(StaticJavaParser.parseStatement("float h = this.modporterOverrideHeight != null ? this.modporterOverrideHeight : base.height;"))
                    it.addStatement(StaticJavaParser.parseStatement("return net.minecraft.entity.EntitySize.flexible(w, h);"))
                }
            }
        }

        // Resolve `IForgeEntity.getEntity()` vs project interface `default <T> getEntity()` clash & `isNonBoss()` on root project Entity
        if (cls.methods.none { it.nameAsString == "getEntity" && it.parameters.isEmpty() }) {
            for (impl in cls.implementedTypes) {
                val iFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, impl)
                val iface = projectInterfaces[iFqn] ?: projectInterfaces[impl.nameAsString] ?: continue
                val defaultGetEntity = iface.methods.firstOrNull { it.isDefault && it.nameAsString == "getEntity" && it.parameters.isEmpty() }
                if (defaultGetEntity != null) {
                    val retType = defaultGetEntity.type.clone()
                    val m = cls.addMethod("getEntity", Modifier.Keyword.PUBLIC)
                    m.addAnnotation("Override")
                    m.setType(retType)
                    m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return this;")) }
                    changed = true
                    break
                }
            }
        }
        if (projectUsesIsNonBoss && !skipTypeRegistration && !superIsProjectEntity &&
            cls.methods.none { it.nameAsString == "isNonBoss" && it.parameters.isEmpty() }
        ) {
            val nb = cls.addMethod("isNonBoss", Modifier.Keyword.PUBLIC)
            nb.setType("boolean")
            nb.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return true;")) }
            changed = true
        }

        if (cls.implementedTypes.any { it.nameAsString == "IMerchant" || it.nameWithScope.endsWith(".IMerchant") }) {
            for (method in cls.methods.toList()) {
                when (method.nameAsString) {
                    "getPos" -> if (method.parameters.isEmpty()) {
                        if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    }
                    "setRecipes" -> if (method.parameters.size == 1) {
                        method.setName("setClientSideOffers")
                        changed = true
                    }
                    "useRecipe" -> if (method.parameters.size == 1) {
                        method.setName("onTrade")
                        changed = true
                    }
                    "getRecipes" -> if (method.parameters.size == 1) {
                        val p0 = method.getParameter(0).nameAsString
                        method.setName("getOffers")
                        method.parameters.clear()
                        method.body.ifPresent { b ->
                            if (b.findAll(NameExpr::class.java).any { it.nameAsString == p0 }) {
                                b.statements.add(0, StaticJavaParser.parseStatement("final net.minecraft.entity.player.PlayerEntity $p0 = this.getCustomer();"))
                            }
                        }
                        changed = true
                    }
                }
            }
            if (cls.methods.none { it.nameAsString == "getYesSound" && it.parameters.isEmpty() }) {
                val m = cls.addMethod("getYesSound", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("net.minecraft.util.SoundEvent")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return net.minecraft.util.SoundEvents.ENTITY_VILLAGER_YES;")) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "getXp" && it.parameters.isEmpty() }) {
                val m = cls.addMethod("getXp", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("int")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return 0;")) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "setXP" && it.parameters.size == 1 }) {
                val m = cls.addMethod("setXP", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("void")
                m.addParameter("int", "xp")
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "hasXPBar" && it.parameters.isEmpty() }) {
                val m = cls.addMethod("hasXPBar", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("boolean")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return false;")) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "getOffers" && it.parameters.isEmpty() }) {
                val m = cls.addMethod("getOffers", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("net.minecraft.item.MerchantOffers")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return new net.minecraft.item.MerchantOffers();")) }
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "setClientSideOffers" && it.parameters.size == 1 }) {
                val m = cls.addMethod("setClientSideOffers", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("void")
                m.addParameter("net.minecraft.item.MerchantOffers", "offers")
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "onTrade" && it.parameters.size == 1 }) {
                val m = cls.addMethod("onTrade", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("void")
                m.addParameter("net.minecraft.item.MerchantOffer", "offer")
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "verifySellingItem" && it.parameters.size == 1 }) {
                val m = cls.addMethod("verifySellingItem", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("void")
                m.addParameter("net.minecraft.item.ItemStack", "stack")
                changed = true
            }
            if (cls.methods.none { it.nameAsString == "getWorld" && it.parameters.isEmpty() }) {
                val m = cls.addMethod("getWorld", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("net.minecraft.world.World")
                m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return this.world;")) }
                changed = true
            }
        }

        // Handle `this.isImmuneToFire = true/false`, `this.isInWeb`, `noClip = pushOutOfBlocks(...)`
        var setImmuneToFireVal: String? = null
        for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
            val assign = stmt.expression as? AssignExpr ?: continue
            val rhsCall = assign.value as? MethodCallExpr
            if (rhsCall != null && rhsCall.nameAsString == "pushOutOfBlocks" && rhsCall.arguments.size == 3 &&
                stmt.parentNode.orElse(null) is BlockStmt
            ) {
                val blk = stmt.parentNode.get() as BlockStmt
                val idx = blk.statements.indexOf(stmt)
                blk.statements.add(idx, StaticJavaParser.parseStatement("$rhsCall;"))
                assign.setValue(StaticJavaParser.parseExpression("false"))
                changed = true
                continue
            }
            val (sc, fn) = extractReceiverAndField(assign.target) ?: continue
            if (fn == "isImmuneToFire" && (sc == null || sc is ThisExpr) && assign.operator == AssignExpr.Operator.ASSIGN) {
                setImmuneToFireVal = assign.value.toString()
                if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                changed = true
            }
        }
        if (setImmuneToFireVal != null && cls.methods.none { it.nameAsString == "isImmuneToFire" && it.parameters.isEmpty() }) {
            val m = cls.addMethod("isImmuneToFire", Modifier.Keyword.PUBLIC)
            m.addAnnotation("Override")
            m.setType("boolean")
            m.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return $setImmuneToFireVal;")) }
            changed = true
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString == "isInWeb" && (fa.scope is ThisExpr || isEntityReceiver(fa.scope, fa, cls, sdkContext))) {
                val p = fa.parentNode.orElse(null)
                if (p is AssignExpr && p.target === fa) {
                    val stmt = p.parentNode.orElse(null) as? ExpressionStmt
                    if (stmt != null && stmt.parentNode.orElse(null) is BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                } else {
                    fa.replace(StaticJavaParser.parseExpression("(${fa.scope}.world.getBlockState(${fa.scope}.getPosition()).getBlock() instanceof net.minecraft.block.WebBlock)"))
                    changed = true
                }
            }
        }
        for (ne in cls.findAll(NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty) continue
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            if (ne.nameAsString == "isInWeb" && !isShadowedByLocalOrParam(ne, "isInWeb")) {
                if (p is AssignExpr && p.target === ne) {
                    val stmt = p.parentNode.orElse(null) as? ExpressionStmt
                    if (stmt != null && stmt.parentNode.orElse(null) is BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                } else {
                    ne.replace(StaticJavaParser.parseExpression("(this.world.getBlockState(this.getPosition()).getBlock() instanceof net.minecraft.block.WebBlock)"))
                    changed = true
                }
            }
        }
        for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.scope.map { it.toString() == "super" }.orElse(false) && mc.arguments.isEmpty()) {
                when (mc.nameAsString) {
                    "initEntityAI" -> {
                        mc.setName("registerGoals")
                        changed = true
                    }
                    "entityInit", "registerData" -> {
                        val isRootAbstractEntity = immediateSuper in setOf(
                            "net.minecraft.entity.Entity",
                            "net.minecraftforge.entity.PartEntity",
                            "ModporterLegacyWorldCompat.MultiPartEntityPart",
                            "net.minecraft.entity.MultiPartEntityPart",
                            "net.minecraft.entity.projectile.EntityThrowable",
                            "net.minecraft.entity.projectile.ThrowableEntity",
                            "net.minecraft.entity.projectile.ProjectileEntity",
                        )
                        if (isRootAbstractEntity) {
                            mc.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                                if (stmt.expression === mc && stmt.parentNode.orElse(null) is BlockStmt) stmt.remove()
                            }
                        } else if (mc.nameAsString == "entityInit") {
                            mc.setName("registerData")
                        }
                        changed = true
                    }
                }
            } else if (isThrowableSubclass && mc.nameAsString == "onHit" && mc.arguments.size == 1 &&
                mc.scope.map { it is ThisExpr }.orElse(true) &&
                cls.methods.none { it.nameAsString == "onHit" && it.parameters.size == 1 }
            ) {
                mc.setName("onImpact")
                changed = true
            }
        }

        // Synthesize `protected boolean inGround = false;` on non-AbstractArrowEntity subclasses referencing `inGround`
        val isArrowSub = cls.extendedTypes.any { it.nameAsString.substringAfterLast('.') in setOf("EntityArrow", "EntityTippedArrow", "AbstractArrowEntity", "ArrowEntity") }
        if (!isArrowSub && cls.fields.none { f -> f.variables.any { it.nameAsString == "inGround" } }) {
            val refsInGround = cls.findAll(FieldAccessExpr::class.java).any {
                it.nameAsString == "inGround" && it.scope is ThisExpr &&
                    it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === cls
            } ||
                cls.findAll(NameExpr::class.java).any { ne ->
                    ne.nameAsString == "inGround" &&
                        ne.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) === cls &&
                        (ne.parentNode.orElse(null) as? FieldAccessExpr)?.name !== ne &&
                        (ne.parentNode.orElse(null) as? MethodCallExpr)?.name !== ne &&
                        !isShadowedByLocalOrParam(ne, "inGround")
                }
            if (refsInGround) {
                cls.addField("boolean", "inGround", Modifier.Keyword.PROTECTED)
                    .variables.first().setInitializer("false")
                changed = true
            }
        }

        // Convert inner `AvoidEntityGoal` and `Goal` subclasses nested inside this Entity class (both named and anonymous)
        for (inner in cls.findAll(ClassOrInterfaceDeclaration::class.java)) {
            if (inner === cls || inner.isInterface) continue
            val innerSupers = inner.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
            if (isAvoidGoalSubclass(innerSupers, sdkContext)) {
                if (rewriteAvoidGoalClass(inner)) changed = true
            } else if (isGoalSubclass(innerSupers, sdkContext)) {
                if (rewriteGoalClass(inner)) changed = true
            }
        }
        for (oce in cls.findAll(com.github.javaparser.ast.expr.ObjectCreationExpr::class.java)) {
            val bodyMembers = oce.anonymousClassBody.orElse(null) ?: continue
            val superFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, oce.type)
            val isTargetAnon = oce.type.nameAsString in setOf("EntityAITarget", "TargetGoal", "EntityAINearestAttackableTarget", "NearestAttackableTargetGoal") ||
                superFqn.substringAfterLast('.') in setOf("EntityAITarget", "TargetGoal", "EntityAINearestAttackableTarget", "NearestAttackableTargetGoal")
            if (isGoalSubclass(listOf(superFqn), sdkContext) || isTargetAnon ||
                superFqn in projectGoalFqns ||
                projectGoalFqns.any { it.substringAfterLast('.') == oce.type.nameAsString } ||
                oce.type.nameAsString.endsWith("Goal") ||
                superFqn.startsWith("net.minecraft.entity.ai.")
            ) {
                if (rewriteGoalMembers(bodyMembers, oce.type.nameAsString, isTargetAnon)) {
                    changed = true
                }
            }
        }

        return changed
    }

    private fun extractReceiverAndField(target: Expression): Pair<Expression?, String>? = when (target) {
        is FieldAccessExpr -> target.scope to target.nameAsString
        is NameExpr -> null to target.nameAsString
        else -> null
    }

    /**
     * Checks whether [scope] refers to an Entity instance rather than an unrelated inner helper
     * class (e.g. a movement target helper declaring its own `posX/Y/Z` fields).
     */
    private fun isEntityReceiver(
        scope: Expression?,
        contextNode: Node,
        entityCls: ClassOrInterfaceDeclaration,
        sdkContext: Forge1122SdkContext?,
    ): Boolean {
        val enclosing = contextNode.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        if (scope == null || scope is ThisExpr) {
            if (enclosing === entityCls) return true
            val cu = entityCls.findCompilationUnit().orElse(null) ?: return false
            val sup = enclosing?.extendedTypes?.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }.orEmpty()
            return isEntitySubclass(sup, sdkContext)
        }
        val scopeStr = scope.toString()
        val resolved = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
        if (resolved != null) {
            return resolved.endsWith(".${entityCls.nameAsString}") ||
                resolved == entityCls.nameAsString ||
                resolved.startsWith("net.minecraft.entity.") ||
                sdkContext?.sourceIndex?.isSubtype(resolved, "net.minecraft.entity.Entity") == true
        }
        // Fallback AST check for unresolved same-file field/param types matching Entity subclasses
        val simpleVar = scopeStr.substringAfterLast('.')
        val fieldDeclType = enclosing?.fields
            ?.flatMap { it.variables }
            ?.firstOrNull { it.nameAsString == simpleVar }
            ?.typeAsString
        if (fieldDeclType != null) {
            return fieldDeclType == entityCls.nameAsString ||
                fieldDeclType.startsWith("Entity") ||
                fieldDeclType.endsWith("Entity")
        }
        return false
    }

    private fun rewriteAvoidGoalClass(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        for (tp in cls.typeParameters) {
            for (bound in tp.typeBound) {
                if (bound.nameAsString == "Entity" || bound.nameWithScope == "net.minecraft.entity.Entity") {
                    bound.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.entity.LivingEntity"))
                    changed = true
                }
            }
        }
        return changed
    }

    private fun rewriteGoalClass(cls: ClassOrInterfaceDeclaration, isTargetGoal: Boolean = false): Boolean {
        val goalSuperNames = cls.extendedTypes.map { it.nameAsString.substringAfterLast('.') }
        val ownFields = cls.fields.flatMap { f -> f.variables.map { v -> v.nameAsString } }.toSet()
        return rewriteGoalMembers(cls.members, goalSuperNames.joinToString(","), isTargetGoal, ownFields)
    }

    private fun rewriteGoalMembers(
        members: NodeList<com.github.javaparser.ast.body.BodyDeclaration<*>>,
        supersHint: String,
        isTargetGoal: Boolean = false,
        ownFields: Set<String> = members.filterIsInstance<FieldDeclaration>().flatMap { f -> f.variables.map { v -> v.nameAsString } }.toSet(),
    ): Boolean {
        var changed = false
        for (method in members.filterIsInstance<MethodDeclaration>()) {
            when (method.nameAsString) {
                "getMutexBits", "setSitting" -> if (method.parameters.isEmpty() || (method.nameAsString == "setSitting" && method.parameters.size == 1)) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "isInterruptible" -> if (method.parameters.isEmpty()) {
                    method.setName("isPreemptible")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "isInterruptible" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("isPreemptible") }
                    changed = true
                }
                "updateTask" -> if (method.parameters.isEmpty()) {
                    method.setName("tick")
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "updateTask" && it.arguments.isEmpty() && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("tick") }
                    changed = true
                }
                "shouldMoveTo" -> if (method.parameters.size == 2 && method.getParameter(0).typeAsString.substringAfterLast('.') == "World") {
                    method.getParameter(0).setType("net.minecraft.world.IWorldReader")
                    changed = true
                }
            }
        }
        val goalSuperNames = supersHint.split(',')
        for (decl in members) {
            if (isTargetGoal && "NearestAttackableTarget" in supersHint) {
                for (sup in decl.findAll(ExplicitConstructorInvocationStmt::class.java).toList()) {
                    if (!sup.isThis && sup.arguments.size == 6) {
                        val a5 = sup.getArgument(5)
                        val encCtor = sup.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
                        val isGuavaPred = a5 is NameExpr && encCtor?.parameters?.any {
                            it.nameAsString == a5.nameAsString && "Predicate" in it.typeAsString && "java.util.function" !in it.typeAsString
                        } == true
                        if (isGuavaPred && "com.google.common.base.Predicate" !in a5.toString()) {
                            sup.setArgument(
                                5,
                                StaticJavaParser.parseExpression(
                                    "(($a5) == null ? null : (java.util.function.Predicate<net.minecraft.entity.LivingEntity>) (modporterE -> (${sup.getArgument(1)}).isInstance(modporterE) && ((com.google.common.base.Predicate) ($a5)).apply(modporterE)))"
                                )
                            )
                            changed = true
                        }
                    }
                }
            }
            for (call in decl.findAll(MethodCallExpr::class.java).toList()) {
                if (call.nameAsString == "setMutexBits" && call.arguments.size == 1) {
                    val mask = call.getArgument(0).toString().toIntOrNull() ?: 1
                    val flags = buildList {
                        if ((mask and 1) != 0) add("net.minecraft.entity.ai.goal.Goal.Flag.MOVE")
                        if ((mask and 2) != 0) add("net.minecraft.entity.ai.goal.Goal.Flag.LOOK")
                        if ((mask and 4) != 0) add("net.minecraft.entity.ai.goal.Goal.Flag.JUMP")
                        if ((mask and 8) != 0) add("net.minecraft.entity.ai.goal.Goal.Flag.TARGET")
                        if (isEmpty()) add("net.minecraft.entity.ai.goal.Goal.Flag.MOVE")
                    }.joinToString(", ")
                    call.setName("setMutexFlags")
                    call.setArguments(NodeList.nodeList(StaticJavaParser.parseExpression<Expression>("java.util.EnumSet.of($flags)")))
                    changed = true
                } else if (call.nameAsString == "isSuitableTarget" && call.arguments.size == 2) {
                    val a1 = call.getArgument(1)
                    val a1Type = runCatching { a1.calculateResolvedType().describe() }.getOrNull()
                    if (a1Type != "net.minecraft.entity.EntityPredicate" && "EntityPredicate" !in a1.toString() &&
                        (a1.isBooleanLiteralExpr || a1Type == "boolean" || a1Type == "java.lang.Boolean")
                    ) {
                        call.setArgument(1, StaticJavaParser.parseExpression("net.minecraft.entity.EntityPredicate.DEFAULT"))
                        changed = true
                    }
                }
            }
            for (fa in decl.findAll(FieldAccessExpr::class.java).toList()) {
                if (("MeleeAttack" in supersHint || "AttackMelee" in supersHint) && "attackTick" !in ownFields &&
                    fa.nameAsString == "attackTick" && fa.scope.toString() in setOf("this", "super")
                ) {
                    fa.setName("swingCooldown")
                    changed = true
                }
            }
            for (ne in decl.findAll(NameExpr::class.java).toList()) {
                val p = ne.parentNode.orElse(null)
                if (("MeleeAttack" in supersHint || "AttackMelee" in supersHint) && "attackTick" !in ownFields &&
                    ne.nameAsString == "attackTick" && !(p is FieldAccessExpr && p.name === ne) && !(p is MethodCallExpr && p.name === ne) &&
                    !isShadowedByLocalOrParam(ne, "attackTick")
                ) {
                    ne.setName("swingCooldown")
                    changed = true
                }
            }
        }
        for (method in members.filterIsInstance<MethodDeclaration>()) {
            if (isTargetGoal && method.nameAsString == "isSuitableTarget" && method.parameters.size == 2 &&
                method.getParameter(1).typeAsString == "boolean"
            ) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            }
        }
        fun isInsideNestedType(node: Node, memberRoot: Node, checkAnonThis: Boolean = false): Boolean {
            var p = node.parentNode.orElse(null)
            while (p != null && p !== memberRoot) {
                if (p is ClassOrInterfaceDeclaration || p is com.github.javaparser.ast.body.EnumDeclaration) return true
                if (checkAnonThis && p is ObjectCreationExpr && p.anonymousClassBody.isPresent) return true
                p = p.parentNode.orElse(null)
            }
            return false
        }
        if (isTargetGoal && "taskOwner" !in ownFields) {
            for (decl in members) {
                if (decl is ClassOrInterfaceDeclaration || decl is com.github.javaparser.ast.body.EnumDeclaration) continue
                for (fa in decl.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString == "taskOwner" && fa.scope.toString() in setOf("this", "super") && !isInsideNestedType(fa, decl, checkAnonThis = true)) {
                        fa.setName("goalOwner")
                        changed = true
                    }
                }
                for (ne in decl.findAll(NameExpr::class.java).toList()) {
                    val p = ne.parentNode.orElse(null)
                    if (ne.nameAsString == "taskOwner" && !(p is FieldAccessExpr && p.name === ne) && !(p is MethodCallExpr && p.name === ne) && !isShadowedByLocalOrParam(ne, "taskOwner") && !isInsideNestedType(ne, decl)) {
                        ne.setName("goalOwner")
                        changed = true
                    }
                }
            }
        }
        val goalEntityTargetField = when {
            isTargetGoal -> "goalOwner"
            goalSuperNames.any { it in setOf("EntityAIWander", "RandomWalkingGoal", "RandomSwimmingGoal") } -> "creature"
            else -> null
        }
        if (goalEntityTargetField != null && "entity" !in ownFields) {
            for (decl in members) {
                if (decl is ClassOrInterfaceDeclaration || decl is com.github.javaparser.ast.body.EnumDeclaration) continue
                for (fa in decl.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString == "entity" && fa.scope.toString() in setOf("this", "super") && !isInsideNestedType(fa, decl, checkAnonThis = true)) {
                        fa.setName(goalEntityTargetField)
                        changed = true
                    }
                }
                for (ne in decl.findAll(NameExpr::class.java).toList()) {
                    val p = ne.parentNode.orElse(null)
                    if (ne.nameAsString == "entity" && !(p is FieldAccessExpr && p.name === ne) && !(p is MethodCallExpr && p.name === ne) && !isShadowedByLocalOrParam(ne, "entity") && !isInsideNestedType(ne, decl)) {
                        ne.setName(goalEntityTargetField)
                        changed = true
                    }
                }
            }
        }
        if (goalSuperNames.any { it in setOf("EntityAINearestAttackableTarget", "NearestAttackableTargetGoal") } && "targetEntity" !in ownFields) {
            for (decl in members) {
                if (decl is ClassOrInterfaceDeclaration || decl is com.github.javaparser.ast.body.EnumDeclaration) continue
                for (fa in decl.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString == "targetEntity" && fa.scope.toString() in setOf("this", "super") && !isInsideNestedType(fa, decl, checkAnonThis = true)) {
                        fa.setName("nearestTarget")
                        changed = true
                    }
                }
                for (ne in decl.findAll(NameExpr::class.java).toList()) {
                    val p = ne.parentNode.orElse(null)
                    if (ne.nameAsString == "targetEntity" && !(p is FieldAccessExpr && p.name === ne) && !(p is MethodCallExpr && p.name === ne) && !isShadowedByLocalOrParam(ne, "targetEntity") && !isInsideNestedType(ne, decl)) {
                        ne.setName("nearestTarget")
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private fun rewriteMovementControllerClass(cls: ClassOrInterfaceDeclaration): Boolean {
        if (cls.fields.any { f -> f.variables.any { it.nameAsString == "entity" } }) return false
        return rewriteMovementControllerMembers(cls.members)
    }

    private fun rewriteMovementControllerMembers(members: NodeList<com.github.javaparser.ast.body.BodyDeclaration<*>>): Boolean {
        var changed = false
        for (decl in members) {
            for (fa in decl.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "entity" && fa.scope.toString() in setOf("this", "super")) {
                    fa.setName("mob")
                    changed = true
                }
            }
            for (ne in decl.findAll(NameExpr::class.java).toList()) {
                val p = ne.parentNode.orElse(null)
                if (ne.nameAsString == "entity" && !(p is FieldAccessExpr && p.name === ne) && !(p is MethodCallExpr && p.name === ne) && !isShadowedByLocalOrParam(ne, "entity")) {
                    ne.setName("mob")
                    changed = true
                }
            }
        }
        return changed
    }

    private fun rewriteParticleClass(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        for (ext in cls.extendedTypes) {
            if (ext.nameAsString == "Particle" || ext.nameWithScope == "net.minecraft.client.particle.Particle") {
                ext.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.particle.SpriteTexturedParticle"))
                changed = true
            }
        }
        for (ctor in cls.constructors) {
            ctor.parameters.firstOrNull { it.typeAsString.substringAfterLast('.') == "World" }
                ?.setType("net.minecraft.client.world.ClientWorld")
                ?.also { changed = true }
            val sup = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            if (sup != null && !sup.isThis && sup.arguments.size in 5..6 &&
                cls.extendedTypes.any { it.nameAsString.substringAfterLast('.') in setOf("BreakingParticle", "ParticleBreaking") }
            ) {
                val itemExpr = sup.getArgument(4).clone()
                val itemType = runCatching { itemExpr.calculateResolvedType().describe() }.getOrNull().orEmpty()
                if (!itemType.endsWith("ItemStack") && "new ItemStack" !in itemExpr.toString()) {
                    sup.setArgument(4, StaticJavaParser.parseExpression("new net.minecraft.item.ItemStack($itemExpr)"))
                }
                if (sup.arguments.size == 6) {
                    sup.arguments.removeAt(5)
                }
                changed = true
            }
        }

        // Rename Particle fields (`particleAge` -> `age`, `particleMaxAge` -> `maxAge`) and map legacy texture fields safely
        for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
            val expr = stmt.expression
            val targetName = ((expr as? AssignExpr)?.target as? NameExpr)?.nameAsString
                ?: ((expr as? AssignExpr)?.target as? FieldAccessExpr)?.nameAsString
            val isTexCall = (expr as? MethodCallExpr)?.nameAsString == "setParticleTextureIndex"
            if (targetName in setOf("particleTextureIndexX", "particleTextureIndexY") || isTexCall) {
                stmt.remove()
                changed = true
            }
        }
        for (method in cls.methods) {
            if (method.nameAsString in setOf("setParticleTextureIndex", "getBrightnessForRender", "shouldDisableDepth", "setParticleTexture")) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            }
        }
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "getParticleIcon" && call.arguments.size == 2) {
                call.arguments.removeAt(1)
                changed = true
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            when (fa.nameAsString) {
                "particleAge" -> { fa.setName("age"); changed = true }
                "particleMaxAge" -> { fa.setName("maxAge"); changed = true }
                "particleTexture" -> { fa.setName("sprite"); changed = true }
                "particleTextureIndexX", "particleTextureIndexY" -> { fa.replace(StaticJavaParser.parseExpression("0")); changed = true }
                "particleTextureJitterX", "particleTextureJitterY" -> { fa.replace(StaticJavaParser.parseExpression("0.0F")); changed = true }
            }
        }
        for (ne in cls.findAll(NameExpr::class.java).toList()) {
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            when (ne.nameAsString) {
                "particleAge" -> { ne.setName("age"); changed = true }
                "particleMaxAge" -> { ne.setName("maxAge"); changed = true }
                "particleTexture" -> { ne.setName("sprite"); changed = true }
                "particleTextureIndexX", "particleTextureIndexY" -> { ne.replace(StaticJavaParser.parseExpression("0")); changed = true }
                "particleTextureJitterX", "particleTextureJitterY" -> { ne.replace(StaticJavaParser.parseExpression("0.0F")); changed = true }
            }
        }

        for (method in cls.methods.toList()) {
            when (method.nameAsString) {
                "getFXLayer" -> {
                    method.setName("getRenderType")
                    method.setType("net.minecraft.client.particle.IParticleRenderType")
                    method.setBody(
                        StaticJavaParser.parseBlock(
                            "{ return this.sprite != null ? net.minecraft.client.particle.IParticleRenderType.PARTICLE_SHEET_TRANSLUCENT : net.minecraft.client.particle.IParticleRenderType.NO_RENDER; }"
                        )
                    )
                    changed = true
                }
                "onUpdate" -> {
                    method.setName("tick")
                    changed = true
                }
                "renderParticle" -> if (method.parameters.size == 8) {
                    val bufName = method.getParameter(0).nameAsString
                    val entName = method.getParameter(1).nameAsString
                    val ptName = method.getParameter(2).nameAsString
                    method.parameters.clear()
                    method.addParameter("com.mojang.blaze3d.vertex.IVertexBuilder", bufName)
                    method.addParameter("net.minecraft.client.renderer.ActiveRenderInfo", "renderInfo")
                    method.addParameter("float", ptName)
                    method.body.ifPresent { body ->
                        for (stmt in body.statements.toList()) {
                            val txt = stmt.toString()
                            if ("bindTexture" in txt || "GlStateManager" in txt || "RenderSystem" in txt ||
                                "buffer.begin(" in txt || "$bufName.begin(" in txt || "Tessellator.getInstance().draw()" in txt
                            ) {
                                stmt.remove()
                            } else if ("super.renderParticle" in txt) {
                                stmt.replace(StaticJavaParser.parseStatement("if (this.sprite != null) super.renderParticle($bufName, renderInfo, $ptName);"))
                            }
                        }
                        val bStr = body.toString()
                        val needRot = setOf("rotationX", "rotationZ", "rotationYZ", "rotationXY", "rotationXZ").any { it in bStr }
                        val locals = mutableListOf<String>()
                        if (entName in bStr) locals += "final net.minecraft.entity.Entity $entName = renderInfo.getRenderViewEntity();"
                        if ("interpPosX" in bStr) locals += "final double interpPosX = renderInfo.getProjectedView().x;"
                        if ("interpPosY" in bStr) locals += "final double interpPosY = renderInfo.getProjectedView().y;"
                        if ("interpPosZ" in bStr) locals += "final double interpPosZ = renderInfo.getProjectedView().z;"
                        if ("cameraViewDir" in bStr) locals += "final net.minecraft.util.math.vector.Vector3d cameraViewDir = new net.minecraft.util.math.vector.Vector3d(renderInfo.getViewVector());"
                        if (needRot) {
                            locals += "final float modporterYawRad = renderInfo.getYaw() * ((float) Math.PI / 180.0F);"
                            locals += "final float modporterPitchRad = renderInfo.getPitch() * ((float) Math.PI / 180.0F);"
                            if ("rotationX" in bStr || "rotationXY" in bStr) locals += "final float rotationX = net.minecraft.util.math.MathHelper.cos(modporterYawRad);"
                            if ("rotationZ" in bStr || "rotationYZ" in bStr) locals += "final float rotationZ = net.minecraft.util.math.MathHelper.cos(modporterPitchRad);"
                            if ("rotationYZ" in bStr) locals += "final float rotationYZ = -net.minecraft.util.math.MathHelper.sin(modporterYawRad) * net.minecraft.util.math.MathHelper.sin(modporterPitchRad);"
                            if ("rotationXY" in bStr) locals += "final float rotationXY = rotationX * net.minecraft.util.math.MathHelper.sin(modporterPitchRad);"
                            if ("rotationXZ" in bStr) locals += "final float rotationXZ = net.minecraft.util.math.MathHelper.sin(modporterYawRad);"
                        }
                        locals.reversed().forEach { body.statements.add(0, StaticJavaParser.parseStatement(it)) }
                    }
                    changed = true
                }
            }
        }
        if (!cls.isAbstract && cls.methods.none { it.nameAsString in setOf("getRenderType", "getFXLayer") && it.parameters.isEmpty() }) {
            val m = cls.addMethod("getRenderType", Modifier.Keyword.PUBLIC)
            m.addAnnotation("Override")
            m.setType("net.minecraft.client.particle.IParticleRenderType")
            m.body.ifPresent {
                it.addStatement(StaticJavaParser.parseStatement("return this.sprite != null ? net.minecraft.client.particle.IParticleRenderType.PARTICLE_SHEET_TRANSLUCENT : net.minecraft.client.particle.IParticleRenderType.PARTICLE_SHEET_OPAQUE;"))
            }
            changed = true
        }
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "setParticleTexture" && call.arguments.size == 1 && call.scope.map { it.toString() == "this" }.orElse(true)) {
                val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === call) {
                    stmt.replace(StaticJavaParser.parseStatement("this.sprite = ${call.getArgument(0)};"))
                    changed = true
                }
            }
        }
        cu.imports.removeIf { it.nameAsString == "net.minecraft.client.renderer.BufferBuilder" }
        return changed
    }

    private fun rewriteParticleFactoryClass(cls: ClassOrInterfaceDeclaration, modelCompatPkg: String): Boolean {
        var changed = false
        val createMethod = cls.methods.firstOrNull { it.nameAsString == "createParticle" && it.parameters.size >= 8 }
        if (createMethod != null) {
            createMethod.annotations.removeIf { it.nameAsString == "Override" }
            val helperFqn = "$modelCompatPkg.ModporterLegacyModels.ILegacyParticleFactory"
            if (cls.implementedTypes.none { it.nameAsString == "ILegacyParticleFactory" }) {
                cls.addImplementedType(StaticJavaParser.parseClassOrInterfaceType(helperFqn))
            }
            if (cls.methods.none { it.nameAsString == "makeParticle" && it.parameters.size == 8 }) {
                val m = cls.addMethod("makeParticle", Modifier.Keyword.PUBLIC)
                m.addAnnotation("Override")
                m.setType("net.minecraft.client.particle.Particle")
                m.addParameter("net.minecraft.particles.IParticleData", "typeIn")
                m.addParameter("net.minecraft.client.world.ClientWorld", "worldIn")
                m.addParameter("double", "x")
                m.addParameter("double", "y")
                m.addParameter("double", "z")
                m.addParameter("double", "xs")
                m.addParameter("double", "ys")
                m.addParameter("double", "zs")
                m.body.ifPresent {
                    it.addStatement(StaticJavaParser.parseStatement("return this.createParticle(0, worldIn, x, y, z, xs, ys, zs);"))
                }
            }
            changed = true
        }
        return changed
    }

    private fun rewritePathNavigatorClass(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        val gpf = cls.methods.firstOrNull { it.nameAsString == "getPathFinder" && it.parameters.isEmpty() }
        if (gpf != null) {
            val mvName = if (gpf.body.map { b -> b.findAll(NameExpr::class.java).any { it.nameAsString == "maxVisitedNodes" } }.orElse(false)) "modporterMaxVisitedNodes" else "maxVisitedNodes"
            gpf.addParameter("int", mvName)
            gpf.findAll(ObjectCreationExpr::class.java).toList().forEach { oce ->
                if (oce.type.nameAsString == "PathFinder" && oce.arguments.size == 1) {
                    oce.addArgument(mvName)
                }
            }
            changed = true
        }
        for (method in cls.methods) {
            when (method.nameAsString) {
                "onUpdateNavigation" -> if (method.parameters.isEmpty()) {
                    method.setName("tick")
                    changed = true
                }
                "removeSunnyPath" -> if (method.parameters.isEmpty()) {
                    method.setName("trimPath")
                    changed = true
                }
                "getPathSearchRange", "canNavigate", "isDirectPathBetweenPoints", "getPathToEntityLiving" -> {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getPathToPos" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
            }
        }
        for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
            val c = stmt.expression as? MethodCallExpr ?: continue
            if (c.nameAsString == "debugPathFinding" && c.arguments.isEmpty() && c.scope.map { it is ThisExpr }.orElse(true)) {
                if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                changed = true
            }
        }
        for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
            when (mc.nameAsString) {
                "onUpdateNavigation" -> if (mc.arguments.isEmpty()) { mc.setName("tick"); changed = true }
                "removeSunnyPath" -> if (mc.arguments.isEmpty()) { mc.setName("trimPath"); changed = true }
                "getCurrentPos" -> if (mc.arguments.isEmpty() && mc.scope.isPresent) {
                    mc.setName("getPosition")
                    mc.addArgument("this.entity")
                    changed = true
                }
                "getPathFinder" -> if (mc.arguments.isEmpty() && mc.scope.map { it is ThisExpr }.orElse(true)) {
                    mc.addArgument("16")
                    changed = true
                }
                "getPathSearchRange" -> if (mc.arguments.isEmpty() && mc.scope.map { it is ThisExpr }.orElse(true)) {
                    mc.replace(StaticJavaParser.parseExpression("((float) this.entity.getAttributeValue(net.minecraft.entity.ai.attributes.Attributes.FOLLOW_RANGE))"))
                    changed = true
                }
            }
        }
        return changed
    }

    private fun rewriteNodeProcessorClass(cls: ClassOrInterfaceDeclaration, superNames: List<String>): Boolean {
        val sup = if (superNames.any { it.substringAfterLast('.') == "NodeProcessor" }) {
            "NodeProcessor"
        } else {
            superNames.firstOrNull { it.substringAfterLast('.') in setOf("WalkNodeProcessor", "FlyNodeProcessor", "SwimNodeProcessor") }
                ?.substringAfterLast('.') ?: "WalkNodeProcessor"
        }
        return rewriteNodeProcessorMembers(sup, cls.members)
    }

    private fun rewriteNodeProcessorMembers(superSimple: String, members: NodeList<com.github.javaparser.ast.body.BodyDeclaration<*>>): Boolean {
        var changed = false
        val methods = members.filterIsInstance<MethodDeclaration>()
        for (m in methods) {
            when (m.nameAsString) {
                "getPathPointToCoords" -> {
                    if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    if (m.parameters.size == 3 && methods.none { it.nameAsString == "modporterLegacyPathPointToCoords" && it.parameters.size == 3 }) {
                        m.setName("modporterLegacyPathPointToCoords")
                        changed = true
                    }
                }
                "findPathOptions", "getPathNodeTypeRaw" -> {
                    if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                }
                "getPathNodeType" -> {
                    if (m.parameters.size == 10 && methods.none { it.nameAsString == "determineNodeType" && it.parameters.size == 10 }) {
                        m.setName("determineNodeType")
                        if (!m.isPublic && !m.isPrivate) {
                            m.setProtected(false)
                            m.setPublic(true)
                        }
                        changed = true
                    } else if (m.parameters.size == 4 &&
                        m.getParameter(0).typeAsString.substringAfterLast('.') in setOf("IBlockAccess", "IBlockReader") &&
                        methods.none { it.nameAsString == "getFloorNodeType" && it.parameters.size == 4 }
                    ) {
                        m.setName("getFloorNodeType")
                        if (!m.isPublic && !m.isPrivate) {
                            m.setProtected(false)
                            m.setPublic(true)
                        }
                        changed = true
                    } else if (m.parameters.size == 12 && methods.none { it.nameAsString == "collectSurroundingNodeTypes" && it.parameters.size == 12 }) {
                        m.setName("collectSurroundingNodeTypes")
                        if (!m.isPublic && !m.isPrivate) {
                            m.setProtected(false)
                            m.setPublic(true)
                        }
                        changed = true
                    } else {
                        if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    }
                }
                "init" -> if (m.parameters.size == 2 && m.getParameter(0).typeAsString.substringAfterLast('.') in setOf("IBlockAccess", "IBlockReader")) {
                    m.setName("func_225578_a_")
                    m.getParameter(0).setType("net.minecraft.world.Region")
                    m.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "init" && it.arguments.size == 2 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { it.setName("func_225578_a_") }
                    changed = true
                }
            }
            for (fa in m.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.nameAsString == "currentEntity" && fa.scope.toString() in setOf("this", "super")) {
                    fa.setName("entity")
                    changed = true
                }
            }
            for (ne in m.findAll(NameExpr::class.java).toList()) {
                val p = ne.parentNode.orElse(null)
                if (ne.nameAsString == "currentEntity" && !(p is FieldAccessExpr && p.name === ne) && !(p is MethodCallExpr && p.name === ne) && !isShadowedByLocalOrParam(ne, "currentEntity")) {
                    ne.setName("entity")
                    changed = true
                }
            }
        }
        val updatedMethods = members.filterIsInstance<MethodDeclaration>()
        if (superSimple == "NodeProcessor") {
            if (updatedMethods.none { it.nameAsString == "func_224768_a" && it.parameters.size == 3 }) {
                val target3 = updatedMethods.firstOrNull {
                    it.nameAsString in setOf("modporterLegacyPathPointToCoords", "getPathPointToCoords") && it.parameters.size == 3
                }
                val body = if (target3 != null) {
                    "{ net.minecraft.pathfinding.PathPoint p = this.${target3.nameAsString}(x, y, z); return p != null ? new net.minecraft.pathfinding.FlaggedPathPoint(p) : null; }"
                } else {
                    "{ net.minecraft.pathfinding.PathPoint p = this.openPoint(net.minecraft.util.math.MathHelper.floor(x), net.minecraft.util.math.MathHelper.floor(y), net.minecraft.util.math.MathHelper.floor(z)); return p != null ? new net.minecraft.pathfinding.FlaggedPathPoint(p) : null; }"
                }
                members.add(StaticJavaParser.parseBodyDeclaration("@Override public net.minecraft.pathfinding.FlaggedPathPoint func_224768_a(double x, double y, double z) $body"))
                changed = true
            }
            if (updatedMethods.none { it.nameAsString == "func_222859_a" && it.parameters.size == 2 }) {
                members.add(StaticJavaParser.parseBodyDeclaration("@Override public int func_222859_a(net.minecraft.pathfinding.PathPoint[] pathOptions, net.minecraft.pathfinding.PathPoint currentPoint) { return 0; }"))
                changed = true
            }
            if (updatedMethods.none { it.nameAsString == "determineNodeType" && it.parameters.size == 10 }) {
                members.add(StaticJavaParser.parseBodyDeclaration("@Override public net.minecraft.pathfinding.PathNodeType determineNodeType(net.minecraft.world.IBlockReader blockaccessIn, int x, int y, int z, net.minecraft.entity.MobEntity entitylivingIn, int xSize, int ySize, int zSize, boolean canBreakDoorsIn, boolean canEnterDoorsIn) { return net.minecraft.pathfinding.PathNodeType.OPEN; }"))
                changed = true
            }
            if (updatedMethods.none { it.nameAsString == "getFloorNodeType" && it.parameters.size == 4 }) {
                members.add(StaticJavaParser.parseBodyDeclaration("@Override public net.minecraft.pathfinding.PathNodeType getFloorNodeType(net.minecraft.world.IBlockReader blockaccessIn, int x, int y, int z) { return net.minecraft.pathfinding.PathNodeType.OPEN; }"))
                changed = true
            }
        }
        val hasEntityGetPathNodeType = updatedMethods.any {
            it.nameAsString == "getPathNodeType" && it.parameters.size == 4 &&
                it.getParameter(0).typeAsString.substringAfterLast('.') in setOf("Entity", "EntityLiving", "MobEntity", "LivingEntity")
        }
        for (m in members.filterIsInstance<MethodDeclaration>()) {
            for (mc in m.findAll(MethodCallExpr::class.java).toList()) {
                if (mc.nameAsString == "getPathNodeType" && mc.arguments.size == 4 &&
                    mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)
                ) {
                    val isSuper = mc.scope.map { it.toString() == "super" }.orElse(false)
                    val a0Str = mc.getArgument(0).toString()
                    if (isSuper || (m.nameAsString != "getFloorNodeType" && !hasEntityGetPathNodeType && a0Str !in setOf("this.entity", "entity"))) {
                        mc.setName("getFloorNodeType")
                        changed = true
                    }
                } else if (mc.nameAsString == "getPathNodeType" && mc.arguments.size == 12 &&
                    mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)
                ) {
                    mc.setName("collectSurroundingNodeTypes")
                    changed = true
                } else if (mc.nameAsString == "getPathNodeTypeRaw" && mc.arguments.size == 4 &&
                    mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)
                ) {
                    mc.replace(
                        StaticJavaParser.parseExpression(
                            "net.minecraft.pathfinding.WalkNodeProcessor.func_237238_b_(${mc.getArgument(0)}, new net.minecraft.util.math.BlockPos(${mc.getArgument(1)}, ${mc.getArgument(2)}, ${mc.getArgument(3)}))"
                        )
                    )
                    changed = true
                } else if (mc.nameAsString == "checkNeighborBlocks" && mc.arguments.size == 5 &&
                    mc.scope.map { it.toString() in setOf("this", "super") }.orElse(true)
                ) {
                    mc.replace(
                        StaticJavaParser.parseExpression(
                            "net.minecraft.pathfinding.WalkNodeProcessor.getSurroundingDanger(${mc.getArgument(0)}, new net.minecraft.util.math.BlockPos.Mutable(${mc.getArgument(1)}, ${mc.getArgument(2)}, ${mc.getArgument(3)}), ${mc.getArgument(4)})"
                        )
                    )
                    changed = true
                }
            }
        }
        return changed
    }

    private fun rewriteEffectClass(cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        for (ctor in cls.constructors) {
            val sup = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            if (sup != null && !sup.isThis && sup.arguments.size == 2) {
                val badArg = sup.getArgument(0)
                val badType = runCatching { badArg.calculateResolvedType().describe() }.getOrNull()
                if (badType != "net.minecraft.potion.EffectType" && "EffectType" !in badArg.toString()) {
                    sup.setArgument(0, StaticJavaParser.parseExpression("(($badArg) ? net.minecraft.potion.EffectType.HARMFUL : net.minecraft.potion.EffectType.BENEFICIAL)"))
                    changed = true
                }
            }
            for (stmt in ctor.body.statements.toList()) {
                val mc = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
                if ((mc.nameAsString == "setPotionName" && mc.arguments.size == 1) ||
                    (mc.nameAsString == "setBeneficial" && mc.arguments.isEmpty())
                ) {
                    stmt.remove()
                    changed = true
                }
            }
        }
        for (mc in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (mc.findCompilationUnit().isEmpty) continue
            if ((mc.nameAsString == "setPotionName" && mc.arguments.size == 1) || (mc.nameAsString == "setBeneficial" && mc.arguments.isEmpty())) {
                val stmt = mc.findAncestor(ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === mc) {
                    if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                    changed = true
                } else if (mc.scope.isPresent) {
                    mc.replace(mc.scope.get().clone())
                    changed = true
                }
            } else if (mc.nameAsString == "registerPotionAttributeModifier" && mc.arguments.size == 4) {
                val op = mc.getArgument(3)
                mc.setName("addAttributesModifier")
                if ("Operation" !in op.toString()) {
                    mc.setArgument(3, StaticJavaParser.parseExpression("net.minecraft.entity.ai.attributes.AttributeModifier.Operation.byId($op)"))
                }
                changed = true
            }
        }
        for (method in cls.methods) {
            if (method.nameAsString == "renderInventoryEffect" && method.parameters.size == 5) {
                val p0 = method.getParameter(0).clone()
                val p1Name = method.getParameter(1).nameAsString
                val p2 = method.getParameter(2).clone()
                val p3 = method.getParameter(3).clone()
                val p4 = method.getParameter(4).clone()
                val msName = if (method.parameters.any { it.nameAsString == "mStack" }) "modporterMatrixStack" else "mStack"
                method.parameters.clear()
                method.addParameter(p0)
                method.addParameter("net.minecraft.client.gui.DisplayEffectsScreen<?>", p1Name)
                method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", msName)
                method.addParameter(p2)
                method.addParameter(p3)
                method.addParameter(p4)
                changed = true
            } else if (method.nameAsString == "renderHUDEffect" && method.parameters.size == 6) {
                val p0 = method.getParameter(0).clone()
                val p1 = method.getParameter(1).clone()
                val p2 = method.getParameter(2).clone()
                val p3 = method.getParameter(3).clone()
                val p4 = method.getParameter(4).clone()
                val p5 = method.getParameter(5).clone()
                val msName = if (method.parameters.any { it.nameAsString == "mStack" }) "modporterMatrixStack" else "mStack"
                method.parameters.clear()
                method.addParameter(p0)
                method.addParameter(p1)
                method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", msName)
                method.addParameter(p2)
                method.addParameter(p3)
                method.addParameter(p4)
                method.addParameter(p5)
                changed = true
            }
        }
        return changed
    }

    private fun rewriteAnonymousEntityModel(oce: ObjectCreationExpr): Boolean {
        var changed = false
        val body = oce.anonymousClassBody.orElse(null) ?: return false
        for (m in body.filterIsInstance<MethodDeclaration>().toList()) {
            if (m.nameAsString == "render" && m.parameters.size == 7) {
                val scaleExpr = m.getParameter(6).nameAsString
                val renderedBoxes = m.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString == "render" && it.arguments.size == 1 && it.scope.isPresent }
                    .mapNotNull { it.scope.orElse(null)?.clone() }
                    .distinctBy { it.toString() }
                m.parameters.clear()
                m.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStackIn")
                m.addParameter("com.mojang.blaze3d.vertex.IVertexBuilder", "bufferIn")
                m.addParameter("int", "packedLightIn")
                m.addParameter("int", "packedOverlayIn")
                m.addParameter("float", "red")
                m.addParameter("float", "green")
                m.addParameter("float", "blue")
                m.addParameter("float", "alpha")
                val nb = BlockStmt()
                for (boxScope in renderedBoxes) {
                    nb.addStatement(StaticJavaParser.parseStatement("$boxScope.render(matrixStackIn, bufferIn, packedLightIn, packedOverlayIn, red, green, blue, alpha);"))
                }
                m.setBody(nb)
                changed = true
            }
        }
        val methods = body.filterIsInstance<MethodDeclaration>()
        if (methods.none { it.nameAsString == "setRotationAngles" && it.parameters.size == 6 }) {
            val stub = StaticJavaParser.parseBodyDeclaration(
                "@Override public void setRotationAngles(net.minecraft.entity.Entity entityIn, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch) {}"
            )
            body.add(stub)
            changed = true
        }
        if (methods.none { it.nameAsString == "render" && it.parameters.size == 8 }) {
            val stub = StaticJavaParser.parseBodyDeclaration(
                "@Override public void render(com.mojang.blaze3d.matrix.MatrixStack matrixStackIn, com.mojang.blaze3d.vertex.IVertexBuilder bufferIn, int packedLightIn, int packedOverlayIn, float red, float green, float blue, float alpha) {}"
            )
            body.add(stub)
            changed = true
        }
        return changed
    }

    private fun rewriteEntityModelClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        projectModelFqns: Set<String> = emptySet(),
        projectBipedModelFqns: Set<String> = emptySet(),
        modelCompatPkg: String = "",
        projectModelRendererFqns: Set<String> = emptySet(),
        sdkContext: Forge1122SdkContext? = null,
    ): Boolean {
        var changed = false
        val modelRendererSimpleNames = setOf("ModelRenderer") + projectModelRendererFqns.map { it.substringAfterLast('.') }
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val clsFqn = if (pkg.isEmpty()) cls.nameAsString else "$pkg.${cls.nameAsString}"
        val isBiped = clsFqn in projectBipedModelFqns ||
            cls.extendedTypes.any { it.nameAsString in setOf("ModelBiped", "BipedModel", "ModelPlayer", "PlayerModel") }
        val isExplicitBiped = cls.extendedTypes.any { it.nameAsString in setOf("ModelBiped", "BipedModel") }
        val rawInferredType = inferModelEntityType(cls)
        val targetEntityType = when {
            isBiped && (rawInferredType == null || rawInferredType == "Entity" || rawInferredType == "net.minecraft.entity.Entity") ->
                "net.minecraft.entity.LivingEntity"
            else -> rawInferredType ?: "net.minecraft.entity.Entity"
        }
        val useGenericParam = targetEntityType == "net.minecraft.entity.Entity" ||
            targetEntityType == "Entity" ||
            targetEntityType == "net.minecraft.entity.LivingEntity"
        val firstTpHasEntityBound = cls.typeParameters.firstOrNull()?.typeBound?.any { b ->
            val bFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, b)
            bFqn in knownEntityBaseClasses || bFqn.startsWith("net.minecraft.entity.")
        } ?: false
        val hasSetLivingAnimations = cls.methods.any { it.nameAsString == "setLivingAnimations" && it.parameters.size == 4 }
        val hasRawModelSuper = cls.extendedTypes.any { ext ->
            val extFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext)
            val isKnownModelBase = ext.nameAsString in setOf(
                "ModelBase", "ModelQuadruped", "ModelBiped", "ModelPlayer", "ModelChicken",
                "EntityModel", "QuadrupedModel", "BipedModel", "PlayerModel", "ChickenModel",
            )
            val isGenericProjectModel = extFqn in projectModelFqns ||
                projectModelFqns.any { it.substringAfterLast('.') == ext.nameAsString }
            (isKnownModelBase || isGenericProjectModel) && ext.typeArguments.isEmpty
        }
        val addedGenericParam = if (useGenericParam && hasRawModelSuper && cls.typeParameters.isEmpty()) {
            val bound = if (isBiped || hasSetLivingAnimations) "net.minecraft.entity.LivingEntity" else "net.minecraft.entity.Entity"
            cls.addTypeParameter("T extends $bound")
            changed = true
            true
        } else false
        val isQuadruped = cls.extendedTypes.any { it.nameAsString in setOf("ModelQuadruped", "QuadrupedModel") }
        val modelArgType = when {
            addedGenericParam -> "T"
            useGenericParam && firstTpHasEntityBound -> cls.typeParameters.first().nameAsString
            else -> targetEntityType
        }
        for (ext in cls.extendedTypes) {
            val extFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, ext)
            val isKnownModelBase = ext.nameAsString in setOf(
                "ModelBase", "ModelQuadruped", "ModelBiped", "ModelPlayer", "ModelChicken",
                "EntityModel", "QuadrupedModel", "BipedModel", "PlayerModel", "ChickenModel",
            )
            val isGenericProjectModel = extFqn in projectModelFqns ||
                projectModelFqns.any { it.substringAfterLast('.') == ext.nameAsString }
            if ((isKnownModelBase || isGenericProjectModel) && ext.typeArguments.isEmpty) {
                ext.setTypeArguments(StaticJavaParser.parseType(modelArgType))
                changed = true
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java)) {
            if (fa.nameAsString == "isRiding") {
                fa.setName("isSitting")
                changed = true
            }
        }
        for (ne in cls.findAll(NameExpr::class.java)) {
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            if (ne.nameAsString == "isRiding" && cls.fields.none { f -> f.variables.any { it.nameAsString == "isRiding" } }) {
                ne.setName("isSitting")
                changed = true
            }
        }
        for (method in cls.methods) {
            if (method.nameAsString == "postRenderArm" && method.parameters.size == 2) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) {
                    changed = true
                }
            } else if (method.nameAsString == "setLivingAnimations" && method.parameters.size == 4) {
                val p0 = method.getParameter(0)
                val p0Str = p0.typeAsString.substringAfterLast('.')
                if (p0Str in setOf("EntityLivingBase", "LivingEntity", "Entity") && p0.typeAsString != modelArgType) {
                    p0.setType(StaticJavaParser.parseType(modelArgType))
                    changed = true
                }
            }
        }
        if (isExplicitBiped) {
            for (ctor in cls.constructors) {
                val first = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (first == null) {
                    ctor.body.addStatement(0, StaticJavaParser.parseExplicitConstructorInvocationStmt("super(0.0F);"))
                    changed = true
                } else if (!first.isThis && first.arguments.isEmpty()) {
                    first.addArgument("0.0F")
                    changed = true
                }
            }
        }

        if (isQuadruped) {
            for (ctor in cls.constructors) {
                val superStmt = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (superStmt != null && !superStmt.isThis && superStmt.arguments.size == 2) {
                    val arg0 = superStmt.getArgument(0).clone()
                    val arg1 = superStmt.getArgument(1).clone()
                    superStmt.setArguments(
                        NodeList(
                            arg0,
                            arg1,
                            StaticJavaParser.parseExpression("false"),
                            StaticJavaParser.parseExpression("4.0F"),
                            StaticJavaParser.parseExpression("8.0F"),
                            StaticJavaParser.parseExpression("2.0F"),
                            StaticJavaParser.parseExpression("2.0F"),
                            StaticJavaParser.parseExpression("24"),
                        )
                    )
                    changed = true
                }
            }
            val declaredFields = cls.fields.flatMap { it.variables }.map { it.nameAsString }.toSet()
            val quadrupedFieldMap = mapOf(
                "head" to "headModel",
                "leg1" to "legBackRight",
                "leg2" to "legBackLeft",
                "leg3" to "legFrontRight",
                "leg4" to "legFrontLeft",
            ).filterKeys { it !in declaredFields }
            for (fa in cls.findAll(FieldAccessExpr::class.java)) {
                val mapped = quadrupedFieldMap[fa.nameAsString] ?: continue
                if (fa.scope is ThisExpr) {
                    fa.setName(mapped)
                    changed = true
                }
            }
            for (ne in cls.findAll(NameExpr::class.java)) {
                val p = ne.parentNode.orElse(null)
                if (p is FieldAccessExpr && p.name === ne) continue
                if (p is MethodCallExpr && p.name === ne) continue
                val mapped = quadrupedFieldMap[ne.nameAsString] ?: continue
                ne.setName(mapped)
                changed = true
            }
        }

        val renderMethod = cls.methods.firstOrNull {
            it.nameAsString == "render" && it.parameters.size == 7
        }
        val setRotationMethod = cls.methods.firstOrNull {
            it.nameAsString == "setRotationAngles" && it.parameters.size == 7
        }

        if (setRotationMethod != null && setRotationMethod.parameters.size == 7) {
            val entityParam = setRotationMethod.getParameter(6)
            val eType = if (useGenericParam) StaticJavaParser.parseType("T") else entityParam.type.clone()
            val pNames = setRotationMethod.parameters.map { it.nameAsString }
            setRotationMethod.parameters.clear()
            setRotationMethod.addParameter(eType, pNames[6])
            setRotationMethod.addParameter("float", pNames[0])
            setRotationMethod.addParameter("float", pNames[1])
            setRotationMethod.addParameter("float", pNames[2])
            setRotationMethod.addParameter("float", pNames[3])
            setRotationMethod.addParameter("float", pNames[4])
            setRotationMethod.findAll(MethodCallExpr::class.java)
                .filter { it.nameAsString == "setRotationAngles" && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                .forEach { it.findAncestor(ExpressionStmt::class.java).ifPresent { stmt -> stmt.remove() } }
            val scaleParamName = pNames[5]
            if (scaleParamName != pNames[4] &&
                setRotationMethod.body.map { body ->
                    body.findAll(NameExpr::class.java).any { ne ->
                        ne.nameAsString == scaleParamName &&
                            (ne.parentNode.orElse(null) as? FieldAccessExpr)?.name !== ne &&
                            (ne.parentNode.orElse(null) as? MethodCallExpr)?.name !== ne
                    }
                }.orElse(false)
            ) {
                setRotationMethod.body.ifPresent { body ->
                    body.addStatement(0, StaticJavaParser.parseStatement("final float $scaleParamName = 0.0625F;"))
                }
            }
            changed = true
        }

        if (renderMethod != null) {
            val origRenderParams = renderMethod.parameters.map { it.nameAsString }
            val origRenderEntityType = renderMethod.getParameter(0).type.clone()
            val scaleExpr = renderMethod.getParameter(6).nameAsString
            val hasIsChildBranch = "isChild" in renderMethod.toString()
            val fieldTypesByName = cls.fields.flatMap { f ->
                val t = f.elementType.asString().substringAfterLast('.')
                f.variables.map { v -> v.nameAsString to t }
            }.toMap()
            fun isNonModelRendererCustomField(scope: Expression): Boolean {
                val baseName = when (scope) {
                    is com.github.javaparser.ast.expr.ArrayAccessExpr -> scope.name.toString().removePrefix("this.")
                    else -> scope.toString().removePrefix("this.")
                }
                val fType = fieldTypesByName[baseName] ?: return false
                return fType !in modelRendererSimpleNames && "ModelRenderer" in fType
            }
            fun isInsideLoop(node: com.github.javaparser.ast.Node, stop: com.github.javaparser.ast.Node): Boolean {
                var cur = node.parentNode.orElse(null)
                while (cur != null && cur !== stop) {
                    if (cur is com.github.javaparser.ast.stmt.ForStmt ||
                        cur is com.github.javaparser.ast.stmt.ForEachStmt ||
                        cur is com.github.javaparser.ast.stmt.WhileStmt ||
                        cur is com.github.javaparser.ast.stmt.DoStmt
                    ) {
                        return true
                    }
                    cur = cur.parentNode.orElse(null)
                }
                return false
            }
            val hasLoopRenderCall = renderMethod.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "render" && it.arguments.size == 1 && isInsideLoop(it, renderMethod)
            }
            val hasCustomStandaloneRenderCall = renderMethod.findAll(MethodCallExpr::class.java).any {
                it.nameAsString == "render" && it.arguments.size == 1 &&
                    it.scope.map { s -> isNonModelRendererCustomField(s) }.orElse(false)
            }
            val renderedBoxes = if (hasLoopRenderCall || hasCustomStandaloneRenderCall) {
                emptyList()
            } else {
                renderMethod.findAll(MethodCallExpr::class.java)
                    .filter {
                        it.nameAsString == "render" &&
                            it.arguments.size == 1 &&
                            it.scope.map { s -> s.toString() != "super" && !isNonModelRendererCustomField(s) }.orElse(false)
                    }
                    .mapNotNull { it.scope.orElse(null)?.clone() }
                    .distinctBy { it.toString() }
            }

            renderMethod.parameters.clear()
            renderMethod.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStackIn")
            renderMethod.addParameter("com.mojang.blaze3d.vertex.IVertexBuilder", "bufferIn")
            renderMethod.addParameter("int", "packedLightIn")
            renderMethod.addParameter("int", "packedOverlayIn")
            renderMethod.addParameter("float", "red")
            renderMethod.addParameter("float", "green")
            renderMethod.addParameter("float", "blue")
            renderMethod.addParameter("float", "alpha")

            val newBody = BlockStmt()
            if (renderedBoxes.isNotEmpty()) {
                if (hasIsChildBranch) {
                    val childBlock = BlockStmt()
                    childBlock.addStatement(StaticJavaParser.parseStatement("matrixStackIn.push();"))
                    childBlock.addStatement(StaticJavaParser.parseStatement("matrixStackIn.scale(0.5F, 0.5F, 0.5F);"))
                    childBlock.addStatement(StaticJavaParser.parseStatement("matrixStackIn.translate(0.0D, 1.5D, 0.0D);"))
                    for (boxScope in renderedBoxes) {
                        childBlock.addStatement(
                            StaticJavaParser.parseStatement(
                                "$boxScope.render(matrixStackIn, bufferIn, packedLightIn, packedOverlayIn, red, green, blue, alpha);"
                            )
                        )
                    }
                    childBlock.addStatement(StaticJavaParser.parseStatement("matrixStackIn.pop();"))
                    val adultBlock = BlockStmt()
                    for (boxScope in renderedBoxes) {
                        adultBlock.addStatement(
                            StaticJavaParser.parseStatement(
                                "$boxScope.render(matrixStackIn, bufferIn, packedLightIn, packedOverlayIn, red, green, blue, alpha);"
                            )
                        )
                    }
                    newBody.addStatement(
                        com.github.javaparser.ast.stmt.IfStmt(
                            StaticJavaParser.parseExpression("this.isChild"),
                            childBlock,
                            adultBlock,
                        )
                    )
                } else {
                    for (boxScope in renderedBoxes) {
                        newBody.addStatement(
                            StaticJavaParser.parseStatement(
                                "$boxScope.render(matrixStackIn, bufferIn, packedLightIn, packedOverlayIn, red, green, blue, alpha);"
                            )
                        )
                    }
                }
            } else {
                for (call in renderMethod.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "render" && call.arguments.size == 1 && call.getArgument(0).toString() == scaleExpr) {
                        val scope = call.scope.orElse(null)
                        if (scope != null && !isNonModelRendererCustomField(scope)) {
                            call.setArguments(
                                NodeList(
                                    StaticJavaParser.parseExpression("matrixStackIn"),
                                    StaticJavaParser.parseExpression("bufferIn"),
                                    StaticJavaParser.parseExpression("packedLightIn"),
                                    StaticJavaParser.parseExpression("packedOverlayIn"),
                                    StaticJavaParser.parseExpression("red"),
                                    StaticJavaParser.parseExpression("green"),
                                    StaticJavaParser.parseExpression("blue"),
                                    StaticJavaParser.parseExpression("alpha"),
                                )
                            )
                        }
                    }
                }
                if (newBody.statements.isEmpty()) {
                    val isDirectAbstractModel = cls.extendedTypes.any {
                        it.nameAsString.substringAfterLast('.') in setOf("EntityModel", "ModelBase", "Model")
                    }
                    renderMethod.body.ifPresent { orig ->
                        for (stmt in orig.statements) {
                            val txt = stmt.toString()
                            if ("setRotationAngles(" in txt) continue
                            val exprStmtCall = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr
                            if (isDirectAbstractModel && exprStmtCall != null &&
                                exprStmtCall.nameAsString == "render" &&
                                exprStmtCall.arguments.size == 7 &&
                                exprStmtCall.scope.map { it.toString() == "super" }.orElse(false)
                            ) {
                                continue
                            }
                            val clonedStmt = stmt.clone()
                            for (mc in clonedStmt.findAll(MethodCallExpr::class.java).toList()) {
                                if (mc.nameAsString == "render" && mc.arguments.size == 7 &&
                                    mc.scope.map { it.toString() == "super" }.orElse(false)
                                ) {
                                    mc.replace(
                                        StaticJavaParser.parseExpression(
                                            "super.render(matrixStackIn, bufferIn, packedLightIn, packedOverlayIn, red, green, blue, alpha)"
                                        )
                                    )
                                }
                            }
                            newBody.addStatement(clonedStmt)
                        }
                    }
                }
            }
            renderMethod.setBody(newBody)
            if (renderedBoxes.isEmpty()) {
                fun isFreeParamRef(node: com.github.javaparser.ast.Node, name: String): Boolean =
                    node.findAll(NameExpr::class.java).any { ne ->
                        if (ne.nameAsString != name) return@any false
                        val p = ne.parentNode.orElse(null)
                        if (p is FieldAccessExpr && p.name === ne) return@any false
                        if (p is MethodCallExpr && p.name === ne) return@any false
                        !isShadowedByLocalOrParam(ne, name)
                    }
                val captureFields = listOf(
                    "modporterLastEntity" to "net.minecraft.entity.Entity",
                    "modporterLastLimbSwing" to "float",
                    "modporterLastLimbSwingAmount" to "float",
                    "modporterLastAgeInTicks" to "float",
                    "modporterLastNetHeadYaw" to "float",
                    "modporterLastHeadPitch" to "float",
                )
                val usedIndices = (0..5).filter { i -> isFreeParamRef(newBody, origRenderParams[i]) }
                if (usedIndices.isNotEmpty()) {
                    for ((fName, fType) in captureFields) {
                        if (cls.fields.none { f -> f.variables.any { v -> v.nameAsString == fName } }) {
                            cls.addField(StaticJavaParser.parseType(fType), fName, Modifier.Keyword.PRIVATE)
                        }
                    }
                    var setRot6 = cls.methods.firstOrNull { it.nameAsString == "setRotationAngles" && it.parameters.size == 6 }
                    if (setRot6 == null) {
                        val tStr = cls.typeParameters.firstOrNull()?.nameAsString
                            ?: cls.extendedTypes.firstOrNull()?.typeArguments?.orElse(null)?.firstOrNull()?.toString()
                        if (!tStr.isNullOrBlank()) {
                            val m = cls.addMethod("setRotationAngles", Modifier.Keyword.PUBLIC)
                            m.addAnnotation("Override")
                            m.addParameter(StaticJavaParser.parseType(tStr), "entityIn")
                            m.addParameter("float", "limbSwing")
                            m.addParameter("float", "limbSwingAmount")
                            m.addParameter("float", "ageInTicks")
                            m.addParameter("float", "netHeadYaw")
                            m.addParameter("float", "headPitch")
                            val b = BlockStmt()
                            b.addStatement(StaticJavaParser.parseStatement("super.setRotationAngles(entityIn, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);"))
                            m.setBody(b)
                            setRot6 = m
                        }
                    }
                    setRot6?.body?.ifPresent { rotBody ->
                        val sNames = setRot6.parameters.map { it.nameAsString }
                        var insIdx = 0
                        for (i in 0..5) {
                            val fName = captureFields[i].first
                            if ("this.$fName" !in rotBody.toString()) {
                                rotBody.addStatement(insIdx++, StaticJavaParser.parseStatement("this.$fName = ${sNames[i]};"))
                            }
                        }
                    }
                    var bodyIns = 0
                    for (i in usedIndices) {
                        val pName = origRenderParams[i]
                        if (i == 0) {
                            val initExpr = if (origRenderEntityType.asString().substringAfterLast('.') == "Entity") {
                                "this.modporterLastEntity"
                            } else {
                                "(${origRenderEntityType}) this.modporterLastEntity"
                            }
                            newBody.addStatement(bodyIns++, StaticJavaParser.parseStatement("final $origRenderEntityType $pName = $initExpr;"))
                            newBody.addStatement(bodyIns++, StaticJavaParser.parseStatement("if ($pName == null) return;"))
                        } else {
                            newBody.addStatement(bodyIns++, StaticJavaParser.parseStatement("final float $pName = this.${captureFields[i].first};"))
                        }
                    }
                }
                if (origRenderParams.size >= 7 &&
                    origRenderParams[6] !in usedIndices.map { origRenderParams[it] } &&
                    isFreeParamRef(newBody, scaleExpr)
                ) {
                    newBody.addStatement(0, StaticJavaParser.parseStatement("final float $scaleExpr = 0.0625F;"))
                }
            }
            changed = true
        }
        val modelRendererFields = cls.fields.filter {
            val base = it.elementType.asString().substringAfterLast('.')
            base in modelRendererSimpleNames
        }
            .flatMap { it.variables.map { v -> v.nameAsString } }
            .toSet()
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "render" && call.arguments.size == 1 && call.scope.isPresent) {
                val sc = call.scope.get()
                val scopeName = when (sc) {
                    is com.github.javaparser.ast.expr.ArrayAccessExpr -> sc.name.toString().removePrefix("this.")
                    else -> sc.toString().removePrefix("this.")
                }
                val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                if (scopeName in modelRendererFields ||
                    sType == "net.minecraft.client.renderer.model.ModelRenderer" ||
                    sType == "net.minecraft.client.model.ModelRenderer" ||
                    sType in projectModelRendererFqns ||
                    (sType != null && sdkContext?.sourceIndex?.isSubtype(sType, "net.minecraft.client.model.ModelRenderer") == true)
                ) {
                    call.setArguments(
                        NodeList(
                            StaticJavaParser.parseExpression("new com.mojang.blaze3d.matrix.MatrixStack()"),
                            StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource().getBuffer(net.minecraft.client.renderer.RenderType.getEntitySolid(net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE))"),
                            StaticJavaParser.parseExpression("15728880"),
                            StaticJavaParser.parseExpression("net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY"),
                        )
                    )
                    changed = true
                }
            }
        }
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "copyModelAngles" && call.arguments.size == 2 && !call.scope.isPresent) {
                call.replace(StaticJavaParser.parseExpression("(${call.getArgument(1)}).copyModelAngles(${call.getArgument(0)})"))
                changed = true
            }
        }
        for (assign in cls.findAll(AssignExpr::class.java).toList()) {
            val fa = assign.target as? FieldAccessExpr ?: continue
            if (fa.nameAsString == "isHidden" && assign.operator == AssignExpr.Operator.ASSIGN) {
                assign.replace(StaticJavaParser.parseExpression("${fa.scope}.showModel = !(${assign.value})"))
                changed = true
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "isHidden") continue
            val p = fa.parentNode.orElse(null)
            if (p is AssignExpr && p.target === fa) continue
            fa.replace(StaticJavaParser.parseExpression("(!${fa.scope}.showModel)"))
            changed = true
        }
        if (modelCompatPkg.isNotEmpty()) {
            for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                if (fa.nameAsString == "boxList" && fa.scope is ThisExpr) {
                    fa.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.getBoxList(this)"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
            }
            for (ne in cls.findAll(NameExpr::class.java).toList()) {
                if (ne.findCompilationUnit().isEmpty || ne.nameAsString != "boxList") continue
                val p = ne.parentNode.orElse(null)
                if ((p is FieldAccessExpr && p.name === ne) || (p is MethodCallExpr && p.name === ne)) continue
                ne.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.getBoxList(this)"))
                cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                changed = true
            }
        }
        if (!cls.isAbstract && cls.methods.none { it.nameAsString == "setRotationAngles" && it.parameters.size == 6 && !it.getParameter(0).type.isPrimitiveType }) {
            val m = cls.addMethod("setRotationAngles", Modifier.Keyword.PUBLIC)
            m.addAnnotation("Override")
            m.addParameter(modelArgType, "entityIn")
            m.addParameter("float", "limbSwing")
            m.addParameter("float", "limbSwingAmount")
            m.addParameter("float", "ageInTicks")
            m.addParameter("float", "netHeadYaw")
            m.addParameter("float", "headPitch")
            m.setBody(StaticJavaParser.parseBlock("{}"))
            changed = true
        }
        if (!cls.isAbstract && cls.methods.none { it.nameAsString == "render" && it.parameters.size == 8 }) {
            val m = cls.addMethod("render", Modifier.Keyword.PUBLIC)
            m.addAnnotation("Override")
            m.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStackIn")
            m.addParameter("com.mojang.blaze3d.vertex.IVertexBuilder", "bufferIn")
            m.addParameter("int", "packedLightIn")
            m.addParameter("int", "packedOverlayIn")
            m.addParameter("float", "red")
            m.addParameter("float", "green")
            m.addParameter("float", "blue")
            m.addParameter("float", "alpha")
            m.setBody(StaticJavaParser.parseBlock("{}"))
            changed = true
        }
        return changed
    }

    private fun inferModelEntityType(cls: ClassOrInterfaceDeclaration): String? {
        val m = cls.methods.firstOrNull { it.nameAsString == "setRotationAngles" && it.parameters.isNotEmpty() }
            ?: return null
        val candidate = m.parameters.last().typeAsString
        return if (candidate in setOf("float", "int", "double")) null else candidate
    }

    private fun rewriteRendererClass(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        projectLayerRendererFqns: Set<String> = emptySet(),
        modelCompatPkg: String = "",
        sdkContext: Forge1122SdkContext? = null,
        projectEntityFqns: Set<String> = emptySet(),
        projectEntitySupers: Map<String, String> = emptyMap(),
    ): Boolean {
        var changed = false
        val swapsEntityModel = cls.findAll(AssignExpr::class.java).any { it.target.toString().substringAfterLast('.') in setOf("mainModel", "entityModel") }
        fun isZombieEntityType(entityTypeArg: com.github.javaparser.ast.type.Type): Boolean {
            val fqn = if (entityTypeArg is ClassOrInterfaceType) Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, entityTypeArg) else entityTypeArg.asString()
            if (fqn == "net.minecraft.entity.monster.ZombieEntity" ||
                sdkContext?.targetIndex?.isSubtype(fqn, "net.minecraft.entity.monster.ZombieEntity") == true ||
                sdkContext?.sourceIndex?.isSubtype(fqn, "net.minecraft.entity.monster.EntityZombie") == true
            ) return true
            var cur = fqn
            val visited = HashSet<String>()
            while (cur.isNotEmpty() && visited.add(cur)) {
                if (cur.endsWith(".EntityZombie") || cur.endsWith(".ZombieEntity")) return true
                if (sdkContext?.sourceIndex?.isSubtype(cur, "net.minecraft.entity.monster.EntityZombie") == true ||
                    sdkContext?.targetIndex?.isSubtype(cur, "net.minecraft.entity.monster.ZombieEntity") == true
                ) return true
                cur = projectEntitySupers[cur] ?: ""
            }
            return false
        }
        for (ext in cls.extendedTypes) {
            if (ext.nameAsString == "RenderEntity" || ext.nameWithScope == "net.minecraft.client.renderer.entity.RenderEntity") {
                ext.replace(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.EntityRenderer<net.minecraft.entity.Entity>"))
                cu.imports.removeIf { it.nameAsString == "net.minecraft.client.renderer.entity.RenderEntity" }
                if (!cls.isAbstract && cls.methods.none { it.nameAsString == "getEntityTexture" && it.parameters.size == 1 }) {
                    val gm = cls.addMethod("getEntityTexture", Modifier.Keyword.PUBLIC)
                    gm.addAnnotation("Override")
                    gm.setType("net.minecraft.util.ResourceLocation")
                    gm.addParameter("net.minecraft.entity.Entity", "entity")
                    gm.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return null;")) }
                }
                changed = true
            }
            if (ext.nameAsString in setOf("RenderLiving", "RenderLivingBase", "RenderBiped", "MobRenderer", "LivingRenderer", "BipedRenderer") && ext.typeArguments.isPresent) {
                val args = ext.typeArguments.get()
                if (args.size == 1) {
                    val entityArg = args[0]
                    val modelCreation = cls.constructors.firstOrNull()?.body?.statements
                        ?.firstOrNull()
                        ?.let { it as? ExplicitConstructorInvocationStmt }
                        ?.takeIf { !it.isThis && it.arguments.size >= 2 }
                        ?.getArgument(1) as? ObjectCreationExpr
                    val hasRawModelCtor = cls.constructors.any { c ->
                        c.parameters.any { p -> p.typeAsString.substringAfterLast('.').substringBefore('<') in setOf("ModelBase", "EntityModel") }
                    }
                    if (!swapsEntityModel && !hasRawModelCtor && modelCreation != null) {
                        var modelType = modelCreation.type.clone()
                        if (modelCompatPkg.isNotEmpty() && modelType.nameAsString in setOf("ZombieModel", "ModelZombie") && !isZombieEntityType(entityArg)) {
                            modelType = StaticJavaParser.parseClassOrInterfaceType("$modelCompatPkg.ModporterLegacyModels.LegacyZombieModel")
                            modelCreation.setType(StaticJavaParser.parseClassOrInterfaceType("$modelCompatPkg.ModporterLegacyModels.LegacyZombieModel"))
                            cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                        }
                        if (modelType.typeArguments.isEmpty) {
                            modelType.setTypeArguments(entityArg.clone())
                        }
                        if (modelCreation.type.typeArguments.isEmpty) {
                            modelCreation.type.setDiamondOperator()
                        }
                        ext.setTypeArguments(entityArg.clone(), modelType)
                        changed = true
                    } else {
                        ext.setTypeArguments(
                            entityArg.clone(),
                            StaticJavaParser.parseType("net.minecraft.client.renderer.entity.model.EntityModel<${entityArg}>"),
                        )
                        changed = true
                    }
                }
            }
        }
        for (oce in cls.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.type.nameAsString in setOf("BipedModel", "ModelBiped") && oce.arguments.isEmpty()) {
                oce.addArgument("0.0F")
                changed = true
            }
        }
        for (method in cls.methods) {
            if (method.nameAsString != "applyRotations") {
                method.findAll(MethodCallExpr::class.java)
                    .filter { it.nameAsString == "applyRotations" && it.arguments.size == 4 && it.scope.map { s -> s.toString() in setOf("super", "this") }.orElse(true) }
                    .forEach { sup ->
                        val a0 = sup.getArgument(0).clone()
                        val a1 = sup.getArgument(1).clone()
                        val a2 = sup.getArgument(2).clone()
                        val a3 = sup.getArgument(3).clone()
                        val msExpr = method.parameters.firstOrNull { "MatrixStack" in it.typeAsString }?.nameAsString
                            ?: "new com.mojang.blaze3d.matrix.MatrixStack()"
                        sup.setArguments(NodeList(a0, StaticJavaParser.parseExpression(msExpr), a1, a2, a3))
                        changed = true
                    }
            }
            when (method.nameAsString) {
                "getEntityTexture" -> {
                    if (method.modifiers.any { it.keyword == Modifier.Keyword.PROTECTED }) {
                        method.setModifier(Modifier.Keyword.PROTECTED, false)
                        method.setModifier(Modifier.Keyword.PUBLIC, true)
                        changed = true
                    }
                }
                "renderModel", "renderLivingAt", "doRenderShadowAndFire", "renderMultipass", "isMultipass", "renderEntityName", "bindEntityTexture",
                "getColorMultiplier", "transformHeldFull3DItemLayer" -> {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    method.body.ifPresent { body ->
                        for (stmt in body.statements.toList()) {
                            val mc = (stmt as? ExpressionStmt)?.expression as? MethodCallExpr ?: continue
                            if (mc.nameAsString == method.nameAsString && mc.scope.map { it.toString() == "super" }.orElse(false)) {
                                stmt.remove()
                                changed = true
                            }
                        }
                    }
                }
                "getTeamColor" -> if (method.parameters.size == 1) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "getTeamColor" && it.arguments.size == 1 && it.scope.map { s -> s.toString() == "super" }.orElse(false) }
                        .forEach { sup ->
                            sup.replace(StaticJavaParser.parseExpression("(${sup.getArgument(0)}).getTeamColor()"))
                            changed = true
                        }
                }
                "preRenderCallback" -> if (method.parameters.size == 2) {
                    val e = method.getParameter(0)
                    val p = method.getParameter(1).nameAsString
                    val eType = e.type.clone()
                    val eName = e.nameAsString
                    method.parameters.clear()
                    method.addParameter(eType, eName)
                    method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStackIn")
                    method.addParameter("float", p)
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "preRenderCallback" && it.arguments.size == 2 && it.scope.map { s -> s.toString() in setOf("super", "this") }.orElse(true) }
                        .forEach { sup ->
                            val a0 = sup.getArgument(0).clone()
                            val a1 = sup.getArgument(1).clone()
                            sup.setArguments(NodeList(a0, StaticJavaParser.parseExpression("matrixStackIn"), a1))
                        }
                    changed = true
                }
                "applyRotations" -> if (method.parameters.size == 4) {
                    val e = method.getParameter(0)
                    val p1 = method.getParameter(1).nameAsString
                    val p2 = method.getParameter(2).nameAsString
                    val p3 = method.getParameter(3).nameAsString
                    val eType = e.type.clone()
                    val eName = e.nameAsString
                    method.parameters.clear()
                    method.addParameter(eType, eName)
                    method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStackIn")
                    method.addParameter("float", p1)
                    method.addParameter("float", p2)
                    method.addParameter("float", p3)
                    method.findAll(MethodCallExpr::class.java)
                        .filter { it.nameAsString == "applyRotations" && it.arguments.size == 4 && it.scope.map { s -> s.toString() in setOf("super", "this") }.orElse(true) }
                        .forEach { sup ->
                            val a0 = sup.getArgument(0).clone()
                            val a1 = sup.getArgument(1).clone()
                            val a2 = sup.getArgument(2).clone()
                            val a3 = sup.getArgument(3).clone()
                            sup.setArguments(NodeList(a0, StaticJavaParser.parseExpression("matrixStackIn"), a1, a2, a3))
                        }
                    changed = true
                }
                "doRender" -> if (method.parameters.size == 6) {
                    val entityParam = method.getParameter(0)
                    val eType = entityParam.type.clone()
                    val eName = entityParam.nameAsString
                    val xName = method.getParameter(1).nameAsString
                    val yName = method.getParameter(2).nameAsString
                    val zName = method.getParameter(3).nameAsString
                    val yawName = method.getParameter(4).nameAsString
                    val ptName = method.getParameter(5).nameAsString
                    method.setName("render")
                    method.parameters.clear()
                    method.addParameter(eType, eName)
                    method.addParameter("float", yawName)
                    method.addParameter("float", ptName)
                    method.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStackIn")
                    method.addParameter("net.minecraft.client.renderer.IRenderTypeBuffer", "bufferIn")
                    method.addParameter("int", "packedLightIn")
                    method.body.ifPresent { body ->
                        for (stmt in body.statements.toList()) {
                            val txt = stmt.toString()
                            if ("OpenGlHelper" in txt || "setupFogColor" in txt ||
                                (stmt is com.github.javaparser.ast.stmt.IfStmt && "renderOutlines" in stmt.condition.toString())
                            ) {
                                stmt.remove()
                            }
                        }
                        for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                            if (c.nameAsString == "doRender" && c.arguments.size == 6) {
                                c.setName("render")
                                c.setArguments(
                                    NodeList(
                                        c.getArgument(0).clone(),
                                        c.getArgument(4).clone(),
                                        c.getArgument(5).clone(),
                                        StaticJavaParser.parseExpression("matrixStackIn"),
                                        StaticJavaParser.parseExpression("bufferIn"),
                                        StaticJavaParser.parseExpression("packedLightIn"),
                                    )
                                )
                            } else if (c.nameAsString == "renderBlockBrightness" && c.arguments.size == 2 && c.scope.isPresent) {
                                c.replace(
                                    StaticJavaParser.parseExpression(
                                        "${c.scope.get()}.renderBlock(${c.getArgument(0)}, matrixStackIn, bufferIn, packedLightIn, net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY)"
                                    )
                                )
                            }
                        }
                        val refs = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                        val locals = mutableListOf<String>()
                        if (xName in refs) locals += "double $xName = 0.0D;"
                        if (yName in refs) locals += "double $yName = 0.0D;"
                        if (zName in refs) locals += "double $zName = 0.0D;"
                        locals.reversed().forEach { body.addStatement(0, StaticJavaParser.parseStatement(it)) }
                    }
                    changed = true
                }
                "prepareScale" -> if (method.parameters.size == 2) {
                    if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                    for (sup in method.findAll(MethodCallExpr::class.java).toList()) {
                        if (sup.nameAsString == "prepareScale" && sup.arguments.size == 2 && sup.scope.map { it.toString() == "super" }.orElse(false)) {
                            sup.replace(StaticJavaParser.parseExpression("0.0625F"))
                            changed = true
                        }
                    }
                }
            }
        }
        for (oce in cls.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString in setOf("LayerCustomHead", "HeadLayer") && oce.arguments.size == 1 && oce.getArgument(0).toString() != "this") {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.client.renderer.entity.layers.HeadLayer((net.minecraft.client.renderer.entity.IEntityRenderer) this)"))
                changed = true
            }
        }
        val ownRenderOutlinesField = cls.fields.any { f -> f.variables.any { v -> v.nameAsString == "renderOutlines" } }
        for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val c = stmt.expression as? MethodCallExpr ?: continue
            if ((c.nameAsString in setOf("enableBlendProfile", "disableBlendProfile") && c.arguments.size == 1) ||
                (c.nameAsString == "unsetScoreTeamColor" && c.arguments.isEmpty()) ||
                (c.nameAsString == "renderMultipass" && c.arguments.size in setOf(2, 8))
            ) {
                if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                changed = true
            }
        }
        for (c in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (c.nameAsString == "bindTexture" && c.arguments.size == 1 && c.scope.map { it is ThisExpr }.orElse(true)) {
                c.setScope(StaticJavaParser.parseExpression("this.renderManager.textureManager"))
                changed = true
            } else if (c.nameAsString == "doRender" && c.arguments.size == 6 &&
                c.scope.map { it.toString() in setOf("this", "super") }.orElse(true)
            ) {
                val encM = c.findAncestor(MethodDeclaration::class.java).orElse(null)
                val msArg = encM?.parameters?.firstOrNull { "MatrixStack" in it.typeAsString }?.nameAsString
                    ?: "new com.mojang.blaze3d.matrix.MatrixStack()"
                val bufArg = encM?.parameters?.firstOrNull { "IRenderTypeBuffer" in it.typeAsString }?.nameAsString
                    ?: "net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource()"
                val lightArg = encM?.parameters?.firstOrNull { it.typeAsString == "int" && "light" in it.nameAsString.lowercase() }?.nameAsString
                    ?: "15728880"
                val ent = c.getArgument(0).clone()
                val yaw = c.getArgument(4).clone()
                val pt = c.getArgument(5).clone()
                c.setName("render")
                c.setArguments(
                    NodeList(
                        ent,
                        yaw,
                        pt,
                        StaticJavaParser.parseExpression(msArg),
                        StaticJavaParser.parseExpression(bufArg),
                        StaticJavaParser.parseExpression(lightArg),
                    )
                )
                changed = true
            } else if (c.nameAsString == "bindEntityTexture" && c.arguments.size == 1 && c.scope.map { it.toString() == "this" }.orElse(true)) {
                val p = c.parentNode.orElse(null)
                if (p is ExpressionStmt && modelCompatPkg.isEmpty()) {
                    c.replace(StaticJavaParser.parseExpression("this.renderManager.textureManager.bindTexture(this.getEntityTexture(${c.getArgument(0)}))"))
                } else if (p !is ExpressionStmt && modelCompatPkg.isNotEmpty()) {
                    c.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.bindEntityTexture(this.renderManager.textureManager, this.getEntityTexture(${c.getArgument(0)}))"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                } else {
                    c.replace(StaticJavaParser.parseExpression("this.renderManager.textureManager.bindTexture(this.getEntityTexture(${c.getArgument(0)}))"))
                }
                changed = true
            } else if (c.nameAsString == "setScoreTeamColor" && c.arguments.size == 1 && c.scope.map { it is ThisExpr }.orElse(true)) {
                c.replace(StaticJavaParser.parseExpression("false"))
                changed = true
            }
        }
        if (!ownRenderOutlinesField) {
            for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
                if (fa.findCompilationUnit().isEmpty) continue
                val p = fa.parentNode.orElse(null)
                if (p is AssignExpr && p.target === fa) continue
                if (fa.nameAsString == "renderOutlines" && fa.scope is ThisExpr) {
                    fa.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
            }
            for (ne in cls.findAll(NameExpr::class.java).toList()) {
                if (ne.findCompilationUnit().isEmpty || ne.nameAsString != "renderOutlines") continue
                val p = ne.parentNode.orElse(null)
                if (p is AssignExpr && p.target === ne) continue
                if (p is FieldAccessExpr && p.name === ne) continue
                if (p is MethodCallExpr && p.name === ne) continue
                if (!isShadowedByLocalOrParam(ne, "renderOutlines")) {
                    ne.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
            }
        }
        val layerSimples = projectLayerRendererFqns.mapTo(HashSet()) { it.substringAfterLast('.') }
        val isGeoRenderer = cls.extendedTypes.any { "Geo" in it.nameAsString }
        for (call in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (call.nameAsString == "addLayer" && call.arguments.size == 1) {
                val rawArg = call.getArgument(0)
                val unwrappedRoot = generateSequence(rawArg) { node ->
                    when (node) {
                        is com.github.javaparser.ast.expr.CastExpr -> node.expression
                        is com.github.javaparser.ast.expr.EnclosedExpr -> node.inner
                        is MethodCallExpr -> node.scope.orElse(null)
                        else -> null
                    }
                }.lastOrNull()
                val oce = unwrappedRoot as? ObjectCreationExpr
                if (oce != null) {
                    val oceSimple = oce.type.nameAsString
                    val alreadyHasRendererArg = oce.arguments.any { a ->
                        val s = a.toString()
                        s == "this" || "renderer" in s.lowercase()
                    }
                    if (oce.arguments.isEmpty()) {
                        oce.addArgument("this")
                        changed = true
                    } else if (oceSimple in layerSimples && !alreadyHasRendererArg && "Geo" !in oceSimple) {
                        oce.arguments.add(0, StaticJavaParser.parseExpression("((net.minecraft.client.renderer.entity.IEntityRenderer) this)"))
                        changed = true
                    }
                }
                val arg = call.getArgument(0)
                if (oce != null && oce.type.isUsingDiamondOperator && arg === oce) {
                    val entityArg = cls.extendedTypes.firstOrNull { it.typeArguments.isPresent && it.typeArguments.get().isNotEmpty() }
                        ?.typeArguments?.get()?.firstOrNull()
                    if (entityArg != null) {
                        oce.type.setTypeArguments(entityArg.clone())
                        changed = true
                    }
                }
                val skipLayerCast = isGeoRenderer ||
                    "Geo" in arg.toString() ||
                    oce?.type?.isUsingDiamondOperator == true
                if (!skipLayerCast && (arg !is com.github.javaparser.ast.expr.CastExpr || "LayerRenderer" !in arg.typeAsString)) {
                    call.setArgument(
                        0,
                        StaticJavaParser.parseExpression("((net.minecraft.client.renderer.entity.layers.LayerRenderer) ($arg))"),
                    )
                    changed = true
                }
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString == "mainModel") {
                fa.setName("entityModel")
                changed = true
            }
        }
        for (method in cls.methods) {
            if (method.nameAsString in setOf("renderName", "setBrightness", "unsetBrightness", "getMainModel")) {
                if (method.annotations.removeIf { it.nameAsString == "Override" }) changed = true
            }
        }
        for (ne in cls.findAll(NameExpr::class.java).toList()) {
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            if (ne.nameAsString == "mainModel" && !isShadowedByLocalOrParam(ne, "mainModel")) {
                ne.setName("entityModel")
                changed = true
            }
        }
        return changed
    }

    private fun rewriteLayerRendererClass(cls: ClassOrInterfaceDeclaration): Boolean {
        val layerImpl = cls.implementedTypes.firstOrNull {
            it.nameAsString == "LayerRenderer" || it.nameWithScope == "net.minecraft.client.renderer.entity.layers.LayerRenderer"
        } ?: return false
        val hasIncompatibleGetEntityModel = cls.methods.any { m ->
            m.nameAsString == "getEntityModel" && m.parameters.isEmpty() &&
                m.typeAsString.substringBefore('<').substringAfterLast('.') !in setOf(
                    "ModelBase", "EntityModel", "ModelBiped", "BipedModel",
                    "ModelPlayer", "PlayerModel", "ModelQuadruped", "QuadrupedModel", "M",
                )
        }
        if (hasIncompatibleGetEntityModel) {
            cls.implementedTypes.remove(layerImpl)
            for (method in cls.methods) {
                if (method.nameAsString in setOf("doRenderLayer", "shouldCombineTextures")) {
                    method.annotations.removeIf { it.nameAsString == "Override" }
                }
                if (method.nameAsString == "doRenderLayer") {
                    for (fa in method.findAll(FieldAccessExpr::class.java).toList()) {
                        if (fa.nameAsString == "renderManager" && fa.scope is ThisExpr) {
                            fa.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getRenderManager()"))
                        }
                    }
                }
            }
            if (cls.methods.none { it.nameAsString == "shouldCombineTextures" && it.parameters.isEmpty() }) {
                val sct = cls.addMethod("shouldCombineTextures", Modifier.Keyword.PUBLIC)
                sct.setType("boolean")
                sct.body.ifPresent { it.addStatement(StaticJavaParser.parseStatement("return false;")) }
            }
            return true
        }
        val entityTypeArg = layerImpl.typeArguments.orElse(null)?.firstOrNull()?.clone()
            ?: StaticJavaParser.parseType("net.minecraft.entity.LivingEntity")
        cls.implementedTypes.remove(layerImpl)
        val extType = StaticJavaParser.parseClassOrInterfaceType(
            "net.minecraft.client.renderer.entity.layers.LayerRenderer<$entityTypeArg, net.minecraft.client.renderer.entity.model.EntityModel<$entityTypeArg>>"
        )
        cls.addExtendedType(extType)
        if (cls.constructors.isEmpty()) {
            val ctor = cls.addConstructor(Modifier.Keyword.PUBLIC)
            ctor.addParameter(
                "net.minecraft.client.renderer.entity.IEntityRenderer<$entityTypeArg, ? extends net.minecraft.client.renderer.entity.model.EntityModel<$entityTypeArg>>",
                "rendererIn",
            )
            ctor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super((net.minecraft.client.renderer.entity.IEntityRenderer) rendererIn);"))
        } else {
            for (ctor in cls.constructors) {
                val existingRendererParam = ctor.parameters.firstOrNull {
                    "IEntityRenderer" in it.typeAsString || "Render" in it.typeAsString
                }
                if (existingRendererParam != null) {
                    val sup = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (sup == null) {
                        ctor.body.addStatement(
                            0,
                            StaticJavaParser.parseExplicitConstructorInvocationStmt(
                                "super((net.minecraft.client.renderer.entity.IEntityRenderer) ${existingRendererParam.nameAsString});"
                            ),
                        )
                    } else if (!sup.isThis && sup.arguments.isEmpty()) {
                        sup.replace(
                            StaticJavaParser.parseExplicitConstructorInvocationStmt(
                                "super((net.minecraft.client.renderer.entity.IEntityRenderer) ${existingRendererParam.nameAsString});"
                            )
                        )
                    } else if (!sup.isThis && sup.arguments.size == 1) {
                        val a0 = sup.getArgument(0)
                        if (a0 !is com.github.javaparser.ast.expr.CastExpr || "IEntityRenderer" !in a0.typeAsString) {
                            sup.setArgument(0, StaticJavaParser.parseExpression("(net.minecraft.client.renderer.entity.IEntityRenderer) ($a0)"))
                        }
                    }
                } else {
                    ctor.parameters.add(
                        0,
                        com.github.javaparser.ast.body.Parameter(
                            StaticJavaParser.parseType("net.minecraft.client.renderer.entity.IEntityRenderer<$entityTypeArg, ? extends net.minecraft.client.renderer.entity.model.EntityModel<$entityTypeArg>>"),
                            "rendererIn",
                        ),
                    )
                    val sup = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (sup == null) {
                        ctor.body.addStatement(0, StaticJavaParser.parseExplicitConstructorInvocationStmt("super((net.minecraft.client.renderer.entity.IEntityRenderer) rendererIn);"))
                    } else if (sup.isThis) {
                        sup.arguments.add(0, StaticJavaParser.parseExpression("rendererIn"))
                    } else if (sup.arguments.isEmpty()) {
                        sup.replace(StaticJavaParser.parseExplicitConstructorInvocationStmt("super((net.minecraft.client.renderer.entity.IEntityRenderer) rendererIn);"))
                    }
                }
            }
        }
        for (c in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (c.nameAsString == "bindTexture" && c.arguments.size == 1) {
                val tail = c.scope.map { it.toString().substringAfterLast('.') }.orElse("")
                val declSimple = c.scope.orElse(null)?.let { sc ->
                    val enc = c.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    findDeclaredVarType(c, enc, sc)?.asString()?.substringBefore('<')?.substringAfterLast('.')
                }
                if (!c.scope.isPresent || c.scope.get() is ThisExpr || "render" in tail.lowercase() ||
                    declSimple in setOf("LivingRenderer", "MobRenderer", "EntityRenderer", "RenderLiving", "RenderLivingBase", "Render")
                ) {
                    c.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getTextureManager().bindTexture(${c.getArgument(0)})"))
                }
            }
        }
        for (method in cls.methods) {
            if (method.nameAsString in setOf("doRenderLayer", "shouldCombineTextures")) {
                method.annotations.removeIf { it.nameAsString == "Override" }
            }
            if (method.nameAsString == "doRenderLayer") {
                for (fa in method.findAll(FieldAccessExpr::class.java).toList()) {
                    if (fa.nameAsString == "renderManager" && fa.scope is ThisExpr) {
                        fa.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getRenderManager()"))
                    }
                }
                val hasGetTex = cls.methods.any { it.nameAsString == "getEntityTexture" && it.parameters.size == 1 }
                for (call in method.findAll(MethodCallExpr::class.java).toList()) {
                    if (call.nameAsString == "render" && call.arguments.size == 7) {
                        val texExpr = if (hasGetTex) {
                            "getEntityTexture(${call.getArgument(0)})"
                        } else {
                            "net.minecraft.client.renderer.texture.AtlasTexture.LOCATION_BLOCKS_TEXTURE"
                        }
                        call.setArguments(
                            NodeList(
                                StaticJavaParser.parseExpression("new com.mojang.blaze3d.matrix.MatrixStack()"),
                                StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource().getBuffer(net.minecraft.client.renderer.RenderType.getEntityCutoutNoCull($texExpr))"),
                                StaticJavaParser.parseExpression("15728880"),
                                StaticJavaParser.parseExpression("net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY"),
                                StaticJavaParser.parseExpression("1.0F"),
                                StaticJavaParser.parseExpression("1.0F"),
                                StaticJavaParser.parseExpression("1.0F"),
                                StaticJavaParser.parseExpression("1.0F"),
                            )
                        )
                    }
                }
            }
        }
        if (cls.methods.none { it.nameAsString == "render" && it.parameters.size == 10 }) {
            val m = cls.addMethod("render", Modifier.Keyword.PUBLIC)
            m.addAnnotation("Override")
            m.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStackIn")
            m.addParameter("net.minecraft.client.renderer.IRenderTypeBuffer", "bufferIn")
            m.addParameter("int", "packedLightIn")
            m.addParameter(entityTypeArg, "entity")
            m.addParameter("float", "limbSwing")
            m.addParameter("float", "limbSwingAmount")
            m.addParameter("float", "partialTicks")
            m.addParameter("float", "ageInTicks")
            m.addParameter("float", "netHeadYaw")
            m.addParameter("float", "headPitch")
            m.body.ifPresent { b ->
                b.addStatement(StaticJavaParser.parseStatement("doRenderLayer(entity, limbSwing, limbSwingAmount, partialTicks, ageInTicks, netHeadYaw, headPitch, 0.0625F);"))
            }
        }
        return true
    }

    private fun rewriteTileEntityRendererClass(cu: CompilationUnit, cls: ClassOrInterfaceDeclaration): Boolean {
        var changed = false
        for (ctor in cls.constructors) {
            if (ctor.parameters.none { "TileEntityRendererDispatcher" in it.typeAsString }) {
                val first = ctor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (first == null) {
                    ctor.body.addStatement(0, StaticJavaParser.parseExplicitConstructorInvocationStmt("super(net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance);"))
                    changed = true
                } else if (!first.isThis && first.arguments.isEmpty()) {
                    first.replace(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance);"))
                    changed = true
                }
            }
        }
        val hasBlankFinalFields = cls.fields.any { f ->
            f.isFinal && !f.isStatic && f.variables.any { v -> !v.initializer.isPresent }
        }
        if (cls.constructors.isEmpty()) {
            val zeroCtor = cls.addConstructor(Modifier.Keyword.PUBLIC)
            zeroCtor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance);"))
            if (!hasBlankFinalFields) {
                val ctor = cls.addConstructor(Modifier.Keyword.PUBLIC)
                ctor.addParameter("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher", "rendererDispatcherIn")
                ctor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(rendererDispatcherIn);"))
            }
            changed = true
        } else if (cls.constructors.any { it.parameters.isEmpty() } &&
            cls.constructors.none { it.parameters.size == 1 && "TileEntityRendererDispatcher" in it.getParameter(0).typeAsString }
        ) {
            val otherOneArgType = cls.constructors.firstOrNull {
                it.parameters.size == 1 && it.getParameter(0).type !is PrimitiveType
            }?.getParameter(0)?.type
            if (otherOneArgType != null) {
                for (existingCtor in cls.constructors) {
                    val first = existingCtor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt
                    if (first != null && first.isThis && first.arguments.size == 1 && first.getArgument(0).isNullLiteralExpr) {
                        first.setArgument(0, StaticJavaParser.parseExpression("(($otherOneArgType) null)"))
                    }
                }
            }
            val ctor = cls.addConstructor(Modifier.Keyword.PUBLIC)
            ctor.addParameter("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher", "rendererDispatcherIn")
            val isDirectTesrCtor = cls.extendedTypes.any { it.nameAsString in setOf("TileEntitySpecialRenderer", "TileEntityRenderer") }
            val zeroCtorHasNonEmptySuper = cls.constructors.firstOrNull { it.parameters.isEmpty() }
                ?.body?.statements?.firstOrNull()
                ?.let { it as? ExplicitConstructorInvocationStmt }
                ?.let { !it.isThis && it.arguments.isNotEmpty() && "TileEntityRendererDispatcher" !in it.getArgument(0).toString() } == true
            if (hasBlankFinalFields || !isDirectTesrCtor || zeroCtorHasNonEmptySuper) {
                ctor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("this();"))
            } else {
                ctor.body.addStatement(StaticJavaParser.parseExplicitConstructorInvocationStmt("super(rendererDispatcherIn);"))
            }
            changed = true
        }

        val renderMethod = cls.methods.firstOrNull { it.nameAsString == "render" && it.parameters.size >= 7 }
        if (renderMethod != null) {
            val isDirectTesr = cls.extendedTypes.any { it.nameAsString in setOf("TileEntitySpecialRenderer", "TileEntityRenderer") }
            val teParam = renderMethod.getParameter(0)
            val teType = teParam.type.clone()
            val teName = teParam.nameAsString
            val xName = renderMethod.getParameter(1).nameAsString
            val yName = renderMethod.getParameter(2).nameAsString
            val zName = renderMethod.getParameter(3).nameAsString
            val partialName = renderMethod.getParameter(4).nameAsString
            val destroyStageName = if (renderMethod.parameters.size >= 6) renderMethod.getParameter(5).nameAsString else null
            val alphaName = if (renderMethod.parameters.size >= 7) renderMethod.getParameter(6).nameAsString else null
            renderMethod.parameters.clear()
            renderMethod.addParameter(teType, teName)
            renderMethod.addParameter("float", partialName)
            renderMethod.addParameter("com.mojang.blaze3d.matrix.MatrixStack", "matrixStackIn")
            renderMethod.addParameter("net.minecraft.client.renderer.IRenderTypeBuffer", "bufferIn")
            renderMethod.addParameter("int", "combinedLightIn")
            renderMethod.addParameter("int", "combinedOverlayIn")
            renderMethod.body.ifPresent { body ->
                for (c in body.findAll(MethodCallExpr::class.java).toList()) {
                    if (c.nameAsString == "render" && c.arguments.size >= 6 && c.scope.map { it.toString() == "super" }.orElse(false)) {
                        if (isDirectTesr) {
                            c.findAncestor(ExpressionStmt::class.java).ifPresent { it.remove() }
                        } else if (c.arguments.size >= 7) {
                            c.setArguments(
                                NodeList(
                                    c.getArgument(0).clone(),
                                    c.getArgument(4).clone(),
                                    StaticJavaParser.parseExpression("matrixStackIn"),
                                    StaticJavaParser.parseExpression("bufferIn"),
                                    StaticJavaParser.parseExpression("combinedLightIn"),
                                    StaticJavaParser.parseExpression("combinedOverlayIn"),
                                )
                            )
                        }
                    } else if (c.nameAsString == "getFontRenderer" && c.arguments.isEmpty() && c.scope.map { it is ThisExpr }.orElse(true)) {
                        c.setScope(StaticJavaParser.parseExpression("this.renderDispatcher"))
                    }
                }
                val refs = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                val locals = mutableListOf<String>()
                if (xName in refs) locals += "double $xName = 0.0D;"
                if (yName in refs) locals += "double $yName = 0.0D;"
                if (zName in refs) locals += "double $zName = 0.0D;"
                if (destroyStageName != null && destroyStageName in refs) locals += "int $destroyStageName = -1;"
                if (alphaName != null && alphaName in refs) locals += "float $alphaName = 1.0F;"
                locals.reversed().forEach { body.addStatement(0, StaticJavaParser.parseStatement(it)) }
            }
            changed = true
        }
        val isFastTesr = cls.extendedTypes.any { "FastTESR" in it.nameAsString }
        for (m in cls.methods) {
            if (m.nameAsString == "setRendererDispatcher" || (m.nameAsString == "renderTileEntityFast" && !isFastTesr)) {
                if (m.annotations.removeIf { it.nameAsString == "Override" }) changed = true
                m.body.ifPresent { body ->
                    body.findAll(ExpressionStmt::class.java).toList().forEach { stmt ->
                        val c = stmt.expression as? MethodCallExpr ?: return@forEach
                        if (c.nameAsString == "setRendererDispatcher" && c.scope.map { s -> s.toString() == "super" }.orElse(false)) {
                            if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                            changed = true
                        }
                    }
                }
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.nameAsString == "rendererDispatcher" && (fa.scope is ThisExpr || fa.scope.toString() == "super")) {
                fa.setName("renderDispatcher")
                changed = true
            }
        }
        for (ne in cls.findAll(NameExpr::class.java).toList()) {
            val p = ne.parentNode.orElse(null)
            if (ne.nameAsString == "rendererDispatcher" && !(p is MethodCallExpr && p.name === ne)) {
                ne.setName("renderDispatcher")
                changed = true
            }
        }
        val usesGetWorld = cls.findAll(MethodCallExpr::class.java).any { it.nameAsString == "getWorld" && it.arguments.isEmpty() && !it.scope.isPresent }
        if (usesGetWorld && !isFastTesr && cls.methods.none { it.nameAsString == "getWorld" && it.parameters.isEmpty() }) {
            val gw = cls.addMethod("getWorld", Modifier.Keyword.PRIVATE)
            gw.setType("net.minecraft.world.World")
            gw.setBody(StaticJavaParser.parseBlock("{ return net.minecraft.client.Minecraft.getInstance().world; }"))
            changed = true
        }
        val usesRenderDispatcher = cls.findAll(FieldAccessExpr::class.java).any { it.nameAsString == "renderDispatcher" && it.scope is ThisExpr } ||
            cls.findAll(MethodCallExpr::class.java).any { it.nameAsString == "bindTexture" && it.arguments.size == 1 && it.scope.map { s -> s is ThisExpr }.orElse(true) }
        if (usesRenderDispatcher && !isFastTesr && cls.fields.none { f -> f.variables.any { it.nameAsString == "renderDispatcher" } }) {
            cls.addFieldWithInitializer(
                "net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher",
                "renderDispatcher",
                StaticJavaParser.parseExpression("net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance"),
                Modifier.Keyword.PRIVATE, Modifier.Keyword.FINAL,
            )
            changed = true
        }
        for (stmt in cls.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val mc = stmt.expression as? MethodCallExpr ?: continue
            if ((mc.nameAsString == "setLightmapDisabled" && mc.arguments.size == 1 || mc.nameAsString == "drawNameplate") &&
                mc.scope.map { it is ThisExpr }.orElse(true)
            ) {
                if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                changed = true
            }
        }
        for (c in cls.findAll(MethodCallExpr::class.java).toList()) {
            if (c.nameAsString == "bindTexture" && c.arguments.size == 1 && c.scope.map { it is ThisExpr }.orElse(true)) {
                c.setScope(StaticJavaParser.parseExpression("this.renderDispatcher.textureManager"))
                changed = true
            } else if (c.nameAsString == "getFontRenderer" && c.arguments.isEmpty() && c.scope.map { it is ThisExpr }.orElse(true)) {
                c.setScope(StaticJavaParser.parseExpression("this.renderDispatcher"))
                changed = true
            }
        }
        for (fa in cls.findAll(FieldAccessExpr::class.java).toList()) {
            val scStr = fa.scope.toString()
            if (fa.nameAsString in setOf("entityX", "entityY", "entityZ", "entityYaw", "entityPitch") &&
                ("renderDispatcher" in scStr || "TileEntityRendererDispatcher" in scStr)
            ) {
                val rep = when (fa.nameAsString) {
                    "entityX" -> "($scStr).renderInfo.getProjectedView().x"
                    "entityY" -> "($scStr).renderInfo.getProjectedView().y"
                    "entityZ" -> "($scStr).renderInfo.getProjectedView().z"
                    "entityYaw" -> "($scStr).renderInfo.getYaw()"
                    else -> "($scStr).renderInfo.getPitch()"
                }
                fa.replace(StaticJavaParser.parseExpression(rep))
                changed = true
            }
        }
        return changed
    }

    private fun rewriteProjectWideEntityAndGlNodes(
        cu: CompilationUnit,
        sdkContext: Forge1122SdkContext?,
        projectEntityFqns: Set<String>,
        metadata: Forge1122ModMetadata? = null,
        hasRegistrar: Boolean = false,
        projectFieldTypeFqns: Map<String, String> = emptyMap(),
        projectModelFqns: Set<String> = emptySet(),
        modelCompatPkg: String = "",
        projectEntityGetTypeFqns: Set<String> = emptySet(),
        projectLayerRendererFqns: Set<String> = emptySet(),
        projectQuadrupedModelFqns: Set<String> = emptySet(),
    ): Boolean {
        var changed = false
        val localPkg = metadata?.let { Forge1122ConfigAndLegacyFmlRewriter.helperPackage(it) } ?: cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val compatPkg = sdkContext?.bridgePackage("ModporterLegacyWorldCompat", localPkg) ?: localPkg

        // Rewrite vanilla 1-arg Entity constructors `new SkeletonEntity(world)` -> `new SkeletonEntity(EntityType.SKELETON, world)`
        val vanillaWorldCtorTypes = mapOf(
            "EntitySkeleton" to "SKELETON", "SkeletonEntity" to "SKELETON",
            "EntityBat" to "BAT", "BatEntity" to "BAT",
            "EntityCreeper" to "CREEPER", "CreeperEntity" to "CREEPER",
            "EntitySquid" to "SQUID", "SquidEntity" to "SQUID",
            "EntityLlamaSpit" to "LLAMA_SPIT", "LlamaSpitEntity" to "LLAMA_SPIT",
            "EntityZombie" to "ZOMBIE", "ZombieEntity" to "ZOMBIE",
            "EntitySpider" to "SPIDER", "SpiderEntity" to "SPIDER",
            "EntityEnderman" to "ENDERMAN", "EndermanEntity" to "ENDERMAN",
            "EntityCow" to "COW", "CowEntity" to "COW",
            "EntityPig" to "PIG", "PigEntity" to "PIG",
            "EntitySheep" to "SHEEP", "SheepEntity" to "SHEEP",
            "EntityChicken" to "CHICKEN", "ChickenEntity" to "CHICKEN",
            "EntityWolf" to "WOLF", "WolfEntity" to "WOLF",
            "EntityVillager" to "VILLAGER", "VillagerEntity" to "VILLAGER",
            "EntityBlaze" to "BLAZE", "BlazeEntity" to "BLAZE",
            "EntitySlime" to "SLIME", "SlimeEntity" to "SLIME",
            "EntityPainting" to "PAINTING", "PaintingEntity" to "PAINTING",
            "EntityItemFrame" to "ITEM_FRAME", "ItemFrameEntity" to "ITEM_FRAME",
            "EntityParrot" to "PARROT", "ParrotEntity" to "PARROT",
            "EntityShulker" to "SHULKER", "ShulkerEntity" to "SHULKER",
            "EntityTNTPrimed" to "TNT", "TNTEntity" to "TNT",
            "EntityEvokerFangs" to "EVOKER_FANGS", "EvokerFangsEntity" to "EVOKER_FANGS",
            "EntityZombieHorse" to "ZOMBIE_HORSE", "ZombieHorseEntity" to "ZOMBIE_HORSE",
            "EntitySkeletonHorse" to "SKELETON_HORSE", "SkeletonHorseEntity" to "SKELETON_HORSE",
            "EntityLargeFireball" to "FIREBALL", "FireballEntity" to "FIREBALL",
            "EntityPigZombie" to "ZOMBIFIED_PIGLIN", "ZombifiedPiglinEntity" to "ZOMBIFIED_PIGLIN",
            "EntityZombieVillager" to "ZOMBIE_VILLAGER", "ZombieVillagerEntity" to "ZOMBIE_VILLAGER",
            "EntityWitherSkeleton" to "WITHER_SKELETON", "WitherSkeletonEntity" to "WITHER_SKELETON",
            "EntityStray" to "STRAY", "StrayEntity" to "STRAY",
            "EntityHusk" to "HUSK", "HuskEntity" to "HUSK",
            "EntityCaveSpider" to "CAVE_SPIDER", "CaveSpiderEntity" to "CAVE_SPIDER",
            "EntityGhast" to "GHAST", "GhastEntity" to "GHAST",
            "EntityMagmaCube" to "MAGMA_CUBE", "MagmaCubeEntity" to "MAGMA_CUBE",
            "EntitySilverfish" to "SILVERFISH", "SilverfishEntity" to "SILVERFISH",
            "EntityEndermite" to "ENDERMITE", "EndermiteEntity" to "ENDERMITE",
            "EntityWitch" to "WITCH", "WitchEntity" to "WITCH",
            "EntityGuardian" to "GUARDIAN", "GuardianEntity" to "GUARDIAN",
            "EntityElderGuardian" to "ELDER_GUARDIAN", "ElderGuardianEntity" to "ELDER_GUARDIAN",
            "EntityIronGolem" to "IRON_GOLEM", "IronGolemEntity" to "IRON_GOLEM",
            "EntitySnowman" to "SNOW_GOLEM", "SnowGolemEntity" to "SNOW_GOLEM",
            "EntityOcelot" to "OCELOT", "OcelotEntity" to "OCELOT",
            "EntityPolarBear" to "POLAR_BEAR", "PolarBearEntity" to "POLAR_BEAR",
            "EntityLlama" to "LLAMA", "LlamaEntity" to "LLAMA",
            "EntityDonkey" to "DONKEY", "DonkeyEntity" to "DONKEY",
            "EntityMule" to "MULE", "MuleEntity" to "MULE",
            "EntityRabbit" to "RABBIT", "RabbitEntity" to "RABBIT",
            "EntityHorse" to "HORSE", "HorseEntity" to "HORSE",
            "EntityMooshroom" to "MOOSHROOM", "MooshroomEntity" to "MOOSHROOM",
            "EntityVex" to "VEX", "VexEntity" to "VEX",
            "EntityVindicator" to "VINDICATOR", "VindicatorEntity" to "VINDICATOR",
            "EntityEvoker" to "EVOKER", "EvokerEntity" to "EVOKER",
        )
        for (oce in cu.findAll(ObjectCreationExpr::class.java).toList()) {
            if (oce.findCompilationUnit().isEmpty) continue
            if (oce.type.nameAsString in setOf("HurtByTargetGoal", "EntityAIHurtByTarget") && oce.arguments.size >= 2) {
                val arg1 = oce.getArgument(1)
                val arg1Type = runCatching { arg1.calculateResolvedType().describe() }.getOrNull().orEmpty()
                if (arg1 is BooleanLiteralExpr || arg1Type == "boolean") {
                    val eArg = oce.getArgument(0).clone()
                    val rest = (2 until oce.arguments.size).map { oce.getArgument(it).clone() }
                    val ctorArgs = (listOf(eArg) + rest).joinToString(", ")
                    val rep = when (arg1.toString()) {
                        "false" -> "new net.minecraft.entity.ai.goal.HurtByTargetGoal($ctorArgs)"
                        "true" -> "new net.minecraft.entity.ai.goal.HurtByTargetGoal($ctorArgs).setCallsForHelp()"
                        else -> "(($arg1) ? new net.minecraft.entity.ai.goal.HurtByTargetGoal($ctorArgs).setCallsForHelp() : new net.minecraft.entity.ai.goal.HurtByTargetGoal($ctorArgs))"
                    }
                    oce.replace(StaticJavaParser.parseExpression(rep))
                    changed = true
                    continue
                }
            }
            if (oce.type.nameAsString in setOf("BreakDoorGoal", "EntityAIBreakDoor") && oce.arguments.size == 1) {
                oce.addArgument("(modporterDiff) -> true")
                changed = true
                continue
            }
            if (oce.type.nameAsString in setOf("MoveThroughVillageGoal", "EntityAIMoveThroughVillage") && oce.arguments.size == 3) {
                oce.addArgument("4")
                oce.addArgument("() -> true")
                changed = true
                continue
            }
            if (oce.type.nameAsString == "RangedAttribute" && oce.arguments.size == 5) {
                oce.arguments.removeAt(0)
                changed = true
                continue
            }
            if (oce.type.nameAsString in setOf("MerchantOffer", "MerchantRecipe")) {
                if (oce.arguments.size == 2) {
                    val a1 = oce.getArgument(1)
                    val a1Type = runCatching { a1.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val a1Str = a1.toString()
                    if (a1Type.substringAfterLast('.') == "Item" ||
                        (a1Type.isEmpty() && a1Str.substringBefore('.').endsWith("Items") && "ItemStack" !in a1Str && ".copy()" !in a1Str)
                    ) {
                        oce.setArgument(1, StaticJavaParser.parseExpression("new net.minecraft.item.ItemStack($a1)"))
                    }
                    oce.addArgument("7")
                    oce.addArgument("1")
                    oce.addArgument("0.05F")
                    changed = true
                    continue
                } else if (oce.arguments.size == 3) {
                    oce.addArgument("7")
                    oce.addArgument("1")
                    oce.addArgument("0.05F")
                    changed = true
                    continue
                } else if (oce.arguments.size == 5) {
                    val a2 = oce.getArgument(2)
                    val a2Type = runCatching { a2.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    if (a2Type.substringAfterLast('.') == "ItemStack" || "ItemStack" in a2.toString() || a2.isNameExpr || a2.isFieldAccessExpr || a2.isMethodCallExpr) {
                        if (a2 !is com.github.javaparser.ast.expr.IntegerLiteralExpr && a2Type !in setOf("int", "java.lang.Integer")) {
                            oce.addArgument("0")
                            oce.addArgument("0.05F")
                            changed = true
                            continue
                        }
                    }
                }
            }
            if (oce.type.nameAsString in setOf("Potion", "Effect") && oce.arguments.size == 2) {
                val a0 = oce.getArgument(0)
                if ("EffectType." !in a0.toString()) {
                    oce.setArgument(0, StaticJavaParser.parseExpression("(($a0) ? net.minecraft.potion.EffectType.HARMFUL : net.minecraft.potion.EffectType.BENEFICIAL)"))
                    oce.anonymousClassBody.ifPresent { members ->
                        for (m in members.filterIsInstance<MethodDeclaration>()) {
                            if (m.nameAsString in setOf("setIconIndex", "getStatusIconIndex")) {
                                m.annotations.removeIf { it.nameAsString == "Override" }
                            }
                            if (m.nameAsString == "setIconIndex") {
                                m.findAll(ExpressionStmt::class.java).toList().forEach { st ->
                                    val c = st.expression as? MethodCallExpr
                                    if (c != null && c.nameAsString == "setIconIndex" && c.scope.map { it.toString() == "super" }.orElse(false)) {
                                        st.remove()
                                    }
                                }
                            }
                        }
                    }
                    changed = true
                    continue
                }
            }
            if (oce.type.nameAsString == "RayTraceResult" && oce.arguments.size == 1) {
                oce.replace(StaticJavaParser.parseExpression("new net.minecraft.util.math.EntityRayTraceResult(${oce.getArgument(0)})"))
                changed = true
                continue
            }
            if (modelCompatPkg.isNotEmpty() &&
                oce.type.nameAsString == "ModelRenderer" &&
                oce.arguments.size == 2
            ) {
                val boxArg = oce.getArgument(1)
                val boxArgType = runCatching { boxArg.calculateResolvedType().describe() }.getOrNull()
                if (boxArg.isStringLiteralExpr || boxArgType == "java.lang.String") {
                    oce.replace(
                        StaticJavaParser.parseExpression(
                            "$modelCompatPkg.ModporterLegacyModels.createNamedModelRenderer(${oce.getArgument(0)}, $boxArg)"
                        )
                    )
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                    continue
                }
            }
            val entityConst = vanillaWorldCtorTypes[oce.type.nameAsString] ?: continue
            if (oce.arguments.size == 1) {
                val wArg = oce.getArgument(0).clone()
                oce.setArguments(NodeList(StaticJavaParser.parseExpression("net.minecraft.entity.EntityType.$entityConst"), wArg))
                changed = true
            } else if (entityConst == "VILLAGER" && oce.arguments.size == 2 && "EntityType" !in oce.getArgument(0).toString()) {
                val wArg = oce.getArgument(0).clone()
                oce.setArguments(NodeList(StaticJavaParser.parseExpression("net.minecraft.entity.EntityType.VILLAGER"), wArg))
                changed = true
            }
        }

        // Entity `isDead`, `renderOffsetY`, `timeUntilPortal`, `width`/`height` & `motionX/Y/Z` writes (deepest-first for chained assignments)
        fun assignNodeDepth(n: Node): Int {
            var d = 0
            var c: Node? = n
            while (c != null) { d++; c = c.parentNode.orElse(null) }
            return d
        }
        for (assign in cu.findAll(AssignExpr::class.java).sortedByDescending { assignNodeDepth(it) }) {
            if (assign.findCompilationUnit().isEmpty) continue
            val target = assign.target
            val (scope, name, node) = when (target) {
                is FieldAccessExpr -> Triple(target.scope, target.nameAsString, target as Node)
                is NameExpr -> Triple(null, target.nameAsString, target as Node)
                else -> continue
            }
            if (name in setOf("width", "height") && scope != null && scope !is ThisExpr &&
                assign.operator == AssignExpr.Operator.ASSIGN &&
                isProjectEntityReceiver(cu, scope, node, sdkContext, projectEntityFqns, projectFieldTypeFqns)
            ) {
                val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull().orEmpty()
                if (!sType.endsWith("EntitySize")) {
                    val fn = if (name == "width") "setEntityWidth" else "setEntityHeight"
                    val safeScope = if (scope is com.github.javaparser.ast.expr.SuperExpr) "this" else scope.toString()
                    assign.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.$fn($safeScope, (float) (${assign.value}))"))
                    changed = true
                    continue
                }
            }
            if (name == "timeUntilPortal" && assign.operator == AssignExpr.Operator.ASSIGN) {
                val outerPrefix = resolveUnscopedEntityPrefix(cu, scope, node, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                if (outerPrefix != null) {
                    val prefix = if (scope != null) "${scope}." else outerPrefix
                    val exprStmt = assign.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (exprStmt != null && exprStmt.expression === assign) {
                        exprStmt.replace(StaticJavaParser.parseStatement("${prefix}setPortalCooldown();"))
                        changed = true
                        continue
                    }
                }
            }
            if (name == "isHidden" && scope != null && assign.operator == AssignExpr.Operator.ASSIGN) {
                val enc = assign.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val sType = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
                    ?: findDeclaredVarType(assign, enc, scope)?.asString()
                val tail = scope.toString().substringAfterLast('.')
                if (sType?.substringBefore('<')?.substringAfterLast('.') == "ModelRenderer" ||
                    "ModelRenderer" in sType.orEmpty() ||
                    tail in setOf("bipedHead", "bipedHeadwear", "bipedBody", "bipedRightArm", "bipedLeftArm", "bipedRightLeg", "bipedLeftLeg")
                ) {
                    assign.replace(StaticJavaParser.parseExpression("${scope}.showModel = !(${assign.value})"))
                    changed = true
                    continue
                }
            }
            if (name == "renderOffsetY" && scope != null && isProjectEntityReceiver(cu, scope, node, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                val stmt = assign.findAncestor(ExpressionStmt::class.java).orElse(null)
                if (stmt != null && stmt.expression === assign) {
                    stmt.remove()
                    changed = true
                    continue
                }
            }
            if (name !in setOf("isDead", "motionX", "motionY", "motionZ", "posX", "posY", "posZ", "onGround", "collided")) continue
            val outerPrefix = resolveUnscopedEntityPrefix(cu, scope, node, sdkContext, projectEntityFqns, projectFieldTypeFqns, name) ?: continue
            val prefix = if (scope != null && scope !is ThisExpr) "${scope}." else outerPrefix
            val entityExpr = scope?.toString() ?: outerPrefix.removeSuffix(".")
            if (name in setOf("motionX", "motionY", "motionZ") && assign.operator == AssignExpr.Operator.ASSIGN && assign.value is AssignExpr) {
                val chained = unwrapChainedMotionAssign(assign, scope, outerPrefix)
                if (chained != null) {
                    val rep = "${prefix}setMotion(${chained.first}, ${chained.second}, ${chained.third})"
                    val exprStmt = assign.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (exprStmt != null && exprStmt.expression === assign) {
                        exprStmt.replace(StaticJavaParser.parseStatement("$rep;"))
                    } else {
                        assign.replace(StaticJavaParser.parseExpression(rep))
                    }
                    changed = true
                    continue
                }
            }
            val exprStmt = assign.findAncestor(ExpressionStmt::class.java).orElse(null)
            val isStandaloneStmt = exprStmt != null && exprStmt.expression === assign
            fun rhsWithOp(currentExpr: String): String = when (assign.operator) {
                AssignExpr.Operator.ASSIGN -> assign.value.toString()
                AssignExpr.Operator.PLUS -> "($currentExpr + (${assign.value}))"
                AssignExpr.Operator.MINUS -> "($currentExpr - (${assign.value}))"
                AssignExpr.Operator.MULTIPLY -> "($currentExpr * (${assign.value}))"
                AssignExpr.Operator.DIVIDE -> "($currentExpr / (${assign.value}))"
                AssignExpr.Operator.REMAINDER -> "($currentExpr % (${assign.value}))"
                else -> assign.value.toString()
            }
            val replacement = when (name) {
                "isDead" -> if (assign.value.toString() == "true") {
                    val inRemoveMethod = assign.findAncestor(MethodDeclaration::class.java).map { it.nameAsString == "remove" }.orElse(false)
                    if (inRemoveMethod && (scope == null || scope is ThisExpr)) "${prefix}removed = true" else "${prefix}remove(true)"
                } else {
                    "${prefix}revive()"
                }
                "onGround" -> if (isStandaloneStmt) "${prefix}setOnGround(${assign.value})" else "$compatPkg.ModporterLegacyWorldCompat.setEntityOnGround($entityExpr, ${assign.value})"
                "collided" -> if (isStandaloneStmt) "java.util.Objects.nonNull(${assign.value})" else "(${assign.value})"
                "motionX" -> rhsWithOp("${prefix}getMotion().x").let { rhs -> if (isStandaloneStmt) "${prefix}setMotion($rhs, ${prefix}getMotion().y, ${prefix}getMotion().z)" else "$compatPkg.ModporterLegacyWorldCompat.setEntityMotionX($entityExpr, $rhs)" }
                "motionY" -> rhsWithOp("${prefix}getMotion().y").let { rhs -> if (isStandaloneStmt) "${prefix}setMotion(${prefix}getMotion().x, $rhs, ${prefix}getMotion().z)" else "$compatPkg.ModporterLegacyWorldCompat.setEntityMotionY($entityExpr, $rhs)" }
                "motionZ" -> rhsWithOp("${prefix}getMotion().z").let { rhs -> if (isStandaloneStmt) "${prefix}setMotion(${prefix}getMotion().x, ${prefix}getMotion().y, $rhs)" else "$compatPkg.ModporterLegacyWorldCompat.setEntityMotionZ($entityExpr, $rhs)" }
                "posX" -> rhsWithOp("${prefix}getPosX()").let { rhs -> if (isStandaloneStmt) "${prefix}setRawPosition($rhs, ${prefix}getPosY(), ${prefix}getPosZ())" else "$compatPkg.ModporterLegacyWorldCompat.setEntityPosX($entityExpr, $rhs)" }
                "posY" -> rhsWithOp("${prefix}getPosY()").let { rhs -> if (isStandaloneStmt) "${prefix}setRawPosition(${prefix}getPosX(), $rhs, ${prefix}getPosZ())" else "$compatPkg.ModporterLegacyWorldCompat.setEntityPosY($entityExpr, $rhs)" }
                "posZ" -> rhsWithOp("${prefix}getPosZ()").let { rhs -> if (isStandaloneStmt) "${prefix}setRawPosition(${prefix}getPosX(), ${prefix}getPosY(), $rhs)" else "$compatPkg.ModporterLegacyWorldCompat.setEntityPosZ($entityExpr, $rhs)" }
                else -> null
            } ?: continue
            if (isStandaloneStmt && exprStmt != null) {
                exprStmt.replace(StaticJavaParser.parseStatement("$replacement;"))
            } else {
                assign.replace(StaticJavaParser.parseExpression(replacement))
            }
            changed = true
        }

        // Entity `.dimension != 0` / `== 0` checks
        for (bin in cu.findAll(com.github.javaparser.ast.expr.BinaryExpr::class.java).toList()) {
            if (bin.findCompilationUnit().isEmpty) continue
            if (bin.operator !in setOf(com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS, com.github.javaparser.ast.expr.BinaryExpr.Operator.NOT_EQUALS)) continue
            val fa = bin.left as? FieldAccessExpr ?: continue
            if (fa.nameAsString == "dimension" && bin.right.toString() == "0" &&
                isProjectEntityReceiver(cu, fa.scope, fa, sdkContext, projectEntityFqns, projectFieldTypeFqns)
            ) {
                val op = if (bin.operator == com.github.javaparser.ast.expr.BinaryExpr.Operator.EQUALS) "==" else "!="
                bin.replace(StaticJavaParser.parseExpression("(${fa.scope}.world.getDimensionKey() $op net.minecraft.world.World.OVERWORLD)"))
                changed = true
            }
        }

        // Rewrite `field.shootingEntity` reads/writes on projectile variables -> `getShooter()` / `setShooter(...)`
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty || fa.nameAsString != "shootingEntity") continue
            val enc = fa.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (fa.scope is ThisExpr || fa.scope is com.github.javaparser.ast.expr.SuperExpr) {
                val hasOwn = enc?.fields?.any { f -> f.variables.any { it.nameAsString == "shootingEntity" } } == true
                val isProjCls = enc?.extendedTypes?.any {
                    it.nameAsString.substringAfterLast('.') in setOf(
                        "ProjectileEntity", "AbstractArrowEntity", "ThrowableEntity",
                        "DamagingProjectileEntity", "AbstractFireballEntity", "EntityFireball", "FireballEntity",
                    )
                } == true
                if (hasOwn || !isProjCls) continue
            }
            val p = fa.parentNode.orElse(null)
            if (p is AssignExpr && p.target === fa && p.operator == AssignExpr.Operator.ASSIGN) {
                p.replace(StaticJavaParser.parseExpression("${fa.scope}.setShooter(${p.value})"))
                changed = true
            } else if (p !is AssignExpr || p.target !== fa) {
                fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getShooter()"))
                changed = true
            }
        }
        // Rewrite standalone `++/--` on entity `posX/Y/Z` and `motionX/Y/Z` BEFORE read rewrites
        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val unary = stmt.expression as? com.github.javaparser.ast.expr.UnaryExpr ?: continue
            val op = unary.operator
            val sign = when (op) {
                com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_INCREMENT,
                com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_INCREMENT -> 1
                com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_DECREMENT,
                com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_DECREMENT -> -1
                else -> continue
            }
            val (scopeExpr, fieldName) = extractReceiverAndField(unary.expression) ?: continue
            if (fieldName !in setOf("posX", "posY", "posZ", "motionX", "motionY", "motionZ")) continue
            val outerPrefix = resolveUnscopedEntityPrefix(cu, scopeExpr, unary, sdkContext, projectEntityFqns, projectFieldTypeFqns, fieldName) ?: continue
            val prefix = if (scopeExpr != null && scopeExpr !is ThisExpr) "${scopeExpr}." else outerPrefix
            val d = if (sign > 0) "1.0D" else "-1.0D"
            val repStmt = when (fieldName) {
                "posX" -> "${prefix}setRawPosition(${prefix}getPosX() + $d, ${prefix}getPosY(), ${prefix}getPosZ());"
                "posY" -> "${prefix}setRawPosition(${prefix}getPosX(), ${prefix}getPosY() + $d, ${prefix}getPosZ());"
                "posZ" -> "${prefix}setRawPosition(${prefix}getPosX(), ${prefix}getPosY(), ${prefix}getPosZ() + $d);"
                "motionX" -> "${prefix}setMotion(${prefix}getMotion().add($d, 0.0D, 0.0D));"
                "motionY" -> "${prefix}setMotion(${prefix}getMotion().add(0.0D, $d, 0.0D));"
                else -> "${prefix}setMotion(${prefix}getMotion().add(0.0D, 0.0D, $d));"
            }
            stmt.replace(StaticJavaParser.parseStatement(repStmt))
            changed = true
        }

        // Fold `picked = new EntityRayTraceResult(ent); picked.hitVec = vec;` into 2-arg `new EntityRayTraceResult(ent, vec)`
        for (blk in cu.findAll(BlockStmt::class.java).toList()) {
            if (blk.findCompilationUnit().isEmpty) continue
            var i = 0
            while (i < blk.statements.size) {
                val stmt = blk.statements[i]
                val exprStmt = stmt as? ExpressionStmt
                val assign = exprStmt?.expression as? AssignExpr
                val fa = assign?.target as? FieldAccessExpr
                if (assign != null && assign.operator == AssignExpr.Operator.ASSIGN &&
                    fa != null && fa.nameAsString == "hitVec" &&
                    isRayTraceResultReceiver(cu, fa.scope, fa, sdkContext)
                ) {
                    val vName = (fa.scope as? NameExpr)?.nameAsString
                    val prev = if (i > 0) blk.statements[i - 1] as? ExpressionStmt else null
                    val prevAssign = prev?.expression as? AssignExpr
                    val prevVar = (prev?.expression as? com.github.javaparser.ast.expr.VariableDeclarationExpr)
                        ?.variables?.firstOrNull { it.nameAsString == vName }
                    val oce = when {
                        vName != null && prevAssign?.target?.toString() == vName -> prevAssign.value as? ObjectCreationExpr
                        vName != null && prevVar != null -> prevVar.initializer.orElse(null) as? ObjectCreationExpr
                        else -> null
                    }
                    if (oce != null && oce.type.nameAsString.endsWith("EntityRayTraceResult") && oce.arguments.size == 1) {
                        oce.addArgument(assign.value.clone())
                        blk.statements.removeAt(i)
                        changed = true
                        continue
                    } else if (vName != null) {
                        stmt.replace(
                            StaticJavaParser.parseStatement(
                                "if ($vName instanceof net.minecraft.util.math.EntityRayTraceResult) { $vName = new net.minecraft.util.math.EntityRayTraceResult(((net.minecraft.util.math.EntityRayTraceResult) $vName).getEntity(), ${assign.value}); }"
                            )
                        )
                        changed = true
                    }
                }
                i++
            }
        }

        // Project-wide Entity field reads (`posX/Y/Z`, `motionX/Y/Z`, `width`, `height`, `isDead`, `onGround`, `timeUntilPortal`), RayTraceResult.hitVec -> getHitVec(), and Entity.getName() -> .getString()
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            if (fa.nameAsString in setOf("head", "leg1", "leg2", "leg3", "leg4")) {
                val enc = fa.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    ?: findDeclaredVarType(fa, enc, fa.scope)?.asString()
                    ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                val sFqn = sType?.substringBefore('<')
                val isQuad = sFqn != null && (
                    sFqn in projectQuadrupedModelFqns ||
                        projectQuadrupedModelFqns.any { it.substringAfterLast('.') == sFqn.substringAfterLast('.') } ||
                        sFqn.substringAfterLast('.') in setOf("ModelQuadruped", "QuadrupedModel", "ModelCow", "CowModel", "ModelPig", "PigModel", "ModelSheep1", "ModelSheep2", "SheepModel", "SheepWoolModel") ||
                        sdkContext?.targetIndex?.isSubtype(sFqn, "net.minecraft.client.renderer.entity.model.QuadrupedModel") == true ||
                        sdkContext?.sourceIndex?.isSubtype(sFqn, "net.minecraft.client.model.ModelQuadruped") == true
                    )
                if (isQuad) {
                    val mapped = when (fa.nameAsString) {
                        "head" -> "headModel"
                        "leg1" -> "legBackRight"
                        "leg2" -> "legBackLeft"
                        "leg3" -> "legFrontRight"
                        else -> "legFrontLeft"
                    }
                    fa.setName(mapped)
                    changed = true
                    continue
                }
            }
            if (fa.nameAsString == "isRiding") {
                val enc = fa.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    ?: findDeclaredVarType(fa, enc, fa.scope)?.asString()
                val scopeTail = fa.scope.toString().substringAfterLast('.')
                if ((sType != null && "Model" in sType) || scopeTail in setOf("entityModel", "mainModel", "bipedModel", "modelBipedMain")) {
                    fa.setName("isSitting")
                    changed = true
                    continue
                }
            }
            val parent = fa.parentNode.orElse(null)
            if (parent is AssignExpr && parent.target === fa) continue
            when (fa.nameAsString) {
                "posX", "posY", "posZ", "motionX", "motionY", "motionZ", "width", "height", "isDead", "onGround", "collided", "timeUntilPortal", "jumpHelper", "dimension" -> {
                    val encCls = fa.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val skipOwnDim = fa.nameAsString == "dimension" && (compatPkg.isEmpty() ||
                        (fa.scope is ThisExpr && encCls?.fields?.any { f -> f.variables.any { v -> v.nameAsString == "dimension" } } == true))
                    val replacement = if (skipOwnDim) null else when (fa.nameAsString) {
                        "posX" -> "${fa.scope}.getPosX()"
                        "posY" -> "${fa.scope}.getPosY()"
                        "posZ" -> "${fa.scope}.getPosZ()"
                        "motionX" -> "${fa.scope}.getMotion().x"
                        "motionY" -> "${fa.scope}.getMotion().y"
                        "motionZ" -> "${fa.scope}.getMotion().z"
                        "width" -> "${fa.scope}.getWidth()"
                        "height" -> "${fa.scope}.getHeight()"
                        "isDead" -> "(!${fa.scope}.isAlive())"
                        "onGround" -> "${fa.scope}.isOnGround()"
                        "collided" -> "(${fa.scope}.collidedHorizontally || ${fa.scope}.collidedVertically)"
                        "timeUntilPortal" -> "$compatPkg.ModporterLegacyWorldCompat.getTimeUntilPortal(${fa.scope})"
                        "jumpHelper" -> "${fa.scope}.getJumpController()"
                        "dimension" -> "$compatPkg.ModporterLegacyWorldCompat.dimensionId(${fa.scope})"
                        else -> null
                    }
                    if (replacement != null && isProjectEntityReceiver(cu, fa.scope, fa, sdkContext, projectEntityFqns, projectFieldTypeFqns, fa.nameAsString)) {
                        fa.replace(StaticJavaParser.parseExpression(replacement))
                        changed = true
                        continue
                    }
                }
                "isHidden" -> {
                    val enc = fa.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: findDeclaredVarType(fa, enc, fa.scope)?.asString()
                    val tail = fa.scope.toString().substringAfterLast('.')
                    if (sType?.substringBefore('<')?.substringAfterLast('.') == "ModelRenderer" ||
                        "ModelRenderer" in sType.orEmpty() ||
                        tail in setOf("bipedHead", "bipedHeadwear", "bipedBody", "bipedRightArm", "bipedLeftArm", "bipedRightLeg", "bipedLeftLeg")
                    ) {
                        fa.replace(StaticJavaParser.parseExpression("(!${fa.scope}.showModel)"))
                        changed = true
                        continue
                    }
                }
                "hitVec" -> if (isRayTraceResultReceiver(cu, fa.scope, fa, sdkContext)) {
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getHitVec()"))
                    changed = true
                    continue
                }
                "inventoryContainer" -> {
                    val enc = fa.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val sType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                        ?: findDeclaredVarType(fa, enc, fa.scope)?.asString()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, fa.scope)
                    val sTail = fa.scope.toString().substringAfterLast('.').lowercase()
                    val isPlayer = sType?.substringAfterLast('.') in setOf("PlayerEntity", "EntityPlayer", "ServerPlayerEntity", "EntityPlayerMP", "ClientPlayerEntity", "EntityPlayerSP", "AbstractClientPlayerEntity") ||
                        (sType != null && sdkContext?.targetIndex?.isSubtype(sType, "net.minecraft.entity.player.PlayerEntity") == true) ||
                        "player" in sTail
                    if (isPlayer) {
                        fa.setName("container")
                        changed = true
                        continue
                    }
                }
            }
        }
        for (ne in cu.findAll(NameExpr::class.java).toList()) {
            if (ne.findCompilationUnit().isEmpty) continue
            val p = ne.parentNode.orElse(null)
            if (p is FieldAccessExpr && p.name === ne) continue
            if (p is MethodCallExpr && p.name === ne) continue
            if (p is AssignExpr && p.target === ne) continue
            if (ne.nameAsString !in setOf("posX", "posY", "posZ", "motionX", "motionY", "motionZ", "width", "height", "isDead", "onGround", "collided", "timeUntilPortal", "jumpHelper", "dimension")) continue
            val encCls = ne.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            if (ne.nameAsString == "dimension" && (compatPkg.isEmpty() || encCls?.fields?.any { f -> f.variables.any { v -> v.nameAsString == "dimension" } } == true)) continue
            val prefix = resolveUnscopedEntityPrefix(cu, null, ne, sdkContext, projectEntityFqns, projectFieldTypeFqns) ?: continue
            val replacement = when (ne.nameAsString) {
                "posX" -> "${prefix}getPosX()"
                "posY" -> "${prefix}getPosY()"
                "posZ" -> "${prefix}getPosZ()"
                "motionX" -> "${prefix}getMotion().x"
                "motionY" -> "${prefix}getMotion().y"
                "motionZ" -> "${prefix}getMotion().z"
                "width" -> "${prefix}getWidth()"
                "height" -> "${prefix}getHeight()"
                "isDead" -> "(!${prefix}isAlive())"
                "onGround" -> "${prefix}isOnGround()"
                "collided" -> "(${prefix}collidedHorizontally || ${prefix}collidedVertically)"
                "timeUntilPortal" -> "$compatPkg.ModporterLegacyWorldCompat.getTimeUntilPortal(${prefix.removeSuffix(".")})"
                "jumpHelper" -> "${prefix}getJumpController()"
                "dimension" -> "$compatPkg.ModporterLegacyWorldCompat.dimensionId(${prefix.removeSuffix(".").ifEmpty { "this" }})"
                else -> null
            } ?: continue
            ne.replace(StaticJavaParser.parseExpression(replacement))
            changed = true
        }

        // Rewrite `world.getCollisionBoxes(entity, box).isEmpty()` -> `world.hasNoCollisions(entity, box)` (bottom-up so nested calls rewrite before enclosing replacements)
        for (call in cu.findAll(MethodCallExpr::class.java).asReversed()) {
            if (call.findCompilationUnit().isEmpty) continue
            if (call.nameAsString == "isEmpty" && call.arguments.isEmpty()) {
                val inner = call.scope.orElse(null) as? MethodCallExpr ?: continue
                if (inner.nameAsString == "getCollisionBoxes" && inner.arguments.size == 2 && inner.scope.isPresent) {
                    val worldExpr = inner.scope.get()
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$worldExpr.hasNoCollisions(${inner.getArgument(0)}, ${inner.getArgument(1)})"
                        )
                    )
                    changed = true
                    continue
                }
            }
            when (call.nameAsString) {
                "getName" -> if (call.arguments.isEmpty()) {
                    val parentCall = call.parentNode.orElse(null) as? MethodCallExpr
                    val alreadyStringified = parentCall != null && parentCall.nameAsString == "getString"
                    val enclosingMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val insideGetName = enclosingMethod?.nameAsString == "getName" &&
                        enclosingMethod.typeAsString.substringAfterLast('.') !in setOf("String", "java.lang.String")
                    if (!alreadyStringified && !insideGetName &&
                        isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                    ) {
                        val scopeStr = call.scope.orElse(null)?.toString() ?: "this"
                        call.replace(StaticJavaParser.parseExpression("$scopeStr.getName().getString()"))
                        changed = true
                    }
                }
                "getEntityBoundingBox" -> if (call.arguments.isEmpty()) {
                    call.setName("getBoundingBox")
                    changed = true
                }
                "setInWeb" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    val sc = call.scope.get()
                    call.replace(StaticJavaParser.parseExpression("$sc.setMotionMultiplier(net.minecraft.block.Blocks.COBWEB.getDefaultState(), new net.minecraft.util.math.vector.Vector3d(0.25D, 0.05D, 0.25D))"))
                    changed = true
                }
                "onStruckByLightning" -> if (call.arguments.size == 1 && call.scope.isPresent &&
                    isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                ) {
                    val sc = call.scope.get()
                    val arg0 = call.getArgument(0)
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call) {
                        stmt.replace(
                            StaticJavaParser.parseStatement(
                                "if ($sc.world instanceof net.minecraft.world.server.ServerWorld) { $sc.causeLightningStrike((net.minecraft.world.server.ServerWorld) $sc.world, $arg0); }"
                            )
                        )
                        changed = true
                    }
                }
                "getBrightnessForRender" -> if (call.arguments.isEmpty()) {
                    call.replace(StaticJavaParser.parseExpression("15728880"))
                    changed = true
                }
                "setEntityOnShoulder" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val sc = call.scope.get()
                    val arg0 = call.getArgument(0)
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "(($arg0) instanceof net.minecraft.entity.player.ServerPlayerEntity && $sc.func_213439_d((net.minecraft.entity.player.ServerPlayerEntity) ($arg0)))"
                        )
                    )
                    changed = true
                }
                "isNonBoss" -> if (call.arguments.isEmpty()) {
                    val sc = call.scope.orElse(null)
                    if (sc == null || sc.toString() == "super") {
                        call.replace(StaticJavaParser.parseExpression("true"))
                        changed = true
                    } else {
                        val scType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                        val isVanillaEntityType = scType in setOf(
                            "net.minecraft.entity.Entity",
                            "net.minecraft.entity.LivingEntity",
                            "net.minecraft.entity.MobEntity",
                            "net.minecraft.entity.EntityLivingBase",
                            "net.minecraft.entity.EntityLiving",
                        )
                        if (isVanillaEntityType ||
                            (scType == null && !isProjectEntityReceiver(cu, sc, call, sdkContext, projectEntityFqns, projectFieldTypeFqns))
                        ) {
                            call.replace(StaticJavaParser.parseExpression("(!((((Object) ($sc)) instanceof net.minecraft.entity.boss.WitherEntity) || (((Object) ($sc)) instanceof net.minecraft.entity.boss.dragon.EnderDragonEntity)))"))
                            changed = true
                        }
                    }
                }
                "applyAttributeModifiers" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val inner = call.scope.get() as? MethodCallExpr
                    if (inner != null && inner.nameAsString in setOf("getAttributeMap", "getAttributeManager") && inner.arguments.isEmpty()) {
                        val entExpr = inner.scope.orElse(ThisExpr())
                        call.replace(StaticJavaParser.parseExpression("$entExpr.getAttributeManager().reapplyModifiers(${call.getArgument(0)})"))
                        changed = true
                    }
                }
                "addLayer" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val rendererExpr = call.scope.get()
                    val arg = call.getArgument(0)
                    val coreArg = generateSequence(arg) {
                        when (it) {
                            is com.github.javaparser.ast.expr.EnclosedExpr -> it.inner
                            is com.github.javaparser.ast.expr.CastExpr -> it.expression
                            else -> null
                        }
                    }.last()
                    val oce = coreArg as? ObjectCreationExpr
                    val layerSimples = projectLayerRendererFqns.mapTo(HashSet()) { it.substringAfterLast('.') }
                    if (oce != null) {
                        val oceSimple = oce.type.nameAsString
                        val alreadyHasRendererArg = oce.arguments.any { a ->
                            val s = a.toString()
                            s == "this" || "render" in s.lowercase() || s == rendererExpr.toString()
                        }
                        if (oce.arguments.isEmpty() || (oceSimple in layerSimples && !alreadyHasRendererArg && "Geo" !in oceSimple)) {
                            oce.arguments.add(0, StaticJavaParser.parseExpression("((net.minecraft.client.renderer.entity.IEntityRenderer) ($rendererExpr))"))
                            changed = true
                        }
                    } else if (coreArg is NameExpr) {
                        val encM = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val encCtor = call.findAncestor(com.github.javaparser.ast.body.ConstructorDeclaration::class.java).orElse(null)
                        val scopeNode: com.github.javaparser.ast.Node? = encM ?: encCtor
                        scopeNode?.findAll(ObjectCreationExpr::class.java)?.forEach { varOce ->
                            val vOceSimple = varOce.type.nameAsString
                            val already = varOce.arguments.any { a ->
                                val s = a.toString()
                                s == "this" || "render" in s.lowercase() || s == rendererExpr.toString()
                            }
                            if (vOceSimple in layerSimples && !already && "Geo" !in vOceSimple &&
                                varOce.findAncestor(com.github.javaparser.ast.body.VariableDeclarator::class.java)
                                    .map { it.nameAsString == coreArg.nameAsString }.orElse(false)
                            ) {
                                varOce.arguments.add(0, StaticJavaParser.parseExpression("((net.minecraft.client.renderer.entity.IEntityRenderer) ($rendererExpr))"))
                                changed = true
                            }
                        }
                    }
                    val curArg = call.getArgument(0)
                    val unwrappedArg = generateSequence(curArg) { (it as? com.github.javaparser.ast.expr.EnclosedExpr)?.inner }.last()
                    val skipCast = "Geo" in rendererExpr.toString() || "Geo" in curArg.toString() || oce?.type?.isUsingDiamondOperator == true
                    if (!skipCast && (unwrappedArg !is com.github.javaparser.ast.expr.CastExpr || "LayerRenderer" !in unwrappedArg.typeAsString)) {
                        call.setArgument(0, StaticJavaParser.parseExpression("((net.minecraft.client.renderer.entity.layers.LayerRenderer) ($curArg))"))
                        changed = true
                    }
                }
                "getLookHelper" -> if (call.arguments.isEmpty()) {
                    call.setName("getLookController")
                    changed = true
                }
                "setDead" -> if (call.arguments.isEmpty()) {
                    call.setName("remove")
                    val entityReceiver = isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns) ||
                        call.scope.map { s ->
                            val resolved = runCatching { s.calculateResolvedType().describe() }.getOrNull()
                            resolved == null || isEntityFqn(resolved, sdkContext, projectEntityFqns)
                        }.orElse(true)
                    if (entityReceiver) {
                        call.addArgument(StaticJavaParser.parseExpression("true"))
                    }
                    changed = true
                }
                "onUpdate" -> if (call.arguments.isEmpty() && isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                    call.setName("tick")
                    changed = true
                }
                "onEntityUpdate" -> if (call.arguments.isEmpty() && isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                    call.setName("baseTick")
                    changed = true
                }
                "dismountRidingEntity" -> if (call.arguments.isEmpty()) {
                    call.setName("stopRiding")
                    changed = true
                }
                "getPersistentID" -> if (call.arguments.isEmpty()) {
                    call.setName("getUniqueID")
                    changed = true
                }
                "damageItem" -> if (call.arguments.size == 2) {
                    val second = call.getArgument(1)
                    call.addArgument(StaticJavaParser.parseExpression("modporterBroken -> modporterBroken.sendBreakAnimation(net.minecraft.util.Hand.MAIN_HAND)"))
                    changed = true
                }
                "setDescription" -> if (call.arguments.size == 1 && call.scope.orElse(null)?.let { "RangedAttribute" in it.toString() } == true) {
                    call.replace(call.scope.get().clone())
                    changed = true
                }
                "setAngry" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    call.replace(StaticJavaParser.parseExpression("${call.scope.get()}.setAngerTime((${call.getArgument(0)}) ? 400 : 0)"))
                    changed = true
                }
                "setDropItemsWhenDead" -> if (call.arguments.size == 1) {
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call && stmt.parentNode.orElse(null) is BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "isCreatureType" -> if (call.arguments.size == 2 && call.scope.isPresent && call.scope.get().toString() != "super") {
                    val sc = if (call.scope.get() is ThisExpr) "this" else "(${call.scope.get()})"
                    call.replace(StaticJavaParser.parseExpression("($sc.getType().getClassification() == (${call.getArgument(0)}))"))
                    changed = true
                }
                "getCustomNameTag" -> if (call.arguments.isEmpty()) {
                    val scopeStr = call.scope.orElse(null)?.toString() ?: "this"
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "($scopeStr.hasCustomName() ? $scopeStr.getCustomName().getString() : \"\")"
                        )
                    )
                    changed = true
                }
                "setCustomNameTag" -> if (call.arguments.size == 1) {
                    val arg = call.getArgument(0)
                    val aStr = arg.toString()
                    val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                    call.setName("setCustomName")
                    if (aType != "net.minecraft.util.text.ITextComponent" && !aStr.endsWith(".getDisplayName()") && "TextComponent" !in aStr) {
                        call.setArgument(0, StaticJavaParser.parseExpression("new net.minecraft.util.text.StringTextComponent($aStr)"))
                    }
                    changed = true
                }
                "move" -> if (call.arguments.size == 4 && isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                    val mt = call.getArgument(0).clone()
                    val vec = StaticJavaParser.parseExpression<Expression>(
                        "new net.minecraft.util.math.vector.Vector3d(${call.getArgument(1)}, ${call.getArgument(2)}, ${call.getArgument(3)})"
                    )
                    call.setArguments(NodeList(mt, vec))
                    changed = true
                }
                "getMountedYOffset" -> if (call.arguments.size == 1 && isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                    call.arguments.clear()
                    changed = true
                }
                "setSize" -> if (call.arguments.size == 2 && (!call.scope.isPresent || call.scope.get() is ThisExpr || call.scope.get() is com.github.javaparser.ast.expr.SuperExpr) && isProjectEntityReceiver(cu, null, call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                    call.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) {
                            if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                            changed = true
                        }
                    }
                }
                "moveRelative" -> if (call.arguments.size == 4) {
                    val isEntScope = !call.scope.isPresent || call.scope.get().toString() in setOf("this", "super") ||
                        isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                    if (isEntScope) {
                        val vecExpr = "new net.minecraft.util.math.vector.Vector3d(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"
                        val fric = call.getArgument(3).clone()
                        call.setArguments(NodeList(fric, StaticJavaParser.parseExpression(vecExpr)))
                        changed = true
                    }
                }
                "dropItem" -> if (call.arguments.size == 2 && call.scope.isPresent &&
                    isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                ) {
                    val a0 = call.getArgument(0)
                    val a1 = call.getArgument(1)
                    val a1Type = runCatching { a1.calculateResolvedType().describe() }.getOrNull()
                    val a0Type = runCatching { a0.calculateResolvedType().describe() }.getOrNull()
                    val isBooleanFlag = a1 is BooleanLiteralExpr || a1Type == "boolean" || a1.toString() in setOf("true", "false")
                    val isStackArg = a0Type?.substringAfterLast('.') == "ItemStack" || ".copy()" in a0.toString()
                    if (!isBooleanFlag && !isStackArg) {
                        val stackExpr = "new net.minecraft.item.ItemStack($a0, $a1)"
                        call.setName("entityDropItem")
                        call.setArguments(NodeList(listOf(StaticJavaParser.parseExpression(stackExpr))))
                        changed = true
                    }
                }
                "onKillEntity" -> if (call.arguments.size == 1) {
                    val isSuper = call.scope.map { it.toString() == "super" }.orElse(false)
                    val isEnt = isSuper || isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (isEnt && stmt != null && stmt.expression === call) {
                        val prefix = if (isSuper) "super." else call.scope.map { "${it}." }.orElse("")
                        val worldExpr = if (!call.scope.isPresent || isSuper || call.scope.get() is ThisExpr) "this.world" else "${call.scope.get()}.world"
                        stmt.replace(
                            StaticJavaParser.parseStatement(
                                "if ($worldExpr instanceof net.minecraft.world.server.ServerWorld) { ${prefix}onKillEntity((net.minecraft.world.server.ServerWorld) $worldExpr, ${call.getArgument(0)}); }"
                            )
                        )
                        changed = true
                    }
                }
                "getExplosionResistance" -> if (call.arguments.size == 4 &&
                    call.scope.map { sc -> sc is ThisExpr || sc.toString() == "super" || isProjectEntityReceiver(cu, sc, call, sdkContext, projectEntityFqns, projectFieldTypeFqns) }.orElse(true)
                ) {
                    val expl = call.getArgument(0).clone()
                    val wArg = call.getArgument(1).clone()
                    val pArg = call.getArgument(2).clone()
                    val stArg = call.getArgument(3).clone()
                    call.setArguments(
                        NodeList(
                            expl,
                            wArg,
                            pArg,
                            stArg,
                            StaticJavaParser.parseExpression("($wArg).getFluidState($pArg)"),
                            StaticJavaParser.parseExpression("($stArg).getExplosionResistance($wArg, $pArg, $expl)"),
                        )
                    )
                    changed = true
                }
                "renderBrokenItemStack" -> if (call.arguments.size == 1 && call.scope.isPresent &&
                    isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                ) {
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.renderBrokenItemStack(${call.scope.get()}, ${call.getArgument(0)})"))
                    changed = true
                }
                "rayTrace" -> if (call.arguments.size == 2 && call.scope.isPresent &&
                    isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                ) {
                    call.replace(StaticJavaParser.parseExpression("${call.scope.get()}.pick(${call.getArgument(0)}, ${call.getArgument(1)}, false)"))
                    changed = true
                }
                "preRenderCallback" -> if (call.arguments.size == 2 &&
                    call.scope.map { it.toString() in setOf("this", "super") }.orElse(true)
                ) {
                    val encMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                    val msName = encMethod?.parameters?.firstOrNull { "MatrixStack" in it.typeAsString }?.nameAsString
                        ?: "new com.mojang.blaze3d.matrix.MatrixStack()"
                    val a0 = call.getArgument(0).clone()
                    val a1 = call.getArgument(1).clone()
                    call.setArguments(NodeList(a0, StaticJavaParser.parseExpression(msName), a1))
                    changed = true
                }
                "setLightmap" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call && stmt.parentNode.orElse(null) is BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "renderModel" -> if (call.arguments.size == 7 && call.scope.map { it.toString() == "super" }.orElse(false)) {
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call && stmt.parentNode.orElse(null) is BlockStmt) {
                        stmt.remove()
                        changed = true
                    }
                }
                "renderItemSide" -> if (modelCompatPkg.isNotEmpty() && call.arguments.size == 4 && call.scope.isPresent) {
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.renderItemSide(${call.arguments.joinToString(", ")})"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "getEntityClassRenderObject" -> if (modelCompatPkg.isNotEmpty() && call.arguments.size == 1 && call.scope.isPresent) {
                    call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.getEntityClassRenderObject(${call.scope.get()}, ${call.getArgument(0)})"))
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "getThrower" -> if (call.arguments.isEmpty() && call.scope.isPresent && !call.scope.get().toString().equals("this") && !call.scope.get().toString().equals("super")) {
                    val s = call.scope.get()
                    call.replace(StaticJavaParser.parseExpression("(($s).getShooter() instanceof net.minecraft.entity.LivingEntity ? (net.minecraft.entity.LivingEntity) ($s).getShooter() : null)"))
                    changed = true
                }
                "shoot" -> if (call.arguments.size == 6 && call.scope.isPresent) {
                    call.setName("setDirectionAndMovement")
                    changed = true
                }
                "getEntityBoundingBox", "getCollisionBoundingBox" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    if (isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        call.setName("getBoundingBox")
                        changed = true
                    }
                }
                "getPositionEyes" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    if (isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        call.setName("getEyePosition")
                        changed = true
                    }
                }
                "isEntityInvulnerable" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    if (isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        call.setName("isInvulnerableTo")
                        changed = true
                    }
                }
                "hasHome" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    if (isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        call.replace(StaticJavaParser.parseExpression("((${call.scope.get()}).getMaximumHomeDistance() != -1.0F)"))
                        changed = true
                    }
                }
                "onUpdateNavigation" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    val sStr = call.scope.get().toString()
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull()
                    if (sType?.contains("PathNavigat") == true || "navigator" in sStr.lowercase()) {
                        call.setName("tick")
                        changed = true
                    }
                }
                "render" -> if (call.arguments.size == 5 && isTesrDispatcherReceiver(cu, call.scope.orElse(null), call)) {
                    val s = call.scope.get()
                    val te = call.getArgument(0)
                    val pt = call.getArgument(4)
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$s.renderTileEntity($te, $pt, new com.mojang.blaze3d.matrix.MatrixStack(), net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource())"
                        )
                    )
                    changed = true
                } else if (modelCompatPkg.isNotEmpty() && call.arguments.size == 1 && call.scope.isPresent) {
                    val sc = call.scope.get()
                    if (sc !is ThisExpr && sc !is com.github.javaparser.ast.expr.SuperExpr) {
                        val tailField = (sc as? FieldAccessExpr)?.nameAsString
                        val sType = runCatching { sc.calculateResolvedType().describe() }.getOrNull()
                            ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, sc)
                        val isBipedPart = tailField in setOf(
                            "bipedHead", "bipedHeadwear", "bipedBody", "bipedRightArm", "bipedLeftArm",
                            "bipedRightLeg", "bipedLeftLeg", "bipedLeftArmwear", "bipedRightArmwear",
                            "bipedLeftLegwear", "bipedRightLegwear", "bipedBodyWear",
                        )
                        if (isBipedPart || sType?.substringAfterLast('.') == "ModelRenderer") {
                            call.replace(StaticJavaParser.parseExpression("$modelCompatPkg.ModporterLegacyModels.renderModelPart($sc, ${call.getArgument(0)})"))
                            cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                            changed = true
                        }
                    }
                }
                "removeSunnyPath" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    val sStr = call.scope.get().toString()
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull()
                    if (sType?.contains("PathNavigat") == true || "navigator" in sStr.lowercase()) {
                        call.setName("trimPath")
                        changed = true
                    }
                }
                "getType" -> if (call.arguments.isEmpty() && call.scope.isPresent && projectEntityGetTypeFqns.isNotEmpty()) {
                    val s = call.scope.get()
                    val sType = runCatching { s.calculateResolvedType().describe() }.getOrNull()
                        ?: Forge1122BlockAndItemRewriter.inferExprTypeFqn(cu, s)
                    val sSimple = sType?.substringAfterLast('.')
                    if (sType in projectEntityGetTypeFqns ||
                        (sSimple != null && projectEntityGetTypeFqns.any { it.substringAfterLast('.') == sSimple })
                    ) {
                        call.setName("getModEntityType")
                        changed = true
                    }
                }
                "registerFixesMob" -> if (call.arguments.size == 2 && call.scope.map { it.toString().substringAfterLast('.') in setOf("EntityLiving", "MobEntity") }.orElse(true)) {
                    call.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) { stmt.remove(); changed = true }
                    }
                }
                "doRender" -> if (call.arguments.size == 6 && call.scope.isPresent) {
                    val scopeStr = call.scope.get().toString()
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$scopeStr.render(${call.getArgument(0)}, (float) (${call.getArgument(4)}), (float) (${call.getArgument(5)}), new com.mojang.blaze3d.matrix.MatrixStack(), net.minecraft.client.Minecraft.getInstance().getRenderTypeBuffers().getBufferSource(), 15728880)"
                        )
                    )
                    changed = true
                }
                "disableAlpha" -> if (call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    call.setName("disableAlphaTest")
                    changed = true
                }
                "enableAlpha" -> if (call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    call.setName("enableAlphaTest")
                    changed = true
                }
                "glLineWidth" -> if (call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    call.setName("lineWidth")
                    changed = true
                }
                "generateDisplayLists" -> if (call.arguments.size == 1 && call.scope.map { it.toString().substringAfterLast('.') == "GLAllocation" }.orElse(false)) {
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glGenLists(${call.getArgument(0)})"))
                    changed = true
                }
                "deleteDisplayLists" -> if (call.arguments.size in 1..2 && call.scope.map { it.toString().substringAfterLast('.') == "GLAllocation" }.orElse(false)) {
                    val rangeArg = if (call.arguments.size == 2) call.getArgument(1).toString() else "1"
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glDeleteLists(${call.getArgument(0)}, $rangeArg)"))
                    changed = true
                }
                "glNewList", "glDeleteLists" -> if (call.arguments.size == 2 && call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    call.setScope(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11"))
                    changed = true
                }
                "glEndList" -> if (call.arguments.isEmpty() && call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    call.setScope(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11"))
                    changed = true
                }
                "glBegin", "glEnd", "glVertex2f", "glVertex3f", "glTexCoord2f", "glNormal3f" -> if (call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    call.setScope(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11"))
                    changed = true
                }
                "setTextureOffset" -> if (modelCompatPkg.isNotEmpty() && call.arguments.size == 3 &&
                    call.getArgument(0).let { a -> a.isStringLiteralExpr || runCatching { a.calculateResolvedType().describe() }.getOrNull() == "java.lang.String" }
                ) {
                    val modelExpr = call.scope.orElse(null)?.toString() ?: "this"
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$modelCompatPkg.ModporterLegacyModels.setNamedTextureOffset($modelExpr, ${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"
                        )
                    )
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "addBox" -> if (modelCompatPkg.isNotEmpty() && call.arguments.size == 7 && call.scope.isPresent &&
                    call.getArgument(0).let { a -> a.isStringLiteralExpr || runCatching { a.calculateResolvedType().describe() }.getOrNull() == "java.lang.String" }
                ) {
                    val mrExpr = call.scope.get()
                    call.replace(
                        StaticJavaParser.parseExpression(
                            "$modelCompatPkg.ModporterLegacyModels.addNamedBox($mrExpr, ${call.arguments.joinToString(", ")})"
                        )
                    )
                    cu.addImport("$modelCompatPkg.ModporterLegacyModels")
                    changed = true
                }
                "callList" -> if (call.arguments.size == 1 && call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    call.setScope(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11"))
                    call.setName("glCallList")
                    changed = true
                }
                "glEnableClientState", "glDisableClientState" -> if (call.arguments.size == 1 && call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    call.setScope(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11"))
                    changed = true
                }
                "glVertexPointer", "glColorPointer", "glTexCoordPointer" -> if (call.arguments.size == 4 && call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    val lastArg = call.getArgument(3)
                    val lastType = runCatching { lastArg.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val arg3Expr = if ("Buffer" in lastType) lastArg.toString() else "(long) ($lastArg)"
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.${call.nameAsString}(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}, $arg3Expr)"))
                    changed = true
                }
                "glNormalPointer" -> if (call.arguments.size == 3 && call.scope.map { it.toString().substringAfterLast('.') in setOf("GlStateManager", "RenderSystem") }.orElse(false)) {
                    val lastArg = call.getArgument(2)
                    val lastType = runCatching { lastArg.calculateResolvedType().describe() }.getOrNull().orEmpty()
                    val arg2Expr = if ("Buffer" in lastType) lastArg.toString() else "(long) ($lastArg)"
                    call.replace(StaticJavaParser.parseExpression("org.lwjgl.opengl.GL11.glNormalPointer(${call.getArgument(0)}, ${call.getArgument(1)}, $arg2Expr)"))
                    changed = true
                }
                "createEntityByIDFromName" -> if (call.arguments.size == 2 && call.scope.map { it.toString().substringAfterLast('.') == "EntityList" }.orElse(false)) {
                    val idArg = call.getArgument(0)
                    val wArg = call.getArgument(1)
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.entity.EntityType.byKey(($idArg).toString()).map(t -> t.create($wArg)).orElse(null)"))
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.entity.EntityList" }
                    changed = true
                }
                "getTranslationName" -> if (call.arguments.size == 1 && call.scope.map { it.toString().substringAfterLast('.') == "EntityList" }.orElse(false)) {
                    val idArg = call.getArgument(0)
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.entity.EntityType.byKey(($idArg).toString()).map(net.minecraft.entity.EntityType::getTranslationKey).orElse(\"generic\")"))
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.entity.EntityList" }
                    changed = true
                }
                "getKey" -> if (call.arguments.size == 1 && call.scope.map { it.toString().substringAfterLast('.') == "EntityList" }.orElse(false)) {
                    val arg = call.getArgument(0)
                    val aType = runCatching { arg.calculateResolvedType().describe() }.getOrNull()
                    if ((aType?.startsWith("java.lang.Class") == true || arg is com.github.javaparser.ast.expr.ClassExpr || "cls" in arg.toString().lowercase()) &&
                        hasRegistrar && metadata != null
                    ) {
                        val regPkg = Forge1122ConfigAndLegacyFmlRewriter.helperPackage(metadata)
                        call.replace(StaticJavaParser.parseExpression("$regPkg.ModporterModBusRegistrations.getEntityKey($arg)"))
                        cu.imports.removeIf { it.nameAsString == "net.minecraft.entity.EntityList" }
                        changed = true
                    } else if (arg !is com.github.javaparser.ast.expr.ClassExpr && aType?.startsWith("java.lang.Class") != true) {
                        call.replace(StaticJavaParser.parseExpression("net.minecraft.entity.EntityType.getKey(($arg).getType())"))
                        cu.imports.removeIf { it.nameAsString == "net.minecraft.entity.EntityList" }
                        changed = true
                    }
                }
                "getClass" -> if (call.arguments.size == 1 && call.scope.map { it.toString().substringAfterLast('.') == "EntityList" }.orElse(false)) {
                    val arg = call.getArgument(0)
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.getEntityClass($arg)"))
                    cu.imports.removeIf { it.nameAsString == "net.minecraft.entity.EntityList" }
                    changed = true
                }
                "isRiding" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    call.setName("isPassenger")
                    changed = true
                }
                "isEntityAlive" -> if (call.arguments.isEmpty()) {
                    if (isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        call.setName("isAlive")
                        changed = true
                    }
                }
                "isPlayerSleeping" -> if (call.arguments.isEmpty()) {
                    if (isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        call.setName("isSleeping")
                        changed = true
                    }
                }
                "travel" -> if (call.arguments.size == 3) {
                    val isSuperOrEnt = call.scope.map {
                        it.toString() == "super" || isProjectEntityReceiver(cu, it, call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                    }.orElse(false)
                    if (isSuperOrEnt) {
                        val vecExpr = "new net.minecraft.util.math.vector.Vector3d(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)})"
                        call.setArguments(NodeList.nodeList(StaticJavaParser.parseExpression<Expression>(vecExpr)))
                        changed = true
                    }
                }
                "getCameraPosition" -> if (call.arguments.isEmpty() && call.scope.map { it.toString().substringAfterLast('.') == "ActiveRenderInfo" }.orElse(false)) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getActiveRenderInfo().getProjectedView()"))
                    changed = true
                }
                "getSystemTime" -> if (call.arguments.isEmpty() && call.scope.map { it.toString().substringAfterLast('.') == "Minecraft" }.orElse(false)) {
                    call.replace(StaticJavaParser.parseExpression("net.minecraft.util.Util.milliTime()"))
                    changed = true
                }
                "getTextureManager" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    val s = call.scope.get()
                    val sStr = s.toString()
                    val sType = runCatching { s.calculateResolvedType().describe() }.getOrNull()
                    if (sStr.endsWith("getRenderManager()") || sStr.substringAfterLast('.') == "renderManager" ||
                        sType in setOf("net.minecraft.client.renderer.entity.RenderManager", "net.minecraft.client.renderer.entity.EntityRendererManager")
                    ) {
                        call.replace(StaticJavaParser.parseExpression("$s.textureManager"))
                        changed = true
                    }
                }
                "setModelAttributes" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(0)}).copyModelAttributesTo(${call.scope.get()})"))
                    changed = true
                }
                "setRotationAngles" -> if (call.arguments.size == 7 && call.scope.isPresent) {
                    call.setArguments(
                        NodeList(
                            call.getArgument(6).clone(),
                            call.getArgument(0).clone(),
                            call.getArgument(1).clone(),
                            call.getArgument(2).clone(),
                            call.getArgument(3).clone(),
                            call.getArgument(4).clone(),
                        )
                    )
                    changed = true
                }
                "setBrightness" -> if (call.arguments.size == 3) {
                    call.replace(StaticJavaParser.parseExpression("false"))
                    changed = true
                }
                "unsetBrightness" -> if (call.arguments.isEmpty()) {
                    val stmt = call.findAncestor(ExpressionStmt::class.java).orElse(null)
                    if (stmt != null && stmt.expression === call) {
                        if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                        changed = true
                    }
                }
                "getPositionVector" -> if (call.arguments.isEmpty() && call.scope.isPresent) {
                    if (isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        call.setName("getPositionVec")
                        changed = true
                    }
                }
                "getEntityData" -> if (call.arguments.isEmpty()) {
                    if (isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        call.setName("getPersistentData")
                        changed = true
                    }
                }
                "dismountEntity" -> if (call.arguments.size == 1 && compatPkg.isNotEmpty() &&
                    isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                ) {
                    val recv = call.scope.orElse(null)?.takeIf { it.toString() != "super" } ?: ThisExpr()
                    call.replace(StaticJavaParser.parseExpression("$compatPkg.ModporterLegacyWorldCompat.dismountEntity($recv, ${call.getArgument(0)})"))
                    changed = true
                }
                "getDistance" -> if (call.arguments.size == 3 &&
                    isProjectEntityReceiver(cu, call.scope.orElse(null), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                ) {
                    val pfx = call.scope.map { "$it." }.orElse("")
                    call.replace(StaticJavaParser.parseExpression("Math.sqrt(${pfx}getDistanceSq(${call.getArgument(0)}, ${call.getArgument(1)}, ${call.getArgument(2)}))"))
                    changed = true
                }
                "getDistanceSqToCenter" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    if (isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        val pos = call.getArgument(0)
                        call.replace(StaticJavaParser.parseExpression("${call.scope.get()}.getDistanceSq(($pos).getX() + 0.5D, ($pos).getY() + 0.5D, ($pos).getZ() + 0.5D)"))
                        changed = true
                    }
                }
                "getDistanceSq" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    if (isProjectEntityReceiver(cu, call.scope.get(), call, sdkContext, projectEntityFqns, projectFieldTypeFqns)) {
                        val pos = call.getArgument(0)
                        val enclosing = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val aType = runCatching { pos.calculateResolvedType().describe() }.getOrNull()
                            ?: findDeclaredVarType(call, enclosing, pos)?.asString()
                        val posStr = pos.toString().lowercase()
                        val looksBlockPos = aType?.endsWith("BlockPos") == true ||
                            (aType == null && ("pos" in posStr || "center" in posStr || "home" in posStr) && "entity" !in posStr && posStr != "this")
                        if (looksBlockPos) {
                            call.replace(StaticJavaParser.parseExpression("${call.scope.get()}.getDistanceSq(($pos).getX() + 0.5D, ($pos).getY() + 0.5D, ($pos).getZ() + 0.5D)"))
                            changed = true
                        }
                    }
                }
                "getPathToPos" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val sType = runCatching { call.scope.get().calculateResolvedType().describe() }.getOrNull()
                    if (sType == null || "PathNavigat" in sType || "path" in call.scope.get().toString().lowercase()) {
                        call.addArgument("1")
                        changed = true
                    }
                }
                "handleWaterMovement" -> if (call.arguments.isEmpty()) {
                    call.setName("isInWater")
                    changed = true
                }
                "rayTraceBlocks" -> if (call.arguments.size in setOf(2, 3, 5) && call.scope.isPresent) {
                    val w = call.scope.get()
                    val start = call.getArgument(0)
                    val end = call.getArgument(1)
                    if (call.arguments.size == 2) {
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "$w.rayTraceBlocks(new net.minecraft.util.math.RayTraceContext($start, $end, net.minecraft.util.math.RayTraceContext.BlockMode.OUTLINE, net.minecraft.util.math.RayTraceContext.FluidMode.NONE, null))"
                            )
                        )
                    } else {
                        val stopOnLiq = call.getArgument(2)
                        val m = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val entityArg = m?.parameters?.firstOrNull {
                            it.typeAsString.substringAfterLast('.') in setOf("Entity", "EntityLivingBase", "LivingEntity", "EntityPlayer", "PlayerEntity")
                        }?.nameAsString ?: "null"
                        call.replace(
                            StaticJavaParser.parseExpression(
                                "$w.rayTraceBlocks(new net.minecraft.util.math.RayTraceContext($start, $end, net.minecraft.util.math.RayTraceContext.BlockMode.COLLIDER, ($stopOnLiq) ? net.minecraft.util.math.RayTraceContext.FluidMode.ANY : net.minecraft.util.math.RayTraceContext.FluidMode.NONE, $entityArg))"
                            )
                        )
                    }
                    changed = true
                }
                "preDrawBatch" -> if (call.arguments.isEmpty() && isTesrDispatcherReceiver(cu, call.scope.orElse(null), call)) {
                    call.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) { stmt.remove(); changed = true }
                    }
                }
                "drawBatch" -> if (call.arguments.size == 1 && isTesrDispatcherReceiver(cu, call.scope.orElse(null), call)) {
                    call.findAncestor(ExpressionStmt::class.java).ifPresent { stmt ->
                        if (stmt.expression === call) { stmt.remove(); changed = true }
                    }
                }
                "getRenderer", "getEntityRenderObject" -> if (call.arguments.size == 1) {
                    val pNode = call.parentNode.orElse(null)
                    val pVar = pNode as? VariableDeclarator
                    val t = pVar?.type as? ClassOrInterfaceType
                    if (t != null && t.nameAsString in setOf("Render", "EntityRenderer") && t.typeArguments.isPresent) {
                        val ta = t.typeArguments.get()
                        if (ta.size == 1 && !ta[0].isWildcardType) {
                            val wildcard = StaticJavaParser.parseClassOrInterfaceType("Dummy<? super ${ta[0]}>").typeArguments.get()[0]
                            t.setTypeArguments(wildcard)
                            changed = true
                        }
                    } else if (pNode is com.github.javaparser.ast.stmt.ReturnStmt) {
                        val encMethod = call.findAncestor(MethodDeclaration::class.java).orElse(null)
                        val retT = encMethod?.type as? ClassOrInterfaceType
                        if (retT != null && retT.nameAsString in setOf("Render", "EntityRenderer") && retT.typeArguments.isPresent) {
                            val ta = retT.typeArguments.get()
                            if (ta.size == 1 && !ta[0].isWildcardType) {
                                call.replace(StaticJavaParser.parseExpression("((net.minecraft.client.renderer.entity.EntityRenderer) $call)"))
                                changed = true
                            }
                        }
                    }
                }
                "bindTexture" -> if (call.arguments.size == 1 && call.scope.isPresent) {
                    val s = call.scope.get()
                    val sStr = s.toString()
                    if (!sStr.endsWith("textureManager") && !sStr.endsWith("getTextureManager()")) {
                        val enc = call.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                        val sType = runCatching { s.calculateResolvedType().describe() }.getOrNull()
                            ?: findDeclaredVarType(call, enc, s)?.asString()
                        val tail = sStr.substringAfterLast('.')
                        val isRenderer = (sType != null && (sType.contains("Renderer") || sType.endsWith("Render") || sType in projectEntityFqns.plus("Render"))) ||
                            sType?.let { projectLayerRendererFqns.isNotEmpty() && "Render" in it } == true ||
                            tail in setOf("renderer", "entityRenderer", "renderManager") ||
                            sStr.startsWith("Render")
                        if (isRenderer) {
                            call.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().getTextureManager().bindTexture(${call.getArgument(0)})"))
                            changed = true
                        }
                    }
                }
                "copyModelAngles" -> if (call.arguments.size == 2 && call.scope.map { it.toString().substringAfterLast('.') in setOf("ModelBase", "EntityModel") }.orElse(false)) {
                    call.replace(StaticJavaParser.parseExpression("(${call.getArgument(1)}).copyModelAngles(${call.getArgument(0)})"))
                    changed = true
                }
            }
        }

        for (stmt in cu.findAll(ExpressionStmt::class.java).toList()) {
            if (stmt.findCompilationUnit().isEmpty) continue
            val assign = stmt.expression as? AssignExpr ?: continue
            val fa = assign.target as? FieldAccessExpr ?: continue
            if (fa.nameAsString in setOf("interpPosX", "interpPosY", "interpPosZ") &&
                fa.scope.toString().substringAfterLast('.') == "Particle"
            ) {
                if (stmt.parentNode.orElse(null) is BlockStmt) stmt.remove() else stmt.replace(BlockStmt())
                changed = true
            }
        }
        for (fa in cu.findAll(FieldAccessExpr::class.java).toList()) {
            if (fa.findCompilationUnit().isEmpty) continue
            when {
                fa.nameAsString in setOf("interpPosX", "interpPosY", "interpPosZ") &&
                    fa.scope.toString().substringAfterLast('.') == "Particle" -> {
                    val p = fa.parentNode.orElse(null)
                    if (!(p is AssignExpr && p.target === fa)) {
                        val coord = when (fa.nameAsString) {
                            "interpPosX" -> "x"
                            "interpPosY" -> "y"
                            else -> "z"
                        }
                        fa.replace(StaticJavaParser.parseExpression("net.minecraft.client.Minecraft.getInstance().gameRenderer.getActiveRenderInfo().getProjectedView().$coord"))
                        changed = true
                    }
                }
                fa.nameAsString in setOf("viewerPosX", "viewerPosY", "viewerPosZ") && (
                    fa.scope.toString().endsWith("getRenderManager()") ||
                        "RenderManager" in fa.scope.toString() ||
                        runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull() in setOf(
                            "net.minecraft.client.renderer.entity.RenderManager",
                            "net.minecraft.client.renderer.entity.EntityRendererManager",
                        )
                    ) -> {
                    val coord = when (fa.nameAsString) {
                        "viewerPosX" -> "x"
                        "viewerPosY" -> "y"
                        else -> "z"
                    }
                    fa.replace(StaticJavaParser.parseExpression("${fa.scope}.info.getProjectedView().$coord"))
                    changed = true
                }
                fa.nameAsString in setOf("staticPlayerX", "staticPlayerY", "staticPlayerZ") &&
                    fa.scope.toString().substringAfterLast('.') == "TileEntityRendererDispatcher" -> {
                    val coord = when (fa.nameAsString) {
                        "staticPlayerX" -> "x"
                        "staticPlayerY" -> "y"
                        else -> "z"
                    }
                    fa.replace(
                        StaticJavaParser.parseExpression(
                            "net.minecraft.client.renderer.tileentity.TileEntityRendererDispatcher.instance.renderInfo.getProjectedView().$coord"
                        )
                    )
                    changed = true
                }
                fa.nameAsString == "capabilities" -> {
                    val scopeType = runCatching { fa.scope.calculateResolvedType().describe() }.getOrNull()
                    if (scopeType == null || "Player" in scopeType || sdkContext?.sourceIndex?.isSubtype(scopeType, "net.minecraft.entity.player.EntityPlayer") == true) {
                        fa.setName("abilities")
                        changed = true
                    }
                }
                fa.nameAsString == "eyeHeight" -> {
                    val p = fa.parentNode.orElse(null)
                    if (!(p is AssignExpr && p.target === fa) &&
                        isProjectEntityReceiver(cu, fa.scope, fa, sdkContext, projectEntityFqns, projectFieldTypeFqns)
                    ) {
                        fa.replace(StaticJavaParser.parseExpression("${fa.scope}.getEyeHeight()"))
                        changed = true
                    }
                }
                fa.nameAsString in glStateFactorTypes && fa.scope.toString() == "GlStateManager" -> {
                    fa.setScope(StaticJavaParser.parseExpression("com.mojang.blaze3d.platform.GlStateManager"))
                    changed = true
                }
            }
        }
        for (t in cu.findAll(ClassOrInterfaceType::class.java).toList()) {
            if (t.nameAsString in glStateFactorTypes && t.scope.map { it.toString() == "GlStateManager" }.orElse(false)) {
                t.setScope(StaticJavaParser.parseClassOrInterfaceType("com.mojang.blaze3d.platform.GlStateManager"))
                changed = true
            }
        }

        cu.imports.removeIf { imp ->
            imp.nameAsString == "net.minecraft.client.renderer.OpenGlHelper" ||
                (imp.nameAsString == "net.minecraft.world.WorldType" && cu.types.none { "WorldType" in it.toString() })
        }
        return changed
    }

    private fun unwrapChainedMotionAssign(assign: AssignExpr, scope: Expression?, outerPrefix: String = "this."): Triple<String, String, String>? {
        val axes = mutableMapOf<String, Expression>()
        var cur: Expression = assign
        while (cur is AssignExpr && cur.operator == AssignExpr.Operator.ASSIGN) {
            val (s, f) = extractReceiverAndField(cur.target) ?: break
            if (f !in setOf("motionX", "motionY", "motionZ") || s?.toString() != scope?.toString()) break
            axes[f] = cur.value
            cur = cur.value
        }
        if (axes.size <= 1) return null
        val rhs = cur.toString()
        val prefix = if (scope != null) "${scope}." else outerPrefix
        val mx = if ("motionX" in axes) rhs else "${prefix}getMotion().x"
        val my = if ("motionY" in axes) rhs else "${prefix}getMotion().y"
        val mz = if ("motionZ" in axes) rhs else "${prefix}getMotion().z"
        return Triple(mx, my, mz)
    }

    private fun isShadowedByLocalOrParam(contextNode: Node, ident: String): Boolean {
        var cur: Node? = contextNode.parentNode.orElse(null)
        val useLine = contextNode.begin.map { it.line }.orElse(Int.MAX_VALUE)
        while (cur != null && cur !is ClassOrInterfaceDeclaration) {
            when (cur) {
                is com.github.javaparser.ast.body.CallableDeclaration<*> -> {
                    if (cur.parameters.any { it.nameAsString == ident }) return true
                }
                is com.github.javaparser.ast.expr.LambdaExpr -> {
                    if (cur.parameters.any { it.nameAsString == ident }) return true
                }
                is com.github.javaparser.ast.stmt.CatchClause -> {
                    if (cur.parameter.nameAsString == ident) return true
                }
                is BlockStmt -> {
                    for (s in cur.statements) {
                        val sLine = s.begin.map { it.line }.orElse(Int.MAX_VALUE)
                        if (sLine > useLine) break
                        if (s is ExpressionStmt && s.expression is com.github.javaparser.ast.expr.VariableDeclarationExpr) {
                            val vde = s.expression as com.github.javaparser.ast.expr.VariableDeclarationExpr
                            if (vde.variables.any { it.nameAsString == ident }) return true
                        }
                    }
                }
                is com.github.javaparser.ast.stmt.ForEachStmt -> {
                    if (cur.variable.variables.any { it.nameAsString == ident }) return true
                }
                is com.github.javaparser.ast.stmt.ForStmt -> {
                    if (cur.initialization.filterIsInstance<com.github.javaparser.ast.expr.VariableDeclarationExpr>().any { v -> v.variables.any { it.nameAsString == ident } }) {
                        return true
                    }
                }
            }
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun resolveUnscopedEntityPrefix(
        cu: CompilationUnit,
        scope: Expression?,
        contextNode: Node,
        sdkContext: Forge1122SdkContext?,
        projectEntityFqns: Set<String>,
        projectFieldTypeFqns: Map<String, String> = emptyMap(),
        fieldName: String? = null,
    ): String? {
        if (scope != null && scope !is ThisExpr) {
            return if (isProjectEntityReceiver(cu, scope, contextNode, sdkContext, projectEntityFqns, projectFieldTypeFqns, fieldName)) "${scope}." else null
        }
        if (scope == null && contextNode is NameExpr && isShadowedByLocalOrParam(contextNode, contextNode.nameAsString)) {
            return null
        }
        val pkg = cu.packageDeclaration.map { it.nameAsString }.orElse("")
        val immediate = contextNode.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        var cur: ClassOrInterfaceDeclaration? = immediate
        var inAnon = false
        var scanNode: Node? = contextNode
        while (scanNode != null && scanNode !== immediate) {
            if (scanNode is ObjectCreationExpr && scanNode.anonymousClassBody.isPresent) {
                inAnon = true
                break
            }
            scanNode = scanNode.parentNode.orElse(null)
        }
        if (scope is ThisExpr && scope.typeName.isPresent) {
            val targetName = scope.typeName.get().asString()
            while (cur != null) {
                if (cur.nameAsString == targetName) {
                    if (fieldName != null && cur.fields.any { f -> f.variables.any { it.nameAsString == fieldName } }) return null
                    val fqn = if (pkg.isEmpty()) cur.nameAsString else "$pkg.${cur.nameAsString}"
                    val sup = cur.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
                    return if (fqn in projectEntityFqns || isEntitySubclass(sup, sdkContext)) "${scope}." else null
                }
                cur = cur.parentNode.orElse(null)?.let { it as? ClassOrInterfaceDeclaration ?: it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) }
            }
            return null
        }
        if (scope is ThisExpr && !scope.typeName.isPresent) {
            if (inAnon || immediate == null) return null
            if (fieldName != null && immediate.fields.any { f -> f.variables.any { it.nameAsString == fieldName } }) return null
            val fqn = if (pkg.isEmpty()) immediate.nameAsString else "$pkg.${immediate.nameAsString}"
            val sup = immediate.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
            return if (fqn in projectEntityFqns || isEntitySubclass(sup, sdkContext)) "this." else null
        }
        var crossedStaticBoundary = false
        while (cur != null) {
            if (cur !== immediate && crossedStaticBoundary) return null
            if (fieldName != null && cur.fields.any { f -> f.variables.any { it.nameAsString == fieldName } }) return null
            val fqn = if (pkg.isEmpty()) cur.nameAsString else "$pkg.${cur.nameAsString}"
            val sup = cur.extendedTypes.map { Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, it) }
            if (fqn in projectEntityFqns || isEntitySubclass(sup, sdkContext)) {
                return if (cur === immediate && !inAnon) "this." else "${cur.nameAsString}.this."
            }
            if (cur.isStatic) crossedStaticBoundary = true
            cur = cur.parentNode.orElse(null)?.let { it as? ClassOrInterfaceDeclaration ?: it.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) }
        }
        return null
    }

    private fun isProjectEntityReceiver(
        cu: CompilationUnit,
        scope: Expression?,
        contextNode: Node,
        sdkContext: Forge1122SdkContext?,
        projectEntityFqns: Set<String>,
        projectFieldTypeFqns: Map<String, String> = emptyMap(),
        fieldName: String? = null,
    ): Boolean {
        val enclosing = contextNode.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        if (scope == null || scope is ThisExpr) {
            return resolveUnscopedEntityPrefix(cu, scope, contextNode, sdkContext, projectEntityFqns, projectFieldTypeFqns, fieldName) != null
        }
        when (scope) {
            is com.github.javaparser.ast.expr.EnclosedExpr -> return isProjectEntityReceiver(cu, scope.inner, contextNode, sdkContext, projectEntityFqns, projectFieldTypeFqns, fieldName)
            is com.github.javaparser.ast.expr.CastExpr -> {
                val cFqn = if (scope.type is ClassOrInterfaceType) Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, scope.type as ClassOrInterfaceType) else scope.typeAsString
                if (isEntityFqn(cFqn, sdkContext, projectEntityFqns) || projectEntityFqns.any { it.substringAfterLast('.') == cFqn.substringAfterLast('.') }) {
                    return true
                }
            }
            is com.github.javaparser.ast.expr.ConditionalExpr -> {
                if (isProjectEntityReceiver(cu, scope.thenExpr, contextNode, sdkContext, projectEntityFqns, projectFieldTypeFqns, fieldName)) {
                    return true
                }
            }
            is com.github.javaparser.ast.expr.ArrayAccessExpr -> {
                val arrType = runCatching { scope.name.calculateResolvedType() }.getOrNull()
                if (arrType != null && arrType.isArray && isEntityFqn(arrType.asArrayType().componentType.describe(), sdkContext, projectEntityFqns)) {
                    return true
                }
                val declArrType = findDeclaredVarType(contextNode, enclosing, scope.name)
                if (declArrType is com.github.javaparser.ast.type.ArrayType) {
                    val et = declArrType.elementType
                    val etFqn = if (et is ClassOrInterfaceType) Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, et) else et.asString()
                    if (isEntityFqn(etFqn, sdkContext, projectEntityFqns) || projectEntityFqns.any { it.substringAfterLast('.') == etFqn.substringAfterLast('.') }) {
                        return true
                    }
                }
            }
        }
        val resolvedType = runCatching { scope.calculateResolvedType() }.getOrNull()
        val resolved = resolvedType?.describe()
        if (resolved != null && isEntityFqn(resolved, sdkContext, projectEntityFqns)) return true
        if (resolvedType != null && resolvedType.isTypeVariable) {
            if (runCatching { resolvedType.asTypeVariable().asTypeParameter().bounds.any { b -> isEntityFqn(b.type.describe(), sdkContext, projectEntityFqns) } }.getOrDefault(false)) {
                return true
            }
        }
        val enclosingAnonOce = contextNode.findAncestor(ObjectCreationExpr::class.java).orElse(null)
            ?.takeIf { it.anonymousClassBody.isPresent }
        if (projectFieldTypeFqns.isNotEmpty() && scope is FieldAccessExpr) {
            val fieldName = scope.nameAsString
            val ownerTypeName = runCatching { scope.scope.calculateResolvedType().describe() }.getOrNull()
                ?.substringAfterLast('.')
                ?: findDeclaredVarType(contextNode, enclosing, scope.scope)?.asString()?.substringBefore('<')?.substringAfterLast('.')
            val ownerBounds = if (ownerTypeName != null) {
                buildList {
                    contextNode.findAncestor(MethodDeclaration::class.java).orElse(null)
                        ?.typeParameters?.firstOrNull { it.nameAsString == ownerTypeName }?.typeBound?.forEach { add(it.nameAsString) }
                    var clsCur = enclosing
                    while (clsCur != null) {
                        clsCur.typeParameters.firstOrNull { it.nameAsString == ownerTypeName }?.typeBound?.forEach { add(it.nameAsString) }
                        clsCur = clsCur.parentNode.orElse(null)?.findAncestor(ClassOrInterfaceDeclaration::class.java)?.orElse(null)
                    }
                }
            } else emptyList()
            val superOwners = (enclosing?.extendedTypes?.mapNotNull { it.nameAsString.takeIf { n -> n.isNotEmpty() } } ?: emptyList()) +
                listOfNotNull(enclosingAnonOce?.type?.nameAsString?.takeIf { it.isNotEmpty() })
            val candidates = (listOfNotNull(ownerTypeName, enclosing?.nameAsString) + superOwners + ownerBounds)
                .mapNotNull { projectFieldTypeFqns["$it.$fieldName"] } + listOfNotNull(projectFieldTypeFqns[fieldName])
            if (candidates.any { isEntityFqn(it, sdkContext, projectEntityFqns) || projectEntityFqns.any { e -> e.substringAfterLast('.') == it.substringAfterLast('.') } }) {
                return true
            }
        }
        val lambdaExpr = (scope as? NameExpr)?.let { ne ->
            contextNode.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null)
                ?.takeIf { l -> l.parameters.any { it.nameAsString == ne.nameAsString } }
        }
        val typeRef = findDeclaredVarType(contextNode, enclosing, scope)
            ?: lambdaExpr?.parameters?.firstOrNull { it.nameAsString == (scope as NameExpr).nameAsString }?.type
        if (lambdaExpr != null && (typeRef == null || typeRef is com.github.javaparser.ast.type.UnknownType)) {
            val encCall = lambdaExpr.findAncestor(MethodCallExpr::class.java).orElse(null)
            if (encCall != null && encCall.nameAsString in setOf("getEntitiesWithinAABB", "getEntitiesInAABBexcluding", "getLoadedEntitiesWithinAABB")) {
                val clsArg = encCall.arguments.firstOrNull { it is com.github.javaparser.ast.expr.ClassExpr } as? com.github.javaparser.ast.expr.ClassExpr
                if (clsArg != null) {
                    val cType = clsArg.type
                    val cFqn = if (cType is ClassOrInterfaceType) Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, cType) else cType.asString()
                    if (isEntityFqn(cFqn, sdkContext, projectEntityFqns) || projectEntityFqns.any { it.substringAfterLast('.') == cFqn.substringAfterLast('.') }) {
                        return true
                    }
                }
            }
        }
        if (typeRef != null) {
            val fqn = if (typeRef is ClassOrInterfaceType) Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, typeRef) else typeRef.asString()
            if (isEntityFqn(fqn, sdkContext, projectEntityFqns)) return true
            val simple = fqn.substringAfterLast('.')
            if (projectEntityFqns.any { it.substringAfterLast('.') == simple }) return true
            val tpBounds = buildList {
                contextNode.findAncestor(MethodDeclaration::class.java).orElse(null)
                    ?.typeParameters?.firstOrNull { it.nameAsString == simple }?.let { addAll(it.typeBound) }
                var clsCur = enclosing
                while (clsCur != null) {
                    clsCur.typeParameters.firstOrNull { it.nameAsString == simple }?.let { addAll(it.typeBound) }
                    clsCur = clsCur.parentNode.orElse(null)?.findAncestor(ClassOrInterfaceDeclaration::class.java)?.orElse(null)
                }
            }
            if (tpBounds.any { b ->
                    val bFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, b)
                    isEntityFqn(bFqn, sdkContext, projectEntityFqns) ||
                        projectEntityFqns.any { it.substringAfterLast('.') == bFqn.substringAfterLast('.') }
                }
            ) return true
        }
        if (scope is MethodCallExpr && scope.arguments.isEmpty() && scope.nameAsString in setOf(
                "getControllingPassenger",
                "getRidingEntity",
                "getLowestRidingEntity",
                "getTrueSource",
                "getImmediateSource",
                "getAttackTarget",
                "getRevengeTarget",
                "getRenderViewEntity",
            )
        ) {
            return true
        }
        if (scope is MethodCallExpr && (!scope.scope.isPresent || scope.scope.get() is ThisExpr) && enclosing != null) {
            val declMethod = enclosing.methods.firstOrNull { it.nameAsString == scope.nameAsString && it.parameters.size == scope.arguments.size }
            val retType = declMethod?.type
            if (retType is ClassOrInterfaceType) {
                val rFqn = Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, retType)
                if (isEntityFqn(rFqn, sdkContext, projectEntityFqns) ||
                    projectEntityFqns.any { it.substringAfterLast('.') == rFqn.substringAfterLast('.') }
                ) {
                    return true
                }
            }
        }
        if (scope is MethodCallExpr && !scope.scope.isPresent && scope.nameAsString in setOf("getOwner", "getEntity", "getTarget") &&
            enclosing != null && enclosing.extendedTypes.any { ext ->
                ext.typeArguments.map { ta ->
                    ta.any { tArg ->
                        val tf = if (tArg is ClassOrInterfaceType) Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, tArg) else tArg.asString()
                        isEntityFqn(tf, sdkContext, projectEntityFqns) || projectEntityFqns.any { it.substringAfterLast('.') == tf.substringAfterLast('.') }
                    }
                }.orElse(false)
            }
        ) {
            return true
        }
        if (enclosing != null || enclosingAnonOce != null) {
            val isThisField = scope is FieldAccessExpr && scope.scope is ThisExpr
            val fName = when {
                isThisField -> (scope as FieldAccessExpr).nameAsString
                scope is NameExpr && !isShadowedByLocalOrParam(scope, scope.nameAsString) -> scope.nameAsString
                else -> null
            }
            val anonTypeArgs = enclosingAnonOce?.type?.typeArguments?.orElse(null)
            if (fName in setOf("entity", "owner", "target", "mob", "creature", "goalOwner", "nearestTarget") &&
                anonTypeArgs?.any { tArg ->
                    val tf = if (tArg is ClassOrInterfaceType) Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, tArg) else tArg.asString()
                    isEntityFqn(tf, sdkContext, projectEntityFqns) || projectEntityFqns.any { it.substringAfterLast('.') == tf.substringAfterLast('.') }
                } == true
            ) {
                return true
            }
            val supersText = ((enclosing?.extendedTypes?.map { it.nameWithScope } ?: emptyList()) +
                listOfNotNull(enclosingAnonOce?.type?.nameWithScope)).joinToString(" ")
            val declFieldType = if (fName != null) findDeclaredVarType(contextNode, enclosing, if (isThisField) scope else NameExpr(fName)) else null
            val declFieldEntityOk = declFieldType == null || run {
                val tf = if (declFieldType is ClassOrInterfaceType) Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, declFieldType) else declFieldType.asString()
                isEntityFqn(tf, sdkContext, projectEntityFqns) || projectEntityFqns.any { it.substringAfterLast('.') == tf.substringAfterLast('.') }
            }
            if ((fName == "mob" && ("EntityMoveHelper" in supersText || "MovementController" in supersText || "MoveHelper" in supersText)) ||
                (fName == "goalOwner" && ("EntityAITarget" in supersText || "TargetGoal" in supersText || "AITarget" in supersText)) ||
                (fName == "creature" && ("EntityAIWander" in supersText || "RandomWalkingGoal" in supersText || "RandomSwimmingGoal" in supersText)) ||
                (fName == "nearestTarget" && ("EntityAINearestAttackableTarget" in supersText || "NearestAttackableTargetGoal" in supersText)) ||
                (fName == "entity" && ("PathNavigat" in supersText || "NodeProcessor" in supersText)) ||
                (fName in setOf("entity", "owner", "target", "mob", "creature", "goalOwner", "nearestTarget") &&
                    ("EntityAI" in supersText || "Goal" in supersText) && declFieldEntityOk)
            ) {
                return true
            }
        }
        if (scope is FieldAccessExpr && scope.nameAsString in setOf("player", "thePlayer") && "Minecraft" in scope.scope.toString()) {
            return true
        }
        return false
    }

    private fun isEntityFqn(
        fqn: String,
        sdkContext: Forge1122SdkContext?,
        projectEntityFqns: Set<String>,
    ): Boolean {
        if (fqn in knownEntityBaseClasses || fqn in projectEntityFqns) return true
        if (sdkContext?.sourceIndex?.isSubtype(fqn, "net.minecraft.entity.Entity") == true) return true
        if (sdkContext?.targetIndex?.isSubtype(fqn, "net.minecraft.entity.Entity") == true) return true
        if (fqn.endsWith("MultiPartEntityPart") || fqn == "net.minecraftforge.entity.PartEntity" || fqn.endsWith(".PartEntity")) return true
        if ((fqn.startsWith("net.minecraft.entity.") || fqn.startsWith("net.minecraft.client.entity.")) && !fqn.startsWith("net.minecraft.entity.ai.")) {
            val simple = fqn.substringAfterLast('.')
            if (simple.startsWith("Entity") || simple.endsWith("Entity") || simple == "EntityPlayer" || simple == "PlayerEntity") {
                return simple !in setOf("EntityType", "EntityClassification", "EntitySize", "EntitySpawnPlacementRegistry")
            }
        }
        return false
    }

    private fun isTesrDispatcherReceiver(cu: CompilationUnit, scope: Expression?, contextNode: Node): Boolean {
        if (scope == null) return false
        val sStr = scope.toString()
        if ("TileEntityRendererDispatcher" in sStr) return true
        val resolved = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
        if (resolved?.endsWith("TileEntityRendererDispatcher") == true) return true
        val enclosing = contextNode.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        val declType = findDeclaredVarType(contextNode, enclosing, scope)?.asString()?.substringAfterLast('.')
        if (declType == "TileEntityRendererDispatcher") return true
        return sStr.substringAfterLast('.') in setOf("dispatcher", "tileEntityRendererDispatcher")
    }

    private fun isRayTraceResultReceiver(
        cu: CompilationUnit,
        scope: Expression,
        contextNode: Node,
        sdkContext: Forge1122SdkContext?,
    ): Boolean {
        val resolved = runCatching { scope.calculateResolvedType().describe() }.getOrNull()
        if (resolved != null) {
            return resolved == "net.minecraft.util.math.RayTraceResult" ||
                resolved == "net.minecraft.util.math.EntityRayTraceResult" ||
                sdkContext?.sourceIndex?.isSubtype(resolved, "net.minecraft.util.math.RayTraceResult") == true ||
                sdkContext?.targetIndex?.isSubtype(resolved, "net.minecraft.util.math.RayTraceResult") == true
        }
        val enclosing = contextNode.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
        val typeRef = findDeclaredVarType(contextNode, enclosing, scope) ?: return false
        val fqn = if (typeRef is ClassOrInterfaceType) Forge1122BlockAndItemRewriter.resolveTypeFqn(cu, typeRef) else typeRef.asString()
        return fqn == "net.minecraft.util.math.RayTraceResult" || fqn.endsWith("RayTraceResult")
    }

    private fun findDeclaredVarType(
        contextNode: Node,
        enclosing: ClassOrInterfaceDeclaration?,
        scope: Expression,
    ): com.github.javaparser.ast.type.Type? {
        val simpleVar = scope.toString().substringAfterLast('.')
        val method = contextNode.findAncestor(MethodDeclaration::class.java).orElse(null)
        method?.parameters?.firstOrNull { it.nameAsString == simpleVar }?.let { return it.type }
        method?.body?.orElse(null)?.findAll(VariableDeclarator::class.java)
            ?.firstOrNull { it.nameAsString == simpleVar }?.let { return it.type }
        var lam = contextNode.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null)
        while (lam != null) {
            lam.parameters.firstOrNull { it.nameAsString == simpleVar && it.type !is com.github.javaparser.ast.type.UnknownType }?.let { return it.type }
            lam = lam.parentNode.orElse(null)?.let { it as? com.github.javaparser.ast.expr.LambdaExpr ?: it.findAncestor(com.github.javaparser.ast.expr.LambdaExpr::class.java).orElse(null) }
        }
        return enclosing?.fields?.flatMap { it.variables }
            ?.firstOrNull { it.nameAsString == simpleVar }?.type
    }

    private fun guardOffThreadGlResourceMethods(
        cu: CompilationUnit,
        cls: ClassOrInterfaceDeclaration,
        projectGlResourceClasses: Set<String>,
    ): Boolean {
        if (cls.isInterface) return false
        if (cls.findAncestor(com.github.javaparser.ast.body.CallableDeclaration::class.java).isPresent) return false
        val clientPkgSegments = setOf(
            "client", "render", "renderer", "renderers", "gui",
            "shader", "shaders", "model", "models", "particle", "particles",
        )
        val clientSuperNames = setOf(
            "Screen", "GuiScreen", "ContainerScreen", "GuiContainer", "AbstractGui", "Gui",
            "EntityRenderer", "Render", "TileEntityRenderer", "TileEntitySpecialRenderer",
            "LayerRenderer", "EntityModel", "ModelBase", "Particle",
            "TextureAtlasSprite", "SimpleTexture", "DynamicTexture", "Framebuffer", "ShaderGroup",
        )
        val pkgIsClient = cu.packageDeclaration.map { pd ->
            pd.nameAsString.split('.').any { seg -> seg.lowercase() in clientPkgSegments }
        }.orElse(false)
        val hasGlImport = cu.imports.any { imp ->
            val n = imp.nameAsString
            n.startsWith("org.lwjgl.opengl.") || n.startsWith("com.mojang.blaze3d.")
        }
        fun hasClientDistAnnotation(c: ClassOrInterfaceDeclaration): Boolean = c.annotations.any { ann ->
            (ann.nameAsString in setOf("OnlyIn", "SideOnly") && "SERVER" !in ann.toString()) ||
                (ann.nameAsString.endsWith("EventBusSubscriber") && "CLIENT" in ann.toString())
        }
        val classIsClientOnly = pkgIsClient ||
            hasClientDistAnnotation(cls) ||
            generateSequence(cls.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)) { anc ->
                anc.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
            }.any { hasClientDistAnnotation(it) } ||
            cls.extendedTypes.any { it.nameAsString.substringAfterLast('.') in clientSuperNames }
        var changed = false
        for (method in cls.methods) {
            if (!method.type.isVoidType || method.isAbstract || method.isNative || method.isSynchronized) continue
            if (method.thrownExceptions.isNotEmpty()) continue
            if (method.annotations.any { it.nameAsString == "SubscribeEvent" }) continue
            val body = method.body.orElse(null) ?: continue
            if (body.statements.isEmpty()) continue
            if ("RenderSystem.isOnRenderThread()" in body.statements.first().toString()) continue
            val paramNames = method.parameters.mapTo(HashSet()) { it.nameAsString }
            val mutatesParam = paramNames.isNotEmpty() && (
                body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString in paramNames } ||
                    body.findAll(com.github.javaparser.ast.expr.UnaryExpr::class.java).any {
                        it.operator in setOf(
                            com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_INCREMENT,
                            com.github.javaparser.ast.expr.UnaryExpr.Operator.PREFIX_DECREMENT,
                            com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_INCREMENT,
                            com.github.javaparser.ast.expr.UnaryExpr.Operator.POSTFIX_DECREMENT,
                        ) && (it.expression as? NameExpr)?.nameAsString in paramNames
                    }
                )
            if (mutatesParam) continue
            val methodIsClientOnly = method.annotations.any {
                it.nameAsString in setOf("OnlyIn", "SideOnly") && "SERVER" !in it.toString()
            }
            val directGlCall = (classIsClientOnly || methodIsClientOnly || hasGlImport) &&
                body.findAll(MethodCallExpr::class.java).any { it.nameAsString in glResourceMethodNames }
            val allocatesGlResource = body.findAll(ObjectCreationExpr::class.java).any { oce ->
                oce.type.nameAsString in projectGlResourceClasses ||
                    oce.type.scope.map { it.nameAsString in projectGlResourceClasses }.orElse(false)
            }
            if (!directGlCall && !(allocatesGlResource && (classIsClientOnly || methodIsClientOnly))) continue
            val argsStr = method.parameters.joinToString(", ") { it.nameAsString }
            val callExpr = if (method.isStatic) "${method.nameAsString}($argsStr)" else "this.${method.nameAsString}($argsStr)"
            val guardStmt = StaticJavaParser.parseStatement(
                "if (!com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) { com.mojang.blaze3d.systems.RenderSystem.recordRenderCall(() -> $callExpr); return; }",
            )
            body.statements.add(0, guardStmt)
            changed = true
        }
        return changed
    }
}
