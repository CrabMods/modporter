package com.modporter.rules.neoforge2612to1211

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.Node
import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration
import com.github.javaparser.ast.body.MethodDeclaration
import com.github.javaparser.ast.expr.Expression
import com.github.javaparser.ast.expr.FieldAccessExpr
import com.github.javaparser.ast.expr.LambdaExpr
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.MethodReferenceExpr
import com.github.javaparser.ast.expr.NameExpr
import com.github.javaparser.ast.expr.ObjectCreationExpr
import com.github.javaparser.ast.expr.VariableDeclarationExpr
import com.github.javaparser.ast.stmt.ExpressionStmt
import com.github.javaparser.ast.type.ClassOrInterfaceType
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText

/**
 * Independent-artifact contract restoration for provable, unmodified forward-generated
 * `com.modporter.generated.<mod>.v2612.*` shims.
 *
 * This NEVER depends on mod names and NEVER promotes underlying 26.1.2 native APIs
 * (such as `ResourceHandler`, `ItemAccess`, `Transaction`, `ValueInput`, `ItemTintSource`,
 * `ExtractBlockOutlineRenderStateEvent`, `RenderPipelines`, `EntitySpawnReason`, or
 * `PermissionLevel`) to native 26.1.2 backport support:
 * 1. Only exact SPDX-stamped shim files matching the forward template's class and method
 *    contract markers are certified. Tampered or hand-modified shims are refused untouched.
 * 2. Only closed, lossless 1:1 call sites and proven handler shapes are rewritten back to
 *    1.21.1 APIs.
 * 3. Certified non-mixin shim files are removed (in apply mode only) via fixed-point
 *    analysis ONLY when zero references remain across all remaining `.java`, `.json`,
 *    and `.toml` files in `src/` (excluding restorable forward-generated `items/<name>.json`).
 */
internal object NeoBackportGeneratedShims {
    const val SECTION = "backport-generated-shim-contract"
    const val POLICY = "Restore proven independent-artifact forward-generated shim calls to native 1.21.1 APIs; underlying 26.1.2 APIs remain unsupported for direct native code."

    private const val SPDX = "// SPDX-License-Identifier: Apache-2.0"

    enum class ShimKind(val simpleName: String, val extraJsonMarkers: List<String> = emptyList()) {
        // Original 6 closed contracts
        INVENTORY_LISTS("LegacyInventoryLists"),
        RECIPE_SERIALIZERS("LegacyRecipeSerializers"),
        ITEM_HANDLER("LegacyItemHandler"),
        BLOCK_PROPERTY_COPIES("LegacyBlockPropertyCopies"),
        WATER_QUERIES("LegacyWaterQueries"),
        NBT("LegacyNbt"),
        // Cluster B: Attachments & INBTSerializable
        INBT_SERIALIZABLE("INBTSerializable"),
        ATTACHMENTS("LegacyAttachments"),
        // Cluster C: Item visuals & legacy item-model wrappers
        ITEM_VISUALS("LegacyItemVisuals", listOf("modporter_legacy_property", "modporter_legacy_tint")),
        PREDICATE_ITEM_MODEL("LegacyPredicateItemModel", listOf("modporter_legacy_overrides")),
        REGISTERED_ITEM_MODEL("LegacyRegisteredItemModel", listOf("modporter_legacy_registered_item")),
        // Cluster D: Block outline
        BLOCK_OUTLINE("LegacyBlockOutline"),
        // Cluster E: Proven 1:1 static helpers
        PACKED_RGB("PackedRgb"),
        MODEL_PARTS("LegacyModelParts"),
        RECIPE_SNBT("LegacyRecipeSnbt"),
        PERSISTENCE("LegacyPersistence"),
        NEARBY_ENTITIES("LegacyNearbyEntities"),
        SERVER_APIS("LegacyServerApis"),
        SERVER_COMPAT("LegacyServerCompat"),
        ITEM_DESCRIPTIONS("LegacyItemDescriptions"),
        // Cluster F: Dead-only forward-emitted boilerplate shims (zero external refs)
        WORLD_GEOMETRY("LegacyWorldGeometry"),
        AGEABLE_LIST_MODEL("LegacyAgeableListModel"),
        ARROW_RENDERER("LegacyArrowRenderer"),
        ENTITY_RENDERER("LegacyEntityRenderer"),
        EYES_LAYER("LegacyEyesLayer"),
        LIST_MODEL("LegacyListModel"),
        QUADRUPED_MODEL("LegacyQuadrupedModel"),
        BAKED_MODEL_WRAPPER("LegacyBakedModelWrapper"),
        RECIPE_REGISTRIES("LegacyRecipeRegistries"),
        SNBT_GRAMMAR("LegacySnbtGrammar");

        companion object {
            private val byName = entries.associateBy { it.simpleName }
            fun fromSimpleName(name: String): ShimKind? = byName[name]
        }
    }

    data class CertifiedShim(
        val kind: ShimKind,
        val fqn: String,
        val file: Path,
        val isMixin: Boolean,
        val before: String
    )

    data class Plan(
        val certifiedByFqn: Map<String, CertifiedShim>,
        val rejectedShims: List<String>
    ) {
        val hasAny: Boolean get() = certifiedByFqn.isNotEmpty()
    }

    private val generatedFqnRegex = Regex("""com\.modporter\.generated\.[a-z0-9_]+\.v2612\.(?:[a-z0-9_]+\.)*([A-Z][A-Za-z0-9_]*)""")

    fun isGeneratedShimPath(project: Path, file: Path): Boolean {
        val rel = project.relativize(file).toString().replace('\\', '/')
        return rel.contains("/com/modporter/generated/") && rel.contains("/v2612/")
    }

