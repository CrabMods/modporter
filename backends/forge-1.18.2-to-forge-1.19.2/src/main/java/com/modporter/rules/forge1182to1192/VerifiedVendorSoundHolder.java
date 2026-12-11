package com.modporter.rules.forge1182to1192;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarFile;
import org.objectweb.asm.*;

/** Recognizes only closed SoundEvent holder initializers and their exact declaration producer. */
final class VerifiedVendorSoundHolder {
    static final String SOUND="net/minecraft/sounds/SoundEvent";
    static final String LOCATION="net/minecraft/resources/ResourceLocation";
    static final String SOUND_DESCRIPTOR="L"+SOUND+";";
    static final String LOCATION_DESCRIPTOR="L"+LOCATION+";";
    static final String FACTORY="(Ljava/lang/String;)"+SOUND_DESCRIPTOR;
    static final String PREFIX="(Ljava/lang/String;)"+LOCATION_DESCRIPTOR;
    static final String REGISTRATION="(Ljava/util/function/BiConsumer;)V";
    static final String LIST="Ljava/util/List;";
    private static final int FLAGS=Opcodes.ACC_PUBLIC|Opcodes.ACC_STATIC|Opcodes.ACC_FINAL;
    record SoundField(String name,String id){}
    record Holder(String owner,String namespaceFactoryOwner,List<SoundField> ordered){}
    record Relocation(String originalOwner,String targetOwner,String field,String canonicalId){}

    static Relocation match(Holder old,Holder target,String exactField){
        require(!old.owner.equals(target.owner),"No vendor type relocation");
        var original=old.ordered.stream().filter(e->e.name.equals(exactField)).findFirst().orElseThrow(
            ()->new IllegalArgumentException("Original field isn't a closed sound event"));
        var relocated=target.ordered.stream().filter(e->e.name.equals(exactField)).findFirst().orElseThrow(
            ()->new IllegalArgumentException("Target field isn't a closed sound event"));
        require(original.id.equals(relocated.id),"Sound canonical ID changed across published holders");
        return new Relocation(old.owner,target.owner,original.name,original.id);
    }
    record Code(String name,String descriptor,int flags,List<Op> operations){}
    record Op(int code,List<Object> values){}
    record Parsed(String owner,String parent,int flags,List<String> interfaces,
                  Map<String,Integer> fields,Map<String,Code> methods){}

