#!/usr/bin/env bash
set -euo pipefail
studio=$(realpath "${1:?Expected AOSStudio home}")
tools=$(realpath "${2:?Expected extracted clang-tools package}")
lldb=$(realpath "${3:?Expected extracted LLDB host package}")
servers=$(realpath "${4:?Expected Android LLDB server packages by ABI}")
ndk=$(realpath "${5:?Expected AOSStudio NDK root}")
program=$(realpath "${6:?Expected LLDB test executable}")
core=$(realpath "${7:?Expected matching core dump}")
shift 7
cd "$(dirname "$0")/.."
jdk=${JAVA_HOME:-$studio/jbr}
bin=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
work=$(mktemp -d "$PWD/out/verify.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
export TMPDIR=$work
plugin=$work/ide/plugins/android-ndk
debugger=$plugin/resources/lldb
mkdir -p "$plugin/lib" "$debugger/android" "$work/classes"
cp "$studio/build.txt" "$work/ide/"
cp out/android-ndk.jar "$plugin/lib/"
cp -a "$tools" "$plugin/clang"
cp -a "$lldb/." "$debugger/"
cp -a "$servers/." "$debugger/android/"
install -m 755 "$bin/llvm-symbolizer" "$debugger/bin/"
install -m 644 "$ndk/licenses/llvm.txt" "$debugger/share/licenses/llvm-symbolizer.txt"
"$plugin/clang/bin/clangd" --version
"$debugger/bin/lldb-dap" --version

# Give every ABI the same library name. Only the requested ABI's directory should be searched.
targets=(i686-linux-android armv7a-linux-androideabi aarch64-linux-android x86_64-linux-android)
arches=(x86 arm arm64 x86_64)
args=()
debug_cases=()
install=/data/app/~~token==/sample-abc==
for i in "${!targets[@]}"; do
    arch=${arches[i]}
    dir="$work/debug symbols/$arch"
    mkdir -p "$dir"
    name="Java_sample_Native_${arch}"
    "$bin/clang++" --target="${targets[i]}24" -g -fPIC -shared -DENTRY="$name" \
        "-Wl,--build-id=none,-soname,$install/lib/$arch/libsample.so" \
        test/symbols.cpp -o "$dir/libsample.so"
    address=$("$bin/llvm-nm" --defined-only "$dir/libsample.so" | awk -v name="$name" '$3 == name {print $1}')
    [[ $address =~ ^[[:xdigit:]]+$ ]]
    args+=("$arch" "$dir" "$address" "$name")

    # LLDB must resolve the absolute DT_NEEDED path to the matching unstripped library.
    "$bin/llvm-strip" -o "$work/stripped.so" "$dir/libsample.so"
    notes=$("$bin/llvm-readelf" --notes "$dir/libsample.so" "$work/stripped.so")
    [[ $notes != *"Build ID:"* ]]
    "$bin/clang++" --target="${targets[i]}24" -nostdlib -shared -Wl,--no-as-needed "$work/stripped.so" -o "$work/$arch.so"
    debug_cases+=("$arch" "$work/$arch.so" "$dir")
done

jar="$plugin/lib/android-ndk.jar"
jars=("$jar" "$studio"/lib/*.jar "$studio"/plugins/android/lib/*.jar)
classpath=$(IFS=:; echo "${jars[*]}")
JAVA_HOME="$jdk" bash "$studio/plugins/Kotlin/kotlinc/bin/kotlinc" \
    -J-Djava.io.tmpdir="$work" -jvm-target 25 -Werror -no-reflect -classpath "$classpath" -Xfriend-paths="$jar" -d "$work/classes" \
    test/ide/NativeSymbolizerTest.kt test/ide/NativeDebuggerTest.kt test/ide/CppEditsTest.kt
java=("$jdk/bin/java" -Didea.home.path="$work/ide" -Duser.home="$work/home" -Djava.io.tmpdir="$work" -cp "$work/classes:$classpath")
"${java[@]}" org.aosstudio.test.CppEditsTest "$plugin/clang/bin/clangd" "$work/point.cpp"
"$bin/clang++" --target=aarch64-linux-android24 -std=c++17 -Werror=ignored-qualifiers -fsyntax-only "$work/point.cpp"
"${java[@]}" org.aosstudio.test.NativeDebuggerTest "$debugger" "$install" "$program" "$core" "${debug_cases[@]}"
"${java[@]}" org.aosstudio.test.NativeSymbolizerTest "${args[@]}"

# Additional IDE tests can mount this plugin in their isolated Studio installation.
if (( $# )); then
    "$@" "$plugin"
fi
