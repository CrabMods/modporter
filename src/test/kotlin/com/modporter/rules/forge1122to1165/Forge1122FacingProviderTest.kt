package com.modporter.rules.forge1122to1165

import com.modporter.platforms.PlatformProfiles
import com.modporter.registry.PipelineOptions
import com.modporter.routes.MigrationContext
import com.modporter.routes.MigrationRoutes
import com.modporter.rules.RulePackProvider
import java.util.ServiceLoader
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class Forge1122FacingProviderTest {
    @Test fun registeredBackendAdmitsOnlyTheNativeTargetProfile() {
        val provider=ServiceLoader.load(RulePackProvider::class.java).single { it.id=="forge1122-forge1165" }
        val route=requireNotNull(MigrationRoutes.get("forge-1.12.2-to-forge-1.16.5"))
        val source=requireNotNull(PlatformProfiles.get(route.source))
        val target=requireNotNull(PlatformProfiles.get(route.target))
        val context=MigrationContext(route,source,target,emptyList(),true)
        assertEquals(1,provider.create(context,PipelineOptions()).count { it is Forge1122NativeFacingPass })
        assertFalse(provider.create(context.copy(target=target.copy(loaderVersion="36.2.34")),PipelineOptions())
            .any { it is Forge1122NativeFacingPass })
        assertFalse(provider.create(context.copy(target=target.copy(javaRelease=17)),PipelineOptions())
            .any { it is Forge1122NativeFacingPass })
    }
}
