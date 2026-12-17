#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
API="${SERVER_API:-/opt/minecraft/libraries/org/purpurmc/purpur/purpur-api/1.21.8-R0.1-SNAPSHOT/purpur-api-1.21.8-R0.1-SNAPSHOT.jar}"
VAULT="${VAULT_JAR:-$ROOT/../townbank/libs/VaultUnlocked-2.20.1.jar}"
OUT="${BUILD_DIR:-$ROOT/build}"
DIST="${DIST_DIR:-$ROOT/dist}"
exec 9>/tmp/minecraft-build.lock
flock 9
CP="$API:$VAULT"
for pattern in 'guava-*-jre.jar' 'adventure-api-*.jar' 'adventure-key-*.jar' 'examination-api-*.jar' 'bungeecord-chat-*.jar' 'annotations-*.jar'; do
  dep="$(find /opt/minecraft/libraries -name "$pattern" -print | sort -V | tail -1)"
  if [ -n "$dep" ]; then CP="$CP:$dep"; fi
done
mkdir -p "$OUT/classes" "$OUT/tests" "$DIST"
find "$ROOT/dombounty/src/main/java" -name '*.java' > "$OUT/sources.txt"
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -cp "$CP" -d "$OUT/classes" @"$OUT/sources.txt"
"$JAVA_HOME/bin/javac" --release 21 -encoding UTF-8 -cp "$OUT/classes" -d "$OUT/tests" "$ROOT/tests/net/domcraft/bounty/BountyRulesTest.java"
"$JAVA_HOME/bin/java" -cp "$OUT/classes:$OUT/tests" net.domcraft.bounty.BountyRulesTest
cp -a "$ROOT/dombounty/src/main/resources/." "$OUT/classes/"
"$JAVA_HOME/bin/jar" --create --file "$DIST/DomBounty-1.0.0.jar" -C "$OUT/classes" .
sha256sum "$DIST/DomBounty-1.0.0.jar"
