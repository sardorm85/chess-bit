#!/usr/bin/env bash
# Собирает APK без Gradle: только стандартные инструменты Android SDK. Запуск: build.sh НОМЕР [debug]
# Результат: out/unsigned.apk (подписывает его sign.py)
set -euo pipefail
cd "$(dirname "$0")"
CODE=$1; MODE=${2:-}
VER="1.$CODE"
BT=$(ls -d "$ANDROID_HOME"/build-tools/3[5-9]* | grep -v rc | sort -V | tail -1)
JAR="$ANDROID_HOME/platforms/android-35/android.jar"
[ -f "$JAR" ] || JAR=$(ls "$ANDROID_HOME"/platforms/android-3[5-9]*/android.jar | sort -V | head -1)
echo "Инструменты: $BT; $JAR; версия $VER"
W=out/work; rm -rf out; mkdir -p $W/{res/mipmap-anydpi-v26,res/mipmap-xxxhdpi,res/drawable-nodpi,res/values,res/values-night,www,cls,assets}

# значок
cp ../icon-192.png $W/res/mipmap-xxxhdpi/ic.png
cp ../icon-mask-512.png $W/res/drawable-nodpi/fg.png
cat > $W/res/values/v.xml <<'X'
<?xml version="1.0" encoding="utf-8"?>
<resources><color name="bg">#2f6fe4</color>
<style name="App" parent="@android:style/Theme.DeviceDefault.Light.NoActionBar"><item name="android:windowBackground">@color/bg</item></style></resources>
X
# тёмная тема телефона — тёмная программа
sed -e 's/DeviceDefault.Light.NoActionBar/DeviceDefault.NoActionBar/' -e 's/<color.*color>//' $W/res/values/v.xml > $W/res/values-night/v.xml
cat > $W/res/mipmap-anydpi-v26/ic.xml <<'X'
<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android"><background android:drawable="@color/bg"/>
<foreground><inset android:drawable="@drawable/fg" android:inset="13%"/></foreground></adaptive-icon>
X

# программа и шрифт Rubik (лицензия OFL), чтобы всё работало без интернета
cp ../index.html $W/www/
python3 - "$W/www" <<'P'
import re, sys, urllib.request, pathlib
out = pathlib.Path(sys.argv[1])
UA = {'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36'}
get = lambda u: urllib.request.urlopen(urllib.request.Request(u, headers=UA), timeout=60).read()
url = re.search(r'https://fonts\.googleapis\.com/css2[^"]+', (out / 'index.html').read_text('utf-8')).group(0).replace('&amp;', '&')
css, seen = get(url).decode(), {}
css = '\n'.join(b for n, b in re.findall(r'/\* ([\w-]+) \*/\s*(@font-face \{.*?\})', css, re.S) if n in ('cyrillic', 'latin'))
for u in re.findall(r'url\((https:[^)]+)\)', css):
    if u not in seen:
        seen[u] = f'f{len(seen)}.woff2'
        (out / seen[u]).write_bytes(get(u))
    css = css.replace(u, f'https://appassets.androidplatform.net/{seen[u]}')
assert seen, 'шрифт не найден'
(out / 'fonts.css').write_text(css, 'utf-8')
print('шрифт:', len(seen), 'файла')
P
mv $W/www $W/assets/www

"$BT/aapt2" compile --dir $W/res -o $W/res.zip
"$BT/aapt2" link -o $W/base.apk -I "$JAR" --manifest AndroidManifest.xml -A $W/assets \
  --min-sdk-version 24 --target-sdk-version 35 --version-code "$CODE" --version-name "$VER" \
  ${MODE:+--debug-mode} $W/res.zip
javac -encoding UTF-8 -Xlint:-options -source 8 -target 8 -bootclasspath "$JAR:$BT/core-lambda-stubs.jar" -d $W/cls ./*.java
"$BT/d8" --release --lib "$JAR" --min-api 24 --output $W $(find $W/cls -name '*.class')
(cd $W && zip -q -X base.apk classes.dex)
"$BT/zipalign" -p -f 4 $W/base.apk out/unsigned.apk
"$BT/zipalign" -c -p 4 out/unsigned.apk
ls -l out/unsigned.apk
