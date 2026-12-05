#!/bin/sh
# Logic tests for the IPTV classes (no Android needed): Xtream address handling, the M3U reader, the audio delay line,
# and the local addon over real HTTP. org.json is stubbed (the classes under test that parse JSON are not run here).
set -e; D=$(cd "$(dirname "$0")" && pwd); J=$D/../../androidtv/app/src/main/java/app/stremioorigin/tv; O=$(mktemp -d)
mkdir -p $O/src/app/stremioorigin/tv $O/src/org && cp -r $D/stub_org/json $O/src/org/
cp $J/XtreamClient.java $J/M3u.java $J/DelayLine.java $J/XtreamAddon.java $D/T.java $D/T2.java $O/src/app/stremioorigin/tv/
JAVAC="javac"; command -v javac >/dev/null 2>&1 || JAVAC="java -m jdk.compiler/com.sun.tools.javac.Main"
$JAVAC -nowarn -d $O/out $(find $O/src -name '*.java') 2>&1 | grep -v '^Note' || true
java -cp $O/out app.stremioorigin.tv.T | tail -1; java -cp $O/out app.stremioorigin.tv.T2 | tail -1
