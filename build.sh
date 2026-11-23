#!/bin/sh
set -eu
TOOLS="$HOME/.local/share/cleartube-tools"
if [ -z "${JAVA_HOME:-}" ]; then
    for jdk in "$TOOLS"/jdk-17*; do
        if [ -d "$jdk" ]; then JAVA_HOME="$jdk"; break; fi
    done
fi
export JAVA_HOME
export ANDROID_HOME="${ANDROID_HOME:-$TOOLS/android-sdk}"
export PATH="$JAVA_HOME/bin:$PATH"
BASE=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
exec "$BASE/gradlew" -p "$BASE" "$@"
