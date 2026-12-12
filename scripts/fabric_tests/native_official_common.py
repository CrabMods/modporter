"""Real, offline, attributed Fabric controls. No existing mod names or game stubs."""
import argparse
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import fabric_official_common as profile
from fabric.route import Refused, json_object, render_json, require


HEADER = """package alternate;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.core.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.Vec3;
import net.fabricmc.fabric.api.networking.v1.*;
import net.fabricmc.fabric.api.client.networking.v1.*;
"""
UNITS = {
    "Hub": """public class Hub implements net.fabricmc.api.ModInitializer {
  @Override public void onInitialize() { register(); }
  static void register() {}
}
""",
    "Channel": """public class Channel {
  public static ResourceLocation POINT = new ResourceLocation("independent","waypoint");
  public static void send(ServerPlayer p, InteractionHand h, Vec3 v, Direction d, BlockPos pos, boolean mirror) {
    FriendlyByteBuf stream = PacketByteBufs.create();
    stream.writeEnum(h);
    stream.writeVector3f(v.toVector3f());
    stream.writeEnum(d);
    stream.writeBlockPos(pos);
    stream.writeBoolean(mirror);
    ServerPlayNetworking.send(p, Channel.POINT, stream);
  }
}
""",
    "Viewer": """public class Viewer implements net.fabricmc.api.ClientModInitializer {
  @Override public void onInitializeClient() {
    ClientPlayNetworking.registerGlobalReceiver(Channel.POINT, (mc, conn, data, sender) -> {
      InteractionHand hand = data.readEnum(InteractionHand.class);
      Vec3 where = new Vec3(data.readVector3f());
      Direction face = data.readEnum(Direction.class);
      BlockPos point = data.readBlockPos();
      boolean swapped = data.readBoolean();
      mc.execute(() -> Viewer.handle(mc.player, hand, where, face, point, swapped));
    });
  }
  public static void handle(net.minecraft.world.entity.player.Player player, InteractionHand hand,
        Vec3 vec, Direction d, BlockPos p, boolean mirror) {
    System.out.println(player);
  }
}
""",
    "Loader": """import com.illusivesoulworks.spectrelib.config.SpectreLibInitializer;
public class Loader implements SpectreLibInitializer {
    public void onInitializeConfig() {}
}
""",
    "Players": """import dev.onyxstudios.cca.api.v3.entity.EntityComponentInitializer;
import dev.onyxstudios.cca.api.v3.entity.EntityComponentFactoryRegistry;
public class Players implements EntityComponentInitializer {
  @Override public void registerEntityComponentFactories(EntityComponentFactoryRegistry registry) {}
}
""",
    "Sign": """import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.InteractionResult;
public class Sign extends BedBlock {
  public Sign() { super(DyeColor.BLACK, Properties.of()); }
  @Override public InteractionResult use(BlockState state, Level level, BlockPos spot, Player player,
                                         InteractionHand hand, BlockHitResult hit) {
    if (level.isClientSide) return InteractionResult.CONSUME;
    return InteractionResult.SUCCESS;
  }
  @Override public void playerWillDestroy(Level level, BlockPos p, BlockState state, Player player) {
    level.levelEvent(player, 2001, p, getId(state));
  }
}
""",
    "Ticket": """import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.network.chat.Component;
public class Ticket extends Item {
  public Ticket() { super(new Properties()); }
  @Override public void appendHoverText(ItemStack stack, Level view, java.util.List<Component> out, TooltipFlag flag) {
    out.add(stack.getHoverName());
  }
}
""",
}
NEGATIVE = {
    "different-field-order": ("Channel", "    stream.writeEnum(d);\n    stream.writeBlockPos(pos);",
                              "    stream.writeBlockPos(pos);\n    stream.writeEnum(d);", "asymmetric payload"),
    "different-enum-types": ("Channel", "stream.writeEnum(h);", "stream.writeEnum(d);", "duplicated argument"),
    "late-channel-assignment": ("Hub", "register();", 'Channel.POINT = new ResourceLocation("independent","other");',
                                "asymmetric payload"),
    "extra-buffer-user": ("Viewer", "mc.execute", "data.readBoolean(); mc.execute", "nonlinear receiver"),
    "side-effect": ("Channel", "stream.writeBoolean(mirror);",
                    "stream.writeBoolean(!mirror);", "captured value"),
    "network-thread": ("Viewer", "mc.execute(() -> Viewer.handle(mc.player, hand, where, face, point, swapped))",
                       "Viewer.handle(mc.player, hand, where, face, point, swapped)", "unsupported scheduling"),
    "wrong-result": ("Sign", "return InteractionResult.SUCCESS;", "return InteractionResult.PASS;", "non-consuming"),
    "reads-hand": ("Sign", "if (level.isClientSide)", "if (hand == InteractionHand.MAIN_HAND)", "hand-dependent"),
    "level-used": ("Ticket", "out.add(stack.getHoverName());", "if (view != null) out.add(stack.getHoverName());",
                   "level-dependent"),
    "early-exit": ("Sign", "level.levelEvent", "if (player == null) return; level.levelEvent", "early destroy return"),
    "state-reassigned": ("Sign", "level.levelEvent", "state=defaultBlockState(); level.levelEvent", "destroy state reassigned"),
    "ambiguous-network": ("Channel", "public static ResourceLocation POINT",
                          "static { System.out.println(0); }\n  public static ResourceLocation POINT", "asymmetric payload"),
}


