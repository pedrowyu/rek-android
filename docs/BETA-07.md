# Beta 07 — Voice during calls (VOICE_RECOGNITION rule)

## Evidence from Beta 06 (user video + report)
- 0–27 s before the call: mic audio present.
- 27 s: joined Discord voice; Discord shows the speaking ring, so friends heard the user (guard worked).
- 27–66 s: exact digital zeros in REK's track. Report: source MIC, input device types 15 (built-in mic) and 22 (USB headset), 69 silenced checks, rotation to VOICE_RECOGNITION happened late.
- Internal audio: -120 dBFS. Discord voices are call audio (USAGE_VOICE_COMMUNICATION), not capturable by ordinary apps.

## Android rule (AOSP source, AudioPolicyService::updateUidStates_l)
For an accessibility-service UID: capture is allowed if no privacy-sensitive capture/call blocks it, or if the accessibility UID is "on top" (process state TOP..BOUND_FOREGROUND_SERVICE) and the source is VOICE_RECOGNITION or HOTWORD. Any bound accessibility service's UID is registered (AccessibilityManagerService.updateServicesLocked). REK runs a foreground service while recording.

## Change
Call chain VOICE_RECOGNITION > MIC (> UNPROCESSED if supported), same input device as the call, dead-audio detection and repeated rotation. Per-source segment lines in the report show whether audio arrived.

## Test
Same as Beta 06 test 1. In the report, look for a segment line `VOICE_RECOGNITION | dev 22 | call=true` with non-zero audio well above 0%.
