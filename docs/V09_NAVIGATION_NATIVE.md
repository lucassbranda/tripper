# V0.9 navigation and native cluster isolation

- Top level tabs now pop to the actual Home entry rather than restoring tab state. Consume pending route requests before routing. No sliding transitions for AndroidView/MapLibre; map lifecycle disposal is idempotent.
- The official APK supplied by the user, classes10.dex, NavigationFragment m9/E6/ya and Q6/S7, differentiates analog and digital and explicitly switches projection off/on. No confirmed RPM control command was found. H.264 has no transparent alpha channel.
- Existing projection-only free roam entry previously skipped the complete navigation entry sequence when the rider subsequently started a route. V0.9 reuses the existing known route-entry sequence on that transition. Native-mode events received during handshake are retained. No new unverified control opcode.
- Optional native-only profile: no H.264 encoder or video, normal auth and status, existing nav data with projection flag off. It is a diagnostic/fallback, not full map plus tachometer. Turn glyph remains the currently implemented continue code, not full verified native turn-by-turn. Test physically while stationary. Full simultaneous map and RPM may require a different firmware composition mode; not established.
- No OEM signing, firmware changes or RPM synthesis. Default remains map projection.
