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

For Android development use JDK 17, Gradle 8.11.1 and the Android SDK. See app/build.gradle.kts for SDK targets and live/ci.sh for the order of preparation, tests and packaging. This source snapshot includes the three launcher layers directly. It omits private runner configuration, signing material and prebuilt models. The reference CI script is deliberately gated, not a one-command build. No production signing setup is included.

## Licensing
This review snapshot does not grant a license to the project's original code or art yet. Third-party notices and terms remain applicable. See tinyasr/src/main/assets/tinyasr, bench/native/NOTICE.txt, mt/licenses, mt/notices and mt/audio. Review terms before redistribution.
