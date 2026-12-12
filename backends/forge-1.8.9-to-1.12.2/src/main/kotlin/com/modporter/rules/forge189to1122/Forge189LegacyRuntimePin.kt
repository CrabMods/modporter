package com.modporter.rules.forge189to1122

import com.modporter.dependencies.PinnedPortCandidate
import com.modporter.dependencies.PortCandidateCatalog
import com.modporter.platforms.PlatformCoordinate
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Properties
import java.util.jar.JarFile

/** A caller-supplied dependency pin with genuine native per-artifact attestations. */
internal object Forge189LegacyRuntimePin {
    const val module = "com.modporter:forge1122-legacy-runtime"
    const val coordinate = "$module:1.0.0"
    const val rangedCoordinate = "$module:1.1.0"
    const val blockReadCoordinate = "$module:1.3.0"
    const val rayCoordinate = "$module:1.4.0"
    const val nbtCoordinate = "$module:1.5.0"
    const val hurtCoordinate = "$module:1.6.0"
    const val worldEventCoordinate = "$module:1.7.0"
    const val entityEventCoordinate = "$module:1.8.0"
    const val playerEventCoordinate = "$module:1.9.0"
    const val stackItemTagCoordinate = "$module:1.15.0"
    private const val frozenV115 = "a4baef375c3f2cb1e15df41a9e000fd87cde5526b188d23c0d8a1f32e631a40e"
    private val stackItemTagNative = mapOf(
        "nativeStackItemTagOld" to "e68f352f4aa68c48e6c75bfeddc9446125344ca261e962753a9f17c0a53cffb6",
        "nativeStackItemTagTarget" to "2ddd829084701bcb7e38072c273e9687ba4096d0e65d7a804e2bc97b9884b093",
        "nativeStackItemTagMatrix" to "123963485e8e7467615c576d9c9e46be36c0c9a5e8580a9fb4311a69a7c7769d",
        "nativeStackItemTagGeneratedShared" to "4a2fa63cb8b600450cf0185a4cff5e24d546aa1afd42cbfb819c544a3d4f4759",
        "nativeStackItemTagWrongVersion" to "3c43832c51a9aaeb5901dfe3c2afb008c0e40e5270209fba6b77f3a18ee9e428"
    )
    const val stackTagEqualityCoordinate = "$module:1.14.0"
    private const val frozenV114 = "2e0694d9bffa2c3b86cd677e748337148d53ec2c568199230d849735c87e758f"
    private val stackTagsNative = mapOf(
        "nativeStackTagsOld" to "a1fda9fe5ca41bbfc9e5a9331d61512154ec23bb5aea99b2f3af8d540a375b66",
        "nativeStackTagsTarget" to "63d12b87a151d6a7a5ef12e5ca3fa59573a65ae248eca896b31392ba64998a3d",
        "nativeStackTagsMatrix" to "a5b4cd69a368998920d848a97a114cebc9294f7a7321b3264149569d28bd9606",
        "nativeStackTagsGeneratedShared" to "e895f387fee66248a8ccf81d9400d4552a3ac52ad76284a15493bdfaf6c66de9",
        "nativeStackTagsWrongVersion" to "e3fbf3b5a6528ae1fbbbe976cf11be84bb63203280c6c1b24c66e192b37b7403"
    )
    const val enchantmentLevelCoordinate = "$module:1.13.0"
    private const val frozenV113 = "d7155f8232f23c17fd8a638672d2c4244985e11c2cdcadc84b7b735d319608ae"
    private val enchantmentNative = mapOf(
        "nativeEnchantmentOld" to "c71591c99ef15c52197cc35e08717e496ad0c2948e658660e5d00555b2527272",
        "nativeEnchantmentTarget" to "9bb46b35076b7d5a96ef2ddf7218a27ec5600bb892d7b40fd48a1569049fac1d",
        "nativeEnchantmentSemantic" to "c1644a52f183404d915741af7972e21560b4ac862a68e99652a21983dfae8c93",
        "nativeEnchantmentGeneratedShared" to "ddd1ab23d4e273ed8b2d561462011f35122d97f2a397e215f8ebd1a3c5d7ff3b",
        "nativeEnchantmentWrongVersion" to "802952fe665a37fe311814449c6dbca628b1c03d75096254469ef8904defe2e9"
    )
    const val livingDropsCoordinate = "$module:1.12.0"
    private const val frozenV112 = "7ced486a1ce02adedda1bbe630b14497b0c79b87c2dd2b97c777f3ec991bd681"
    private val livingDropsNative = mapOf(
        "nativeLivingDropsDeclaredListTrace" to "0b7135789e29a83ab556d5bd072ab04410ba1346ae0b7799cd97b8a11ae8f77b",
        "nativeLivingDropsGeneratedLoad" to "ad03f4814bbf9a5aea30444ca910cea3cc5733565b530ada38ee2ed610946061",
        "nativeLivingDropsWrongVersion" to "f9cabeca3177d4cf3dc34c30664f6380a7674705612f3ab095a66404f659def2"
    )
    const val livingAttackCoordinate = "$module:1.11.0"
    private const val frozenV111 = "518ca9c15854ede92388f4b8c1e428e6286465feb6476abcf3d51cdf492fe840"
    private val livingAttackNative = mapOf(
        "nativeLivingAttackDeclaredSlotTrace" to "e23f55346773ed6d1786680f1c2efbb837f9153009a61a6ee0e0d66b473173d2",
        "nativeLivingAttackGeneratedDualLoad" to "489fd22d52c64d8b7cfc55d4dc39a97b030bfd8c0bd1916c74df3e3ef94d4e47",
        "nativeLivingAttackWrongVersion" to "5897d31ef341890dc07f3b28619262b39077f42f9ad24f188675ccc002031a07"
    )
    const val playerCloneCoordinate = "$module:1.10.0"
    private const val frozenV110 = "2d8e60cc6b758e7b26bacdbb1cdc876f5b1b6ff84e7c0d09a4e8db4a5855322b"
    private val playerCloneNative = mapOf(
        "nativePlayerCloneDeclaredSlotTrace" to "e41feace3d3d1c9d46bb2ca3d12195f56659426c31056123d978db47234563a4",
        "nativePlayerCloneGeneratedDualLoad" to "1cb02abd9b1844135e395ce05bf5a698c2335185d37f8f147cc59ba368583906",
        "nativePlayerCloneWrongVersion" to "da79e658e2dddcbf01152e332ff08dff3964bd4580b1576e8cfe1fca8874b075"
    )
    private const val frozenV19 = "85c635f46a58a945e151efe1adbe532dba1ac786ce5614c7947cedc5699cf402"
    private val playerEventNative = mapOf(
        "nativePlayerEventDeclaredSlotTrace" to "fbeda9ead5976efa84be3a0aed71844888e589d5a3d6eca71be275b0dae97349",
        "nativePlayerEventGeneratedDualLoad" to "72059c0df8b299ac90dce51d238220e58955c6a44ee66c964e5dfa4fadf4ce8a",
        "nativePlayerEventWrongVersion" to "16663dd54128aa24cf1a779cb3bae347aa487506911252cc2e31239f64ea0e3e"
    )
    private const val frozenV18 = "5a55d0a4f4307e0bba6d1b3edba26a72553b52a5c04d80492d6e0cbcec6da249"
    private val entityEventNative = mapOf(
        "nativeEntityEventGeneratedDualLoad" to "43556ecfcf8785402e53ea5aa92add91e9c40472ba36c6925360abb69b3885e8",
        "nativeEntityEventWrongVersion" to "68748e3e7b38b3e5692f425df1aabbdd5a99f3c7a0e552b97dec17c4387e6506",
        "nativeEntityEventWrongCapability" to "4db3c068dd58f1cfa9822792522114dc55e6c0e6570856fae00f8fd94d4356f3",
        "nativeOldEntityEventSlotTrace" to "b966c3c3112247be5fe74755dcb6b33096f8f4ddd6f4b3a6e1eeb797e8df469a"
    )
    private const val frozenV17 = "8d9a41687b05902e820c3b90f3797ec1b81c1ceca3f48a70de82138fe058a50c"
    private val worldEventNative = mapOf(
        "nativeWorldEventGeneratedDualLoad" to "a8b57d15d7e3cf31160958d589df7287c04932386b5f86087de0dae9ac33fb7d",
        "nativeWorldEventWrongVersion" to "38f5172f34ee887c7dce7cb3e6839f5397c67bb999d5d9910df8ffb32fc63b34",
        "nativeWorldEventWrongCapability" to "a9e808fa8807174c839212c7164721ddcbea7a9d09c81c49b44a0b59ecbffad2",
        "nativeOldWorldEventSlotTrace" to "33c0517dc6249ed25cb2ede353f7bfc542d799ed961872440b67dd132cc6aa82"
    )
    private const val frozenV16 = "2a3feadcdf471b93e95e76056a5a6a761cdad96485e526cc26c45a97e3d8c400"
    private val hurtNative = mapOf(
        "nativeHurtDualLoad" to "a6a7ad311489b19baad65799e2ef638f25c9c5e591880135578810dc801fd29e",
        "nativeHurtGeneratedNestedDualLoad" to "69ef92cc57ff975e6783ace859b8cfcb629bddb2a13c59800099d5e7f49b0be3",
        "nativeHurtWrongVersion" to "12459b4284bb66843ae8ff8d44acde5735f060e912968d4373b6977eee4161d5",
        "nativeHurtWrongCapability" to "4c9175294904069d8554e0015f3f3e415b8ec075e298bfb6da2e1e160d8b390e",
        "nativeOldHurtSlotTrace" to "1b4cb68b50d67ce1f1e2a65b1794b2b9bf80da81aa93005bd8f5556acd6828b9"
    )
    private const val mixedNative = "f9ff1f671f64093ad50275f65e5f6daed5335111cd1c12d4d6b5a6318dcccb05"
    private const val mixedWrongVersion = "770eea06dadbd75590181448b8d5115206ade15d19bcf865acb8610b52a0f66f"

