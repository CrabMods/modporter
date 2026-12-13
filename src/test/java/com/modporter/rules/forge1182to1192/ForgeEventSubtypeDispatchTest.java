package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

final class ForgeEventSubtypeDispatchTest {
    @TempDir Path project;

    private static final String LIVING = "net.minecraftforge.event.entity.living.";
    private static final String DEATH = LIVING + "LivingDeathEvent";
    private static final String JOIN = "net.minecraftforge.event.entity.EntityJoinWorldEvent";
    private static final String HEADER = "package callbacks;\nimport " + DEATH + ";\n";
    private static final String READ =
        "  Object death(LivingDeathEvent e) { return e.getEntityLiving(); }\n";
    private static final String JOIN_READ =
        "  Object join(EntityJoinWorldEvent e) { return e.getWorld(); }\n";
    private static final String SOURCE = HEADER + "class Listener {\n" + READ + "}\n";

    private Path write(String rel, String data) throws Exception {
        var file = project.resolve(rel);
        Files.createDirectories(file.getParent());
        return Files.writeString(file, data);
    }

    private void check(String before, String after, String held, int changes) throws Exception {
        var listener = write("src/main/java/callbacks/Listener.java", before);
        var pass = new ForgeEventAccessors();
        var first = pass.analyze(project);
        assertEquals(before, Files.readString(listener));
        var result = pass.apply(project);
        assertEquals(first.getChanges(), result.getChanges());
        assertEquals(first.getSkipped(), result.getSkipped());
        assertTrue(first.getErrors().isEmpty());
        assertTrue(result.getErrors().isEmpty());
        assertEquals(after, Files.readString(listener));
        assertEquals(changes, result.getChanges().size());
        if (held == null) {
            assertTrue(result.getSkipped().isEmpty());
        } else {
            assertTrue(result.getSkipped().stream().anyMatch(row ->
                row.contains("Listener.java: possible authored " + held + " subtype; no event edit")));
        }
        assertTrue(pass.apply(project).getChanges().isEmpty());
        assertEquals(after, Files.readString(listener));
    }

    private void otherUnit(String body) throws Exception {
        var file = write("src/main/java/other/Child.java", body);
        check(SOURCE, SOURCE, "LivingDeathEvent", 0);
        assertEquals(body, Files.readString(file));
    }

    @Test void authorMethodNeedNotCarryOverrideAnnotation() throws Exception {
        otherUnit("package other; import " + DEATH + ";\nclass Child extends LivingDeathEvent {\n" +
            "  Child() { super(null, null); }\n" +
            "  public net.minecraft.world.entity.LivingEntity getEntityLiving() { return null; }\n}\n");
    }

    @Test void qualifiedDirectBase() throws Exception {
        otherUnit("package other; class Child extends " + DEATH + " { Child(){ super(null, null); } }\n");
    }

    @Test void declaredDescendantBehindIntermediateClass() throws Exception {
        otherUnit("package other; abstract class Mid extends " + DEATH + " { Mid(){ super(null, null); } }\n" +
            "class Child extends Mid {\n" +
            "  public net.minecraft.world.entity.LivingEntity getEntityLiving() { return null; }\n}\n");
    }

    @Test void nestedSubclass() throws Exception {
        otherUnit("package other; import " + LIVING + "*;\n" +
            "class Holder { static class Child extends LivingDeathEvent { Child(){ super(null, null); } } }\n");
    }

    @Test void methodLocalSubclass() throws Exception {
        otherUnit("package other; import " + LIVING + "*;\n" +
            "class Holder { Object create(){ class Child extends LivingDeathEvent {\n" +
            "  Child(){ super(null, null); } } return new Child(); } }\n");
    }

    @Test void anonymousBodyIncludingEmptyOne() throws Exception {
        otherUnit("package other; class Holder { Object event = new " + DEATH + "(null, null) {}; }\n");
    }

    @Test void anonymousSubclassMayOverrideNewName() throws Exception {
        otherUnit("package other; class Holder { Object event = new " + DEATH + "(null, null) {\n" +
            "  public net.minecraft.world.entity.LivingEntity getEntity() { return null; } }; }\n");
    }

