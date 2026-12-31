# Voice Pebble

An experimental offline Android voice notebook for Vietnamese and English. Live mode pairs recognized speech with translations. The app runs local recognition and translation; preparation of the development environment downloads dependencies and models.

**Preview, not for important notes.** Editing the original text after hand-correcting a translation can replace the correction on save. Recognition may miss names, numbers and negations. Test with synthetic content.

## Source layout
- app: Android UI, storage and recording
- bench/core: shared transcript and translation logic, including replay fixtures
- tinyasr and mt: native dependencies, models and attribution
- live: packaging and artifact validation
- mt/audio: 20 test recordings, provenance, transformations and credits in manifest.tsv and AUDIO-NOTICE.txt

## Local checks
From the project root with Python 3.11+:
    python3 -I live/test_live.py
    python3 -I bench/test_bench.py
    python3 -I mt/audio/verify.py

For Android development use JDK 17, Gradle 8.11.1 and the Android SDK. See app/build.gradle.kts for SDK targets and live/ci.sh for the order of preparation, tests and packaging. This source release includes the three launcher layers directly. It omits private runner configuration, signing material and prebuilt models. The reference CI script is deliberately gated, not a one-command build. No production signing setup is included.

## License and third-party materials

The project's original source code is available under the [MIT License](LICENSE). The MIT grant does not cover the Voice Pebble name or launcher artwork, third-party software, model weights, datasets, recordings or derived sample text.

- [Audio credits and licenses](mt/audio/AUDIO-NOTICE.txt) and [per-sample provenance, edits and hashes](mt/audio/manifest.tsv) apply to the included development fixtures. Retain attribution and any applicable share-alike terms when redistributing them. The clips are test inputs, not personal notebook data.
- [Recognizer notices](tinyasr/src/main/assets/tinyasr/NOTICE.txt), [native bridge notices](bench/native/NOTICE.txt), [translation notices](mt/notices) and [licenses](mt/licenses) document upstream terms. Patches to third-party projects remain subject to their applicable licenses.
- Model weights and compiled Android packages are not distributed here. Check the upstream terms separately before packaging a build.

## Reporting bugs

Use synthetic examples. Include the build version, language direction and steps to reproduce. Do not post private recordings, transcripts, credentials, or unredacted device logs.
