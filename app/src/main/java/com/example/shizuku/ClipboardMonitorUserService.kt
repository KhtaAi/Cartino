package com.example.shizuku

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.Process
import android.os.RemoteException
import android.util.Log
import androidx.annotation.Keep
import androidx.annotation.VisibleForTesting
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * Privileged Shizuku UserService executed inside the Shizuku server process (shell/root UID).
 *
 * Listens for system clipboard changes purely via event-driven callbacks (no polling),
 * extracts plain text, suppresses consecutive duplicates, and forwards the text to the
 * app process over [IClipboardMonitorCallback].
 *
 * Never writes to the system clipboard and never logs clipboard content.
 */
@Keep
class ClipboardMonitorUserService : IClipboardMonitor.Stub {

    private val serviceContext: Context?
    private val stateLock = Any()

    private var callback: IClipboardMonitorCallback? = null
    private var lastEmittedText: String? = null
    private var isListenerRegistered: Boolean = false

    // Direct shell-UID IClipboard binder reflection state
    private var systemIClipboard: Any? = null
    private var systemListenerProxy: Any? = null
    private var systemCallingPackage: String = SHELL_PACKAGE_NAME
    private var systemUserId: Int = 0

    // Fallback Context ClipboardManager state (when running in environments where ClipboardManager works)
    private var fallbackClipboardManager: ClipboardManager? = null
    private var fallbackListener: ClipboardManager.OnPrimaryClipChangedListener? = null

    constructor(context: Context) : super() {
        this.serviceContext = context
    }

    constructor() : super() {
        this.serviceContext = null
    }

    override fun startMonitoring(callback: IClipboardMonitorCallback?) {
        synchronized(stateLock) {
            if (callback == null) {
                stopMonitoringInternal()
                return
            }
            this.callback = callback
            if (isListenerRegistered) {
                return
            }
            if (attachSystemIClipboardListener() || attachFallbackClipboardManagerListener()) {
                isListenerRegistered = true
                Log.d(TAG, "UserService clipboard listener registered")
            } else {
                Log.w(TAG, "UserService could not attach clipboard listener")
            }
        }
    }

    override fun stopMonitoring() {
        synchronized(stateLock) {
            stopMonitoringInternal()
        }
    }

    /**
     * Invoked by Shizuku UserService runtime on service teardown (daemon=false / unbind remove=true).
     */
    @Keep
    fun destroy() {
        stopMonitoring()
    }

    private fun stopMonitoringInternal() {
        detachSystemIClipboardListener()
        detachFallbackClipboardManagerListener()
        callback = null
        lastEmittedText = null
        isListenerRegistered = false
        Log.d(TAG, "UserService clipboard listener stopped and released")
    }

    private fun handleClipChangedFromSystemIClipboard() {
        val clipData = readPrimaryClipFromSystemIClipboard()
        dispatchClipData(clipData)
    }

    @VisibleForTesting
    internal fun dispatchClipData(clipData: ClipData?) {
        val targetCallback: IClipboardMonitorCallback
        val textToEmit: String
        synchronized(stateLock) {
            targetCallback = callback ?: return
            val extracted = ClipboardMonitorPolicy.extractPlainText(clipData) ?: return
            if (!ClipboardMonitorPolicy.shouldEmit(extracted, lastEmittedText)) {
                return
            }
            lastEmittedText = extracted
            textToEmit = extracted
        }

        try {
            targetCallback.onClipboardTextChanged(textToEmit)
        } catch (e: RemoteException) {
            Log.w(TAG, "Callback IPC failed (${e.javaClass.simpleName}); stopping UserService listener")
            stopMonitoring()
        } catch (_: Throwable) {
            stopMonitoring()
        }
    }

