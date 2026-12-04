#!/usr/bin/env python3
"""Добавляет в AndroidManifest.xml всё для фоновой навигации (идемпотентно): разрешения и службу NavService."""
import re, sys
path = sys.argv[1] if len(sys.argv) > 1 else 'app/src/main/AndroidManifest.xml'
s = open(path, encoding='utf-8').read()
perms = ['android.permission.FOREGROUND_SERVICE', 'android.permission.FOREGROUND_SERVICE_LOCATION',
         'android.permission.POST_NOTIFICATIONS', 'android.permission.ACCESS_FINE_LOCATION', 'android.permission.ACCESS_COARSE_LOCATION']
add = ''.join('    <uses-permission android:name="%s" />\n' % p for p in perms if p not in s)
if add:
    m = re.search(r'<application\b', s)
    if not m: sys.exit('В манифесте нет <application>')
    s = s[:m.start()] + add.lstrip() + '\n    ' + s[m.start():]
if 'NavService' not in s:
    svc = '        <service android:name=".NavService" android:exported="false" android:foregroundServiceType="location" />\n'
    i = s.rfind('</application>')
    if i < 0: sys.exit('В манифесте нет </application>')
    s = s[:i] + svc + '    ' + s[i:]
open(path, 'w', encoding='utf-8').write(s)
print('манифест готов')
