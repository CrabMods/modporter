// SPDX-License-Identifier: Apache-2.0
package com.modporter.rules.neoforge1211to2612

import com.modporter.core.pipeline.ReportNote

/** One source-proven registry family contributing real values to the shared native datagen lookup. */
internal data class Neo2612DatagenRegistryBootstrap(
    val registry: String,
    val method: String,
    val source: String,
    val notes: List<ReportNote> = emptyList()
)
