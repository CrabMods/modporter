/* Explicitly opted-in developer check for one reviewed independent archive.
 * Knot.init can execute Mixin plugins and prelaunch code. No provider.launch. */
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.metadata.ModOrigin;
import net.fabricmc.loader.impl.launch.knot.Knot;

public final class KnotClientProbe {
    private static void require(boolean accepted, String what) {
        if (!accepted) throw new IllegalArgumentException(what);
    }

    public static void main(String[] args) throws Exception {
        Path directory = Path.of("").toRealPath();
        Path mod = Path.of(args[0]).toRealPath();
        String id = args[1];
        var owners = Files.readAllLines(Path.of(args[3]));
        require(!owners.isEmpty() && owners.stream().distinct().count() == owners.size(), "empty or duplicate target list");
        require(mod.getParent().equals(directory.resolve("mods")), "unexpected mod directory");
        var launcher = new Knot(EnvType.CLIENT);
        ClassLoader cl = launcher.init(new String[]{"--gameDir", "."});
        FabricLoader loader = FabricLoader.getInstance();
        require(!loader.isDevelopmentEnvironment() && loader.getEnvironmentType() == EnvType.CLIENT &&
                loader.getGameDir().toRealPath().equals(directory) &&
                "intermediary".equals(loader.getMappingResolver().getCurrentRuntimeNamespace()), "unexpected loader environment");
        var actual = new TreeMap<String,String>();
        for (var item : loader.getAllMods()) {
            var metadata = item.getMetadata();
            require(actual.put(metadata.getId(), metadata.getVersion().getFriendlyString()) == null, "duplicate mod");
        }
        var expected = Map.of("minecraft","1.21.1","fabricloader","0.18.4","mixinextras","0.5.0",
                              "java","21",id,args[2]);
        require(actual.equals(expected), "unexpected mod set " + actual);
        var origin = loader.getModContainer(id).orElseThrow().getOrigin();
        require(origin.getKind() == ModOrigin.Kind.PATH && origin.getPaths().size() == 1 &&
                origin.getPaths().getFirst().toRealPath().equals(mod), "wrong loaded archive");
        for (String owner : owners) {
            require(owner.matches("net/minecraft/class_[0-9]+(\\$class_[0-9]+)*"), "unverified owner");
            String name = owner.replace('/', '.');
            Class<?> target = Class.forName(name, false, cl);
            require(target.getClassLoader() == cl && target.getName().equals(name), "not the Knot target " + owner);
            System.out.println("MODPORTER_KNOT_LOAD " + owner);
        }
        System.out.println("MODPORTER_KNOT_END " + owners.size());
    }
}
