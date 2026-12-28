#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"
unset DISPLAY WAYLAND_DISPLAY JAVA_TOOL_OPTIONS JDK_JAVA_OPTIONS _JAVA_OPTIONS CLASSPATH
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT

verify_method_bodies() {
    local type=$1 root=$2
    local manual=benchmarks/build/classes/java/manual
    "$JAVA_HOME/bin/javap" -J-Djava.awt.headless=true -p -s -c "$manual/vendor/$type.class" |
        sed -E 's/#[0-9]+/#/g' >"$temp/expected"
    "$JAVA_HOME/bin/javap" -J-Djava.awt.headless=true -p -s -c "$root/vendor/$type.class" |
        sed -E 's/#[0-9]+/#/g' >"$temp/generated"
    diff -bu "$temp/expected" "$temp/generated"
    echo "PASS equivalent instructions for $type"
}

verify_method_bodies Combat examples/build/patched
verify_method_bodies Quote benchmarks/build/patchedTypes
verify_method_bodies Batch benchmarks/build/patchedFlow
verify_method_bodies Division benchmarks/build/patchedHandlers
verify_method_bodies Choice benchmarks/build/patchedJoins
verify_method_bodies Ticket benchmarks/build/patchedEdges
verify_method_bodies Defaults examples/build/patchedDefaults
