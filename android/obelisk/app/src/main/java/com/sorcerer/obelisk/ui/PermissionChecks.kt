package com.sorcerer.obelisk.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sorcerer.obelisk.input.ObeliskInputService

object PermissionChecks {

    fun requiredCorePermissions(): Array<String> {
        val perms = mutableListOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
            Manifest.permission.CAMERA
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        return perms.toTypedArray()
    }

    fun allCorePermissionsGranted(context: Context): Boolean {
        return requiredCorePermissions().all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun isNotificationAccessGranted(context: Context): Boolean {
        return NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
    }

    fun isAllFilesAccessGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_EXTERNAL_STORAGE
            ) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun isRemoteControlGranted(context: Context): Boolean {
        if (ObeliskInputService.isRunning()) return true
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val target = "${context.packageName}/${ObeliskInputService::class.java.name}"
        val shortTarget = "${context.packageName}/.input.ObeliskInputService"
        return enabled.split(':').any {
            it.equals(target, ignoreCase = true) || it.equals(shortTarget, ignoreCase = true)
        }
    }

    fun missingRitesCount(context: Context): Int {
        var missing = 0
        if (!allCorePermissionsGranted(context)) missing++
        if (!isNotificationAccessGranted(context)) missing++
        if (!isAllFilesAccessGranted(context)) missing++
        return missing
    }
}
