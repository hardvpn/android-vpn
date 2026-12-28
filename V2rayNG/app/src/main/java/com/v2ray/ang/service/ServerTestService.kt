package com.v2ray.ang.service

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import com.v2ray.ang.AppConfig
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.dto.RealPingEvent
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/**
 * Tests servers for the VPN service while no screen is open. Unlike [CoreTestService] it is bound,
 * because Android 12 and later refuse to start a foreground service from the background, and it
 * shows no notification. It lives in the test process, because a test that crashes the core must
 * not take the running tunnel with it.
 */
class ServerTestService : Service() {

    private var worker: RealPingWorkerService? = null
    private var isDestroyed = false

    override fun onBind(intent: Intent?): IBinder =
        Messenger(Handler(Looper.getMainLooper()) { message ->
            val guids = message.data.getStringArrayList(KEY_GUIDS)
            if (guids != null) test(guids, message.replyTo)
            true
        }).binder

    private fun test(guids: List<String>, client: Messenger) {
        thread(name = "server-test-start") {
            // Loads the core, which takes too long for the main thread.
            CoreNativeManager.initCoreEnv(this)
            val started = RealPingWorkerService(this, guids) { event ->
                when (event) {
                    is RealPingEvent.Result -> {
                        // A failure is not stored: the internet of the phone may be the reason.
                        if (event.delayMillis > 0L) MmkvManager.encodeServerTestDelayMillis(event.guid, event.delayMillis)
                        client.reply(event.guid, event.delayMillis)
                    }

                    is RealPingEvent.Finish -> client.reply(null, 0L)
                    is RealPingEvent.Progress -> Unit
                }
            }
            synchronized(this) {
                if (isDestroyed) return@thread
                worker?.cancel()
                worker = started
                started.start()
            }
        }
    }

    private fun Messenger.reply(guid: String?, delay: Long) {
        try {
            send(Message.obtain().apply {
                data = Bundle().apply {
                    putString(KEY_GUID, guid)
                    putLong(KEY_DELAY, delay)
                }
            })
        } catch (e: RemoteException) {
            LogUtil.w(AppConfig.TAG, "Server test: the VPN service is gone", e)
        }
    }

    override fun onDestroy() {
        synchronized(this) {
            isDestroyed = true
            worker?.cancel()
            worker = null
        }
        super.onDestroy()
    }

    companion object {
        private const val KEY_GUIDS = "guids"
        private const val KEY_GUID = "guid"
        private const val KEY_DELAY = "delay"

        /** Extra time for a faster server to answer after the first one did. */
        private const val SETTLE_MS = 400L
        private const val LIMIT_MS = 15_000L

        /**
         * Tests [guids] and returns the delays reported so far, shortly after the first server
         * answered; negative for a server that did not answer.
         */
        suspend fun test(context: Context, guids: List<String>): Map<String, Long> {
            val results = ConcurrentHashMap<String, Long>()
            val answered = CompletableDeferred<Unit>()
            val finished = CompletableDeferred<Unit>()
            val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
                val guid = message.data.getString(KEY_GUID)
                val delay = message.data.getLong(KEY_DELAY)
                if (guid != null) results[guid] = delay
                if (delay > 0L) answered.complete(Unit)
                if (guid == null) {
                    finished.complete(Unit)
                    answered.complete(Unit)
                }
                true
            })
            val connection = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    try {
                        Messenger(service).send(Message.obtain().apply {
                            data = Bundle().apply { putStringArrayList(KEY_GUIDS, ArrayList(guids)) }
                            replyTo = replies
                        })
                    } catch (e: RemoteException) {
                        LogUtil.w(AppConfig.TAG, "Server test: the test process is gone", e)
                        finished.complete(Unit)
                        answered.complete(Unit)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    finished.complete(Unit)
                    answered.complete(Unit)
                }
            }
            try {
                if (!context.bindService(Intent(context, ServerTestService::class.java), connection, Context.BIND_AUTO_CREATE)) {
                    LogUtil.w(AppConfig.TAG, "Server test: the test service is not available")
                    return emptyMap()
                }
                withTimeoutOrNull(LIMIT_MS) {
                    answered.await()
                    withTimeoutOrNull(SETTLE_MS) { finished.await() }
                }
            } finally {
                context.unbindService(connection)
            }
            return HashMap(results)
        }
    }
}
