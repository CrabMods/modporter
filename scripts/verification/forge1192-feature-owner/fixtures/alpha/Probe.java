package modprobe.alpha;
import net.minecraftforge.fml.common.Mod;
import com.modporter.compat.worldgen.FeaturePatchDataProvider;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.data.DataGenerator;
import net.minecraft.data.DataProvider;
@Mod("modporter_feature_probe_alpha")
public final class Probe {
 public Class<?> runtimeType(){return FeaturePatchDataProvider.class;}
 public void runAuthored() throws java.io.IOException,ReflectiveOperationException {
  String ns="modporter_feature_probe_alpha";
  var generator=new DataGenerator(Path.of(ns),List.of(),SharedConstants.getCurrentVersion(),true);
  var factory=Fixture.class.getDeclaredMethod("provider",DataGenerator.class);
  factory.setAccessible(true);
  generator.addProvider(true,(DataProvider)factory.invoke(null,generator));
  generator.run();
 }
}
