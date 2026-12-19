// SPDX-License-Identifier: GPL-3.0-or-later
package com.weartak.plugin.takcad

import android.content.ComponentName
import android.content.pm.PackageManager
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VariantManifestTest {
    @Test fun bindingAndTaskAffinityAreIsolatedByVariant() {
        val context = RuntimeEnvironment.getApplication()
        val pm = context.packageManager
        val isDev = BuildConfig.BUILD_TYPE == "dev"
        val packageName = if (isDev) "com.weartak.plugin.takcad.dev" else "com.weartak.plugin.takcad"
        val permission = if (isDev) "com.weartak.wearos.dev.permission.BIND_PLUGIN"
            else "com.weartak.plugin.permission.BIND_PLUGIN"
        assertEquals(packageName, context.packageName)
        val service = pm.getServiceInfo(ComponentName(context, CadService::class.java), 0)
        assertTrue(service.exported)
        assertEquals(permission, service.permission)
        val permissions = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).permissions.orEmpty()
        assertEquals(!isDev, permissions.any { it.name == "com.weartak.plugin.permission.BIND_PLUGIN" })
        assertFalse(permissions.any { it.name == "com.weartak.wearos.dev.permission.BIND_PLUGIN" })
        assertEquals(packageName, pm.getActivityInfo(ComponentName(context, ResponderActivity::class.java), 0).taskAffinity)
        assertEquals("$packageName.note", pm.getActivityInfo(ComponentName(context, NoteActivity::class.java), 0).taskAffinity)
    }
}
