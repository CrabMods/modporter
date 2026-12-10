package mods.battlegear2.api.core;

import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.player.InventoryPlayer;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.nbt.NBTUtil;
import net.minecraft.util.EnumHand;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import java.util.Arrays;

/**
 * Legacy BG2 virtual inventory API, projected onto real 1.12.2 hands.
 * The stock inventory is never expanded, and currentItem is always a legal vanilla slot.
 */
public class InventoryPlayerBattle extends InventoryPlayer {
    public static final int ARMOR_OFFSET=100, OFFSET=150, WEAPON_SETS=3;
    public static int EXTRA_ITEMS=WEAPON_SETS*2;
    private static final int MAX_BATTLE=255-OFFSET;
    public boolean hasChanged=true;
    private final NativeThreeLoadouts loadouts;
    private ItemStack[] extensions=new ItemStack[0];
    private int lastBattlePair;

    public InventoryPlayerBattle(EntityPlayer owner) {
        super(owner);
        loadouts=new NativeThreeLoadouts(this);
    }

    public boolean isBattlemode() {return loadouts.activePair()>=0;}
    public int activeBattlePair() {return loadouts.activePair();}
    public int lastBattlePair() {return lastBattlePair;}
    public void setActiveBattlePair(int pair) {
        if(pair==-1) loadouts.deactivate();
        else {loadouts.activate(pair);lastBattlePair=pair;}
        hasChanged=true;
    }
    public void refreshNativeHotbar() {
        if(isBattlemode() && loadouts.projectionSlot()!=currentItem){loadouts.afterVanillaHeldSlotChanged();hasChanged=true;}
    }
    public int battleSize() {return WEAPON_SETS*2+extensions.length;}
    public void resizeExtra() {EXTRA_ITEMS=Math.max(EXTRA_ITEMS,battleSize());}

    public int requestNewSlot(InventorySlotType type) {
        if(type!=InventorySlotType.BATTLE || battleSize()>=MAX_BATTLE) return Integer.MIN_VALUE;
        int index=battleSize();
        extensions=Arrays.copyOf(extensions,extensions.length+1);
        extensions[extensions.length-1]=ItemStack.EMPTY;
        resizeExtra();
        return OFFSET+index;
    }

    public static boolean isValidSwitch(int id) {
        return InventoryPlayer.isHotbar(id); // virtual battle selection is a separate API
    }

    private ItemStack battleStack(int offset) {
        if(offset<0 || offset>=battleSize())return ItemStack.EMPTY;
        if(offset>=WEAPON_SETS*2)return extensions[offset-WEAPON_SETS*2];
        return loadouts.nativeStack(offset%WEAPON_SETS,offset<WEAPON_SETS?EnumHand.MAIN_HAND:EnumHand.OFF_HAND);
    }
    private void battleStack(int offset,ItemStack stack) {
        if(offset<0 || offset>=battleSize())throw new IndexOutOfBoundsException("Battlegear virtual slot "+offset);
        if(offset>=WEAPON_SETS*2)extensions[offset-WEAPON_SETS*2]=stack;
        else loadouts.replaceNativeStack(offset%WEAPON_SETS,offset<WEAPON_SETS?EnumHand.MAIN_HAND:EnumHand.OFF_HAND,stack);
    }

    @Override public ItemStack getStackInSlot(int slot) {
        return slot>=OFFSET?battleStack(slot-OFFSET):super.getStackInSlot(slot);
    }

    @Override public void setInventorySlotContents(int slot,ItemStack stack) {setInventorySlotContents(slot,stack,true);}
    public void setInventorySlotContents(int slot,ItemStack stack,boolean changed) {
        ItemStack nativeStack=stack==null?ItemStack.EMPTY:stack;
        if(slot>=OFFSET) {
            battleStack(slot-OFFSET,nativeStack);
            hasChanged|=changed;
            if(changed)markDirty();
        } else super.setInventorySlotContents(slot,nativeStack);
    }

    @Override public ItemStack removeStackFromSlot(int slot) {
        if(slot<OFFSET)return super.removeStackFromSlot(slot);
        ItemStack s=battleStack(slot-OFFSET);
        if(!s.isEmpty())setInventorySlotContents(slot,ItemStack.EMPTY);
        return s;
    }

