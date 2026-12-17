# Components and model terms

This inventory describes the direct dependencies for 0.4 beta 3. Licenses for software, weights and training data are separate. Verify the terms for each artifact before distributing a binary. The Lite app and source archive contain no model weights.

## Models

The [lock file](tools/models.lock) gives the exact source revisions and SHA-256 digests. These links point to model cards. Tags on those cards are upstream declarations.

| Component | Declared terms | Used for |
|---|---|---|
| [Xenova CLIP ViT-B/32](https://huggingface.co/Xenova/clip-vit-base-patch32) | MIT | Image vectors. Also review the [original model card](https://github.com/openai/CLIP/blob/main/model-card.md) for intended uses and limitations. |
| [Multilingual CLIP text encoder](https://huggingface.co/sentence-transformers/clip-ViT-B-32-multilingual-v1) | Apache-2.0 | Tokenization, text vectors and projection |
| [SigLIP 2](https://huggingface.co/onnx-community/siglip2-base-patch16-224-ONNX) | Apache-2.0 | Visual and text search |
| [PaddleOCR detector](https://huggingface.co/PaddlePaddle/PP-OCRv5_mobile_det_onnx) and [recognizers](docs/MODELS.md) | Apache-2.0 | Locations and transcription of text |

MobileCLIP2 is excluded from the download manifest, builds and server catalog. [Apple’s terms for the weights](https://github.com/apple/ml-mobileclip/blob/main/LICENSE_MODELS) restrict their use to research. Some code still recognizes historical data.

Custom model imports are supplied by the user. Their terms depend on the publisher and the exact artifacts. Check the model card, upstream weights and conversion before use. The examples in the import dialog point to independent repositories. No custom weights are bundled.

## Android

- [AndroidX](https://developer.android.com/jetpack/androidx), including Compose, Activity, Lifecycle, WorkManager, Media3 and SQLite bindings, [Kotlin](https://github.com/JetBrains/kotlin) and [Coil](https://github.com/coil-kt/coil) use Apache-2.0. [SQLite](https://www.sqlite.org/copyright.html) is in the public domain.
- [ONNX Runtime](https://github.com/microsoft/onnxruntime/tree/v1.24.3) uses MIT. Consult its license and third-party notices for the runtime and enabled providers. The Snapdragon variant also includes Qualcomm QNN runtime 2.42.0 under separate terms. Its LICENSE.pdf and NOTICE.txt are included under assets/qnn in that variant. Review those terms before distributing QNN.
- The [Gradle wrapper](https://github.com/gradle/gradle) and Android build tooling have their own notices. JUnit and JSON-java are development dependencies. See [build versions](app/build.gradle.kts) for details.

## Optional Python companion

The companion relies on [NumPy](https://numpy.org/doc/stable/license.html), [Pillow](https://pillow.readthedocs.io/en/stable/about.html#license), [OpenCV](https://opencv.org/license/), [cryptography](https://cryptography.io/en/latest/faq/) and ONNX Runtime. Install packages from their distributors. CUDA and cuDNN have separate terms if selected. The OCR checks use locally installed Noto fonts. The repository contains no fonts, Python wheels or server certificates.
