import { createClient } from "@supabase/supabase-js";
import { createRemoteJWKSet, jwtVerify } from "jose";

const PROJECT_ID = "peoplehub-bdc03";
const ISSUER = `https://securetoken.google.com/${PROJECT_ID}`;
const FIREBASE_JWKS = createRemoteJWKSet(
  new URL("https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com"),
);
const corsHeaders = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Content-Type": "application/json",
};

function json(status: number, body: Record<string, unknown>) {
  return new Response(JSON.stringify(body), { status, headers: corsHeaders });
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json(405, { error: "Method not allowed" });

  const authorization = req.headers.get("Authorization") ?? "";
  const match = authorization.match(/^Bearer\s+(.+)$/i);
  if (!match) return json(401, { error: "Firebase sign-in is required." });

  let claims;
  try {
    const verified = await jwtVerify(match[1], FIREBASE_JWKS, {
      algorithms: ["RS256"],
      issuer: ISSUER,
      audience: PROJECT_ID,
    });
    claims = verified.payload;
  } catch {
    return json(401, { error: "The Firebase session is invalid or expired." });
  }

  const uid = typeof claims.sub === "string" ? claims.sub : "";
  const emailVerified = claims.email_verified === true;
  if (!uid || !emailVerified) {
    return json(403, { error: "A verified Firebase account is required." });
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!supabaseUrl || !serviceRoleKey) {
    return json(503, { error: "Profile service is not configured." });
  }

  const admin = createClient(supabaseUrl, serviceRoleKey, {
    auth: { autoRefreshToken: false, persistSession: false },
  });

  const { data: existing, error: lookupError } = await admin
    .from("profiles")
    .select("id,username,display_name,bio,avatar_url,cover_url,firebase_uid")
    .eq("firebase_uid", uid)
    .maybeSingle();

  if (lookupError) return json(500, { error: "Could not load the PeopleHub profile." });
  if (existing) return json(200, { profile: existing });

  const email = typeof claims.email === "string" ? claims.email : "";
  const tokenName = typeof claims.name === "string" ? claims.name.trim() : "";
  const displayName = tokenName || email.split("@")[0] || "PeopleHub member";

  const { data: created, error: insertError } = await admin
    .from("profiles")
    .insert({
      id: crypto.randomUUID(),
      firebase_uid: uid,
      display_name: displayName.slice(0, 80),
      bio: "",
    })
    .select("id,username,display_name,bio,avatar_url,cover_url,firebase_uid")
    .single();

  if (!insertError && created) return json(200, { profile: created });

  // Handle simultaneous first-login requests without creating duplicate profiles.
  const { data: raced, error: retryError } = await admin
    .from("profiles")
    .select("id,username,display_name,bio,avatar_url,cover_url,firebase_uid")
    .eq("firebase_uid", uid)
    .maybeSingle();

  if (!retryError && raced) return json(200, { profile: raced });
  console.error("Profile creation failed", insertError?.code ?? "unknown");
  return json(500, { error: "Could not create the PeopleHub profile." });
});
