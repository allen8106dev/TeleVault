# TDLib native integration

Verified 2026-10-26. TeleVault uses the official TDLib **1.8.69 JSONJava** interface. The Android native libraries have been built from the pinned official source and packaged for `arm64-v8a` physical phones and `x86_64` emulators. The user reports that real Telegram login, uploads, and downloads work. Post-reinstall recovery is still under validation. A later native smoke run on an Android 17 16 KB x86_64 emulator crashed inside `libtdjsonjava.so`; the earlier API 37 x86_64 JNI smoke passed, so the newer emulator result is an open runtime compatibility issue.

## Trust and version matching

The official `tdlib/td` release page/API had no downloadable Android native artifacts. Telegram X publishes native code, but documents it for Telegram X and it has a different JNI interface. No third-party binary was used. We built from the exact source pin instead.

- Source: [official TDLib Android instructions at the pinned commit](https://github.com/tdlib/td/blob/ea3f69ce11aef458bfbb09869b809ede4447486f/example/android/README.md)
- Repository commit: `ea3f69ce11aef458bfbb09869b809ede4447486f`
- TDLib version: `1.8.69`
- Java binding: `example/java/org/drinkless/tdlib/JsonClient.java`; SHA-256 `e92666f288e599d1c55bf5d24774f5e3e890b0999b0629931a7cf627a4323510`
- API schema: `docs/tdlib/td_api.tl`; SHA-256 `d8c530565eb7b908ee7f40580ccc468670ac87b0f6f4a8c141f84e25dcb6a2e9`
- Pinned values and digests: `docs/tdlib/tdlib.properties`; checked by Gradle `verifyTdlibSources` before builds.

The binding loads exactly **`libtdjsonjava.so`** and exposes the `org.drinkless.tdlib.JsonClient` JNI methods. This build enables the official `JSONJava` CMake interface (`TD_JSON_JAVA=1`). It statically links OpenSSL and `c++_static`; the resulting dynamic dependencies are Android system libraries (`libdl`, `libz`, `liblog`, `libm`, and `libc`). `libtdjson.so` and `libtdjni.so` are different interfaces and are not substitutes.

The app checks the native `getOption("version")` and `getOption("commit_hash")` values against the binding/schema pins before setting Telegram authorization parameters. This rejects accidental version/commit mismatches; it does not prove a library's publisher or source. Trust is established here by the pinned source build and recorded hashes.

## Build and artifacts

Repeatable build recipe: [`scripts/build-tdlib-android-wsl.sh`](../scripts/build-tdlib-android-wsl.sh). It checks pinned archive hashes, builds in a disposable WSL directory, uses the official TDLib Android JSONJava CMake configuration, inspects ABI/dependencies/page alignment, and installs only the resulting `libtdjsonjava.so` files. It does not run as part of Gradle builds.

Toolchain pins used:

- Android NDK `27.0.12077973` (Google archive SHA-1 `5e5cd517bdb98d7e0faf2c494a3041291e71bdcc`)
- Android CMake `3.22.1` (archive SHA-256 `9196644852a978012caf7a4067ba1898debf6cc204c3341562771e31080d6869`)
- OpenSSL `3.5.9`, built static per ABI from its official source release (SHA-256 `603f5602e2eef00d77fbd429d34dcd5822bb301757a1bc9cdb24c670f1eb859a`)
- Android API 26, `c++_static`, `arm64-v8a` and `x86_64`; native linker uses `-z max-page-size=16384`.

On Windows with WSL and the Android SDK at its default location, from the project root run:

```powershell
wsl.exe -d Ubuntu -- bash scripts/build-tdlib-android-wsl.sh /mnt/c/Users/allen/AppData/Local/Android/Sdk
```

WSL needs Bash, Git, C/C++ build tools, CMake, Ninja, gperf, PHP CLI, a JDK, unzip, and CA certificates. The pinned script downloads and verifies its NDK, CMake, OpenSSL sources; the SDK and the distribution's compiler/build packages are supplied by the host. The script logs its build and writes a local receipt under ignored `.local-tools/native/logs/`. Re-run the APK build afterward. Native `.so` files are intentionally Git-ignored and must be present locally for packaging.

Built and inspected artifacts (SHA-256):

| ABI | APK path | SHA-256 |
| --- | --- | --- |
| `arm64-v8a` | `lib/arm64-v8a/libtdjsonjava.so` | `dc36c839fba7b933805c6d17120db79a71e86e7189035d67d8286f83e93b21e0` |
| `x86_64` | `lib/x86_64/libtdjsonjava.so` | `d8018ec174abff6f3eceffe85fe4891fe96617f32935b6dfd8e10eff5903f455` |

Both are ELF64 for the expected ABI, have SONAME `libtdjsonjava.so`, depend only on Android system libraries, and passed the 16 KB segment alignment check. Both debug and unsigned release APKs were inspected and contained both ABI libraries. Android's native packaging logged that it could not strip these libraries and packaged them as built; this did not fail the build.

## Runtime and account verification

`app/src/androidTest/java/com/allen/televault/TdlibNativeSmokeTest.kt` exercises native loading, checks the reported TDLib version/commit, and creates/closes a JSONJava client without a Telegram account. It passed on the isolated Android API 37 x86_64 emulator: the library loaded and the test reported no `UnsatisfiedLinkError` or JNI compatibility error. The full instrumented suite passed **8/8 tests**. This validates the x86_64 runtime path; the `arm64-v8a` library was verified by ELF inspection and APK packaging, but has not yet been exercised on an ARM device.

To configure local credentials without sharing them:

1. Create an app at [my.telegram.org/apps](https://my.telegram.org/apps) and obtain its API ID and API hash.
2. Copy `telegram.properties.example` to `telegram.properties` in the project root (the latter is Git-ignored).
3. Set `TELEGRAM_API_ID` and `TELEGRAM_API_HASH` in that file, or set environment variables with those names. Do not paste either value into chat or commit the local file.
4. Rebuild/reinstall. The API values are compiled into the app as Telegram requires, so share APKs thoughtfully.

The user reports that login, upload, and download have succeeded. To validate recovery, use the same existing account, select the discovered private destination, confirm index reconstruction, and compare a downloaded test file's SHA-256 after clearing app data or reinstalling. This end-to-end reinstall check has not been completed. Do not test destructive operations against unrelated conversations or delete any user content.

Official Android 16 KB page-size guidance: https://developer.android.com/guide/practices/page-sizes.
