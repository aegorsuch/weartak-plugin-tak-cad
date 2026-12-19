// SPDX-License-Identifier: GPL-3.0-or-later
package com.weartak.plugin.takcad

import org.junit.Assert.assertEquals
import org.junit.Test

class BuildVersionTest {
    @Test fun versionMatchesWearTakPipelineScheme() {
        val iid = System.getenv("CI_PIPELINE_IID")?.toInt()
        val sha = System.getenv("CI_COMMIT_SHORT_SHA") ?: "local"
        assertEquals(if (iid == null) 590 else 5900000 + iid, BuildConfig.VERSION_CODE)
        val version = if (iid == null) "5.9.0" else "5.9.0-p$iid+$sha"
        assertEquals(version + if (BuildConfig.BUILD_TYPE == "dev") "-dev" else "", BuildConfig.VERSION_NAME)
    }
}
