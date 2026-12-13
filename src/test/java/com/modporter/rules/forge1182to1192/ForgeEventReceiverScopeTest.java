package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class ForgeEventReceiverScopeTest {
    @TempDir Path project;

    private static final String NAME = "net.minecraftforge.event.entity.living.LivingDeathEvent";
    private static final String IMPORT = "import " + NAME + ";\n";
    private static final String OPEN =
        "package sample;\n" + IMPORT + "class Listener {\n";
    private static final String METHOD = "    Object observe(LivingDeathEvent event) {\n";
    private static final String END = "    }\n}\n";

    private static String differentSpelling(String start, String end) {
        return start + Character.toString(0x200d) + end;
    }

    private void check(String input, String output, int expected) throws Exception {
        var file = Files.createDirectories(project.resolve("src/main/java/sample")).resolve("Listener.java");
        Files.writeString(file, input);
        var pass = new ForgeEventAccessors();
        var predicted = pass.analyze(project);
        assertEquals(input, Files.readString(file));
        var applied = pass.apply(project);
        assertEquals(predicted.getChanges(), applied.getChanges());
        assertEquals(predicted.getSkipped(), applied.getSkipped());
        assertTrue(predicted.getErrors().isEmpty());
        assertTrue(applied.getErrors().isEmpty());
        assertEquals(expected, applied.getChanges().size());
        assertEquals(output, Files.readString(file));
        if (expected == 0) {
            assertEquals(1, applied.getSkipped().size());
        } else {
            assertTrue(applied.getSkipped().isEmpty());
            assertTrue(pass.apply(project).getChanges().isEmpty());
            assertEquals(output, Files.readString(file));
        }
    }

    private void held(String text) throws Exception {
        check(text, text, 0);
    }

    private void active(String body) throws Exception {
        String text = OPEN + METHOD + body + END;
        String post = text.replace("event.getEntityLiving()", "event.getEntity()");
        assertNotEquals(text, post);
        check(text, post, 1);
    }

    @Test void inheritedMemberInLocalClassInitializer() throws Exception {
        held(OPEN + METHOD +
             "        class C extends Base { Object seen = event.getEntityLiving(); }\n" +
             "        return new C().seen;\n" + END);
    }

    @Test void inheritedMemberInAnonymousClassInitializer() throws Exception {
        held(OPEN + METHOD +
             "        return new Base() { Object seen = event.getEntityLiving(); };\n" + END);
    }

    @Test void nestedLocalClassMethodStillBlocked() throws Exception {
        held(OPEN + METHOD +
             "        class C { Object seen() { return event.getEntityLiving(); } }\n" +
             "        return new C().seen();\n" + END);
    }

    @Test void localEnumMayResolveItsConstant() throws Exception {
        held(OPEN + METHOD +
             "        enum C { event; static Object seen = event.getEntityLiving();\n" +
             "            Object getEntityLiving() { return this; } }\n" +
             "        return C.seen;\n" + END);
    }

    @Test void distinctSpellingOfNestedType() throws Exception {
        held(OPEN + "    class " + differentSpelling("LivingDeath", "Event") +
             " { Object getEntityLiving() { return this; } }\n" +
             METHOD + "        return event.getEntityLiving();\n" + END);
    }

    @Test void typeParameterWithSameJavaIdentifier() throws Exception {
        held("package sample;\n" + IMPORT +
             "class Listener<" + differentSpelling("Living", "DeathEvent") +
             " extends Older> {\n" + METHOD + "        return event.getEntityLiving();\n" + END);
    }

    @Test void distinctReceiverSpellingCannotConcealAnEdit() throws Exception {
        held(OPEN + METHOD +
             "        return flag ? event.getEntityLiving() : " +
             differentSpelling("ev", "ent") + ".getEntityLiving();\n" + END);
    }

    @Test void aliasedGetterCannotLeavePartialOutput() throws Exception {
        held(OPEN + METHOD +
             "        return flag ? event.getEntityLiving() : event." +
             differentSpelling("getEntity", "Living") + "();\n" + END);
    }

    @Test void relocatedTypeConflictsWithAnEquivalentImport() throws Exception {
        held("package sample;\n" +
             "import net.minecraftforge.event.entity.EntityJoinWorldEvent;\n" +
             "import companion." + differentSpelling("EntityJoin", "LevelEvent") + ";\n" +
             "class Listener { Object read(EntityJoinWorldEvent e) { return e.getWorld(); } }\n");
    }

    @Test void generatedOwnerMayShadowSDK() throws Exception {
        Path generated = Files.createDirectories(project.resolve("src/generated/java"));
        Path file = generated.resolve("Owner.java");
        String other = "package net.minecraftforge.event.entity." + differentSpelling("liv", "ing") +
            "; class LivingDeathEvent {}\n";
        Files.writeString(file, other);
        held(OPEN + METHOD + "        return event.getEntityLiving();\n" + END);
        assertEquals(other, Files.readString(file));
    }

    @Test void sameEventElsewhereDoesNotAuthorizeOneNestedSite() throws Exception {
        held(OPEN + METHOD +
             "        Object proper = event.getEntityLiving();\n" +
             "        class C extends Base { Object seen = event.getEntityLiving(); }\n" +
             "        return proper;\n" + END);
    }

    @Test void callbackReceiverRemainsDirect() throws Exception {
        active("        return event.getEntityLiving();\n");
    }

    @Test void lambdaExpressionKeepsOuterBinding() throws Exception {
        active("        java.util.function.Supplier<Object> s = () -> event.getEntityLiving();\n" +
               "        return s.get();\n");
    }

    @Test void ordinaryArgumentsDoNotOpenAClassScope() throws Exception {
        active("        return new Box(event.getEntityLiving());\n");
    }

    @Test void anonymousConstructorArgumentIsStillAtTheCaller() throws Exception {
        active("        return new Box(event.getEntityLiving()) { };\n");
    }

    @Test void unrelatedAliasDoesNotBlockDirectAccessor() throws Exception {
        active("        int " + differentSpelling("sec", "ond") + " = 0;\n" +
               "        return event.getEntityLiving();\n");
    }

    @Test void commentAndStringSpellingHaveNoBinding() throws Exception {
        active("        String text = \"" + differentSpelling("ev", "ent") + "\"; // " +
               differentSpelling("Living", "DeathEvent") + "\n" +
               "        return event.getEntityLiving();\n");
    }
}
