import "jsr:@supabase/functions-js/edge-runtime.d.ts";
import { createRemoteJWKSet, jwtVerify } from "https://deno.land/x/jose@v5.9.6/index.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const PROJECT = "peoplehub-bdc03";
const jwks = createRemoteJWKSet(new URL("https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com"));
const supabase = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, { auth: { persistSession: false } });
const cors = { "access-control-allow-origin": "*", "access-control-allow-headers": "authorization, apikey, content-type", "access-control-allow-methods": "POST, OPTIONS", "content-type": "application/json" };
const reply = (status: number, body: unknown) => new Response(JSON.stringify(body), { status, headers: cors });

async function uidFrom(req: Request): Promise<string> {
 const header = req.headers.get("authorization") || "";
 if (!header.startsWith("Bearer ")) throw new Error("Missing Firebase bearer token");
 const token = header.slice(7);
 const { payload } = await jwtVerify(token, jwks, { issuer: `https://securetoken.google.com/${PROJECT}`, audience: PROJECT });
 if (typeof payload.sub !== "string" || !payload.sub) throw new Error("Invalid Firebase UID");
 return payload.sub;
}
Deno.serve(async (req) => {
 if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
 if (req.method !== "POST") return reply(405, { error: "POST required" });
 let uid: string;
 try { uid = await uidFrom(req); } catch (e) { return reply(401, { error: String(e instanceof Error ? e.message : e) }); }
 try {
  const body = await req.json();
  const action = body.action;
  if (action === "prepare_upload") {
   const title = String(body.title ?? "").trim();
   const description = String(body.description ?? "");
   const mime = String(body.mime_type ?? "");
   const size = Number(body.size_bytes);
   if (!title || title.length > 200 || description.length > 5000) return reply(400, { error: "Invalid title or description" });
   if (!["video/mp4", "video/webm", "video/quicktime"].includes(mime)) return reply(415, { error: "Unsupported video MIME type" });
   if (!Number.isSafeInteger(size) || size <= 0 || size > 52428800) return reply(413, { error: "Video must be at most 50 MB" });
   const id = crypto.randomUUID();
   const path = `${uid}/${id}.${mime === "video/webm" ? "webm" : mime === "video/quicktime" ? "mov" : "mp4"}`;
   const { data, error } = await supabase.storage.from("peoplehub-videos").createSignedUploadUrl(path, { upsert: false });
   if (error) return reply(500, { error: error.message });
   return reply(200, { video_id: id, storage_path: path, signed_upload_url: data.signedUrl, upload_token: data.token, title, description, mime_type: mime, size_bytes: size, visibility: body.visibility === "public" ? "public" : "private" });
  }
  if (action === "publish") {
   const path = String(body.storage_path ?? "");
   if (!path.startsWith(uid + "/")) return reply(403, { error: "Storage ownership mismatch" });
   // Read object metadata only; never pull a full 50 MB video into Edge Function memory.
   const { data: file, error: infoError } = await supabase.storage.from("peoplehub-videos").info(path);
   if (infoError || !file) return reply(400, { error: "Uploaded object not found" });
   const mime = String(body.mime_type ?? file.contentType ?? "");
   const actualSize = Number(file.size);
   const expectedSize = Number(body.size_bytes);
   const rawDuration = body.duration_seconds;
   const duration = rawDuration == null ? null : Number(rawDuration);
   if (!["video/mp4", "video/webm", "video/quicktime"].includes(mime) ||
       !Number.isSafeInteger(actualSize) || actualSize <= 0 || actualSize > 52428800 ||
       !Number.isSafeInteger(expectedSize) || expectedSize !== actualSize ||
       (file.contentType && file.contentType !== mime) ||
       (duration !== null && (!Number.isSafeInteger(duration) || duration < 0))) {
    return reply(400, { error: "Uploaded file validation failed" });
   }
   const title = String(body.title ?? "").trim();
   const description = String(body.description ?? "");
   if (!title || title.length > 200 || description.length > 5000) {
    return reply(400, { error: "Invalid video title or description" });
   }
   const { data: profile } = await supabase.from("profiles").select("id").eq("firebase_uid", uid).maybeSingle();
   const { data, error } = await supabase.from("videos").insert({ owner_firebase_uid: uid, profile_id: profile?.id ?? null, title, description, storage_path: path, mime_type: mime, size_bytes: actualSize, duration_seconds: duration, visibility: body.visibility === "public" ? "public" : "private" }).select().single();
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
   if (video.owner_firebase_uid !== uid && video.visibility !== "public") return reply(403, { error: "Playback forbidden" });
   const { data: signed, error: signError } = await supabase.storage.from("peoplehub-videos").createSignedUrl(video.storage_path, 900);
   if (signError) return reply(500, { error: signError.message });
   return reply(200, { playback_url: signed.signedUrl, expires_in: 900, video });
  }
  if (action === "delete") {
   const id = String(body.video_id ?? "");
   const { data: video } = await supabase.from("videos").select("id,storage_path,owner_firebase_uid").eq("id", id).maybeSingle();
   if (!video) return reply(404, { error: "Video not found" });
   if (video.owner_firebase_uid !== uid) return reply(403, { error: "Delete forbidden" });
   const { error: storageError } = await supabase.storage.from("peoplehub-videos").remove([video.storage_path]);
   if (storageError) return reply(500, { error: storageError.message });
   const { error } = await supabase.from("videos").delete().eq("id", id).eq("owner_firebase_uid", uid);
   if (error) return reply(500, { error: error.message });
   return reply(200, { deleted: true });
  }
  return reply(400, { error: "Unknown action" });
 } catch (e) { return reply(500, { error: String(e instanceof Error ? e.message : e) }); }
});
