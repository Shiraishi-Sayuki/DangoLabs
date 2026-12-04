# Reproducible builds

Use the pinned Gradle wrapper, Android Gradle Plugin, Kotlin, Compose BOM, Rust toolchain and locked Cargo dependencies. Android builds require API 35 and an NDK with the 26 platform. Set `SOURCE_DATE_EPOCH` to the source commit timestamp and build twice in clean checkouts:

```sh
export SOURCE_DATE_EPOCH="$(git log -1 --pretty=%ct)"
./gradlew clean assembleRelease -PreleaseRust --no-build-cache
python3 scripts/reproducible_apk.py app/build/outputs/apk/release/app-release-unsigned.apk normalized.apk
sha256sum normalized.apk
```

APK signatures include a signed digest but ZIP entry timestamps can vary with the Android build tools. For byte-for-byte comparison use unsigned release APKs and normalize ZIP timestamps with `scripts/reproducible_apk.py`. Do not commit signing keys. Dependency checksums are locked by Gradle and Cargo; Android SDK/NDK packages must have identical versions on both builders.
