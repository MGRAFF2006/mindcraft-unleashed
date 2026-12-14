#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")"

usage() {
    cat <<'EOF'
Usage: ./build.sh [versions...|all] [options]

Versions: any file under gradle/versions/*.properties, a compat group (26.1, 26.2, ...),
or "all" for one build per compat group. Defaults to mc= from gradle.properties.

Options:
  -l, --loader <fabric|neoforge>  build only that loader's jar (default: both + scripting)
  -t, --test                      run unit tests (skipped by default)
  -c, --check                     compile-check :common only
      --no-dist                   skip package zip output in build/dist/
      --clean                     clean before the first build
  -f, --force                     build even if Minecraft appears to be running
  -k, --keep-going                continue to the next version if one fails
      (default)                   bump patch version (1.2.0 -> 1.2.1)
      --minor                     bump minor version (1.2.3 -> 1.3.0)
      --major                     bump major version with terminal confirmation (1.2.3 -> 2.0.0)
      --no-bump                   keep mod_version unchanged and do not update the build log
  -h, --help                      show this help
Anything after "--" is passed straight to Gradle.
EOF
}

die() {
    echo "build.sh: $*" >&2
    exit 1
}

prop() {
    sed -n "s/^$2=//p" "$1" | head -n1
}

mapfile -t ALL_VERSIONS < <(ls gradle/versions/*.properties | xargs -n1 basename | sed 's/\.properties$//' | sort -V)
DEFAULT_MC=$(prop gradle.properties mc)

versions=()
loader=""
test=0
check=0
dist=1
clean=0
force=0
keep_going=0
bump=patch
extra=()
while (($#)); do
    case "$1" in
        -l|--loader) loader=${2:-}; shift ;;
        -t|--test) test=1 ;;
        -c|--check) check=1 ;;
        -d|--dist) dist=1 ;;
        --no-dist) dist=0 ;;
        --clean) clean=1 ;;
        -f|--force) force=1 ;;
        -k|--keep-going) keep_going=1 ;;
        --patch) bump=patch ;;
        --minor) bump=minor ;;
        --major) bump=major ;;
        --no-bump) bump="" ;;
        -h|--help) usage; exit 0 ;;
        --) shift; extra=("$@"); break ;;
        -*) die "unknown option $1 (see --help)" ;;
        *) versions+=("$1") ;;
    esac
    shift
done

[[ -z $loader || $loader == fabric || $loader == neoforge ]] || die "--loader must be fabric or neoforge"

group_of() {
    prop "gradle/versions/$1.properties" compat
}

resolve() {
    local want=$1 v
    if [[ -f gradle/versions/$want.properties ]]; then
        echo "$want"
        return
    fi
    for v in "${ALL_VERSIONS[@]}"; do
        if [[ $(group_of "$v") == "$want" ]]; then
            echo "$v"
            return
        fi
    done
    die "unknown version '$want' (available: ${ALL_VERSIONS[*]})"
}

((${#versions[@]})) || versions=("$DEFAULT_MC")
targets=()
seen=" "
for name in "${versions[@]}"; do
    if [[ $name == all ]]; then
        list=("${ALL_VERSIONS[@]}")
    else
        list=("$(resolve "$name")")
    fi
    for v in "${list[@]}"; do
        g=$(group_of "$v")
        [[ $seen == *" $g "* ]] && continue
        seen+="$g "
        targets+=("$v")
    done
done

java_major() {
    "$1/bin/java" -version 2>&1 | sed -n 's/.*version "\([0-9]*\).*/\1/p' | head -n1
}
if [[ -z ${JAVA_HOME:-} || $(java_major "$JAVA_HOME") -lt 25 ]]; then
    for jdk in ~/.local/share/PrismLauncher/java/java-runtime-epsilon /usr/lib/jvm/java-25-*; do
        if [[ -x $jdk/bin/java && $(java_major "$jdk") -ge 25 ]]; then
            export JAVA_HOME=$jdk
            break
        fi
    done
fi
[[ -n ${JAVA_HOME:-} && $(java_major "$JAVA_HOME") -ge 25 ]] || die "JDK 25 is required (set JAVA_HOME)"

# rebuilding while mc runs corrupts the loaded jar
if ((!force && !check)) && pgrep -f 'net\.minecraft\.client\.main\.Main|org\.prismlauncher\.EntryPoint|cpw\.mods\.bootstraplauncher|net\.fabricmc\.loader\.impl\.launch' >/dev/null; then
    die "Minecraft appears to be running. Quit it first or pass --force"
fi

tasks=()
if ((check)); then
    tasks=(:common:compileKotlin)