    private val cohabV18Native = mapOf(
        "nativeV18FourWayCohabitation" to "932e6901f453bdd56aebde0891d88229d67ccb7ecd3085a39f3158c95d206673",
        "nativeV18V17MixedRejection" to "c22f5dde76b353abb3dad09ac2db9b3c81bcf2f2b1d13043d45da0ecb9255414"
    )

    fun verifyNbtOnV115(pin: PinnedPortCandidate) {
        require(pin.entry.coordinate == stackItemTagCoordinate && pin.entry.sha256.equals(frozenV115, ignoreCase = true)) {
            "The legacy NBT co-install profile requires the exact 1.15.0 artifact"
        }
        pin.verify()
        val receipt=Properties()
        Files.newInputStream(pin.receipt).use(receipt::load)
        require(receipt.getProperty("runtimeSha256")==frozenV115 &&
            receipt.getProperty("nbtPredicateAbi")==ForgeTypedLegacyNbtRuntime.abi &&
            receipt.getProperty("nativeNbtV115MixedLoad")=="f2f049a8ab97d4b54a59d3dc591cb80793c44d053247f989d8d8aee1d19a4f42" &&
            receipt.getProperty("nativeNbtV115ConflictingVersion")=="59f98351689e9417a7d97c894317148761832cd6dc30ad8ab4c65c3c521dfe40") {
            "Pinned 1.15.0 artifact lacks the exact NBT predicate mixed-load capability receipts"
        }
    }

