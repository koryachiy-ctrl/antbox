package com.antbox.sandbox.admin

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.antbox.sandbox.logs.AntLogStore
import com.antbox.sandbox.logs.LogCategory

class AntDeviceAdminReceiver : DeviceAdminReceiver() {

    override fun onProfileProvisioningComplete(context: Context, intent: Intent) {
        super.onProfileProvisioningComplete(context, intent)
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val component = getComponentName(context)
        try {
            dpm.setProfileName(component, "AntBox Среда")
            dpm.setProfileEnabled(component)
            SandboxManager.applyPrivacyHardening(context)
            AntLogStore.add(
                LogCategory.SYSTEM,
                "AntBox",
                "Изолированная среда Android создана и защищена"
            )
        } catch (e: Exception) {
            AntLogStore.add(
                LogCategory.SYSTEM,
                "AntBox",
                "Ошибка настройки профиля: ${e.message}",
                isSuspicious = true
            )
        }
    }

    override fun onEnabled(context: Context, intent: Intent) {
        super.onEnabled(context, intent)
        AntLogStore.add(LogCategory.SYSTEM, "Admin", "Права управления средой активированы")
    }

    companion object {
        fun getComponentName(context: Context): ComponentName {
            return ComponentName(context, AntDeviceAdminReceiver::class.java)
        }
    }
}
