package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class ForgeEventEscapeLayoutTest {
    @TempDir Path root;

    private static final String IMPORT = "import net.minecraftforge.event.entity.living.LivingDeathEvent;\n";
    private static final String BODY = "  Object read(LivingDeathEvent e) { return e.getEntityLiving(); }\n";
    private static String escape(String suffix) { return "\\" + "u" + suffix; }
    private static String file(String body) {
        return "package probe;\n" + IMPORT + "class Listener {\n" + body + "\n" + BODY + "}\n";
    }
    private void check(String input, boolean safe) throws Exception {
        var path = root.resolve("src/main/java/probe/Listener.java");
        Files.createDirectories(path.getParent());
        Files.writeString(path, input);
        var pass = new ForgeEventAccessors();
        var analyzed = pass.analyze(root);
        assertEquals(input, Files.readString(path));
        var applied = pass.apply(root);
        assertEquals(analyzed.getChanges(), applied.getChanges());
        assertEquals(analyzed.getSkipped(), applied.getSkipped());
        assertTrue(applied.getErrors().isEmpty());
        assertEquals(safe ? 1 : 0, applied.getChanges().size());
        assertEquals(safe ? 0 : 1, applied.getSkipped().size());
        assertEquals(safe ? input.replace("e.getEntityLiving()", "e.getEntity()") : input, Files.readString(path));
        assertTrue(pass.apply(root).getChanges().isEmpty());
    }
    private void hidden(String digits) throws Exception {
        check(file("  // escaped line break " + escape(digits) + " static class LivingDeathEvent {}"), false);
    }

    @Test void escapedLineFeed() throws Exception { hidden("000a"); }
    @Test void escapedCarriageReturn() throws Exception { hidden("000D"); }
    @Test void repeatedMarker() throws Exception { hidden("uuu000A"); }
    @Test void eligibleThirdSlash() throws Exception {
        check(file("  // " + "\\\\" + escape("000A") + " static class LivingDeathEvent {}"), false);
    }
    @Test void evenBackslashRunIsNotAnEscape() throws Exception {
        check(file("  // " + "\\" + escape("000A") + " static class LivingDeathEvent {}"), true);
    }
    @Test void translatedSlashMayMoveTheCommentEnd() throws Exception {
        check(file("  /* one *" + escape("002f") + " static class LivingDeathEvent {} /* two */"), false);
    }
    @Test void translatedAsteriskMayMoveTheCommentEnd() throws Exception {
        check(file("  /* " + escape("002a") + "/ static class LivingDeathEvent {} /* */"), false);
    }
    @Test void escapedQuotesCanExposeDeclarations() throws Exception {
        check(file("  String a = \"" + escape("0022") +
                    "; static class LivingDeathEvent {} String b = " + escape("0022") + "\";"), false);
    }
    @Test void translatedBackslashAffectsLaterEligibility() throws Exception {
        check(file("  // " + escape("005C") + escape("000A") + " static class LivingDeathEvent {}"), false);
    }
    @Test void keepLocalizedJapaneseText() throws Exception {
        check(file("  String t = \"" + escape("5B9A") + escape("7FA9") + "\";"), true);
    }
    @Test void keepSupplementaryLiteral() throws Exception {
        check(file("  String t = \"" + escape("D83D") + escape("DE03") + "\";"), true);
    }
    @Test void keepEscapedCharAndCommentPayload() throws Exception {
        check(file("\tchar c = '" + escape("003f") + "'; // " + escape("65E5")), true);
    }
    @Test void keepEscapedBlockPayload() throws Exception {
        check(file("  /* " + escape("0061") + " */").replace("\n", "\r\n"), true);
    }
    @Test void ineligibleEscapeTextInAString() throws Exception {
        check(file("  String t = \"" + "\\" + escape("000a") + "\";"), true);
    }
    @Test void keepTripleQuotePayload() throws Exception {
        check(file("  String s = \"\"\"\n    " + escape("5B9A") + "\n    \"\"\";"), true);
    }
    @Test void holdRelocatedOwnerAndGetterTogether() throws Exception {
        var text = "package probe;\nimport net.minecraftforge.event.entity.EntityJoinWorldEvent;\n" +
            "class Listener {\n//" + escape("000D") + " static class EntityJoinWorldEvent {}\n" +
            "  Object read(EntityJoinWorldEvent e) { return e.getWorld(); }\n}\n";
        check(text, false);
    }
}
