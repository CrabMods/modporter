package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

final class ForgeDataProviderOwnerTest {
    @TempDir Path root;

    private static final String JOIN = Character.toString(0x200d);
    private static String escape(String digits) { return "\\" + "u" + digits; }

    private static String method(String extra) {
        return "package example;\n" +
            "import net.minecraft.data.DataGenerator;\n" +
            "import net.minecraft.data.DataProvider;\n" +
            "final class Install {\n" + extra + "\n" +
            "  static void add(DataGenerator state, DataProvider task) {\n" +
            "    if (state.getClass() == DataGenerator.class) {\n" +
            "      state.addProvider(task);\n" +
            "    }\n" +
            "  }\n" +
            "}\n";
    }

    private static String event(String extra) {
        return method(extra)
            .replace("final class Install", "import net.minecraftforge.forge.event.lifecycle.GatherDataEvent;\nfinal class Install")
            .replace("DataGenerator state,", "GatherDataEvent event,")
            .replace("    if (", "    DataGenerator state = event.getGenerator();\n    if (");
    }

    private Path write(String path, String text) throws Exception {
        Path file = root.resolve(path);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, text);
    }

    private void check(String input, int edits, int holds) throws Exception {
        Path file = write("src/main/java/example/Install.java", input);
        var pass = new ForgeDataProviders();
        var before = pass.analyze(root);
        assertEquals(input, Files.readString(file));
        var after = pass.apply(root);
        assertEquals(before.getChanges(), after.getChanges());
        assertEquals(before.getSkipped(), after.getSkipped());
        assertTrue(after.getErrors().isEmpty());
        assertEquals(holds, after.getSkipped().size());
        assertEquals(edits, after.getChanges().size());
        String expected = edits == 0 ? input : input.replace("addProvider(task)", "addProvider(true, task)");
        assertEquals(expected, Files.readString(file));
        assertTrue(pass.apply(root).getChanges().isEmpty());
        assertEquals(expected, Files.readString(file));
    }

    @Test void nestedOwnerHasNoNativeSchedule() throws Exception {
        check(method("  static class DataGenerator {}"), 0, 0);
    }

    @Test void differentSpellingCannotHideANestedOwner() throws Exception {
        check(method("  static class Data" + JOIN + "Generator {\n" +
            "    void addProvider(DataProvider task) {}\n" +
            "    void addProvider(boolean enabled, DataProvider task) {}\n  }"), 0, 1);
    }

    // Conflicting declarations are negative source inputs only, never SDK or runtime evidence.
    @Test void hiddenOwnerInGeneratedNamespace() throws Exception {
        String sibling = "package net.minecraft.da" + JOIN + "ta;\npublic class DataGenerator {}";
        Path file = write("src/generated/java/extra/DataGenerator.java", sibling);
        check(method(""), 0, 1);
        assertEquals(sibling, Files.readString(file));
    }

    @Test void alternatePackageAlsoBlocksQualifiedUses() throws Exception {
        write("src/main/java/extra/DataGenerator.java",
            "package net.minecraft.da" + JOIN + "ta;\npublic class DataGenerator {}");
        String qualified = method("").replace("import net.minecraft.data.DataGenerator;\n", "")
            .replace("DataGenerator", "net.minecraft.data.DataGenerator");
        check(qualified, 0, 1);
    }

    @Test void hiddenNameOnGeneratorAssignment() throws Exception {
        check(method("").replace("state.addProvider", "st" + JOIN + "ate = null; state.addProvider"), 0, 1);
    }

    @Test void hiddenNameOnEventAssignment() throws Exception {
        check(event("").replace("DataGenerator state =", "ev" + JOIN + "ent = null; DataGenerator state ="), 0, 1);
    }

    @Test void shadowedEventDoesNotProveGeneratorOrigin() throws Exception {
        check(event("  static class GatherData" + JOIN + "Event {}"), 0, 1);
    }

    @Test void escapeInLineCommentCanIntroduceAnOwner() throws Exception {
        check(method("  // " + escape("000a") + " static class DataGenerator {}"), 0, 1);
    }

    @Test void harmlessEscapedTextKeepsRawOffsets() throws Exception {
        check(method("  String caption = \"" + escape("65e5") + "\";").replace("\n", "\r\n"), 1, 0);
    }

    @Test void unrelatedNameDoesNotGiveOrRemoveEvidence() throws Exception {
        check(method("  int oth" + JOIN + "er;"), 1, 0);
    }

    @Test void exactNativeParameter() throws Exception {
        check(method(""), 1, 0);
    }

    @Test void exactEventAlias() throws Exception {
        check(event(""), 1, 0);
    }
}