    static Holder read(Path vendorJar,String owner)throws IOException{
        require(owner.matches("[a-zA-Z0-9_$/]+")&&!owner.startsWith("/")&&!owner.endsWith("/"),"Invalid sound holder owner");
        try(var archive=new JarFile(vendorJar.toFile(),true)) {
            var parsed=load(archive,owner);
            require(parsed.parent.equals("java/lang/Object")&&parsed.interfaces.isEmpty()&&
                (parsed.flags&(Opcodes.ACC_PUBLIC|Opcodes.ACC_FINAL))==(Opcodes.ACC_PUBLIC|Opcodes.ACC_FINAL),
                "Sound holder must be a public final direct Object type");
            var initializer=method(parsed,"<clinit>","()V").operations;
            require(initializer.size()>8&&initializer.get(0).equals(op(Opcodes.NEW,"java/util/ArrayList"))&&
                initializer.get(1).equals(op(Opcodes.DUP))&&initializer.get(2).equals(op(Opcodes.INVOKESPECIAL,"java/util/ArrayList","<init>","()V",false)),
                "Unproved sound list initialization");
            var setList=initializer.get(3);
            require(is(setList,Opcodes.PUTSTATIC,owner,LIST),"Unproved sound list field");
            var listField=(String)setList.values.get(1);
            require((parsed.fields.getOrDefault(listField+LIST,0)&
                (Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC|Opcodes.ACC_FINAL))==
                (Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC|Opcodes.ACC_FINAL),
                "Sound list must not escape as a mutable field");
            var ctor=method(parsed,"<init>","()V");
            require(parsed.methods.size()==4 && (ctor.flags&Opcodes.ACC_PRIVATE)!=0&&ctor.operations.equals(List.of(
                op(Opcodes.ALOAD,0),op(Opcodes.INVOKESPECIAL,"java/lang/Object","<init>","()V",false),op(Opcodes.RETURN))),
                "Unexpected extra call or exposure on sound holder");
            var factory=initializer.get(5);
            require(is(factory,Opcodes.INVOKESTATIC,owner,FACTORY),"Unproved sound factory");
            var factoryCode=method(parsed,(String)factory.values.get(1),FACTORY);
            require((factoryCode.flags&(Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC))==(Opcodes.ACC_PRIVATE|Opcodes.ACC_STATIC),"Open sound factory");
            var op=factoryCode.operations;
            require(op.size()==12,"Unexpected sound factory instructions");
            var ext=op.get(3);
            require(ext.code==Opcodes.INVOKESTATIC&&ext.values.get(2).equals(PREFIX),"Unproved namespaced sound ID factory");
            var prefixOwner=(String)ext.values.get(0);
            var prefixClass=load(archive,prefixOwner);
            require(prefixClass.parent.equals("java/lang/Object")&&prefixClass.interfaces.isEmpty()&&
                !prefixClass.methods.containsKey("<clinit>()V"),"Observable prefix class initialization");
            var prefix=method(prefixClass,(String)ext.values.get(1),PREFIX);
            require((prefix.flags&Opcodes.ACC_STATIC)!=0&&prefix.operations.size()==6,"Unproved sound namespace factory");
            var key=prefix.operations.get(2);
            require(key.code==Opcodes.LDC&&key.values.get(0) instanceof String,"Dynamic sound namespace");
            var namespace=(String)key.values.get(0);
            require(namespace.matches("[a-z0-9_.-]+")&&prefix.operations.equals(List.of(
                op(Opcodes.NEW,LOCATION),op(Opcodes.DUP),op(Opcodes.LDC,namespace),op(Opcodes.ALOAD,0),
                op(Opcodes.INVOKESPECIAL,LOCATION,"<init>","(Ljava/lang/String;Ljava/lang/String;)V",false),op(Opcodes.ARETURN))),
                "Unproved sound resource construction");
            // The native factory returns the newly allocated event after appending that exact object.
            var expected=List.of(op(Opcodes.NEW,SOUND),op(Opcodes.DUP),op(Opcodes.ALOAD,0),ext,
                op(Opcodes.INVOKESPECIAL,SOUND,"<init>","("+LOCATION_DESCRIPTOR+")V",false),
                op(Opcodes.ASTORE,1),op(Opcodes.GETSTATIC,owner,listField,LIST),op(Opcodes.ALOAD,1),
                op(Opcodes.INVOKEINTERFACE,"java/util/List","add","(Ljava/lang/Object;)Z",true),
                op(Opcodes.POP),op(Opcodes.ALOAD,1),op(Opcodes.ARETURN));
            require(op.equals(expected),"Sound factory performs extra operations or changes identity");
            var out=new ArrayList<SoundField>();
            var ids=new HashSet<String>();
            var names=new HashSet<String>();
            require((initializer.size()-5)%3==0&&initializer.get(initializer.size()-1).equals(op(Opcodes.RETURN)),
                "Unexpected sequence in sound holder");
            for(int i=4;i<initializer.size()-1;i+=3) {
                var name=initializer.get(i);
                var put=initializer.get(i+2);
                require(name.code==Opcodes.LDC&&name.values.get(0) instanceof String&&initializer.get(i+1).equals(factory)&&
                    is(put,Opcodes.PUTSTATIC,owner,SOUND_DESCRIPTOR),"Dynamic sound initializer");
                var keyPath=(String)name.values.get(0);
                var field=(String)put.values.get(1);
                require(keyPath.matches("[a-z0-9/._-]+")&&ids.add(keyPath)&&names.add(field)&&
                    (parsed.fields.getOrDefault(field+SOUND_DESCRIPTOR,0)&FLAGS)==FLAGS,
                    "Duplicate, nonpublic, or mutable sound binding");
                out.add(new SoundField(field,namespace+":"+keyPath));
            }
            var producers=parsed.methods.values().stream().filter(m->m.descriptor.equals(REGISTRATION)&&
                (m.flags&(Opcodes.ACC_PUBLIC|Opcodes.ACC_STATIC))==(Opcodes.ACC_PUBLIC|Opcodes.ACC_STATIC)).toList();
            require(producers.size()==1&&exactProducer(owner,listField,producers.get(0).operations),"Unproved sound registration callback");
            return new Holder(owner,prefixOwner,List.copyOf(out));
        }
    }

