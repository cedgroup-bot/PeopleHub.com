# Firebase Realtime token gateway

This Edge Function verifies Firebase ID tokens for project `peoplehub-bdc03`, resolves `profiles.firebase_uid` to the linked Supabase profile UUID, and signs an eight-minute JWT with the Supabase project's **legacy JWT signing secret**. The JWT contains `sub=<profile UUID>` and `role=authenticated`; it never uses or returns the service-role key.

Required server-side Edge Function secrets:

- `SUPABASE_URL`
- `SUPABASE_SERVICE_ROLE_KEY` (profile lookup only; never returned)
- `SUPABASE_JWT_SECRET` (legacy JWT secret currently accepted by the project's Realtime service)

Do not deploy until the project signing-key mode is confirmed. If the project has rotated to an asymmetric signing key and revoked the legacy JWT secret, this HS256 approach is not valid. Import a dedicated signing key and use its private key server-side instead. The Android app must call this function with its Firebase ID token, then call `SupabaseClient.realtime.setAuth(access_token)` before subscribing. Token expiry is eight minutes; refresh before expiry and reconnect/resubscribe.

Gateway config has `verify_jwt = false` because the request is authenticated by explicit Firebase JWT verification in this function.
