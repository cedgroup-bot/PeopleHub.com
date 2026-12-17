import { assertEquals } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { validateComment, validatePost, validatePostDestination, validatePostMediaPaths, validatePostMediaUpload, validateProfileMediaPath, validateProfileMediaContent, validatePostMediaContent, validateProfileUpdates, validateReaction, validateStory } from "./validation.ts";

Deno.test("profile updates accept only supported valid values", () => {
  assertEquals(validateProfileUpdates({ display_name: "  Alex  ", bio: " Hello " }), {
    ok: true, updates: { display_name: "Alex", bio: "Hello" },
  });
});
Deno.test("profile updates reject empty names, overlong bio, unsafe usernames and unknown-only fields", () => {
  assertEquals(validateProfileUpdates({ display_name: "   " }).ok, false);
  assertEquals(validateProfileUpdates({ bio: "x".repeat(161) }).ok, false);
  assertEquals(validateProfileUpdates({ username: "name with spaces" }).ok, false);
  assertEquals(validateProfileUpdates({ firebase_uid: "attacker" }).ok, false);
});
Deno.test("profile updates ignore caller-supplied identity and privilege fields", () => {
  assertEquals(validateProfileUpdates({ display_name: "Casey", firebase_uid: "someone-else", id: "00000000-0000-0000-0000-000000000000", role: "admin" }), {
    ok: true, updates: { display_name: "Casey" },
  });
});
Deno.test("username accepts safe punctuation and enforces maximum length", () => {
  assertEquals(validateProfileUpdates({ username: "casey.dev_01" }), { ok: true, updates: { username: "casey.dev_01" } });
  assertEquals(validateProfileUpdates({ username: "x".repeat(31) }).ok, false);
});
Deno.test("post validation trims text and defaults visibility to friends", () => {
  assertEquals(validatePost({ body: "  Hello world  " }), { ok: true, body: "Hello world", visibility: "friends" });
});
Deno.test("post validation rejects blank, oversized, unsupported and non-string visibility", () => {
  assertEquals(validatePost({ body: " " }).ok, false);
  assertEquals(validatePost({ body: "x".repeat(5001) }).ok, false);
  assertEquals(validatePost({ body: "Hi", visibility: "private" }).ok, false);
  assertEquals(validatePost({ body: "Hi", visibility: ["public"] }).ok, false);
});
Deno.test("post creation ignores caller-provided author identity", () => {
  assertEquals(validatePost({ body: "A post", visibility: "public", author_id: "attacker", firebase_uid: "attacker" }), {
    ok: true, body: "A post", visibility: "public",
  });
});
Deno.test("comment validation trims and enforces the 2000 character limit", () => {
  assertEquals(validateComment({ body: "  Nice post  " }), { ok: true, body: "Nice post" });
  assertEquals(validateComment({ body: "   " }).ok, false);
  assertEquals(validateComment({ body: "x".repeat(2000) }).ok, true);
  assertEquals(validateComment({ body: "x".repeat(2001) }).ok, false);
});
Deno.test("reaction validation defaults to like and rejects unsupported values", () => {
  assertEquals(validateReaction({}), { ok: true, reaction: "like" });
  assertEquals(validateReaction({ reaction: "love" }), { ok: true, reaction: "love" });
  assertEquals(validateReaction({ reaction: "admin", user_id: "someone-else" }).ok, false);
});
Deno.test("post destinations default to profile and validate Page or Group UUIDs", () => {
  assertEquals(validatePostDestination({}), { ok: true, destinationType: "profile", destinationId: null });
  assertEquals(validatePostDestination({ destination_type: "other" }).ok, false);
  assertEquals(validatePostDestination({ destination_type: "page", destination_id: "not-a-uuid" }).ok, false);
  assertEquals(validatePostDestination({ destination_type: "group", destination_id: "550e8400-e29b-41d4-a716-446655440000" }), {
    ok: true, destinationType: "group", destinationId: "550e8400-e29b-41d4-a716-446655440000",
  });
  assertEquals(validatePostDestination({ destination_type: "profile", destination_id: "550e8400-e29b-41d4-a716-446655440000" }).ok, false);
});
Deno.test("Story validation trims text, defaults audience, and enforces bounds", () => {
  assertEquals(validateStory({ body: "  A moment  " }), { ok: true, body: "A moment", visibility: "friends" });
  assertEquals(validateStory({ body: " " }).ok, false);
  assertEquals(validateStory({ body: "x".repeat(1001) }).ok, false);
  assertEquals(validateStory({ body: "Hello", visibility: "public" }), { ok: true, body: "Hello", visibility: "public" });
  assertEquals(validateStory({ body: "Hello", visibility: "private" }).ok, false);
  assertEquals(validateStory({ body: 123 }).ok, false);
  assertEquals(validateStory({ body: "Hello", visibility: 123 }).ok, false);
  assertEquals(validateStory({ body: "Hello", visibility: "friends-only" }).ok, false);
});

Deno.test("post media paths must belong to the signed-in Firebase account", () => {
  const uid = "firebase-user_123";
  const own = uid + "/550e8400-e29b-41d4-a716-446655440000.jpg";
  assertEquals(validatePostMediaPaths([own], uid), { ok: true, paths: [own] });
  assertEquals(validatePostMediaPaths(["someone-else/550e8400-e29b-41d4-a716-446655440000.jpg"], uid).ok, false);
  assertEquals(validatePostMediaPaths(["../550e8400-e29b-41d4-a716-446655440000.jpg"], uid).ok, false);
  assertEquals(validatePostMediaPaths(["bad-path"], uid).ok, false);
});
Deno.test("post media paths enforce four unique files maximum", () => {
  const uid = "firebase-user_123";
  const paths = [0, 1, 2, 3].map((n) => uid + "/550e8400-e29b-41d4-a716-44665544000" + n + ".png");
  assertEquals(validatePostMediaPaths(paths, uid).ok, true);
  assertEquals(validatePostMediaPaths([...paths, uid + "/550e8400-e29b-41d4-a716-446655440004.png"], uid).ok, false);
  assertEquals(validatePostMediaPaths([paths[0], paths[0]], uid).ok, false);
});

