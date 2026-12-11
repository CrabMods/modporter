package com.modporter.compat.forge1192.loot;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.levelgen.RandomSupport;
import net.minecraft.world.level.levelgen.XoroshiroRandomSource;
public final class NamedLootSeed1192 {
    private NamedLootSeed1192() {}
    public static XoroshiroRandomSource initial(long worldSeed, ResourceLocation key) {
        final byte[] hash;
        try {
            hash = MessageDigest.getInstance("MD5")
                .digest(key.toString().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("Required MD5 seed hash unavailable", unavailable);
        }
        ByteBuffer bytes = ByteBuffer.wrap(hash);
        long lo = worldSeed ^ RandomSupport.SILVER_RATIO_64;
        long hi = lo + RandomSupport.GOLDEN_RATIO_64;
        return new XoroshiroRandomSource(RandomSupport.mixStafford13(lo ^ bytes.getLong()),
            RandomSupport.mixStafford13(hi ^ bytes.getLong()));
    }

}
