package com.modporter.compat.forge1192.jei;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import mezz.jei.api.constants.VanillaTypes;
import mezz.jei.api.gui.builder.IRecipeLayoutBuilder;
import mezz.jei.api.gui.builder.IRecipeSlotBuilder;
import mezz.jei.api.gui.builder.ITooltipBuilder;
import mezz.jei.api.gui.ingredient.IRecipeSlotDrawable;
import mezz.jei.api.gui.inputs.RecipeSlotUnderMouse;
import mezz.jei.api.gui.widgets.IRecipeExtrasBuilder;
import mezz.jei.api.gui.widgets.ISlottedRecipeWidget;
import mezz.jei.api.gui.widgets.ISlottedWidgetFactory;
import mezz.jei.api.ingredients.IIngredientRenderer;
import mezz.jei.api.ingredients.IIngredientType;
import mezz.jei.api.ingredients.rendering.IIngredientRenderContext;
import mezz.jei.api.recipe.RecipeIngredientRole;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.Rect2i;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;

/**
 * The old item-stack group, not a replacement JEI API. For use by the checked
 * item-only migration with the pinned JEI 11.81.0.1103 stock builders.
 * Only the client category references this class. No global registration or cache.
 */
public final class LegacyItemLayout implements ISlottedWidgetFactory<Object> {
    private static final int ICON = 16;
    private static final int INSET = 1;
    private static final int SIDE = ICON + 2 * INSET;

    /** Each old setInputs or setOutputs member forms its own single-choice row. */
    public static final class Rows {
        private List<List<ItemStack>> inputs = List.of();
        private List<List<ItemStack>> outputs = List.of();

        public void setInputs(IIngredientType<ItemStack> type, List<ItemStack> stacks) {
            inputs = split(type, stacks);
        }

        public void setOutputs(IIngredientType<ItemStack> type, List<ItemStack> stacks) {
            outputs = split(type, stacks);
        }

        public List<List<ItemStack>> getInputs(IIngredientType<ItemStack> type) {
            requireItem(type);
            return inputs;
        }

        private static List<List<ItemStack>> split(IIngredientType<ItemStack> type, List<ItemStack> values) {
            requireItem(type);
            var rows = new ArrayList<List<ItemStack>>();
            for (var value : values) rows.add(Collections.singletonList(value));
            return rows;
        }

        private static void requireItem(IIngredientType<ItemStack> type) {
            if (type != VanillaTypes.ITEM_STACK) throw new IllegalArgumentException("Not the JEI item token");
        }
    }

    private static final class Slot {
        final boolean input;
        final IRecipeSlotBuilder builder;
        boolean assigned;

        Slot(boolean input, IRecipeSlotBuilder builder) {
            this.input = input;
            this.builder = builder;
        }

        void assign(ItemStack stack) {
            check(!assigned, "The old slot would replace an existing ingredient");
            // JEI 9's group adapter creates an empty Optional for a null row.
            // Keep the cell, its bounds and the indices of subsequent stacks.
            if (stack == null) {
                builder.addOptionalTypedIngredients(List.of(Optional.empty()));
            } else {
                builder.addIngredient(VanillaTypes.ITEM_STACK, stack);
            }
            assigned = true;
        }
    }

    private final IRecipeLayoutBuilder layout;
    private final Inset renderer;
    private final TreeMap<Integer, Slot> slots = new TreeMap<>();
    private boolean display;
    private int right = SIDE, bottom = SIDE;

    public LegacyItemLayout(IRecipeLayoutBuilder layout, IIngredientRenderer<ItemStack> stock) {
        this.layout = Objects.requireNonNull(layout);
        this.renderer = new Inset(Objects.requireNonNull(stock));
    }

    public void init(int index, boolean input, int x, int y) {
        check(slots.isEmpty() || display, "Missing layout dispatch");
        check(!slots.containsKey(index), "Repeated slot index");
        var slot = layout.addSlotToWidget(input ? RecipeIngredientRole.INPUT : RecipeIngredientRole.OUTPUT, this)
            .setPosition(x, y).setCustomRenderer(VanillaTypes.ITEM_STACK, renderer);
        right = Math.max(right, x + SIDE);
        bottom = Math.max(bottom, y + SIDE);
        slots.put(index, new Slot(input, slot));
    }

