# Third-party notices

SayIn's own source code and documentation are licensed under the root [MIT license](LICENSE). Third-party code and assets retain their original licenses; the root license does not replace them.

## Tabler Icons

- Upstream: <https://github.com/tabler/tabler-icons>, v3.51.0.
- License: MIT, copyright Paweł Kuna.
- Android SVGs and generated vectors: [license](android/design/tabler/LICENSE), [source hashes](android/design/tabler/provenance.json).
- The Android `sayin-broom.svg` and `sayin-text-send.svg` are SayIn icons distributed under the root [MIT license](LICENSE).
- HTML prototype icons: [license](docs/demos/Tabler-LICENSE), [source hashes](docs/demos/voicelink-desktop.assets.json).
- Desktop attribution: [license](desktop/assets/LICENSE.tabler). Runtime component icons are provided by Yue.

## Lobe Icons

The Doubao, Qwen, Hunyuan, Tencent Cloud, Meta, Sub2API, New API, Mistral, Gemini, Kimi, Z.ai, and Bilibili Index brand marks in Android settings use artwork from <https://github.com/lobehub/lobe-icons>. [MIT license and copyright](android/app/src/main/assets/licenses/lobe-icons/LICENSE.txt).

## Gradle Wrapper

The wrapper scripts and JAR in `android/` originate from Gradle and retain the Apache License 2.0. See [license](licenses/Apache-2.0.txt), the copyright notices in `android/gradlew` and `android/gradlew.bat`, and <https://github.com/gradle/gradle>.

## Local translation

llama.cpp / ggml is pinned to `32bdc3a89e6528d3e419024c833c5dabf32c7541` under MIT. The Hy-MT3 and Index-Translate weights are licensed under Apache-2.0 at the revisions in `android/translation-artifacts.json`. Verification APKs bundle the pinned Hy-MT3 1.8B weights. Full license texts and runtime notices are in the generated Android assets. [Translation notices](docs/licenses/translation/THIRD-PARTY-NOTICES.txt)

## Build dependencies

Rust and Android dependencies, including Yue/GPUI, Miuix, AndroidX, Kotlin, OkHttp, ZXing and the shared Rust pairing dependencies, retain their respective licenses. Versions and sources are recorded in `desktop/Cargo.lock`, `desktop/yue-source.json` and `android/gradle/libs.versions.toml`. Dependency source code and locally cloned reference projects are not redistributed in this repository. Distribution of compiled applications requires retaining the notices applicable to their bundled dependencies.
