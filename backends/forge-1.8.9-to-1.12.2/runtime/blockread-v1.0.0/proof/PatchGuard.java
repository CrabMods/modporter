import com.modporter.runtime.forge1122.blockread.boot.Patch;
import java.util.jar.JarFile;
import java.io.DataInputStream;

public final class PatchGuard {
    private static void held(Patch patch, byte[] bytes) {
        try {
            patch.transform("ignored", "net.minecraft.world.World", bytes);
            throw new AssertionError("accepted wrong classfile");
        } catch (LinkageError e) {
            if (!e.getMessage().startsWith("MODPORTER_BLOCKREAD_HOLD:")) throw e;
        }
    }
    public static void main(String[] args) throws Exception {
        Patch patch = new Patch();
        held(patch, null);
        for (String arg : args) {
            try (JarFile archive = new JarFile(arg)) {
                java.util.jar.JarEntry slot = archive.getJarEntry("net/minecraft/world/World.class");
                byte[] data = new byte[(int)slot.getSize()];
                try (DataInputStream in = new DataInputStream(archive.getInputStream(slot))) {
                    in.readFully(data);
                }
                held(patch, data);
                if (patch.transform("unrelated", "unrelated", data) != data) throw new AssertionError("foreign change");
                data[data.length-1] ^= 1;
                held(patch, data);
            }
        }
        System.out.println("BLOCK_HOLD:MISSING:2318:2859-NAMED:2-MUTATIONS:2-FOREIGN");
    }
}
