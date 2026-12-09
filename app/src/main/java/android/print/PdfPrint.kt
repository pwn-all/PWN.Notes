package android.print

import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor

/**
 * Печать [PrintDocumentAdapter] прямо в файл, без системного окна печати.
 *
 * Почему файл лежит в пакете `android.print`: у [PrintDocumentAdapter.LayoutResultCallback]
 * и [PrintDocumentAdapter.WriteResultCallback] конструкторы пакетные, и унаследоваться от них
 * можно только изнутри того же пакета. Своего способа отдать печать в файл платформа не даёт
 * вовсе — а другого способа получить PDF с картинками и живыми ссылками у Android нет:
 * [android.graphics.pdf.PdfDocument] аннотаций не умеет.
 *
 * shortcut: это обход, а не документированный путь, и однажды он может перестать работать.
 * Поэтому выгрузка ловит любую ошибку отсюда и печатает заметки своей построчной вёрсткой —
 * без картинок и без ссылок, но печатает. Проверять этот путь надо на живом устройстве:
 * юнит-тест сюда не дотягивается.
 */
object PdfPrint {

    /** Пишет готовый PDF в [out] (закрывается здесь) и зовёт [done] с тем, получилось ли. Только с главного потока. */
    fun toFile(
        adapter: PrintDocumentAdapter,
        attributes: PrintAttributes,
        out: ParcelFileDescriptor,
        done: (Boolean) -> Unit,
    ) {
        adapter.onLayout(
            null,
            attributes,
            null,
            object : PrintDocumentAdapter.LayoutResultCallback() {
                override fun onLayoutFinished(info: PrintDocumentInfo?, changed: Boolean) {
                    write(adapter, out, done)
                }

                override fun onLayoutFailed(error: CharSequence?) {
                    runCatching { out.close() }
                    done(false)
                }

                override fun onLayoutCancelled() {
                    runCatching { out.close() }
                    done(false)
                }
            },
            Bundle(),
        )
    }

    private fun write(adapter: PrintDocumentAdapter, descriptor: ParcelFileDescriptor, done: (Boolean) -> Unit) {
        fun finish(ok: Boolean) {
            runCatching { descriptor.close() }
            done(ok)
        }
        adapter.onWrite(
            arrayOf(PageRange.ALL_PAGES),
            descriptor,
            CancellationSignal(),
            object : PrintDocumentAdapter.WriteResultCallback() {
                override fun onWriteFinished(pages: Array<out PageRange>?) = finish(!pages.isNullOrEmpty())

                override fun onWriteFailed(error: CharSequence?) = finish(false)

                override fun onWriteCancelled() = finish(false)
            },
        )
    }
}
