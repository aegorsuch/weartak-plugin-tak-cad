// SPDX-License-Identifier: GPL-3.0-or-later
package com.weartak.plugin.takcad

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import com.weartak.plugin.sdk.WearTakPluginContract
import com.weartak.plugin.sdk.aidl.IWearTakHostCallback
import com.weartak.plugin.sdk.aidl.IWearTakPlugin
import com.weartak.plugin.sdk.aidl.IWearTakPluginControl
import com.weartak.plugin.sdk.lifecycle.PluginLifecycleEvent
import com.weartak.plugin.sdk.lifecycle.PluginLifecycleMachine
import com.weartak.plugin.sdk.lifecycle.PluginLifecycleTransition
import com.weartak.plugin.sdk.model.*
import com.weartak.plugin.sdk.v2.aidl.IWearTakPluginHostControlV2
import com.weartak.plugin.sdk.v3.aidl.IWearTakPluginHostControlV3
import com.weartak.plugin.sdk.validation.ContractValidationResult
import com.weartak.plugin.sdk.validation.PluginMetadataValidator
import com.weartak.plugin.sdk.validation.SettingsApplyValidator
import com.weartak.plugin.sdk.host.v1.HostServicesContract

class CadService : Service() {
    private val lifecycle = PluginLifecycleMachine()
    private val runtime get() = (application as CadApplication).runtime
    private val hostedUi by lazy {
        HostedResponderUi(runtime) { incidentId ->
            startActivity(NoteActivity.intent(this, incidentId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    @Volatile private var hostUid: Int? = null
    private var hostCallback: IWearTakHostCallback? = null

    private fun transition(event: PluginLifecycleEvent) {
        val result = lifecycle.dispatch(event)
        check(result !is PluginLifecycleTransition.Rejected) { "Invalid plugin lifecycle transition: $event" }
    }

    private fun requireHost() {
        check(hostUid != null && Binder.getCallingUid() == hostUid) { "Caller is not initialized host" }
        check(lifecycle.snapshot() != PluginLifecycleState.SHUTDOWN) { "Plugin shut down; rebind service" }
    }

    private val binder = object : IWearTakPlugin.Stub() {
        override fun getPluginInfo() = PluginInfoParcel(
            BuildConfig.APPLICATION_ID, getString(R.string.plugin_display_name), BuildConfig.VERSION_NAME, BuildConfig.APPLICATION_ID,
            "Incidents",
        )
        override fun getApiVersion() = WearTakPluginContract.CONTRACT_API_VERSION
        override fun getCapabilities() = PluginCapabilitiesParcel(
            hostedSettingsUi = false, hostedMainUi = true, externalMainActivity = false,
        )
        override fun getStatus() = PluginStatusParcel(lifecycle.snapshot(), runtime.lastError ?: runtime.message)

        override fun initializePlugin(init: PluginInitParcel?, control: IWearTakPluginControl?) {
            initializePluginV2(init, control, null)
        }

        override fun initializePluginV3(
            init: PluginInitParcel?,
            control: IWearTakPluginControl?,
            controlV2: IWearTakPluginHostControlV2?,
            controlV3: IWearTakPluginHostControlV3?,
        ) {
            initializePluginV2(init, control, controlV2)
        }

        override fun initializePluginV2(init: PluginInitParcel?, control: IWearTakPluginControl?, v2: IWearTakPluginHostControlV2?) {
            requireNotNull(init) { "Missing host initialization" }
            requireNotNull(control) { "Missing host CoT control" }
            require(init.hostUid == Binder.getCallingUid()) { "Host UID mismatch" }
            require(packageManager.getPackagesForUid(init.hostUid)?.contains(init.hostPackageName) == true) {
                "Host package does not match caller UID"
            }
            val validation = PluginMetadataValidator.validateInitAgainstPlugin(init, BuildConfig.APPLICATION_ID)
            require(validation is ContractValidationResult.Ok) { "Host/plugin metadata mismatch" }
            transition(PluginLifecycleEvent.INITIALIZED)
            hostUid = init.hostUid
            runtime.attach(control, HostServicesContract.fromHostExtras(init.hostExtras)?.let(::CadHostServices))
            @Suppress("DEPRECATION")
            val presentationVersion = init.hostExtras.get("com.weartak.hostedUi.actionPresentationVersion") as? Int ?: 0
            hostedUi.setHostPresentationVersion(presentationVersion)
        }

        override fun startPlugin() {
            requireHost()
            transition(PluginLifecycleEvent.HOST_STARTED)
            runtime.start()
        }

        override fun stopPlugin() {
            requireHost()
            runtime.stop()
            transition(PluginLifecycleEvent.HOST_STOPPED)
        }

        override fun shutdownPlugin() {
            requireHost()
            runtime.stop(detach = true)
            hostedUi.setHostPresentationVersion(0)
            transition(PluginLifecycleEvent.HOST_SHUTDOWN)
            hostCallback = null
            hostUid = null
        }

        override fun registerHostCallback(callback: IWearTakHostCallback?) {
            // Hosts may register callback before initializePluginV2.
            if (hostUid != null) requireHost()
            hostCallback = callback
            runtime.setCallback(callback)
        }

        override fun unregisterHostCallback(callback: IWearTakHostCallback?) {
            requireHost()
            if (hostCallback?.asBinder() == callback?.asBinder()) {
                hostCallback = null
                runtime.setCallback(null)
            }
        }

        override fun onHostSettingsChanged(settings: HostSettingsParcel?) { requireHost() }
        override fun getSettingsSchema() = SettingsSchemaParcel(title = "Routing setup")
        override fun getSettingsValues() = Bundle()
        override fun applySettings(values: Bundle?) { applySettingsWithResult(values, SettingsApplyMode.PARTIAL_PATCH) }
        override fun applySettingsWithResult(values: Bundle?, mode: Int): SettingsApplyResultParcel {
            requireHost()
            return SettingsApplyValidator.applySettingsWithResult(getSettingsSchema(), Bundle(), values, null, mode)
        }

        override fun getMainUiSchema() = hostedUi.schema()

        override fun getMainUiState() = Bundle().apply {
            putString("last_message", runtime.lastError ?: runtime.message)
            putString("kv_row1_label", "Incidents")
            putString("kv_row1_value", runtime.visibleIncidents().size.toString())
            putString("kv_row2_label", if (runtime.supportsCad()) "CAD server" else "Incoming CoT bridge")
            putString("kv_row2_value", if (runtime.supportsCad()) runtime.cadStatus
                else if (runtime.bridgeSeen) "Connected" else "Awaiting host")
            putString("kv_row3_label", "Response delivery")
            putString("kv_row3_value", "Unconfirmed")
        }

        override fun invokeMainUiAction(actionId: String?, args: Bundle?) {
            requireHost()
            when (actionId) {
                "takcad.receive" -> {
                    val xml = requireNotNull(args?.getString("xml")) { "Missing CoT XML" }
                    require(xml.length <= CadProtocol.MAX_XML) { "CoT XML too large" }
                    runtime.receive(xml)
                }
                else -> hostedUi.invoke(actionId, args)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (intent?.action != "com.weartak.plugin.action.PLUGIN_SERVICE") return null
        transition(PluginLifecycleEvent.BIND_ATTACHED)
        return binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        runtime.stop(detach = true)
        hostedUi.setHostPresentationVersion(0)
        hostUid = null
        hostCallback = null
        lifecycle.dispatch(PluginLifecycleEvent.RESET)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        runtime.stop(detach = true)
        hostedUi.setHostPresentationVersion(0)
        super.onDestroy()
    }
}
