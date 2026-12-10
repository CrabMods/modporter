package proof.managear;

import java.util.Objects;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.fml.common.Mod;
import net.silentchaos512.gear.api.part.PartType;
import net.silentchaos512.gear.api.util.StatGearKey;
import net.silentchaos512.gear.gear.material.MaterialInstance;
import net.silentchaos512.gear.gear.material.MaterialManager;
import net.silentchaos512.gear.gear.trait.TraitManager;

@Mod("managear_strict_fixture")
public final class MaterialRegistryProof {
    public MaterialRegistryProof() {
        MinecraftForge.EVENT_BUS.addListener(this::run);
    }

    private static void require(boolean condition, String description) {
        if (!condition) throw new IllegalStateException(description);
    }

    private void run(ServerStartedEvent event) {
        try {
            final StatGearKey enchant = Objects.requireNonNull(StatGearKey.read("enchantment_value"));
            require(StatGearKey.read("enchantability") == null, "old unqualified name registered unexpectedly");
            for (String trait : new String[]{"mana", "manaburst", "pixie"}) {
                final ResourceLocation id = new ResourceLocation("managear", trait);
                final var loaded = Objects.requireNonNull(TraitManager.get(id), trait);
                require(loaded.getId().equals(id), "wrong trait identity: " + trait);
            }
            check("manasteel", 20.0F, enchant);
            check("elementium", 20.0F, enchant);
            check("terrasteel", 26.0F, enchant);
            System.out.println("MANAGEAR_NATIVE_MATERIAL_REGISTRY_PROOF_OK 3 materials, 3 traits, ingredients, stats, material NBT");
        } catch (Throwable failure) {
            System.err.println("MANAGEAR_NATIVE_MATERIAL_REGISTRY_PROOF_FAILED");
            failure.printStackTrace();
        }
    }

    private static void check(String name, float expected, StatGearKey stat) {
        final ResourceLocation id = new ResourceLocation("managear", name);
        final var material = Objects.requireNonNull(MaterialManager.get(id), name);
        require(material.getId().equals(id), "unknown material fallback: " + id);
        final var ingot = Registry.ITEM.getOptional(new ResourceLocation("botania", name + "_ingot")).orElseThrow();
        require(material.getIngredient().test(new ItemStack(ingot)), "Botania ingot not accepted: " + name);
        require(!material.getIngredient().test(new ItemStack(Items.DIRT)), "dirt accepted: " + name);
        final var inst = MaterialInstance.of(material);
        require(inst.getStatModifiers(PartType.MAIN, stat, ItemStack.EMPTY).stream()
            .anyMatch(v -> Float.floatToIntBits(v.getValue()) == Float.floatToIntBits(expected)),
            "expected enchantment value missing: " + name + " " + expected);
        final var restored = MaterialInstance.read(inst.write(new CompoundTag()));
        require(restored.getId().equals(id), "material NBT lost identity: " + name);
        System.out.println("MANAGEAR_NATIVE_MATERIAL " + id + " enchantment_value=" + expected);
    }
}
