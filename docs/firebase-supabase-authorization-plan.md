# Firebase and Supabase authorization plan

## Current boundary

Firebase Authentication remains the only end-user sign-in system. The Android client sends a Firebase ID token to the `firebase-profile` Edge Function. That function verifies the token signature against Google's Secure Token public keys and checks the Firebase project issuer, audience, expiry, subject, and verified-email claim.

The function uses the Supabase service-role key only on the server to find or create the matching `profiles` row. The key must never be added to Android BuildConfig, source control, logs, or an APK.

## Important limitation

The profile endpoint does not authorize the rest of the social API. Firebase ID tokens do not automatically become Supabase PostgREST `authenticated` sessions. The existing table policies are scoped to the Supabase database role `authenticated` and use `private.current_profile_id()` to resolve the caller.

The existing Android `SupabaseClientProvider` sends the Firebase token directly to the Supabase Data API. That is not a supported authorization bridge. Do not use it for new features, and do not solve the problem by granting broad `anon` access or disabling row-level security.

## Existing data model

The social tables reference `profiles.id`:
- `posts.author_id`
- `post_comments.author_id`
- `post_media.uploader_id`
- `post_reactions.user_id`
- `post_shares.user_id`
- `stories.author_id`
- `friendships.requester_id` and `friendships.addressee_id`

The profile-to-`auth.users` foreign key prevents using an independent Firebase identity UUID as the profile ID. The migration in this branch removes only that FK; it does not delete or rewrite existing profiles. The database already has a partial unique index on non-null `profiles.firebase_uid`, so the migration must not create a duplicate index.

## Implemented first gateway slice (not deployed)

The `firebase-profile` function now accepts a strict JSON `action` after verifying the Firebase token and resolving the caller's profile. Comment and reaction actions are implemented in the branch, including input validators, and remain un-deployed pending CI and security verification:
- `profile_get` (default): retrieve or create the caller's profile.
- `profile_update`: update only the caller's `display_name`, `bio`, or `username`, with input validation and duplicate-username handling.
- `feed_read`: return public posts, the caller's own posts, and `friends`-visibility posts from accepted friends only. Deleted posts are excluded and the result is capped at 30.
- `post_create`: create a post with `author_id` forced to the verified caller's profile; only `public` and `friends` visibility are accepted.\n- `comment_read` / `comment_create` / `comment_delete`: read comments only when the caller can view the parent post, create comments as the verified profile, and soft-delete only the caller's own comments.\n- `reaction_toggle`: toggle one of the database-supported reactions (`like`, `love`, `care`, `haha`, `wow`, `sad`, `angry`) for a post the caller can view; return reaction counts and the caller's selected reaction.

The service-role client bypasses RLS, so the function implements these ownership and visibility checks explicitly. This is an initial slice, not a complete replacement for RLS. It has not been deployed, and the Android UI has not yet been wired to these three new actions. Feed author enrichment and rate limiting remain outstanding. Pure input validators have dedicated Deno tests, and a GitHub Actions workflow now runs those tests plus Edge Function type-checking; end-to-end token and database authorization tests are still required.

## Required next phase: remaining social API gateway

Before enabling social features against production data, implement an explicit allowlisted API. Every request must:
1. Verify the Firebase ID token independently (never trust a UID supplied in the JSON body).
2. Resolve the verified Firebase `sub` to exactly one `profiles.id`.
3. Validate the operation and every input field against a strict schema.
4. Enforce the equivalent of the existing RLS rules in server-side queries or carefully designed SQL functions.
5. Scope every read/write to the resolved profile ID and enforce post visibility, friendship status, ownership, story expiry, and parent-record checks.
6. Return only the columns required by the Android UI; never return service credentials.
7. Apply pagination limits, request-size limits, and rate limits.

Initial operations should be limited to profile read/update, public-and-friends feed reads, post creation/edit/delete, comment create/read/delete, reactions, friendship requests/accept/reject, and story create/read/delete. Media upload and realtime messaging require separate authorization designs and must not be treated as covered by this endpoint.

## Deployment gates

- Do not apply the profile migration until the existing profile rows and their references have been backed up and the migration is reviewed.
- Configure `firebase-profile` with platform JWT verification disabled only because the function verifies Firebase JWTs itself.
- Set `SUPABASE_SERVICE_ROLE_KEY` as a server-side Edge Function secret.
- Test valid, expired, wrong-audience, wrong-issuer, invalid-signature, and unverified-email tokens.
- Test concurrent first-login requests and verify the unique Firebase UID constraint prevents duplicates.
- Test that one user cannot read or mutate another user's private records.
- Keep the function and database changes in a test environment until all gates pass.

No production schema change or Edge Function deployment is authorized by this document.
