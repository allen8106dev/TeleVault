#!/usr/bin/env bash
set -euo pipefail

# Reproducible companion to TDLib's official example/android CMake build.
# Usage from WSL: bash scripts/build-tdlib-android-wsl.sh /mnt/c/Users/<you>/AppData/Local/Android/Sdk

readonly TD_COMMIT=ea3f69ce11aef458bfbb09869b809ede4447486f
readonly TD_VERSION=1.8.69
readonly NDK_VERSION=27.0.12077973
readonly NDK_ARCHIVE=android-ndk-r27-linux.zip
readonly NDK_SHA1=5e5cd517bdb98d7e0faf2c494a3041291e71bdcc
readonly CMAKE_ARCHIVE=cmake-3.22.1-linux.zip
readonly CMAKE_SHA256=9196644852a978012caf7a4067ba1898debf6cc204c3341562771e31080d6869
readonly OPENSSL_ARCHIVE=openssl-3.5.9.tar.gz
readonly OPENSSL_SHA256=603f5602e2eef00d77fbd429d34dcd5822bb301757a1bc9cdb24c670f1eb859a
readonly JOBS=${JOBS:-4}

project_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd -P)"
sdk_source="${1:?Pass the existing Android SDK path in WSL format}"
sdk_source="$(cd "$sdk_source" && pwd -P)"
cache="$project_root/.local-tools/native/downloads"
logs="$project_root/.local-tools/native/logs"
mkdir -p "$cache" "$logs"
build_dir="$(mktemp -d /tmp/televault-tdlib.XXXXXX)"
log_file="$logs/build-${TD_VERSION}-$(date -u +%Y%m%dT%H%M%SZ).log"
exec > >(tee -a "$log_file") 2>&1

cleanup() {
  case "$build_dir" in
    /tmp/televault-tdlib.*) rm -rf -- "$build_dir" ;;
    *) echo "Refusing to remove unexpected temporary path: $build_dir" >&2; exit 1 ;;
  esac
}
trap cleanup EXIT

download() {
  local url="$1" destination="$2"
  if [[ ! -s "$destination" ]]; then
    curl --fail --location --retry 3 --continue-at - --output "$destination" "$url"
  fi
}

check_sha1() { echo "$1  $2" | sha1sum --check --status; }
check_sha256() { echo "$1  $2" | sha256sum --check --status; }

for tool in git cmake curl gperf java javac jar javadoc make ninja perl php python3 sha1sum sha256sum tar unzip; do
  command -v "$tool" >/dev/null || { echo "Missing required build tool: $tool" >&2; exit 1; }
done
perl -MExtUtils::MakeMaker -MLocale::Maketext::Simple -MPod::Usage -e ''

download "https://dl.google.com/android/repository/$NDK_ARCHIVE" "$cache/$NDK_ARCHIVE"
check_sha1 "$NDK_SHA1" "$cache/$NDK_ARCHIVE" || { echo 'Google NDK SHA-1 mismatch' >&2; exit 1; }
download "https://dl.google.com/android/repository/$CMAKE_ARCHIVE" "$cache/$CMAKE_ARCHIVE"
check_sha256 "$CMAKE_SHA256" "$cache/$CMAKE_ARCHIVE" || { echo 'Google CMake SHA-256 mismatch' >&2; exit 1; }
download "https://github.com/openssl/openssl/releases/download/openssl-3.5.9/$OPENSSL_ARCHIVE" "$cache/$OPENSSL_ARCHIVE"
check_sha256 "$OPENSSL_SHA256" "$cache/$OPENSSL_ARCHIVE" || { echo 'OpenSSL release SHA-256 mismatch' >&2; exit 1; }