    fun scan(project: Path, javaFiles: List<Path>): Plan {
        val certified = linkedMapOf<String, CertifiedShim>()
        val rejected = mutableListOf<String>()
        for (file in javaFiles) {
            if (!isGeneratedShimPath(project, file)) continue
            val stem = file.fileName.toString().removeSuffix(".java")
            val kind = ShimKind.fromSimpleName(stem) ?: continue
            val text = runCatching { file.readText() }.getOrNull() ?: continue
            val pkg = Regex("""(?m)^\s*package\s+(com\.modporter\.generated\.[a-z0-9_]+\.v2612(?:\.[a-z0-9_]+)*)\s*;""")
                .find(text)?.groupValues?.get(1) ?: continue
            val fqn = "$pkg.$stem"
            if (verifyContract(kind, text)) {
                certified[fqn] = CertifiedShim(
                    kind = kind,
                    fqn = fqn,
                    file = file,
                    before = text,
                    isMixin = pkg.endsWith(".mixin") || "@Mixin(" in text
                )
            } else {
                rejected += "${project.relativize(file)}: Tampered or unrecognized forward-generated shim '$fqn' refused"
            }
        }
        return Plan(certified, rejected)
    }

    private fun verifyContract(kind: ShimKind, text: String): Boolean {
        if (!text.trimStart().startsWith(SPDX)) return false
        return when (kind) {
            ShimKind.INVENTORY_LISTS ->
                "public final class LegacyInventoryLists" in text &&
                    "public static NonNullList<ItemStack> armor(Inventory inventory)" in text &&
                    "public static NonNullList<ItemStack> offhand(Inventory inventory)" in text &&
                    "view(inventory, Inventory.INVENTORY_SIZE, 4)" in text &&
                    "view(inventory, Inventory.SLOT_OFFHAND, 1)" in text
            ShimKind.RECIPE_SERIALIZERS ->
                "public final class LegacyRecipeSerializers" in text &&
                    "public static <T extends net.minecraft.world.item.crafting.CraftingRecipe> net.minecraft.world.item.crafting.RecipeSerializer<T> simple(" in text &&
                    "CraftingBookCategory.CODEC.fieldOf(\"category\")" in text &&
                    "CraftingBookCategory.STREAM_CODEC" in text
            ShimKind.ITEM_HANDLER ->
                "public interface LegacyItemHandler extends net.neoforged.neoforge.items.IItemHandler, ResourceHandler<ItemResource>" in text &&
                    "static LegacyItemHandler of(ItemStack stack)" in text &&
                    "ItemAccess.forStack(stack).getCapability(Capabilities.Item.ITEM)" in text &&
                    "if (stack.isEmpty()) return null;" in text
            ShimKind.BLOCK_PROPERTY_COPIES ->
                "public final class LegacyBlockPropertyCopies" in text &&
                    "public static BlockBehaviour.Properties ofFullCopy(BlockBehaviour block)" in text &&
                    "public static BlockBehaviour.Properties ofLegacyCopy(BlockBehaviour block)" in text &&
                    "BlockBehaviour.Properties.ofFullCopy(block)" in text &&
                    "BlockBehaviour.Properties.ofLegacyCopy(block)" in text
            ShimKind.WATER_QUERIES ->
                "public final class LegacyWaterQueries" in text &&
                    "public static boolean isInWaterOrBubble(Entity entity)" in text &&
                    "public static boolean isInWaterRainOrBubble(Entity entity)" in text &&
                    "entity.isInWater() || entity.getInBlockState().is(Blocks.BUBBLE_COLUMN)" in text
            ShimKind.NBT ->
                "public final class LegacyNbt" in text &&
                    "public static void putIntArray(CompoundTag tag, String key, java.util.List<Integer> values)" in text &&
                    "public static boolean contains(CompoundTag tag, String key, int requestedType)" in text &&
                    "public static ListTag getList(CompoundTag tag, String key, int elementType)" in text &&
                    "public static final int ANY_NUMERIC_TAG = 99;" in text
            ShimKind.INBT_SERIALIZABLE ->
                "public interface INBTSerializable<T extends Tag>" in text &&
                    "T serializeNBT(HolderLookup.Provider provider);" in text &&
                    "void deserializeNBT(HolderLookup.Provider provider, T nbt);" in text
            ShimKind.ATTACHMENTS ->
                "public final class LegacyAttachments" in text &&
                    "AttachmentType.Builder<T> serializable(Supplier<T>" in text &&
                    "IAttachmentSerializer<T>" in text
            ShimKind.ITEM_VISUALS ->
                "public final class LegacyItemVisuals" in text &&
                    "public static void registerProperty(Item item, Identifier property, PropertyFunction function)" in text &&
                    "public static void registerColor(ColorFunction function, ItemLike... items)" in text &&
                    "modporter_legacy_property" in text &&
                    "modporter_legacy_tint" in text
            ShimKind.PREDICATE_ITEM_MODEL ->
                "public record LegacyPredicateItemModel(" in text &&
                    "modporter_legacy_overrides" in text
            ShimKind.REGISTERED_ITEM_MODEL ->
                "public record LegacyRegisteredItemModel(" in text &&
                    "modporter_legacy_registered_item" in text
            ShimKind.BLOCK_OUTLINE ->
                "public final class LegacyBlockOutline" in text &&
                    "public LegacyBlockOutline(ExtractBlockOutlineRenderStateEvent event)" in text &&
                    "public void lineBox(" in text &&
                    "public void submit()" in text
            ShimKind.PACKED_RGB ->
                "public final class PackedRgb" in text &&
                    "public static Vec3 fromRGB24(int packed)" in text
            ShimKind.MODEL_PARTS ->
                "public final class LegacyModelParts" in text &&
                    "public static void copyFrom(ModelPart target, ModelPart source)" in text &&
                    "public static Stream<ModelPart> allParts(ModelPart root)" in text
            ShimKind.RECIPE_SNBT ->
                "public final class LegacyRecipeSnbt" in text &&
                    "LegacySnbtGrammar.Tags<Tag, CompoundTag>" in text &&
                    "parseTag(" in text
            ShimKind.PERSISTENCE ->
                "public final class LegacyPersistence" in text &&
                    "public static Optional<Entity> createEntity(CompoundTag tag, Level level)" in text &&
                    "EntitySpawnReason.LOAD" in text
            ShimKind.NEARBY_ENTITIES ->
                "public final class LegacyNearbyEntities" in text &&
                    "public static <T extends LivingEntity> List<T> find(EntityGetter world, Class<T> type," in text &&
                    "server.getNearbyEntities(type, conditions, origin, bounds)" in text
            ShimKind.SERVER_APIS ->
                "public final class LegacyServerApis" in text &&
                    "public static long getDayTime(Level level)" in text &&
                    "public static boolean hasPermissions(Player player, int required)" in text
            ShimKind.SERVER_COMPAT ->
                "public final class LegacyServerCompat" in text &&
                    "public static java.nio.file.Path findModResource(" in text &&
                    "public static DifficultyInstance getCurrentDifficultyAt(LevelReader level, BlockPos pos)" in text &&
                    "public static <T> net.minecraft.core.HolderSet<T> getOrCreateTag(" in text
            ShimKind.ITEM_DESCRIPTIONS ->
                "public final class LegacyItemDescriptions" in text &&
                    "public static String getDescriptionId(ItemStack stack)" in text &&
                    "public static String describe(Item item, ItemStack stack)" in text
            ShimKind.WORLD_GEOMETRY ->
                "public final class LegacyWorldGeometry" in text &&
                    "modporter_legacy_after_particles_quads" in text &&
                    "RegisterRenderPipelinesEvent" in text
            ShimKind.AGEABLE_LIST_MODEL ->
                "public abstract class LegacyAgeableListModel<E extends Entity> extends LegacyEntityModel<E>" in text
            ShimKind.ARROW_RENDERER ->
                "public abstract class LegacyArrowRenderer<T extends AbstractArrow> extends LegacyEntityRenderer<T>" in text
            ShimKind.ENTITY_RENDERER ->
                "public abstract class LegacyEntityRenderer<T extends Entity> extends EntityRenderer<T, LegacyEntityRenderer.State<T>>" in text
            ShimKind.EYES_LAYER ->
                "public abstract class LegacyEyesLayer<T extends Entity, M extends LegacyEntityModel<T>> extends LegacyRenderLayer<T, M>" in text
            ShimKind.LIST_MODEL ->
                "public abstract class LegacyListModel<E extends Entity> extends LegacyEntityModel<E>" in text
            ShimKind.QUADRUPED_MODEL ->
                "public class LegacyQuadrupedModel<T extends Entity> extends LegacyAgeableListModel<T>" in text
            ShimKind.BAKED_MODEL_WRAPPER ->
                "public abstract class LegacyBakedModelWrapper<T extends LegacyBakedModel> implements LegacyBakedModel" in text
            ShimKind.RECIPE_REGISTRIES ->
                "public final class LegacyRecipeRegistries" in text &&
                    "public static <I extends RecipeInput> ItemStack assemble(Recipe<I> recipe, I input, HolderLookup.Provider registries)" in text
            ShimKind.SNBT_GRAMMAR ->
                "public final class LegacySnbtGrammar<T, C extends T>" in text &&
                    "public static <T, C extends T> C parseCompound(String text, Tags<T, C> tags)" in text
        }
    }

