package com.pwnall.note

/**
 * Рекомендуемые модели проверки текста. Как и с диктовкой, приложение их не качает — разрешения
 * на сеть у него нет. Строка каталога — это файлы, которые человек скачает со страницы модели,
 * их вес и SHA-256 и то, чего в самих файлах не хватает: затравка, с которой модель учили.
 *
 * Сюда попадает только то, что уже выложено в ONNX: веса PyTorch телефону не открыть. Из
 * вариантов — int8: вчетверо меньше fp32 и заметно быстрее на телефоне, а качество почти то же.
 * Порог — 300 МБ; корейская тяжелее, но другой нет.
 *
 * Размеры и SHA-256 настоящие, из API HuggingFace; проверено 29.09.2026. По хэшам установленная
 * модель и узнаётся — поэтому, если автор перевыложит файлы, строку придётся пересчитать:
 * `python3 scripts/grammar-catalog.py --write` вписывает новые хэши, размер правят руками.
 */
data class GrammarModelInfo(
    /** Репозиторий на HuggingFace. */
    val repo: String,
    /** Языки модели, коды BCP-47. */
    val languages: List<String>,
    /** Ровно нужные файлы — без fp32-двойников и прочего содержимого репозитория. */
    val files: List<GrammarFile>,
    /** Откуда модель и что правит. Имена и цифры — они одинаковы на любом языке. */
    val note: String,
    /** Затравка перед каждым предложением, если модель учили с ней. */
    val prefix: String = "",
    /** Служебное слово в начале входа, которого нет в файлах токенизатора (SAGE). */
    val bos: Int? = null,
)

/**
 * Файл модели: путь в репозитории, вес в байтах и SHA-256. Ветка main у авторов изменяемая, а
 * вес подогнать ничего не стоит — поэтому модель из каталога узнаётся только по хэшу.
 */
data class GrammarFile(val path: String, val bytes: Long, val sha256: String)

/** Сколько качать, в байтах. */
val GrammarModelInfo.bytes: Long get() = files.sumOf { it.bytes }

/**
 * Страница файлов модели. Прямые ссылки на файлы браузер качает не всегда, а здесь у каждого
 * файла своя кнопка загрузки.
 */
val GrammarModelInfo.filesPage: String get() = "https://huggingface.co/$repo/tree/main"

/** Модель одним zip-файлом в нашем репозитории моделей ([MODEL_ZIPS]); null — только файлами со страницы. */
val GrammarModelInfo.zip: ModelZip? get() = MODEL_ZIPS[repo]