mkdir -p "$build_dir/sdk/ndk" "$build_dir/sdk/cmake/3.22.1" "$build_dir/openssl-source"
unzip -q "$cache/$NDK_ARCHIVE" -d "$build_dir/sdk/ndk"
mv "$build_dir/sdk/ndk/android-ndk-r27" "$build_dir/sdk/ndk/$NDK_VERSION"
unzip -q "$cache/$CMAKE_ARCHIVE" -d "$build_dir/sdk/cmake/3.22.1"
if [[ -d "$build_dir/sdk/cmake/3.22.1/cmake/3.22.1" ]]; then
  mv "$build_dir/sdk/cmake/3.22.1/cmake/3.22.1"/* "$build_dir/sdk/cmake/3.22.1/"
  rmdir "$build_dir/sdk/cmake/3.22.1/cmake/3.22.1"
  rmdir "$build_dir/sdk/cmake/3.22.1/cmake"
fi
test -x "$build_dir/sdk/cmake/3.22.1/bin/cmake"
ln -s "$sdk_source/platforms" "$build_dir/sdk/platforms"

git clone --filter=blob:none --no-checkout https://github.com/tdlib/td.git "$build_dir/td"
git -C "$build_dir/td" checkout --detach "$TD_COMMIT"
[[ "$(git -C "$build_dir/td" rev-parse HEAD)" == "$TD_COMMIT" ]]
grep -Fq "project(TDLib VERSION $TD_VERSION" "$build_dir/td/CMakeLists.txt"

tar -xzf "$cache/$OPENSSL_ARCHIVE" -C "$build_dir/openssl-source"
openssl_source="$build_dir/openssl-source/openssl-3.5.9"
test -x "$openssl_source/Configure"

ndk_root="$build_dir/sdk/ndk/$NDK_VERSION"
export ANDROID_NDK_ROOT="$ndk_root"
export ANDROID_NDK_HOME="$ndk_root"
export PATH="$ndk_root/toolchains/llvm/prebuilt/linux-x86_64/bin:$build_dir/sdk/cmake/3.22.1/bin:$PATH"
clang --version | head -n 1
openssl_install="$build_dir/openssl"

# Follow TDLib's official build-openssl.sh targets with a verified OpenSSL LTS source archive.
for abi in arm64-v8a x86_64; do
  case "$abi" in
    arm64-v8a) openssl_target=android-arm64 ;;
    x86_64) openssl_target=android-x86_64 ;;
  esac
  (
    cd "$openssl_source"
    if [[ "$abi" == x86_64 ]]; then
      LDFLAGS=-Wl,-z,max-page-size=16384 ./Configure "$openssl_target" no-shared -U__ANDROID_API__ -D__ANDROID_API__=26
    else
      ./Configure "$openssl_target" no-shared -U__ANDROID_API__ -D__ANDROID_API__=26
    fi
    sed -i.bak 's/-O3/-O3 -ffunction-sections -fdata-sections/g' Makefile
    make depend -s
    make -j"$JOBS" -s
    mkdir -p "$openssl_install/$abi/lib"
    cp libcrypto.a libssl.a "$openssl_install/$abi/lib/"
    cp -a include "$openssl_install/$abi/"
    make distclean
  )
done

android_example="$build_dir/td/example/android"
jsonjava_option=-DTD_ANDROID_JSON_JAVA=ON
cmake -S "$android_example" -B "$android_example/build-native-JSONJava" "$jsonjava_option" -DTD_GENERATE_SOURCE_FILES=ON
cmake --build "$android_example/build-native-JSONJava" --parallel "$JOBS"

for abi in arm64-v8a x86_64; do
  native_build="$android_example/build-26-$abi-JSONJava"
  cmake -S "$android_example" -B "$native_build" \
    -DCMAKE_TOOLCHAIN_FILE="$ndk_root/build/cmake/android.toolchain.cmake" \
    -DOPENSSL_ROOT_DIR="$openssl_install/$abi" \
    -DCMAKE_BUILD_TYPE=RelWithDebInfo -GNinja \
    -DANDROID_ABI="$abi" -DANDROID_STL=c++_static -DANDROID_PLATFORM=android-26 \
    -DTD_ENABLE_PCH:BOOL=ON "$jsonjava_option" \
    -DCMAKE_SHARED_LINKER_FLAGS=-Wl,-z,max-page-size=16384
  cmake --build "$native_build" --target tdjni --parallel "$JOBS"
  library="$(find "$native_build" -type f -name libtdjsonjava.so -print -quit)"
  test -s "$library"
  destination="$project_root/app/src/main/jniLibs/$abi/libtdjsonjava.so"
  mkdir -p "$(dirname "$destination")"
  install -m 0644 "$library" "$destination"
  readelf="$ndk_root/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
  "$readelf" -l "$destination" > "$build_dir/$abi-program-headers.txt"
  grep -q '0x4000' "$build_dir/$abi-program-headers.txt" || { echo "$abi library is not 16 KB page aligned" >&2; exit 1; }
  "$readelf" -d "$destination" | tee "$logs/$abi-dynamic-dependencies.txt"
  "$readelf" -h "$destination" | grep -E 'Class:|Machine:'
  sha256sum "$destination"
done

printf 'TDLib version: %s\nTDLib commit: %s\nNDK: %s\nOpenSSL: 3.5.9 (static)\nInterface: JSONJava\nAPI: 26\nABIs: arm64-v8a x86_64\n' "$TD_VERSION" "$TD_COMMIT" "$NDK_VERSION" > "$logs/native-build-receipt.txt"
sha256sum "$project_root"/app/src/main/jniLibs/*/libtdjsonjava.so >> "$logs/native-build-receipt.txt"
echo "Native libraries installed and inspected. Build log: $log_file"
