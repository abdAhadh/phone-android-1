package app.phoneagent

import android.Manifest
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/** The checks and shortcuts behind the setup screens. */
object Setup {
    fun accessibilityOn(c: Context): Boolean {
        if (AgentService.get() != null) return true
        val enabled = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        val me = ComponentName(c, AgentService::class.java)
        return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    fun micOn(c: Context) =
        c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /**
     * Android 13 and newer block accessibility for apps installed from outside the Play Store until the person
     * allows "restricted settings" in the app's info page. True if that block looks active (best guess).
     */
    fun restricted(c: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return try {
            val ops = c.getSystemService(AppOpsManager::class.java)
            val mode = ops.unsafeCheckOpNoThrow("android:access_restricted_settings", c.applicationInfo.uid, c.packageName)
            mode == AppOpsManager.MODE_IGNORED || mode == AppOpsManager.MODE_ERRORED
        } catch (e: Throwable) {
            false
        }
    }

    /**
     * Opens Pilot's own switch in accessibility settings, or the accessibility list where that page isn't open to
     * apps (stock Android 14 to 16 keep it behind a permission only the system holds, so there it is the list).
     */
    fun openAccessibility(c: Context) {
        val cn = ComponentName(c, AgentService::class.java).flattenToString()
        // A fresh Settings screen each time: if Settings was left open on another page, Android would otherwise
        // bring that page forward as it was (seen on Android 15 and 16 test phones), not the accessibility page.
        val fresh = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        val details = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
            .putExtra(Intent.EXTRA_COMPONENT_NAME, cn)
            .addFlags(fresh)
        if (tryStart(c, details)) return
        val bundle = android.os.Bundle().apply { putString(":settings:fragment_args_key", cn) }
        val list = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .putExtra(":settings:fragment_args_key", cn)
            .putExtra(":settings:show_fragment_args", bundle)
            .addFlags(fresh)
        tryStart(c, list)
    }

    fun openAppInfo(c: Context) {
        tryStart(c, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.packageName))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    private fun tryStart(c: Context, i: Intent): Boolean = try {
        if (i.resolveActivity(c.packageManager) == null) false else { c.startActivity(i); true }
    } catch (e: Exception) {
        false
    }
}
