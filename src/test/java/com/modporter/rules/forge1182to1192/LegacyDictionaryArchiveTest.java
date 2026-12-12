package com.modporter.rules.forge1182to1192;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.Opcodes;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

/** Inert declaration fixtures for the archive reader, never loaded and never a runtime acceptance. */
class LegacyDictionaryArchiveTest implements Opcodes {
    @TempDir Path dir;
    private static final String OWNER = LegacyDictionaryAbi.OWNER;
    private static final String TYPE = LegacyDictionaryAbi.TYPE;
    private static final String INFO = LegacyDictionaryAbi.INFO;
    private static final String T = "L"+TYPE+";";
    private static final String K = "Lnet/minecraft/resources/ResourceKey;";
    private static final String B = "Lnet/minecraft/resources/ResourceKey<Lnet/minecraft/world/level/biome/Biome;>;";
    private static final String S = "Ljava/lang/String;";
    private static final String HOST = "example/Host";
    private static final String TOML = "META-INF/mods.toml";
    private static final String LIVE = """
            modLoader="javafml"
            loaderVersion="[43,44)"
            license="Test only"
            [[mods]]
            modId="modporter_legacy_biome_1182"
            version="1.0.0"
            """;

    private static void member(ClassWriter w,int flags,String key,String descriptor) {
        String signature = descriptor.replace(K,B);
        if (key.equals("getTypes")) signature = "("+B+")Ljava/util/Set<"+T+">;";
        if (key.equals("getBiomes")) signature = "("+T+")Ljava/util/Set<"+B+">;";
        if (key.equals("getAll")) signature = "()Ljava/util/Collection<"+T+">;";
        if (key.equals("raw")) { key="getTypes"; signature=descriptor; }
        var m=w.visitMethod(flags,key,descriptor,signature.equals(descriptor) ? null : signature,null);
        m.visitCode();
        if (key.equals("<init>")) {
            m.visitVarInsn(ALOAD,0);
            m.visitMethodInsn(INVOKESPECIAL,"java/lang/Object","<init>","()V",false);
        }
        if (descriptor.endsWith("V")) m.visitInsn(RETURN);
        else if (descriptor.endsWith("Z")) {
            m.visitInsn(ICONST_0);
            m.visitInsn(IRETURN);
        } else {
            m.visitInsn(ACONST_NULL);
            m.visitInsn(ARETURN);
        }
        m.visitMaxs(0,0);
        m.visitEnd();
    }

    private static byte[] declaration(String name,String change) {
        var w=new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(V17,ACC_PUBLIC,name,null,"java/lang/Object",null);
        if (!name.equals(HOST)) {
            w.visitInnerClass(TYPE,OWNER,"Type",ACC_STATIC | ACC_PUBLIC | ACC_FINAL);
            w.visitInnerClass(INFO,OWNER,"BiomeInfo",ACC_STATIC | ACC_PRIVATE);
        }
        int pub=ACC_PUBLIC|ACC_STATIC;
        switch (name) {
            case OWNER -> {
                member(w,pub,"init","()V");
                member(w,pub|ACC_VARARGS,"addTypes","("+K+"["+T+")V");
                member(w,pub,"getBiomes","("+T+")Ljava/util/Set;");
                member(w,pub,change.equals("raw")?"raw":"getTypes","("+K+")Ljava/util/Set;");
                member(w,pub,"hasType","("+K+T+")Z");
                member(w,pub,"hasAnyType","("+K+")Z");
                member(w,pub,"areSimilar","("+K+K+")Z");
            }
            case INFO -> member(w,ACC_PRIVATE,"<init>","()V");
            case TYPE -> {
                for (String field:LegacyDictionaryAbi.TYPE_FIELDS) {
                    if (change.equals("missing-"+field)) continue;
                    w.visitField(pub|ACC_FINAL,field,T,null,null).visitEnd();
                }
                member(w,change.equals("no-spread")?pub:pub|ACC_VARARGS,"getType","("+S+"["+T+")"+T);
                member(w,pub,"hasType","("+S+")Z");
                if (change.equals("new-overload")) member(w,pub,"getType","("+S+")"+T);
                member(w,pub,"getAll",change.equals("wrong-return")?"()Ljava/util/Set;":"()Ljava/util/Collection;");
                member(w,ACC_PUBLIC,"getName","()"+S);
                member(w,ACC_PUBLIC,"toString","()"+S);
            }
            case HOST -> {
                var a=w.visitAnnotation("Lnet/minecraftforge/fml/common/Mod;",true);
                a.visit("value", change.equals("different-id")?"other":LegacyDictionaryAbi.MOD);
                a.visitEnd();
                var m=w.visitMethod(ACC_PUBLIC,"<init>","()V",null,null);
                m.visitCode();
                m.visitVarInsn(ALOAD,0);
                m.visitMethodInsn(INVOKESPECIAL,"java/lang/Object","<init>","()V",false);
                var exit=new Label();
                if (change.equals("conditional")) {
                    m.visitInsn(ICONST_0);
                    m.visitJumpInsn(IFEQ,exit);
                }
                if (change.equals("external"))
                    m.visitMethodInsn(INVOKESTATIC,"com/example/Absent","foo","()V",false);
                if (!change.equals("no-init")) {
                    m.visitMethodInsn(INVOKESTATIC,OWNER,"init","()V",false);
                }
                m.visitLabel(exit);
                m.visitInsn(RETURN);
                m.visitMaxs(0,0);
                m.visitEnd();
            }
            default -> throw new AssertionError(name);
        }
        w.visitEnd();
        return w.toByteArray();
    }

