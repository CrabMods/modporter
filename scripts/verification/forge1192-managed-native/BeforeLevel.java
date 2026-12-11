package com.modporter.fixture.packversion.mixin;
import net.minecraft.server.Main;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value=Main.class,remap=false)
public abstract class BeforeLevel{
 @Inject(method="main([Ljava/lang/String;)V",at=@At(value="INVOKE",target="Lnet/minecraftforge/server/loading/ServerModLoader;load()V",shift=At.Shift.AFTER),cancellable=true,remap=false,require=1)
 private static void scope(String[] args,CallbackInfo ci){try{com.modporter.fixture.packversion.CountProbe.afterNative();}catch(Exception e){throw new IllegalStateException(e);}ci.cancel();}
}
