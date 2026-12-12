package com.modporter.rules.forge1182to1192;

import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;

/** Shared pin authority for the two audited, composable Forge compiler projections. */
final class HistoricRegistryAndTickClasspath {
    private record Side(String enchantment,String tick,String entity,String chunk,String compound,String effect,String serializer,String sharedResourceLocation,List<String> nativePrefix,Map<String,Set<String>> roles){}
    private static final Side OLD=new Side("d0a075da714852ec265db7aa18b181be674c6c215455fcb60250cc88fc74fd5f","49c7032332625150685d6d0c2f44b95eb26fcca19c75ba6cf109717c1c56dc28","60a85ad87fd592f4e999eac086f9665892515d911eb4962b8fcc1e50bdab5756","df43ed3b86029f742008cc274b07735753005d581e9f9f6a67820049fd6bd6a7","7642bd2edd351d513f000fc89e9b171e2a8cef1dfd8ebde8acd759af98036ade","0d884a81c1776bbe995950e7784a4a593e81e10d7286d734e7ab2369cfc767cd","b04b21e615eb0ce97c244b9076cb93c1c092520a92b627814b9e26fe7efa9082","b9a5f0f35bc81a7e4aaf38f8d0e9f7f18b61dded89039e4ad2a01efbe4318270",
        List.of("4993f609d3a36a79be1d097cddd26b70b408110072852c669feaa47e0d4033ab","21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be","df22490651a6fe07a0996c3cf59a89df0b1e74579418be98aba0ccdc7b16ab7d"), Map.of(
        "df43ed3b86029f742008cc274b07735753005d581e9f9f6a67820049fd6bd6a7",classes("net/minecraft/world/level/chunk/ChunkAccess","net/minecraft/world/level/ChunkPos"),
        "60a85ad87fd592f4e999eac086f9665892515d911eb4962b8fcc1e50bdab5756",classes("net/minecraft/world/entity/Entity","net/minecraft/world/entity/Entity$RemovalReason"),
        "d0a075da714852ec265db7aa18b181be674c6c215455fcb60250cc88fc74fd5f",classes("net/minecraft/core/Registry","net/minecraft/resources/ResourceLocation","net/minecraft/world/item/enchantment/Enchantment"),
        "49c7032332625150685d6d0c2f44b95eb26fcca19c75ba6cf109717c1c56dc28",classes("net/minecraft/resources/ResourceLocation","net/minecraft/server/level/ServerLevel","net/minecraft/world/level/Level"),
        "4993f609d3a36a79be1d097cddd26b70b408110072852c669feaa47e0d4033ab",classes("net/minecraft/world/effect/MobEffectInstance","net/minecraft/nbt/CompoundTag","net/minecraft/world/level/chunk/ChunkAccess","net/minecraft/server/level/ServerPlayer","net/minecraft/world/entity/player/Player","net/minecraft/world/entity/Entity","net/minecraft/world/entity/Entity$RemovalReason","net/minecraft/core/Registry","net/minecraft/resources/ResourceLocation","net/minecraft/server/level/ServerLevel","net/minecraft/world/item/enchantment/Enchantment","net/minecraft/world/level/Level"),
        "21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be",classes("net/minecraft/network/syncher/EntityDataSerializer","net/minecraft/world/effect/MobEffectInstance","net/minecraft/nbt/CompoundTag","net/minecraft/world/level/chunk/ChunkAccess","net/minecraft/world/level/ChunkPos","net/minecraft/server/level/ServerPlayer","net/minecraft/world/entity/player/Player","net/minecraft/world/entity/Entity","net/minecraft/world/entity/Entity$RemovalReason","net/minecraft/world/level/LevelAccessor","net/minecraft/core/Registry","net/minecraft/resources/ResourceLocation","net/minecraft/server/level/ServerLevel","net/minecraft/world/item/enchantment/Enchantment","net/minecraft/world/level/Level"),
        "df22490651a6fe07a0996c3cf59a89df0b1e74579418be98aba0ccdc7b16ab7d",classes("net/minecraftforge/registries/DeferredRegister","net/minecraftforge/registries/ForgeRegistries","net/minecraftforge/registries/ForgeRegistries$Keys","net/minecraftforge/registries/DataSerializerEntry","net/minecraftforge/fluids/FluidAttributes","net/minecraftforge/event/entity/living/PotionEvent","net/minecraftforge/event/entity/living/PotionEvent$PotionAddedEvent","net/minecraftforge/event/entity/living/PotionEvent$PotionApplicableEvent","net/minecraftforge/event/entity/living/PotionEvent$PotionExpiryEvent","net/minecraftforge/event/entity/living/PotionEvent$PotionRemoveEvent","net/minecraftforge/event/world/ChunkEvent","net/minecraftforge/event/world/ChunkEvent$Load","net/minecraftforge/event/world/ChunkEvent$Unload","net/minecraftforge/event/entity/living/LivingEvent","net/minecraftforge/event/entity/player/PlayerEvent","net/minecraftforge/event/entity/player/PlayerEvent$StartTracking","net/minecraftforge/event/entity/player/PlayerEvent$Clone","net/minecraftforge/event/entity/player/PlayerEvent$PlayerLoggedOutEvent","net/minecraftforge/event/entity/player/PlayerEvent$StopTracking","net/minecraftforge/event/entity/EntityEvent","net/minecraftforge/event/entity/EntityLeaveWorldEvent","net/minecraftforge/event/world/WorldEvent","net/minecraftforge/event/world/WorldEvent$Load","net/minecraftforge/event/world/WorldEvent$Unload","net/minecraftforge/event/world/WorldEvent$Save","net/minecraftforge/event/world/WorldEvent$CreateSpawnPosition","net/minecraftforge/event/world/WorldEvent$PotentialSpawns","net/minecraftforge/common/MinecraftForge","net/minecraftforge/event/ForgeEventFactory","net/minecraftforge/event/TickEvent","net/minecraftforge/event/TickEvent$ClientTickEvent","net/minecraftforge/event/TickEvent$Phase","net/minecraftforge/event/TickEvent$PlayerTickEvent","net/minecraftforge/event/TickEvent$RenderTickEvent","net/minecraftforge/event/TickEvent$ServerTickEvent","net/minecraftforge/event/TickEvent$Type","net/minecraftforge/event/TickEvent$WorldTickEvent","net/minecraftforge/fml/event/lifecycle/FMLCommonSetupEvent","net/minecraftforge/fml/event/lifecycle/ParallelDispatchEvent","net/minecraftforge/registries/ForgeRegistryEntry","net/minecraftforge/registries/IForgeRegistryEntry"),
        "81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9",classes("net/minecraftforge/eventbus/api/Cancelable","net/minecraftforge/eventbus/api/Event","net/minecraftforge/eventbus/api/EventPriority","net/minecraftforge/eventbus/api/IEventBus"),
        "7f03c6bf7c0dec61ee9fed43530b9de899f9634a17620be67f25558c8f965905",classes("net/minecraftforge/fml/common/Mod","net/minecraftforge/fml/javafmlmod/FMLJavaModLoadingContext"),
        "45d4462447ea50c19351436fad966618335adabb54a844cfe9bb6602bfc4365c",classes("net/minecraftforge/fml/LogicalSide")));
    private static final Side NEW=new Side("c3e9e6f7a6ef45f593f62a074e26bc3ef07406364bb9792a54c84d3e8a1e1319","0388443f2996fdf35c4fc4845680b1e49a32642e58f0fce5fe8d2f13b9a1b290","90fdf18b3d55952c457a9aeed5613e59c400b393f66acbb3c74c8c52c60aacac","05df41c1d5d7e984e7a44cbf6b50331489917dcaf8916a08ab2a0ae839a97e4f","ed539ae12c80f862759806a74931c841be3699d733c09a335796e9858d248372","5d5e90cdd03cff52e46a7a09af85e11d0ae456871c8183d934ce576a98772607","59fe27dbe97838136f2b4516a7b18b36be9af4d8b831b5d45c32485826f3e42e","27c853cdfc5c71744bc2022045da6b00a0f1eda8219d8e3880aac5b4ab672733",
        List.of("6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2","18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a","a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75"), Map.of(
        "05df41c1d5d7e984e7a44cbf6b50331489917dcaf8916a08ab2a0ae839a97e4f",classes("net/minecraft/world/level/chunk/ChunkAccess","net/minecraft/world/level/ChunkPos"),
        "90fdf18b3d55952c457a9aeed5613e59c400b393f66acbb3c74c8c52c60aacac",classes("net/minecraft/world/entity/Entity","net/minecraft/world/entity/Entity$RemovalReason"),
        "c3e9e6f7a6ef45f593f62a074e26bc3ef07406364bb9792a54c84d3e8a1e1319",classes("net/minecraft/core/Registry","net/minecraft/resources/ResourceLocation","net/minecraft/world/item/enchantment/Enchantment"),
        "0388443f2996fdf35c4fc4845680b1e49a32642e58f0fce5fe8d2f13b9a1b290",classes("net/minecraft/resources/ResourceLocation","net/minecraft/server/level/ServerLevel","net/minecraft/world/level/Level"),
        "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2",classes("net/minecraft/world/effect/MobEffectInstance","net/minecraft/nbt/CompoundTag","net/minecraft/world/level/chunk/ChunkAccess","net/minecraft/server/level/ServerPlayer","net/minecraft/world/entity/player/Player","net/minecraft/world/entity/Entity","net/minecraft/world/entity/Entity$RemovalReason","net/minecraft/core/Registry","net/minecraft/resources/ResourceLocation","net/minecraft/server/level/ServerLevel","net/minecraft/world/item/enchantment/Enchantment","net/minecraft/world/level/Level"),
        "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a",classes("net/minecraft/network/syncher/EntityDataSerializer","net/minecraft/world/effect/MobEffectInstance","net/minecraft/nbt/CompoundTag","net/minecraft/world/level/chunk/ChunkAccess","net/minecraft/world/level/ChunkPos","net/minecraft/server/level/ServerPlayer","net/minecraft/world/entity/player/Player","net/minecraft/world/entity/Entity","net/minecraft/world/entity/Entity$RemovalReason","net/minecraft/world/level/LevelAccessor","net/minecraft/core/Registry","net/minecraft/resources/ResourceLocation","net/minecraft/server/level/ServerLevel","net/minecraft/world/item/enchantment/Enchantment","net/minecraft/world/level/Level"),
        "a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75",classes("net/minecraftforge/registries/DeferredRegister","net/minecraftforge/registries/ForgeRegistries","net/minecraftforge/registries/ForgeRegistries$Keys","net/minecraftforge/fluids/FluidType","net/minecraftforge/event/entity/living/MobEffectEvent","net/minecraftforge/event/entity/living/MobEffectEvent$Added","net/minecraftforge/event/entity/living/MobEffectEvent$Applicable","net/minecraftforge/event/entity/living/MobEffectEvent$Expired","net/minecraftforge/event/entity/living/MobEffectEvent$Remove","net/minecraftforge/event/level/ChunkEvent","net/minecraftforge/event/level/ChunkEvent$Load","net/minecraftforge/event/level/ChunkEvent$Unload","net/minecraftforge/event/entity/living/LivingEvent","net/minecraftforge/event/entity/player/PlayerEvent","net/minecraftforge/event/entity/player/PlayerEvent$StartTracking","net/minecraftforge/event/entity/player/PlayerEvent$Clone","net/minecraftforge/event/entity/player/PlayerEvent$PlayerLoggedOutEvent","net/minecraftforge/event/entity/player/PlayerEvent$StopTracking","net/minecraftforge/event/entity/EntityEvent","net/minecraftforge/event/entity/EntityLeaveLevelEvent","net/minecraftforge/event/level/LevelEvent","net/minecraftforge/event/level/LevelEvent$Load","net/minecraftforge/event/level/LevelEvent$Unload","net/minecraftforge/event/level/LevelEvent$Save","net/minecraftforge/event/level/LevelEvent$CreateSpawnPosition","net/minecraftforge/event/level/LevelEvent$PotentialSpawns","net/minecraftforge/common/MinecraftForge","net/minecraftforge/event/ForgeEventFactory","net/minecraftforge/event/TickEvent","net/minecraftforge/event/TickEvent$ClientTickEvent","net/minecraftforge/event/TickEvent$LevelTickEvent","net/minecraftforge/event/TickEvent$Phase","net/minecraftforge/event/TickEvent$PlayerTickEvent","net/minecraftforge/event/TickEvent$RenderTickEvent","net/minecraftforge/event/TickEvent$ServerTickEvent","net/minecraftforge/event/TickEvent$Type","net/minecraftforge/fml/event/lifecycle/FMLCommonSetupEvent","net/minecraftforge/fml/event/lifecycle/ParallelDispatchEvent"),
        "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897",classes("net/minecraftforge/eventbus/api/Cancelable","net/minecraftforge/eventbus/api/Event","net/minecraftforge/eventbus/api/EventPriority","net/minecraftforge/eventbus/api/IEventBus"),
        "5952204ba4db34b9c0066988a5994f8eb414b32e970e7d2a03fd7dfe7a91877f",classes("net/minecraftforge/fml/common/Mod","net/minecraftforge/fml/javafmlmod/FMLJavaModLoadingContext"),
        "2695a3da2aae8e012a70530ca7e9ba3a537d6dc91f9c9ee97ae1fb8ec4cbb1c2",classes("net/minecraftforge/fml/LogicalSide")));
    private static final Set<String> SERIALIZER=classes("net/minecraft/network/syncher/EntityDataSerializer");
    private static final Set<String> EFFECT=classes("net/minecraft/world/effect/MobEffectInstance");
    private static final Set<String> PERSISTENT=classes("net/minecraft/nbt/CompoundTag");
    private static final Set<String> WATCHED=java.util.stream.Stream.concat(OLD.roles().values().stream(),NEW.roles().values().stream())
        .flatMap(Collection::stream).collect(java.util.stream.Collectors.toUnmodifiableSet());
    static List<Path> admit(Path manifest,String expected,boolean historical,boolean levelTick)throws Exception{
        return admit(manifest,expected,historical,levelTick,false,false,false,false,false,levelTick?"private level tick":"enchantment key");
    }

