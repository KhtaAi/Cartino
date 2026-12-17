package com.example.util

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.VisibleForTesting
import com.example.BuildConfig
import rikka.shizuku.Shizuku

/**
 * Helper for checking Shizuku availability, verifying permission, and requesting
 * authorization safely without crashing when Shizuku is absent or stopped.
 *
 * No clipboard contents or user data are ever logged by this class.
 */
object ShizukuHelper {

    const val DEFAULT_PERMISSION_REQUEST_CODE = 4201
    const val SHIZUKU_PACKAGE_NAME = "moe.shizuku.privileged.api"

    internal interface ShizukuBackend {
        fun pingBinder(): Boolean
        fun isPreV11(): Boolean
        fun checkSelfPermission(): Int
        fun requestPermission(requestCode: Int)
        fun addBinderDeadListener(listener: Shizuku.OnBinderDeadListener)
        fun removeBinderDeadListener(listener: Shizuku.OnBinderDeadListener)
        fun addBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener)
        fun removeBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener)
        fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener)
        fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener)
    }

    private object RealShizukuBackend : ShizukuBackend {
        override fun pingBinder(): Boolean = Shizuku.pingBinder()
        override fun isPreV11(): Boolean = Shizuku.isPreV11()
        override fun checkSelfPermission(): Int = Shizuku.checkSelfPermission()
        override fun requestPermission(requestCode: Int) = Shizuku.requestPermission(requestCode)
        override fun addBinderDeadListener(listener: Shizuku.OnBinderDeadListener) {
            Shizuku.addBinderDeadListener(listener)
        }
        override fun removeBinderDeadListener(listener: Shizuku.OnBinderDeadListener) {
            Shizuku.removeBinderDeadListener(listener)
        }
        override fun addBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) {
            Shizuku.addBinderReceivedListener(listener)
        }
        override fun removeBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) {
            Shizuku.removeBinderReceivedListener(listener)
        }
        override fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
            Shizuku.addRequestPermissionResultListener(listener)
        }
        override fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
            Shizuku.removeRequestPermissionResultListener(listener)
        }
    }

    @VisibleForTesting
    internal var backend: ShizukuBackend = RealShizukuBackend

    @VisibleForTesting
    internal fun resetBackendForTesting() {
        backend = RealShizukuBackend
    }

    /**
     * Checks whether the Shizuku Manager app package is installed on the device.
     */
    fun isShizukuAppInstalled(context: Context): Boolean {
        return try {
            val pm = context.applicationContext.packageManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(SHIZUKU_PACKAGE_NAME, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(SHIZUKU_PACKAGE_NAME, 0)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Returns true when Shizuku is installed/provided on the device and its binder service
     * is currently alive (and not legacy pre-v11). Never throws if Shizuku is missing.
     */
    fun isShizukuAvailable(context: Context): Boolean {
        return try {
            context.applicationContext
            backend.pingBinder() && !backend.isPreV11()
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Returns true if Shizuku is available and the user has granted Shizuku permission
     * to Cartino. Never throws if Shizuku is missing or stopped.
     */
    fun hasShizukuPermission(context: Context): Boolean {
        return try {
            if (!isShizukuAvailable(context)) {
                false
            } else {
                backend.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
            }
        } catch (_: Throwable) {
            false
        }
    }

    /**
     * Requests Shizuku permission via the official Shizuku dialog when Shizuku is available
     * and permission has not yet been granted. Safely no-ops if Shizuku is unavailable.
     */
    fun requestShizukuPermission(
        activity: Activity,
        requestCode: Int = DEFAULT_PERMISSION_REQUEST_CODE
    ) {
        try {
            if (!isShizukuAvailable(activity)) return
            if (hasShizukuPermission(activity)) return
            backend.requestPermission(requestCode)
        } catch (_: Throwable) {
            // Safely ignore when Shizuku is absent or binder disconnects mid-call
        }
    }

    /**
     * Returns true only when Shizuku is both available/active and granted permission.
     */
    fun isFullyReady(context: Context): Boolean {
        return try {
            isShizukuAvailable(context) && hasShizukuPermission(context)
        } catch (_: Throwable) {
            false
        }
    }

    fun addBinderDeadListener(listener: Shizuku.OnBinderDeadListener): Boolean {
        return try {
            backend.addBinderDeadListener(listener)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun removeBinderDeadListener(listener: Shizuku.OnBinderDeadListener): Boolean {
        return try {
            backend.removeBinderDeadListener(listener)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun addBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener): Boolean {
        return try {
            backend.addBinderReceivedListener(listener)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun removeBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener): Boolean {
        return try {
            backend.removeBinderReceivedListener(listener)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener): Boolean {
        return try {
            backend.addRequestPermissionResultListener(listener)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener): Boolean {
        return try {
            backend.removeRequestPermissionResultListener(listener)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun buildUserServiceArgs(
        context: Context,
        serviceClass: Class<*>,
        processNameSuffix: String = "clipboard_monitor",
        version: Int = BuildConfig.VERSION_CODE
    ): Shizuku.UserServiceArgs {
        return Shizuku.UserServiceArgs(
            ComponentName(context.packageName, serviceClass.name)
        )
            .daemon(false)
            .processNameSuffix(processNameSuffix)
            .debuggable(BuildConfig.DEBUG)
            .version(version)
    }

    fun bindUserService(
        args: Shizuku.UserServiceArgs,
        connection: ServiceConnection
    ): Boolean {
        return try {
            Shizuku.bindUserService(args, connection)
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun unbindUserService(
        args: Shizuku.UserServiceArgs,
        connection: ServiceConnection,
        remove: Boolean = true
    ): Boolean {
        return try {
            Shizuku.unbindUserService(args, connection, remove)
            true
        } catch (_: Throwable) {
            false
        }
    }
}
