// SPDX-License-Identifier: Apache-2.0
package com.pwnall.note.vault

import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * Запись в блоках: каждый блок — `nonce ‖ GCM(idHash ‖ chunk ‖ chunks ‖ данные ‖ случайный хвост) ‖ тег`,
 * AAD — номер блока. Заголовок внутри шифротекста ловит рассинхронизацию индекса и блока: блок,
 * переиспользованный под другую запись, не откроется как кусок прежней, а переложенный на другое
 * место — не откроется вовсе.
 */
internal object RecordBlocks {
    private const val ID_HASH = 16
    const val HEADER = ID_HASH + 4 + 4
    const val PLAIN = Container.BLOCK - VaultCrypto.NONCE - VaultCrypto.TAG
    const val DATA = PLAIN - HEADER

    fun idHash(id: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(id.toByteArray()).copyOf(ID_HASH)

    fun chunksFor(length: Long): Int = maxOf(1L, (length + DATA - 1) / DATA).toInt()

    fun write(container: Container, key: ByteArray, idHash: ByteArray, chunk: Int, chunks: Int, data: ByteArray, offset: Int, length: Int, block: Int) {
        require(length in 0..DATA)
        val plain = VaultCrypto.random(PLAIN)
        ByteBuffer.wrap(plain).put(idHash).putInt(chunk).putInt(chunks).put(data, offset, length)
        container.writeBlock(block, VaultCrypto.seal(key, block.be(), plain))
        plain.wipe()
    }

    /** Данные куска в [into] (ровно [DATA] байт); false — блок не этой записи или повреждён. */
    fun read(container: Container, key: ByteArray, idHash: ByteArray, chunk: Int, chunks: Int, block: Int, into: ByteArray): Boolean {
        if (block !in 0 until container.blocks) return false
        val plain = VaultCrypto.open(key, block.be(), container.readBlock(block)) ?: return false
        val buffer = ByteBuffer.wrap(plain)
        val hash = ByteArray(ID_HASH).also { buffer.get(it) }
        val ok = hash.contentEquals(idHash) && buffer.int == chunk && buffer.int == chunks
        if (ok) buffer.get(into, 0, DATA)
        plain.wipe()
        return ok
    }
}
