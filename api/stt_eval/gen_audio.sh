#!/bin/bash
# Generate TTS test clips (NOT human voices) -> wav 16k mono. sentences.tsv: id<TAB>roman<TAB>devanagari
cd "$(dirname "$0")"; mkdir -p wav
while IFS=$'\t' read -r id roman dev; do
  [ -z "$id" ] && continue
  say -v Lekha -o /tmp/_t.aiff "$dev" && afconvert -f WAVE -d LEI16@16000 -c 1 /tmp/_t.aiff "wav/${id}__lekha_dev.wav"
  for v in "Rishi (English (India))" "Veena (Enhanced)" "Tara" "Aman"; do
    tag=$(echo "$v" | cut -d' ' -f1 | tr 'A-Z' 'a-z')
    say -v "$v" -o /tmp/_t.aiff "$roman" && afconvert -f WAVE -d LEI16@16000 -c 1 /tmp/_t.aiff "wav/${id}__${tag}_rom.wav"
  done
done < sentences.tsv
ls wav | wc -l
