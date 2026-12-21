import { createRemoteJWKSet, jwtVerify } from "https://deno.land/x/jose@v5.9.6/index.ts";
import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";

const PROJECT = "peoplehub-bdc03";
const ISSUER = `https://securetoken.google.com/${PROJECT}`;
const JWKS = createRemoteJWKSet(new URL("https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com"));
const cors = {
  "Access-Control-Allow-Origin": "*",
  "Access-Control-Allow-Headers": "authorization, apikey, content-type, x-client-info",
  "Access-Control-Allow-Methods": "POST, OPTIONS",
  "Content-Type": "application/json",
  "Cache-Control": "no-store",
};
const uuid = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const reply = (status: number, body: Record<string, unknown>) =>
  new Response(JSON.stringify(body), { status, headers: cors });
const isRecord = (value: unknown): value is Record<string, unknown> =>
  typeof value === "object" && value !== null && !Array.isArray(value);

export async function handleRequest(req: Request): Promise<Response> {
  if (req.method === "OPTIONS") return new Response("ok", { headers: cors });
  if (req.method !== "POST") return reply(405, { error: "POST required" });
  const bearer = /^Bearer\s+(\S+)$/i.exec(req.headers.get("Authorization") || "");
  if (!bearer) return reply(401, { error: "Firebase sign-in is required." });

  let uid = "";
  try {
    const verified = await jwtVerify(bearer[1], JWKS, { algorithms: ["RS256"], issuer: ISSUER, audience: PROJECT });
    uid = typeof verified.payload.sub === "string" ? verified.payload.sub : "";
    if (!uid || verified.payload.email_verified !== true) return reply(403, { error: "A verified Firebase account is required." });
  } catch {
    return reply(401, { error: "The Firebase session is invalid or expired." });
  }

  const supabaseUrl = Deno.env.get("SUPABASE_URL") || "";
  const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") || "";
  if (!supabaseUrl || !serviceRoleKey) return reply(503, { error: "Call signaling is not configured." });
  const admin = createClient(supabaseUrl, serviceRoleKey, { auth: { persistSession: false, autoRefreshToken: false } });

  let input: Record<string, unknown>;
  try {
    const raw = await req.text();
    if (raw.length > 20_000) return reply(413, { error: "Request is too large." });
    const parsed: unknown = raw ? JSON.parse(raw) : {};
    if (!isRecord(parsed)) return reply(400, { error: "A JSON object is required." });
    input = parsed;
  } catch {
    return reply(400, { error: "Request body must be valid JSON." });
  }

  const { data: profile, error: profileError } = await admin.from("profiles")
    .select("id").eq("firebase_uid", uid).maybeSingle();
  if (profileError) return reply(500, { error: "Could not resolve the FaceHUB profile." });
  if (!profile?.id) return reply(403, { error: "This Firebase account is not linked to a FaceHUB profile." });
  const actorId = profile.id;
  const action = typeof input.action === "string" ? input.action : "";

  if (action === "call_create") {
    const conversationId = typeof input.conversation_id === "string" ? input.conversation_id : "";
    const callType = input.call_type === undefined ? "audio" : input.call_type;
    if (!uuid.test(conversationId)) return reply(400, { error: "A valid conversation_id is required." });
    if (callType !== "audio" && callType !== "video") return reply(400, { error: "call_type must be audio or video." });

    const { data: conversation, error: conversationError } = await admin.from("conversations")
      .select("id,kind").eq("id", conversationId).maybeSingle();
    if (conversationError) return reply(500, { error: "Could not verify the conversation." });
    if (!conversation || conversation.kind !== "direct") return reply(404, { error: "A direct conversation was not found." });

    const { data: members, error: membersError } = await admin.from("conversation_members")
      .select("user_id").eq("conversation_id", conversationId);
    if (membersError) return reply(500, { error: "Could not verify conversation membership." });
    if (!members || members.length !== 2 || !members.some(member => member.user_id === actorId)) {
      return reply(403, { error: "Only members of a two-person direct conversation can start a call." });
    }
    const calleeId = members.find(member => member.user_id !== actorId)?.user_id;
    if (!calleeId) return reply(403, { error: "The other call participant could not be resolved." });

    const { data: active, error: activeError } = await admin.from("call_sessions")
      .select("id").eq("conversation_id", conversationId).in("status", ["ringing", "accepted"]).limit(1);
    if (activeError) return reply(500, { error: "Could not check for an existing call." });
    if (active?.length) return reply(409, { error: "A call is already active in this conversation.", call_id: active[0].id });

    const { data: call, error: createError } = await admin.from("call_sessions")
      .insert({ conversation_id: conversationId, caller_id: actorId, callee_id: calleeId, call_type: callType, status: "ringing" })
      .select("id,conversation_id,caller_id,callee_id,call_type,status,created_at").single();
    if (createError || !call) {
      // The partial unique index is the final concurrency guard: two callers
      // cannot create simultaneous active calls for the same conversation.
      if (createError?.code === "23505") {
        return reply(409, { error: "A call was started in this conversation moments ago." });
      }
      return reply(500, { error: "Could not create the call session." });
    }
    return reply(201, { call });
  }

  const callId = typeof input.call_id === "string" ? input.call_id : "";
  if (!uuid.test(callId)) return reply(400, { error: "A valid call_id is required." });
  const { data: call, error: callError } = await admin.from("call_sessions")
    .select("id,conversation_id,caller_id,callee_id,call_type,status").eq("id", callId).maybeSingle();
  if (callError) return reply(500, { error: "Could not load the call session." });
  if (!call || (call.caller_id !== actorId && call.callee_id !== actorId)) return reply(404, { error: "Call session not found." });

  const { data: conversation, error: conversationError } = await admin.from("conversations")
    .select("id,kind").eq("id", call.conversation_id).maybeSingle();
  if (conversationError) return reply(500, { error: "Could not verify the direct conversation." });
  const { data: currentMembers, error: membersError } = await admin.from("conversation_members")
    .select("user_id").eq("conversation_id", call.conversation_id);
  if (membersError) return reply(500, { error: "Could not verify current call membership." });
  const memberIds = new Set((currentMembers ?? []).map(member => member.user_id));
  if (action !== "call_end" && (!conversation || conversation.kind !== "direct" || memberIds.size !== 2 ||
      !memberIds.has(call.caller_id) || !memberIds.has(call.callee_id))) {
    return reply(403, { error: "Call participants are no longer both members of this direct conversation." });
  }

  if (action === "call_signal") {
    if (call.status !== "ringing" && call.status !== "accepted") return reply(409, { error: "This call is no longer active." });
    const signalType = input.signal_type;
    const payload = input.payload;
    if (signalType !== "offer" && signalType !== "answer" && signalType !== "ice_candidate") {
      return reply(400, { error: "Unsupported call signal type." });
    }
    if (!isRecord(payload) || JSON.stringify(payload).length > 12_000) {
      return reply(400, { error: "Signal payload must be a JSON object no larger than 12 KB." });
    }
    if (signalType === "offer" && (actorId !== call.caller_id || call.status !== "ringing")) {
      return reply(403, { error: "Only the caller may send the initial offer." });
    }
    if (signalType === "answer" && (actorId !== call.callee_id || call.status !== "accepted")) {
      return reply(403, { error: "Only the accepted callee may send the answer." });
    }
    const { data: signal, error: signalError } = await admin.from("call_signals")
      .insert({ call_id: callId, sender_id: actorId, signal_type: signalType, payload })
      .select("id,call_id,sender_id,signal_type,payload,created_at").single();
    if (signalError || !signal) return reply(500, { error: "Could not deliver the call signal." });
    return reply(201, { signal });
  }

  if (action === "call_accept" || action === "call_reject") {
    if (actorId !== call.callee_id) return reply(403, { error: "Only the invited participant can accept or reject this call." });
    if (call.status !== "ringing") return reply(409, { error: "This call is no longer ringing." });
    const updates = action === "call_accept"
      ? { status: "accepted", answered_at: new Date().toISOString() }
      : { status: "declined", ended_at: new Date().toISOString() };
    const { data: updated, error } = await admin.from("call_sessions").update(updates)
      .eq("id", callId).eq("status", "ringing")
      .select("id,status,answered_at,ended_at").maybeSingle();
    if (error) return reply(500, { error: "Could not update the call state." });
    if (!updated) return reply(409, { error: "Call state changed before this action completed." });
    return reply(200, { call: updated });
  }

  if (action === "call_end") {
    if (call.status !== "ringing" && call.status !== "accepted") return reply(409, { error: "This call has already ended." });
    const { data: updated, error } = await admin.from("call_sessions").update({
      status: "ended", ended_at: new Date().toISOString(),
    }).eq("id", callId).in("status", ["ringing", "accepted"])
      .select("id,status,ended_at").maybeSingle();
    if (error) return reply(500, { error: "Could not end the call." });
    if (!updated) return reply(409, { error: "Call state changed before the request completed." });
    return reply(200, { call: updated });
  }

  return reply(400, { error: "Unsupported call signaling action." });
}

if (import.meta.main) Deno.serve(handleRequest);
