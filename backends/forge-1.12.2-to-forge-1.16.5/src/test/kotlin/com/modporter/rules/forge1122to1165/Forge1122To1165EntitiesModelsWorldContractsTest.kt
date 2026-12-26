package com.modporter.rules.forge1122to1165

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Synthetic-SDK positive and negative contract suite covering all 194 Wave 14 declarative
 * rule contracts (64 entity, 41 AI/attribute/controller/pathfinding, 17 renderer/layer,
 * 28 model/block-model, 10 particle, 11 loot, 15 world/merchant/storage, and 8 inventory
 * classes) on `forge-1.12.2-to-forge-1.16.5`.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles never interfere with Windows cleanup.
 */
class Forge1122To1165EntitiesModelsWorldContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `class-renames table binds all 194 Wave 14 entity, AI, render, model, particle, loot, world, and inventory contracts as strictly 1-to-1 renames`() {
        val renames = Forge1122TypeAndMemberMap.fqnRenames
        val raw = requireNotNull(
            Forge1122TypeAndMemberMap::class.java.getResourceAsStream("/routes/forge1122to1165/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { line ->
                val cols = line.split('\t')
                cols[0] to cols[1]
            }
        val targets = rows.map { it.second }

        assertEquals(194, ALL_WAVE14_PAIRS.size)
        for ((from, to) in ALL_WAVE14_PAIRS) {
            assertEquals(to, renames[from], "Expected exact 1.12.2 -> 1.16.5 rename for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 194 Wave 14 entity, AI, renderer, model, particle, loot, world, and inventory contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave14-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/w14").createDirectories()

        val groups = listOf(
            "EntitySubsystemContracts" to ENTITY_PAIRS,
            "AiAndPathfindingContracts" to AI_AND_PATHFINDING_PAIRS,
            "RenderAndLayerContracts" to RENDER_AND_LAYER_MAIN_PAIRS,
            "EntityItemRendererContract" to ENTITY_ITEM_RENDERER_PAIR,
            "ModelAndBlockModelContracts" to MODEL_AND_BLOCK_MODEL_PAIRS,
            "ParticleLootWorldInventoryContracts" to (PARTICLE_PAIRS + LOOT_PAIRS + WORLD_MERCHANT_PAIRS + INVENTORY_PAIRS),
        )

        val generated = groups.map { (className, pairs) ->
            val file = pkg.resolve("$className.java")
            file.writeText(
                buildString {
                    appendLine("package com.example.w14;")
                    appendLine()
                    for ((from, _) in pairs) {
                        appendLine("import $from;")
                    }
                    appendLine()
                    appendLine("public class $className {")
                    pairs.forEachIndexed { idx, (from, _) ->
                        val simple = from.substringAfterLast('.')
                        appendLine("    public $simple ref$idx;")
                    }
                    appendLine("}")
                },
            )
            file to pairs
        }

        val pass = Forge1122To1165TypedApiPass(Forge1122SdkContext(syntheticSdkPair))
        val result = pass.apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))
        assertTrue(result.changes.isNotEmpty(), "Expected typed API rewrites for Wave 14 1.12.2 contracts")
        assertTrue(result.changes.all { it.ruleId in pass.registeredRuleIds }, result.changes.map { it.ruleId }.toString())

