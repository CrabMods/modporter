import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.extensions.common.IClientItemExtensions;

public class ExactArmorFallbackProbe {
    private static HumanoidModel<LivingEntity> armor() {
        return new HumanoidModel<>(LayerDefinition.create(HumanoidModel.createMesh(CubeDeformation.NONE, 0.0F), 64, 32).bakeRoot());
    }
    private static IClientItemExtensions extension(HumanoidModel<?> replacement, AtomicInteger calls) {
        return new IClientItemExtensions() {
            @Override
            public HumanoidModel<?> getHumanoidArmorModel(LivingEntity entity, ItemStack item, EquipmentSlot slot, HumanoidModel<?> fallback) {
                if (slot != EquipmentSlot.HEAD) throw new AssertionError(slot);
                calls.incrementAndGet();
                final HumanoidModel<?> migrated = replacement;
                return migrated == null ? fallback : migrated;
            }
        };
    }
    public static void main(String[] args) {
        HumanoidModel<LivingEntity> fallback = armor();
        AtomicInteger calls = new AtomicInteger();
        if (extension(null, calls).getGenericArmorModel(null, null, EquipmentSlot.HEAD, fallback) != fallback ||
            extension(fallback, calls).getGenericArmorModel(null, null, EquipmentSlot.HEAD, fallback) != fallback ||
            calls.get() != 2)
            throw new AssertionError("old fallback/identity/once policy not preserved");
        System.out.println("NATIVE_HUMANOID_ARMOR_FALLBACK cases=2 baked_model=true evaluations=2");
    }
}
