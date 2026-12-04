#!/bin/sh
# -----------------------------------------------------------------------------
# Maven wrapper for Linux and macOS: runs Maven without installing it.
# The first run downloads the version in .mvn/wrapper/maven-wrapper.properties
# to ~/.m2/wrapper/dists; later runs use that copy. Needs Java 17 and curl or wget.
# Usage: ./mvnw verify        ./mvnw -f orchestrator/pom.xml test
# -----------------------------------------------------------------------------
set -e
BASE_DIR=$(cd "$(dirname "$0")" && pwd)
URL=$(sed -n 's/^distributionUrl=//p' "$BASE_DIR/.mvn/wrapper/maven-wrapper.properties" | tr -d '\r')
NAME=$(basename "$URL" -bin.zip)
DIST_DIR="${MAVEN_USER_HOME:-$HOME/.m2}/wrapper/dists"
MAVEN_HOME="$DIST_DIR/$NAME"

if [ ! -x "$MAVEN_HOME/bin/mvn" ]; then
    echo "Downloading $NAME (first run only)..."
    mkdir -p "$DIST_DIR"
    TMP=$(mktemp -d)
    if command -v curl >/dev/null 2>&1; then
        curl -fsSL -o "$TMP/maven.zip" "$URL"
    else
        wget -q -O "$TMP/maven.zip" "$URL"
    fi
    (cd "$TMP" && unzip -q maven.zip)
    rm -rf "$MAVEN_HOME"
    mv "$TMP/$NAME" "$MAVEN_HOME"
    rm -rf "$TMP"
fi

cd "$BASE_DIR"
exec "$MAVEN_HOME/bin/mvn" "$@"
