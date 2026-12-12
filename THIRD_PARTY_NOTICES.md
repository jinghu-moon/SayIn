# Third-party notices

SayIn's own source code and documentation are licensed under the root [MIT license](LICENSE). Third-party code and assets retain their original licenses; the root license does not replace them.

## Tabler Icons

- Upstream: <https://github.com/tabler/tabler-icons>, v3.51.0.
- License: MIT, copyright Paweł Kuna.
- Android runtime icons are supplied by [IconKit Tabler Outline 0.1.0](https://central.sonatype.com/artifact/io.github.jinghu-moon/iconkit-tabler-outline/0.1.0), which bundles the Tabler v3.55.0 MIT notice. Earlier Android SVGs are archived with their [license](android/design/tabler/LICENSE) and [source hashes](android/design/tabler/provenance.json).
- The Android `sayin-broom.svg` and `sayin-text-send.svg` are SayIn icons distributed under the root [MIT license](LICENSE).
- HTML prototype icons: [license](docs/demos/Tabler-LICENSE), [source hashes](docs/demos/sayin-desktop.assets.json).
- Desktop attribution: [license](desktop/assets/LICENSE.tabler). Runtime component icons are provided by Yue.

## Lobe Icons

Android settings use [IconKit Lobe Icons 0.1.0](https://central.sonatype.com/artifact/io.github.jinghu-moon/iconkit-lobe-icons/0.1.0) for service provider logos, model source logos, and model watermarks. The artifact includes the [Lobe Icons](https://github.com/lobehub/lobe-icons) MIT license and trademark notice.

## Gradle Wrapper

The wrapper scripts and JAR in `android/` originate from Gradle and retain the Apache License 2.0. See [license](licenses/Apache-2.0.txt), the copyright notices in `android/gradlew` and `android/gradlew.bat`, and <https://github.com/gradle/gradle>.

## Local translation

llama.cpp / ggml is pinned to `32bdc3a89e6528d3e419024c833c5dabf32c7541` under MIT. The Hy-MT3 and Index-Translate weights are licensed under Apache-2.0 at the revisions in `android/translation-artifacts.json`. Verification APKs bundle the pinned Hy-MT3 1.8B weights. Full license texts and runtime notices are in the generated Android assets. [Translation notices](docs/licenses/translation/THIRD-PARTY-NOTICES.txt)

## Local punctuation

The bundled `android/app/src/main/assets/punctuation/punc-l1.int8.onnx` and `vocab.txt` are derived from MiniRBT-H256 (<https://huggingface.co/hfl/minirbt-h256>), distilled from FireRedPunc (<https://huggingface.co/FireRedTeam/FireRedPunc>) on KdConv text, all under the Apache License 2.0, plus CC0-1.0 Common Voice sentence text; see the [license](android/app/src/main/assets/punctuation/LICENSE) and [model notes](android/app/src/main/assets/punctuation/README.md). The JNI binding compiles against the ONNX Runtime C API header (MIT, [license](android/app/src/main/cpp/onnxruntime/LICENSE)) and uses the `libonnxruntime.so` shipped in the sherpa-onnx AAR.

## Build dependencies

Rust and Android dependencies, including Yue/GPUI, Miuix, AndroidX, Kotlin, OkHttp, ZXing and the shared Rust pairing dependencies, retain their respective licenses. Versions and sources are recorded in `desktop/Cargo.lock`, `desktop/yue-source.json` and `android/gradle/libs.versions.toml`. Dependency source code and locally cloned reference projects are not redistributed in this repository. Distribution of compiled applications requires retaining the notices applicable to their bundled dependencies.
