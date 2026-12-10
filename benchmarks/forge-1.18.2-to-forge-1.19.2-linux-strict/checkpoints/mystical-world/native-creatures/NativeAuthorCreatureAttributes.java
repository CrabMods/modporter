package portable.creatures;


/** Executes the actual ported creature owner methods on authenticated stock target classes. */
public final class NativeAuthorCreatureAttributes {
    private static void equal(double want, double got, String what) {
        if(Double.compare(want,got)!=0) throw new AssertionError(what+" got "+got+" != "+want);
    }
    public static void main(String[] args) throws Exception {
        Class.forName("ab").getMethod("a").invoke(null);
        Class.forName("abd").getMethod("a").invoke(null);
        String prefix="mysticmods.mysticalworld.entity.";
        Class<?> attrs=Class.forName("bdd"), type=Class.forName("bcy"), sup=Class.forName("bdc");
        var getBase=sup.getMethod("b",type); var getValue=sup.getMethod("a",type);
        Object health=attrs.getField("a").get(null), speed=attrs.getField("d").get(null),
            knock=attrs.getField("c").get(null);
        String[] names={"ClamEntity","FrogEntity","DeerEntity"};
        double[][] expected={{20D,0D},{6D,0.5D},{15D,0.2D}};
        int checks=0;
        for(int i=0;i<names.length;i++) {
            var species=Class.forName(prefix+names[i]);
            Object realBuilder=species.getMethod("attributes").invoke(null);
            Object realSupplier=realBuilder.getClass().getMethod("a").invoke(realBuilder);
            equal(expected[i][0],(double)getBase.invoke(realSupplier,health),names[i]+" authored health");
            equal(expected[i][1],(double)getBase.invoke(realSupplier,speed),names[i]+" authored speed");
            equal(expected[i][0],(double)getValue.invoke(realSupplier,health),names[i]+" native health");
            equal(expected[i][1],(double)getValue.invoke(realSupplier,speed),names[i]+" native speed");
            checks+=4;
            if(i==0) {
                equal(5D,(double)getBase.invoke(realSupplier,knock),names[i]+" original authored knockback setting");
                equal(1D,(double)getValue.invoke(realSupplier,knock),names[i]+" real 1.19.2 bounded knockback effective value");
                var a=species.getField("isEnder").get(null);
                var b=species.getField("age").get(null);
                var id=Class.forName("aaj").getMethod("a");
                if((int)id.invoke(b)!=(int)id.invoke(a)+1) throw new AssertionError("Native Clam age watcher not immediately after ender flag");
                checks+=3;
            }
        }
        System.out.println("Three exact compiled author creatures call real target AttributeSupplier: "+checks+" authored/base/effective/synced-ID assertions passed; no entity instantiation, spawn, ticking, client rendering or gameplay.");
    }
}
