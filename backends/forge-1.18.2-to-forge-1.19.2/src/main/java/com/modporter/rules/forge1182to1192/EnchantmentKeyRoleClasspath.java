package com.modporter.rules.forge1182to1192;

import java.nio.file.Path;

final class EnchantmentKeyRoleClasspath {
    static java.util.List<Path> admit(Path manifest,String expected,boolean historical)throws Exception {
        return HistoricRegistryAndTickClasspath.admit(manifest,expected,historical,false);
    }
}
