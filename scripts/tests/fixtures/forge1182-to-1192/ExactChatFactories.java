import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.network.chat.contents.LiteralContents;
import net.minecraft.network.chat.contents.TranslatableContents;

public final class ExactChatFactories {
    public static void main(String[] args) {
        var empty = Component.literal("");
        if (!(empty.getContents() instanceof LiteralContents literal) || !literal.text().isEmpty())
            throw new AssertionError("empty literal changed");
        var color = TextColor.fromLegacyFormat(ChatFormatting.YELLOW);
        var styled = Component.translatable("example.migration", 7, Component.literal("nested"))
            .setStyle(Style.EMPTY.withColor(color));
        if (!(styled.getContents() instanceof TranslatableContents translation))
            throw new AssertionError("not a native translated contents");
        if (!translation.getKey().equals("example.migration") || translation.getArgs().length != 2 ||
            !translation.getArgs()[0].equals(7) || !(((Component)translation.getArgs()[1]).getString().equals("nested")) ||
            !styled.getStyle().getColor().equals(color))
            throw new AssertionError("key, arguments or style were not retained");
        var originalJson = Component.Serializer.toJson(styled);
        var decoded = Component.Serializer.fromJson(originalJson);
        if (decoded == null || !Component.Serializer.toJson(decoded).equals(originalJson))
            throw new AssertionError("native JSON round trip changed");
        System.out.println("NATIVE_CHAT_FACTORIES literal=empty translations=1 args=2 style=yellow json=round-trip");
    }
}
