#!/usr/bin/env bash
# يطبّق إصلاح التعليق الصوتي (Commentary) على src/screens/player.c تلقائياً.
# التشغيل من جذر المشروع:  bash apply-fix.sh
# للتراجع:                 bash apply-fix.sh undo

F="src/screens/player.c"
BAK="$F.bak-before-audio-fix"

if [ ! -f "$F" ]; then
  echo "❌ لم أجد $F — شغّل السكربت من /workspaces/androidtv"
  exit 1
fi

if [ "$1" = "undo" ]; then
  if [ -f "$BAK" ]; then cp "$BAK" "$F" && echo "↩️ تم الرجوع للنسخة الأصلية"; else echo "لا توجد نسخة احتياطية"; fi
  exit 0
fi

if grep -q "static void load_live" "$F"; then
  echo "✅ الإصلاح مطبّق مسبقاً، لا شيء لفعله."
  exit 0
fi

ANCHOR='^static void close_player(int goNext, int goSim);'
if ! grep -q "$ANCHOR" "$F"; then
  echo "❌ لم أجد السطر المرجعي 'static void close_player(int goNext, int goSim);'"
  echo "   أرسل لي الأسطر 175-190 من $F"
  exit 1
fi

cp "$F" "$BAK"
BEFORE=$(grep -c 'video_load(' "$F")

# 1) كل استدعاء video_load( يصبح load_live(
sed -i 's/\bvideo_load(/load_live(/g' "$F"

# 2) إضافة الدالة المساعدة بعد التصريح
cat > /tmp/load_live.txt <<'EOF'
static void load_live(const char *u) { video_load(u); if (live_title() && !P.isTrailer) video_set_live(1); } /* (a live channel is marked live at once, not only when its HLS playlist proves it: the commentary starts with it) */
EOF
sed -i "/$ANCHOR/r /tmp/load_live.txt" "$F"
rm -f /tmp/load_live.txt

AFTER=$(grep -c 'load_live(' "$F")
echo "✅ تم التطبيق: $BEFORE استدعاء video_load تحوّل إلى load_live (المجموع الآن $AFTER مع تعريف الدالة)"
echo "📄 نسخة احتياطية: $BAK"
echo "↩️ للتراجع: bash apply-fix.sh undo"
echo
echo "الآن ابنِ المشروع كالمعتاد، ثم جرّب فتح قناة من خانة IPTV."
