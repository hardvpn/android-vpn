package com.v2ray.ang.service

import java.io.Closeable

/**
 * Keeps the one VPN interface of this app open across a change of the engine that uses it.
 *
 * Android sends traffic past the VPN for a moment whenever an interface is replaced, also by
 * another one of the same app. So every engine gets a copy of the same interface, and it exists
 * until the last copy is closed. Without a reader it leads nowhere, which is the block between two
 * tunnels.
 *
 * It has no Android dependency, so its rules can be tested on the JVM.
 */
class InterfaceHolder<T : Closeable>(private val copy: (T) -> T) {

    private var held: T? = null
    private var isBlocking = false
    private var isInUse = false

    /** Holds the interface until [open], taking it from [find] when none is held. */
    @Synchronized
    fun block(find: () -> T?): Boolean {
        val current = held ?: find().also { held = it }
        isBlocking = current != null
        return isBlocking
    }

    /** Ends the block. The interface stays while an engine of this process uses it. */
    @Synchronized
    fun open() {
        isBlocking = false
        closeIfIdle()
    }

    /** A copy for an engine of this process, which must call [release] when it has ended. */
    @Synchronized
    fun take(create: () -> T?): T? {
        val current = held ?: create()?.also { held = it } ?: return null
        isInUse = true
        return copy(current)
    }

    @Synchronized
    fun release() {
        isInUse = false
        closeIfIdle()
    }

    /** A copy for the engine of the other process, or null when no interface is held. */
    @Synchronized
    fun handOver(): T? = held?.let(copy)

    /** True when an engine of this process has to end, because the other one took its place. */
    @get:Synchronized
    val isTakenOver: Boolean get() = isInUse && !isBlocking

    /** The interface is no longer the one Android uses. */
    @Synchronized
    fun drop(): Boolean {
        val used = isInUse
        isBlocking = false
        isInUse = false
        closeIfIdle()
        return used
    }

    private fun closeIfIdle() {
        if (isBlocking || isInUse) return
        held?.close()
        held = null
    }
}
