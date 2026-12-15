package com.modporter.validation.forge1122;import com.google.gson.Gson;import java.io.File;import java.nio.charset.StandardCharsets;import java.nio.file.Files;import java.security.MessageDigest;import java.util.ArrayList;import java.util.Base64;import java.util.Collections;import java.util.List;import java.util.Map;import java.util.Objects;import java.util.Set;import java.util.TreeMap;import java.util.TreeSet;import net.minecraft.block.Block;import net.minecraft.block.state.IBlockState;import net.minecraft.entity.EntityLivingBase;import net.minecraft.entity.player.EntityPlayerMP;import net.minecraft.init.Blocks;import net.minecraft.item.Item;import net.minecraft.item.ItemBlock;import net.minecraft.item.ItemStack;import net.minecraft.nbt.JsonToNBT;import net.minecraft.nbt.NBTException;import net.minecraft.nbt.NBTTagCompound;import net.minecraft.util.EnumFacing;import net.minecraft.util.EnumHand;import net.minecraft.util.ResourceLocation;import net.minecraft.util.math.BlockPos;import net.minecraft.world.WorldServer;import net.minecraftforge.event.entity.player.PlayerInteractEvent;import net.minecraftforge.event.world.BlockEvent;import net.minecraftforge.fml.common.Loader;import net.minecraftforge.fml.common.ModContainer;import net.minecraftforge.fml.common.eventhandler.EventPriority;import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;import net.minecraftforge.fml.common.registry.EntityEntry;import net.minecraftforge.fml.common.registry.ForgeRegistries;/** Test-only binding shared by the dedicated control and native client. No target classes or private field access. */public final class LiveContent {    static final Gson JSON = new Gson();    final String namespace;    final String sha;    final String nonce;    final Map<String,Item> items = new TreeMap<>();    final Map<String,EntityEntry> creatures = new TreeMap<>();    final Map<String,List<String>> registry = new TreeMap<>();    final List<String> blocks = new ArrayList<>();    final List<String> others = new ArrayList<>();    final String worldName;    static void require(boolean valid, String reason) {        if (!valid) throw new IllegalStateException(reason);    }    static String hash(File source) throws Exception {        require(source.isFile() && source.getName().endsWith(".jar"), "Not a loaded jar");        MessageDigest hash = MessageDigest.getInstance("SHA-256");        try (java.io.InputStream stream = Files.newInputStream(source.toPath())) {            byte[] buffer = new byte[32768];            for (int n; (n = stream.read(buffer)) != -1;) hash.update(buffer, 0, n);        }        StringBuilder result = new StringBuilder();        for (byte b : hash.digest()) result.append(String.format(java.util.Locale.ROOT,"%02x", b & 255));        return result.toString();    }    LiveContent(String role) throws Exception {        namespace = System.getProperty("modporter.probe.target", "");        sha = System.getProperty("modporter.probe.sha256", "");        nonce = System.getProperty("modporter.probe.session", "");        require(role.equals(System.getProperty("modporter.probe.role")), "Wrong probe role");        require(namespace.matches("[a-z0-9_.-]+") && !namespace.equals("minecraft") && !namespace.equals("forge"), "Target required");        require(nonce.matches("[0-9a-f]{32}") && sha.matches("[0-9a-f]{64}"), "Missing fixture or artifact pin");        worldName = "qa1122-" + nonce;        File root = new File(System.getProperty("modporter.probe.root")).getCanonicalFile();        File sentinel = new File(root, ".modporter-disposable");        require(Files.readAllLines(sentinel.toPath()).equals(Collections.singletonList(nonce)), "Not a disposable fixture");        ModContainer target = Loader.instance().getIndexedModList().get(namespace);        require(target != null && target.getModId().equals(namespace), "Target not loaded");        File source = target.getSource().getCanonicalFile();        require(source.getParentFile().equals(new File(root, "mods").getCanonicalFile()) && hash(source).equals(sha), "Wrong loaded candidate");        for (ResourceLocation name : ForgeRegistries.ITEMS.getKeys()) {            if (!namespace.equals(name.getResourceDomain())) continue;            Item item = ForgeRegistries.ITEMS.getValue(name);            require(item != null && name.equals(item.getRegistryName()) && items.put(name.toString(), item) == null, "Wrong or repeated item: " + name);            (item instanceof ItemBlock ? blocks : others).add(name.toString());        }        for (EntityEntry entry : ForgeRegistries.ENTITIES.getValuesCollection()) {            ResourceLocation name = entry.getRegistryName();            if (name != null && namespace.equals(name.getResourceDomain()) && EntityLivingBase.class.isAssignableFrom(entry.getEntityClass())) {                require(creatures.put(name.toString(), entry) == null, "Duplicate living entity");            }        }        Collections.sort(blocks);        Collections.sort(others);        registry.put("BLOCK", blocks);        registry.put("ITEM", others);        registry.put("MOB", new ArrayList<>(creatures.keySet()));        require(Boolean.getBoolean("modporter.probe.allowEmpty") || !items.isEmpty() || !creatures.isEmpty(), "Empty live content cannot pass this probe");    }    static String blockId(IBlockState state) {
        ResourceLocation id = state.getBlock().getRegistryName();
        require(id != null && ForgeRegistries.BLOCKS.getValue(id) == state.getBlock(), "Unregistered state");
        return id.toString();
    }
    static Map<String, Block> parseSupportBlocks() {
        Map<String, Block> result = new TreeMap<>();
        String raw = System.getProperty("modporter.probe.supportBlocks", "");
        for (String entry : raw.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) continue;
            int eq = trimmed.indexOf('=');
            require(eq > 0 && eq + 1 < trimmed.length(), "Bad supportBlocks entry: " + trimmed);
            String blockId = trimmed.substring(0, eq).trim();
            String supportId = trimmed.substring(eq + 1).trim();
            require(supportId.startsWith("minecraft:") && !supportId.equals("minecraft:air") && !supportId.equals("minecraft:stone"),
                "Invalid support block id: " + supportId);
            Block support = ForgeRegistries.BLOCKS.getValue(new ResourceLocation(supportId));
            require(support != null && support != Blocks.AIR && support != Blocks.STONE, "Unknown support block: " + supportId);
            require(result.put(blockId, support) == null, "Duplicate supportBlocks entry: " + blockId);
        }
        return result;
    }
    static NBTTagCompound parseNbt(String snbt) {
        NBTTagCompound tag;
        try {
            tag = JsonToNBT.getTagFromJson(snbt);
        } catch (NBTException ex) {
            throw new IllegalStateException("Invalid block item NBT: " + snbt, ex);
        }
        require(tag != null && !"{}".equals(String.valueOf(tag)), "Empty block item NBT: " + snbt);
        return tag;
    }
    static Map<String, String> parseNbtMap(String propName, String label) {
        Map<String, String> result = new TreeMap<>();
        String raw = System.getProperty(propName, "");
        for (String entry : raw.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) continue;
            int eq = trimmed.indexOf('=');
            require(eq > 0 && eq + 1 < trimmed.length(), "Bad " + label + " entry: " + trimmed);
            String keyId = trimmed.substring(0, eq).trim();
            String encoded = trimmed.substring(eq + 1).trim();
            String snbt = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
            parseNbt(snbt);
            require(result.put(keyId, snbt) == null, "Duplicate " + label + " entry: " + keyId);
        }
        return result;
    }
    static Map<String, String> parseBlockItemNbt() {
        return parseNbtMap("modporter.probe.blockItemNbt", "blockItemNbt");
    }
    static Map<String, String> parseMobNbt() {
        return parseNbtMap("modporter.probe.mobNbt", "mobNbt");
    }
    static ItemStack buildStack(Item item, String snbt) {
        ItemStack stack = new ItemStack(item, 1);
        if (snbt != null) stack.setTagCompound(parseNbt(snbt));
        return stack;
    }
    static Set<String> parseUnplaceableBlocks() {
        Set<String> result = new TreeSet<>();
        String raw = System.getProperty("modporter.probe.unplaceableBlocks", "");
        for (String entry : raw.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) continue;
            require(result.add(trimmed), "Duplicate unplaceableBlocks entry: " + trimmed);
        }
        return result;
    }
    /** Arm on the server thread only. Permission to change the requested block is never granted here. */
    public static final class Placement {
        final WorldServer world;
        final EntityPlayerMP actor;
        final BlockPos target;
        final ItemBlock item;
        final Block expected;
        final boolean requireSneak;
        final Block expectedSupport;
        final NBTTagCompound expectedItemNbt;
        final String expectedItemNbtRaw;
        private int uses, events;
        private IBlockState eventState;
        Placement(WorldServer world, EntityPlayerMP actor, BlockPos target, ItemBlock item) {
            this(world, actor, target, item, false);
        }
        Placement(WorldServer world, EntityPlayerMP actor, BlockPos target, ItemBlock item, boolean requireSneak) {
            this(world, actor, target, item, requireSneak, Blocks.STONE, null);
        }
        Placement(WorldServer world, EntityPlayerMP actor, BlockPos target, ItemBlock item, boolean requireSneak, Block expectedSupport, String expectedItemNbtRaw) {
            this.world = world; this.actor = actor; this.target = target; this.item = item; this.requireSneak = requireSneak;
            this.expectedSupport = expectedSupport == null ? Blocks.STONE : expectedSupport;
            this.expectedItemNbtRaw = expectedItemNbtRaw;
            this.expectedItemNbt = expectedItemNbtRaw == null ? null : parseNbt(expectedItemNbtRaw);
            expected = item.getBlock();
            require(expected != null && expected != Blocks.AIR && expected.getRegistryName() != null, "No block for stack");
            require(world.getBlockState(target).getBlock() == Blocks.AIR && world.getBlockState(target.down()).getBlock() == this.expectedSupport,
                "Missing clean target or support");
        }
        @SubscribeEvent(priority=EventPriority.LOWEST)
        public void use(PlayerInteractEvent.RightClickBlock event) {
            if (event.getWorld() != world || event.getEntityPlayer() != actor) return;
            require(++uses == 1 && event.getHand() == EnumHand.MAIN_HAND && event.getFace() == EnumFacing.UP &&
                event.getPos().equals(target.down()) && event.getItemStack().getItem() == item, "Wrong use-on dispatch");
            require(actor.isSneaking() == requireSneak, "Sneak state mismatch for " + item.getRegistryName());
            if (expectedItemNbt != null) {
                require(Objects.equals(expectedItemNbt, event.getItemStack().getTagCompound()), "Item NBT mismatch for " + item.getRegistryName());
            }
        }        @SubscribeEvent(priority=EventPriority.LOWEST)        public void placed(BlockEvent.EntityPlaceEvent event) {            if (event.getWorld() != world || event.getEntity() != actor) return;            require(uses == 1 && ++events == 1 && event.getPos().equals(target) && event.getPlacedBlock().getBlock() == expected &&                event.getBlockSnapshot().getReplacedBlock().getBlock() == Blocks.AIR, "Unexpected placement event");            eventState = event.getPlacedBlock();        }        IBlockState read() {            IBlockState live = world.getBlockState(target);            require(uses == 1 && events == 1 && eventState != null && eventState.getBlock() == expected && live.getBlock() == expected, "Use did not produce the registered block");            return live;        }        Map<String,Object> evidence(int ticks) {            IBlockState state = read();            require(ticks >= 10, "No sustained server observation");            Map<String,Object> record = new TreeMap<>();            record.put("item",item.getRegistryName().toString());            record.put("expected",expected.getRegistryName().toString());            record.put("placed",blockId(state));            record.put("before","minecraft:air");            record.put("position",new int[]{target.getX(),target.getY(),target.getZ()});            record.put("hand","MAIN_HAND"); record.put("face","UP");            record.put("useEvents",uses); record.put("placeEvents",events);            record.put("serverState",state.toString()); record.put("serverTicks",ticks);            record.put("actor",actor.getUniqueID().toString());            if (expectedSupport != Blocks.STONE) record.put("support", expectedSupport.getRegistryName().toString());            if (expectedItemNbtRaw != null) record.put("itemNbt", expectedItemNbtRaw);            return record;        }    }}