#!/bin/sh
# 正式版构建：com.vantacode + 纯净包，出包后只需分发这一个 APK。
#
# 与测试版的区别只有 -PtestBuild=false：包名、应用名、版本名都跟着切换。
set -e
cd "$(dirname "$0")"

export JAVA_HOME=${JAVA_HOME:-/usr/lib/jvm/java-17-openjdk}
export ANDROID_HOME=${ANDROID_HOME:-/root/android/sdk}

# 本机是 aarch64 容器，Maven 下的 aapt2 是 x86_64，必须换成本机 SDK 里那份。
# 不能写死在 gradle.properties：CI 的 x86_64 runner 上没有该路径，会让构建直接失败。
# AGP 从 project property 读这个键，所以必须用完整的 -Pandroid.aapt2FromMavenOverride。
AAPT2="$ANDROID_HOME/build-tools/35.0.0/aapt2"

sh ./gradlew assembleArmsoloRelease --console=plain \
    -PtestBuild=false \
    ${AAPT2:+-Pandroid.aapt2FromMavenOverride="$AAPT2"} \
    -Dkotlin.compiler.execution.strategy=in-process \
    -Dorg.gradle.jvmargs="-Xmx2560m -XX:MaxMetaspaceSize=768m" \
    --max-workers=2 --no-parallel "$@"

APK=app/build/outputs/apk/armsolo/release/app-armsolo-release.apk
OUT="$(dirname "$0")/../Download/VantaCode-release-$(date +%m%d-%H%M).apk"
mkdir -p "$(dirname "$OUT")"
cp "$APK" "$OUT"
echo "产物: $OUT"
