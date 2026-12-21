# Firebase call signaling gateway

Verifies Firebase ID tokens for `peoplehub-bdc03`, resolves `profiles.firebase_uid` to the linked Supabase profile UUID, and uses the server-only Supabase service-role key to enforce call participant authorization.

Actions: `call_create` (direct two-member conversations only), `call_signal` (`offer`, `answer`, `ice_candidate`), `call_accept`, `call_reject`, and `call_end`. Signal payloads are JSON objects capped at 12 KB. The caller can send the initial offer; only the accepted callee can send the answer; either participant can send ICE candidates while the call is ringing or accepted.

The Android client should subscribe to `call_sessions` and `call_signals` with the short-lived `authenticated` JWT from `firebase-realtime-token`. RLS on those tables remains the read authorization boundary. Do not send the service-role key to Android and do not deploy until the endpoint is reviewed and CI passes.
