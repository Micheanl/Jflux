#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"
unset DISPLAY WAYLAND_DISPLAY JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS CLASSPATH
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
cli=("$JAVA_HOME/bin/java" -Djava.awt.headless=true -Xverify:all -jar cli/build/libs/cli.jar)
rule=examples/build/classes/java/main/io/jflux/examples/Bonus.class
class=vendor/Combat.class
[[ -s "$rule" && -s cli/build/libs/cli.jar ]] || {
    echo 'Run ./gradlew build first' >&2
    exit 1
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
            -d "$dir/original" examples/src/main/java/vendor/Combat.java \
            examples/src/compatibility/java/io/jflux/examples/Check.java
        mv "$dir/original/io" "$dir/check/"
        hash=$("${cli[@]}" hash "$dir/original/$class")
        "${cli[@]}" apply "$dir/original/$class" "$rule" "$dir/patched/$class" --expect "$hash"
        echo "Java $version $debug"
        for mode in original patched; do
            "${runner[@]}" -cp "$dir/check:$dir/$mode" io.jflux.examples.Check "$mode"
        done
    done
done
