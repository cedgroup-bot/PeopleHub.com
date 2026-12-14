import { createClient, type SupabaseClient } from "@supabase/supabase-js";
import { createRemoteJWKSet, jwtVerify } from "jose";
import { validateComment, validatePost, validateProfileUpdates, validateReaction } from "./validation.ts";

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


async function canViewPost(admin: SupabaseClient<any, "public", any>, post: any, profileId: string) {
  if (!post || post.deleted_at) return false;
  if (post.author_id === profileId || post.visibility === "public") return true;
  if (post.visibility !== "friends") return false;
  const { data, error } = await admin.from("friendships").select("id")
    .eq("status", "accepted")
    .or(`and(requester_id.eq.${profileId},addressee_id.eq.${post.author_id}),and(requester_id.eq.${post.author_id},addressee_id.eq.${profileId})`)
    .limit(1);
  if (error) throw error;
  return (data ?? []).length > 0;
}

async function resolveProfile(admin: SupabaseClient<any, "public", any>, uid: string) {
  return await admin.from("profiles").select(PROFILE_FIELDS).eq("firebase_uid", uid).maybeSingle();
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
    const validation = validateProfileUpdates(input);
    if (!validation.ok) return json(400, { error: validation.error });
    const updates: Record<string, string> = { ...validation.updates };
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
    const validation = validatePost(input);
    if (!validation.ok) return json(400, { error: validation.error });
    const { body, visibility } = validation;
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
    let feed = [...posts.values()];
    const { data: myShares, error: shareReadError } = await admin.from("post_shares")
      .select("post_id,caption,created_at").eq("user_id", currentProfile.id)
      .order("created_at", { ascending: false }).limit(30);
    if (shareReadError) {
      console.error("Repost lookup failed", shareReadError.code);
      return json(500, { error: "Could not load your feed." });
    }
    const sharedIds = [...new Set((myShares ?? []).map((share) => share.post_id))];
    if (sharedIds.length) {
      const { data: sharedPosts, error: sharedPostError } = await admin.from("posts")
        .select(POST_FIELDS).in("id", sharedIds).is("deleted_at", null);
      if (sharedPostError) {
        console.error("Reposted post lookup failed", sharedPostError.code);
        return json(500, { error: "Could not load your feed." });
      }
      const sharesByPost = new Map((myShares ?? []).map((share) => [share.post_id, share]));
      for (const sharedPost of sharedPosts ?? []) {
        const share = sharesByPost.get(sharedPost.id);
        if (posts.has(sharedPost.id)) {
          posts.set(sharedPost.id, {
            ...posts.get(sharedPost.id),
            shared_by_you: true,
            share_caption: share?.caption ?? "",
          });
          continue;
        }
        let canView = false;
        try { canView = await canViewPost(admin, sharedPost, currentProfile.id); }
        catch (error) { console.error("Repost visibility check failed", error); return json(500, { error: "Could not verify repost visibility." }); }
        if (canView) {
          feed.push({ ...sharedPost, shared_by_you: true, share_caption: share?.caption ?? "" });
        }
      }
    }
    feed.sort((a, b) => new Date(String(b.created_at)).getTime() - new Date(String(a.created_at)).getTime());
    feed = feed.slice(0, 30);
    const feedIds = feed.map((post) => String(post.id));
    const { data: reactionRows, error: reactionError } = feedIds.length
      ? await admin.from("post_reactions").select("post_id,user_id,reaction").in("post_id", feedIds)
      : { data: [], error: null };
    if (reactionError) {
      console.error("Reaction summary query failed", reactionError.code);
      return json(500, { error: "Could not load your feed." });
    }
    const reactionCounts = new Map<string, Record<string, number>>();
    const myReactions = new Map<string, string>();
    for (const row of reactionRows ?? []) {
      const counts = reactionCounts.get(row.post_id) ?? {};
      counts[row.reaction] = (counts[row.reaction] ?? 0) + 1;
      reactionCounts.set(row.post_id, counts);
      if (row.user_id === currentProfile.id) myReactions.set(row.post_id, row.reaction);
    }
    const { data: commentRows, error: commentCountError } = feedIds.length
      ? await admin.from("post_comments").select("post_id").in("post_id", feedIds).is("deleted_at", null)
      : { data: [], error: null };
    if (commentCountError) {
      console.error("Comment count query failed", commentCountError.code);
      return json(500, { error: "Could not load your feed." });
    }
    const commentCounts = new Map<string, number>();
    for (const row of commentRows ?? []) {
      commentCounts.set(row.post_id, (commentCounts.get(row.post_id) ?? 0) + 1);
    }
    const enrichedFeed = feed.map((post) => ({
      ...post,
      reaction_counts: reactionCounts.get(String(post.id)) ?? {},
      my_reaction: myReactions.get(String(post.id)) ?? null,
      comment_count: commentCounts.get(String(post.id)) ?? 0,
    }));
    return json(200, { posts: enrichedFeed });
  }


  if (action === "post_read") {
    const postId = typeof input.post_id === "string" ? input.post_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(postId)) {
      return json(400, { error: "A valid post_id is required." });
    }
    const { data: post, error } = await admin.from("posts")
      .select(POST_FIELDS).eq("id", postId).is("deleted_at", null).maybeSingle();
    if (error) return json(500, { error: "Could not load the post." });
    let allowed = false;
    try { allowed = await canViewPost(admin, post, currentProfile.id); }
    catch (accessError) { console.error("Post access check failed", accessError); return json(500, { error: "Could not verify post access." }); }
    if (!allowed) return json(404, { error: "Post not found." });
    return json(200, { post });
  }

  if (action === "post_repost") {
    const postId = typeof input.post_id === "string" ? input.post_id : "";
    const caption = typeof input.caption === "string" ? input.caption.trim().slice(0, 500) : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(postId)) {
      return json(400, { error: "A valid post_id is required." });
    }
    const { data: post, error: postError } = await admin.from("posts")
      .select("id,author_id,visibility,deleted_at").eq("id", postId).maybeSingle();
    if (postError) return json(500, { error: "Could not load the post." });
    let allowed = false;
    try { allowed = await canViewPost(admin, post, currentProfile.id); }
    catch (accessError) { console.error("Repost access check failed", accessError); return json(500, { error: "Could not verify repost access." }); }
    if (!post || !allowed) return json(404, { error: "Post not found." });
    if (post.author_id === currentProfile.id) return json(400, { error: "You cannot repost your own post." });
    const { data: existing, error: existingError } = await admin.from("post_shares")
      .select("id").eq("post_id", postId).eq("user_id", currentProfile.id).maybeSingle();
    if (existingError) return json(500, { error: "Could not check your repost." });
    if (existing) return json(200, { reposted: false, already_reposted: true });
    const { data: share, error } = await admin.from("post_shares")
      .insert({ post_id: postId, user_id: currentProfile.id, caption })
      .select("id,post_id,user_id,caption,created_at").single();
    if (error || !share) {
      console.error("Repost create failed", error?.code ?? "unknown");
      return json(500, { error: "Could not repost this post." });
    }
    return json(201, { reposted: true, share });
  }

  if (action === "comment_read" || action === "comment_create" || action === "comment_delete") {
    const postId = typeof input.post_id === "string" ? input.post_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(postId)) {
      return json(400, { error: "A valid post_id is required." });
    }
    const { data: post, error: postError } = await admin.from("posts")
      .select("id,author_id,visibility,deleted_at").eq("id", postId).maybeSingle();
    if (postError) return json(500, { error: "Could not load the post." });
    let allowed = false;
    try { allowed = await canViewPost(admin, post, currentProfile.id); }
    catch (error) { console.error("Post access check failed", error); return json(500, { error: "Could not verify post access." }); }
    if (!allowed) return json(404, { error: "Post not found." });

    if (action === "comment_read") {
      const { data, error } = await admin.from("post_comments")
        .select("id,post_id,author_id,body,created_at")
        .eq("post_id", postId).is("deleted_at", null).order("created_at", { ascending: true }).limit(100);
      if (error) { console.error("Comment read failed", error.code); return json(500, { error: "Could not load comments." }); }
      return json(200, { comments: data ?? [] });
    }

    if (action === "comment_create") {
      const validation = validateComment(input);
      if (!validation.ok) return json(400, { error: validation.error });
      const { data, error } = await admin.from("post_comments")
        .insert({ post_id: postId, author_id: currentProfile.id, body: validation.body })
        .select("id,post_id,author_id,body,created_at").single();
      if (error || !data) { console.error("Comment create failed", error?.code ?? "unknown"); return json(500, { error: "Could not publish comment." }); }
      return json(201, { comment: data });
    }

    const commentId = typeof input.comment_id === "string" ? input.comment_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(commentId)) {
      return json(400, { error: "A valid comment_id is required." });
    }
    const { data: removed, error } = await admin.from("post_comments").update({ deleted_at: new Date().toISOString() })
      .eq("id", commentId).eq("post_id", postId).eq("author_id", currentProfile.id)
      .is("deleted_at", null).select("id").maybeSingle();
    if (error) { console.error("Comment delete failed", error.code); return json(500, { error: "Could not delete comment." }); }
    if (!removed) return json(404, { error: "Comment not found or not owned by you." });
    return json(200, { deleted: true, comment_id: commentId });
  }

  if (action === "reaction_toggle") {
    const postId = typeof input.post_id === "string" ? input.post_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(postId)) {
      return json(400, { error: "A valid post_id is required." });
    }
    const { data: post, error: postError } = await admin.from("posts")
      .select("id,author_id,visibility,deleted_at").eq("id", postId).maybeSingle();
    if (postError) return json(500, { error: "Could not load the post." });
    let allowed = false;
    try { allowed = await canViewPost(admin, post, currentProfile.id); }
    catch (error) { console.error("Post access check failed", error); return json(500, { error: "Could not verify post access." }); }
    if (!allowed) return json(404, { error: "Post not found." });

    const validation = validateReaction(input);
    if (!validation.ok) return json(400, { error: validation.error });
    const { data: existing, error: lookupError } = await admin.from("post_reactions")
      .select("reaction").eq("post_id", postId).eq("user_id", currentProfile.id).maybeSingle();
    if (lookupError) return json(500, { error: "Could not load your reaction." });
    let selected: string | null = validation.reaction;
    if (existing?.reaction === validation.reaction) {
      const { error } = await admin.from("post_reactions").delete().eq("post_id", postId).eq("user_id", currentProfile.id);
      if (error) return json(500, { error: "Could not remove your reaction." });
      selected = null;
    } else {
      const { error } = await admin.from("post_reactions").upsert(
        { post_id: postId, user_id: currentProfile.id, reaction: validation.reaction },
        { onConflict: "post_id,user_id" },
      );
      if (error) return json(500, { error: "Could not save your reaction." });
    }
    const { data: reactions, error: countError } = await admin.from("post_reactions")
      .select("reaction").eq("post_id", postId);
    if (countError) return json(500, { error: "Reaction saved, but counts could not be loaded." });
    const counts: Record<string, number> = {};
    for (const item of reactions ?? []) counts[item.reaction] = (counts[item.reaction] ?? 0) + 1;
    return json(200, { post_id: postId, my_reaction: selected, counts });
  }

  return json(400, { error: "Unsupported action." });
});
