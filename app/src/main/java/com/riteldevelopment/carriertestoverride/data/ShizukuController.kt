package com.riteldevelopment.carriertestoverride.data

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import androidx.annotation.StringRes
import com.riteldevelopment.carriertestoverride.BuildConfig
import com.riteldevelopment.carriertestoverride.CarrierOverrideUserService
import com.riteldevelopment.carriertestoverride.ICarrierOverrideService
import com.riteldevelopment.carriertestoverride.R
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** A user-facing failure that can be resolved after the current app locale is known. */
class OverrideException : Exception {
    @get:StringRes
    val messageRes: Int?
    val formatArgs: Array<out Any>

    constructor(message: String) : super(message) {
        messageRes = null
        formatArgs = emptyArray()
    }

    constructor(@StringRes messageRes: Int, vararg formatArgs: Any) : super() {
        this.messageRes = messageRes
        this.formatArgs = formatArgs
    }

    fun resolve(context: Context): String =
        messageRes?.let { context.getString(it, *formatArgs) } ?: message.orEmpty()
}

/** What the UI shows in the Shizuku status slot. */
sealed interface ShizukuStatus {
    /** Shizuku's binder is not available — the service is not running, or was never started. */
    data object NotRunning : ShizukuStatus

    data class Connected(val uid: Int, val granted: Boolean) : ShizukuStatus {
        /** Shizuku normally runs as shell (2000); root (0) also works. Anything else is suspicious. */
        val privileged: Boolean get() = uid == UID_SHELL || uid == UID_ROOT
    }

    data class Unavailable(val reason: String) : ShizukuStatus

    companion object {
        const val UID_SHELL = 2000
        const val UID_ROOT = 0
    }
}

/**
 * Owns every interaction with Shizuku: liveness, permission, and the privileged UserService.
 *
 * The 2.x implementation drove this with three listeners that each re-entered a shared
 * `pendingAction` field, so "apply" was really a state machine spread across five callbacks. Here the
 * callbacks only ever push into a [StateFlow] or resume a suspended caller, which lets an operation be
 * written as one straight-line coroutine — and lets the user cancel it, which was impossible before.
 */
class ShizukuController private constructor() {

    private val _status = MutableStateFlow<ShizukuStatus>(ShizukuStatus.NotRunning)
    val status: StateFlow<ShizukuStatus> = _status.asStateFlow()

    /** Continuations parked in [awaitBinder], resumed when Shizuku's binder shows up. */
    private val binderWaiters = mutableListOf<CancellableContinuation<Unit>>()

    /** Continuations parked in [requestPermission]; at most one request is in flight. */
    private val permissionWaiter = CallbackWaiter<Boolean>()

    private val permissionLock = Mutex()

    private val userServiceArgs = Shizuku.UserServiceArgs(
        ComponentName(BuildConfig.APPLICATION_ID, CarrierOverrideUserService::class.java.name)
    )
        .daemon(false)
        .processNameSuffix("carrier_override")
        .debuggable(BuildConfig.DEBUG)
        .version(USER_SERVICE_VERSION)

    private val binding = ServiceBinding(
        bind = { connection ->
            Shizuku.bindUserService(userServiceArgs, connection)
            true
        },
        unbind = { connection -> Shizuku.unbindUserService(userServiceArgs, connection, false) },
        asService = { ICarrierOverrideService.Stub.asInterface(it) },
        failure = { OverrideException(R.string.error_user_service_disconnected) },
    )

    private val binderReceived = Shizuku.OnBinderReceivedListener {
        refreshStatus()
        val waiting = synchronized(binderWaiters) {
            val copy = binderWaiters.toList()
            binderWaiters.clear()
            copy
        }
        waiting.forEach { it.resume(Unit) }
    }

    private val binderDead = Shizuku.OnBinderDeadListener {
        binding.release()
        _status.value = ShizukuStatus.NotRunning
        permissionWaiter.fail(OverrideException(R.string.error_shizuku_disconnected))
    }

    private val permissionResult =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            refreshStatus()
            permissionWaiter.resume(requestCode, grantResult == PackageManager.PERMISSION_GRANTED)
        }

    private val lifetime = SharedLifetime(::registerListeners, ::releaseListeners)

    fun start() = lifetime.acquire()
    fun stop() = lifetime.release()

    private fun registerListeners() {
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)
        Shizuku.addRequestPermissionResultListener(permissionResult)
        refreshStatus()
    }

    private fun releaseListeners() {
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        Shizuku.removeRequestPermissionResultListener(permissionResult)
        binding.release()
        permissionWaiter.fail(OverrideException(R.string.error_shizuku_disconnected))
        synchronized(binderWaiters) {
            val waiting = binderWaiters.toList()
            binderWaiters.clear()
            waiting.forEach {
                it.resumeWithException(OverrideException(R.string.error_shizuku_disconnected))
            }
        }
    }

    fun refreshStatus() {
        _status.value = try {
            if (!Shizuku.pingBinder()) {
                ShizukuStatus.NotRunning
            } else {
                ShizukuStatus.Connected(
                    uid = Shizuku.getUid(),
                    granted = Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED,
                )
            }
        } catch (throwable: Throwable) {
            ShizukuStatus.Unavailable(throwable.javaClass.simpleName)
        }
    }

    /**
     * Suspends until Shizuku is running. The 2.x build achieved this implicitly by leaving `pendingAction`
     * set so the sticky binder listener would re-enter it later; making it an explicit suspension point
     * means the UI can say it is waiting, and the user can cancel.
     */
    suspend fun awaitBinder() {
        if (Shizuku.pingBinder()) return
        suspendCancellableCoroutine { continuation ->
            synchronized(binderWaiters) { binderWaiters.add(continuation) }
            continuation.invokeOnCancellation {
                synchronized(binderWaiters) { binderWaiters.remove(continuation) }
            }
            // Shizuku may have connected between the check and the registration.
            if (Shizuku.pingBinder() && synchronized(binderWaiters) { binderWaiters.remove(continuation) }) {
                continuation.resume(Unit)
            }
        }
    }

    /** Throws if this Shizuku build predates the API 11 UserService support this app requires. */
    fun requireModernApi() {
        if (Shizuku.isPreV11()) {
            throw OverrideException(R.string.error_shizuku_api)
        }
    }

    suspend fun requestPermission(): Boolean = permissionLock.withLock {
        if (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) return@withLock true
        if (Shizuku.shouldShowRequestPermissionRationale()) {
            throw OverrideException(R.string.error_shizuku_denied)
        }
        permissionWaiter.await { requestCode ->
            try {
                Shizuku.requestPermission(requestCode)
            } catch (error: Exception) {
                throw OverrideException(
                    R.string.error_shizuku_unreachable, error.javaClass.simpleName, error.message.orEmpty()
                )
            }
        }
    }

    suspend fun bindService(): ICarrierOverrideService = binding.await()

    fun connectedService(): ICarrierOverrideService? = binding.connectedService()

    companion object {
        // Independent of the APK version: an older privileged process cannot serve a revised AIDL.
        private const val USER_SERVICE_VERSION = 15
        val shared: ShizukuController by lazy { ShizukuController() }
    }
}
