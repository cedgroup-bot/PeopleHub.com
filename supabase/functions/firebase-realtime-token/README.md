# FACEHUB Firebase Realtime token gateway

This Edge Function verifies Firebase ID tokens for the official Firebase project `facehub-f81c3`, resolves `profiles.firebase_uid` to the linked Supabase profile UUID, and signs an eight-minute JWT using the dedicated private JWK configured for FACEHUB Realtime. The token carries `sub=<profile UUID>` and `role=authenticated`; the service-role key remains server-side and is used only for the Firebase UID-to-profile lookup.

Required server-side Edge Function secrets:

- `SUPABASE_URL` (provided by Supabase)
- `SUPABASE_SERVICE_ROLE_KEY` (provided by Supabase; profile lookup only)
- `REALTIME_SIGNING_JWK` (the private JWK corresponding to the active/accepted Supabase JWT signing key; JSON object with `alg`, `kid`, and private key material)

The function accepts ES256 (P-256) and RS256 private JWKs. It rejects public-only keys, missing key IDs, unsupported algorithms, and mismatched key types. Never put this JWK in Android, web assets, source control, logs, or chat.

The FACEHUB Android app calls this function with its Firebase ID token, then calls `SupabaseClient.realtime.setAuth(access_token)` before subscribing. Token expiry is eight minutes; the client must refresh before expiry and reconnect/resubscribe if the Realtime connection reports an authentication failure.

Gateway config has `verify_jwt = false` because the request is authenticated by explicit Firebase JWT verification in this function. The Supabase Realtime JWT is independently signed with the imported signing key, and Postgres RLS uses its `sub` as `auth.uid()`.
