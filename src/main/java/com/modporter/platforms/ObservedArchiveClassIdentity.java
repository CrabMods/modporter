package com.modporter.platforms;

import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.Attributes;
import java.util.jar.JarFile;

/** Content check only. The Gradle observer owns the authority to pick an archive and classpath. */
final class ObservedArchiveClassIdentity {
    private static final int MAX_CLASS = 4 * 1024 * 1024;
    record Evidence(String sha256, byte[] bytes) {
        Evidence { bytes=bytes.clone(); }
        @Override public byte[] bytes() { return bytes.clone(); }
    }

    static Evidence inspect(List<Path> classpath,Path expectedArchive,String binaryName) throws Exception {
        require(binaryName.matches("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*"),
            "Invalid nominal owner name");
        require(!binaryName.startsWith("java.") && !binaryName.startsWith("javax.") &&
            !binaryName.startsWith("jdk.") && !binaryName.startsWith("sun.") &&
            !binaryName.startsWith("net.minecraft."),
            "Platform/JDK owner cannot be authorized as a project archive class");
        require(!classpath.isEmpty() && new HashSet<>(classpath).size()==classpath.size()
            && classpath.contains(expectedArchive),"Linked archive is not a unique compiler classpath member");
        String owner=binaryName.replace('.','/');
        String expected=owner+".class";
        byte[] content=null;
        for(Path path:classpath) {
            require(path.isAbsolute() && Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)
                && path.toRealPath().equals(path),"Noncanonical compiler classpath archive");
            try(var jar=new JarFile(path.toFile(),false)) {
                var manifest=jar.getManifest();
                if(manifest!=null) {
                    var attrs=manifest.getMainAttributes();
                    require(attrs.getValue(Attributes.Name.CLASS_PATH)==null &&
                        !"true".equalsIgnoreCase(attrs.getValue("Multi-Release")),
                        "Compiler archive could supply an unobserved class");
                }
                var entries=jar.entries();
                while(entries.hasMoreElements()) {
                    var entry=entries.nextElement();
                    var name=entry.getName();
                    require(!(name.startsWith("META-INF/versions/")&&name.endsWith("/"+expected)),
                        "Version-specific nominal owner is not supported");
                    if(!name.equals(expected))continue;
                    require(path.equals(expectedArchive) && content==null && !entry.isDirectory(),
                        "Nominal owner is duplicated or belongs to the wrong compiler archive");
                    require(entry.getSize()>0 && entry.getSize()<=MAX_CLASS,
                        "Nominal owner exceeds compiler archive byte limit");
                    try(var input=jar.getInputStream(entry)) {content=input.readNBytes(MAX_CLASS+1);}
                    require(content.length==entry.getSize() && content.length<=MAX_CLASS,
                        "Nominal owner changed while being read");
                    require(declaredOwner(content).equals(owner),"Archive entry does not declare the requested nominal owner");
                }
            }
        }
        require(content!=null,"Nominal owner missing from its linked compiler archive");
        return new Evidence(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content)),content);
    }

    private static String declaredOwner(byte[] data) throws IOException {
        try(var in=new DataInputStream(new ByteArrayInputStream(data))) {
            require(in.readInt()==0xCAFEBABE,"Archive nominal owner is not a class file");
            in.readUnsignedShort(); in.readUnsignedShort();
            int count=in.readUnsignedShort();
            require(count>1,"Class file has no nominal owner pool");
            var names=new String[count];
            var classNames=new int[count];
            for(int i=1;i<count;i++){
                switch(in.readUnsignedByte()) {
                    case 1 -> names[i]=in.readUTF();
                    case 3,4 -> in.skipNBytes(4);
                    case 5,6 -> { require(i+1<count,"Class file has malformed wide constant"); in.skipNBytes(8); i++; }
                    case 7 -> classNames[i]=in.readUnsignedShort();
                    case 8,16,19,20 -> in.skipNBytes(2);
                    case 9,10,11,12,17,18 -> in.skipNBytes(4);
                    case 15 -> in.skipNBytes(3);
                    default -> throw new IllegalArgumentException("Unknown class-file constant while checking nominal owner");
                }
            }
            in.readUnsignedShort();
            int self=in.readUnsignedShort();
            require(self>0 && self<count && classNames[self]>0 && classNames[self]<count,
                "Class file self owner is not a class constant");
            String name=names[classNames[self]];
            require(name!=null,"Class file self owner has no name");
            return name;
        }
    }

    private static void require(boolean ok,String detail) {
        if(!ok)throw new IllegalArgumentException(detail);
    }
}
