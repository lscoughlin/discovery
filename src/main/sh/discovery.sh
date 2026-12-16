#!/bin/sh
set -eu

script_path=$0
while [ -L "$script_path" ]; do
    link=$(readlink "$script_path")
    case "$link" in
        /*) script_path=$link ;;
        *) script_path="$(dirname "$script_path")/$link" ;;
    esac
done
script_dir=$(CDPATH= cd -P "$(dirname "$script_path")" && pwd)
jar="$script_dir/discovery.jar"

if [ ! -f "$jar" ]; then
    printf 'discovery: JAR not found at %s\n' "$jar" >&2
    exit 1
fi

if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    java="$JAVA_HOME/bin/java"
elif command -v java >/dev/null 2>&1; then
    java=java
else
    printf 'discovery: Java 25 or later is required. Set JAVA_HOME or put java on PATH.\n' >&2
    exit 1
fi

exec "$java" -jar "$jar" "$@"
