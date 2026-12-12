package com.modporter.rules.backport

/** Controller local to its screen. A direct legacy OnTooltip cannot represent
 * the update clock, keyboard origin, eager replacement, or post-widget phase.
 * References are typed against the ordinary Forge 43.5 APIs. */
internal object Forge1192ButtonPanelBridge {
    private const val drawBegin = """            @Override public void renderButton(PoseStack pose, int mouseX, int mouseY, float partial) {
                var face = Minecraft.getInstance().font;
                com.mojang.blaze3d.systems.RenderSystem.setShader(net.minecraft.client.renderer.GameRenderer::getPositionTexShader);
                com.mojang.blaze3d.systems.RenderSystem.setShaderTexture(0, WIDGETS_LOCATION);
                com.mojang.blaze3d.systems.RenderSystem.setShaderColor(1, 1, 1, alpha);
                com.mojang.blaze3d.systems.RenderSystem.enableBlend();
                com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
                int v = 46 + getYImage(isHoveredOrFocused()) * 20;"""

    private val drawLabel = label(
        "net.minecraft.client.gui.GuiComponent.drawString",
        "net.minecraft.client.gui.GuiComponent.drawCenteredString", ""
    )

    private fun label(left: String, center: String, buffer: String) = """                com.mojang.blaze3d.systems.RenderSystem.setShaderColor(1, 1, 1, 1);
                Component label = getMessage();
                int color = getFGColor() | net.minecraft.util.Mth.ceil(alpha * 255.0F) << 24;
                int top = (y + y + height - 9) / 2 + 1;
                int overflow = face.width(label) - (width - 4);
                if (overflow > 0) {
                    var window = Minecraft.getInstance().getWindow();
                    double scale = window.getGuiScale();
                    int offset = ModPortLayout.scroll(overflow, net.minecraft.Util.getMillis());
                    com.mojang.blaze3d.systems.RenderSystem.enableScissor((int)((x + 2) * scale),
                        (int)(window.getHeight() - (y + height) * scale), Math.max(0, (int)((width - 4) * scale)),
                        Math.max(0, (int)(height * scale)));
                    try {
                        $left(pose, face, label, x + 2 - offset, top, color$buffer);
                    } finally {
                        com.mojang.blaze3d.systems.RenderSystem.disableScissor();
                    }
                } else {
                    $center(pose, face, label, (x + x + width) / 2, top, color$buffer);
                }"""

    private const val scroll = """            static int scroll(int distance, long millis) {
                double seconds = millis / 1000.0;
                double duration = Math.max(distance * 0.5, 3.0);
                double fraction = Math.sin(Math.PI / 2 * Math.cos(2 * Math.PI * seconds / duration)) / 2 + 0.5;
                return (int)(fraction * distance);
            }"""

    private const val navigation = """            // The same-axis pass orders near edges first. Diagonal candidates are
            // considered only if no visible, enabled overlapping control can focus.
            static Button next(java.util.List<Button> buttons, Button from, int key, int screenWidth, int screenHeight) {
                boolean across = key == 262 || key == 263;
                boolean positive = key == 262 || key == 264;
                int origin = from == null ? (positive ? -1 : (across ? screenWidth : screenHeight)) : (across ? from.x : from.y);
                int last = origin + (from == null ? 1 : across ? from.getWidth() : from.getHeight()) - 1;
                int low = from == null ? 0 : across ? from.y : from.x;
                int high = low + (from == null ? (across ? screenHeight : screenWidth) : across ? from.getHeight() : from.getWidth()) - 1;
                int near = positive ? origin : last, far = positive ? last : origin;
                Button direct = null, diagonal = null;
                int best = 0, cross = 0;
                double minimum = Double.POSITIVE_INFINITY;
                for (Button b : buttons) {
                    if (b == from || !b.active || !b.visible || b.isFocused()) continue;
                    int start = across ? b.x : b.y;
                    int end = start + (across ? b.getWidth() : b.getHeight()) - 1;
                    int min = across ? b.y : b.x;
                    int max = min + (across ? b.getHeight() : b.getWidth()) - 1;
                    int edge = positive ? start : end;
                    int comparison = positive ? Integer.compare(edge, near) : Integer.compare(near, edge);
                    if (comparison == 0) comparison = positive ? Integer.compare(end, far) : Integer.compare(far, start);
                    if (comparison > 0 && min <= high && max >= low) {
                        if (direct == null || (positive ? edge < best : edge > best) || (edge == best && min < cross)) {
                            direct = b; best = edge; cross = min;
                        }
                    } else if (positive ? edge > far : edge < far) {
                        long dx = edge - far, dy = (max + min) / 2 - (high + low) / 2;
                        double distance = (double)(dx * dx + dy * dy);
                        if (distance < minimum) { minimum = distance; diagonal = b; }
                    }
                }
                return direct != null ? direct : diagonal;
            }
        }

        @Override public void setFocused(net.minecraft.client.gui.components.events.GuiEventListener widget) {
            if (getFocused() instanceof ModPortButton old) old.modporterFocus(false);
            if (widget instanceof ModPortButton button) button.modporterFocus(true);
            super.setFocused(widget);
        }"""

