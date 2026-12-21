package com.modporter.rules.forge1122to1165

/** Resources created by a legacy pre-stitch callback must be available before the atlas
 * looks up PNGs. Keep the game's own pack ordering and the mod's loader and pixel data. */
internal fun forge1165SpritePack(namespace: String): String {
    require(namespace.matches(Regex("[a-z0-9_.-]+")))
    return """
    public interface LegacyEffectIcon {
        ResourceLocation modporterEffectIcon();
    }

    public static abstract class IndexedEffect extends net.minecraft.potion.Effect implements LegacyEffectIcon {
        public IndexedEffect(net.minecraft.potion.EffectType type, int color) { super(type, color); }
        public abstract int modporterEffectSlot();
    }

    private static final class SpritePack implements net.minecraft.resources.IResourcePack {
        private static final String OWNER = "$namespace";
        private static final String NAME = "modporter_sprites_" + OWNER;
        private static final net.minecraft.resources.ResourcePackType CLIENT =
            net.minecraft.resources.ResourcePackType.CLIENT_RESOURCES;
        private static final java.util.Map<ResourceLocation, byte[]> DATA = new java.util.concurrent.ConcurrentHashMap<>();
        private static final java.util.Map<ResourceLocation, IModel> MODELS = new java.util.concurrent.ConcurrentHashMap<>();

        private static final java.util.Map<ResourceLocation, java.util.function.Supplier<java.awt.image.BufferedImage>> LAYERS =
            new java.util.concurrent.ConcurrentHashMap<>();
        static void registerLayer(ResourceLocation id, java.util.function.Supplier<java.awt.image.BufferedImage> supplier) {
            String path = id.getPath();
            if (!id.getNamespace().equals(OWNER) && !id.getNamespace().equals("minecraft")) return;
            if (!path.startsWith("textures/entity/banner/") && !path.startsWith("textures/entity/shield/")) return;
            String file = path.substring(path.lastIndexOf('/') + 1);
            if (id.getNamespace().equals("minecraft") && !file.startsWith(OWNER + "_")) return;
            LAYERS.put(id, java.util.Objects.requireNonNull(supplier));
        }
        static byte[] png(java.awt.image.BufferedImage image) {
            java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
            try {
                if (!javax.imageio.ImageIO.write(image, "png", bytes)) throw new java.io.IOException("Missing PNG writer");
            } catch (java.io.IOException ex) { throw new java.io.UncheckedIOException(ex); }
            return bytes.toByteArray();
        }
        static void renderLayers(String kind) {
            String prefix = "textures/entity/" + kind + "/";
            int count = 0;
            for (ResourceLocation id : LAYERS.keySet()) {
                if (!id.getPath().startsWith(prefix)) continue;
                DATA.remove(id);
                java.awt.image.BufferedImage image = LAYERS.get(id).get();
                if (image == null) throw new IllegalStateException("Empty registered " + kind + " image " + id);
                DATA.put(id, png(image));
                count++;
            }
            if (count > 0) org.apache.logging.log4j.LogManager.getLogger().info("Rendered {} {} layers for {}", count, kind, OWNER);
        }
        static void install() {
            Minecraft.getInstance().getResourcePackList().addPackFinder((consumer, factory) -> {
                net.minecraft.util.text.StringTextComponent title = new net.minecraft.util.text.StringTextComponent(NAME);
                consumer.accept(new net.minecraft.resources.ResourcePackInfo(NAME, true, SpritePack::new, title, title,
                    net.minecraft.resources.PackCompatibility.COMPATIBLE,
                    net.minecraft.resources.ResourcePackInfo.Priority.BOTTOM, true,
                    net.minecraft.resources.IPackNameDecorator.BUILTIN, true));
            });
        }
        public String getName() { return NAME; }
        public void close() {}
        public java.util.Set<String> getResourceNamespaces(net.minecraft.resources.ResourcePackType type) {
            return type == CLIENT ? new java.util.HashSet<>(java.util.Arrays.asList(OWNER, "minecraft")) : Collections.emptySet();
        }
        public <T> T getMetadata(net.minecraft.resources.data.IMetadataSectionSerializer<T> serializer) { return null; }
        public java.io.InputStream getRootResourceStream(String file) throws java.io.IOException {
            throw new java.io.FileNotFoundException(file);
        }
        public boolean resourceExists(net.minecraft.resources.ResourcePackType type, ResourceLocation id) {
            return type == CLIENT && DATA.containsKey(id);
        }
        public java.io.InputStream getResourceStream(net.minecraft.resources.ResourcePackType type, ResourceLocation id) throws java.io.IOException {
            byte[] bytes = type == CLIENT ? DATA.get(id) : null;
            if (bytes == null) throw new java.io.FileNotFoundException(id.toString());
            return new java.io.ByteArrayInputStream(bytes);
        }
        public Collection<ResourceLocation> getAllResourceLocations(net.minecraft.resources.ResourcePackType type,
                String ns, String path, int depth, java.util.function.Predicate<String> filter) {
            java.util.List<ResourceLocation> result = new java.util.ArrayList<>();
            if (type != CLIENT || !(OWNER.equals(ns) || "minecraft".equals(ns))) return result;
            String prefix = path.isEmpty() ? "" : path + "/";
            for (ResourceLocation id : DATA.keySet()) {
                if (!id.getNamespace().equals(ns) || !id.getPath().startsWith(prefix)) continue;
                String rel = id.getPath().substring(prefix.length());
                if (rel.chars().filter(c -> c == '/').count() < depth &&
                    filter.test(rel.substring(rel.lastIndexOf('/') + 1))) result.add(id);
            }
            return result;
        }

        static void effectIcons() {
            DATA.keySet().removeIf(id -> id.getPath().startsWith("textures/mob_effect/"));
            IResourceManager manager = Minecraft.getInstance().getResourceManager();
            for (net.minecraft.potion.Effect effect : net.minecraftforge.registries.ForgeRegistries.POTIONS.getValues()) {
                if (!(effect instanceof LegacyEffectIcon)) continue;
                ResourceLocation name = effect.getRegistryName();
                if (name == null || !OWNER.equals(name.getNamespace())) continue;
                ResourceLocation source = ((LegacyEffectIcon) effect).modporterEffectIcon();
                ResourceLocation dest = new ResourceLocation(OWNER, "textures/mob_effect/" + name.getPath() + ".png");
                if (source == null || !source.getPath().startsWith("textures/") ||
                    !source.getPath().endsWith(".png") || manager.hasResource(dest)) continue;
                try (net.minecraft.resources.IResource file = manager.getResource(source);
                     java.io.InputStream in = file.getInputStream()) {
                    if (effect instanceof IndexedEffect) {
                        int slot = ((IndexedEffect)effect).modporterEffectSlot();
                        java.awt.image.BufferedImage sheet = javax.imageio.ImageIO.read(in);
                        if (sheet == null || sheet.getWidth() != sheet.getHeight() || sheet.getWidth() % 256 != 0 || slot < 0 || slot >= 24)
                            throw new IllegalStateException("Invalid inventory status sheet " + source + " at " + slot);
                        int scale = sheet.getWidth() / 256;
                        DATA.put(dest, png(sheet.getSubimage(18 * (slot % 8) * scale,
                            (198 + 18 * (slot / 8)) * scale, 18 * scale, 18 * scale)));
                    } else {
                        DATA.put(dest, org.apache.commons.io.IOUtils.toByteArray(in));
                    }
                } catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
            }
        }

        static IModel readModel(ResourceLocation id) {
            return MODELS.computeIfAbsent(id, key -> {
                ResourceLocation path = new ResourceLocation(key.getNamespace(), "models/" + key.getPath() + ".json");
                IResourceManager manager = Minecraft.getInstance().getResourceManager();
                if (!manager.hasResource(path)) return ModelLoaderRegistry.getMissingModel();
                java.util.Set<ResourceLocation> textures = new java.util.LinkedHashSet<>();
                java.util.Set<ResourceLocation> parents = new java.util.LinkedHashSet<>();
                try (net.minecraft.resources.IResource file = manager.getResource(path);
                     java.io.Reader reader = new java.io.InputStreamReader(file.getInputStream(), java.nio.charset.StandardCharsets.UTF_8)) {
                    com.google.gson.JsonObject obj = new com.google.gson.JsonParser().parse(reader).getAsJsonObject();
                    if (obj.has("textures") && obj.get("textures").isJsonObject()) {
                        for (java.util.Map.Entry<String, com.google.gson.JsonElement> e : obj.getAsJsonObject("textures").entrySet()) {
                            if (!e.getValue().isJsonPrimitive()) continue;
                            String ref = e.getValue().getAsString();
                            if (ref.startsWith("#")) continue;
                            ResourceLocation sprite = ResourceLocation.tryCreate(ref);
                            if (sprite != null) textures.add(normalizeSpriteLocation(sprite));
                        }
                    }
                    // Item predicates select companion models such as damaged or charged tools.
                    // These edges belong to the source model, even when there is no parent.
                    if (obj.has("overrides") && obj.get("overrides").isJsonArray()) {
                        for (com.google.gson.JsonElement override : obj.getAsJsonArray("overrides")) {
                            if (!override.isJsonObject()) continue;
                            com.google.gson.JsonElement ref = override.getAsJsonObject().get("model");
                            if (ref == null || !ref.isJsonPrimitive()) continue;
                            ResourceLocation variant = ResourceLocation.tryCreate(ref.getAsString());
                            if (variant != null && !variant.equals(key)) parents.add(variant);
                        }
                    }
                    if (obj.has("parent") && obj.get("parent").isJsonPrimitive()) {
                        ResourceLocation parent = ResourceLocation.tryCreate(obj.get("parent").getAsString());
                        if (parent != null) parents.add(parent);
                    }
                } catch (java.io.IOException ex) { throw new java.io.UncheckedIOException(ex); }
                return new IModel() {
                    public Collection<ResourceLocation> getTextures() { return Collections.unmodifiableSet(textures); }
                    public Collection<ResourceLocation> getDependencies() { return Collections.unmodifiableSet(parents); }
                    public IBakedModel bake(IModelState state, VertexFormat format, Function<ResourceLocation, TextureAtlasSprite> getter) {
                        return Minecraft.getInstance().getModelManager().getModel(key);
                    }
                };
            });
        }

        static void register(String key, LegacyTextureAtlasSprite sprite) {
            ResourceLocation id = normalizeSpriteLocation(new ResourceLocation(key));
            if (!OWNER.equals(id.getNamespace()) || !id.equals(normalizeSpriteLocation(sprite.getName())))
                throw new IllegalArgumentException("Conflicting sprite ownership: " + key);
            IResourceManager manager = Minecraft.getInstance().getResourceManager();
            if (!sprite.hasCustomLoader(manager, id)) return;
            if (sprite.load(manager, id, defaultTextureGetter()))
                throw new IllegalStateException("Custom sprite loader refused " + id);
            int width = sprite.getWidth(), height = sprite.getHeight(), count = sprite.framesTextureData.size();
            if (width <= 0 || height <= 0 || count == 0)
                throw new IllegalStateException("No sprite frames for " + id);
            java.awt.image.BufferedImage image = new java.awt.image.BufferedImage(width,
                Math.multiplyExact(height, count), java.awt.image.BufferedImage.TYPE_INT_ARGB);
            for (int i = 0; i < count; i++) {
                int[][] frame = sprite.framesTextureData.get(i);
                if (frame == null || frame.length == 0 || frame[0] == null || frame[0].length != width * height)
                    throw new IllegalStateException("Invalid level zero for " + id + " frame " + i);
                image.setRGB(0, i * height, width, height, frame[0], 0, width);
            }
            String path = "textures/" + id.getPath() + ".png";
            if (count > 1) {
                net.minecraft.client.resources.data.AnimationMetadataSection meta = sprite.modporterAnimation();
                if (meta == null) throw new IllegalStateException("No animation timing for " + id);
                com.google.gson.JsonObject section = new com.google.gson.JsonObject();
                section.addProperty("frametime", meta.getFrameTime());
                section.addProperty("interpolate", meta.isInterpolate());
                section.addProperty("width", width);
                section.addProperty("height", height);
                com.google.gson.JsonArray frames = new com.google.gson.JsonArray();
                for (int i = 0; i < meta.getFrameCount(); i++) {
                    com.google.gson.JsonObject frame = new com.google.gson.JsonObject();
                    frame.addProperty("index", meta.getFrameIndex(i));
                    frame.addProperty("time", meta.getFrameTimeSingle(i));
                    frames.add(frame);
                }
                if (frames.size() > 0) section.add("frames", frames);
                com.google.gson.JsonObject root = new com.google.gson.JsonObject();
                root.add("animation", section);
                DATA.put(new ResourceLocation(OWNER, path + ".mcmeta"), root.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            DATA.put(new ResourceLocation(OWNER, path), png(image));
        }
    }
"""
}
