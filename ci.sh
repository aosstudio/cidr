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
        # Studio consumes CIDR. Use the current Nightly only as the compilation environment.
        archive=$cache/aosstudio-x86_64-linux-gnu.tar.zst
        curl --disable --fail --silent --show-error --location --proto '=https' --proto-redir '=https' --retry 3 \
            https://github.com/aosstudio/studio/releases/download/latest/aosstudio-x86_64-linux-gnu.tar.zst -o "$archive"
        tar --zstd -xf "$archive" -C "$cache"
        JAVA_HOME="$studio/jbr" bash build.sh "$studio"
        ;;
    test)
        export JAVA_HOME="$studio/jbr"
        bash test.sh "$studio"
        llvm=https://github.com/aosstudio/llvm-toolchain/releases/download/v23.1.6-1
        clang=$(fetch "$llvm/aosstudio-clang-tools-23.1.6-x86_64-linux-gnu.tar.gz" \
            82dac2564c7117abc1deb61e509c656dc6d78bc22a5b0ccaec84bd9ebefad588)
        lldb=$(fetch "$llvm/aosstudio-lldb-23.1.6-x86_64-linux-gnu.tar.gz" \
            bec9cf9b404118d09e527d97a5b614e1d05c95fd07dbab43367dea2334f0e5d7)
        declare -A servers=(
            [arm64-v8a]=41aee4bb1137b463a9fae9e2731f2f06e585dab955d39187d33017cedea50799
            [armeabi-v7a]=6995807cf10c04cb2263b3f5bf303d0214d3c9d6fc7067ccfa8bbabcabd2e356
            [x86]=614f13ef016307209575269d2836063fe8605bfe00cd6554b9e7d0032e15c56d
            [x86_64]=28e0f05cbc641895ac9a7f9c97db20fae7488f5bef665bf813394de1a4c893cc
        )
        for abi in "${!servers[@]}"; do
            server=$(fetch "$llvm/aosstudio-lldb-server-23.1.6-android-$abi.tar.gz" "${servers[$abi]}")
            mkdir -p "$cache/servers/$abi"
            tar -xzf "$server" -C "$cache/servers/$abi"
        done
        ndk=$(fetch https://github.com/aosstudio/ndk/releases/download/v28.2.13676358-1/aosstudio-ndk-28.2.13676358-x86_64-linux-gnu.zip \
            f4b1e3ff4e22dc49e1b139a7399ffaf4e6b5a3b22deb490828eb30a47e210d67)
        mkdir -p "$cache"/{clang,lldb}
        tar -xzf "$clang" -C "$cache/clang"
        tar -xzf "$lldb" -C "$cache/lldb"
        unzip -qo "$ndk" -d "$cache"
        # LLDB's postmortem fixture exercises a real DAP attach without a live device.
        fixture=https://raw.githubusercontent.com/llvm/llvm-project/5b10d2d74929eae78912771222c9855af97496f4/lldb/test/API/functionalities/postmortem/elf-core
        core=$(fetch "$fixture/linux-x86_64.core" 37b8a97d25bf3e1faf7b4ec463f4c68abe65bfb56239fafc6410022a6e44144b)
        program=$(fetch "$fixture/linux-x86_64.out" a7d57f9b9fe0c13fe74abe375855ee567ef97b98f7870e450009e971be664480)
        bash test/integration.sh "$studio" "$cache/clang" "$cache/lldb" "$cache/servers" "$cache/ndk-28.2.13676358" "$program" "$core"
        ;;
    *)
        echo "Usage: $0 {format|lint|build|test}" >&2
        exit 2
        ;;
esac