    private const val keyboard = """            java.util.List<Button> controls = new java.util.ArrayList<>();
            for (var child : children()) {
                if (!(child instanceof ModPortButton button)) return super.keyPressed(key, scan, modifiers);
                controls.add(button);
            }
            if (getFocused() != null && getFocused().keyPressed(key, scan, modifiers)) return true;
            Button current = getFocused() instanceof Button b ? b : null;
            if (key == 258) {
                int step = hasShiftDown() ? -1 : 1;
                int index = current == null ? (step < 0 ? 0 : -1) : controls.indexOf(current);
                for (int i = 0; i < controls.size(); i++) {
                    index = Math.floorMod(index + step, controls.size());
                    Button candidate = controls.get(index);
                    if (candidate.visible && candidate.active) { setFocused(candidate); return false; }
                }
                setFocused(null);
            } else {
                Button next = ModPortLayout.next(controls, current, key, width, height);
                if (next != null) setFocused(next);
            }
            return false;
        }"""

    private val rowSlices = """
            // A 16 x 16 close control has 8-pixel side caps and no middle
            // column. The two vertical slices sample the centre of the source
            // strip. Keep the native order: top corners, bottom, then sides.
            static void slices(int x, int y, int width, int height, int v, Tile draw) {
                if (height == 16) {
                    draw.draw(x, y, 0, v, 8, 4);
                    draw.draw(x + 8, y, 192, v, 8, 4);
                    draw.draw(x, y + 12, 0, v + 16, 8, 4);
                    draw.draw(x + 8, y + 12, 192, v + 16, 8, 4);
                    draw.draw(x, y + 4, 0, v + 6, 8, 8);
                    draw.draw(x + 8, y + 4, 192, v + 6, 8, 8);
                    return;
                }
                if (width == 200) {
                    draw.draw(x, y, 0, v, width, 20);
                    return;
                }
                int cap = Math.min(20, width / 2);
                int interior = width - 2 * cap, available = 200 - 2 * cap;
                draw.draw(x, y, 0, v, cap, 20);
                int count = -Math.floorDiv(-interior, available);
                int cursor = x + cap, tail = 0;
                for (int i = 0; i < count; i++) {
                    int span = interior / count;
                    tail += interior % count;
                    if (tail >= count) { ++span; tail -= count; }
                    draw.draw(cursor, y, cap + (available - span) / 2, v, span, 20);
                    cursor += span;
                }
                draw.draw(x + width - cap, y, 200 - cap, v, cap, 20);
            }""".removePrefix("\n")

    private const val originalBackground = """                // One horizontal source tile: verified height 20 and width 40..200.
                blit(pose, x, y, 0, v, 20, height);
                if (width > 40) blit(pose, x + 20, y, 20 + (200 - width) / 2, v, width - 40, height);
                blit(pose, x + width - 20, y, 180, v, 20, height);"""
    private const val pagedBackground = """                ModPortLayout.slices(x, y, width, height, v, (left, top, u, row, w, h) ->
                    blit(pose, left, top, u, row, w, h));"""