Deno.test("photo-only posts are valid but empty posts are rejected", () => {
  assertEquals(validatePost({ body: " " }).ok, false);
  assertEquals(validatePost({ body: " ", media_paths: ["firebase-user/550e8400-e29b-41d4-a716-446655440000.jpg"] }), {
    ok: true, body: "", visibility: "friends",
  });
});

Deno.test("post image upload validates supported formats and size limits", () => {
  assertEquals(validatePostMediaUpload({ mime_type: "image/jpeg", size_bytes: 1024 }), { ok: true, mimeType: "image/jpeg", extension: "jpg", sizeBytes: 1024 });
  assertEquals(validatePostMediaUpload({ mime_type: "image/png", size_bytes: 1024 }).ok, true);
  assertEquals(validatePostMediaUpload({ mime_type: "image/webp", size_bytes: 1024 }).ok, true);
  assertEquals(validatePostMediaUpload({ mime_type: "image/gif", size_bytes: 1024 }).ok, false);
  assertEquals(validatePostMediaUpload({ mime_type: "image/jpeg", size_bytes: 0 }).ok, false);
  assertEquals(validatePostMediaUpload({ mime_type: "image/jpeg", size_bytes: 8 * 1024 * 1024 + 1 }).ok, false);
});

Deno.test("profile media paths are restricted to the signed-in user and selected media kind", () => {
  const uid = "firebase-user_123";
  const id = "550e8400-e29b-41d4-a716-446655440000";
  assertEquals(validateProfileMediaPath(uid + "/profile/avatar/" + id + ".jpg", uid, "avatar"), true);
  assertEquals(validateProfileMediaPath(uid + "/profile/cover/" + id + ".webp", uid, "cover"), true);
  assertEquals(validateProfileMediaPath("someone-else/profile/avatar/" + id + ".jpg", uid, "avatar"), false);
  assertEquals(validateProfileMediaPath(uid + "/profile/cover/" + id + ".jpg", uid, "avatar"), false);
  assertEquals(validateProfileMediaPath(uid + "/profile/avatar/../" + id + ".jpg", uid, "avatar"), false);
  assertEquals(validateProfileMediaPath(uid + "/profile/avatar/" + id + ".gif", uid, "avatar"), false);
  assertEquals(validateProfileMediaPath(uid + "/profile/avatar/" + id + ".jpg", uid, "admin"), false);
  assertEquals(validateProfileMediaPath(uid + "/profile/avatar/" + "550e8400e29b41d4a716446655440000" + ".jpg", uid, "avatar"), false);
  assertEquals(validateProfileMediaPath(uid + "/profile/avatar/" + "550e8400-e29b-01d4-a716-446655440000" + ".jpg", uid, "avatar"), false);
  assertEquals(validateProfileMediaPath(uid + "/profile/avatar/" + "550e8400-e29b-41d4-c716-446655440000" + ".jpg", uid, "avatar"), false);
  assertEquals(validateProfileMediaPath(uid + "/profile/avatar/" + id + ".jpg", "firebase-user/123", "avatar"), false);
  assertEquals(validateProfileMediaPath(uid + "/profile/avatar/" + id + ".jpg", "x".repeat(129), "avatar"), false);
});


Deno.test("profile media accepts only matching image signatures and enforces the 8 MB cap", () => {
  const jpeg = new Uint8Array([0xff, 0xd8, 0xff, 0x00]);
  const png = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  const webp = new Uint8Array([0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x50]);
  assertEquals(validateProfileMediaContent(jpeg, "image/jpeg"), { ok: true });
  assertEquals(validateProfileMediaContent(png, "image/png"), { ok: true });
  assertEquals(validateProfileMediaContent(webp, "image/webp"), { ok: true });
  assertEquals(validateProfileMediaContent(jpeg, "image/png").ok, false);
  assertEquals(validateProfileMediaContent(new Uint8Array([1, 2, 3]), "image/jpeg").ok, false);
  assertEquals(validateProfileMediaContent(jpeg, "image/gif").ok, false);
  assertEquals(validateProfileMediaContent(new Uint8Array(0), "image/jpeg").ok, false);
  assertEquals(validateProfileMediaContent(new Uint8Array(8 * 1024 * 1024 + 1), "image/jpeg").ok, false);
});

Deno.test("post media verifies actual JPEG, PNG and WebP signatures", () => {
  const jpeg = new Uint8Array([0xff, 0xd8, 0xff, 0x00]);
  const png = new Uint8Array([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  const webp = new Uint8Array([0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x50]);
  assertEquals(validatePostMediaContent(jpeg, "image/jpeg"), { ok: true });
  assertEquals(validatePostMediaContent(png, "image/png"), { ok: true });
  assertEquals(validatePostMediaContent(webp, "image/webp"), { ok: true });
  assertEquals(validatePostMediaContent(jpeg, "image/png").ok, false);
  assertEquals(validatePostMediaContent(new Uint8Array([1, 2, 3]), "image/jpeg").ok, false);
  assertEquals(validatePostMediaContent(jpeg, "image/gif").ok, false);
  assertEquals(validatePostMediaContent(new Uint8Array(0), "image/jpeg").ok, false);
  assertEquals(validatePostMediaContent(new Uint8Array(8 * 1024 * 1024 + 1), "image/jpeg").ok, false);
});
