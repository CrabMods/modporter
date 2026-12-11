package com.modporter.rules.forge1182to1192;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TypedAccessTransformerSurfaceTest {
    @Test void retainsExactMethodDescriptorsAndHoldsBroadAndRepeatedDirectives() throws Exception {
        String cfg = "public net.minecraft.Example m_1234_(Lnet/minecraft/Tag;)V # comment\r\n" +
            "public net.minecraft.Example f_456_\r\n" +
            "private-f net.minecraft.Example f_456_\r\n" +
            "public net.minecraft.Example *\r\n";
        var findings = new ArrayList<TypedAccessTransformerSurface.Finding>();
        var stable = TypedAccessTransformerSurface.parse(cfg.getBytes(StandardCharsets.UTF_8), findings);
        assertEquals(1, stable.size());
        assertEquals("m_1234_", stable.get(0).token());
        assertEquals("(Lnet/minecraft/Tag;)V", stable.get(0).descriptor());
        assertEquals(3, findings.size());
        assertTrue(findings.stream().noneMatch(TypedAccessTransformerSurface.Finding::stable));
    }
}