    fun verifyEnchantmentOnV115(pin: PinnedPortCandidate) {
        require(pin.entry.coordinate == stackItemTagCoordinate && pin.entry.sha256.equals(frozenV115, ignoreCase = true)) {
            "The enchantment-level co-install profile requires the exact 1.15.0 artifact"
        }
        pin.verify()
        val receipt=Properties()
        Files.newInputStream(pin.receipt).use(receipt::load)
        require(receipt.getProperty("runtimeSha256")==frozenV115 &&
            receipt.getProperty("enchantmentLevelAbi")==ForgeTypedLegacyEnchantmentRuntime.abi &&
            receipt.getProperty("nativeEnchantmentV115MixedLoad")=="d1b5191500b4a763d30a5c86d1bdef0908d8b09caae673b62bfe2789687386b8" &&
            receipt.getProperty("nativeEnchantmentV115ConflictingVersion")=="3b771b6fd4cdfa2250f0d98d8bfc6eec89727ddbdd795eeb98164c47cb00e5e5") {
            "Pinned 1.15.0 artifact lacks the exact enchantment-level mixed-load capability receipts"
        }
    }

    fun verifyStackTagsOnV115(pin: PinnedPortCandidate) {
        require(pin.entry.coordinate == stackItemTagCoordinate && pin.entry.sha256.equals(frozenV115, ignoreCase = true)) {
            "The tag-only co-install profile requires the exact 1.15.0 artifact"
        }
        pin.verify()
        val receipt=Properties()
        Files.newInputStream(pin.receipt).use(receipt::load)
        require(receipt.getProperty("runtimeSha256")==frozenV115 &&
            receipt.getProperty("stackTagEqualityAbi")==ForgeTypedLegacyStackTagEqualityRuntime.abi &&
            receipt.getProperty("nativeStackItemTagMixedLoad")=="6a666a679b5aa9844ac2be9452ce5a8dabc279f6acba61d7477ec0854e89ebb8" &&
            receipt.getProperty("nativeStackItemTagMixedConflictingVersion")=="fe281e17ccfe207627b8f25a305708ccb88f2c7d0678537f3c8fe1e5969eebe5") {
            "Pinned 1.15.0 artifact lacks the exact tag-only and joint mixed-load capability receipts"
        }
    }

    fun verifyV112Cohabitation(pin: PinnedPortCandidate) {
        require(pin.entry.coordinate == livingDropsCoordinate && pin.entry.sha256.equals(frozenV112, ignoreCase = true)) {
            "The 1.12.0 co-install profile requires the exact 1.12.0 runtime artifact"
        }
        pin.verify()
        val receipt=Properties()
        Files.newInputStream(pin.receipt).use(receipt::load)
        require(receipt.getProperty("runtimeSha256")==frozenV112 &&
            receipt.getProperty("playerCloneAbi")==ForgeTypedLegacyPlayerCloneRuntime.abi &&
            receipt.getProperty("livingAttackAbi")==ForgeTypedLegacyLivingAttackRuntime.abi &&
            livingDropsNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
            "Pinned 1.12.0 runtime lacks the exact clone, attack and drops co-install capabilities and native receipts"
        }
    }

    private val attackCloneMixedNative = mapOf(
        "nativeLivingAttackCloneMixedLoad" to "8f4a052f655b8b4696ee5a2b0e54fdcd75e41e9f576c13a9398168dc26444bc9",
        "nativeLivingAttackCloneConflictingVersion" to "d652e63057934f47c36799150fdac325e96eb046cdba20735af85da8121fbaca"
    )

    fun verifyCloneOnV111(pin: PinnedPortCandidate) {
        require(pin.entry.coordinate == livingAttackCoordinate && pin.entry.sha256.equals(frozenV111, ignoreCase = true)) {
            "The Clone co-install route requires the exact 1.11.0 runtime artifact"
        }
        pin.verify()
        val receipt=Properties()
        Files.newInputStream(pin.receipt).use(receipt::load)
        require(receipt.getProperty("runtimeSha256")==frozenV111 &&
            receipt.getProperty("playerCloneAbi")==ForgeTypedLegacyPlayerCloneRuntime.abi &&
            attackCloneMixedNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
            "Pinned 1.11.0 runtime lacks the exact living attack and player clone mixed load and conflicting-version receipts"
        }
    }

