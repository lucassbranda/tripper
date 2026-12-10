# V0.8 experimental native display compatibility

Source: RoyalEnfield.apk provided by the owner, version 10.1.28(15), classes10.dex static analysis.
- Lbluconnect/lim; b0 -> Q -> O: inbound 09/07, 55 maps to true, AA false; NavigationRootFragment.Y publishes the Boolean and NavigationFragment.m9 labels true analog, false digital.
- NavigationFragment.E6 -> xa -> l3e.run -> c5 -> ya sends 06 05 00 01 AA (projection off). The exact runtime continuation is not established. Pausing video on analog and resuming with existing projectionFrame/projectionOn on digital is an **experimental** interpretation, not a claim of exact original behavior.
- NavigationRootFragment.z1 (recenter) sends 06 0C 00 01 30 before 06 80 00 01 15. The optional profile reproduces that sequence.
- Auth, socket targets, original 4 Hz heartbeat when projecting, RTP packetization, ACK and navigation-entry sequence are unchanged in the default profile.
- Experimental profile is disabled by default. It gates RTP and projection keepalive after a native analog event; route data continues with projection flag off. Resume requests a new IDR. No commands to vehicle ECU or firmware. No OEM branding, signing keys, or app code copied. Native mode toggling must be validated on stationary bike; disable and reconnect if projection does not return.
- No RPM decoding; removed telemetry decryption and diagnostic collection. Static analysis does not prove the instrument cluster composites RPM with projection.
