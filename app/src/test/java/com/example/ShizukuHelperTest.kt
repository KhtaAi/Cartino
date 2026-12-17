package com.example

import android.app.Activity
import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.example.util.ShizukuHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import rikka.shizuku.Shizuku

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ShizukuHelperTest {

    private lateinit var application: Application

    @Before
    fun setup() {
        application = ApplicationProvider.getApplicationContext()
        ShizukuHelper.resetBackendForTesting()
    }

    @After
    fun tearDown() {
        ShizukuHelper.resetBackendForTesting()
    }

    private fun fakeBackend(
        pingBinder: Boolean = false,
        preV11: Boolean = false,
        permission: Int = PackageManager.PERMISSION_DENIED,
        throwOnCall: Boolean = false,
        onRequestPermission: (Int) -> Unit = {}
    ) = object : ShizukuHelper.ShizukuBackend {
        override fun pingBinder(): Boolean {
            if (throwOnCall) throw IllegalStateException("Binder unavailable")
            return pingBinder
        }

        override fun isPreV11(): Boolean {
            if (throwOnCall) throw IllegalStateException("Binder unavailable")
            return preV11
        }

        override fun checkSelfPermission(): Int {
            if (throwOnCall) throw SecurityException("Permission check failed")
            return permission
        }

        override fun requestPermission(requestCode: Int) {
            if (throwOnCall) throw IllegalStateException("Cannot request permission")
            onRequestPermission(requestCode)
        }

        override fun addBinderDeadListener(listener: Shizuku.OnBinderDeadListener) {
            if (throwOnCall) throw IllegalStateException("Binder dead")
        }

        override fun removeBinderDeadListener(listener: Shizuku.OnBinderDeadListener) {
            if (throwOnCall) throw IllegalStateException("Binder dead")
        }

        override fun addBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) {
            if (throwOnCall) throw IllegalStateException("Binder dead")
        }

        override fun removeBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) {
            if (throwOnCall) throw IllegalStateException("Binder dead")
        }

        override fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
            if (throwOnCall) throw IllegalStateException("Binder dead")
        }

        override fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) {
            if (throwOnCall) throw IllegalStateException("Binder dead")
        }
    }

    @Test
    fun whenShizukuNotInstalled_realBackendReturnsFalseWithoutCrashing() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        assertFalse(ShizukuHelper.isShizukuAppInstalled(application))
        assertFalse(ShizukuHelper.isShizukuAvailable(application))
        assertFalse(ShizukuHelper.hasShizukuPermission(application))
        assertFalse(ShizukuHelper.isFullyReady(application))

        // Must not throw when Shizuku app/service is absent
        ShizukuHelper.requestShizukuPermission(activity, ShizukuHelper.DEFAULT_PERMISSION_REQUEST_CODE)
    }

    @Test
    fun whenShizukuInstalledAndActiveWithoutPermission_availableTruePermissionFalseAndRequestsPermission() {
        val shadowPm = Shadows.shadowOf(application.packageManager)
        shadowPm.installPackage(PackageInfo().apply {
            packageName = ShizukuHelper.SHIZUKU_PACKAGE_NAME
        })

        val requestedCodes = mutableListOf<Int>()
        ShizukuHelper.backend = fakeBackend(
            pingBinder = true,
            preV11 = false,
            permission = PackageManager.PERMISSION_DENIED,
            onRequestPermission = { requestedCodes.add(it) }
        )

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        assertTrue(ShizukuHelper.isShizukuAppInstalled(application))
        assertTrue(ShizukuHelper.isShizukuAvailable(application))
        assertFalse(ShizukuHelper.hasShizukuPermission(application))
        assertFalse(ShizukuHelper.isFullyReady(application))

        ShizukuHelper.requestShizukuPermission(activity, 9001)
        assertEquals(listOf(9001), requestedCodes)
    }

    @Test
    fun whenShizukuInstalledAndPermissionGranted_isFullyReadyTrueAndSkipsDuplicateRequest() {
        val shadowPm = Shadows.shadowOf(application.packageManager)
        shadowPm.installPackage(PackageInfo().apply {
            packageName = ShizukuHelper.SHIZUKU_PACKAGE_NAME
        })

        val requestedCodes = mutableListOf<Int>()
        ShizukuHelper.backend = fakeBackend(
            pingBinder = true,
            preV11 = false,
            permission = PackageManager.PERMISSION_GRANTED,
            onRequestPermission = { requestedCodes.add(it) }
        )

        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        assertTrue(ShizukuHelper.isShizukuAvailable(application))
        assertTrue(ShizukuHelper.hasShizukuPermission(application))
        assertTrue(ShizukuHelper.isFullyReady(application))

        ShizukuHelper.requestShizukuPermission(activity, 9002)
        assertTrue(requestedCodes.isEmpty())
    }

    @Test
    fun whenShizukuThrowsOrIsPreV11_allHelpersFailClosedToFalseSafely() {
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()

        // Pre-v11 Shizuku must be treated as unavailable
        ShizukuHelper.backend = fakeBackend(
            pingBinder = true,
            preV11 = true,
            permission = PackageManager.PERMISSION_GRANTED
        )
        assertFalse(ShizukuHelper.isShizukuAvailable(application))
        assertFalse(ShizukuHelper.hasShizukuPermission(application))
        assertFalse(ShizukuHelper.isFullyReady(application))

        // Exceptions from binder/IPC must never propagate
        ShizukuHelper.backend = fakeBackend(throwOnCall = true)
        assertFalse(ShizukuHelper.isShizukuAvailable(application))
        assertFalse(ShizukuHelper.hasShizukuPermission(application))
        assertFalse(ShizukuHelper.isFullyReady(application))
        ShizukuHelper.requestShizukuPermission(activity, 9003)
    }
}
