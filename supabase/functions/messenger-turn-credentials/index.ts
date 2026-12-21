import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";
import { createRemoteJWKSet, jwtVerify } from "https://deno.land/x/jose@v5.9.6/index.ts";
import { createTurnCredential, fetchMeteredIceServers, parseIceUrls } from "./turn-credentials.ts";

const FIREBASE_PROJECT_ID = "peoplehub-bdc03";
const FIREBASE_ISSUER = `https://securetoken.google.com/${FIREBASE_PROJECT_ID}`;
const FIREBASE_JWKS = createRemoteJWKSet(
  new URL("https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com"),
);
const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, x-client-info, apikey, content-type",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
};

function jsonResponse(body: Record<string, unknown>, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { ...corsHeaders, "Content-Type": "application/json", "Cache-Control": "no-store" },
  });
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** Uses the exact Firebase project, issuer, audience, algorithm and verified-email
 * requirements enforced by firebase-profile. Never accepts a Supabase access token. */
export async function verifyFaceHubFirebaseToken(token: string) {
  const verified = await jwtVerify(token, FIREBASE_JWKS, {
    algorithms: ["RS256"],
    issuer: FIREBASE_ISSUER,
    audience: FIREBASE_PROJECT_ID,
  });
  const uid = typeof verified.payload.sub === "string" ? verified.payload.sub : "";
  if (!uid || verified.payload.email_verified !== true) {
    throw new Error("A verified Firebase account is required.");
  }
  return { uid, claims: verified.payload };
}

/** TURN credentials are issued only to a linked FaceHUB identity that belongs
 * to a direct conversation and has no block relationship with the other member. */
export async function authorizeDirectCall(admin: ReturnType<typeof createClient>, uid: string, conversationId: string) {
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(conversationId)) {
    return { ok: false as const, status: 400, error: "A valid conversation_id is required." };
  }

  const { data: profile, error: profileError } = await admin.from("profiles")
    .select("id").eq("firebase_uid", uid).maybeSingle();
  if (profileError) throw new Error("Could not resolve the linked FaceHUB identity.");
  if (!profile) return { ok: false as const, status: 403, error: "This Firebase account is not linked to a FaceHUB profile." };

  const { data: conversation, error: conversationError } = await admin.from("conversations")
    .select("id,kind").eq("id", conversationId).maybeSingle();
  if (conversationError) throw new Error("Could not verify the conversation.");
  if (!conversation || conversation.kind !== "direct") {
    return { ok: false as const, status: 404, error: "An eligible direct conversation was not found." };
  }

  const { data: membership, error: membershipError } = await admin.from("conversation_members")
    .select("user_id").eq("conversation_id", conversationId).eq("user_id", profile.id).maybeSingle();
  if (membershipError) throw new Error("Could not verify call membership.");
  if (!membership) return { ok: false as const, status: 403, error: "You are not a member of this conversation." };

  const { data: others, error: othersError } = await admin.from("conversation_members")
    .select("user_id").eq("conversation_id", conversationId).neq("user_id", profile.id).limit(2);
  if (othersError) throw new Error("Could not verify the other call participant.");
  if (!others || others.length !== 1) {
    return { ok: false as const, status: 403, error: "This conversation does not have exactly one other participant." };
  }

  const otherId = others[0].user_id;
  const { data: blocked, error: blockedError } = await admin.from("blocked_users").select("blocker_id")
    .or(`and(blocker_id.eq.${profile.id},blocked_id.eq.${otherId}),and(blocker_id.eq.${otherId},blocked_id.eq.${profile.id})`)
    .limit(1);
  if (blockedError) throw new Error("Could not verify call permissions.");
  if (blocked?.length) return { ok: false as const, status: 403, error: "Calls are unavailable because one participant has blocked the other." };

  return { ok: true as const, profileId: profile.id, otherId };
}

