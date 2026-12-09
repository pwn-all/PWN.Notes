---
license: other
license_name: per-model
license_link: https://huggingface.co/pwn-all/notes-models/blob/main/README.md
tags:
- onnx
- sherpa-onnx
- paddleocr
- speech-recognition
- ocr
- spell-correction
---

# Models for the Notes app

Each model is one zip file: `model.json` (type, name, languages, license, author, source and every model
file with its size and SHA-256), the authors' files unchanged, their LICENSE and a README with the source
revision. The app has no network access: the browser downloads a file from here, you pick it in the app,
and the app installs it by `model.json`, checking every file; the SHA-256 of the whole zip (`SHA256SUMS`)
tells it the model is one of these. Each model keeps its own license — see the table and each zip.

Built by `scripts/build-models.py` in the app repository. Only models whose license allows
redistribution are here; the others are linked to their authors from the app.

| File | Languages | Size | License | Author | Original |
| --- | --- | --- | --- | --- | --- |
| `dictation/dictation_nemo-streaming-fast-conformer-ctc-en-480ms-int8.zip` | en | 94.8 MiB | CC-BY-4.0 | NVIDIA | https://huggingface.co/nvidia/stt_en_fastconformer_hybrid_large_streaming_multi |
| `dictation/dictation_nemo-streaming-fast-conformer-transducer-en-480ms-int8.zip` | en | 97.9 MiB | CC-BY-4.0 | NVIDIA | https://huggingface.co/nvidia/stt_en_fastconformer_hybrid_large_streaming_multi |
| `dictation/dictation_nemo-transducer-punct-giga-am-v4-ru-en-2026-11-28.zip` | ru, en | 158.4 MiB | MIT | SberDevices (GigaAM) | https://github.com/salute-developers/GigaAM |
| `dictation/dictation_pruned-transducer-stateless7-streaming-id.zip` | id | 107.1 MiB | Apache-2.0 | Bookbot | https://huggingface.co/bookbot/sherpa-onnx-pruned-transducer-stateless7-streaming-id |
| `dictation/dictation_streaming-t-one-russian-2025-09-08.zip` | ru | 126.4 MiB | Apache-2.0 | T-Software DC | https://github.com/voicekit-team/T-one |
| `dictation/dictation_streaming-zipformer-bilingual-zh-en-2023-02-20.zip` | zh, en | 167.4 MiB | Apache-2.0 | k2-fsa (icefall) | https://github.com/k2-fsa/icefall |
| `dictation/dictation_streaming-zipformer-bn-vosk-2026-02-09.zip` | bn | 82.6 MiB | Apache-2.0 | Alpha Cephei (Vosk) | https://huggingface.co/alphacep/vosk-model-small-streaming-bn |
| `dictation/dictation_streaming-zipformer-ctc-multi-zh-hans-int8-2023-12-13.zip` | zh | 51.8 MiB | Apache-2.0 | k2-fsa (icefall) | https://github.com/k2-fsa/icefall |
| `dictation/dictation_streaming-zipformer-de-kroko-2025-08-06.zip` | de | 52.6 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-en-2023-06-26.zip` | en | 56.4 MiB | Apache-2.0 | k2-fsa (icefall) | https://github.com/k2-fsa/icefall |
| `dictation/dictation_streaming-zipformer-en-20M-2023-02-17.zip` | en | 36.5 MiB | Apache-2.0 | k2-fsa (icefall) | https://github.com/k2-fsa/icefall |
| `dictation/dictation_streaming-zipformer-en-kroko-2025-08-06.zip` | en | 52.3 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-es-kroko-2025-08-06.zip` | es | 114.0 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-fr-2023-04-14.zip` | fr | 107.6 MiB | Apache-2.0 | shaojieli | https://huggingface.co/shaojieli/sherpa-onnx-streaming-zipformer-fr-2023-04-14 |
| `dictation/dictation_streaming-zipformer-fr-kroko-2025-08-06.zip` | fr | 52.2 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-it-kroko.zip` | it | 113.7 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-iw-kroko.zip` | he | 113.6 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-korean-2024-06-16.zip` | ko | 109.3 MiB | Apache-2.0 | k2-fsa (icefall) | https://github.com/k2-fsa/icefall |
| `dictation/dictation_streaming-zipformer-multi-zh-hans-int8-2023-12-13.zip` | zh | 56.5 MiB | Apache-2.0 | k2-fsa (icefall) | https://github.com/k2-fsa/icefall |
| `dictation/dictation_streaming-zipformer-nl-kroko.zip` | nl | 114.5 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-pt-kroko.zip` | pt | 113.3 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-small-ctc-zh-int8-2025-04-01.zip` | zh | 19.1 MiB | Apache-2.0 | k2-fsa (icefall) | https://github.com/k2-fsa/icefall |
| `dictation/dictation_streaming-zipformer-small-ru-vosk-int8-2025-08-16.zip` | ru | 21.8 MiB | Apache-2.0 | Alpha Cephei (Vosk) | https://huggingface.co/alphacep/vosk-model-small-streaming-ru |
| `dictation/dictation_streaming-zipformer-sv-kroko.zip` | sv | 114.0 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-tr-kroko.zip` | tr | 112.6 MiB | CC-BY-SA-4.0 | Banafo (Kroko ASR) | https://huggingface.co/Banafo/Kroko-ASR |
| `dictation/dictation_streaming-zipformer-zh-14M-2023-02-23.zip` | zh | 20.0 MiB | Apache-2.0 | k2-fsa (icefall) | https://github.com/k2-fsa/icefall |
| `dictation/dictation_streaming-zipformer-zh-int8-2025-06-30.zip` | zh | 122.1 MiB | Apache-2.0 | k2-fsa (icefall) | https://github.com/k2-fsa/icefall |
| `dictation/dictation_streaming-zipformer.et-en.zip` | et, en | 52.9 MiB | MIT | TalTech NLP | https://huggingface.co/TalTechNLP/streaming-zipformer.et-en |
| `dictation/dictation_streaming-zipformer2-id.zip` | id | 54.8 MiB | MIT | spacewave | https://huggingface.co/spacewave/sherpa-onnx-streaming-zipformer2-id |
| `dictation/dictation_zipformer-streaming-robust-es-v0.zip` | es | 20.4 MiB | Apache-2.0 | Bookbot | https://huggingface.co/bookbot/sherpa-onnx-zipformer-streaming-robust-es-v0 |
| `dictation/dictation_zipformer-streaming-robust-sw-v4.zip` | sw | 20.9 MiB | Apache-2.0 | Bookbot | https://huggingface.co/bookbot/sherpa-onnx-zipformer-streaming-robust-sw-v4 |
| `ocr/ocr_PP-OCRv5_mobile.zip` | zh, ja, en | 17.8 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_PP-OCRv6_tiny.zip` | en, de, fr, es, it, pt, nl, pl, tr, cs, hu, id, zh | 5.5 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/PP-OCRv6_tiny_rec_onnx |
| `ocr/ocr_arabic_PP-OCRv5_mobile.zip` | ar, fa, ur | 11.3 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_cyrillic_PP-OCRv5_mobile.zip` | ru, uk, bg, sr, kk, mn, en | 11.3 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_devanagari_PP-OCRv5_mobile.zip` | hi, mr, ne | 11.3 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_el_PP-OCRv5_mobile.zip` | el | 11.2 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_en_PP-OCRv5_mobile.zip` | en | 11.2 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/en_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_eslav_PP-OCRv5_mobile.zip` | ru, uk, be, en | 11.3 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/eslav_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_korean_PP-OCRv5_mobile.zip` | ko, en | 12.3 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_latin_PP-OCRv5_mobile.zip` | en, de, fr, es, it, pt, nl, pl, tr, id | 11.3 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_ta_PP-OCRv5_mobile.zip` | ta | 11.2 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_te_PP-OCRv5_mobile.zip` | te | 11.2 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx |
| `ocr/ocr_th_PP-OCRv5_mobile.zip` | th | 11.3 MiB | Apache-2.0 | PaddlePaddle Authors | https://huggingface.co/PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx |
| `spellcheck/spellcheck_et5-typos-corrector-q8.zip` | ko | 246.3 MiB | Apache-2.0 | j5ng | https://huggingface.co/j5ng/et5-typos-corrector |
| `spellcheck/spellcheck_jonawhisper-t5-spell-fr.zip` | fr | 166.5 MiB | MIT | fdemelo | https://huggingface.co/fdemelo/t5-base-spell-correction-fr |
| `spellcheck/spellcheck_macbert4csc-base-chinese.zip` | zh | 56.8 MiB | Apache-2.0 | shibing624 | https://huggingface.co/shibing624/macbert4csc-base-chinese |
| `spellcheck/spellcheck_sage-ru-dictation.zip` | ru | 156.8 MiB | MIT | ai-forever (SAGE) | https://huggingface.co/ai-forever/sage-fredt5-distilled-95m |
| `spellcheck/spellcheck_visheratin-t5-mini-grammar-correction-int8.zip` | en | 55.1 MiB | MIT | Alexander Visheratin | https://huggingface.co/visheratin/t5-efficient-mini-grammar-correction |
| `spellcheck/spellcheck_visheratin-t5-tiny-grammar-correction-int8.zip` | en | 37.9 MiB | MIT | Alexander Visheratin | https://huggingface.co/visheratin/t5-efficient-tiny-grammar-correction |
| `spellcheck/spellcheck_vn-spell-correction-small-int8.zip` | vi | 196.6 MiB | Apache-2.0 | nrl-ai | https://huggingface.co/nrl-ai/vn-spell-correction-small |
| `spellcheck/spellcheck_voice-sage95m-int8.zip` | ru | 81.8 MiB | MIT | ai-forever (SAGE) | https://huggingface.co/ai-forever/sage-fredt5-distilled-95m |
