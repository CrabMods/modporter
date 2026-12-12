package com.modporter.validation.item43;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.versions.forge.ForgeVersion;

/** Test-only arena for a disposable private world. No application or generated mod depends on this class. */
final class SupportTrial {
    static final String ID = "mpitem43";
    static final String PREFIX = "modporter.probe.";
    static final String MODE = System.getProperty(PREFIX + "mode", "");
    record Role(String id, Item item, int placed, int charge) {}
    record View(int cells, int supply, int charge) {
        String witness() { return cells + "/" + supply + "/" + charge; }
    }
    final String namespace;
    final String hash;
    final String nonce;
    final String modules;
    final String installed;
    final List<Role> roles = new ArrayList<>();
    final BlockPos home;
    final BlockPos base;
    final ServerPlayer actor;
    private final ServerLevel level;

    static void require(boolean ok, String detail) {
        if (!ok) throw new IllegalStateException(detail);
    }

    static String parameter(String key) {
        return Objects.requireNonNull(System.getProperty(PREFIX + key), key);
    }

    static String digest(Path path) throws IOException, NoSuchAlgorithmException {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (var source = Files.newInputStream(path)) {
            byte[] buf = new byte[16384];
            for (int n; (n = source.read(buf)) != -1;) md.update(buf, 0, n);
        }
        return HexFormat.of().formatHex(md.digest());
    }

