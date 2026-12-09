"""Add Study Hub's native features to the Capacitor Android project.

Run from android-app/ after `npx cap add android` and `npx cap sync android`:
    python3 native/patch.py
It copies the Java sources and resources, then edits AndroidManifest.xml for:
widget, reading-aloud service, app shortcuts, studyhub:// links, sharing into the app,
and the permissions these need. Safe to run more than once.
"""
import pathlib
import re
import shutil
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent          # android-app/
NATIVE = ROOT / 'native'
APP = ROOT / 'android' / 'app' / 'src' / 'main'
PKG = 'com.vishalrajpurohit.studyhub'


def fail(msg):
    print('::error::' + msg)
    sys.exit(1)


if not APP.exists():
    fail('Android project not found. Run "npx cap add android" first.')

# 1. Java sources (MainActivity is replaced so it registers the StudyNative plugin)
java_dir = APP / 'java' / pathlib.Path(*PKG.split('.'))
java_dir.mkdir(parents=True, exist_ok=True)
for f in sorted((NATIVE / 'java').glob('*.java')):
    shutil.copy(f, java_dir / f.name)
    print('java     ', f.name)

# 2. Resources (widget, shortcuts, icons, strings) and the notification icon
for f in sorted((NATIVE / 'res').rglob('*.xml')):
    dest = APP / 'res' / f.relative_to(NATIVE / 'res')
    dest.parent.mkdir(parents=True, exist_ok=True)
    shutil.copy(f, dest)
    print('res      ', dest.relative_to(APP / 'res'))
icon = ROOT / 'res' / 'drawable' / 'ic_stat_study.xml'
(APP / 'res' / 'drawable').mkdir(parents=True, exist_ok=True)
shutil.copy(icon, APP / 'res' / 'drawable' / 'ic_stat_study.xml')

# 3. AndroidManifest.xml
mf = APP / 'AndroidManifest.xml'
s = mf.read_text(encoding='utf-8')
MARK = '<!-- studyhub-native -->'
if MARK in s:
    print('manifest already patched')
    sys.exit(0)

perms = [
    '<uses-permission android:name="android.permission.WRITE_EXTERNAL_STORAGE" android:maxSdkVersion="29" />',
    '<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />',
    '<uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />',
    '<uses-permission android:name="android.permission.WAKE_LOCK" />',
    '<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />',
]
queries = '''<queries>
        <intent>
            <action android:name="android.intent.action.TTS_SERVICE" />
        </intent>
    </queries>'''
activity_extra = '''
            <!-- studyhub:// links from the widget, shortcuts and notifications -->
            <intent-filter>
                <action android:name="android.intent.action.VIEW" />
                <category android:name="android.intent.category.DEFAULT" />
                <category android:name="android.intent.category.BROWSABLE" />
                <data android:scheme="studyhub" />
            </intent-filter>
            <!-- Share text, links and PDFs from other apps into Study Hub -->
            <intent-filter android:label="Add to Study Hub">
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
            <intent-filter android:label="Add to Study Hub">
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="application/pdf" />
            </intent-filter>
            <meta-data android:name="android.app.shortcuts" android:resource="@xml/shortcuts" />
'''
app_extra = '''
        <receiver android:name=".StudyWidget" android:exported="false" android:label="Study Hub · Today">
            <intent-filter>
                <action android:name="android.appwidget.action.APPWIDGET_UPDATE" />
            </intent-filter>
            <meta-data android:name="android.appwidget.provider" android:resource="@xml/widget_today_info" />
        </receiver>
        <service android:name=".ListenService" android:exported="false" android:foregroundServiceType="mediaPlayback" />
'''

# activity: add the filters before its closing tag
m = re.search(r'<activity\b[^>]*android:name="\.MainActivity"[^>]*>(.*?)</activity>', s, re.S)
if not m:
    fail('MainActivity not found in AndroidManifest.xml')
end = m.end() - len('</activity>')
s = s[:end] + activity_extra + '        ' + s[end:]

# application: widget receiver and listen service
i = s.rfind('</application>')
if i < 0:
    fail('</application> not found')
s = s[:i] + app_extra.lstrip('\n') + '    ' + s[i:]

# permissions and queries after INTERNET
anchor = '<uses-permission android:name="android.permission.INTERNET" />'
if anchor not in s:
    fail('INTERNET permission line not found')
s = s.replace(anchor, anchor + '\n    ' + MARK + '\n    ' + '\n    '.join(perms) + '\n    ' + queries, 1)
mf.write_text(s, encoding='utf-8')
print('manifest patched')
