#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
cache=$PWD/out/ci
studio=$cache/AOSStudio
mkdir -p "$cache"

fetch() {
    local url=$1 sha=$2 file="$cache/${1##*/}"
    if [[ ! -f $file ]]; then
        curl --fail --silent --show-error --location --proto '=https' --retry 3 "$url" -o "$file.part" || return 1
        mv "$file.part" "$file" || return 1
    fi
    echo "$sha  $file" | sha256sum --check --strict >&2 || return 1
    echo "$file"
}

case ${1:-} in
    format|lint)
        if [[ $1 == lint ]]; then
            shellcheck ./*.sh test/*.sh
        fi
        java=${JAVA_HOME:-$studio/jbr}/bin/java
        if [[ ! -x $java ]]; then
            java=$(command -v java)
        fi
        ktfmt=$(fetch https://github.com/Kotlin/ktfmt/releases/download/v0.65.1/ktfmt-0.65.1-with-dependencies.jar \
            97caf2a7f78fe4d129e96b53d6df238d00540c2fc35cb930a86548ebfeb36da1)
        formatter=("$java" -jar "$ktfmt" --google-style --enable-editorconfig)
        if [[ $1 == format ]]; then
            exec "${formatter[@]}" src test
        fi
        "${formatter[@]}" --dry-run --set-exit-if-changed src test
        detekt=$(fetch https://repo.maven.apache.org/maven2/io/gitlab/arturbosch/detekt/detekt-cli/1.23.8/detekt-cli-1.23.8-all.jar \
            3afe89a11120303c73c9bdda3d8fe558dd9070a6937d27819ddc04b275381245)
        "$java" -jar "$detekt" --config detekt.yml --input src,test
        ;;
    build)
        archive=$(fetch https://github.com/aosstudio/studio/releases/download/latest/aosstudio-x86_64-linux-gnu.tar.zst \
            4ff5332e657bfadf04f1b85955d7da1fcd50983e4960edba51f731db5c013b3d)
        tar --zstd -xf "$archive" -C "$cache"
        JAVA_HOME="$studio/jbr" bash build.sh "$studio"
        ;;
    test)
        export JAVA_HOME="$studio/jbr"
        bash test.sh "$studio"
        llvm=https://github.com/aosstudio/llvm-toolchain/releases/download/latest
        clang=$(fetch "$llvm/aosstudio-clang-tools-21.1.8-x86_64-linux-gnu.tar.gz" \
            64084b83dfdd28a9869a4580189f0a658c6eae6f2f466c95a9029eb98bdbf50a)
        lldb=$(fetch "$llvm/aosstudio-lldb-21.1.8-x86_64-linux-gnu.tar.gz" \
            8c1f019ca4a608bee7ad417870a77fbc46e5ed25b1538ff33aa50c828cc4e219)
        declare -A servers=(
            [arm64-v8a]=9ab8c27a21bc3a3c23ed33cb514db50f524b388305f1afa7af0940d5feacf705
            [armeabi-v7a]=ef9992e17f600c5a62192f82649d7c11d7ff6ceb005c64cfd4a1d16e8c1407be
            [x86]=57af1caffa0f42e25141ba8daa8ed02bc7041950e96e9ec997fb7a960dd252eb
            [x86_64]=d41976dc55dfcc0cc22c40c69f6ac96f8f35b1c99e3e768e7e9ae3347e2f88fd
        )
        for abi in "${!servers[@]}"; do
            server=$(fetch "$llvm/aosstudio-lldb-server-21.1.8-android-$abi.tar.gz" "${servers[$abi]}")
            mkdir -p "$cache/servers/$abi"
            tar -xzf "$server" -C "$cache/servers/$abi"
        done
        ndk=$(fetch https://github.com/aosstudio/ndk/releases/download/latest/aosstudio-ndk-28.2.13676358-x86_64-linux-gnu.zip \
            b43589b4d9937fe3b425f585865948fca50ec0248d80080b43919f00de1ca61d)
        mkdir -p "$cache"/{clang,lldb}
        tar -xzf "$clang" -C "$cache/clang"
        tar -xzf "$lldb" -C "$cache/lldb"
        unzip -qo "$ndk" -d "$cache"
        bash test/integration.sh "$studio" "$cache/clang" "$cache/lldb" "$cache/servers" "$cache/ndk-28.2.13676358"
        ;;
    *)
        echo "Usage: $0 {format|lint|build|test}" >&2
        exit 2
        ;;
esac
