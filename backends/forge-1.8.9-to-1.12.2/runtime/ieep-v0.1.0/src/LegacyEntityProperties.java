package com.modporter.runtime.forge1122.ieep;
import java.lang.reflect.*;
import java.util.*;
import net.minecraft.entity.Entity;
import net.minecraft.world.World;
import net.minecraft.nbt.NBTTagCompound;
public final class LegacyEntityProperties {
 static final Field STATE=field();
 static Field field(){try{Field f=Entity.class.getDeclaredField("modporter$ieep");f.setAccessible(true);return f;}catch(Exception ex){throw new ExceptionInInitializerError(ex);}}
 public interface IExtendedEntityProperties {void init(Entity e,World w);void saveNBTData(NBTTagCompound root);void loadNBTData(NBTTagCompound root);}
 @SuppressWarnings("unchecked") static HashMap<String,IExtendedEntityProperties> state(Entity e,boolean create){try{
  HashMap<String,IExtendedEntityProperties> m=(HashMap<String,IExtendedEntityProperties>) STATE.get(e);if(m==null&&create){m=new HashMap<>();STATE.set(e,m);}return m;
 }catch(IllegalAccessException ex){throw new IllegalStateException(ex);}}
 public static String register(Entity e,String key,IExtendedEntityProperties p){if(key==null||p==null)return "";HashMap<String,IExtendedEntityProperties> m=state(e,true);
  String k=key;int i=1;while(m.containsKey(k))k=String.format("%s%d",key,i++);m.put(k,p);return k;}
 public static IExtendedEntityProperties find(Entity e,String k){HashMap<String,IExtendedEntityProperties> m=state(e,false);return m==null?null:m.get(k);}
 public static void init(Entity e,World w){HashMap<String,IExtendedEntityProperties> m=state(e,false);if(m!=null)for(IExtendedEntityProperties p:m.values())p.init(e,w);}
 public static void read(Entity e,NBTTagCompound t){io(e,t,false);}
 public static void save(Entity e,NBTTagCompound t){io(e,t,true);}
 static void io(Entity e,NBTTagCompound t,boolean write){HashMap<String,IExtendedEntityProperties> m=state(e,false);if(m==null)return;
  for(String k:m.keySet()) try{IExtendedEntityProperties p=m.get(k);if(write)p.saveNBTData(t);else p.loadNBTData(t);}catch(Throwable ex){System.out.println("CALLBACK_THROW "+k);}
 }
}
