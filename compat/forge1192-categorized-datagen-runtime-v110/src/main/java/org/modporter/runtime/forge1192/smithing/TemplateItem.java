package org.modporter.runtime.forge1192.smithing;

import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import java.util.List;

public final class TemplateItem extends Item {
    private static final ChatFormatting TITLE=ChatFormatting.GRAY;
    private static final ChatFormatting DETAIL=ChatFormatting.BLUE;
    private static final String DESCRIPTION=Util.makeDescriptionId("item",new ResourceLocation("smithing_template"));
    private final Component applies,ingredients,title,base,addition;
    private final List<ResourceLocation> baseIcons,additionIcons;

    private TemplateItem(Component applies,Component ingredients,Component title,Component base,Component addition,
                         List<ResourceLocation> baseIcons,List<ResourceLocation> additionIcons) {
        super(new Item.Properties());
        this.applies=applies;this.ingredients=ingredients;this.title=title;this.base=base;this.addition=addition;
        this.baseIcons=List.copyOf(baseIcons);this.additionIcons=List.copyOf(additionIcons);
    }
    private static ResourceLocation key(String name){return new ResourceLocation("minecraft",name);}
    private static Component i18n(String namespace,String name,ChatFormatting format){
        return Component.translatable(Util.makeDescriptionId(namespace,key(name))).withStyle(format);
    }
    private static Component desc(String name,String section){
        return Component.translatable(Util.makeDescriptionId("item",key("smithing_template."+name+"."+section)));
    }
    private static List<ResourceLocation> icons(String... paths){
        return java.util.Arrays.stream(paths).map(t->key("item/"+t)).toList();
    }
    public static TemplateItem armorTrim(ResourceLocation pattern) {
        return new TemplateItem(desc("armor_trim","applies_to").copy().withStyle(DETAIL),
            desc("armor_trim","ingredients").copy().withStyle(DETAIL),
            Component.translatable(Util.makeDescriptionId("trim_pattern",pattern)).withStyle(TITLE),
            desc("armor_trim","base_slot_description"),desc("armor_trim","additions_slot_description"),
            icons("empty_armor_slot_helmet","empty_armor_slot_chestplate","empty_armor_slot_leggings","empty_armor_slot_boots"),
            icons("empty_slot_ingot","empty_slot_redstone_dust","empty_slot_lapis_lazuli","empty_slot_quartz","empty_slot_diamond",
                "empty_slot_emerald","empty_slot_amethyst_shard"));
    }
    public static TemplateItem netheriteUpgrade(){
        return new TemplateItem(desc("netherite_upgrade","applies_to").copy().withStyle(DETAIL),
            desc("netherite_upgrade","ingredients").copy().withStyle(DETAIL),
            i18n("upgrade","netherite_upgrade",TITLE),
            desc("netherite_upgrade","base_slot_description"),desc("netherite_upgrade","additions_slot_description"),
            icons("empty_armor_slot_helmet","empty_slot_sword","empty_armor_slot_chestplate","empty_slot_pickaxe",
                "empty_armor_slot_leggings","empty_slot_axe","empty_armor_slot_boots","empty_slot_hoe","empty_slot_shovel"),
            icons("empty_slot_ingot"));
    }
    @Override public void appendHoverText(ItemStack stack, Level level,List<Component> output,TooltipFlag flag) {
        super.appendHoverText(stack,level,output,flag);
        output.add(title);
        output.add(CommonComponents.EMPTY);
        output.add(i18n("item","smithing_template.applies_to",TITLE));
        output.add(Component.literal(" ").append(applies));
        output.add(i18n("item","smithing_template.ingredients",TITLE));
        output.add(Component.literal(" ").append(ingredients));
    }
    @Override public String getDescriptionId(){return DESCRIPTION;}
    public Component getBaseSlotDescription(){return base;}
    public Component getAdditionSlotDescription(){return addition;}
    public List<ResourceLocation> getBaseSlotEmptyIcons(){return baseIcons;}
    public List<ResourceLocation> getAdditionalSlotEmptyIcons(){return additionIcons;}
}
