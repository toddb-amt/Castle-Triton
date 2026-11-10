#!/usr/bin/env bash
# CasHUB parameter hand-off check for the provisioning app (Castle Provisioning).
#
#   tools/provisioning-handoff.sh          # check: stale reference copies, keys missing from the catalogue
#   tools/provisioning-handoff.sh copy     # refresh the reference copies, then write the CHANGES note by hand
#
# The provisioning repo defaults to ~/Documents/TFI/CastleProvisioning; set PROV to override.
# Exit 0 when nothing is stale or missing, 1 otherwise, 2 when the provisioning repo is not found.
# Process: docs/CASHUB-PARAMETER-HANDOFF.md. Owner rule (2026-10-28): every new or changed CasHUB
# parameter is handed to the provisioning app as part of the release.
set -u
ATM="$(cd "$(dirname "$0")/.." && pwd)"
PROV="${PROV:-$HOME/Documents/TFI/CastleProvisioning}"
SRC="$ATM/app/src/main/java/castech/emvtxn"
REF="$PROV/reference/terminal-app"
SEED="$PROV/server/src/params/defs-seed.ts"
MODE="${1:-check}"

# The terminal's parameter readers; the provisioning app keeps flat read-only copies of these.
READERS=(CasHubParams.java KmsConfigStore.java TipPresets.java TipRounding.java AutoBatchTime.java TimeZoneParam.java NotificationSoundsParam.java
         net/ApnParams.java reporting/ReportingParams.java admin/AdminPinParams.java pos/PosParams.java)
# Appliers that declare their keys as `static final String KEY... = "..."` constants.
APPLIERS=("$SRC/net/ApnParams.java" "$SRC/reporting/ReportingParams.java" "$SRC/admin/AdminPinParams.java"
          "$SRC/pos/PosParams.java" "$SRC/TimeZoneParam.java" "$SRC/NotificationSoundsParam.java" "$SRC/AutoBatchTime.java")

[ -d "$REF" ] || { echo "provisioning reference folder not found: $REF (set PROV)"; exit 2; }
[ -f "$SEED" ] || { echo "provisioning catalogue not found: $SEED"; exit 2; }

problems=0

# 1. Reference copies
for r in "${READERS[@]}"; do
  src="$SRC/$r"; dst="$REF/$(basename "$r")"
  if [ ! -f "$src" ]; then echo "MISSING in app: $r (update READERS in this script)"; problems=1; continue; fi
  if [ "$MODE" = copy ]; then cp "$src" "$dst" && echo "copied  $r"; continue; fi
  if [ ! -f "$dst" ]; then
    echo "STALE   $r: no reference copy"; problems=1
  elif ! cmp -s "$src" "$dst"; then
    echo "STALE   $r: reference copy differs ($(diff "$src" "$dst" | grep -c '^[<>]') lines)"; problems=1
  fi
done

# 2. Keys the app honours vs keys the catalogue knows
app_keys=$( { grep -o 'case "[a-z_]*"' "$SRC/KmsConfigStore.java" | sed 's/case "//; s/"//'
              grep -h 'static final String KEY' "${APPLIERS[@]}" | grep -o '"[a-z_]*"' | tr -d '"'; } | sort -u )
seed_keys=$( grep -oE "^[[:space:]]*(value|field)\('[a-z_]+'" "$SEED" | sed -E "s/.*'([a-z_]+)'/\1/" | sort -u )
missing=$(comm -23 <(echo "$app_keys") <(echo "$seed_keys"))
extra=$(comm -13 <(echo "$app_keys") <(echo "$seed_keys"))
if [ -n "$missing" ]; then echo "NOT IN CATALOGUE (hand-off needed): $(echo $missing | tr ' ' ',')"; problems=1; fi
if [ -n "$extra" ]; then echo "IN CATALOGUE, NOT IN APP (check): $(echo $extra | tr ' ' ',')"; problems=1; fi

# 3. Versions
app_ver=$(grep -oE 'versionName "[0-9.]+"' "$ATM/app/build.gradle" | grep -oE '[0-9.]+')
seed_ver=$(grep -oE "TERMINAL_APP_VERSION = '[0-9.]+'" "$SEED" | grep -oE '[0-9.]+')
echo "app $app_ver ($(echo "$app_keys" | wc -l | tr -d ' ') keys); catalogue checked against $seed_ver ($(echo "$seed_keys" | wc -l | tr -d ' ') keys)"
[ "$problems" = 0 ] && echo "OK: nothing to hand off"
exit $problems
