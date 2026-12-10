import mods.battlegear2.api.core.NativeShieldDecision;
public final class NativeShieldDecisionFixture {
    public static void main(String[] args){
        int checked=0;
        for(int x=-5;x<=5;x++) for(int z=-5;z<=5;z++) if(x!=0||z!=0)
          for(int facing=-360;facing<=360;facing+=5) {
            float old=(float)(Math.atan2(z,x)*180D/Math.PI)-facing;
            old=old-90;
            while(old<-180) old+=360;
            while(old>=180) old-=360;
            float port=NativeShieldDecision.yaw(x,z,facing,()->0.0D);
            if(Float.floatToIntBits(port)!=Float.floatToIntBits(old)) throw new AssertionError();
            for(int halfArc=0;halfArc<=180;halfArc+=10)
              if(NativeShieldDecision.within(port,halfArc)!=(old<halfArc&&old>-halfArc)) throw new AssertionError();
            checked++;
          }
        if(NativeShieldDecision.within(45,45)||NativeShieldDecision.within(-45,45)) throw new AssertionError("strict edges");
        if(NativeShieldDecision.durabilityDamage(4.75F,2.0F)!=3 || NativeShieldDecision.durabilityDamage(2F,2F)!=0)
          throw new AssertionError("durability");
        if(!Float.isNaN(NativeShieldDecision.yaw(0,1,Float.NaN,()->0.0D))
                || !Float.isFinite(NativeShieldDecision.yaw(1,0,Float.MAX_VALUE,()->0.0D))) throw new AssertionError("abnormal angle normalization");
        System.out.println("BATTLEGEAR_NATIVE_SHIELD_DECISION_COMPONENT_PASS directions="+checked+" arcs_each=19 exact_edges=2 exact_durability=2 abnormal_angle_guards=2");
    }
}
