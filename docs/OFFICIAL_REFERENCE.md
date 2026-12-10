# Original display, independent map (V0.7)

Reference: user-supplied Royal Enfield Android APK 10.1.28(15), static inspection only.
The original app's NavigationRootFragment b3/M0/z1/e0 handlers associate zoom in/out/recenter/stop with 0x13/0x14/0x15/0x12. These are applied to existing map controls without changing the existing button acknowledgement.
A 5 fps / 204.8 kbps profile was observed in the official APK. It is an optional reference, not a measured compatible limit.
The existing independently implemented session, authentication, control and RTP layout remain unchanged.
The projected map contains no fabricated tachometer or other ECU instrument overlays. No telemetry capture UI or callback is enabled. Native display mode and whether the actual tachometer remains visible in projection must be verified on the physical bike. No new command to alter firmware or the instrument display is sent.
