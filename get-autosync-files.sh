#!/usr/bin/env bash
OUT="autosync-fix-files.txt"
rm -f "$OUT" && touch "$OUT"
dump_full() {
  echo "" >> "$OUT"
  echo "================================================================================" >> "$OUT"
  echo "FILE: $1" >> "$OUT"
  echo "================================================================================" >> "$OUT"
  [ -f "$1" ] && nl -ba "$1" >> "$OUT" || echo "[NOT FOUND: $1]" >> "$OUT"
}
dump_grep() {
  echo "" >> "$OUT"
  echo "================================================================================" >> "$OUT"
  echo "FILE: $1 (grep: $2)" >> "$OUT"
  echo "================================================================================" >> "$OUT"
  [ -f "$1" ] && grep -nE -C 12 "$2" "$1" >> "$OUT" || echo "[NOT FOUND: $1]" >> "$OUT"
}
dump_full "androidtv/app/src/main/java/app/stremioorigin/tv/AutoSync.java"
dump_full "androidtv/app/src/main/java/app/stremioorigin/tv/DelayAudioProcessor.java"
dump_full "androidtv/app/src/main/java/app/stremioorigin/tv/DelayLine.java"
dump_grep "androidtv/app/src/main/java/app/stremioorigin/tv/VideoPlane.java" "buildAudioSink|commentSync|commentSyncState|commentSet|commentDelay" 10
dump_grep "androidtv/app/src/main/java/app/stremioorigin/tv/Commentary.java" "setDelay|currentDelay|onVideoLoad|onAdopt|stop\(\)|release\(\)|AutoSync" 8
dump_grep "src/core/iptv.c" "sync" 10
dump_grep "src/screens/player.c" "sync|Sync" 12
echo "✅ تم: $(pwd)/$OUT ($(wc -l < "$OUT") سطر)"