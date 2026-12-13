#!/bin/bash
# Formats disk images with the app's engine and checks every result with the standard Linux tools
# (fsck.fat / fsck.exfat, blkid, mtools). Needs: java, dosfstools, exfatprogs, mtools, sudo for losetup.
set -u
cd "$(dirname "$0")/.."
OUT=$(mktemp -d)
javac -d "$OUT" app/src/main/java/com/netchamo/sdformat/core/*.java tools/EngineTest.java tools/SurfTest.java || exit 1
IMG=$(mktemp -d)/t.img
fail=0

check() { # size preset [label] [maxbytes] [fs cluster mbr]
  rm -f "$IMG"; truncate -s "$1" "$IMG"
  local out; out=$(java -cp "$OUT" EngineTest "$IMG" "${@:2}" 2>&1) || { echo "FAIL $*: $out"; fail=1; return; }
  local start; start=$(sfdisk -d "$IMG" 2>/dev/null | awk -F'start=' '/start=/{split($2,a,",");print a[1]+0; exit}')
  start=${start:-0}
  local loop; loop=$(sudo losetup -f --show -o $((start*512)) "$IMG")
  local fs; fs=$(sudo blkid -p -o value -s TYPE "$loop")
  local res
  case "$fs" in
    vfat) res=$(sudo fsck.fat -n "$loop" 2>&1); rc=$?
          head -c 3M /dev/urandom > "$IMG.r"
          sudo MTOOLS_SKIP_CHECK=1 mcopy -i "$loop" "$IMG.r" ::/r.bin && sudo MTOOLS_SKIP_CHECK=1 mcopy -n -i "$loop" ::/r.bin "$IMG.r2" && cmp -s "$IMG.r" "$IMG.r2" || rc=9
          sudo fsck.fat -n "$loop" >/dev/null 2>&1 || rc=8 ;;
    exfat) res=$(sudo fsck.exfat -n "$loop" 2>&1); rc=$? ;;
    *) res="unknown fs '$fs'"; rc=7 ;;
  esac
  sudo losetup -d "$loop"
  if [ $rc -eq 0 ]; then echo "OK   $1 ${*:2} -> $fs"; else echo "FAIL $1 ${*:2} -> $fs rc=$rc"; echo "$res" | tail -5; fail=1; fi
}

check 32M SD_STANDARD A
check 256M SD_STANDARD B
check 2000M SD_STANDARD C
check 3900M FAT16 D
check 8G SD_STANDARD CAM
check 31900M SD_STANDARD SDHC
check 16G MIXER_SD XLIVE
check 64G MIXER_SD WING 0
check 64G MIXER_SD WING32 32000000000
check 8G MIXER_USB USB
check 256G FAT32_ANY BIG
check 1T FAT32_ANY HUGE
check 64G SD_STANDARD SDXC
check 256G EXFAT X256
check 1T EXFAT X1T
check 200M FAT32_ANY SMALL
check 8G CUSTOM RAW 0 EXFAT 65536 nombr
check 8G CUSTOM C4K 0 FAT32 4096 mbr

rm -f "$IMG"; truncate -s 512M "$IMG"
java -cp "$OUT" SurfTest "$IMG" 1048576 QUICK | grep -q "passed=true" && echo "OK   surface test (honest card)" || { echo "FAIL surface honest"; fail=1; }
java -cp "$OUT" SurfTest "$IMG" 8388608 QUICK | grep -q "fake=true" && echo "OK   surface test (fake card detected)" || { echo "FAIL surface fake"; fail=1; }
exit $fail
