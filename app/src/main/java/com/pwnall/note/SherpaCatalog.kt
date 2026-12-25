package com.pwnall.note

/**
 * Рекомендуемые модели распознавания. Сверху потоковые: они пишут текст прямо во время речи. Непотоковые молчат до
 * конца фразы и стоят в конце — для языков без потоковой и для знаков препинания. Все влезают в телефон, почти все —
 * до 200 МиБ.
 *
 * Приложение их не качает: у него нет разрешения выходить в сеть. Строка каталога — это адрес
 * страницы, которую откроет браузер, размер того, что придётся скачать, и имя папки, которое
 * нужно сохранить: по нему определяется семейство модели.
 *
 * Порядок не алфавитный: сверху русский, дальше по языкам, а внутри языка первой идёт та
 * модель, которую стоит взять по умолчанию. Кому нужен свой язык — сверху есть поиск.
 *
 * Размеры настоящие: посчитаны по файлам, которые действительно нужны (из пары fp32/int8 —
 * int8), без демонстрационных wav и прочего содержимого репозитория. Хэши и размеры сверяет
 * `python3 scripts/sherpa-catalog.py`; с `--write` он вписывает новые хэши, а размер правят руками.
 */
data class SttModelInfo(
    /** Репозиторий на HuggingFace. Его вторая половина — то самое имя папки. */
    val repo: String,
    /** Языки модели, коды BCP-47. Первый — основной. */
    val languages: List<String>,
    /** Вес нужных файлов, МиБ. */
    val mb: Int,
    /**
     * Вес архива в релизах k2-fsa, МиБ. Ноль — архива нет или он дороже отдельных файлов:
     * у части моделей в него сложены и fp32, и int8, и качать пришлось бы вчетверо больше.
     */
    val archiveMb: Int,
    /**
     * Откуда модель и чем хороша; ограничивает её лицензия — и лицензия: до страницы модели её больше негде увидеть.
     * Имена и цифры — они одинаковы на любом языке.
     */
    val note: String,
    /**
     * SHA-256 того, что качают: архива, если он есть, иначе каждого файла модели — и fp32, и
     * int8. Рекомендованной модель считается, только если сошлось всё скачанное: ветки и релизы
     * у авторов изменяемые, а имя папки подделать ничего не стоит. Не сошлось — модель своя и
     * работает как своя.
     */
    val sha256: List<String>,
)

/** Имя папки, которое человек увидит у себя после скачивания. */
val SttModelInfo.folder: String get() = repo.substringAfter('/')

/** Модель одним zip-файлом в нашем репозитории моделей, если лицензия разрешает её раздавать ([MODEL_ZIPS]). */
val SttModelInfo.zip: ModelZip? get() = MODEL_ZIPS[repo]

/** Отдаётся ли модель одним файлом. Тогда и качать проще, и имя модели не потеряется. */
val SttModelInfo.single: Boolean get() = archiveMb > 0 || zip != null

/**
 * Куда ведёт нажатие: наш zip, если модель можно раздавать и она влезла ([MODEL_ZIPS]); иначе архив из релизов
 * k2-fsa одним файлом, а у моделей без архива — страница со списком файлов, там их берут по одному.
 */
val SttModelInfo.url: String get() = zip?.url ?: when {
    archiveMb > 0 -> "https://github.com/k2-fsa/sherpa-onnx/releases/download/asr-models/$folder.tar.bz2"
    else -> "https://huggingface.co/$repo/tree/main"
}

/**
 * Пишет ли модель по ходу речи. Берём из того же имени папки, по которому её узнаёт движок, —
 * два источника правды разошлись бы в первый же день.
 */
val SttModelInfo.streaming: Boolean get() = modelKind(folder) == ModelKind.ONLINE

/** Сколько качать на самом деле, в байтах: архив, если он есть, иначе сумма файлов. */
val SttModelInfo.bytes: Long get() = zip?.bytes ?: ((if (single) archiveMb else mb) * 1024L * 1024L)

