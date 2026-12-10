package mods.battlegear2.enchantments;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;

/** Benchmark-only remapping of known resolved old enchantment coordinates. */
public final class NativeLegacyEnchantmentImage {
    private final Map<Integer,Integer> ids;
    private NativeLegacyEnchantmentImage(Map<Integer,Integer> ids) {this.ids=ids;}

    /** Only use a verified source-era registry/config; never infer IDs from output. */
    public static NativeLegacyEnchantmentImage forVerified189Registry(Map<Integer,Integer> mapping) {
        Objects.requireNonNull(mapping,"verified source registry");
        Map<Integer,Integer> stable=new HashMap<>();
        Set<Integer> outputs=new HashSet<>();
        for (Map.Entry<Integer,Integer> e:mapping.entrySet()) {
            int oldId=e.getKey(),newId=e.getValue();
            if (oldId<0 || oldId>255 || newId<0 || newId>Short.MAX_VALUE || !outputs.add(newId))
                throw new IllegalArgumentException("Invalid or colliding native enchantment coordinate");
            stable.put(oldId,newId);
        }
        return new NativeLegacyEnchantmentImage(stable);
    }

    /** Bit-for-bit preserves unknown tags; remaps each short independently, never cascades. */
    public NBTTagCompound remapCopy(NBTTagCompound sourceEraItemTag) {
        final NBTTagCompound image=sourceEraItemTag.copy();
        copyList(image,"ench");
        copyList(image,"StoredEnchantments");
        return image;
    }

    private void copyList(NBTTagCompound image,String key) {
        if(!image.hasKey(key,9))return;
        NBTTagList records=(NBTTagList)image.getTag(key);
        if(records.tagCount()==0 || records.getTagType()!=10)return;
        Map<Integer,Integer> targetOwners=new HashMap<>();
        for(int i=0;i<records.tagCount();i++) {
            NBTTagCompound record=records.getCompoundTagAt(i);
            if(!record.hasKey("id",2))continue;
            final int previous=record.getShort("id");
            final int target=ids.getOrDefault(previous,previous);
            Integer owner=targetOwners.putIfAbsent(target,previous);
            if(owner!=null && owner!=previous)
                throw new IllegalArgumentException("Resolved enchantment collides with preserved source coordinate");
            if(target!=previous)record.setShort("id",(short)target);
        }
    }
}
