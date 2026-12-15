#!/bin/bash
# Checks the optical-sensor driver against stock: runs stock V125 and a Panko image in ring_emu.py on the same sensor
# models and compares the sensor's whole register state (heart rate on four finger models: while measuring and after
# stop; blood oxygen on five; the charging light, the full light, the A0 31 flash and light-off). Prints how many of
# the 22 are identical.
#   compare_ppg.sh <rom> <bootloader flash dump> <ROM symbols> <stock V125 SUOTA> <Panko SUOTA> <Panko ELF> <pulse file>
set -e
ROM=$1; FLASH=$2; SYMS=$3; STOCK=$4; IMG=$5; ELF=$6; PULSE=$7
D=${PPG_TMP:-$(mktemp -d)}; mkdir -p $D; HERE=$(cd "$(dirname "$0")" && pwd)
E="python3 $HERE/ring_emu.py --rom $ROM --flash $FLASH --symbols $SYMS"
sym() { arm-none-eabi-nm "$ELF" | grep " $1\$" | cut -d' ' -f1; }
T=$(sym tick)
stock_hr() {   # stock: clear the pending requests, post request 1, step its measurement routine, stop
  { printf 'mem 0x07fcc754 00000000\ncall 0x07fc1884 1\n'; for k in $(seq 1 60); do echo 'call 0x07fc5378'; done
    printf 'regs %s/stock_run_%s\ncall 0x07fc1884 0x10000\nregs %s/stock_stop_%s\n' $D $1 $D $1; } > $D/s.after
  PULSE_FILE=$PULSE $E --image "$STOCK" --after $D/s.after > $D/log 2>&1 || true; }
mine_hr() {
  { printf 'call 0x%s 1\nmem 0x%s ffffff7f\n' $(sym hr_begin) $(sym hr_until_ms); for k in $(seq 1 60); do echo "call 0x$T"; done
    printf 'regs %s/mine_run_%s\ncall 0x%s\nregs %s/mine_stop_%s\n' $D $1 $(sym hr_end) $D $1; } > $D/m.after
  PULSE_FILE=$PULSE $E --image "$IMG" --app-elf "$ELF" --after $D/m.after > $D/log 2>&1 || true; }
m=0
for model in "500 20000 100000" "136 66713 260877" "40 30000 300000" "2000 9000 50000"; do
  set -- $model; export OPT_K=$1 OPT_S=$2 OPT_AMB=$3; m=$((m+1)); stock_hr $m; mine_hr $m
done
unset OPT_K OPT_S OPT_AMB
# blood oxygen (request 2) on five finger models: red and infrared response, offset step, ambient level
stock_ox() {
  { printf 'mem 0x07fcc754 00000000\ncall 0x07fc1884 2\n'; for k in $(seq 1 90); do echo 'call 0x07fc5378'; done
    printf 'regs %s/stock_oxrun_%s\ncall 0x07fc1884 0x20000\nregs %s/stock_oxstop_%s\n' $D $1 $D $1; } > $D/s.after
  $E --image "$STOCK" --after $D/s.after > $D/log 2>&1 || true; }
mine_ox() {
  { printf 'call 0x%s\nmem 0x%s ffffff7f\n' $(sym ox_begin) $(sym ox_until_ms); for k in $(seq 1 90); do echo "call 0x$T"; done
    printf 'regs %s/mine_oxrun_%s\ncall 0x%s\nregs %s/mine_oxstop_%s\n' $D $1 $(sym ox_end) $D $1; } > $D/m.after
  $E --image "$IMG" --app-elf "$ELF" --after $D/m.after > $D/log 2>&1 || true; }
m=0
for model in "600 150 130000 20000" "3000 900 130000 5000" "1500 2500 70000 60000" "40 10 130000 30000" "600 150 130000 500000"; do
  set -- $model; export OPT_KR=$1 OPT_KI=$2 OPT_S=$3 OPT_AMB=$4; m=$((m+1)); stock_ox $m; mine_ox $m
done
unset OPT_KR OPT_KI OPT_S OPT_AMB
for r in 0x400 0x800; do
  printf 'mem 0x07fcc754 00000000\ncall 0x07fc1884 %s\nrepeat 5 call 0x07fc5378\nregs %s/stock_light_%s\ncall 0x07fc1884 %s\nregs %s/stock_lightoff_%s\n' \
    $r $D $r $(printf '0x%x' $((r<<16))) $D $r > $D/l.after
  $E --image "$STOCK" --after $D/l.after > $D/log 2>&1 || true
done
printf 'repeat 3 call 0x%s\nregs %s/mine_chg\nmem 0x%s 64\nrepeat 3 call 0x%s\nregs %s/mine_full\n' $T $D $(sym battery) $T $D > $D/l1.after
P0_7=0 $E --image "$IMG" --app-elf "$ELF" --after $D/l1.after > $D/log 2>&1 || true
printf 'mem 0x%s 01\nmem 0x%s ffffff7f\nrepeat 3 call 0x%s\nregs %s/mine_flash\nmem 0x%s 00\nrepeat 3 call 0x%s\nregs %s/mine_flashoff\n' \
  $(sym flash) $(sym flash_until_ms) $T $D $(sym flash) $T $D > $D/l2.after
$E --image "$IMG" --app-elf "$ELF" --after $D/l2.after > $D/log 2>&1 || true
same=0; total=0
for pair in "stock_run_1 mine_run_1" "stock_stop_1 mine_stop_1" "stock_run_2 mine_run_2" "stock_stop_2 mine_stop_2" \
            "stock_run_3 mine_run_3" "stock_stop_3 mine_stop_3" "stock_run_4 mine_run_4" "stock_stop_4 mine_stop_4" \
            "stock_oxrun_1 mine_oxrun_1" "stock_oxstop_1 mine_oxstop_1" "stock_oxrun_2 mine_oxrun_2" "stock_oxstop_2 mine_oxstop_2" \
            "stock_oxrun_3 mine_oxrun_3" "stock_oxstop_3 mine_oxstop_3" "stock_oxrun_4 mine_oxrun_4" "stock_oxstop_4 mine_oxstop_4" \
            "stock_oxrun_5 mine_oxrun_5" "stock_oxstop_5 mine_oxstop_5" \
            "stock_light_0x400 mine_chg" "stock_light_0x800 mine_full" "stock_light_0x400 mine_flash" "stock_lightoff_0x400 mine_flashoff"; do
  set -- $pair; total=$((total+1))
  if [ -s $D/$1 ] && cmp -s $D/$1 $D/$2; then same=$((same+1)); else echo "DIFFERENT: $2 vs $1"; diff $D/$1 $D/$2 | head -6; fi
done
echo "$same of $total sensor register states identical to stock"
[ $same = $total ]
