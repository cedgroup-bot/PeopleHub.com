import { assertEquals, assertRejects } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { decodeProtectedHeader, exportJWK, generateKeyPair, jwtVerify } from "https://deno.land/x/jose@v5.9.6/index.ts";
import { mintRealtimeJwt } from "./index.ts";

const profileId = "00000000-0000-4000-8000-000000000001";
const firebaseUid = "firebase-test-user";
const issuer = "https://ijhrjrmqmqlwqnwwfoqp.supabase.co/auth/v1";

async function makeSigningJwk() {
  const { privateKey, publicKey } = await generateKeyPair("ES256");
  const privateJwk = await exportJWK(privateKey);
  const publicJwk = await exportJWK(publicKey);
  Object.assign(privateJwk, { alg: "ES256", kid: "facehub-realtime-test-key", key_ops: ["sign"] });
  Object.assign(publicJwk, { alg: "ES256", kid: "facehub-realtime-test-key", key_ops: ["verify"] });
  return { privateJwk, publicJwk };
}

Deno.test("FACEHUB Realtime JWT uses the configured asymmetric Supabase signing key", async () => {
  const { privateJwk, publicJwk } = await makeSigningJwk();
  const result = await mintRealtimeJwt(profileId, firebaseUid, JSON.stringify(privateJwk), 2_000_000_000, issuer);
  const verified = await jwtVerify(result.token, await importPublicJwk(publicJwk), {
    algorithms: ["ES256"],
    issuer,
    audience: "authenticated",
  });
  const header = decodeProtectedHeader(result.token);
  assertEquals(header.alg, "ES256");
  assertEquals(header.kid, "facehub-realtime-test-key");
  assertEquals(verified.payload.sub, profileId);
  assertEquals(verified.payload.role, "authenticated");
  assertEquals((verified.payload.app_metadata as Record<string, unknown>).firebase_uid, firebaseUid);
  assertEquals(verified.payload.exp, 2_000_000_480);
  assertEquals(result.expiresAt, 2_000_000_480);
});

async function importPublicJwk(jwk: Record<string, unknown>) {
  const { importJWK } = await import("https://deno.land/x/jose@v5.9.6/index.ts");
  return await importJWK(jwk, "ES256");
}

Deno.test("FACEHUB Realtime JWT rejects invalid profile IDs and missing private JWK material", async () => {
  const { privateJwk } = await makeSigningJwk();
  await assertRejects(() => mintRealtimeJwt("not-a-profile-id", firebaseUid, JSON.stringify(privateJwk), 2_000_000_000, issuer));
  const publicOnly = { ...privateJwk };
  delete publicOnly.d;
  await assertRejects(() => mintRealtimeJwt(profileId, firebaseUid, JSON.stringify(publicOnly), 2_000_000_000, issuer));
});

Deno.test("FACEHUB Realtime JWT rejects unsupported algorithms and invalid clock input", async () => {
  const { privateJwk } = await makeSigningJwk();
  const unsupported = { ...privateJwk, alg: "HS256" };
  await assertRejects(() => mintRealtimeJwt(profileId, firebaseUid, JSON.stringify(unsupported), 2_000_000_000, issuer));
  await assertRejects(() => mintRealtimeJwt(profileId, firebaseUid, JSON.stringify(privateJwk), 0, issuer));
});