val GRAMMAR_MODELS = listOf(
    GrammarModelInfo(
        "krut42/voice-sage95m-int8",
        listOf("ru"),
        listOf(
            GrammarFile("encoder_model_quantized.onnx", 44974205, "c8fb179fb56ed9c80026891bf7339a5804072bc02351ddf76d792293b70c2821"),
            GrammarFile("decoder_model_quantized.onnx", 77326739, "062cfd09b268fb9e12dd45ad57bf1a5969956b19094e448321c9e2b431b0e7b2"),
            GrammarFile("vocab.json", 1612610, "a7be5387908a52936262a09514bf0a9327ff17981097b6b2225c67120fd905a5"),
            GrammarFile("merges.txt", 1270925, "bd05ba8658a199897510cd84cd98ec1424c812259db6e03319c33a5bfcac2b90"),
        ),
        "SAGE FRED-T5 95M · int8 · MIT",
        // <LM> — начало входа у FRED-T5. В выложенных файлах его нет: он жил в added_tokens.json.
        bos = 50357,
    ),
    GrammarModelInfo(
        "davnozdubv/sage-ru-dictation-onnx",
        listOf("ru"),
        listOf(
            GrammarFile("encoder_model.int8.onnx", 45036678, "fbac494f73a2bedcd80f5f067f663a27989218a44c5762695805d0bf9da6a279"),
            GrammarFile("decoder_model.int8.onnx", 154770142, "fb99a44c09f08eaccc55f531c1dd5b787f3cdf580b406a06f67c55df68fc1eab"),
            GrammarFile("tokenizer.json", 5207982, "d89f642f8df4d446f3f4d11e2888b1242eae3a273b32d9aab8c77aa20c17e977"),
            GrammarFile("config.json", 818, "2bb959a65c3bc095c62d75988774e43413565f3c7355005a88c1361ea1b21b69"),
            GrammarFile("generation_config.json", 184, "ee595475834bc9944b314ddec11f11b7a7538143c35e657f09799355f669708e"),
        ),
        "SAGE FRED-T5 · ASR post-processing · int8 · MIT",
        bos = 50357,
    ),
    GrammarModelInfo(
        "TonyRaju/visheratin-t5-tiny-grammar-correction-onnx-int8",
        listOf("en"),
        listOf(
            GrammarFile("encoder_model.onnx", 11491271, "9a7044a1074c50a37a6112dcb623074a1af01af77909aec353f366246389d595"),
            GrammarFile("decoder_model.onnx", 20875815, "186e5459ed0bf0311b2875af42a6ef753eecce832fbcd5704d7c777a24ac2026"),
            GrammarFile("decoder_with_past_model.onnx", 20336713, "d4a3aec6fca99438331f4232996464ef832277348c11a97b4b0ca8de439cf354"),
            GrammarFile("tokenizer.json", 2422234, "4d4b21a8cc7c0407dafd8ac6215269cd05c8e49a521c3580479b567879526160"),
            GrammarFile("config.json", 775, "99fb27fa01a3488631f16b65d7407f848cf335412c348e298b036dc48d06c126"),
            GrammarFile("generation_config.json", 142, "a88df5bb5984b289bebdd9c8c508ccd857b5ec9554a4ba421da513b2658215fa"),
        ),
        "T5-efficient-tiny · C4_200M · int8 · MIT",
    ),
    GrammarModelInfo(
        "TonyRaju/visheratin-t5-mini-grammar-correction-onnx-int8",
        listOf("en"),
        listOf(
            GrammarFile("encoder_model.onnx", 20326983, "7e838ebc8a27984b1e770bfdc39c5dd2016510301af6cfb4fc9f9f131aa76dbd"),
            GrammarFile("decoder_model.onnx", 35923111, "76302541bf672a63ee26ca651cc082eafb3662d5e5b4ff61d5d4acd0c09bb64a"),
            GrammarFile("decoder_with_past_model.onnx", 34335433, "860330548554df5aec69bb86e5848c79a58a2d3b4d0a57b07d8937340f96f75d"),
            GrammarFile("tokenizer.json", 2422234, "4d4b21a8cc7c0407dafd8ac6215269cd05c8e49a521c3580479b567879526160"),
            GrammarFile("config.json", 775, "03d667ccabfa267a12f0d0579917378a6cbb4b01114f6b310a31da89950f505f"),
            GrammarFile("generation_config.json", 142, "a88df5bb5984b289bebdd9c8c508ccd857b5ec9554a4ba421da513b2658215fa"),
        ),
        "T5-efficient-mini · C4_200M · int8 · MIT",
    ),
    GrammarModelInfo(
        "JonaWhisper/jonawhisper-t5-spell-fr-onnx",
        listOf("fr"),
        listOf(
            GrammarFile("encoder_model_int8.onnx", 109979870, "8719ca9f309d247a5714e162102c874c8fe9f3b485ad0015634dc2466a59ce71"),
            GrammarFile("decoder_model_int8.onnx", 163300989, "df89c37d97a0e8f053cb33a93fba731af0c85190f771dee9be506e232590abbe"),
            GrammarFile("tokenizer.json", 2424257, "812ebb1f7bcb9ec5b9b0efcd45e72fbd2ef5f46ec8c4b29d3b07dc1505ca5af7"),
            GrammarFile("config.json", 1469, "a2edd5b20a7acd912f666a70e39934c45fdf90a776d92e73efa0a9bae10c9d59"),
        ),
        "T5-base · orthographe, ponctuation · int8 · MIT",
        prefix = "grammaire: ",
    ),
    GrammarModelInfo(
        "nrl-ai/vn-spell-correction-small-onnx-int8",
        listOf("vi"),
        listOf(
            GrammarFile("encoder_model.onnx", 74422110, "dc013171c2b9c476ca35fa1cd74faf4b7e9d2c9900fbba007e679fc1fd7a015b"),
            GrammarFile("decoder_model.onnx", 119823976, "667c9880620815ad11c7939f84987f07569b8e3342cfc8f3872a9491e8574676"),
            GrammarFile("decoder_with_past_model.onnx", 112667905, "6a8be9e61acca5d6dfd89dd0310a5823d01c9dd799ca4d91d5ec5a2900e75c05"),
            GrammarFile("sentencepiece.bpe.model", 5069051, "cfc8146abe2a0488e9e2a0c56de7952f7c11ab059eca145a0a727afce0db2865"),
            GrammarFile("dict.txt", 360025, "4af19721ccc7a2bf2ef9fa63344377659e5b7a2652b764bc964edd8ed86827ae"),
            GrammarFile("config.json", 906, "dee5bec26bb6486db9431171a9a59c2e799080be06eba8c66f5f99c234f9b8db"),
            GrammarFile("generation_config.json", 201, "9b4c9bfd1c211c4b2a5660b0ba90b55f59f86ba3960716aac2844dda181d63ab"),
        ),
        "BARTpho · dấu, chính tả · int8 · Apache-2.0",
    ),
    GrammarModelInfo(
        "Xenova/macbert4csc-base-chinese",
        listOf("zh"),
        listOf(
            GrammarFile("onnx/model_int8.onnx", 103126077, "11fd06011b1381bcb2f5ac1cd9c208d502ce652876c79c2903bcd786e0bfb97b"),
            GrammarFile("vocab.txt", 109540, "45bbac6b341c319adc98a532532882e91a9cefc0329aa57bac9ae761c27b291c"),
        ),
        "MacBERT4CSC · 错别字 · int8 · Apache-2.0",
    ),
    GrammarModelInfo(
        "hueyjeong/et5-typos-corrector-onnx-q8",
        listOf("ko"),
        listOf(
            GrammarFile("onnx/encoder_model_quantized.onnx", 148905613, "5aaf02c88ddd65b352e25e9bdba87e219275b8f175b48d7fb388c74a0abb6a84"),
            GrammarFile("onnx/decoder_model_quantized.onnx", 212576878, "58f0abcdd0010fa7d92b737906772d604b7f87ed5b5d5a84be893a124e3c83e5"),
            GrammarFile("tokenizer.json", 4810262, "f32345ae4a90c964dc1d77b5ea13d5c131249aa091a20048d1113a5262c647a5"),
            GrammarFile("config.json", 757, "6fcb615085076700eff23d388f18271f8bc2b494bb6772f75f02e1a9140a79a8"),
            GrammarFile("generation_config.json", 142, "8145d7eecabff8e16a9876617a6d52728e9b8fbe24c426e6bf9ebbd6bfb87737"),
        ),
        "ET5 · 맞춤법 · int8 · Apache-2.0",
        prefix = "맞춤법을 고쳐주세요: ",
    ),
)
