package jobs;

import net.minecraftforge.fml.common.thread.SidedThreadGroups;

public final class Enqueue {
    public static void submit(boolean server, Runnable task) {
        if (server) {
            SidedThreadGroups.SERVER.newThread(() -> {
                task.run();
            }).start();
        } else {
            net.minecraftforge.fml.common.thread.SidedThreadGroups.CLIENT.newThread(() -> task.run()).start();
        }
    }
}
