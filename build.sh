#!/usr/bin/env bash
set -euo pipefail
studio=$(realpath "${1:?Expected AOSStudio home}")
cd "$(dirname "$0")"
jdk=${JAVA_HOME:-$studio/jbr}
mkdir -p out
work=$(mktemp -d "$PWD/out/build.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
jars=("$studio"/lib/*.jar "$studio"/plugins/android/lib/*.jar
      "$studio/plugins/gradle-plugin/lib/intellij.gradle.jar"
      "$studio/plugins/gradle-dsl/lib/gradle-dsl.jar"
      "$studio/plugins/java/lib/intellij.java.psi.jar" "$studio/plugins/java/lib/intellij.java.frontback.psi.jar" "$studio/plugins/java/lib/modules/intellij.java.indexing.jar"
      "$studio/plugins/Kotlin/lib/kotlinc.kotlin-compiler-common.jar"
      "$studio/plugins/java/lib/modules/intellij.java.debugger.jar")
classpath=$(IFS=:; echo "${jars[*]}")
JAVA_HOME="$jdk" bash "$studio/plugins/Kotlin/kotlinc/bin/kotlinc" \
    -J-Djava.io.tmpdir="$work" -jvm-target 25 -Werror -no-reflect -classpath "$classpath" -d "$work/classes" src
"$jdk/bin/jar" --create --file "$work/android-ndk.jar" --date=1980-01-01T00:00:02Z \
    -C "$work/classes" . -C resources . -C . LICENSE
mv "$work/android-ndk.jar" out/android-ndk.jar
