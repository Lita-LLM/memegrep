# Choosing and testing models

The UI language is independent of the OCR models. Start with one visual model and one reader for the script you use most often. Additional readers run on the same detected lines. They add memory and processing time and can produce convincing nonsense on unrelated scripts. The search weights can be changed without rescanning the gallery.

## Bring your own image and text model

In **Models → Add custom model**, enter a public Hugging Face model ID such as `Xenova/clip-vit-base-patch32` or the repository URL. Tap **Check repository** to see the exact revision, declared license if available, vision resolution, file selection and download size. This requests metadata and two small configuration files. The app fetches weights only when you tap **Download**. Use a trusted publisher and check the model terms. Successful validation only indicates technical compatibility.

After the CPU check, turn on the new model and tap **Apply**. New imports start disabled. Start with a 100-file sample if the model is large. Select its search chip to compare it alone, or adjust its weight in the combined search. Background indexing and image similarity use the same profile. Custom encoders run on the phone. Server-only mode skips indexing a custom image graph. A shared built-in image graph can still be processed by the companion, and queries can use existing vectors locally.

| Public repo | Input | Approx. download | Query encoder |
|---|---|---:|---|
| [Xenova/clip-vit-base-patch32](https://huggingface.co/Xenova/clip-vit-base-patch32) | 224 × 224 | 64 MiB with the built-in CLIP image encoder installed, 148 MiB otherwise | Original English CLIP |
| [Xenova/clip-vit-base-patch16](https://huggingface.co/Xenova/clip-vit-base-patch16) | 224 × 224 | 147 MiB | Original English CLIP |
| [onnx-community/siglip2-base-patch16-384-ONNX](https://huggingface.co/onnx-community/siglip2-base-patch16-384-ONNX) | 384 × 384 | 366 MiB | Multilingual SigLIP 2 |

The stock **CLIP · Multilingual** uses the [Xenova conversion](https://huggingface.co/Xenova/clip-vit-base-patch32) of OpenAI ViT-B/32 for images with [a multilingual DistilBERT student and projection](https://huggingface.co/sentence-transformers/clip-ViT-B-32-multilingual-v1) for text. Its 512-dimensional image vectors can be reused with the original English text encoder. The stock **SigLIP 2 Base** uses the [B/16 224 conversion](https://huggingface.co/onnx-community/siglip2-base-patch16-224-ONNX) of Google's model for both encoders, with 768-dimensional vectors. See [models.lock](../tools/models.lock) for exact stock versions.

### Supported exports

- Use a public model repository with `config.json`, `preprocessor_config.json`, and either a standard CLIP BPE `tokenizer.json` or a SigLIP 2 Gemma `tokenizer.model` with 256,000 pieces. The image transform uses standard CLIP normalization with a square center crop, or SigLIP 2 normalization with square resizing. Fixed resolutions from 128 to 512 pixels are supported.
- Supply two separate, self-contained ONNX models. The importer selects a matching pair of `vision_model` and `text_model` files in `onnx/` or the repository root, in order of suffix `_quantized`, `_int8`, `_uint8`, then no suffix. Root-level `vision.onnx` and `text.onnx` are also accepted. Each file must fit in 768 MiB and the whole package in 1280 MiB. Each tokenizer must fit in 6 MiB. RAM and device limits may be lower.
- Inputs are RGB float32 NCHW `pixel_values` and int64 `input_ids` respectively. Each graph takes one input. CLIP must provide `image_embeds` and `text_embeds`. SigLIP 2 must provide `pooler_output` in both graphs. Each embedding must be float32 with shape [1, D], where D is the same for both and between 64 and 2048.
- A combined graph, external tensor files, PyTorch checkpoints, NaFlex, repository code and arbitrary tokenizers are unsupported. No access token is collected. Private or gated repositories cannot be fetched from the app. Use an offline ZIP for a compatible export you are permitted to use.
- For an offline import, place **only** the five required files at the ZIP root, with no enclosing directory. The two graphs may alternatively be in `onnx/` with their original names. Use **Add custom model → Import ZIP**. The separate ZIP buttons on stock cards continue to require the exact pinned stock files.

Example for a compatible CLIP export, from its directory

```sh
python3 -m zipfile -c clip.zip config.json preprocessor_config.json tokenizer.json onnx/vision_model_quantized.onnx onnx/text_model_quantized.onnx
```

The importer pins the commit from the Hub response, verifies file sizes and LFS SHA-256 or Git blob identifiers, and computes a content ID over the SHA-256 digests of the files. ZIP files have no trusted online manifest. A hash does not establish trust in the publisher. No Python or repository install script runs. Imported graphs run in the app's ONNX Runtime, so only import trusted files. Leave the import dialog open until completion. Cancelled downloads restart from zero.

By default each import has a separate index and query cache. An exact match to an available stock image graph with the same preprocessing profile and input size can reuse the stock image index. Even when image vectors are shared, the query caches remain separate. Removing an import deletes its private weights, independent vectors and cached query vectors. Shared stock vectors, the original photos, typed history and other models are preserved. Search history entries that referred to the removed filter fall back to the combined search.

## PP-OCRv5

On Android, choose a download in Models, wait for verification, check which readers are enabled and tap Apply. The original `ocr` pack contains the detector and two Cyrillic readers. Extra readers use the shared detector without requiring the original pack. They turn on after installation. The detector takes about 5 MB. A ZIP for an extra reader should contain its `.onnx`, `.yml` and the shared `det.onnx` at the top level. The importer verifies each required file against the [pinned manifest](../tools/models.lock).

| Server key | Reader | Approx. MiB without detector | Example checked |
|---|---|---:|---|
| `eslav` | [East Slavic](https://huggingface.co/PaddlePaddle/eslav_PP-OCRv5_mobile_rec_onnx) | 7.5 | Привет мир |
| `cyrillic` | [Cyrillic](https://huggingface.co/PaddlePaddle/cyrillic_PP-OCRv5_mobile_rec_onnx) | 7.7 | Добро утро |
| `latin` | [Latin](https://huggingface.co/PaddlePaddle/latin_PP-OCRv5_mobile_rec_onnx) | 7.7 | Café mañana, São Paulo, Grüße, école |
| `en` | [English](https://huggingface.co/PaddlePaddle/en_PP-OCRv5_mobile_rec_onnx) | 7.5 | Blue forest |
| `cjk` | [Chinese and Japanese](https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_rec_onnx) | 15.9 | 你好世界, こんにちは |
| `korean` | [Korean](https://huggingface.co/PaddlePaddle/korean_PP-OCRv5_mobile_rec_onnx) | 12.9 | 안녕하세요 |
| `arabic` | [Arabic](https://huggingface.co/PaddlePaddle/arabic_PP-OCRv5_mobile_rec_onnx) | 7.6 | مرحبا بالعالم |
| `el` | [Greek](https://huggingface.co/PaddlePaddle/el_PP-OCRv5_mobile_rec_onnx) | 7.5 | Καλημέρα |
| `ta` | [Tamil](https://huggingface.co/PaddlePaddle/ta_PP-OCRv5_mobile_rec_onnx) | 7.5 | வணக்கம் |
| `te` | [Telugu](https://huggingface.co/PaddlePaddle/te_PP-OCRv5_mobile_rec_onnx) | 7.5 | తెలుగు భాష |
| `th` | [Thai](https://huggingface.co/PaddlePaddle/th_PP-OCRv5_mobile_rec_onnx) | 7.5 | สวัสดี |
| `devanagari` | [Devanagari](https://huggingface.co/PaddlePaddle/devanagari_PP-OCRv5_mobile_rec_onnx) | 7.6 | नमस्ते दुनिया |

To prepare a Latin pack offline, run from the project root

```sh
python3 server/models.py latin
python3 -m zipfile -c latin.zip models/latin/latin.onnx models/latin/latin.yml models/ocr/det.onnx
```

The corresponding command for the optional home server is `python server/serve.py --bind YOUR_LAN_IP --models clip latin`. See the [server setup guide](../server/README.md) first. The extra packages use Apache-2.0 model cards. Check actual distribution terms before repackaging.

## Checks for beta 2

- On Linux CPU, `python server/check_readers.py` passed all 16 printed examples through the detector and all 12 matching recognizers, with two frames per batch. Comparison normalizes Unicode and ignores whitespace. Install Noto Sans, the listed scripts, Noto Sans CJK, and Pillow with RAQM before running. These are clean examples. Fonts, rotation, handwriting, outlines, noise and mixed direction can change recognition.
- An additional local check used 16 detector crops across all 12 readers under QEMU with Android ARM64 libraries from both build variants and ONNX Runtime 1.24.3 on CPU. Each output had cosine similarity above 0.99999 to the corresponding host CPU output. The Android decoder reconstructed the expected strings. The test caught a reversed Arabic reading order, which is now handled for simple lines. Complex bidirectional layouts are still a limitation.
- SQLite tests include substrings within unspaced East Asian text and words with combining marks. They also check that known timestamp-only changes retain OCR data.
- A visual smoke test used four public [scikit-image v0.22.0 fixtures](https://github.com/scikit-image/scikit-image/tree/v0.22.0/skimage/data) with an astronaut, coffee, a cat and a rocket. The Android tokenizer and CPU ONNX models were used for four corresponding queries in each of the nine UI languages. The test compared each encoder on its own without OCR or extra hints. Splitting Han characters before WordPiece changed CLIP from 31 to 35 correct first results out of 36. The remaining miss was Spanish “cohete”. SigLIP 2 returned 33 correct first results, missing Korean “우주 비행사”, Portuguese “foguete” and French “fusée”. Four candidates are too few to estimate real gallery accuracy.
- No GPU or NPU execution was verified in this environment. On-device calibration compares candidate outputs to CPU and falls back on unsupported operations. A driver can still delegate parts of the work to CPU.

## Custom import checks for beta 3

The Kotlin importer fetched Xenova CLIP B/16 and SigLIP 2 B/16 384 from public Hub repositories and checked the pinned files. A local CLIP B/16 ZIP yielded the same content ID. The original English B/32 text model used the previously installed stock image graph. All three variants and the stock SigLIP 2 B/16 224 export ranked the four English queries first on the four fixtures above, using a Linux CPU. This checks the import path on simple inputs, without measuring phone performance.

The two Android ARM64 runtime builds were also run under QEMU on CPU with fixed inputs for the new B/32 text graph and both graphs of B/16 and SigLIP 2 384. Outputs were identical across the two Android runtimes. Cosines versus Linux x86-64 ONNX Runtime 1.24.3 ranged from 0.9893 to 0.9999. Real device UI, thermal behavior, drivers, unusual exports and large gallery rankings still need testing.
