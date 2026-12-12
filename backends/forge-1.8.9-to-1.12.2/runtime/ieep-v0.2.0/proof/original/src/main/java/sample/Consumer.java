package sample;

import java.io.PrintStream;
import net.minecraft.entity.Entity;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.world.World;
import net.minecraftforge.common.IExtendedEntityProperties;
import net.minecraftforge.fml.common.Mod;

@Mod(modid = "directstate", version = "1")
public final class Consumer {
    private static String trace = "";
    private static String fault = "";
    private static int input;
    private static int failures;
    private static NBTTagCompound current;
    private static World testWorld;

    private static final class Actor extends Entity {
        Actor() { super(testWorld); }
        @Override protected void entityInit() {
            trace += "start;";
            trace += this.registerExtendedProperties("value", new State(this, 0)) + ";";
            trace += this.registerExtendedProperties("value", new State(this, 1)) + ";";
            trace += this.registerExtendedProperties("value1", new State(this, 2)) + ";";
            trace += this.registerExtendedProperties("value", new State(this, 3)) + ";";
            trace += this.registerExtendedProperties("aux", new State(this, 4)) + ";";
            trace += "registered;";
        }
        @Override protected void writeEntityToNBT(NBTTagCompound t) {
            same(t);
            trace += "entity-save;";
            t.setInteger("owned", input);
        }
        @Override protected void readEntityFromNBT(NBTTagCompound t) {
            same(t);
            trace += "entity-read;";
            check(t.getInteger("owned") == input);
        }
        private State first() { return (State) this.getExtendedProperties("value"); }
        private State last() { return (State) this.getExtendedProperties("aux"); }
        private void inspect() {
            check(first().owner == this && first().index == 0);
            check(((State) this.getExtendedProperties("value1")).index == 1);
            check(((State) this.getExtendedProperties("value11")).index == 2);
            check(((State) this.getExtendedProperties("value2")).index == 3);
            check(last().index == 4 && this.getExtendedProperties("absent") == null);
        }
    }

    private static final class State implements IExtendedEntityProperties {
        private final Actor owner;
        private final int index;
        private int restored;
        private State(Actor owner, int index) { this.owner = owner; this.index = index; }
        private void callback(String kind) {
            String op = kind + index;
            trace += op + ";";
            if (fault.equals(op)) { failures++; throw new IllegalStateException("intentional-" + op); }
        }
        @Override public void init(Entity e, World w) {
            check(e == owner && w == testWorld && w != null);
            callback("init");
        }
        @Override public void saveNBTData(NBTTagCompound t) {
            same(t);
            callback("save");
            t.setInteger("content_" + index, input ^ (index * 419));
            t.setInteger("mix", 31 * t.getInteger("mix") + index);
        }
        @Override public void loadNBTData(NBTTagCompound t) {
            same(t);
            callback("read");
            restored = t.getInteger("content_" + index);
        }
    }

    private static void check(boolean b) { if (!b) throw new AssertionError(trace); }
    private static void same(NBTTagCompound t) { check(t == current); }

    public static void exercise(PrintStream out, World world) {
        testWorld = world;
        Actor a = new Actor();
        Actor b = new Actor();
        a.inspect();
        b.inspect();
        check(a.first() != b.first() && a.last() != b.last());
        out.println("IEEP_ROW:init:" + trace);
        for (int i = 0; i < 260; i++) {
            trace = "";
            input = i == 0 ? Integer.MIN_VALUE : i == 1 ? Integer.MAX_VALUE : input * 1664525 + 1013904223;
            current = new NBTTagCompound();
            current.setInteger("mix", input);
            fault = i == 2 ? "save1" : i == 3 ? "read1" : "";
            Actor left = (i & 1) == 0 ? a : b;
            Actor right = left == a ? b : a;
            left.writeToNBT(current);
            right.readFromNBT(current);
            check(right.first().restored == input && right.last().restored == (input ^ (4 * 419)));
            check(current.getInteger("owned") == input);
            out.println("IEEP_ROW:cycle:" + i + ":" + trace + ":" + current.getInteger("mix") + ":" +
                current.getInteger("content_1") + ":" + right.first().restored + ":" + right.last().restored);
        }
        trace = "";
        fault = "init2";
        try { new Actor(); throw new AssertionError("init fault swallowed"); }
        catch (IllegalStateException expected) { check("intentional-init2".equals(expected.getMessage())); }
        check(failures == 3);
        out.println("IEEP_ROW:failure:" + failures + ":" + trace);
        Actor absent = null;
        try { absent.getExtendedProperties("value"); throw new AssertionError(); }
        catch (NullPointerException expected) { out.println("IEEP_ROW:null-receiver"); }
    }
}
