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
agent=agent/build/libs/agent.jar

cat >"$temp/Main.java" <<'JAVA'
import client.Route;
import java.io.InputStream;
import vendor.Limits;

public final class Main {
    public static void main(String[] args) throws Exception {
        int max = Integer.parseInt(args[0]);
        String unit = args[1];
        if (Limits.class.getField("MAX").getInt(null) != max || Limits.current() != max
                || !unit.equals(Limits.class.getField("UNIT").get(null)) || !unit.equals(Route.unit())
                || Route.limit() != max || Route.choose(true) != max || Route.choose(false) != 7
                || Limits.class.getField("OTHER").getInt(null) != 7 || Route.other() != 7
                || Route.limit(-1) != -1) {
            throw new AssertionError("Unexpected constant, literal or overload");
        }
        try (InputStream in = Main.class.getResourceAsStream("/route.txt")) {
            if (in == null || in.read() != 'R' || in.read() != -1) throw new AssertionError("Lost resource");
        }
        System.out.println("PASS executable JAR " + max + unit);
    }
}
JAVA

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
        echo "Java $version $debug"
        dir=$(mktemp -d "$temp/$version.XXXX")
        "${javac[@]}" --release "$version" "$debug" -d "$dir/classes" "$temp/Main.java" \
            "$sources/vendor/Limits.java" "$sources/client/Route.java"
        printf R >"$dir/classes/route.txt"
        "$JAVA_HOME/bin/jar" -J-Djava.awt.headless=true cfe "$dir/input.jar" Main -C "$dir/classes" .
        "${javac[@]}" -cp "api/build/libs/api.jar:$dir/classes" -d "$dir/rules" "$patches/NewLimits.java"
        rule="$dir/rules/io/jflux/examples/NewLimits.class"
        "${runtime[@]}" -jar "$dir/input.jar" 7 km
        "${cli[@]}" scan "$dir/input.jar" "$rule" >"$dir/scan.txt"
        awk '
            $1 == "?" && (($2 == "MAX" && ($3 == "vendor.Limits#current()I@1" ||
                $3 == "client.Route#limit()I@1" || $3 == "client.Route#choose(Z)I@1")) ||
                ($2 == "UNIT" && $3 == "client.Route#unit()Ljava/lang/String;@1")) {
                sub(/^\?/, "+")
                selected++
            }
            { print }
            END { if (selected != 4) exit 1 }
        ' "$dir/scan.txt" >"$dir/plan.txt"
        "${cli[@]}" apply "$dir/input.jar" "$rule" "$dir/out.jar" --uses "$dir/plan.txt"
        "${runtime[@]}" -jar "$dir/out.jar" 12 mi
        "${cli[@]}" bundle "$dir/input.jar" "$rule" "$dir/batch.zip" --uses "$dir/plan.txt"
        "${jdk[@]}" "-javaagent:$agent=batch=$dir/batch.zip" -jar "$dir/input.jar" 12 mi
    done
done
