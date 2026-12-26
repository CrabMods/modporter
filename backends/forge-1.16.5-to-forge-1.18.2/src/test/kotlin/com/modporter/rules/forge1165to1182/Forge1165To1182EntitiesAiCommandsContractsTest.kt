package com.modporter.rules.forge1165to1182

import com.modporter.platforms.PlatformCoordinate
import com.modporter.registry.SdkPair
import com.modporter.routes.MigrationEngine
import com.modporter.routes.MigrationRoutes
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Entities, AI goals/brain, and server command implementations synthetic-SDK positive and negative
 * contract suite covering all 454 Wave 20 declarative rule contracts (87 core/boss/dragon/item/minecart/projectile,
 * 189 AI goals/brain/sensors/tasks/attributes, 52 monsters/piglins,
 * 59 passives/merchants/villagers/players, and 67 server command
 * implementations) on `forge-1.16.5-to-forge-1.18.2`, pushing total declarative rule contracts past 3,500.
 *
 * Keeps compiled synthetic SDK JARs in a process-scoped temp directory (never `@TempDir`) so
 * `JarTypeSolver` ZIP file handles never interfere with Windows cleanup.
 */
class Forge1165To1182EntitiesAiCommandsContractsTest {
    @TempDir lateinit var temp: Path

    @Test
    fun `binds all 454 Wave 20 entity, AI, and command contracts to strictly 1-to-1 class-renames rows`() {
        val raw = requireNotNull(
            Forge1165To1182Mappings::class.java.getResourceAsStream("/routes/forge1165to1182/class-renames.tsv"),
        ).bufferedReader().use { it.readLines() }
        val rows = raw.filter { it.isNotBlank() }.map { line ->
            val cols = line.split('\t')
            cols[0] to cols[1]
        }
        val byFrom = rows.toMap()
        val targets = rows.map { it.second }

        assertEquals(454, ALL_WAVE20_PAIRS.size)
        for ((from, to) in ALL_WAVE20_PAIRS) {
            val actual = assertNotNull(byFrom[from], "Missing class-renames.tsv row for $from")
            assertEquals(to, actual, "Target mismatch in class-renames.tsv for $from")
            assertEquals(1, targets.count { it == to }, "Expected 1:1 injective target $to for $from")
        }
    }

