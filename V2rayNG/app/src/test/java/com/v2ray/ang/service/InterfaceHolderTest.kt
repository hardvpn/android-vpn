package com.v2ray.ang.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.Closeable

class InterfaceHolderTest {

    /** Stands for the interface: it is gone once the last copy is closed. */
    private class Tun {
        var copies = 0
        val exists get() = copies > 0

        inner class Copy : Closeable {
            init {
                copies++
            }

            override fun close() {
                copies--
            }
        }
    }

    private val created = mutableListOf<Tun>()
    private val holder = InterfaceHolder<Tun.Copy> { copyOf(it) }
    private val owners = mutableMapOf<Tun.Copy, Tun>()

    private fun Tun.copy() = Copy().also { owners[it] = this }
    private fun copyOf(copy: Tun.Copy) = owners.getValue(copy).copy()
    private fun create() = Tun().also { created += it }.copy()

    @Test
    fun `a switch between two engines of this process keeps the interface`() {
        val first = holder.take(::create)!!
        assertTrue(holder.block(::create))
        first.close()
        holder.release()
        assertTrue(created.single().exists)
        val second = holder.take(::create)!!
        holder.open()
        assertTrue(created.single().exists)
        second.close()
        holder.release()
        assertFalse(created.single().exists)
    }

    @Test
    fun `a switch to the other process keeps the interface`() {
        val first = holder.take(::create)!!
        holder.block(::create)
        first.close()
        holder.release()
        val lent = holder.handOver()!!
        holder.open()
        assertTrue(created.single().exists)
        lent.close()
        assertFalse(created.single().exists)
    }

    @Test
    fun `a borrowed interface outlives the engine it came from`() {
        val xray = Tun()
        val owner = xray.copy()
        assertTrue(holder.block { xray.copy() })
        owner.close()
        val engine = holder.take(::create)!!
        holder.open()
        assertTrue(xray.exists)
        engine.close()
        holder.release()
        assertFalse(xray.exists)
        assertEquals(0, created.size)
    }

    @Test
    fun `an abandoned switch lets go of the interface`() {
        holder.block(::create)
        holder.open()
        assertFalse(created.single().exists)
        assertNull(holder.handOver())
    }

    @Test
    fun `no interface means no block`() {
        assertFalse(holder.block { null })
        assertNull(holder.take { null })
    }

    @Test
    fun `only a running engine ends when the interface is lost or taken`() {
        assertFalse(holder.drop())
        val engine = holder.take(::create)!!
        assertTrue(holder.isTakenOver)
        holder.block(::create)
        assertFalse(holder.isTakenOver)
        assertTrue(holder.drop())
        engine.close()
        assertFalse(created.single().exists)
        holder.release()
        assertFalse(holder.drop())
    }
}
