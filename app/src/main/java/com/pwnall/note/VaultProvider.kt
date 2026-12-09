package com.pwnall.note

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import com.pwnall.note.ui.mediaSource
import java.io.FileNotFoundException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey

/**
 * Отдаёт чужому приложению вложение по временной ссылке, не кладя его на диск: дескриптор — proxy
 * над записью хранилища (у защищённой заметки — над расшифрованными байтами в памяти). Ссылка
 * действует, пока её не отзовут ([revoke]), и только при открытом сеансе. Для чужой камеры та же
 * ссылка ведёт в [EphemeralFile] на запись.
 */
class VaultProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val share = shares[uri.pathSegments.firstOrNull().orEmpty()] ?: throw FileNotFoundException(uri.toString())
        val context = context ?: throw FileNotFoundException(uri.toString())
        if ('w' in mode) {
            val sink = share.sink ?: throw FileNotFoundException(uri.toString())
            if ('t' in mode) sink.truncate()
            return sink.fd(context, if ('r' in mode) ParcelFileDescriptor.MODE_READ_WRITE else ParcelFileDescriptor.MODE_WRITE_ONLY)
        }
        val source = share.open() ?: throw FileNotFoundException(uri.toString())
        return ProxyFd.read(context, source)
    }

    override fun getType(uri: Uri): String? {
        val share = shares[uri.pathSegments.firstOrNull().orEmpty()] ?: return null
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(share.name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor {
        val share = shares[uri.pathSegments.firstOrNull().orEmpty()] ?: return MatrixCursor(arrayOf())
        val columns = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val cursor = MatrixCursor(columns, 1)
        cursor.addRow(columns.map { column ->
            when (column) {
                OpenableColumns.DISPLAY_NAME -> share.name
                OpenableColumns.SIZE -> share.size()
                else -> null
            }
        })
        return cursor
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()

    override fun delete(uri: Uri, selection: String?, args: Array<String>?): Int = throw UnsupportedOperationException()

    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?): Int =
        throw UnsupportedOperationException()

    private class Share(val name: String, val size: () -> Long?, val open: () -> RandomSource?, val sink: EphemeralFile?)

    companion object {
        private val shares = ConcurrentHashMap<String, Share>()

        private fun authority(context: android.content.Context) = context.packageName + ".files"

        private fun uri(context: android.content.Context, token: String, name: String): Uri =
            Uri.Builder().scheme("content").authority(authority(context)).appendPath(token).appendPath(name).build()

        /** Ссылка на вложение [attachment] под именем [shownAs]: читается только пока сеанс открыт. */
        fun share(context: android.content.Context, attachment: String, key: SecretKey?, shownAs: String): Uri {
            val token = UUID.randomUUID().toString()
            val name = shownAs.ifBlank { attachment.removeSuffix(".enc") }.replace('/', '_')
            shares[token] = Share(
                name,
                // Защищённое лежит шифротекстом — с IV впереди и тегом в конце, — а дескриптор отдаёт
                // расшифрованное: SIZE должен совпасть с тем, что прочтут.
                size = {
                    Vault.current?.attachmentLength(attachment)?.let {
                        if (attachment.endsWith(".enc")) (it - Crypto.OVERHEAD).coerceAtLeast(0L) else it
                    }
                },
                open = { runCatching { mediaSource(context, attachment, key) }.getOrNull() },
                sink = null,
            )
            return uri(context, token, name)
        }

        /** Ссылка, по которой чужая камера пишет снимок прямо в [file]. */
        fun capture(context: android.content.Context, file: EphemeralFile, name: String): Uri {
            val token = UUID.randomUUID().toString()
            shares[token] = Share(name, size = { file.size }, open = { null }, sink = file)
            return uri(context, token, name)
        }

        fun revoke(uri: Uri?) {
            uri?.pathSegments?.firstOrNull()?.let { shares.remove(it) }
        }
    }
}
