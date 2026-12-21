package com.modporter.rules.forge1122to1165

import com.github.javaparser.ast.CompilationUnit
import com.github.javaparser.ast.expr.MethodCallExpr
import java.nio.file.Path

/** A class literal at the registration site becomes a typed constructor reference.
 * Never resolve implementation classes at game startup by name. */
internal object Forge1122Dimensions {
    fun registrations(units: List<Pair<Path, CompilationUnit>>): Set<MethodCallExpr> =
        java.util.Collections.newSetFromMap(java.util.IdentityHashMap<MethodCallExpr, Boolean>()).also { found ->
            for ((_, unit) in units) {
                val imported = unit.imports.any { !it.isStatic && it.nameAsString == "net.minecraft.world.DimensionType" }
                if (!imported && unit.findAll(com.github.javaparser.ast.expr.NameExpr::class.java).none { it.nameAsString == "net" }) continue
                for (call in unit.findAll(MethodCallExpr::class.java)) {
                    val owner = call.scope.orElse(null)?.toString() ?: continue
                    if (owner != "net.minecraft.world.DimensionType" && !(imported && owner == "DimensionType")) continue
                    if (call.nameAsString == "register" && call.arguments.size == 5 && call.getArgument(3).isClassExpr &&
                        call.getArgument(3).asClassExpr().type.isClassOrInterfaceType) found.add(call)
                }
            }
        }

