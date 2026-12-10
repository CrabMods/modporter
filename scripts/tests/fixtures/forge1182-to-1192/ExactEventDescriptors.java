import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.player.PlayerInteractEvent;
import net.minecraftforge.event.level.BlockEvent;

public class ExactEventDescriptors {
    private static void expected(Class<?> owner, String getter, Class<?> payload) throws Exception {
        // Forge emits bridge methods on some subclasses; search by full JVM descriptor.
        for (Class<?> current = owner; current != null; current = current.getSuperclass()) {
            for (var method : current.getDeclaredMethods()) {
                if (method.getName().equals(getter) && method.getParameterCount() == 0 &&
                    method.getReturnType() == payload) return;
            }
        }
        throw new AssertionError(owner.getName() + "." + getter + " " + payload.getName());
    }
    private static Player directJavaResolution(PlayerEvent.PlayerLoggedInEvent event) {
        return event.getEntity();
    }
    public static void main(String[] args) throws Exception {
        expected(BlockEvent.BreakEvent.class, "getLevel", LevelAccessor.class);
        expected(BlockEvent.EntityPlaceEvent.class, "getLevel", LevelAccessor.class);
        expected(EntityJoinLevelEvent.class, "getLevel", Level.class);
        expected(PlayerInteractEvent.RightClickBlock.class, "getLevel", Level.class);
        expected(PlayerInteractEvent.RightClickBlock.class, "getEntity", Player.class);
        expected(PlayerInteractEvent.EntityInteract.class, "getLevel", Level.class);
        expected(PlayerEvent.PlayerLoggedInEvent.class, "getEntity", Player.class);
        expected(LivingDeathEvent.class, "getEntity", LivingEntity.class);
        System.out.println("NATIVE_FORGE_EVENT_DESCRIPTORS verified=8");
    }
}
