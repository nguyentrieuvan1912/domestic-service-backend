#!/bin/sh
set -eu

if [ "${1:-}" != -i ]; then
    exec /usr/bin/ffmpeg "$@"
fi

source=$2
for output do :; done
case "$source:$output" in
    /voice-tmp/whisper-server-*.wav:/voice-tmp/whisper-server-*.wav_temp.wav) ;;
    *) exit 1 ;;
esac

# Suppress low-frequency rumble and steady background noise before Whisper runs VAD.
voice_filter='aformat=sample_rates=16000:channel_layouts=mono,highpass=f=90,lowpass=f=7400,afftdn=nr=17:nf=-42:tn=1'
if [ "${WHISPER_VOICE_DEVICE:-cpu}" = cuda ]; then
    # Silero runs on CPU. Avoid a GPU synchronization for each 32 ms speech-detection frame.
    filtered="${output%.wav}.filtered.wav"
    cleanup() {
        result=$?
        rm -f -- "$filtered"
        if [ "$result" -ne 0 ]; then rm -f -- "$source" "$output"; fi
    }
    trap cleanup EXIT
    if ! timeout 8s /usr/bin/ffmpeg -nostdin -loglevel error -protocol_whitelist file,pipe \
        -i "$source" -y -t 30 -af "$voice_filter" -c:a pcm_s16le "$filtered"; then
        exit 1
    fi
    speech=$(timeout 5s /app/build/bin/whisper-vad-speech-segments --no-prints --threads 2 \
        --vad-model /models/ggml-silero-v6.2.0.bin --vad-threshold 0.58 --vad-min-silence-duration-ms 350 \
        --vad-speech-pad-ms 180 --file "$filtered" 2>/dev/null)
    # Whisper already pads short clips. Keep their quiet edges unless VAD finds a long pause.
    # The filtered file is 16 kHz mono PCM16 (32,000 bytes/s plus a small WAV header).
    bounds=$(printf '%s\n' "$speech" | awk -v bytes="$(wc -c < "$filtered")" '
        /^Speech segment [0-9]+: start = [0-9.]+, end = [0-9.]+$/ {
            if (count++ == 0) first = $6 / 100 - 0.18
            last = $9 / 100 + 0.18
        }
        END {
            if (!count) exit 1
            duration = bytes / 32000
            if (duration <= 5 && first <= 0.35 && duration - last <= 0.75) print "keep"
            else printf "%.3f %.3f", (first < 0 ? 0 : first), last
        }
    ')
    if [ "$bounds" = keep ]; then
        mv -- "$filtered" "$output"
        exit
    fi
    # Trim only the outside of longer or poorly aligned clips. Keep all interior pauses.
    timeout 5s /usr/bin/ffmpeg -nostdin -loglevel error -ss "${bounds% *}" -to "${bounds#* }" \
        -i "$filtered" -y -c:a pcm_s16le "$output"
    exit
fi

if ! timeout 15s /usr/bin/ffmpeg -nostdin -loglevel error -protocol_whitelist file,pipe \
    -i "$source" -y -t 30 -af "$voice_filter" -c:a pcm_s16le "$output"; then
    rm -f -- "$source" "$output"
    exit 1
fi