    @Override public ItemStack decrStackSize(int slot,int amount) {
        if(slot<OFFSET)return super.decrStackSize(slot,amount);
        if(amount<=0)return ItemStack.EMPTY;
        ItemStack s=battleStack(slot-OFFSET);
        if(s.isEmpty())return ItemStack.EMPTY;
        ItemStack removal=s.splitStack(amount);
        if(s.isEmpty())setInventorySlotContents(slot,ItemStack.EMPTY);
        else {hasChanged=true;markDirty();}
        return removal;
    }

    @SideOnly(Side.CLIENT)
    public void setCurrentItem(Item item,int damage,boolean compareDamage,boolean pickEmpty) {
        if(isBattlemode() || item==null)return;
        if(pickEmpty)setPickedItemStack(new ItemStack(item,1,damage));
        else {
            for(int j=0;j<InventoryPlayer.getHotbarSize();j++){
                ItemStack stack=mainInventory.get(j);
                if(!stack.isEmpty() && stack.getItem()==item && (!compareDamage || stack.getMetadata()==damage)){
                    currentItem=j;
                    break;
                }
            }
        }
    }

    @Override @SideOnly(Side.CLIENT)
    public void changeCurrentItem(int direction) {
        if(!isBattlemode())super.changeCurrentItem(direction);
        else if(direction!=0) {
            int next=Math.floorMod(activeBattlePair()-(direction>0?1:-1),WEAPON_SETS);
            if(player.world.isRemote)net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(new BattlePairScrollEvent(player,next));
        }
    }

    private boolean inPhysicalPair(int i) {
        return isBattlemode() && i<WEAPON_SETS*2 && i%WEAPON_SETS==activeBattlePair();
    }

    @Override public int clearMatchingItems(Item item,int damage,int amount,NBTTagCompound match) {
        // Native method handles ordinary items and the real projected hand slots.
        int total=super.clearMatchingItems(item,damage,amount,match);
        for(int i=0;i<battleSize() && (amount<=0 || total<amount);i++) {
            if(inPhysicalPair(i))continue;
            ItemStack s=battleStack(i);
            if(s.isEmpty() || (item!=null && s.getItem()!=item)
                    || (damage>=0 && s.getMetadata()!=damage)
                    || (match!=null && !NBTUtil.areNBTEquals(match,s.getTagCompound(),true)))continue;
            int count=amount<=0?s.getCount():Math.min(s.getCount(),amount-total);
            total+=count;
            if(amount!=0)decrStackSize(OFFSET+i,count);
        }
        return total;
    }

    @Override public void decrementAnimations() {
        super.decrementAnimations();
        for(int i=0;i<battleSize();i++) if(!inPhysicalPair(i)) {
            ItemStack s=battleStack(i);
            if(!s.isEmpty())s.updateAnimation(player.world,player,OFFSET+i,false);
        }
    }

    /** Compatibility lookup for former authored Item-keyed methods. */
    public boolean hasItem(Item item) {
        for(int i=0;i<battleSize();i++) {ItemStack s=battleStack(i);if(!s.isEmpty() && s.getItem()==item)return true;}
        for(ItemStack s:mainInventory)if(!s.isEmpty() && s.getItem()==item)return true;
        return !offHandInventory.get(0).isEmpty() && offHandInventory.get(0).getItem()==item;
    }
    public boolean consumeInventoryItem(Item item) {
        for(int i=0;i<battleSize();i++) {
            ItemStack s=battleStack(i);
            if(!s.isEmpty() && s.getItem()==item){decrStackSize(OFFSET+i,1);return true;}
        }
        for(int i=0;i<mainInventory.size();i++) {
            ItemStack s=mainInventory.get(i);
            if(!s.isEmpty() && s.getItem()==item){decrStackSize(i,1);return true;}
        }
        return false;
    }

    public float getStrVsBlock(Block block) {return getDestroySpeed(block.getDefaultState());}

    @Override public NBTTagList writeToNBT(NBTTagList root) {
        return captureOwnerImage(root).getTagList("Inventory",10);
    }

    /** Save ordinary vanilla coordinates and separate battle ownership, never alias Slot 150. */
    public NBTTagCompound captureOwnerImage(NBTTagList vanilla) {
        NBTTagCompound image=loadouts.captureSaveImage(super.writeToNBT(vanilla));
        NBTTagList extra=new NBTTagList();
        for(int i=0;i<extensions.length;i++) {
            NBTTagCompound rec=new NBTTagCompound();
            rec.setByte("Slot",(byte)i);
            if(!extensions[i].isEmpty())extensions[i].writeToNBT(rec);
            extra.appendTag(rec);
        }
        image.getCompoundTag("Battlegear").setTag("Extensions",extra);
        return image;
    }