    // GuiGraphics.drawCenteredString(Component) gets one visual-order run,
    // measures that exact run and submits it with shadow and full-bright light.
    // The unmanaged buffer is ended with depth disabled, then depth is restored.
    private val pagedLayout = """
            @FunctionalInterface interface Tile {
                void draw(int x, int y, int u, int v, int w, int h);
            }

$rowSlices

            static void center(PoseStack pose, net.minecraft.client.gui.Font face,
                    Component label, int center, int y, int color,
                    net.minecraft.client.renderer.MultiBufferSource.BufferSource batch) {
                var visual = label.getVisualOrderText();
                int left = center - face.width(visual) / 2;
                draw(pose, face, visual, left, y, color, batch);
            }

            static void left(PoseStack pose, net.minecraft.client.gui.Font face,
                    Component label, int x, int y, int color,
                    net.minecraft.client.renderer.MultiBufferSource.BufferSource batch) {
                draw(pose, face, label.getVisualOrderText(), x, y, color, batch);
            }

            private static void draw(PoseStack pose, net.minecraft.client.gui.Font face,
                    net.minecraft.util.FormattedCharSequence visual, int left, int y, int color,
                    net.minecraft.client.renderer.MultiBufferSource.BufferSource batch) {
                face.drawInBatch(visual, (float) left, (float) y, color, true,
                    pose.last().pose(), batch, false, 0, 15728880);
                com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();
                batch.endBatch();
                com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
            }
""".removePrefix("\n")

    val source = tips(paged = false)
    val pages = tips(paged = true)

