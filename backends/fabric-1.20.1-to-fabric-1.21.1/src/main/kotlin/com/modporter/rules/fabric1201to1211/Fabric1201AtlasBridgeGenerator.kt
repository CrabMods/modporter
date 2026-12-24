package com.modporter.rules.fabric1201to1211

import java.awt.image.BufferedImage
import java.nio.file.Path
import java.util.jar.JarFile
import javax.imageio.ImageIO

/**
 * Computes exact 9x9 legacy `textures/gui/icons.png` -> 1.21.1 `hud` sprite mappings
 * (including any bijective RGB palette remaps) directly from the pinned source & target
 * client JARs in the SDK lock. Never copies or bundles vanilla PNG assets.
 */
internal object Fabric1201AtlasBridgeGenerator {
    data class CellMapping(
        val u: Int,
        val v: Int,
        val spriteName: String,
        val paletteBgrMap: Map<Int, Int>, // target BGR -> legacy source BGR (only changed colors)
    ) {
        val slot: Int get() = v * 256 + u
        val isExact: Boolean get() = paletteBgrMap.isEmpty()
    }

    data class GeneratedBridge(
        val bridgeClassFqn: String,
        val bridgeSimpleName: String,
        val bridgeRelPath: String,
        val bridgeSource: String,
        val accessorSimpleName: String,
        val accessorRelPath: String,
        val accessorSource: String,
    )

    private fun toBgr(rgb: Int): Int {
        val r = (rgb ushr 16) and 0xFF
        val g = (rgb ushr 8) and 0xFF
        val b = rgb and 0xFF
        return (b shl 16) or (g shl 8) or r
    }

    private fun readCellPixels(img: BufferedImage, u: Int, v: Int): IntArray {
        val pixels = IntArray(81)
        for (y in 0 until 9) {
            for (x in 0 until 9) {
                pixels[y * 9 + x] = img.getRGB(u + x, v + y)
            }
        }
        return pixels
    }

