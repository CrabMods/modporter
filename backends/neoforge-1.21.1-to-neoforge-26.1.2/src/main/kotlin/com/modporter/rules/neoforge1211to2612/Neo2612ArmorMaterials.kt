package com.modporter.rules.neoforge1211to2612

import com.github.javaparser.StaticJavaParser
import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.*
import com.github.javaparser.ast.expr.*
import com.github.javaparser.ast.stmt.*
import com.github.javaparser.ast.type.ArrayType
import com.github.javaparser.ast.type.ClassOrInterfaceType
import com.github.javaparser.ast.type.Type
import com.github.javaparser.ast.type.WildcardType
import com.github.javaparser.resolution.TypeSolver
import com.github.javaparser.symbolsolver.javaparsermodel.JavaParserFactory
import com.modporter.core.pipeline.ReportNote
import kotlinx.serialization.json.*
import java.nio.file.Path
import java.security.MessageDigest
import java.util.IdentityHashMap
import kotlin.io.path.*

/** Equipment assets planned by the API pass (Neo2612ArmorMaterials) and written by the resources pass. */
class Neo2612EquipmentAssets {
    data class Output(val file: Path, val bytes: ByteArray, val description: String)
    val outputs = mutableListOf<Output>()
}

/**
 * Armour materials, armour items and their equipment assets.
 *
 * 1.21.1 (NeoForge 21.1 sources): `ArmorMaterial(Map<ArmorItem.Type, Integer> defense, int enchantmentValue,
 * Holder<SoundEvent> equipSound, Supplier<Ingredient> repairIngredient, List<Layer> layers, float toughness,
 * float knockbackResistance)` entries of the `minecraft:armor_material` registry; `ArmorItem(Holder<ArmorMaterial>,
 * ArmorItem.Type, Properties)` derives slot, equip sound, enchantability, repair, default attribute modifiers and
 * (HumanoidArmorLayer) the layer textures `<asset ns>:textures/models/armor/<asset path>_layer_<1|2><suffix>.png`
 * unless IItemExtension#getArmorTexture overrides them; durability is the item properties' own.
 * 26.1.2 (minecraft-patched 26.1.2.126): `ArmorMaterial(int durability, Map<ArmorType, Integer> defense, int
 * enchantmentValue, Holder<SoundEvent> equipSound, float toughness, float knockbackResistance, TagKey<Item>
 * repairIngredient, ResourceKey<EquipmentAsset> assetId)` is a plain record; ArmorItem is gone and armour is an Item
 * with EQUIPPABLE/REPAIRABLE/ENCHANTABLE components; EquipmentLayerRenderer draws the layers of
 * `assets/<ns>/equipment/<path>.json` from `<ns>:textures/entity/equipment/<layer type>/<texture path>.png`.
 * `ArmorType` keeps ArmorItem.Type's constants, order, slots, names and unit durabilities (11/16/15/13/16).
 *
 * The supported material shape is the 1.21.1 registration this tool's own 1.20.1 route emits (a `Legacy` enum of
 * 1.20.1 material values, a `register(Legacy, Supplier<Holder<SoundEvent>>, boolean dyeable)` helper, a key lookup and
 * `withDurability`): every value is evaluated from the source, proved equal to a 26.1.2 record and written as one.
 * Anything else that names the removed armour API fails closed with the material or item named.
 */
