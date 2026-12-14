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
const PROFILE_FIELDS = "id,username,display_name,bio,avatar_url,cover_url,firebase_uid";
const POST_FIELDS = "id,author_id,body,visibility,created_at,updated_at";

function json(status: number, body: Record<string, unknown>) {
  return new Response(JSON.stringify(body), { status, headers: corsHeaders });
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

async function resolveProfile(admin: ReturnType<typeof createClient>, uid: string) {
  return await admin.from("profiles").select(PROFILE_FIELDS).eq("firebase_uid", uid).maybeSingle();
}

Deno.serve(async (req: Request) => {
  if (req.method === "OPTIONS") return new Response("ok", { headers: corsHeaders });
  if (req.method !== "POST") return json(405, { error: "Method not allowed" });

  const authorization = req.headers.get("Authorization") ?? "";
  const match = authorization.match(/^Bearer\\s+(.+)$/i);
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
  if (!uid || claims.email_verified !== true) {
    return json(403, { error: "A verified Firebase account is required." });
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL");
  const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY");
  if (!supabaseUrl || !serviceRoleKey) {
    return json(503, { error: "PeopleHub data service is not configured." });
  }

  const admin = createClient(supabaseUrl, serviceRoleKey, {
    auth: { autoRefreshToken: false, persistSession: false },
  });

  let input: Record<string, unknown>;
  try {
    const raw = await req.text();
    if (raw.length > 16_384) return json(413, { error: "Request is too large." });
    const parsed: unknown = raw ? JSON.parse(raw) : {};
    if (!isRecord(parsed)) return json(400, { error: "A JSON object is required." });
    input = parsed;
  } catch {
    return json(400, { error: "Request body must be valid JSON." });
  }

  const action = typeof input.action === "string" ? input.action : "profile_get";
  const { data: profile, error: profileError } = await resolveProfile(admin, uid);
  if (profileError) {
    console.error("Profile lookup failed", profileError.code);
    return json(500, { error: "Could not load the PeopleHub profile." });
  }

  let currentProfile = profile;
  if (!currentProfile && action !== "profile_get") {
    return json(409, { error: "Create your PeopleHub profile before using social features." });
  }

  if (action === "profile_get") {
    if (currentProfile) return json(200, { profile: currentProfile });
    const email = typeof claims.email === "string" ? claims.email : "";
    const tokenName = typeof claims.name === "string" ? claims.name.trim() : "";
    const displayName = tokenName || email.split("@")[0] || "PeopleHub member";
    const { data: created, error: insertError } = await admin
      .from("profiles")
      .insert({ id: crypto.randomUUID(), firebase_uid: uid, display_name: displayName.slice(0, 80), bio: "" })
      .select(PROFILE_FIELDS)
      .single();
    if (!insertError && created) return json(200, { profile: created });
    const { data: raced, error: retryError } = await resolveProfile(admin, uid);
    if (!retryError && raced) return json(200, { profile: raced });
    console.error("Profile creation failed", insertError?.code ?? "unknown");
    return json(500, { error: "Could not create the PeopleHub profile." });
  }

  if (!currentProfile) return json(404, { error: "PeopleHub profile not found." });

  if (action === "profile_update") {
    const allowed = ["display_name", "bio", "username"] as const;
    const updates: Record<string, string> = {};
    for (const key of allowed) {
      if (Object.prototype.hasOwnProperty.call(input, key)) {
        if (typeof input[key] !== "string") return json(400, { error: `${key} must be text.` });
        const value = (input[key] as string).trim();
        const max = key === "bio" ? 160 : key === "username" ? 30 : 80;
        if (value.length > max || (key !== "bio" && value.length === 0)) {
          return json(400, { error: `${key} has an invalid length.` });
        }
        if (key === "username" && !/^[a-zA-Z0-9_.]+$/.test(value)) {
          return json(400, { error: "Username may contain only letters, numbers, underscores, and periods." });
        }
        updates[key] = value;
      }
    }
    if (Object.keys(updates).length === 0) return json(400, { error: "No supported profile fields were supplied." });
    updates.updated_at = new Date().toISOString();
    const { data: updated, error } = await admin.from("profiles").update(updates)
      .eq("id", currentProfile.id).eq("firebase_uid", uid).select(PROFILE_FIELDS).single();
    if (error || !updated) {
      console.error("Profile update failed", error?.code ?? "unknown");
      return json(error?.code === "23505" ? 409 : 500, {
        error: error?.code === "23505" ? "That username is already in use." : "Could not update your profile.",
      });
    }
    return json(200, { profile: updated });
  }

  if (action === "post_create") {
    const body = typeof input.body === "string" ? input.body.trim() : "";
    const visibility = typeof input.visibility === "string" ? input.visibility : "friends";
    if (!body || body.length > 5000) return json(400, { error: "Post text must be between 1 and 5000 characters." });
    if (visibility !== "public" && visibility !== "friends") {
      return json(400, { error: "Post visibility must be public or friends." });
    }
    const { data: created, error } = await admin.from("posts")
      .insert({ author_id: currentProfile.id, body, visibility })
      .select(POST_FIELDS).single();
    if (error || !created) {
      console.error("Post creation failed", error?.code ?? "unknown");
      return json(500, { error: "Could not publish your post." });
    }
    return json(201, { post: created });
  }

  if (action === "feed_read") {
    const { data: links, error: friendshipError } = await admin.from("friendships")
      .select("requester_id,addressee_id")
      .eq("status", "accepted")
      .or(`requester_id.eq.${currentProfile.id},addressee_id.eq.${currentProfile.id}`);
    if (friendshipError) {
      console.error("Friend lookup failed", friendshipError.code);
      return json(500, { error: "Could not load your feed." });
    }
    const friendIds = [...new Set((links ?? []).map((link) =>
      link.requester_id === currentProfile!.id ? link.addressee_id : link.requester_id
    ))];
    const [publicResult, ownResult, friendResult] = await Promise.all([
      admin.from("posts").select(POST_FIELDS).eq("visibility", "public").is("deleted_at", null)
        .order("created_at", { ascending: false }).limit(30),
      admin.from("posts").select(POST_FIELDS).eq("author_id", currentProfile.id).is("deleted_at", null)
        .order("created_at", { ascending: false }).limit(30),
      friendIds.length
        ? admin.from("posts").select(POST_FIELDS).in("author_id", friendIds).eq("visibility", "friends")
            .is("deleted_at", null).order("created_at", { ascending: false }).limit(30)
        : Promise.resolve({ data: [], error: null }),
    ]);
    if (publicResult.error || ownResult.error || friendResult.error) {
      console.error("Feed query failed", publicResult.error?.code ?? ownResult.error?.code ?? friendResult.error?.code ?? "unknown");
      return json(500, { error: "Could not load your feed." });
    }
    const posts = new Map<string, Record<string, unknown>>();
    for (const item of [...(publicResult.data ?? []), ...(ownResult.data ?? []), ...(friendResult.data ?? [])]) {
      posts.set(item.id, item);
    }
    const feed = [...posts.values()].sort((a, b) =>
      new Date(String(b.created_at)).getTime() - new Date(String(a.created_at)).getTime()
    ).slice(0, 30);
    return json(200, { posts: feed });
  }

  return json(400, { error: "Unsupported action." });
});