    private fun loadSpriteCells(targetClientJar: Path): Map<String, IntArray> {
        val sprites = linkedMapOf<String, IntArray>()
        JarFile(targetClientJar.toFile()).use { jf ->
            val entries = jf.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                val name = entry.name
                if (!name.startsWith("assets/minecraft/textures/gui/sprites/hud/") || !name.endsWith(".png")) continue
                val img = jf.getInputStream(entry).use { ImageIO.read(it) } ?: continue
                if (img.width == 9 && img.height == 9) {
                    val key = name
                        .removePrefix("assets/minecraft/textures/gui/sprites/")
                        .removeSuffix(".png")
                    sprites[key] = readCellPixels(img, 0, 0)
                }
            }
        }
        return sprites
    }

    fun computeMappings(sourceClientJar: Path, targetClientJar: Path): List<CellMapping> {
        val icons = JarFile(sourceClientJar.toFile()).use { jf ->
            val entry = jf.getJarEntry("assets/minecraft/textures/gui/icons.png")
                ?: error("Missing assets/minecraft/textures/gui/icons.png in source client JAR")
            jf.getInputStream(entry).use { ImageIO.read(it) }
                ?: error("Unable to decode icons.png")
        }
        val sprites = loadSpriteCells(targetClientJar).toSortedMap()
        val results = mutableListOf<CellMapping>()

        for (v in listOf(0, 27, 45)) {
            var u = 16
            while (u <= 133) {
                val cell = readCellPixels(icons, u, v)
                val nonEmpty = cell.any { (it ushr 24) != 0 }
                if (!nonEmpty) {
                    u += 9
                    continue
                }
                val exact = sprites.entries.firstOrNull { (_, s) -> s.contentEquals(cell) }
                if (exact != null) {
                    results.add(CellMapping(u, v, exact.key, emptyMap()))
                    u += 9
                    continue
                }
                var bestKey: String? = null
                var bestMap: Map<Int, Int>? = null
                for ((key, s) in sprites) {
                    val map = linkedMapOf<Int, Int>()
                    var ok = true
                    for (i in 0 until 81) {
                        val cp = cell[i]
                        val sp = s[i]
                        val ca = cp ushr 24
                        val sa = sp ushr 24
                        if (ca != sa) {
                            ok = false
                            break
                        }
                        if (ca == 0) continue
                        val cBgr = toBgr(cp)
                        val sBgr = toBgr(sp)
                        val existing = map[sBgr]
                        if (existing != null && existing != cBgr) {
                            ok = false
                            break
                        }
                        map[sBgr] = cBgr
                    }
                    if (!ok) continue
                    val delta = map.filter { (k, val_) -> k != val_ }
                    if (bestMap == null || delta.size < bestMap.size) {
                        bestKey = key
                        bestMap = delta
                    }
                }
                if (bestKey != null && bestMap != null) {
                    results.add(CellMapping(u, v, bestKey, bestMap))
                }
                u += 9
            }
        }
        return results
    }

    fun generate(
        basePackage: String,
        mixinPackage: String,
        namespace: String,
        sourceClientJar: Path,
        targetClientJar: Path,
    ): GeneratedBridge {
        val mappings = computeMappings(sourceClientJar, targetClientJar)
        val bridgePkg = "$basePackage.modporter_compat"
        val bridgeSimple = "LegacyHudAtlasBridge"
        val accessorSimple = "SpriteContentsImageAccessor"
        val accessorFqn = "$mixinPackage.$accessorSimple"

        val keyCases = mappings.joinToString("\n") { m ->
            "                case ${m.slot} -> \"${m.spriteName}\";"
        }
        val variantCases = mappings.filter { !it.isExact }.joinToString("\n") { m ->
            "                case ${m.slot} -> \"$namespace:modporter_hud_${m.u}_${m.v}\";"
        }
        val colorCases = mappings.filter { !it.isExact }.joinToString("\n") { m ->
            val inner = m.paletteBgrMap.entries.joinToString("\n") { (tBgr, sBgr) ->
                "                        case 0x${tBgr.toString(16).padStart(6, '0')} -> 0x${sBgr.toString(16).padStart(6, '0')};"
            }
            """                case ${m.slot} -> switch (bgr) {
$inner
                        default -> bgr;
                    };"""
        }
        val variantSlots = mappings.filter { !it.isExact }.joinToString(", ") { it.slot.toString() }
        val slotEntries = mappings.joinToString(",\n") { m -> "            key(${m.slot})" }

        val bridgeSource = """package $bridgePkg;

import com.mojang.serialization.MapCodec;
import java.util.Map;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.AtlasSourceTypeRegistry;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.texture.MissingSprite;
import net.minecraft.client.texture.SpriteContents;
import net.minecraft.client.texture.atlas.AtlasSource;
import net.minecraft.client.texture.atlas.AtlasSourceType;
import net.minecraft.resource.ResourceManager;
import net.minecraft.resource.ResourceType;
import net.minecraft.util.Identifier;

/** Generated migration bridge for legacy 9x9 HUD icon sheet draws; bundles no vanilla PNGs. */
public final class $bridgeSimple implements ClientModInitializer, SimpleSynchronousResourceReloadListener {
    private static final Identifier SHEET = Identifier.ofVanilla("textures/gui/icons.png");
    private static final Identifier GUI = Identifier.ofVanilla("textures/atlas/gui.png");

    private static boolean hasLegacySheet(Identifier id) {
        if (!SHEET.equals(id)) return true;
        var current = MinecraftClient.getInstance().getTextureManager().getOrDefault(id, null);
        return current != null && current != MissingSprite.getMissingSpriteTexture();
    }

    public static Identifier sheet(Identifier id) {
        return hasLegacySheet(id) ? id : GUI;
    }

    public static void draw(DrawContext context, Identifier id, int x, int y, int u, int v, int w, int h) {
        if (hasLegacySheet(id) || w != 9 || h != 9) {
            context.drawTexture(id, x, y, u, v, w, h);
            return;
        }
        context.drawGuiTexture(Slots.select(u, v, w, h, 256, 256), x, y, 0, w, h);
    }

    public static void draw(DrawContext context, Identifier id, int x, int y, int z,
                            float u, float v, int w, int h, int tw, int th) {
        if (hasLegacySheet(id) || w != 9 || h != 9) {
            context.drawTexture(id, x, y, z, u, v, w, h, tw, th);
            return;
        }
        context.drawGuiTexture(Slots.select(u, v, w, h, tw, th), x, y, z, w, h);
    }

    public static final class Palette {
        private Palette() {}

        static String source(int slot) {
            return switch (slot) {
$keyCases
                default -> throw new IllegalArgumentException("Unmapped legacy HUD cell " + slot);
            };
        }

        static int slot(float u, float v, int w, int h, int tw, int th) {
            if (u < 0 || u > 247 || v < 0 || v > 247 || u != (int) u || v != (int) v ||
                    w != 9 || h != 9 || tw != 256 || th != 256) {
                throw new IllegalArgumentException("Unsupported legacy HUD extent: " + u + "," + v + " " + w + "x" + h);
            }
            return (int) v * 256 + (int) u;
        }

        static String sprite(int slot) {
            return switch (slot) {
$variantCases
                default -> "minecraft:" + source(slot);
            };
        }

        static int translate(int slot, int abgr) {
            if ((abgr >>> 24) == 0) return abgr;
            int bgr = abgr & 0xffffff;
            return (abgr & 0xff000000) | switch (slot) {
$colorCases
                default -> bgr;
            };
        }
    }

    private static final class Slots {
        static final int[] VARIANTS = {$variantSlots};
        private static final Map<Integer, Identifier> IDS = Map.ofEntries(
$slotEntries
        );

        private static Map.Entry<Integer, Identifier> key(int slot) {
            return Map.entry(slot, Identifier.of(Palette.sprite(slot)));
        }

        static Identifier select(float u, float v, int w, int h, int tw, int th) {
            int slot = Palette.slot(u, v, w, h, tw, th);
            Identifier id = IDS.get(slot);
            if (id == null) throw new IllegalArgumentException("Unmapped HUD slot " + slot);
            return id;
        }
    }

    @Override
    public void onInitializeClient() {
        AtlasSourceTypeRegistry.register(getFabricId(), Source.TYPE);
        ResourceManagerHelper.get(ResourceType.CLIENT_RESOURCES).registerReloadListener(this);
    }

    @Override
    public Identifier getFabricId() {
        return Identifier.of("$namespace", "modporter_legacy_hud_atlas");
    }

    @Override
    public void reload(ResourceManager manager) {
        if (manager.getResource(SHEET).isPresent()) {
            MinecraftClient.getInstance().getTextureManager().getTexture(SHEET);
        }
    }

    private static final class Source implements AtlasSource {
        static final AtlasSourceType TYPE = new AtlasSourceType(MapCodec.unit(new Source()));

        @Override
        public AtlasSourceType getType() {
            return TYPE;
        }

        @Override
        public void load(ResourceManager manager, SpriteRegions regions) {
            for (int slot : Slots.VARIANTS) {
                Identifier path = Identifier.ofVanilla("textures/gui/sprites/" + Palette.source(slot) + ".png");
                Identifier out = Slots.IDS.get(slot);
                var selected = manager.getResource(path);
                if (selected.isEmpty()) continue;
                var resource = selected.get();
                regions.add(out, opener -> {
                    SpriteContents contents = opener.loadSprite(out, resource);
                    if (contents == null) return null;
                    try {
                        (($accessorFqn) (Object) contents).modporter${'$'}getImage()
                                .apply(abgr -> Palette.translate(slot, abgr));
                        return contents;
                    } catch (RuntimeException | Error failure) {
                        contents.close();
                        throw failure;
                    }
                });
            }
        }
    }
}
"""

        val accessorSource = """package $mixinPackage;

import net.minecraft.client.texture.NativeImage;
import net.minecraft.client.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SpriteContents.class)
public interface $accessorSimple {
    @Accessor("image")
    NativeImage modporter${'$'}getImage();
}
"""

        return GeneratedBridge(
            bridgeClassFqn = "$bridgePkg.$bridgeSimple",
            bridgeSimpleName = bridgeSimple,
            bridgeRelPath = bridgePkg.replace('.', '/') + "/$bridgeSimple.java",
            bridgeSource = bridgeSource,
            accessorSimpleName = accessorSimple,
            accessorRelPath = mixinPackage.replace('.', '/') + "/$accessorSimple.java",
            accessorSource = accessorSource,
        )
    }
}
