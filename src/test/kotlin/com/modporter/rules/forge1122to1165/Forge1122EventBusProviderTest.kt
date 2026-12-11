
package com.modporter.rules.forge1122to1165

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePackProvider
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.util.ServiceLoader

class Forge1122EventBusProviderTest {
    @Test fun serviceProviderIncludesRuleOnlyForVerifiedTargetProfile() {
        val provider = ServiceLoader.load(RulePackProvider::class.java).single { it.id=="forge1122-forge1165" }
        val route=requireNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.16.5"))
        val source=requireNotNull(PlatformProfiles.get(route.source))
        val target=requireNotNull(PlatformProfiles.get(route.target))
        val context=MigrationContext(route, source, target, emptyList(), true)
        assertEquals("36.2.42",target.loaderVersion)
        assertEquals(1,provider.create(context,PipelineOptions()).count { it is Forge1122NativeEventAnnotationPass })
        val unproved=context.copy(target=target.copy(loaderVersion="36.2.34"))
        assertFalse(provider.create(unproved,PipelineOptions()).any { it is Forge1122NativeEventAnnotationPass })
        val javaChanged=context.copy(target=target.copy(javaRelease=17))
        assertFalse(provider.create(javaChanged,PipelineOptions()).any { it is Forge1122NativeEventAnnotationPass })
        assertThrows(IllegalArgumentException::class.java) { provider.create(context.copy(allowExperimental=false),PipelineOptions()) }
    }
}