export async function handleRequest(request: Request): Promise<Response> {
  if (request.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (request.method !== "POST") return jsonResponse({ error: "Method not allowed" }, 405);

  const authorization = request.headers.get("Authorization") || "";
  const bearer = /^Bearer\\s+(\\S+)$/i.exec(authorization);
  if (!bearer) return jsonResponse({ error: "Firebase sign-in is required." }, 401);

  let identity: Awaited<ReturnType<typeof verifyFaceHubFirebaseToken>>;
  try {
    identity = await verifyFaceHubFirebaseToken(bearer[1]);
  } catch {
    return jsonResponse({ error: "The Firebase session is invalid, expired, or unverified." }, 401);
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!supabaseUrl || !serviceRoleKey) return jsonResponse({ error: "TURN service is not configured." }, 503);

  const admin = createClient(supabaseUrl, serviceRoleKey, {
    auth: { persistSession: false, autoRefreshToken: false },
  });

  let input: Record<string, unknown>;
  try {
    const raw = await request.text();
    if (raw.length > 8192) return jsonResponse({ error: "Request is too large." }, 413);
    const parsed: unknown = raw ? JSON.parse(raw) : {};
    if (!isRecord(parsed)) return jsonResponse({ error: "A JSON object is required." }, 400);
    input = parsed;
  } catch {
    return jsonResponse({ error: "Request body must be valid JSON." }, 400);
  }

  const conversationId = typeof input.conversation_id === "string" ? input.conversation_id : "";
  try {
    const authorizationResult = await authorizeDirectCall(admin, identity.uid, conversationId);
    if (!authorizationResult.ok) return jsonResponse({ error: authorizationResult.error }, authorizationResult.status);

    const meteredDomain = Deno.env.get("METERED_DOMAIN") || "";
    const meteredCredentialApiKey = Deno.env.get("METERED_CREDENTIAL_API_KEY") || "";
    if (meteredDomain || meteredCredentialApiKey) {
      if (!meteredDomain || !meteredCredentialApiKey) return jsonResponse({ error: "Metered TURN is only partially configured." }, 503);
      try {
        const iceServers = await fetchMeteredIceServers(meteredDomain, meteredCredentialApiKey);
        return jsonResponse({ provider: "metered", expiresAt: null, iceServers });
      } catch (error) {
        console.error("[messenger-turn-credentials] Metered request failed:", error);
        return jsonResponse({ error: "TURN credentials are temporarily unavailable." }, 502);
      }
    }

    const turnSecret = Deno.env.get("TURN_SHARED_SECRET");
    const turnUrlsRaw = Deno.env.get("TURN_URLS") || "";
    const stunUrlsRaw = Deno.env.get("STUN_URLS") || "stun:stun.l.google.com:19302,stun:stun1.l.google.com:19302";
    if (!turnSecret || !turnUrlsRaw.trim()) return jsonResponse({ error: "TURN relay service is not configured." }, 503);
    if (turnSecret.length < 32) return jsonResponse({ error: "TURN shared secret must contain at least 32 characters." }, 500);

    let turnUrls: string[];
    let stunUrls: string[];
    try {
      turnUrls = parseIceUrls(turnUrlsRaw, "TURN_URLS");
      stunUrls = parseIceUrls(stunUrlsRaw, "STUN_URLS");
    } catch {
      return jsonResponse({ error: "TURN relay URL configuration is invalid." }, 500);
    }

    const expiresAt = Math.floor(Date.now() / 1000) + 10 * 60;
    const credential = await createTurnCredential(authorizationResult.profileId, turnSecret, expiresAt);
    return jsonResponse({
      provider: "coturn",
      expiresAt,
      iceServers: [
        ...stunUrls.map(urls => ({ urls })),
        { urls: turnUrls, username: credential.username, credential: credential.credential },
      ],
    });
  } catch (error) {
    console.error("[messenger-turn-credentials] Authorization failed:", error);
    return jsonResponse({ error: "Could not authorize TURN credentials." }, 500);
  }
}

if (import.meta.main) Deno.serve(handleRequest);