    fun verifyV18Cohabitation(pin: PinnedPortCandidate) {
        require(pin.entry.coordinate == entityEventCoordinate && pin.entry.sha256.equals(frozenV18, ignoreCase = true)) {
            "The v1.8 co-install route requires the exact 1.8.0 runtime artifact"
        }
        pin.verify()
        val receipt=Properties()
        Files.newInputStream(pin.receipt).use(receipt::load)
        require(receipt.getProperty("runtimeSha256")==frozenV18 &&
            cohabV18Native.all { (key,digest) -> receipt.getProperty(key)==digest }) {
            "Pinned 1.8.0 runtime lacks the exact four-capability co-install and conflicting-version receipts"
        }
    }

    fun verifyMixedNbt(pin: PinnedPortCandidate) {
        require(pin.entry.coordinate == hurtCoordinate && pin.entry.sha256.equals(frozenV16, ignoreCase = true)) {
            "The NBT co-install profile requires the exact 1.6.0 runtime artifact"
        }
        pin.verify()
        val receipt = Properties()
        Files.newInputStream(pin.receipt).use(receipt::load)
        require(receipt.getProperty("runtimeSha256") == frozenV16 &&
            receipt.getProperty("nbtAbi") == ForgeTypedLegacyNbtRuntime.abi &&
            receipt.getProperty("nativeNbtHurtGeneratedNestedLoad") == mixedNative &&
            receipt.getProperty("nativeNbtHurtConflictingVersion") == mixedWrongVersion) {
            "Pinned 1.6.0 runtime lacks the exact mixed NBT and hurt co-install receipts"
        }
    }

    private const val frozenV15 = "9e44e47e41ce75080589947a835d5bb38823751cbd6c5523d4072002f0d9d1a0"
    private val nbtNative = mapOf(
        "nativeNbtDualLoad" to "f89c21c04d027102c235789592bcbd1fc2105a3e9ba394f3eede759699b85a10",
        "nativeNbtGeneratedNestedDualLoad" to "658a2f67e1e414100f946573059330bb0413d02f79286278c6545fdf58fe2d7b",
        "nativeNbtWrongVersion" to "d0bc4ee49d27ca6e998849ad6558a8ad67577ce06803b4b7fd5f46e125ca36c6",
        "nativeNbtWrongCapability" to "2cc390a690b784562ea4ea080cc2be04cba063f2c7adbbad1a0629ec04bb92fd",
        "nativeOldNbtDispatchOrder" to "2bd7ecd51c9f9696a7a5f20cafb5f1b7cda7978d0465bd910707647da2f6f043"
    )
    private const val rayTraceSha256 = "ff878778ff7195806d95593a3b6124e3356f43447219863e51f1c7577ea0aff0"
    private const val frozenV14 = "eef9de2da647f628f2428193382549dadb7378053a8611cc1b8313ba5ccf0785"
    private const val blockReadTrace = "986684c05f507d395e55200ea76db2f8f331a6ddebe323de5c73f8a1c938c81f"
    private const val frozenV12 = "ce011a94481322ed7da11bef9bb22cfef262827a873ed08649142d57711f50a3"
    private const val frozenV13 = "44c6022041191a3aa963a0b7d4048ee3aac4493678a7a74f656c46e7489708ee"
    private val inheritedV12 = mapOf(
        "LegacyRuntimeAbi.class" to "9f14d907f7f706812203809d5c77e734b34dbb11383e6f205ebeb20a96684cc7",
        "LegacyWorldDifficulty.class" to "6db29fbc00bdce9ba510b7b295cbebe2dd7cb491f58d09c34711bb34dd5a85b2",
        "ai/LegacyRangedAttackGoal.class" to "6da0bff6e21d6f6723965410a9ef5141ff2fecc1f0c8fa3c4eaba9556ac09159",
        "ai/LegacyRangedAttackMob.class" to "93d0bdf68f13527d259072d584f1ebbfda0057c000403b98abc410f42d466f5b",
        "LegacyMeleeRuntimeAbi.class" to "ebd2e2b0fc1efed9016621d587247c339fee25572de008a5f41043ce49df8967",
        "ai/LegacyMeleeSwing.class" to "f717a6262c327b77d030a8bbd3a4238fc1c7ecc89419bb5ea90d90d19bf8e5e0",
        "ai/LegacyMeleeSwing\$1.class" to "96243695da3652c7620afd2362063bbf952205ce06ea410f976b83e7cd5af7ff",
        "ai/LegacyMeleeAttackGoal.class" to "4539795d90d39e08b0c870f5f7d6f05728d212e459c738e7f413e2966233770d"
    )
    private val inheritedV13BlockRead = mapOf(
        "LegacyWorldBlockState.class" to "a2b423b2f64050610cd3312dc5a131cf6f7fe5a5c3792c827490023661da8f28",
        "LegacyWorldBlockState\$1.class" to "8ca27ed2254f00785e0be768457b10df96ddf535a24e84677d3a1e94eba84838"
    )
    const val meleeCoordinate = "$module:1.2.0"
    const val meleeAbi = "forge1122-legacy-melee-task/1"
    private const val meleeTraceSha256 = "fc3975d4afc3ec29877524fbef0a1d6019282591dd54ea07296111c438d8d067"
    const val abi = "forge1122-legacy-world-difficulty/1"
    const val rangedAbi = "forge1122-legacy-ranged-task/1"
    private const val rangedTraceSha256 = "ccdaecc7d72ee3b8e5518e8c8b3f0d18ef0e637138544bbf13a24c581098256b"
    private const val pkg = "com/modporter/runtime/forge1122/legacy/"
    private val receipts = listOf("nativeCompatibleDualLoad", "nativeRequiredVersionRejection",
        "nativeWrongCapabilityRejection", "nativeReobfHelperInvocation")
    private val classes = listOf("LegacyRuntimeAbi", "LegacyRuntimeMod", "LegacyWorldDifficulty")

