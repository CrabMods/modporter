package portable.fixture;
import java.util.*;
import static portable.fixture.LegacyConfigPolicy.*;
public class LegacyConfigPolicySmoke {
   static Set<String> bits(int b){
      Set<String> set=new HashSet<>();
      if((b&1)!=0)set.add("HILLS");
      if((b&2)!=0)set.add("FOREST");
      if((b&4)!=0)set.add("NETHER");
      if((b&8)!=0)set.add("");
      return set;
   }
   static boolean featureOld(boolean on,boolean applies,Set<String> t,Set<String> allow,Set<String> deny){
      if(!on)return false;
      for(String bad:deny)if(t.contains(bad))return false;
      boolean place=allow.isEmpty();
      for(String ok:allow)if(t.contains(ok)){place=true;break;}
      if(!place)return false;
      if(applies)return true;
      return false;
   }
   static boolean oldSpawn(int w,Set<String> actual,List<String> allowed,Realm restriction,Realm knownSourceCategory) {
      if(w<=0)return false;
      Set<String> intersect=new HashSet<>(actual);
      intersect.retainAll(allowed);
      if(intersect.isEmpty())return false;
      if(restriction==Realm.NETHER && knownSourceCategory==Realm.NETHER)return true;
      if(restriction==Realm.OVERWORLD && knownSourceCategory!=Realm.NETHER && knownSourceCategory!=Realm.END)return true;
      if(restriction==Realm.END && knownSourceCategory==Realm.END)return true;
      return false;
   }
   public static void main(String[] args){
      int g=0,m=0;
      for(int x=0;x<16;x++)for(int y=0;y<16;y++)for(int z=0;z<16;z++)
       for(int e=0;e<2;e++)for(int f=0;f<2;f++){
         if(feature(e==1,f==1,bits(x),bits(y),bits(z))!=featureOld(e==1,f==1,bits(x),bits(y),bits(z)))throw new AssertionError();
         g++;
       }
      for(int x=0;x<16;x++)for(int y=0;y<16;y++)for(int w:new int[]{0,2,256})
       for(Realm r:Realm.values())for(Realm a:Realm.values()) {
        if(a==Realm.UNRESOLVED){
         if(spawn(w,bits(x),List.copyOf(bits(y)),r,a))throw new AssertionError();
        }else if(spawn(w,bits(x),List.copyOf(bits(y)),r,a)!=oldSpawn(w,bits(x),List.copyOf(bits(y)),r,a))throw new AssertionError();
        m++;
       }
      if(!legacyTypes("").equals(List.of("")) || !legacyTypes(",").isEmpty()
        || !legacyTypes("fOrEsT, hills,NETHER,").equals(List.of("FOREST"," HILLS","NETHER")))throw new AssertionError();
      System.out.println("Legacy decision parity: "+g+" feature, "+m+" spawn/unknown realm controls; literal-empty, empty-result and no-trim parsing differentiated");
   }
}
