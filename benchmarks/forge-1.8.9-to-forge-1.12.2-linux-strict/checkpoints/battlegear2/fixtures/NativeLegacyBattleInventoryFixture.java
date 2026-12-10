import mods.battlegear2.api.core.NativeLegacyBattleInventory;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.util.EnumHand;

public final class NativeLegacyBattleInventoryFixture {
    private static NBTTagCompound tag(int slot, String id) {
        NBTTagCompound t = new NBTTagCompound();
        t.setByte("Slot",(byte)slot); t.setString("id",id); return t;
    }
    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    public static void main(String[] args) {
        NBTTagList old = new NBTTagList();
        old.appendTag(tag(36,"maininventory"));
        old.appendTag(tag(150,"pair0main")); old.appendTag(tag(151,"pair1main")); old.appendTag(tag(152,"pair2main"));
        old.appendTag(tag(153,"pair0off")); old.appendTag(tag(154,"pair1off")); old.appendTag(tag(155,"pair2off"));
        old.appendTag(tag(156,"external expansion")); old.appendTag(tag(255,"vanilla offhand unsigned -1"));
        NativeLegacyBattleInventory.Readback b=NativeLegacyBattleInventory.split(old);
        for(int i=0;i<3;i++) {
          check(b.record(i,EnumHand.MAIN_HAND).getString("id").equals("pair"+i+"main"));
          check(b.record(i,EnumHand.OFF_HAND).getString("id").equals("pair"+i+"off"));
        }
        check(old.tagCount()==9 && b.untouched().tagCount()==3);
        check(Byte.toUnsignedInt(b.untouched().getCompoundTagAt(1).getByte("Slot"))==156);
        check(Byte.toUnsignedInt(b.untouched().getCompoundTagAt(2).getByte("Slot"))==255);
        b.record(2,EnumHand.OFF_HAND).setString("id","losing alias");
        check(b.record(2,EnumHand.OFF_HAND).getString("id").equals("pair2off"));
        old.appendTag(tag(155,"duplicate"));
        try { NativeLegacyBattleInventory.split(old); throw new AssertionError("duplicate accepted"); }
        catch (IllegalArgumentException expected) {check(old.tagCount()==10);}
        System.out.println("BATTLEGEAR_NATIVE_NBT_COORDINATES_PASS pairs=3 legacy_slots=6 unknown_slots_preserved=3 defensive_copies=1 duplicate_rejected=1");
    }
}
