package com.killywilly.listen.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Runtime permission plumbing that differs by API level, in one place. */
object Permissions {

    fun audioRead(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    fun isNotificationRuntimePermission(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun notification(): String = Manifest.permission.POST_NOTIFICATIONS

    /** API 26-28 only: needed to write into public Music before scoped storage. */
    fun needsLegacyWrite(): Boolean =
        Build.VERSION.SDK_INT <= Build.VERSION_CODES.P

    fun legacyWrite(): String = Manifest.permission.WRITE_EXTERNAL_STORAGE

    fun granted(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) ==
            PackageManager.PERMISSION_GRANTED
}