else
    case $loader in
        fabric) tasks=(:fabric:build :scripting:jar) ;;
        neoforge) tasks=(:neoforge:build :scripting:jar) ;;
        *) tasks=(build) ;;
    esac
    ((test)) || tasks+=(-x test)
    if ((dist)); then tasks+=(:package-cli:dist); fi
fi

# bump before building so jars have it, revert if every build fails
OLD_VERSION=$(prop gradle.properties mod_version)
VERSION=$OLD_VERSION
if ((!check)) && [[ -n $bump ]]; then
    IFS=. read -r major minor patch <<<"${OLD_VERSION%%-*}"
    major=${major:-0}
    minor=${minor:-0}
    patch=${patch:-0}
    if [[ $bump == major ]]; then
        { exec 3</dev/tty; } 2>/dev/null || die "--major requires interactive terminal confirmation"
        printf 'Major release %s -> %s.0.0? Type "major" to confirm: ' "$OLD_VERSION" "$((major + 1))" >/dev/tty
        read -r answer <&3 || true
        exec 3<&-
        [[ $answer == major ]] || die "major release not confirmed"
    fi
    case $bump in
        major) VERSION="$((major + 1)).0.0" ;;
        minor) VERSION="$major.$((minor + 1)).0" ;;
        patch) VERSION="$major.$minor.$((patch + 1))" ;;
    esac
    sed -i "s/^mod_version=.*/mod_version=$VERSION/" gradle.properties
fi

echo "Version: $VERSION${bump:+ (was $OLD_VERSION)}"
echo "JDK:     $JAVA_HOME"
echo "Targets: ${targets[*]}"
echo "Tasks:   ${tasks[*]} ${extra[*]}"

if ((clean)); then ./gradlew clean -Pmc="${targets[0]}" -q; fi
if ((!check && dist)); then rm -f build/dist/mindcraft-unleashed-*.zip; fi

ok=() failed=()
for v in "${targets[@]}"; do
    echo
    echo "==> mc $v (group $(group_of "$v"))"
    start=$SECONDS
    if ./gradlew "${tasks[@]}" -Pmc="$v" "${extra[@]}"; then
        ok+=("$v ($((SECONDS - start))s)")
    else
        failed+=("$v")
        ((keep_going)) || break
    fi
done

if ((!check)) && [[ -n $bump ]]; then
    if ((${#ok[@]})); then
        commit=$(git rev-parse --short=10 HEAD)
        [[ -n $(git status --porcelain -- . ':!gradle.properties') ]] && commit+="+dirty"
        log=${MINDCRAFT_BUILDS_LOG:-$HOME/mindcraftDev/memory/mindcraft-unleashed/BUILDS.md}
        mkdir -p "$(dirname "$log")"
        built=$(for v in "${ok[@]}"; do echo -n "${v%% *} "; done)
        subject=$(git log -1 --format=%s --invert-grep --grep='^build [0-9]' | sed 's/|/\\|/g')
        if [[ ! -f $log ]]; then
            printf '%s\n' "# Builds" "" \
                "Every \`./build.sh\` jar build, newest first: the version it got and the commit it was built from" \
                "(\`+dirty\` = uncommitted changes were in it). A running mod logs the same at start and reports it in" \
                "\`/api/status\`. \`git checkout <commit>\` gets the sources of a build back." "" \
                "| Version | Commit | Branch | Built | Minecraft | Last commit |" \
                "|---|---|---|---|---|---|" > "$log"
        fi
        row="| $VERSION | \`$commit\` | $(git rev-parse --abbrev-ref HEAD) | $(date '+%Y-%m-%d %H:%M') | ${built% } | $subject |"
        ROW=$row awk '{ print } /^\|---/ && !done { print ENVIRON["ROW"]; done = 1 }' "$log" > "$log.tmp" && mv "$log.tmp" "$log"
    else
        sed -i "s/^mod_version=.*/mod_version=$OLD_VERSION/" gradle.properties
        echo "All builds failed; reverted version to $OLD_VERSION."
    fi
fi

echo
echo "==> Summary"
for v in "${ok[@]}"; do echo "  ok      $v"; done
for v in "${failed[@]}"; do echo "  FAILED  $v"; done

if ((!check && ${#ok[@]})); then
    echo
    echo "Jars:"
    for v in "${targets[@]}"; do
        g=$(group_of "$v")
        for l in fabric neoforge; do
            [[ -z $loader || $loader == "$l" ]] || continue
            ls -1sh "$l"/build/libs/*-"$VERSION"+mc"$g".jar 2>/dev/null | sed 's/^/  /' || true
        done
    done
    ls -1sh scripting/build/libs/*-"$VERSION"+*.jar 2>/dev/null | sed 's/^/  /' || true
    if ((dist)); then ls -1sh build/dist/*.zip 2>/dev/null | sed 's/^/  /' || true; fi
fi

((${#failed[@]} == 0))
