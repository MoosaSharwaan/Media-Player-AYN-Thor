# speech: subtitles from a video's sound (D58)

Make English subtitles, from the player's Start menu, runs here, on the Thor:

1. **Read the sound.** FFmpeg 6.0 (LGPL 2.1+) opens the video through the file descriptor Android
   gives the app, picks the audio track playing (by its language tag), decodes it and mixes it to
   16 kHz mono. MKV, MP4, AVI, TS, FLV, OGG and the common audio codecs, AC3/DTS/TrueHD included.
2. **Find the speech.** Silero's voice detector (MIT) marks where people talk; music, effects and
   quiet are never given to Whisper, so it can't invent lines there.
3. **Listen.** [whisper.cpp](https://github.com/ggml-org/whisper.cpp) v1.9.6 (MIT) with OpenAI's
   Whisper Small (MIT, 5-bit, 190 MB) writes each stretch of speech in English, translating as it
   listens when the speech isn't English. Times come from the stretch, so lines start with the voice.

The models are downloaded once, the first time the button is pressed (D32), and checked against
their SHA-256. Nothing here runs unless that button is pressed.

## Building

`src/main/jniLibs/arm64-v8a/libspeechJNI.so` is committed, so normal builds need neither the NDK
nor the sources. To build it again:

```
git clone --depth 1 --branch release/6.0 https://github.com/FFmpeg/FFmpeg
git clone --depth 1 --branch v1.9.6 https://github.com/ggml-org/whisper.cpp
sdkmanager "ndk;27.0.12077973"
speech/build.sh android <NDK> <FFmpeg> <whisper.cpp>
```

Only the one JNI function is exported, so this FFmpeg never meets the player's (`ffmpeg/`).

## Testing the same code on a PC

```
speech/build.sh host <FFmpeg> <whisper.cpp>
speech/build-native/host/speech_cli episode.mkv ggml-small-q5_1.bin ggml-silero-v5.1.2.bin ja,jpn 4   # SRT on stdout
SP_TRANSLATE=1 speech/build-native/host/speech_cli …   # as the app runs it: English out
```

The models: `https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin` and
`https://huggingface.co/ggml-org/whisper-vad/resolve/main/ggml-silero-v5.1.2.bin`.