    private fun tips(paged: Boolean): String {
        val background = if (paged) pagedBackground else originalBackground
        val narration = if (paged) "net.minecraft.client.gui.narration.NarrationElementOutput" else "NarrationElementOutput"
        val key = if (paged) "@Override public boolean keyPressed" else "private boolean modporterKey"
        val hintGuard = if (paged) "hint != null && " else ""
        val skip = if (paged) "                if (hint == null) return;\n" else ""
        val text = if (paged) label("ModPortLayout.left", "ModPortLayout.center",
            ", Minecraft.getInstance().renderBuffers().bufferSource()") else drawLabel
        val layout = if (paged) pagedLayout + "\n" else ""
        return """
        // Closed native Button grid: eager hints, keyboard traversal and deferred drawing.
        // Text is split once per Tooltip, not per draw and never by the narrator.
        private static final class ModPortHint {
            private final Component text;
            private java.util.List<net.minecraft.util.FormattedCharSequence> cache;

            private ModPortHint(Component text) { this.text = text; }

            private java.util.List<net.minecraft.util.FormattedCharSequence> lines(net.minecraft.client.gui.Font face) {
                if (cache == null) cache = face.split(text, 170);
                return cache;
            }
        }

        private record ModPortPending(ModPortButton button, boolean keyboard,
                java.util.List<net.minecraft.util.FormattedCharSequence> lines) {}

        private boolean modporterKeyboard;
        private ModPortPending modporterPending;

        private ModPortButton modporterButton(Component label, Button.OnPress press, int x, int y,
                int width, int height, ModPortHint hint) {
            return new ModPortButton(x, y, width, height, label, press, hint);
        }

        private final class ModPortButton extends Button {
            private ModPortHint hint;
            private boolean tracking;
            private long start;

            private ModPortButton(int x, int y, int w, int h, Component text, Button.OnPress press, ModPortHint hint) {
                super(x, y, w, h, text, press);
                this.hint = hint;
            }

            private void modporterHint(ModPortHint value) { this.hint = value; }
            private void modporterFocus(boolean value) { setFocused(value); }

            @Override public void updateNarration($narration out) {
                super.updateNarration(out);
                if (${hintGuard}hint.text != null) out.add(net.minecraft.client.gui.narration.NarratedElementType.HINT, hint.text);
            }

$drawBegin
$background
$text
${skip}                boolean keyboard = !isHovered && isFocused() && modporterKeyboard;
                boolean now = isHovered || keyboard;
                if (now != tracking) {
                    if (now) start = net.minecraft.Util.getMillis();
                    tracking = now;
                }
                if (now && net.minecraft.Util.getMillis() - start > 0L) {
                    var lines = hint.lines(face);
                    if (modporterPending == null || isFocused()) modporterPending = new ModPortPending(this, keyboard, lines);
                }
            }
        }

        static final class ModPortLayout {
            private ModPortLayout() {}

${layout}$scroll

            private static int offset(int cursor, int edge, int height) {
                float fraction = (float)Math.min(Math.abs(cursor - edge), height) / height;
                return Math.round(net.minecraft.util.Mth.lerp(fraction, height - 3.0F, 5.0F));
            }

            static int[] position(boolean keyboard, int screenWidth, int screenHeight, int cursorX, int cursorY,
                                  int textWidth, int textHeight, int x, int y, int width, int height) {
                if (keyboard) {
                    int left = x + 3, top = y + height + 4;
                    if (top + textHeight + 3 > screenHeight) top = y - textHeight - 4;
                    if (left + textWidth > screenWidth) left = Math.max(x + width - textWidth - 3, 4);
                    return new int[]{left, top};
                }
                int left = cursorX + 12, top = cursorY + 3;
                if (left + textWidth > screenWidth - 5) left = Math.max(cursorX - 12 - textWidth, 9);
                int padded = textHeight + 6;
                if (y + height + 3 + offset(0, 0, height) + padded <= screenHeight - 5)
                    top += offset(top, y, height);
                else top -= padded + offset(top, y + height, height);
                return new int[]{left, top};
            }

$navigation

        @Override public boolean mouseClicked(double x, double y, int button) {
            modporterKeyboard = false;
            return super.mouseClicked(x, y, button);
        }

        @Override public boolean mouseReleased(double x, double y, int button) {
            modporterKeyboard = false;
            return super.mouseReleased(x, y, button);
        }

        @Override public boolean keyReleased(int key, int scan, int modifiers) {
            if (key == 258 || (key >= 262 && key <= 265)) modporterKeyboard = true;
            return super.keyReleased(key, scan, modifiers);
        }

        $key(int key, int scan, int modifiers) {
            if (key != 258 && (key < 262 || key > 265)) return super.keyPressed(key, scan, modifiers);
            modporterKeyboard = true;
$keyboard

        private void modporterFlush(PoseStack pose, int mouseX, int mouseY) {
            ModPortPending pending = modporterPending;
            if (pending == null) return;
            modporterDraw(pose, pending, mouseX, mouseY);
            modporterPending = null;
        }

        private void modporterDraw(PoseStack pose, ModPortPending pending, int mouseX, int mouseY) {
            if (pending.lines().isEmpty()) return;
            var parts = pending.lines().stream()
                .map(net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent::create)
                .collect(java.util.stream.Collectors.toList());
            var empty = net.minecraft.world.item.ItemStack.EMPTY;
            var pre = net.minecraftforge.client.ForgeHooksClient.onRenderTooltipPre(
                empty, pose, mouseX, mouseY, width, height, parts, null, font);
            if (pre.isCanceled()) return;
            int w = 0, h = parts.size() == 1 ? -2 : 0;
            for (var part : parts) {
                w = Math.max(w, part.getWidth(pre.getFont()));
                h += part.getHeight();
            }
            ModPortButton b = pending.button();
            int[] at = ModPortLayout.position(pending.keyboard(), width, height, pre.getX(), pre.getY(),
                w, h, b.x, b.y, b.getWidth(), b.getHeight());
            int x = at[0], y = at[1];
            float prior = itemRenderer.blitOffset;
            itemRenderer.blitOffset = 400.0F;
            try {
                pose.pushPose();
                try {
                    var color = net.minecraftforge.client.ForgeHooksClient.onRenderTooltipColor(
                        empty, pose, x, y, pre.getFont(), parts);
                    int a = color.getBackgroundStart(), z = color.getBackgroundEnd();
                    int t = color.getBorderStart(), u = color.getBorderEnd();
                    int left = x - 3, right = x + w + 3, top = y - 3, bottom = y + h + 3;
                    com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();
                    fillGradient(pose, left, top - 1, right, top, a, a, 400);
                    fillGradient(pose, left, bottom, right, bottom + 1, z, z, 400);
                    fillGradient(pose, left, top, right, bottom, a, z, 400);
                    fillGradient(pose, left - 1, top, left, bottom, a, z, 400);
                    fillGradient(pose, right, top, right + 1, bottom, a, z, 400);
                    fillGradient(pose, left, top + 1, left + 1, bottom - 1, t, u, 400);
                    fillGradient(pose, right - 1, top + 1, right, bottom - 1, t, u, 400);
                    fillGradient(pose, left, top, right, top + 1, t, t, 400);
                    fillGradient(pose, left, bottom - 1, right, bottom, u, u, 400);
                    var batch = net.minecraft.client.renderer.MultiBufferSource.immediate(
                        com.mojang.blaze3d.vertex.Tesselator.getInstance().getBuilder());
                    pose.translate(0.0, 0.0, 400.0);
                    int line = y;
                    for (int i = 0; i < parts.size(); i++) {
                        var part = parts.get(i);
                        part.renderText(pre.getFont(), x, line, pose.last().pose(), batch);
                        line += part.getHeight() + (i == 0 ? 2 : 0);
                    }
                    batch.endBatch();
                } finally {
                    pose.popPose();
                }
                int line = y;
                for (int i = 0; i < parts.size(); i++) {
                    var part = parts.get(i);
                    part.renderImage(pre.getFont(), x, line, pose, itemRenderer, 400);
                    line += part.getHeight() + (i == 0 ? 2 : 0);
                }
            } finally {
                itemRenderer.blitOffset = prior;
            }
        }
        """.trimIndent()
    }