    SupportTrial(MinecraftServer server, ServerPlayer player, Path game) throws IOException, NoSuchAlgorithmException {
        actor = player;
        level = server.overworld();
        String world = parameter("world");
        nonce = parameter("nonce");
        require(nonce.matches("[0-9a-f]{32}") && world.equals("mp-" + nonce), "disposable world key");
        Path root = Path.of(parameter("root")).toAbsolutePath().normalize();
        require(root.equals(root.toRealPath()) && Files.isSameFile(game, root), "isolated root");
        require(!server.isDedicatedServer() && MODE.equals("client"), "wrong execution mode");
        Path goal = root.resolve("saves").resolve(world);
        require(server.getWorldPath(LevelResource.ROOT).toRealPath().equals(goal) && Files.isDirectory(goal),
                "wrong world");
        require(Files.readString(root.resolve(".modporter-disposable")).equals(nonce), "owner run ID");
        Files.writeString(root.resolve(".probe-started"), nonce, java.nio.file.StandardOpenOption.CREATE_NEW);
        Path plan = root.resolve("probe.json");
        require(digest(plan).equals(parameter("planSha256")), "changed plan");
        JsonObject profile = JsonParser.parseString(Files.readString(plan)).getAsJsonObject();
        require(profile.get("schema").getAsString().equals("modporter.survival-support-pairs.v1"), "profile");
        require(server.getServerVersion().equals(profile.get("minecraft").getAsString())
                && ForgeVersion.getVersion().equals(profile.get("forge").getAsString()), "game or loader");
        namespace = parameter("target");
        hash = parameter("sha256");
        require(profile.get("targetModId").getAsString().equals(namespace)
                && profile.get("targetSha256").getAsString().equals(hash), "target manifest");
        Path loaded = ModList.get().getModFileById(namespace).getFile().getFilePath().toRealPath();
        require(loaded.getParent().equals(root.resolve("mods")) && digest(loaded).equals(hash), "loaded target");
        Path harness = ModList.get().getModFileById(ID).getFile().getFilePath().toRealPath();
        require(harness.getParent().equals(root.resolve("mods"))
                && digest(harness).equals(parameter("observer")), "changed client observer");
        List<String> expectedMods = new ArrayList<>(List.of(hash, parameter("observer")));
        profile.getAsJsonArray("dependencySha256").forEach(e -> expectedMods.add(e.getAsString()));
        List<String> actualMods = new ArrayList<>();
        MessageDigest roster = MessageDigest.getInstance("SHA-256");
        try (var files = Files.list(root.resolve("mods"))) {
            for (Path file : files.sorted(java.util.Comparator.comparing(f -> f.getFileName().toString())).toList()) {
                String name = file.getFileName().toString();
                require(name.matches("[A-Za-z0-9_][A-Za-z0-9_+.-]*[.]jar")
                        && file.equals(file.toRealPath()) && Files.isRegularFile(file), "unexpected mods folder entry");
                String sha = digest(file);
                actualMods.add(sha);
                roster.update((sha + "  " + name + "\n").getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
        }
        installed = HexFormat.of().formatHex(roster.digest());
        modules = digest(Path.of(System.getProperty("java.home"), "lib", "modules"));
        require(Runtime.version().feature() == 17 && modules.equals(parameter("modules"))
                && installed.equals(parameter("installed")), "changed Java or mod directory");
        require(expectedMods.size() == Set.copyOf(expectedMods).size()
                && expectedMods.stream().sorted().toList().equals(actualMods.stream().sorted().toList()),
                "different mod set");
        require(server.levelKeys().equals(Set.of(Level.OVERWORLD, Level.NETHER, Level.END)), "unexpected dimensions");
        require(server.getPlayerList().getPlayers().equals(List.of(player)) && player.getLevel() == level &&
                player.gameMode.getGameModeForPlayer() == GameType.SURVIVAL && !player.isCreative()
                && !player.isSpectator() && player.isAlive() && player.getInventory().isEmpty()
                && player.getInventory().selected == 0 && player.getActiveEffects().isEmpty()
                && player.containerMenu == player.inventoryMenu, "need one fresh survival player");
        require(ForgeRegistries.BLOCKS.getKeys().stream().noneMatch(i -> i.getNamespace().equals(namespace))
                && ForgeRegistries.ENTITY_TYPES.getKeys().stream().noneMatch(i -> i.getNamespace().equals(namespace)),
                "other content requires its own gate");
        List<String> live = ForgeRegistries.ITEMS.getKeys().stream().filter(i -> i.getNamespace().equals(namespace))
                .map(ResourceLocation::toString).sorted().toList();
        List<String> expected = new ArrayList<>();
        profile.getAsJsonArray("expectedRegisteredItemIds").forEach(v -> expected.add(v.getAsString()));
        JsonObject spec = profile.getAsJsonObject("expectations");
        require(!live.isEmpty() && live.equals(expected) && Set.copyOf(live).equals(spec.keySet()), "item roster");
        for (String id : spec.keySet()) {
            JsonObject row = spec.getAsJsonObject(id);
            int placed = row.get("placed").getAsInt();
            int charge = row.get("charge").getAsInt();
            Item item = ForgeRegistries.ITEMS.getValue(Objects.requireNonNull(ResourceLocation.tryParse(id)));
            require(item != null && item != Items.AIR && !(item instanceof BlockItem)
                    && (placed == 2 || placed == 0) && (charge == 0 || charge == placed), "invalid role");
            roles.add(new Role(id, item, placed, charge));
        }
        require(roles.stream().anyMatch(r -> r.placed() == 2), "missing positive placement contract");
        home = new BlockPos((player.blockPosition().getX() & ~15) + 7, 148,
                (player.blockPosition().getZ() & ~15) + 5);
        base = home.south(3).below();
        for (BlockPos p : BlockPos.betweenClosed(home.offset(-5, -1, -4), home.offset(5, 5, 8)))
            require(level.getBlockState(p).isAir(), "arena is not empty");
    }

    void setup() {
        // Precondition only: the observed placement plane is one level ABOVE this support floor.
        for (BlockPos p : BlockPos.betweenClosed(home.offset(-5, -1, -4), home.offset(5, -1, 8))) {
            boolean support = p.equals(base) || p.equals(base.east());
            require(level.setBlockAndUpdate(p.immutable(), (support ? Blocks.COBBLESTONE : Blocks.GLASS)
                    .defaultBlockState()), "floor");
        }
        actor.teleportTo(level, home.getX() + 0.5, home.getY(), home.getZ() + 0.5, 0.0F, 0.0F);
    }

    void checkPlayer() {
        require(actor.isAlive() && actor.getLevel() == level && actor.gameMode.getGameModeForPlayer() == GameType.SURVIVAL
                && !actor.isCrouching() && !actor.isUsingItem() && actor.blockPosition().equals(home), "moved player");
    }

    void arm(Role role, int stock) {
        checkPlayer();
        require(stock == 0 || stock == 3, "stock precondition");
        actor.getInventory().clearContent();
        actor.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(role.item()));
        if (stock != 0) actor.getInventory().setItem(1, new ItemStack(Items.COBBLESTONE, stock));
        actor.inventoryMenu.broadcastChanges();
        require(new View(0, stock, 0).equals(read(level, actor, role)), "fixture does not start empty");
    }

    boolean validHit(BlockHitResult hit) {
        return hit.getType() == HitResult.Type.BLOCK && hit.getDirection() == Direction.UP && hit.getBlockPos().equals(base);
    }

    View read(Level side, Player player, Role role) {
        ItemStack held = player.getMainHandItem();
        if (held.getItem() != role.item() || held.getCount() != 1 || !player.getOffhandItem().isEmpty()
                || !side.getBlockState(base).is(Blocks.COBBLESTONE)
                || !side.getBlockState(base.east()).is(Blocks.COBBLESTONE)) return null;
        int cells = 0;
        for (BlockPos p : BlockPos.betweenClosed(home.offset(-4, 0, -3), home.offset(4, 4, 7))) {
            var state = side.getBlockState(p);
            if (state.isAir()) continue;
            if (!state.is(Blocks.COBBLESTONE) || !(p.equals(base.above()) || p.equals(base.east().above()))) return null;
            cells++;
        }
        return new View(cells, player.getInventory().countItem(Items.COBBLESTONE), held.getDamageValue());
    }

    View expected(Role role, int supply) {
        return supply == 0 ? new View(0, 0, 0) : new View(role.placed(), supply - role.placed(), role.charge());
    }

    void reset(Role role, View proof) {
        require(proof.equals(read(level, actor, role)), "late world or hand divergence");
        if (proof.cells() == 2) {
            require(level.removeBlock(base.above(), false) && level.removeBlock(base.east().above(), false), "cleanup");
        }
        actor.getInventory().clearContent();
        actor.inventoryMenu.broadcastChanges();
    }

    void removeFloor() {
        for (BlockPos p : BlockPos.betweenClosed(home.offset(-5, -1, -4), home.offset(5, -1, 8))) {
            boolean support = p.equals(base) || p.equals(base.east());
            require(level.getBlockState(p).is(support ? Blocks.COBBLESTONE : Blocks.GLASS), "floor changed");
            require(level.removeBlock(p.immutable(), false), "fixture cleanup");
        }
    }
}
