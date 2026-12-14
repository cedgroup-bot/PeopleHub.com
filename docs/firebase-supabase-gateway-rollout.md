# Firebase-to-Supabase gateway rollout plan

## Current implementation boundary

The `firebase-profile` Edge Function verifies a Firebase ID token and reads or creates one row in `public.profiles`. It does **not** authorize or proxy Feed, Friends, posts, comments, reactions, shares, stories, media, storage, messaging, pages, groups, or notifications.

The Android UI currently contains placeholder content and placeholder action feedback. Do not describe those screens as backed by persistent social data.

## Required gateway contract before production

Every request must:
1. Accept only a Firebase ID token in the Authorization bearer header.
2. Verify the RS256 signature against Google's Secure Token JWKS and validate issuer, audience, expiry, and non-empty subject.
3. Require `email_verified === true` for account operations that require verified email.
4. Resolve the caller's profile using the verified token subject (`firebase_uid`); never accept a caller-supplied profile ID as the acting identity.
5. Validate the request body against a strict per-operation schema, enforce size limits, and reject unknown operations and fields.
6. Apply explicit authorization rules for each resource and action. A Supabase service-role client bypasses RLS, so every authorization check must be implemented in the gateway before any privileged query.
7. Return only selected columns; never return service credentials, raw database errors, or private user data.
8. Add rate limits and abuse controls before public launch.

## Operation rollout order

- Profile: read/create/update own profile; public profile reads with explicit field allowlist.
- Feed: paginated visible posts; create/update/delete own posts.
- Engagement: comments, reactions, and shares with ownership and visibility checks.
- Friends: request, accept, reject, remove, and list with both sides checked.
- Stories: create/list only unexpired stories; delete only own stories.
- Media: issue short-lived, narrowly scoped upload/download access; validate MIME type, size, and ownership. Do not proxy arbitrary Storage paths.
- Messaging, Pages, Groups, Notifications: design and test their schemas and authorization rules before exposing operations.

Do not add a generic table-name / SQL / PostgREST proxy endpoint. Use explicit named operations with server-side validation and authorization.

## Existing account migration warning

The current live database inspection found two profile rows whose `firebase_uid` is null and which correspond to Supabase Auth users. The migration in this branch removes the foreign key from `profiles.id` to `auth.users.id`, enabling Firebase-owned profile UUIDs. It does not map those existing profiles to Firebase identities.

Before applying that migration to production:
- Back up the database.
- Decide whether the two existing rows are disposable test data or require a verified account-linking procedure.
- Never link accounts based only on a user-supplied email string. Require proof of control of both identities or a trusted administrator process.
- Confirm no downstream code assumes every profile ID exists in `auth.users`.
- Apply in a maintenance window and verify all foreign keys referencing `profiles.id`.

## Deployment and validation gates

1. Deploy only to a separate test Supabase project first.
2. Set `SUPABASE_SERVICE_ROLE_KEY` as an Edge Function secret; never place it in Android, GitHub source, or client build configuration.
3. Disable platform JWT verification only for `firebase-profile` because that function performs Firebase JWT verification itself. Keep platform verification enabled for other functions.
4. Test valid, expired, malformed, wrong-issuer, wrong-audience, revoked-user, and unverified-email tokens.
5. Test concurrent first login, duplicate Firebase UID prevention, profile ownership, and account deletion behavior.
6. Verify the Android client no longer sends Firebase tokens directly to the Supabase Data API for any operation.
7. Run Android debug builds and integration tests before merging or publishing.

## Free-tier constraint

The implementation must remain within the current Supabase and Firebase free-plan quotas. Do not enable paid billing, paid Cloud Functions, or a billing trial as part of this work. Confirm current Edge Function and database quota limits in the Supabase dashboard before deployment.
