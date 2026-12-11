package com.modporter.rules.forge1182to1192;

import java.nio.file.Path;
import java.util.*;
import java.util.jar.JarFile;

final class StockDeferredSoundClasspath {
    // Additional native roles beyond the already verified complete named SDK authority.
    private static final Set<String> NATIVE=Set.of("net/minecraftforge/registries/DeferredRegister.class",
        "net/minecraftforge/registries/ForgeRegistries$Keys.class",
        "net/minecraft/sounds/SoundEvent.class","net/minecraft/core/Registry.class");

    static List<Path> admit(Path manifest,String expected,boolean old)throws Exception {
        var cp=CommittedBlockRoundTripClasspath.admit(manifest,expected,old);
        for(int row=0;row<cp.size();row++){
            var found=new HashSet<String>();
            try(var jar=new JarFile(cp.get(row).toFile(),false)){
                var entries=jar.entries();
                while(entries.hasMoreElements()){
                    String name=entries.nextElement().getName();
                    if(NATIVE.contains(name)&&!found.add(name))throw new IllegalArgumentException("Duplicate deferred sound authority");
                    if(name.startsWith("META-INF/versions/")){
                        int index=name.indexOf('/',"META-INF/versions/".length());
                        if(index>=0&&NATIVE.contains(name.substring(index+1)))
                            throw new IllegalArgumentException("Versioned deferred sound authority shadow");
                    }
                }
            }
            if(!found.equals(row==0?NATIVE:Set.of()))
                throw new IllegalArgumentException("Missing or shadowed native deferred sound role");
        }
        return cp;
    }
}

