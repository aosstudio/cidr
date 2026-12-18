#!/usr/bin/env bash
set -euo pipefail
studio=$(realpath "${1:?Expected AOSStudio home}")
cd "$(dirname "$0")"
jdk=${JAVA_HOME:-$studio/jbr}
mkdir -p out
work=$(mktemp -d "$PWD/out/test.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
jars=(out/android-ndk.jar "$studio"/lib/*.jar)
classpath=$(IFS=:; echo "${jars[*]}")
JAVA_HOME="$jdk" bash "$studio/plugins/Kotlin/kotlinc/bin/kotlinc" \
    -J-Djava.io.tmpdir="$work" -jvm-target 25 -Werror -no-reflect -classpath "$classpath" -d "$work" test/*.kt
for test in NativeContracts CompilerProbeTest; do
    "$jdk/bin/java" -cp "$work:$classpath" "org.aosstudio.test.$test"
    echo "$test passed"
done

# Exercise the packaged plugin in the platform's headless editor and a light project.
mkdir -p "$work"/{home,tmp,plugins/android-ndk/lib}
cp out/android-ndk.jar "$work/plugins/android-ndk/lib/"
mapfile -t launch <"$studio/bin/aosstudio-jvm-args.txt"
mapfile -t boot <"$studio/bin/aosstudio-boot-jars.txt"
boot_classpath=$(IFS=:; echo "${boot[*]/#/$studio/lib/}")
# An installed CIDR would take precedence over the JAR under test.
plugins=()
for plugin in "$studio"/plugins/*; do
    [[ ${plugin##*/} == android-ndk ]] || plugins+=("$plugin")
done
paths=$(IFS=:; echo "${plugins[*]}")
HOME="$work/home" TMPDIR="$work/tmp" "$jdk/bin/java" "${launch[@]//\$IDE_HOME/$studio}" \
    -Djava.awt.headless=true -Didea.is.unit.test=true -Didea.home.path="$studio" \
    -Duser.home="$work/home" -Djava.io.tmpdir="$work/tmp" -Didea.log.path="$work/log" \
    -Didea.config.path="$work/config" -Didea.system.path="$work/system" -Didea.plugins.path="$work/plugins" \
    -Dplugin.path="$paths" -Didea.load.plugins.id=com.android.tools.ndk,org.jetbrains.plugins.textmate \
    -cp "$work:$boot_classpath:$studio/lib/testFramework.jar" org.junit.runner.JUnitCore \
    org.aosstudio.test.HighlightingTest org.aosstudio.test.CMakeCompletionTest org.aosstudio.test.CMakeSymbolsTest org.aosstudio.test.CMakeEditingTest org.aosstudio.test.JniNavigationTest org.aosstudio.test.JniInspectionTest org.aosstudio.test.CppEditorTest org.aosstudio.test.ClangdUndoTest
