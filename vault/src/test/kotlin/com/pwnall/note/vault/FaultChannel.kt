// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel

/**
 * Шов для отказов: Container принимает любой FileChannel. Частичная запись моделирует torn write; после сбоя
 * процесс больше не пишет. [transient] — сбой разовый (EIO), дальше канал исправен. [powerLoss] — сбой как
 * отключение питания: всё записанное после последнего удачного force пропадает, а с [keepLast] уцелевает только
 * последняя запись — диск переставил её раньше прочих. [failReadAt] — позиция, чтение с которой один раз откажет.
 * Заодно считает чтения корней, запросы размера файла и наибольший объём, записанный без force.
 */
internal class FaultChannel(private val delegate: FileChannel, private val transient: Boolean = false) : FileChannel() {
    var failAt = Int.MAX_VALUE
    var failReadAt = -1L
    var powerLoss = false
    var keepLast = false
    var events = 0
        private set
    var rootReads = 0
        private set
    var sizeCalls = 0
        private set

    var mostUnforced = 0L
        private set
    private var written = 0L

    /** Сбой уже был: дальше канал только читает. */
    var crashed = false
        private set

    /** Для [powerLoss]: записи после последнего force с прежними байтами под ними и размер файла на нём. */
    private class Unforced(val position: Long, val length: Int, val old: ByteArray)
    private val unforced = ArrayList<Unforced>()
    private var forcedSize = -1L

    override fun write(src: ByteBuffer, position: Long): Int {
        if (crashed) throw IOException("crash")
        if (powerLoss) remember(position, src.remaining())
        if (++events == failAt) {
            val partial = src.duplicate()
            partial.limit(partial.position() + partial.remaining() / 2)
            delegate.write(partial, position)
            fail()
            throw IOException("torn write")
        }
        written += src.remaining()
        mostUnforced = maxOf(mostUnforced, written)
        return delegate.write(src, position)
    }

    override fun force(metaData: Boolean) {
        if (crashed) throw IOException("crash")
        if (++events == failAt) {
            fail()
            throw IOException("force failed")
        }
        delegate.force(metaData)
        written = 0
        unforced.clear()
        forcedSize = -1
    }

    private fun remember(position: Long, length: Int) {
        if (forcedSize < 0) forcedSize = delegate.size()
        unforced += Unforced(position, length, readAt(position, length))
    }

    private fun readAt(position: Long, length: Int): ByteArray {
        val bytes = ByteBuffer.allocate(minOf(length.toLong(), maxOf(0L, delegate.size() - position)).toInt())
        while (bytes.hasRemaining()) {
            if (delegate.read(bytes, position + bytes.position()) < 0) break
        }
        return bytes.array()
    }

    private fun fail() {
        if (transient) return
        crashed = true
        if (!powerLoss) return
        val last = unforced.lastOrNull()?.takeIf { keepLast }
        val kept = last?.let { readAt(it.position, it.length) }
        unforced.asReversed().forEach { delegate.write(ByteBuffer.wrap(it.old), it.position) }
        if (forcedSize >= 0) delegate.truncate(forcedSize)
        if (last != null && kept != null) delegate.write(ByteBuffer.wrap(kept), last.position)
        unforced.clear()
    }

    override fun read(dst: ByteBuffer, position: Long): Int {
        if (position == failReadAt) {
            failReadAt = -1
            throw IOException("EIO")
        }
        if (position in ROOTS) rootReads++
        return delegate.read(dst, position)
    }

    override fun size(): Long {
        sizeCalls++
        return delegate.size()
    }

    override fun implCloseChannel() = delegate.close()
    override fun position() = delegate.position()
    override fun position(newPosition: Long): FileChannel { delegate.position(newPosition); return this }
    override fun truncate(size: Long): FileChannel { delegate.truncate(size); return this }
    override fun read(dst: ByteBuffer) = delegate.read(dst)
    override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int) = delegate.read(dsts, offset, length)
    override fun write(src: ByteBuffer) = delegate.write(src)
    override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int) = delegate.write(srcs, offset, length)
    override fun transferTo(position: Long, count: Long, target: WritableByteChannel) = delegate.transferTo(position, count, target)
    override fun transferFrom(src: ReadableByteChannel, position: Long, count: Long) = delegate.transferFrom(src, position, count)
    override fun map(mode: MapMode, position: Long, size: Long): MappedByteBuffer = delegate.map(mode, position, size)
    override fun lock(position: Long, size: Long, shared: Boolean): FileLock = delegate.lock(position, size, shared)
    override fun tryLock(position: Long, size: Long, shared: Boolean): FileLock? = delegate.tryLock(position, size, shared)

    companion object {
        /** Корни: 8 областей × 2 поколения по 16 КиБ, начиная с 16 КиБ. */
        val ROOTS = 16_384L until 16_384L + Container.ROOT_AREAS * Container.GENERATIONS * Container.ROOT_BYTES
    }
}
