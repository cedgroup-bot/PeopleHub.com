import { createRemoteJWKSet, jwtVerify, SignJWT } from "https://deno.land/x/jose@v5.9.6/index.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const FIREBASE_PROJECT_ID = "peoplehub-bdc03";
const FIREBASE_ISSUER = `https://securetoken.google.com/${FIREBASE_PROJECT_ID}`;
const FIREBASE_JWKS = createRemoteJWKSet(new URL(
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com",
));
const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Content-Type": "application/json",
  "Cache-Control": "no-store",
};

function reply(status: number, body: Record<string, unknown>) {
  return new Response(JSON.stringify(body), { status, headers: cors });
}

/** Firebase is the login authority; the profile link determines the Postgres auth.uid(). */
export async function mintRealtimeJwt(profileId: string, firebaseUid: string, jwtSecret: string, nowSeconds: number) {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(profileId)) {
    throw new Error("A valid linked FaceHUB profile UUID is required.");
  }
  if (!firebaseUid || !jwtSecret || jwtSecret.length < 32 || !Number.isSafeInteger(nowSeconds) || nowSeconds <= 0) {
    throw new Error("Realtime token signing inputs are invalid.");
  }
  const expiresAt = nowSeconds + 8 * 60;
  const token = await new SignJWT({
    role: "authenticated",
    aud: "authenticated",
    app_metadata: { provider: "firebase", providers: ["firebase"], firebase_uid: firebaseUid },
  })
    .setProtectedHeader({ alg: "HS256", typ: "JWT" })
    .setSubject(profileId)
    .setIssuedAt(nowSeconds)
    .setExpirationTime(expiresAt)
    .setIssuer("facehub-firebase-realtime")
    .sign(new TextEncoder().encode(jwtSecret));
  return { token, expiresAt };
}

export async function issueRealtimeToken(
  firebaseIdToken: string,
  supabaseUrl: string,
  serviceRoleKey: string,
  jwtSecret: string,
  nowSeconds = Math.floor(Date.now() / 1000),
) {
  if (!jwtSecret || jwtSecret.length < 32) throw new Error("Realtime JWT signing secret is not configured safely.");

  const verified = await jwtVerify(firebaseIdToken, FIREBASE_JWKS, {
    algorithms: ["RS256"],
    issuer: FIREBASE_ISSUER,
    audience: FIREBASE_PROJECT_ID,
  });
  const firebaseUid = typeof verified.payload.sub === "string" ? verified.payload.sub : "";
  if (!firebaseUid || verified.payload.email_verified !== true) {
    throw new Error("A verified Firebase identity is required.");
  }

  const admin = createClient(supabaseUrl, serviceRoleKey, {
    auth: { autoRefreshToken: false, persistSession: false },
  });
  const { data: profile, error } = await admin.from("profiles")
    .select("id").eq("firebase_uid", firebaseUid).maybeSingle();
  if (error) throw new Error("Could not resolve the linked FaceHUB profile.");
  if (!profile?.id) throw new Error("This Firebase account is not linked to a FaceHUB profile.");

  const { token, expiresAt } = await mintRealtimeJwt(profile.id, firebaseUid, jwtSecret, nowSeconds);
  return { token, expiresAt, profileId: profile.id };
}

export async function handleRequest(req: Request): Promise<Response> {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (req.method !== "POST") return reply(405, { error: "POST required" });
  const match = /^Bearer\s+(\S+)$/i.exec(req.headers.get("Authorization") || "");
  if (!match) return reply(401, { error: "Firebase sign-in is required." });

  const supabaseUrl = Deno.env.get("SUPABASE_URL") || "";
  const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
  const jwtSecret = Deno.env.get("FACEHUB_REALTIME_JWT_SECRET") || "";
  if (!supabaseUrl || !serviceRoleKey || !jwtSecret) {
    return reply(503, { error: "Realtime token service is not configured." });
  }
  try {
    const result = await issueRealtimeToken(match[1], supabaseUrl, serviceRoleKey, jwtSecret);
    return reply(200, { access_token: result.token, expires_at: result.expiresAt, expires_in: 480, profile_id: result.profileId });
  } catch (error) {
    const message = error instanceof Error ? error.message : "Realtime authorization failed.";
    const status = message.includes("Firebase") || message.includes("verified") ? 401
      : message.includes("not linked") ? 403 : 500;
    console.error("[firebase-realtime-token]", message);
    return reply(status, { error: status === 500 ? "Could not authorize Realtime access." : message });
  }
}

if (import.meta.main) Deno.serve(handleRequest);
