package com.antbox.sandbox.admin

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.UserManager
import com.antbox.sandbox.logs.AntLogStore
import com.antbox.sandbox.logs.LogCategory

data class SandboxAppItem(
    val packageName: String,
    val label: String,
    val isFrozen: Boolean,
    val isRussianOrMessenger: Boolean
)

data class SandboxMemoryInfo(
    val appRamMb: Long,
    val freeSystemRamMb: Long,
    val totalSystemRamMb: Long
)

object SandboxManager {

    private val WATCHED_KEYWORDS = listOf(
        "max", "vk", "gosuslugi", "sber", "tinkoff", "tbank",
        "yandex", "ozon", "wildberries", "wb", "avito", "mail.ru",
        "rutube", "2gis", "pochta", "alfabank", "vtb"
    )

    fun isProfileOwner(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        return dpm.isProfileOwnerApp(context.packageName)
    }

    fun hasWorkProfile(context: Context): Boolean {
        val um = context.getSystemService(Context.USER_SERVICE) as UserManager
        return um.userProfiles.size > 1
    }

    fun createWorkProfileIntent(context: Context): Intent {
        return Intent(DevicePolicyManager.ACTION_PROVISION_MANAGED_PROFILE).apply {
            putExtra(
                DevicePolicyManager.EXTRA_PROVISIONING_DEVICE_ADMIN_COMPONENT_NAME,
                AntDeviceAdminReceiver.getComponentName(context)
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                putExtra(DevicePolicyManager.EXTRA_PROVISIONING_SKIP_ENCRYPTION, true)
            }
        }
    }

    fun applyPrivacyHardening(context: Context): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (!dpm.isProfileOwnerApp(context.packageName)) return false
        val admin = AntDeviceAdminReceiver.getComponentName(context)
        return try {
            dpm.setCrossProfileCallerIdDisabled(admin, true)
            dpm.setCrossProfileContactsSearchDisabled(admin, true)
            dpm.setBluetoothContactSharingDisabled(admin, true)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                dpm.addUserRestriction(admin, UserManager.DISALLOW_SHARE_INTO_MANAGED_PROFILE)
            }
            AntLogStore.add(
                LogCategory.SYSTEM,
                "Защита",
                "Включена изоляция контактов, звонков и обмена файлами"
            )
            true
        } catch (e: Exception) {
            AntLogStore.add(
                LogCategory.SYSTEM,
                "Защита",
                "Не удалось применить все ограничения: ${e.message}",
                isSuspicious = true
            )
            false
        }
    }

    fun listInstalledApps(context: Context): List<SandboxAppItem> {
        val pm = context.packageManager
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        val isOwner = dpm.isProfileOwnerApp(context.packageName)
        val admin = AntDeviceAdminReceiver.getComponentName(context)

        val flags = PackageManager.MATCH_UNINSTALLED_PACKAGES
        val packages = pm.getInstalledApplications(flags)
        return packages
            .filter { info ->
                info.packageName != context.packageName &&
                    ((info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                        pm.getLaunchIntentForPackage(info.packageName) != null)
            }
            .map { info ->
                val label = pm.getApplicationLabel(info).toString()
                val frozen = if (isOwner) {
                    try {
                        dpm.isApplicationHidden(admin, info.packageName)
                    } catch (_: Exception) {
                        false
                    }
                } else {
                    false
                }
                val lower = "${info.packageName.lowercase()} ${label.lowercase()}"
                val isWatched = WATCHED_KEYWORDS.any { lower.contains(it) }
                SandboxAppItem(
                    packageName = info.packageName,
                    label = label,
                    isFrozen = frozen,
                    isRussianOrMessenger = isWatched
                )
            }
            .sortedWith(compareByDescending<SandboxAppItem> { it.isRussianOrMessenger }.thenBy { it.label.lowercase() })
    }

    fun setAppFrozen(context: Context, packageName: String, freeze: Boolean): Boolean {
        val dpm = context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager
        if (!dpm.isProfileOwnerApp(context.packageName)) {
            AntLogStore.add(
                LogCategory.SYSTEM,
                "Заморозка",
                "Для заморозки $packageName запустите приложение внутри изолированной среды",
                isSuspicious = true
            )
            return false
        }
        val admin = AntDeviceAdminReceiver.getComponentName(context)
        val result = dpm.setApplicationHidden(admin, packageName, freeze)
        if (result) {
            AntLogStore.add(
                LogCategory.APP,
                packageName,
                if (freeze) "Заморожено (0 МБ ОЗУ в фоне)" else "Разморожено для запуска"
            )
        }
        return result
    }

    fun freezeAllWatchedApps(context: Context): Int {
        val apps = listInstalledApps(context).filter { it.isRussianOrMessenger && !it.isFrozen }
        var count = 0
        for (app in apps) {
            if (setAppFrozen(context, app.packageName, true)) {
                count++
            }
        }
        return count
    }

    fun launchApp(context: Context, packageName: String): Boolean {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        AntLogStore.add(LogCategory.APP, packageName, "Запущено пользователем")
        return true
    }

    fun pollRecentUsageEvents(context: Context, sinceMs: Long): Long {
        val usm = context.getSystemService(Context.USAGE_STATS_SERVICE) as? UsageStatsManager ?: return sinceMs
        val now = System.currentTimeMillis()
        val stats = try {
            usm.queryEvents(sinceMs, now)
        } catch (_: Exception) {
            return now
        }
        val event = android.app.usage.UsageEvents.Event()
        while (stats.hasNextEvent()) {
            stats.getNextEvent(event)
            if (event.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED) {
                val pkg = event.packageName ?: continue
                if (pkg != context.packageName) {
                    val suspicious = WATCHED_KEYWORDS.any { pkg.lowercase().contains(it) }
                    AntLogStore.add(
                        LogCategory.APP,
                        pkg,
                        "Активно на экране",
                        isSuspicious = suspicious
                    )
                }
            }
        }
        return now
    }

    fun getMemoryInfo(context: Context): SandboxMemoryInfo {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        val runtime = Runtime.getRuntime()
        val usedAppMb = (runtime.totalMemory() - runtime.freeMemory()) / (1024 * 1024)
        return SandboxMemoryInfo(
            appRamMb = maxOf(usedAppMb, 12L),
            freeSystemRamMb = memInfo.availMem / (1024 * 1024),
            totalSystemRamMb = memInfo.totalMem / (1024 * 1024)
        )
    }
}
