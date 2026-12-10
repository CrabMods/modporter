package portable.creatures;

/** Compare exact original authored parameters with actual recompiled owner methods on the native target. */
public final class AllAuthorCreatureAttributes {
    private static final Object[][] EXPECTED = {
       {"BeetleEntity",10D,0.15D,Double.NaN,Double.NaN},
       {"ClamEntity",20D,0D,Double.NaN,Double.NaN},
       {"DeerEntity",15D,0.2D,Double.NaN,Double.NaN},
       {"DuckEntity",10D,0.2D,Double.NaN,Double.NaN},
       {"EnderminiEntity",10D,0.35D,0.5D,64D},
       {"FennecEntity",10D,0.3D,2D,Double.NaN},
       {"FrogEntity",6D,0.5D,Double.NaN,Double.NaN},
       {"HellSproutEntity",8D,0.2D,Double.NaN,Double.NaN},
       {"LavaCatEntity",20D,0.25D,2D,Double.NaN},
       {"OwlEntity",6D,0.2D,Double.NaN,Double.NaN},
       {"SilkwormEntity",10D,0.15D,Double.NaN,Double.NaN},
       {"SproutEntity",8D,0.2D,Double.NaN,Double.NaN}
    };
    private static void equal(double want, Object got, String label) {
        if(Double.compare(want,(double)got)!=0) throw new AssertionError(label+" got "+got+" expected "+want);
    }
    public static void main(String[] args) throws Exception {
        Class.forName("ab").getMethod("a").invoke(null);
        Class.forName("abd").getMethod("a").invoke(null);
        Class<?> attrs=Class.forName("bdd"), type=Class.forName("bcy"), supplier=Class.forName("bdc");
        var base=supplier.getMethod("b",type); var effective=supplier.getMethod("a",type);
        Object[] declared={attrs.getField("a").get(null),attrs.getField("d").get(null),attrs.getField("f").get(null),attrs.getField("b").get(null)};
        int pass=0, checks=0;
        var failures=new java.util.ArrayList<String>();
        for(var row:EXPECTED) {
            try {
                var owner=Class.forName("mysticmods.mysticalworld.entity."+row[0]);
                var builder=owner.getMethod("attributes").invoke(null);
                var result=builder.getClass().getMethod("a").invoke(builder);
                int scope=0;
                for(int i=0;i<declared.length;i++) {
                    double value=(double)row[i+1];
                    if(Double.isNaN(value))continue;
                    equal(value,base.invoke(result,declared[i]),row[0]+" base "+i);
                    equal(value,effective.invoke(result,declared[i]),row[0]+" effective "+i);
                    scope+=2;
                }
                if(row[0].equals("OwlEntity")) {
                    Object flying=attrs.getField("e").get(null);
                    equal(0.55D,base.invoke(result,flying),"Owl base flying speed");
                    equal(0.55D,effective.invoke(result,flying),"Owl effective flying speed");
                    scope+=2;
                }
                if(row[0].equals("ClamEntity")) {
                    Object knock=attrs.getField("c").get(null);
                    equal(5D,base.invoke(result,knock),"Clam authored knockback");
                    equal(1D,effective.invoke(result,knock),"Clam native bounded knockback");
                    scope+=2;
                }
                checks+=scope;
                pass++;
                System.out.println("ACTUAL TARGET ATTRIBUTE OWNER "+row[0]+" "+scope);
            } catch (Throwable t) {
                var failure=(t instanceof java.lang.reflect.InvocationTargetException e)?e.getCause():t;
                failures.add(row[0]+": "+failure);
            }
        }
        System.out.println("Exact original authored methods on genuine target native runtime: "+pass+"/"+EXPECTED.length+" owners, "+checks+" checked attributes, failures "+failures);
        if(!failures.isEmpty())throw new AssertionError(failures);
    }
}
