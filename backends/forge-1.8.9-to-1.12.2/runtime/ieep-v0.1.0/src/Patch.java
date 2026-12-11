package proof.ieep.boot;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
public class Patch implements Opcodes, net.minecraft.launchwrapper.IClassTransformer {
 static final String E="net/minecraft/entity/Entity", W="Lnet/minecraft/world/World;", T="Lnet/minecraft/nbt/NBTTagCompound;";
 static final String CAP="Lnet/minecraftforge/common/capabilities/CapabilityDispatcher;";
 static boolean f(AbstractInsnNode n,int op,String owner,String name,String desc){if(!(n instanceof FieldInsnNode))return false;FieldInsnNode x=(FieldInsnNode)n;return x.getOpcode()==op&&x.owner.equals(owner)&&x.name.equals(name)&&x.desc.equals(desc);}
 static boolean m(AbstractInsnNode n,int op,String owner,String name,String desc){if(!(n instanceof MethodInsnNode))return false;MethodInsnNode x=(MethodInsnNode)n;return x.getOpcode()==op&&x.owner.equals(owner)&&x.name.equals(name)&&x.desc.equals(desc);}
 static AbstractInsnNode prev(AbstractInsnNode n){do{n=n.getPrevious();}while(n!=null&&n.getOpcode()<0);return n;}
 static AbstractInsnNode next(AbstractInsnNode n){do{n=n.getNext();}while(n!=null&&n.getOpcode()<0);return n;}
 static boolean var(AbstractInsnNode n,int op,int slot){return n instanceof VarInsnNode&&n.getOpcode()==op&&((VarInsnNode)n).var==slot;}
 static void require(boolean pass){if(!pass)throw new IllegalArgumentException("unknown Entity shape; no output");}
 public byte[] transform(String original,String mapped,byte[] raw){
  if(!"net.minecraft.entity.Entity".equals(mapped))return raw;
  if(raw==null)throw new IllegalArgumentException("missing Entity at hook");
  ClassNode c=new ClassNode();new ClassReader(raw).accept(c,0);
  try { byte[] dig=java.security.MessageDigest.getInstance("SHA-256").digest(raw); StringBuilder hex=new StringBuilder();for(byte b:dig)hex.append(String.format("%02x",b&255));if(!hex.toString().equals("3a7d3427056d1653c659867b271e4ffe1e19ee0e1a0c38cecd49ac2fbeeb5ffc"))throw new IllegalArgumentException("Unsupported pre-transform Forge Entity ABI: "+hex);System.out.println("IEEP_TRANSFORM_INPUT_SHA "+hex); }
  catch(java.security.NoSuchAlgorithmException ex){throw new AssertionError(ex);}

  require(c.name.equals(E));for(FieldNode field:c.fields)require(!field.name.equals("modporter$ieep"));
  Set<String> found=new HashSet<>();
  for(MethodNode method:c.methods){
   String hook = method.name.equals("<init>")&&method.desc.equals("("+W+")V")?"init":method.name.equals("func_189511_e")&&method.desc.equals("("+T+")"+T)?"save":method.name.equals("func_70020_e")&&method.desc.equals("("+T+")V")?"read":null;
   if(hook==null)continue;
   List<AbstractInsnNode> anchors=new ArrayList<>();
   for(AbstractInsnNode i:method.instructions.toArray()){
    if(hook.equals("init")&&m(i,INVOKESTATIC,"net/minecraftforge/event/ForgeEventFactory","gatherCapabilities","(L"+E+";)"+CAP)){
     AbstractInsnNode a=prev(prev(i)),p=prev(a);require(var(a,ALOAD,0)&&var(prev(i),ALOAD,0)&&p.getOpcode()==POP&&m(prev(p),INVOKEVIRTUAL,"net/minecraftforge/fml/common/eventhandler/EventBus","post","(Lnet/minecraftforge/fml/common/eventhandler/Event;)Z")&&f(next(i),PUTFIELD,E,"capabilities",CAP));anchors.add(a);
    } else if(!hook.equals("init")&&f(i,GETFIELD,E,"capabilities",CAP)&&next(i).getOpcode()==IFNULL){require(var(prev(i),ALOAD,0));anchors.add(prev(i));}
   }
   require(anchors.size()==1&&found.add(hook));
   InsnList added=new InsnList();added.add(new VarInsnNode(ALOAD,0));added.add(new VarInsnNode(ALOAD,1));added.add(new MethodInsnNode(INVOKESTATIC,"com/modporter/runtime/forge1122/ieep/LegacyEntityProperties",hook,"(L"+E+";"+(hook.equals("init")?W:T)+")V",false));method.instructions.insertBefore(anchors.get(0),added);
  }
  require(found.size()==3);
  c.fields.add(new FieldNode(ACC_PRIVATE|ACC_TRANSIENT|ACC_SYNTHETIC,"modporter$ieep","Ljava/util/HashMap;",null,null));
  final String h="com/modporter/runtime/forge1122/ieep/LegacyEntityProperties", cb="L"+h+"$IExtendedEntityProperties;", string="Ljava/lang/String;";
  for (MethodNode n:c.methods) require(!n.name.startsWith("modporter$ieepV1$"));
  for (boolean reg:new boolean[]{true,false}) {
   MethodNode n=new MethodNode(ACC_PUBLIC,reg?"modporter$ieepV1$register":"modporter$ieepV1$lookup",
      reg?"("+string+cb+")"+string:"("+string+")"+cb,null,null);
   n.instructions.add(new VarInsnNode(ALOAD,0));n.instructions.add(new VarInsnNode(ALOAD,1));
   if(reg)n.instructions.add(new VarInsnNode(ALOAD,2));
   n.instructions.add(new MethodInsnNode(INVOKESTATIC,h,reg?"register":"find",
      reg?"(L"+E+";"+string+cb+")"+string:"(L"+E+";"+string+")"+cb,false));
   n.instructions.add(new InsnNode(ARETURN));c.methods.add(n);
  }
  ClassWriter wr=new ClassWriter(ClassWriter.COMPUTE_MAXS);c.accept(wr);
  System.out.println("IEEP_SHARED_TRANSFORM_ONCE init=1 save=1 read=1");return wr.toByteArray();
 }
}