    static List<Path> admitLifetime(Path manifest,String expected,boolean historical)throws Exception {
        return admit(manifest,expected,historical,true,false,false,false,false,false,"private level lifetime");
    }

    static List<Path> admitTracking(Path manifest,String expected,boolean historical)throws Exception {
        return admit(manifest,expected,historical,true,true,false,false,false,false,"private start tracking");
    }

    static List<Path> admitLeave(Path manifest,String expected,boolean historical)throws Exception {
        return admit(manifest,expected,historical,true,true,false,false,false,false,"private entity leave");
    }

    static List<Path> admitChunk(Path manifest,String expected,boolean historical)throws Exception {
        return admit(manifest,expected,historical,true,false,true,false,false,false,"private chunk lifetime");
    }

    static List<Path> admitLogout(Path manifest,String expected,boolean historical)throws Exception {
        return admit(manifest,expected,historical,true,true,false,false,false,false,"private player logout");
    }

    static List<Path> admitClone(Path manifest,String expected,boolean historical)throws Exception {
        return admit(manifest,expected,historical,true,true,false,true,false,false,"private clone persistence");
    }

    static List<Path> admitFluidVolume(Path manifest,String expected,boolean historical)throws Exception {
        return admit(manifest,expected,historical,true,false,false,false,false,false,"native bucket volume");
    }

