package com.pwnall.note

/**
 * Имена, какие 3.x давал вложениям: расширение он брал из чужого имени файла как есть. Каждое проходит через перенос,
 * стирание, уборку, восстановление и синхронизацию. Те же дороги без хранилища — в MediaNamesTest. [seed] — чтобы имена
 * разных заметок различались, [enc] — вложения защищённой.
 */
fun legacyNames(seed: Int = 0, enc: Boolean = false): List<String> = listOf(
    "jpg", "03 стр 1", " Финал", "v2  два", "txt ", "2 (final)", "2) *x* __y__ ~z~", "2 [a](b)", "v2\\final", "2 \"q\" 'q'",
    "100% %20 +a", "перенос\nстроки\tтаб", "漢字 🙂", "a<b>&amp;c", "`код` \$1 #x?y=1:2|", "",
).mapIndexed { at, extension -> "%08x".format(seed * 100 + at) + "-3d4e-4f50-8a9b-0c1d2e3f4a5b.$extension" + if (enc) ".enc" else "" }