    private fun attachSystemIClipboardListener(): Boolean {
        return try {
            val serviceManagerClass = Class.forName("android.os.ServiceManager")
            val getServiceMethod = serviceManagerClass.getMethod("getService", String::class.java)
            val clipboardBinder = getServiceMethod.invoke(null, Context.CLIPBOARD_SERVICE) as? IBinder
                ?: return false

            val stubClass = Class.forName("android.content.IClipboard\$Stub")
            val asInterfaceMethod = stubClass.getMethod("asInterface", IBinder::class.java)
            val iClipboard = asInterfaceMethod.invoke(null, clipboardBinder) ?: return false

            val listenerInterface = Class.forName("android.content.IOnPrimaryClipChangedListener")
            var proxyRef: Any? = null
            val listenerBinder = object : Binder() {
                override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                    return when (code) {
                        INTERFACE_TRANSACTION -> {
                            reply?.writeString(CLIP_LISTENER_DESCRIPTOR)
                            true
                        }
                        FIRST_CALL_TRANSACTION -> {
                            data.enforceInterface(CLIP_LISTENER_DESCRIPTOR)
                            handleClipChangedFromSystemIClipboard()
                            true
                        }
                        else -> super.onTransact(code, data, reply, flags)
                    }
                }
            }

            val proxy = Proxy.newProxyInstance(
                listenerInterface.classLoader,
                arrayOf(listenerInterface)
            ) { _, method, _ ->
                when (method.name) {
                    "asBinder" -> listenerBinder
                    "dispatchPrimaryClipChanged" -> {
                        handleClipChangedFromSystemIClipboard()
                        Unit
                    }
                    "equals" -> false
                    "hashCode" -> System.identityHashCode(proxyRef)
                    "toString" -> "CartinoClipChangedListenerProxy"
                    else -> null
                }
            }
            proxyRef = proxy
            (proxy as? IInterface)?.let {
                listenerBinder.attachInterface(it, CLIP_LISTENER_DESCRIPTOR)
            }

            val callingPkg = resolveShellCallingPackage()
            val userId = resolveUserId()

            val addMethod = findBestIClipboardMethod(
                iClipboard.javaClass,
                "addPrimaryClipChangedListener",
                listenerInterface
            ) ?: return false

            val args = buildMethodArgs(
                parameterTypes = addMethod.parameterTypes,
                listenerProxy = proxy,
                listenerInterface = listenerInterface,
                callingPackage = callingPkg,
                userId = userId
            )
            addMethod.invoke(iClipboard, *args)

            systemIClipboard = iClipboard
            systemListenerProxy = proxy
            systemCallingPackage = callingPkg
            systemUserId = userId
            true
        } catch (e: Throwable) {
            Log.d(TAG, "Direct IClipboard attach unavailable (${e.javaClass.simpleName}); checking fallback")
            systemIClipboard = null
            systemListenerProxy = null
            false
        }
    }

    private fun detachSystemIClipboardListener() {
        val iClipboard = systemIClipboard
        val proxy = systemListenerProxy
        systemIClipboard = null
        systemListenerProxy = null
        if (iClipboard == null || proxy == null) return

        runCatching {
            val listenerInterface = Class.forName("android.content.IOnPrimaryClipChangedListener")
            val removeMethod = findBestIClipboardMethod(
                iClipboard.javaClass,
                "removePrimaryClipChangedListener",
                listenerInterface
            ) ?: return@runCatching
            val args = buildMethodArgs(
                parameterTypes = removeMethod.parameterTypes,
                listenerProxy = proxy,
                listenerInterface = listenerInterface,
                callingPackage = systemCallingPackage,
                userId = systemUserId
            )
            removeMethod.invoke(iClipboard, *args)
        }
    }

    private fun readPrimaryClipFromSystemIClipboard(): ClipData? {
        val iClipboard = systemIClipboard ?: return null
        return try {
            val getMethod = findBestIClipboardMethod(
                iClipboard.javaClass,
                "getPrimaryClip",
                listenerInterface = null
            ) ?: return null
            val args = buildMethodArgs(
                parameterTypes = getMethod.parameterTypes,
                listenerProxy = null,
                listenerInterface = null,
                callingPackage = systemCallingPackage,
                userId = systemUserId
            )
            getMethod.invoke(iClipboard, *args) as? ClipData
        } catch (_: Throwable) {
            null
        }
    }

    private fun attachFallbackClipboardManagerListener(): Boolean {
        val context = serviceContext ?: return false
        return try {
            val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                ?: return false
            val listener = ClipboardManager.OnPrimaryClipChangedListener {
                val clip = runCatching { manager.primaryClip }.getOrNull()
                dispatchClipData(clip)
            }
            manager.addPrimaryClipChangedListener(listener)
            fallbackClipboardManager = manager
            fallbackListener = listener
            true
        } catch (_: Throwable) {
            fallbackClipboardManager = null
            fallbackListener = null
            false
        }
    }

    private fun detachFallbackClipboardManagerListener() {
        val manager = fallbackClipboardManager
        val listener = fallbackListener
        fallbackClipboardManager = null
        fallbackListener = null
        if (manager != null && listener != null) {
            runCatching { manager.removePrimaryClipChangedListener(listener) }
        }
    }

    private fun resolveShellCallingPackage(): String {
        return when (Process.myUid()) {
            Process.SHELL_UID -> SHELL_PACKAGE_NAME
            0 -> ROOT_CALLING_PACKAGE
            else -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    serviceContext?.opPackageName ?: serviceContext?.packageName ?: SHELL_PACKAGE_NAME
                } else {
                    serviceContext?.packageName ?: SHELL_PACKAGE_NAME
                }
            }
        }
    }

    private fun resolveUserId(): Int {
        return Process.myUid() / PER_USER_RANGE
    }

    private fun findBestIClipboardMethod(
        clazz: Class<*>,
        name: String,
        listenerInterface: Class<*>?
    ): Method? {
        val candidates = clazz.methods.filter { method ->
            if (method.name != name) return@filter false
            val params = method.parameterTypes
            if (listenerInterface != null) {
                params.isNotEmpty() &&
                    params[0].isAssignableFrom(listenerInterface) &&
                    params.drop(1).all { it == String::class.java || it == Int::class.javaPrimitiveType }
            } else {
                params.all { it == String::class.java || it == Int::class.javaPrimitiveType }
            }
        }
        return candidates.maxByOrNull { it.parameterTypes.size }
    }

    private fun buildMethodArgs(
        parameterTypes: Array<Class<*>>,
        listenerProxy: Any?,
        listenerInterface: Class<*>?,
        callingPackage: String,
        userId: Int
    ): Array<Any?> {
        var stringIndex = 0
        var intIndex = 0
        return Array(parameterTypes.size) { index ->
            val type = parameterTypes[index]
            when {
                listenerInterface != null && index == 0 && type.isAssignableFrom(listenerInterface) -> {
                    listenerProxy
                }
                type == String::class.java -> {
                    val value = if (stringIndex == 0) callingPackage else null
                    stringIndex++
                    value
                }
                type == Int::class.javaPrimitiveType -> {
                    val value = if (intIndex == 0) userId else DEFAULT_DEVICE_ID
                    intIndex++
                    value
                }
                else -> null
            }
        }
    }

    companion object {
        private const val TAG = "CLIP_USER_SERVICE"
        private const val CLIP_LISTENER_DESCRIPTOR = "android.content.IOnPrimaryClipChangedListener"
        private const val SHELL_PACKAGE_NAME = "com.android.shell"
        private const val ROOT_CALLING_PACKAGE = "android"
        private const val PER_USER_RANGE = 100_000
        private const val DEFAULT_DEVICE_ID = 0
    }
}
