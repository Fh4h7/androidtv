import sys
man = 'androidtv/app/src/main/AndroidManifest.xml'
prov = 'androidtv/app/src/main/java/app/stremioorigin/tv/ApkProvider.java'
m = open(man, encoding='utf-8').read(); p = open(prov, encoding='utf-8').read()
if '${applicationId}.apk' in m: print('already patched'); sys.exit(0)
reps_m = [('android:authorities="app.stremioorigin.tv.apk"', 'android:authorities="${applicationId}.apk"')]
reps_p = [('static final String AUTH = "app.stremioorigin.tv.apk";', 'static String AUTH = "app.stremioorigin.tv.apk"; /* (set from the package name when the provider starts: two builds with their own package names no longer share one authority) */'),
          ('@Override public boolean onCreate() { return true; }', '@Override public boolean onCreate() { AUTH = getContext().getPackageName() + ".apk"; return true; }')]
ok = True
for name, s, reps in (('AndroidManifest.xml', m, reps_m), ('ApkProvider.java', p, reps_p)):
    for a, b in reps:
        if s.count(a) != 1: print('NOT FOUND in %s: %s' % (name, a[:60])); ok = False
if not ok: print('NOTHING written, send me those files'); sys.exit(1)
for a, b in reps_m: m = m.replace(a, b, 1)
for a, b in reps_p: p = p.replace(a, b, 1)
open(man, 'w', encoding='utf-8').write(m); open(prov, 'w', encoding='utf-8').write(p)
print('patched: the update provider takes its name from the package id')
