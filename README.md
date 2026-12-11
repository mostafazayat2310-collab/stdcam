# StudioCam

Camera app for content creators: 1080p30 video with a studio-grade audio chain.

- **MIC modes**: Raw / Studio (DSP noise removal + broadcast chain) / AI (RNNoise neural noise removal + broadcast chain)
- **REVERB**: Off / Hall / Cathedral (band-limited, pre-delayed so Quran / nasheed stays clear)
- Front / back camera, live level meter, saves to `Movies/StudioCam`

## Build
1. Push this folder to a GitHub repo (branch `main`).
2. Open the **Actions** tab -> *Build APK* -> download the `StudioCam-apk` artifact.

## Tuning (all in `dsp/Dsp.kt`)
- Noise removal strength: `OVER_SUBTRACTION`, `FLOOR` in `SpectralDenoiser`
- Pro voice: `ProVoiceChain` (EQ gains, compressor)
- Reverb: `StudioReverb.setPreset` (feedback `fb`, damping `damp`, wet level `wet`)

Note: the noise suppressor removes steady noise (wind, traffic hum, fans, AC) very well;
sudden sounds (horns, bangs) are reduced but not fully removed.