    /**
     * The stock supplier ignores the renderer and has no physical placement. The
     * display builder accepts the 18px renderer. This distinction is verified for
     * the exact supported JEI release; neither callback nor class names are probed.
     * Do not run the legacy display-only body or construct its extra stacks during
     * indexing. The first validated input slot is already present in both builders.
     */
    public boolean publishIfIndexing(Rows rows) {
        check(!display && slots.size() == 1 && slots.firstEntry().getValue().input,
            "Expected the first, unconditional input");
        var first = slots.firstEntry().getValue().builder;
        int width = first.getWidth(), height = first.getHeight();
        if (width == SIDE && height == SIDE) {
            display = true;
            return false;
        }
        check(width == ICON && height == ICON, "Unexpected JEI builder geometry");
        boolean initial = true;
        for (var input : rows.inputs) {
            // Supplier lookup filters null ingredients, unlike the display group.
            if (input.get(0) == null) continue;
            var destination = initial ? first : layout.addInvisibleIngredients(RecipeIngredientRole.INPUT);
            destination.addIngredient(VanillaTypes.ITEM_STACK, input.get(0));
            initial = false;
        }
        for (var output : rows.outputs) {
            if (output.get(0) == null) continue;
            layout.addInvisibleIngredients(RecipeIngredientRole.OUTPUT)
                .addIngredient(VanillaTypes.ITEM_STACK, output.get(0));
        }
        return true;
    }

    public void set(Rows rows) {
        check(display, "Not a display layout");
        int inputs = 0, outputs = 0;
        for (var slot : slots.values()) {
            if (slot.input) {
                if (inputs < rows.inputs.size()) slot.assign(rows.inputs.get(inputs++).get(0));
            } else if (outputs < rows.outputs.size()) {
                slot.assign(rows.outputs.get(outputs++).get(0));
            }
        }
    }

    public void set(int index, ItemStack stack) {
        check(display && slots.containsKey(index), "No such display slot");
        slots.get(index).assign(stack);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    @Override
    public void createWidgetForSlots(IRecipeExtrasBuilder extras, Object recipe, List<IRecipeSlotDrawable> cells) {
        check(display && cells.size() == slots.size(), "Incomplete display");
        extras.addSlottedWidget(new Contents(right, bottom, List.copyOf(cells)), cells);
    }

    /**
     * JEI draws the whole slotted widget at its origin. Translate both the item AND its
     * native count/damage overlays, not the hit box. Lookup coordinates supplied by
     * JEI are relative to that origin; the returned hit is in category coordinates.
     */
    private static final class Contents implements ISlottedRecipeWidget {
        private final int width, height;
        private final List<IRecipeSlotDrawable> cells;

        Contents(int width, int height, List<IRecipeSlotDrawable> cells) {
            this.width = width;
            this.height = height;
            this.cells = cells;
        }

        @Override public Rect2i getArea() {
            return new Rect2i(INSET, INSET, width, height);
        }

        @Override public void drawWidget(PoseStack pose, double mouseX, double mouseY) {
            for (var slot : cells) slot.draw(pose, false);
        }

        @Override public Optional<RecipeSlotUnderMouse> getSlotUnderMouse(double x, double y) {
            for (var slot : cells) {
                if (slot.isMouseOver(x + INSET, y + INSET)) {
                    return Optional.of(new RecipeSlotUnderMouse(slot, 0, 0));
                }
            }
            return Optional.empty();
        }
    }

    /**
     * Both getIngredientRenderer and setCustomRenderer decorate their renderer.
     * The outer JEI wrapper must apply decorations once. Use ICON for the inner
     * registered renderer, which still draws the item itself at full size.
     */
    private static final class Inset implements IIngredientRenderer<ItemStack> {
        private final IIngredientRenderer<ItemStack> stock;

        Inset(IIngredientRenderer<ItemStack> stock) {
            this.stock = stock;
        }

        @Override public int getWidth() { return SIDE; }
        @Override public int getHeight() { return SIDE; }

        @Override public void render(PoseStack pose, ItemStack stack) {
            stock.render(pose, stack, 0, 0, IIngredientRenderContext.ICON);
        }

        @Override public void render(PoseStack pose, ItemStack stack, int x, int y) {
            stock.render(pose, stack, x, y, IIngredientRenderContext.ICON);
        }

        @Override public void render(PoseStack pose, ItemStack stack, int x, int y, IIngredientRenderContext context) {
            stock.render(pose, stack, x, y, IIngredientRenderContext.ICON);
        }

        @Override public List<Component> getTooltip(ItemStack stack, TooltipFlag flag) {
            return stock.getTooltip(stack, flag);
        }

        @Override public List<Component> getTooltip(ItemStack stack, Player player, TooltipFlag flag) {
            return stock.getTooltip(stack, player, flag);
        }

        @Override public void getTooltip(ITooltipBuilder out, ItemStack stack, TooltipFlag flag) {
            stock.getTooltip(out, stack, flag);
        }

        @Override public void getTooltip(ITooltipBuilder out, ItemStack stack, Player player, TooltipFlag flag) {
            stock.getTooltip(out, stack, player, flag);
        }

        @Override public Font getFontRenderer(Minecraft client, ItemStack stack) {
            return stock.getFontRenderer(client, stack);
        }
    }
}
