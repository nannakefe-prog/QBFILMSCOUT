#!/usr/bin/env sh
# Lightweight Gradle launcher for this project (keeps the distribution outside the project).
set -eu
GRADLE_VERSION="8.9"
if command -v gradle >/dev/null 2>&1; then
  exec gradle "$@"
fi
BASE="${GRADLE_USER_HOME:-$HOME/.gradle}/qb-film-scout-gradle"
DIST="$BASE/gradle-$GRADLE_VERSION"
ARCHIVE="$BASE/gradle-$GRADLE_VERSION-bin.zip"
mkdir -p "$BASE"
if [ ! -x "$DIST/bin/gradle" ]; then
  if command -v curl >/dev/null 2>&1; then
    curl -fL "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" -o "$ARCHIVE"
  elif command -v wget >/dev/null 2>&1; then
    wget "https://services.gradle.org/distributions/gradle-$GRADLE_VERSION-bin.zip" -O "$ARCHIVE"
  else
    echo "Install Gradle 8.9 or curl/wget to download it." >&2
    exit 1
  fi
  unzip -q -o "$ARCHIVE" -d "$BASE"
fi
exec "$DIST/bin/gradle" "$@"
