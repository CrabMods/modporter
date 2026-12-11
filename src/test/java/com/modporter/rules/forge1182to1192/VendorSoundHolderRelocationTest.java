package com.modporter.rules.forge1182to1192;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class VendorSoundHolderRelocationTest {
    @Test void oneMeasuredCanonicalSoundDoesNotGrantTheWholeTargetCatalog() {
        var only = new VerifiedVendorSoundHolder.SoundField("bell", "audio:bell");
        var old = new VerifiedVendorSoundHolder.Holder("lib/OldHolder","lib/Namespaces",List.of(only));
        var target = new VerifiedVendorSoundHolder.Holder("lib/NewHolder","lib/Namespaces",
            List.of(only,new VerifiedVendorSoundHolder.SoundField("extra","audio:extra")));
        var result = VerifiedVendorSoundHolder.match(old,target,"bell");
        assertEquals("lib/NewHolder",result.targetOwner());
        assertEquals("audio:bell",result.canonicalId());
        assertThrows(IllegalArgumentException.class,()->VerifiedVendorSoundHolder.match(old,target,"extra"));
    }

    @Test void aSameNamedFieldWithChangedCanonicalIdIsNeverAuthorized() {
        var original = new VerifiedVendorSoundHolder.Holder("lib/OldHolder","lib/Namespaces",
            List.of(new VerifiedVendorSoundHolder.SoundField("bell","audio:bell")));
        var target = new VerifiedVendorSoundHolder.Holder("lib/NewHolder","lib/Namespaces",
            List.of(new VerifiedVendorSoundHolder.SoundField("bell","audio:changed")));
        assertThrows(IllegalArgumentException.class,()->VerifiedVendorSoundHolder.match(original,target,"bell"));
    }
}

