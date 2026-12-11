package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class TypedJeiOverrideInspectionTest {
    @Test void masksOnlyAuthorizedTokenAndPreservesPublicMethod() {
        String code="class Example { @Override public Object getRecipeClass() { return String.class; } }";
        int a=code.indexOf("@Override"), b=a+9;
        String out=TypedJeiOverrideInspection.mask(code,a,b);
        assertEquals(code.length(),out.length());
        assertEquals(code.substring(0,a),out.substring(0,a));
        assertEquals(code.substring(b),out.substring(b));
        assertEquals(" ".repeat(9),out.substring(a,b));
    }
    @Test void wrongOrStaleSpanRefusesWithoutChangingInput() {
        String code="@Authored public Object getRecipeClass() { return null; }";
        assertThrows(IllegalArgumentException.class,()->TypedJeiOverrideInspection.mask(code,0,9));
        assertTrue(code.startsWith("@Authored public"));
    }
    @Test void malformedGraphsRefuse() {
        for(String p:new String[]{"../A.java","a/../A.java","a//A.java","/project/A.java","mezz/jei/api/recipe/category/IRecipeCategory.java"})
            assertThrows(IllegalArgumentException.class,()->TypedJeiOverrideInspection.freeze(Map.of(p,"")));
        assertThrows(IllegalArgumentException.class,()->TypedJeiOverrideInspection.freeze(Map.of()));
    }
}