    private static boolean exactProducer(String owner,String list,List<Op> ops){
        // Branch labels are normalized by actual instruction offsets, not names or frame order.
        return ops.equals(List.of(
            op(Opcodes.GETSTATIC,owner,list,LIST),op(Opcodes.INVOKEINTERFACE,"java/util/List","iterator","()Ljava/util/Iterator;",true),op(Opcodes.ASTORE,1),
            op(Opcodes.ALOAD,1),op(Opcodes.INVOKEINTERFACE,"java/util/Iterator","hasNext","()Z",true),op(Opcodes.IFEQ,16),
            op(Opcodes.ALOAD,1),op(Opcodes.INVOKEINTERFACE,"java/util/Iterator","next","()Ljava/lang/Object;",true),
            op(Opcodes.CHECKCAST,SOUND),op(Opcodes.ASTORE,2),op(Opcodes.ALOAD,0),op(Opcodes.ALOAD,2),op(Opcodes.ALOAD,2),
            op(Opcodes.INVOKEVIRTUAL,SOUND,"m_11660_","()"+LOCATION_DESCRIPTOR,false),
            op(Opcodes.INVOKEINTERFACE,"java/util/function/BiConsumer","accept","(Ljava/lang/Object;Ljava/lang/Object;)V",true),
            op(Opcodes.GOTO,3),op(Opcodes.RETURN)));
    }
    private static boolean is(Op op,int code,String owner,String descriptor){
        return op.code==code&&op.values.get(0).equals(owner)&&op.values.get(2).equals(descriptor);
    }
    private static Code method(Parsed parsed,String name,String desc){
        var m=parsed.methods.get(name+desc);
        require(m!=null,"Missing sound linkage method");
        return m;
    }
    private static Parsed load(JarFile jar,String name)throws IOException{
        byte[] bytes;
        var exact=name+".class";
        var matches=jar.stream().filter(e->e.getName().equals(exact)||
            e.getName().startsWith("META-INF/versions/")&&e.getName().endsWith("/"+exact)).toList();
        require(matches.size()==1&&matches.get(0).getName().equals(exact),"Missing, duplicate, or multirelease holder");
        try(var in=jar.getInputStream(matches.get(0))){bytes=in.readNBytes(400_001);}
        require(bytes.length<=400_000,"Holder analysis exceeds budget");
        var out=new Parsed[1];
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9){
            @Override public void visit(int v,int f,String owner,String sig,String p,String[] types){
                out[0]=new Parsed(owner,p,f,List.of(types),new HashMap<>(),new HashMap<>());
            }
            @Override public FieldVisitor visitField(int flags,String field,String type,String s,Object value){
                require(out[0].fields.putIfAbsent(field+type,flags)==null,"Duplicate holder field");
                return null;
            }
            @Override public MethodVisitor visitMethod(int flags,String method,String type,String sig,String[] ex){
                var ops=new ArrayList<Op>(); var labels=new IdentityHashMap<Label,Integer>();
                return new MethodVisitor(Opcodes.ASM9){
                    @Override public void visitInsn(int code){ops.add(op(code));}
                    @Override public void visitIntInsn(int code,int n){ops.add(op(code,n));}
                    @Override public void visitVarInsn(int code,int slot){ops.add(op(code,slot));}
                    @Override public void visitTypeInsn(int code,String owner){ops.add(op(code,owner));}
                    @Override public void visitFieldInsn(int code,String owner,String n,String t){ops.add(op(code,owner,n,t));}
                    @Override public void visitMethodInsn(int code,String owner,String n,String t,boolean itf){ops.add(op(code,owner,n,t,itf));}
                    @Override public void visitLabel(Label label){labels.put(label,ops.size());}
                    @Override public void visitLdcInsn(Object x){ops.add(op(Opcodes.LDC,x));}
                    @Override public void visitJumpInsn(int code,Label label){ops.add(op(code,label));}
                    @Override public void visitInvokeDynamicInsn(String n,String t,Handle handle,Object... args){ops.add(op(-100));}
                    @Override public void visitIincInsn(int n,int by){ops.add(op(-101));}
                    @Override public void visitTableSwitchInsn(int a,int b,Label def,Label... targets){ops.add(op(-102));}
                    @Override public void visitLookupSwitchInsn(Label def,int[] keys,Label[] targets){ops.add(op(-103));}
                    @Override public void visitMultiANewArrayInsn(String desc,int n){ops.add(op(-104));}
                    @Override public void visitTryCatchBlock(Label a,Label b,Label h,String t){ops.add(op(-105));}
                    @Override public void visitEnd(){
                        var flat=ops.stream().map(o->o.values.size()==1&&o.values.get(0) instanceof Label l?
                            op(o.code,labels.getOrDefault(l,-1)):o).toList();
                        require(out[0].methods.putIfAbsent(method+type,new Code(method,type,flags,flat))==null,"Duplicate holder method");
                    }
                };
            }
        },ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        require(out[0]!=null&&name.equals(out[0].owner),"Holder identity did not match ABI path");
        return out[0];
    }
    private static Op op(int code,Object... values){return new Op(code,List.of(values));}
    private static void require(boolean ok,String cause){if(!ok)throw new IllegalArgumentException(cause);}
}

