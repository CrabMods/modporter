package mods.battlegear2.packet;

import io.netty.buffer.ByteBuf;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraftforge.fml.common.network.internal.FMLProxyPacket;

/** Retain a detached copy across Forge network-to-world task boundaries. */
public final class NativePacketDispatch {
    private NativePacketDispatch() { }

    public static void dispatch(FMLProxyPacket incoming,Consumer<Runnable> schedule,Consumer<ByteBuf> decode) {
        ByteBuf detached=incoming.payload().copy();
        AtomicBoolean ownership=new AtomicBoolean();
        try {
            schedule.accept(()->{
                if (!ownership.compareAndSet(false,true)) return;
                try { decode.accept(detached); }
                finally { detached.release(); }
            });
        } catch(RuntimeException failedToQueue) {
            if (ownership.compareAndSet(false,true)) detached.release();
            throw failedToQueue;
        }
    }

}