    fun render(pkg: String, modId: String): String {
        require(modId.matches(Regex("[a-z0-9_.-]+")))
        return """package $pkg;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.minecraft.util.RegistryKey;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.ChunkPos;
import net.minecraft.util.registry.Registry;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.DimensionType;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.chunk.Chunk;
import net.minecraft.world.chunk.IChunk;
import net.minecraft.world.gen.ChunkGenerator;
import net.minecraft.world.server.ServerWorld;
import net.minecraft.world.storage.DerivedWorldInfo;
import net.minecraftforge.common.MinecraftForge;
import $pkg.ModporterLegacyWorldCompat.WorldProvider;
import $pkg.ModporterLegacyWorldCompat.IChunkGenerator;

/** Source-owned dimension declarations and per-server provider instances. */
public final class ModporterDimensions {
    private ModporterDimensions() {}
    private static final String OWNER = "$modId";
    private static final Map<Integer, Type> TYPES = new ConcurrentHashMap<>();
    private static final Map<Integer, Binding> DIMENSIONS = new ConcurrentHashMap<>();
    private static final Map<RegistryKey<World>, Binding> KEYS = new ConcurrentHashMap<>();
    private static final Map<World, WorldProvider> PROVIDERS = new ConcurrentHashMap<>();
    private static final Set<RegistryKey<World>> CREATING = new HashSet<>();

    private static final class Type extends DimensionType {
        final int id;
        final String name, suffix;
        final Supplier<? extends WorldProvider> factory;
        final boolean keepLoaded;
        final MinecraftServer declarationServer;

        Type(String name, String suffix, int id, Supplier<? extends WorldProvider> factory,
             boolean keepLoaded, WorldProvider descriptor) {
            super(java.util.OptionalLong.empty(), descriptor.hasSkyLight(), descriptor.isNether(),
                descriptor.doesWaterVaporize(), descriptor.isSurfaceWorld(), descriptor.getMovementFactor(),
                false, descriptor.canRespawnHere(), false, true, false, 256,
                net.minecraft.world.biome.FuzzedBiomeMagnifier.INSTANCE,
                new ResourceLocation("minecraft", descriptor.isNether() ? "infiniburn_nether" : "infiniburn_overworld"),
                descriptor.isNether() ? DimensionType.THE_NETHER_ID : DimensionType.OVERWORLD_ID, 0.0f);
            this.id = id;
            this.name = name;
            this.suffix = suffix;
            this.factory = factory;
            this.keepLoaded = keepLoaded;
            this.declarationServer = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
        }
    }
    private static final class Binding {
        final int id;
        final Type type;
        final RegistryKey<World> key;
        final MinecraftServer registrationServer;
        Binding(int id, Type type) {
            this.id = id;
            this.type = type;
            this.registrationServer = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
            this.key = RegistryKey.getOrCreateKey(Registry.WORLD_KEY, new ResourceLocation(OWNER, "legacy/dim_" + id));
        }
    }
    private static boolean vanilla(int id) { return id == 0 || id == 1 || id == -1; }

    public static synchronized DimensionType declare(String name, String suffix, int id,
            Supplier<? extends WorldProvider> factory, boolean keepLoaded) {
        if (vanilla(id) || TYPES.containsKey(id)) throw new IllegalArgumentException("Duplicate legacy provider ID " + id);
        WorldProvider descriptor = factory.get();
        descriptor.setDimension(id);
        Type value = new Type(name, suffix, id, factory, keepLoaded, descriptor);
        TYPES.put(id, value);
        return value;
    }
    public static boolean registered(int id) { return vanilla(id) || DIMENSIONS.containsKey(id); }
    public static synchronized void register(int id, DimensionType type) {
        if (vanilla(id) || !(type instanceof Type) || TYPES.get(((Type) type).id) != type)
            throw new IllegalArgumentException("Invalid dimension binding " + id);
        Binding existing = DIMENSIONS.get(id);
        if (existing != null) {
            if (existing.type == type) return;
            throw new IllegalArgumentException("Duplicate legacy dimension ID " + id);
        }
        Binding b = new Binding(id, (Type) type);
        DIMENSIONS.put(id, b);
        KEYS.put(b.key, b);
    }
    public static synchronized void forgetType(int id) {
        Type type = TYPES.get(id);
        if (type == null) return;
        for (Binding b : DIMENSIONS.values()) if (b.type == type)
            throw new IllegalStateException("Provider " + id + " is still bound to " + b.id);
        TYPES.remove(id);
    }
    public static synchronized void unregister(int id) {
        Binding b = DIMENSIONS.get(id);
        if (b == null) return;
        MinecraftServer server = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
        if (server != null && server.getWorld(b.key) != null)
            throw new IllegalStateException("Cannot unregister loaded world " + b.key);
        DIMENSIONS.remove(id);
        KEYS.remove(b.key);
    }
    public static RegistryKey<World> key(int id) {
        Binding b = DIMENSIONS.get(id);
        if (b == null) throw new UnsupportedOperationException("Unmapped legacy dimension ID " + id);
        return b.key;
    }
    public static int id(RegistryKey<World> key) {
        Binding b = key == null ? null : KEYS.get(key);
        if (b == null) throw new UnsupportedOperationException("No legacy ID for world " + key);
        return b.id;
    }
    public static DimensionType type(int id) {
        Binding b = DIMENSIONS.get(id);
        return b == null ? null : b.type;
    }
    public static Integer typeId(DimensionType type) { return type instanceof Type ? ((Type)type).id : null; }
    public static WorldProvider provider(World world) { return world == null ? null : PROVIDERS.get(world); }
    public static java.util.Map<DimensionType, java.util.BitSet> registeredIds() {
        Map<DimensionType, java.util.BitSet> result = new IdentityHashMap<>();
        for (Binding b : DIMENSIONS.values()) {
            if (b.id >= 0) result.computeIfAbsent(b.type, t -> new java.util.BitSet()).set(b.id);
        }
        return result;
    }

    public static ServerWorld loaded(MinecraftServer server, int id) {
        Binding b = DIMENSIONS.get(id);
        if (b == null) return null;
        ServerWorld result = server.getWorld(b.key);
        if (result != null && !PROVIDERS.containsKey(result)) throw new IllegalStateException("World key collision " + b.key);
        return result;
    }

    public static ServerWorld open(MinecraftServer server, int id) {
        RegistryKey<World> key = ModporterLegacyWorldCompat.dimensionKey(id);
        ServerWorld existing = server.getWorld(key);
        if (vanilla(id)) return existing;
        if (existing != null) {
            if (!PROVIDERS.containsKey(existing)) throw new IllegalStateException("World key collision " + key);
            return existing;
        }
        if (!server.isOnExecutionThread()) throw new IllegalStateException("Dimension creation requires server thread " + key);
        Binding b = Objects.requireNonNull(DIMENSIONS.get(id));
        if (!CREATING.add(key)) throw new IllegalStateException("Recursive dimension initialization " + key);
        ServerWorld created = null;
        try {
            WorldProvider provider = b.type.factory.get();
            provider.setDimension(id);
            ServerWorld primary = server.func_241755_D_();
            Registry<Biome> registry = primary.func_241828_r().getRegistry(Registry.BIOME_KEY);
            Terrain terrain = new Terrain(provider, registry, primary.getSeed());
            net.minecraft.world.storage.IServerConfiguration config = server.getServerConfiguration();
            net.minecraft.world.storage.SaveFormat.LevelSave save = server.anvilConverterForAnvilFile;
            java.io.File folder = save.getDimensionFolder(key);
            java.nio.file.Path root = save.getWorldDir().toAbsolutePath().normalize();
            java.nio.file.Path expected = root.resolve("dimensions").resolve(OWNER).resolve(key.getLocation().getPath());
            if (!folder.toPath().toAbsolutePath().normalize().equals(expected))
                throw new IllegalStateException("Unexpected dimension folder " + folder);
            for (java.nio.file.Path cursor = expected; !cursor.equals(root); cursor = cursor.getParent())
                if (java.nio.file.Files.isSymbolicLink(cursor)) throw new IllegalStateException("Linked dimension folder " + cursor);
            created = new ServerWorld(server, net.minecraft.util.Util.getServerExecutor(), save,
                new DerivedWorldInfo(config, config.getServerWorldInfo()), key, b.type,
                new net.minecraft.world.chunk.listener.IChunkStatusListener() {
                    public void start(ChunkPos pos) {}
                    public void statusChanged(ChunkPos pos, net.minecraft.world.chunk.ChunkStatus status) {}
                    public void stop() {}
                }, terrain, primary.isDebug(), net.minecraft.world.biome.BiomeManager.getHashedSeed(primary.getSeed()),
                Collections.emptyList(), false) {
                // MinecraftServer resets disableLevelSaving during shutdown. A provider
                // that has explicitly disabled saving must keep that decision on flush.
                @Override public boolean isSaveDisabled() {
                    return !terrain.persistent || super.isSaveDisabled();
                }
                @Override public void save(net.minecraft.util.IProgressUpdate progress, boolean flush, boolean skip) {
                    super.save(progress, flush, skip || !terrain.persistent);
                }
            };
            PROVIDERS.put(created, provider);
            provider.setWorld(created);
            provider.init();
            provider.generateLightBrightnessTable();
            provider.calculateInitialWeather();
            terrain.bind(created);
            if (server.forgeGetWorldMap().putIfAbsent(key, created) != null) throw new IllegalStateException("Duplicate world " + key);
            server.markWorldsDirty();
            MinecraftForge.EVENT_BUS.post(new net.minecraftforge.event.world.WorldEvent.Load(created));
            org.apache.logging.log4j.LogManager.getLogger().info("Opened legacy dimension {} as {} with provider {}", id, key.getLocation(), provider.getClass().getName());
            return created;
        } catch (RuntimeException | Error failure) {
            if (created != null) {
                if (server.forgeGetWorldMap().remove(key, created)) server.markWorldsDirty();
                PROVIDERS.remove(created);
                ModporterLegacyWorldCompat.forgetChunkProvider(created);
                try { created.close(); } catch (java.io.IOException close) { failure.addSuppressed(close); }
            }
            throw failure;
        } finally { CREATING.remove(key); }
    }

    public static void unload(int id) {
        Binding binding = DIMENSIONS.get(id);
        if (binding == null) return;
        MinecraftServer server = net.minecraftforge.fml.server.ServerLifecycleHooks.getCurrentServer();
        if (server == null) return;
        if (!server.isOnExecutionThread()) throw new IllegalStateException("World unload requires the server thread");
        ServerWorld world = server.getWorld(binding.key);
        if (world == null) return;
        if (binding.type.keepLoaded && server.isServerRunning()) return;
        if (!PROVIDERS.containsKey(world) || !world.getPlayers().isEmpty()) throw new IllegalStateException("World in use " + binding.key);
        if (!world.disableLevelSaving) world.save(null, true, false);
        if (!server.forgeGetWorldMap().remove(binding.key, world)) throw new IllegalStateException("Lost world ownership");
        server.markWorldsDirty();
        try { MinecraftForge.EVENT_BUS.post(new net.minecraftforge.event.world.WorldEvent.Unload(world)); }
        finally {
            PROVIDERS.remove(world);
            ModporterLegacyWorldCompat.forgetChunkProvider(world);
            try { world.close(); } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        }
    }

    private static final class SourceBiomes extends net.minecraft.world.biome.provider.BiomeProvider {
        private final WorldProvider owner;
        SourceBiomes(WorldProvider owner, Registry<Biome> registry) {
            super(registry.stream().collect(java.util.stream.Collectors.toList()));
            this.owner = owner;
        }
        @Override public Biome getNoiseBiome(int x, int y, int z) {
            return Objects.requireNonNull(owner.getBiomeForCoords(new BlockPos(x << 2, y << 2, z << 2)), "Provider returned no biome");
        }
        @Override public SourceBiomes getBiomeProvider(long seed) { return this; }
        @Override protected com.mojang.serialization.Codec<? extends net.minecraft.world.biome.provider.BiomeProvider> getBiomeProviderCodec() {
            throw new UnsupportedOperationException("Legacy biome providers are bound by their registration at server startup");
        }
    }

    private static final class Terrain extends ChunkGenerator {
        private final WorldProvider owner;
        private final long seed;
        private final Set<Long> pending = ConcurrentHashMap.newKeySet();
        private volatile IChunkGenerator source;
        private volatile boolean persistent = true;
        private ServerWorld world;

        Terrain(WorldProvider owner, Registry<Biome> registry, long seed) {
            super(new SourceBiomes(owner, registry), new net.minecraft.world.gen.settings.DimensionStructuresSettings(false));
            this.owner = owner;
            this.seed = seed;
        }
        void bind(ServerWorld world) {
            this.world = world;
            Object custom = ModporterLegacyWorldCompat.customChunkProvider(world);
            if (custom instanceof ModporterLegacyWorldCompat.ChunkProviderServer) {
                ModporterLegacyWorldCompat.ChunkProviderServer provider = (ModporterLegacyWorldCompat.ChunkProviderServer) custom;
                persistent = provider.canSave();
                world.disableLevelSaving = !persistent;
                source = Objects.requireNonNull(provider.getChunkGenerator(), "Missing custom chunk generator");
            } else {
                source = Objects.requireNonNull(owner.createChunkGenerator(), "Missing provider chunk generator");
            }
        }
        @Override public ChunkGenerator func_230349_a_(long value) {
            if (seed != value) throw new IllegalArgumentException("Cannot reseed live provider");
            return this;
        }
        @Override protected com.mojang.serialization.Codec<? extends ChunkGenerator> func_230347_a_() {
            throw new UnsupportedOperationException("Runtime generators are reconstructed by their registered providers");
        }
        private synchronized Chunk generate(int x, int z) {
            Chunk chunk = Objects.requireNonNull(source.generateChunk(x, z), "Missing generated chunk");
            if (chunk.getWorld() != world) throw new IllegalStateException("Chunk generated in wrong dimension");
            return chunk;
        }
        @Override public void func_230352_b_(net.minecraft.world.IWorld region,
                net.minecraft.world.gen.feature.structure.StructureManager manager, IChunk target) {
            ChunkPos pos = target.getPos();
            Chunk generated = generate(pos.x, pos.z);
            net.minecraft.world.chunk.ChunkSection[] sections = generated.getSections();
            BlockPos.Mutable cursor = new BlockPos.Mutable();
            for (int i = 0; i < sections.length; i++) {
                net.minecraft.world.chunk.ChunkSection section = sections[i];
                if (section == null || section.isEmpty()) continue;
                for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                    net.minecraft.block.BlockState state = section.getBlockState(x, y, z);
                    if (!state.isAir()) target.setBlockState(cursor.setPos((pos.x << 4) + x, (i << 4) + y, (pos.z << 4) + z), state, false);
                }
            }
        }
        // The source generator owns surface and carving passes. Decoration uses a full
        // ServerWorld, so it must run after the feature-stage region has become live.
        // Legacy generateChunk and populate already run their structure and feature passes.
        @Override public void func_242707_a(net.minecraft.util.registry.DynamicRegistries registries,
                net.minecraft.world.gen.feature.structure.StructureManager manager, IChunk chunk,
                net.minecraft.world.gen.feature.template.TemplateManager templates, long seed) {}
        @Override public void generateSurface(net.minecraft.world.gen.WorldGenRegion region, IChunk chunk) {}
        @Override public void func_230350_a_(long seed, net.minecraft.world.biome.BiomeManager biomes, IChunk chunk,
                net.minecraft.world.gen.GenerationStage.Carving stage) {}
        @Override public void func_230351_a_(net.minecraft.world.gen.WorldGenRegion region,
                net.minecraft.world.gen.feature.structure.StructureManager manager) {
            pending.add(ChunkPos.asLong(region.getMainChunkX(), region.getMainChunkZ()));
        }
        void populate(Chunk chunk) {
            ChunkPos pos = chunk.getPos();
            if (!pending.remove(pos.asLong())) return;
            source.populate(pos.x, pos.z);
            org.apache.logging.log4j.LogManager.getLogger().info("Populated legacy chunk {} in {}", pos, world.getDimensionKey().getLocation());
        }
        @Override public int getHeight(int x, int z, net.minecraft.world.gen.Heightmap.Type heightmap) {
            // Legacy chunks need not have worldgen heightmaps. Sample their actual
            // column with the requested native height predicate, including fluids.
            Chunk chunk = generate(x >> 4, z >> 4);
            net.minecraft.world.chunk.ChunkSection[] sections = chunk.getSections();
            for (int section = sections.length - 1; section >= 0; section--) {
                if (sections[section] == null || sections[section].isEmpty()) continue;
                for (int y = 15; y >= 0; y--) {
                    if (heightmap.getHeightLimitPredicate().test(sections[section].getBlockState(x & 15, y, z & 15)))
                        return (section << 4) + y + 1;
                }
            }
            return 0;
        }
        @Override public net.minecraft.world.IBlockReader func_230348_a_(int x, int z) {
            return generate(x >> 4, z >> 4);
        }
    }

    static {
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.fml.event.server.FMLServerStoppedEvent event) -> {
            MinecraftServer server = event.getServer();
            // A second integrated save in the same JVM must not inherit the first save's IDs.
            synchronized (ModporterDimensions.class) {
                for (World world : new ArrayList<>(PROVIDERS.keySet())) {
                    if (world instanceof ServerWorld && ((ServerWorld)world).getServer() == server) {
                        PROVIDERS.remove(world);
                        ModporterLegacyWorldCompat.forgetChunkProvider(world);
                    }
                }
                for (Binding b : new ArrayList<>(DIMENSIONS.values())) {
                    if (b.registrationServer == server || b.type.declarationServer == server) {
                        DIMENSIONS.remove(b.id, b);
                        KEYS.remove(b.key, b);
                    }
                }
                TYPES.values().removeIf(type -> type.declarationServer == server);
            }
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.world.ChunkEvent.Load event) -> {
            if (!(event.getWorld() instanceof ServerWorld) || !(event.getChunk() instanceof Chunk)) return;
            ServerWorld world = (ServerWorld) event.getWorld();
            if (!PROVIDERS.containsKey(world)) return;
            ChunkGenerator gen = world.getChunkProvider().getChunkGenerator();
            if (gen instanceof Terrain) {
                Chunk chunk = (Chunk) event.getChunk();
                world.getServer().enqueue(new net.minecraft.util.concurrent.TickDelayedTask(world.getServer().getTickCounter(), () -> {
                    if (PROVIDERS.containsKey(world)) ((Terrain)gen).populate(chunk);
                }));
            }
        });
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.world.WorldEvent.Unload event) -> {
            if (event.getWorld() instanceof ServerWorld) {
                ServerWorld world = (ServerWorld)event.getWorld();
                if (PROVIDERS.containsKey(world)) world.getServer().enqueue(new net.minecraft.util.concurrent.TickDelayedTask(world.getServer().getTickCounter(), () -> { PROVIDERS.remove(world); ModporterLegacyWorldCompat.forgetChunkProvider(world); }));
            }
        });
    }
}
"""
    }
}