    fun candidate(source: String, plan: Plan): Boolean =
        plan.hasAny && (
            "com.modporter.generated." in source ||
                plan.certifiedByFqn.keys.any { it in source }
            )

    fun edits(
        source: String,
        unit: CompilationUnit,
        lineStarts: List<Int>,
        plan: Plan,
        overlaps: (Int, Int) -> Boolean
    ): List<NeoBackportItemPredicateOwner.Edit> {
        if (!plan.hasAny) return emptyList()
        val out = mutableListOf<NeoBackportItemPredicateOwner.Edit>()

        fun bounds(node: Node): Pair<Int, Int>? {
            val range = node.range.orElse(null) ?: return null
            val start = lineStarts.getOrNull(range.begin.line - 1)?.plus(range.begin.column - 1) ?: return null
            val end = lineStarts.getOrNull(range.end.line - 1)?.plus(range.end.column) ?: return null
            if (start < 0 || end > source.length || start >= end) return null
            return start to end
        }

        fun addEdit(s: Int, e: Int, replacement: String) {
            if (s < 0 || e > source.length || s >= e) return
            if (overlaps(s, e) || out.any { prev -> s < prev.offset() + prev.before().length && prev.offset() < e }) return
            out += NeoBackportItemPredicateOwner.Edit(s, source.substring(s, e), replacement)
        }

        // Cluster B: INBTSerializable import & FQN type references
        val inbtShims = plan.certifiedByFqn.filterValues { it.kind == ShimKind.INBT_SERIALIZABLE }
        if (inbtShims.isNotEmpty()) {
            for (imp in unit.imports) {
                if (!imp.isStatic && !imp.isAsterisk && imp.nameAsString in inbtShims) {
                    val (s, e) = bounds(imp.name) ?: continue
                    addEdit(s, e, "net.neoforged.neoforge.common.util.INBTSerializable")
                }
            }
            for (t in unit.findAll(ClassOrInterfaceType::class.java)) {
                if (t.nameWithScope in inbtShims) {
                    val (s, e) = bounds(t) ?: continue
                    val typeArgsText = t.typeArguments.orElse(null)?.joinToString(", ", "<", ">") { it.toString() } ?: ""
                    addEdit(s, e, "net.neoforged.neoforge.common.util.INBTSerializable$typeArgsText")
                }
            }
        }

        // Cluster C: LegacyItemVisuals.registerColor inside proven FMLClientSetupEvent -> RegisterColorHandlersEvent.Item handlers
        val itemColorPlans = planItemColorHandlers(unit, plan)
        val itemColorCallParams = mutableMapOf<MethodCallExpr, String>()
        for (hp in itemColorPlans) {
            val (pts, pte) = bounds(hp.paramTypeNode) ?: continue
            addEdit(pts, pte, "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item")
            for (call in hp.registerColorCalls) {
                itemColorCallParams[call] = hp.paramName
            }
        }

        // Cluster D: LegacyBlockOutline handler restoration (ExtractBlockOutlineRenderStateEvent -> RenderHighlightEvent.Block)
        val outlineMethods = planBlockOutlineHandlers(unit, plan)
        val consumedNodes = mutableSetOf<Node>()
        for (om in outlineMethods) {
            val (pts, pte) = bounds(om.paramTypeNode) ?: continue
            addEdit(pts, pte, "net.neoforged.neoforge.client.event.RenderHighlightEvent.Block")
            for (stmt in om.removeStatements) {
                var (ss, se) = bounds(stmt) ?: continue
                while (ss > 0 && (source[ss - 1] == ' ' || source[ss - 1] == '\t')) ss--
                while (se < source.length && (source[se] == '\r' || source[se] == '\n')) se++
                addEdit(ss, se, "")
                consumedNodes += stmt
            }
            for (call in om.hitResultCalls) {
                val (ns, ne) = bounds(call.name) ?: continue
                addEdit(ns, ne, "getTarget")
                consumedNodes += call
            }
            for (call in om.cameraEntityCalls) {
                val (ns, ne) = bounds(call.name) ?: continue
                addEdit(ns, ne, "getEntity")
                consumedNodes += call
            }
            for (call in om.outlineCalls) {
                val (cs, ce) = bounds(call) ?: continue
                val ev = om.eventParamName
                val repl = when (call.nameAsString) {
                    "lineBox" -> {
                        val a = call.arguments
                        "net.minecraft.client.renderer.LevelRenderer.renderLineBox($ev.getPoseStack(), $ev.getMultiBufferSource().getBuffer(net.minecraft.client.renderer.RenderType.lines()), ${a[0]}, ${a[1]}, ${a[2]}, ${a[3]}, ${a[4]})"
                    }
                    "cancel" -> "$ev.setCanceled(${call.getArgument(0)})"
                    else -> continue
                }
                addEdit(cs, ce, repl)
                consumedNodes += call
            }
        }

        // Helper for static call restoration (with recursive argument rewriting for nested LegacyNbt calls).
        fun rewriteStaticCall(call: MethodCallExpr): String? {
            val scopeStr = call.scope.orElse(null)?.toString() ?: return null
            val shim = plan.certifiedByFqn[scopeStr] ?: return null
            fun arg(i: Int): String? = renderExpr(call.getArgument(i)) { rewriteStaticCall(it) }
            return when (shim.kind) {
                ShimKind.INVENTORY_LISTS -> when {
                    call.nameAsString == "offhand" && call.arguments.size == 1 -> arg(0)?.let { "($it).offhand" }
                    call.nameAsString == "armor" && call.arguments.size == 1 -> arg(0)?.let { "($it).armor" }
                    else -> null
                }
                ShimKind.RECIPE_SERIALIZERS -> when {
                    call.nameAsString == "simple" && call.arguments.size == 1 -> {
                        val argExpr = call.getArgument(0)
                        if (argExpr !is LambdaExpr && argExpr !is MethodReferenceExpr) return null
                        "new net.minecraft.world.item.crafting.SimpleCraftingRecipeSerializer<>($argExpr)"
                    }
                    else -> null
                }
                ShimKind.ITEM_HANDLER -> when {
                    call.nameAsString == "of" && call.arguments.size == 1 -> {
                        val argExpr = call.getArgument(0)
                        if (argExpr !is NameExpr && argExpr !is FieldAccessExpr) return null
                        val a0 = argExpr.toString()
                        "(($a0).isEmpty() ? null : ($a0).getCapability(net.neoforged.neoforge.capabilities.Capabilities.ItemHandler.ITEM))"
                    }
                    else -> null
                }
                ShimKind.BLOCK_PROPERTY_COPIES -> when {
                    call.nameAsString == "ofFullCopy" && call.arguments.size == 1 ->
                        arg(0)?.let { "net.minecraft.world.level.block.state.BlockBehaviour.Properties.ofFullCopy($it)" }
                    call.nameAsString == "ofLegacyCopy" && call.arguments.size == 1 ->
                        arg(0)?.let { "net.minecraft.world.level.block.state.BlockBehaviour.Properties.ofLegacyCopy($it)" }
                    else -> null
                }
                ShimKind.WATER_QUERIES -> when {
                    call.nameAsString == "isInWaterOrBubble" && call.arguments.size == 1 -> arg(0)?.let { "($it).isInWaterOrBubble()" }
                    call.nameAsString == "isInWaterRainOrBubble" && call.arguments.size == 1 -> arg(0)?.let { "($it).isInWaterRainOrBubble()" }
                    else -> null
                }
                ShimKind.NBT -> when {
                    call.nameAsString == "contains" && call.arguments.size == 3 ->
                        combineArgs(arg(0), arg(1), arg(2)) { a -> "(${a[0]}).contains(${a[1]}, ${a[2]})" }
                    call.nameAsString == "getList" && call.arguments.size == 3 ->
                        combineArgs(arg(0), arg(1), arg(2)) { a -> "(${a[0]}).getList(${a[1]}, ${a[2]})" }
                    call.nameAsString == "putIntArray" && call.arguments.size == 3 ->
                        combineArgs(arg(0), arg(1), arg(2)) { a -> "(${a[0]}).putIntArray(${a[1]}, ${a[2]})" }
                    call.nameAsString == "parseItem" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "net.minecraft.world.item.ItemStack.parse(${a[0]}, ${a[1]})" }
                    call.nameAsString == "parseOptionalItem" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "net.minecraft.world.item.ItemStack.parseOptional(${a[0]}, ${a[1]})" }
                    call.nameAsString == "saveItem" && call.arguments.size == 3 ->
                        combineArgs(arg(0), arg(1), arg(2)) { a -> "(${a[0]}).save(${a[1]}, ${a[2]})" }
                    call.nameAsString == "saveItem" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "(${a[0]}).save(${a[1]})" }
                    call.nameAsString == "saveOptionalItem" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "(${a[0]}).saveOptional(${a[1]})" }
                    call.nameAsString == "loadAllItems" && call.arguments.size == 3 ->
                        combineArgs(arg(0), arg(1), arg(2)) { a -> "net.minecraft.world.ContainerHelper.loadAllItems(${a[0]}, ${a[1]}, ${a[2]})" }
                    call.nameAsString == "loadAllItems" && call.arguments.size == 4 -> {
                        val verArg = call.getArgument(3) as? MethodCallExpr ?: return null
                        if (verArg.scope.orElse(null)?.toString() != scopeStr ||
                            verArg.nameAsString != "blockEntityDataVersion" ||
                            verArg.arguments.size != 1
                        ) return null
                        val stackExpr = verArg.getArgument(0)
                        if (stackExpr !is NameExpr && stackExpr !is FieldAccessExpr) return null
                        combineArgs(arg(0), arg(1), arg(2)) { a -> "net.minecraft.world.ContainerHelper.loadAllItems(${a[0]}, ${a[1]}, ${a[2]})" }
                    }
                    call.nameAsString == "saveAllItems" && call.arguments.size == 3 ->
                        combineArgs(arg(0), arg(1), arg(2)) { a -> "net.minecraft.world.ContainerHelper.saveAllItems(${a[0]}, ${a[1]}, ${a[2]})" }
                    call.nameAsString == "saveAllItems" && call.arguments.size == 4 ->
                        combineArgs(arg(0), arg(1), arg(2), arg(3)) { a -> "net.minecraft.world.ContainerHelper.saveAllItems(${a[0]}, ${a[1]}, ${a[2]}, ${a[3]})" }
                    call.nameAsString == "blockEntityTag" && call.arguments.size == 1 ->
                        arg(0)?.let { "($it).getOrDefault(net.minecraft.core.component.DataComponents.BLOCK_ENTITY_DATA, net.minecraft.world.item.component.CustomData.EMPTY).copyTag()" }
                    else -> null
                }
                ShimKind.ATTACHMENTS -> when {
                    call.nameAsString == "serializable" && call.arguments.size == 1 ->
                        arg(0)?.let { "net.neoforged.neoforge.attachment.AttachmentType.serializable($it)" }
                    else -> null
                }
                ShimKind.ITEM_VISUALS -> when {
                    call.nameAsString == "registerProperty" && call.arguments.size == 3 ->
                        combineArgs(arg(0), arg(1), arg(2)) { a -> "net.minecraft.client.renderer.item.ItemProperties.register(${a[0]}, ${a[1]}, ${a[2]})" }
                    call.nameAsString == "registerColor" && call.arguments.size >= 2 -> {
                        val evName = itemColorCallParams[call] ?: return null
                        val rendered = call.arguments.map { renderExpr(it) { c -> rewriteStaticCall(c) } ?: return null }
                        "($evName).register(${rendered.joinToString(", ")})"
                    }
                    else -> null
                }
                ShimKind.PACKED_RGB -> when {
                    call.nameAsString == "fromRGB24" && call.arguments.size == 1 ->
                        arg(0)?.let { "net.minecraft.world.phys.Vec3.fromRGB24($it)" }
                    else -> null
                }
                ShimKind.MODEL_PARTS -> when {
                    call.nameAsString == "copyFrom" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "(${a[0]}).copyFrom(${a[1]})" }
                    call.nameAsString == "allParts" && call.arguments.size == 1 ->
                        arg(0)?.let { "($it).getAllParts()" }
                    else -> null
                }
                ShimKind.RECIPE_SNBT -> when {
                    call.nameAsString == "parseTag" && call.arguments.size == 1 ->
                        arg(0)?.let { "net.minecraft.nbt.TagParser.parseTag($it)" }
                    else -> null
                }
                ShimKind.PERSISTENCE -> when {
                    call.nameAsString == "createEntity" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "net.minecraft.world.entity.EntityType.create(${a[0]}, ${a[1]})" }
                    else -> null
                }
                ShimKind.NEARBY_ENTITIES -> when {
                    call.nameAsString == "find" && call.arguments.size == 5 ->
                        combineArgs(arg(0), arg(1), arg(2), arg(3), arg(4)) { a ->
                            "(${a[0]}).getNearbyEntities(${a[1]}, ${a[2]}, ${a[3]}, ${a[4]})"
                        }
                    else -> null
                }
                ShimKind.SERVER_APIS -> when {
                    call.nameAsString == "getDayTime" && call.arguments.size == 1 ->
                        arg(0)?.let { "($it).getDayTime()" }
                    call.nameAsString == "hasPermissions" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "(${a[0]}).hasPermissions(${a[1]})" }
                    else -> null
                }
                ShimKind.SERVER_COMPAT -> when {
                    call.nameAsString == "findModResource" && call.arguments.size >= 2 -> {
                        val rendered = call.arguments.map { renderExpr(it) { c -> rewriteStaticCall(c) } ?: return null }
                        "(${rendered.first()}).findResource(${rendered.drop(1).joinToString(", ")})"
                    }
                    call.nameAsString == "getCurrentDifficultyAt" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "(${a[0]}).getCurrentDifficultyAt(${a[1]})" }
                    call.nameAsString == "getOrCreateTag" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "(${a[0]}).getOrCreateTag(${a[1]})" }
                    else -> null
                }
                ShimKind.ITEM_DESCRIPTIONS -> when {
                    call.nameAsString == "describe" && call.arguments.size == 2 ->
                        combineArgs(arg(0), arg(1)) { a -> "(${a[0]}).getDescriptionId(${a[1]})" }
                    call.nameAsString == "getDescriptionId" && call.arguments.size == 1 ->
                        arg(0)?.let { "($it).getDescriptionId()" }
                    else -> null
                }
                else -> null
            }
        }

        // Pure callee-prefix renames: only replace `Scope.method`, leaving argument spans free
        // for `identifierOffsets` and nested shim calls (e.g. `saveAllItems(blockEntityTag(s), ...)`).
        fun rewriteCalleePrefix(call: MethodCallExpr): String? {
            val scopeStr = call.scope.orElse(null)?.toString() ?: return null
            val shim = plan.certifiedByFqn[scopeStr] ?: return null
            return when (shim.kind) {
                ShimKind.ITEM_VISUALS -> when {
                    call.nameAsString == "registerProperty" && call.arguments.size == 3 ->
                        "net.minecraft.client.renderer.item.ItemProperties.register"
                    call.nameAsString == "registerColor" && call.arguments.size >= 2 ->
                        itemColorCallParams[call]?.let { "($it).register" }
                    else -> null
                }
                ShimKind.ATTACHMENTS -> when {
                    call.nameAsString == "serializable" && call.arguments.size == 1 ->
                        "net.neoforged.neoforge.attachment.AttachmentType.serializable"
                    else -> null
                }
                ShimKind.PACKED_RGB -> when {
                    call.nameAsString == "fromRGB24" && call.arguments.size == 1 ->
                        "net.minecraft.world.phys.Vec3.fromRGB24"
                    else -> null
                }
                ShimKind.RECIPE_SNBT -> when {
                    call.nameAsString == "parseTag" && call.arguments.size == 1 ->
                        "net.minecraft.nbt.TagParser.parseTag"
                    else -> null
                }
                ShimKind.PERSISTENCE -> when {
                    call.nameAsString == "createEntity" && call.arguments.size == 2 ->
                        "net.minecraft.world.entity.EntityType.create"
                    else -> null
                }
                ShimKind.NBT -> when {
                    call.nameAsString == "parseItem" && call.arguments.size == 2 ->
                        "net.minecraft.world.item.ItemStack.parse"
                    call.nameAsString == "parseOptionalItem" && call.arguments.size == 2 ->
                        "net.minecraft.world.item.ItemStack.parseOptional"
                    call.nameAsString == "loadAllItems" && call.arguments.size == 3 ->
                        "net.minecraft.world.ContainerHelper.loadAllItems"
                    call.nameAsString == "saveAllItems" && (call.arguments.size == 3 || call.arguments.size == 4) ->
                        "net.minecraft.world.ContainerHelper.saveAllItems"
                    else -> null
                }
                ShimKind.BLOCK_PROPERTY_COPIES -> when {
                    call.nameAsString == "ofFullCopy" && call.arguments.size == 1 ->
                        "net.minecraft.world.level.block.state.BlockBehaviour.Properties.ofFullCopy"
                    call.nameAsString == "ofLegacyCopy" && call.arguments.size == 1 ->
                        "net.minecraft.world.level.block.state.BlockBehaviour.Properties.ofLegacyCopy"
                    else -> null
                }
                else -> null
            }
        }

        // Only emit full-call edits for outermost full-call rewrites; prefix rewrites leave
        // argument spans open so inner Identifier / nested shim calls rewrite cleanly.
        val allCalls = unit.findAll(MethodCallExpr::class.java)
        val prefixMatched = allCalls.filter {
            it !in consumedNodes && !isInsideConsumed(it, consumedNodes) && rewriteCalleePrefix(it) != null
        }.toSet()
        val fullMatched = allCalls.filter {
            it !in consumedNodes && !isInsideConsumed(it, consumedNodes) && it !in prefixMatched && rewriteStaticCall(it) != null
        }.toSet()
        for (call in allCalls) {
            if (hasAncestorIn(call, fullMatched)) continue
            if (call in prefixMatched) {
                val repl = rewriteCalleePrefix(call) ?: continue
                val scope = call.scope.orElse(null) ?: continue
                val (ss, _) = bounds(scope) ?: continue
                val (_, ne) = bounds(call.name) ?: continue
                addEdit(ss, ne, repl)
            } else if (call in fullMatched) {
                val repl = rewriteStaticCall(call) ?: continue
                val (s, e) = bounds(call) ?: continue
                addEdit(s, e, repl)
            }
        }
        return out
    }

    private fun isInsideConsumed(node: Node, consumed: Set<Node>): Boolean {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur in consumed) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun hasAncestorIn(node: Node, set: Set<MethodCallExpr>): Boolean {
        var cur = node.parentNode.orElse(null)
        while (cur != null) {
            if (cur is MethodCallExpr && cur in set) return true
            cur = cur.parentNode.orElse(null)
        }
        return false
    }

    private fun combineArgs(vararg parts: String?, build: (List<String>) -> String): String? {
        if (parts.any { it == null }) return null
        return build(parts.map { it!! })
    }

    private fun renderExpr(expr: Expression, rewriter: (MethodCallExpr) -> String?): String? {
        if (expr is MethodCallExpr) {
            rewriter(expr)?.let { return it }
            val scope = expr.scope.orElse(null)
            val renderedScope = scope?.let { renderExpr(it, rewriter) }
            val renderedArgs = expr.arguments.map { renderExpr(it, rewriter) ?: return null }
            return if (renderedScope != null) {
                "$renderedScope.${expr.nameAsString}(${renderedArgs.joinToString(", ")})"
            } else {
                "${expr.nameAsString}(${renderedArgs.joinToString(", ")})"
            }
        }
        return expr.toString()
    }

    private data class ItemColorHandlerPlan(
        val paramTypeNode: Node,
        val paramName: String,
        val registerColorCalls: List<MethodCallExpr>
    )

    private fun planItemColorHandlers(unit: CompilationUnit, plan: Plan): List<ItemColorHandlerPlan> {
        val visualFqns = plan.certifiedByFqn.filterValues { it.kind == ShimKind.ITEM_VISUALS }.keys
        if (visualFqns.isEmpty()) return emptyList()
        val fmlSetupTypes = setOf(
            "FMLClientSetupEvent",
            "net.neoforged.fml.event.lifecycle.FMLClientSetupEvent"
        )
        val out = mutableListOf<ItemColorHandlerPlan>()
        val methods = unit.findAll(MethodDeclaration::class.java)
        for (m in methods) {
            if (m.parameters.size != 1) continue
            val p0 = m.getParameter(0)
            if (p0.typeAsString !in fmlSetupTypes) continue
            val body = m.body.orElse(null) ?: continue
            val regCalls = body.findAll(MethodCallExpr::class.java).filter {
                it.nameAsString == "registerColor" && it.scope.orElse(null)?.toString() in visualFqns
            }
            if (regCalls.isEmpty()) continue
            val evName = p0.nameAsString
            val callsOnEvent = body.findAll(MethodCallExpr::class.java).any {
                it.scope.orElse(null)?.toString() == evName
            }
            if (callsOnEvent) continue
            // Direct single-method handler calling only LegacyItemVisuals.registerColor: proven.
            // Or delegated from an enclosing method whose body throws NoSuchMethodError naming RegisterColorHandlersEvent.Item.
            val parentCls = m.parentNode.orElse(null) as? ClassOrInterfaceDeclaration
            val isClientOnlyHelper = parentCls != null && parentCls.isPrivate && parentCls.isStatic
            if (isClientOnlyHelper) {
                val outer = methods.firstOrNull { om ->
                    om != m && om.parameters.size == 1 && om.getParameter(0).typeAsString in fmlSetupTypes &&
                        om.body.map { ob ->
                            "net.neoforged.neoforge.client.event.RegisterColorHandlersEvent.Item" in ob.toString() &&
                                "NoSuchMethodError" in ob.toString() &&
                                ob.findAll(MethodCallExpr::class.java).any { c ->
                                    c.nameAsString == m.nameAsString && c.arguments.size == 1 &&
                                        c.getArgument(0).toString() == om.getParameter(0).nameAsString
                                }
                        }.orElse(false)
                }
                if (outer != null) {
                    out += ItemColorHandlerPlan(p0.type, evName, regCalls)
                    out += ItemColorHandlerPlan(outer.getParameter(0).type, outer.getParameter(0).nameAsString, emptyList())
                }
            } else {
                val callsRegisterProperty = body.findAll(MethodCallExpr::class.java).any {
                    it.nameAsString == "registerProperty" && it.scope.orElse(null)?.toString() in visualFqns
                }
                if (!callsRegisterProperty) {
                    out += ItemColorHandlerPlan(p0.type, evName, regCalls)
                }
            }
        }
        return out
    }

    private data class BlockOutlineHandlerPlan(
        val paramTypeNode: Node,
        val eventParamName: String,
        val removeStatements: List<ExpressionStmt>,
        val hitResultCalls: List<MethodCallExpr>,
        val cameraEntityCalls: List<MethodCallExpr>,
        val outlineCalls: List<MethodCallExpr>
    )

    private fun planBlockOutlineHandlers(unit: CompilationUnit, plan: Plan): List<BlockOutlineHandlerPlan> {
        val outlineFqns = plan.certifiedByFqn.filterValues { it.kind == ShimKind.BLOCK_OUTLINE }.keys
        if (outlineFqns.isEmpty()) return emptyList()
        val evTypes = setOf(
            "ExtractBlockOutlineRenderStateEvent",
            "net.neoforged.neoforge.client.event.ExtractBlockOutlineRenderStateEvent"
        )
        val out = mutableListOf<BlockOutlineHandlerPlan>()
        for (m in unit.findAll(MethodDeclaration::class.java)) {
            if (m.parameters.size != 1) continue
            val p0 = m.getParameter(0)
            if (p0.typeAsString !in evTypes) continue
            val evName = p0.nameAsString
            val body = m.body.orElse(null) ?: continue

            val declStmts = body.findAll(ExpressionStmt::class.java).filter { stmt ->
                val expr = stmt.expression
                expr is VariableDeclarationExpr &&
                    expr.variables.size == 1 &&
                    expr.elementType.asString() in outlineFqns &&
                    expr.getVariable(0).initializer.orElse(null).let { init ->
                        init is ObjectCreationExpr &&
                            init.type.nameWithScope in outlineFqns &&
                            init.arguments.size == 1 &&
                            init.getArgument(0).toString() == evName
                    }
            }
            if (declStmts.size != 1) continue
            val declStmt = declStmts.single()
            val varName = (declStmt.expression as VariableDeclarationExpr).getVariable(0).nameAsString

            // Verify every use of `varName` is a proven 1:1 operation.
            val varNames = body.findAll(NameExpr::class.java).filter { it.nameAsString == varName }
            val outlineCalls = mutableListOf<MethodCallExpr>()
            val submitStmts = mutableListOf<ExpressionStmt>()
            var safe = true
            for (ne in varNames) {
                val parent = ne.parentNode.orElse(null) as? MethodCallExpr
                if (parent == null || parent.scope.orElse(null) !== ne) { safe = false; break }
                when (parent.nameAsString) {
                    "lineBox" -> if (parent.arguments.size == 5) outlineCalls += parent else { safe = false; break }
                    "cancel" -> if (parent.arguments.size == 1) outlineCalls += parent else { safe = false; break }
                    "submit" -> {
                        val stmt = parent.parentNode.orElse(null) as? ExpressionStmt
                        if (parent.arguments.isEmpty() && stmt != null) submitStmts += stmt else { safe = false; break }
                    }
                    else -> { safe = false; break }
                }
            }
            if (!safe) continue

            // Verify every use of `evName` is either the decl initializer, getHitResult(), or getCamera().entity().
            val hitResultCalls = mutableListOf<MethodCallExpr>()
            val cameraEntityCalls = mutableListOf<MethodCallExpr>()
            val initArg = ((declStmt.expression as VariableDeclarationExpr).getVariable(0).initializer.get() as ObjectCreationExpr).getArgument(0)
            for (ne in body.findAll(NameExpr::class.java).filter { it.nameAsString == evName }) {
                if (ne === initArg) continue
                val parent = ne.parentNode.orElse(null) as? MethodCallExpr
                if (parent == null || parent.scope.orElse(null) !== ne) { safe = false; break }
                when (parent.nameAsString) {
                    "getHitResult" -> if (parent.arguments.isEmpty()) hitResultCalls += parent else { safe = false; break }
                    "getCamera" -> {
                        val outer = parent.parentNode.orElse(null) as? MethodCallExpr
                        if (parent.arguments.isEmpty() && outer != null && outer.scope.orElse(null) === parent &&
                            outer.nameAsString == "entity" && outer.arguments.isEmpty()
                        ) {
                            cameraEntityCalls += outer
                        } else {
                            safe = false; break
                        }
                    }
                    else -> { safe = false; break }
                }
            }
            if (!safe) continue

            out += BlockOutlineHandlerPlan(
                paramTypeNode = p0.type,
                eventParamName = evName,
                removeStatements = listOf(declStmt) + submitStmts,
                hitResultCalls = hitResultCalls,
                cameraEntityCalls = cameraEntityCalls,
                outlineCalls = outlineCalls
            )
        }
        return out
    }

    /**
     * Collect certified non-mixin shim files that reach zero references via fixed-point
     * elimination across all remaining `.java`, `.json`, and `.toml` files in `src/`
     * (excluding `restorableItemJsons` that `Neo2612To1211ResourcesPass` removes/restores).
     */
    fun findRemovableShims(
        project: Path,
        plan: Plan,
        updatedJavaTexts: Map<Path, String>,
        restorableItemJsons: Set<Path> = emptySet()
    ): List<CertifiedShim> {
        if (!plan.hasAny) return emptyList()
        val srcDir = project.resolve("src")
        val resourceTexts = mutableListOf<String>()
        if (Files.isDirectory(srcDir, NOFOLLOW_LINKS)) {
            Files.walk(srcDir).use { stream ->
                stream.filter {
                    it.isRegularFile() && (it.extension == "json" || it.extension == "toml") && it !in restorableItemJsons
                }.forEach { f ->
                    runCatching { resourceTexts += f.readText() }
                }
            }
        }
        val candidates = plan.certifiedByFqn.values.filter { !it.isMixin }
        val maskedJavaTexts = updatedJavaTexts.mapValues { (_, txt) -> com.modporter.platforms.SourceMask.mask(txt) }
        val removed = linkedSetOf<Path>()
        var changed = true
        while (changed) {
            changed = false
            for (shim in candidates) {
                if (shim.file in removed) continue
                val fqn = shim.fqn
                val shimPkg = fqn.substringBeforeLast('.')
                val simple = shim.kind.simpleName
                val simpleWord = Regex("""(?<![A-Za-z0-9_$])${Regex.escape(simple)}(?![A-Za-z0-9_$])""")
                val wildcardRe = Regex("""(?m)^\s*import\s+${Regex.escape(shimPkg)}\.\*\s*;""")
                val pkgRe = Regex("""(?m)^\s*package\s+([A-Za-z0-9_.]+)\s*;""")
                val referencedInJava = maskedJavaTexts.any { (path, txt) ->
                    path != shim.file && path !in removed && (
                        fqn in txt ||
                            wildcardRe.containsMatchIn(txt) ||
                            (pkgRe.find(txt)?.groupValues?.get(1) == shimPkg && simpleWord.containsMatchIn(txt))
                        )
                }
                if (referencedInJava) continue
                val referencedInResources = resourceTexts.any { txt ->
                    fqn in txt || simpleWord.containsMatchIn(txt) || shim.kind.extraJsonMarkers.any { it in txt }
                }
                if (!referencedInResources) {
                    removed.add(shim.file)
                    changed = true
                }
            }
        }
        return candidates.filter { it.file in removed }
    }

    /** Keep generated-FQN helper referenced for strict auditing. */
    @Suppress("unused")
    fun hasAnyGeneratedRef(source: String): Boolean = generatedFqnRegex.containsMatchIn(source)
}
