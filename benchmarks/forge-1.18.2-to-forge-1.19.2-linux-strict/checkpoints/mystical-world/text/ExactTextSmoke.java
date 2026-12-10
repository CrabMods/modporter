import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.*;
import net.minecraft.network.chat.contents.TranslatableContents;
import java.util.ArrayList;
import java.util.List;
public class ExactTextSmoke {
 static void check(String translationKey) {
  List<Component> tooltip = new ArrayList<>();
  // exact candidate expressions injected from authored candidate body
    tooltip.add(Component.literal(""));
    tooltip.add(Component.translatable(translationKey).setStyle(Style.EMPTY.withColor(TextColor.fromLegacyFormat(ChatFormatting.YELLOW))));
  if(tooltip.size()!=2 || !tooltip.get(0).getString().isEmpty()) throw new AssertionError();
  Component c=tooltip.get(1);
  if(!(c.getContents() instanceof TranslatableContents result) || !result.getKey().equals(translationKey) || result.getArgs().length!=0 || !c.getStyle().getColor().equals(TextColor.fromLegacyFormat(ChatFormatting.YELLOW))) throw new AssertionError(translationKey);
 }
 public static void main(String[] args) {
  check("message.dandelion_cordial");
  check("mysticalworld.test.notice");
  check("unrelated.fixture.placeholder");
  System.out.println("actual 1.19.2 Component: blank row, exact key, zero args, yellow style (3 keys)");
 }
}
