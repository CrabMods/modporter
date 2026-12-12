package com.modporter.rules.forge1182to1192;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.jar.JarFile;
import org.objectweb.asm.*;

/** Reads stock field keys from the two pinned three-owner projections themselves; no mod names or spelling heuristics. */
final class StockSoundStringCatalog {
    private static final String OLD="0a64678cd620f5c1811beca6c107861af669c7d39622f38858869f5f070fd5b6";
    private static final String TARGET="a07c72fb76372d521054de2ef8a03b9fa99a794c26590d3d8e9338ba7f7b1328";
    private static final String EVENTS="net/minecraft/sounds/SoundEvents";
    private static final String SOUND="net/minecraft/sounds/SoundEvent";
    private static final String OBJECT="L"+SOUND+";";
    private static final String RESOURCE="net/minecraft/resources/ResourceLocation";
    private static final String FACTORY="(Ljava/lang/String;)"+OBJECT;
    private static final String REG="net/minecraft/core/Registry";
    private StockSoundStringCatalog() {}

    static Map<String,String> intersectNamed(Path old, Path target) throws Exception {
        verifyResourceFactory(old, NamedResourceClasspath.OLD);
        verifyResourceFactory(target, NamedResourceClasspath.TARGET);
        return intersectPinned(old, NamedResourceClasspath.OLD, target, NamedResourceClasspath.TARGET);
    }
    static Map<String,String> intersectOriginal(Path original, Path bridge, Path target) throws Exception {
        var common = intersectNamed(bridge, target);
        // The early API has no two-string static factory. Check the original registration and
        // string projection, but never ask it to resolve code that did not yet exist.
        var first = intersectPinned(original, NamedResourceClasspath.ORIGINAL, bridge, NamedResourceClasspath.OLD);
        var values = new TreeMap<String,String>();
        first.forEach((k,v) -> { if (v.equals(common.get(k))) values.put(k,v); });
        require(!values.isEmpty(), "No common stock sound across all three named SDKs");
        return Collections.unmodifiableMap(values);
    }
    // This profile also edits canonical two-string keys. Check actual allocation instructions,
    // not just the presence of a same-named factory on the target.
    private static void verifyResourceFactory(Path path, String pin) throws Exception {
        new ClassReader(classBytes(path, pin, RESOURCE)).accept(new ClassVisitor(Opcodes.ASM9) {
            int count;
            @Override public MethodVisitor visitMethod(int access, String n, String d, String sig, String[] exceptions) {
                if (!n.equals("fromNamespaceAndPath") ||
                    !d.equals("(Ljava/lang/String;Ljava/lang/String;)L"+RESOURCE+";")) return null;
                require(flags(access, Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC), "Wrong named resource factory");
                count++;
                return new TokenVisitor() {
                    final List<String> ops = new ArrayList<>();
                    @Override void op(String token) { ops.add(token); }
                    @Override public void visitEnd() {
                        require(ops.equals(List.of("T187:"+RESOURCE, "I89", "V25:0", "V25:1",
                            "M183:"+RESOURCE+":<init>:(Ljava/lang/String;Ljava/lang/String;)V:false", "I176")),
                            "Resource factory does not allocate the original checked value");
                    }
                };
            }
            @Override public void visitEnd() { require(count == 1, "Missing verified named resource factory"); }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
    }
    static Map<String,String> intersect(Path old,Path target)throws Exception {
        return intersectPinned(old,OLD,target,TARGET);
    }
    private static Map<String,String> intersectPinned(Path old,String oldPin,Path target,String targetPin)throws Exception {
        verifyStringProjection(old,oldPin);verifyStringProjection(target,targetPin);
        var first=read(old,oldPin);var second=read(target,targetPin);var same=new TreeMap<String,String>();
        first.forEach((k,v)->{if(v.equals(second.get(k)))same.put(k,v);});
        require(!same.isEmpty(),"No verifiable common stock SoundEvents field");
        return Collections.unmodifiableMap(same);
    }
    private static void verifyStringProjection(Path path,String pin)throws Exception {
        new ClassReader(classBytes(path,pin,SOUND)).accept(new ClassVisitor(Opcodes.ASM9) {
            int fieldCount, getterCount;
            @Override public FieldVisitor visitField(int access,String n,String d,String sig,Object value) {
                if(n.equals("location")&&d.equals("L"+RESOURCE+";")&&flags(access,Opcodes.ACC_FINAL)&&
                    (access&Opcodes.ACC_STATIC)==0) fieldCount++;
                return null;
            }
            @Override public MethodVisitor visitMethod(int access,String n,String d,String sig,String[] exceptions) {
                if(!n.equals("getLocation")||!d.equals("()L"+RESOURCE+";"))return null;
                require(flags(access,Opcodes.ACC_PUBLIC)&&(access&Opcodes.ACC_STATIC)==0,"Wrong stock sound location getter");
                getterCount++;
                return new TokenVisitor(){
                    final List<String> ops=new ArrayList<>();
                    @Override void op(String token){ops.add(token);}
                    @Override public void visitEnd(){
                        require(ops.equals(List.of("V25:0","F180:"+SOUND+":location:L"+RESOURCE+";","I176")),
                            "Changed stock sound location projection");
                    }
                };
            }
            @Override public void visitEnd(){require(fieldCount==1&&getterCount==1,"Missing verified native sound location projection");}
        },ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        new ClassReader(classBytes(path,pin,RESOURCE)).accept(new ClassVisitor(Opcodes.ASM9){
            int methods;
            @Override public MethodVisitor visitMethod(int access,String n,String d,String sig,String[] exceptions){
                if(!n.equals("toString")||!d.equals("()Ljava/lang/String;"))return null;
                require(flags(access,Opcodes.ACC_PUBLIC)&&(access&Opcodes.ACC_STATIC)==0,"Wrong stock location toString");
                methods++;
                return new TokenVisitor(){
                    final List<String> ops=new ArrayList<>();
                    @Override void op(String token){ops.add(token);}
                    @Override public void visitInvokeDynamicInsn(String name,String descriptor,Handle method,Object... args){
                        require(name.equals("makeConcatWithConstants")&&descriptor.equals("(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;")&&
                            method.getTag()==Opcodes.H_INVOKESTATIC&&method.getOwner().equals("java/lang/invoke/StringConcatFactory")&&
                            method.getName().equals("makeConcatWithConstants")&&args.length==1&&args[0].equals("\u0001:\u0001"),
                            "Changed stock location string bootstrap");
                        op("concat");
                    }
                    @Override public void visitEnd(){
                        require(ops.equals(List.of("V25:0","F180:"+RESOURCE+":namespace:Ljava/lang/String;",
                            "V25:0","F180:"+RESOURCE+":path:Ljava/lang/String;","concat","I176")),"Changed stock location string projection");
                    }
                };
            }
            @Override public void visitEnd(){require(methods==1,"Missing verified native location toString");}
        },ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
    }
    private static byte[] classBytes(Path path,String pin,String name)throws Exception{
        require(path.isAbsolute()&&path.toRealPath().equals(path)&&Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&sha(path).equals(pin),
            "Unverified named stock sound SDK");
        try(var jar=new JarFile(path.toFile(),false)){
            var watch=name+".class";
            require(jar.stream().filter(e->e.getName().equals(watch)).count()==1&&
                jar.stream().noneMatch(e->e.getName().startsWith("META-INF/versions/")&&e.getName().endsWith("/"+watch)),
                "Ambiguous stock sound class entry");
            try(var input=jar.getInputStream(jar.getJarEntry(watch))){return input.readAllBytes();}
        }
    }
    private static Map<String,String> read(Path path,String pin)throws Exception{
        byte[] data=classBytes(path,pin,EVENTS);
        var fields=new HashSet<String>();var assigned=new HashSet<String>();
        var values=new HashMap<String,String>();var register=new ArrayList<String>();
        int[] methods={0,0};
        new ClassReader(data).accept(new ClassVisitor(Opcodes.ASM9){
            @Override public void visit(int version,int access,String n,String signature,String parent,String[] interfaces){
                require(EVENTS.equals(n),"Wrong stock sound class");
            }
            @Override public FieldVisitor visitField(int access,String n,String d,String signature,Object v){
                if(OBJECT.equals(d)&&flags(access,Opcodes.ACC_PUBLIC|Opcodes.ACC_STATIC|Opcodes.ACC_FINAL))fields.add(n);
                return null;
            }
            @Override public MethodVisitor visitMethod(int access,String name,String desc,String sig,String[] exceptions){
                if(name.equals("register")&&desc.equals(FACTORY)) {
                    require(flags(access,Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC),"Wrong native sound registration factory");
                    methods[0]++;
                    return new TokenVisitor(){@Override void op(String token){register.add(token);}};
                }
                if(!name.equals("<clinit>")||!desc.equals("()V"))return null;
                methods[1]++;
                return new TokenVisitor(){
                    String literal;boolean factory;
                    @Override public void visitLdcInsn(Object v){
                        literal=v instanceof String lit&&lit.matches("(?:[a-z0-9_.-]+:)?[a-z0-9_./-]+")?lit:null;
                        factory=false;
                    }
                    @Override public void visitMethodInsn(int opcode,String owner,String n,String d,boolean iface) {
                        if(opcode==Opcodes.INVOKESTATIC&&!iface&&owner.equals(EVENTS)&&n.equals("register")&&d.equals(FACTORY)&&literal!=null&&!factory)factory=true;
                        else op("");
                    }
                    @Override public void visitFieldInsn(int opcode,String owner,String n,String d){
                        if(opcode==Opcodes.PUTSTATIC&&owner.equals(EVENTS)&&OBJECT.equals(d)){
                            require(assigned.add(n),"Repeated stock SoundEvents field assignment");
                            if(factory&&fields.contains(n))values.put(n,literal.contains(":")?literal:"minecraft:"+literal);
                        }
                        op("");
                    }
                    @Override void op(String ignored){literal=null;factory=false;}
                };
            }
        },ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        var expected=List.of("F178:"+REG+":SOUND_EVENT:L"+REG+";","V25:0","T187:"+SOUND,"I89","T187:"+RESOURCE,
            "I89","V25:0","M183:"+RESOURCE+":<init>:(Ljava/lang/String;)V:false",
            "M183:"+SOUND+":<init>:(L"+RESOURCE+";)V:false",
            "M184:"+REG+":register:(L"+REG+";Ljava/lang/String;Ljava/lang/Object;)Ljava/lang/Object;:false","T192:"+SOUND,"I176");
        require(methods[0]==1&&methods[1]==1&&register.equals(expected),"Native stock sound key/location factory no longer identical");
        return Map.copyOf(values);
    }
    private abstract static class TokenVisitor extends MethodVisitor{
        TokenVisitor(){super(Opcodes.ASM9);}
        abstract void op(String token);
        @Override public void visitInsn(int opcode){op("I"+opcode);}
        @Override public void visitVarInsn(int opcode,int index){op("V"+opcode+":"+index);}
        @Override public void visitTypeInsn(int opcode,String type){op("T"+opcode+":"+type);}
        @Override public void visitFieldInsn(int opcode,String owner,String n,String d){op("F"+opcode+":"+owner+":"+n+":"+d);}
        @Override public void visitMethodInsn(int opcode,String owner,String n,String d,boolean iface){op("M"+opcode+":"+owner+":"+n+":"+d+":"+iface);}
        @Override public void visitJumpInsn(int opcode,Label l){op("J"+opcode);}
        @Override public void visitLabel(Label l){op("L");}
        @Override public void visitLdcInsn(Object o){op("C");}
        @Override public void visitIntInsn(int op,int v){op("P");}
        @Override public void visitInvokeDynamicInsn(String n,String d,Handle b,Object...args){op("D");}
        @Override public void visitIincInsn(int v,int x){op("A");}
        @Override public void visitTableSwitchInsn(int a,int b,Label d,Label...c){op("S");}
        @Override public void visitLookupSwitchInsn(Label d,int[] k,Label[] l){op("K");}
        @Override public void visitMultiANewArrayInsn(String d,int n){op("N");}
        @Override public void visitTryCatchBlock(Label start,Label end,Label handler,String type){op("X");}
    }
    private static boolean flags(int actual,int wanted){return (actual&wanted)==wanted;}
    private static String sha(Path p)throws Exception{
        var d=MessageDigest.getInstance("SHA-256");
        try(var in=Files.newInputStream(p,LinkOption.NOFOLLOW_LINKS)){var buf=new byte[65536];for(int n;(n=in.read(buf))>=0;)d.update(buf,0,n);}
        return HexFormat.of().formatHex(d.digest());
    }
    private static void require(boolean cond,String reason){if(!cond)throw new IllegalArgumentException(reason);}
}
