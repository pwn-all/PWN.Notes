package com.pwnall.note

/**
 * Модели чтения текста на снимках: PP-OCRv5 от PaddlePaddle в ONNX (Apache-2.0). Как и с диктовкой и проверкой
 * текста, приложение их не качает — разрешения на сеть у него нет: человек скачивает файлы браузером, приложение
 * их только копирует.
 *
 * Модель — пара: общий для всех языков поиск строк ([OCR_DETECTOR]) и чтение строки под свою письменность
 * ([OCR_READERS]). В каждом репозитории два файла с одинаковыми именами — `inference.onnx` и `inference.yml`;
 * в `inference.yml` чтения лежит его словарь, без которого номера знаков не превратить в буквы.
 *
 * Размеры и SHA-256 `inference.onnx` — из API HuggingFace, проверено 08.12.2026. По хэшу файл и узнаётся: имена
 * у всех одинаковые, а браузер добавляет к повторным « (1)».
 */
data class OcrModelInfo(
    /** Репозиторий PaddlePaddle на HuggingFace. */
    val repo: String,
    /** Языки, коды BCP-47. У поиска строк их нет — он один на все. */
    val languages: List<String>,
    /** Вес `inference.onnx` и `inference.yml` вместе. */
    val bytes: Long,
    /** SHA-256 `inference.onnx`. */
    val sha256: String,
    /** Свой поиск строк у этого чтения: у PP-OCRv6 он моложе и легче. Пусто — общий [OCR_DETECTOR]. */
    val detector: String = "",
)

/** Страница файлов модели: у каждого файла там своя кнопка загрузки. */
val OcrModelInfo.page: String get() = "https://huggingface.co/PaddlePaddle/$repo/tree/main"

/** Модель чтения вместе с поиском строк — одним zip-файлом в нашем репозитории моделей ([MODEL_ZIPS]). */
val OcrModelInfo.zip: ModelZip? get() = MODEL_ZIPS[repo]

/** Имя модели в её `inference.yml` (`model_name`): репозиторий без хвоста `_onnx`. */
val OcrModelInfo.modelName: String get() = repo.removeSuffix("_onnx")

val OCR_DETECTOR = OcrModelInfo(
    "PP-OCRv5_mobile_det_onnx", emptyList(), 4826518 + 903,
    "a431985659dc921974177a95adcfbb90fd9e51989a5e04d70d0b75f597b6e61d",
)

/** Поиск строк PP-OCRv6 tiny: 1,8 МБ вместо 4,8 — для слабых телефонов. */
val OCR_DETECTOR_TINY = OcrModelInfo(
    "PP-OCRv6_tiny_det_onnx", emptyList(), 1780590 + 883,
    "193bab7a04fca699a6c82e6abb5b81bdb28177f0abd4062552b04908dafb19f8",
)

/** Поиск строк, с которым ставится это чтение. */
val OcrModelInfo.detectorInfo: OcrModelInfo get() = if (detector == OCR_DETECTOR_TINY.repo) OCR_DETECTOR_TINY else OCR_DETECTOR

val OCR_READERS = listOf(
    // Самое лёгкое: 6 МБ вместе с поиском строк, вдвое быстрее PP-OCRv5 — для слабых телефонов. Латиница и китайский.
    OcrModelInfo(
        "PP-OCRv6_tiny_rec_onnx", listOf("en", "de", "fr", "es", "it", "pt", "nl", "pl", "tr", "cs", "hu", "id", "zh"),
        4462639 + 55571, "9ef676d6ed3c88256a2d92c640c44f25b0c40947e111b14b8be8f594091563e6",
        detector = "PP-OCRv6_tiny_det_onnx",
    ),
    OcrModelInfo(
        "eslav_PP-OCRv5_mobile_rec_onnx", listOf("ru", "uk", "be", "en"), 7887627 + 4538,
        "b3018ef2b09a0250b6e0c8e871c927098363e5fd4df890cc68e8358eb0aaf1bd",
    ),
    OcrModelInfo(
        "cyrillic_PP-OCRv5_mobile_rec_onnx", listOf("ru", "uk", "bg", "sr", "kk", "mn", "en"), 8048799 + 6991,
        "5371ee1ddaa7983cc62d0818d99e982b6804638c85e4f960d59a574094e172e5",
    ),
    OcrModelInfo(
        "latin_PP-OCRv5_mobile_rec_onnx", listOf("en", "de", "fr", "es", "it", "pt", "nl", "pl", "tr", "id"), 8042023 + 6817,
        "7888113072263cb471b93f66dd5e2ad70548dc526fa1ace760d0d973dd121498",
    ),
    OcrModelInfo(
        "en_PP-OCRv5_mobile_rec_onnx", listOf("en"), 7848423 + 3964,
        "b5f833dfc5d0eb71da397b4efa06ebeee9b431b690a47d6af40d77d8eabc557f",
    ),
    OcrModelInfo(
        "PP-OCRv5_mobile_rec_onnx", listOf("zh", "ja", "en"), 16534782 + 148345,
        "da72dc72ca4dc220df0dfde68c1dedc31c58d3e76a25871122e5056227d50092",
    ),
    OcrModelInfo(
        "korean_PP-OCRv5_mobile_rec_onnx", listOf("ko", "en"), 13418787 + 96039,
        "92f0b7785e64fc9090106a241cf4c1eb97472824558272751b88a2a4476d3a08",
    ),
    OcrModelInfo(
        "arabic_PP-OCRv5_mobile_rec_onnx", listOf("ar", "fa", "ur"), 7998947 + 6165,
        "799113ebf267fbe742deb99eb36e8d42c9ddc5291ceacf92add41b4d52a59110",
    ),
    OcrModelInfo(
        "devanagari_PP-OCRv5_mobile_rec_onnx", listOf("hi", "mr", "ne"), 7912311 + 5027,
        "cb789212ce96c69d3e74728ae4309d179281d68cb3945d0616b67cafab41c986",
    ),
    OcrModelInfo(
        "th_PP-OCRv5_mobile_rec_onnx", listOf("th"), 7891015 + 4667,
        "27618be66018f8598ac0a526a593f9f1cebf794e7eded93428e8fb016e537f5f",
    ),
    OcrModelInfo(
        "ta_PP-OCRv5_mobile_rec_onnx", listOf("ta"), 7885691 + 4579,
        "c6d2b682d2a0ea4cb1fccdba295976f93fd439964d16cdc666cadef531accbee",
    ),
    OcrModelInfo(
        "te_PP-OCRv5_mobile_rec_onnx", listOf("te"), 7898759 + 4795,
        "8238bfc46d4cffe720ed6706e3842802467343497428693ff2bfb4e6b3caa36b",
    ),
    OcrModelInfo(
        "el_PP-OCRv5_mobile_rec_onnx", listOf("el"), 7808735 + 3317,
        "2acf17fcaea2bc81b878e311e6263b8885f48bb03796f75f9f30ed3242bbaa6d",
    ),
)
