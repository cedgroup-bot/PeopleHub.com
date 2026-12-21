import { assertEquals, assertRejects } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { createTurnCredential, parseIceUrls } from "./turn-credentials.ts";

Deno.test("TURN URL parser accepts valid STUN and TURN endpoints", () => {
  assertEquals(parseIceUrls("stun:stun.example.com:3478,turns:relay.example.com:5349?transport=tcp", "ICE_URLS"), [
    "stun:stun.example.com:3478",
    "turns:relay.example.com:5349?transport=tcp",
  ]);
});

Deno.test("TURN URL parser rejects embedded credentials and malformed schemes", () => {
  let rejected = false;
  try { parseIceUrls("turn:user:password@relay.example.com:3478", "TURN_URLS"); } catch { rejected = true; }
  assertEquals(rejected, true);
  rejected = false;
  try { parseIceUrls("https://relay.example.com", "TURN_URLS"); } catch { rejected = true; }
  assertEquals(rejected, true);
});

Deno.test("TURN credentials are scoped to the resolved FaceHUB profile UUID", async () => {
  const result = await createTurnCredential("00000000-0000-4000-8000-000000000001", "a".repeat(40), 2000000000);
  assertEquals(result.username, "2000000000:00000000-0000-4000-8000-000000000001");
  assertEquals(typeof result.credential, "string");
  assertEquals(result.credential.length > 20, true);
});

Deno.test("TURN credential helper rejects missing identity and invalid expiry", async () => {
  await assertRejects(() => createTurnCredential("", "secret", 2000000000));
  await assertRejects(() => createTurnCredential("profile-id", "secret", 0));
});
