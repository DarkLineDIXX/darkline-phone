# Human voice reference for the local microphone / software filter test

DarkLine Phone 1.2 bundles a short, **non-musical** public-domain human Russian and English voice recordings for repeatable local comparisons.

## Russian reference

- Reader: Anastasiia Solokha (Anastasia Solokha), volunteer reader at LibriVox.
- Text: Alexander Blok, «Ночь, улица, фонарь, аптека» (1912).
- Recording: Multilingual Short Works Collection 012, section 02, [LibriVox collection](https://librivox.org/multilingual-short-works-collection-012-by-various/).
- Source file: [msw012_02_nochulitsafonarapteka_blok_sap_128kb.mp3](https://www.archive.org/download/multilingual_short_works_collection_012_1403_librivox/msw012_02_nochulitsafonarapteka_blok_sap_128kb.mp3); checked SHA-256 `c0fae5807e08a36d3d3fa4d828c23d61d5bce18eb175fe0efad1e043f2799026`.
- Status: LibriVox dedicates volunteer recordings to the public domain. The poem is by Alexander Blok (d. 1921) and was published in 1912.
- Adaptation: excerpt from 31.35–33.85 s, mono, 16,000 Hz signed 16-bit LE PCM, gain and fades applied to the spoken excerpt before adding exactly 250 ms of silence at each end. Total 3.00 s / 48,000 samples / 96,000 decoded PCM bytes.
- Included resource: `app/src/main/res/raw/voice_ru_reference.txt` (single Base64 line, 128,000 ASCII characters plus newline; not a downloaded dependency or hidden media file).
- Decoded SHA-256: `8303a801867ba7a48a3facdf33247815bc643d05c656e808a79ffd3909769235`.

## English reference

- Reader: Deborah Stafford, volunteer reader at LibriVox.
- Text: William Wordsworth, *I Wandered Lonely as a Cloud*.
- Recording: section 03, [LibriVox collection](https://librivox.org/i-wandered-lonely-as-a-cloud-by-william-wordsworth/).
- Source file: [wandered_lonely_wordsworth_djs.mp3](https://www.archive.org/download/wandered_lonely_as_a_cloud_librivox/wandered_lonely_wordsworth_djs.mp3); checked SHA-256 `37668c625db2b99297eaaf81b1edbeeeb0fba457b06293e2db455e16e04ada92`.
- Status: LibriVox recording and poem are public domain.
- Adaptation: excerpt from 24.0–26.5 s, 85 Hz high-pass to remove hum, gain and fades applied before exactly 250 ms of silence at each end; otherwise identical PCM format and total size to the Russian recording.
- Included resource: `app/src/main/res/raw/voice_en_reference.txt` (single Base64 line, 128,000 ASCII characters plus newline).
- Decoded SHA-256: `d5f0c5ecc4c92f3c90fb1fdfe8bd88ad9686e5ea09806ef02371b6abc869ac56`.

The app defaults to the reference language matching the Russian or English interface, with an explicit selector. The app bounds the encoded read, verifies the exact decoded digest and mixes deterministic original broadband noise in RAM. The same source and noise are used for each intensity; the app reports dBFS only in known noise-only intervals inside the padded silences. A measurement is not speech quality, recognition accuracy, or SIM-call SNR. If the bundled recording cannot be validated, the optional fallback is expressly labeled a synthetic speech-like test pattern. No online access, microphone permission for reference playback, file creation, or TTS is used for the reference.

Actual local microphone and Android NoiseSuppressor tests remain a separate opt-in operation. System suppression is binary for the app's own AudioRecord session; the adjustable software attenuation is unrelated to modem/other-app audio. Repeat hardware off/on captures using the same second-device volume and distance. Do not play or record during calls; leaving the screen, locking or a call stops the test.

Attribution and public-domain status do not change the app's GPLv3 terms or third-party library notices.