val STT_MODELS = listOf(
    // --- русский
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-small-ru-vosk-int8-2025-08-16",
        listOf("ru"), 27, 23, "Vosk small · int8 · WER 11.3% · Apache-2.0",
        sha256 = listOf("6ba68a01ff3c5445aaf2d61e9b97b026f1149dcc9049d11af3f44f55176341d8"),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-t-one-russian-2025-09-08",
        listOf("ru"), 138, 123, "T-one · CTC · Apache-2.0",
        sha256 = listOf("b9c907450e99a6e5049e279bf18368a17db0bdc5e63b7fa978943138debbe3ae"),
    ),
    // --- английский
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-en-kroko-2025-08-06",
        listOf("en"), 68, 55, "Kroko · CC-BY-SA",
        sha256 = listOf("c8676e5ff9ac2a85296e53ee0fd4d5fb1db6770e7a7647166eeafe349ade6834"),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26",
        listOf("en"), 69, 0, "icefall · LibriSpeech + GigaSpeech",
        sha256 = listOf(
            "0d072fd4ef956294ba9db9e9a71a541ac70659095ec4934c8453d8b2fe740187",
            "210591f72b3c56b8364f85f345dca240bc2b4c00632848f4aa923630d5639d3b",
            "49e3c2646595fd907228b3c6787069658f67b17377c60aeb8619c4551b2316fb",
            "563fde436d16cf7607cf408cd6b30909819d03162652ef389c2450ced3f45ac1",
            "7bf787f90b194b307e5a4ad6a34fadb4e748304c35f78a8d66358a05b13ee6ef",
            "98da299f471e38bb4e1a8df579b8cc9122d6039576a77e357b3c60f17dd83b02",
            "a423883ce5754507fd941755ab0b5bc426a84ac670cbe21cf060e9e2c66dc660",
            "b67600b0eaf19069867f109a5b6ad78db10efba67ec8e781ea719c956d20261f",
            "d944208d660d67c8d72cd2acaeac971fa5ceb8c80e76c1968148846fedd6e297",
        ),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-en-20M-2023-02-17",
        listOf("en"), 42, 0, "icefall · 20M",
        sha256 = listOf(
            "21e2a2acd961b3ac72f55be2f10f1a285e1b0b0ba010d7c0b6eab141411b163c",
            "343e17dffa4f386ca206e00d3c406908f68f473c3d35968d6c3cddd5b8559a94",
            "3810755ce7c3ab26b42a8bcf39d191308fa27fb0f53358823ba46141d03b7eb3",
            "45a7f940ecfb53d89fa270ad11b88b961e53a317203eb24b1c8e95ed208b0f30",
            "49e3c2646595fd907228b3c6787069658f67b17377c60aeb8619c4551b2316fb",
            "e085d73b593cf9b0707f370dbd656d58327d3fe36d80d849202ef81df02cb01e",
            "f77a22f4ff94604e1afb2aeb13504d7699363528c047c97d3436087c95c9b659",
        ),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-nemo-streaming-fast-conformer-transducer-en-480ms-int8",
        listOf("en"), 131, 101, "NVIDIA NeMo · FastConformer · 480 ms",
        sha256 = listOf("da93061cbf7b708b6b65976f70b29f519be29df750d8cdcabf98c65645930f13"),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-nemo-streaming-fast-conformer-ctc-en-480ms-int8",
        listOf("en"), 126, 98, "NVIDIA NeMo · CTC · 480 ms",
        sha256 = listOf("1510194bbf4f10f5551d128e9052cdf2ada586a3763f7debf82388acc8a0645b"),
    ),
    // --- европейские: Kroko, одна школа на все языки
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-de-kroko-2025-08-06",
        listOf("de"), 68, 55, "Kroko · CC-BY-SA",
        sha256 = listOf("9e27b783c20e67b0d0f13a258c1861fce199917c969d9176a438bee38df64962"),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-es-kroko-2025-08-06",
        listOf("es"), 149, 119, "Kroko 128-L · CC-BY-SA",
        sha256 = listOf("31b2230a95d23290b308b393da930015a4b2105cb3abb9367aed35f7fcf29cf1"),
    ),
    SttModelInfo(
        "bookbot/sherpa-onnx-zipformer-streaming-robust-es-v0",
        listOf("es"), 25, 0, "Bookbot · int8",
        sha256 = listOf(
            "02f4dcef331b42cace9feda976d16c13ebbe5cfd3058da7deb9437738035b95a",
            "1701c2a1ba4479f4774199e42e235575d4eb579ae7449ef168b20c52d3ae0ff8",
            "499ef7e49c7cd214be41f53582ad2f4361479ad1e7d849188d0a03a42367885b",
            "60f6af003fd024ade3eee6e7cd68f601d503f41cb0119de4d14f2440de5aac1e",
            "b91e365a213ad4b1a65d121912835c5161264eeecb97855309d5ee1e4035d01c",
            "edd5093e1cb558901089cb09279323d6c69ce053634c6abd9d9370f0ec0f66a5",
            "f163314c4e5d358bdad8317b53b62123e9993cc3932a5828a7834dd1ef867ffa",
        ),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-fr-kroko-2025-08-06",
        listOf("fr"), 68, 55, "Kroko · CC-BY-SA",
        sha256 = listOf("e6ffd3dc43725cd6c8137b05c739f15607d0df946b9b90eb141e10059efca024"),
    ),
    SttModelInfo(
        "shaojieli/sherpa-onnx-streaming-zipformer-fr-2023-04-14",
        listOf("fr"), 122, 0, "icefall · Common Voice",
        sha256 = listOf(
            "1a2f33ff22e239197fa19fbf202a598afa60e0f71e0b358cf6de0df10a57cd81",
            "37fb3f2a7bcb85e5fff3f1f66be04e6fbb05077a22f56d177fe85704e945fb31",
            "3ef2840b684440e26382af87b2174d25732a9f113f1965cd8abba7ffc5d033fb",
            "47a94a7fdc8dff63d708be4ea0535747640224467f91e238311f1ddbdd09327e",
            "7c40deab303e1d5fe92c87a691e72819a8c385a58ad5c6f5ee6f6315a973d167",
            "e72b2b9ed36355bd0dd43433f7dd258e7226ab54c9ef42b28c73ebb785805623",
            "fc2f3bb851a15a532c6f2422d53eecd1ca949f12b0897e07a852021c30481711",
        ),
    ),
    SttModelInfo(
        "kouhxp/sherpa-onnx-streaming-zipformer-it-kroko",
        listOf("it"), 149, 0, "Kroko 128-L · CC-BY-SA",
        sha256 = listOf(
            "3056ae55986ba4fb6203599baaeebb5f7eeb776798c3146df3bf76a198d172a9",
            "6a6978f5b7c11e5e21102fae7e41b2eb4d4ae2f980f75029804f7083935e0acd",
            "81c436e4f1cc381276859c858e3e881e382d0e0ca77a21bea1fde74c1275f6b2",
            "f9c8093a12cb93b14e82f9205f1c4f57cb19143e0cca0079c6770c717611961c",
        ),
    ),
    SttModelInfo(
        "kouhxp/sherpa-onnx-streaming-zipformer-nl-kroko",
        listOf("nl"), 149, 0, "Kroko 128-L · CC-BY-SA",
        sha256 = listOf(
            "200616faee86985fee53f16073f8aa2b745988ef7a1dc7825271c464193d0266",
            "4813be19995e1188b4b144e69ecb23d2e26e47f7d21b263443e647d8d7edc156",
            "ab848fb36296aa10c7c74740a8248c5a217c60688a508082bfe7dda522b1cb7f",
            "e5f8003008d4f00b52f0f16fb76544218957115e2b12a6397a89ec6bfe0e21f9",
        ),
    ),
    SttModelInfo(
        "kouhxp/sherpa-onnx-streaming-zipformer-pt-kroko",
        listOf("pt"), 149, 0, "Kroko 128-L · CC-BY-SA",
        sha256 = listOf(
            "2380832dbb1867779a550aea3948776d6a53ffa1cccd075bb7592ebaf21b7638",
            "336b9a62fd37d8b94855fcbe0414000aa5f1bd75d4cb907e112bd6b7ef97c52e",
            "de7afbc23e7e55af7fed85780690b8f883c62b881fe14d546d9677151581962f",
            "ff7e774b59714285d211a524223885fd9884cb878af97635d10042f56dbc56cd",
        ),
    ),
    SttModelInfo(
        "kouhxp/sherpa-onnx-streaming-zipformer-sv-kroko",
        listOf("sv"), 149, 0, "Kroko 128-L · CC-BY-SA",
        sha256 = listOf(
            "1056f06c32724418be18a63275d3ba0acab7247050b68a9bf42acc5adf23357a",
            "194e38c970ca06743439b101b7dcb4b45b4e215d7b6dbc9419f4a1c557286413",
            "3424e0908f578d0fd6a1911e73e0d6fc4ef430b8892389d1c49768b5ee75ead1",
            "60c367201c16f6a8f3fbd7edcf86c2bf59e71455a841fdaacbaf5ea6767273b0",
        ),
    ),
    SttModelInfo(
        "kouhxp/sherpa-onnx-streaming-zipformer-tr-kroko",
        listOf("tr"), 149, 0, "Kroko 128-L · CC-BY-SA",
        sha256 = listOf(
            "08f317129a6ffed14f8755e61d50b1df6ac1cc5af3bdd832b7ea93961199217e",
            "5ce05c054a9034e937c28851ae90adf0767bf11c7e575f7a30b42c237cdfa636",
            "aa49f0e96e4ef5ea408cb09f4b2ef5785995513b21fd8f04675d2f5f0ffcd1f3",
            "d36d8abbcbd9d87c5446f296b59a9fce26ccd87c7edb278f61631ef3d02803a2",
        ),
    ),
    SttModelInfo(
        "kouhxp/sherpa-onnx-streaming-zipformer-iw-kroko",
        listOf("he"), 149, 0, "Kroko 128-L · CC-BY-SA",
        sha256 = listOf(
            "6b4a447c2bbb829ec6b58677befd136220d7b1e090fbb66247d150c5066143d7",
            "77d8566a35eae6f9d45dce1095d2c60b381515470b0755159b23fe6f636fbd32",
            "8cb83589aa39bb898a2a52dc2fe87155deb9abf9a0e5d86f8c6acece1164330e",
            "f47e87b709aea4f65781e25c01bba2486bfd1f82edd71100e4910b58701db334",
        ),
    ),
    SttModelInfo(
        "TalTechNLP/streaming-zipformer.et-en",
        listOf("et", "en"), 68, 0, "TalTech · int8",
        sha256 = listOf(
            "2d55b6207c8aa047360ed4f4bd001d55dad2b6a26cdd89267c0c247106712b64",
            "3708da6c13631794e32d9619f5b962348d464710e70c9b52ae7fd5c5f3ea785b",
            "37b1eff8127447f192e3f8eae29fe3893be45a39283e444c9154b489bba6bbde",
            "7c8d02c85ea42ee6ff13b5a5207e935d001d98a561763ebbfd7a7a127ad374dd",
            "9ef6b41fd1552ded37acb3b7805264d7650ea5d737846eeef1b3feda54b6e267",
            "cbe23ea2ef76303d874ab45ef8471b570e565b9048ab0aeda1c7adf2c663ee97",
            "dd3ce49798fed2754063adbad16748f2f2e32da63003cde75f8571a6f46b56b6",
        ),
    ),
    // --- восток и юг
    SttModelInfo(
        "csukuangfj2/sherpa-onnx-streaming-zipformer-bn-vosk-2026-02-09",
        listOf("bn"), 90, 83, "Vosk · Apache-2.0",
        sha256 = listOf("1bc89d81ee33ba7ddef8454736aeeb55e3cc1593274272485c6da342202b4b18"),
    ),
    SttModelInfo(
        "k2-fsa/sherpa-onnx-streaming-zipformer-korean-2024-06-16",
        listOf("ko"), 126, 0, "icefall · int8",
        sha256 = listOf(
            "016bdf0965029263b7ad01b742366ee542ef0bef38261510e8176ff6f2e9e668",
            "128b80a66a1f718488af8560f9d15895109b99ff3e573f0a0130e03774ef1ced",
            "68ea197936aabd249f38b53a87c775422bca64428ad4427d0e6e8092593e71fb",
            "8d0b1aa24fbedd4e3948564ab7facd151b8ce9b0c48fc987c541de2de3af5697",
            "9d407aec62d2b935168dcb0bdbfe65a26948fbeae95d77bc94e5e6b1c8221717",
            "b29cfb4575141e50a30a22b2c4579934f3d4f45b83c9c8c08c3aef5a3fa7abfc",
            "dffb3a863fddc402920a15e2a1ca9f6f3f7445583718a2bef2006fd6d932d60b",
        ),
    ),
    SttModelInfo(
        "mah92/sherpa-onnx-nemo-ctc-fa-shenava-koochik-v1.0-streaming-int8-2026-06-26",
        listOf("fa"), 126, 95, "Shenava · NeMo CTC · int8 · CC BY-NC 4.0",
        sha256 = listOf("1c39454850efb6438536b39204289101132bd8af19d65eacac0a51f4d0260a1b"),
    ),
    SttModelInfo(
        "mah92/sherpa-onnx-nemo-ctc-fa-shenava-rizeh-v1.0-streaming-int8-2026-06-26",
        listOf("fa"), 37, 30, "Shenava · NeMo CTC · int8 · CC BY-NC 4.0",
        sha256 = listOf("361457ce554643cc0384c436974b7aeb17ef2b32cf710841ae4b9a46b8ed00bc"),
    ),
    SttModelInfo(
        "spacewave/sherpa-onnx-streaming-zipformer2-id",
        listOf("id"), 68, 0, "zipformer2 · int8",
        sha256 = listOf(
            "062c4065f909adefe7ba77bbec2087b648957cf236941bbf49e04269b4426a45",
            "35265daea8aac1b8d5f14a166f97e5ba013476c460075f38a0c49fcfee2e9699",
            "3a6f85f5d199ad0d495562988af017a75d4ae81b51126db240d959b065d6eaad",
            "4b89d96292460a92dedcb39e0b17904f10dbad335a8ab11015e567b4864102e0",
            "57420006b23e0984944e19cf5efee1fb5593ed60cc5b330a26099c8c1dc931ec",
            "6544848ca80b557ec3c8569169522dc6243b5bc9b296ea73791728510caacb4a",
            "6d0f328c4c2d030bad86774abe245151abb360e97d1dd6f93d9243ff396d38ee",
            "dd87453c8a20f971d215ccf856e8c02820f354fc7e85c1a422863496fdbe4fb4",
            "e4b0c49fdd0a2da91ba99a2d2bbf4e392149c19e6abb4d4bc144c5d5f7d7a3e8",
            "f0b6f5bf602d96f60d79bb17192c51eeffb6189250f132b1dfdf72b130d66968",
        ),
    ),
    SttModelInfo(
        "bookbot/sherpa-onnx-pruned-transducer-stateless7-streaming-id",
        listOf("id"), 121, 0, "Bookbot · int8",
        sha256 = listOf(
            "2ff401e8ecd799cfcc9cca5ec331c5015f218f4e93ab89a536ad202bf7c3fb77",
            "5284285770f8f45e5a5ff32cd1a6fe00eeca53d74f686bc87449ef1dc3b0c6d8",
            "5c893621ea7d778f4537726a492b2fd379ec59c911fe5f1fce967b24062d90dd",
            "799a3b2899f968700e9180ed83175cae03192f4612a1ec1db2aabb98becf07d8",
            "b16af2582b66b841c37a1984d33c34838f14d04de4e6ccd5d05f1961f3f4cda3",
            "e2bd8ce21dc70bf2e24b536cbbfa4201e91c6ed7fcbb47e7407ddd97b3658a7b",
            "e32cb407c0101d118eb1ab3819586021355f0cb2b49ce8886f016a29ea9c74e7",
        ),
    ),
    SttModelInfo(
        "bookbot/sherpa-onnx-zipformer-streaming-robust-sw-v4",
        listOf("sw"), 25, 0, "Bookbot · int8",
        sha256 = listOf(
            "2b2e8d5a19902c11b06253c43939b45bb523e02b446ec5b5650fb9a5624c00c8",
            "39852bf12880aa958216d9eda27e289befb2b454edf6255e1baddecc4d063241",
            "42a6baa700c5ced88f20e6d0d91b2a294c525c062e252f2b4ef605941078bcb3",
            "534d22257dbd050f82a2e17df6c553aab156f92a0d6ef9224178bc90bfa4a6fe",
            "86696f6e15fb7748dc92da81396d15b9009ecefbad3c0557106ec16d36f4b696",
            "8b77ee864bd88e7f5bb2825a5e3b43d5a46b7924021fdbf93c3589fdab436991",
            "af75161ac89a5a2ae504cb0dabcc553fa93a2be65f9d1e12ed19f6cf42febdaa",
            "d0589faf0a625d379d3bba63e69d9743588ab6d09f420d591f6f09fa484e38ab",
            "e020cb80d7fb07f7c9bdd55614935904c144523f2b5739f93d3f6030369b7f46",
        ),
    ),
    // --- китайский: от 24 МиБ до самой точной
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-zh-int8-2025-06-30",
        listOf("zh"), 160, 126, "icefall 2025 · int8",
        sha256 = listOf("5a2832047ea1f97dd0dc595b816c230c4bafad65cfc0341fa57517cadc50afd0"),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-multi-zh-hans-int8-2023-12-13",
        listOf("zh"), 73, 59, "icefall multi-zh-hans · int8",
        sha256 = listOf("1a6a02447bc3e7904ff285e40446ca8f368a951f0c64ae435d389a3592faaea1"),
    ),
    SttModelInfo(
        "k2-fsa/sherpa-onnx-streaming-zipformer-ctc-multi-zh-hans-int8-2023-12-13",
        listOf("zh"), 68, 54, "icefall · CTC · int8",
        sha256 = listOf("c7ff82aefd36244d1f17a410cc334b271e1742779ce58246c7ac0e3fef5b2a1f"),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01",
        listOf("zh"), 25, 20, "icefall · CTC · int8",
        sha256 = listOf("b3b309f7ce4a737195fcc6963ea19b0653a7d3401580af5ae0d3e284cbb71f0b"),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-zh-14M-2023-02-23",
        listOf("zh"), 24, 0, "icefall · 14M",
        sha256 = listOf(
            "030212efaea9a8b6a4fa98faf6ac6055529c4408cf4865e898220ddd02780f34",
            "1c556ea57cec304e55ec4b72e52c1cc098bb01476ed7d90f3de939fe126487b1",
            "22f123bb8cba9b38974b3df18a3f45e7081f4985ebb2e075d9f21f618c468bbf",
            "5ee0f03a2768ff1d5c83ef3a493243c7935d316cd41280037b14783a3467cc78",
            "84c6a8f372686faa5b8f45f2d79f0816f76dcd9f547acb9a90eba2772d7eda8b",
            "8b294db9045d6e5f94647f4c1eec1af4da143a75053c399611444b378ff966ac",
            "a7cf9d82757bdcf786059454495a9ca95e4bd7347f72473fc08d794475c36169",
        ),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-bilingual-zh-en-2023-02-20",
        listOf("zh", "en"), 189, 0, "icefall · WenetSpeech + GigaSpeech",
        sha256 = listOf(
            "1a70c593d71e53f023f5f55b0b4cfff5055abb786ee3992e5f63dc2e273cc4fa",
            "1ed689c5ed19dbaa725d9d191bb4822b5f4855a39e1ffd28cbc1f340d25b2ee0",
            "2e3b5ec371f8899ee6acd829fd753ba45772df57a91bdf37cde3136354e7db7d",
            "5f2adc585dd1bec6421c8bb8660d2a73fc8b9ceb24491ef51399ba2a2f0fc31b",
            "709f0ed53a734b7942f170127e7547b566cb29c4afc5e67719f314c3d63ccb10",
            "8fa764187a261844f859d7143ebaa563af5d10adfece4c18a8f414c88cba2a9b",
            "a8e0e4ec53810e433789b54a5c0134a7eaa2ffca595a6334d54c00da858841d3",
        ),
    ),
    // --- одна модель на восемь языков: для арабского, японского и тайского другой потоковой
    // попросту нет, и её размер — цена этого.
    SttModelInfo(
        "csukuangfj/sherpa-onnx-streaming-zipformer-ar_en_id_ja_ru_th_vi_zh-2025-02-10",
        listOf("ar", "ja", "th", "vi", "id", "ru", "zh", "en"), 323, 247, "icefall · int8",
        sha256 = listOf(
            "b2365f521a4e68cef277d37add05e05688e087ebfd93435d53740125a96b24b0",
            "28044b67324f7f831689f0a3761473dd2ade380e93aa53f1dbcd479ef71c40d4",
        ),
    ),
    // --- непотоковые: для языков без потоковой модели и для диктовки с пунктуацией.
    SttModelInfo(
        "csukuangfj/sherpa-onnx-nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28",
        listOf("ru", "en"), 236, 159, "GigaAM v4 · RNNT · int8 · MIT",
        sha256 = listOf("e4221f872c942dd8b552df3c855eb7a7a01ab11893a0aceae7578bef2b5b2b23"),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-nemo-fast-conformer-transducer-be-de-en-es-fr-hr-it-pl-ru-uk-20k-int8",
        listOf("uk", "pl", "hr", "be", "de", "en", "es", "fr", "it", "ru"), 132, 102,
        "NVIDIA NeMo · FastConformer · int8 · NVIDIA NGC Terms of Use",
        sha256 = listOf("06072bad277f0f4c29cc866d7c62b0e47936da39afafeae453faa925025ccad6"),
    ),
    SttModelInfo(
        "csukuangfj/sherpa-onnx-zipformer-vi-30M-int8-2026-02-09",
        listOf("vi"), 33, 25, "icefall · 30M · int8 · CC BY-NC-ND 4.0",
        sha256 = listOf("da8b637947091829d7ee9eda23da2a4ec7caa399233a3f4e34eb719fb2ea6b9b"),
    ),
)
