import "jsr:@supabase/functions-js/edge-runtime.d.ts";
import { createRemoteJWKSet, jwtVerify } from "https://deno.land/x/jose@v5.9.6/index.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";
import { canDeleteVideo, canReadVideo, prepareUploadContract, publishContract } from "./contract.ts";

const PROJECT = "peoplehub-bdc03";
const jwks = createRemoteJWKSet(new URL("https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com"));
const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, { auth: { persistSession: false } });
const cors = { "access-control-allow-origin": "*", "access-control-allow-headers": "authorization, apikey, content-type", "access-control-allow-methods": "POST, OPTIONS", "content-type": "application/json" };
const reply = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: cors });

async function uidFrom(req: Request): Promise<string> {
 const header = req.headers.get("authorization") || "";
 if (!header.startsWith("Bearer ")) throw new Error("Missing Firebase bearer token");
 const token = header.slice(7);
 const { payload } = await jwtVerify(token, jwks, {
  algorithms: ["RS256"],
  issuer: `https://securetoken.google.com/${PROJECT}`,
  audience: PROJECT,
 });
 if (typeof payload.sub !== "string" || !payload.sub) throw new Error("Invalid Firebase UID");
 if (payload.email_verified !== true) throw new Error("A verified Firebase account is required");
 return payload.sub;
}

Deno.serve(async (req) => {
 if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
 if (req.method !== "POST") return reply(405, { error: "POST required" });
 let uid: string;
 try { uid = await uidFrom(req); } catch (e) { return reply(401, { error: String(e instanceof Error ? e.message : e) }); }
 try {
  const body = await req.json();
  if (!body || typeof body !== "object" || Array.isArray(body)) return reply(400, { error: "A JSON object is required" });
  const action = body.action;
  if (action === "prepare_upload") {
   const prepared = prepareUploadContract(uid, body, crypto.randomUUID());
   if (!prepared.ok) return reply(prepared.status, { error: prepared.error });
   const value = prepared.value;
   const { data, error } = await supabase.storage.from("peoplehub-videos").createSignedUploadUrl(value.storagePath, { upsert: false });
   if (error) return reply(500, { error: error.message });
   return reply(200, {
    video_id: value.videoId, storage_path: value.storagePath, signed_upload_url: data.signedUrl,
    upload_token: data.token, title: value.title, description: value.description,
    mime_type: value.mimeType, size_bytes: value.sizeBytes, visibility: value.visibility,
   });
  }
  if (action === "publish") {
   const path = typeof body.storage_path === "string" ? body.storage_path : "";
   if (!path.startsWith(uid + "/")) return reply(403, { error: "Storage ownership mismatch" });
   // Read object metadata only; never pull a full 50 MB video into Edge Function memory.
   const { data: file, error: infoError } = await supabase.storage.from("peoplehub-videos").info(path);
   if (infoError || !file) return reply(400, { error: "Uploaded object not found" });
   const validated = publishContract(uid, body, file);
   if (!validated.ok) return reply(validated.status, { error: validated.error });
   const value = validated.value;
   const { data: profile } = await supabase.from("profiles").select("id").eq("firebase_uid", uid).maybeSingle();
   const { data, error } = await supabase.from("videos").insert({
    owner_firebase_uid: uid, profile_id: profile?.id ?? null, title: value.title,
    description: value.description, storage_path: value.storagePath, mime_type: value.mimeType,
    size_bytes: value.sizeBytes, duration_seconds: value.durationSeconds, visibility: value.visibility,
   }).select().single();
   if (error) return reply(400, { error: error.message });
   return reply(201, { video: data });
  }
  if (action === "list") {
   const { data, error } = await supabase.from("videos").select("id,owner_firebase_uid,profile_id,title,description,mime_type,size_bytes,duration_seconds,visibility,created_at").or(`owner_firebase_uid.eq.${uid},visibility.eq.public`).order("created_at", { ascending: false }).limit(50);
   if (error) return reply(500, { error: error.message });
   return reply(200, { videos: data });
  }
  if (action === "playback") {
   const id = String(body.video_id ?? "");
   const { data: video, error } = await supabase.from("videos").select("*").eq("id", id).maybeSingle();
   if (error || !video) return reply(404, { error: "Video not found" });
   if (!canReadVideo(uid, video)) return reply(403, { error: "Playback forbidden" });
   const { data: signed, error: signError } = await supabase.storage.from("peoplehub-videos").createSignedUrl(video.storage_path, 900);
   if (signError) return reply(500, { error: signError.message });
   return reply(200, { playback_url: signed.signedUrl, expires_in: 900, video });
  }
  if (action === "delete") {
   const id = String(body.video_id ?? "");
   const { data: video, error: lookupError } = await supabase.from("videos").select("id,storage_path,owner_firebase_uid").eq("id", id).maybeSingle();
   if (lookupError) return reply(500, { error: lookupError.message });
   if (!video) return reply(404, { error: "Video not found" });
   if (!canDeleteVideo(uid, video)) return reply(403, { error: "Delete forbidden" });
   const { error: storageError } = await supabase.storage.from("peoplehub-videos").remove([video.storage_path]);
   if (storageError) return reply(500, { error: storageError.message });
   const { error } = await supabase.from("videos").delete().eq("id", id).eq("owner_firebase_uid", uid);
   if (error) return reply(500, { error: error.message });
   return reply(200, { deleted: true });
  }
  return reply(400, { error: "Unknown action" });
 } catch (e) { return reply(500, { error: String(e instanceof Error ? e.message : e) }); }
});