    data class Profile(val version: String, val ranged: Boolean, val melee: Boolean = false, val blockRead: Boolean = false,
                       val ray: Boolean = false, val nbt: Boolean = false, val hurt: Boolean = false, val worldEvent: Boolean = false, val entityEvent: Boolean = false, val playerEvent: Boolean = false, val playerClone: Boolean = false, val livingAttack: Boolean = false, val livingDrops: Boolean = false, val enchantmentLevel: Boolean = false, val stackTagEquality: Boolean = false, val stackItemTagComparison: Boolean = false) {
        val artifactName: String get() = "forge1122-legacy-runtime-$version.jar"
    }
    val nativeEventSlots = Profile(ForgeNativeEventSlots.version, false)
    val nativeEventStackSlots = Profile(ForgeNativeEventSlots.stackVersion, false)
    val nativeCountSlot = Profile(ForgeTypedStackCountPass.version, false)
    val nativeDecorationSlots = Profile(ForgeTypedDecorationSlots.version, false)
    val difficultyOnly = Profile("1.0.0", false)
    val difficultyAndRanged = Profile("1.1.0", true)

    val difficultyRangedAndMelee = Profile("1.2.0", true, true)

    val difficultyRangedMeleeAndBlockRead = Profile("1.3.0",true,true,true)

    val difficultyRangedMeleeBlockReadAndRay = Profile("1.4.0", true, true, true, true)

    val legacyNbt = Profile("1.5.0",false,nbt=true)

    val legacyHurt = Profile("1.6.0",false,hurt=true)

    val legacyWorldEvent = Profile("1.7.0",false,worldEvent=true)

    val legacyEntityEvent = Profile("1.8.0",false,entityEvent=true)

    val legacyPlayerEvent = Profile("1.9.0",false,playerEvent=true)

    val legacyStackItemTag = Profile("1.15.0",false,livingDrops=true,enchantmentLevel=true,stackTagEquality=true,stackItemTagComparison=true)

    val legacyStackTagEquality = Profile("1.14.0",false,livingDrops=true,enchantmentLevel=true,stackTagEquality=true)

    val legacyEnchantmentLevel = Profile("1.13.0",false,livingDrops=true,enchantmentLevel=true)

    val legacyLivingDrops = Profile("1.12.0",false,livingDrops=true)

    val legacyLivingAttack = Profile("1.11.0",false,livingAttack=true)

    val legacyPlayerClone = Profile("1.10.0",false,playerClone=true)

    fun profileFor(gav: String): Profile? = when (gav) {
        ForgeNativeEventSlots.coordinate -> nativeEventSlots
        ForgeNativeEventSlots.stackCoordinate -> nativeEventStackSlots
        ForgeTypedStackCountPass.coordinate -> nativeCountSlot
        ForgeTypedDecorationSlots.coordinate -> nativeDecorationSlots
        coordinate -> difficultyOnly
        rangedCoordinate -> difficultyAndRanged
        meleeCoordinate -> difficultyRangedAndMelee
        blockReadCoordinate -> difficultyRangedMeleeAndBlockRead
        rayCoordinate -> difficultyRangedMeleeBlockReadAndRay
        nbtCoordinate -> legacyNbt
        hurtCoordinate -> legacyHurt
        worldEventCoordinate -> legacyWorldEvent
        entityEventCoordinate -> legacyEntityEvent
        playerEventCoordinate -> legacyPlayerEvent
        stackItemTagCoordinate -> legacyStackItemTag
        stackTagEqualityCoordinate -> legacyStackTagEquality
        enchantmentLevelCoordinate -> legacyEnchantmentLevel
        livingDropsCoordinate -> legacyLivingDrops
        livingAttackCoordinate -> legacyLivingAttack
        playerCloneCoordinate -> legacyPlayerClone
        else -> null
    }

