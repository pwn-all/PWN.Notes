package com.pwnall.note

// Сгенерировано scripts/build-models.py — не править руками.

/**
 * Модель одним zip-файлом в нашем публичном репозитории моделей ([MODELS_BASE]): файлы авторов без изменений,
 * LICENSE и README. Человек качает один файл вместо нескольких и по имени видит, что скачал; SHA-256 — чтобы
 * узнать именно этот файл. Ключ — репозиторий модели в каталоге.
 */
data class ModelZip(val path: String, val bytes: Long, val sha256: String)

const val MODELS_BASE = "https://huggingface.co/pwn-all/notes-models/resolve/main/"

val ModelZip.url: String get() = MODELS_BASE + path

/** Имя файла, под которым его сохранит браузер. */
val ModelZip.fileName: String get() = path.substringAfterLast('/')

val MODEL_ZIPS: Map<String, ModelZip> = mapOf(
    "JonaWhisper/jonawhisper-t5-spell-fr-onnx" to ModelZip("spellcheck/spellcheck_jonawhisper-t5-spell-fr.zip", 174571018, "2cab12bbb6261fac4e572207ff37bc502e9f2c9a14039e7ff8d4a1ca8d5335d2"),
    "PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_PP-OCRv5_mobile.zip", 18625820, "38e3dd95a7b7eb58333896e0b6f4341718dc8f1482b75c8827ba13baecfa8cad"),
    "PP-OCRv6_tiny_rec_onnx" to ModelZip("ocr/ocr_PP-OCRv6_tiny.zip", 5721139, "244fdf93dcf4c0c5fbf55f538c01935de12f65523ef84dee9c352cb5a3f80cfc"),
    "TalTechNLP/streaming-zipformer.et-en" to ModelZip("dictation/dictation_streaming-zipformer.et-en.zip", 55506823, "92eb507ebe4be767fd6774ca8036db884b5f8902effccec11e62e01e0a6a2665"),
    "TonyRaju/visheratin-t5-mini-grammar-correction-onnx-int8" to ModelZip("spellcheck/spellcheck_visheratin-t5-mini-grammar-correction-int8.zip", 57753979, "fcd22b97f5dc2042ceb358b62f9854efaf6917b4f238a177341c18478857992f"),
    "TonyRaju/visheratin-t5-tiny-grammar-correction-onnx-int8" to ModelZip("spellcheck/spellcheck_visheratin-t5-tiny-grammar-correction-int8.zip", 39704284, "13c25509a3db13cd7bcae6b83262ba89d569cc4602813fdfae52fb6932b3f35c"),
    "Xenova/macbert4csc-base-chinese" to ModelZip("spellcheck/spellcheck_macbert4csc-base-chinese.zip", 59583496, "21082f2e952b3a2ba485c6a09226a29fd5c2f054070e717092fabfc81faf97e0"),
    "arabic_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_arabic_PP-OCRv5_mobile.zip", 11884333, "752c0017721700bb544cf22765a77a04f0f31160b07c7a15f7310d52095cce60"),
    "bookbot/sherpa-onnx-pruned-transducer-stateless7-streaming-id" to ModelZip("dictation/dictation_pruned-transducer-stateless7-streaming-id.zip", 112278729, "79b65e3180203f3a6bba570c989299f27e2bc21619e2c45b507709de51a561d0"),
    "bookbot/sherpa-onnx-zipformer-streaming-robust-es-v0" to ModelZip("dictation/dictation_zipformer-streaming-robust-es-v0.zip", 21411075, "3a5249b90306cb5dca97a8a0089d1ef99d950232e9ffa2707bee7dc6558c24f2"),
    "bookbot/sherpa-onnx-zipformer-streaming-robust-sw-v4" to ModelZip("dictation/dictation_zipformer-streaming-robust-sw-v4.zip", 21877095, "5fca3ddc204ad99d3501e582b032a673f2e02506a175ac628da72ec76741dd3d"),
    "csukuangfj/sherpa-onnx-nemo-streaming-fast-conformer-ctc-en-480ms-int8" to ModelZip("dictation/dictation_nemo-streaming-fast-conformer-ctc-en-480ms-int8.zip", 99420746, "91062a0d75981c79ddbb4d130d4c6615d4a23ac6b758199a4ea59f9dc0658aca"),
    "csukuangfj/sherpa-onnx-nemo-streaming-fast-conformer-transducer-en-480ms-int8" to ModelZip("dictation/dictation_nemo-streaming-fast-conformer-transducer-en-480ms-int8.zip", 102670155, "9cfceb5425bd9ee8bdb9ea177fd56bd23133bcecaabcf4d548d2f0c4706203d5"),
    "csukuangfj/sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28" to ModelZip("dictation/dictation_nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28.zip", 166072861, "6a275c0b18fbedd63990e942abf9e701fad3c65c8d6673a665a0f2c2f5ab2b6e"),
    "csukuangfj/sherpa-onnx-streaming-t-one-russian-2025-09-08" to ModelZip("dictation/dictation_streaming-t-one-russian-2025-09-08.zip", 132576681, "21b1b0aa9ed03576ebc4e2261cc06f7446385cbeb236a66d42a680b29357c621"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20" to ModelZip("dictation/dictation_streaming-zipformer-bilingual-zh-en-2023-02-20.zip", 175576932, "dac42eec5b02bf55435e5b6305f6d4a22545192d80ef8f4e3e8ff2126d72c29e"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-de-kroko-2025-08-06" to ModelZip("dictation/dictation_streaming-zipformer-de-kroko-2025-08-06.zip", 55183239, "e980cdfdde8647fdf585677310e195267d92b7d401c29bd3a1c26a43184b6e68"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26" to ModelZip("dictation/dictation_streaming-zipformer-en-2023-06-26.zip", 59184959, "2514bf6ad5a44f284720e4b5a0676f40c25828d37688c7139d2d1de4dc91b7ce"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17" to ModelZip("dictation/dictation_streaming-zipformer-en-20M-2023-02-17.zip", 38313251, "642549dda566aa0db7b68c78b5be158863bd6cbd0362470112688001c85c392b"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06" to ModelZip("dictation/dictation_streaming-zipformer-en-kroko-2025-08-06.zip", 54861721, "0fb08a3bca90127ee9382ddc483728cb6626750cde3be56f96a32b7bc660351e"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-es-kroko-2025-08-06" to ModelZip("dictation/dictation_streaming-zipformer-es-kroko-2025-08-06.zip", 119567330, "ff8b239900ecb03efcbacb2738fcf9c7723041bb206ab70232cc460265dc5e99"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-fr-kroko-2025-08-06" to ModelZip("dictation/dictation_streaming-zipformer-fr-kroko-2025-08-06.zip", 54784844, "b8b600fa1ae0bc79c97dbad31b0e5e2d7e8e8aff369480bafc0ff04a3e198ac8"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-multi-zh-hans-int8-2023-12-13" to ModelZip("dictation/dictation_streaming-zipformer-multi-zh-hans-int8-2023-12-13.zip", 59221743, "de886e6d5902fcf3b151de856523c4e17a305a61624f3a50f216275da995e783"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01" to ModelZip("dictation/dictation_streaming-zipformer-small-ctc-zh-int8-2025-04-01.zip", 20008758, "6ba79b5618c5b277fab08fde043d0287e13530999386bdf358609b31b058a0c0"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16" to ModelZip("dictation/dictation_streaming-zipformer-small-ru-vosk-int8-2025-08-16.zip", 22834942, "8320a9123b0ddd9a8d028c3c9972f99ae82da294b9ff328c9ed3c1843c3d30bc"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23" to ModelZip("dictation/dictation_streaming-zipformer-zh-14M-2023-02-23.zip", 20945075, "91db567ffb60b02b5d34203871c3093552312b9ab53bffd03d347612153a951f"),
    "csukuangfj/sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30" to ModelZip("dictation/dictation_streaming-zipformer-zh-int8-2025-06-30.zip", 127987828, "af72ce1d50eab8b7355e5a0b3e35b0e5256deea02d6103ac69e4366b3d041d87"),
    "csukuangfj2/sherpa-onnx-streaming-zipformer-bn-vosk-2026-02-09" to ModelZip("dictation/dictation_streaming-zipformer-bn-vosk-2026-02-09.zip", 86569081, "5bc69bd23b58009508fd847fd80050eb9303e0e2cb42b11055b2a431a64319e0"),
    "cyrillic_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_cyrillic_PP-OCRv5_mobile.zip", 11888079, "db70c0ebce61c2dbab7f9db61f910ec0a0d89ea06553f27cd7410e3eed77eedc"),
    "davnozdubv/sage-ru-dictation-onnx" to ModelZip("spellcheck/spellcheck_sage-ru-dictation.zip", 164384553, "77ea47de5337a4ddd091bb6e4597515eb74f0e966f079d84a6b6cc5f0b80aba1"),
    "devanagari_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_devanagari_PP-OCRv5_mobile.zip", 11798834, "8901a450a7baa04e392e299add59ad4fdda241df976d52787068d03b3b51c189"),
    "el_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_el_PP-OCRv5_mobile.zip", 11748767, "852e82db53dd3e056c18d079f76a9587d8a197df2f2e4fc1dd48ba6bcefc63e4"),
    "en_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_en_PP-OCRv5_mobile.zip", 11771882, "67dba0e71af2437123bacf84329e764de21567e22fb819da42cb76a5e385d8cf"),
    "eslav_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_eslav_PP-OCRv5_mobile.zip", 11841308, "73e6fa61403b2e2737d601d3c35692ec014dbe3f18b3fce337098e9d025cb240"),
    "hueyjeong/et5-typos-corrector-onnx-q8" to ModelZip("spellcheck/spellcheck_et5-typos-corrector-q8.zip", 258266424, "57ea245d70c02399954f937b9a730fee0ef9cdff63df21b581db43eeba2594d1"),
    "k2-fsa/sherpa-onnx-streaming-zipformer-ctc-multi-zh-hans-int8-2023-12-13" to ModelZip("dictation/dictation_streaming-zipformer-ctc-multi-zh-hans-int8-2023-12-13.zip", 54273472, "b74ae346593710e2de4f353e974c2b826e7f790d390c4d93da91bec597b3cb22"),
    "k2-fsa/sherpa-onnx-streaming-zipformer-korean-2024-06-16" to ModelZip("dictation/dictation_streaming-zipformer-korean-2024-06-16.zip", 114633686, "b980d504f7c0337fa3cbb110990e5ce5f44e5171b0b33ee0290de98b9b4dadc4"),
    "korean_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_korean_PP-OCRv5_mobile.zip", 12852938, "f597d8a00a0d8acc416b474258f161d57e94fbae54ba91b317d36f5be2c101f1"),
    "kouhxp/sherpa-onnx-streaming-zipformer-it-kroko" to ModelZip("dictation/dictation_streaming-zipformer-it-kroko.zip", 119213045, "91b8a9f155a0e3d7a60bbdefe589fb85e02a5256822d123c3daceacae3244436"),
    "kouhxp/sherpa-onnx-streaming-zipformer-iw-kroko" to ModelZip("dictation/dictation_streaming-zipformer-iw-kroko.zip", 119087518, "79ca2d2860bd2db93fb7d900ac68c6cf3b80e78b59ad0da93887949b73231b6e"),
    "kouhxp/sherpa-onnx-streaming-zipformer-nl-kroko" to ModelZip("dictation/dictation_streaming-zipformer-nl-kroko.zip", 120113290, "fbc1c4f6fd9be47418bbe8b641fb9ac677cb89ccea904ce5c86c14bfc086c057"),
    "kouhxp/sherpa-onnx-streaming-zipformer-pt-kroko" to ModelZip("dictation/dictation_streaming-zipformer-pt-kroko.zip", 118773508, "00c8dd3a63b53c1964357682e7bce1e860dfe85d4ab9cc9ad9de311bef38283d"),
    "kouhxp/sherpa-onnx-streaming-zipformer-sv-kroko" to ModelZip("dictation/dictation_streaming-zipformer-sv-kroko.zip", 119582295, "fc85e8cfb7b1f650b623492fb72c48c34854888bd5e08af85bf869fe2b842256"),
    "kouhxp/sherpa-onnx-streaming-zipformer-tr-kroko" to ModelZip("dictation/dictation_streaming-zipformer-tr-kroko.zip", 118024759, "86098850a15fee3883a8d7b0fb9af063d1f3cb681920764131553fcb84e1ebe4"),
    "krut42/voice-sage95m-int8" to ModelZip("spellcheck/spellcheck_voice-sage95m-int8.zip", 85784054, "321a228cfeedd1f931d656d788dd6896685c798ec4f6b4d62f598ef5b9a1add4"),
    "latin_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_latin_PP-OCRv5_mobile.zip", 11863769, "9cf41c6983e4026594081abf385596a0e3f80f2eb8ec744eda6335402802c36c"),
    "nrl-ai/vn-spell-correction-small-onnx-int8" to ModelZip("spellcheck/spellcheck_vn-spell-correction-small-int8.zip", 206102101, "2a5159ae8f261bcb6c23bb5c8586323643f1b7f7467a9fca4f5791556f42257a"),
    "shaojieli/sherpa-onnx-streaming-zipformer-fr-2023-04-14" to ModelZip("dictation/dictation_streaming-zipformer-fr-2023-04-14.zip", 112843185, "49e979fd32f5b9d0ff9eb76c3f5a99ac7034070935e13555a8fe3849fe265442"),
    "spacewave/sherpa-onnx-streaming-zipformer2-id" to ModelZip("dictation/dictation_streaming-zipformer2-id.zip", 57428535, "922878eebd94c38bb04550fda6d98479426ed716408f257384c29e68646ad882"),
    "ta_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_ta_PP-OCRv5_mobile.zip", 11796083, "f8c9d4b6cf68d0b9dfd50993d53cb49db033b500931f10fc1c7044bf89d3b2a3"),
    "te_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_te_PP-OCRv5_mobile.zip", 11793636, "0374efdb0c8f1f796761bbf1f808ab8f12e86e9f846cb1c3790f371386839283"),
    "th_PP-OCRv5_mobile_rec_onnx" to ModelZip("ocr/ocr_th_PP-OCRv5_mobile.zip", 11817135, "f15c69ae3019377122e0f9ab033fafff1b8f1935e2689ce1eb5745caabc654e5"),
)
