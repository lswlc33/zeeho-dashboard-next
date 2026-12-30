# ZeehoCouiApp CarPlay native chain

Migrated from /tmp/CarWithin-upstream at commit 98a21ab9288b5f5bec28f3d5be730fecdfe8bb3a.
The current chain publishes the iAP2 virtual accessory through DirectAccessoryTransport, runs SameDeviceProbe authentication and starts the RTSP/Pair-Verify/CarPlayMediaSession media path. `CarPlaySessionController.shared` is the integration facade.

## Facade

- `start(options: [String:String]) -> Bool`: options include `address`, `ssid`, `password`, `port`, `width`, `height`, `fps`, `codec`, `audio`, `deviceID`, and `name`. It consumes an MFi accessory identity from Keychain, the app bundle (`certificate.p7b`, `leaf.cer`, `private.x963`), or `Documents/IdentityImport`, in that order. The three identity files are committed under `CarPlay/` and copied into the app bundle root by the `ZeehoCouiApp` Resources phase, so installed builds start without any user import step or build-time download.
- `stop() -> Bool`
- `openPreview() -> UIView` / `previewView`: attach to Compose UIView factory.
- `onState: ((Phase, String) -> Void)?`, where Phase raw values are `Idle`, `Starting`, `Connected`, `Streaming`, `Stopping`, `Failed`.
- `onLog: ((String) -> Void)?`
- `onInstrumentVideo: ((CMSampleBuffer, Bool) -> Void)?`: compressed H.264 or HEVC sample with its format description and a random-access flag.

## Xcode integration required

Add all `.swift` files, `DirectAccessoryTransport.m`, `TDSCarKitCrypto.c`, `DirectAccessoryTransport.h`, `TDSCarKitCrypto.h`, and `CarPlay-Bridging-Header.h` to the ZeehoCouiApp target. Set `SWIFT_OBJC_BRIDGING_HEADER` to `ZeehoCouiApp/CarPlay/CarPlay-Bridging-Header.h` (or the equivalent project relative path). Link Network, AVFoundation, UIKit, Security, CryptoKit, CoreMedia, VideoToolbox, and CommonCrypto frameworks as required by the copied upstream files.

Licensing notices are in `Licenses/`; the media, audio, screen, pairing and capability files retain their upstream GPL-3.0-or-later headers.

Protocol notes: the RTSP listener accepts up to eight control connections; each carries its own pairing parser and media session while sharing AirPlay credentials. Pair-Verify M4 is returned in plaintext; the control cipher is installed only after sending M4. Every subsequent RTSP request and response is framed through ControlCipher. Buffered parser bytes are drained after the cipher switch, and media listeners bind to the RTSP peer IPv4 address. `SETUP` requires an encrypted, authenticated session and handles verified-stream refusal with `455`; `/feedback`, `/command`, `TEARDOWN`, and unknown-method `501` follow the upstream receiver behavior.

`H264Surface.enqueue` builds each sample on the main queue and calls the controller before checking local display readiness. The first keyframe marks the source as streaming; it does not confirm instrument output.

For local preview alone, `NativeCarPlayDelegate` leaves the sender off. Its `start-output` action can be queued before the source is ready. Once both conditions hold, the delegate forwards samples to `InstrumentCastServer` for decoding and re-encoding. A successful first send requires a frame pull, a media start and a successful transport write. It does not confirm display on the instrument.
