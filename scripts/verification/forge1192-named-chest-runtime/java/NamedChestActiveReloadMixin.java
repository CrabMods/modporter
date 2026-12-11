package com.modporter.compat.forge1192.loot.mixin;

import java.util.Map;
import com.google.common.collect.ImmutableMap;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.modporter.compat.forge1192.loot.ReviewedLootDecodeScope1192;
import com.modporter.compat.forge1192.loot.ReviewedLootReload1192;
import com.modporter.compat.forge1192.loot.NamedChestOwnerResourcePlan;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.level.storage.loot.LootTables;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraftforge.common.ForgeHooks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Native reload of separately approved, immutable winning resources. */
@Mixin(value=LootTables.class,remap=false)
abstract class NamedChestActiveReloadMixin {
    @Unique private ReviewedLootReload1192 modporter$approvedSnapshot;
    @Inject(method="m_5787_(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
        at=@At("HEAD"),require=1,remap=false)
    private void modporter$verifySelectedInput(Map<ResourceLocation,JsonElement> prepared, ResourceManager manager,
            ProfilerFiller profiler, CallbackInfo info){
        this.modporter$approvedSnapshot=null;
        var allowed=NamedChestOwnerResourcePlan.installed();
        if(!allowed.isEmpty()) this.modporter$approvedSnapshot=ReviewedLootReload1192.prepare(manager,prepared,allowed);
    }
    @Inject(method="m_5787_(Ljava/util/Map;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
        at=@At("RETURN"),require=1,remap=false)
    private void modporter$clearSelectedInput(Map<ResourceLocation,JsonElement> prepared, ResourceManager manager,
            ProfilerFiller profiler, CallbackInfo info){this.modporter$approvedSnapshot=null;}
    @Redirect(method="lambda$apply$0(Lnet/minecraft/server/packs/resources/ResourceManager;Lcom/google/common/collect/ImmutableMap$Builder;Lnet/minecraft/resources/ResourceLocation;Lcom/google/gson/JsonElement;)V",
        at=@At(value="INVOKE",target="Lnet/minecraftforge/common/ForgeHooks;loadLootTable(Lcom/google/gson/Gson;Lnet/minecraft/resources/ResourceLocation;Lcom/google/gson/JsonElement;ZLnet/minecraft/world/level/storage/loot/LootTables;)Lnet/minecraft/world/level/storage/loot/LootTable;",remap=false),
        require=1,expect=1,remap=false)
    private LootTable modporter$oneReviewedDecode(Gson gson,ResourceLocation id,JsonElement source,boolean builtin,LootTables tables,
            ResourceManager actualManager,ImmutableMap.Builder<ResourceLocation,LootTable> result,ResourceLocation currentId,JsonElement prepared) {
        var scope=this.modporter$approvedSnapshot;
        if(scope!=null && scope.containsExact(actualManager,id,prepared)){
            if (source!=prepared || !currentId.equals(id)) throw new IllegalStateException("Native operand identity differs");
            return ReviewedLootDecodeScope1192.decodeOnce(id,source,()->ForgeHooks.loadLootTable(gson,id,source,builtin,tables));
        }
        return ForgeHooks.loadLootTable(gson,id,source,builtin,tables);
    }
}
