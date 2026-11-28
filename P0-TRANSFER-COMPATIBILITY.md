# SaveLab Android P0 transfer diagnostics

## Build

The signed Android build is `build/SaveLab-Android-0.4.1-p0-debug.apk`. It uses the existing package ID and signing key, so it can be installed as an update over the existing debug build with `adb install -r`. You can also open the APK from Files on the phone. An update keeps the SaveLab library and worker authorization. The diagnostic screen is under **Home → Transfer diagnostics**.

## Physical PS5 test

1. Put the Android phone and PS5 on the same private Wi-Fi subnet. Open the diagnostic screen and enter the console's current private IPv4 address.
2. Run **1. Socket binding**. The log records all fourteen bind attempts and any native error numbers. A refused low port makes the overall test fail even if the high ports work.
3. Leave the PS5 awake on its home screen and run **2. Active discovery**. Each request uses a different OS-assigned UDP source port. The log records the direct and subnet broadcast requests, the selected PS5's reply bytes and both endpoints. These replies show that the phone can find the console. They do not show that the console can find the phone as a transfer source.
4. Run **3. High command port**. Within 45 seconds, on the PS5 open **Settings → System → System Software → Data Transfer → Continue**. If **SaveLab Port Test** appears, select it. The phone only replies to discovery packets actually received from the selected PS5. For a pass, the app must record an advertisement and an incoming connection from that PS5 on TCP 11004. An observed connection on TCP 1004 after an advertisement fails the high-port check. A timeout remains unverified. Cancel the PS5 screen when the check ends.
5. Run **4. Data port** with the same PS5 menu procedure. The observer records any incoming callbacks to TCP 11005 or 1005. It closes the high command connection before authentication, so an absent data connection is inconclusive. Stop if the remaining check would require starting a save transfer.
6. For **5. Standard account approval**, leave Data Transfer and return to the PS5 home screen. Authorize SaveLab's GarlicSaves installation through Home if needed, then enter your decimal PSN account ID in the diagnostic screen and run the test. If prompted, briefly press the physical power button and release at the beep. This uses the existing outbound PS5 approval path and closes immediately after approval. It does not request a catalogue or save. A pass establishes the outbound baseline only. The high-port inbound authentication test remains unverified.
7. Use **Export diagnostic log** to save a text file. It contains timestamps, results, endpoints and discovery datagrams in hex. Discovery datagrams can contain a device name and identifier. PSN account IDs, worker keys and authentication payloads are excluded. Use **Stop listeners** to cancel or **Reset results and listeners** to also clear the current log.

## GarlicTransfer v0.4.0

- `DT_PORT` sets the command listener and the advertised `host-request-port`. `DT_DATA_PORT` sets the data listener and defaults to the initial command port plus one in the source code. `DT_DISCOVERY_PORT` sets where the source binds UDP and defaults to 1006. The existence of these settings does not establish how a real PS5 handles alternate ports.
- `discovery_server()` waits for the console to send discovery datagrams to its listener. Replies advertise the command port. The launch reply and `console_info()` carry the source address. Neither explicitly advertises the configured data port.
- `dt_pair.py` also listens for discovery, checks the expected console IP, and validates an encrypted request before storing pairing material. The temporary port observer does not pair or open an authenticated server session. The outbound baseline reuses SaveLab's original account approval function.

[GarlicTransfer source](https://github.com/earthonion/GarlicTransfer/blob/v0.4.0/poc/dt_source.py) · [GarlicTransfer pairing](https://github.com/earthonion/GarlicTransfer/blob/v0.4.0/poc/dt_pair.py) · [Sony Data Transfer](https://www.playstation.com/en-au/support/hardware/transfer-games-saved-data-ps4-ps5/)

## Compatibility report — 27 November 2026

| Check | Evidence |
| --- | --- |
| Build and signature | PASS. APK compiled and the Android signing tool verified it. |
| Vivo Android socket matrix | FAIL at the stock low ports. IPv4 and IPv6 TCP 1004/1005 and UDP 1006 each returned errno 13, EACCES. TCP 11004/11005, UDP 11006 and UDP ephemeral binding passed on both address families. |
| Physical PS5 active discovery control | PASS from the Windows test host. The real console returned HTTP 200 and firmware `14230000` to both direct and subnet broadcast requests. Both responses came from UDP 1006 and arrived at separate ephemeral sender ports. The raw capture is `build/P0-physical-ps5-discovery-control.txt`. |
| Vivo active discovery | PASS. The physical PS5 sent a 158-byte reply from UDP 1006 to the phone's ephemeral port for both direct and broadcast requests. The reply identified firmware 14.23. |
| PS5 source discovery and high command callback | UNVERIFIED. The Vivo opened TCP 11004 and UDP 11006. UDP 1006 and TCP 1004 were denied. The app received no usable discovery request, sent no advertisement, and received no TCP callback. During this check the user reported a GarlicTransfer entry on the PS5. The Windows GarlicTransfer backend was independently verified listening on TCP 1004/1005 and UDP 1006. |
| PS5 data callback on 11005 | UNVERIFIED. The phone opened TCP 11005, but received no usable discovery packet and no data callback. TCP 1005 was denied. No data phase was initiated. |
| Account approval | PASS for the original outbound flow. The PS5 requested a physical power-button approval. After approval it returned `0x00` and the app closed the session before requesting metadata. High-port inbound approval remains unverified. |
| Installation on the Vivo | PASS. After Wireless ADB reconnected, `adb install -r` updated the existing install. Home still showed worker authorization and Send still showed the original GTA VI backup with 8 containers. |
| Log export | PASS. The Vivo wrote the diagnostic text file through Android's document picker. The exported file was copied to the workspace. |

No console save transfer, download, or deletion was performed. High-port restoration has not been established.

The Vivo log is `build/P0-vivo-physical-diagnostic.txt`. The Windows control is independent evidence and is not used to mark any Android result as passing.
