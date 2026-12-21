# Firebase Realtime token gateway

This Edge Function verifies Firebase ID tokens for project `peoplehub-bdc03`, resolves `profiles.firebase_uid` to the linked Supabase profile UUID, and signs an eight-minute JWT with a dedicated HS256 signing key. The JWT contains `sub=<profile UUID>` and `role=authenticated`; it never uses or returns the service-role key.

Required server-side Edge Function secrets:

- `SUPABASE_URL` (provided by Supabase)
- `SUPABASE_SERVICE_ROLE_KEY` (provided by Supabase; profile lookup only)
- `FACEHUB_REALTIME_JWT_SECRET` (a high-entropy shared secret, at least 32 characters)

**Signing-key setup is a prerequisite to deployment.** Import the exact same shared secret as an HS256 JWT signing key in Supabase Auth > JWT Signing Keys, and ensure that key is accepted by the project before enabling the gateway. Store the secret in Edge Function Secrets under `FACEHUB_REALTIME_JWT_SECRET`. Do not use the legacy `SUPABASE_JWT_SECRET` environment variable name: Supabase reserves the `SUPABASE_*` namespace for platform variables. Never commit or expose the shared secret.

The Android app calls this function with its Firebase ID token, then calls `SupabaseClient.realtime.setAuth(access_token)` before subscribing. Token expiry is eight minutes; refresh before expiry and reconnect/resubscribe.

Gateway config has `verify_jwt = false` because the request is authenticated by explicit Firebase JWT verification in this function.