internal class Neo2612ArmorMaterials(private val project: Path, private val units: List<CompilationUnit>,
    private val types: TypeSolver, private val repairTag: (Expression, String, Any) -> String,
    private val assets: Neo2612EquipmentAssets? = null, private val mixins: Neo2612GeneratedMixins? = null,
    /** Whether the entity family's LegacyArmorModelAdapter (a legacy humanoid model as a 26.1.2 armour Model) is available. */
    private val armorModelAdapter: Boolean = Neo2612ArmorMaterials::class.java.getResource("/rules/neoforge1211to2612/LegacyArmorModelAdapter.java.template") != null,
    /** Whether the entity family's LegacyArmorWearer (the wearer of the armour being drawn, set around RenderLivingEvent) is available. */
    private val armorWearer: Boolean = Neo2612ArmorMaterials::class.java.getResource("/rules/neoforge1211to2612/LegacyArmorWearer.java.template") != null,
    /**
     * The registry id (`ns:path`) of the item a creation expression builds, when it is the only factory of one literal item
     * registration (the items family's registration proofs: DeferredRegister literals, and Registrate entries once proven).
     */
    private val registeredItemId: (ObjectCreationExpr) -> String? = { null },
    /** Types the datagen family's trim material rule rewrites (Neo2612TrimMaterials: TrimMaterial override map parameters). */
    private val trimOwned: (Node) -> Boolean = { false }) {

    companion object {
        const val ARMOR_ITEM = "net.minecraft.world.item.ArmorItem"
        const val ARMOR_TYPE = "net.minecraft.world.item.ArmorItem.Type"
        const val ARMOR_MATERIAL = "net.minecraft.world.item.ArmorMaterial"
        const val LAYER = "net.minecraft.world.item.ArmorMaterial.Layer"
        const val ARMOR_MATERIALS = "net.minecraft.world.item.ArmorMaterials"
        const val ANIMAL_ARMOR_ITEM = "net.minecraft.world.item.AnimalArmorItem"
        const val ANIMAL_BODY_TYPE = "net.minecraft.world.item.AnimalArmorItem.BodyType"
        const val TARGET_TYPE = "net.minecraft.world.item.equipment.ArmorType"
        const val TARGET_MATERIAL = "net.minecraft.world.item.equipment.ArmorMaterial"
        const val SLOT = "net.minecraft.world.entity.EquipmentSlot"
        const val CLIENT_ITEM_EXTENSIONS = "net.neoforged.neoforge.client.extensions.common.IClientItemExtensions"
        private val HOLDERS = setOf("net.minecraft.core.Holder", "net.minecraft.core.Holder.Reference", "net.neoforged.neoforge.registries.DeferredHolder")
        private val API = setOf(ARMOR_ITEM, ARMOR_TYPE, ARMOR_MATERIAL, LAYER, ARMOR_MATERIALS, ANIMAL_ARMOR_ITEM, ANIMAL_BODY_TYPE)
        /** ArmorItem.Type == ArmorType: constant order, slot and 1.21.1/26.1.2 unit durability (ArmorItem.java Type, ArmorType.java). */
        private val PIECES = listOf("HELMET" to "HEAD", "CHESTPLATE" to "CHEST", "LEGGINGS" to "LEGS", "BOOTS" to "FEET", "BODY" to "BODY")
        private val UNIT_DURABILITY = mapOf("HELMET" to 11, "CHESTPLATE" to 16, "LEGGINGS" to 15, "BOOTS" to 13, "BODY" to 16)
        /** 1.21.1 ArmorItem members whose overrides drove platform behaviour that 26.1.2 reads from components. */
        private val COMPONENT_MEMBERS = mapOf("getEquipmentSlot" to 0, "getEquipSound" to 0, "getEnchantmentValue" to 0,
            "isValidRepairItem" to 2, "getMaterial" to 0, "getType" to 0, "getDefense" to 0, "getToughness" to 0)
        /** 1.21.1 IClientItemExtensions armour hooks; 26.1.2 replaced their parameters (no entity, layer types). */
        private val CLIENT_ARMOUR_HOOKS = setOf("getHumanoidArmorModel", "getGenericArmorModel", "getDefaultDyeColor",
            "getArmorLayerTintColor", "setupModelAnimations")
        /** Simple names that make a source file relevant to this family. */
        val names = listOf(ARMOR_ITEM, ARMOR_MATERIAL, ARMOR_MATERIALS, ANIMAL_ARMOR_ITEM)
        /**
         * 1.21.1 `ArmorMaterials` holders by field name: registry path, durability multiplier its vanilla items used, defense
         * (helmet, chestplate, leggings, boots, body), enchantment value, toughness, knockback, 26.1.2 repair tag and asset
         * (ArmorMaterials.java of both versions, 1.21.1 Items.java, 26.1.2 VanillaItemTagsProvider: each repair tag holds
         * exactly the 1.21.1 repair ingredient's item). Only NETHERITE's 26.1.2 record differs (BODY defense 19).
         */
        val VANILLA_MATERIALS = linkedMapOf("LEATHER" to "leather", "CHAIN" to "chainmail", "IRON" to "iron", "GOLD" to "gold",
            "DIAMOND" to "diamond", "TURTLE" to "turtle", "NETHERITE" to "netherite", "ARMADILLO" to "armadillo")
        const val TRIM = "net.minecraft.world.item.armortrim.ArmorTrim"
        const val TRIM_MATERIAL = "net.minecraft.world.item.armortrim.TrimMaterial"
        const val ITEM = "net.minecraft.world.item.Item"
        /** sha256 of net/minecraft/client/renderer/entity/layers/HumanoidArmorLayer.java in minecraft-patched-26.1.2.126-sources.jar. */
        const val HUMANOID_ARMOR_LAYER_SHA256 = "460c2adf354dc13425362acb51135a0c3b76c5cd381bb714885668111674e0f5"
        /** sha256 of net/minecraft/client/renderer/entity/layers/EquipmentLayerRenderer.java in minecraft-patched-26.1.2.126-sources.jar. */
        const val EQUIPMENT_LAYER_RENDERER_SHA256 = "11bfb5f8466895608c3f504e04649c6f535493615870ab347b26a16fa65a83de"
        /** sha256 of net/minecraft/world/item/equipment/trim/ArmorTrim.java in minecraft-patched-26.1.2.126-sources.jar. */
        const val ARMOR_TRIM_SHA256 = "0898bdadcd0b11c414261334a8fd48ee4e4668dd3c22d425188595beba52036f"
        private const val RENDER_LAYERS_2612 = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo\$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)V"
        private const val ARMOR_GLINT_1211 = "Lnet/minecraft/client/renderer/RenderType;armorEntityGlint()Lnet/minecraft/client/renderer/RenderType;"
        private const val ARMOR_GLINT_2612 = "Lnet/minecraft/client/renderer/rendertype/RenderTypes;armorEntityGlint()Lnet/minecraft/client/renderer/rendertype/RenderType;"
        private val KEPT_TRIM_ACCESSOR_FIELDS = setOf("UPGRADE_TITLE", "material", "pattern", "CODEC", "STREAM_CODEC")
        const val TARGET_TRIM = "net.minecraft.world.item.equipment.trim.ArmorTrim"
        /**
         * Vanilla trim palettes `minecraft:trims/color_palettes/<name>` whose pixels are equal in the 1.21.1 (sha256 499f6897...) and
         * 26.1.2 (sha256 b1b31585...) client jars: the files are byte-identical except trim_palette, whose eight key colours are equal.
         */
        private val VERIFIED_TRIM_PALETTES = setOf("trim_palette", "quartz", "iron", "gold", "diamond", "netherite", "redstone", "copper", "emerald",
            "lapis", "amethyst", "iron_darker", "gold_darker", "diamond_darker", "netherite_darker")
        /** 1.21.1 ArmorMaterial record members whose 26.1.2 record namesake has the same value and type. */
        private val SAME_VALUE_MEMBERS = setOf("enchantmentValue", "equipSound", "toughness", "knockbackResistance")
        private val NAMESPACE = Regex("[a-z0-9_.-]+")
        private val PATH = Regex("[a-z0-9/._-]+")
        /**
         * Guava's `Suppliers#memoize`, named at run time: the shadow jar relocates Guava (`com.google.common` ->
         * `...internal.guava`) and rewrites every string constant that starts with its package, so a literal would name the
         * relocated copy instead of the class the project's classpath resolves.
         */
        private val GUAVA_MEMOIZE = Neo2612Resolution.guavaOwner("base.Suppliers") + "#memoize"
        const val HUMANOID_ARMOR_LAYER = "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer"
        /**
         * sha256 of net/minecraft/client/renderer/entity/layers/HumanoidArmorLayer.java in the 1.21.1 NeoForge 21.1 sources
         * (sourcesAndCompiledWithNeoForge_761b0b1d...): its 12-argument renderArmorPiece reads the slot's stack and then calls
         * ItemStack#getItem exactly once, before any drawing; the 6-argument one only delegates to it.
         */
        const val HUMANOID_ARMOR_LAYER_1211_SHA256 = "f28596339187d7bf2afdba6160c63bc6e5a894fcaf670c23804ee2410b0f8fc1"
        private const val RENDER_ARMOR_PIECE_1211 = "renderArmorPiece(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;" +
            "Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/EquipmentSlot;ILnet/minecraft/client/model/HumanoidModel;FFFFFF)V"
        private const val RENDER_ARMOR_PIECE_6ARG_1211 = "renderArmorPiece(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;" +
            "Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/EquipmentSlot;ILnet/minecraft/client/model/HumanoidModel;)V"
        private const val ITEM_STACK_GET_ITEM = "Lnet/minecraft/world/item/ItemStack;getItem()Lnet/minecraft/world/item/Item;"
        /** The generated accessor of the 26.1.2 HumanoidArmorLayer model sets (LegacyArmorLayerModels.java.template). */
        const val LAYER_MODELS_MIXIN = "LegacyArmorLayerModels"
        /** 1.21.1 marker method parameter types: the layer, pose, buffers, wearer, slot, light, original armour model and stack. */
        private val MARKER_PARAMETERS = listOf(HUMANOID_ARMOR_LAYER, "com.mojang.blaze3d.vertex.PoseStack", "net.minecraft.client.renderer.MultiBufferSource",
            "net.minecraft.world.entity.LivingEntity", SLOT, "int", "net.minecraft.client.model.HumanoidModel", "net.minecraft.world.item.ItemStack")
        /** 1.21.1 renderArmorPiece handler parameters at an INVOKE point, with the slot's stack captured by @Local. */
        private val HANDLER_PARAMETERS = listOf("com.mojang.blaze3d.vertex.PoseStack", "net.minecraft.client.renderer.MultiBufferSource",
            "net.minecraft.world.entity.LivingEntity", SLOT, "int", "net.minecraft.client.model.HumanoidModel", "float", "float", "float", "float", "float", "float",
            "org.spongepowered.asm.mixin.injection.callback.CallbackInfo", "net.minecraft.world.item.ItemStack")
        /** The 1.21.1 HumanoidArmorLayer members a layered drawing reads through a project accessor, by accessor member value. */
        private val LAYER_ACCESSORS = mapOf("Accessor:ARMOR_LOCATION_CACHE" to "cache", "Accessor:innerModel" to "inner", "Accessor:outerModel" to "outer",
            "Invoker:setPartVisibility" to "visibility")
        /** 1.21.1 HumanoidArmorLayer#renderModel(pose, buffers, light, model, color, texture) as a project copy of it (P0..P9: its parameters). */
        private const val RENDER_MODEL_BODY = "{VertexConsumerL0=P1.getBuffer(RenderType.armorCutoutNoCull(P9));" +
            "P4.renderToBuffer(P0,L0,P2,OverlayTexture.NO_OVERLAY,FastColor.ARGB32.colorFromFloat(1.0F,P6,P7,P8));}"
    }

    private val modId by lazy { Neo2612Datagen().modId(project) }
    val helperPackage by lazy { "com.modporter.generated.$modId.v2612.items" }
    private val projectTypes by lazy {
        units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.associateBy { it.fullyQualifiedName.orElse(null) }
    }
    private val actions = IdentityHashMap<CompilationUnit, MutableList<() -> Unit>>()
    private val reprints = IdentityHashMap<CompilationUnit, MutableList<Expression>>()
    private val notes = mutableListOf<ReportNote>()
    /** Source nodes whose whole 1.21.1 meaning this family re-expresses (material classes, resolved texture overrides). */
    private val replaced = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())

    data class Id(val namespace: String, val path: String) {
        override fun toString() = "$namespace:$path"
        companion object {
            /** 1.21.1 ResourceLocation.parse: `ns:path`, or `minecraft:path`; invalid characters throw. */
            fun parse(text: String, where: Any): Id {
                val id = if (':' in text) Id(text.substringBefore(':'), text.substringAfter(':')) else Id("minecraft", text)
                require(NAMESPACE.matches(id.namespace) && PATH.matches(id.path)) { "1.21.1 ResourceLocation.parse rejects \"$text\" ($where)" }
                return id
            }
        }
    }
    data class Layer(val asset: Id, val suffix: String, val dyeable: Boolean) {
        /** 1.21.1 ArmorMaterial.Layer#resolveTexture. */
        fun texture(inner: Boolean) = Id(asset.namespace, "textures/models/armor/${asset.path}_layer_${if (inner) 2 else 1}$suffix.png")
    }
    class Material(val qualified: String, val id: Id, val durability: Int, val defense: List<Int>, val enchantment: Int,
        val sound: String, val toughness: Float, val knockback: Float, val repair: String, val layers: List<Layer>, val bodyFailure: String?,
        val vanilla: Boolean = false, val holderExpression: String = qualified)
    /** The 1.21.1 vanilla materials as generated LegacyArmorMaterials constants (their values live in the template). */
    private val vanillaMaterials by lazy {
        VANILLA_MATERIALS.mapValues { (field, path) ->
            val asset = Id("minecraft", path)
            Material("$helperPackage.LegacyArmorMaterials.$field", asset, 0, emptyList(), 0, "", 0F, 0F, "",
                if (field == "LEATHER") listOf(Layer(asset, "", true), Layer(asset, "_overlay", false)) else listOf(Layer(asset, "", false)), null, vanilla = true)
        }
    }
    private val materials = linkedMapOf<String, Material>()
    /** Static final fields of instance-wrapper material classes (`OwnerFqn.FIELD` -> holder getter method name). */
    private val wrapperFields = linkedMapOf<String, String>()
    val used: Boolean get() = materials.isNotEmpty() || itemTypes.isNotEmpty() || vanillaUsed || bridgeUsed
    /** Materials that project armour items wear (qualified material) and the equipment asset file planned for each. */
    val wornMaterials = linkedSetOf<String>()
    val equipmentAssetFiles = linkedMapOf<String, Path>()
    private val itemTypes = linkedMapOf<String, ClassOrInterfaceDeclaration>()
    /** The generated LegacyArmorMaterials (vanilla entries, name codec) and LegacyArmorItems (ArmorItem views) are needed. */
    private var vanillaUsed = false
    private var bridgeUsed = false
    private var viewsUsed = false
    /** Item classes whose 1.21.1 getArmorTexture stays a stack-dependent override answered by LegacyArmorTextures. */
    private val dynamicTextures = linkedSetOf<String>()
    /** Equipment assets generated for this mod's materials (no humanoid_baby layer). */
    private val generatedAssets = linkedSetOf<Id>()
    /** Generated equipment assets that declare at least one 1.21.1 dyeable layer (need #minecraft:dyeable guard). */
    private val dyeableAssets = linkedSetOf<Id>()
    /** Client extension bodies that already answer getArmorTexture through LegacyArmorTextures. */
    private val extensionMerges = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
    /** Items of vanilla materials whose static texture override needs a per-item equipment asset ([itemAsset]). */
    private val itemAssets = mutableListOf<ItemAsset>()
    /** Per-item equipment assets planned: asset id -> the vanilla material whose palette overrides and identity it keeps. */
    private val plannedItemAssets = linkedMapOf<Id, Material>()
    /** Whether ported code reads the entity family's LegacyArmorWearer (the API pass then has it generated). */
    var wearerUsed = false
        private set
    /** Project ArmorTrim mixins rewritten to 26.1.2 ArmorTrim#layerAssetId ([trimMixins]). */
    private val trimMixinUnits = java.util.Collections.newSetFromMap(IdentityHashMap<CompilationUnit, Boolean>())
    /** Project HumanoidArmorLayer mixins whose marker-item drawing [layeredArmour] re-expresses (or refuses precisely). */
    private val layeredMixins = java.util.Collections.newSetFromMap(IdentityHashMap<TypeDeclaration<*>, Boolean>())
    /**
     * Nodes of a layered armour drawing that this family re-expresses whole: the entity family binds neither their types nor
     * their casts (the marker method keeps the 26.1.2 vanilla HumanoidArmorLayer the project mixin hands it).
     */
    val layeredClaims: MutableSet<Node> = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>())
    private val layeredClientMethods = IdentityHashMap<MethodDeclaration, Map<Int, String>>()

    fun layeredClientParameters(method: MethodDeclaration): Map<Int, String> =
        layeredClientMethods[method].orEmpty()

    private var layeredUsed = false

    /** Every refusal of this family, so one port lists all armour shapes without a transport. */
    val failures = mutableListOf<String>()
    private fun attempt(block: () -> Unit) {
        try { block() } catch (failure: IllegalArgumentException) { failures += failure.message ?: failure.toString() }
    }

    init {
        val relevant = units.any { unit -> unit.findAll(ClassOrInterfaceType::class.java).any { it.nameAsString in setOf("ArmorItem", "ArmorMaterial", "ArmorMaterials", "AnimalArmorItem", "Type", "Layer", "ArmorTrim", "TrimMaterial") } ||
            unit.findAll(NameExpr::class.java).any { it.nameAsString in setOf("ArmorItem", "ArmorMaterial", "ArmorMaterials", "AnimalArmorItem", "ArmorTrim", "TrimMaterial") } }
        if (relevant) {
            materialClasses()
            val materialFailures = failures.size
            registryReferences()
            armourTypes()
            // Bindings and assets need every material of the project.
            if (materialFailures == 0) textures()
            // Trim mixins compare with project materials: without them, only their units are set aside (the material failures stand).
            trimMixins(analyse = materialFailures == 0)
            // Before the references: the statements the layered drawing replaces are exempt from them.
            layeredArmour()
            references()
        } else {
            // Client extension libraries may delegate rendering without declaring
            // a single material, item or layer of their own.
            clientArmourHooks()
            layeredArmour()
        }
        armourLayerMixins()
    }

    /**
     * Project mixins injecting into the 1.21.1 HumanoidArmorLayer drawing (renderArmorPiece, renderModel, renderTrim,
     * renderGlint) change how armour was drawn. 26.1.2 HumanoidArmorLayer keeps none of these methods as they were: it draws
     * `renderArmorPiece(PoseStack, SubmitNodeCollector, ItemStack, EquipmentSlot, int, S)` through EquipmentLayerRenderer with
     * per-slot ArmorModelSets, so such an injector fails to apply and the drawing it changed (which the equipment assets of this
     * family do not prove) needs its own 26.1.2 contract. Accessors and mixin instances are the entity family's contract.
     */
    private fun armourLayerMixins() {
        val layer = "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer"
        for (unit in units) {
            if (!Neo2612EntityRendering.isMixinUnit(unit)) continue
            for (type in unit.types) {
                if (type in layeredMixins) continue
                val mixin = type.getAnnotationByName("Mixin").orElse(null) ?: continue
                if (mixin.findAll(ClassExpr::class.java).none { qualifiedOf(it.type) == layer } &&
                    mixin.findAll(StringLiteralExpr::class.java).none { it.asString() == layer }) continue
                // Injectors into its drawing methods; accessors and the uses of mixin instances are the entity family's contract.
                val members = type.findAll(AnnotationExpr::class.java).filter { it.nameAsString in setOf("Inject", "Redirect", "ModifyArg", "ModifyArgs",
                    "ModifyVariable", "ModifyConstant", "WrapOperation", "WrapWithCondition", "ModifyExpressionValue", "ModifyReturnValue", "Overwrite") }
                    .flatMap { annotation ->
                        when (annotation) {
                            is NormalAnnotationExpr -> annotation.pairs.filter { it.nameAsString == "method" }.flatMap { it.value.findAll(StringLiteralExpr::class.java).map { s -> s.asString() } }
                            else -> listOfNotNull((annotation.parentNode.orElse(null) as? MethodDeclaration)?.nameAsString)
                        }
                    }.map { it.substringBefore('(') }.distinct()
                if (members.isEmpty()) continue
                val skip = try { armourPieceSkip(unit, type) } catch (failure: IllegalArgumentException) { failure.message }
                if (skip == null) continue
                val equip = try { armourEquipmentLayerMixin(unit, type) } catch (failure: IllegalArgumentException) { failure.message }
                if (equip == null) continue
                failures += "Mixin ${type.fullyQualifiedName.orElse(type.nameAsString)} injects into the 1.21.1 HumanoidArmorLayer ($members; $skip): 26.1.2 " +
                    "HumanoidArmorLayer draws renderArmorPiece(PoseStack, SubmitNodeCollector, ItemStack, EquipmentSlot, int, S) through " +
                    "EquipmentLayerRenderer with per-slot armour model sets and has no inner/outer models, armour texture cache, setPartVisibility, " +
                    "renderModel, renderTrim or renderGlint; the armour drawing this mixin changes needs its own 26.1.2 contract"
            }
        }
    }

    /**
     * The generated LegacyBabyArmor (young wearers of this mod's equipment assets, material and per-item alike), whose Young
     * wrapper the entity family's armour model adapter unwraps; null when no asset of this mod needs it.
     */
    val babyArmor: String? get() = if (generatedAssets.isNotEmpty()) "$helperPackage.LegacyBabyArmor" else null

    fun plan(unit: CompilationUnit): List<() -> Unit> = actions[unit].orEmpty()
    fun reprints(unit: CompilationUnit): List<Expression> = reprints[unit].orEmpty()
    fun notes(): List<ReportNote> = notes

    fun generated(): Map<Path, String> {
        if (!used && !layeredUsed) return emptyMap()
        val root = project.resolve("src/main/java/${helperPackage.replace('.', '/')}")
        val names = (if (used) listOf("LegacyArmorMaterial", "LegacyArmorItem") else emptyList()) +
            (if (vanillaUsed || viewsUsed) listOf("LegacyArmorMaterials") else emptyList()) +
            (if (viewsUsed) listOf("LegacyArmorItems") else emptyList()) +
            (if (dynamicTextures.isNotEmpty()) listOf("LegacyArmorTextures") else emptyList()) +
            (if (generatedAssets.isNotEmpty() || layeredUsed) listOf("LegacyBabyArmor") else emptyList()) +
            (if (layeredUsed) listOf("LegacyLayeredArmor") else emptyList())
        val layerModels = mixins?.let { "${it.packageName(project)}.$LAYER_MODELS_MIXIN" } ?: ""
        val projectMaterials = materials.values.joinToString("\n") { material ->
            "        BY_ID.put(Identifier.fromNamespaceAndPath(\"${material.id.namespace}\", \"${material.id.path}\"), ${material.holderExpression});"
        }
        val babyAssets = generatedAssets.joinToString(",\n") { "        LegacyArmorMaterial.asset(\"${it.namespace}\", \"${it.path}\")" }
        val dyeAssets = dyeableAssets.joinToString(",\n") { "        LegacyArmorMaterial.asset(\"${it.namespace}\", \"${it.path}\")" }
        return names.associate { name ->
            root.resolve("$name.java") to template(name).replace("@PACKAGE@", helperPackage).replace("@MODID@", modId)
                .replace("@PROJECT_MATERIALS@", projectMaterials).replace("@ASSETS@", babyAssets).replace("@DYEABLE_ASSETS@", dyeAssets).replace("@MIXIN@", layerModels)
        }
    }

    private fun template(name: String) = requireNotNull(javaClass.getResourceAsStream("/rules/neoforge1211to2612/$name.java.template")) { "missing template $name" }
        .bufferedReader().use { it.readText() }

    private fun add(unit: CompilationUnit, action: () -> Unit) { actions.getOrPut(unit) { mutableListOf() } += action }
    private fun exempt(node: Node): Boolean = generateSequence(node) { it.parentNode.orElse(null) }.any { it in replaced } || trimOwned(node)
    private fun qualified(type: ClassOrInterfaceType): String? = runCatching {
        val resolved = type.resolve(); if (resolved.isReferenceType) resolved.asReferenceType().qualifiedName else null }.getOrNull()
    private fun qualifiedOf(type: Type): String? = (type as? ClassOrInterfaceType)?.let(::qualified)
    private fun ownerName(node: Node): String = ((node as? TypeDeclaration<*>) ?: node.findAncestor(TypeDeclaration::class.java).orElse(null))
        ?.fullyQualifiedName?.orElse(null) ?: "?"
    private fun where(node: Node): String = "${ownerName(node)}:${node.begin.map { it.line }.orElse(0)}"

    // ---------------------------------------------------------------------------------------------------------------
    // Static evaluation of 1.21.1 material values.

    private class Unevaluable(message: String) : IllegalArgumentException(message)
    /** A texture override that formats the 1.21.1 layer object: 1.21.1 itself built no valid texture from it, stack-dependent or not. */
    private class LayerText(message: String) : IllegalArgumentException(message)
    private data class EnumConst(val type: String, val name: String)
    private data class LambdaValue(val lambda: LambdaExpr, val env: Env)
    private data class MaterialRef(val material: Material)
    private data class WrapperRef(val qualifiedField: String, val material: Material, val holderGetter: String)
    private data class KeyRef(val id: Id)
    private data class OptionalRef(val value: Any?)
    private data class LayerRef(val layer: Layer)
    private data class Failure(val exception: String)
    private class Env(val values: Map<String, Lazy<Any?>> = emptyMap(), val parent: Env? = null) {
        fun lookup(name: String): Lazy<Any?>? = values[name] ?: parent?.lookup(name)
    }
    private object NoResult

    private fun eval(expression: Expression, env: Env, depth: Int = 0): Any? {
        if (depth > 40) throw Unevaluable("evaluation too deep: $expression")
        fun sub(next: Expression, scope: Env = env) = eval(next, scope, depth + 1)
        return when (expression) {
            is IntegerLiteralExpr -> expression.asNumber().toInt()
            is DoubleLiteralExpr -> expression.asDouble()
            is StringLiteralExpr -> expression.asString()
            is BooleanLiteralExpr -> expression.value
            is NullLiteralExpr -> null
            is EnclosedExpr -> sub(expression.inner)
            is CastExpr -> when (val value = sub(expression.expression)) {
                is Number -> when (expression.type.asString()) { "int" -> value.toInt(); "float" -> value.toFloat().toDouble(); "double" -> value.toDouble()
                    else -> throw Unevaluable("cast $expression") }
                else -> throw Unevaluable("cast $expression")
            }
            is UnaryExpr -> when (expression.operator) {
                UnaryExpr.Operator.MINUS -> when (val value = sub(expression.expression)) { is Int -> -value; is Double -> -value; else -> throw Unevaluable("$expression") }
                UnaryExpr.Operator.PLUS -> sub(expression.expression)
                UnaryExpr.Operator.LOGICAL_COMPLEMENT -> !(sub(expression.expression) as? Boolean ?: throw Unevaluable("$expression"))
                else -> throw Unevaluable("$expression")
            }
            is ConditionalExpr -> if (sub(expression.condition) as? Boolean ?: throw Unevaluable("condition ${expression.condition}")) sub(expression.thenExpr) else sub(expression.elseExpr)
            is BinaryExpr -> binary(expression, sub(expression.left), sub(expression.right))
            is LambdaExpr -> LambdaValue(expression, env)
            is ArrayCreationExpr -> expression.initializer.map { initializer -> initializer.values.map { sub(it) } }.orElseThrow { Unevaluable("array without initializer: $expression") }
            is ArrayAccessExpr -> {
                val array = sub(expression.name) as? List<*> ?: throw Unevaluable("$expression")
                val index = sub(expression.index) as? Int ?: throw Unevaluable("$expression")
                if (index !in array.indices) Failure("java.lang.ArrayIndexOutOfBoundsException") else array[index]
            }
            is NameExpr -> {
                val bound = env.lookup(expression.nameAsString) ?: env.lookup("this.${expression.nameAsString}")
                if (bound != null) bound.value else staticValue(expression, depth)
            }
            is FieldAccessExpr -> if (expression.scope is ThisExpr) (env.lookup("this.${expression.nameAsString}") ?: throw Unevaluable("field $expression")).value
                else staticValue(expression, depth)
            is MethodCallExpr -> call(expression, env, depth)
            else -> throw Unevaluable("${expression.javaClass.simpleName} $expression")
        }
    }

    private fun binary(expression: BinaryExpr, left: Any?, right: Any?): Any? {
        if (left is Failure) return left
        if (right is Failure) return right
        return when (expression.operator) {
            BinaryExpr.Operator.PLUS -> when {
                left is String && right is String -> left + right
                left is String && (right is Int || right is Boolean) -> left + right
                (left is Int || left is Boolean) && right is String -> "$left$right"
                left is Int && right is Int -> left + right
                else -> throw Unevaluable("$expression")
            }
            BinaryExpr.Operator.MULTIPLY -> when {
                left == null || right == null -> Failure("java.lang.NullPointerException")
                left is Int && right is Int -> left * right
                else -> throw Unevaluable("$expression")
            }
            // `x == null` is exact for any value; two non-null strings would compare references, which has no source value.
            BinaryExpr.Operator.EQUALS -> if (left is EnumConst || right is EnumConst || left is Boolean || left is Int || (left is WrapperRef && right is WrapperRef)) left == right
                else if (expression.right is NullLiteralExpr) left == null else if (expression.left is NullLiteralExpr) right == null else throw Unevaluable("$expression")
            BinaryExpr.Operator.NOT_EQUALS -> if (left is EnumConst || right is EnumConst || left is Boolean || left is Int || (left is WrapperRef && right is WrapperRef)) left != right
                else if (expression.right is NullLiteralExpr) left != null else if (expression.left is NullLiteralExpr) right != null else throw Unevaluable("$expression")
            BinaryExpr.Operator.AND -> (left as? Boolean ?: throw Unevaluable("$expression")) && (right as? Boolean ?: throw Unevaluable("$expression"))
            BinaryExpr.Operator.OR -> (left as? Boolean ?: throw Unevaluable("$expression")) || (right as? Boolean ?: throw Unevaluable("$expression"))
            else -> throw Unevaluable("$expression")
        }
    }

    /** Enum constants of the pinned enums, project materials, and `static final` source constants. */
    private fun staticValue(expression: Expression, depth: Int): Any? {
        val resolved = runCatching { if (expression is NameExpr) expression.resolve() else (expression as FieldAccessExpr).resolve() }.getOrNull()
            ?: throw Unevaluable("unresolved $expression")
        if (resolved.isEnumConstant) {
            val type = resolved.asEnumConstant().type.describe()
            return EnumConst(type, resolved.name)
        }
        if (!resolved.isField) throw Unevaluable("not a constant: $expression")
        val field = resolved.asField()
        val qualified = "${field.declaringType().qualifiedName}.${field.name}"
        materials[qualified]?.let { mat ->
            val getter = wrapperFields[qualified]
            return if (getter != null) WrapperRef(qualified, mat, getter) else MaterialRef(mat)
        }
        if (field.declaringType().qualifiedName == ARMOR_MATERIALS) {
            vanillaUsed = true
            return MaterialRef(vanillaMaterials[field.name] ?: throw Unevaluable("unknown vanilla 1.21.1 material holder $qualified"))
        }
        val declarator = projectTypes[field.declaringType().qualifiedName]?.fields
            ?.flatMap { it.variables }
            ?.singleOrNull { it.nameAsString == field.name }
            ?: when (val node = field.toAst().orElse(null)) {
                is VariableDeclarator -> node
                is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == field.name }
                else -> null
            } ?: throw Unevaluable("no source for $qualified")
        val declaration = declarator.parentNode.orElse(null) as? FieldDeclaration
        if (declaration == null || !declaration.isStatic || !declaration.isFinal) throw Unevaluable("not a static final constant: $qualified")
        return eval(declarator.initializer.orElseThrow { Unevaluable("uninitialized $qualified") }, Env(), depth + 1)
    }

    private fun call(call: MethodCallExpr, env: Env, depth: Int): Any? {
        val name = call.nameAsString
        val scope = call.scope.orElse(null)
        if (name == "getMaterial" && call.arguments.isEmpty() && (scope == null || scope is ThisExpr)) {
            return env.lookup("#material")?.value ?: throw Unevaluable("getMaterial() outside an armour item binding")
        }
        val resolved = runCatching { call.resolve() }.getOrNull()
        if (resolved != null && resolved.isStatic) {
            val owner = resolved.declaringType().qualifiedName
            // A leading Locale of String.format is no value of the formatted text.
            val locale = call.arguments.isNotEmpty() && runCatching { call.getArgument(0).calculateResolvedType().describe() }.getOrNull() == "java.util.Locale"
            val arguments = { call.arguments.drop(if (locale) 1 else 0).map { eval(it, env, depth + 1) } }
            // Guava's memoize returns a supplier of the delegate's first value: the value of the delegate itself here.
            if ("$owner#$name" == GUAVA_MEMOIZE) {
                val reference = call.arguments.singleOrNull() as? MethodReferenceExpr
                if (reference != null && reference.identifier == "get" && reference.typeArguments.isEmpty) {
                    return eval(referenceScope(reference, env) ?: throw Unevaluable("$call"), env, depth + 1)
                }
                return eval(call.arguments.single(), env, depth + 1)
            }
            when ("$owner#$name") {
                "net.minecraft.resources.ResourceLocation#parse" -> return Id.parse(arguments().single() as? String ?: throw Unevaluable("$call"), call)
                "net.minecraft.resources.ResourceLocation#fromNamespaceAndPath" -> arguments().let { (namespace, path) ->
                    require(namespace is String && path is String && NAMESPACE.matches(namespace) && PATH.matches(path)) { "1.21.1 ResourceLocation rejects $call" }
                    return Id(namespace, path) }
                "net.minecraft.resources.ResourceLocation#withDefaultNamespace" -> return Id.parse("minecraft:" + (arguments().single() as? String ?: throw Unevaluable("$call")), call)
                "net.minecraft.core.Holder#direct" -> {
                    val value = arguments().single()
                    if (value is MaterialRef) return value
                    throw Unevaluable("$call")
                }
                "java.lang.String#format" -> return format(call, arguments())
                "net.minecraft.Util#make" -> return enumMap(call, env, depth)
                "java.util.Map#of" -> {
                    val values = arguments()
                    if (values.size % 2 != 0) throw Unevaluable("$call")
                    val map = linkedMapOf<String, Any?>()
                    for (i in values.indices step 2) {
                        val key = values[i] as? EnumConst ?: throw Unevaluable("$call")
                        map[key.name] = values[i + 1]
                    }
                    return map
                }
            }
            val declaration = projectTypes[owner]?.methods?.singleOrNull {
                it.isStatic && it.nameAsString == name && it.parameters.size == call.arguments.size
            } ?: (resolved.toAst().orElse(null) as? MethodDeclaration)
                ?: throw Unevaluable("static call $call")
            val returned = (declaration.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                ?: throw Unevaluable("static call without a single return: $call")
            val values = call.arguments.map { argument -> lazy { eval(argument, env, depth + 1) } }
            return eval(returned, Env(declaration.parameters.mapIndexed { index, parameter -> parameter.nameAsString to values[index] }.toMap()), depth + 1)
        }
        val receiver = if (scope == null || scope is ThisExpr) throw Unevaluable("instance call $call") else eval(scope, env, depth + 1)
        if (receiver is Failure) return receiver
        return when {
            receiver is Map<*, *> && name == "get" && call.arguments.size == 1 -> {
                val key = eval(call.getArgument(0), env, depth + 1) as? EnumConst ?: throw Unevaluable("$call")
                receiver[key.name]
            }
            receiver is LambdaValue && name == "get" && call.arguments.isEmpty() -> lambdaBody(receiver.lambda)?.let { eval(it, receiver.env, depth + 1) }
                ?: throw Unevaluable("supplier body $call")
            receiver is EnumConst && name == "ordinal" && call.arguments.isEmpty() -> when (receiver.type) {
                ARMOR_TYPE -> PIECES.indexOfFirst { it.first == receiver.name }
                SLOT -> listOf("MAINHAND", "OFFHAND", "FEET", "LEGS", "CHEST", "HEAD", "BODY").indexOf(receiver.name)
                else -> throw Unevaluable("$call")
            }
            receiver is Id && name == "toString" && call.arguments.isEmpty() -> receiver.toString()
            receiver is Id && name == "getPath" && call.arguments.isEmpty() -> receiver.path
            receiver is Id && name == "getNamespace" && call.arguments.isEmpty() -> receiver.namespace
            receiver is String && name == "toString" && call.arguments.isEmpty() -> receiver
            receiver is String && name in setOf("endsWith", "startsWith", "equals", "contains") && call.arguments.size == 1 -> {
                val argument = eval(call.getArgument(0), env, depth + 1) as? String ?: throw Unevaluable("$call")
                when (name) { "endsWith" -> receiver.endsWith(argument); "startsWith" -> receiver.startsWith(argument); "contains" -> receiver.contains(argument); else -> receiver == argument }
            }
            receiver is WrapperRef && name == receiver.holderGetter && call.arguments.isEmpty() -> MaterialRef(receiver.material)
            receiver is MaterialRef && name == "unwrapKey" && call.arguments.isEmpty() -> OptionalRef(KeyRef(registryId(receiver.material)))
            receiver is MaterialRef && name == "getKey" && call.arguments.isEmpty() -> KeyRef(registryId(receiver.material))
            receiver is OptionalRef && name in setOf("orElseThrow", "get") && call.arguments.isEmpty() -> receiver.value
            receiver is KeyRef && name == "location" && call.arguments.isEmpty() -> receiver.id
            receiver is LayerRef && name == "dyeable" && call.arguments.isEmpty() -> receiver.layer.dyeable
            receiver is LayerRef && name == "suffix" && call.arguments.isEmpty() -> receiver.layer.suffix
            receiver is LayerRef && name == "assetName" && call.arguments.isEmpty() -> receiver.layer.asset
            receiver is LayerRef && name == "texture" && call.arguments.size == 1 ->
                receiver.layer.texture(eval(call.getArgument(0), env, depth + 1) as? Boolean ?: throw Unevaluable("$call"))
            else -> throw Unevaluable("call $call")
        }
    }

    private fun registryId(material: Material) = material.id

    /**
     * The receiver expression of `receiver::method`. JavaParser parses a simple name before `::` as a TypeExpr; JLS 6.5.2
     * reclassifies it as an expression name when a variable of that name is in scope (a local, parameter or field of the
     * evaluated body, which obscures a type of the same name), so only a name bound in [env] is a receiver value.
     */
    private fun referenceScope(reference: MethodReferenceExpr, env: Env): Expression? = when (val scope = reference.scope) {
        is TypeExpr -> (scope.type as? ClassOrInterfaceType)?.takeIf { it.scope.isEmpty && it.typeArguments.isEmpty }?.nameAsString
            ?.takeIf { env.lookup(it) != null || env.lookup("this.$it") != null }?.let { NameExpr(it) }
        is NameExpr, is FieldAccessExpr -> scope
        else -> null
    }

    private fun lambdaBody(lambda: LambdaExpr): Expression? = when (val body = lambda.body) {
        is ExpressionStmt -> body.expression
        is BlockStmt -> (body.statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
        else -> null
    }

    /** `Util.make(new EnumMap<>(E.class), map -> { map.put(E.X, v); ... })`. */
    private fun enumMap(call: MethodCallExpr, env: Env, depth: Int): Map<String, Any?> {
        val creation = call.getArgument(0) as? ObjectCreationExpr
        val lambda = call.getArgument(1) as? LambdaExpr
        if (creation == null || creation.type.nameAsString != "EnumMap" || creation.arguments.size != 1 || creation.getArgument(0) !is ClassExpr ||
            lambda == null || lambda.parameters.size != 1) throw Unevaluable("Util.make shape $call")
        val map = lambda.parameters[0].nameAsString
        val values = linkedMapOf<String, Any?>()
        val statements = (lambda.body as? BlockStmt)?.statements ?: throw Unevaluable("Util.make body $call")
        for (statement in statements) {
            val put = (statement as? ExpressionStmt)?.expression as? MethodCallExpr
            if (put == null || put.nameAsString != "put" || put.arguments.size != 2 || (put.scope.orElse(null) as? NameExpr)?.nameAsString != map) throw Unevaluable("Util.make statement $statement")
            val key = eval(put.getArgument(0), env, depth + 1) as? EnumConst ?: throw Unevaluable("map key $statement")
            values[key.name] = eval(put.getArgument(1), env, depth + 1)
        }
        return values
    }

    private fun format(call: MethodCallExpr, values: List<Any?>): String {
        val arguments = values.toMutableList()
        val pattern = arguments.removeFirstOrNull() as? String ?: throw Unevaluable("format pattern $call")
        val output = StringBuilder()
        var index = 0
        var position = 0
        while (position < pattern.length) {
            val char = pattern[position]
            if (char != '%') { output.append(char); position++; continue }
            val conversion = pattern.getOrNull(position + 1) ?: throw Unevaluable("format $call")
            when (conversion) {
                '%' -> output.append('%')
                's', 'd' -> {
                    val value = arguments.getOrNull(index++) ?: throw Unevaluable("format argument $call")
                    output.append(when {
                        conversion == 'd' && value is Int -> value.toString()
                        conversion == 's' && (value is String || value is Int || value is Boolean || value is Id) -> value.toString()
                        // 1.21.1 ArmorMaterial.Layer is a final class without toString: `%s` gives Object#toString
                        // (`net.minecraft.world.item.ArmorMaterial$Layer@<identity hash>`), which no ResourceLocation accepts.
                        value is LayerRef -> throw LayerText("String.format formats the 1.21.1 ArmorMaterial.Layer object itself " +
                            "(Object#toString, `net.minecraft.world.item.ArmorMaterial\$Layer@<identity hash>`), so 1.21.1 built no valid texture " +
                            "id from it (ResourceLocation.parse throws while the armour is drawn): $call")
                        else -> throw Unevaluable("String.format formats a ${value.javaClass.simpleName} value whose 1.21.1 text is not a source constant: $call")
                    })
                }
                else -> throw Unevaluable("format conversion %$conversion in $call")
            }
            position += 2
        }
        if (index != arguments.size) throw Unevaluable("format arguments $call")
        return output.toString()
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Material classes.

    /** The body of the 1.21.1 registration helper, with parameters P0..P2, locals L0.., and the register field REG. */
    // Functions, not properties: the init block that analyses the project runs before later property initializers.
    private fun canonicalRegister() = normalize("""{
        ResourceLocation texture = ResourceLocation.parse(legacy.getName());
        List<ArmorMaterial.Layer> layers = dyeable ? List.of(new ArmorMaterial.Layer(texture, "", true), new ArmorMaterial.Layer(texture, "_overlay", false)) : List.of(new ArmorMaterial.Layer(texture));
        return REG.register(texture.getPath(), () -> {
            EnumMap<ArmorItem.Type, Integer> defense = new EnumMap<>(ArmorItem.Type.class);
            for (ArmorItem.Type type : new ArmorItem.Type[] { ArmorItem.Type.HELMET, ArmorItem.Type.CHESTPLATE, ArmorItem.Type.LEGGINGS, ArmorItem.Type.BOOTS }) {
                defense.put(type, legacy.getDefenseForType(type));
            }
            return new ArmorMaterial(defense, legacy.getEnchantmentValue(), equipSound.get(), legacy::getRepairIngredient, layers, legacy.getToughness(), legacy.getKnockbackResistance());
        });
    }""", listOf("legacy", "equipSound", "dyeable"), "REG")
    private fun canonicalDurability() = normalize("{ return LOOKUP(material).map(legacy -> properties.durability(legacy.getDurabilityForType(type))).orElse(properties); }",
        listOf("properties", "material", "type"), "REG")

    private fun normalize(body: String, parameters: List<String>, register: String, lookup: String = "LOOKUP"): String {
        val block = StaticJavaParser.parseBlock(body)
        val locals = (block.findAll(VariableDeclarator::class.java).map { it.nameAsString } + block.findAll(com.github.javaparser.ast.body.Parameter::class.java).map { it.nameAsString }).distinct()
        // The register field and the lookup call first: a lambda parameter may share the lookup method's name.
        var text = block.toString().replace(Regex("\\b${Regex.escape(register)}\\b"), "REG").replace(Regex("\\b${Regex.escape(lookup)}\\s*\\("), "LOOKUP(")
        parameters.forEachIndexed { index, name -> text = text.replace(Regex("\\b${Regex.escape(name)}\\b"), "P$index") }
        locals.filter { it !in parameters }.forEachIndexed { index, name -> text = text.replace(Regex("\\b${Regex.escape(name)}\\b(?!\\s*\\()"), "L$index") }
        return text.replace(Regex("\\s+"), "")
    }

    private fun armorMaterialRegister(variable: VariableDeclarator): MethodCallExpr? {
        val call = variable.initializer.orElse(null) as? MethodCallExpr ?: return null
        if (call.nameAsString != "create" || call.arguments.size != 2) return null
        val registry = call.getArgument(0)
        val field = runCatching { (registry as? FieldAccessExpr)?.resolve() ?: (registry as? NameExpr)?.resolve() }.getOrNull() ?: return null
        if (!field.isField || "${field.asField().declaringType().qualifiedName}.${field.name}" != "net.minecraft.core.registries.Registries.ARMOR_MATERIAL") return null
        return call
    }

    private fun materialClasses() {
        for (unit in units) for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
            val registers = type.fields.filter { field -> field.variables.any { armorMaterialRegister(it) != null } }
            if (registers.isEmpty()) continue
            attempt {
                require(registers.size == 1 && registers.single().variables.size == 1) { "Armour material class ${type.nameAsString} declares several armor_material registers" }
                materialClass(unit, type, registers.single())
            }
        }
        standaloneMaterialFields()
    }

    /**
     * Standalone `static final ArmorMaterial FIELD = new ArmorMaterial(...)` constants (registered either dynamically via
     * `Registries.ARMOR_MATERIAL` or passed through `Holder.direct(FIELD)`).
     */
    private fun standaloneMaterialFields() {
        val materialType = "$helperPackage.LegacyArmorMaterial"
        for (unit in units) {
            if (Neo2612EntityRendering.isMixinUnit(unit)) continue
            for (type in unit.findAll(ClassOrInterfaceDeclaration::class.java)) {
                if (type.isInterface || exempt(type)) continue
                val ownerFqn = type.fullyQualifiedName.orElse(null) ?: continue
                for (field in type.fields) {
                    if (exempt(field) || !field.isStatic || !field.isFinal || field.variables.size != 1) continue
                    val variable = field.variables[0]
                    if (qualifiedOf(variable.type) != ARMOR_MATERIAL) continue
                    val creation = variable.initializer.orElse(null) as? ObjectCreationExpr ?: continue
                    if (qualified(creation.type) != ARMOR_MATERIAL || creation.arguments.size != 7) continue
                    val fieldName = variable.nameAsString
                    val qualifiedField = "$ownerFqn.$fieldName"
                    if (qualifiedField in materials) continue
                    attempt {
                        val layers = evalNativeLayers(creation.getArgument(4), qualifiedField)
                        if (layers.isEmpty()) throw IllegalArgumentException("Armour material $qualifiedField declares no armour layers")
                        // Look for an optional dynamic registration statement passing both this field and Registries.ARMOR_MATERIAL.
                        val dynamicRegistrations = mutableListOf<Triple<CompilationUnit, ExpressionStmt, MethodCallExpr>>()
                        for (other in units) {
                            if (Neo2612EntityRendering.isMixinUnit(other)) continue
                            for (stmt in other.findAll(ExpressionStmt::class.java)) {
                                if (exempt(stmt)) continue
                                val regCall = stmt.expression as? MethodCallExpr ?: continue
                                val hasRegistryArg = regCall.arguments.any { arg ->
                                    val resolved = runCatching { (arg as? FieldAccessExpr)?.resolve() ?: (arg as? NameExpr)?.resolve() }.getOrNull()
                                    resolved != null && resolved.isField &&
                                        resolved.asField().declaringType().qualifiedName in setOf("net.minecraft.core.registries.Registries", "net.minecraft.core.registries.BuiltInRegistries") &&
                                        resolved.asField().name == "ARMOR_MATERIAL"
                                }
                                if (!hasRegistryArg) continue
                                val hasFieldArg = regCall.arguments.any { arg ->
                                    val resolved = runCatching { (arg as? FieldAccessExpr)?.resolve() ?: (arg as? NameExpr)?.resolve() }.getOrNull()
                                    resolved != null && resolved.isField &&
                                        "${resolved.asField().declaringType().qualifiedName}.${resolved.asField().name}" == qualifiedField
                                }
                                if (hasFieldArg) dynamicRegistrations += Triple(other, stmt, regCall)
                            }
                        }
                        require(dynamicRegistrations.size <= 1) {
                            "Armour material $qualifiedField has multiple dynamic Registries.ARMOR_MATERIAL registrations"
                        }
                        val registryId = dynamicRegistrations.singleOrNull()?.let { (_, _, regCall) ->
                            val idArg = regCall.arguments.firstNotNullOfOrNull { runCatching { eval(it, Env()) as? Id }.getOrNull() }
                            if (idArg != null) idArg else {
                                val pathArg = regCall.arguments.firstNotNullOfOrNull {
                                    (runCatching { eval(it, Env()) as? String }.getOrNull())?.takeIf { s -> PATH.matches(s) }
                                } ?: throw IllegalArgumentException("Armour material $qualifiedField dynamic registration path is not a source constant: $regCall")
                                val ns = layers.first().asset.namespace.takeIf { NAMESPACE.matches(it) } ?: modId
                                Id(ns, pathArg)
                            }
                        } ?: layers.first().asset
                        require(materials.values.none { it.id == registryId }) {
                            "Armour material $qualifiedField registry id $registryId collides with another project armour material"
                        }
                        val (material, bodyDefense) = evaluateNativeArmorMaterial(creation, ownerFqn, fieldName, registryId, layers)
                        materials[qualifiedField] = material
                        replaced += field
                        for ((other, stmt, _) in dynamicRegistrations) {
                            replaced += stmt
                            add(other) { stmt.remove() }
                            notes += ReportNote("Armour materials", "${where(stmt)}: dropped 1.21.1 dynamic Registries.ARMOR_MATERIAL registration of $qualifiedField (26.1.2 ArmorMaterial is a plain record)")
                        }
                        val defenseArgs = if (bodyDefense != null) (material.defense + bodyDefense).joinToString(", ") else material.defense.joinToString(", ")
                        val initText = "new $materialType(\"${material.id.namespace}\", \"${material.id.path}\", () -> new $TARGET_MATERIAL(0, " +
                            "$materialType.defense($defenseArgs), ${material.enchantment}, ${material.sound}, ${material.toughness}F, " +
                            "${material.knockback}F, ${material.repair}, $materialType.asset(\"${material.id.namespace}\", \"${material.id.path}\")), " +
                            "java.util.List.of(${material.layers.joinToString(", ") { layer -> "new $materialType.Layer(net.minecraft.resources.Identifier.fromNamespaceAndPath(" +
                                "\"${layer.asset.namespace}\", \"${layer.asset.path}\"), \"${layer.suffix}\", ${layer.dyeable})" }}))"
                        add(unit) {
                            variable.setType(StaticJavaParser.parseType(materialType))
                            variable.setInitializer(StaticJavaParser.parseExpression<Expression>(initText))
                        }
                        removeImports(unit)
                        notes += ReportNote("Armour materials",
                            "$ownerFqn: $fieldName = 26.1.2 ArmorMaterial(standalone static material, defense " +
                                "${PIECES.take(4).zip(material.defense).joinToString { "${it.first.first} ${it.second}" }}, enchantment ${material.enchantment}, sound ${material.sound}, " +
                                "toughness ${material.toughness}, knockback ${material.knockback}, repair ${material.repair}, asset ${material.id}; ${material.layers.size} layer(s))")
                    }
                }
            }
        }
    }

    private fun evaluateNativeArmorMaterial(
        creation: ObjectCreationExpr,
        ownerFqn: String,
        fieldName: String,
        registry: Id,
        preEvaluatedLayers: List<Layer>? = null
    ): Pair<Material, Int?> {
        fun fail(reason: String): Nothing = throw IllegalArgumentException("Armour material $ownerFqn.$fieldName: $reason")
        val defenseRaw = runCatching { eval(creation.getArgument(0), Env()) as? Map<*, *> }.getOrNull()
            ?: fail("defense map is not a source constant: ${creation.getArgument(0)}")
        val knownPieces = PIECES.map { it.first }.toSet()
        for ((k, v) in defenseRaw) {
            if (k !is String || k !in knownPieces || v !is Int) {
                fail("defense entry ($k -> $v) is not an ArmorItem.Type -> int")
            }
        }
        val defense = PIECES.take(4).map { (piece, _) -> (defenseRaw[piece] as? Int) ?: 0 }
        val bodyDefense = defenseRaw["BODY"] as? Int
        val enchantment = runCatching { eval(creation.getArgument(1), Env()) as? Int }.getOrNull()
            ?: fail("enchantment value is not an int constant")
        val sound = creation.getArgument(2)
        require(sound.findAll(LambdaExpr::class.java).isEmpty() && sound.findAll(ObjectCreationExpr::class.java).isEmpty()) {
            "Armour material $ownerFqn.$fieldName: equip sound needs a holder reference: $sound"
        }
        val repairSupplier = creation.getArgument(3) as? LambdaExpr
            ?: fail("repair ingredient is not a supplier lambda")
        if (repairSupplier.parameters.isNotEmpty()) fail("repair supplier takes parameters")
        val ingredient = lambdaBody(repairSupplier) ?: fail("repair supplier is not a single expression")
        val layers = preEvaluatedLayers ?: evalNativeLayers(creation.getArgument(4), "$ownerFqn.$fieldName")
        if (layers.isEmpty()) fail("declares no armour layers")
        val toughness = runCatching { (eval(creation.getArgument(5), Env()) as? Number)?.toFloat() }.getOrNull()
            ?: fail("toughness is not a numeric constant")
        val knockback = runCatching { (eval(creation.getArgument(6), Env()) as? Number)?.toFloat() }.getOrNull()
            ?: fail("knockback resistance is not a numeric constant")
        val repair = repairTag(ingredient, "armor/${ownerFqn.substringAfterLast('.').lowercase()}/${fieldName.lowercase()}", "$ownerFqn.$fieldName")
        return Material("$ownerFqn.$fieldName", registry, 0, defense, enchantment, sound.toString(), toughness, knockback, repair, layers, null) to bodyDefense
    }

    /** An armor_material registry read outside a recognised material class has no 26.1.2 registry. */
    private fun registryReferences() {
        for (unit in units) for (access in unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == "ARMOR_MATERIAL" }) {
            if (exempt(access)) continue
            val field = runCatching { access.resolve() }.getOrNull() ?: continue
            if (!field.isField) continue
            val owner = field.asField().declaringType().qualifiedName
            val parentCall = access.parentNode.orElse(null) as? MethodCallExpr
            if (owner == "net.minecraft.core.registries.BuiltInRegistries" && parentCall != null && parentCall.scope.orElse(null) === access &&
                parentCall.nameAsString == "holderByNameCodec" && parentCall.arguments.isEmpty()) {
                // 1.21.1 decoded registered ids only (Registry#referenceHolderWithLifecycle); the vanilla entries and this mod's
                // are every id a 1.21.1 game without other armour mods could decode.
                vanillaUsed = true
                replaced += parentCall
                add(access.findCompilationUnit().orElseThrow()) { parentCall.replace(StaticJavaParser.parseExpression("$helperPackage.LegacyArmorMaterials.CODEC")) }
                notes += ReportNote("Armour platform changes", "${where(access)}: BuiltInRegistries.ARMOR_MATERIAL.holderByNameCodec() -> " +
                    "LegacyArmorMaterials.CODEC over the 8 vanilla 1.21.1 entries and this mod's ${materials.size}; ids of other mods' 1.21.1 " +
                    "materials, which 26.1.2 cannot name, now fail to decode as unknown ids did in 1.21.1")
                continue
            }
            if (owner == "net.minecraft.core.registries.BuiltInRegistries" && parentCall != null && parentCall.scope.orElse(null) === access &&
                parentCall.nameAsString == "getKey" && parentCall.arguments.size == 1 &&
                runCatching { parentCall.getArgument(0).calculateResolvedType().describe() }.getOrNull() == ARMOR_MATERIAL) {
                vanillaUsed = true
                replaced += parentCall
                add(access.findCompilationUnit().orElseThrow()) {
                    val arg = parentCall.getArgument(0)
                    parentCall.replace(MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyArmorMaterials"), "getKey",
                        com.github.javaparser.ast.NodeList(arg)))
                }
                notes += ReportNote("Armour platform changes", "${where(access)}: BuiltInRegistries.ARMOR_MATERIAL.getKey(material) -> LegacyArmorMaterials.getKey(material)")
                continue
            }
            if (owner == "net.minecraft.core.registries.Registries" && parentCall != null && parentCall.arguments.size == 2 &&
                parentCall.getArgument(0) === access && isTrimTextureMaterialLookup(parentCall)) {
                // Handled and validated by trimTexture() when rewriting ArmorTrim#innerTexture/outerTexture.
                continue
            }
            attempt {
                require(owner !in setOf("net.minecraft.core.registries.Registries", "net.minecraft.core.registries.BuiltInRegistries")) {
                    "1.21.1 $owner.ARMOR_MATERIAL has no 26.1.2 registry (ArmorMaterial is a plain record): $access (${where(access)})"
                }
            }
        }
    }

    private fun materialClass(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, registerField: FieldDeclaration) {
        val name = type.fullyQualifiedName.orElseThrow()
        fun fail(reason: String): Nothing = throw IllegalArgumentException("Armour material class $name: $reason")
        val registerVariable = registerField.variables.single()
        val registerName = registerVariable.nameAsString
        val namespace = runCatching { eval(armorMaterialRegister(registerVariable)!!.getArgument(1), Env()) as? String }.getOrNull()
            ?: fail("the armor_material register namespace is not a source constant")
        if (isInstanceWrapperMaterialClass(type, registerField, registerName)) {
            wrapperMaterialClass(unit, type, registerField, registerName, namespace)
            return
        }
        val holders = linkedMapOf<FieldDeclaration, MethodCallExpr>()
        val directHolders = linkedMapOf<FieldDeclaration, MethodCallExpr>()
        var helper: MethodDeclaration? = null
        var lookup: MethodDeclaration? = null
        var durability: MethodDeclaration? = null
        var legacy: EnumDeclaration? = null
        for (member in type.members) {
            when {
                member === registerField -> Unit
                member is FieldDeclaration && member.isStatic && member.isFinal && member.variables.size == 1 &&
                    (member.variables[0].initializer.orElse(null) as? MethodCallExpr)?.let {
                        (it.scope.orElse(null) as? NameExpr)?.nameAsString == registerName && it.nameAsString == "register" && it.arguments.size == 2
                    } == true ->
                    directHolders[member] = member.variables[0].initializer.get() as MethodCallExpr
                member is FieldDeclaration && member.isStatic && member.isFinal && member.variables.size == 1 &&
                    (member.variables[0].initializer.orElse(null) as? MethodCallExpr)?.let { it.scope.isEmpty && it.arguments.size == 3 } == true ->
                    holders[member] = member.variables[0].initializer.get() as MethodCallExpr
                member is MethodDeclaration && member.isPrivate && member.isStatic && member.parameters.size == 3 && helper == null &&
                    member.type.asString().replace(" ", "") == "DeferredHolder<ArmorMaterial,ArmorMaterial>" -> helper = member
                member is MethodDeclaration && member.isPrivate && member.isStatic && member.parameters.size == 1 && lookup == null &&
                    member.type.asString().startsWith("Optional<") -> lookup = member
                member is MethodDeclaration && member.isPublic && member.isStatic && member.nameAsString == "withDurability" && member.parameters.size == 3 -> durability = member
                member is ConstructorDeclaration && member.parameters.isEmpty() && member.body.isEmpty -> Unit
                member is EnumDeclaration && legacy == null -> legacy = member
                else -> fail("member outside the 1.21.1 armour registration shape: ${member.toString().lineSequence().first().take(120)}")
            }
        }
        if (directHolders.isNotEmpty() && holders.isEmpty() && helper == null && lookup == null && durability == null && legacy == null) {
            nativeMaterialClass(unit, type, registerField, registerName, namespace, directHolders)
            return
        }
        if (directHolders.isNotEmpty() || helper == null || lookup == null || durability == null || legacy == null || holders.isEmpty()) fail("incomplete 1.21.1 armour registration shape")
        // Registration helper: the exact generated body, resolved against the 1.21.1 types it names.
        val helperParameters = helper.parameters.map { it.nameAsString }
        if (helper.parameters[0].type.asString() != legacy.nameAsString || helper.parameters[2].type.asString() != "boolean" ||
            normalize(helper.body.orElseThrow().toString(), helperParameters, registerName) != canonicalRegister()) {
            fail("registration helper ${helper.nameAsString} is not the 1.21.1 armour registration this rule evaluates")
        }
        val built = helper.findAll(ObjectCreationExpr::class.java).single { it.type.nameAsString == "ArmorMaterial" }
        if (qualified(built.type) != ARMOR_MATERIAL) fail("registration helper builds ${built.type}, not $ARMOR_MATERIAL")
        // Key lookup: one `if (m.is(H.getKey())) return Optional.of(Legacy.C);` per holder, then Optional.empty().
        val lookupBody = lookup.body.orElseThrow().statements
        val lookupPairs = linkedMapOf<String, String>()
        for (statement in lookupBody.dropLast(1)) {
            val test = statement as? IfStmt ?: fail("key lookup statement $statement")
            val condition = test.condition as? MethodCallExpr
            val key = condition?.getArgument(0) as? MethodCallExpr
            val returned = ((test.thenStmt as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr)?.getArgument(0) as? FieldAccessExpr
            if (condition == null || condition.nameAsString != "is" || key == null || key.nameAsString != "getKey" || returned == null || test.elseStmt.isPresent ||
                (condition.scope.orElse(null) as? NameExpr)?.nameAsString != lookup.parameters[0].nameAsString) fail("key lookup statement $statement")
            lookupPairs[(key.scope.orElse(null) as? NameExpr)?.nameAsString ?: fail("key lookup $statement")] = returned.nameAsString
        }
        if (lookupBody.lastOrNull()?.toString()?.replace(" ", "") != "returnOptional.empty();") fail("key lookup does not end in Optional.empty()")
        if (normalize(durability.body.orElseThrow().toString(), durability.parameters.map { it.nameAsString }, registerName, lookup.nameAsString) != canonicalDurability()) {
            fail("withDurability is not the 1.21.1 durability bridge this rule evaluates")
        }
        // The Legacy enum is package-private and used only by this class.
        for (other in units) for (reference in other.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == legacy.nameAsString } +
                other.findAll(NameExpr::class.java).filter { it.nameAsString == legacy.nameAsString }) {
            if (generateSequence(reference as Node) { it.parentNode.orElse(null) }.any { it === type }) continue
            val target = runCatching { if (reference is ClassOrInterfaceType) qualified(reference) else (reference as NameExpr).calculateResolvedType().describe() }.getOrNull()
            if (target == legacy.fullyQualifiedName.orElse(null)) fail("${legacy.nameAsString} is used outside the class: ${where(reference)}")
        }
        val evaluated = mutableListOf<Pair<FieldDeclaration, Material>>()
        for ((field, call) in holders) {
            val variable = field.variables.single()
            if (call.nameAsString != helper.nameAsString) fail("holder ${variable.nameAsString} is not registered through ${helper.nameAsString}")
            val constantName = (call.getArgument(0) as? FieldAccessExpr)?.takeIf { (it.scope as? NameExpr)?.nameAsString == legacy.nameAsString }?.nameAsString
                ?: fail("holder ${variable.nameAsString} does not name a ${legacy.nameAsString} constant")
            if (lookupPairs[variable.nameAsString] != constantName) fail("key lookup does not map ${variable.nameAsString} to ${legacy.nameAsString}.$constantName")
            val dyeable = (call.getArgument(2) as? BooleanLiteralExpr)?.value ?: fail("dyeable flag of ${variable.nameAsString} is not a literal")
            val sound = (call.getArgument(1) as? LambdaExpr)?.takeIf { it.parameters.isEmpty() }?.let(::lambdaBody)
                ?: fail("equip sound of ${variable.nameAsString} is not an explicit supplier")
            require(sound.findAll(LambdaExpr::class.java).isEmpty() && sound.findAll(ObjectCreationExpr::class.java).isEmpty()) {
                "Armour material $name.${variable.nameAsString}: equip sound needs a holder reference: $sound"
            }
            val constant = legacy.entries.singleOrNull { it.nameAsString == constantName } ?: fail("${legacy.nameAsString}.$constantName is not declared")
            val material = try { evaluate(name, variable.nameAsString, namespace, legacy, constant, sound.toString(), dyeable) }
                catch (failure: IllegalArgumentException) { fail("${variable.nameAsString}: ${failure.message}") }
            evaluated += field to material
            materials["$name.${variable.nameAsString}"] = material
        }
        lookupPairs.keys.forEach { holder -> if (holders.keys.none { it.variables[0].nameAsString == holder }) fail("key lookup names $holder, which is not a material holder") }
        replaced += type
        // The register field is only registered on the mod event bus; 26.1.2 has no armor_material registry.
        for (other in units) for (statement in other.findAll(ExpressionStmt::class.java)) {
            val registration = statement.expression as? MethodCallExpr ?: continue
            if (registration.nameAsString != "register" || registration.arguments.size != 1) continue
            val scope = registration.scope.orElse(null) as? FieldAccessExpr ?: registration.scope.orElse(null) as? NameExpr ?: continue
            val target = runCatching { if (scope is FieldAccessExpr) scope.resolve() else (scope as NameExpr).resolve() }.getOrNull() ?: continue
            if (!target.isField || target.asField().declaringType().qualifiedName != name || target.name != registerName) continue
            replaced += statement
            add(other) { statement.remove() }
        }
        for (other in units) for (reference in other.findAll(NameExpr::class.java).filter { it.nameAsString == registerName } +
                other.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == registerName }) {
            if (exempt(reference)) continue
            val target = runCatching { if (reference is FieldAccessExpr) reference.resolve() else (reference as NameExpr).resolve() }.getOrNull() ?: continue
            if (target.isField && target.asField().declaringType().qualifiedName == name && target.name == registerName) {
                fail("the armor_material register is used beyond its event-bus registration: ${reference.parentNode.orElse(reference)} (${where(reference)})")
            }
        }
        val owner = type.nameAsString
        val materialType = "$helperPackage.LegacyArmorMaterial"
        // The holder fields, withDurability and the constructor stay (with their comments); only their types, initializers and
        // body change. The register, helper, key lookup and Legacy enum have no 26.1.2 counterpart and are dropped.
        val initializers = evaluated.map { (field, material) -> field.variables.single() to
            "new $materialType(\"${material.id.namespace}\", \"${material.id.path}\", () -> new $TARGET_MATERIAL(${material.durability}, " +
                "$materialType.defense(${material.defense.joinToString(", ")}), ${material.enchantment}, ${material.sound}, ${material.toughness}F, " +
                "${material.knockback}F, ${material.repair}, $materialType.asset(\"${material.id.namespace}\", \"${material.id.path}\")), " +
                "java.util.List.of(${material.layers.joinToString(", ") { layer -> "new $materialType.Layer(net.minecraft.resources.Identifier.fromNamespaceAndPath(" +
                    "\"${layer.asset.namespace}\", \"${layer.asset.path}\"), \"${layer.suffix}\", ${layer.dyeable})" }}))" }
        val withDurability: MethodDeclaration = durability
        val (properties, holder, piece) = withDurability.parameters.map { it.nameAsString }
        val bodyFailures = evaluated.mapNotNull { it.second.bodyFailure }.distinct()
        require(bodyFailures.size <= 1 && (bodyFailures.isEmpty() || evaluated.all { it.second.bodyFailure != null })) {
            "Armour material class $name: materials disagree on the 1.21.1 BODY durability"
        }
        val bodyThrow = bodyFailures.singleOrNull()?.let { "if ($piece == $TARGET_TYPE.BODY) throw new $it(\"1.21.1 $owner had no BODY durability\");\n" }.orEmpty()
        val body = "{\n// 1.21.1 read the Legacy table of each material of this class; every entry equals ArmorType#getDurability(durability).\n" +
            "if (!MODPORTER_MATERIALS.contains($holder)) return $properties;\n" + bodyThrow +
            "return $properties.durability($piece.getDurability($holder.value().durability()));\n}"
        val list = "private static final java.util.List<$materialType> MODPORTER_MATERIALS = java.util.List.of(${evaluated.joinToString(", ") { it.first.variables[0].nameAsString }});"
        val kept = java.util.Collections.newSetFromMap(IdentityHashMap<Node, Boolean>()).apply { addAll(holders.keys); add(withDurability) }
        add(unit) {
            type.members.toList().filter { it !in kept && it !is ConstructorDeclaration }.forEach { it.remove() }
            for ((variable, text) in initializers) {
                variable.setType(StaticJavaParser.parseType(materialType))
                variable.setInitializer(StaticJavaParser.parseExpression<Expression>(text))
            }
            withDurability.getParameter(1).setType(StaticJavaParser.parseType(materialType))
            withDurability.getParameter(2).setType(StaticJavaParser.parseType(TARGET_TYPE))
            withDurability.setBody(StaticJavaParser.parseBlock(body))
            type.addMember(StaticJavaParser.parseBodyDeclaration(list))
        }
        removeImports(unit)
        for (material in evaluated.map { it.second }) notes += ReportNote("Armour materials",
            "$name: ${material.qualified.substringAfterLast('.')} = 26.1.2 ArmorMaterial(durability ${material.durability}, defense " +
                "${PIECES.take(4).zip(material.defense).joinToString { "${it.first.first} ${it.second}" }}, enchantment ${material.enchantment}, sound ${material.sound}, " +
                "toughness ${material.toughness}, knockback ${material.knockback}, repair ${material.repair}, asset ${material.id}); 1.21.1 registry id ${material.id}")
    }

    /** Native 1.21.1 `DeferredRegister<ArmorMaterial>` registration class (`REG.register("id", () -> new ArmorMaterial(...))`). */
    private fun nativeMaterialClass(
        unit: CompilationUnit,
        type: ClassOrInterfaceDeclaration,
        registerField: FieldDeclaration,
        registerName: String,
        namespace: String,
        directHolders: Map<FieldDeclaration, MethodCallExpr>
    ) {
        val name = type.fullyQualifiedName.orElseThrow()
        fun fail(reason: String): Nothing = throw IllegalArgumentException("Armour material class $name: $reason")
        require(NAMESPACE.matches(namespace)) { "Armour material class $name: register namespace $namespace" }
        val evaluated = mutableListOf<Pair<FieldDeclaration, Pair<Material, Int?>>>()
        for ((field, call) in directHolders) {
            val variable = field.variables.single()
            val fieldName = variable.nameAsString
            val entryPath = runCatching { eval(call.getArgument(0), Env()) as? String }.getOrNull()
                ?: fail("holder $fieldName registration path is not a source constant")
            require(PATH.matches(entryPath)) { "Armour material class $name: invalid registry path $entryPath for $fieldName" }
            val supplier = call.getArgument(1) as? LambdaExpr
                ?: fail("holder $fieldName does not pass a supplier lambda to $registerName.register")
            if (supplier.parameters.isNotEmpty()) fail("holder $fieldName supplier lambda takes parameters")
            val creation = lambdaBody(supplier) as? ObjectCreationExpr
                ?: fail("holder $fieldName supplier does not return a direct new ArmorMaterial(...)")
            if (qualified(creation.type) != ARMOR_MATERIAL || creation.arguments.size != 7) {
                fail("holder $fieldName does not build 1.21.1 $ARMOR_MATERIAL with 7 arguments: $creation")
            }
            val registry = Id(namespace, entryPath)
            val pair = evaluateNativeArmorMaterial(creation, name, fieldName, registry)
            evaluated += field to pair
            materials["$name.$fieldName"] = pair.first
        }
        replaced += type
        for (other in units) for (statement in other.findAll(ExpressionStmt::class.java)) {
            val registration = statement.expression as? MethodCallExpr ?: continue
            if (registration.nameAsString != "register" || registration.arguments.size != 1) continue
            val scope = registration.scope.orElse(null) as? FieldAccessExpr ?: registration.scope.orElse(null) as? NameExpr ?: continue
            val target = runCatching { if (scope is FieldAccessExpr) scope.resolve() else (scope as NameExpr).resolve() }.getOrNull() ?: continue
            if (!target.isField || target.asField().declaringType().qualifiedName != name || target.name != registerName) continue
            replaced += statement
            add(other) { statement.remove() }
        }
        for (other in units) for (reference in other.findAll(NameExpr::class.java).filter { it.nameAsString == registerName } +
                other.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == registerName }) {
            if (exempt(reference)) continue
            val target = runCatching { if (reference is FieldAccessExpr) reference.resolve() else (reference as NameExpr).resolve() }.getOrNull() ?: continue
            if (target.isField && target.asField().declaringType().qualifiedName == name && target.name == registerName) {
                fail("the armor_material register is used beyond its event-bus registration: ${reference.parentNode.orElse(reference)} (${where(reference)})")
            }
        }
        val materialType = "$helperPackage.LegacyArmorMaterial"
        val initializers = evaluated.map { (field, pair) ->
            val (material, bodyDefense) = pair
            val defenseArgs = if (bodyDefense != null) (material.defense + bodyDefense).joinToString(", ") else material.defense.joinToString(", ")
            field.variables.single() to
                "new $materialType(\"${material.id.namespace}\", \"${material.id.path}\", () -> new $TARGET_MATERIAL(0, " +
                    "$materialType.defense($defenseArgs), ${material.enchantment}, ${material.sound}, ${material.toughness}F, " +
                    "${material.knockback}F, ${material.repair}, $materialType.asset(\"${material.id.namespace}\", \"${material.id.path}\")), " +
                    "java.util.List.of(${material.layers.joinToString(", ") { layer -> "new $materialType.Layer(net.minecraft.resources.Identifier.fromNamespaceAndPath(" +
                        "\"${layer.asset.namespace}\", \"${layer.asset.path}\"), \"${layer.suffix}\", ${layer.dyeable})" }}))"
        }
        add(unit) {
            registerField.remove()
            for ((variable, text) in initializers) {
                variable.setType(StaticJavaParser.parseType(materialType))
                variable.setInitializer(StaticJavaParser.parseExpression<Expression>(text))
            }
        }
        removeImports(unit)
        for ((_, pair) in evaluated) {
            val material = pair.first
            notes += ReportNote("Armour materials",
                "$name: ${material.qualified.substringAfterLast('.')} = 26.1.2 ArmorMaterial(native 1.21.1 durability on item properties, defense " +
                    "${PIECES.take(4).zip(material.defense).joinToString { "${it.first.first} ${it.second}" }}, enchantment ${material.enchantment}, sound ${material.sound}, " +
                    "toughness ${material.toughness}, knockback ${material.knockback}, repair ${material.repair}, asset ${material.id}); 1.21.1 registry id ${material.id}")
        }
    }

    private fun isHolderArmorMaterialType(type: Type): Boolean {
        val ref = type as? ClassOrInterfaceType ?: return false
        if (qualified(ref) !in HOLDERS) return false
        val args = ref.typeArguments.orElse(null) ?: return false
        return args.isNotEmpty() && args.all { qualifiedOf(it) == ARMOR_MATERIAL }
    }

    private fun isInstanceWrapperMaterialClass(type: ClassOrInterfaceDeclaration, registerField: FieldDeclaration, registerName: String): Boolean {
        if (type.isInterface || type.isAbstract) return false
        val hasStaticHolders = type.fields.any { field ->
            field !== registerField && field.isStatic && field.isFinal && field.variables.size == 1 &&
                (field.variables[0].initializer.orElse(null) as? MethodCallExpr)?.let {
                    ((it.scope.orElse(null) as? NameExpr)?.nameAsString == registerName && it.nameAsString == "register" && it.arguments.size == 2) ||
                        (it.scope.isEmpty && it.arguments.size == 3)
                } == true
        }
        if (hasStaticHolders) return false
        val hasInstanceHolder = type.fields.any { !it.isStatic && it.variables.size == 1 && isHolderArmorMaterialType(it.variables[0].type) }
        val hasRegisterCall = type.findAll(MethodCallExpr::class.java).any { call ->
            call.nameAsString == "register" && call.arguments.size == 2 &&
                ((call.scope.orElse(null) as? NameExpr)?.nameAsString == registerName ||
                    (call.scope.orElse(null) as? FieldAccessExpr)?.nameAsString == registerName)
        }
        return hasInstanceHolder && hasRegisterCall
    }

    /**
     * Instance-wrapper 1.21.1 `DeferredRegister<ArmorMaterial>` class: holds a static `DeferredRegister<ArmorMaterial>`,
     * registers each statically-constructed instance in its constructor (directly or through a private void helper) into
     * an instance `Holder<ArmorMaterial>` field exposed by a getter, with optional one-shot static repair-material setters.
     */
    private fun wrapperMaterialClass(
        unit: CompilationUnit,
        type: ClassOrInterfaceDeclaration,
        registerField: FieldDeclaration,
        registerName: String,
        namespace: String
    ) {
        val name = type.fullyQualifiedName.orElseThrow()
        fun fail(reason: String): Nothing = throw IllegalArgumentException("Armour material wrapper class $name: $reason")
        require(NAMESPACE.matches(namespace)) { "Armour material wrapper class $name: register namespace $namespace" }
        val hasSubclass = units.any { u ->
            u.findAll(ClassOrInterfaceDeclaration::class.java).any { c ->
                c !== type && c.extendedTypes.any { qualified(it) == name }
            }
        }
        if (hasSubclass) fail("has a project subclass")

        val instanceFields = type.fields.filter { !it.isStatic && it.variables.size == 1 }
            .associate { it.variables[0].nameAsString to it.variables[0] }
        val holderDecl = instanceFields.values.singleOrNull { isHolderArmorMaterialType(it.type) }
            ?: fail("must declare exactly one instance Holder<ArmorMaterial> field")
        val holderFieldName = holderDecl.nameAsString

        fun fieldNameOf(expr: Expression): String? = when (expr) {
            is NameExpr -> expr.nameAsString.takeIf { it in instanceFields }
            is FieldAccessExpr -> if (expr.scope is ThisExpr) expr.nameAsString.takeIf { it in instanceFields } else null
            else -> null
        }

        val holderGetter = type.methods.singleOrNull { m ->
            !m.isStatic && m.parameters.isEmpty() && isHolderArmorMaterialType(m.type) &&
                ((m.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)?.let(::fieldNameOf) == holderFieldName)
        } ?: fail("must declare a unique zero-arg getter returning $holderFieldName")
        val holderGetterName = holderGetter.nameAsString

        fun isRegisterCall(call: MethodCallExpr): Boolean {
            if (call.nameAsString != "register" || call.arguments.size != 2) return false
            val scope = call.scope.orElse(null) ?: return false
            val target = runCatching { (scope as? FieldAccessExpr)?.resolve() ?: (scope as? NameExpr)?.resolve() }.getOrNull() ?: return false
            return target.isField && target.asField().declaringType().qualifiedName == name && target.name == registerName
        }

        fun extractHolderRegisterStmt(stmt: Statement): MethodCallExpr? {
            val assign = (stmt as? ExpressionStmt)?.expression as? AssignExpr ?: return null
            if (assign.operator != AssignExpr.Operator.ASSIGN || fieldNameOf(assign.target) != holderFieldName) return null
            val call = assign.value as? MethodCallExpr ?: return null
            return call.takeIf(::isRegisterCall)
        }

        // Locate registration site: either a single private void helper called last by every constructor, or directly last in each constructor.
        val registerMethods = type.methods.filter { m -> !m.isStatic && m.findAll(MethodCallExpr::class.java).any(::isRegisterCall) }
        val ctorRegisterCalls = IdentityHashMap<ConstructorDeclaration, Pair<ExpressionStmt, MethodCallExpr>>()
        var registerMethod: MethodDeclaration? = null
        val removedCtorStmts = mutableListOf<ExpressionStmt>()
        if (type.constructors.isEmpty()) fail("declares no constructors")
        if (registerMethods.size == 1) {
            val helper = registerMethods.single()
            if (!helper.isPrivate || helper.parameters.isNotEmpty() || !helper.type.isVoidType) {
                fail("registration helper ${helper.nameAsString} must be a private zero-arg void method")
            }
            val singleStmt = helper.body.orElse(null)?.statements?.singleOrNull()
                ?: fail("registration helper ${helper.nameAsString} must contain a single assignment statement")
            val regCall = extractHolderRegisterStmt(singleStmt)
                ?: fail("registration helper ${helper.nameAsString} does not assign $holderFieldName = $registerName.register(...)")
            registerMethod = helper
            for (ctor in type.constructors) {
                val stmts = ctor.body.statements
                val first = stmts.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (first != null && first.isThis) continue
                val last = stmts.lastOrNull() as? ExpressionStmt
                val lastCall = last?.expression as? MethodCallExpr
                if (last == null || lastCall == null || lastCall.nameAsString != helper.nameAsString ||
                    lastCall.arguments.isNotEmpty() || (lastCall.scope.isPresent && lastCall.scope.get() !is ThisExpr)) {
                    fail("constructor ${ctor.declarationAsString} does not end with ${helper.nameAsString}()")
                }
                ctorRegisterCalls[ctor] = last to regCall
                removedCtorStmts += last
            }
            // Helper must not be invoked anywhere else.
            for (u in units) for (mc in u.findAll(MethodCallExpr::class.java).filter { it.nameAsString == helper.nameAsString }) {
                val stmt = mc.parentNode.orElse(null) as? ExpressionStmt
                if (stmt != null && removedCtorStmts.any { it === stmt }) continue
                val resolved = runCatching { mc.resolve() }.getOrNull()
                if (resolved != null && resolved.declaringType().qualifiedName == name) {
                    fail("registration helper ${helper.nameAsString} is called outside constructors: ${where(mc)}")
                }
            }
        } else if (registerMethods.isEmpty()) {
            for (ctor in type.constructors) {
                val stmts = ctor.body.statements
                val first = stmts.firstOrNull() as? ExplicitConstructorInvocationStmt
                if (first != null && first.isThis) continue
                val last = stmts.lastOrNull() as? ExpressionStmt
                val regCall = last?.let(::extractHolderRegisterStmt)
                    ?: fail("constructor ${ctor.declarationAsString} does not end with $holderFieldName = $registerName.register(...)")
                ctorRegisterCalls[ctor] = last to regCall
                removedCtorStmts += last
            }
        } else {
            fail("multiple methods reference $registerName.register(...)")
        }

        // Parse each registration call's supplier lambda: 0+ effectively-final local decls + `return new ArmorMaterial(7 args)`.
        data class ParsedRegistration(
            val call: MethodCallExpr,
            val locals: List<VariableDeclarator>,
            val creation: ObjectCreationExpr
        )
        fun parseRegistration(call: MethodCallExpr): ParsedRegistration {
            val supplier = call.getArgument(1) as? LambdaExpr
                ?: fail("registration supplier is not a lambda: $call")
            if (supplier.parameters.isNotEmpty()) fail("registration supplier lambda takes parameters: $call")
            val body = supplier.body
            val locals = mutableListOf<VariableDeclarator>()
            val creation: ObjectCreationExpr = when (body) {
                is ExpressionStmt -> body.expression as? ObjectCreationExpr
                    ?: fail("registration supplier does not return new ArmorMaterial(...): $call")
                is BlockStmt -> {
                    val stmts = body.statements
                    if (stmts.isEmpty()) fail("registration supplier body is empty: $call")
                    for (stmt in stmts.dropLast(1)) {
                        val decl = (stmt as? ExpressionStmt)?.expression as? VariableDeclarationExpr
                            ?: fail("registration supplier contains unsupported statement: $stmt")
                        val v = decl.variables.singleOrNull()
                            ?: fail("registration supplier contains multi-variable declaration: $stmt")
                        if (v.initializer.isEmpty) fail("registration supplier has uninitialized local: $stmt")
                        if (body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == v.nameAsString }) {
                            fail("registration supplier reassigns local ${v.nameAsString}")
                        }
                        locals += v
                    }
                    (stmts.last() as? ReturnStmt)?.expression?.orElse(null) as? ObjectCreationExpr
                        ?: fail("registration supplier does not end in return new ArmorMaterial(...): $call")
                }
                else -> fail("unsupported registration supplier body: $call")
            }
            if (qualified(creation.type) != ARMOR_MATERIAL || creation.arguments.size != 7) {
                fail("registration supplier does not build 1.21.1 $ARMOR_MATERIAL with 7 arguments: $creation")
            }
            return ParsedRegistration(call, locals, creation)
        }
        val parsedRegistrations = ctorRegisterCalls.mapValues { (_, pair) -> parseRegistration(pair.second) }

        // Detect optional repair-ingredient field & one-shot setter (e.g. `setRepairMaterial(Ingredient)`).
        val repairFieldNames = parsedRegistrations.values.mapNotNull { fieldNameOf(it.creation.getArgument(3)) }.toSet()
        var repairSetter: MethodDeclaration? = null
        var repairSetterWrapsLambda = false
        val repairOverrides = linkedMapOf<String, Expression>()
        if (repairFieldNames.size == 1) {
            val rfName = repairFieldNames.single()
            val setterCandidates = type.methods.filter { m ->
                !m.isStatic && m.parameters.size == 1 && m.type.isVoidType &&
                    m.findAll(AssignExpr::class.java).any { fieldNameOf(it.target) == rfName }
            }
            if (setterCandidates.size > 1) fail("multiple methods mutate repair field $rfName")
            if (setterCandidates.size == 1) {
                val setter = setterCandidates.single()
                val assign = ((setter.body.orElse(null)?.statements?.singleOrNull() as? ExpressionStmt)?.expression as? AssignExpr)
                    ?.takeIf { it.operator == AssignExpr.Operator.ASSIGN && fieldNameOf(it.target) == rfName }
                    ?: fail("repair setter ${setter.nameAsString} is not a single assignment to $rfName")
                val paramName = setter.getParameter(0).nameAsString
                val paramType = qualifiedOf(setter.getParameter(0).type)
                val value = assign.value
                when {
                    value is LambdaExpr && value.parameters.isEmpty() && (lambdaBody(value) as? NameExpr)?.nameAsString == paramName &&
                        paramType == "net.minecraft.world.item.crafting.Ingredient" -> {
                        repairSetter = setter
                        repairSetterWrapsLambda = true
                    }
                    value is NameExpr && value.nameAsString == paramName -> {
                        repairSetter = setter
                        repairSetterWrapsLambda = false
                    }
                    else -> fail("repair setter ${setter.nameAsString} assigns an unsupported expression: $assign")
                }
                for (u in units) for (mc in u.findAll(MethodCallExpr::class.java).filter { it.nameAsString == setter.nameAsString && it.arguments.size == 1 }) {
                    val resolved = runCatching { mc.resolve() }.getOrNull() ?: continue
                    if (resolved.declaringType().qualifiedName != name) continue
                    val scope = mc.scope.orElse(null)
                    val scopeField = runCatching { (scope as? FieldAccessExpr)?.resolve() ?: (scope as? NameExpr)?.resolve() }
                        .getOrNull()?.takeIf { it.isField }?.asField()
                        ?.takeIf { it.isStatic && Neo2612SerializerContracts.isFinal(it) }
                        ?: fail("repair setter ${setter.nameAsString} called on non-static-final target: $mc (${where(mc)})")
                    val targetKey = "${scopeField.declaringType().qualifiedName}.${scopeField.name}"
                    val arg = mc.getArgument(0)
                    val ingExpr = if (repairSetterWrapsLambda) arg else {
                        val lam = arg as? LambdaExpr ?: fail("repair setter argument is not a lambda: $mc (${where(mc)})")
                        if (lam.parameters.isNotEmpty()) fail("repair setter lambda takes parameters: $mc (${where(mc)})")
                        lambdaBody(lam) ?: fail("repair setter lambda is not a single expression: $mc (${where(mc)})")
                    }
                    if (repairOverrides.put(targetKey, ingExpr) != null) {
                        fail("repair setter ${setter.nameAsString} called multiple times on $targetKey (${where(mc)})")
                    }
                }
            }
        } else if (repairFieldNames.size > 1) {
            fail("constructors disagree on repair ingredient field")
        }

        // Verify no code outside constructors, registerMethod, or repairSetter mutates any instance field of `type`.
        for (u in units) for (assign in u.findAll(AssignExpr::class.java)) {
            val target = assign.target
            val targetField = runCatching {
                (target as? FieldAccessExpr)?.resolve() ?: (target as? NameExpr)?.resolve()
            }.getOrNull()?.takeIf { it.isField }?.asField() ?: continue
            if (targetField.isStatic || targetField.declaringType().qualifiedName != name) continue
            val enclosingMethod = assign.findAncestor(MethodDeclaration::class.java).orElse(null)
            val enclosingCtor = assign.findAncestor(ConstructorDeclaration::class.java).orElse(null)
            val allowed = (enclosingCtor != null && enclosingCtor.parentNode.orElse(null) === type) ||
                (enclosingMethod != null && (enclosingMethod === registerMethod || enclosingMethod === repairSetter))
            if (!allowed) fail("instance field ${targetField.name} is mutated outside constructors/repair setter: $assign (${where(assign)})")
        }

        // Find EVERY `new WrapperType(...)` across the project; every one must be a `static final` field initializer.
        val creations = mutableListOf<Triple<CompilationUnit, VariableDeclarator, ObjectCreationExpr>>()
        for (u in units) for (creation in u.findAll(ObjectCreationExpr::class.java)) {
            if (exempt(creation)) continue
            if (qualified(creation.type) != name) continue
            if (creation.anonymousClassBody.isPresent) fail("anonymous subclass at ${where(creation)}")
            val variable = creation.parentNode.orElse(null) as? VariableDeclarator
            val fieldDecl = variable?.parentNode?.orElse(null) as? FieldDeclaration
            if (variable == null || fieldDecl == null || !fieldDecl.isStatic || !fieldDecl.isFinal || fieldDecl.variables.size != 1 ||
                variable.initializer.orElse(null) !== creation) {
                fail("instance constructed outside a static final field initializer: $creation (${where(creation)})")
            }
            creations += Triple(u, variable, creation)
        }
        if (creations.isEmpty()) fail("has no static final material instances")

        val materialType = "$helperPackage.LegacyArmorMaterial"
        val evaluated = mutableListOf<Triple<CompilationUnit, VariableDeclarator, Pair<Material, Int?>>>()

        fun bindWrapperCtor(
            ctor: ConstructorDeclaration,
            args: List<Expression>,
            fieldVals: MutableMap<String, Lazy<Any?>>,
            fieldExprs: MutableMap<String, Expression>,
            depth: Int = 0
        ): ConstructorDeclaration {
            if (depth > 8) fail("cyclic constructor delegation")
            val paramVals = ctor.parameters.mapIndexed { idx, p -> p.nameAsString to lazy { eval(args[idx], Env()) } }.toMap()
            val paramExprs = ctor.parameters.mapIndexed { idx, p -> p.nameAsString to args[idx] }.toMap()
            val ctorEnv = Env(paramVals)
            val stmts = ctor.body.statements
            var startIdx = 0
            var regCtor = ctor
            val first = stmts.firstOrNull() as? ExplicitConstructorInvocationStmt
            if (first != null) {
                startIdx = 1
                if (first.isThis) {
                    val targetCtor = type.constructors.singleOrNull { it.parameters.size == first.arguments.size && it.parameters.none { p -> p.isVarArgs } }
                        ?: fail("no unique ${first.arguments.size}-arg constructor for $first")
                    val resolvedArgs = first.arguments.map { a -> (a as? NameExpr)?.let { paramExprs[it.nameAsString] } ?: a }
                    regCtor = bindWrapperCtor(targetCtor, resolvedArgs, fieldVals, fieldExprs, depth + 1)
                } else if (first.arguments.isNotEmpty()) {
                    fail("constructor super call has arguments: $first")
                }
            }
            val removedLast = ctorRegisterCalls[ctor]?.first
            for (stmt in stmts.drop(startIdx)) {
                if (stmt === removedLast) continue
                val assign = (stmt as? ExpressionStmt)?.expression as? AssignExpr
                    ?: fail("constructor statement is not a field assignment: $stmt")
                val targetName = (assign.target as? FieldAccessExpr)?.takeIf { it.scope is ThisExpr }?.nameAsString?.takeIf { it in instanceFields }
                    ?: (assign.target as? NameExpr)?.nameAsString?.takeIf { it in instanceFields && it !in paramVals }
                    ?: fail("constructor assignment target is not an instance field: $stmt")
                if (assign.operator != AssignExpr.Operator.ASSIGN) fail("compound assignment in constructor: $stmt")
                fieldVals["this.$targetName"] = lazy { eval(assign.value, ctorEnv) }
                fieldExprs[targetName] = (assign.value as? NameExpr)?.let { paramExprs[it.nameAsString] } ?: assign.value
            }
            return regCtor
        }

        fun qualifyStaticField(expr: Expression): String {
            val resolved = runCatching { (expr as? FieldAccessExpr)?.resolve() ?: (expr as? NameExpr)?.resolve() }.getOrNull()
            if (resolved != null && resolved.isField && resolved.asField().isStatic) {
                return "${resolved.asField().declaringType().qualifiedName}.${resolved.asField().name}"
            }
            return expr.toString()
        }

        for ((creationUnit, variable, creation) in creations) {
            val ownerFqn = variable.findAncestor(ClassOrInterfaceDeclaration::class.java).orElseThrow().fullyQualifiedName.orElseThrow()
            val fieldName = variable.nameAsString
            val qualifiedField = "$ownerFqn.$fieldName"
            val ctor = type.constructors.singleOrNull { it.parameters.size == creation.arguments.size && it.parameters.none { p -> p.isVarArgs } }
                ?: fail("no unique ${creation.arguments.size}-arg constructor for $qualifiedField")
            val fieldVals = linkedMapOf<String, Lazy<Any?>>()
            val fieldExprs = linkedMapOf<String, Expression>()
            for ((fname, fvar) in instanceFields) {
                val init = fvar.initializer.orElse(null) ?: continue
                fieldVals["this.$fname"] = lazy { eval(init, Env()) }
                fieldExprs[fname] = init
            }
            val regCtor = bindWrapperCtor(ctor, creation.arguments.toList(), fieldVals, fieldExprs)
            val parsed = parsedRegistrations[regCtor]
                ?: fail("constructor ${regCtor.declarationAsString} has no registration call")
            var lambdaEnv = Env(fieldVals)
            for (local in parsed.locals) {
                val localVal = eval(local.initializer.orElseThrow(), lambdaEnv)
                lambdaEnv = Env(mapOf(local.nameAsString to lazyOf(localVal)), lambdaEnv)
            }
            val entryPath = runCatching { eval(parsed.call.getArgument(0), lambdaEnv) as? String }.getOrNull()
                ?: fail("registration path of $qualifiedField is not a source constant")
            require(PATH.matches(entryPath)) { "Armour material wrapper class $name: invalid registry path $entryPath for $qualifiedField" }
            val registry = Id(namespace, entryPath)
            require(materials.values.none { it.id == registry }) {
                "Armour material $qualifiedField registry id $registry collides with another project armour material"
            }

            val matCreation = parsed.creation
            val defenseRaw = runCatching { eval(matCreation.getArgument(0), lambdaEnv) as? Map<*, *> }.getOrNull()
                ?: fail("$qualifiedField: defense map is not a source constant: ${matCreation.getArgument(0)}")
            val knownPieces = PIECES.map { it.first }.toSet()
            for ((k, v) in defenseRaw) {
                if (k !is String || k !in knownPieces || v !is Int) {
                    fail("$qualifiedField: defense entry ($k -> $v) is not an ArmorItem.Type -> int")
                }
            }
            val defense = PIECES.take(4).map { (piece, _) -> (defenseRaw[piece] as? Int) ?: 0 }
            val bodyDefense = defenseRaw["BODY"] as? Int
            val enchantment = runCatching { eval(matCreation.getArgument(1), lambdaEnv) as? Int }.getOrNull()
                ?: fail("$qualifiedField: enchantment value is not an int constant")
            val rawSound = matCreation.getArgument(2)
            val soundExpr = fieldNameOf(rawSound)?.let { fieldExprs[it] } ?: rawSound
            require(soundExpr.findAll(LambdaExpr::class.java).isEmpty() && soundExpr.findAll(ObjectCreationExpr::class.java).isEmpty()) {
                "Armour material $qualifiedField: equip sound needs a holder reference: $soundExpr"
            }
            val soundText = qualifyStaticField(soundExpr)
            val rawRepair = matCreation.getArgument(3)
            val ingredientExpr = when {
                rawRepair is LambdaExpr -> {
                    if (rawRepair.parameters.isNotEmpty()) fail("$qualifiedField: repair supplier takes parameters")
                    lambdaBody(rawRepair) ?: fail("$qualifiedField: repair supplier is not a single expression")
                }
                fieldNameOf(rawRepair) != null -> {
                    val rf = fieldNameOf(rawRepair)!!
                    repairOverrides[qualifiedField] ?: run {
                        val defaultSupplier = fieldExprs[rf] as? LambdaExpr
                            ?: fail("$qualifiedField: repair field $rf has no default supplier lambda")
                        if (defaultSupplier.parameters.isNotEmpty()) fail("$qualifiedField: repair supplier takes parameters")
                        lambdaBody(defaultSupplier) ?: fail("$qualifiedField: repair supplier is not a single expression")
                    }
                }
                else -> fail("$qualifiedField: repair ingredient is neither a supplier lambda nor an instance field: $rawRepair")
            }
            var repair = repairTag(ingredientExpr, "armor/${ownerFqn.substringAfterLast('.').lowercase()}/${fieldName.lowercase()}", qualifiedField)
            val ingCall = (if (ingredientExpr is EnclosedExpr) ingredientExpr.inner else ingredientExpr) as? MethodCallExpr
            val ingTagArg = ingCall?.takeIf { it.nameAsString == "of" && it.arguments.size == 1 }?.getArgument(0)
            if (ingTagArg != null && !repair.startsWith("net.minecraft.tags.TagKey.create(")) {
                repair = qualifyStaticField(ingTagArg)
            }
            val layers = evalNativeLayers(matCreation.getArgument(4), qualifiedField, lambdaEnv)
            if (layers.isEmpty()) fail("$qualifiedField: declares no armour layers")
            val toughness = runCatching { (eval(matCreation.getArgument(5), lambdaEnv) as? Number)?.toFloat() }.getOrNull()
                ?: fail("$qualifiedField: toughness is not a numeric constant")
            val knockback = runCatching { (eval(matCreation.getArgument(6), lambdaEnv) as? Number)?.toFloat() }.getOrNull()
                ?: fail("$qualifiedField: knockback resistance is not a numeric constant")

            val material = Material(
                qualifiedField, registry, 0, defense, enchantment, soundText, toughness, knockback, repair, layers, null,
                holderExpression = "$qualifiedField.$holderGetterName()"
            )
            materials[qualifiedField] = material
            wrapperFields[qualifiedField] = holderGetterName
            evaluated += Triple(creationUnit, variable, material to bodyDefense)
        }

        // Remove registerField, registerMethod (or ctor registration statements), and event-bus registrations.
        replaced += registerField
        registerMethod?.let { replaced += it }
        removedCtorStmts.forEach { replaced += it }
        for (other in units) for (statement in other.findAll(ExpressionStmt::class.java)) {
            val registration = statement.expression as? MethodCallExpr ?: continue
            if (registration.nameAsString != "register" || registration.arguments.size != 1) continue
            val scope = registration.scope.orElse(null) as? FieldAccessExpr ?: registration.scope.orElse(null) as? NameExpr ?: continue
            val target = runCatching { if (scope is FieldAccessExpr) scope.resolve() else (scope as NameExpr).resolve() }.getOrNull() ?: continue
            if (!target.isField || target.asField().declaringType().qualifiedName != name || target.name != registerName) continue
            replaced += statement
            add(other) { statement.remove() }
        }
        for (other in units) for (reference in other.findAll(NameExpr::class.java).filter { it.nameAsString == registerName } +
                other.findAll(FieldAccessExpr::class.java).filter { it.nameAsString == registerName }) {
            if (exempt(reference)) continue
            val target = runCatching { if (reference is FieldAccessExpr) reference.resolve() else (reference as NameExpr).resolve() }.getOrNull() ?: continue
            if (target.isField && target.asField().declaringType().qualifiedName == name && target.name == registerName) {
                fail("the armor_material register is used beyond its event-bus registration: ${reference.parentNode.orElse(reference)} (${where(reference)})")
            }
        }

        bridgeUsed = true
        val helperDecl = """
            public ${type.nameAsString} modporter${'$'}withLegacyHolder($materialType modporterHolder) {
                this.$holderFieldName = modporterHolder;
                return this;
            }
        """.trimIndent()
        add(unit) {
            registerField.remove()
            registerMethod?.remove()
            removedCtorStmts.forEach { it.remove() }
            type.addMember(StaticJavaParser.parseBodyDeclaration(helperDecl))
        }
        for ((creationUnit, variable, pair) in evaluated) {
            val (material, bodyDefense) = pair
            val defenseArgs = if (bodyDefense != null) (material.defense + bodyDefense).joinToString(", ") else material.defense.joinToString(", ")
            val initText = "new $materialType(\"${material.id.namespace}\", \"${material.id.path}\", () -> new $TARGET_MATERIAL(0, " +
                "$materialType.defense($defenseArgs), ${material.enchantment}, ${material.sound}, ${material.toughness}F, " +
                "${material.knockback}F, ${material.repair}, $materialType.asset(\"${material.id.namespace}\", \"${material.id.path}\")), " +
                "java.util.List.of(${material.layers.joinToString(", ") { layer -> "new $materialType.Layer(net.minecraft.resources.Identifier.fromNamespaceAndPath(" +
                    "\"${layer.asset.namespace}\", \"${layer.asset.path}\"), \"${layer.suffix}\", ${layer.dyeable})" }}))"
            val creation = variable.initializer.orElseThrow()
            add(creationUnit) {
                val wrapped = MethodCallExpr(null, "modporter\$withLegacyHolder")
                variable.setInitializer(wrapped)
                wrapped.setScope(creation)
                wrapped.addArgument(StaticJavaParser.parseExpression<Expression>(initText))
            }
            notes += ReportNote("Armour materials",
                "$name: ${material.qualified} = 26.1.2 ArmorMaterial(wrapper material, defense " +
                    "${PIECES.take(4).zip(material.defense).joinToString { "${it.first.first} ${it.second}" }}, enchantment ${material.enchantment}, sound ${material.sound}, " +
                    "toughness ${material.toughness}, knockback ${material.knockback}, repair ${material.repair}, asset ${material.id}); 1.21.1 registry id ${material.id}")
        }
    }

    private fun evalNativeLayers(expression: Expression, where: String, env: Env = Env()): List<Layer> {
        val call = expression as? MethodCallExpr
            ?: throw IllegalArgumentException("Armour material $where layers is not List.of(...): $expression")
        val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
        val elements = when {
            owner == "java.util.List" && call.nameAsString == "of" -> call.arguments
            owner == "java.util.Collections" && call.nameAsString == "singletonList" && call.arguments.size == 1 -> call.arguments
            else -> throw IllegalArgumentException("Armour material $where layers is not a constant List.of/singletonList: $expression")
        }
        return elements.map { element ->
            val creation = element as? ObjectCreationExpr
                ?: throw IllegalArgumentException("Armour material $where layer entry is not new ArmorMaterial.Layer(...): $element")
            if (qualified(creation.type) != LAYER) {
                throw IllegalArgumentException("Armour material $where layer entry is not $LAYER: $creation")
            }
            when (creation.arguments.size) {
                1 -> {
                    val asset = runCatching { eval(creation.getArgument(0), env) as? Id }.getOrNull()
                        ?: throw IllegalArgumentException("Armour material $where layer asset is not a constant ResourceLocation: $creation")
                    Layer(asset, "", false)
                }
                3 -> {
                    val asset = runCatching { eval(creation.getArgument(0), env) as? Id }.getOrNull()
                        ?: throw IllegalArgumentException("Armour material $where layer asset is not a constant ResourceLocation: $creation")
                    val suffix = runCatching { eval(creation.getArgument(1), env) as? String }.getOrNull()
                        ?: throw IllegalArgumentException("Armour material $where layer suffix is not a string constant: $creation")
                    val dyeable = runCatching { eval(creation.getArgument(2), env) as? Boolean }.getOrNull()
                        ?: throw IllegalArgumentException("Armour material $where layer dyeable flag is not a boolean constant: $creation")
                    Layer(asset, suffix, dyeable)
                }
                else -> throw IllegalArgumentException("Armour material $where layer constructor arity: $creation")
            }
        }
    }

    /** Values of one Legacy constant: getName/getDurabilityForType/getDefenseForType/getEnchantmentValue/getToughness/getKnockbackResistance/getRepairIngredient. */
    private fun evaluate(owner: String, field: String, namespace: String, legacy: EnumDeclaration, constant: EnumConstantDeclaration, sound: String, dyeable: Boolean): Material {
        require(constant.classBody.isEmpty()) { "${legacy.nameAsString}.${constant.nameAsString} has a constant body" }
        val constructor = legacy.constructors.singleOrNull { it.parameters.size == constant.arguments.size }
            ?: throw IllegalArgumentException("${legacy.nameAsString} has no unique ${constant.arguments.size}-argument constructor")
        val arguments = constructor.parameters.mapIndexed { index, parameter -> parameter.nameAsString to lazy { eval(constant.arguments[index], Env()) } }.toMap()
        val constructorEnv = Env(arguments)
        val fields = linkedMapOf<String, Lazy<Any?>>()
        val assigned = linkedMapOf<String, Expression>()
        for (statement in constructor.body.statements) {
            val assignment = (statement as? ExpressionStmt)?.expression as? AssignExpr
                ?: throw IllegalArgumentException("${legacy.nameAsString} constructor statement is not a field assignment: $statement")
            val target = (assignment.target as? FieldAccessExpr)?.takeIf { it.scope is ThisExpr }?.nameAsString
                ?: (assignment.target as? NameExpr)?.nameAsString?.takeIf { it !in arguments }
                ?: throw IllegalArgumentException("${legacy.nameAsString} constructor assignment target: $statement")
            require(assignment.operator == AssignExpr.Operator.ASSIGN) { "${legacy.nameAsString} compound assignment: $statement" }
            fields["this.$target"] = lazy { eval(assignment.value, constructorEnv) }
            assigned[target] = assignment.value
        }
        val self = Env(fields)
        fun getter(name: String, vararg values: Any?): Any? {
            val method = legacy.methods.singleOrNull { it.nameAsString == name && it.parameters.size == values.size }
                ?: throw IllegalArgumentException("${legacy.nameAsString} has no unique $name(${values.size})")
            val returned = (method.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null)
                ?: throw IllegalArgumentException("${legacy.nameAsString}#$name is not a single return")
            return eval(returned, Env(method.parameters.mapIndexed { index, parameter -> parameter.nameAsString to lazyOf(values[index]) }.toMap(), self))
        }
        fun number(name: String, value: Any?): Number = (value as? Number)?.takeIf { value !is Failure }
            ?: throw IllegalArgumentException("${legacy.nameAsString}.${constant.nameAsString}#$name is not a number: $value")
        val asset = Id.parse(getter("getName") as? String ?: throw IllegalArgumentException("getName is not a string"), "${legacy.nameAsString}.${constant.nameAsString}")
        val durabilities = PIECES.take(4).map { (piece, _) -> number("getDurabilityForType($piece)", getter("getDurabilityForType", EnumConst(ARMOR_TYPE, piece))).toInt() }
        val multiplier = durabilities[0] / UNIT_DURABILITY.getValue("HELMET")
        PIECES.take(4).forEachIndexed { index, (piece, _) ->
            require(durabilities[index] == UNIT_DURABILITY.getValue(piece) * multiplier) {
                "${legacy.nameAsString}.${constant.nameAsString} durability ${durabilities} is not ArmorType#getDurability(m) for one multiplier"
            }
        }
        val body = runCatching { getter("getDurabilityForType", EnumConst(ARMOR_TYPE, "BODY")) }.getOrElse { throw IllegalArgumentException("BODY durability: ${it.message}") }
        val bodyFailure = when (body) {
            is Failure -> body.exception
            null -> "java.lang.NullPointerException"
            is Int -> { require(body == UNIT_DURABILITY.getValue("BODY") * multiplier) { "BODY durability $body is not ArmorType#getDurability($multiplier)" }; null }
            else -> throw IllegalArgumentException("BODY durability $body")
        }
        val defense = PIECES.take(4).map { (piece, _) -> number("getDefenseForType($piece)", getter("getDefenseForType", EnumConst(ARMOR_TYPE, piece))).let {
            require(it is Int) { "getDefenseForType($piece) is not an int" }; it.toInt() } }
        val enchantment = number("getEnchantmentValue", getter("getEnchantmentValue")).also { require(it is Int) { "getEnchantmentValue is not an int" } }.toInt()
        val toughness = number("getToughness", getter("getToughness")).toFloat()
        val knockback = number("getKnockbackResistance", getter("getKnockbackResistance")).toFloat()
        // getRepairIngredient(): `return this.f.get();` of a Supplier<Ingredient> field holding the constant's lambda.
        val repairMethod = legacy.methods.singleOrNull { it.nameAsString == "getRepairIngredient" && it.parameters.isEmpty() }
            ?: throw IllegalArgumentException("${legacy.nameAsString} has no getRepairIngredient()")
        val repairCall = (repairMethod.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr
        val supplier = repairCall?.takeIf { it.nameAsString == "get" && it.arguments.isEmpty() }?.scope?.orElse(null)?.let { eval(it, self) } as? LambdaValue
            ?: throw IllegalArgumentException("repair ingredient is not a supplier lambda of the constant")
        require(supplier.lambda.parameters.isEmpty()) { "repair supplier takes parameters" }
        val ingredient = lambdaBody(supplier.lambda) ?: throw IllegalArgumentException("repair supplier is not a single expression")
        val registry = Id(namespace, asset.path)
        require(NAMESPACE.matches(namespace)) { "register namespace $namespace" }
        val repair = repairTag(ingredient, "armor/${owner.substringAfterLast('.').lowercase()}/${field.lowercase()}", "$owner.$field")
        val toughnessText = toughness; val knockbackText = knockback
        val layers = if (dyeable) listOf(Layer(asset, "", true), Layer(asset, "_overlay", false)) else listOf(Layer(asset, "", false))
        return Material("$owner.$field", registry, multiplier, defense, enchantment, sound, toughnessText, knockbackText, repair,
            layers, bodyFailure)
    }

    private fun removeImports(unit: CompilationUnit) {
        val removable = unit.imports.filter { !it.isAsterisk && it.nameAsString in API }
        unit.imports.filter { it.isStatic && API.any { api -> it.nameAsString.startsWith("$api.") } }.forEach { imported ->
            throw IllegalArgumentException("Static import from the removed 1.21.1 armour API: $imported")
        }
        if (removable.isNotEmpty()) add(unit) { removable.forEach { it.remove() } }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Armour item classes.

    private fun armourTypes() {
        // Project classes whose superclass chain reaches ArmorItem, by their declared superclasses (an unresolvable
        // interface elsewhere in a class's ancestry must not hide it).
        val declared = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { !it.isInterface }
        var grown = true
        while (grown) {
            grown = false
            for (type in declared) {
                val name = type.fullyQualifiedName.orElse(null) ?: continue
                if (name in itemTypes) continue
                val parent = type.extendedTypes.singleOrNull()?.let(::qualified) ?: continue
                if (parent == ANIMAL_ARMOR_ITEM && failures.none { it.contains(type.nameAsString) }) {
                    failures += "1.21.1 AnimalArmorItem subclass ${type.nameAsString} has no armour transport yet (26.1.2 Item.Properties#wolfArmor/horseArmor)"
                }
                if (parent == ARMOR_ITEM || parent in itemTypes) { itemTypes[name] = type; grown = true }
            }
        }
        for (type in itemTypes.values) {
            for (method in type.methods) {
                val parameters = COMPONENT_MEMBERS[method.nameAsString] ?: continue
                if (method.parameters.size == parameters && !method.isStatic) {
                    // Public concrete `isValidRepairItem(ItemStack, ItemStack)` overrides are dispatched by Neo2612RepairContracts
                    // (LegacyRepairPredicates + LegacyAnvilRepairMixin), preserving exact 1.21.1 anvil semantics.
                    if (method.nameAsString == "isValidRepairItem" && method.isPublic && method.body.isPresent &&
                        method.parameters.all { qualifiedOf(it.type) == "net.minecraft.world.item.ItemStack" }) {
                        continue
                    }
                    failures +=
                        "Armour item ${type.nameAsString} overrides 1.21.1 ArmorItem#${method.nameAsString}, which 26.1.2 replaced by the " +
                            "EQUIPPABLE/REPAIRABLE/ENCHANTABLE components the material fixes per item; the override would stop affecting the game"
                }
            }
        }
        clientArmourHooks()
    }

    private fun clientArmourHooks() {
        for (unit in units) {
            if (unit.findAll(MethodDeclaration::class.java).none { it.nameAsString in CLIENT_ARMOUR_HOOKS }) continue
            val bodies = unit.findAll(ClassOrInterfaceDeclaration::class.java).filter { type ->
                type.implementedTypes.any { qualified(it) == CLIENT_ITEM_EXTENSIONS } }.map { it to it.members } +
                unit.findAll(ObjectCreationExpr::class.java).filter { it.anonymousClassBody.isPresent && qualified(it.type) == CLIENT_ITEM_EXTENSIONS }
                    .map { it to it.anonymousClassBody.get() }
            for ((owner, members) in bodies) for (member in members) {
                val method = member as? MethodDeclaration ?: continue
                if (method.nameAsString == "getHumanoidArmorModel" && method.parameters.size == 4) {
                    attempt { humanoidArmorModel(unit, owner, method) }
                    continue
                }
                if (method.nameAsString in CLIENT_ARMOUR_HOOKS) failures +=
                    "1.21.1 IClientItemExtensions#${method.nameAsString} (${where(owner)}) has no exact 26.1.2 transport yet: 26.1.2 calls " +
                        "getHumanoidArmorModel/getGenericArmorModel(ItemStack, EquipmentClientInfo.LayerType, Model) without the wearer and with " +
                        "the layer type in place of the slot, getArmorLayerTintColor per EquipmentClientInfo.Layer, and never calls setupModelAnimations" +
                        (if (method.findAll(NameExpr::class.java).any { it.nameAsString == method.parameters.firstOrNull()?.nameAsString } &&
                            method.nameAsString in setOf("getHumanoidArmorModel", "getGenericArmorModel")) "; this override reads the wearer" else "")
            }
        }
    }

    /**
     * 1.21.1 `getHumanoidArmorModel(LivingEntity, ItemStack, EquipmentSlot, HumanoidModel<?> default)` -> 26.1.2
     * `getHumanoidArmorModel(ItemStack, LayerType, Model original)`. 1.21.1 asked only for an ArmorItem drawn in its own slot,
     * which is the 26.1.2 stack's EQUIPPABLE slot (HumanoidArmorLayer#shouldRender). A returned default stays the original;
     * any other returned legacy model is drawn through the entity family's LegacyArmorModelAdapter with 1.21.1
     * copyModelProperties semantics. 26.1.2 passes no wearer, so an override reading it needs the entity family's wearer route.
     */
    // A library can pass the four hook arguments straight through a nullable
    // project SAM. Keep its original-model parameter and return value native
    // together. A legacy humanoid proxy would lose the original's identity.
    private fun armorForwarder(method: MethodDeclaration): Pair<MethodCallExpr, MethodDeclaration>? {
        val branch = method.body.orElse(null)?.statements?.singleOrNull() as? IfStmt ?: return null
        val condition = branch.condition as? BinaryExpr ?: return null
        if (condition.operator != BinaryExpr.Operator.NOT_EQUALS || !condition.right.isNullLiteralExpr) return null
        val getter = condition.left as? MethodCallExpr ?: return null
        if (getter.arguments.isNotEmpty() || getter.scope.orElse(null) !is NameExpr) return null
        val call = (branch.thenStmt as? ReturnStmt)?.expression?.orElse(null) as? MethodCallExpr ?: return null
        val fallback = (branch.elseStmt.orElse(null) as? ReturnStmt)?.expression?.orElse(null) as? NameExpr ?: return null
        if (call.scope.orElse(null) != getter || call.nameAsString != method.nameAsString ||
            call.arguments.map { (it as? NameExpr)?.nameAsString } != method.parameters.map { it.nameAsString } ||
            fallback.nameAsString != method.getParameter(3).nameAsString) return null
        val binding = runCatching { Neo2612Resolution.method(call, types).declaringType().qualifiedName }.getOrNull()
            ?: return null
        val contract = units.asSequence().flatMap { it.types.asSequence() }.filterIsInstance<ClassOrInterfaceDeclaration>()
            .singleOrNull { it.isInterface && it.fullyQualifiedName.orElse(null) == binding } ?: return null
        if (contract.extendedTypes.isNotEmpty() || contract.typeParameters.isNotEmpty()) return null
        val callback = contract.methods.singleOrNull() ?: return null
        val humanoid = "net.minecraft.client.model.HumanoidModel"
        val signature = listOf("net.minecraft.world.entity.LivingEntity", "net.minecraft.world.item.ItemStack", SLOT, humanoid)
        if (callback.nameAsString != method.nameAsString || callback.body.isPresent || callback.isStatic ||
            listOf(method, callback).any { m ->
                qualifiedOf(m.type) != humanoid || m.parameters.map { qualifiedOf(it.type) } != signature
            }) return null
        return call to callback
    }

    private fun humanoidArmorModel(unit: CompilationUnit, owner: Node, method: MethodDeclaration) {
        val (living, stack, slot, default) = method.parameters.map { it.nameAsString }
        val body = method.body.orElseThrow { IllegalArgumentException("abstract getHumanoidArmorModel") }
        val hook = "1.21.1 IClientItemExtensions#getHumanoidArmorModel (${where(owner)})"
        val wearerRead = body.findAll(NameExpr::class.java).any { it.nameAsString == living }
        require(!wearerRead || armorWearer) {
            "$hook reads the wearer, which 26.1.2 getHumanoidArmorModel(ItemStack, EquipmentClientInfo.LayerType, Model) does not pass; it needs the " +
                "entity family's LegacyArmorWearer.current() (the wearer of the armour being drawn), which this build does not provide"
        }
        require(body.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString in setOf(living, stack, slot, default) }) {
            "$hook reassigns a parameter"
        }
        require(armorModelAdapter) {
            "$hook needs the entity family's LegacyArmorModelAdapter (a 1.21.1 humanoid model as the 26.1.2 armour Model, with 1.21.1 " +
                "copyModelProperties semantics), which this build does not provide"
        }
        require(body.findAll(LambdaExpr::class.java).isEmpty() && body.findAll(ClassOrInterfaceDeclaration::class.java).isEmpty() &&
            body.findAll(ObjectCreationExpr::class.java).none { it.anonymousClassBody.isPresent }) { "$hook: nested code bodies" }
        val returns = body.findAll(ReturnStmt::class.java)
        val forward = armorForwarder(method)
        if (forward != null) {
            val (_, callback) = forward
            val original = callback.getParameter(3)
            layeredClaims.add(original.type)
            layeredClaims.add(callback.type)
            add(callback.findCompilationUnit().orElseThrow()) {
                original.setType(StaticJavaParser.parseType("net.minecraft.client.model.Model"))
                callback.setType(StaticJavaParser.parseType("net.minecraft.client.model.Model"))
            }
        }
        for (read in body.findAll(NameExpr::class.java).filter { it.nameAsString == default }) {
            if (forward != null && read === forward.first.getArgument(3)) continue
            require((read.parentNode.orElse(null) as? ReturnStmt)?.expression?.orElse(null) === read) { "$hook reads the default model beyond returning it: ${read.parentNode.orElse(read)}" }
        }
        val projectTypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.associateBy { it.fullyQualifiedName.orElse(null) }

        /**
         * A static field of this project initialized optionally to `null` or `new X(...)` and assigned only `new X(...)`
         * never holds the 1.21.1 default armour model. Returns (types, mayBeNull) or null when unproven.
         */
        fun legacyStaticProvenance(expression: Expression): Pair<List<ClassOrInterfaceType>, Boolean>? {
            val resolved = runCatching { (expression as? NameExpr)?.resolve() ?: (expression as? FieldAccessExpr)?.resolve() }.getOrNull()
            val field = resolved?.takeIf { it.isField }?.asField()
            val (ownerFqn, fieldName) = when {
                field != null -> field.declaringType().qualifiedName to field.name
                expression is NameExpr && resolved?.isEnumConstant == true -> {
                    // JavaParser leaks switch selector enum constants into case bodies; prefer a matching static field on the enclosing class.
                    val ownerDecl = expression.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null)
                    val ownerFqn = ownerDecl?.fullyQualifiedName?.orElse(null)
                    if (ownerFqn != null && ownerDecl.fields.any { it.isStatic && it.variables.any { v -> v.nameAsString == expression.nameAsString } }) {
                        ownerFqn to expression.nameAsString
                    } else null
                }
                else -> null
            } ?: return null
            val declarator = projectTypes[ownerFqn]?.fields?.asSequence()
                ?.flatMap { it.variables.asSequence() }
                ?.firstOrNull { it.nameAsString == fieldName }
                ?: field?.let {
                    val node = it.toAst().orElse(null)
                    (node as? VariableDeclarator) ?: (node as? FieldDeclaration)?.variables?.singleOrNull { v -> v.nameAsString == fieldName }
                } ?: return null
            val declaration = declarator.parentNode.orElse(null) as? FieldDeclaration ?: return null
            if (!declaration.isStatic) return null
            val init = declarator.initializer.orElse(null)
            if (init != null && init !is ObjectCreationExpr && init !is NullLiteralExpr) return null
            val assigns = units.flatMap { it.findAll(AssignExpr::class.java) }.filter { assign ->
                val target = assign.target
                (target is NameExpr || target is FieldAccessExpr) && (target as com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>).nameAsString == fieldName &&
                    runCatching { (if (target is NameExpr) target.resolve() else (target as FieldAccessExpr).resolve()).let {
                        it.isField && it.asField().declaringType().qualifiedName == ownerFqn } }.getOrDefault(false)
            }
            if (!assigns.all { it.value is ObjectCreationExpr }) return null
            val typesList = assigns.mapNotNull { (it.value as? ObjectCreationExpr)?.type } + listOfNotNull((init as? ObjectCreationExpr)?.type)
            if (typesList.isEmpty()) return null
            val mayBeNull = init is NullLiteralExpr
            return typesList to mayBeNull
        }

        /**
         * Recursively proves that [expression] can only evaluate to project-created legacy armour models (or `null`),
         * never the 1.21.1 default armour model. Returns `(createdModelTypes, mayBeNull)` or `null` if unproven.
         */
        fun proveLegacyModel(
            expression: Expression,
            enclosing: MethodDeclaration,
            visited: Set<MethodDeclaration>,
            receiverProven: Pair<List<ClassOrInterfaceType>, Boolean>? = null
        ): Pair<List<ClassOrInterfaceType>, Boolean>? =
            when (expression) {
                is ObjectCreationExpr -> listOf(expression.type) to false
                is NullLiteralExpr -> emptyList<ClassOrInterfaceType>() to true
                is ThisExpr -> receiverProven
                is EnclosedExpr -> proveLegacyModel(expression.inner, enclosing, visited, receiverProven)
                is CastExpr -> proveLegacyModel(expression.expression, enclosing, visited, receiverProven)
                is ConditionalExpr -> {
                    val left = proveLegacyModel(expression.thenExpr, enclosing, visited, receiverProven)
                    val right = proveLegacyModel(expression.elseExpr, enclosing, visited, receiverProven)
                    if (left != null && right != null) (left.first + right.first) to (left.second || right.second) else null
                }
                is SwitchExpr -> {
                    val allTypes = mutableListOf<ClassOrInterfaceType>()
                    var nullable = false
                    var ok = expression.entries.isNotEmpty()
                    for (entry in expression.entries) {
                        if (!ok) break
                        val stmts = entry.statements
                        when {
                            stmts.size == 1 && stmts[0] is ExpressionStmt -> {
                                val res = proveLegacyModel((stmts[0] as ExpressionStmt).expression, enclosing, visited, receiverProven)
                                if (res == null) ok = false else { allTypes += res.first; nullable = nullable || res.second }
                            }
                            stmts.size == 1 && stmts[0] is ThrowStmt -> Unit
                            stmts.size == 1 && stmts[0] is BlockStmt -> {
                                val block = stmts[0] as BlockStmt
                                val yields = block.findAll(YieldStmt::class.java).filter { y ->
                                    generateSequence(y.parentNode.orElse(null)) { it.parentNode.orElse(null) }
                                        .firstOrNull { it is SwitchExpr } === expression
                                }
                                if (yields.isEmpty() && block.findAll(ThrowStmt::class.java).isEmpty()) ok = false
                                for (y in yields) {
                                    val res = proveLegacyModel(y.expression, enclosing, visited, receiverProven)
                                    if (res == null) { ok = false; break }
                                    allTypes += res.first; nullable = nullable || res.second
                                }
                            }
                            else -> ok = false
                        }
                    }
                    if (ok) allTypes to nullable else null
                }
                is NameExpr, is FieldAccessExpr -> {
                    legacyStaticProvenance(expression) ?: (expression as? NameExpr)?.let { nameExpr ->
                        val bodyScope = enclosing.body.orElse(null)
                        val decl = bodyScope?.findAll(VariableDeclarator::class.java)
                            ?.singleOrNull { it.nameAsString == nameExpr.nameAsString }
                        val init = decl?.initializer?.orElse(null)
                        val reassigned = decl != null && bodyScope != null &&
                            bodyScope.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == decl.nameAsString }
                        if (!reassigned && init != null) proveLegacyModel(init, enclosing, visited, receiverProven) else null
                    }
                }
                is MethodCallExpr -> {
                    if (expression.arguments.any { arg -> arg.findAll(NameExpr::class.java).any { it.nameAsString == default } }) {
                        null
                    } else {
                        val resolvedCallee = runCatching { expression.resolve() }.getOrNull()
                        val calleeOwner = resolvedCallee?.declaringType()?.qualifiedName
                        fun proveCalleeMethod(callee: MethodDeclaration, nextReceiver: Pair<List<ClassOrInterfaceType>, Boolean>?): Pair<List<ClassOrInterfaceType>, Boolean>? {
                            val calleeBody = callee.body.orElse(null)
                            if (callee in visited || calleeBody == null ||
                                calleeBody.findAll(LambdaExpr::class.java).isNotEmpty() ||
                                calleeBody.findAll(ClassOrInterfaceDeclaration::class.java).isNotEmpty() ||
                                calleeBody.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) {
                                return null
                            }
                            val calleeReturns = calleeBody.findAll(ReturnStmt::class.java)
                            if (calleeReturns.isEmpty()) return null
                            val allTypes = mutableListOf<ClassOrInterfaceType>()
                            var nullable = false
                            for (ret in calleeReturns) {
                                val retExpr = ret.expression.orElse(null) ?: return null
                                val res = proveLegacyModel(retExpr, callee, visited + callee, nextReceiver) ?: return null
                                allTypes += res.first
                                nullable = nullable || res.second
                            }
                            return allTypes to nullable
                        }
                        if (resolvedCallee != null && resolvedCallee.isStatic) {
                            val callee = if (calleeOwner != null) {
                                projectTypes[calleeOwner]?.methods?.singleOrNull { m ->
                                    m.isStatic && m.nameAsString == resolvedCallee.name && m.parameters.size == resolvedCallee.numberOfParams
                                }
                            } else null
                            callee?.let { proveCalleeMethod(it, null) }
                        } else if (resolvedCallee != null && !resolvedCallee.isStatic && expression.scope.isPresent) {
                            // Fluent/instance method on a proven legacy model (e.g. `MODEL.withAnimations(entity)` returning `this`).
                            val recProven = proveLegacyModel(expression.scope.get(), enclosing, visited, receiverProven)
                            if (recProven == null || recProven.first.isEmpty()) {
                                null
                            } else {
                                fun findVirtualImpl(startFqn: String): MethodDeclaration? {
                                    var cur = projectTypes[startFqn]
                                    while (cur != null) {
                                        cur.methods.singleOrNull { m ->
                                            !m.isStatic && m.nameAsString == resolvedCallee.name && m.parameters.size == resolvedCallee.numberOfParams
                                        }?.let { return it }
                                        cur = cur.extendedTypes.singleOrNull()?.let(::qualified)?.let { projectTypes[it] }
                                    }
                                    return null
                                }
                                val targetFqns = linkedSetOf<String>()
                                var allResolved = true
                                for (t in recProven.first) {
                                    val q = qualified(t)
                                    if (q == null || q !in projectTypes) { allResolved = false; break }
                                    targetFqns += q
                                    // Also include any project subclasses that could override the instance method.
                                    for ((subFqn, subDecl) in projectTypes) {
                                        if (subFqn == null || subFqn in targetFqns) continue
                                        var p = subDecl.extendedTypes.singleOrNull()?.let(::qualified)
                                        while (p != null) {
                                            if (p == q) { targetFqns += subFqn; break }
                                            p = projectTypes[p]?.extendedTypes?.singleOrNull()?.let(::qualified)
                                        }
                                    }
                                }
                                if (!allResolved || targetFqns.isEmpty()) null else {
                                    val allTypes = mutableListOf<ClassOrInterfaceType>()
                                    var nullable = false
                                    var ok = true
                                    for (fqn in targetFqns) {
                                        val impl = findVirtualImpl(fqn)
                                        val res = impl?.let { proveCalleeMethod(it, recProven) }
                                        if (res == null) { ok = false; break }
                                        allTypes += res.first
                                        nullable = nullable || res.second
                                    }
                                    if (ok) allTypes to nullable else null
                                }
                            }
                        } else null
                    }
                }
                else -> null
            }

        val ownDraws = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ReturnStmt, Boolean>())
        val nullableReturns = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<ReturnStmt, Boolean>())
        for (statement in returns) {
            val value = statement.expression.orElseThrow()
            if (value === forward?.first) continue
            if ((value as? NameExpr)?.nameAsString == default) continue
            val proven = proveLegacyModel(value, method, setOf(method))
                ?: throw IllegalArgumentException("$hook returns `$value`, which may be the 1.21.1 default model; its 26.1.2 counterpart cannot be proven")
            if (proven.second) nullableReturns += statement
            // A model drawing itself in renderToBuffer (own geometry, light or colour) is drawn by that method at draw time
            // (LegacyArmorModelAdapter.drawing); for a model inheriting the 1.21.1 AgeableListModel draw both forms draw the same.
            for (type in proven.first) {
                var current = projectTypes[qualified(type)]
                while (current != null) {
                    val declaration: ClassOrInterfaceDeclaration = current
                    if (declaration.methods.any { it.nameAsString == "renderToBuffer" }) ownDraws += statement
                    current = declaration.extendedTypes.singleOrNull()?.let(::qualified)?.let { projectTypes[it] }
                }
            }
        }
        val entityPackage = "com.modporter.generated.$modId.v2612.client.entity"
        val adapter = "$entityPackage.LegacyArmorModelAdapter"
        val slotRead = body.findAll(NameExpr::class.java).any { it.nameAsString == slot }
        if (wearerRead) wearerUsed = true
        add(unit) {
            if (wearerRead) {
                // 1.21.1 asked only while drawing a wearer's armour; 26.1.2 draws it between RenderLivingEvent.Pre and Post of that wearer.
                body.addStatement(0, StaticJavaParser.parseStatement("if ($living == null) throw new IllegalStateException(" +
                    "\"1.21.1 getHumanoidArmorModel was asked only while a wearer's armour was drawn\");"))
                body.addStatement(0, StaticJavaParser.parseStatement("net.minecraft.world.entity.LivingEntity $living = $entityPackage.LegacyArmorWearer.current();"))
            }
            for (statement in returns) {
                val value = statement.expression.get()
                if ((value as? NameExpr)?.nameAsString == default) statement.setExpression(NameExpr("modporterOriginal"))
                else if (forward != null && value === forward.first) forward.first.setArgument(3, NameExpr("modporterOriginal"))
                else {
                    val adapterMethod = when {
                        statement in ownDraws && statement in nullableReturns -> "drawingOrOriginal"
                        statement in ownDraws -> "drawing"
                        statement in nullableReturns -> "ofOrOriginal"
                        else -> "of"
                    }
                    statement.setExpression(StaticJavaParser.parseExpression<Expression>(
                        "$adapter.$adapterMethod(VALUE, modporterOriginal, $slot)").also { call ->
                        (call as MethodCallExpr).setArgument(0, value)
                    })
                }
            }
            body.addStatement(0, StaticJavaParser.parseStatement("net.minecraft.world.entity.EquipmentSlot $slot = " +
                "$stack.get(net.minecraft.core.component.DataComponents.EQUIPPABLE).slot();"))
            method.setType(StaticJavaParser.parseType("net.minecraft.client.model.Model"))
            method.setParameters(com.github.javaparser.ast.NodeList(
                com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("net.minecraft.world.item.ItemStack"), stack),
                com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("net.minecraft.client.resources.model.EquipmentClientInfo.LayerType"), "modporterLayerType"),
                com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("net.minecraft.client.model.Model"), "modporterOriginal")))
        }
        notes += ReportNote("Armour client hooks", "${where(owner)}: 1.21.1 getHumanoidArmorModel(wearer, stack, slot, default) -> 26.1.2 " +
            "getHumanoidArmorModel(stack, layerType, original); the slot is the stack's EQUIPPABLE slot (1.21.1 asked only in that slot)" +
            (if (slotRead) "" else ", unread") + (if (wearerRead) "; the wearer is LegacyArmorWearer.current(), the living entity whose armour " +
                "is being drawn (an IllegalStateException outside that, where 1.21.1 never asked)" else "") +
            if (forward != null) "; the project callback receives and returns native models, preserving the default model by identity"
            else "; a returned legacy model is drawn through LegacyArmorModelAdapter, the default is the original")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Item bindings, texture overrides and equipment assets.

    private data class Binding(val creation: ObjectCreationExpr, val type: ClassOrInterfaceDeclaration?, val material: Any?, val piece: EnumConst, val fields: Map<String, Lazy<Any?>>)

    private fun bind(creation: ObjectCreationExpr): Binding {
        val qualifiedName = qualified(creation.type)
        val arguments = creation.arguments.map { argument -> lazy { eval(argument, Env()) } }
        val fields = linkedMapOf<String, Lazy<Any?>>()
        val (material, piece) = if (qualifiedName == ARMOR_ITEM) {
            require(arguments.size == 3) { "ArmorItem creation $creation" }
            arguments[0] to arguments[1]
        } else chain(itemTypes.getValue(qualifiedName!!), arguments, fields)
        val pieceValue = runCatching { piece.value }.getOrElse { throw IllegalArgumentException("armour type of $creation is not a source constant: ${it.message}") } as? EnumConst
        require(pieceValue != null && pieceValue.type == ARMOR_TYPE) { "armour type of $creation is not an ArmorItem.Type constant" }
        val materialValue = runCatching { material.value }.getOrElse { throw IllegalArgumentException("armour material of $creation: ${it.message}") }
        return Binding(creation, if (qualifiedName == ARMOR_ITEM) null else itemTypes.getValue(qualifiedName!!), materialValue, pieceValue, fields)
    }

    /** Follows explicit constructor invocations to the ArmorItem super call: its material and type arguments. */
    private fun chain(type: ClassOrInterfaceDeclaration, arguments: List<Lazy<Any?>>, fields: MutableMap<String, Lazy<Any?>>): Pair<Lazy<Any?>, Lazy<Any?>> {
        val constructor = type.constructors.singleOrNull { it.parameters.size == arguments.size && it.parameters.none { parameter -> parameter.isVarArgs } }
            ?: throw IllegalArgumentException("${type.nameAsString} has no unique ${arguments.size}-argument constructor")
        val env = Env(constructor.parameters.mapIndexed { index, parameter -> parameter.nameAsString to arguments[index] }.toMap())
        val statements = constructor.body.statements
        val invocation = statements.firstOrNull() as? ExplicitConstructorInvocationStmt
            ?: throw IllegalArgumentException("${type.nameAsString} constructor has no explicit super(...) call")
        for (statement in statements.drop(1)) {
            val assignment = (statement as? ExpressionStmt)?.expression as? AssignExpr ?: continue
            val target = (assignment.target as? FieldAccessExpr)?.takeIf { it.scope is ThisExpr }?.nameAsString ?: continue
            if (assignment.operator == AssignExpr.Operator.ASSIGN) fields["this.$target"] = lazy { eval(assignment.value, env) }
        }
        val next = invocation.arguments.map { argument -> lazy { eval(argument, env) } }
        if (invocation.isThis) return chain(type, next, fields)
        val parent = type.extendedTypes.singleOrNull() ?: throw IllegalArgumentException("${type.nameAsString} has no superclass")
        val parentName = qualified(parent)
        if (parentName == ARMOR_ITEM) {
            require(next.size == 3) { "${type.nameAsString} super call $invocation" }
            return next[0] to next[1]
        }
        val parentType = itemTypes[parentName] ?: throw IllegalArgumentException("${type.nameAsString} extends $parentName outside this project")
        return chain(parentType, next, fields)
    }

    private fun override(type: ClassOrInterfaceDeclaration?): MethodDeclaration? {
        var current = type
        while (current != null) {
            current.methods.singleOrNull { it.nameAsString == "getArmorTexture" && it.parameters.size == 5 }?.let { return it }
            current = current.extendedTypes.singleOrNull()?.let(::qualified)?.let { itemTypes[it] }
        }
        return null
    }

    private fun execute(statement: Statement, env: Env): Any? = when (statement) {
        is ReturnStmt -> eval(statement.expression.orElseThrow { Unevaluable("bare return") }, env)
        is BlockStmt -> {
            var result: Any? = NoResult
            var scope = env
            for (child in statement.statements) {
                // `T name = value;`: an effectively final local, evaluated where it is declared.
                val declaration = (child as? ExpressionStmt)?.expression as? VariableDeclarationExpr
                if (declaration != null) {
                    val variable = declaration.variables.singleOrNull() ?: throw Unevaluable("declaration $child")
                    val method = child.findAncestor(MethodDeclaration::class.java).orElse(null)
                    if (method == null || method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == variable.nameAsString } ||
                        method.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString == variable.nameAsString && it.operator.name.contains("CREMENT") }) {
                        throw Unevaluable("local ${variable.nameAsString} is reassigned")
                    }
                    val value = eval(variable.initializer.orElseThrow { Unevaluable("uninitialized local ${variable.nameAsString}") }, scope)
                    scope = Env(mapOf(variable.nameAsString to lazyOf(value)), scope)
                    continue
                }
                result = execute(child, scope)
                if (result !== NoResult) break
            }
            result
        }
        is IfStmt -> {
            val condition = eval(statement.condition, env) as? Boolean ?: throw Unevaluable("condition ${statement.condition}")
            val branch = if (condition) statement.thenStmt else statement.elseStmt.orElse(null)
            if (branch == null) NoResult else execute(branch, env)
        }
        else -> throw Unevaluable("statement $statement")
    }

    private fun textures() {
        if (itemTypes.isEmpty() && materials.isEmpty()) return
        val bindings = mutableListOf<Binding>()
        for (unit in units) for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
            if (exempt(creation)) continue
            val name = qualified(creation.type) ?: continue
            if (name != ARMOR_ITEM && name !in itemTypes) continue
            attempt {
                require(creation.anonymousClassBody.isEmpty) { "Anonymous armour item subclass needs an explicit contract: $creation (${where(creation)})" }
                bindings += try { bind(creation) } catch (failure: IllegalArgumentException) {
                    throw IllegalArgumentException("Armour item ${creation.type} (${where(creation)}) has no static material binding: ${failure.message}")
                }
            }
        }
        val overrides = itemTypes.values.mapNotNull { type -> type.methods.singleOrNull { it.nameAsString == "getArmorTexture" && it.parameters.size == 5 } }
        val resolved = IdentityHashMap<MethodDeclaration, Boolean>()
        // material -> layer type -> layer index -> textures
        val drawn = linkedMapOf<Material, MutableMap<String, MutableMap<Int, MutableSet<Id>>>>()
        // Overrides that stay stack-dependent, and whether every return of one is a non-null 1.21.1 ResourceLocation factory.
        val dynamic = IdentityHashMap<MethodDeclaration, Boolean>()
        val dynamicTypes = linkedSetOf<ClassOrInterfaceDeclaration>()
        for (binding in bindings) attempt {
            val material = when (val value = binding.material) {
                is MaterialRef -> value.material
                else -> throw IllegalArgumentException("Armour item ${binding.creation.type} (${where(binding.creation)}) uses material $value, which is not a ported armour material")
            }
            val (piece, slot) = PIECES.single { it.first == binding.piece.name }
            require(piece != "BODY") { "Armour item ${binding.creation.type} (${where(binding.creation)}) is a BODY piece; 26.1.2 body armour needs wolf/horse equipment layers" }
            val layerType = if (slot == "LEGS") "humanoid_leggings" else "humanoid"
            val method = override(binding.type)
            require(material.layers.isNotEmpty()) {
                "Armour material ${material.qualified} declares no layers"
            }
            for ((index, layer) in material.layers.withIndex()) {
                val static = if (method == null || method in dynamic) null else try { staticTexture(method, binding, material, layer, slot) }
                    catch (failure: IllegalArgumentException) {
                        require(material.layers.size == 1) {
                            "Armour material ${material.qualified} has ${material.layers.size} layers and stack-dependent getArmorTexture; multi-layer stack-dependent overrides need per-layer texture transport"
                        }
                        dynamic[method] = dynamicOverride(method, binding, failure)
                        null
                    }
                if (method != null && method in dynamic) {
                    dynamicTypes += binding.type!!
                    // The asset's own texture is drawn only where the override returns null.
                    val drawnDefault = if (dynamic.getValue(method)) null else layer.texture(slot == "LEGS")
                    if (material.vanilla) continue
                    drawn.getOrPut(material) { linkedMapOf() }.getOrPut(layerType) { linkedMapOf() }.getOrPut(index) { linkedSetOf() }.also { set -> drawnDefault?.let { set += it } }
                    continue
                }
                if (method != null) resolved[method] = true
                val texture = static ?: layer.texture(slot == "LEGS")
                if (material.vanilla) {
                    // The vanilla asset draws the vanilla layer texture; another static texture needs the item's own asset.
                    if (texture != layer.texture(slot == "LEGS")) {
                        (itemAssets.firstOrNull { it.creation === binding.creation } ?: ItemAsset(binding.creation, material, linkedMapOf()).also { itemAssets += it })
                            .textures[layerType] = texture
                    }
                    continue
                }
                drawn.getOrPut(material) { linkedMapOf() }.getOrPut(layerType) { linkedMapOf() }.getOrPut(index) { linkedSetOf() } += texture
            }
        }
        for (type in dynamicTypes) attempt { mergeTextureExtension(type) }
        for (method in overrides.filter { it !in dynamic }) {
            replaced += method
            add(method.findCompilationUnit().orElseThrow()) { method.remove() }
        }
        for (method in dynamic.keys) {
            dynamicTextures += ownerName(method)
            notes += ReportNote("Armour textures", "${ownerName(method)}#getArmorTexture reads the stack, so it stays the item's 1.21.1 hook; the item's " +
                "registered 26.1.2 client extension answers IClientItemExtensions#getArmorTexture(stack, layerType, layer, default) with it through " +
                "LegacyArmorTextures (slot: the stack's own; inner model: the leggings layer; the 1.21.1 wearer, never read, is null)")
        }
        // Nothing may call the removed 1.21.1 hook directly.
        for (unit in units) for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == "getArmorTexture" && it.arguments.size == 5 }) {
            if (exempt(call)) continue
            failures += "Direct call of the 1.21.1 IItemExtension#getArmorTexture hook has no 26.1.2 equivalent: $call (${where(call)})"
        }
        assets(drawn)
        for (asset in itemAssets) attempt { itemAsset(asset) }
        if (plannedItemAssets.isNotEmpty()) attempt { itemAssetIdentity() }
        assetMixins()
    }

    /** A project armour item with a vanilla 1.21.1 material whose static getArmorTexture override draws other textures. */
    private class ItemAsset(val creation: ObjectCreationExpr, val material: Material, val textures: MutableMap<String, Id>)

    /**
     * 1.21.1 drew [asset]'s item with the vanilla material's layers, each through the item's static getArmorTexture override.
     * 26.1.2 draws the item's EQUIPPABLE asset, so the item gets its own equipment asset `<item namespace>:<item path>` holding
     * pixel-identical copies of the textures the override returned, per layer type it is drawn with. The asset is attached at
     * the item's creation by wrapping its material argument (`LegacyArmorMaterial.withItemAsset`): the wrapper keeps the
     * material's registry key, value and layers (so `equals`/`is`/trims by material stay those of the vanilla material) and
     * only sets the EQUIPPABLE asset.
     */
    private fun itemAsset(asset: ItemAsset) {
        val creation = asset.creation
        val what = "Armour item ${creation.type} (${where(creation)}) with the vanilla 1.21.1 material ${asset.material.id} draws ${asset.textures.values.toSet()}"
        val item = registeredItemId(creation)?.let { Id.parse(it, creation) } ?: throw IllegalArgumentException(
            "$what; its 26.1.2 per-item equipment asset is named after the item's registry id, and this creation is not the only factory of one literal item registration")
        val index = materialArgument(creation) ?: throw IllegalArgumentException(
            "$what; the material is not a constructor argument passed unchanged to ArmorItem, so the per-item asset cannot be attached where the item is created")
        require(materials.values.none { it.id == item } && item !in plannedItemAssets) {
            "$what; its per-item equipment asset $item would collide with another equipment asset of this mod"
        }
        plannedItemAssets[item] = asset.material
        writeAsset(item, asset.textures.mapValues { it.value }, "1.21.1 armour item ${creation.type} (vanilla material ${asset.material.id}, static getArmorTexture)")
        val unit = creation.findCompilationUnit().orElseThrow()
        add(unit) {
            val argument = creation.getArgument(index)
            val wrapped = MethodCallExpr(StaticJavaParser.parseExpression("$helperPackage.LegacyArmorMaterial"), "withItemAsset")
            creation.setArgument(index, wrapped)
            // The original argument node moves under the wrapper, so later renames of it (ArmorMaterials.X) still apply.
            wrapped.setArguments(com.github.javaparser.ast.NodeList(argument, StringLiteralExpr(item.namespace), StringLiteralExpr(item.path)))
        }
        notes += ReportNote("Equipment assets", "${where(creation)}: $item is the item's own equipment asset (1.21.1 drew the vanilla material " +
            "${asset.material.id} with its static getArmorTexture result ${asset.textures}); the material keeps its 1.21.1 identity, and trims keep " +
            "the palette overrides of ${asset.material.id} (generated ArmorTrim#layerAssetId mixin)")
    }

    /** The index of [creation]'s argument that every explicit constructor call passes unchanged as the ArmorItem material. */
    private fun materialArgument(creation: ObjectCreationExpr): Int? {
        fun carried(type: ClassOrInterfaceDeclaration, arity: Int, depth: Int): Int? {
            if (depth > 16) return null
            val constructor = type.constructors.singleOrNull { it.parameters.size == arity && it.parameters.none { parameter -> parameter.isVarArgs } } ?: return null
            val invocation = constructor.body.statements.firstOrNull() as? ExplicitConstructorInvocationStmt ?: return null
            val next = if (invocation.isThis) carried(type, invocation.arguments.size, depth + 1) else {
                val parent = type.extendedTypes.singleOrNull()?.let(::qualified) ?: return null
                if (parent == ARMOR_ITEM) 0 else carried(itemTypes[parent] ?: return null, invocation.arguments.size, depth + 1)
            } ?: return null
            val argument = invocation.arguments.getOrNull(next) as? NameExpr ?: return null
            val index = constructor.parameters.indexOfFirst { it.nameAsString == argument.nameAsString }
            if (index < 0 || constructor.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == argument.nameAsString }) return null
            return index
        }
        val name = qualified(creation.type) ?: return null
        return if (name == ARMOR_ITEM) 0 else carried(itemTypes[name] ?: return null, creation.arguments.size, 0)
    }

    /**
     * The wrapper of a per-item asset is `equals` to its material but not the same object: 1.21.1 holders of one registry entry
     * were one object, so a reference comparison of armour materials has no exact meaning once a wrapper exists.
     */
    private fun itemAssetIdentity() {
        for (unit in units) {
            if (com.modporter.platforms.SourceMask.mask(unit.toString()).let { !it.contains("Material") }) continue
            for (comparison in unit.findAll(BinaryExpr::class.java)) {
                if (comparison.operator != BinaryExpr.Operator.EQUALS && comparison.operator != BinaryExpr.Operator.NOT_EQUALS) continue
                val material = listOf(comparison.left, comparison.right).any { operand ->
                    runCatching { operand.calculateResolvedType().describe() }.getOrNull()?.let { it == ARMOR_MATERIAL || it.contains("<$ARMOR_MATERIAL>") } == true
                }
                require(!material) {
                    "${where(comparison)} compares 1.21.1 armour materials by reference (`$comparison`); the per-item equipment assets " +
                        "${plannedItemAssets.keys} wrap their material in an equal but distinct object"
                }
            }
        }
    }

    /** The texture a static override draws for [binding]'s [layer]; null where it returns null (the layer's own). */
    private fun staticTexture(method: MethodDeclaration, binding: Binding, material: Material, layer: Layer, slot: String): Id? {
        val parameters = method.parameters.map { it.nameAsString }
        val env = Env(mapOf(
            parameters[0] to lazy { throw Unevaluable("getArmorTexture reads the item stack") },
            parameters[1] to lazy { throw Unevaluable("getArmorTexture reads the wearer") },
            parameters[2] to lazyOf(EnumConst(SLOT, slot)),
            parameters[3] to lazyOf(LayerRef(layer)),
            parameters[4] to lazyOf(slot == "LEGS"),
            "#material" to lazyOf(MaterialRef(material))), Env(binding.fields))
        return when (val result = execute(method.body.orElseThrow { Unevaluable("abstract getArmorTexture") }, env)) {
            null -> null
            is Id -> result
            else -> throw IllegalArgumentException("${ownerName(method)}#getArmorTexture returns $result")
        }
    }

    /**
     * An override with no static texture stays the item's hook when it never reads the wearer (26.1.2 passes none); it
     * then reads only the stack, the slot, the layer and the inner-model flag. Returns whether it never returns null.
     */
    private fun dynamicOverride(method: MethodDeclaration, binding: Binding, failure: IllegalArgumentException): Boolean {
        val wearer = method.parameters[1].nameAsString
        val body = method.body.orElseThrow { IllegalArgumentException("abstract getArmorTexture") }
        // Only a stack read makes an override stack-dependent; any other unevaluable shape stays a static refusal.
        if (body.findAll(NameExpr::class.java).none { it.nameAsString == method.parameters[0].nameAsString }) throw IllegalArgumentException(
            "${ownerName(method)}#getArmorTexture has no static 26.1.2 equipment layer for ${binding.creation.type} (${where(binding.creation)}): ${failure.message}")
        require(body.findAll(NameExpr::class.java).none { it.nameAsString == wearer }) {
            "${ownerName(method)}#getArmorTexture has no static 26.1.2 equipment layer for ${binding.creation.type} (${where(binding.creation)}) " +
                "(${failure.message}) and reads the wearer, which 26.1.2 IClientItemExtensions#getArmorTexture(ItemStack, LayerType, Layer, Identifier) does not pass"
        }
        require(method.typeParameters.isEmpty() && !method.isStatic) { "${ownerName(method)}#getArmorTexture shape" }
        val factories = setOf("parse", "fromNamespaceAndPath", "withDefaultNamespace")
        return body.findAll(ReturnStmt::class.java).all { statement ->
            val call = statement.expression.orElse(null) as? MethodCallExpr ?: return@all false
            call.nameAsString in factories && runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.resources.ResourceLocation"
        }
    }

    /**
     * Adds the 26.1.2 getArmorTexture answer to the client extension [type] registers through 1.21.1 Item#initializeClient
     * (`consumer.accept(E)`: a project extension class built by `new X()`, a no-argument method returning `new X()`, or a
     * static final field holding `new X()`); the BlockEntityRenderers family registers that extension for the item.
     */
    private fun mergeTextureExtension(type: ClassOrInterfaceDeclaration) {
        val where = "client extension of ${type.nameAsString}"
        var current: ClassOrInterfaceDeclaration? = type
        var hook: MethodDeclaration? = null
        while (current != null && hook == null) {
            hook = current.methods.singleOrNull { it.nameAsString == "initializeClient" && it.parameters.size == 1 && !it.isStatic }
            current = current.extendedTypes.singleOrNull()?.let(::qualified)?.let { itemTypes[it] }
        }
        val owner = hook?.findAncestor(ClassOrInterfaceDeclaration::class.java)?.orElse(null)
            ?: throw IllegalArgumentException("Armour item ${type.nameAsString} has a stack-dependent getArmorTexture but registers no client extension (Item#initializeClient)")
        val consumer = hook.parameters[0].nameAsString
        val accepted = hook.body.orElseThrow().statements.map { (it as? ExpressionStmt)?.expression as? MethodCallExpr }
        require(accepted.size == 1 && accepted[0]?.nameAsString == "accept" && (accepted[0]!!.scope.orElse(null) as? NameExpr)?.nameAsString == consumer &&
            accepted[0]!!.arguments.size == 1) { "$where: initializeClient is not a single consumer.accept(extension)" }
        var unwrapped: Expression = accepted[0]!!.getArgument(0)
        while (unwrapped is CastExpr || unwrapped is EnclosedExpr) unwrapped = (unwrapped as? CastExpr)?.expression ?: (unwrapped as EnclosedExpr).inner
        val value = unwrapped
        val creation: ObjectCreationExpr = when (value) {
            is ObjectCreationExpr -> value
            is MethodCallExpr -> {
                require(value.arguments.isEmpty() && (value.scope.isEmpty || value.scope.get() is ThisExpr)) { "$where: $value" }
                var declaring: ClassOrInterfaceDeclaration? = owner
                var method: MethodDeclaration? = null
                while (declaring != null && method == null) {
                    method = declaring.methods.singleOrNull { it.nameAsString == value.nameAsString && it.parameters.isEmpty() }
                    declaring = declaring.extendedTypes.singleOrNull()?.let(::qualified)?.let { itemTypes[it] }
                }
                require(method != null && itemTypes.values.none { other -> other !== method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) &&
                    other.methods.any { it.nameAsString == value.nameAsString && it.parameters.isEmpty() } &&
                    generateSequence(other) { node -> node.extendedTypes.singleOrNull()?.let(::qualified)?.let { itemTypes[it] } }.any { it === type } }) {
                    "$where: ${value.nameAsString}() is not one source method"
                }
                (method.body.orElseThrow().statements.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? ObjectCreationExpr
                    ?: throw IllegalArgumentException("$where: ${value.nameAsString}() does not return a new extension")
            }
            is NameExpr, is FieldAccessExpr -> {
                val field = runCatching { if (value is NameExpr) value.resolve() else (value as FieldAccessExpr).resolve() }.getOrNull()
                    ?.takeIf { it.isField }?.asField() ?: throw IllegalArgumentException("$where: $value")
                val declarator = when (val node = field.toAst().orElse(null)) { is VariableDeclarator -> node; is FieldDeclaration -> node.variables.singleOrNull { it.nameAsString == field.name }; else -> null }
                val declaration = declarator?.parentNode?.orElse(null) as? FieldDeclaration
                require(declaration != null && declaration.isStatic && declaration.isFinal) { "$where: $value is not a static final field" }
                declarator.initializer.orElse(null) as? ObjectCreationExpr ?: throw IllegalArgumentException("$where: $value is not built by new")
            }
            else -> throw IllegalArgumentException("$where: ${accepted[0]}")
        }
        val members: com.github.javaparser.ast.NodeList<BodyDeclaration<*>> = creation.anonymousClassBody.orElse(null) ?: run {
            val name = qualified(creation.type) ?: throw IllegalArgumentException("$where: unresolved ${creation.type}")
            units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.singleOrNull { it.fullyQualifiedName.orElse(null) == name }?.members
                ?: throw IllegalArgumentException("$where: ${creation.type} is not a project class")
        }
        val declaration = members.parentNodeForChildren as Node
        require(members.none { it is MethodDeclaration && it.nameAsString == "getArmorTexture" }) { "$where: ${creation.type} already declares getArmorTexture" }
        if (!extensionMerges.add(declaration)) return
        val unit = declaration.findCompilationUnit().orElseThrow()
        add(unit) {
            members.add(StaticJavaParser.parseBodyDeclaration("""
                @Override
                public net.minecraft.resources.Identifier getArmorTexture(net.minecraft.world.item.ItemStack stack,
                        net.minecraft.client.resources.model.EquipmentClientInfo.LayerType type, net.minecraft.client.resources.model.EquipmentClientInfo.Layer layer,
                        net.minecraft.resources.Identifier _default) {
                    return $helperPackage.LegacyArmorTextures.texture(stack, type, _default);
                }""".trimIndent()))
        }
    }

    private data class PlannedLayer(val textureId: Id, val source: Id?, val dyeable: Boolean)

    private fun assets(drawn: Map<Material, Map<String, Map<Int, Set<Id>>>>) {
        wornMaterials += drawn.keys.map { it.qualified }
        for ((material, layerTypes) in drawn) attempt {
            val layerTextureIds = mutableListOf<Id>()
            val usedTexIds = mutableSetOf<Id>()
            for ((index, layerDef) in material.layers.withIndex()) {
                var candidate = if (index == 0 && layerDef.suffix.isEmpty()) material.id
                else Id(material.id.namespace, material.id.path + layerDef.suffix.ifEmpty { "_layer_$index" })
                if (!usedTexIds.add(candidate)) {
                    candidate = Id(material.id.namespace, "${material.id.path}_layer_$index")
                    usedTexIds.add(candidate)
                }
                layerTextureIds += candidate
            }
            val layersByType = linkedMapOf<String, List<PlannedLayer>>()
            for ((layerType, indexed) in layerTypes) {
                require(indexed.size == material.layers.size) {
                    "Armour material ${material.qualified} resolved ${indexed.size} layers for $layerType, expected ${material.layers.size}"
                }
                val planned = mutableListOf<PlannedLayer>()
                for ((index, layerDef) in material.layers.withIndex()) {
                    val textures = indexed[index].orEmpty()
                    require(textures.size <= 1) {
                        "Items of armour material ${material.qualified} draw different 1.21.1 $layerType textures ($textures) for layer $index; one 26.1.2 equipment asset holds one texture per layer"
                    }
                    planned += PlannedLayer(layerTextureIds[index], textures.singleOrNull(), layerDef.dyeable)
                }
                layersByType[layerType] = planned
            }
            if (material.layers.any { it.dyeable }) dyeableAssets += material.id
            equipmentAssetFiles[material.qualified] = writeAssetLayers(material.id, layersByType, "1.21.1 armour material ${material.qualified}") { layerType ->
                "every item of the material draws its stack-dependent getArmorTexture result, never the layer's own texture " +
                    "(1.21.1 ${material.layers.first().texture(layerType == "humanoid_leggings")}, absent in 1.21.1 as well)"
            }
        }
        if (drawn.isNotEmpty()) notes += ReportNote("Armour platform changes",
            "Shared with vanilla 26.1.2 armour: dispensers equip through EquipmentDispenseItemBehavior (canEquipWithDispenser, guaranteed drop) instead of ArmorItem.dispenseArmor; " +
                "mobs' worn armour takes durability damage (Equippable.damageOnHurt); the enchantment glint is drawn after the first layer with that layer's colour; " +
                "trims resolve by equipment asset id; mobs compare armour by attribute values")
    }

    /**
     * Writes the equipment asset [id] (`assets/<ns>/equipment/<path>.json`, one layer per drawn layer type, texture [id]) and the
     * pixel-identical copies of the 1.21.1 textures as `textures/entity/equipment/<layer type>/<path>.png`; [absent] explains a
     * layer type with no texture of its own. The asset has no humanoid_baby layer: the generated young-wearer mixin draws it.
     */
    private fun writeAsset(id: Id, layers: Map<String, Id?>, owner: String, absent: (String) -> String = { "no texture" }): Path =
        writeAssetLayers(id, layers.mapValues { listOf(PlannedLayer(id, it.value, false)) }, owner, absent)

    private fun writeAssetLayers(id: Id, layers: Map<String, List<PlannedLayer>>, owner: String, absent: (String) -> String = { "no texture" }): Path {
        val roots = listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources"))
        val assetFile = project.resolve("src/main/resources/assets/${id.namespace}/equipment/${id.path}.json")
        val json = Json { prettyPrint = true }.encodeToString(JsonObject.serializer(), buildJsonObject {
            putJsonObject("layers") {
                for (layerType in layers.keys.sorted()) putJsonArray(layerType) {
                    for (layer in layers.getValue(layerType)) {
                        add(buildJsonObject {
                            if (layer.dyeable) {
                                putJsonObject("dyeable") {
                                    put("color_when_undyed", -6265536)
                                }
                            }
                            put("texture", layer.textureId.toString())
                        })
                    }
                }
            }
        }) + "\n"
        val resolvedFiles = layers.mapValues { (layerType, plannedList) ->
            plannedList.map { layer ->
                layer to layer.source?.let { source ->
                    roots.map { root -> root.resolve("assets/${source.namespace}/${source.path}") }.firstOrNull { it.isRegularFile() }
                        ?: throw IllegalArgumentException("Equipment asset $id of $owner: 1.21.1 $layerType texture $source is not a project resource")
                }
            }
        }
        assets?.outputs?.add(Neo2612EquipmentAssets.Output(assetFile, json.toByteArray(), "26.1.2 equipment asset $id of $owner"))
        generatedAssets += id
        for ((layerType, entries) in resolvedFiles) {
            for ((layer, file) in entries) {
                if (file == null) {
                    notes += ReportNote("Equipment assets", "$id $layerType: ${absent(layerType)}")
                    continue
                }
                val bytes = file.readBytes()
                val target = project.resolve("src/main/resources/assets/${layer.textureId.namespace}/textures/entity/equipment/$layerType/${layer.textureId.path}.png")
                val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                assets?.outputs?.add(Neo2612EquipmentAssets.Output(target, bytes,
                    "pixel-identical copy of 1.21.1 ${project.relativize(file).toString().replace('\\', '/')} (sha256 $digest) as the $layerType layer ${layer.textureId} of $id"))
                notes += ReportNote("Equipment assets", "$id $layerType (${layer.textureId}${if (layer.dyeable) ", dyeable" else ""}) <- ${project.relativize(file).toString().replace('\\', '/')} sha256 $digest (original kept)")
            }
        }
        notes += ReportNote("Equipment assets", "$id: no humanoid_baby layer; young humanoids (not armour stands) draw it as 1.21.1 did, with the " +
            "renderer's adult armour model, the 1.21.1 young transform and the humanoid layers (generated HumanoidArmorLayer mixin)")
        return assetFile
    }

    /** The generated client mixins of this family's assets: young wearers, dyeable item-tag guard, and the trim palette of per-item assets. */
    private fun assetMixins() {
        if (generatedAssets.isNotEmpty() && mixins != null) {
            val mixinName = "LegacyBabyArmorMixin"
            mixins.register(project, Neo2612GeneratedMixins.Mixin(mixinName,
                template(mixinName).replace("@CLASS@", mixinName).replace("@HELPER@", helperPackage),
                "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer", "net/minecraft/client/renderer/entity/layers/HumanoidArmorLayer.java",
                HUMANOID_ARMOR_LAYER_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = "armour (young wearers)"))
        }
        if (dyeableAssets.isNotEmpty() && mixins != null) {
            val mixinName = "LegacyDyeableArmorMixin"
            mixins.register(project, Neo2612GeneratedMixins.Mixin(mixinName,
                template(mixinName).replace("@CLASS@", mixinName).replace("@HELPER@", helperPackage),
                "net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer", "net/minecraft/client/renderer/entity/layers/EquipmentLayerRenderer.java",
                EQUIPMENT_LAYER_RENDERER_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = "armour (dyeable #minecraft:dyeable guard)"))
        }
        if (plannedItemAssets.isNotEmpty() && mixins != null) {
            // 1.21.1 chose a trim's palette by the item's material (TrimMaterial#overrideArmorMaterials), 26.1.2 by the drawn
            // equipment asset (MaterialAssetGroup#assetId): a per-item asset answers with its vanilla material's asset.
            val mixinName = "LegacyItemAssetTrimMixin"
            mixins.register(project, Neo2612GeneratedMixins.Mixin(mixinName,
                template(mixinName).replace("@CLASS@", mixinName).replace("@HELPER@", helperPackage),
                "net.minecraft.world.item.equipment.trim.ArmorTrim", "net/minecraft/world/item/equipment/trim/ArmorTrim.java",
                ARMOR_TRIM_SHA256, Neo2612GeneratedMixins.Side.CLIENT, family = "armour (per-item equipment assets)"))
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Layered armour: a project HumanoidArmorLayer mixin that hands marker items to their own drawing.

    /**
     * 1.21.1 shape (Create's netherite backtank): a project mixin injects into the 12-argument HumanoidArmorLayer#renderArmorPiece
     * at its ItemStack#getItem call, the first step after the slot's stack is read, and for an item implementing a project
     * marker interface calls the marker's drawing method with the layer, the six renderArmorPiece arguments and the stack,
     * then cancels the vanilla drawing. Every project implementation of the drawing method is a layered drawing: guard
     * statements, then per pass the layer's inner or outer armour model (through a project accessor) posed by
     * `getParentModel().copyPropertiesTo`, shown for the slot by `setPartVisibility`, and drawn by a project copy of
     * HumanoidArmorLayer#renderModel in armorCutoutNoCull of a texture parsed through ARMOR_LOCATION_CACHE.
     *
     * 26.1.2: the handler becomes a HEAD handler of renderArmorPiece(PoseStack, SubmitNodeCollector, ItemStack, EquipmentSlot,
     * int, S), which receives the same slot's stack (HumanoidMobRenderer extracts it only where the stack's EQUIPPABLE draws in
     * that slot, so every marker item must be a ported armour item), with the wearer from the entity family's
     * LegacyArmorWearer. The marker method takes the SubmitNodeCollector and the render state in place of the buffers and
     * the armour model (which no layered drawing reads); each pass submits the generated LegacyLayeredArmor model of its
     * inner/outer model for the slot with the same texture, render type, light, overlay and colour, in pass order.
     */
    private fun layeredArmour() {
        for (unit in units) {
            if (!Neo2612EntityRendering.isMixinUnit(unit)) continue
            for (type in unit.types) {
                if (type !is ClassOrInterfaceDeclaration || type.isInterface) continue
                val mixin = type.getAnnotationByName("Mixin").orElse(null) ?: continue
                if (mixin.findAll(ClassExpr::class.java).none { qualifiedOf(it.type) == HUMANOID_ARMOR_LAYER }) continue
                val handlers = type.methods.filter { method -> method.getAnnotationByName("Inject").map { inject ->
                    inject.findAll(StringLiteralExpr::class.java).any { it.asString() == ITEM_STACK_GET_ITEM } }.orElse(false) }
                if (handlers.isEmpty()) continue
                layeredMixins += type
                attempt { layeredMixin(unit, type, handlers) }
            }
        }
    }

    private fun projectType(name: String): ClassOrInterfaceDeclaration? =
        units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.firstOrNull { it.fullyQualifiedName.orElse(null) == name }

    private fun parameterTypes(method: MethodDeclaration) = method.parameters.map { if (it.type.isPrimitiveType) it.type.asString() else qualifiedOf(it.type) }

    private fun unwrap(expression: Expression): Expression = if (expression is EnclosedExpr) unwrap(expression.inner) else expression

    /** `(HumanoidArmorLayer<?, ?, ?>) (Object) this` (or without the Object cast): the mixin's own layer instance. */
    private fun ownLayer(expression: Expression): Boolean {
        val cast = unwrap(expression) as? CastExpr ?: return false
        if (qualifiedOf(cast.type) != HUMANOID_ARMOR_LAYER) return false
        val inner = unwrap(cast.expression)
        return inner is ThisExpr || inner is CastExpr && qualifiedOf(inner.type) == "java.lang.Object" && unwrap(inner.expression) is ThisExpr
    }

    private fun layeredMixin(unit: CompilationUnit, type: ClassOrInterfaceDeclaration, handlers: List<MethodDeclaration>) {
        val name = type.fullyQualifiedName.orElse(type.nameAsString)
        fun fail(why: String): Nothing = throw IllegalArgumentException("Mixin $name hands armour items to their own drawing at the 1.21.1 " +
            "HumanoidArmorLayer#renderArmorPiece ItemStack#getItem call (26.1.2 renderArmorPiece draws through EquipmentLayerRenderer with " +
            "per-slot armour models); its layered armour transport does not apply: $why")
        val handler = handlers.singleOrNull() ?: fail("it has several such handlers")
        if (type.members.size != 1) fail("the mixin declares members besides ${handler.nameAsString}")
        val registry = mixins ?: fail("this build has no generated mixin registry")
        val inject = handler.getAnnotationByName("Inject").get() as? NormalAnnotationExpr ?: fail("the @Inject annotation shape of ${handler.nameAsString}")
        val pairs = inject.pairs.associate { it.nameAsString to it.value }
        val at = pairs["at"] as? NormalAnnotationExpr
        val atPairs = at?.pairs?.associate { it.nameAsString to (it.value as? StringLiteralExpr)?.asString() }
        if (pairs.keys != setOf("method", "at", "cancellable") || (pairs["method"] as? StringLiteralExpr)?.asString() !in setOf(RENDER_ARMOR_PIECE_1211, "renderArmorPiece") ||
            (pairs["cancellable"] as? BooleanLiteralExpr)?.value != true || atPairs != mapOf("value" to "INVOKE", "target" to ITEM_STACK_GET_ITEM) ||
            handler.annotations.size != 1 || handler.isStatic || !handler.type.isVoidType) {
            fail("${handler.nameAsString} is not @Inject(method = \"$RENDER_ARMOR_PIECE_1211\", at = @At(value = \"INVOKE\", target = \"$ITEM_STACK_GET_ITEM\"), cancellable = true)")
        }
        val local = handler.parameters.lastOrNull()?.annotations?.singleOrNull()
        if (parameterTypes(handler) != HANDLER_PARAMETERS || local !is MarkerAnnotationExpr || local.nameAsString != "Local" ||
            unit.imports.none { it.nameAsString == "com.llamalad7.mixinextras.sugar.Local" } || handler.parameters.dropLast(1).any { it.annotations.isNotEmpty() }) {
            fail("${handler.nameAsString} does not take the 1.21.1 renderArmorPiece arguments, its CallbackInfo and the @Local slot stack")
        }
        val names = handler.parameters.map { it.nameAsString }
        val stack = names[13]
        val callback = names[12]
        val shape = "`if (stack.getItem() instanceof Marker r) { r.draw((HumanoidArmorLayer<?, ?, ?>) (Object) this, poseStack, buffers, entity, slot, light, model, stack); ci.cancel(); }`"
        val test = handler.body.orElseThrow().statements.singleOrNull() as? IfStmt ?: fail("its body is not $shape")
        val instance = test.condition as? InstanceOfExpr
        val getItem = instance?.expression as? MethodCallExpr
        val pattern = instance?.pattern?.orElse(null) as? TypePatternExpr
        val block = test.thenStmt as? BlockStmt
        if (test.elseStmt.isPresent || getItem == null || getItem.nameAsString != "getItem" || getItem.arguments.isNotEmpty() ||
            (getItem.scope.orElse(null) as? NameExpr)?.nameAsString != stack || pattern == null || block == null || block.statements.size != 2) {
            fail("its body is not $shape")
        }
        val binding = pattern.nameAsString
        val draw = (block.statements[0] as? ExpressionStmt)?.expression as? MethodCallExpr
        val cancel = (block.statements[1] as? ExpressionStmt)?.expression as? MethodCallExpr
        if (draw == null || (draw.scope.orElse(null) as? NameExpr)?.nameAsString != binding || draw.arguments.size != 8 || !ownLayer(draw.getArgument(0)) ||
            (1..6).any { (draw.getArgument(it) as? NameExpr)?.nameAsString != names[it - 1] } || (draw.getArgument(7) as? NameExpr)?.nameAsString != stack ||
            cancel == null || cancel.nameAsString != "cancel" || cancel.arguments.isNotEmpty() || (cancel.scope.orElse(null) as? NameExpr)?.nameAsString != callback) {
            fail("its body is not $shape")
        }
        // The marker interface and its drawing method: every implementation is a layered drawing, and only the handler calls it.
        val markerName = qualifiedOf(pattern.type) ?: fail("the marker ${pattern.type} does not resolve")
        val marker = projectType(markerName)?.takeIf { it.isInterface } ?: fail("the marker $markerName is not a project interface")
        val drawName = draw.nameAsString
        val declared = marker.methods.singleOrNull { it.nameAsString == drawName && it.parameters.size == 8 && it.body.isEmpty && !it.isStatic }
            ?: fail("$markerName does not declare one abstract $drawName with eight parameters")
        if (parameterTypes(declared) != MARKER_PARAMETERS) fail("$markerName#$drawName does not take the 1.21.1 layer, pose, buffers, wearer, slot, light, armour model and stack")
        if (runCatching { draw.resolve().declaringType().qualifiedName }.getOrNull() != markerName) fail("$draw does not call $markerName#$drawName")
        val subtypes = units.flatMap { it.findAll(ClassOrInterfaceDeclaration::class.java) }.filter { declaration -> declaration !== marker &&
            runCatching { declaration.resolve().getAllAncestors().any { it.qualifiedName == markerName } }.getOrDefault(false) }
        val implementations = subtypes.flatMap { declaration -> declaration.methods.filter { it.nameAsString == drawName && it.parameters.size == 8 } }
        if (implementations.isEmpty()) fail("no project type implements $markerName#$drawName")
        val drawingMethods = listOf(declared) + implementations
        val clientOnly = drawingMethods.filter { method ->
            method.annotations.any { annotation ->
                annotation.name.identifier == "OnlyIn" &&
                    runCatching { annotation.resolve().qualifiedName }.getOrNull() == "net.neoforged.api.distmarker.OnlyIn"
            }
        }
        if (clientOnly.isNotEmpty() && clientOnly.size != drawingMethods.size) {
            fail("every declaration of $markerName#$drawName must agree on client-only dispatch")
        }
        val clientParameters = mapOf(
            0 to "net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer<?, ?, ?>",
            1 to "com.mojang.blaze3d.vertex.PoseStack",
            2 to "net.minecraft.client.renderer.SubmitNodeCollector",
            6 to "net.minecraft.client.renderer.entity.state.HumanoidRenderState"
        )
        for (method in clientOnly) {
            val owner = method.parentNode.orElseThrow() as ClassOrInterfaceDeclaration
            if (owner.getMethodsByName(drawName).count { it.parameters.size == method.parameters.size } != 1) {
                fail("the server-safe signature of $markerName#$drawName may collide with an overload in ${owner.nameAsString}")
            }
            layeredClientMethods[method] = clientParameters
        }
        for (other in units) {
            other.findAll(MethodCallExpr::class.java).firstOrNull { it.nameAsString == drawName && it.arguments.size == 8 && it !== draw }
                ?.let { fail("`$it` (${where(it)}) also calls a method named $drawName") }
            other.findAll(MethodReferenceExpr::class.java).firstOrNull { it.identifier == drawName }?.let { fail("`$it` (${where(it)}) names $drawName") }
        }
        // 26.1.2 hands the layer a slot's stack only where its EQUIPPABLE asset draws in that slot: the marker items must be ported
        // armour items whose slot no override of IItemExtension#getEquipmentSlot(ItemStack) moved (the drawing's guard read it).
        for (item in subtypes.filter { !it.isInterface && !it.isAbstract }) {
            val itemName = item.fullyQualifiedName.orElse(item.nameAsString)
            if (itemName !in itemTypes) fail("the marker item $itemName is not a ported armour item, so 26.1.2 hands its stack to no armour layer")
            var current: ClassOrInterfaceDeclaration? = item
            while (current != null) {
                if (current.methods.any { it.nameAsString == "getEquipmentSlot" && it.parameters.size == 1 }) fail("$itemName overrides getEquipmentSlot(ItemStack)")
                current = current.extendedTypes.singleOrNull()?.let(::qualified)?.let { itemTypes[it] }
            }
        }
        val accessors = linkedSetOf<ClassOrInterfaceDeclaration>()
        val renderModels = linkedSetOf<MethodDeclaration>()
        val bodyEdits = implementations.map { implementation -> implementation to layeredBody(implementation, accessors, renderModels) { why -> fail(why) } }
        for (helper in renderModels) {
            val owner = helper.findAncestor(TypeDeclaration::class.java).orElseThrow()
            owner.findAll(MethodCallExpr::class.java).firstOrNull { it.nameAsString == helper.nameAsString && !exempt(it) }
                ?.let { fail("`$it` (${where(it)}) calls ${helper.nameAsString} outside the layered drawing") }
        }
        for (accessor in accessors) {
            val accessorName = accessor.fullyQualifiedName.orElseThrow()
            if (accessor.members.any { member -> member !is MethodDeclaration || accessorRole(member) == null }) {
                fail("the accessor $accessorName declares members besides the 1.21.1 ARMOR_LOCATION_CACHE, innerModel, outerModel and setPartVisibility accessors")
            }
            for (other in units) for (reference in other.findAll(ClassOrInterfaceType::class.java).filter { it.nameAsString == accessor.nameAsString }) {
                if (exempt(reference)) continue
                if (qualified(reference) == accessorName) fail("the accessor $accessorName is used outside the layered drawing (${where(reference)})")
            }
            for (other in units) for (reference in other.findAll(NameExpr::class.java).filter { it.nameAsString == accessor.nameAsString }) {
                if (!exempt(reference)) fail("the accessor $accessorName is named outside the layered drawing (${where(reference)})")
            }
        }
        // Plans. The handler, the marker's drawing method declarations, the drawings and accessors are this family's whole.
        layeredUsed = true
        wearerUsed = true
        replaced += handler
        replaced += declared
        replaced += renderModels
        replaced += accessors
        layeredClaims += handler
        layeredClaims += declared
        layeredClaims += renderModels
        layeredClaims += accessors
        val wearer = "com.modporter.generated.$modId.v2612.client.entity.LegacyArmorWearer"
        val rewritten = """
            @Inject(method = "renderArmorPiece", at = @At("HEAD"), cancellable = true)
            private void ${handler.nameAsString}(com.mojang.blaze3d.vertex.PoseStack ${names[0]}, net.minecraft.client.renderer.SubmitNodeCollector ${names[1]},
                    net.minecraft.world.item.ItemStack $stack, net.minecraft.world.entity.EquipmentSlot ${names[3]}, int ${names[4]},
                    net.minecraft.client.renderer.entity.state.HumanoidRenderState ${names[5]}, org.spongepowered.asm.mixin.injection.callback.CallbackInfo $callback) {
                if ($stack.getItem() instanceof ${pattern.type} $binding) {
                    net.minecraft.world.entity.LivingEntity ${names[2]} = $wearer.current();
                    if (${names[2]} == null) {
                        throw new IllegalStateException("1.21.1 HumanoidArmorLayer#renderArmorPiece drew only within a living entity's render");
                    }
                    $binding.$drawName((net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer<?, ?, ?>) (Object) this, ${names[0]}, ${names[1]}, ${names[2]}, ${names[3]}, ${names[4]}, ${names[5]}, $stack);
                    $callback.cancel();
                }
            }""".trimIndent()
        add(unit) { check(handler.replace(lexicalMember(rewritten))) { "Mixin $name: the renderArmorPiece handler cannot be replaced" } }
        val markerUnit = marker.findCompilationUnit().orElseThrow()
        add(markerUnit) { markerParameters(declared) }
        dropUnusedImports(markerUnit)
        for ((implementation, edits) in bodyEdits) {
            val implementationUnit = implementation.findCompilationUnit().orElseThrow()
            layeredClaims += listOf(implementation.getParameter(0), implementation.getParameter(2), implementation.getParameter(6))
            add(implementationUnit) {
                markerParameters(implementation)
                edits()
            }
            dropUnusedImports(implementationUnit, accessors.mapNotNull { it.fullyQualifiedName.orElse(null) }.toSet())
        }
        for (helper in renderModels) {
            val helperUnit = helper.findCompilationUnit().orElseThrow()
            add(helperUnit) { helper.remove() }
            dropUnusedImports(helperUnit)
        }
        for (accessor in accessors) add(accessor.findCompilationUnit().orElseThrow()) { accessor.members.toList().forEach { it.remove() } }
        registry.register(project, Neo2612GeneratedMixins.Mixin(LAYER_MODELS_MIXIN,
            template(LAYER_MODELS_MIXIN).replace("@CLASS@", LAYER_MODELS_MIXIN).replace("@HELPER@", helperPackage),
            HUMANOID_ARMOR_LAYER, "net/minecraft/client/renderer/entity/layers/HumanoidArmorLayer.java", HUMANOID_ARMOR_LAYER_SHA256,
            Neo2612GeneratedMixins.Side.CLIENT, family = "armour (layered armour)"))
        notes += ReportNote("Armour client hooks", "$name (1.21.1 HumanoidArmorLayer#renderArmorPiece at ItemStack#getItem, HumanoidArmorLayer.java sha256 " +
            "$HUMANOID_ARMOR_LAYER_1211_SHA256) -> 26.1.2 renderArmorPiece HEAD handler (HumanoidArmorLayer.java sha256 $HUMANOID_ARMOR_LAYER_SHA256) for " +
            "$markerName items: the same slot's stack (26.1.2 extracts it where its EQUIPPABLE draws in the slot, the slot the drawing's guard " +
            "accepted), the wearer from LegacyArmorWearer.current(); $markerName#$drawName takes the SubmitNodeCollector and the render state in " +
            "place of the 1.21.1 buffers and armour model (unread)")
        notes += ReportNote("Armour client hooks", "Layered armour (${implementations.joinToString { ownerName(it) }}): each 1.21.1 renderModel pass -> " +
            "LegacyLayeredArmor.submit with the same texture (the same project texture method, parsed as ARMOR_LOCATION_CACHE parsed it), " +
            "armorCutoutNoCull, light, OverlayTexture.NO_OVERLAY and FastColor.ARGB32.colorFromFloat colour, no glint and no trim, in pass order " +
            "(SubmitNodeCollector order 1, 2, ...); the 1.21.1 inner/outer model with the slot's parts -> the 26.1.2 slot armour model, re-grown to " +
            "the set's other deformation where 26.1.2 builds the slot at the other one (LEGS inner, others outer), posed from the render state as " +
            "vanilla 26.1.2 armour is (1.21.1 copied the parent model's pose); young wearers other than armour stands draw the adult models with " +
            "the 1.21.1 young transform. Shared with vanilla 26.1.2 armour: the per-slot meshes of each renderer (e.g. the drowned's outer " +
            "deformation 1.0 where 1.21.1 used 0.5) and pose from the render state")
    }

    /** The marker method's 26.1.2 parameter types: the vanilla layer the mixin hands over, the submit collector and the render state. */
    private fun markerParameters(method: MethodDeclaration) {
        method.getParameter(0).setType(StaticJavaParser.parseType("net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer<?, ?, ?>"))
        method.getParameter(2).setType(StaticJavaParser.parseType("net.minecraft.client.renderer.SubmitNodeCollector"))
        method.getParameter(6).setType(StaticJavaParser.parseType("net.minecraft.client.renderer.entity.state.HumanoidRenderState"))
    }

    /**
     * Removes the unit's single-type imports of the 1.21.1 drawing types the layered rewrite stops naming, once nothing in the
     * unit names them (the API renames may point such an import at a generated legacy class no other code asks for).
     */
    private fun dropUnusedImports(unit: CompilationUnit, accessors: Set<String> = emptySet()) {
        val dropped = setOf("HumanoidArmorLayer", "HumanoidModel", "Model", "MultiBufferSource", "VertexConsumer", "RenderType", "OverlayTexture", "FastColor")
        val candidates = unit.imports.filter { !it.isStatic && !it.isAsterisk && (it.nameAsString.substringAfterLast('.') in dropped || it.nameAsString in accessors) }
        if (candidates.isEmpty()) return
        add(unit) {
            val used = (unit.findAll(ClassOrInterfaceType::class.java).map { generateSequence(it) { type -> type.scope.orElse(null) }.last().nameAsString } +
                unit.findAll(NameExpr::class.java).map { it.nameAsString } + unit.findAll(AnnotationExpr::class.java).map { it.nameAsString.substringBefore('.') } +
                unit.findAll(TypeExpr::class.java).map { it.type.toString().substringBefore('.').substringBefore('<') }).toSet()
            candidates.filter { it.parentNode.isPresent && it.nameAsString.substringAfterLast('.') !in used }.forEach { it.remove() }
        }
    }

    /** A member text parsed with its own lexical tokens (the lexical printer cannot print a new pattern instanceof otherwise). */
    private fun lexicalMember(text: String): BodyDeclaration<*> {
        val parsed = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration()
            .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21)).parse("class ModporterLayered {\n$text\n}")
        check(parsed.isSuccessful) { "Cannot parse the layered armour handler: ${parsed.problems}" }
        val snippet = parsed.result.orElseThrow()
        com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(snippet)
        return snippet.types.single().members.single()
    }

    /** The role of a project HumanoidArmorLayer accessor method: cache, inner, outer or visibility; null for another member. */
    private fun accessorRole(method: MethodDeclaration): String? {
        val owner = method.findAncestor(ClassOrInterfaceDeclaration::class.java).orElse(null) ?: return null
        if (!owner.isInterface || owner.getAnnotationByName("Mixin").orElse(null)?.findAll(ClassExpr::class.java)?.none { qualifiedOf(it.type) == HUMANOID_ARMOR_LAYER } != false) return null
        val annotation = method.annotations.singleOrNull() as? SingleMemberAnnotationExpr ?: return null
        val value = (annotation.memberValue as? StringLiteralExpr)?.asString() ?: return null
        val role = LAYER_ACCESSORS["${annotation.nameAsString}:$value"] ?: return null
        val shaped = when (role) {
            "cache" -> method.isStatic && method.parameters.isEmpty()
            "inner", "outer" -> !method.isStatic && method.parameters.isEmpty() && qualifiedOf(method.type) == "net.minecraft.client.model.HumanoidModel"
            else -> !method.isStatic && parameterTypes(method) == listOf("net.minecraft.client.model.HumanoidModel", SLOT)
        }
        return role.takeIf { shaped }
    }

    private fun accessorRole(call: MethodCallExpr): String? =
        (runCatching { call.resolve().toAst().orElse(null) }.getOrNull() as? MethodDeclaration)?.let(::accessorRole)

    /** A project copy of the 1.21.1 HumanoidArmorLayer#renderModel (armorCutoutNoCull, no overlay, colorFromFloat(1, r, g, b)) that [call] calls. */
    private fun renderModel(call: MethodCallExpr): MethodDeclaration? {
        val declaration = runCatching { call.resolve().toAst().orElse(null) }.getOrNull() as? MethodDeclaration ?: return null
        if (!declaration.isPrivate || declaration.isStatic || declaration.parameters.size != 10) return null
        val types = parameterTypes(declaration)
        if (types[0] != "com.mojang.blaze3d.vertex.PoseStack" || types[1] != "net.minecraft.client.renderer.MultiBufferSource" || types[2] != "int" ||
            types[4] != "net.minecraft.client.model.Model" || types.subList(6, 9).any { it != "float" } || types[9] != "net.minecraft.resources.ResourceLocation") return null
        val body = declaration.body.orElse(null) ?: return null
        val locals = body.findAll(VariableDeclarator::class.java).map { it.nameAsString }
        if (locals.size != 1) return null
        var text = body.toString()
        declaration.parameters.forEachIndexed { index, parameter -> text = text.replace(Regex("\\b${Regex.escape(parameter.nameAsString)}\\b"), "P$index") }
        text = text.replace(Regex("\\b${Regex.escape(locals.single())}\\b"), "L0").replace(Regex("\\s+"), "")
        if (text != RENDER_MODEL_BODY) return null
        val owners = mapOf("getBuffer" to "net.minecraft.client.renderer.MultiBufferSource", "armorCutoutNoCull" to "net.minecraft.client.renderer.RenderType",
            "renderToBuffer" to "net.minecraft.client.model.Model", "colorFromFloat" to "net.minecraft.util.FastColor.ARGB32")
        val calls = body.findAll(MethodCallExpr::class.java).associateBy { it.nameAsString }
        if (owners.any { (method, owner) -> runCatching { calls.getValue(method).resolve().declaringType().qualifiedName }.getOrNull() != owner }) return null
        val overlay = body.findAll(FieldAccessExpr::class.java).singleOrNull { it.nameAsString == "NO_OVERLAY" } ?: return null
        if (runCatching { overlay.resolve().asField().declaringType().qualifiedName }.getOrNull() != "net.minecraft.client.renderer.texture.OverlayTexture") return null
        return declaration
    }

    /** 1.21.1 FastColor.ARGB32.colorFromFloat: each channel Mth.floor(value * 255), packed alpha, red, green, blue. */
    private fun argb(alpha: Float, red: Float, green: Float, blue: Float): Int {
        fun channel(value: Float): Int {
            val scaled = value * 255.0F
            val truncated = scaled.toInt()
            return if (scaled < truncated) truncated - 1 else truncated
        }
        return (channel(alpha) shl 24) or (channel(red) shl 16) or (channel(green) shl 8) or channel(blue)
    }

    /**
     * Plans the 26.1.2 body of one layered drawing [method] (see [layeredArmour]): guards and other statements that read
     * none of the 1.21.1 layer, buffers, armour model, accessor or cache are kept; the accessor and cache locals, the pose
     * copies and part visibilities are removed (the slot model carries both); each model local becomes its
     * LegacyLayeredArmor model, each cached parse an Identifier.parse, each renderModel call a LegacyLayeredArmor.submit.
     */
    private fun layeredBody(method: MethodDeclaration, accessors: MutableSet<ClassOrInterfaceDeclaration>, renderModels: MutableSet<MethodDeclaration>,
                            fail: (String) -> Nothing): () -> Unit {
        val where = "${ownerName(method)}#${method.nameAsString}"
        fun refuse(why: String): Nothing = fail("$where: $why")
        if (parameterTypes(method) != MARKER_PARAMETERS) refuse("it does not take the marker method's parameters")
        val body = method.body.orElse(null) ?: refuse("it has no body")
        val parameters = method.parameters.map { it.nameAsString }
        val layer = parameters[0]
        val pose = parameters[1]
        val buffers = parameters[2]
        val slot = parameters[4]
        val light = parameters[5]
        val original = parameters[6]
        if (body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString in parameters } ||
            body.findAll(UnaryExpr::class.java).any { (it.expression as? NameExpr)?.nameAsString in parameters && it.operator.name.contains("CREMENT") }) refuse("it reassigns a parameter")
        if (body.findAll(LambdaExpr::class.java).isNotEmpty() || body.findAll(ClassOrInterfaceDeclaration::class.java).isNotEmpty() ||
            body.findAll(ObjectCreationExpr::class.java).any { it.anonymousClassBody.isPresent }) refuse("it has nested code bodies")
        var accessorVariable: String? = null
        var cacheVariable: String? = null
        val models = linkedMapOf<String, Boolean>()
        val prepared = mutableMapOf<String, Int>()
        val locations = mutableSetOf<String>()
        val removed = mutableListOf<Statement>()
        val replacements = mutableListOf<Pair<Statement, String>>()
        var order = 0
        val helper = "$helperPackage.LegacyLayeredArmor"
        fun named(expression: Expression?, name: String?) = name != null && expression != null && (unwrap(expression) as? NameExpr)?.nameAsString == name
        for (statement in body.statements) {
            val declarator = (((statement as? ExpressionStmt)?.expression as? VariableDeclarationExpr)?.variables?.singleOrNull())
            val initializer = declarator?.initializer?.orElse(null)?.let(::unwrap)
            val invocation = (statement as? ExpressionStmt)?.expression as? MethodCallExpr
            val accessorType = (initializer as? CastExpr)?.type?.let(::qualifiedOf)?.let(::projectType)?.takeIf { declaration ->
                declaration.isInterface && declaration.getAnnotationByName("Mixin").orElse(null)?.findAll(ClassExpr::class.java)?.any { qualifiedOf(it.type) == HUMANOID_ARMOR_LAYER } == true }
            when {
                // Accessor accessor = (Accessor) layer;
                declarator != null && accessorType != null && named((initializer as CastExpr).expression, layer) && accessorVariable == null -> {
                    accessorVariable = declarator.nameAsString
                    accessors += accessorType
                    removed += statement
                }
                // Map<String, ResourceLocation> cache = Accessor.cache();
                declarator != null && initializer is MethodCallExpr && cacheVariable == null && accessorRole(initializer) == "cache" -> {
                    cacheVariable = declarator.nameAsString
                    removed += statement
                }
                // HumanoidModel<?> model = accessor.inner() / accessor.outer();
                declarator != null && initializer is MethodCallExpr && named(initializer.scope.orElse(null), accessorVariable) &&
                    accessorRole(initializer) in setOf("inner", "outer") -> {
                    val variable = declarator.nameAsString
                    if (variable in models) refuse("the armour model local $variable is declared twice")
                    models[variable] = accessorRole(initializer) == "inner"
                    prepared[variable] = 0
                    replacements += statement to "net.minecraft.client.model.Model<?> $variable = $helper.model($layer, $original, $slot, ${models[variable]});"
                }
                // layer.getParentModel().copyPropertiesTo((HumanoidModel) model);
                invocation != null && invocation.nameAsString == "copyPropertiesTo" && invocation.arguments.size == 1 &&
                    (invocation.scope.orElse(null) as? MethodCallExpr)?.let { it.nameAsString == "getParentModel" && it.arguments.isEmpty() && named(it.scope.orElse(null), layer) } == true -> {
                    val argument = unwrap(invocation.getArgument(0)).let { (it as? CastExpr)?.expression?.let(::unwrap) ?: it } as? NameExpr
                    if (argument == null || prepared[argument.nameAsString] != 0) refuse("`$statement` does not pose a declared armour model once")
                    prepared[argument.nameAsString] = 1
                    removed += statement
                }
                // accessor.setPartVisibility(model, slot);
                invocation != null && named(invocation.scope.orElse(null), accessorVariable) && accessorRole(invocation) == "visibility" -> {
                    val variable = (invocation.getArgument(0) as? NameExpr)?.nameAsString
                    if (variable == null || prepared[variable] != 1 || !named(invocation.getArgument(1), slot)) refuse("`$statement` does not show the slot's parts of a posed armour model")
                    prepared[variable] = 2
                    removed += statement
                }
                // ResourceLocation location = cache.computeIfAbsent(text, ResourceLocation::parse);
                declarator != null && initializer is MethodCallExpr && named(initializer.scope.orElse(null), cacheVariable) -> {
                    val parse = initializer.arguments.getOrNull(1) as? MethodReferenceExpr
                    if (initializer.nameAsString != "computeIfAbsent" || initializer.arguments.size != 2 || parse == null || parse.identifier != "parse" ||
                        (parse.scope as? TypeExpr)?.type?.let(::qualifiedOf) != "net.minecraft.resources.ResourceLocation" || initializer.getArgument(0) !is NameExpr) {
                        refuse("`$statement` is not a cached ResourceLocation.parse of a texture text")
                    }
                    locations += declarator.nameAsString
                    replacements += statement to "net.minecraft.resources.Identifier ${declarator.nameAsString} = net.minecraft.resources.Identifier.parse(${initializer.getArgument(0)});"
                }
                // renderModel(pose, buffers, light, item, model, glint, r, g, b, location);
                invocation != null && (invocation.scope.isEmpty || invocation.scope.get() is ThisExpr) && invocation.arguments.size == 10 && renderModel(invocation) != null -> {
                    renderModels += renderModel(invocation)!!
                    val arguments = invocation.arguments
                    val variable = (arguments[4] as? NameExpr)?.nameAsString
                    val colour = arguments.subList(6, 9).map { argument -> (argument as? DoubleLiteralExpr)?.takeIf { it.value.endsWith("F") || it.value.endsWith("f") }?.asDouble()?.toFloat() }
                    if (!named(arguments[0], pose) || !named(arguments[1], buffers) || !named(arguments[2], light) || variable == null || prepared[variable] != 2 ||
                        arguments[3] !is NameExpr || !(arguments[5] is NameExpr || arguments[5] is BooleanLiteralExpr) || colour.any { it == null } ||
                        (arguments[9] as? NameExpr)?.nameAsString !in locations) {
                        refuse("`$statement` does not draw a posed armour model with constant colour channels and a parsed texture")
                    }
                    order++
                    val color = "0x%08X".format(argb(1.0F, colour[0]!!, colour[1]!!, colour[2]!!))
                    replacements += statement to "$helper.submit($buffers, $order, $variable, $original, $pose, $light, $color, ${arguments[9]});"
                }
                else -> {
                    val blocked = setOfNotNull(layer, buffers, original, accessorVariable, cacheVariable) + models.keys + locations
                    val read = statement.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                    if (read.any { it in blocked } || statement.findAll(MethodCallExpr::class.java).any { renderModel(it) != null || accessorRole(it) != null }) {
                        refuse("`$statement` reads the 1.21.1 layer, buffers, armour model, accessor or texture cache outside the layered drawing shape")
                    }
                }
            }
        }
        if (order == 0) refuse("it draws no armour model")
        if (prepared.values.any { it != 2 }) refuse("an armour model local is not posed and shown for the slot")
        replaced += removed
        replaced += replacements.map { it.first }
        layeredClaims += removed
        layeredClaims += replacements.map { it.first }
        return {
            removed.forEach { it.remove() }
            for ((statement, text) in replacements) check(statement.replace(StaticJavaParser.parseStatement(text))) { "$where: `$statement` cannot be replaced" }
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Remaining references: rewritten types, or a precise refusal.

    private fun references() {
        val itemTarget = "$helperPackage.LegacyArmorItem"
        val materialTarget = "$helperPackage.LegacyArmorMaterial"
        val handledTests = java.util.Collections.newSetFromMap(IdentityHashMap<InstanceOfExpr, Boolean>())
        val handledCasts = java.util.Collections.newSetFromMap(IdentityHashMap<CastExpr, Boolean>())
        val handledAnimalTests = java.util.Collections.newSetFromMap(IdentityHashMap<InstanceOfExpr, Boolean>())
        // A unit can only reach the armour API through these names: the API types, ArmorItem#getMaterial, armour item
        // classes and the material classes holding the 1.21.1 holders.
        val armourNames = itemTypes.values.map { it.nameAsString }.toSet() + materials.keys.map { it.substringBeforeLast('.').substringAfterLast('.') } +
            setOf("ArmorItem", "ArmorMaterial", "AnimalArmorItem", "getMaterial", "ArmorTrim", "TrimMaterial", "BodyType")
        for (unit in units) {
            // A project ArmorTrim mixin is rewritten as a whole by trimMixins (or refused there).
            if (unit in trimMixinUnits) continue
            val text = com.modporter.platforms.SourceMask.mask(unit.toString())
            if (armourNames.none { text.contains(it) }) continue
            // A mixin's handler signatures must match its 1.21.1 target; the removed armour API has no target to rewrite against.
            if (Neo2612EntityRendering.isMixinUnit(unit)) {
                val named = unit.findAll(ClassOrInterfaceType::class.java).firstOrNull { qualified(it) in API }
                if (named != null) {
                    failures += "Mixin ${ownerName(named)} (${where(named)}) names the removed 1.21.1 armour API (${qualified(named)}): its targets " +
                        "(e.g. ArmorTrim#innerTexture/outerTexture(Holder<ArmorMaterial>)) are gone in 26.1.2, which keys trims by equipment asset " +
                        "(ArmorTrim#layerAssetId(String, ResourceKey<EquipmentAsset>)); it needs its own 26.1.2 target contract"
                    continue
                }
            }
            var touched = unit.findAll(MethodDeclaration::class.java).any { it in replaced }
            // Unwrap Holder.direct(armorMaterial) -> armorMaterial (both 1.21.1 ArmorMaterial and Holder<ArmorMaterial> port to LegacyArmorMaterial).
            for (directCall in unit.findAll(MethodCallExpr::class.java)) {
                if (exempt(directCall) || directCall.nameAsString != "direct" || directCall.arguments.size != 1) continue
                val resolved = runCatching { directCall.resolve() }.getOrNull() ?: continue
                if (!resolved.isStatic || resolved.declaringType().qualifiedName != "net.minecraft.core.Holder") continue
                val argType = runCatching { directCall.getArgument(0).calculateResolvedType().describe() }.getOrNull()
                if (argType == ARMOR_MATERIAL) {
                    touched = true
                    bridgeUsed = true
                    val arg = directCall.getArgument(0)
                    add(unit) { directCall.replace(arg) }
                }
            }
            // Pre-match `ArmorItem local = (ArmorItem) itemExpr;` so both the VariableDeclarator and CastExpr resolve together.
            val armorCastLocals = IdentityHashMap<VariableDeclarator, CastExpr>()
            for (decl in unit.findAll(VariableDeclarator::class.java)) {
                if (exempt(decl) || qualifiedOf(decl.type) != ARMOR_ITEM) continue
                val cast = decl.initializer.orElse(null)?.let(::unwrap) as? CastExpr ?: continue
                if (qualifiedOf(cast.type) != ARMOR_ITEM) continue
                val operandType = runCatching { cast.expression.calculateResolvedType() }.getOrNull() ?: continue
                if (!operandType.isReferenceType || (operandType.asReferenceType().qualifiedName != ITEM &&
                        operandType.asReferenceType().getAllAncestors().none { it.qualifiedName == ITEM })) continue
                armorCastLocals[decl] = cast
            }
            // Handle `ArmorItem local = (ArmorItem) itemExpr;` before general type owners so CastExpr is never visited first.
            val handledCastDecls = java.util.Collections.newSetFromMap(IdentityHashMap<VariableDeclarator, Boolean>())
            for ((decl, cast) in armorCastLocals) attempt {
                armorCastView(unit, decl, cast)
                handledCastDecls += decl
                handledCasts += cast
                touched = true
            }
            // Types: grouped by the declaration that owns the outermost type.
            val owners = IdentityHashMap<Node, Type>()
            for (reference in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (exempt(reference)) continue
                val name = qualified(reference) ?: continue
                if (name !in API) continue
                var top: Type = reference
                while (top.parentNode.orElse(null) is Type) top = top.parentNode.get() as Type
                owners[top] = top
            }
            for (top in owners.keys.map { owners.getValue(it) }) attempt {
                val owner = top.parentNode.orElseThrow()
                if (owner is CastExpr && owner in handledCasts) return@attempt
                if (owner is VariableDeclarator && owner in handledCastDecls) return@attempt
                if (owner is ClassExpr && qualifiedOf(top) == ARMOR_ITEM && armorClassPredicateRewrite(unit, owner)) {
                    touched = true
                    return@attempt
                }
                if (qualifiedOf(top) == ANIMAL_ARMOR_ITEM && instanceTest(owner) != null) {
                    val test = instanceTest(owner)!!
                    if (handledAnimalTests.add(test)) animalViewTest(unit, test)
                    touched = true
                    return@attempt
                }
                if (owner is com.github.javaparser.ast.body.Parameter && qualifiedOf(top) == ANIMAL_ARMOR_ITEM) {
                    animalViewParameter(unit, owner)
                    touched = true
                    return@attempt
                }
                if (qualifiedOf(top) == ANIMAL_BODY_TYPE) {
                    viewsUsed = true
                    vanillaUsed = true
                    touched = true
                    val bodyTarget = "$helperPackage.LegacyArmorItems.BodyType"
                    when {
                        owner is com.github.javaparser.ast.body.Parameter -> add(unit) { owner.setType(StaticJavaParser.parseType(bodyTarget)) }
                        owner is VariableDeclarator -> add(unit) { owner.setType(StaticJavaParser.parseType(bodyTarget)) }
                        owner is MethodDeclaration && owner.type === top -> add(unit) { owner.setType(StaticJavaParser.parseType(bodyTarget)) }
                        owner is ClassExpr -> add(unit) { owner.replace(StaticJavaParser.parseExpression("$bodyTarget.class")) }
                        else -> throw IllegalArgumentException("1.21.1 $ANIMAL_BODY_TYPE in `$owner` (${where(owner)}) has no exact 26.1.2 transport")
                    }
                    return@attempt
                }
                val text = render(top, 0, materialTarget, itemTarget, owner)
                touched = true
                when {
                    owner is ClassOrInterfaceDeclaration && owner.extendedTypes.any { it === top } -> {
                        val index = owner.extendedTypes.indexOfFirst { it === top }
                        add(unit) { owner.extendedTypes[index] = StaticJavaParser.parseClassOrInterfaceType(text) }
                    }
                    owner is ObjectCreationExpr && owner.type === top -> {
                        add(unit) { owner.setType(StaticJavaParser.parseClassOrInterfaceType(text)) }
                        reprints.getOrPut(unit) { mutableListOf() } += owner
                    }
                    owner is com.github.javaparser.ast.body.Parameter -> add(unit) { owner.setType(StaticJavaParser.parseType(text)) }
                    owner is VariableDeclarator -> add(unit) { owner.setType(StaticJavaParser.parseType(text)) }
                    owner is MethodDeclaration && owner.type === top -> add(unit) { owner.setType(StaticJavaParser.parseType(text)) }
                    owner is ClassExpr && qualifiedOf(top) == ARMOR_TYPE -> add(unit) { owner.replace(StaticJavaParser.parseExpression("$TARGET_TYPE.class")) }
                    owner is ClassExpr && insideNonMixinAnnotation(owner) && qualifiedOf(top) in setOf(ARMOR_ITEM, ARMOR_MATERIAL, ARMOR_MATERIALS) -> {
                        if (qualifiedOf(top) == ARMOR_MATERIALS) vanillaUsed = true else bridgeUsed = true
                        add(unit) { owner.replace(StaticJavaParser.parseExpression("$text.class")) }
                    }
                    qualifiedOf(top) == ARMOR_ITEM && instanceTest(owner)?.let { registeredOnly(it.expression) } == true -> {
                        // Every tested value is one of this project's item registrations, so `instanceof ArmorItem` held exactly for
                        // the registrations built as ArmorItem or a project subclass: those are LegacyArmorItem in 26.1.2.
                        val test = instanceTest(owner)!!
                        if (handledTests.add(test)) {
                            // The lexical printer cannot rewrite type patterns: the binding becomes a cast of the operand, whose
                            // re-evaluation `p.get()` returns the same registered item (p is never reassigned; DeferredHolder#get is idempotent).
                            val pattern = test.pattern.orElse(null)
                            require(pattern == null || pattern is TypePatternExpr) { "Record pattern on an armour test has no 26.1.2 contract: $test (${where(test)})" }
                            val binding = (pattern as? TypePatternExpr)?.nameAsString
                            val uses = if (binding == null) emptyList() else {
                                val scope = test.findAncestor(MethodDeclaration::class.java).orElseThrow()
                                require(scope.findAll(TypePatternExpr::class.java).count { it.nameAsString == binding } == 1 &&
                                    scope.findAll(VariableDeclarator::class.java).none { it.nameAsString == binding } &&
                                    scope.findAll(com.github.javaparser.ast.body.Parameter::class.java).none { it.nameAsString == binding }) {
                                    "Armour test binding name is reused in its method: $test (${where(test)})"
                                }
                                scope.findAll(NameExpr::class.java).filter { it.nameAsString == binding }
                            }
                            add(unit) {
                                val type = StaticJavaParser.parseClassOrInterfaceType(itemTarget)
                                uses.forEach { use -> use.replace(EnclosedExpr(CastExpr(type.clone(), test.expression.clone()))) }
                                test.replace(InstanceOfExpr(test.expression.clone(), type.clone()))
                            }
                        }
                    }
                    qualifiedOf(top) == ARMOR_ITEM && instanceTest(owner) != null -> {
                        val test = instanceTest(owner)!!
                        if (handledTests.add(test)) viewTest(unit, test)
                    }
                    else -> throw IllegalArgumentException("1.21.1 armour type ${top} in ${owner.javaClass.simpleName} `${owner}` (${where(owner)}) has no exact 26.1.2 transport: " +
                        "ArmorItem also matched vanilla and third-party armour, which 26.1.2 builds as plain Items with an EQUIPPABLE component")
                }
            }
            // Type names used as expressions: ArmorItem.Type.X, Type.X, ArmorMaterials.X, ArmorItem.dispenseArmor(...), AnimalArmorItem.BodyType.X.
            val simpleNames = setOf("ArmorItem", "ArmorMaterial", "ArmorMaterials", "AnimalArmorItem", "BodyType", "Type", "Layer")
            val denoting = (unit.findAll(NameExpr::class.java).filter { it.nameAsString in simpleNames } +
                unit.findAll(FieldAccessExpr::class.java).filter { it.nameAsString in simpleNames }).filter { !exempt(it) }
            for (expression in denoting) {
                val name = typeDenoted(expression) ?: continue
                if (name !in API) continue
                // Only the outermost type-denoting expression decides (ArmorItem inside ArmorItem.Type or AnimalArmorItem.BodyType).
                val parent = expression.parentNode.orElse(null)
                if (parent is FieldAccessExpr && parent.scope === expression && typeDenoted(parent) != null) continue
                touched = true
                if (name == ANIMAL_ARMOR_ITEM && parent is FieldAccessExpr && parent.scope === expression && parent.nameAsString == "BodyType") {
                    viewsUsed = true
                    vanillaUsed = true
                    add(unit) { parent.replace(StaticJavaParser.parseExpression("$helperPackage.LegacyArmorItems.BodyType")) }
                    continue
                }
                if (name == ANIMAL_BODY_TYPE) {
                    viewsUsed = true
                    vanillaUsed = true
                    add(unit) { expression.replace(StaticJavaParser.parseExpression("$helperPackage.LegacyArmorItems.BodyType")) }
                    continue
                }
                if (name == ARMOR_MATERIALS && parent is FieldAccessExpr && parent.scope === expression) {
                    attempt {
                        require(parent.nameAsString in VANILLA_MATERIALS) { "1.21.1 ArmorMaterials.${parent.nameAsString} (${where(parent)}) is no 1.21.1 vanilla material" }
                        vanillaUsed = true
                        add(unit) { parent.replace(StaticJavaParser.parseExpression("$helperPackage.LegacyArmorMaterials.${parent.nameAsString}")) }
                    }
                    continue
                }
                if (name == ARMOR_ITEM && (parent is MethodCallExpr && parent.scope.orElse(null) === expression && parent.nameAsString == "dispenseArmor" &&
                        parent.arguments.size == 2 || parent is FieldAccessExpr && parent.scope === expression && parent.nameAsString == "DISPENSE_ITEM_BEHAVIOR")) {
                    // Vanilla 26.1.2 armour, heads and other equippables dispense through EquipmentDispenseItemBehavior.
                    val target = "net.minecraft.core.dispenser.EquipmentDispenseItemBehavior"
                    add(unit) {
                        if (parent is MethodCallExpr) parent.replace(MethodCallExpr(StaticJavaParser.parseExpression(target), "dispenseEquipment", parent.arguments))
                        else parent.replace(StaticJavaParser.parseExpression("$target.INSTANCE"))
                    }
                    notes += ReportNote("Armour platform changes", "${where(expression)}: 1.21.1 ArmorItem.${if (parent is MethodCallExpr) "dispenseArmor" else "DISPENSE_ITEM_BEHAVIOR"} -> " +
                        "26.1.2 EquipmentDispenseItemBehavior.${if (parent is MethodCallExpr) "dispenseEquipment" else "INSTANCE"}, as vanilla 26.1.2 dispenses its own " +
                        "equipment: the target is the first living entity that canEquipWithDispenser (1.21.1: not a spectator and MobCanWearArmorEntitySelector), " +
                        "and a mob keeps the item as a guaranteed drop (1.21.1: drop chance 2.0)")
                    continue
                }
                attempt {
                    require(name == ARMOR_TYPE) {
                        "1.21.1 $name member ${parent ?: expression} (${where(expression)}) has no exact 26.1.2 transport" +
                            if (name == ARMOR_MATERIALS) ": vanilla material holders of the removed armor_material registry" else ""
                    }
                    require(parent is FieldAccessExpr || parent is MethodCallExpr && parent.nameAsString in setOf("values", "valueOf")) {
                        "1.21.1 ArmorItem.Type use ${parent ?: expression} (${where(expression)}) needs an explicit transport"
                    }
                    add(unit) { expression.replace(StaticJavaParser.parseExpression(TARGET_TYPE)) }
                }
            }
            // Holder<ArmorMaterial> / ArmorMaterial members, TrimMaterial / ArmorTrim 1.21.1 members, and ArmorItem.Type#hasTrims, by name first.
            val memberNames = setOf("value", "is", "unwrapKey", "unwrap", "getKey", "getRegisteredName", "equals", "hashCode", "kind", "isBound",
                "tags", "getDelegate", "canSerializeIn", "get", "getId", "asOptional", "defense", "enchantmentValue", "equipSound",
                "repairIngredient", "layers", "toughness", "knockbackResistance", "getDefense", "hasTrims", "toString", "outerTexture", "innerTexture",
                "overrideArmorMaterials", "assetName", "ingredient", "itemModelIndex", "hasPatternAndMaterial", "withTooltip")
            for (creation in unit.findAll(ObjectCreationExpr::class.java)) {
                if (exempt(creation) || creation.arguments.size != 3) continue
                if (qualified(creation.type) != TRIM) continue
                val showArg = creation.getArgument(2)
                if (showArg is NameExpr || showArg is BooleanLiteralExpr) {
                    touched = true
                    add(unit) { creation.arguments.removeAt(2) }
                    notes += ReportNote("Armour platform changes", "${where(creation)}: 1.21.1 new ArmorTrim(material, pattern, showInTooltip) -> 26.1.2 new ArmorTrim(material, pattern)")
                }
            }
            for (call in unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString in memberNames }) {
                if (exempt(call)) continue
                val scope = call.scope.orElse(null) ?: continue
                val type = runCatching { scope.calculateResolvedType() }.getOrNull() ?: continue
                if (!type.isReferenceType) continue
                val reference = type.asReferenceType()
                if (reference.qualifiedName == ARMOR_TYPE && call.nameAsString == "hasTrims") {
                    failures += "1.21.1 ArmorItem.Type#hasTrims has no 26.1.2 ArmorType member: $call (${where(call)})"
                }
                if (reference.qualifiedName == TRIM && call.nameAsString in setOf("outerTexture", "innerTexture") && call.arguments.size == 1) {
                    touched = true
                    attempt { trimTexture(unit, call) }
                    continue
                }
                if (reference.qualifiedName == TRIM && call.nameAsString == "hasPatternAndMaterial" && call.arguments.size == 2) {
                    touched = true
                    vanillaUsed = true
                    val pat = call.getArgument(0)
                    val mat = call.getArgument(1)
                    add(unit) {
                        call.replace(MethodCallExpr(
                            StaticJavaParser.parseExpression("$helperPackage.LegacyArmorMaterials"),
                            "hasPatternAndMaterial",
                            com.github.javaparser.ast.NodeList(scope, pat, mat)
                        ))
                    }
                    continue
                }
                if (reference.qualifiedName == TRIM && call.nameAsString == "withTooltip" && call.arguments.size == 1 &&
                    (call.getArgument(0) is NameExpr || call.getArgument(0) is BooleanLiteralExpr)) {
                    touched = true
                    add(unit) { call.replace(scope) }
                    continue
                }
                if (reference.qualifiedName == TRIM_MATERIAL && call.arguments.isEmpty()) {
                    when (call.nameAsString) {
                        "overrideArmorMaterials" -> {
                            touched = true
                            vanillaUsed = true
                            attempt { trimOverrideArmorMaterials(unit, call, scope) }
                            continue
                        }
                        "assetName" -> {
                            touched = true
                            add(unit) { call.replace(MethodCallExpr(MethodCallExpr(MethodCallExpr(scope, "assets"), "base"), "suffix")) }
                            continue
                        }
                        "ingredient" -> {
                            touched = true
                            vanillaUsed = true
                            add(unit) {
                                call.replace(MethodCallExpr(
                                    StaticJavaParser.parseExpression("$helperPackage.LegacyArmorMaterials"),
                                    "trimIngredient",
                                    com.github.javaparser.ast.NodeList(scope)
                                ))
                            }
                            continue
                        }
                        "itemModelIndex" -> {
                            touched = true
                            vanillaUsed = true
                            add(unit) {
                                call.replace(MethodCallExpr(
                                    StaticJavaParser.parseExpression("$helperPackage.LegacyArmorMaterials"),
                                    "trimItemModelIndex",
                                    com.github.javaparser.ast.NodeList(scope)
                                ))
                            }
                            continue
                        }
                    }
                }
                val holder = reference.qualifiedName in HOLDERS && reference.typeParametersValues().firstOrNull()?.describe() == ARMOR_MATERIAL
                if (holder || reference.qualifiedName == ARMOR_MATERIAL) {
                    touched = true
                    attempt { materialMember(unit, call, holder) }
                }
            }
            if (touched) attempt { removeImports(unit) }
        }
    }

    /**
     * `item instanceof ArmorItem [b]` on an Item of unknown origin -> `LegacyArmorItems.view(item) instanceof LegacyArmorItems.View [b]`
     * (or `view(item) != null`). Vanilla and this mod's armour keep their exact 1.21.1 material and type; another mod's armour
     * is recognised by the 26.1.2 humanoid armour tags and carries a foreign material, so [b] may only give its slot or type,
     * or a material that is compared with a known one ([proveViewUses]).
     */
    private fun viewTest(unit: CompilationUnit, test: InstanceOfExpr) {
        val operand = runCatching { test.expression.calculateResolvedType() }.getOrNull()
        require(operand != null && operand.isReferenceType && (operand.asReferenceType().qualifiedName == ITEM ||
            operand.asReferenceType().getAllAncestors().any { it.qualifiedName == ITEM })) {
            "1.21.1 `$test` (${where(test)}) tests a value that is not an Item; only Item operands have an ArmorItem view"
        }
        val pattern = test.pattern.orElse(null)
        require(pattern == null || pattern is TypePatternExpr) { "Record pattern on an armour test has no 26.1.2 contract: $test (${where(test)})" }
        val binding = (pattern as? TypePatternExpr)?.nameAsString
        val forwarded = if (binding != null) proveViewUses(test, binding) else emptyList()
        if (forwarded.isNotEmpty()) {
            add(unit) { forwarded.forEach { use -> use.replace(MethodCallExpr(NameExpr(binding!!), "item")) } }
            notes += ReportNote("Armour platform changes", "${where(test)}: ${forwarded.map { (it.parentNode.get() as MethodCallExpr).nameAsString }.distinct()} " +
                "on the 1.21.1 ArmorItem are Item methods (ArmorItem does not redeclare them): they are called on the view's item, the same object " +
                "1.21.1 dispatched on; what each method answers in 26.1.2 is that Item method's own 26.1.2 behaviour")
        }
        viewsUsed = true
        vanillaUsed = true
        val view = "$helperPackage.LegacyArmorItems"
        // The lexical printer's syntax model of instanceof has no pattern, so a planned pattern test would print without its
        // binding. The replacement is parsed from text with its own lexical tokens instead (printed as written); the operand
        // text is taken when the edit runs, after the API renames inside it.
        add(unit) {
            val operand = com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.print(test.expression)
            val text = if (binding == null) "$view.view($operand) != null" else "$view.view($operand) instanceof $view.View $binding"
            val parsed = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration()
                .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21))
                .parse("class ModporterArmourView { Object view() { return $text; } }")
            check(parsed.isSuccessful) { "Cannot parse the ArmorItem view `$text`: ${parsed.problems}" }
            val snippet = parsed.result.orElseThrow()
            com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(snippet)
            test.replace(snippet.findFirst(ReturnStmt::class.java).orElseThrow().expression.orElseThrow())
        }
        notes += ReportNote("Armour platform changes", "${where(test)}: 1.21.1 `$test` -> LegacyArmorItems.view: exact for vanilla (the 30 1.21.1 vanilla " +
            "ArmorItems) and this mod's armour; another mod's item has no 1.21.1 ArmorItem identity in 26.1.2 and counts as armour when 26.1.2 tags it " +
            "#minecraft:head_armor/chest_armor/leg_armor/foot_armor (the platform's humanoid armour, which defines armour enchanting and trims) or, for " +
            "1.21.1 AnimalArmorItems (BODY), NeoForge #c:armors/horse or #c:armors/wolf (NeoForge 26.1.2 data/c/tags/item/armors/horse.json and wolf.json: " +
            "the vanilla horse armours and wolf_armor), with a foreign material that equals no vanilla or ${modId} material")
    }

    /**
     * `ArmorItem local = (ArmorItem) itemExpr;` -> `LegacyArmorItems.View local = LegacyArmorItems.requireView(itemExpr);`
     * when [decl] is never reassigned and every read is exact through `LegacyArmorItems.View`.
     */
    private fun armorCastView(unit: CompilationUnit, decl: VariableDeclarator, cast: CastExpr) {
        val binding = decl.nameAsString
        val methodScope: Node = decl.findAncestor(MethodDeclaration::class.java).orElse(null)
            ?: decl.findAncestor(BodyDeclaration::class.java).orElseThrow()
        val lexicalScope: Node = decl.findAncestor(BlockStmt::class.java).orElse(null) ?: methodScope
        require(lexicalScope.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == binding }) {
            "1.21.1 armour cast `$decl` (${where(decl)}) is reassigned"
        }
        val forwarded = proveViewUses(decl, binding, allowVariableDeclarator = decl)
        if (forwarded.isNotEmpty()) {
            add(unit) { forwarded.forEach { use -> use.replace(MethodCallExpr(NameExpr(binding), "item")) } }
        }
        viewsUsed = true
        vanillaUsed = true
        val view = "$helperPackage.LegacyArmorItems"
        add(unit) {
            decl.setType(StaticJavaParser.parseType("$view.View"))
            cast.replace(MethodCallExpr(StaticJavaParser.parseExpression(view), "requireView",
                com.github.javaparser.ast.NodeList(cast.expression.clone())))
        }
        notes += ReportNote("Armour platform changes", "${where(decl)}: 1.21.1 `$decl` -> LegacyArmorItems.requireView (preserves ClassCastException on non-armour items; attribute-backed defense/toughness for foreign armour)")
    }

    /**
     * `classPredicate(ArmorItem.class)` where the helper returns a `Predicate<ItemStack>` testing
     * `[!s.isEmpty() &&] clazz.isInstance(s.getItem())` (or `Predicate<Item>` testing `clazz.isInstance(i)`).
     */
    private fun armorClassPredicateRewrite(unit: CompilationUnit, classExpr: ClassExpr): Boolean {
        val call = classExpr.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (call.arguments.size != 1 || call.getArgument(0) !== classExpr) return false
        val resolved = runCatching { call.resolve() }.getOrNull() ?: return false
        val decl = projectTypes[resolved.declaringType().qualifiedName]?.methods?.singleOrNull {
            it.nameAsString == call.nameAsString && it.parameters.size == 1
        } ?: (resolved.toAst().orElse(null) as? MethodDeclaration) ?: return false
        val paramName = decl.getParameter(0).nameAsString
        val returned = (decl.body.orElse(null)?.statements?.singleOrNull() as? ReturnStmt)?.expression?.orElse(null) as? LambdaExpr ?: return false
        if (returned.parameters.size != 1) return false
        val lambdaParam = returned.parameters[0].nameAsString
        val bodyExpr = lambdaBody(returned)?.let(::unwrap) ?: return false

        fun isInstanceCall(expr: Expression): Expression? {
            val mc = unwrap(expr) as? MethodCallExpr ?: return null
            if (mc.nameAsString != "isInstance" || mc.arguments.size != 1) return null
            if ((mc.scope.orElse(null) as? NameExpr)?.nameAsString != paramName) return null
            return unwrap(mc.getArgument(0))
        }
        fun isNotEmptyCheck(expr: Expression): Boolean {
            val u = unwrap(expr) as? UnaryExpr ?: return false
            if (u.operator != UnaryExpr.Operator.LOGICAL_COMPLEMENT) return false
            val mc = unwrap(u.expression) as? MethodCallExpr ?: return false
            return mc.nameAsString == "isEmpty" && mc.arguments.isEmpty() && (mc.scope.orElse(null) as? NameExpr)?.nameAsString == lambdaParam
        }
        fun isGetItem(expr: Expression): Boolean {
            val mc = unwrap(expr) as? MethodCallExpr ?: return false
            return mc.nameAsString == "getItem" && mc.arguments.isEmpty() && (mc.scope.orElse(null) as? NameExpr)?.nameAsString == lambdaParam
        }

        val view = "$helperPackage.LegacyArmorItems"
        val replacement = when {
            bodyExpr is BinaryExpr && bodyExpr.operator == BinaryExpr.Operator.AND &&
                isNotEmptyCheck(bodyExpr.left) && isInstanceCall(bodyExpr.right)?.let(::isGetItem) == true ->
                "(net.minecraft.world.item.ItemStack modporterStack) -> !modporterStack.isEmpty() && $view.view(modporterStack.getItem()) != null"
            isInstanceCall(bodyExpr)?.let(::isGetItem) == true ->
                "(net.minecraft.world.item.ItemStack modporterStack) -> $view.view(modporterStack.getItem()) != null"
            isInstanceCall(bodyExpr)?.let { (it as? NameExpr)?.nameAsString == lambdaParam } == true ->
                "(net.minecraft.world.item.Item modporterItem) -> $view.view(modporterItem) != null"
            else -> return false
        }
        viewsUsed = true
        vanillaUsed = true
        replaced += call
        add(unit) { call.replace(StaticJavaParser.parseExpression(replacement)) }
        notes += ReportNote("Armour platform changes", "${where(call)}: 1.21.1 `$call` -> inline LegacyArmorItems.view(...) != null predicate")
        return true
    }

    /** `item instanceof AnimalArmorItem [b]` -> `LegacyArmorItems.animalView(item) instanceof LegacyArmorItems.AnimalView [b]`. */
    private fun animalViewTest(unit: CompilationUnit, test: InstanceOfExpr) {
        val operand = runCatching { test.expression.calculateResolvedType() }.getOrNull()
        require(operand != null && operand.isReferenceType && (operand.asReferenceType().qualifiedName == ITEM ||
            operand.asReferenceType().getAllAncestors().any { it.qualifiedName == ITEM })) {
            "1.21.1 `$test` (${where(test)}) tests a value that is not an Item; only Item operands have an AnimalArmorItem view"
        }
        val pattern = test.pattern.orElse(null)
        require(pattern == null || pattern is TypePatternExpr) { "Record pattern on an animal armour test has no 26.1.2 contract: $test (${where(test)})" }
        val binding = (pattern as? TypePatternExpr)?.nameAsString
        val forwarded = if (binding != null) proveAnimalViewUses(test, binding) else emptyList()
        if (forwarded.isNotEmpty()) {
            add(unit) { forwarded.forEach { use -> use.replace(MethodCallExpr(NameExpr(binding!!), "item")) } }
        }
        viewsUsed = true
        vanillaUsed = true
        val view = "$helperPackage.LegacyArmorItems"
        add(unit) {
            val operandText = com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.print(test.expression)
            val text = if (binding == null) "$view.animalView($operandText) != null" else "$view.animalView($operandText) instanceof $view.AnimalView $binding"
            val parsed = com.github.javaparser.JavaParser(com.github.javaparser.ParserConfiguration()
                .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_21))
                .parse("class ModporterAnimalArmourView { Object view() { return $text; } }")
            check(parsed.isSuccessful) { "Cannot parse the AnimalArmorItem view `$text`: ${parsed.problems}" }
            val snippet = parsed.result.orElseThrow()
            com.github.javaparser.printer.lexicalpreservation.LexicalPreservingPrinter.setup(snippet)
            test.replace(snippet.findFirst(ReturnStmt::class.java).orElseThrow().expression.orElseThrow())
        }
        notes += ReportNote("Armour platform changes", "${where(test)}: 1.21.1 `$test` -> LegacyArmorItems.animalView")
    }

    /** Private helper parameter `AnimalArmorItem p` -> `LegacyArmorItems.AnimalView p` when all uses and callers are view-safe. */
    private fun animalViewParameter(unit: CompilationUnit, parameter: com.github.javaparser.ast.body.Parameter) {
        val method = parameter.parentNode.orElse(null) as? MethodDeclaration
            ?: throw IllegalArgumentException("1.21.1 $ANIMAL_ARMOR_ITEM in `$parameter` (${where(parameter)}) has no exact 26.1.2 transport")
        require(method.isPrivate) {
            "1.21.1 $ANIMAL_ARMOR_ITEM parameter `$parameter` in non-private ${ownerName(method)}#${method.nameAsString} (${where(parameter)}) has no exact 26.1.2 transport"
        }
        val binding = parameter.nameAsString
        require(method.findAll(AssignExpr::class.java).none { (it.target as? NameExpr)?.nameAsString == binding }) {
            "1.21.1 $ANIMAL_ARMOR_ITEM parameter `$parameter` (${where(parameter)}) is reassigned"
        }
        val forwarded = proveAnimalViewUses(parameter, binding, allowParameter = parameter)
        if (forwarded.isNotEmpty()) {
            add(unit) { forwarded.forEach { use -> use.replace(MethodCallExpr(NameExpr(binding), "item")) } }
        }
        viewsUsed = true
        vanillaUsed = true
        add(unit) { parameter.setType(StaticJavaParser.parseType("$helperPackage.LegacyArmorItems.AnimalView")) }
        notes += ReportNote("Armour platform changes", "${where(parameter)}: 1.21.1 private helper parameter `$parameter` -> LegacyArmorItems.AnimalView")
    }

    private fun proveAnimalViewUses(anchor: Node, binding: String, allowParameter: com.github.javaparser.ast.body.Parameter? = null): List<NameExpr> {
        val scope: Node = anchor.findAncestor(MethodDeclaration::class.java).orElse(null) ?: anchor.findAncestor(BodyDeclaration::class.java).orElseThrow()
        require(scope.findAll(TypePatternExpr::class.java).count { it.nameAsString == binding } <= (if (allowParameter == null) 1 else 0) &&
            scope.findAll(VariableDeclarator::class.java).none { it.nameAsString == binding } &&
            scope.findAll(com.github.javaparser.ast.body.Parameter::class.java).all { it === allowParameter || it.nameAsString != binding }) {
            "Animal armour binding name `$binding` is reused in its method (${where(anchor)})"
        }
        val forwarded = mutableListOf<NameExpr>()
        val allowedMethods = setOf("getBodyType", "getTexture", "getOverlayTexture", "getBreakingSound", "getEquipmentSlot", "getType")
        for (use in scope.findAll(NameExpr::class.java).filter { it.nameAsString == binding }) {
            if (exempt(use)) continue
            val parent = use.parentNode.orElse(null)
            if (parent is MethodCallExpr && parent.scope.orElse(null) === use) {
                if (itemMember(parent)) {
                    forwarded += use
                    continue
                }
                if (parent.arguments.isEmpty() && parent.nameAsString in allowedMethods) continue
            }
            if (parent is MethodCallExpr && parent.arguments.any { it === use }) {
                val resolved = runCatching { parent.resolve() }.getOrNull()
                val idx = parent.arguments.indexOfFirst { it === use }
                val targetDecl = resolved?.let { r ->
                    projectTypes[r.declaringType().qualifiedName]?.methods?.singleOrNull {
                        it.isPrivate && it.nameAsString == parent.nameAsString && it.parameters.size == parent.arguments.size
                    }
                }
                if (targetDecl != null && qualifiedOf(targetDecl.getParameter(idx).type) == ANIMAL_ARMOR_ITEM) continue
            }
            throw IllegalArgumentException("1.21.1 AnimalArmorItem binding `$binding` (${where(use)}) is used beyond its view members: ${parent ?: use}")
        }
        return forwarded
    }

    /**
     * Every use of the view binding [binding] is exact for vanilla, project and foreign armour alike; returns the uses whose
     * call is an Item method, which read the view's item.
     */
    private fun proveViewUses(test: Node, binding: String, allowVariableDeclarator: VariableDeclarator? = null): List<NameExpr> {
        val methodScope: Node = test.findAncestor(MethodDeclaration::class.java).orElse(null) ?: test.findAncestor(BodyDeclaration::class.java).orElseThrow()
        val scope: Node = if (allowVariableDeclarator != null) {
            allowVariableDeclarator.findAncestor(BlockStmt::class.java).orElse(null) ?: methodScope
        } else methodScope
        require(scope.findAll(TypePatternExpr::class.java).count { it.nameAsString == binding } <= (if (allowVariableDeclarator == null) 1 else 0) &&
            scope.findAll(VariableDeclarator::class.java).all { it === allowVariableDeclarator || it.nameAsString != binding } &&
            scope.findAll(com.github.javaparser.ast.body.Parameter::class.java).none { it.nameAsString == binding } &&
            methodScope.findAll(com.github.javaparser.ast.body.Parameter::class.java).none { it.nameAsString == binding }) {
            "Armour test binding name is reused in its method: $test (${where(test)})"
        }
        fun fail(use: Node, why: String): Nothing = throw IllegalArgumentException(
            "1.21.1 `$test` (${where(test)}): $why: ${use.parentNode.orElse(use)}; another mod's armour has no 26.1.2 material to answer it")
        /** The comparison `m.is(x)` / `m.equals(x)` whose argument cannot be another view's material. */
        fun comparison(receiver: Expression): Boolean {
            val call = receiver.parentNode.orElse(null) as? MethodCallExpr ?: return false
            return call.scope.orElse(null) === receiver && call.nameAsString in setOf("is", "equals") && call.arguments.size == 1 &&
                call.getArgument(0).findAll(MethodCallExpr::class.java).none { it.nameAsString == "getMaterial" }
        }
        /**
         * Reads backed by 26.1.2 `DataComponents.EQUIPPABLE` / `ATTRIBUTE_MODIFIERS` on foreign armour items too
         * (`getKey()`, `unwrapKey()`, `getRegisteredName()`, `value().equipSound()`, `value().getDefense(type)`, `value().toughness()`, `value().knockbackResistance()`).
         */
        fun componentSafeRead(receiver: Expression): Boolean {
            val parent = receiver.parentNode.orElse(null) as? MethodCallExpr ?: return false
            if (parent.scope.orElse(null) !== receiver || parent.arguments.isNotEmpty()) return false
            if (parent.nameAsString in setOf("getKey", "unwrapKey", "getRegisteredName")) return true
            if (parent.nameAsString == "value") {
                val member = parent.parentNode.orElse(null) as? MethodCallExpr ?: return false
                if (member.scope.orElse(null) !== parent) return false
                if (member.arguments.isEmpty() && member.nameAsString in setOf("equipSound", "toughness", "knockbackResistance")) return true
                if (member.arguments.size == 1 && member.nameAsString == "getDefense") return true
            }
            return false
        }
        fun known(expression: Expression): Boolean {
            val field = runCatching { (expression as? FieldAccessExpr)?.resolve() ?: (expression as? NameExpr)?.resolve() }.getOrNull()
                ?.takeIf { it.isField }?.asField() ?: return false
            val owner = field.declaringType().qualifiedName
            return owner == ARMOR_MATERIALS && field.name in VANILLA_MATERIALS || "$owner.${field.name}" in materials
        }
        val forwarded = mutableListOf<NameExpr>()
        val candidateUses = if (allowVariableDeclarator != null && scope is BlockStmt) {
            val declStmt = allowVariableDeclarator.parentNode.orElse(null)?.parentNode?.orElse(null) as? Statement
            val idx = if (declStmt != null) scope.statements.indexOfFirst { it === declStmt } else -1
            if (idx >= 0) scope.statements.drop(idx + 1).flatMap { it.findAll(NameExpr::class.java) }.filter { it.nameAsString == binding }
            else scope.findAll(NameExpr::class.java).filter { it.nameAsString == binding }
        } else {
            scope.findAll(NameExpr::class.java).filter { it.nameAsString == binding }
        }
        for (use in candidateUses) {
            // A use inside code this family replaces as a whole (a layered armour drawing) has no 26.1.2 counterpart to bind.
            if (exempt(use)) continue
            val call = use.parentNode.orElse(null) as? MethodCallExpr
            if (call == null || call.scope.orElse(null) !== use) fail(use, "the ArmorItem is used beyond its members")
            // A method the 1.21.1 ArmorItem inherits from Item (or Item's supertypes) dispatches on the item object itself,
            // which the view carries: `view.item().m(...)` is the same call on the same object.
            if (itemMember(call)) {
                forwarded += use
                continue
            }
            if (call.arguments.isNotEmpty()) fail(use, "the ArmorItem is used beyond its members")
            when (call.nameAsString) {
                "getEquipmentSlot", "getType", "getDefense", "getToughness" -> Unit
                "getMaterial" -> {
                    if (comparison(call) || componentSafeRead(call)) continue
                    val local = call.parentNode.orElse(null) as? VariableDeclarator
                    if (local == null || local.initializer.orElse(null) !== call) fail(use, "its material is used beyond a comparison")
                    val name = local.nameAsString
                    if (scope.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name }) fail(use, "its material variable is reassigned")
                    for (read in scope.findAll(NameExpr::class.java).filter { it.nameAsString == name }) {
                        if (comparison(read) || componentSafeRead(read)) continue
                        // Inside `if (m.is(K1) || m.equals(K2) ...)` with known materials, m is one of them.
                        val guarded = generateSequence(read as Node) { it.parentNode.orElse(null) }.zipWithNext().any { (child, parent) ->
                            parent is IfStmt && parent.thenStmt === child && orChain(parent.condition).all { term ->
                                term is MethodCallExpr && term.nameAsString in setOf("is", "equals") && term.arguments.size == 1 &&
                                    (term.scope.orElse(null) as? NameExpr)?.nameAsString == name && known(term.getArgument(0))
                            }
                        }
                        if (!guarded) fail(read, "its material flows beyond comparisons with known materials")
                    }
                }
                else -> fail(use, "ArmorItem#${call.nameAsString} needs the 1.21.1 material values")
            }
        }
        return forwarded
    }

    /** The resolved method of [call] is declared by 1.21.1 Item or one of Item's supertypes, so ArmorItem does not redeclare it. */
    private fun itemMember(call: MethodCallExpr): Boolean {
        val owner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() ?: return false
        return owner in itemAncestry()
    }

    /** Item and its supertypes on the 1.21.1 classpath (IItemExtension, ItemLike, FeatureElement, Object, ...). */
    // A function, not a property: the init block that analyses the project runs before later property initializers.
    private fun itemAncestry(): Set<String> {
        val item = runCatching { types.solveType(ITEM) }.getOrNull() ?: return setOf(ITEM)
        return setOf(ITEM) + runCatching { item.getAllAncestors().map { it.qualifiedName } }.getOrDefault(emptyList())
    }

    private fun orChain(expression: Expression): List<Expression> = when {
        expression is EnclosedExpr -> orChain(expression.inner)
        expression is BinaryExpr && expression.operator == BinaryExpr.Operator.OR -> orChain(expression.left) + orChain(expression.right)
        else -> listOf(expression)
    }

    /**
     * Members of a 1.21.1 `Holder<ArmorMaterial>` (a LegacyArmorMaterial now) and of its `value()` record: registry identity
     * (is/equals with another holder, getKey, unwrapKey, getRegisteredName, hashCode) and the record values 26.1.2 keeps
     * with the same type; the repair ingredient supplier becomes LegacyArmorMaterial#repairIngredient.
     */
    private fun materialMember(unit: CompilationUnit, call: MethodCallExpr, holder: Boolean) {
        fun fail(): Nothing = throw IllegalArgumentException("1.21.1 ${if (holder) "Holder<ArmorMaterial>" else "ArmorMaterial"}#${call.nameAsString} " +
            "(${where(call)}: $call) has no exact 26.1.2 transport: 26.1.2 has no armor_material registry, and its ArmorMaterial keeps a repair TagKey " +
            "and an equipment asset instead of a repair Supplier<Ingredient> and layers")
        if (holder) {
            when (call.nameAsString) {
                "is" -> {
                    val argument = runCatching { call.getArgument(0).calculateResolvedType() }.getOrNull()
                    if (call.arguments.size != 1 || argument == null || !argument.isReferenceType || argument.asReferenceType().qualifiedName !in HOLDERS ||
                        argument.asReferenceType().typeParametersValues().firstOrNull()?.describe() != ARMOR_MATERIAL) fail()
                }
                "equals" -> if (call.arguments.size != 1) fail()
                "getKey", "unwrapKey", "getRegisteredName", "hashCode" -> if (call.arguments.isNotEmpty()) fail()
                "value" -> {
                    if (call.arguments.isNotEmpty()) fail()
                    val member = call.parentNode.orElse(null) as? MethodCallExpr
                    val chainedValid = member != null && member.scope.orElse(null) === call && (
                        (member.arguments.isEmpty() && member.nameAsString in SAME_VALUE_MEMBERS + "repairIngredient" + "layers" + "defense") ||
                        (member.arguments.size == 1 && member.nameAsString == "getDefense"))
                    if (!chainedValid) {
                        if (expectsArmorMaterial(call)) {
                            bridgeUsed = true
                            val receiver = call.scope.orElseThrow()
                            add(unit) { call.replace(receiver) }
                        } else {
                            fail()
                        }
                    }
                }
                else -> fail()
            }
            return
        }
        val value = call.scope.orElse(null) as? MethodCallExpr
        val holderType = value?.scope?.orElse(null)?.let { runCatching { it.calculateResolvedType() }.getOrNull() }
        val fromHolderValue = value != null && value.nameAsString == "value" && value.arguments.isEmpty() && holderType != null &&
            holderType.isReferenceType && holderType.asReferenceType().qualifiedName in HOLDERS
        if (fromHolderValue) {
            val material = value!!.scope.get()
            when {
                call.arguments.isEmpty() && call.nameAsString in setOf("equipSound", "toughness", "knockbackResistance") -> {
                    // Use LegacyArmorMaterial directly so foreign armour items resolve EQUIPPABLE / ATTRIBUTE_MODIFIERS without failing known().
                    add(unit) { call.replace(MethodCallExpr(material, call.nameAsString)) }
                }
                call.arguments.isEmpty() && call.nameAsString in SAME_VALUE_MEMBERS -> Unit
                call.arguments.isEmpty() && call.nameAsString in setOf("repairIngredient", "layers", "defense") -> {
                    add(unit) { call.replace(MethodCallExpr(material, call.nameAsString)) }
                }
                call.arguments.size == 1 && call.nameAsString == "getDefense" -> {
                    val arg = call.getArgument(0)
                    add(unit) { call.replace(MethodCallExpr(material, "getDefense", com.github.javaparser.ast.NodeList(arg))) }
                }
                else -> fail()
            }
            return
        }
        // Bare 1.21.1 ArmorMaterial receiver (rewritten to LegacyArmorMaterial): allow members implemented directly on LegacyArmorMaterial.
        val directAllowed = (call.arguments.isEmpty() && call.nameAsString in SAME_VALUE_MEMBERS + "repairIngredient" + "layers" + "defense") ||
            (call.arguments.size == 1 && call.nameAsString == "getDefense")
        if (!directAllowed) fail()
        bridgeUsed = true
    }

    /** True when [expression] flows directly into a position whose 1.21.1 type is `ArmorMaterial` (rewritten to `LegacyArmorMaterial`). */
    private fun expectsArmorMaterial(expression: Expression): Boolean {
        val parent = expression.parentNode.orElse(null) ?: return false
        return when (parent) {
            is ReturnStmt -> {
                val enclosing = parent.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return false
                qualifiedOf(enclosing.type) == ARMOR_MATERIAL
            }
            is VariableDeclarator -> parent.initializer.orElse(null) === expression && qualifiedOf(parent.type) == ARMOR_MATERIAL
            is AssignExpr -> parent.value === expression && runCatching { parent.target.calculateResolvedType().describe() }.getOrNull() == ARMOR_MATERIAL
            is MethodCallExpr -> {
                val idx = parent.arguments.indexOfFirst { it === expression }
                if (idx < 0) return false
                val direct = runCatching { parent.resolve().getParam(idx).type.describe() }.getOrNull()
                if (direct == ARMOR_MATERIAL) return true
                // Generic container calls such as `Map<ArmorMaterial, String>.put(k, v)` where `getParam(0)` may return type variable `K`.
                val scopeType = parent.scope.orElse(null)?.let { runCatching { it.calculateResolvedType() }.getOrNull() }
                if (scopeType != null && scopeType.isReferenceType) {
                    val ref = scopeType.asReferenceType()
                    val paramType = runCatching { parent.resolve().getParam(idx).type }.getOrNull()
                    if (paramType != null && paramType.isTypeVariable) {
                        val substituted = runCatching { ref.useThisTypeParametersOnTheGivenType(paramType) }.getOrNull()
                        if (substituted != null && substituted.describe() == ARMOR_MATERIAL) return true
                    }
                    if (parent.nameAsString == "put" && idx == 0 && ref.typeParametersValues().firstOrNull()?.describe() == ARMOR_MATERIAL) {
                        return true
                    }
                }
                false
            }
            else -> false
        }
    }

    private fun insideNonMixinAnnotation(node: Node): Boolean {
        val ann = node.findAncestor(AnnotationExpr::class.java).orElse(null) ?: return false
        return ann.nameAsString.substringAfterLast('.') != "Mixin"
    }

    private fun isTrimTextureMaterialLookup(lookup: MethodCallExpr): Boolean {
        val trimCall = lookup.parentNode.orElse(null) as? MethodCallExpr ?: return false
        if (trimCall.arguments.size != 1 || trimCall.getArgument(0) !== lookup ||
            trimCall.nameAsString !in setOf("innerTexture", "outerTexture")) return false
        val trimScope = trimCall.scope.orElse(null) ?: return false
        val trimType = runCatching { trimScope.calculateResolvedType() }.getOrNull()
        if (trimType == null || !trimType.isReferenceType || trimType.asReferenceType().qualifiedName != TRIM) return false
        val arg1Type = runCatching { lookup.getArgument(1).calculateResolvedType().describe() }.getOrNull()
        return arg1Type == ARMOR_MATERIAL
    }

    private fun trimOverrideArmorMaterials(unit: CompilationUnit, call: MethodCallExpr, scope: Expression) {
        val parentCall = call.parentNode.orElse(null) as? MethodCallExpr
        val lambdaKeyUnwraps = mutableListOf<MethodCallExpr>()
        if (parentCall != null && parentCall.scope.orElse(null) === call && parentCall.nameAsString == "forEach" && parentCall.arguments.size == 1) {
            val lambda = parentCall.getArgument(0) as? LambdaExpr
            val keyParam = lambda?.parameters?.firstOrNull()?.nameAsString
            if (lambda != null && keyParam != null) {
                for (inner in lambda.body.findAll(MethodCallExpr::class.java)) {
                    if (inner.nameAsString == "value" && inner.arguments.isEmpty() &&
                        (inner.scope.orElse(null) as? NameExpr)?.nameAsString == keyParam &&
                        expectsArmorMaterial(inner)) {
                        replaced += inner
                        lambdaKeyUnwraps += inner
                    }
                }
            }
        }
        add(unit) {
            for (unwrap in lambdaKeyUnwraps) {
                unwrap.replace(unwrap.scope.orElseThrow())
            }
            call.replace(MethodCallExpr(
                StaticJavaParser.parseExpression("$helperPackage.LegacyArmorMaterials"),
                "overrideArmorMaterials",
                com.github.javaparser.ast.NodeList(scope)
            ))
        }
        notes += ReportNote("Armour platform changes", "${where(call)}: 1.21.1 TrimMaterial#overrideArmorMaterials() -> LegacyArmorMaterials.overrideArmorMaterials(trim)")
    }

    /**
     * 1.21.1 `ArmorTrim#outerTexture/innerTexture(Holder<ArmorMaterial>)` -> 26.1.2 `layerAssetId(HUMANOID[_LEGGINGS] prefix,
     * material asset)`: 1.21.1 chose the palette override by material, 26.1.2 by the material's equipment asset.
     */
    private fun trimTexture(unit: CompilationUnit, call: MethodCallExpr) {
        val arg0 = call.getArgument(0)
        val layer = if (call.nameAsString == "innerTexture") "HUMANOID_LEGGINGS" else "HUMANOID"
        val lookupCall = arg0 as? MethodCallExpr
        if (lookupCall != null && lookupCall.arguments.size == 2 &&
            runCatching {
                val f = (lookupCall.getArgument(0) as? FieldAccessExpr)?.resolve() ?: (lookupCall.getArgument(0) as? NameExpr)?.resolve()
                f != null && f.isField && "${f.asField().declaringType().qualifiedName}.${f.name}" == "net.minecraft.core.registries.Registries.ARMOR_MATERIAL"
            }.getOrDefault(false) &&
            runCatching { lookupCall.getArgument(1).calculateResolvedType().describe() }.getOrNull() == ARMOR_MATERIAL) {
            bridgeUsed = true
            replaced += lookupCall.getArgument(0)
            val bareMaterial = lookupCall.getArgument(1)
            add(unit) {
                call.setName("layerAssetId")
                val nonNull = MethodCallExpr(
                    StaticJavaParser.parseExpression("java.util.Objects"),
                    "requireNonNull",
                    com.github.javaparser.ast.NodeList(bareMaterial)
                )
                call.setArguments(com.github.javaparser.ast.NodeList(
                    StaticJavaParser.parseExpression("net.minecraft.client.resources.model.EquipmentClientInfo.LayerType.$layer.trimAssetPrefix()"),
                    MethodCallExpr(MethodCallExpr(nonNull, "value"), "assetId")))
            }
            notes += ReportNote("Armour platform changes", "${where(call)}: 1.21.1 ArmorTrim#${call.nameAsString}(lookup(Registries.ARMOR_MATERIAL, material)) -> " +
                "layerAssetId(${layer.lowercase()} trim prefix, Objects.requireNonNull(material).value().assetId())")
            return
        }
        val argument = runCatching { arg0.calculateResolvedType() }.getOrNull()
        require(argument != null && argument.isReferenceType && argument.asReferenceType().qualifiedName in HOLDERS &&
            argument.asReferenceType().typeParametersValues().firstOrNull()?.describe() == ARMOR_MATERIAL) {
            "1.21.1 ArmorTrim#${call.nameAsString} (${where(call)}: $call) takes no armour material holder"
        }
        add(unit) {
            val material = call.getArgument(0)
            call.setName("layerAssetId")
            call.setArguments(com.github.javaparser.ast.NodeList(
                StaticJavaParser.parseExpression("net.minecraft.client.resources.model.EquipmentClientInfo.LayerType.$layer.trimAssetPrefix()"),
                MethodCallExpr(MethodCallExpr(material, "value"), "assetId")))
        }
        notes += ReportNote("Armour platform changes", "${where(call)}: 1.21.1 ArmorTrim#${call.nameAsString}(material) -> layerAssetId(${layer.lowercase()} " +
            "trim prefix, the material's equipment asset): vanilla 26.1.2 moved trim sprites from trims/models/armor to trims/entity/humanoid[_leggings] " +
            "and keys palette overrides by equipment asset")
    }

    /**
     * A mixin whose only members are 1.21.1 `@Inject(method = "renderArmorPiece", at = @At("HEAD"), cancellable = true)` handlers
     * `(PoseStack, MultiBufferSource, LivingEntity, EquipmentSlot, int, HumanoidModel, CallbackInfo)` that read neither the
     * buffer source nor the armour model skips drawing one armour piece. 26.1.2 HumanoidArmorLayer#renderArmorPiece(PoseStack,
     * SubmitNodeCollector, ItemStack, EquipmentSlot, int, S) is the same step (called per slot CHEST, LEGS, FEET, HEAD from the
     * layer, HEAD before any drawing of the piece); the wearer it no longer passes is the entity family's
     * LegacyArmorWearer.current(), the entity whose layers are being submitted (1.21.1 drew within its render). Returns null
     * when that transport is planned, otherwise why not.
     */
    private fun armourPieceSkip(unit: CompilationUnit, type: TypeDeclaration<*>): String? {
        val expected = listOf("com.mojang.blaze3d.vertex.PoseStack", "net.minecraft.client.renderer.MultiBufferSource", "net.minecraft.world.entity.LivingEntity",
            SLOT, "int", "net.minecraft.client.model.HumanoidModel", "org.spongepowered.asm.mixin.injection.callback.CallbackInfo")
        val handlers = mutableListOf<MethodDeclaration>()
        for (member in type.members) {
            val method = member as? MethodDeclaration ?: return "member ${member.javaClass.simpleName}"
            val inject = method.getAnnotationByName("Inject").orElse(null) as? NormalAnnotationExpr ?: return "method ${method.nameAsString} is no @Inject handler"
            val pairs = inject.pairs.associate { it.nameAsString to it.value }
            val at = (pairs["at"] as? SingleMemberAnnotationExpr)?.memberValue as? StringLiteralExpr
            if ((pairs["method"] as? StringLiteralExpr)?.asString() !in setOf("renderArmorPiece", RENDER_ARMOR_PIECE_6ARG_1211) || at?.asString() != "HEAD" ||
                !(pairs.keys - setOf("method", "at", "cancellable")).isEmpty() || method.annotations.size != 1) {
                return "${method.nameAsString} is not @Inject(method = \"renderArmorPiece\", at = @At(\"HEAD\"))"
            }
            val types = method.parameters.map { parameter -> if (parameter.type.isPrimitiveType) parameter.type.asString() else qualifiedOf(parameter.type) }
            if (types != expected || method.isStatic) return "${method.nameAsString} does not take the 1.21.1 renderArmorPiece arguments and CallbackInfo"
            val body = method.body.orElse(null) ?: return "${method.nameAsString} has no body"
            val names = method.parameters.map { it.nameAsString }
            val read = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
            if (names[1] in read || names[5] in read) return "${method.nameAsString} reads the 1.21.1 buffer source or armour model"
            if (body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString in names }) return "${method.nameAsString} reassigns a parameter"
            if (body.findAll(LambdaExpr::class.java).any { lambda -> lambda.parameters.any { it.nameAsString in names } }) return "${method.nameAsString} shadows a parameter"
            handlers += method
        }
        if (handlers.isEmpty()) return "no handler"
        val wearer = "com.modporter.generated.$modId.v2612.client.entity.LegacyArmorWearer"
        wearerUsed = true
        add(unit) {
            for (method in handlers) {
                val inject = method.getAnnotationByName("Inject").orElse(null) as? NormalAnnotationExpr
                inject?.pairs?.firstOrNull { it.nameAsString == "method" }?.setValue(StringLiteralExpr("renderArmorPiece"))
                val parameters = method.parameters
                val entity = parameters[2].nameAsString
                parameters[1].setType(StaticJavaParser.parseType("net.minecraft.client.renderer.SubmitNodeCollector"))
                parameters[2].setType(StaticJavaParser.parseType("net.minecraft.world.item.ItemStack"))
                parameters[2].setName("modporterItemStack")
                parameters[5].setType(StaticJavaParser.parseType("net.minecraft.client.renderer.entity.state.HumanoidRenderState"))
                val body = method.body.get()
                body.addStatement(0, StaticJavaParser.parseStatement("if ($entity == null) throw new IllegalStateException(" +
                    "\"1.21.1 HumanoidArmorLayer#renderArmorPiece drew only within a living entity's render\");"))
                body.addStatement(0, StaticJavaParser.parseStatement("net.minecraft.world.entity.LivingEntity $entity = $wearer.current();"))
            }
        }
        notes += ReportNote("Armour client hooks", "${type.fullyQualifiedName.orElse(type.nameAsString)}: 1.21.1 HumanoidArmorLayer#renderArmorPiece HEAD " +
            "handlers -> 26.1.2 HumanoidArmorLayer#renderArmorPiece(PoseStack, SubmitNodeCollector, ItemStack, EquipmentSlot, int, HumanoidRenderState) HEAD " +
            "handlers (same per-piece step, before any drawing of the piece); the wearer is LegacyArmorWearer.current(), the living entity whose layers " +
            "are submitted (an IllegalStateException outside that, where 1.21.1 never drew); the buffer source and armour model were unread")
        return null
    }

    /**
     * Retargets a `HumanoidArmorLayer` mixin whose only members are:
     *  - `@Inject(method = "getArmorModelHook", at = @At("HEAD"), ...)` reading only its `ItemStack` parameter (no wearer/slot/model/cir), and/or
     *  - `@ModifyExpressionValue(method = "renderGlint...", at = @At(value = "INVOKE", target = "...RenderType;armorEntityGlint()..."))`
     *    (deduplicating identical `@Group` overloads),
     * onto 26.1.2 `EquipmentLayerRenderer#renderLayers(...)` where `ItemStack` is passed at HEAD and `RenderTypes.armorEntityGlint()` is invoked.
     */
    private fun armourEquipmentLayerMixin(unit: CompilationUnit, type: TypeDeclaration<*>): String? {
        if (type !is ClassOrInterfaceDeclaration || type.isInterface) return "not a class mixin"
        val stackHooks = mutableListOf<Pair<MethodDeclaration, String>>()
        val glintHooks = mutableListOf<Pair<MethodDeclaration, String?>>() // method -> optional @Group name
        for (member in type.members) {
            val method = member as? MethodDeclaration ?: return "member ${member.javaClass.simpleName}"
            val inject = method.getAnnotationByName("Inject").orElse(null) as? NormalAnnotationExpr
            val modify = method.getAnnotationByName("ModifyExpressionValue").orElse(null) as? NormalAnnotationExpr
            when {
                inject != null && modify == null -> {
                    val pairs = inject.pairs.associate { it.nameAsString to it.value }
                    val targetMethod = (pairs["method"] as? StringLiteralExpr)?.asString()?.substringBefore('(')
                    val at = (pairs["at"] as? SingleMemberAnnotationExpr)?.memberValue as? StringLiteralExpr
                    if (targetMethod != "getArmorModelHook" || at?.asString() != "HEAD" ||
                        !(pairs.keys - setOf("method", "at", "remap")).isEmpty() || method.annotations.size != 1 ||
                        method.isStatic || method.parameters.size != 5) {
                        return "${method.nameAsString} is not @Inject(method = \"getArmorModelHook\", at = @At(\"HEAD\"))"
                    }
                    if (qualifiedOf(method.parameters[1].type) != "net.minecraft.world.item.ItemStack" ||
                        qualifiedOf(method.parameters[2].type) != SLOT ||
                        qualifiedOf(method.parameters[4].type) != "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable") {
                        return "${method.nameAsString} does not take (entity, ItemStack, EquipmentSlot, model, CallbackInfoReturnable)"
                    }
                    val body = method.body.orElse(null) ?: return "${method.nameAsString} has no body"
                    val names = method.parameters.map { it.nameAsString }
                    val read = body.findAll(NameExpr::class.java).map { it.nameAsString }.toSet()
                    if (names[0] in read || names[2] in read || names[3] in read || names[4] in read) {
                        return "${method.nameAsString} reads entity, slot, model, or CallbackInfoReturnable"
                    }
                    if (body.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString in names }) {
                        return "${method.nameAsString} reassigns a parameter"
                    }
                    stackHooks += method to names[1]
                }
                modify != null && inject == null -> {
                    val allowedAnns = method.annotations.all { it.nameAsString in setOf("ModifyExpressionValue", "Group") }
                    if (!allowedAnns || method.isStatic || method.parameters.size != 1) {
                        return "${method.nameAsString} is not a 1-arg @ModifyExpressionValue"
                    }
                    val pairs = modify.pairs.associate { it.nameAsString to it.value }
                    val targetMethod = (pairs["method"] as? StringLiteralExpr)?.asString()?.substringBefore('(')
                    val at = pairs["at"] as? NormalAnnotationExpr
                    val atPairs = at?.pairs?.associate { it.nameAsString to (it.value as? StringLiteralExpr)?.asString() }
                    if (targetMethod != "renderGlint" || atPairs != mapOf("value" to "INVOKE", "target" to ARMOR_GLINT_1211) ||
                        !(pairs.keys - setOf("method", "at", "remap")).isEmpty()) {
                        return "${method.nameAsString} is not @ModifyExpressionValue(method = \"renderGlint\", at = @At(INVOKE armorEntityGlint))"
                    }
                    if (qualifiedOf(method.type) != "net.minecraft.client.renderer.RenderType" ||
                        qualifiedOf(method.parameters[0].type) != "net.minecraft.client.renderer.RenderType") {
                        return "${method.nameAsString} does not map RenderType -> RenderType"
                    }
                    val groupAnn = method.getAnnotationByName("Group").orElse(null) as? NormalAnnotationExpr
                    val groupName = groupAnn?.pairs?.firstOrNull { it.nameAsString == "name" }?.value?.let { (it as? StringLiteralExpr)?.asString() }
                    glintHooks += method to groupName
                }
                else -> return "member ${method.nameAsString} is neither getArmorModelHook @Inject nor renderGlint @ModifyExpressionValue"
            }
        }
        if (stackHooks.isEmpty() && glintHooks.isEmpty()) return "no supported handler"
        // Deduplicate @Group variants with identical bodies.
        val keptGlint = mutableListOf<MethodDeclaration>()
        val removedGlint = mutableListOf<MethodDeclaration>()
        val byGroup = linkedMapOf<String, MutableList<MethodDeclaration>>()
        for ((m, group) in glintHooks) {
            if (group == null) keptGlint += m else byGroup.getOrPut(group) { mutableListOf() } += m
        }
        for ((group, list) in byGroup) {
            val bodies = list.map { m ->
                val body = m.body.orElseThrow().toString()
                body.replace(Regex("\\b${Regex.escape(m.parameters[0].nameAsString)}\\b"), "P0").replace(Regex("\\s+"), "")
            }.distinct()
            if (bodies.size != 1) return "@Group($group) renderGlint variants have distinct bodies"
            keptGlint += list.first()
            removedGlint += list.drop(1)
        }
        // Claim the type parameters and HumanoidArmorLayer/HumanoidModel nodes so Neo2612EntityRendering does not alter them.
        layeredClaims += type
        val mixinAnn = type.getAnnotationByName("Mixin").orElseThrow()
        add(unit) {
            for (ce in mixinAnn.findAll(ClassExpr::class.java)) {
                ce.setType(StaticJavaParser.parseClassOrInterfaceType("net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer"))
            }
            type.typeParameters.clear()
            for ((method, stackName) in stackHooks) {
                val inject = method.getAnnotationByName("Inject").orElseThrow()
                inject.replace(StaticJavaParser.parseAnnotation("@org.spongepowered.asm.mixin.injection.Inject(method = \"$RENDER_LAYERS_2612\", at = @org.spongepowered.asm.mixin.injection.At(\"HEAD\"))"))
                method.parameters.clear()
                method.addParameter(StaticJavaParser.parseType("net.minecraft.client.resources.model.EquipmentClientInfo.LayerType"), "modporterLayerType")
                method.addParameter(StaticJavaParser.parseType("net.minecraft.resources.ResourceKey<net.minecraft.world.item.equipment.EquipmentAsset>"), "modporterAsset")
                method.addParameter(StaticJavaParser.parseType("net.minecraft.client.model.Model<?>"), "modporterModel")
                method.addParameter(StaticJavaParser.parseType("Object"), "modporterState")
                method.addParameter(StaticJavaParser.parseType("net.minecraft.world.item.ItemStack"), stackName)
                method.addParameter(StaticJavaParser.parseType("com.mojang.blaze3d.vertex.PoseStack"), "modporterPoseStack")
                method.addParameter(StaticJavaParser.parseType("net.minecraft.client.renderer.SubmitNodeCollector"), "modporterCollector")
                method.addParameter(StaticJavaParser.parseType("int"), "modporterPackedLight")
                method.addParameter(StaticJavaParser.parseType("net.minecraft.resources.Identifier"), "modporterPlayerTexture")
                method.addParameter(StaticJavaParser.parseType("int"), "modporterOutlineColor")
                method.addParameter(StaticJavaParser.parseType("int"), "modporterOrder")
                method.addParameter(StaticJavaParser.parseType("org.spongepowered.asm.mixin.injection.callback.CallbackInfo"), "modporterCi")
            }
            for (dup in removedGlint) dup.remove()
            for (method in keptGlint) {
                method.getAnnotationByName("Group").ifPresent { it.remove() }
                val mod = method.getAnnotationByName("ModifyExpressionValue").orElseThrow()
                mod.replace(StaticJavaParser.parseAnnotation(
                    "@com.llamalad7.mixinextras.injector.ModifyExpressionValue(method = \"$RENDER_LAYERS_2612\", at = @org.spongepowered.asm.mixin.injection.At(value = \"INVOKE\", target = \"$ARMOR_GLINT_2612\"))"))
                method.setType(StaticJavaParser.parseType("net.minecraft.client.renderer.rendertype.RenderType"))
                method.getParameter(0).setType(StaticJavaParser.parseType("net.minecraft.client.renderer.rendertype.RenderType"))
            }
            val dropImports = setOf(
                HUMANOID_ARMOR_LAYER, "net.minecraft.client.model.HumanoidModel", "net.minecraft.world.entity.LivingEntity",
                SLOT, "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable",
                "org.spongepowered.asm.mixin.injection.Group", "net.minecraft.client.renderer.RenderType"
            )
            unit.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString in dropImports }.forEach { it.remove() }
        }
        notes += ReportNote("Armour client hooks", "${type.fullyQualifiedName.orElse(type.nameAsString)}: retargeted 1.21.1 HumanoidArmorLayer " +
            "getArmorModelHook/renderGlint mixin to 26.1.2 EquipmentLayerRenderer#renderLayers (HEAD ItemStack capture + RenderTypes.armorEntityGlint() modifier)")
        return null
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Project mixins into the 1.21.1 ArmorTrim texture lookups.

    /**
     * 1.21.1 HumanoidArmorLayer#renderTrim drew a trim's sprite `trim.innerTexture(material)` (LEGS) or `outerTexture(material)`
     * from the armour trims atlas, with the worn item's armour material holder. 26.1.2 EquipmentLayerRenderer draws the sprite
     * `trim.layerAssetId(layerType.trimAssetPrefix(), asset)` with the worn item's equipment asset, for the HUMANOID
     * ("trims/entity/humanoid") and HUMANOID_LEGGINGS ("trims/entity/humanoid_leggings", LEGS) layer types of a humanoid. A
     * project mixin that answers innerTexture/outerTexture at HEAD for its own materials becomes the same handler on
     * layerAssetId for those layer types, matching the material's equipment asset (each project material draws exactly its
     * own asset, `<material id>`); its palette lookup `getColorPaletteSuffix(trimMaterial, material)` becomes the 26.1.2
     * `trimMaterial.value().assets().assetId(asset).suffix()` (overrides keyed by the asset named like the material).
     */
    private var trimTextureMixinsRewritten = false

    private fun trimMixins(analyse: Boolean) {
        for (unit in units) {
            if (!Neo2612EntityRendering.isMixinUnit(unit)) continue
            for (type in unit.types.filterIsInstance<ClassOrInterfaceDeclaration>()) {
                val mixin = type.getAnnotationByName("Mixin").orElse(null) ?: continue
                val targets = mixin.findAll(ClassExpr::class.java).map { qualifiedOf(it.type) }
                if (TRIM !in targets) continue
                trimMixinUnits += unit
                if (analyse) attempt {
                    require(targets.size == 1 && unit.types.size == 1) { "ArmorTrim mixin ${type.nameAsString} also targets $targets" }
                    trimMixin(unit, type)
                }
            }
        }
        if (analyse && trimTextureMixinsRewritten) attempt { trimAtlases() }
    }

    private fun accessorFieldTarget(method: MethodDeclaration): String {
        val ann = method.getAnnotationByName("Accessor").orElseThrow()
        val explicit = when (ann) {
            is SingleMemberAnnotationExpr -> (ann.memberValue as? StringLiteralExpr)?.asString()
            is NormalAnnotationExpr -> ann.pairs.firstOrNull { it.nameAsString == "value" }?.value?.let { (it as? StringLiteralExpr)?.asString() }
            else -> null
        }
        if (!explicit.isNullOrEmpty()) return explicit
        val name = method.nameAsString
        val stripped = when {
            name.startsWith("get") && name.length > 3 -> name.removePrefix("get")
            name.startsWith("is") && name.length > 2 -> name.removePrefix("is")
            name.startsWith("set") && name.length > 3 -> name.removePrefix("set")
            else -> name
        }
        return if (stripped.all { it.isUpperCase() || it == '_' || it.isDigit() }) stripped
        else stripped.replaceFirstChar { it.lowercaseChar() }
    }

    /**
     * Transports an `@Mixin(ArmorTrim.class)` `@Accessor` interface:
     *  - Keeps accessors to fields that still exist on 26.1.2 `ArmorTrim` (`UPGRADE_TITLE`, `material`, `pattern`, `CODEC`, `STREAM_CODEC`).
     *  - Drops `@Accessor("showInTooltip")` (removed from `ArmorTrim` in 26.1.2) and rewrites its call sites to
     *    `stack.getOrDefault(DataComponents.TOOLTIP_DISPLAY, TooltipDisplay.DEFAULT).shows(DataComponents.TRIM)` when the
     *    receiver comes from an effectively-final local initialized by `stack.get(DataComponents.TRIM)` (or `true` otherwise).
     */
    private fun trimAccessorMixin(unit: CompilationUnit, type: ClassOrInterfaceDeclaration) {
        val fqn = type.fullyQualifiedName.orElseThrow()
        val kept = mutableListOf<MethodDeclaration>()
        val removedShowInTooltip = mutableListOf<MethodDeclaration>()
        for (member in type.members) {
            val method = member as MethodDeclaration
            val target = accessorFieldTarget(method)
            when {
                target in KEPT_TRIM_ACCESSOR_FIELDS -> kept += method
                target == "showInTooltip" && !method.isStatic && method.parameters.isEmpty() && method.type.asString() == "boolean" ->
                    removedShowInTooltip += method
                else -> throw IllegalArgumentException("ArmorTrim accessor ${type.nameAsString}#${method.nameAsString} targets field `$target`, which has no 26.1.2 ArmorTrim counterpart")
            }
        }
        require(kept.isNotEmpty()) { "ArmorTrim accessor ${type.nameAsString} has no 26.1.2 ArmorTrim fields left to access" }
        val trimImport = unit.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString == TRIM }
        add(unit) {
            removedShowInTooltip.forEach { it.remove() }
            trimImport.forEach { it.setName(TARGET_TRIM) }
        }
        if (removedShowInTooltip.isNotEmpty()) {
            val removedNames = removedShowInTooltip.map { it.nameAsString }.toSet()
            for (other in units) {
                if (other === unit) continue
                for (call in other.findAll(MethodCallExpr::class.java)) {
                    if (call.nameAsString !in removedNames || call.arguments.isNotEmpty()) continue
                    val resolvedOwner = runCatching { call.resolve().declaringType().qualifiedName }.getOrNull()
                    if (resolvedOwner != fqn) continue
                    val scope = call.scope.orElse(null)?.let(::unwrap)
                    val inner = (scope as? CastExpr)?.expression?.let(::unwrap) ?: scope
                    val stackExpr = findTrimStackFromLocal(inner)
                    val replacement = if (stackExpr != null) {
                        "($stackExpr.getOrDefault(net.minecraft.core.component.DataComponents.TOOLTIP_DISPLAY, net.minecraft.world.item.component.TooltipDisplay.DEFAULT).shows(net.minecraft.core.component.DataComponents.TRIM))"
                    } else "true"
                    add(other) { call.replace(StaticJavaParser.parseExpression(replacement)) }
                    notes += ReportNote("Armour trims", "${where(call)}: 1.21.1 ArmorTrim showInTooltip accessor -> ${if (stackExpr != null) "TooltipDisplay#shows(DataComponents.TRIM) on $stackExpr" else "true (no ItemStack in scope)"}")
                }
            }
        }
        notes += ReportNote("Armour trims", "$fqn: 1.21.1 @Mixin(ArmorTrim.class) accessor interface kept ${kept.map { it.nameAsString }} on 26.1.2 ArmorTrim")
    }

    /** If [expr] is an effectively-final local initialized from `<stack>.get(DataComponents.TRIM)`, returns `<stack>`. */
    private fun findTrimStackFromLocal(expr: Expression?): String? {
        val name = expr as? NameExpr ?: return null
        val enclosing = name.findAncestor(MethodDeclaration::class.java).orElse(null) ?: return null
        if (enclosing.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == name.nameAsString }) return null
        val decl = enclosing.findAll(VariableDeclarator::class.java).singleOrNull { it.nameAsString == name.nameAsString } ?: return null
        val init = decl.initializer.orElse(null)?.let(::unwrap) as? MethodCallExpr ?: return null
        if (init.nameAsString != "get" || init.arguments.size != 1) return null
        val arg = init.getArgument(0) as? FieldAccessExpr ?: return null
        if (arg.nameAsString != "TRIM") return null
        val argField = runCatching { arg.resolve() }.getOrNull()?.takeIf { it.isField }?.asField() ?: return null
        if (argField.declaringType().qualifiedName != "net.minecraft.core.component.DataComponents") return null
        val stackScope = init.scope.orElse(null) ?: return null
        val stackType = runCatching { stackScope.calculateResolvedType().describe() }.getOrNull() ?: return null
        if (stackType != "net.minecraft.world.item.ItemStack") return null
        val stackName = (stackScope as? NameExpr)?.nameAsString
        if (stackName != null && enclosing.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == stackName }) return null
        return stackScope.toString()
    }

    private fun trimMixin(unit: CompilationUnit, type: ClassOrInterfaceDeclaration) {
        if (type.isInterface && type.members.isNotEmpty() && type.members.all { it is MethodDeclaration && it.isAnnotationPresent("Accessor") }) {
            trimAccessorMixin(unit, type)
            return
        }
        trimTextureMixinsRewritten = true
        val name = "ArmorTrim mixin ${type.nameAsString}"
        fun fail(why: String): Nothing = throw IllegalArgumentException("$name has no exact 26.1.2 transport (1.21.1 ArmorTrim#innerTexture/outerTexture" +
            "(Holder<ArmorMaterial>) are gone; 26.1.2 draws ArmorTrim#layerAssetId(String, ResourceKey<EquipmentAsset>)): $why")
        val holderType = { node: Type -> node is ClassOrInterfaceType && qualified(node) in HOLDERS &&
            node.typeArguments.map { it.size == 1 && qualifiedOf(it[0]) == ARMOR_MATERIAL }.orElse(false) }
        val trimTypes = mapOf(TRIM to TARGET_TRIM, "net.minecraft.world.item.armortrim.TrimMaterial" to "net.minecraft.world.item.equipment.trim.TrimMaterial",
            "net.minecraft.world.item.armortrim.TrimPattern" to "net.minecraft.world.item.equipment.trim.TrimPattern")
        val handlers = mutableListOf<Pair<MethodDeclaration, Boolean>>()
        var palette: MethodDeclaration? = null
        // Functional @Unique fields typed with Holder<ArmorMaterial>: field name -> argument positions of that type.
        val functions = linkedMapOf<String, Set<Int>>()
        val materialNames = mutableListOf<Pair<Node, String>>()
        for (member in type.members) when {
            member is FieldDeclaration && member.isAnnotationPresent("Shadow") -> for (variable in member.variables) {
                val expected = mapOf("material" to "net.minecraft.world.item.armortrim.TrimMaterial", "pattern" to "net.minecraft.world.item.armortrim.TrimPattern")[variable.nameAsString]
                val variableType = variable.type as? ClassOrInterfaceType
                if (expected == null || variableType == null || qualified(variableType) != "net.minecraft.core.Holder" ||
                    variableType.typeArguments.map { it.size == 1 && qualifiedOf(it[0]) == expected }.orElse(false) != true) {
                    fail("@Shadow field ${variable.nameAsString} is not the 1.21.1 ArmorTrim field material/pattern that the 26.1.2 record keeps")
                }
            }
            member is FieldDeclaration && member.isAnnotationPresent("Unique") -> for (variable in member.variables) {
                val variableType = variable.type as? ClassOrInterfaceType
                val arguments = variableType?.typeArguments?.orElse(null).orEmpty()
                val positions = arguments.indices.filter { holderType(arguments[it]) }.toSet()
                if (variable.type.findAll(ClassOrInterfaceType::class.java).count(holderType) != positions.size) fail("@Unique field ${variable.nameAsString} nests the armour material type")
                if (positions.isEmpty()) continue
                if (qualified(variableType!!) !in setOf("java.util.function.Function", "java.util.function.BiFunction")) fail("@Unique field ${variable.nameAsString} is no Function/BiFunction")
                val declared = variable.initializer.orElse(null)
                // Util.memoize(BiFunction) keys its cache by the arguments: the same values give the same results either way.
                // (A lambda argument often defeats overload resolution, so the imported or qualified owner also decides.)
                val memoized = (declared as? MethodCallExpr)?.takeIf { call -> call.nameAsString == "memoize" && call.arguments.size == 1 &&
                    (runCatching { call.resolve().declaringType().qualifiedName }.getOrNull() == "net.minecraft.Util" ||
                        call.scope.orElse(null)?.toString() == "net.minecraft.Util" ||
                        call.scope.orElse(null)?.toString() == "Util" && unit.imports.any { !it.isStatic && !it.isAsterisk && it.nameAsString == "net.minecraft.Util" }) }
                val lambda = (memoized?.getArgument(0) ?: declared) as? LambdaExpr ?: fail("@Unique field ${variable.nameAsString} is not initialized with a lambda (or Util.memoize of one)")
                if (lambda.parameters.size != arguments.size - 1) fail("lambda of ${variable.nameAsString} does not take every function argument")
                positions.forEach { materialNames += lambda to lambda.parameters[it].nameAsString }
                functions[variable.nameAsString] = positions
            }
            member is MethodDeclaration && member.isAnnotationPresent("Shadow") -> {
                if (member.nameAsString != "getColorPaletteSuffix" || !member.isStatic || member.parameters.size != 2 || !holderType(member.parameters[1].type)) {
                    fail("@Shadow method ${member.nameAsString} has no 26.1.2 ArmorTrim counterpart")
                }
                palette = member
            }
            member is MethodDeclaration && member.isAnnotationPresent("Inject") -> {
                val inject = member.getAnnotationByName("Inject").get() as? NormalAnnotationExpr ?: fail("handler ${member.nameAsString} annotation shape")
                val pairs = inject.pairs.associate { it.nameAsString to it.value }
                val method = (pairs["method"] as? StringLiteralExpr)?.asString()
                val at = pairs["at"] as? SingleMemberAnnotationExpr
                if (method !in setOf("innerTexture", "outerTexture") || pairs.keys != setOf("method", "at", "cancellable") ||
                    (pairs["cancellable"] as? BooleanLiteralExpr)?.value != true || (at?.memberValue as? StringLiteralExpr)?.asString() != "HEAD") {
                    fail("handler ${member.nameAsString} is not @Inject(method = \"innerTexture\"|\"outerTexture\", at = @At(\"HEAD\"), cancellable = true)")
                }
                val parameterTypes = member.parameters.map { it.type }
                if (parameterTypes.size != 2 || !holderType(parameterTypes[0]) || qualifiedOf(parameterTypes[1]) !=
                    "org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable" || member.isStatic) {
                    fail("handler ${member.nameAsString} does not take (Holder<ArmorMaterial>, CallbackInfoReturnable<ResourceLocation>)")
                }
                handlers += member to (method == "innerTexture")
                materialNames += member to member.parameters[0].nameAsString
            }
            else -> fail("member ${(member as? MethodDeclaration)?.nameAsString ?: (member as? FieldDeclaration)?.variables?.joinToString { it.nameAsString }
                ?: member.javaClass.simpleName} has no 26.1.2 ArmorTrim contract")
        }
        if (handlers.isEmpty()) fail("no innerTexture/outerTexture handler")
        // Every armour material type in the unit is one of the handled positions.
        val handledTypes = handlers.map { it.first.parameters[0].type } + listOfNotNull(palette?.parameters?.get(1)?.type)
        for (node in unit.findAll(ClassOrInterfaceType::class.java).filter(holderType)) {
            val field = node.findAncestor(FieldDeclaration::class.java).orElse(null)
            if (handledTypes.none { it === node } && (field == null || !field.isAnnotationPresent("Unique"))) fail("armour material type at ${where(node)}")
        }
        // Every value of an armour material is compared with a project material, handed to the palette lookup, or applied.
        val comparisons = mutableListOf<Pair<MethodCallExpr, Material>>()
        val paletteCalls = mutableListOf<MethodCallExpr>()
        for ((scope, materialName) in materialNames) {
            for (use in scope.findAll(NameExpr::class.java).filter { it.nameAsString == materialName }) {
                val call = use.parentNode.orElse(null) as? MethodCallExpr ?: fail("material $materialName is used as `${use.parentNode.orElse(use)}`")
                when {
                    call.scope.orElse(null) === use && call.nameAsString == "is" && call.arguments.size == 1 -> {
                        var argument = call.getArgument(0)
                        if (argument is MethodCallExpr && argument.nameAsString == "getKey" && argument.arguments.isEmpty()) argument = argument.scope.orElse(null) ?: fail("$call")
                        val field = runCatching { (argument as? NameExpr)?.resolve() ?: (argument as FieldAccessExpr).resolve() }.getOrNull()?.takeIf { it.isField }?.asField()
                        val material = field?.let { materials["${it.declaringType().qualifiedName}.${it.name}"] }
                            ?: fail("`$call` compares with no armour material of this mod (only those have an equipment asset of their own)")
                        comparisons += call to material
                    }
                    call.scope.isEmpty && call.nameAsString == "getColorPaletteSuffix" && palette != null && call.arguments.size == 2 && call.getArgument(1) === use -> paletteCalls += call
                    call.nameAsString == "apply" && (call.scope.orElse(null) as? NameExpr ?: (call.scope.orElse(null) as? FieldAccessExpr)?.takeIf { it.scope is ThisExpr })
                        ?.let { functions[(it as com.github.javaparser.ast.nodeTypes.NodeWithSimpleName<*>).nameAsString]?.contains(call.arguments.indexOfFirst { argument -> argument === use }) } == true -> Unit
                    else -> fail("material $materialName is used as `$call`")
                }
            }
        }
        if (palette != null && unit.findAll(MethodCallExpr::class.java).count { it.nameAsString == "getColorPaletteSuffix" } != paletteCalls.size) {
            fail("getColorPaletteSuffix is called with a value that is not a handled armour material")
        }
        for (node in unit.findAll(ClassOrInterfaceType::class.java)) {
            val trim = qualified(node)?.takeIf { it in trimTypes } ?: continue
            if (node.scope.isPresent || unit.imports.none { !it.isStatic && !it.isAsterisk && it.nameAsString == trim }) {
                fail("$trim is not named through its single-type import at ${where(node)}")
            }
        }
        val holderTexts = unit.findAll(ClassOrInterfaceType::class.java).filter(holderType).map { it.toString() }.toSet()
        val functionFields = type.fields.filter { field -> field.isAnnotationPresent("Unique") && field.variables.any { it.nameAsString in functions } }
        val assetType = "net.minecraft.resources.ResourceKey<net.minecraft.world.item.equipment.EquipmentAsset>"
        add(unit) {
            for ((call, material) in comparisons) {
                call.setName("equals")
                call.setArgument(0, StaticJavaParser.parseExpression("${material.qualified}.value().assetId()"))
            }
            for (call in paletteCalls) {
                val trimMaterial = call.getArgument(0)
                val asset = call.getArgument(1)
                call.replace(MethodCallExpr(MethodCallExpr(MethodCallExpr(MethodCallExpr(trimMaterial, "value"), "assets"), "assetId",
                    com.github.javaparser.ast.NodeList(asset)), "suffix"))
            }
            palette?.remove()
            for ((handler, inner) in handlers) {
                val inject = handler.getAnnotationByName("Inject").get() as NormalAnnotationExpr
                inject.pairs.first { it.nameAsString == "method" }.setValue(StringLiteralExpr("layerAssetId"))
                handler.parameters.addFirst(com.github.javaparser.ast.body.Parameter(StaticJavaParser.parseType("String"), "modporterLayerAssetPrefix"))
                // EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS / HUMANOID .trimAssetPrefix(), as literals: the mixin also loads on servers.
                handler.body.get().addStatement(0, StaticJavaParser.parseStatement(
                    "if (!\"trims/entity/${if (inner) "humanoid_leggings" else "humanoid"}\".equals(modporterLayerAssetPrefix)) return;"))
            }
            for ((handler, _) in handlers) handler.parameters[1].setType(StaticJavaParser.parseType(assetType))
            // A field's type is already the API pass's renamed projection (a copy) by now, and its initializer carries the palette
            // rewrite above: the declaration is reparsed whole from its current text, which the lexical printer replaces cleanly.
            for (field in functionFields) {
                val text = holderTexts.fold(field.toString()) { current, holder -> current.replace(holder, assetType) }
                check(field.replace(StaticJavaParser.parseBodyDeclaration(text))) { "$name: @Unique field cannot be replaced" }
            }
            // The trim types keep their simple names: their single-type imports move to the 26.1.2 package.
            unit.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString in trimTypes }.forEach { it.setName(trimTypes.getValue(it.nameAsString)) }
            unit.imports.filter { !it.isAsterisk && !it.isStatic && it.nameAsString == ARMOR_MATERIAL }.forEach { it.remove() }
        }
        notes += ReportNote("Armour trims", "${type.fullyQualifiedName.orElse(type.nameAsString)}: 1.21.1 ArmorTrim#innerTexture/outerTexture HEAD handlers -> 26.1.2 " +
            "ArmorTrim#layerAssetId HEAD handlers for the trims/entity/humanoid_leggings (inner) and trims/entity/humanoid (outer) layer prefixes, which " +
            "EquipmentLayerRenderer passes for humanoid armour (LEGS: leggings); `material.is(M)` -> `asset.equals(M.value().assetId())` for " +
            "${comparisons.map { it.second.id }.distinct()} (every item of M draws exactly that asset); getColorPaletteSuffix -> " +
            "TrimMaterial#assets().assetId(asset).suffix() (26.1.2 keys palette overrides by the asset named like the 1.21.1 material); the returned " +
            "sprite ids are unchanged")
    }

    /**
     * The project's armour trims atlas sources (`assets/<ns>/atlases/armor_trims.json`, merged with vanilla's in both versions)
     * must name the same sprites in 26.1.2: paletted_permutations with the 1.21.1 fields only (26.1.2 adds `separator`,
     * default "_", the 1.21.1 joiner), palettes from the project or the vanilla palettes whose pixels are unchanged.
     */
    private fun trimAtlases() {
        val roots = listOf(project.resolve("src/main/resources"), project.resolve("src/generated/resources"))
        for (root in roots) {
            val assetsRoot = root.resolve("assets")
            if (!assetsRoot.isDirectory()) continue
            for (namespace in assetsRoot.listDirectoryEntries()) {
                val file = namespace.resolve("atlases/armor_trims.json")
                if (!file.isRegularFile()) continue
                val where = project.relativize(file).toString().replace('\\', '/')
                val sources = Json.parseToJsonElement(file.readText()).jsonObject["sources"]?.jsonArray
                    ?: throw IllegalArgumentException("$where has no sources list")
                for (source in sources.map { it.jsonObject }) {
                    val type = source["type"]?.jsonPrimitive?.content
                    require(type in setOf("paletted_permutations", "minecraft:paletted_permutations") && source.keys == setOf("type", "textures", "palette_key", "permutations")) {
                        "$where: sprite source $type with ${source.keys} has no proven equal 26.1.2 reading (only 1.21.1 paletted_permutations sources are proven)"
                    }
                    val palettes = listOf(source.getValue("palette_key").jsonPrimitive.content) + source.getValue("permutations").jsonObject.values.map { it.jsonPrimitive.content }
                    for (palette in palettes) {
                        val id = Id.parse(palette, where)
                        val own = roots.any { it.resolve("assets/${id.namespace}/textures/${id.path}.png").isRegularFile() }
                        require(own || id.namespace == "minecraft" && id.path.removePrefix("trims/color_palettes/") in VERIFIED_TRIM_PALETTES &&
                            id.path.startsWith("trims/color_palettes/")) { "$where: palette $id is neither a project texture nor a vanilla palette proven unchanged" }
                    }
                }
                notes += ReportNote("Armour trims", "$where: ${sources.size} paletted_permutations source(s) name the same sprites in 26.1.2 (PalettedPermutations " +
                    "codec: textures, palette_key, permutations, separator default \"_\"); the vanilla palettes they use have identical pixels in the 1.21.1 and 26.1.2 client jars")
            }
        }
    }

    /** The `x instanceof T [name]` test whose type is [owner]'s (the test itself, or its type pattern). */
    private fun instanceTest(owner: Node): InstanceOfExpr? = when (owner) {
        is InstanceOfExpr -> owner
        is TypePatternExpr -> owner.parentNode.orElse(null) as? InstanceOfExpr
        else -> null
    }

    /**
     * `p.get()` where `p` is a parameter of a private method that is never reassigned or referenced as a method value, and every
     * call passes a static final holder of this project's `register("<literal>", factory)` on a DeferredRegister of items.
     */
    private fun registeredOnly(expression: Expression): Boolean {
        val call = expression as? MethodCallExpr ?: return false
        if (call.nameAsString != "get" || call.arguments.isNotEmpty()) return false
        val name = (call.scope.orElse(null) as? NameExpr) ?: return false
        val parameter = runCatching { name.resolve().toAst().orElse(null) }.getOrNull() as? com.github.javaparser.ast.body.Parameter ?: return false
        val method = parameter.parentNode.orElse(null) as? MethodDeclaration ?: return false
        if (!method.isPrivate || parameter.isVarArgs) return false
        if (method.findAll(AssignExpr::class.java).any { (it.target as? NameExpr)?.nameAsString == parameter.nameAsString }) return false
        val index = method.parameters.indexOf(parameter)
        val unit = method.findCompilationUnit().orElse(null) ?: return false
        if (unit.findAll(MethodReferenceExpr::class.java).any { it.identifier == method.nameAsString }) return false
        val signature = runCatching { method.resolve().qualifiedSignature }.getOrNull() ?: return false
        val sites = unit.findAll(MethodCallExpr::class.java).filter { it.nameAsString == method.nameAsString && it.arguments.size == method.parameters.size }
        return sites.all { site ->
            if (runCatching { site.resolve().qualifiedSignature }.getOrNull() != signature) return@all false
            val argument = site.getArgument(index)
            val field = runCatching { if (argument is FieldAccessExpr) argument.resolve() else (argument as? NameExpr)?.resolve() }.getOrNull()
                ?.takeIf { it.isField }?.asField() ?: return@all false
            val declarator = field.toAst().orElse(null).let { node -> (node as? VariableDeclarator) ?: (node as? FieldDeclaration)?.variables?.singleOrNull { it.nameAsString == field.name } }
                ?: return@all false
            val declaration = declarator.parentNode.orElse(null) as? FieldDeclaration ?: return@all false
            val registration = declarator.initializer.orElse(null) as? MethodCallExpr ?: return@all false
            declaration.isStatic && declaration.isFinal && registration.nameAsString == "register" && registration.arguments.size == 2 &&
                registration.getArgument(0) is StringLiteralExpr && runCatching {
                    val register = registration.scope.orElseThrow().calculateResolvedType().asReferenceType()
                    register.qualifiedName == "net.neoforged.neoforge.registries.DeferredRegister.Items" ||
                        register.qualifiedName == "net.neoforged.neoforge.registries.DeferredRegister" &&
                        register.typeParametersValues().singleOrNull()?.describe() == "net.minecraft.world.item.Item"
                }.getOrDefault(false)
        }
    }

    /** The qualified type a NameExpr/FieldAccessExpr names when it is a type name rather than a value. */
    private fun typeDenoted(expression: Expression): String? {
        val text = expression.toString()
        val first = text.substringBefore('.')
        val context = runCatching { JavaParserFactory.getContext(expression, types) }.getOrNull() ?: return null
        if (runCatching { context.solveSymbol(first).isSolved }.getOrDefault(true)) return null
        val resolved = runCatching { context.solveType(text) }.getOrNull() ?: return null
        if (!resolved.isSolved || !resolved.correspondingDeclaration.isReferenceType) return null
        return resolved.correspondingDeclaration.asReferenceType().qualifiedName
    }

    /** The 26.1.2 text of a source type whose subtree names the armour API. */
    private fun render(type: Type, depth: Int, material: String, item: String, owner: Node): String = when (type) {
        is ClassOrInterfaceType -> {
            val name = qualified(type)
            val arguments = type.typeArguments.orElse(null)
            when {
                name == ARMOR_ITEM -> { bridgeUsed = true; item }
                name == ARMOR_TYPE -> TARGET_TYPE
                // The 1.21.1 record (asset name, suffix, dyeable) with its texture(boolean), kept for getArmorTexture overrides.
                name == LAYER -> "$material.Layer"
                name == ARMOR_MATERIAL && !(owner is ObjectCreationExpr && owner.type === type) -> { bridgeUsed = true; material }
                name == ARMOR_MATERIALS && owner is ClassExpr && insideNonMixinAnnotation(owner) -> {
                    vanillaUsed = true
                    "$helperPackage.LegacyArmorMaterials"
                }
                name in HOLDERS && arguments != null && arguments.isNotEmpty() && arguments.all { qualifiedOf(it) == ARMOR_MATERIAL } -> {
                    require(depth == 0) {
                        "Holder<ArmorMaterial> inside $owner (${where(owner)}) has no exact 26.1.2 transport: 26.1.2 keys trims, equipment and materials " +
                            "by equipment asset or plain record, not by armor_material registry holders"
                    }
                    bridgeUsed = true
                    material
                }
                name in API -> throw IllegalArgumentException("1.21.1 $name in `$owner` (${where(owner)}) has no exact 26.1.2 transport")
                arguments == null || arguments.isEmpty() -> type.toString()
                else -> type.scope.map { "$it." }.orElse("") + type.nameAsString + "<" + arguments.joinToString(", ") { render(it, depth + 1, material, item, owner) } + ">"
            }
        }
        is WildcardType -> "?" + type.extendedType.map { " extends " + render(it, depth + 1, material, item, owner) }.orElse("") +
            type.superType.map { " super " + render(it, depth + 1, material, item, owner) }.orElse("")
        is ArrayType -> render(type.componentType, depth + 1, material, item, owner) + "[]"
        else -> type.toString()
    }
}
