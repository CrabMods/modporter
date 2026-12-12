package com.modporter.rules.forge1182to1192;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.jar.Attributes;
import java.util.jar.JarFile;
import java.util.jar.Manifest;
import java.util.regex.Pattern;
import java.util.zip.ZipInputStream;

/** Reject incomplete external dictionary evidence. Never load a class from the submitted archive. */
final class LegacyDictionaryArchive {
    private static final int ARCHIVE_LIMIT = 2_000_000;
    private static final int ENTRY_LIMIT = 512_000;
    private static final int TOTAL_LIMIT = 8_000_000;
    private static final String TOML = "META-INF/mods.toml";
    private static final String LICENSE = "COPYING.LGPL-2.1";
    private static final String PROVENANCE = "PROVENANCE.txt";
    private static final Pattern STRING = Pattern.compile(
        "([a-zA-Z][a-zA-Z0-9_]*)[ \\t]*=[ \\t]*\"([^\"\\\\\\p{Cc}]+)\"");

    private LegacyDictionaryArchive() {}

    static boolean accepts(String specification) {
        if (specification == null) return false;
        String[] pair = specification.split("\t", -1);
        if (pair.length!=2 || !pair[0].matches("[a-f0-9]{64}")) return false;
        try {
            var path = Path.of(pair[1]);
            if (!path.isAbsolute() || !path.equals(path.toRealPath())
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return false;
            var jar = bounded(path);
            if (!pair[0].equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(jar)))) return false;
            var contents = readArchive(jar);
            if (contents == null || !checkDirectory(path,contents)) return false;
            if (!text(contents,LICENSE,128_000) || !text(contents,PROVENANCE,65_536)
                    || !text(contents,TOML,8192) || !supports(utf8(contents.get(TOML)))) return false;
            byte[] manifest = contents.get(JarFile.MANIFEST_NAME);
            if (manifest != null) {
                var attrs = new Manifest(new ByteArrayInputStream(manifest)).getMainAttributes();
                if (attrs.containsKey(Attributes.Name.CLASS_PATH) || attrs.containsKey(Attributes.Name.MULTI_RELEASE)) return false;
            }
            var binary = new HashMap<String,byte[]>();
            for (var file : contents.entrySet()) {
                String name = file.getKey();
                if (name.endsWith(".class")) binary.put(name.substring(0,name.length()-6),file.getValue());
            }
            return LegacyDictionaryAbi.conforms(binary)
                && path.equals(path.toRealPath()) && MessageDigest.isEqual(jar,bounded(path));
        } catch (IOException | NoSuchAlgorithmException | RuntimeException ex) {
            return false;
        }
    }

    private static byte[] bounded(Path path) throws IOException {
        try (InputStream in=Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            byte[] all=in.readNBytes(ARCHIVE_LIMIT+1);
            if (all.length==0 || all.length>ARCHIVE_LIMIT) throw new IOException("Dictionary envelope size");
            return all;
        }
    }

    private static Map<String,byte[]> readArchive(byte[] jar) throws IOException {
        var contents = new HashMap<String,byte[]>();
        var folded = new HashSet<String>();
        int remaining=TOTAL_LIMIT;
        try (var in=new ZipInputStream(new ByteArrayInputStream(jar))) {
            for (var e=in.getNextEntry(); e!=null; e=in.getNextEntry()) {
                String key=e.getName(), lower=key.toLowerCase(Locale.ROOT);
                if (contents.size()>=1024 || key.length()>512 || !folded.add(lower)
                        || lower.endsWith(".jar") || lower.startsWith("meta-inf/versions/")
                        || !key.matches("[A-Za-z0-9_.$+/-]+") || key.startsWith("/") || key.contains("//")
                        || lower.endsWith(".class") && !key.endsWith(".class")
                        || lower.equals("meta-inf/manifest.mf") && !key.equals(JarFile.MANIFEST_NAME)) return null;
                for (String part:key.split("/")) if (part.equals(".") || part.equals("..")) return null;
                int limit=Math.min(ENTRY_LIMIT,remaining);
                byte[] block=in.readNBytes(limit+1);
                if (block.length>limit || e.isDirectory() && block.length!=0) return null;
                remaining-=block.length;
                contents.put(key,block);
            }
        }
        return contents;
    }

    private static boolean checkDirectory(Path path,Map<String,byte[]> contents) throws IOException {
        try (var jar=new JarFile(path.toFile(),false)) {
            if (jar.size()!=contents.size()) return false;
            var names=new HashSet<String>();
            var entries=jar.entries();
            while (entries.hasMoreElements()) {
                var entry=entries.nextElement();
                var expected=contents.get(entry.getName());
                if (expected==null || expected.length!=entry.getSize() || !names.add(entry.getName())) return false;
                var crc = new CRC32();
                crc.update(expected);
                if (crc.getValue() != entry.getCrc()) return false;
                try (var in=jar.getInputStream(entry)) {
                    if (!MessageDigest.isEqual(expected,in.readNBytes(expected.length+1))) return false;
                }
            }
            return names.size()==contents.size();
        }
    }

    private static String utf8(byte[] raw) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
    }

    private static boolean text(Map<String,byte[]> contents,String name,int limit) throws IOException {
        var raw=contents.get(name);
        if (raw==null || raw.length>limit) return false;
        String value=utf8(raw);
        return !value.isBlank() && value.indexOf('\0')<0;
    }

    // Small literal-only metadata profile. Never infer a mod id from comments or a description.
    private static boolean supports(String toml) {
        Map<String,String> top=new HashMap<>(), mod=new HashMap<>(), section=top;
        var deps=new HashSet<String>();
        for (String raw:toml.split("\\r?\\n",-1)) {
            if (raw.indexOf('\r')>=0) return false;
            String line=raw.replaceAll("^[ \\t]+|[ \\t]+$","");
            if (line.isEmpty() || line.startsWith("#")) continue;
            if (line.equals("[[mods]]")) {
                if (section!=top) return false;
                section=mod;
            } else if (line.equals("[[dependencies."+LegacyDictionaryAbi.MOD+"]]")) {
                if (section==top || section!=mod && !dependency(section,deps)) return false;
                section=new HashMap<>();
            } else {
                var match=STRING.matcher(line);
                if (match.matches()) {
                    String key=match.group(1);
                    boolean allowed = section == top ? Set.of("modLoader","loaderVersion","license").contains(key)
                        : section == mod ? Set.of("modId","version","displayName","description","authors").contains(key)
                        : Set.of("modId","versionRange","side","ordering").contains(key);
                    if (!allowed || match.group(2).contains("${")
                            || section.putIfAbsent(key,match.group(2))!=null) return false;
                } else if (section==mod || section==top || !line.matches("mandatory[ \\t]*=[ \\t]*true")
                        || section.putIfAbsent("mandatory","true")!=null) return false;
            }
        }
        if (section!=mod && !dependency(section,deps)) return false;
        return "javafml".equals(top.get("modLoader")) && "[43,44)".equals(top.get("loaderVersion"))
            && !top.getOrDefault("license","").isBlank()
            && LegacyDictionaryAbi.MOD.equals(mod.get("modId")) && "1.0.0".equals(mod.get("version"));
    }

    private static boolean dependency(Map<String,String> section,Set<String> deps) {
        String id=section.get("modId");
        if (!"forge".equals(id) && !"minecraft".equals(id)) return false;
        return deps.add(id) && "true".equals(section.get("mandatory"))
            && ("forge".equals(id) ? "[43.5.0]" : "[1.19.2]").equals(section.get("versionRange"))
            && "BOTH".equals(section.get("side")) && "NONE".equals(section.get("ordering"));
    }
}