def run(root, raw, work):
    env = json_object(raw, "operator SDK")["environment"]
    runner, cp, _ = profile.environment(env, root, work)
    paths = work / "paths.txt"
    names = sorted("src/alternate/" + k + ".java" for k in UNITS)
    paths.write_text("\n".join(names) + "\n", encoding="utf-8")

    def attempt(label, units):
        src = work / label
        target = work / (label + "-result")
        (src / "src/alternate").mkdir(parents=True)
        for key, value in units.items():
            (src / "src/alternate" / (key + ".java")).write_text(HEADER + value, encoding="utf-8")
        result = runner.rule("OfficialProjection", src, target, paths, runner.path(cp[profile.SOURCE]["fabric"]),
                             runner.path(cp[profile.TARGET]["fabric"]), "alternate.Hub", "alternate.Viewer",
                             "alternate.Loader", "alternate.Players")
        doc = json_object(result.encode(), label)
        require(doc["targetErrors"] == 0 and not doc["diagnostics"], "target attribution failed")
        classes = runner.classes(label + "-classes", target, names, cp[profile.TARGET]["fabric"], 21)
        require("alternate/Hub$ModPorterPlayPayload1.class" in classes, "missing independent packet")
        return doc, target

    report, target = attempt("independent", UNITS)
    root = target / "src/alternate"
    hub = (root / "Hub.java").read_text()
    viewer = (root / "Viewer.java").read_text()
    sign = (root / "Sign.java").read_text()
    require(hub.count("playS2C().register(") == 1 and hub.count("writeEnum(") == hub.count("readEnum(") == 2
            and "TYPE.id().equals(alternate.Channel.POINT)" in hub and "net.minecraft.client." not in hub
            and viewer.count("Viewer.handle(") == 1 and "mc.execute" not in viewer
            and "public InteractionResult use(" in sign and sign.count("this.use(") == 2,
            "projection contract")
    rejected = []
    for key, (file, before, after, why) in NEGATIVE.items():
        require(UNITS[file].count(before) == 1, "bad control " + key)
        try:
            attempt(key, UNITS | {file: UNITS[file].replace(before, after)})
        except Refused as err:
            require(why in str(err), key + ": unexpected refusal: " + str(err)[:420])
            rejected.append(key)
        else:
            raise AssertionError("accepted " + key)
    return {"alternate_project_bindings": len(report["sites"]), "rejected": rejected}


if __name__ == "__main__":
    cli = argparse.ArgumentParser(allow_abbrev=False)
    cli.add_argument("--src", type=Path, required=True)
    cli.add_argument("--profile", type=Path, required=True)
    cli.add_argument("--trusted-profile-sha256", required=True)
    args = cli.parse_args()
    with TemporaryDirectory(prefix="official-common-controls-") as tmp:
        source = args.src.resolve(strict=True)
        data = profile.checked_bytes(args.profile, args.trusted_profile_sha256, source, profile.MAX_PROFILE)
        sys.stdout.buffer.write(render_json(run(source, data, Path(tmp).resolve())))
