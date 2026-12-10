import mods.battlegear2.api.core.NativeOffhandSwingState;

/** Literal extracted source-opcode reference, plus exhaustive short event-order comparisons. */
public final class NativeOffhandSwingFixture {
    private static final class TransformerReference {
        boolean active;
        int i;
        float now,prev;
        void swing(int span) {
            if (active && i < span / 2 && i >= 0) return;
            i=-1; active=true;
        }
        void tick(int span,int special) {
            prev=now;
            if (active) { i=i+1; if(i>=span) {i=0;active=false;} }
            else {i=0;}
            now=((float)i)/((float)span);
            if(special>0){active=false;now=0;i=0;}
        }
        float interpolate(float t) {
            float diff=now-prev;
            if(diff<0) diff=diff+1;
            return prev+diff*t;
        }
    }
    public static void main(String[] args) {
        long comparisons=0;
        for(int span=1;span<=12;span++){
            for(int actions=0;actions<6561;actions++){ // 3^8 event traces
                final NativeOffhandSwingState state=new NativeOffhandSwingState();
                final TransformerReference ref=new TransformerReference();
                int n=actions;
                for(int k=0;k<8;k++,n/=3) {
                    final int op=n%3;
                    if(op==0){state.swing(span);ref.swing(span);}
                    else {state.tick(span,op==2?2:0);ref.tick(span,op==2?2:0);}
                    for(float frame:new float[]{0F,0.25F,0.5F,0.75F,1F}){
                        if(Float.floatToIntBits(state.interpolate(frame))!=Float.floatToIntBits(ref.interpolate(frame)))
                            throw new AssertionError("span="+span+" actions="+actions+" step="+k);
                        comparisons++;
                    }
                }
            }
        }
        System.out.println("BATTLEGEAR_OFFHAND_ANIMATION_OPCODES_PASS comparisons="+comparisons+" simultaneous_native_main_not_used=1");
    }
}
