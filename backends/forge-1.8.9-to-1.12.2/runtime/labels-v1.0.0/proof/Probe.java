package proof.labels;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.Map;
import net.minecraft.launchwrapper.IClassTransformer;
import net.minecraftforge.fml.relauncher.IFMLLoadingPlugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
@IFMLLoadingPlugin.Name("Language merge preimage witness")
@IFMLLoadingPlugin.MCVersion("1.12.2")
@IFMLLoadingPlugin.SortingIndex(1001)
@IFMLLoadingPlugin.TransformerExclusions({"proof.labels."})
public final class Probe implements IFMLLoadingPlugin, IClassTransformer {
    public String[] getASMTransformerClass() {return new String[]{"proof.labels.Probe"};}
    public String getModContainerClass() { return null; }
    public String getSetupClass() { return null; }
    public void injectData(Map<String,Object> data) {}
    public String getAccessTransformerClass() { return null; }
    public byte[] transform(String raw, String mapped, byte[] input) {
        if (!"net.minecraft.client.resources.LanguageManager".equals(mapped)) return input;
        StringBuilder hash = new StringBuilder();
        try {
            for (byte b : MessageDigest.getInstance("SHA-256").digest(input)) hash.append(String.format(Locale.ROOT,"%02x", b & 255));
        } catch (java.security.NoSuchAlgorithmException e) {throw new AssertionError(e);}
        ClassNode type = new ClassNode();
        new ClassReader(input).accept(type,0);
        System.out.println("LANGUAGE_SHA:" + hash + ":" + type.name);
        for (MethodNode m : type.methods) if (m.desc.endsWith("/IResourceManager;)V"))
            System.out.println("LANGUAGE_BODY:" + m.name + ":" + m.desc);
        return input;
    }
}