    @Test void sourceSubclassBlocksJoinRelocation() throws Exception {
        String text = "package callbacks; import " + JOIN + ";\nclass Listener {\n" + JOIN_READ + "}\n";
        write("src/main/java/other/Child.java", "package other; abstract class Child extends " + JOIN + " {}\n");
        check(text, text, "EntityJoinWorldEvent", 0);
    }

    @Test void actualAnonymousJoinBlocksEntireApiNotJustTheGetter() throws Exception {
        String text = "package callbacks; import " + JOIN + ";\nclass Listener {\n" + JOIN_READ + "}\n";
        write("src/main/java/other/Holder.java",
              "package other; class Holder { Object e = new " + JOIN + "(null, null) {}; }\n");
        check(text, text, "EntityJoinWorldEvent", 0);
    }

    @Test void relocatedNestedTypeMayHaveBeenImportedDirectly() throws Exception {
        String text = "package callbacks; import net.minecraftforge.event.world.BlockEvent;\n" +
            "class Listener { Object level(BlockEvent.BreakEvent e) { return e.getWorld(); } }\n";
        write("src/main/java/other/Drop.java", "package other;\n" +
            "import net.minecraftforge.event.world.BlockEvent.BreakEvent;\n" +
            "abstract class Drop extends BreakEvent {}\n");
        check(text, text, "BlockEvent", 0);
    }

    @Test void ignoreAlternateSpellingOnlyAsANegativeKey() throws Exception {
        otherUnit("package other; import " + LIVING + "*;\nabstract class Child extends Living" +
            Character.toString(0x200d) + "DeathEvent {}\n");
    }

    @Test void unicodePreprocessingIsLimitedToCensus() throws Exception {
        String other = "package other; import " + LIVING + "*;\nabstract class Child extends LivingDeath" +
            "\\" + "u0045vent {}\n";
        var file = write("src/generated/java/other/Child.java", other);
        check(SOURCE, SOURCE, "LivingDeathEvent", 0);
        assertEquals(other, Files.readString(file));
    }

    @Test void unaffectedApiStillMovesInSameUnit() throws Exception {
        String text = HEADER + "import " + JOIN + ";\nclass Listener {\n" + READ + JOIN_READ + "}\n";
        write("src/main/java/other/Child.java", "package other; abstract class Child extends " + DEATH + " {}\n");
        String after = text.replace("EntityJoinWorldEvent", "EntityJoinLevelEvent").replace("getWorld", "getLevel");
        check(text, after, "LivingDeathEvent", 2);
    }

    @Test void directConstructorIsNotASubclass() throws Exception {
        write("src/main/java/other/Holder.java",
              "package other; class Holder { Object e = new " + DEATH + "(null, null); }\n");
        check(SOURCE, SOURCE.replace("getEntityLiving", "getEntity"), null, 1);
    }

    @Test void commentStringAndUnrelatedSubtypeAreNotDispatchEvidence() throws Exception {
        write("src/main/java/other/Holder.java",
              "package other; class Holder extends SomethingElse { // extends LivingDeathEvent\n" +
              "  String t = \"new LivingDeathEvent(null, null) {}\"; }\n");
        check(SOURCE, SOURCE.replace("getEntityLiving", "getEntity"), null, 1);
    }

    @Test void censusDoesNotPersistAcrossRuns() throws Exception {
        var other = write("src/main/java/other/Child.java",
            "package other; abstract class Child extends " + DEATH + " {}\n");
        var listener = write("src/main/java/callbacks/Listener.java", SOURCE);
        var pass = new ForgeEventAccessors();
        assertTrue(pass.analyze(project).getChanges().isEmpty());
        Files.writeString(other, "package other; class Child {}\n");
        assertEquals(1, pass.apply(project).getChanges().size());
        assertEquals(SOURCE.replace("getEntityLiving", "getEntity"), Files.readString(listener));
    }
}