    @Test
    fun `rewrites all 454 Wave 20 entity, AI, and command contracts with paired synthetic SDK`() {
        val modDir = temp.resolve("wave20-eai-positive").createDirectories()
        val pkg = modDir.resolve("src/main/java/com/example/w20eai").createDirectories()

        val groups = listOf(
            "EntityCoreBossVehicleProjectileContracts" to ENTITY_CORE_PAIRS,
            "EntityAiBrainAndGoalsContracts" to AI_PAIRS,
            "EntityMonsterAndPiglinContracts" to MONSTER_PAIRS,
            "EntityPassiveVillagerPlayerContracts" to PASSIVE_VILLAGER_PLAYER_PAIRS,
            "ServerCommandImplContracts" to CMD_IMPL_PAIRS,
        )

        val generatedFiles = groups.map { (className, pairs) ->
            val file = pkg.resolve("$className.java")
            file.writeText(
                buildString {
                    appendLine("package com.example.w20eai;")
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

        val ctx = Forge1165SdkContext(syntheticSdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        for ((file, pairs) in generatedFiles) {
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

        val valRes = Forge1165To1182FmlValidationPass(ctx).analyze(modDir)
        assertEquals(0, valRes.errors.size, valRes.errors.joinToString("\n"))
    }

    @Test
    fun `leaves custom same-name classes untouched and withholds rewrites without SDK lock`() {
        val modDir = temp.resolve("wave20-eai-negative").createDirectories()
        val customPkg = modDir.resolve("src/main/java/com/example/custom").createDirectories()
        val customNames = listOf(
            "CreatureEntity",
            "Brain",
            "MemoryModuleType",
            "MeleeAttackGoal",
            "GoalSelector",
            "EnderDragonEntity",
            "WitherEntity",
            "CreeperEntity",
            "PiglinEntity",
            "VillagerEntity",
            "WolfEntity",
            "FireballEntity",
            "ExecuteCommand",
            "TeleportCommand",
        )
        for (name in customNames) {
            customPkg.resolve("$name.java").writeText("package com.example.custom; public class $name {}\n")
        }

        val usePkg = modDir.resolve("src/main/java/com/example/use").createDirectories()
        val unrelatedFile = usePkg.resolve("CustomWave20Symbols.java")
        val beforeUnrelated = buildString {
            appendLine("package com.example.use;")
            appendLine()
            for (name in customNames) {
                appendLine("import com.example.custom.$name;")
            }
            appendLine()
            appendLine("public class CustomWave20Symbols {")
            customNames.forEachIndexed { idx, name ->
                appendLine("    public $name local$idx;")
            }
            appendLine("}")
        }
        unrelatedFile.writeText(beforeUnrelated)

        val ctx = Forge1165SdkContext(syntheticSdkPair)
        val result = Forge1165To1182TypedApiPass(ctx).apply(modDir)
        assertEquals(0, result.errors.size, result.errors.joinToString("\n"))

        val out = unrelatedFile.readText()
        assertEquals(beforeUnrelated, out, "Unrelated custom symbols must stay unchanged")
        assertFalse("net.minecraft." in out, out)

        val missingSdkDir = temp.resolve("wave20-missing-sdk").createDirectories()
        val missingSdkPkg = missingSdkDir.resolve("src/main/java/com/example/nosdk").createDirectories()
        val sample = missingSdkPkg.resolve("NeedsSdk.java")
        val before = """
            package com.example.nosdk;

            import net.minecraft.entity.ai.goal.MeleeAttackGoal;

            public class NeedsSdk {
                public MeleeAttackGoal goal;
            }
        """.trimIndent() + "\n"
        sample.writeText(before)

        val noSdkResult = Forge1165To1182TypedApiPass(Forge1165SdkContext(null)).analyze(missingSdkDir)
        assertTrue(noSdkResult.changes.isEmpty(), "Missing --sdk-lock must withhold all typed API rewrites")
        assertEquals(before, sample.readText(), "Source file must stay unchanged when SDK lock is missing")
    }

    companion object {
        private val ENTITY_CORE_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.entity.AgeableEntity" to "net.minecraft.world.entity.AgeableMob",
            "net.minecraft.entity.AreaEffectCloudEntity" to "net.minecraft.world.entity.AreaEffectCloud",
            "net.minecraft.entity.BoostHelper" to "net.minecraft.world.entity.ItemBasedSteering",
            "net.minecraft.entity.CreatureAttribute" to "net.minecraft.world.entity.MobType",
            "net.minecraft.entity.EntityClassification" to "net.minecraft.world.entity.MobCategory",
            "net.minecraft.entity.EntityPredicate" to "net.minecraft.world.entity.ai.targeting.TargetingConditions",
            "net.minecraft.entity.EntitySpawnPlacementRegistry" to "net.minecraft.world.entity.SpawnPlacements",
            "net.minecraft.entity.FlyingEntity" to "net.minecraft.world.entity.FlyingMob",
            "net.minecraft.entity.IAngerable" to "net.minecraft.world.entity.NeutralMob",
            "net.minecraft.entity.IChargeableMob" to "net.minecraft.world.entity.PowerableMob",
            "net.minecraft.entity.ICrossbowUser" to "net.minecraft.world.entity.monster.CrossbowAttackMob",
            "net.minecraft.entity.IEquipable" to "net.minecraft.world.entity.Saddleable",
            "net.minecraft.entity.IJumpingMount" to "net.minecraft.world.entity.PlayerRideableJumping",
            "net.minecraft.entity.ILivingEntityData" to "net.minecraft.world.entity.SpawnGroupData",
            "net.minecraft.entity.INPC" to "net.minecraft.world.entity.npc.Npc",
            "net.minecraft.entity.IRangedAttackMob" to "net.minecraft.world.entity.monster.RangedAttackMob",
            "net.minecraft.entity.IRendersAsItem" to "net.minecraft.world.entity.projectile.ItemSupplier",
            "net.minecraft.entity.IRideable" to "net.minecraft.world.entity.ItemSteerable",
            "net.minecraft.entity.IShearable" to "net.minecraft.world.entity.Shearable",
            "net.minecraft.entity.MoverType" to "net.minecraft.world.entity.MoverType",
            "net.minecraft.entity.NPCMerchant" to "net.minecraft.world.entity.npc.ClientSideMerchant",
            "net.minecraft.entity.Pose" to "net.minecraft.world.entity.Pose",
            "net.minecraft.entity.SpawnReason" to "net.minecraft.world.entity.MobSpawnType",
            "net.minecraft.entity.boss.WitherEntity" to "net.minecraft.world.entity.boss.wither.WitherBoss",
            "net.minecraft.entity.boss.dragon.EnderDragonEntity" to "net.minecraft.world.entity.boss.enderdragon.EnderDragon",
            "net.minecraft.entity.boss.dragon.EnderDragonPartEntity" to "net.minecraft.world.entity.boss.EnderDragonPart",
            "net.minecraft.entity.boss.dragon.phase.AttackingSittingPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonSittingAttackingPhase",
            "net.minecraft.entity.boss.dragon.phase.ChargingPlayerPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonChargePlayerPhase",
            "net.minecraft.entity.boss.dragon.phase.DyingPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonDeathPhase",
            "net.minecraft.entity.boss.dragon.phase.FlamingSittingPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonSittingFlamingPhase",
            "net.minecraft.entity.boss.dragon.phase.HoldingPatternPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonHoldingPatternPhase",
            "net.minecraft.entity.boss.dragon.phase.HoverPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonHoverPhase",
            "net.minecraft.entity.boss.dragon.phase.IPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonPhaseInstance",
            "net.minecraft.entity.boss.dragon.phase.LandingApproachPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonLandingApproachPhase",
            "net.minecraft.entity.boss.dragon.phase.LandingPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonLandingPhase",
            "net.minecraft.entity.boss.dragon.phase.Phase" to "net.minecraft.world.entity.boss.enderdragon.phases.AbstractDragonPhaseInstance",
            "net.minecraft.entity.boss.dragon.phase.PhaseManager" to "net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhaseManager",
            "net.minecraft.entity.boss.dragon.phase.PhaseType" to "net.minecraft.world.entity.boss.enderdragon.phases.EnderDragonPhase",
            "net.minecraft.entity.boss.dragon.phase.ScanningSittingPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonSittingScanningPhase",
            "net.minecraft.entity.boss.dragon.phase.SittingPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.AbstractDragonSittingPhase",
            "net.minecraft.entity.boss.dragon.phase.StrafePlayerPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonStrafePlayerPhase",
            "net.minecraft.entity.boss.dragon.phase.TakeoffPhase" to "net.minecraft.world.entity.boss.enderdragon.phases.DragonTakeoffPhase",
            "net.minecraft.entity.effect.LightningBoltEntity" to "net.minecraft.world.entity.LightningBolt",
            "net.minecraft.entity.item.ArmorStandEntity" to "net.minecraft.world.entity.decoration.ArmorStand",
            "net.minecraft.entity.item.BoatEntity" to "net.minecraft.world.entity.vehicle.Boat",
            "net.minecraft.entity.item.EnderCrystalEntity" to "net.minecraft.world.entity.boss.enderdragon.EndCrystal",
            "net.minecraft.entity.item.EnderPearlEntity" to "net.minecraft.world.entity.projectile.ThrownEnderpearl",
            "net.minecraft.entity.item.ExperienceBottleEntity" to "net.minecraft.world.entity.projectile.ThrownExperienceBottle",
            "net.minecraft.entity.item.ExperienceOrbEntity" to "net.minecraft.world.entity.ExperienceOrb",
            "net.minecraft.entity.item.FallingBlockEntity" to "net.minecraft.world.entity.item.FallingBlockEntity",
            "net.minecraft.entity.item.HangingEntity" to "net.minecraft.world.entity.decoration.HangingEntity",
            "net.minecraft.entity.item.ItemFrameEntity" to "net.minecraft.world.entity.decoration.ItemFrame",
            "net.minecraft.entity.item.LeashKnotEntity" to "net.minecraft.world.entity.decoration.LeashFenceKnotEntity",
            "net.minecraft.entity.item.PaintingEntity" to "net.minecraft.world.entity.decoration.Painting",
            "net.minecraft.entity.item.PaintingType" to "net.minecraft.world.entity.decoration.Motive",
            "net.minecraft.entity.item.TNTEntity" to "net.minecraft.world.entity.item.PrimedTnt",
            "net.minecraft.entity.item.minecart.AbstractMinecartEntity" to "net.minecraft.world.entity.vehicle.AbstractMinecart",
            "net.minecraft.entity.item.minecart.ChestMinecartEntity" to "net.minecraft.world.entity.vehicle.MinecartChest",
            "net.minecraft.entity.item.minecart.CommandBlockMinecartEntity" to "net.minecraft.world.entity.vehicle.MinecartCommandBlock",
            "net.minecraft.entity.item.minecart.ContainerMinecartEntity" to "net.minecraft.world.entity.vehicle.AbstractMinecartContainer",
            "net.minecraft.entity.item.minecart.FurnaceMinecartEntity" to "net.minecraft.world.entity.vehicle.MinecartFurnace",
            "net.minecraft.entity.item.minecart.HopperMinecartEntity" to "net.minecraft.world.entity.vehicle.MinecartHopper",
            "net.minecraft.entity.item.minecart.MinecartEntity" to "net.minecraft.world.entity.vehicle.Minecart",
            "net.minecraft.entity.item.minecart.SpawnerMinecartEntity" to "net.minecraft.world.entity.vehicle.MinecartSpawner",
            "net.minecraft.entity.item.minecart.TNTMinecartEntity" to "net.minecraft.world.entity.vehicle.MinecartTNT",
            "net.minecraft.entity.projectile.AbstractArrowEntity" to "net.minecraft.world.entity.projectile.AbstractArrow",
            "net.minecraft.entity.projectile.AbstractFireballEntity" to "net.minecraft.world.entity.projectile.Fireball",
            "net.minecraft.entity.projectile.ArrowEntity" to "net.minecraft.world.entity.projectile.Arrow",
            "net.minecraft.entity.projectile.DamagingProjectileEntity" to "net.minecraft.world.entity.projectile.AbstractHurtingProjectile",
            "net.minecraft.entity.projectile.DragonFireballEntity" to "net.minecraft.world.entity.projectile.DragonFireball",
            "net.minecraft.entity.projectile.EggEntity" to "net.minecraft.world.entity.projectile.ThrownEgg",
            "net.minecraft.entity.projectile.EvokerFangsEntity" to "net.minecraft.world.entity.projectile.EvokerFangs",
            "net.minecraft.entity.projectile.EyeOfEnderEntity" to "net.minecraft.world.entity.projectile.EyeOfEnder",
            "net.minecraft.entity.projectile.FireballEntity" to "net.minecraft.world.entity.projectile.LargeFireball",
            "net.minecraft.entity.projectile.FireworkRocketEntity" to "net.minecraft.world.entity.projectile.FireworkRocketEntity",
            "net.minecraft.entity.projectile.FishingBobberEntity" to "net.minecraft.world.entity.projectile.FishingHook",
            "net.minecraft.entity.projectile.LlamaSpitEntity" to "net.minecraft.world.entity.projectile.LlamaSpit",
            "net.minecraft.entity.projectile.PotionEntity" to "net.minecraft.world.entity.projectile.ThrownPotion",
            "net.minecraft.entity.projectile.ProjectileHelper" to "net.minecraft.world.entity.projectile.ProjectileUtil",
            "net.minecraft.entity.projectile.ProjectileItemEntity" to "net.minecraft.world.entity.projectile.ThrowableItemProjectile",
            "net.minecraft.entity.projectile.ShulkerBulletEntity" to "net.minecraft.world.entity.projectile.ShulkerBullet",
            "net.minecraft.entity.projectile.SmallFireballEntity" to "net.minecraft.world.entity.projectile.SmallFireball",
            "net.minecraft.entity.projectile.SnowballEntity" to "net.minecraft.world.entity.projectile.Snowball",
            "net.minecraft.entity.projectile.SpectralArrowEntity" to "net.minecraft.world.entity.projectile.SpectralArrow",
            "net.minecraft.entity.projectile.ThrowableEntity" to "net.minecraft.world.entity.projectile.ThrowableProjectile",
            "net.minecraft.entity.projectile.TridentEntity" to "net.minecraft.world.entity.projectile.ThrownTrident",
            "net.minecraft.entity.projectile.WitherSkullEntity" to "net.minecraft.world.entity.projectile.WitherSkull",
        )

        private val AI_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.entity.ai.EntitySenses" to "net.minecraft.world.entity.ai.sensing.Sensing",
            "net.minecraft.entity.ai.RandomPositionGenerator" to "net.minecraft.world.entity.ai.util.RandomPos",
            "net.minecraft.entity.ai.attributes.Attribute" to "net.minecraft.world.entity.ai.attributes.Attribute",
            "net.minecraft.entity.ai.attributes.AttributeModifier" to "net.minecraft.world.entity.ai.attributes.AttributeModifier",
            "net.minecraft.entity.ai.attributes.AttributeModifierManager" to "net.minecraft.world.entity.ai.attributes.AttributeMap",
            "net.minecraft.entity.ai.attributes.AttributeModifierMap" to "net.minecraft.world.entity.ai.attributes.AttributeSupplier",
            "net.minecraft.entity.ai.attributes.Attributes" to "net.minecraft.world.entity.ai.attributes.Attributes",
            "net.minecraft.entity.ai.attributes.GlobalEntityTypeAttributes" to "net.minecraft.world.entity.ai.attributes.DefaultAttributes",
            "net.minecraft.entity.ai.attributes.ModifiableAttributeInstance" to "net.minecraft.world.entity.ai.attributes.AttributeInstance",
            "net.minecraft.entity.ai.attributes.RangedAttribute" to "net.minecraft.world.entity.ai.attributes.RangedAttribute",
            "net.minecraft.entity.ai.brain.Brain" to "net.minecraft.world.entity.ai.Brain",
            "net.minecraft.entity.ai.brain.BrainUtil" to "net.minecraft.world.entity.ai.behavior.BehaviorUtils",
            "net.minecraft.entity.ai.brain.Memory" to "net.minecraft.world.entity.ai.memory.ExpirableValue",
            "net.minecraft.entity.ai.brain.memory.MemoryModuleStatus" to "net.minecraft.world.entity.ai.memory.MemoryStatus",
            "net.minecraft.entity.ai.brain.memory.MemoryModuleType" to "net.minecraft.world.entity.ai.memory.MemoryModuleType",
            "net.minecraft.entity.ai.brain.memory.WalkTarget" to "net.minecraft.world.entity.ai.memory.WalkTarget",
            "net.minecraft.entity.ai.brain.schedule.Activity" to "net.minecraft.world.entity.schedule.Activity",
            "net.minecraft.entity.ai.brain.schedule.DutyTime" to "net.minecraft.world.entity.schedule.Keyframe",
            "net.minecraft.entity.ai.brain.schedule.Schedule" to "net.minecraft.world.entity.schedule.Schedule",
            "net.minecraft.entity.ai.brain.schedule.ScheduleBuilder" to "net.minecraft.world.entity.schedule.ScheduleBuilder",
            "net.minecraft.entity.ai.brain.schedule.ScheduleDuties" to "net.minecraft.world.entity.schedule.Timeline",
            "net.minecraft.entity.ai.brain.sensor.DummySensor" to "net.minecraft.world.entity.ai.sensing.DummySensor",
            "net.minecraft.entity.ai.brain.sensor.GolemLastSeenSensor" to "net.minecraft.world.entity.ai.sensing.GolemSensor",
            "net.minecraft.entity.ai.brain.sensor.HoglinMobsSensor" to "net.minecraft.world.entity.ai.sensing.HoglinSpecificSensor",
            "net.minecraft.entity.ai.brain.sensor.HurtBySensor" to "net.minecraft.world.entity.ai.sensing.HurtBySensor",
            "net.minecraft.entity.ai.brain.sensor.MateSensor" to "net.minecraft.world.entity.ai.sensing.AdultSensor",
            "net.minecraft.entity.ai.brain.sensor.NearestBedSensor" to "net.minecraft.world.entity.ai.sensing.NearestBedSensor",
            "net.minecraft.entity.ai.brain.sensor.NearestLivingEntitiesSensor" to "net.minecraft.world.entity.ai.sensing.NearestLivingEntitySensor",
            "net.minecraft.entity.ai.brain.sensor.NearestPlayersSensor" to "net.minecraft.world.entity.ai.sensing.PlayerSensor",
            "net.minecraft.entity.ai.brain.sensor.PiglinBruteSpecificSensor" to "net.minecraft.world.entity.ai.sensing.PiglinBruteSpecificSensor",
            "net.minecraft.entity.ai.brain.sensor.PiglinMobsSensor" to "net.minecraft.world.entity.ai.sensing.PiglinSpecificSensor",
            "net.minecraft.entity.ai.brain.sensor.SecondaryPositionSensor" to "net.minecraft.world.entity.ai.sensing.SecondaryPoiSensor",
            "net.minecraft.entity.ai.brain.sensor.Sensor" to "net.minecraft.world.entity.ai.sensing.Sensor",
            "net.minecraft.entity.ai.brain.sensor.SensorType" to "net.minecraft.world.entity.ai.sensing.SensorType",
            "net.minecraft.entity.ai.brain.sensor.VillagerBabiesSensor" to "net.minecraft.world.entity.ai.sensing.VillagerBabiesSensor",
            "net.minecraft.entity.ai.brain.sensor.VillagerHostilesSensor" to "net.minecraft.world.entity.ai.sensing.VillagerHostilesSensor",
            "net.minecraft.entity.ai.brain.sensor.WantedItemsSensor" to "net.minecraft.world.entity.ai.sensing.NearestItemSensor",
            "net.minecraft.entity.ai.brain.task.AnimalBreedTask" to "net.minecraft.world.entity.ai.behavior.AnimalMakeLove",
            "net.minecraft.entity.ai.brain.task.AssignProfessionTask" to "net.minecraft.world.entity.ai.behavior.AssignProfessionFromJobSite",
            "net.minecraft.entity.ai.brain.task.AttackStrafingTask" to "net.minecraft.world.entity.ai.behavior.BackUpIfTooClose",
            "net.minecraft.entity.ai.brain.task.AttackTargetTask" to "net.minecraft.world.entity.ai.behavior.MeleeAttack",
            "net.minecraft.entity.ai.brain.task.BeginRaidTask" to "net.minecraft.world.entity.ai.behavior.SetRaidStatus",
            "net.minecraft.entity.ai.brain.task.BoneMealCropsTask" to "net.minecraft.world.entity.ai.behavior.UseBonemeal",
            "net.minecraft.entity.ai.brain.task.CelebrateRaidVictoryTask" to "net.minecraft.world.entity.ai.behavior.CelebrateVillagersSurvivedRaid",
            "net.minecraft.entity.ai.brain.task.ChangeJobTask" to "net.minecraft.world.entity.ai.behavior.ResetProfession",
            "net.minecraft.entity.ai.brain.task.ChildFollowNearestAdultTask" to "net.minecraft.world.entity.ai.behavior.BabyFollowAdult",
            "net.minecraft.entity.ai.brain.task.ClearHurtTask" to "net.minecraft.world.entity.ai.behavior.VillagerCalmDown",
            "net.minecraft.entity.ai.brain.task.CongregateTask" to "net.minecraft.world.entity.ai.behavior.SocializeAtBell",
            "net.minecraft.entity.ai.brain.task.CreateBabyVillagerTask" to "net.minecraft.world.entity.ai.behavior.VillagerMakeLove",
            "net.minecraft.entity.ai.brain.task.DummyTask" to "net.minecraft.world.entity.ai.behavior.DoNothing",
            "net.minecraft.entity.ai.brain.task.EndAttackTask" to "net.minecraft.world.entity.ai.behavior.StartCelebratingIfTargetDead",
            "net.minecraft.entity.ai.brain.task.ExpireHidingTask" to "net.minecraft.world.entity.ai.behavior.SetHiddenState",
            "net.minecraft.entity.ai.brain.task.ExpirePOITask" to "net.minecraft.world.entity.ai.behavior.ValidateNearbyPoi",
            "net.minecraft.entity.ai.brain.task.FarmTask" to "net.minecraft.world.entity.ai.behavior.HarvestFarmland",
            "net.minecraft.entity.ai.brain.task.FarmerWorkTask" to "net.minecraft.world.entity.ai.behavior.WorkAtComposter",
            "net.minecraft.entity.ai.brain.task.FindHidingPlaceDuringRaidTask" to "net.minecraft.world.entity.ai.behavior.LocateHidingPlaceDuringRaid",
            "net.minecraft.entity.ai.brain.task.FindHidingPlaceTask" to "net.minecraft.world.entity.ai.behavior.LocateHidingPlace",
            "net.minecraft.entity.ai.brain.task.FindInteractionAndLookTargetTask" to "net.minecraft.world.entity.ai.behavior.SetLookAndInteract",
            "net.minecraft.entity.ai.brain.task.FindJobTask" to "net.minecraft.world.entity.ai.behavior.YieldJobSite",
            "net.minecraft.entity.ai.brain.task.FindNewAttackTargetTask" to "net.minecraft.world.entity.ai.behavior.StopAttackingIfTargetInvalid",
            "net.minecraft.entity.ai.brain.task.FindPotentialJobTask" to "net.minecraft.world.entity.ai.behavior.GoToPotentialJobSite",
            "net.minecraft.entity.ai.brain.task.FindWalkTargetAfterRaidVictoryTask" to "net.minecraft.world.entity.ai.behavior.VictoryStroll",
            "net.minecraft.entity.ai.brain.task.FindWalkTargetTask" to "net.minecraft.world.entity.ai.behavior.VillageBoundRandomStroll",
            "net.minecraft.entity.ai.brain.task.FirstShuffledTask" to "net.minecraft.world.entity.ai.behavior.RunOne",
            "net.minecraft.entity.ai.brain.task.ForgetAttackTargetTask" to "net.minecraft.world.entity.ai.behavior.StartAttacking",
            "net.minecraft.entity.ai.brain.task.ForgetRaidTask" to "net.minecraft.world.entity.ai.behavior.ResetRaidStatus",
            "net.minecraft.entity.ai.brain.task.GatherPOITask" to "net.minecraft.world.entity.ai.behavior.AcquirePoi",
            "net.minecraft.entity.ai.brain.task.GetAngryTask" to "net.minecraft.world.entity.ai.behavior.StopBeingAngryIfTargetDead",
            "net.minecraft.entity.ai.brain.task.GiveHeroGiftsTask" to "net.minecraft.world.entity.ai.behavior.GiveGiftToHero",
            "net.minecraft.entity.ai.brain.task.GoOutsideAfterRaidTask" to "net.minecraft.world.entity.ai.behavior.GoOutsideToCelebrate",
            "net.minecraft.entity.ai.brain.task.HideFromRaidOnBellRingTask" to "net.minecraft.world.entity.ai.behavior.ReactToBell",
            "net.minecraft.entity.ai.brain.task.HuntCelebrationTask" to "net.minecraft.world.entity.ai.behavior.GoToCelebrateLocation",
            "net.minecraft.entity.ai.brain.task.InteractWithDoorTask" to "net.minecraft.world.entity.ai.behavior.InteractWithDoor",
            "net.minecraft.entity.ai.brain.task.InteractWithEntityTask" to "net.minecraft.world.entity.ai.behavior.InteractWith",
            "net.minecraft.entity.ai.brain.task.JumpOnBedTask" to "net.minecraft.world.entity.ai.behavior.JumpOnBed",
            "net.minecraft.entity.ai.brain.task.LookAtEntityTask" to "net.minecraft.world.entity.ai.behavior.SetEntityLookTarget",
            "net.minecraft.entity.ai.brain.task.LookTask" to "net.minecraft.world.entity.ai.behavior.LookAtTargetSink",
            "net.minecraft.entity.ai.brain.task.MoveToSkylightTask" to "net.minecraft.world.entity.ai.behavior.MoveToSkySeeingSpot",
            "net.minecraft.entity.ai.brain.task.MoveToTargetTask" to "net.minecraft.world.entity.ai.behavior.SetWalkTargetFromAttackTargetIfTargetOutOfReach",
            "net.minecraft.entity.ai.brain.task.MultiTask" to "net.minecraft.world.entity.ai.behavior.GateBehavior",
            "net.minecraft.entity.ai.brain.task.PanicTask" to "net.minecraft.world.entity.ai.behavior.VillagerPanicTrigger",
            "net.minecraft.entity.ai.brain.task.PickupWantedItemTask" to "net.minecraft.world.entity.ai.behavior.GoToWantedItem",
            "net.minecraft.entity.ai.brain.task.PiglinIdleActivityTask" to "net.minecraft.world.entity.ai.behavior.CopyMemoryWithExpiry",
            "net.minecraft.entity.ai.brain.task.PredicateTask" to "net.minecraft.world.entity.ai.behavior.EraseMemoryIf",
            "net.minecraft.entity.ai.brain.task.RandomlyStopAttackingTask" to "net.minecraft.world.entity.ai.behavior.BecomePassiveIfMemoryPresent",
            "net.minecraft.entity.ai.brain.task.RideEntityTask" to "net.minecraft.world.entity.ai.behavior.Mount",
            "net.minecraft.entity.ai.brain.task.RingBellTask" to "net.minecraft.world.entity.ai.behavior.RingBell",
            "net.minecraft.entity.ai.brain.task.RunAwayTask" to "net.minecraft.world.entity.ai.behavior.SetWalkTargetAwayFrom",
            "net.minecraft.entity.ai.brain.task.RunSometimesTask" to "net.minecraft.world.entity.ai.behavior.RunSometimes",
            "net.minecraft.entity.ai.brain.task.ShareItemsTask" to "net.minecraft.world.entity.ai.behavior.TradeWithVillager",
            "net.minecraft.entity.ai.brain.task.ShootTargetTask" to "net.minecraft.world.entity.ai.behavior.CrossbowAttack",
            "net.minecraft.entity.ai.brain.task.ShowWaresTask" to "net.minecraft.world.entity.ai.behavior.ShowTradesToPlayer",
            "net.minecraft.entity.ai.brain.task.SleepAtHomeTask" to "net.minecraft.world.entity.ai.behavior.SleepInBed",
            "net.minecraft.entity.ai.brain.task.SpawnGolemTask" to "net.minecraft.world.entity.ai.behavior.WorkAtPoi",
            "net.minecraft.entity.ai.brain.task.StayNearPointTask" to "net.minecraft.world.entity.ai.behavior.SetWalkTargetFromBlockMemory",
            "net.minecraft.entity.ai.brain.task.StopRidingEntityTask" to "net.minecraft.world.entity.ai.behavior.DismountOrSkipMounting",
            "net.minecraft.entity.ai.brain.task.SupplementedTask" to "net.minecraft.world.entity.ai.behavior.RunIf",
            "net.minecraft.entity.ai.brain.task.SwimTask" to "net.minecraft.world.entity.ai.behavior.Swim",
            "net.minecraft.entity.ai.brain.task.SwitchVillagerJobTask" to "net.minecraft.world.entity.ai.behavior.PoiCompetitorScan",
            "net.minecraft.entity.ai.brain.task.Task" to "net.minecraft.world.entity.ai.behavior.Behavior",
            "net.minecraft.entity.ai.brain.task.TradeTask" to "net.minecraft.world.entity.ai.behavior.LookAndFollowTradingPlayerSink",
            "net.minecraft.entity.ai.brain.task.UpdateActivityTask" to "net.minecraft.world.entity.ai.behavior.UpdateActivityFromSchedule",
            "net.minecraft.entity.ai.brain.task.VillagerTasks" to "net.minecraft.world.entity.ai.behavior.VillagerGoalPackages",
            "net.minecraft.entity.ai.brain.task.WakeUpTask" to "net.minecraft.world.entity.ai.behavior.WakeUp",
            "net.minecraft.entity.ai.brain.task.WalkRandomlyInsideTask" to "net.minecraft.world.entity.ai.behavior.InsideBrownianWalk",
            "net.minecraft.entity.ai.brain.task.WalkRandomlyTask" to "net.minecraft.world.entity.ai.behavior.RandomStroll",
            "net.minecraft.entity.ai.brain.task.WalkToHouseTask" to "net.minecraft.world.entity.ai.behavior.SetClosestHomeAsWalkTarget",
            "net.minecraft.entity.ai.brain.task.WalkToPOITask" to "net.minecraft.world.entity.ai.behavior.GoToClosestVillage",
            "net.minecraft.entity.ai.brain.task.WalkToTargetTask" to "net.minecraft.world.entity.ai.behavior.MoveToTargetSink",
            "net.minecraft.entity.ai.brain.task.WalkToVillagerBabiesTask" to "net.minecraft.world.entity.ai.behavior.PlayTagWithOtherKids",
            "net.minecraft.entity.ai.brain.task.WalkTowardsLookTargetTask" to "net.minecraft.world.entity.ai.behavior.SetWalkTargetFromLookTarget",
            "net.minecraft.entity.ai.brain.task.WalkTowardsPosTask" to "net.minecraft.world.entity.ai.behavior.StrollToPoi",
            "net.minecraft.entity.ai.brain.task.WalkTowardsRandomSecondaryPosTask" to "net.minecraft.world.entity.ai.behavior.StrollToPoiList",
            "net.minecraft.entity.ai.brain.task.WorkTask" to "net.minecraft.world.entity.ai.behavior.StrollAroundPoi",
            "net.minecraft.entity.ai.controller.BodyController" to "net.minecraft.world.entity.ai.control.BodyRotationControl",
            "net.minecraft.entity.ai.controller.FlyingMovementController" to "net.minecraft.world.entity.ai.control.FlyingMoveControl",
            "net.minecraft.entity.ai.controller.JumpController" to "net.minecraft.world.entity.ai.control.JumpControl",
            "net.minecraft.entity.ai.controller.LookController" to "net.minecraft.world.entity.ai.control.LookControl",
            "net.minecraft.entity.ai.controller.MovementController" to "net.minecraft.world.entity.ai.control.MoveControl",
            "net.minecraft.entity.ai.goal.AvoidEntityGoal" to "net.minecraft.world.entity.ai.goal.AvoidEntityGoal",
            "net.minecraft.entity.ai.goal.BegGoal" to "net.minecraft.world.entity.ai.goal.BegGoal",
            "net.minecraft.entity.ai.goal.BoatGoals" to "net.minecraft.world.entity.ai.goal.BoatGoals",
            "net.minecraft.entity.ai.goal.BreakBlockGoal" to "net.minecraft.world.entity.ai.goal.RemoveBlockGoal",
            "net.minecraft.entity.ai.goal.BreakDoorGoal" to "net.minecraft.world.entity.ai.goal.BreakDoorGoal",
            "net.minecraft.entity.ai.goal.BreatheAirGoal" to "net.minecraft.world.entity.ai.goal.BreathAirGoal",
            "net.minecraft.entity.ai.goal.BreedGoal" to "net.minecraft.world.entity.ai.goal.BreedGoal",
            "net.minecraft.entity.ai.goal.CatLieOnBedGoal" to "net.minecraft.world.entity.ai.goal.CatLieOnBedGoal",
            "net.minecraft.entity.ai.goal.CatSitOnBlockGoal" to "net.minecraft.world.entity.ai.goal.CatSitOnBlockGoal",
            "net.minecraft.entity.ai.goal.CreeperSwellGoal" to "net.minecraft.world.entity.ai.goal.SwellGoal",
            "net.minecraft.entity.ai.goal.DefendVillageTargetGoal" to "net.minecraft.world.entity.ai.goal.target.DefendVillageTargetGoal",
            "net.minecraft.entity.ai.goal.DolphinJumpGoal" to "net.minecraft.world.entity.ai.goal.DolphinJumpGoal",
            "net.minecraft.entity.ai.goal.EatGrassGoal" to "net.minecraft.world.entity.ai.goal.EatBlockGoal",
            "net.minecraft.entity.ai.goal.FindWaterGoal" to "net.minecraft.world.entity.ai.goal.TryFindWaterGoal",
            "net.minecraft.entity.ai.goal.FleeSunGoal" to "net.minecraft.world.entity.ai.goal.FleeSunGoal",
            "net.minecraft.entity.ai.goal.FollowBoatGoal" to "net.minecraft.world.entity.ai.goal.FollowBoatGoal",
            "net.minecraft.entity.ai.goal.FollowMobGoal" to "net.minecraft.world.entity.ai.goal.FollowMobGoal",
            "net.minecraft.entity.ai.goal.FollowOwnerGoal" to "net.minecraft.world.entity.ai.goal.FollowOwnerGoal",
            "net.minecraft.entity.ai.goal.FollowParentGoal" to "net.minecraft.world.entity.ai.goal.FollowParentGoal",
            "net.minecraft.entity.ai.goal.FollowSchoolLeaderGoal" to "net.minecraft.world.entity.ai.goal.FollowFlockLeaderGoal",
            "net.minecraft.entity.ai.goal.Goal" to "net.minecraft.world.entity.ai.goal.Goal",
            "net.minecraft.entity.ai.goal.GoalSelector" to "net.minecraft.world.entity.ai.goal.GoalSelector",
            "net.minecraft.entity.ai.goal.HurtByTargetGoal" to "net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal",
            "net.minecraft.entity.ai.goal.InteractDoorGoal" to "net.minecraft.world.entity.ai.goal.DoorInteractGoal",
            "net.minecraft.entity.ai.goal.JumpGoal" to "net.minecraft.world.entity.ai.goal.JumpGoal",
            "net.minecraft.entity.ai.goal.LandOnOwnersShoulderGoal" to "net.minecraft.world.entity.ai.goal.LandOnOwnersShoulderGoal",
            "net.minecraft.entity.ai.goal.LeapAtTargetGoal" to "net.minecraft.world.entity.ai.goal.LeapAtTargetGoal",
            "net.minecraft.entity.ai.goal.LlamaFollowCaravanGoal" to "net.minecraft.world.entity.ai.goal.LlamaFollowCaravanGoal",
            "net.minecraft.entity.ai.goal.LookAtCustomerGoal" to "net.minecraft.world.entity.ai.goal.LookAtTradingPlayerGoal",
            "net.minecraft.entity.ai.goal.LookAtGoal" to "net.minecraft.world.entity.ai.goal.LookAtPlayerGoal",
            "net.minecraft.entity.ai.goal.LookAtWithoutMovingGoal" to "net.minecraft.world.entity.ai.goal.InteractGoal",
            "net.minecraft.entity.ai.goal.LookRandomlyGoal" to "net.minecraft.world.entity.ai.goal.RandomLookAroundGoal",
            "net.minecraft.entity.ai.goal.MeleeAttackGoal" to "net.minecraft.world.entity.ai.goal.MeleeAttackGoal",
            "net.minecraft.entity.ai.goal.MoveThroughVillageAtNightGoal" to "net.minecraft.world.entity.ai.goal.StrollThroughVillageGoal",
            "net.minecraft.entity.ai.goal.MoveThroughVillageGoal" to "net.minecraft.world.entity.ai.goal.MoveThroughVillageGoal",
            "net.minecraft.entity.ai.goal.MoveToBlockGoal" to "net.minecraft.world.entity.ai.goal.MoveToBlockGoal",
            "net.minecraft.entity.ai.goal.MoveTowardsRaidGoal" to "net.minecraft.world.entity.ai.goal.PathfindToRaidGoal",
            "net.minecraft.entity.ai.goal.MoveTowardsRestrictionGoal" to "net.minecraft.world.entity.ai.goal.MoveTowardsRestrictionGoal",
            "net.minecraft.entity.ai.goal.MoveTowardsTargetGoal" to "net.minecraft.world.entity.ai.goal.MoveTowardsTargetGoal",
            "net.minecraft.entity.ai.goal.NearestAttackableTargetExpiringGoal" to "net.minecraft.world.entity.ai.goal.target.NearestHealableRaiderTargetGoal",
            "net.minecraft.entity.ai.goal.NearestAttackableTargetGoal" to "net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal",
            "net.minecraft.entity.ai.goal.NonTamedTargetGoal" to "net.minecraft.world.entity.ai.goal.target.NonTameRandomTargetGoal",
            "net.minecraft.entity.ai.goal.OcelotAttackGoal" to "net.minecraft.world.entity.ai.goal.OcelotAttackGoal",
            "net.minecraft.entity.ai.goal.OpenDoorGoal" to "net.minecraft.world.entity.ai.goal.OpenDoorGoal",
            "net.minecraft.entity.ai.goal.OwnerHurtByTargetGoal" to "net.minecraft.world.entity.ai.goal.target.OwnerHurtByTargetGoal",
            "net.minecraft.entity.ai.goal.OwnerHurtTargetGoal" to "net.minecraft.world.entity.ai.goal.target.OwnerHurtTargetGoal",
            "net.minecraft.entity.ai.goal.PanicGoal" to "net.minecraft.world.entity.ai.goal.PanicGoal",
            "net.minecraft.entity.ai.goal.PatrolVillageGoal" to "net.minecraft.world.entity.ai.goal.GolemRandomStrollInVillageGoal",
            "net.minecraft.entity.ai.goal.PrioritizedGoal" to "net.minecraft.world.entity.ai.goal.WrappedGoal",
            "net.minecraft.entity.ai.goal.RandomSwimmingGoal" to "net.minecraft.world.entity.ai.goal.RandomSwimmingGoal",
            "net.minecraft.entity.ai.goal.RandomWalkingGoal" to "net.minecraft.world.entity.ai.goal.RandomStrollGoal",
            "net.minecraft.entity.ai.goal.RangedAttackGoal" to "net.minecraft.world.entity.ai.goal.RangedAttackGoal",
            "net.minecraft.entity.ai.goal.RangedBowAttackGoal" to "net.minecraft.world.entity.ai.goal.RangedBowAttackGoal",
            "net.minecraft.entity.ai.goal.RangedCrossbowAttackGoal" to "net.minecraft.world.entity.ai.goal.RangedCrossbowAttackGoal",
            "net.minecraft.entity.ai.goal.ResetAngerGoal" to "net.minecraft.world.entity.ai.goal.target.ResetUniversalAngerTargetGoal",
            "net.minecraft.entity.ai.goal.RestrictSunGoal" to "net.minecraft.world.entity.ai.goal.RestrictSunGoal",
            "net.minecraft.entity.ai.goal.ReturnToVillageGoal" to "net.minecraft.world.entity.ai.goal.MoveBackToVillageGoal",
            "net.minecraft.entity.ai.goal.RunAroundLikeCrazyGoal" to "net.minecraft.world.entity.ai.goal.RunAroundLikeCrazyGoal",
            "net.minecraft.entity.ai.goal.ShowVillagerFlowerGoal" to "net.minecraft.world.entity.ai.goal.OfferFlowerGoal",
            "net.minecraft.entity.ai.goal.SitGoal" to "net.minecraft.world.entity.ai.goal.SitWhenOrderedToGoal",
            "net.minecraft.entity.ai.goal.SwimGoal" to "net.minecraft.world.entity.ai.goal.FloatGoal",
            "net.minecraft.entity.ai.goal.TargetGoal" to "net.minecraft.world.entity.ai.goal.target.TargetGoal",
            "net.minecraft.entity.ai.goal.TemptGoal" to "net.minecraft.world.entity.ai.goal.TemptGoal",
            "net.minecraft.entity.ai.goal.ToggleableNearestAttackableTargetGoal" to "net.minecraft.world.entity.ai.goal.target.NearestAttackableWitchTargetGoal",
            "net.minecraft.entity.ai.goal.TradeWithPlayerGoal" to "net.minecraft.world.entity.ai.goal.TradeWithPlayerGoal",
            "net.minecraft.entity.ai.goal.TriggerSkeletonTrapGoal" to "net.minecraft.world.entity.animal.horse.SkeletonTrapGoal",
            "net.minecraft.entity.ai.goal.UseItemGoal" to "net.minecraft.world.entity.ai.goal.UseItemGoal",
            "net.minecraft.entity.ai.goal.WaterAvoidingRandomFlyingGoal" to "net.minecraft.world.entity.ai.goal.WaterAvoidingRandomFlyingGoal",
            "net.minecraft.entity.ai.goal.WaterAvoidingRandomWalkingGoal" to "net.minecraft.world.entity.ai.goal.WaterAvoidingRandomStrollGoal",
            "net.minecraft.entity.ai.goal.ZombieAttackGoal" to "net.minecraft.world.entity.ai.goal.ZombieAttackGoal",
        )

        private val MONSTER_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.entity.monster.AbstractIllagerEntity" to "net.minecraft.world.entity.monster.AbstractIllager",
            "net.minecraft.entity.monster.AbstractRaiderEntity" to "net.minecraft.world.entity.raid.Raider",
            "net.minecraft.entity.monster.AbstractSkeletonEntity" to "net.minecraft.world.entity.monster.AbstractSkeleton",
            "net.minecraft.entity.monster.BlazeEntity" to "net.minecraft.world.entity.monster.Blaze",
            "net.minecraft.entity.monster.CaveSpiderEntity" to "net.minecraft.world.entity.monster.CaveSpider",
            "net.minecraft.entity.monster.CreeperEntity" to "net.minecraft.world.entity.monster.Creeper",
            "net.minecraft.entity.monster.DrownedEntity" to "net.minecraft.world.entity.monster.Drowned",
            "net.minecraft.entity.monster.ElderGuardianEntity" to "net.minecraft.world.entity.monster.ElderGuardian",
            "net.minecraft.entity.monster.EndermanEntity" to "net.minecraft.world.entity.monster.EnderMan",
            "net.minecraft.entity.monster.EndermiteEntity" to "net.minecraft.world.entity.monster.Endermite",
            "net.minecraft.entity.monster.EvokerEntity" to "net.minecraft.world.entity.monster.Evoker",
            "net.minecraft.entity.monster.GhastEntity" to "net.minecraft.world.entity.monster.Ghast",
            "net.minecraft.entity.monster.GiantEntity" to "net.minecraft.world.entity.monster.Giant",
            "net.minecraft.entity.monster.GuardianEntity" to "net.minecraft.world.entity.monster.Guardian",
            "net.minecraft.entity.monster.HoglinEntity" to "net.minecraft.world.entity.monster.hoglin.Hoglin",
            "net.minecraft.entity.monster.HoglinTasks" to "net.minecraft.world.entity.monster.hoglin.HoglinAi",
            "net.minecraft.entity.monster.HuskEntity" to "net.minecraft.world.entity.monster.Husk",
            "net.minecraft.entity.monster.IFlinging" to "net.minecraft.world.entity.monster.hoglin.HoglinBase",
            "net.minecraft.entity.monster.IMob" to "net.minecraft.world.entity.monster.Enemy",
            "net.minecraft.entity.monster.IllusionerEntity" to "net.minecraft.world.entity.monster.Illusioner",
            "net.minecraft.entity.monster.MagmaCubeEntity" to "net.minecraft.world.entity.monster.MagmaCube",
            "net.minecraft.entity.monster.PatrollerEntity" to "net.minecraft.world.entity.monster.PatrollingMonster",
            "net.minecraft.entity.monster.PhantomEntity" to "net.minecraft.world.entity.monster.Phantom",
            "net.minecraft.entity.monster.PillagerEntity" to "net.minecraft.world.entity.monster.Pillager",
            "net.minecraft.entity.monster.RavagerEntity" to "net.minecraft.world.entity.monster.Ravager",
            "net.minecraft.entity.monster.ShulkerEntity" to "net.minecraft.world.entity.monster.Shulker",
            "net.minecraft.entity.monster.SilverfishEntity" to "net.minecraft.world.entity.monster.Silverfish",
            "net.minecraft.entity.monster.SkeletonEntity" to "net.minecraft.world.entity.monster.Skeleton",
            "net.minecraft.entity.monster.SlimeEntity" to "net.minecraft.world.entity.monster.Slime",
            "net.minecraft.entity.monster.SpellcastingIllagerEntity" to "net.minecraft.world.entity.monster.SpellcasterIllager",
            "net.minecraft.entity.monster.SpiderEntity" to "net.minecraft.world.entity.monster.Spider",
            "net.minecraft.entity.monster.StrayEntity" to "net.minecraft.world.entity.monster.Stray",
            "net.minecraft.entity.monster.VexEntity" to "net.minecraft.world.entity.monster.Vex",
            "net.minecraft.entity.monster.VindicatorEntity" to "net.minecraft.world.entity.monster.Vindicator",
            "net.minecraft.entity.monster.WitchEntity" to "net.minecraft.world.entity.monster.Witch",
            "net.minecraft.entity.monster.WitherSkeletonEntity" to "net.minecraft.world.entity.monster.WitherSkeleton",
            "net.minecraft.entity.monster.ZoglinEntity" to "net.minecraft.world.entity.monster.Zoglin",
            "net.minecraft.entity.monster.ZombieEntity" to "net.minecraft.world.entity.monster.Zombie",
            "net.minecraft.entity.monster.ZombieVillagerEntity" to "net.minecraft.world.entity.monster.ZombieVillager",
            "net.minecraft.entity.monster.ZombifiedPiglinEntity" to "net.minecraft.world.entity.monster.ZombifiedPiglin",
            "net.minecraft.entity.monster.piglin.AbstractPiglinEntity" to "net.minecraft.world.entity.monster.piglin.AbstractPiglin",
            "net.minecraft.entity.monster.piglin.AdmireItemTask" to "net.minecraft.world.entity.monster.piglin.StartAdmiringItemIfSeen",
            "net.minecraft.entity.monster.piglin.FinishedHuntTask" to "net.minecraft.world.entity.monster.piglin.RememberIfHoglinWasKilled",
            "net.minecraft.entity.monster.piglin.ForgetAdmiredItemTask" to "net.minecraft.world.entity.monster.piglin.StopAdmiringIfItemTooFarAway",
            "net.minecraft.entity.monster.piglin.PiglinAction" to "net.minecraft.world.entity.monster.piglin.PiglinArmPose",
            "net.minecraft.entity.monster.piglin.PiglinBruteBrain" to "net.minecraft.world.entity.monster.piglin.PiglinBruteAi",
            "net.minecraft.entity.monster.piglin.PiglinBruteEntity" to "net.minecraft.world.entity.monster.piglin.PiglinBrute",
            "net.minecraft.entity.monster.piglin.PiglinEntity" to "net.minecraft.world.entity.monster.piglin.Piglin",
            "net.minecraft.entity.monster.piglin.PiglinTasks" to "net.minecraft.world.entity.monster.piglin.PiglinAi",
            "net.minecraft.entity.monster.piglin.StartAdmiringItemTask" to "net.minecraft.world.entity.monster.piglin.StopHoldingItemIfNoLongerAdmiring",
            "net.minecraft.entity.monster.piglin.StartHuntTask" to "net.minecraft.world.entity.monster.piglin.StartHuntingHoglin",
            "net.minecraft.entity.monster.piglin.StopReachingItemTask" to "net.minecraft.world.entity.monster.piglin.StopAdmiringIfTiredOfTryingToReachItem",
        )

        private val PASSIVE_VILLAGER_PLAYER_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.entity.merchant.IMerchant" to "net.minecraft.world.item.trading.Merchant",
            "net.minecraft.entity.merchant.IReputationTracking" to "net.minecraft.world.entity.ReputationEventHandler",
            "net.minecraft.entity.merchant.IReputationType" to "net.minecraft.world.entity.ai.village.ReputationEventType",
            "net.minecraft.entity.merchant.villager.AbstractVillagerEntity" to "net.minecraft.world.entity.npc.AbstractVillager",
            "net.minecraft.entity.merchant.villager.VillagerData" to "net.minecraft.world.entity.npc.VillagerData",
            "net.minecraft.entity.merchant.villager.VillagerEntity" to "net.minecraft.world.entity.npc.Villager",
            "net.minecraft.entity.merchant.villager.VillagerProfession" to "net.minecraft.world.entity.npc.VillagerProfession",
            "net.minecraft.entity.merchant.villager.VillagerTrades" to "net.minecraft.world.entity.npc.VillagerTrades",
            "net.minecraft.entity.merchant.villager.WanderingTraderEntity" to "net.minecraft.world.entity.npc.WanderingTrader",
            "net.minecraft.entity.passive.AmbientEntity" to "net.minecraft.world.entity.ambient.AmbientCreature",
            "net.minecraft.entity.passive.BatEntity" to "net.minecraft.world.entity.ambient.Bat",
            "net.minecraft.entity.passive.BeeEntity" to "net.minecraft.world.entity.animal.Bee",
            "net.minecraft.entity.passive.CatEntity" to "net.minecraft.world.entity.animal.Cat",
            "net.minecraft.entity.passive.ChickenEntity" to "net.minecraft.world.entity.animal.Chicken",
            "net.minecraft.entity.passive.CowEntity" to "net.minecraft.world.entity.animal.Cow",
            "net.minecraft.entity.passive.DolphinEntity" to "net.minecraft.world.entity.animal.Dolphin",
            "net.minecraft.entity.passive.FoxEntity" to "net.minecraft.world.entity.animal.Fox",
            "net.minecraft.entity.passive.GolemEntity" to "net.minecraft.world.entity.animal.AbstractGolem",
            "net.minecraft.entity.passive.IFlyingAnimal" to "net.minecraft.world.entity.animal.FlyingAnimal",
            "net.minecraft.entity.passive.IronGolemEntity" to "net.minecraft.world.entity.animal.IronGolem",
            "net.minecraft.entity.passive.MooshroomEntity" to "net.minecraft.world.entity.animal.MushroomCow",
            "net.minecraft.entity.passive.OcelotEntity" to "net.minecraft.world.entity.animal.Ocelot",
            "net.minecraft.entity.passive.PandaEntity" to "net.minecraft.world.entity.animal.Panda",
            "net.minecraft.entity.passive.ParrotEntity" to "net.minecraft.world.entity.animal.Parrot",
            "net.minecraft.entity.passive.PigEntity" to "net.minecraft.world.entity.animal.Pig",
            "net.minecraft.entity.passive.PolarBearEntity" to "net.minecraft.world.entity.animal.PolarBear",
            "net.minecraft.entity.passive.RabbitEntity" to "net.minecraft.world.entity.animal.Rabbit",
            "net.minecraft.entity.passive.SheepEntity" to "net.minecraft.world.entity.animal.Sheep",
            "net.minecraft.entity.passive.ShoulderRidingEntity" to "net.minecraft.world.entity.animal.ShoulderRidingEntity",
            "net.minecraft.entity.passive.SnowGolemEntity" to "net.minecraft.world.entity.animal.SnowGolem",
            "net.minecraft.entity.passive.SquidEntity" to "net.minecraft.world.entity.animal.Squid",
            "net.minecraft.entity.passive.StriderEntity" to "net.minecraft.world.entity.monster.Strider",
            "net.minecraft.entity.passive.TameableEntity" to "net.minecraft.world.entity.TamableAnimal",
            "net.minecraft.entity.passive.TurtleEntity" to "net.minecraft.world.entity.animal.Turtle",
            "net.minecraft.entity.passive.WaterMobEntity" to "net.minecraft.world.entity.animal.WaterAnimal",
            "net.minecraft.entity.passive.WolfEntity" to "net.minecraft.world.entity.animal.Wolf",
            "net.minecraft.entity.passive.fish.AbstractFishEntity" to "net.minecraft.world.entity.animal.AbstractFish",
            "net.minecraft.entity.passive.fish.AbstractGroupFishEntity" to "net.minecraft.world.entity.animal.AbstractSchoolingFish",
            "net.minecraft.entity.passive.fish.CodEntity" to "net.minecraft.world.entity.animal.Cod",
            "net.minecraft.entity.passive.fish.PufferfishEntity" to "net.minecraft.world.entity.animal.Pufferfish",
            "net.minecraft.entity.passive.fish.SalmonEntity" to "net.minecraft.world.entity.animal.Salmon",
            "net.minecraft.entity.passive.fish.TropicalFishEntity" to "net.minecraft.world.entity.animal.TropicalFish",
            "net.minecraft.entity.passive.horse.AbstractChestedHorseEntity" to "net.minecraft.world.entity.animal.horse.AbstractChestedHorse",
            "net.minecraft.entity.passive.horse.AbstractHorseEntity" to "net.minecraft.world.entity.animal.horse.AbstractHorse",
            "net.minecraft.entity.passive.horse.CoatColors" to "net.minecraft.world.entity.animal.horse.Variant",
            "net.minecraft.entity.passive.horse.CoatTypes" to "net.minecraft.world.entity.animal.horse.Markings",
            "net.minecraft.entity.passive.horse.DonkeyEntity" to "net.minecraft.world.entity.animal.horse.Donkey",
            "net.minecraft.entity.passive.horse.HorseEntity" to "net.minecraft.world.entity.animal.horse.Horse",
            "net.minecraft.entity.passive.horse.LlamaEntity" to "net.minecraft.world.entity.animal.horse.Llama",
            "net.minecraft.entity.passive.horse.MuleEntity" to "net.minecraft.world.entity.animal.horse.Mule",
            "net.minecraft.entity.passive.horse.SkeletonHorseEntity" to "net.minecraft.world.entity.animal.horse.SkeletonHorse",
            "net.minecraft.entity.passive.horse.TraderLlamaEntity" to "net.minecraft.world.entity.animal.horse.TraderLlama",
            "net.minecraft.entity.passive.horse.ZombieHorseEntity" to "net.minecraft.world.entity.animal.horse.ZombieHorse",
            "net.minecraft.entity.player.ChatVisibility" to "net.minecraft.world.entity.player.ChatVisiblity",
            "net.minecraft.entity.player.PlayerAbilities" to "net.minecraft.world.entity.player.Abilities",
            "net.minecraft.entity.player.PlayerModelPart" to "net.minecraft.world.entity.player.PlayerModelPart",
            "net.minecraft.entity.player.SpawnLocationHelper" to "net.minecraft.server.level.PlayerRespawnLogic",
            "net.minecraft.entity.villager.IVillagerDataHolder" to "net.minecraft.world.entity.npc.VillagerDataHolder",
            "net.minecraft.entity.villager.VillagerType" to "net.minecraft.world.entity.npc.VillagerType",
        )

        private val CMD_IMPL_PAIRS: List<Pair<String, String>> = listOf(
            "net.minecraft.command.impl.AdvancementCommand" to "net.minecraft.server.commands.AdvancementCommands",
            "net.minecraft.command.impl.AttributeCommand" to "net.minecraft.server.commands.AttributeCommand",
            "net.minecraft.command.impl.BanCommand" to "net.minecraft.server.commands.BanPlayerCommands",
            "net.minecraft.command.impl.BanIpCommand" to "net.minecraft.server.commands.BanIpCommands",
            "net.minecraft.command.impl.BanListCommand" to "net.minecraft.server.commands.BanListCommands",
            "net.minecraft.command.impl.BossBarCommand" to "net.minecraft.server.commands.BossBarCommands",
            "net.minecraft.command.impl.ClearCommand" to "net.minecraft.server.commands.ClearInventoryCommands",
            "net.minecraft.command.impl.CloneCommand" to "net.minecraft.server.commands.CloneCommands",
            "net.minecraft.command.impl.DataPackCommand" to "net.minecraft.server.commands.DataPackCommand",
            "net.minecraft.command.impl.DeOpCommand" to "net.minecraft.server.commands.DeOpCommands",
            "net.minecraft.command.impl.DebugCommand" to "net.minecraft.server.commands.DebugCommand",
            "net.minecraft.command.impl.DefaultGameModeCommand" to "net.minecraft.server.commands.DefaultGameModeCommands",
            "net.minecraft.command.impl.DifficultyCommand" to "net.minecraft.server.commands.DifficultyCommand",
            "net.minecraft.command.impl.EffectCommand" to "net.minecraft.server.commands.EffectCommands",
            "net.minecraft.command.impl.EnchantCommand" to "net.minecraft.server.commands.EnchantCommand",
            "net.minecraft.command.impl.ExecuteCommand" to "net.minecraft.server.commands.ExecuteCommand",
            "net.minecraft.command.impl.ExperienceCommand" to "net.minecraft.server.commands.ExperienceCommand",
            "net.minecraft.command.impl.FillCommand" to "net.minecraft.server.commands.FillCommand",
            "net.minecraft.command.impl.ForceLoadCommand" to "net.minecraft.server.commands.ForceLoadCommand",
            "net.minecraft.command.impl.FunctionCommand" to "net.minecraft.server.commands.FunctionCommand",
            "net.minecraft.command.impl.GameModeCommand" to "net.minecraft.server.commands.GameModeCommand",
            "net.minecraft.command.impl.GameRuleCommand" to "net.minecraft.server.commands.GameRuleCommand",
            "net.minecraft.command.impl.GiveCommand" to "net.minecraft.server.commands.GiveCommand",
            "net.minecraft.command.impl.HelpCommand" to "net.minecraft.server.commands.HelpCommand",
            "net.minecraft.command.impl.KickCommand" to "net.minecraft.server.commands.KickCommand",
            "net.minecraft.command.impl.KillCommand" to "net.minecraft.server.commands.KillCommand",
            "net.minecraft.command.impl.ListCommand" to "net.minecraft.server.commands.ListPlayersCommand",
            "net.minecraft.command.impl.LocateBiomeCommand" to "net.minecraft.server.commands.LocateBiomeCommand",
            "net.minecraft.command.impl.LocateCommand" to "net.minecraft.server.commands.LocateCommand",
            "net.minecraft.command.impl.LootCommand" to "net.minecraft.server.commands.LootCommand",
            "net.minecraft.command.impl.MeCommand" to "net.minecraft.server.commands.EmoteCommands",
            "net.minecraft.command.impl.MessageCommand" to "net.minecraft.server.commands.MsgCommand",
            "net.minecraft.command.impl.OpCommand" to "net.minecraft.server.commands.OpCommand",
            "net.minecraft.command.impl.PardonCommand" to "net.minecraft.server.commands.PardonCommand",
            "net.minecraft.command.impl.PardonIpCommand" to "net.minecraft.server.commands.PardonIpCommand",
            "net.minecraft.command.impl.ParticleCommand" to "net.minecraft.server.commands.ParticleCommand",
            "net.minecraft.command.impl.PlaySoundCommand" to "net.minecraft.server.commands.PlaySoundCommand",
            "net.minecraft.command.impl.PublishCommand" to "net.minecraft.server.commands.PublishCommand",
            "net.minecraft.command.impl.RecipeCommand" to "net.minecraft.server.commands.RecipeCommand",
            "net.minecraft.command.impl.ReloadCommand" to "net.minecraft.server.commands.ReloadCommand",
            "net.minecraft.command.impl.SaveAllCommand" to "net.minecraft.server.commands.SaveAllCommand",
            "net.minecraft.command.impl.SaveOffCommand" to "net.minecraft.server.commands.SaveOffCommand",
            "net.minecraft.command.impl.SaveOnCommand" to "net.minecraft.server.commands.SaveOnCommand",
            "net.minecraft.command.impl.SayCommand" to "net.minecraft.server.commands.SayCommand",
            "net.minecraft.command.impl.ScheduleCommand" to "net.minecraft.server.commands.ScheduleCommand",
            "net.minecraft.command.impl.ScoreboardCommand" to "net.minecraft.server.commands.ScoreboardCommand",
            "net.minecraft.command.impl.SeedCommand" to "net.minecraft.server.commands.SeedCommand",
            "net.minecraft.command.impl.SetBlockCommand" to "net.minecraft.server.commands.SetBlockCommand",
            "net.minecraft.command.impl.SetIdleTimeoutCommand" to "net.minecraft.server.commands.SetPlayerIdleTimeoutCommand",
            "net.minecraft.command.impl.SetWorldSpawnCommand" to "net.minecraft.server.commands.SetWorldSpawnCommand",
            "net.minecraft.command.impl.SpawnPointCommand" to "net.minecraft.server.commands.SetSpawnCommand",
            "net.minecraft.command.impl.SpectateCommand" to "net.minecraft.server.commands.SpectateCommand",
            "net.minecraft.command.impl.SpreadPlayersCommand" to "net.minecraft.server.commands.SpreadPlayersCommand",
            "net.minecraft.command.impl.StopCommand" to "net.minecraft.server.commands.StopCommand",
            "net.minecraft.command.impl.StopSoundCommand" to "net.minecraft.server.commands.StopSoundCommand",
            "net.minecraft.command.impl.SummonCommand" to "net.minecraft.server.commands.SummonCommand",
            "net.minecraft.command.impl.TagCommand" to "net.minecraft.server.commands.TagCommand",
            "net.minecraft.command.impl.TeamCommand" to "net.minecraft.server.commands.TeamCommand",
            "net.minecraft.command.impl.TeamMsgCommand" to "net.minecraft.server.commands.TeamMsgCommand",
            "net.minecraft.command.impl.TeleportCommand" to "net.minecraft.server.commands.TeleportCommand",
            "net.minecraft.command.impl.TellRawCommand" to "net.minecraft.server.commands.TellRawCommand",
            "net.minecraft.command.impl.TimeCommand" to "net.minecraft.server.commands.TimeCommand",
            "net.minecraft.command.impl.TitleCommand" to "net.minecraft.server.commands.TitleCommand",
            "net.minecraft.command.impl.TriggerCommand" to "net.minecraft.server.commands.TriggerCommand",
            "net.minecraft.command.impl.WeatherCommand" to "net.minecraft.server.commands.WeatherCommand",
            "net.minecraft.command.impl.WhitelistCommand" to "net.minecraft.server.commands.WhitelistCommand",
            "net.minecraft.command.impl.WorldBorderCommand" to "net.minecraft.server.commands.WorldBorderCommand",
        )

        private val ALL_WAVE20_PAIRS: List<Pair<String, String>> =
            ENTITY_CORE_PAIRS +
                AI_PAIRS +
                MONSTER_PAIRS +
                PASSIVE_VILLAGER_PLAYER_PAIRS +
                CMD_IMPL_PAIRS

        private val sdkTempRoot: Path by lazy {
            Files.createTempDirectory("modporter-f1165-w20-eai-contracts-sdk-").also { it.toFile().deleteOnExit() }
        }

        private val syntheticSdkPair: SdkPair by lazy {
            val dir = sdkTempRoot.resolve("sdk").createDirectories()
            val srcSources = ALL_WAVE20_PAIRS.associate { (from, _) ->
                val pkg = from.substringBeforeLast('.')
                val simple = from.substringAfterLast('.')
                from.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }
            val dstSources = ALL_WAVE20_PAIRS.associate { (_, to) ->
                val pkg = to.substringBeforeLast('.')
                val simple = to.substringAfterLast('.')
                to.replace('.', '/') + ".java" to "package $pkg; public class $simple {}"
            }

            val srcJar = compileStubJar(dir.resolve("src-1.16.5"), dir.resolve("forge-1.16.5-w20-eai.jar"), srcSources)
            val dstJar = compileStubJar(dir.resolve("dst-1.18.2"), dir.resolve("forge-1.18.2-w20-eai.jar"), dstSources)
            val lock = dir.resolve("sdk.json")
            lock.writeText(
                """
                {
                  "schema": "modporter.sdk-pair.v1",
                  "route": "forge-1.16.5-to-forge-1.18.2",
                  "source": {"path": "${srcJar.fileName}", "sha256": "${sha256(srcJar)}"},
                  "target": {"path": "${dstJar.fileName}", "sha256": "${sha256(dstJar)}"},
                  "sourceClasspath": [],
                  "targetClasspath": []
                }
                """.trimIndent(),
            )
            val plan = MigrationRoutes.planner.plan(
                PlatformCoordinate("forge", "1.16.5"),
                PlatformCoordinate("forge", "1.18.2"),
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
            assertTrue(ok, "Synthetic Forge 1.16.5/1.18.2 Wave 20 SDK stub compilation failed for $outJar")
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