    static List<Path> admitEffectAdded(Path manifest,String expected,boolean historical)throws Exception {
        return admit(manifest,expected,historical,true,true,false,false,true,false,"private Added effect");
    }

    static List<Path> admitEntitySerializer(Path manifest,String expected,boolean historical)throws Exception {
        return admit(manifest,expected,historical,true,false,false,false,false,true,"private entity data serializer");
    }

    private static List<Path> admit(Path manifest,String expected,boolean historical,boolean levelTick,boolean requireEntity,boolean requireChunk,boolean requireCompound,boolean requireEffect,boolean requireSerializer,String label)throws Exception {
        var side=historical?OLD:NEW;
        var own=levelTick?side.tick():side.enchantment();
        var companion=levelTick?side.enchantment():side.tick();
        var file=physical(manifest);
        require(expected.matches("[0-9a-f]{64}")&&Files.size(file)<=65_536,"Invalid "+label+" compile manifest");
        byte[] raw;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65_537);}
        require(raw.length<=65_536&&expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))),
            label+" compile manifest digest mismatch");
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var body=new String(raw,utf8);
        require(Arrays.equals(raw,body.getBytes(utf8)),"Invalid "+label+" compile manifest encoding");
        var roles=side.roles();
        var first=new ArrayList<String>();first.add(own);first.addAll(side.nativePrefix());
        boolean paired=false, entityProjection=false, chunkProjection=false, compoundProjection=false, effectProjection=false, serializerProjection=false;
        var out=new ArrayList<Path>();var seen=new HashSet<String>();long bytes=0;
        for(String row:body.lines().toList()){
            var parts=row.split("\\t",-1);
            require(parts.length==2&&parts[0].matches("[0-9a-f]{64}")&&out.size()<100,"Malformed "+label+" compile manifest entry");
            var binary=physical(Path.of(parts[1]));
            require((bytes+=Files.size(binary))<450_000_000&&parts[0].equals(sha(binary)),"Unverified "+label+" compile operand");
            for(var prior:out)require(!Files.isSameFile(prior,binary),"Duplicate "+label+" compile operand");
            boolean isCompanion=parts[0].equals(companion);
            if(parts[0].equals(side.serializer())){
                require(!serializerProjection&&out.size()==1+(paired?1:0)+(entityProjection?1:0)+(chunkProjection?1:0)+(compoundProjection?1:0)+(effectProjection?1:0),
                    label+" serializer projection must follow the authorized named projections");
                serializerProjection=true;
            } else if(parts[0].equals(side.effect())){
                require(!effectProjection&&!serializerProjection&&out.size()==1+(paired?1:0)+(entityProjection?1:0)+(chunkProjection?1:0)+(compoundProjection?1:0),
                    label+" effect projection must follow the authorized named projections");
                effectProjection=true;
            } else if(parts[0].equals(side.compound())){
                require(!compoundProjection&&!effectProjection&&!serializerProjection&&out.size()==1+(paired?1:0)+(entityProjection?1:0)+(chunkProjection?1:0),
                    label+" CompoundTag projection must follow the authorized named projections");
                compoundProjection=true;
            } else if(parts[0].equals(side.chunk())) {
                require(!chunkProjection&&!compoundProjection&&!effectProjection&&!serializerProjection&&out.size()==1+(paired?1:0)+(entityProjection?1:0),
                    label+" chunk projection must follow the authorized named projections");
                chunkProjection=true;
            } else if(parts[0].equals(side.entity())) {
                require(!entityProjection&&!chunkProjection&&!compoundProjection&&!effectProjection&&!serializerProjection&&out.size()==(paired?2:1),label+" entity projection must follow the authorized named projections");
                entityProjection=true;
            } else if(isCompanion) {
                require(out.size()==1&&!paired&&!entityProjection&&!chunkProjection&&!compoundProjection&&!effectProjection&&!serializerProjection,label+" companion must follow its exact primary projection");
                var expectedShared=side.sharedResourceLocation();
                require(expectedShared.equals(sharedSha(out.get(0)))&&expectedShared.equals(sharedSha(binary)),
                    label+" overlapping native ResourceLocation bytecode differs");
                paired=true;
            } else {
                int index=out.size()-(paired?1:0)-(entityProjection?1:0)-(chunkProjection?1:0)-(compoundProjection?1:0)-(effectProjection?1:0)-(serializerProjection?1:0);
                if(index<first.size())require(parts[0].equals(first.get(index)),label+" class role precedence changed");
            }
            var exp=parts[0].equals(side.serializer())?SERIALIZER:parts[0].equals(side.effect())?EFFECT:parts[0].equals(side.compound())?PERSISTENT:roles.getOrDefault(parts[0],Set.of());
            require(jarRoles(binary,WATCHED).equals(exp),"Foreign or incomplete "+label+" compile role");
            if(!exp.isEmpty())require(seen.add(parts[0]),"Duplicate "+label+" compile role");
            out.add(binary);
        }
        var required=new HashSet<>(roles.keySet());
        if(!paired)required.remove(companion);
        require(!requireEntity||entityProjection,label+" missing verified Entity/RemovalReason named projection");
        if(!entityProjection)required.remove(side.entity());
        require(!requireChunk||chunkProjection,label+" missing verified ChunkAccess/ChunkPos named projection");
        if(!chunkProjection)required.remove(side.chunk());
        require(!requireCompound||compoundProjection,label+" missing verified CompoundTag named projection");
        require(!requireEffect||effectProjection,label+" missing verified MobEffectInstance named projection");
        require(!requireSerializer||serializerProjection,label+" missing verified EntityDataSerializer named projection");
        require(seen.containsAll(required),"Missing "+label+" compile role");
        return List.copyOf(out);
    }
    /**
     * A different, closed compiler scope: Forge 40.3.0/43.5.0 universal,
     * official joined SRG, EventBus. No Minecraft member-name inference,
     * suffix dependencies, alternate server patch or named SDK substitution.
     */
    static List<Path> admitPlayerTransitions(Path manifest,String expected,boolean historical)throws Exception {
        return admitPinnedCompiler(manifest,expected,historical,PinnedCompiler.TRANSITION);
    }
    /** Exact deterministic owner projections for Entity, LivingEntity and Player plus their nested types.
     * No full named SDK or unremapped SRG artifact can take the named-owner slot. */
    static List<Path> admitPlayerInteractions(Path manifest,String expected,boolean historical)throws Exception {
        return admitPinnedCompiler(manifest,expected,historical,PinnedCompiler.INTERACTION);
    }
    /** Small named ore graph first, original stock roles, exact side-specific DFU codec last. */
    static List<Path> admitPrivateOreEntropy(Path manifest,String expected,boolean historical)throws Exception {
        return admitPinnedCompiler(manifest,expected,historical,PinnedCompiler.ORE_ENTROPY);
    }
    /** Pinned ResourceLocation, stock roles, JEI 9.7/11.81 declaration, DFU and Brigadier. */
    static List<Path> admitJeiRecipeIdentity(Path manifest,String expected,boolean historical)throws Exception {
        return admitPinnedCompiler(manifest,expected,historical,PinnedCompiler.JEI_IDENTITY);
    }
    static List<Path> admitJeiIngredients(Path manifest,String expected,boolean historical)throws Exception {
        return admitPinnedCompiler(manifest,expected,historical,PinnedCompiler.JEI_INGREDIENTS);
    }
    static List<Path> admitStaticResourceKeys(Path manifest,String expected,boolean historical)throws Exception {
        return admitPinnedCompiler(manifest,expected,historical,PinnedCompiler.RESOURCE_KEYS);
    }
    /** Separate full, named ForgeGradle 5.1.77 builds plus codec, command, Guava and Gson. */
    static List<Path> admitModelResources(Path manifest,String expected,boolean historical)throws Exception {
        return admitPinnedCompiler(manifest,expected,historical,PinnedCompiler.MODEL_RESOURCES);
    }
    private enum PinnedCompiler { MODEL_RESOURCES, RESOURCE_KEYS, TRANSITION, INTERACTION, ORE_ENTROPY, JEI_IDENTITY, JEI_INGREDIENTS }
    private static List<Path> admitPinnedCompiler(Path manifest,String expected,boolean historical,
                                                 PinnedCompiler profile)throws Exception {
        var file=physical(manifest);
        require(expected.matches("[0-9a-f]{64}")&&Files.size(file)<=65536,"Invalid scoped compiler manifest");
        byte[] raw;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65537);}
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var body=new String(raw,utf8);
        require(raw.length<=65536&&Arrays.equals(raw,body.getBytes(utf8))&&
            expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))),
            "Scoped compiler manifest digest or encoding mismatch");
        var pins=historical?List.of(
            "593a438cd5bb93c6165a969d9a508a77d37ef22855ee8fa7c17c8a1a2ee84697",
            "6b7e7177c539669b891fdc5f8ae83cc5500cf235d71d0d2dc3b2ca412376d5b5",
            "81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9"):List.of(
            "a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75",
            "81e0cd298805651b982b3db3e024b22692b1d4ec426eeafb3e8bdb03f0be08e9",
            "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897");
        if(profile==PinnedCompiler.MODEL_RESOURCES){
            var sdk=historical?"eb9a1d21baa1c1e97813be474d66f27e1da908c177e8aeb831290a357fe35bba":
                "03abb3b7f7ebbf59ecd1dbf2c2c0321e8918168a2bc90842c930864fc30ed7f2";
            var codec=historical?"fef342ed9e0bc30de8bd900559e719eac3585ee10c2961a4ebf19fc49a83054f":
                "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d";
            pins=List.of(sdk,codec,"edc4926aa4b49010f6e7ac46efd623fb38f9517344d26f6251d79a26a9738c0b",
                "d5be94d65e87bd219fb3193ad1517baa55a3b88fc91d21cf735826ab5af087b9",
                "d3999291855de495c94c743761b8ab5176cfeabe281a5ab0d8e8d45326fd703e");
        }else if(profile==PinnedCompiler.INTERACTION){
            var named=historical?"3df507e882ab466faa812878fd48d5ee425bd3770ee7e9435ec123b4dd6c6df1":
                "bbb7e98481b0f8bce39f2abc553e030b6b3a9531fd92fe35879333526d1b4faa";
            pins=List.of(named,pins.get(0),pins.get(1),pins.get(2));
        }else if(profile==PinnedCompiler.RESOURCE_KEYS||profile==PinnedCompiler.JEI_IDENTITY||profile==PinnedCompiler.JEI_INGREDIENTS){
            var named=historical?"14ece6bafc0fc855f927b475572cf9ec62ba9ca2be026b89d708f0411c7abe73":
                "9d389e5f7b2127835e3e0517882a08baf9d00e6d550a51b5cf1e004dd5d72794";
            var jei=historical?"2a385da4c950cba00c25ff55b250cff5fa4f36fbc71d8d6cf737d26fdd1788bd":
                "9fcd511403b409cdfc8e842e3f62d66e4d4c3c6c9fe2f4284919b4ca9848ab61";
            var codec=historical?"fef342ed9e0bc30de8bd900559e719eac3585ee10c2961a4ebf19fc49a83054f":
                "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d";
            var brigadier="edc4926aa4b49010f6e7ac46efd623fb38f9517344d26f6251d79a26a9738c0b";
            // The historic release contains both roles. The target API is split into two publisher jars.
            var forgeApi="2fe9dcd7bbbf513f3122eb8b5f5fd3e901de7776a711ec7eb13b0645a2394597";
            pins=profile==PinnedCompiler.RESOURCE_KEYS?
                List.of(named,pins.get(0),pins.get(1),pins.get(2),codec,brigadier):
                profile==PinnedCompiler.JEI_INGREDIENTS&&!historical?
                List.of(named,pins.get(0),pins.get(1),pins.get(2),jei,codec,brigadier,forgeApi):
                List.of(named,pins.get(0),pins.get(1),pins.get(2),jei,codec,brigadier);
        }else if(profile==PinnedCompiler.ORE_ENTROPY){
            var named=historical?"beb8f14d6aa50534d5c7601c1d4501430688f35a30f928654e3997705d9e4c9c":
                "e5e2fad9e17c4cb9256fb522749955552ae261dc9500f03d7b229d7655276649";
            var codec=historical?"fef342ed9e0bc30de8bd900559e719eac3585ee10c2961a4ebf19fc49a83054f":
                "d1990b4801ee970f211dd507d0f7f299e86af36f6330da83cfba87a8ddf4076d";
            pins=List.of(named,pins.get(0),pins.get(1),pins.get(2),codec);
        }
        var rows=body.lines().toList();
        require(rows.size()==pins.size(),"Unexpected scoped compiler operand count");
        var result=new ArrayList<Path>();
        for(int i=0;i<rows.size();i++){
            var parts=rows.get(i).split("\t",-1);
            require(parts.length==2&&pins.get(i).equals(parts[0]),"Unexpected scoped compiler role or ordering");
            var jar=physical(Path.of(parts[1]));
            require(Files.size(jar)<32_000_000&&pins.get(i).equals(sha(jar)),"Unverified scoped compiler operand");
            try(var archive=new JarFile(jar.toFile(),false)){
                var mf=archive.getManifest();
                require(mf==null||mf.getMainAttributes().getValue("Class-Path")==null,"Implicit scoped compiler classpath");
            }
            result.add(jar);
        }
        return List.copyOf(result);
    }

    private enum ActorManifest { CRAFT, DAMAGE, ANVIL, FINAL_DAMAGE, REMAINDER, BLOCK_PATH, ITEM_MAXIMUM, FRESH_MODEL_DATA, SHARED_LEGACY_TOOL }

    /** Admit exact original/target stock owner roles for the Craft actor ABI proof. */
    static List<Path> admitCraftResult(Path manifest,String expected,boolean historical)throws Exception {
        return admitGuardedEventActor(manifest,expected,historical,ActorManifest.CRAFT);
    }

    static List<Path> admitDamageActor(Path manifest,String expected,boolean historical)throws Exception {
        return admitGuardedEventActor(manifest,expected,historical,ActorManifest.DAMAGE);
    }

    static List<Path> admitAnvilRepair(Path manifest,String expected,boolean historical)throws Exception {
        return admitGuardedEventActor(manifest,expected,historical,ActorManifest.ANVIL);
    }

    static List<Path> admitFinalDamageActor(Path manifest,String expected,boolean historical)throws Exception {
        return admitGuardedEventActor(manifest,expected,historical,ActorManifest.FINAL_DAMAGE);
    }

    static List<Path> admitPrivateCraftRemainder(Path manifest,String expected,boolean historical)throws Exception {
        return admitGuardedEventActor(manifest,expected,historical,ActorManifest.REMAINDER);
    }

    static List<Path> admitBlockPathBridge(Path manifest,String expected,boolean historical)throws Exception {
        return admitGuardedEventActor(manifest,expected,historical,ActorManifest.BLOCK_PATH);
    }

    static List<Path> admitItemStackLimitBridge(Path manifest,String expected,boolean historical)throws Exception {
        return admitGuardedEventActor(manifest,expected,historical,ActorManifest.ITEM_MAXIMUM);
    }

    static List<Path> admitFreshModelData(Path manifest,String expected,boolean historical)throws Exception {
        return admitGuardedEventActor(manifest,expected,historical,ActorManifest.FRESH_MODEL_DATA);
    }

    static List<Path> admitSharedLegacyTool(Path manifest,String expected,boolean historical)throws Exception {
        return admitGuardedEventActor(manifest,expected,historical,ActorManifest.SHARED_LEGACY_TOOL);
    }

    private static List<Path> admitGuardedEventActor(Path manifest,String expected,boolean historical,ActorManifest mode)throws Exception {
        var file=physical(manifest);
        require(expected.matches("[0-9a-f]{64}")&&Files.size(file)<=65_536,"Invalid crafted-result manifest");
        byte[] raw;
        try(var in=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){raw=in.readNBytes(65_537);}
        var utf8=java.nio.charset.StandardCharsets.UTF_8;
        var body=new String(raw,utf8);
        require(raw.length<=65_536&&Arrays.equals(raw,body.getBytes(utf8))&&
            expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw))),
            "Crafted-result compiler manifest digest or encoding mismatch");
        var patch=historical?"4993f609d3a36a79be1d097cddd26b70b408110072852c669feaa47e0d4033ab":
            "6b9bd8f6e6b7e5871d7e35d1d0516a15a76347c2399523826d63551a5d809db2";
        var base=historical?"21e577a279080a511f8349e9293b05ddcbbf4c06c0d4392f313c0404ff5a67be":
            "18c6084b06a112d1480dfd6c37d5ed92c9f8feaba3d8159719e0197813fef97a";
        var forge=historical?"df22490651a6fe07a0996c3cf59a89df0b1e74579418be98aba0ccdc7b16ab7d":
            "a414bf748159d4793cfc7f4bc7f7f1458024f65ca84236dc9e7d43a289251f75";
        var bus=historical?"81f34dea30f014aa45ec172370ae712476a6aa7b887428d9a85f9e2bd8eda2f9":
            "4bc0d5eaa086a4aecc613771fd02ad04373a06e83359185ee87f5caae4f29897";
        var patchNames=classes("net/minecraft/world/entity/Entity","net/minecraft/world/entity/LivingEntity",
            "net/minecraft/world/entity/player/Player","net/minecraft/world/item/ItemStack");
        var baseNames=new HashSet<>(patchNames);baseNames.add("net/minecraft/world/Container.class");
        var forgeNames=new HashSet<>(classes("net/minecraftforge/common/MinecraftForge","net/minecraftforge/event/entity/EntityEvent",
            "net/minecraftforge/event/entity/living/LivingEvent","net/minecraftforge/event/entity/player/PlayerEvent",
            "net/minecraftforge/event/entity/player/PlayerEvent$ItemCraftedEvent"));
        var busNames=classes("net/minecraftforge/eventbus/api/Cancelable","net/minecraftforge/eventbus/api/Event",
            "net/minecraftforge/eventbus/api/EventPriority","net/minecraftforge/eventbus/api/IEventBus");
        if(mode==ActorManifest.BLOCK_PATH){
            var nativeBlocks=classes("net/minecraft/world/level/block/Block","net/minecraft/world/level/block/state/BlockState",
                "net/minecraft/world/level/BlockGetter","net/minecraft/world/entity/Mob","net/minecraft/world/level/pathfinder/BlockPathTypes");
            patchNames=new HashSet<>(patchNames);patchNames.addAll(nativeBlocks);
            baseNames.addAll(nativeBlocks);baseNames.add("net/minecraft/core/BlockPos.class");
            forgeNames.add("net/minecraftforge/common/extensions/IForgeBlock.class");
        }
        if(mode==ActorManifest.FRESH_MODEL_DATA){
            var model="net/minecraftforge/client/model/data/";
            forgeNames.add(model+"ModelProperty.class");
            if(historical)forgeNames.addAll(classes(model+"ModelDataMap",model+"ModelDataMap$Builder",model+"IModelData"));
            else forgeNames.addAll(classes(model+"ModelData",model+"ModelData$Builder"));
        }
        if(mode==ActorManifest.ITEM_MAXIMUM){
            patchNames=new HashSet<>(patchNames);patchNames.add("net/minecraft/world/item/Item.class");
            baseNames.add("net/minecraft/world/item/Item.class");
            forgeNames.add("net/minecraftforge/common/extensions/IForgeItem.class");
        }
        if(mode==ActorManifest.REMAINDER){
            patchNames=new HashSet<>(patchNames);patchNames.add("net/minecraft/world/item/Item.class");
            baseNames.add("net/minecraft/world/item/Item.class");
            forgeNames.addAll(classes("net/minecraftforge/common/ForgeHooks","net/minecraftforge/common/extensions/IForgeItem",
                "net/minecraftforge/common/extensions/IForgeItemStack"));
        }
        if(mode==ActorManifest.ANVIL)forgeNames.add("net/minecraftforge/event/entity/player/AnvilRepairEvent.class");
        if(mode==ActorManifest.FINAL_DAMAGE){
            baseNames.add("net/minecraft/world/damagesource/DamageSource.class");
            forgeNames.add("net/minecraftforge/event/entity/living/LivingDamageEvent.class");
        }
        if(mode==ActorManifest.DAMAGE){
            baseNames.add("net/minecraft/world/damagesource/DamageSource.class");
            forgeNames.add("net/minecraftforge/event/entity/living/LivingAttackEvent.class");
            forgeNames.add("net/minecraftforge/event/entity/living/LivingHurtEvent.class");
        }
        var toolRuntime="b21ba9d0fe1f33b8abe9861dcb4cc4da100ec38d568aa1ddf167228e2690b36a";
        var toolPackage="com/modporter/compat/forge1192/toolaction";
        var toolClasses=classes(toolPackage+"/LegacyToolHooks",toolPackage+"/LegacyToolHooks$OriginalHook");
        if(mode==ActorManifest.SHARED_LEGACY_TOOL){
            patchNames=new HashSet<>(patchNames);
            patchNames.addAll(classes("net/minecraft/world/level/Level","net/minecraft/world/level/block/state/BlockState"));
            baseNames.addAll(patchNames);
            baseNames.addAll(classes("net/minecraft/world/level/block/RotatedPillarBlock","net/minecraft/core/BlockPos",
                "net/minecraft/world/item/context/UseOnContext"));
            forgeNames.addAll(classes("net/minecraftforge/common/extensions/IForgeBlock","net/minecraftforge/common/ToolAction"));
        }
        var roles=new HashMap<>(Map.of(patch,patchNames,base,baseNames,forge,forgeNames,bus,busNames));
        var order=new ArrayList<>(List.of(patch,base,forge,bus));
        if(mode==ActorManifest.SHARED_LEGACY_TOOL&&!historical){
            roles.put(toolRuntime,toolClasses);order.add(toolRuntime);
        }
        var watched=new HashSet<String>();roles.values().forEach(watched::addAll);
        if(mode==ActorManifest.SHARED_LEGACY_TOOL)watched.addAll(toolClasses);
        var seen=new HashSet<String>();var out=new ArrayList<Path>();long total=0;
        for(String line:body.lines().toList()){
            var fields=line.split("\\t",-1);
            require(out.size()<100&&fields.length==2&&fields[0].matches("[0-9a-f]{64}"),
                "Malformed crafted-result manifest entry");
            var binary=physical(Path.of(fields[1]));
            require((total+=Files.size(binary))<450_000_000&&fields[0].equals(sha(binary)),
                "Unverified crafted-result compiler operand");
            for(var prior:out)require(!Files.isSameFile(prior,binary),"Duplicate crafted-result compiler operand");
            if(out.size()<order.size())require(fields[0].equals(order.get(out.size())),"Crafted-result native precedence changed");
            var exp=roles.getOrDefault(fields[0],Set.of());
            require(jarRoles(binary,watched,false).equals(exp),"Foreign or incomplete crafted-result native role");
            if(!exp.isEmpty())require(seen.add(fields[0]),"Duplicate crafted-result native role");
            out.add(binary);
        }
        require(seen.containsAll(roles.keySet()),"Missing crafted-result native role");
        return List.copyOf(out);
    }

    private static Set<String> classes(String... names) {
        var out=new HashSet<String>();
        for(var n:names)out.add(n+".class");
        return Set.copyOf(out);
    }
    private static Set<String> jarRoles(Path artifact,Set<String> watched)throws Exception {
        return jarRoles(artifact,watched,true);
    }
    private static Set<String> jarRoles(Path artifact,Set<String> watched,boolean includeTick)throws Exception {
        var found=new HashSet<String>();
        try(var jar=new JarFile(artifact.toFile(),false)) {
            var manifest=jar.getManifest();
            require(manifest==null||manifest.getMainAttributes().getValue("Class-Path")==null,
                "Implicit private level tick classpath forbidden");
            var entries=jar.entries();
            while(entries.hasMoreElements()) {
                var key=entries.nextElement().getName();
                if(watched.contains(key)||includeTick&&tickFamily(key))require(found.add(key),"Duplicate private level tick class entry");
                var mr="META-INF/versions/";
                if(key.startsWith(mr)){
                    int end=key.indexOf('/',mr.length());
                    require(end<0||!watched.contains(key.substring(end+1))&&(!includeTick||!tickFamily(key.substring(end+1))),"Versioned private level tick class shadow");
                }
            }
        }
        return found;
    }
    private static boolean tickFamily(String path) {
        return (path.startsWith("net/minecraftforge/event/TickEvent$")||
            path.startsWith("net/minecraftforge/event/world/WorldEvent$")||
            path.startsWith("net/minecraftforge/event/level/LevelEvent$")||
            path.startsWith("net/minecraftforge/event/world/ChunkEvent$")||
            path.startsWith("net/minecraftforge/event/level/ChunkEvent$")||
            path.startsWith("net/minecraftforge/event/entity/living/PotionEvent$")||
            path.startsWith("net/minecraftforge/event/entity/living/MobEffectEvent$"))&&path.endsWith(".class");
    }
    static boolean complementary(List<Path> one,List<Path> two) {
        return one.size()==two.size()&&one.size()>5&&one.get(0).equals(two.get(1))&&one.get(1).equals(two.get(0))&&
            one.subList(2,one.size()).equals(two.subList(2,two.size()));
    }

    private static String sharedSha(Path operand)throws Exception {
        try(var jar=new JarFile(operand.toFile(),false)){
            var entry=jar.getJarEntry("net/minecraft/resources/ResourceLocation.class");
            require(entry!=null,"Missing overlapping native ResourceLocation");
            try(var in=jar.getInputStream(entry)) {
                byte[] bytes=in.readNBytes(524289);
                require(bytes.length<=524288,"Excessive overlapping native class bytes");
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            }
        }
    }

    private static Path physical(Path p)throws Exception {
        require(p.isAbsolute()&&p.normalize().equals(p)&&Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)&&p.toRealPath().equals(p),
            "Nonphysical private level tick evidence operand");
        return p;
    }
    private static String sha(Path p)throws Exception {
        var state=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){
            var b=new byte[65_536];for(int n;(n=in.read(b))>=0;)state.update(b,0,n);
        }
        return HexFormat.of().formatHex(state.digest());
    }
    private static void require(boolean ok,String cause){if(!ok)throw new IllegalArgumentException(cause);}
}
