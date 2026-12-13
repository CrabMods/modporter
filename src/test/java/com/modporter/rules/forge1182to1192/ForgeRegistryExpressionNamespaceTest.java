package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

final class ForgeRegistryExpressionNamespaceTest {
    @TempDir Path root;
    private static final String IMPORT = "import net.minecraftforge.registries.ForgeRegistries;\n";
    private static final String HEAD = "package qualifier;\n" + IMPORT;
    private static final String USER = "class MapLike { int ENTITIES, BLOCK_ENTITIES; }\n";
    private static final String SINGLE =
        "class Sample { Object read() { return ForgeRegistries.ENTITIES; } }\n";
    private static final String PAIR =
        "class Sample {\n" +
        "    Object first() { return ForgeRegistries.ENTITIES; }\n" +
        "    Object second() { return ForgeRegistries.BLOCK_ENTITIES; }\n" +
        "}\n";

    private Path write(String name,String data) throws Exception {
        Path file=Files.createDirectories(root.resolve("src/main/java/qualifier")).resolve(name);
        Files.writeString(file,data);
        return file;
    }
    private void same(String input,boolean diagnostic) throws Exception {
        exercise(input,input,0,diagnostic,null);
    }
    private void changes(String input,int count) throws Exception {
        String expected=input.replace("ForgeRegistries.BLOCK_ENTITIES","ForgeRegistries.BLOCK_ENTITY_TYPES")
            .replace("ForgeRegistries.ENTITIES","ForgeRegistries.ENTITY_TYPES");
        assertNotEquals(input,expected);
        exercise(input,expected,count,false,null);
    }
    private void exercise(String input,String target,int count,boolean diagnostic,Set<String> profile) throws Exception {
        Path file=write("Sample.java",input);
        var pass=new ForgeRegistryFieldRenames(profile);
        var prediction=pass.analyze(root);
        assertEquals(input,Files.readString(file));
        var actual=pass.apply(root);
        assertTrue(prediction.getErrors().isEmpty());
        assertEquals(prediction.getChanges(),actual.getChanges());
        assertEquals(prediction.getSkipped(),actual.getSkipped());
        assertEquals(prediction.getErrors(),actual.getErrors());
        assertEquals(count,actual.getChanges().size());
        assertEquals(prediction.getAcceptedMatches(), actual.getAcceptedMatches());
        var expected = java.util.Collections.nCopies(profile == null ? count : 0,
            "forge-typed-registry-handle-rename");
        assertEquals(expected, actual.getAcceptedMatches());
        assertEquals(target,Files.readString(file));
        if (diagnostic) assertFalse(actual.getSkipped().isEmpty());
        if (count>0) {
            assertTrue(actual.getSkipped().isEmpty());
            assertTrue(pass.apply(root).getChanges().isEmpty());
            assertEquals(target,Files.readString(file));
        }
    }

    @Test void staticWildcardMaySupplyAnExpression() throws Exception {
        write("API.java","package qualifier; class API { public static MapLike ForgeRegistries; }\n");
        same(HEAD+"import static qualifier.API.*;\n"+USER+PAIR,true);
    }
    @Test void unknownStaticWildcardMustNotBeAssumedInert() throws Exception {
        same(HEAD+"import static external.RegistryNames.*;\n"+SINGLE,true);
    }
    @Test void enumConstantWinsOverTheImportedType() throws Exception {
        same(HEAD+"enum Sample { ForgeRegistries; int BLOCK_ENTITIES; " +
            "int count(){ return ForgeRegistries.BLOCK_ENTITIES; } }\n",true);
    }
    @Test void enumConstantFromLexicalOuter() throws Exception {
        same(HEAD+"enum Outer { ForgeRegistries; int ENTITIES; "+SINGLE+" }\n",true);
    }
    @Test void patternTrueBranch() throws Exception {
        same(HEAD+USER+"class Sample { int read(Object value) { " +
            "if(value instanceof MapLike ForgeRegistries) return ForgeRegistries.ENTITIES; return -1; } }\n",true);
    }
    @Test void patternAfterEarlyReturn() throws Exception {
        same(HEAD+USER+"class Sample { int read(Object value) { " +
            "if(!(value instanceof MapLike ForgeRegistries)) return -1; return ForgeRegistries.BLOCK_ENTITIES; } }\n",true);
    }
    @Test void patternInBooleanRhs() throws Exception {
        same(HEAD+USER+"class Sample { boolean read(Object value) { " +
            "return value instanceof MapLike ForgeRegistries && ForgeRegistries.ENTITIES>0; } }\n",true);
    }
    @Test void expressionIntroducedByStaticSingleImport() throws Exception {
        write("API.java","package qualifier; class API { public static MapLike ForgeRegistries; }\n");
        same(HEAD+"import static qualifier.API.ForgeRegistries;\n"+USER+PAIR,false);
    }
    @Test void inheritedExpressionRemainsUnresolved() throws Exception {
        same(HEAD+USER+"class Base { MapLike ForgeRegistries; }\n" +
            SINGLE.replace("class Sample","class Sample extends Base"),true);
    }
    @Test void parameterRemainsUnresolved() throws Exception {
        same(HEAD+USER+SINGLE.replace("read()","read(MapLike ForgeRegistries)"),true);
    }
    @Test void ordinaryImportStillChangesBothSelectors() throws Exception {
        changes(HEAD+PAIR,2);
    }
    @Test void typeWildcardCannotSupplyExpressionVariable() throws Exception {
        changes(HEAD+"import java.util.*;\n"+PAIR,2);
    }
    @Test void unrelatedSingleStaticImportIsHarmless() throws Exception {
        changes(HEAD+"import static java.lang.Boolean.TRUE;\n"+PAIR,2);
    }
    @Test void unrelatedPatternCanCoexist() throws Exception {
        changes(HEAD+USER+"class Sample { Object read(Object value) { " +
            "if(value instanceof MapLike other) return other; return ForgeRegistries.ENTITIES; } }\n",1);
    }
    @Test void similarlyNamedEnumConstantIsNotAnAlias() throws Exception {
        changes(HEAD+"enum Other { FORGE_REGISTRIES }\n"+PAIR,2);
    }
    @Test void lineTabsAndNewlinesAreRetained() throws Exception {
        changes((HEAD+PAIR).replace("    ","\t").replace("\n","\r\n"),2);
    }
    @Test void profiledSelectionRemainsNarrow() throws Exception {
        String input=HEAD+PAIR;
        exercise(input,input.replace(".BLOCK_ENTITIES",".BLOCK_ENTITY_TYPES"),1,false,Set.of("BLOCK_ENTITIES"));
    }