    fun resolve(catalog: PortCandidateCatalog, target: PlatformCoordinate): PinnedPortCandidate? {
        val pin = catalog.find(module, target) ?: return null
        val profile = profileFor(pin.entry.coordinate)
        require(target.toString() == "forge@1.12.2" && profile != null) {
            "Incompatible Forge legacy runtime coordinate: ${pin.entry.coordinate}"
        }
        if (profile == nativeCountSlot) {
            ForgeNativeEventSlots.verifyCount(pin)
            return pin
        }
        if (profile == nativeDecorationSlots) {
            ForgeNativeEventSlots.verifyDecoration(pin)
            return pin
        }
        if (profile == nativeEventSlots || profile == nativeEventStackSlots) {
            val capability = if (profile == nativeEventSlots) ForgeTypedLegacyNbtRuntime.Capability.NATIVE_EVENTS
                else ForgeTypedLegacyNbtRuntime.Capability.NATIVE_EVENT_STACK
            ForgeNativeEventSlots.verify(pin, capability)
            return pin
        }
        require(pin.entry.packagePrefixes == listOf(pkg.replace('/', '.'))) {
            "Forge legacy runtime pin has ambiguous source package ownership"
        }
        if (profile.stackItemTagComparison) {
            require(pin.entry.sha256.equals(frozenV115, ignoreCase = true)) {
                "Forge legacy stack item/tag runtime is not the audited 1.15.0 artifact pin"
            }
            pin.verify()
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it,profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV115 &&
                receipt.getProperty("stackItemTagAbi")==ForgeTypedLegacyStackItemTagRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV114Sha256")==frozenV114 &&
                stackItemTagNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned stack item/tag runtime lacks the exact old and target raw comparison receipts"
            }
            return pin
        }
        if (profile.stackTagEquality) {
            require(pin.entry.sha256.equals(frozenV114, ignoreCase = true)) {
                "Forge legacy stack tag equality runtime is not the audited 1.14.0 artifact pin"
            }
            pin.verify()
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it,profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV114 &&
                receipt.getProperty("stackTagEqualityAbi")==ForgeTypedLegacyStackTagEqualityRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV113Sha256")==frozenV113 &&
                stackTagsNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned stack tag equality runtime lacks the exact old and target tag comparison evidence"
            }
            return pin
        }
        if (profile.enchantmentLevel) {
            require(pin.entry.sha256.equals(frozenV113, ignoreCase = true)) {
                "Forge legacy enchantment level runtime artifact is not the audited SHA-256 pin"
            }
            pin.verify()
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it,profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV113 &&
                receipt.getProperty("enchantmentLevelAbi")==ForgeTypedLegacyEnchantmentRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV112Sha256")==frozenV112 &&
                enchantmentNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned enchantment level runtime lacks the exact old/target raw tag-list traces"
            }
            return pin
        }
        if (profile.livingDrops) {
            require(pin.entry.sha256.equals(frozenV112, ignoreCase = true)) {
                "Forge legacy living drops runtime artifact is not the audited SHA-256 pin"
            }
            pin.verify()
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it,profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV112 &&
                receipt.getProperty("livingDropsAbi")==ForgeTypedLegacyLivingDropsRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV111Sha256")==frozenV111 &&
                livingDropsNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned living drops runtime lacks exact native list, dispatch and refusal receipts"
            }
            return pin
        }
        if (profile.livingAttack) {
            require(pin.entry.sha256.equals(frozenV111, ignoreCase = true)) {
                "Forge legacy living attack runtime artifact is not the audited SHA-256 pin"
            }
            pin.verify()
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it,profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV111 &&
                receipt.getProperty("livingAttackAbi")==ForgeTypedLegacyLivingAttackRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV110Sha256")==frozenV110 &&
                livingAttackNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned living attack runtime lacks exact native dispatch, slot and refusal receipts"
            }
            return pin
        }
        if (profile.playerClone) {
            require(pin.entry.sha256.equals(frozenV110, ignoreCase = true)) {
                "Forge legacy player clone runtime artifact is not the audited SHA-256 pin"
            }
            pin.verify()
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it,profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV110 &&
                receipt.getProperty("playerCloneAbi")==ForgeTypedLegacyPlayerCloneRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV19Sha256")==frozenV19 &&
                playerCloneNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned player clone runtime lacks exact native dispatch, slot and refusal receipts"
            }
            return pin
        }
        if (profile.playerEvent) {
            require(pin.entry.sha256.equals(frozenV19, ignoreCase = true)) {
                "Forge legacy player event runtime artifact is not the audited SHA-256 pin"
            }
            pin.verify()
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it,profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV19 &&
                receipt.getProperty("playerEventAbi")==ForgeTypedLegacyPlayerEventRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV18Sha256")==frozenV18 &&
                playerEventNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned player event runtime lacks exact native dispatch, slot and refusal receipts"
            }
            return pin
        }
        if (profile.entityEvent) {
            require(pin.entry.sha256.equals(frozenV18, ignoreCase = true)) {
                "Forge legacy entity event runtime artifact is not the audited SHA-256 pin"
            }
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it,profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV18 &&
                receipt.getProperty("entityEventAbi")==ForgeTypedLegacyEntityEventRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV17Sha256")==frozenV17 &&
                entityEventNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned entity event runtime lacks exact native dispatch, slot and refusal receipts"
            }
            return pin
        }
        if (profile.worldEvent) {
            require(pin.entry.sha256.equals(frozenV17, ignoreCase = true)) {
                "Forge legacy world event runtime artifact is not the audited SHA-256 pin"
            }
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it,profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV17 &&
                receipt.getProperty("worldEventAbi")==ForgeTypedLegacyWorldEventRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV16Sha256")==frozenV16 &&
                worldEventNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned world event runtime lacks exact native lifecycle, slot and refusal receipts"
            }
            return pin
        }
        if (profile.hurt) {
            require(pin.entry.sha256.equals(frozenV16, ignoreCase = true)) {
                "Forge legacy hurt runtime artifact is not the audited SHA-256 pin"
            }
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it, profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV16 &&
                receipt.getProperty("hurtAbi")==ForgeTypedLegacyHurtRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV15Sha256")==frozenV15 &&
                hurtNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned hurt runtime lacks exact native identity, field-slot and refusal receipts"
            }
            return pin
        }
        if (profile.nbt) {
            require(pin.entry.sha256.equals(frozenV15, ignoreCase = true)) {
                "Forge legacy NBT runtime artifact is not the audited SHA-256 pin"
            }
            JarFile(pin.artifact.toFile()).use { requireCanonicalArchive(it, profile) }
            val receipt=Properties()
            Files.newInputStream(pin.receipt).use(receipt::load)
            require(receipt.getProperty("runtimeSha256")==frozenV15 &&
                receipt.getProperty("nbtAbi")==ForgeTypedLegacyNbtRuntime.abi &&
                receipt.getProperty("inheritedLegacyRuntimeV14Sha256")==frozenV14 &&
                nbtNative.all { (key,digest) -> receipt.getProperty(key)==digest }) {
                "Pinned NBT runtime lacks the exact native identity, virtual dispatch and refusal receipts"
            }
            return pin
        }
        // PortCandidateCatalog.find already verified that the actual JAR hashes to the
        // catalog value. The new profiles additionally bind that value to this audited
        // artifact, independently of anything supplied in the catalog or receipt.
        if (profile.melee) {
            val auditedArtifact = when {
                profile.ray -> frozenV14
                profile.blockRead -> frozenV13
                else -> frozenV12
            }
            require(pin.entry.sha256.equals(auditedArtifact, ignoreCase = true)) {
                "Forge legacy runtime ${profile.version} artifact is not the audited SHA-256 pin"
            }
        }
        JarFile(pin.artifact.toFile()).use { jar ->
            val expectedClasses = classes +
                (if (profile.ranged) listOf("ai/LegacyRangedAttackMob", "ai/LegacyRangedAttackGoal") else emptyList()) +
                (if (profile.melee) listOf("LegacyMeleeRuntimeAbi", "ai/LegacyMeleeAttackGoal", "ai/LegacyMeleeSwing") else emptyList()) +
                (if (profile.blockRead) listOf("LegacyWorldBlockState", "LegacyWorldBlockState\$1") else emptyList()) +
                (if (profile.ray) listOf("LegacyWorldRayTrace", "LegacyWorldRayTrace\$1") else emptyList())
            require(jar.manifest?.mainAttributes?.getValue("Maven-Artifact") == pin.entry.coordinate &&
                expectedClasses.all { jar.getJarEntry(pkg + it + ".class") != null }) {
                "Forge legacy runtime pin lacks canonical manifest or reobfuscated runtime closure"
            }
            if (profile.melee) requireCanonicalArchive(jar, profile)
            if (profile.blockRead) {
                val inherited = if (profile.ray) inheritedV12 + inheritedV13BlockRead else inheritedV12
                require(inherited.all { (classFile,sha) ->
                    val entry=jar.getJarEntry(pkg+classFile) ?: return@all false
                    val raw=jar.getInputStream(entry).use { it.readBytes() }
                    val actual=MessageDigest.getInstance("SHA-256").digest(raw).joinToString("") { "%02x".format(it.toInt() and 255) }
                    actual==sha
                }) { "Forge ${profile.version} runtime cannot reuse earlier receipts for modified inherited classes" }
            }
        }
        val p = Properties()
        Files.newInputStream(pin.receipt).use(p::load)
        require(p.getProperty("runtimeAbi") == abi &&
            p.getProperty("runtimeSha256").equals(pin.entry.sha256, ignoreCase = true) &&
            receipts.all { p.getProperty(it)?.matches(Regex("[a-f0-9]{64}")) == true }) {
            "Forge legacy runtime validation does not attest this artifact and the exact required native gates"
        }
        if (profile.ranged) {
            require(p.getProperty("rangedAbi") == rangedAbi &&
                p.getProperty("rangedTraceSha256") == rangedTraceSha256 &&
                p.getProperty("nativeMixedVersionRejection")?.matches(Regex("[a-f0-9]{64}")) == true &&
                p.getProperty("nativeRangedTaskInvocation")?.matches(Regex("[a-f0-9]{64}")) == true) {
                "Forge 1.12.2 runtime 1.1.0 shared artifact receipt lacks the verified ranged behavior and exact version conflict gates"
            }
        }
        if (profile.melee) {
            val meleeReceipts = listOf("nativeMeleeLifecycleInvocation", "nativeMeleeCompatibleDualLoad",
                "nativeMeleeIncompatibleVersionRejection", "nativeMeleeWrongTokenRejection", "nativeMeleeUnsupportedDomainRejection")
            require(p.getProperty("meleeAbi") == meleeAbi && p.getProperty("meleeTraceSha256") == meleeTraceSha256 &&
                meleeReceipts.all { p.getProperty(it)?.matches(Regex("[a-f0-9]{64}")) == true }) {
                "Forge 1.12.2 runtime 1.2.0 shared artifact receipt lacks exact melee callback/lifecycle and native rejection evidence"
            }
        }
        if (profile.blockRead) {
            val keys = listOf("nativeBlockReadLifecycleInvocation","nativeBlockReadCompatibleDualLoad",
                "nativeBlockReadIncompatibleVersionRejection","nativeBlockReadWrongTokenRejection","nativeBlockReadUnsupportedDomainRejection")
            require(p.getProperty("blockReadAbi")==ForgeLegacyWorldBlockReadClosurePass.abi &&
                p.getProperty("blockReadTraceSha256")==blockReadTrace &&
                p.getProperty("inheritedLegacyRuntimeV12Sha256")==frozenV12 &&
                keys.all { p.getProperty(it)?.matches(Regex("[a-f0-9]{64}")) == true }) {
                "Forge 1.12.2 runtime 1.3.0 receipt lacks native boundary, retained class provenance or refusal evidence"
            }
        }
        if (profile.ray) {
            val keys = listOf("nativeRayStockPosNegativeLifecycle", "nativeRayCompatibleDualLoad",
                "nativeRayIncompatibleVersionRejection", "nativeRayWrongTokenRejection",
                "nativeRayUnsupportedFlagsRejection", "nativeRayWorldOverrideRejection")
            require(p.getProperty("rayAbi") == ForgeLegacyWorldRayClosurePass.abi &&
                p.getProperty("rayTraceSha256") == rayTraceSha256 &&
                p.getProperty("inheritedLegacyRuntimeV13Sha256") == frozenV13 &&
                keys.all { p.getProperty(it)?.matches(Regex("[a-f0-9]{64}")) == true }) {
                "Forge 1.12.2 runtime 1.4.0 receipt lacks exact stock ray, retained v1.3 classes or refusal evidence"
            }
        }
        return pin
    }

    internal fun requireCanonicalArchive(jar: JarFile, profile: Profile) {
        require(profile == difficultyRangedAndMelee || profile == difficultyRangedMeleeAndBlockRead ||
            profile == difficultyRangedMeleeBlockReadAndRay || profile == legacyNbt || profile == legacyHurt || profile == legacyWorldEvent || profile == legacyEntityEvent || profile == legacyPlayerEvent || profile == legacyPlayerClone || profile == legacyLivingAttack || profile == legacyLivingDrops || profile == legacyEnchantmentLevel || profile == legacyStackTagEquality || profile == legacyStackItemTag)
        val gav = "$module:${profile.version}"
        val closure = classes + listOf("ai/LegacyRangedAttackMob", "ai/LegacyRangedAttackGoal",
            "LegacyMeleeRuntimeAbi", "ai/LegacyMeleeAttackGoal", "ai/LegacyMeleeSwing", "ai/LegacyMeleeSwing\$1") +
            (if (profile.blockRead || profile.nbt || profile.hurt || profile.worldEvent || profile.entityEvent || profile.playerEvent || profile.playerClone || profile.livingAttack || profile.livingDrops) listOf("LegacyWorldBlockState", "LegacyWorldBlockState\$1") else emptyList()) +
            (if (profile.ray || profile.nbt || profile.hurt || profile.worldEvent || profile.entityEvent || profile.playerEvent || profile.playerClone || profile.livingAttack || profile.livingDrops) listOf("LegacyWorldRayTrace", "LegacyWorldRayTrace\$1") else emptyList()) +
            (if (profile.nbt || profile.hurt || profile.worldEvent || profile.entityEvent || profile.playerEvent || profile.playerClone || profile.livingAttack || profile.livingDrops) listOf("LegacyNbtPredicate") else emptyList()) +
            (if (profile.hurt || profile.worldEvent || profile.entityEvent || profile.playerEvent || profile.playerClone || profile.livingAttack || profile.livingDrops) listOf("LegacyHurtAmount") else emptyList()) +
            (if (profile.worldEvent || profile.entityEvent || profile.playerEvent || profile.playerClone || profile.livingAttack || profile.livingDrops) listOf("LegacyWorldEventSlot") else emptyList()) +
            (if (profile.entityEvent || profile.playerEvent || profile.playerClone || profile.livingAttack || profile.livingDrops) listOf("LegacyEntityEventSlots") else emptyList()) +
            (if (profile.playerEvent || profile.playerClone || profile.livingAttack || profile.livingDrops) listOf("LegacyPlayerEventSlot") else emptyList()) +
            (if (profile.playerClone || profile.livingAttack || profile.livingDrops) listOf("LegacyPlayerCloneSlot") else emptyList()) +
            (if (profile.livingAttack || profile.livingDrops) listOf("LegacyLivingAttackSlots") else emptyList()) +
            (if (profile.livingDrops) listOf("LegacyLivingDropsSlot") else emptyList()) +
            (if (profile.enchantmentLevel) listOf("LegacyEnchantmentLevel") else emptyList()) +
            (if (profile.stackTagEquality) listOf("LegacyStackTagEquality") else emptyList()) +
            (if (profile.stackItemTagComparison) listOf("LegacyStackItemTagComparison") else emptyList())
        val classEntries = closure.map { "$pkg$it.class" }
        val expected = (classEntries + "META-INF/MANIFEST.MF").toSet()
        val observed = jar.entries().asSequence().map { it.name }.toList()
        require(observed.size == expected.size && observed.toSet() == expected) {
            "Forge legacy runtime ${profile.version} contains a non-canonical archive entry"
        }
        val manifest = "Manifest-Version: 1.0\r\nMaven-Artifact: $gav\r\n\r\n".toByteArray(Charsets.US_ASCII)
        val actual = jar.getInputStream(jar.getJarEntry("META-INF/MANIFEST.MF")).use { it.readNBytes(manifest.size + 1) }
        require(actual.contentEquals(manifest)) {
            "Forge legacy runtime ${profile.version} has a non-canonical manifest or external Class-Path"
        }
    }
}
