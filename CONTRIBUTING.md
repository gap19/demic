# Contributing to Demic

Contributions that improve offline academic PDF layout analysis, typographic legibility on compact mobile screens, accessibility, and code clarity are welcome.

## Core Principles

1. **Strictly Offline Operation**: Pull requests must never introduce network permissions, remote endpoints, telemetry SDKs, or external API dependencies.
2. **Permissive Open-Source Licensing**: All new code is contributed under the MIT License. All third-party dependencies must use permissive open-source licenses compatible with MIT (such as MIT, Apache-2.0, BSD, or SIL OFL-1.1). Do not add GPL or AGPL libraries.
3. **Clean-Room Test Fixtures**: Never commit copyrighted papers, paywalled PDFs, or excerpts from third-party publications to the repository. Automated tests must generate synthetic PDF fixtures programmatically or use original clean-room assets.
4. **Bilingual Parity**: Every user-facing string added to `app/src/main/res/values/strings.xml` (English) must have a matching formal Brazilian Portuguese entry in `app/src/main/res/values-pt-rBR/strings.xml`.

## Running Local Checks

```bash
./gradlew :core-reflow:test :cli-jvm:test :app:testDebugUnitTest
./gradlew :app:assembleDebug
```
