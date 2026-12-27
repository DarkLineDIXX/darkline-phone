# Synthetic SIP integration acceptance

This opt-in Android instrumentation test uses the real DarkLine service, Liblinphone SDK, Android Keystore and recording archive. It calls only an isolated Asterisk fixture running on the **same disposable emulator host**. No PSTN, carrier gateway, external SIP account, real phone number, public participant, or user recording is involved. The credentials and endpoint are intentionally synthetic. Legacy TCP/RTP is explicit for this isolated fixture; it is **not** a deployed security configuration.

## Running on GitHub Actions

Use the existing Android emulator workflow (API 29 and 37.2, x86_64). Before the emulator action, install the real PBX from the Ubuntu runner's package repository:

```sh
sudo apt-get update
sudo apt-get install -y --no-install-recommends asterisk
```

Then in `reactivecircus/android-emulator-runner`'s `script`, after the ordinary smoke test:

```sh
bash scripts/sip-test/run.sh
```

Do not use the `-noaudio` emulator flag for this acceptance test: it exercises actual SDK audio stream creation and recording. For a local run, use a disposable Linux emulator and explicitly set `DARKLINE_DISPOSABLE_EMULATOR=1` (the script refuses non-emulator targets and requires passwordless `sudo` for temporary fixture-port firewall rules). Never point it at a personal phone or a production PBX. Asterisk signaling listens only on `127.0.0.1:15060`, the fixed-command controller only on `127.0.0.1:15061`, and the app uses Android Emulator's special host alias `10.0.2.2`. The script checks those actual listening sockets before testing and temporarily blocks non-loopback ingress to fixture SIP/control and RTP ports (22000–22020). The PBX runs under a unique unprivileged UID denied all non-loopback IPv4 and IPv6 egress, not just known SIP/RTP ports; the runner’s normal Asterisk user is untouched. It installs no public addresses and does not modify the host's normal Asterisk configuration: a scratch config/process, dedicated fixture UID and temporary rules are cleaned on exit. The SIP dialplan contains only the literal synthetic `tone-test` endpoint and an internal inbound extension. It has no trunk, wildcards, fallthrough, forwarding or external registration.

Ordinary `connectedDebugAndroidTest` skips this case using a JUnit assumption unless explicitly passed the `sipLoopback=true` instrumentation runner argument. The script runs only this test class and supplies that argument, then checks a fresh XML testcase actually exists and is not skipped or failed. Its own emulator-fingerprint guard and non-existent-credentials/idle-service checks protect against accidentally overwriting an existing account.

## What succeeds only if genuinely exercised

1. Grant Android telephony state, microphone, Android 17 local-network permission and (when required) notification permissions through `UiAutomation` on the test emulator. Launch the actual foreground activity, save a synthetic profile in the real Keystore, start the actual foreground SIP service, and wait for digest registration. Ask the PBX controller to independently confirm the AOR contact.
2. Dial the literal `tone-test` endpoint. Require `StreamsRunning`. Use the actual call action to start recording, capture the PBX-generated 997 Hz tone, end the call and require both ends idle. Read the just-committed encrypted archive entry via its normal export API. A PCM-frequency analysis requires sustained coherent 997 Hz energy; noise, silence, or an injected file cannot satisfy this test.
3. The host controller asynchronously queues a PBX-originated call to the single synthetic AOR using Asterisk's actual CLI. Wait until Android's active SIP service enters incoming state. A stale token from the first call must not answer or end it. Accept the valid token, require real connected streams, mute and unmute, then hang up and require both ends idle.
4. Cleanup in `finally`: terminate the real test service, erase only the synthetic profile and new fixture recordings, restore the recording/answering flags; stop the scratch host PBX/controller and remove the temporary firewall rules. Upload only `app/build/sip-test/`, Gradle test XML and reports. Logs contain only synthetic numbers/addresses.

This does **not** establish TLS/SRTP, mobile carrier calls, microphone signal quality, lockscreen and background delivery, Bluetooth behavior, recording compatibility on physical devices, or answering-machine greeting interoperability. Separate acceptance tests are required for each. On target SDK 37, LAN access is an explicit Android runtime permission; the test grants it only on the disposable emulator, using the same manifest permission a user grants for a local PBX. Public SIP does not require LAN access. A real PBX run may reveal an SDK/media/NAT defect and must fail rather than manufacture a passing result. The fixture and test are not claimed to have run successfully until the emulator CI records an actual passing test (not skipped).

## Primary references

- [Android Emulator networking / host alias](https://developer.android.com/studio/run/emulator-networking)
- [Asterisk res_pjsip configuration](https://docs.asterisk.org/Certified-Asterisk_20.7_Documentation/API_Documentation/Module_Configuration/res_pjsip/)
- [Asterisk PJSIP behind NAT](https://docs.asterisk.org/Configuration/Channel-Drivers/SIP/Configuring-res_pjsip/Configuring-res_pjsip-to-work-through-NAT/)
- [CLI originate](https://docs.asterisk.org/Operation/Asterisk-Command-Line-Interface/Creating-and-Manipulating-Channels-from-the-CLI/)
- [PlayTones synthetic signal generator](https://docs.asterisk.org/Latest_API/API_Documentation/Dialplan_Applications/PlayTones/)
