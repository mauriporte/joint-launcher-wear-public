package com.mau.hub.wear

// copied from Joint Remote's wear-legacy Link.kt

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.gms.common.api.GoogleApiClient
import com.google.android.gms.wearable.MessageApi
import com.google.android.gms.wearable.Wearable
import java.io.OutputStream
import java.util.concurrent.TimeUnit

/**
 * The Wear Data Layer through the 2016 API (GoogleApiClient), the newest the SmartWatch 3's Play services (8.7) has:
 * the current client library asks for 20.3+. The messages are the same, so the phone-sw3 Relay doesn't care.
 */
object Link {
    private var client: GoogleApiClient? = null
    private val main = Handler(Looper.getMainLooper())
    /** Why the last [phone] / [stream] found no phone, shown on screen (the SW3 has no reachable logcat). */
    @Volatile var why = ""

    /** Connected client, or null; blocks up to 10 s, so call it off the main thread. */
    private fun connected(c: Context): GoogleApiClient? {
        val g = client ?: GoogleApiClient.Builder(c.applicationContext).addApi(Wearable.API).build().also { client = it }
        if (!g.isConnected) g.blockingConnect(10, TimeUnit.SECONDS).let { if (!it.isSuccess) why = "Play services ${it.errorCode}" }
        return g.takeIf { it.isConnected }
    }

    fun send(c: Context, path: String, data: ByteArray, onNoPhone: () -> Unit) = Thread {
        val g = connected(c)
        val nodes = g?.let { Wearable.NodeApi.getConnectedNodes(it).await(10, TimeUnit.SECONDS).nodes }.orEmpty()
        Log.i("JointSW3", "$path to ${nodes.map { it.displayName }}")
        if (g == null || nodes.isEmpty()) onNoPhone()
        else nodes.forEach { n ->
            val r = Wearable.MessageApi.sendMessage(g, n.id, path, data).await(10, TimeUnit.SECONDS)
            if (!r.status.isSuccess) Log.w("JointSW3", "$path to ${n.displayName} failed: ${r.status}")
        }
    }.start()

    /** Whether a phone is connected right now; blocks up to 10 s, so call it off the main thread. */
    fun phone(c: Context): Boolean {
        val g = connected(c) ?: return false
        val r = Wearable.NodeApi.getConnectedNodes(g).await(10, TimeUnit.SECONDS)
        if (!r.status.isSuccess) why = "nodos ${r.status.statusCode}" else if (r.nodes.none { it.isNearby }) why = "sin móvil cerca"
        return r.status.isSuccess && r.nodes.any { it.isNearby }
    }

    /**
     * The push-to-talk audio to the phone as ordered messages ([PttWire.START] with [start], [PttWire.AUDIO] parts,
     * [PttWire.END] on close), or null with no phone; blocks, so off the main thread.
     */
    fun stream(c: Context, start: ByteArray): Stream? {
        val g = connected(c) ?: return null
        // the paired phone only: other watches on the account show up too (through the cloud, not nearby)
        val n = Wearable.NodeApi.getConnectedNodes(g).await(10, TimeUnit.SECONDS).nodes.firstOrNull { it.isNearby } ?: return null.also { why = "sin móvil cerca" }
        fun put(path: String, data: ByteArray): Boolean {
            val r = Wearable.MessageApi.sendMessage(g, n.id, path, data).await(10, TimeUnit.SECONDS)
            if (!r.status.isSuccess) why = "mensaje ${r.status.statusCode}"
            return r.status.isSuccess
        }
        if (!put(PttWire.START, start)) return null
        // each part waits for the last, so they arrive in order
        val out = object : OutputStream() {
            val buf = java.io.ByteArrayOutputStream()
            override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
            override fun write(b: ByteArray, off: Int, len: Int) {
                buf.write(b, off, len)
                if (buf.size() >= PttWire.PART) flush()
            }
            override fun flush() {
                if (buf.size() == 0) return
                if (!put(PttWire.AUDIO, buf.toByteArray())) throw java.io.IOException(why)
                buf.reset()
            }
        }
        return Stream(out) { runCatching { out.flush() }; put(PttWire.END, ByteArray(0)) }
    }

    /** Closing it ends the stream on the phone (end of audio). */
    class Stream(val out: OutputStream, val close: () -> Unit)

    /** Messages from the phone, handed to the main thread; returns the handle for [unlisten]. */
    fun listen(c: Context, on: (String, ByteArray) -> Unit): Any {
        val l = MessageApi.MessageListener { m -> main.post { on(m.path, m.data) } }
        Thread { connected(c)?.let { Wearable.MessageApi.addListener(it, l) } }.start()
        return l
    }

    fun unlisten(c: Context, handle: Any) {
        Thread { connected(c)?.let { Wearable.MessageApi.removeListener(it, handle as MessageApi.MessageListener) } }.start()
    }
}
