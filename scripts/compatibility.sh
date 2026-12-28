#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"
unset DISPLAY WAYLAND_DISPLAY JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS CLASSPATH
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
cli=("$JAVA_HOME/bin/java" -Djava.awt.headless=true -Xverify:all -jar cli/build/libs/cli.jar)
rules=examples/build/classes/java/main/io/jflux/examples
checks=examples/src/compatibility/java/io/jflux/examples
[[ -s "$rules/JoinPatch.class" && -s "$rules/Bonus.class" && -s "$rules/Typed.class" && -s "$rules/FlowPatch.class" &&
    -s "$rules/HandlerPatch.class" && -s "$rules/EdgePatch.class" && -s "$rules/DefaultsPatch.class" &&
    -s cli/build/libs/cli.jar ]] || {
        echo 'Run ./gradlew build first' >&2
        exit 1
    }

patch_class() {
    local dir=$1 class="vendor/$2.class" rule="$rules/$3.class" hash
    hash=$("${cli[@]}" hash "$dir/original/$class")
    "${cli[@]}" apply "$dir/original/$class" "$rule" "$dir/patched/$class" --expect "$hash"
}

if (($# == 0)); then
    set -- 25
fi
for version in "$@"; do
    case "$version" in
    8 | 17 | 21 | 25) ;;
    *)
        echo "Unsupported target: $version" >&2; exit 2
        ;;
    esac
    env_name="JAVA_HOME_${version}_X64"
    home=${!env_name:-}
    if [[ $version == 25 ]]; then home=$JAVA_HOME; fi
    [[ -x "$home/bin/java" && -f "$home/release" ]] || {
        echo "Set $env_name to a Java $version runtime" >&2
        exit 2
    }
    grep -Eq "^JAVA_VERSION=\"(1\\.)?$version([.+_-]|\")" "$home/release"
    runner=("$home/bin/java" -Djava.awt.headless=true -Xverify:all)
    for debug in -g -g:none; do
        dir=$(mktemp -d "$temp/$version.XXXXXX")
        mkdir -p "$dir/patched/vendor" "$dir/check"
        "$JAVA_HOME/bin/javac" -J-Djava.awt.headless=true -proc:none --release "$version" "$debug" \
            -d "$dir/original" examples/src/main/java/vendor/{Combat,Types,Flow,Handlers,Joins,Edges,Defaults}.java \
            "$checks"/{Check,TypeCheck,FlowCheck,HandlerCheck,JoinCheck,EdgeCheck,DefaultsCheck}.java
        mv "$dir/original/io" "$dir/check/"
        cp "$dir/original/vendor/EdgeBase.class" "$dir/patched/vendor/"
        patch_class "$dir" Combat Bonus
        patch_class "$dir" Types Typed
        patch_class "$dir" Flow FlowPatch
        patch_class "$dir" Handlers HandlerPatch
        patch_class "$dir" Joins JoinPatch
        patch_class "$dir" Edges EdgePatch
        patch_class "$dir" Defaults DefaultsPatch
        echo "Java $version $debug"
        for mode in original patched; do
            "${runner[@]}" -cp "$dir/check:$dir/$mode" io.jflux.examples.Check "$mode"
            "${runner[@]}" -cp "$dir/check:$dir/$mode" io.jflux.examples.TypeCheck "$mode"
            "${runner[@]}" -cp "$dir/check:$dir/$mode" io.jflux.examples.FlowCheck "$mode"
            "${runner[@]}" -cp "$dir/check:$dir/$mode" io.jflux.examples.HandlerCheck "$mode"
            "${runner[@]}" -cp "$dir/check:$dir/$mode" io.jflux.examples.JoinCheck "$mode"
            "${runner[@]}" -cp "$dir/check:$dir/$mode" io.jflux.examples.EdgeCheck "$mode"
            "${runner[@]}" -cp "$dir/check:$dir/$mode" io.jflux.examples.DefaultsCheck "$mode"
        done
    done
done
