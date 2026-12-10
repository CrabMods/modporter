import net.minecraft.data.DataGenerator;
import net.minecraft.data.DataProvider;
import net.minecraftforge.data.event.GatherDataEvent;

public class ExactDatagenDescriptors {
    public static void main(String[] args) throws Exception {
        if (GatherDataEvent.class.getMethod("getGenerator").getReturnType() != DataGenerator.class ||
            GatherDataEvent.class.getMethod("includeServer").getReturnType() != boolean.class ||
            GatherDataEvent.class.getMethod("includeClient").getReturnType() != boolean.class ||
            DataGenerator.class.getMethod("addProvider", boolean.class, DataProvider.class).getReturnType() != void.class)
            throw new AssertionError("Datagen signatures differ");
        System.out.println("NATIVE_DATAGEN_DESCRIPTORS verified=4");
    }
}
