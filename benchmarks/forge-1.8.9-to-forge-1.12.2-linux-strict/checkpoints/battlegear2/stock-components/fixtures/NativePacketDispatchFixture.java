package com.modporter.fixture.bg2;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import mods.battlegear2.packet.NativePacketDispatch;
import net.minecraft.network.PacketBuffer;
import net.minecraftforge.fml.common.network.internal.FMLProxyPacket;

/** Unit scope only; nothing is sent to an actual target/server or the user. */
public class NativePacketDispatchFixture {
    private static void req(boolean b,String m){if(!b)throw new AssertionError(m);}
    public static void main(String[] args) {
        PacketBuffer input=new PacketBuffer(Unpooled.buffer());
        input.writeInt(123851);
        FMLProxyPacket incoming=new FMLProxyPacket(input,"bg2_fixture");
        AtomicReference<Runnable> task=new AtomicReference<>();
        AtomicReference<ByteBuf> decoded=new AtomicReference<>();
        AtomicInteger call=new AtomicInteger();
        NativePacketDispatch.dispatch(incoming,task::set, buf->{
            req(buf.readInt()==123851,"detached payload preserved");
            decoded.set(buf);
            call.incrementAndGet();
        });
        input.release();
        task.get().run();task.get().run();
        req(call.get()==1&&decoded.get().refCnt()==0,"callback once and copied buffer released");
        PacketBuffer second=new PacketBuffer(Unpooled.buffer());
        second.writeInt(555);
        FMLProxyPacket errorPacket=new FMLProxyPacket(second,"bg2_fixture");
        RuntimeException what=new RuntimeException("locally thrown fixture error");
        try {
            NativePacketDispatch.dispatch(errorPacket,Runnable::run,b->{decoded.set(b); throw what;});
            throw new AssertionError("lost exception");
        } catch(RuntimeException caught) {req(caught==what&&decoded.get().refCnt()==0,"synchronous callback failure kept original exception; no double release");}
        second.release();
        System.out.println("BATTLEGEAR_NATIVE_PACKET_DISPATCH_COMPONENT_PASS detached_payload=1 released=1 rerun_rejected=1 exception_safe=1");
    }
}
