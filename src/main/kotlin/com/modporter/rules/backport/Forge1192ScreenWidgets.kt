package com.modporter.rules.backport

import com.github.javaparser.JavaParser
import com.github.javaparser.ParserConfiguration
import com.github.javaparser.ast.expr.MethodCallExpr
import com.github.javaparser.ast.expr.NameExpr
import com.modporter.core.pipeline.Change
import com.modporter.core.pipeline.Confidence
import com.modporter.core.pipeline.Pass
import com.modporter.core.pipeline.PassResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat
import kotlin.io.path.readText
import kotlin.io.path.writeText

/** Forge 1.19.2 uses PoseStack rendering and the native button tooltip callback. */
internal object Forge1192ScreenWidgets : Pass {
    override val name = "Forge 1.19.2 native screen widgets"
    override val order = 34

    private const val graphics = "net.minecraft.client.gui.GuiGraphics"
    private const val button = "net.minecraft.client.gui.components.Button"
    private const val tooltip = "net.minecraft.client.gui.components.Tooltip"
    private const val screen = "net.minecraft.client.gui.screens.Screen"
    private const val component = "net.minecraft.network.chat.Component"
    private const val pose = "com.mojang.blaze3d.vertex.PoseStack"

    private val builder = Regex(
        """Button\.builder\((\w+)\((\w+)\), (\w+) -> (\w+)\(\3, \2\)\)\s*""" +
            """\.pos\(((?:\w+\(\w+\)|\w+)), ((?:\w+\(\w+\)|\w+))\)\s*""" +
            """\.size\((\w+), (\w+)\)\s*\.tooltip\((\w+)\(\2\)\)\s*\.build\(\)"""
    )

