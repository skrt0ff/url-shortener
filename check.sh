#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"
build_dir=$(mktemp -d)
trap 'rm -rf "$build_dir"' EXIT HUP INT TERM
find src/main/java src/test/java -name '*.java' -print | sort > "$build_dir/sources"
javac --release 17 -encoding UTF-8 -Xlint:all -Werror -d "$build_dir" @"$build_dir/sources"
java -cp "$build_dir" ru.skillfactory.shortener.ShortenerChecks
