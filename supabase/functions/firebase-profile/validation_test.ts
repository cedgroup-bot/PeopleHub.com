import { assertEquals } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { validatePost, validateProfileUpdates } from "./validation.ts";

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
