# Himalayan Connect 450 Google - V0.1-base

Base: himalayan-v0.18, commit e89701446d0c6379c2615db83787bbff01e102be. Independent Android application ID com.opendash.app.google (debug adds .mui3). Separate installation, storage, permissions and pairing from OSM. Optional Firebase needs a separate matching Android registration; do not reuse the original google-services.json.

## Status
This is an isolated baseline, NOT a working Google navigation release. All existing map, search and routing behavior is still OSM-based. No Google Maps Platform dependency, credentials, billing, or API calls have been enabled. Do not advertise the Google provider as available. No changes to the frozen protocol, session, Wi-Fi, codec, RTP, battery trials, FPS or interpolation.

## License gate
Official Navigation SDK docs explicitly describe a small two-wheeled vehicle display and background navigation through a turn-by-turn feed. The SDK policies also limit use to commercial applications. Obtain written clarification from Google for the intended personal/open-source use and the existing built-in Tripper TFT projection, including map/video projection rights. General terms restrict use with embedded vehicle systems; the Maps SDK Android exception is conditional and does not itself license the other APIs. Do not assume the commercial SDK is authorized for this project or that map snapshots can be streamed continuously. No unofficial tiles, scraping, persistent Google content cache, or Google route overlay on OSM. Keep Google attribution visible on every relevant display; no clipping. Do not combine Google and OSM content in the same navigation experience. No user data or secrets in logs or the repository.

References (reviewed 2026-12-11):
- https://developers.google.com/maps/documentation/navigation/android-sdk/policies
- https://developers.google.com/maps/documentation/navigation/android-sdk/intro-custom-nav
- https://developers.google.com/maps/documentation/navigation/android-sdk/tbt-feed
- https://cloud.google.com/maps-platform/terms/maps-service-terms
- https://developers.google.com/maps/documentation/navigation/android-sdk/real-time-disruptions
- https://developers.google.com/maps/documentation/navigation/android-sdk/pricing
- https://developers.google.com/maps/documentation/places/android-sdk/usage-and-billing
- https://developers.google.com/maps/billing-and-pricing/pricing

## Implementation plan after authorization
1. Navigation SDK replaces MapLibre/OSM map, routing and guidance in the Google experience; prototype headless turn-by-turn guidance before attempting full map projection. Only project via documented/authorized mechanisms. Keep transport and H.264/RTP protocol untouched (PROTOCOL_FREEZE.md). Map rendering and guidance adapters remain separate.
2. Places SDK (New) autocomplete with location bias (BR by default; worldwide optional), debounce 800 ms, minimum 4 characters, cancellation of stale UI results, session token and minimal selected fields. Resolve coordinates only for the selected destination; no polling or bulk cache. Nearby Search only on explicit action, not each GPS update.
3. Retain DashKeepAliveService location/connectedDevice lifecycle. Existing DashWifiManager binds individual sockets to the dash Wi-Fi, not the process; preserve internet over validated cellular/default network. Verify SDK network, screen-off updates, reconnect, and no duplicate location tracking. Do not allow old frames or guidance to present as live when stale.
4. Preserve V0.17 selectable 4/5/8/12/15/20/30 FPS (fresh default 8), thermal/ACK fallback, optional interpolation (default off); V0.18 idle delay 0–120 s, default 4 s, and idle cap 2 FPS. FPS is independent of API requests. Keep GPS truth separate from visual prediction. Preserve settings-only device-wide battery %/h, 1-minute samples, minimum 10 minutes, recommended 30–60 minutes; no added wake lock for measurement.
5. Live traffic and rerouting via Navigation SDK. Incident prompts in official UI do not establish that every incident is available in the external feed; inspect API and license before projecting, never scrape. Prioritize safety-critical freshness and clear unavailable state. Navigation Connect API is a distinct backend trip tracking product, not a drop-in TFT feed.
6. Cost controls: disabled by default until authorization and a dedicated Cloud project with billing/quota restrictions. Suggested initial per-device daily caps 10 destination requests, 100 autocomplete, 10 selected-place details, 5 Nearby Search; monthly caps 300/3000/300/150 respectively. Count attempts before network dispatch; no auto retries beyond quota and no repeated destination calls on reconnection. Use supported cloud quotas with margin, restricted package/signing-cert keys, API allowlist, monitoring, budget alerts (not hard spending stops), and server-side limits if distributing to multiple users. Free allowances are account/SKU based and subject to changes; device counters cannot guarantee zero charges. No API key in GitHub. The Navigation Request SKU currently includes 1000 destinations/month, Autocomplete Requests 10000/month; other SKUs depend on fields.
7. Acceptance: compare screen-off trials against V0.18 and official RE app with matched phone, route, network, thermal state, FPS and duration; repeat at least three times. Test stops and movement, 2 FPS recovery, loss/reconnect, GPS loss, internet loss, denied consent, quota limit, and incident availability. Do not claim savings or compatibility until physical validation.

## CI
Build debug APK and unit tests with existing baseline workflow, independently named artifact. No merge back into the OSM branch. No APK or CI result is claimed until the run finishes.
