# TURN credential gateway

The endpoint verifies the same Firebase project, issuer, audience, RS256 signature, and verified-email claim as the FaceHUB Firebase profile gateway. It resolves the Firebase UID through `profiles.firebase_uid`, then checks that the linked profile is a caller or callee on the supplied `call_id` and that the call status is `ringing` or `accepted`.

The TURN username is based on the linked Supabase profile UUID. The service-role key, Metered API key, and Coturn shared secret remain server-side Edge Function environment variables. The endpoint does not accept a client-supplied profile ID.

The current database does not have a block-list table, so this endpoint intentionally does not query one. Call authorization is based on the persisted call session and its two participants.

The function requires a Firebase bearer token, not a Supabase Auth access token. The Supabase gateway JWT verification is disabled for this function because Firebase verification is performed explicitly inside the function. Do not deploy until the function's CI checks pass and a two-account test confirms valid and invalid call participants are handled correctly.
