package com.riteldevelopment.carriertestoverride.data

import android.content.Context
import android.content.Intent
import com.riteldevelopment.carriertestoverride.IInstrumentationHost
import com.riteldevelopment.carriertestoverride.InstrumentationHostService
import com.riteldevelopment.carriertestoverride.R

/** Holds the default process up while Android attaches CarrierConfig instrumentation to it. */
class InstrumentationHost(context: Context) {
    private val appContext = context.applicationContext
    private val binding = ServiceBinding(
        bind = { connection ->
            appContext.bindService(
                Intent(appContext, InstrumentationHostService::class.java), connection, Context.BIND_AUTO_CREATE
            )
        },
        unbind = appContext::unbindService,
        asService = { IInstrumentationHost.Stub.asInterface(it) },
        failure = { OverrideException(R.string.error_instrumentation_host) },
    )

    suspend fun ensureBound(): IInstrumentationHost = binding.await()
    fun release() = binding.release()
}