    // Label and callback before the bounds, matching Button.builder(...).bounds(...).
    val plain = buttons("ModPortButton", "width, v", """
            // Native 200 x 20 widget texture, fixed height 20 and two 20px caps.
            // The centre is distributed exactly, not stretched or clipped.
            static void slices(int x, int y, int width, int v, Tile draw) {
                if (width == 200) {
                    draw.draw(x, y, 0, v, width, 20);
                    return;
                }
                draw.draw(x, y, 0, v, 20, 20);
                int interior = width - 40;
                int count = (interior + 159) / 160;
                int cursor = x + 20, tail = 0;
                for (int i = 0; i < count; i++) {
                    int span = interior / count;
                    tail += interior % count;
                    if (tail >= count) { ++span; tail -= count; }
                    draw.draw(cursor, y, 20 + (160 - span) / 2, v, span, 20);
                    cursor += span;
                }
                draw.draw(x + width - 20, y, 180, v, 20, 20);
            }""".removePrefix("\n"))

    val rows = buttons("Button", "width, height, v", rowSlices)

    private fun buttons(button: String, dimensions: String, slices: String) = """
        private $button modporterButton(Component label, Button.OnPress press,
                int x, int y, int width, int height) {
            return new ModPortButton(x, y, width, height, label, press);
        }

        private final class ModPortButton extends Button {
            private ModPortButton(int x, int y, int width, int height, Component label, Button.OnPress press) {
                super(x, y, width, height, label, press);
            }

            private void modporterFocus(boolean value) { setFocused(value); }

$drawBegin
                ModPortLayout.slices(x, y, $dimensions, (left, top, u, row, w, h) ->
                    blit(pose, left, top, u, row, w, h));
$drawLabel
            }
        }

        static final class ModPortLayout {
            private ModPortLayout() {}

            @FunctionalInterface interface Tile {
                void draw(int x, int y, int u, int v, int w, int h);
            }

$slices

$scroll

$navigation

        @Override public boolean keyPressed(int key, int scan, int modifiers) {
            if (key != 258 && (key < 262 || key > 265)) return super.keyPressed(key, scan, modifiers);
$keyboard
    """.trimIndent()
}
