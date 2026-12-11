package com.modporter.rules.forge1182to1192;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarFile;

final class LegacyRecipeConditionClasspath {
    private static final Set<String> API=Set.of(
        "net/minecraftforge/common/crafting/conditions/ICondition.class",
        "net/minecraftforge/common/crafting/conditions/ICondition$IContext.class",
        "net/minecraftforge/common/crafting/conditions/IConditionSerializer.class",
        "net/minecraftforge/common/crafting/CraftingHelper.class");
    static List<Path> admit(Path man,String sha,boolean old)throws Exception {
        var cp=CommittedBlockRoundTripClasspath.admit(man,sha,old);
        for(int i=0;i<cp.size();i++) {
            var declared=new HashSet<String>();
            try(var jar=new JarFile(cp.get(i).toFile(),false)) {
                var entries=jar.entries();
                while(entries.hasMoreElements()) {
                    String name=entries.nextElement().getName();
                    if(API.contains(name)&&!declared.add(name)) throw new IllegalArgumentException("Duplicate condition authority");
                    if(name.startsWith("META-INF/versions/")&&
                        API.contains(name.replaceFirst("^META-INF/versions/[0-9]+/","")))
                        throw new IllegalArgumentException("Versioned condition authority shadow");
                }
            }
            if(!declared.equals(i==0?API:Set.of()))
                throw new IllegalArgumentException("Missing or shadowed native recipe condition authority");
        }
        return cp;
    }
}

