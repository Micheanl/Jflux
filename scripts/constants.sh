#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"
unset DISPLAY WAYLAND_DISPLAY JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS CLASSPATH
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
jdk=("$JAVA_HOME/bin/java" -Djava.awt.headless=true -Xverify:all)
cli=("${jdk[@]}" -jar cli/build/libs/cli.jar)
javac=("$JAVA_HOME/bin/javac" -J-Djava.awt.headless=true -proc:none -Xlint:-options)
sources=examples/src/constants/java
patches=examples/src/constantpatch/java/io/jflux/examples
check=io.jflux.examples.ConstantCheck
agent=agent/build/libs/agent.jar

check_loading_contexts() {
    local batch="-javaagent:$agent=batch=$dir/binary.zip"
    local cp="$dir/check:$dir/caller"
    mkdir -p "$dir/module" "$dir/caller"
    cp -R "$dir/binary/client" "$dir/caller/"
    cp -R "$dir/binary/vendor" "$dir/module/"
    echo 'module settings { exports vendor; }' >"$dir/module-info.java"
    "${javac[@]}" --patch-module "settings=$dir/module" -d "$dir/module" "$dir/module-info.java"
    "${jdk[@]}" "$batch" --module-path "$dir/module" --add-modules settings -cp "$cp" "$check" original binary
    "$JAVA_HOME/bin/jar" -J-Djava.awt.headless=true cf "$dir/owner.jar" -C "$dir/binary" vendor
    "${jdk[@]}" "$batch" -cp "$cp:$dir/owner.jar" "$check" patched binary
    "$JAVA_HOME/bin/keytool" -J-Djava.awt.headless=true -genkeypair -keyalg EC -alias sample -validity 1 \
        -keystore "$dir/test.p12" -storepass changeit -dname CN=JFluxTest
    "$JAVA_HOME/bin/jarsigner" -J-Djava.awt.headless=true -keystore "$dir/test.p12" -storepass changeit \
        "$dir/owner.jar" sample
    "${jdk[@]}" "$batch" -cp "$cp:$dir/owner.jar" "$check" original binary
}

if (($# == 0)); then
    set -- 25
fi
for version in "$@"; do
    case "$version" in
    8 | 17 | 21 | 25) ;;
    *)
        echo "Unknown release $version" >&2; exit 2
        ;;
    esac
    key="JAVA_HOME_${version}_X64"
    home=${!key:-}
    if [[ $version == 25 ]]; then home=$JAVA_HOME; fi
    [[ -x "$home/bin/java" ]] && grep -Eq "^JAVA_VERSION=\"(1\\.)?$version([.+_-]|\")" "$home/release" || exit 2
    runtime=("$home/bin/java" -Djava.awt.headless=true -Xverify:all)
    for debug in -g -g:none; do
        dir=$(mktemp -d "$temp/$version.XXXX")
        echo "Java $version $debug"
        "${javac[@]}" --release "$version" "$debug" -d "$dir/source" "$sources"/{vendor,client}/*.java
        "${javac[@]}" --release "$version" "$debug" -d "$dir/check" -cp "$dir/source" \
            examples/src/compatibility/java/io/jflux/examples/ConstantCheck.java
        "${javac[@]}" -cp "api/build/libs/api.jar:$dir/source" -d "$dir/patch" "$patches"/*.java
        mkdir -p "$dir/binary/vendor"
        cp "$dir/source/vendor/Limits.class" "$dir/binary/vendor/"
        cp -R "$dir/source/client" "$dir/binary/"
        for mode in binary source; do
            original="$dir/$mode"
            rule=BinaryLimits
            extra=()
            if [[ $mode == source ]]; then
                extra=(--sources "$sources")
                rule=NewLimits
            fi
            patch="$dir/patch/io/jflux/examples/$rule.class"
            expected=$("${cli[@]}" hash "$original")
            "${cli[@]}" apply "$original" "$patch" "$dir/$mode-out" --expect "$expected" "${extra[@]}"
            "${runtime[@]}" -cp "$dir/check:$original" "$check" original "$mode"
            "${runtime[@]}" -cp "$dir/check:$dir/$mode-out" "$check" patched "$mode"
            "${cli[@]}" bundle "$original" "$patch" "$dir/$mode.zip" --expect "$expected" "${extra[@]}"
            "${jdk[@]}" "-javaagent:$agent=batch=$dir/$mode.zip" -cp "$dir/check:$original" "$check" patched "$mode"
        done
        "${javac[@]}" --release "$version" -g:source -cp "$dir/binary" -d "$dir/stale" "$sources/client/Route.java"
        "${jdk[@]}" "-javaagent:$agent=batch=$dir/binary.zip" -cp "$dir/check:$dir/stale:$dir/binary" \
            "$check" original binary 2>"$dir/stale.log"
        grep -q "JFlux skipped the batch" "$dir/stale.log"
        if [[ $version == 25 && $debug == -g:none ]]; then check_loading_contexts; fi
    done
done