    private static Map<String,byte[]> fixture(String change) {
        var files=new LinkedHashMap<String,byte[]>();
        files.put(TOML,LIVE.getBytes(UTF_8));
        files.put("COPYING.LGPL-2.1","archive-reader test".getBytes(UTF_8));
        files.put("PROVENANCE.txt","generated declarations only".getBytes(UTF_8));
        for (String name:new String[]{OWNER,TYPE,INFO,HOST}) files.put(name+".class",declaration(name,change));
        return files;
    }

    private String assemble(Map<String,byte[]> entries) throws Exception {
        Path path=Files.createTempFile(dir.toRealPath(),"reader-",".jar");
        try (var zip=new ZipOutputStream(Files.newOutputStream(path))) {
            for (var e:entries.entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue()); zip.closeEntry();
            }
        }
        var pin=MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path));
        return HexFormat.of().formatHex(pin)+"\t"+path;
    }

    private void reject(Map<String,byte[]> entries) throws Exception {
        assertFalse(LegacyDictionaryArchive.accepts(assemble(entries)));
    }

    @Test void readsOnlyPinnedStructure() throws Exception {
        assertEquals(37,LegacyDictionaryAbi.TYPE_FIELDS.size());
        String pair=assemble(fixture(""));
        assertTrue(LegacyDictionaryArchive.accepts(pair));
        assertFalse(LegacyDictionaryArchive.accepts("0".repeat(64)+pair.substring(64)));
        assertFalse(LegacyDictionaryArchive.accepts(pair+"\tignored"));
        assertFalse(LegacyDictionaryArchive.accepts(null));
    }

    @Test void everyFamilyMemberAndEntryPointIsNecessary() throws Exception {
        for (String key:fixture("").keySet()) {
            var files=fixture("");
            files.remove(key);
            reject(files);
        }
    }

    @Test void checksVarargsAndDescriptors() throws Exception {
        for (String change:new String[]{"missing-WATER","missing-PEAK","no-spread","wrong-return","raw","new-overload"}) reject(fixture(change));
    }

    @Test void rejectsMissingOrConditionalInitialization() throws Exception {
        for (String change:new String[]{"different-id","no-init","conditional","external"}) reject(fixture(change));
    }

    @Test void requiresCoherentClassNames() throws Exception {
        var files=fixture("");
        files.put(INFO+".class",files.get(TYPE+".class")); reject(files);
        files.put(INFO+".class", new byte[7]); reject(files);
        files=fixture("");
        files.get(HOST+".class")[0]=0; reject(files);
        files=fixture("");
        files.put(OWNER+"$Extra.class", files.get(TYPE+".class")); reject(files);
    }

    @Test void rejectsIncompleteAndAmbiguousMetadata() throws Exception {
        for (String src:new String[]{
            LIVE.replace("javafml","lowcodefml"),LIVE.replace("1.0.0","1.0.1"),
            LIVE.replace("Test only","${project.license}"),
            LIVE+"[[mods]]\nmodId=\"other\"\n",LIVE+"version=\"1.0.0\"\n",
            LIVE.replace("modId=", "# modId="),LIVE.replace("license=", "license=\"\" # ")
        }) {
            var files=fixture("");
            files.put(TOML,src.getBytes(UTF_8)); reject(files);
        }
        var files=fixture("");
        files.put("PROVENANCE.txt",new byte[]{(byte)0xc1}); reject(files);
        files=fixture("");
        files.put("COPYING.LGPL-2.1","  ".getBytes(UTF_8)); reject(files);
    }

    @Test void checksLiteralDependencyTypesAndRanges() throws Exception {
        String dep = """
            [[dependencies.modporter_legacy_biome_1182]]
            modId="forge"
            mandatory=true
            versionRange="[43.5.0]"
            ordering="NONE"
            side="BOTH"
            """;
        var files=fixture("");
        files.put(TOML,(LIVE+dep).getBytes(UTF_8));
        assertTrue(LegacyDictionaryArchive.accepts(assemble(files)));
        for (String tail:new String[]{dep+dep,dep.replace("true","\"true\""),dep.replace("true","false"),
                dep.replace("43.5.0","43.4.0"),dep.replace("BOTH","CLIENT"),dep.replace("forge","other")}) {
            files=fixture("");
            files.put(TOML,(LIVE+tail).getBytes(UTF_8));
            reject(files);
        }
    }

    @Test void rejectsExtraClassSourcesAndOversizedExpansion() throws Exception {
        for (String name:new String[]{"lib/extra.JAR","lib/extra.jar","META-INF/versions/17/"+TYPE+".class",
                "../payload","META-INF/Manifest.mf","meta-inf/mods.toml"}) {
            var files=fixture("");
            files.put(name,new byte[12]); reject(files);
        }
        var files=fixture("");
        files.put("META-INF/MANIFEST.MF","Manifest-Version: 1.0\r\nClass-Path: side.jar\r\n\r\n".getBytes(UTF_8));
        reject(files);
        files=fixture("");
        files.put("compressed",new byte[512_001]); reject(files);
    }
}