    // JLS 3.8: identifier-ignorable characters are discarded when comparing names.
    // Build all such characters here, so the test sources themselves contain none.
    private static String formatting(int point) {
        assertTrue(Character.isIdentifierIgnorable(point));
        return Character.toString(point);
    }

    @Test void parameterUsesAJoiner() throws Exception {
        String alias = "ForgeReg" + formatting(0x200d) + "istries";
        same(HEAD + USER + SINGLE.replace("read()", "read(MapLike " + alias + ")"), true);
    }

    @Test void fieldUsesASoftHyphen() throws Exception {
        String alias = "ForgeRegi" + formatting(0x00ad) + "stries";
        same(HEAD + USER + PAIR.replace("class Sample {", "class Sample { MapLike " + alias + ";"), true);
    }

    @Test void literalPackagePrefixMayBeALocalVariable() throws Exception {
        String local = "n" + formatting(0x200b) + "et";
        String source = "package qualifier;\n" + USER + "class Example {"
            + " Example minecraftforge = this, registries = this; MapLike ForgeRegistries;"
            + " int read(Example " + local + "){ return net.minecraftforge.registries.ForgeRegistries.ENTITIES; } }\n";
        same(source, true);
    }

    @Test void supportedSubsetDoesNotLoseTheGuard() throws Exception {
        String alias = "ForgeReg" + formatting(0x200d) + "istries";
        String source = HEAD + USER + PAIR.replace("class Sample {", "class Sample { MapLike " + alias + ";");
        exercise(source, source, 0, true, Set.of("BLOCK_ENTITIES"));
    }

    @Test void literalCharactersInCommentsAndStringsAreNotNames() throws Exception {
        String mark = formatting(0x200b);
        changes(HEAD + "/* Forge" + mark + "Registries */\n"
            + SINGLE.replace("class Sample {", "class Sample { String label = \"net" + mark + "\";"), 1);
    }

    @Test void aDifferentIdentifierStillAllowsAStockReference() throws Exception {
        String name = "ForgeRe" + formatting(0x200d) + "gistriesOfInterest";
        changes(HEAD + USER + PAIR.replace("class Sample {", "class Sample { MapLike " + name + ";"), 2);
    }

    @Test void generatedOwnerCensusUsesJavaNames() throws Exception {
        String alias = "ForgeReg" + formatting(0x200d) + "istries";
        Path file = root.resolve("src/generated/java/unrelated/ForgeRegistries.java");
        Files.createDirectories(file.getParent());
        String declared = "package net.minecraftforge.registries; public class " + alias
            + " { public static Object ENTITIES; }\n";
        Files.writeString(file, declared);
        same(HEAD + SINGLE, true);
        assertEquals(declared, Files.readString(file));
    }

    @Test void generatedOwnerMayHaveAnIgnorableCharacterInItsPackage() throws Exception {
        Path file = root.resolve("src/generated/java/unrelated/ForgeRegistries.java");
        Files.createDirectories(file.getParent());
        String namespace = "n" + formatting(0x200b) + "et.minecraftforge.registries";
        String declared = "package " + namespace + "; public class ForgeRegistries { public static Object ENTITIES; }\n";
        Files.writeString(file, declared);
        same(HEAD + SINGLE, true);
        assertEquals(declared, Files.readString(file));
    }

    @Test void importProvidesExpressionUnderSameCanonicalName() throws Exception {
        write("API.java", "package qualifier; class API { public static MapLike ForgeRegistries; }\n");
        String alias = "ForgeReg" + formatting(0x00ad) + "istries";
        same(HEAD + "import static qualifier.API." + alias + ";\n" + USER + PAIR, true);
    }

    @Test void fullyQualifiedRootMayBindToAPackageLocalType() throws Exception {
        String alias = "n" + formatting(0x200d) + "et";
        write("net.java", "package qualifier; class " + alias + " {"
            + " static class minecraftforge { static class registries {"
            + " static class ForgeRegistries { static int ENTITIES; } } } }\n");
        same("package qualifier;\n" + SINGLE.replace("ForgeRegistries.", "net.minecraftforge.registries.ForgeRegistries."), true);
    }

    @Test void removingIgnorableCharactersIsOnlyARefusalRule() throws Exception {
        String alias = "ForgeReg" + formatting(0x00ad) + "istries";
        same(HEAD + SINGLE.replace("ForgeRegistries.", alias + "."), false);
    }

    @Test void packageRootWithNoShadowRemainsRecognized() throws Exception {
        changes("package qualifier;\n" + PAIR.replace("ForgeRegistries.", "net.minecraftforge.registries.ForgeRegistries."), 2);
    }

    @Test void unicodeEscapeIsStillRefusedRatherThanEditedAtEscapedOffsets() throws Exception {
        same(HEAD + USER + SINGLE.replace("read()", "read(MapLike ForgeReg\\u200distries)"), true);
    }
}