    // An exact audited three-file component. The generic rule below handles a
    // different custom tooltip/button shape and must not guess these APIs.
    private data class HotBathUiSource(
        val relative: String, val before: String, val after: String, val splices: List<Pair<String, String>>,
    )
    private fun uiHash(text: String) =
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)))

    private val hotBathUi = listOf(
        HotBathUiSource("com/crabmod/hotbath/client/HotBathSettingsScreen.java",
            "7ac9551090c7452925d01ed8834fac4066cc2a6e7bbe6fe6f2f243b01a12e0e3",
            "fd6ae83c9b4ae8e75ffe15237a08248e76088dbbff363568028bb1a82ce7f3a0", listOf(
                listOf(
                    "import com.crabmod.hotbath.HotBathClientConfig;",
                    "import net.minecraft.client.gui.GuiGraphics;",
                    "import net.minecraft.client.gui.components.Button;",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "import com.crabmod.hotbath.HotBathClientConfig;",
                    "import com.mojang.blaze3d.vertex.PoseStack;",
                    "import net.minecraft.client.gui.components.Button;",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "    protected void init() {",
                    "        addRenderableWidget(Button.builder(label(\"dirt\", HotBathClientConfig.SHOW_DIRT.get()), button -> {",
                    "            HotBathClientConfig.SHOW_DIRT.set(!HotBathClientConfig.SHOW_DIRT.get());",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "    protected void init() {",
                    "        addRenderableWidget(new Button(width / 2 - 110, height / 2 - 24, 220, 20, label(\"dirt\", HotBathClientConfig.SHOW_DIRT.get()), button -> {",
                    "            HotBathClientConfig.SHOW_DIRT.set(!HotBathClientConfig.SHOW_DIRT.get());",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "            button.setMessage(label(\"dirt\", HotBathClientConfig.SHOW_DIRT.get()));",
                    "        }).bounds(width / 2 - 110, height / 2 - 24, 220, 20).build());",
                    "        addRenderableWidget(Button.builder(label(\"flies\", HotBathClientConfig.SHOW_FLIES.get()), button -> {",
                    "            HotBathClientConfig.SHOW_FLIES.set(!HotBathClientConfig.SHOW_FLIES.get());",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "            button.setMessage(label(\"dirt\", HotBathClientConfig.SHOW_DIRT.get()));",
                    "        }));",
                    "        addRenderableWidget(new Button(width / 2 - 110, height / 2 + 4, 220, 20, label(\"flies\", HotBathClientConfig.SHOW_FLIES.get()), button -> {",
                    "            HotBathClientConfig.SHOW_FLIES.set(!HotBathClientConfig.SHOW_FLIES.get());",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "            button.setMessage(label(\"flies\", HotBathClientConfig.SHOW_FLIES.get()));",
                    "        }).bounds(width / 2 - 110, height / 2 + 4, 220, 20).build());",
                    "        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose())",
                    "                .bounds(width / 2 - 110, height / 2 + 48, 220, 20).build());",
                    "    }",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "            button.setMessage(label(\"flies\", HotBathClientConfig.SHOW_FLIES.get()));",
                    "        }));",
                    "        addRenderableWidget(new Button(width / 2 - 110, height / 2 + 48, 220, 20, CommonComponents.GUI_DONE, button -> onClose()));",
                    "    }",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "    @Override",
                    "    public void render(GuiGraphics gui, int mouseX, int mouseY, float partialTick) {",
                    "        renderBackground(gui);",
                    "        super.render(gui, mouseX, mouseY, partialTick);",
                    "        gui.drawCenteredString(font, title, width / 2, height / 2 - 76, 0xFFFFFF);",
                    "        gui.drawCenteredString(font, Component.translatable(\"hotbath.settings.description\"),",
                    "                width / 2, height / 2 - 52, 0xAAAAAA);",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "    @Override",
                    "    public void render(PoseStack gui, int mouseX, int mouseY, float partialTick) {",
                    "        renderBackground(gui);",
                    "        super.render(gui, mouseX, mouseY, partialTick);",
                    "        drawCenteredString(gui, font, title, width / 2, height / 2 - 76, 0xFFFFFF);",
                    "        drawCenteredString(gui, font, Component.translatable(\"hotbath.settings.description\"),",
                    "                width / 2, height / 2 - 52, 0xAAAAAA);",
                ).joinToString("\n", postfix = "\n"),
            )),
        HotBathUiSource("com/crabmod/hotbath/compat/LSOClientHandler.java",
            "acbd19d91481481b4d95aac6468c27a27bfdc3921a0c160e10f54c029c666e1d",
            "4e2ee18c017b43e6e10aa31deb4071d6d11ac4e28147379fd03afc8e790b3e77", listOf(
                listOf(
                    "import net.minecraft.client.gui.Font;",
                    "import net.minecraft.client.gui.GuiGraphics;",
                    "import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "import net.minecraft.client.gui.Font;",
                    "import com.mojang.blaze3d.systems.RenderSystem;",
                    "import com.mojang.blaze3d.vertex.PoseStack;",
                    "import net.minecraft.client.gui.GuiComponent;",
                    "import net.minecraft.client.renderer.GameRenderer;",
                    "import net.minecraft.client.renderer.entity.ItemRenderer;",
                    "import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "        @Override",
                    "        public void renderImage(Font font, int x, int y, GuiGraphics gui) {",
                    "            // Calculate the rightmost position (LSO draws right-to-left)",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "        @Override",
                    "        public void renderImage(Font font, int x, int y, PoseStack gui, ItemRenderer itemRenderer, int z) {",
                    "            RenderSystem.setShader(GameRenderer::getPositionTexShader);",
                    "            RenderSystem.setShaderTexture(0, LSO_ICONS);",
                    "            // Calculate the rightmost position (LSO draws right-to-left)",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "                    // Full droplet",
                    "                    gui.blit(LSO_ICONS, drawX, top, xOffsetTexture, 0, THIRST_TEXTURE_WIDTH, THIRST_TEXTURE_HEIGHT, 256, 256);",
                    "                } else if (halfIcon == Math.abs(hydration)) {",
                    "                    // Half droplet (xOffset + 9)",
                    "                    gui.blit(LSO_ICONS, drawX, top, xOffsetTexture + THIRST_TEXTURE_WIDTH, 0, THIRST_TEXTURE_WIDTH, THIRST_TEXTURE_HEIGHT, 256, 256);",
                    "                }",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "                    // Full droplet",
                    "                    GuiComponent.blit(gui, drawX, top, z, xOffsetTexture, 0, THIRST_TEXTURE_WIDTH, THIRST_TEXTURE_HEIGHT, 256, 256);",
                    "                } else if (halfIcon == Math.abs(hydration)) {",
                    "                    // Half droplet (xOffset + 9)",
                    "                    GuiComponent.blit(gui, drawX, top, z, xOffsetTexture + THIRST_TEXTURE_WIDTH, 0, THIRST_TEXTURE_WIDTH, THIRST_TEXTURE_HEIGHT, 256, 256);",
                    "                }",
                ).joinToString("\n", postfix = "\n"),
            )),
        HotBathUiSource("com/crabmod/hotbath/compat/ToughAsNailsClientHandler.java",
            "a8ec7b8a374833f76f4374771b59d1cd4558de6eba9531ad3277ccd42e8388c6",
            "ced2edcac0a294ae06ecd3521bbbf4d3eec00319a40f662a99252410b9ffe43b", listOf(
                listOf(
                    "import net.minecraft.client.gui.Font;",
                    "import net.minecraft.client.gui.GuiGraphics;",
                    "import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "import net.minecraft.client.gui.Font;",
                    "import com.mojang.blaze3d.systems.RenderSystem;",
                    "import com.mojang.blaze3d.vertex.PoseStack;",
                    "import net.minecraft.client.gui.GuiComponent;",
                    "import net.minecraft.client.renderer.GameRenderer;",
                    "import net.minecraft.client.renderer.entity.ItemRenderer;",
                    "import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "        @Override",
                    "        public void renderImage(Font font, int x, int y, GuiGraphics gui) {",
                    "            gui.pose().pushPose();",
                    "",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "        @Override",
                    "        public void renderImage(Font font, int x, int y, PoseStack gui, ItemRenderer itemRenderer, int z) {",
                    "            RenderSystem.setShader(GameRenderer::getPositionTexShader);",
                    "            RenderSystem.setShaderTexture(0, TAN_ICONS);",
                    "            gui.pushPose();",
                    "",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "                // Draw background droplet outline",
                    "                gui.blit(TAN_ICONS, startX, startY, 9, 32, 9, 9, 256, 256);",
                    "",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "                // Draw background droplet outline",
                    "                GuiComponent.blit(gui, startX, startY, z, 9, 32, 9, 9, 256, 256);",
                    "",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "                    // Full droplet",
                    "                    gui.blit(TAN_ICONS, startX, startY, 4 * 9, 32, 9, 9, 256, 256);",
                    "                } else if (this.amount == dropletHalf) {",
                    "                    // Half droplet",
                    "                    gui.blit(TAN_ICONS, startX, startY, 9, 32 + 9, 9, 9, 256, 256);",
                    "                }",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "                    // Full droplet",
                    "                    GuiComponent.blit(gui, startX, startY, z, 4 * 9, 32, 9, 9, 256, 256);",
                    "                } else if (this.amount == dropletHalf) {",
                    "                    // Half droplet",
                    "                    GuiComponent.blit(gui, startX, startY, z, 9, 32 + 9, 9, 9, 256, 256);",
                    "                }",
                ).joinToString("\n", postfix = "\n"),
                listOf(
                    "",
                    "            gui.pose().popPose();",
                    "        }",
                ).joinToString("\n", postfix = "\n") to listOf(
                    "",
                    "            gui.popPose();",
                    "        }",
                ).joinToString("\n", postfix = "\n"),
            )),
    )

    override fun analyze(projectDir: Path) = run(projectDir, false)
    override fun apply(projectDir: Path) = run(projectDir, true)

    private fun run(projectDir: Path, write: Boolean): PassResult {
        val root = projectDir.resolve("src/main/java")
        val updates = linkedMapOf<Path,String>()
        if (!Files.isDirectory(root)) return PassResult(name, emptyList())
        val parser = JavaParser(ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17))
        val hotBathPaths = hotBathUi.associateBy { root.resolve(it.relative) }
        val presentUiPaths = hotBathPaths.keys.filter { Files.exists(it, LinkOption.NOFOLLOW_LINKS) }
        if (presentUiPaths.isNotEmpty()) {
            fun failUi(reason: String) = PassResult(name, emptyList(),
                errors = listOf("Unproved native HotBath screen/tooltip cohort ($reason)"))
            if (presentUiPaths.size != hotBathUi.size) return failUi("incomplete author file set")
            if (Files.isSymbolicLink(root)) return failUi("linked Java source root")
            for (path in presentUiPaths) {
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return failUi("linked or missing $path")
                var parent = path.parent
                while (parent != root) {
                    if (Files.isSymbolicLink(parent)) return failUi("linked parent $parent")
                    parent = parent.parent ?: return failUi("path outside Java source root")
                }
            }
            val textByPath = presentUiPaths.associateWith { it.readText() }
            val allBefore = textByPath.all { (path, body) -> hotBathPaths.getValue(path).before == uiHash(body) }
            val allAfter = textByPath.all { (path, body) -> hotBathPaths.getValue(path).after == uiHash(body) }
            if (!allBefore && !allAfter) return failUi("mixed or changed author source")
            if (allBefore) {
                for ((path, body) in textByPath) {
                    var after = body
                    val input = hotBathPaths.getValue(path)
                    for ((old, native) in input.splices) {
                        if (after.indexOf(old) == -1 || after.indexOf(old) != after.lastIndexOf(old)) {
                            return failUi("unmatched source span $path")
                        }
                        after = after.replace(old, native)
                    }
                    val parsed = parser.parse(after)
                    if (uiHash(after) != input.after || !parsed.isSuccessful || parsed.result.isEmpty) {
                        return failUi("unexpected native output $path")
                    }
                    updates[path] = after
                }
            }
        }
        Files.walk(root).use { paths ->
            for (p in paths.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) && it.toString().endsWith(".java") }.sorted().toList()) {
                if (p in hotBathPaths) continue
                val before = p.readText()
                if ("import $graphics;" !in before || "import $tooltip;" !in before) continue
                fun reject(why: String) = PassResult(name, emptyList(), errors = listOf("Unproved native screen adaptation ($why): $p"))
                val parsed = parser.parse(before)
                if (!parsed.isSuccessful || parsed.result.isEmpty) return reject("Java parse")
                val unit = parsed.result.get()
                fun owners(id: String) = unit.imports.filter { it.nameAsString.substringAfterLast('.') == id }
                val required = listOf(graphics,button,tooltip,screen,component)
                if (required.any { fq -> owners(fq.substringAfterLast('.')).singleOrNull()?.let {
                            it.nameAsString == fq && !it.isStatic && !it.isAsterisk } != true } ||
                    owners("PoseStack").isNotEmpty()) return reject("exact native owners")
                val type = unit.types.singleOrNull()?.takeIf { it.isClassOrInterfaceDeclaration }?.asClassOrInterfaceDeclaration()
                    ?: return reject("one top-level native screen")
                if (type.extendedTypes.singleOrNull()?.toString() != "Screen" ||
                    type.methods.any { it.nameAsString == "renderTooltip" })
                    return reject("unshadowed screen rendering")
                val render = type.getMethodsByName("render").singleOrNull() ?: return reject("one render callback")
                if (render.parameters.map { it.type.asString() } != listOf("GuiGraphics","int","int","float") ||
                    render.annotations.none { it.nameAsString == "Override" }) return reject("render signature")
                val g = render.parameters[0].nameAsString
                val statements = render.body.orElse(null)?.statements ?: return reject("concrete render body")
                if (statements.size != 3) return reject("three reviewed render calls")
                val calls = statements.map { it.takeIf { s -> s.isExpressionStmt }
                    ?.asExpressionStmt()?.expression?.takeIf { s -> s.isMethodCallExpr }?.asMethodCallExpr()
                    ?: return reject("statement is not a native render call") }
                if (calls[0].nameAsString != "renderBackground" || calls[0].scope.isPresent ||
                    calls[0].arguments.singleOrNull()?.toString() != g ||
                    calls[1].nameAsString != "drawCenteredString" || calls[1].scope.orElse(null)?.toString() != g ||
                    calls[1].arguments.size != 5 || calls[1].arguments.first().toString() != "font" ||
                    calls[2].nameAsString != "render" || calls[2].scope.orElse(null)?.toString() != "super" ||
                    calls[2].arguments.map { it.toString() } != render.parameters.map { it.nameAsString } ||
                    type.findAll(NameExpr::class.java).count { it.nameAsString == g } != 3)
                    return reject("lossless use of PoseStack")
                val match = builder.findAll(before).singleOrNull() ?: return reject("one proven builder chain")
                val (_, label, option, handler, onPress) = match.groupValues
                val (x, y, width, height, tip) = match.groupValues.drop(5)
                val widget = type.findAll(com.github.javaparser.ast.body.VariableDeclarator::class.java).singleOrNull {
                    it.type.asString() == "Button" && it.initializer.orElse(null)?.let { e ->
                        e.isMethodCallExpr && e.asMethodCallExpr().nameAsString == "build"
                    } == true
                } ?: return reject("one native button construction")
                val creator = widget.findAncestor(com.github.javaparser.ast.body.MethodDeclaration::class.java).orElse(null)
                    ?: return reject("widget local method")
                if (creator.parameters.count { it.nameAsString == option } != 1 ||
                    Regex("""\b$option\s*=""").containsMatchIn(creator.body.orElseThrow().toString()))
                    return reject("captured option is a stable local parameter")
                val callback = type.getMethodsByName(onPress).singleOrNull() ?: return reject("one native click action")
                val callbackParameters = callback.parameters.map { it.nameAsString }
                if (callback.parameters.size != 2 || callback.parameters[0].type.asString() != "Button")
                    return reject("native click preserves button and option")
                val nativeUpdate = callback.findAll(MethodCallExpr::class.java).singleOrNull { call ->
                    call.nameAsString == "setTooltip" && call.scope.orElse(null)?.toString() == callbackParameters[0] &&
                        call.arguments.singleOrNull()?.toString() == "$tip(${callbackParameters[1]})"
                } ?: return reject("one refresh of same bound tooltip")
                if (type.findAll(MethodCallExpr::class.java).count { it.nameAsString == "setTooltip" } != 1 ||
                    nativeUpdate.parentNode.orElse(null) !is com.github.javaparser.ast.stmt.ExpressionStmt)
                    return reject("standalone refresh")
                val helper = type.getMethodsByName(tip).singleOrNull() ?: return reject("one dynamic tooltip helper")
                val arg = helper.parameters.singleOrNull()?.nameAsString ?: return reject("one tooltip input")
                if (helper.type.asString() != "Tooltip" ||
                    helper.body.orElseThrow().statements.singleOrNull()?.toString()
                        != "return Tooltip.create(Component.translatable($arg.getDescTranslation()));" ||
                    before.contains("nativeTooltipNarration")) return reject("pure localized tooltip and unshadowed callback")
                var after = before
                fun one(a: String, b: String): Boolean {
                    if (after.indexOf(a) < 0 || after.indexOf(a) != after.lastIndexOf(a)) return false
                    after = after.replace(a,b)
                    return true
                }
                val nativeButton = """new Button($x, $y, $width, $height, $label($option), $handler -> $onPress($handler, $option),
                new Button.OnTooltip() {
                    @Override
                    public void onTooltip(Button nativeButton, PoseStack poseStack, int tooltipX, int tooltipY) {
                        renderTooltip(poseStack, $tip($option), tooltipX, tooltipY);
                    }
                    @Override
                    public void narrateTooltip(java.util.function.Consumer<Component> nativeTooltipNarration) {
                        nativeTooltipNarration.accept($tip($option));
                    }
                })"""
                if (!one("import $graphics;","import $pose;") || !one("import $tooltip;\n","") ||
                    !one("GuiGraphics $g","PoseStack $g") ||
                    !one("$g.drawCenteredString(","net.minecraft.client.gui.GuiComponent.drawCenteredString($g, ") ||
                    !one(match.value,nativeButton) ||
                    !one("        ${nativeUpdate};\n","") ||
                    !one("Tooltip $tip(","Component $tip(") ||
                    !one("return Tooltip.create(Component.translatable($arg.getDescTranslation()));",
                         "return Component.translatable($arg.getDescTranslation());") ||
                    Regex("""\b(GuiGraphics|Tooltip)\b""").containsMatchIn(after))
                    return reject("exact atomic native edit surface")
                val result = parser.parse(after)
                if (!result.isSuccessful || result.result.isEmpty) return reject("native generated Java parse")
                updates[p] = after
            }
        }
        if (write) updates.forEach { (p, updated) -> p.writeText(updated) }
        return PassResult(name, updates.keys.map {
            if (it in hotBathPaths) Change(it, 1, "Restore audited native HotBath screen/tooltip callback and rendering",
                "GuiGraphics / Button.Builder", "old Button constructor / PoseStack native callbacks",
                Confidence.HIGH, "forge1192-hotbath-native-ui-cohort")
            else Change(it,1,"Restore native 1.19.2 rendering and dynamic hover/narration",
                "GuiGraphics + Button.Builder","PoseStack + Button.OnTooltip",Confidence.HIGH,"forge1192-screen-widget")
        })
    }
}
