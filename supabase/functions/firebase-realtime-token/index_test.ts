import { assertEquals, assertRejects } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { jwtVerify } from "https://deno.land/x/jose@v5.9.6/index.ts";
import { mintRealtimeJwt } from "./index.ts";

const secret = "test-only-secret-with-more-than-thirty-two-characters";
const profileId = "00000000-0000-4000-8000-000000000001";
const firebaseUid = "firebase-test-user";

Deno.test("Realtime JWT is authenticated and scoped to the linked profile UUID", async () => {
  const result = await mintRealtimeJwt(profileId, firebaseUid, secret, 2_000_000_000);
  const verified = await jwtVerify(result.token, new TextEncoder().encode(secret), {
    algorithms: ["HS256"],
    issuer: "facehub-firebase-realtime",
    audience: "authenticated",
  });
  assertEquals(verified.payload.sub, profileId);
  assertEquals(verified.payload.role, "authenticated");
  assertEquals((verified.payload.app_metadata as Record<string, unknown>).firebase_uid, firebaseUid);
  assertEquals(verified.payload.exp, 2_000_000_480);
  assertEquals(result.expiresAt, 2_000_000_480);
});

Deno.test("Realtime JWT rejects service-role or non-UUID identities", async () => {
  await assertRejects(() => mintRealtimeJwt("not-a-profile-id", firebaseUid, secret, 2_000_000_000));
  await assertRejects(() => mintRealtimeJwt(profileId, firebaseUid, "short", 2_000_000_000));
});

Deno.test("Realtime JWT rejects invalid clock input", async () => {
  await assertRejects(() => mintRealtimeJwt(profileId, firebaseUid, secret, 0));
});
