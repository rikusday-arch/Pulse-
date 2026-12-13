#!/usr/bin/env bash
# Builds AuraGlass.apk without Gradle: aapt2 → kotlinc → dx → sign.
export JAVA_OPTS="${JAVA_OPTS:--Xmx4g}"
# Needs: TC=<toolchain dir> with aapt2, android35.jar, kotlinc/, stdlib-clean.jar, dx.jar, signer.jar
set -euo pipefail
TC=${TC:-/tmp/tc}
ROOT=$(cd "$(dirname "$0")" && pwd)
OUT=$ROOT/build/manual
rm -rf "$OUT" && mkdir -p "$OUT/classes"
M="$OUT/AndroidManifest.xml"
sed 's#<manifest xmlns:android="http://schemas.android.com/apk/res/android">#<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.day.auraglass">#' \
  "$ROOT/app/src/main/AndroidManifest.xml" > "$M"
"$TC/aapt2" compile --dir "$ROOT/app/src/main/res" -o "$OUT/res.zip"
"$TC/aapt2" link -I "$TC/pub35.jar" --manifest "$M" --min-sdk-version 33 --target-sdk-version 35 \
  --version-code 56 --version-name 4.5.1 -o "$OUT/base.apk" "$OUT/res.zip"
"$TC/k19/kotlinc/bin/kotlinc" "$ROOT/app/src/main/java" -cp "$TC/pub35.jar" -jvm-target 1.8 \
  -Xlambdas=class -Xsam-conversions=class -Xstring-concat=inline -no-reflect -nowarn -d "$OUT/classes"
# ── Safety gate: Android cannot run invokedynamic/LambdaMetafactory. Fail the build if our code
#    contains it, or calls the only two stdlib functions that still use it.
BAD=0
while IFS= read -r f; do
  out=$(javap -c -p "$f" 2>/dev/null)
  if grep -q "invokedynamic" <<<"$out"; then echo "GATE: invokedynamic in $f"; BAD=1; fi
  if grep -qE "ComparisonsKt\.compareBy:\(\[Lkotlin|StreamsKt\.asStream" <<<"$out"; then echo "GATE: unsafe stdlib call in $f"; BAD=1; fi
done < <(find "$OUT/classes" -name "*.class")
[ "$BAD" = 0 ] || { echo "Build stopped by safety gate"; exit 1; }
echo "Safety gate passed"
java -jar "$TC/dx.jar" --dex --min-sdk-version=26 --output="$OUT/classes.dex" "$OUT/classes" "$TC/stdlib19.jar"
cp "$OUT/base.apk" "$OUT/AuraGlass-unsigned.apk"
(cd "$OUT" && zip -q AuraGlass-unsigned.apk classes.dex)
java -jar "$TC/signer.jar" -a "$OUT/AuraGlass-unsigned.apk" -o "$OUT/signed" >/dev/null
cp "$OUT"/signed/*.apk "$ROOT/AuraGlass.apk"
echo "Built $ROOT/AuraGlass.apk"
