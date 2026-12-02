#!/usr/bin/env bash
# Read-only: who READS the built-in Telegram API id / hash fields?
# Defaults are the fields found in Telegram 13.2.2 (class cx0, fields d:B = api id, e:String = api hash).
# Usage: inspect_apk.sh APK OUT_FILE [FIELD_PATTERN ...]
set -u
APK="${1:?apk}"; OUT="${2:?out}"; shift 2
if [ "$#" -eq 0 ]; then set -- 'Lcx0;.d:B' 'Lcx0;.e:Ljava/lang/String;'; fi
BT="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)"
DEXDUMP="$BT/dexdump"

rm -rf dex && mkdir -p dex
unzip -q -o "$APK" 'classes*.dex' -d dex
: > "$OUT"
say() { printf '%s\n' "$*" >> "$OUT"; }
section() { printf '\n\n########## %s ##########\n' "$1" >> "$OUT"; }

section "APK"
"$BT/aapt" dump badging "$APK" 2>/dev/null | grep -E "^package:|^sdkVersion|^targetSdkVersion" | cut -c1-120 >> "$OUT"
for f in dex/classes*.dex; do "$DEXDUMP" -d "$f" > "$f.d.txt" 2>/dev/null; done

for P in "$@"; do
  section "REFERENCES TO $P (count, class->method)"
  for f in dex/classes*.d.txt; do
    awk -v pat="$P" '
      /\(in L[^)]*;\)/ { match($0, /\(in L[^)]*;\)/); cls = substr($0, RSTART+4, RLENGTH-5); meth="" }
      /name +: / && meth=="" { split($0, a, "\x27"); meth = a[2] }
      index($0, pat) { hit[cls "->" meth]++ }
      END { for (k in hit) print hit[k], k }' "$f"
  done | sort -rn | head -n 40 >> "$OUT"

  section "THE INSTRUCTIONS THAT REFERENCE $P (first 25)"
  cat dex/classes*.d.txt | grep -F -- "$P" | head -n 25 | cut -c1-200 >> "$OUT"
done

# Is the API id also copied around as a plain constant? Show how ConnectionsManager-style init calls look:
section "METHODS WITH 17 OR MORE PARAMETERS THAT TAKE (I,I,I,...) AND (Ljava/lang/String;) (the native init) - names only"
cat dex/classes*.d.txt | grep -E "native_init|\.native" | head -n 5 >> "$OUT"
say "(none expected, names are scrambled)"

section "END"
say "size: $(wc -c < "$OUT") bytes"
