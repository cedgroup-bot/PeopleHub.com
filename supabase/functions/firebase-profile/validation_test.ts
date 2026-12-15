import { assertEquals } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { validateComment, validatePost, validatePostDestination, validateProfileUpdates, validateReaction, validateStory } from "./validation.ts";

Deno.test("profile updates accept only supported valid values", () => {
  assertEquals(validateProfileUpdates({ display_name: "  Alex  ", bio: " Hello " }), {
    ok: true,
    updates: { display_name: "Alex", bio: "Hello" },
  });
});

Deno.test("profile updates reject empty names", () => {
  assertEquals(validateProfileUpdates({ display_name: "   " }).ok, false);
});

Deno.test("profile updates reject overlong bio", () => {
  assertEquals(validateProfileUpdates({ bio: "x".repeat(161) }).ok, false);
});

Deno.test("profile updates reject unsafe usernames", () => {
  assertEquals(validateProfileUpdates({ username: "name with spaces" }).ok, false);
});

Deno.test("profile updates reject unknown-only fields", () => {
  assertEquals(validateProfileUpdates({ firebase_uid: "attacker" }).ok, false);
});

Deno.test("post validation trims text and defaults visibility to friends", () => {
  assertEquals(validatePost({ body: "  Hello world  " }), {
    ok: true,
    body: "Hello world",
    visibility: "friends",
  });
});

Deno.test("post validation rejects blank and oversized content", () => {
  assertEquals(validatePost({ body: " " }).ok, false);
  assertEquals(validatePost({ body: "x".repeat(5001) }).ok, false);
});

Deno.test("post validation rejects unsupported visibility", () => {
  assertEquals(validatePost({ body: "Hi", visibility: "private" }).ok, false);
});

Deno.test("post validation accepts public visibility", () => {
  assertEquals(validatePost({ body: "Hi", visibility: "public" }), {
    ok: true,
    body: "Hi",
    visibility: "public",
  });
});


Deno.test("profile updates ignore caller-supplied identity and privilege fields", () => {
  assertEquals(validateProfileUpdates({
    display_name: "Casey",
    firebase_uid: "someone-else",
    id: "00000000-0000-0000-0000-000000000000",
    role: "admin",
  }), {
    ok: true,
    updates: { display_name: "Casey" },
  });
});

Deno.test("profile updates reject non-string values", () => {
  assertEquals(validateProfileUpdates({ bio: { text: "hello" } }).ok, false);
});

Deno.test("username accepts safe punctuation and enforces maximum length", () => {
  assertEquals(validateProfileUpdates({ username: "casey.dev_01" }), {
    ok: true,
    updates: { username: "casey.dev_01" },
  });
  assertEquals(validateProfileUpdates({ username: "x".repeat(31) }).ok, false);
});

Deno.test("post creation never accepts caller-provided author identity", () => {
  assertEquals(validatePost({
    body: "A post",
    visibility: "public",
    author_id: "attacker-controlled-id",
    firebase_uid: "attacker-controlled-uid",
  }), {
    ok: true,
    body: "A post",
    visibility: "public",
  });
});

Deno.test("post visibility rejects non-string values", () => {
  assertEquals(validatePost({ body: "A post", visibility: ["public"] }).ok, false);
});

Deno.test("comment validation trims text and enforces non-empty content", () => {
  assertEquals(validateComment({ body: "  Nice post  " }), { ok: true, body: "Nice post" });
  assertEquals(validateComment({ body: "   " }).ok, false);
});

Deno.test("comment validation enforces the 2000 character limit", () => {
  assertEquals(validateComment({ body: "x".repeat(2000) }).ok, true);
  assertEquals(validateComment({ body: "x".repeat(2001) }).ok, false);
});

Deno.test("reaction validation defaults to like and accepts supported reactions", () => {
  assertEquals(validateReaction({}), { ok: true, reaction: "like" });
  assertEquals(validateReaction({ reaction: "love" }), { ok: true, reaction: "love" });
});

Deno.test("reaction validation rejects unknown values and caller identity fields do not matter", () => {
  assertEquals(validateReaction({ reaction: "admin", user_id: "someone-else" }).ok, false);
});


Deno.test("post destinations default to profile publishing", () => {
  assertEquals(validatePostDestination({}), {
    ok: true,
    destinationType: "profile",
    destinationId: null,
  });
});

Deno.test("post destinations reject unsupported destination types", () => {
  assertEquals(validatePostDestination({ destination_type: "other" }).ok, false);
});

Deno.test("Page and Group destinations require valid UUIDs", () => {
  assertEquals(validatePostDestination({ destination_type: "page", destination_id: "not-a-uuid" }).ok, false);
  assertEquals(validatePostDestination({ destination_type: "group", destination_id: "550e8400-e29b-41d4-a716-446655440000" }), {
    ok: true,
    destinationType: "group",
    destinationId: "550e8400-e29b-41d4-a716-446655440000",
  });
});

Deno.test("profile posts reject a Page or Group destination id", () => {
  assertEquals(validatePostDestination({
    destination_type: "profile",
    destination_id: "550e8400-e29b-41d4-a716-446655440000",
  }).ok, false);
});

Deno.test("Story validation trims text and defaults to friends audience", () => {
  assertEquals(validateStory({ body: "  A moment  " }), { ok: true, body: "A moment", visibility: "friends" });
});

Deno.test("Story validation rejects blank or oversized text", () => {
  assertEquals(validateStory({ body: " " }).ok, false);
  assertEquals(validateStory({ body: "x".repeat(1001) }).ok, false);
});

Deno.test("Story validation accepts public audience and rejects invalid audience", () => {
  assertEquals(validateStory({ body: "Hello", visibility: "public" }), { ok: true, body: "Hello", visibility: "public" });
  assertEquals(validateStory({ body: "Hello", visibility: "private" }).ok, false);
});

Deno.test("Story validation rejects non-string text and non-string visibility", () => {
  assertEquals(validateStory({ body: 123 }).ok, false);
  assertEquals(validateStory({ body: "Hello", visibility: 123 }).ok, false);
});

Deno.test("Story validation rejects unknown extra visibility values", () => {
  assertEquals(validateStory({ body: "Hello", visibility: "friends-only" }).ok, false);
});