        for ((file, pairs) in generated) {
            val out = file.readText()
            pairs.forEachIndexed { idx, (from, to) ->
                assertTrue("import $to;" in out, "Missing rewritten import $to in ${file.fileName}")
                assertFalse("import $from;" in out, "Stale import remained $from in ${file.fileName}")
                val targetSimple = to.substringAfterLast('.')
                assertTrue(
                    "public $targetSimple ref$idx;" in out || "public $to ref$idx;" in out,
                    "Expected rewritten field type $targetSimple (or $to) for ref$idx in ${file.fileName}",
                )
            }
        }
    }

    @Test
    fun `leaves unrelated custom classes sharing Wave 14 1_12_2 simple names untouched`() {
        val modDir = temp.resolve("wave14-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "EntityZombie",
            "EntityCreeper",
            "EntityDragon",
            "EntityAIMoveToBlock",
            "EntityAIAttackMelee",
            "PathNavigateGround",
            "RenderLiving",
            "ModelBiped",
            "ModelZombie",
            "ParticleFlame",
            "LootTableManager",
            "MerchantRecipe",
            "ContainerWorkbench",
            "SlotFurnaceOutput",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomWave14Symbols.java")
        val beforeUnrelated = buildString {
            appendLine("package com.example.use;")
            appendLine()
            for (name in customNames) {
                appendLine("import com.example.custom.$name;")
            }
            appendLine()
            appendLine("public class CustomWave14Symbols {")
            customNames.forEachIndexed { idx, name ->
                appendLine("    public $name local$idx;")
            }
            appendLine("}")
        }
        unrelatedFile.writeText(beforeUnrelated)

        val pass = Forge1122To1165TypedApiPass(Forge1122SdkContext(syntheticSdkPair))
        val result = pass.apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val out = unrelatedFile.readText()
        assertEquals(beforeUnrelated, out, "Unrelated custom classes must remain unchanged")
        assertFalse("net.minecraft." in out, out)
    }

    companion object {
        private val ENTITY_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.entity.item.EntityArmorStand" to "net.minecraft.entity.item.ArmorStandEntity",
            "net.minecraft.entity.passive.EntityTameable" to "net.minecraft.entity.passive.TameableEntity",
            "net.minecraft.entity.EntityAgeable" to "net.minecraft.entity.AgeableEntity",
            "net.minecraft.entity.EntityFlying" to "net.minecraft.entity.FlyingEntity",
            "net.minecraft.entity.passive.EntityWaterMob" to "net.minecraft.entity.passive.WaterMobEntity",
            "net.minecraft.entity.passive.EntityAmbientCreature" to "net.minecraft.entity.passive.AmbientEntity",
            "net.minecraft.entity.passive.EntityChicken" to "net.minecraft.entity.passive.ChickenEntity",
            "net.minecraft.entity.passive.EntityCow" to "net.minecraft.entity.passive.CowEntity",
            "net.minecraft.entity.passive.EntityPig" to "net.minecraft.entity.passive.PigEntity",
            "net.minecraft.entity.passive.EntitySheep" to "net.minecraft.entity.passive.SheepEntity",
            "net.minecraft.entity.passive.EntityWolf" to "net.minecraft.entity.passive.WolfEntity",
            "net.minecraft.entity.passive.EntityOcelot" to "net.minecraft.entity.passive.CatEntity",
            "net.minecraft.entity.passive.EntityRabbit" to "net.minecraft.entity.passive.RabbitEntity",
            "net.minecraft.entity.passive.EntityBat" to "net.minecraft.entity.passive.BatEntity",
            "net.minecraft.entity.passive.EntitySquid" to "net.minecraft.entity.passive.SquidEntity",
            "net.minecraft.entity.passive.EntityZombieHorse" to "net.minecraft.entity.passive.horse.ZombieHorseEntity",
            "net.minecraft.entity.passive.EntitySkeletonHorse" to "net.minecraft.entity.passive.horse.SkeletonHorseEntity",
            "net.minecraft.entity.passive.EntityVillager" to "net.minecraft.entity.merchant.villager.VillagerEntity",
            "net.minecraft.entity.monster.EntityZombie" to "net.minecraft.entity.monster.ZombieEntity",
            "net.minecraft.entity.monster.EntitySkeleton" to "net.minecraft.entity.monster.SkeletonEntity",
            "net.minecraft.entity.monster.EntityCreeper" to "net.minecraft.entity.monster.CreeperEntity",
            "net.minecraft.entity.monster.EntitySpider" to "net.minecraft.entity.monster.SpiderEntity",
            "net.minecraft.entity.monster.EntityEnderman" to "net.minecraft.entity.monster.EndermanEntity",
            "net.minecraft.entity.monster.EntitySlime" to "net.minecraft.entity.monster.SlimeEntity",
            "net.minecraft.entity.monster.EntityShulker" to "net.minecraft.entity.monster.ShulkerEntity",
            "net.minecraft.entity.monster.EntityZombieVillager" to "net.minecraft.entity.monster.ZombieVillagerEntity",
            "net.minecraft.entity.monster.EntityWitch" to "net.minecraft.entity.monster.WitchEntity",
            "net.minecraft.entity.monster.EntityIronGolem" to "net.minecraft.entity.passive.IronGolemEntity",
            "net.minecraft.entity.boss.EntityDragon" to "net.minecraft.entity.boss.dragon.EnderDragonEntity",
            "net.minecraft.entity.boss.EntityWither" to "net.minecraft.entity.boss.WitherEntity",
            "net.minecraft.entity.projectile.EntityWitherSkull" to "net.minecraft.entity.projectile.WitherSkullEntity",
            "net.minecraft.entity.item.EntityFallingBlock" to "net.minecraft.entity.item.FallingBlockEntity",
            "net.minecraft.entity.item.EntityMinecartChest" to "net.minecraft.entity.item.minecart.ChestMinecartEntity",
            "net.minecraft.entity.item.EntityMinecartHopper" to "net.minecraft.entity.item.minecart.HopperMinecartEntity",
            "net.minecraft.entity.monster.EntityCaveSpider" to "net.minecraft.entity.monster.CaveSpiderEntity",
            "net.minecraft.entity.monster.EntityPigZombie" to "net.minecraft.entity.monster.ZombifiedPiglinEntity",
            "net.minecraft.entity.IMerchant" to "net.minecraft.entity.merchant.IMerchant",
            "net.minecraft.entity.passive.EntityParrot" to "net.minecraft.entity.passive.ParrotEntity",
            "net.minecraft.client.entity.AbstractClientPlayer" to "net.minecraft.client.entity.player.AbstractClientPlayerEntity",
            "net.minecraft.client.entity.EntityOtherPlayerMP" to "net.minecraft.client.entity.player.RemoteClientPlayerEntity",
            "net.minecraft.entity.item.EntityEnderPearl" to "net.minecraft.entity.item.EnderPearlEntity",
            "net.minecraft.entity.effect.EntityLightningBolt" to "net.minecraft.entity.effect.LightningBoltEntity",
            "net.minecraft.entity.item.EntityXPOrb" to "net.minecraft.entity.item.ExperienceOrbEntity",
            "net.minecraft.entity.item.EntityBoat" to "net.minecraft.entity.item.BoatEntity",
            "net.minecraft.entity.item.EntityMinecart" to "net.minecraft.entity.item.minecart.AbstractMinecartEntity",
            "net.minecraft.entity.projectile.EntitySnowball" to "net.minecraft.entity.projectile.SnowballEntity",
            "net.minecraft.entity.projectile.EntityLlamaSpit" to "net.minecraft.entity.projectile.LlamaSpitEntity",
            "net.minecraft.entity.projectile.EntityTippedArrow" to "net.minecraft.entity.projectile.ArrowEntity",
            "net.minecraft.entity.projectile.EntitySpectralArrow" to "net.minecraft.entity.projectile.SpectralArrowEntity",
            "net.minecraft.entity.projectile.EntityEvokerFangs" to "net.minecraft.entity.projectile.EvokerFangsEntity",
            "net.minecraft.entity.projectile.EntityPotion" to "net.minecraft.entity.projectile.PotionEntity",
            "net.minecraft.entity.projectile.EntityLargeFireball" to "net.minecraft.entity.projectile.FireballEntity",
            "net.minecraft.entity.projectile.EntitySmallFireball" to "net.minecraft.entity.projectile.SmallFireballEntity",
            "net.minecraft.entity.projectile.EntityThrowable" to "net.minecraft.entity.projectile.ThrowableEntity",
            "net.minecraft.entity.projectile.EntityFireball" to "net.minecraft.entity.projectile.DamagingProjectileEntity",
            "net.minecraft.entity.item.EntityTNTPrimed" to "net.minecraft.entity.item.TNTEntity",
            "net.minecraft.entity.item.EntityItemFrame" to "net.minecraft.entity.item.ItemFrameEntity",
            "net.minecraft.entity.item.EntityPainting" to "net.minecraft.entity.item.PaintingEntity",
            "net.minecraft.entity.item.EntityFireworkRocket" to "net.minecraft.entity.projectile.FireworkRocketEntity",
            "net.minecraft.entity.EntityAreaEffectCloud" to "net.minecraft.entity.AreaEffectCloudEntity",
            "net.minecraft.entity.EntityHanging" to "net.minecraft.entity.item.HangingEntity",
            "net.minecraft.entity.monster.EntityGolem" to "net.minecraft.entity.passive.GolemEntity",
            "net.minecraft.entity.monster.EntityGhast" to "net.minecraft.entity.monster.GhastEntity",
            "net.minecraft.entity.projectile.EntityFishHook" to "net.minecraft.entity.projectile.FishingBobberEntity",
        )

        private val AI_AND_PATHFINDING_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.entity.SharedMonsterAttributes" to "net.minecraft.entity.ai.attributes.Attributes",
            "net.minecraft.entity.ai.attributes.IAttribute" to "net.minecraft.entity.ai.attributes.Attribute",
            "net.minecraft.entity.ai.attributes.IAttributeInstance" to "net.minecraft.entity.ai.attributes.ModifiableAttributeInstance",
            "net.minecraft.entity.ai.attributes.AttributeMap" to "net.minecraft.entity.ai.attributes.AttributeModifierManager",
            "net.minecraft.entity.ai.EntityMoveHelper" to "net.minecraft.entity.ai.controller.MovementController",
            "net.minecraft.entity.ai.EntityFlyHelper" to "net.minecraft.entity.ai.controller.FlyingMovementController",
            "net.minecraft.entity.ai.EntityLookHelper" to "net.minecraft.entity.ai.controller.LookController",
            "net.minecraft.entity.ai.EntityJumpHelper" to "net.minecraft.entity.ai.controller.JumpController",
            "net.minecraft.entity.ai.EntityAIAvoidEntity" to "net.minecraft.entity.ai.goal.AvoidEntityGoal",
            "net.minecraft.entity.ai.EntityAISwimming" to "net.minecraft.entity.ai.goal.SwimGoal",
            "net.minecraft.entity.ai.EntityAILeapAtTarget" to "net.minecraft.entity.ai.goal.LeapAtTargetGoal",
            "net.minecraft.entity.ai.EntityAIFollow" to "net.minecraft.entity.ai.goal.FollowMobGoal",
            "net.minecraft.entity.ai.EntityAISit" to "net.minecraft.entity.ai.goal.SitGoal",
            "net.minecraft.entity.ai.EntityAITarget" to "net.minecraft.entity.ai.goal.TargetGoal",
            "net.minecraft.entity.ai.EntityAIWander" to "net.minecraft.entity.ai.goal.RandomWalkingGoal",
            "net.minecraft.entity.ai.EntityAIWanderAvoidWater" to "net.minecraft.entity.ai.goal.WaterAvoidingRandomWalkingGoal",
            "net.minecraft.entity.ai.EntityAIWanderAvoidWaterFlying" to "net.minecraft.entity.ai.goal.WaterAvoidingRandomFlyingGoal",
            "net.minecraft.entity.ai.EntityAIWatchClosest" to "net.minecraft.entity.ai.goal.LookAtGoal",
            "net.minecraft.entity.ai.EntityAIBreakDoor" to "net.minecraft.entity.ai.goal.BreakDoorGoal",
            "net.minecraft.entity.ai.EntityAIOpenDoor" to "net.minecraft.entity.ai.goal.OpenDoorGoal",
            "net.minecraft.entity.ai.EntityAIMoveThroughVillage" to "net.minecraft.entity.ai.goal.MoveThroughVillageGoal",
            "net.minecraft.entity.ai.EntityAIMoveTowardsRestriction" to "net.minecraft.entity.ai.goal.MoveTowardsRestrictionGoal",
            "net.minecraft.entity.ai.EntityAIRestrictSun" to "net.minecraft.entity.ai.goal.RestrictSunGoal",
            "net.minecraft.entity.ai.EntityAILookIdle" to "net.minecraft.entity.ai.goal.LookRandomlyGoal",
            "net.minecraft.entity.ai.EntityAIPanic" to "net.minecraft.entity.ai.goal.PanicGoal",
            "net.minecraft.entity.ai.EntityAIMate" to "net.minecraft.entity.ai.goal.BreedGoal",
            "net.minecraft.entity.ai.EntityAITempt" to "net.minecraft.entity.ai.goal.TemptGoal",
            "net.minecraft.entity.ai.EntityAIFollowParent" to "net.minecraft.entity.ai.goal.FollowParentGoal",
            "net.minecraft.entity.ai.EntityAIAttackMelee" to "net.minecraft.entity.ai.goal.MeleeAttackGoal",
            "net.minecraft.entity.ai.EntityAIAttackRanged" to "net.minecraft.entity.ai.goal.RangedAttackGoal",
            "net.minecraft.entity.ai.EntityAIFleeSun" to "net.minecraft.entity.ai.goal.FleeSunGoal",
            "net.minecraft.entity.ai.EntityAIEatGrass" to "net.minecraft.entity.ai.goal.EatGrassGoal",
            "net.minecraft.entity.ai.EntityAINearestAttackableTarget" to "net.minecraft.entity.ai.goal.NearestAttackableTargetGoal",
            "net.minecraft.entity.ai.EntityAIHurtByTarget" to "net.minecraft.entity.ai.goal.HurtByTargetGoal",
            "net.minecraft.entity.ai.EntityAIMoveToBlock" to "net.minecraft.entity.ai.goal.MoveToBlockGoal",
            "net.minecraft.entity.ai.EntityAIOwnerHurtByTarget" to "net.minecraft.entity.ai.goal.OwnerHurtByTargetGoal",
            "net.minecraft.entity.ai.EntityAIOwnerHurtTarget" to "net.minecraft.entity.ai.goal.OwnerHurtTargetGoal",
            "net.minecraft.pathfinding.PathNavigateGround" to "net.minecraft.pathfinding.GroundPathNavigator",
            "net.minecraft.pathfinding.PathNavigateFlying" to "net.minecraft.pathfinding.FlyingPathNavigator",
            "net.minecraft.pathfinding.PathNavigateSwimmer" to "net.minecraft.pathfinding.SwimmerPathNavigator",
            "net.minecraft.pathfinding.PathNavigateClimber" to "net.minecraft.pathfinding.ClimberPathNavigator",
        )

        private val RENDER_AND_LAYER_MAIN_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.client.renderer.RenderItem" to "net.minecraft.client.renderer.ItemRenderer",
            "net.minecraft.client.renderer.entity.RenderLiving" to "net.minecraft.client.renderer.entity.MobRenderer",
            "net.minecraft.client.renderer.entity.RenderLivingBase" to "net.minecraft.client.renderer.entity.LivingRenderer",
            "net.minecraft.client.renderer.entity.RenderBiped" to "net.minecraft.client.renderer.entity.BipedRenderer",
            "net.minecraft.client.renderer.entity.RenderParrot" to "net.minecraft.client.renderer.entity.ParrotRenderer",
            "net.minecraft.client.renderer.entity.RenderSnowball" to "net.minecraft.client.renderer.entity.SpriteRenderer",
            "net.minecraft.client.renderer.entity.RenderPlayer" to "net.minecraft.client.renderer.entity.PlayerRenderer",
            "net.minecraft.client.renderer.entity.RenderManager" to "net.minecraft.client.renderer.entity.EntityRendererManager",
            "net.minecraft.client.renderer.entity.RenderArmorStand" to "net.minecraft.client.renderer.entity.ArmorStandRenderer",
            "net.minecraft.client.renderer.entity.RenderArrow" to "net.minecraft.client.renderer.entity.ArrowRenderer",
            "net.minecraft.client.renderer.entity.RenderXPOrb" to "net.minecraft.client.renderer.entity.ExperienceOrbRenderer",
            "net.minecraft.client.renderer.entity.RenderItemFrame" to "net.minecraft.client.renderer.entity.ItemFrameRenderer",
            "net.minecraft.client.renderer.tileentity.TileEntityItemStackRenderer" to "net.minecraft.client.renderer.tileentity.ItemStackTileEntityRenderer",
            "net.minecraft.client.renderer.entity.layers.LayerArrow" to "net.minecraft.client.renderer.entity.layers.ArrowLayer",
            "net.minecraft.client.renderer.entity.layers.LayerCustomHead" to "net.minecraft.client.renderer.entity.layers.HeadLayer",
            "net.minecraft.client.renderer.entity.layers.LayerElytra" to "net.minecraft.client.renderer.entity.layers.ElytraLayer",
        )

        private val ENTITY_ITEM_RENDERER_PAIR: List<Pair<String, String>> = listOf(
            "net.minecraft.client.renderer.entity.RenderEntityItem" to "net.minecraft.client.renderer.entity.ItemRenderer",
        )

        private val MODEL_AND_BLOCK_MODEL_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.client.model.ModelQuadruped" to "net.minecraft.client.renderer.entity.model.QuadrupedModel",
            "net.minecraft.client.model.ModelBiped" to "net.minecraft.client.renderer.entity.model.BipedModel",
            "net.minecraft.client.model.ModelPlayer" to "net.minecraft.client.renderer.entity.model.PlayerModel",
            "net.minecraft.client.model.ModelChicken" to "net.minecraft.client.renderer.entity.model.ChickenModel",
            "net.minecraft.client.model.ModelEnderman" to "net.minecraft.client.renderer.entity.model.EndermanModel",
            "net.minecraft.client.model.ModelParrot" to "net.minecraft.client.renderer.entity.model.ParrotModel",
            "net.minecraft.client.model.ModelEnderMite" to "net.minecraft.client.renderer.entity.model.EndermiteModel",
            "net.minecraft.client.model.ModelSilverfish" to "net.minecraft.client.renderer.entity.model.SilverfishModel",
            "net.minecraft.client.model.ModelBook" to "net.minecraft.client.renderer.entity.model.BookModel",
            "net.minecraft.client.model.ModelZombie" to "net.minecraft.client.renderer.entity.model.ZombieModel",
            "net.minecraft.client.model.ModelSpider" to "net.minecraft.client.renderer.entity.model.SpiderModel",
            "net.minecraft.client.model.ModelCow" to "net.minecraft.client.renderer.entity.model.CowModel",
            "net.minecraft.client.model.ModelPig" to "net.minecraft.client.renderer.entity.model.PigModel",
            "net.minecraft.client.model.ModelSquid" to "net.minecraft.client.renderer.entity.model.SquidModel",
            "net.minecraft.client.model.ModelSkeleton" to "net.minecraft.client.renderer.entity.model.SkeletonModel",
            "net.minecraft.client.model.ModelArmorStandArmor" to "net.minecraft.client.renderer.entity.model.ArmorStandArmorModel",
            "net.minecraft.client.model.ModelCreeper" to "net.minecraft.client.renderer.entity.model.CreeperModel",
            "net.minecraft.client.model.ModelZombieVillager" to "net.minecraft.client.renderer.entity.model.ZombieVillagerModel",
            "net.minecraft.client.model.ModelRenderer" to "net.minecraft.client.renderer.model.ModelRenderer",
            "net.minecraft.client.renderer.block.model.ModelManager" to "net.minecraft.client.renderer.model.ModelManager",
            "net.minecraft.client.renderer.block.model.ModelResourceLocation" to "net.minecraft.client.renderer.model.ModelResourceLocation",
            "net.minecraft.client.renderer.block.model.ModelBakery" to "net.minecraft.client.renderer.model.ModelBakery",
            "net.minecraft.client.renderer.block.model.IBakedModel" to "net.minecraft.client.renderer.model.IBakedModel",
            "net.minecraft.client.renderer.block.model.BakedQuad" to "net.minecraft.client.renderer.model.BakedQuad",
            "net.minecraft.client.renderer.block.model.ItemCameraTransforms" to "net.minecraft.client.renderer.model.ItemCameraTransforms",
            "net.minecraft.client.renderer.block.model.ItemOverrideList" to "net.minecraft.client.renderer.model.ItemOverrideList",
            "net.minecraft.client.renderer.block.model.ItemOverride" to "net.minecraft.client.renderer.model.ItemOverride",
            "net.minecraft.client.renderer.block.model.ModelRotation" to "net.minecraft.client.renderer.model.ModelRotation",
        )

        private val PARTICLE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.client.particle.ParticleFirework" to "net.minecraft.client.particle.FireworkParticle",
            "net.minecraft.client.particle.ParticleFlame" to "net.minecraft.client.particle.FlameParticle",
            "net.minecraft.client.particle.ParticleBreaking" to "net.minecraft.client.particle.BreakingParticle",
            "net.minecraft.client.particle.ParticleCrit" to "net.minecraft.client.particle.CritParticle",
            "net.minecraft.client.particle.ParticleRedstone" to "net.minecraft.client.particle.RedstoneParticle",
            "net.minecraft.client.particle.ParticleSmokeNormal" to "net.minecraft.client.particle.SmokeParticle",
            "net.minecraft.client.particle.ParticleSpell" to "net.minecraft.client.particle.SpellParticle",
            "net.minecraft.client.particle.ParticleSplash" to "net.minecraft.client.particle.SplashParticle",
            "net.minecraft.client.particle.ParticleRain" to "net.minecraft.client.particle.RainParticle",
            "net.minecraft.client.particle.ParticleBubble" to "net.minecraft.client.particle.BubbleParticle",
        )

        private val LOOT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.world.storage.loot.LootTableManager" to "net.minecraft.loot.LootTableManager",
            "net.minecraft.world.storage.loot.LootContext" to "net.minecraft.loot.LootContext",
            "net.minecraft.world.storage.loot.LootEntry" to "net.minecraft.loot.LootEntry",
            "net.minecraft.world.storage.loot.LootEntryItem" to "net.minecraft.loot.ItemLootEntry",
            "net.minecraft.world.storage.loot.LootEntryTable" to "net.minecraft.loot.TableLootEntry",
            "net.minecraft.world.storage.loot.RandomValueRange" to "net.minecraft.loot.RandomValueRange",
            "net.minecraft.world.storage.loot.conditions.LootCondition" to "net.minecraft.loot.conditions.ILootCondition",
            "net.minecraft.world.storage.loot.conditions.RandomChance" to "net.minecraft.loot.conditions.RandomChance",
            "net.minecraft.world.storage.loot.functions.LootFunction" to "net.minecraft.loot.functions.ILootFunction",
            "net.minecraft.world.storage.loot.functions.EnchantWithLevels" to "net.minecraft.loot.functions.EnchantWithLevels",
            "net.minecraft.world.storage.loot.functions.SetCount" to "net.minecraft.loot.functions.SetCount",
        )

        private val WORLD_MERCHANT_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.world.BossInfoServer" to "net.minecraft.world.server.ServerBossInfo",
            "net.minecraft.world.gen.structure.template.PlacementSettings" to "net.minecraft.world.gen.feature.template.PlacementSettings",
            "net.minecraft.world.gen.structure.template.Template" to "net.minecraft.world.gen.feature.template.Template",
            "net.minecraft.world.gen.structure.template.TemplateManager" to "net.minecraft.world.gen.feature.template.TemplateManager",
            "net.minecraft.village.MerchantRecipe" to "net.minecraft.item.MerchantOffer",
            "net.minecraft.village.MerchantRecipeList" to "net.minecraft.item.MerchantOffers",
            "net.minecraft.world.chunk.IChunkProvider" to "net.minecraft.world.chunk.AbstractChunkProvider",
            "net.minecraft.world.gen.NoiseGeneratorPerlin" to "net.minecraft.world.gen.PerlinNoiseGenerator",
            "net.minecraft.world.gen.NoiseGeneratorSimplex" to "net.minecraft.world.gen.SimplexNoiseGenerator",
            "net.minecraft.world.storage.WorldInfo" to "net.minecraft.world.storage.IWorldInfo",
            "net.minecraft.world.WorldEntitySpawner" to "net.minecraft.world.spawner.WorldEntitySpawner",
            "net.minecraft.world.EnumSkyBlock" to "net.minecraft.world.LightType",
            "net.minecraft.world.EnumDifficulty" to "net.minecraft.world.Difficulty",
            "net.minecraft.world.border.EnumBorderStatus" to "net.minecraft.world.border.BorderStatus",
            "net.minecraft.world.storage.ISaveFormat" to "net.minecraft.world.storage.SaveFormat",
        )

        private val INVENTORY_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.inventory.ContainerPlayer" to "net.minecraft.inventory.container.PlayerContainer",
            "net.minecraft.inventory.ClickType" to "net.minecraft.inventory.container.ClickType",
            "net.minecraft.inventory.IContainerListener" to "net.minecraft.inventory.container.IContainerListener",
            "net.minecraft.inventory.InventoryCrafting" to "net.minecraft.inventory.CraftingInventory",
            "net.minecraft.inventory.InventoryCraftResult" to "net.minecraft.inventory.CraftResultInventory",
            "net.minecraft.inventory.ContainerWorkbench" to "net.minecraft.inventory.container.WorkbenchContainer",
            "net.minecraft.inventory.SlotFurnaceOutput" to "net.minecraft.inventory.container.FurnaceResultSlot",
            "net.minecraft.inventory.SlotCrafting" to "net.minecraft.inventory.container.CraftingResultSlot",
        )

        private val ALL_WAVE14_PAIRS: List<Pair<String, String>> =
            ENTITY_PAIRS +
                AI_AND_PATHFINDING_PAIRS +
                RENDER_AND_LAYER_MAIN_PAIRS +
                ENTITY_ITEM_RENDERER_PAIR +
                MODEL_AND_BLOCK_MODEL_PAIRS +
                PARTICLE_PAIRS +
                LOOT_PAIRS +
                WORLD_MERCHANT_PAIRS +
                INVENTORY_PAIRS

        // Forge1122SdkContext holds JarTypeSolver file handles open until JVM exit on Windows.
        private val sdkTempRoot: Path =
            Files.createTempDirectory("modporter-f1122-w14-contracts-sdk-").also { it.toFile().deleteOnExit() }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("pair").createDirectories()
            val srcSources = ALL_WAVE14_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val dstSources = ALL_WAVE14_PAIRS.associate { (_, to) ->
                val pkg = to.substringBeforeLast('.')
                val simple = to.substringAfterLast('.')
                to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }

            val srcJar = compileStubJar(dir.resolve("src-1.12.2"), dir.resolve("forge-1.12.2-w14.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.16.5"), dir.resolve("forge-1.16.5-w14.jar"), dstSources)
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.12.2-to-forge-1.16.5",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.12.2"),
                PlatformCoordinate("forge", "1.16.5"),
            )
            val ctx = MigrationEngine.context(plan, allowExperimental = true)
            requireNotNull(SdkPair.resolve(lock, ctx))
        }

        private fun compileStubJar(srcRoot: Path, outJar: Path, sources: Map<String, String>): Path {
            val classesDir = srcRoot.resolve("classes").createDirectories()
            val javaFiles = sources.map { (rel, body) ->
                val p = srcRoot.resolve("src/$rel")
                p.parent.createDirectories()
                p.writeText(body)
                p
            }
            val javac = ToolProvider.getSystemJavaCompiler()
            val fm = javac.getStandardFileManager(null, null, null)
            val ok = javac.getTask(
                null,
                fm,
                null,
                listOf("-d", classesDir.toString()),
                null,
                fm.getJavaFileObjectsFromPaths(javaFiles),
            ).call()
            fm.close()
            assertTrue(ok, "Synthetic Forge 1.12.2/1.16.5 Wave 14 SDK stub compilation failed for $outJar")
            JarOutputStream(Files.newOutputStream(outJar)).use { jar ->
                Files.walk(classesDir).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.sorted().forEach { cls ->
                        jar.putNextEntry(JarEntry(classesDir.relativize(cls).toString().replace('\\', '/')))
                        jar.write(Files.readAllBytes(cls))
                        jar.closeEntry()
                    }
                }
            }
            return outJar
        }

        private fun sha256(path: Path): String =
            MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))
                .joinToString("") { "%02x".format(it) }
    }
}