    public void readBattleImage(NBTTagCompound battle) {
        if(isBattlemode())throw new IllegalStateException("Load the battle payload while inactive");
        NBTTagList extra=battle.getTagList("Extensions",10);
        if(extra.tagCount()>MAX_BATTLE-WEAPON_SETS*2)throw new IllegalArgumentException("Too many authored battle extensions");
        ItemStack[] candidate=new ItemStack[extra.tagCount()];
        for(int i=0;i<candidate.length;i++){
            NBTTagCompound rec=extra.getCompoundTagAt(i);
            if(!rec.hasKey("Slot",1) || Byte.toUnsignedInt(rec.getByte("Slot"))!=i)
                throw new IllegalArgumentException("Invalid battle extension address");
            candidate[i]=rec.hasKey("id",8)?new ItemStack(rec):ItemStack.EMPTY;
            if(rec.hasKey("id",8) && candidate[i].isEmpty())
                throw new IllegalArgumentException("Unresolved authored battle extension");
        }
        loadouts.readInactiveBattleImage(battle);
        extensions=candidate;
        resizeExtra();
    }

    @Override public void dropAllItems() {
        loadouts.deactivate();
        super.dropAllItems();
        for(int i=0;i<battleSize();i++) {
            ItemStack s=removeStackFromSlot(OFFSET+i);
            if(!s.isEmpty())player.dropItem(s,true,false);
        }
        hasChanged=true;
    }

    @Override public void copyInventory(InventoryPlayer other) {
        loadouts.deactivate();
        if(other instanceof InventoryPlayerBattle) {
            InventoryPlayerBattle nativeOther=(InventoryPlayerBattle)other;
            NBTTagCompound copy=nativeOther.captureOwnerImage(new NBTTagList());
            super.readFromNBT(copy.getTagList("Inventory",10));
            readBattleImage(copy.getCompoundTag("Battlegear"));
        } else {
            super.copyInventory(other);
            for(int i=0;i<battleSize();i++)battleStack(i,ItemStack.EMPTY);
        }
        hasChanged=true;
    }

    @Override public void clear() {
        loadouts.deactivate();
        super.clear();
        for(int i=0;i<battleSize();i++)battleStack(i,ItemStack.EMPTY);
        hasChanged=true;
    }

    public ItemStack ordinarySelectedCopy() {return loadouts.ordinaryMainAt(currentItem).copy();}
    public ItemStack ordinaryOffhandCopy() {return loadouts.ordinaryOffhand().copy();}

    /** Native server owns the state; this applies only a decoded, bounded client view. */
    public void applyBattleSnapshot(int hotbar,int pair,ItemStack main,ItemStack off,ItemStack[] snapshot) {
        if (!player.world.isRemote || !isValidSwitch(hotbar) || pair < -1 || pair>=WEAPON_SETS
                || snapshot.length<WEAPON_SETS*2 || snapshot.length>MAX_BATTLE)
            throw new IllegalArgumentException("Invalid authoritative battle state");
        loadouts.deactivate();
        currentItem=hotbar;
        mainInventory.set(hotbar,main);
        offHandInventory.set(0,off);
        extensions=new ItemStack[snapshot.length-WEAPON_SETS*2];
        for(int i=0;i<snapshot.length;i++)battleStack(i,snapshot[i]);
        if(pair>=0){loadouts.activate(pair);lastBattlePair=pair;}
        resizeExtra();
        hasChanged=false;
    }

    /** Legacy API convention: no battlegear offhand returns null; native callers use getHeldItem. */
    public ItemStack getCurrentOffhandWeapon() {
        ItemStack stack=isBattlemode()?(isOffset()?mainInventory.get(currentItem):offHandInventory.get(0)):ItemStack.EMPTY;
        return stack.isEmpty()?null:stack;
    }
    public ItemStack getCurrentOppositeHand() {
        if(!isBattlemode())return null;
        ItemStack stack=offHandInventory.get(0);
        return stack.isEmpty()?null:stack;
    }
    public boolean isOffset() {return NativeOffhandProjectionScope.isProjected(player);}
    public int swapHandItem() {
        throw new UnsupportedOperationException("Use the scoped native hand projection");
    }
}
