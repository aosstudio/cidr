#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
cache=$PWD/out/ci
studio=$cache/AOSStudio
mkdir -p "$cache"

fetch() {
    local url=$1 sha=$2 file="$cache/${1##*/}"
    if [[ ! -f $file ]] || ! printf '%s  %s\n' "$sha" "$file" | sha256sum --check --status; then
        curl --disable --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --retry 3 "$url" -o "$file.part" || return 1
        printf '%s  %s\n' "$sha" "$file.part" | sha256sum --check --strict >&2 || return 1
        mv "$file.part" "$file" || return 1
    fi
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
            81b8ef42520d8ad1bba9b53af85d8040ab9e3849474b2924d30ed1a19f58dd73)
        tar --zstd -xf "$archive" -C "$cache"
        JAVA_HOME="$studio/jbr" bash build.sh "$studio"
        ;;
    test)
        export JAVA_HOME="$studio/jbr"
        bash test.sh "$studio"
        llvm=https://github.com/aosstudio/llvm-toolchain/releases/download/v21.1.8-1
        clang=$(fetch "$llvm/aosstudio-clang-tools-21.1.8-x86_64-linux-gnu.tar.gz" \
            64084b83dfdd28a9869a4580189f0a658c6eae6f2f466c95a9029eb98bdbf50a)
        lldb=$(fetch "$llvm/aosstudio-lldb-21.1.8-x86_64-linux-gnu.tar.gz" \
            8c1f019ca4a608bee7ad417870a77fbc46e5ed25b1538ff33aa50c828cc4e219)
        declare -A servers=(
            [arm64-v8a]=e6d2ecdd440d1312336adaacec3cdb66ac118459e7761fed86a140743d3186a7
            [armeabi-v7a]=24789f2a0c9d3c074b670ed72437f3e44f9e7488dc2aaee884dde8c9cc147e64
            [x86]=3f2d7ea8decf9761503773706c83de9b1ca04b3b2370f4c58869494042546625
            [x86_64]=5829e95b8eb67691d916dc5119bd734fd668b43c1b4d831ab26951adb9daf0dc
        )
        for abi in "${!servers[@]}"; do
            server=$(fetch "$llvm/aosstudio-lldb-server-21.1.8-android-$abi.tar.gz" "${servers[$abi]}")
            mkdir -p "$cache/servers/$abi"
            tar -xzf "$server" -C "$cache/servers/$abi"
        done
        ndk=$(fetch https://github.com/aosstudio/ndk/releases/download/v28.2.13676358-1/aosstudio-ndk-28.2.13676358-x86_64-linux-gnu.zip \
            f4b1e3ff4e22dc49e1b139a7399ffaf4e6b5a3b22deb490828eb30a47e210d67)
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
