import { createClient, type SupabaseClient } from "@supabase/supabase-js";
import { createRemoteJWKSet, jwtVerify } from "jose";
import { validateComment, validatePost, validatePostDestination, validateProfileUpdates, validateReaction, validateStory } from "./validation.ts";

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
const POST_FIELDS = "id,author_id,body,visibility,page_id,group_id,created_at,updated_at";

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
    const email = typeof claims.email === "string" ? claims.email.trim().toLowerCase() : "";

    // Preserve existing Supabase-authenticated accounts by linking only an
    // email-confirmed Supabase user to the already-verified Firebase identity.
    if (!email) {
      return json(403, { error: "A verified Firebase email address is required to link your PeopleHub account." });
    }
    {
      // Supabase Auth's admin list is paginated. Search beyond the first page
      // so established accounts are never silently duplicated after 1,000 users.
      let matchingUser: { id: string; email?: string; email_confirmed_at?: string | null } | null = null;
      for (let page = 1; page <= 100; page++) {
        const { data: authUsers, error: authUsersError } = await admin.auth.admin.listUsers({
          page,
          perPage: 1000,
        });
        if (authUsersError) {
          console.error("Legacy account lookup failed", authUsersError.message);
          return json(500, { error: "Could not safely link your existing PeopleHub account." });
        }
        const matches = authUsers.users.filter((user) =>
          user.email?.trim().toLowerCase() === email && !!user.email_confirmed_at
        );
        if (matches.length > 1) {
          return json(409, { error: "Multiple existing accounts match this email. Contact PeopleHub support before linking." });
        }
        if (matches.length === 1) {
          matchingUser = matches[0];
          break;
        }
        if (authUsers.users.length < 1000) break;
      }
      if (matchingUser) {
        const { data: legacyProfile, error: legacyProfileError } = await admin
          .from("profiles").select(PROFILE_FIELDS).eq("id", matchingUser.id).maybeSingle();
        if (legacyProfileError) {
          console.error("Legacy profile lookup failed", legacyProfileError.code);
          return json(500, { error: "Could not safely link your existing PeopleHub account." });
        }
        if (legacyProfile) {
          if (legacyProfile.firebase_uid && legacyProfile.firebase_uid !== uid) {
            return json(409, { error: "This PeopleHub account is already linked to another sign-in." });
          }
          const { data: linked, error: linkError } = await admin.from("profiles")
            .update({ firebase_uid: uid, updated_at: new Date().toISOString() })
            .eq("id", matchingUser.id).is("firebase_uid", null)
            .select(PROFILE_FIELDS).maybeSingle();
          if (linkError) {
            console.error("Legacy account link failed", linkError.code);
            return json(409, { error: "Could not link this Firebase account to the existing PeopleHub profile." });
          }
          if (linked) return json(200, { profile: linked, linked_existing_account: true });
          const { data: raced } = await resolveProfile(admin, uid);
          if (raced) return json(200, { profile: raced, linked_existing_account: true });
          return json(409, { error: "This PeopleHub account changed while it was being linked. Please sign in again." });
        }
      }
    }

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

  if (action === "page_create" || action === "group_create") {
    const name = typeof input.name === "string" ? input.name.trim() : "";
    const description = typeof input.description === "string" ? input.description.trim() : "";
    if (name.length < 2 || name.length > 80) return json(400, { error: "Name must be between 2 and 80 characters." });
    if (description.length > 500) return json(400, { error: "Description must be 500 characters or fewer." });
    if (action === "page_create") {
      const slugBase = name.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "").slice(0, 42);
      const slug = `${slugBase || "page"}-${crypto.randomUUID().slice(0, 8)}`;
      const { data: page, error } = await admin.from("pages")
        .insert({ owner_id: currentProfile.id, name, slug, description })
        .select("id,owner_id,name,slug,description,created_at").single();
      if (error || !page) return json(500, { error: "Could not create this Page." });
      const { error: memberError } = await admin.from("page_members")
        .insert({ page_id: page.id, user_id: currentProfile.id, role: "owner" });
      if (memberError) {
        await admin.from("pages").delete().eq("id", page.id);
        return json(500, { error: "Could not finish Page ownership setup." });
      }
      return json(201, { page });
    }
    const privacy = input.privacy === "private" ? "private" : "public";
    const { data: group, error } = await admin.from("groups")
      .insert({ owner_id: currentProfile.id, name, description, privacy })
      .select("id,owner_id,name,description,privacy,created_at").single();
    if (error || !group) return json(500, { error: "Could not create this Group." });
    const { error: memberError } = await admin.from("group_members")
      .insert({ group_id: group.id, user_id: currentProfile.id, role: "owner", status: "active" });
    if (memberError) {
      await admin.from("groups").delete().eq("id", group.id);
      return json(500, { error: "Could not finish Group ownership setup." });
    }
    return json(201, { group });
  }

  if (action === "group_join") {
    const groupId = typeof input.group_id === "string" ? input.group_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(groupId)) return json(400, { error: "A valid group_id is required." });
    const { data: group, error: groupError } = await admin.from("groups").select("id,privacy").eq("id", groupId).maybeSingle();
    if (groupError) return json(500, { error: "Could not load this Group." });
    if (!group) return json(404, { error: "Group not found." });
    const { data: existing, error: existingError } = await admin.from("group_members")
      .select("id,group_id,user_id,role,status,created_at")
      .eq("group_id", groupId).eq("user_id", currentProfile.id).maybeSingle();
    if (existingError) return json(500, { error: "Could not check existing Group membership." });
    if (existing?.status === "banned") return json(403, { error: "You are banned from this Group." });
    if (existing) return json(200, { membership: existing, existing: true });
    const status = group.privacy === "private" ? "pending" : "active";
    const { data: membership, error } = await admin.from("group_members")
      .insert({ group_id: groupId, user_id: currentProfile.id, role: "member", status })
      .select("id,group_id,user_id,role,status,created_at").single();
    if (error || !membership) {
      // A concurrent join may have created the unique membership row. Never
      // overwrite it: in particular, never turn a banned member into active.
      const { data: raced, error: raceError } = await admin.from("group_members")
        .select("id,group_id,user_id,role,status,created_at")
        .eq("group_id", groupId).eq("user_id", currentProfile.id).maybeSingle();
      if (raceError) return json(500, { error: "Could not verify Group membership." });
      if (raced?.status === "banned") return json(403, { error: "You are banned from this Group." });
      if (raced) return json(200, { membership: raced, existing: true });
      return json(500, { error: "Could not request Group membership." });
    }
    return json(200, { membership, existing: false });
  }

  if (action === "group_member_requests" || action === "group_member_decide") {
    const groupId = typeof input.group_id === "string" ? input.group_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(groupId)) {
      return json(400, { error: "A valid group_id is required." });
    }
    const { data: actor, error: actorError } = await admin.from("group_members")
      .select("role,status").eq("group_id", groupId).eq("user_id", currentProfile.id).maybeSingle();
    if (actorError) return json(500, { error: "Could not verify Group management permissions." });
    if (!actor || actor.status !== "active" || !["owner", "admin", "moderator"].includes(actor.role)) {
      return json(403, { error: "You do not have permission to manage this Group." });
    }

    if (action === "group_member_requests") {
      const { data: requests, error } = await admin.from("group_members")
        .select("id,user_id,role,status,created_at")
        .eq("group_id", groupId).eq("status", "pending")
        .order("created_at", { ascending: true }).limit(100);
      if (error) return json(500, { error: "Could not load pending Group requests." });
      const userIds = [...new Set((requests ?? []).map((request) => request.user_id))];
      const { data: people, error: peopleError } = userIds.length
        ? await admin.from("profiles").select("id,username,display_name,avatar_url").in("id", userIds)
        : { data: [], error: null };
      if (peopleError) return json(500, { error: "Could not load Group request profiles." });
      const byId = new Map((people ?? []).map((person) => [person.id, person]));
      return json(200, { requests: (requests ?? []).map((request) => ({ ...request, profile: byId.get(request.user_id) })) });
    }

    const memberId = typeof input.member_id === "string" ? input.member_id : "";
    const decision = typeof input.decision === "string" ? input.decision : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(memberId)) {
      return json(400, { error: "A valid member_id is required." });
    }
    if (!["approve", "reject", "ban"].includes(decision)) {
      return json(400, { error: "Decision must be approve, reject, or ban." });
    }
    if (decision === "ban" && !["owner", "admin"].includes(actor.role)) {
      return json(403, { error: "Only Group owners and admins can ban members." });
    }
    const { data: target, error: targetError } = await admin.from("group_members")
      .select("id,user_id,role,status")
      .eq("id", memberId).eq("group_id", groupId).maybeSingle();
    if (targetError) return json(500, { error: "Could not load the Group member." });
    if (!target) return json(404, { error: "Group member not found." });
    if (target.role === "owner" || target.user_id === currentProfile.id) {
      return json(403, { error: "You cannot change this Group membership." });
    }
    if (target.role === "admin" && actor.role !== "owner") {
      return json(403, { error: "Only the Group owner can manage another admin." });
    }
    if (decision !== "ban" && target.status !== "pending") {
      return json(409, { error: "Only pending membership requests can be approved or rejected." });
    }

    if (decision === "reject") {
      const { data: deleted, error } = await admin.from("group_members").delete()
        .eq("id", memberId).eq("group_id", groupId).eq("status", "pending").select("id").maybeSingle();
      if (error) return json(500, { error: "Could not reject this Group request." });
      if (!deleted) return json(409, { error: "This membership request is no longer pending." });
      return json(200, { rejected: true });
    }
    const status = decision === "approve" ? "active" : "banned";
    let updateQuery = admin.from("group_members").update({ status })
      .eq("id", memberId).eq("group_id", groupId);
    if (decision === "approve") updateQuery = updateQuery.eq("status", "pending");
    const { data: updated, error } = await updateQuery
      .select("id,group_id,user_id,role,status,created_at").maybeSingle();
    if (error) return json(500, { error: "Could not update Group membership." });
    if (!updated) return json(409, { error: "This Group membership changed before your decision could be saved." });
    return json(200, { membership: updated, approved: decision === "approve", banned: decision === "ban" });
  }

  if (action === "page_list") {
    const { data, error } = await admin.from("page_members")
      .select("role,page:pages(id,name,slug,description,owner_id,created_at)")
      .eq("user_id", currentProfile.id);
    if (error) return json(500, { error: "Could not load your Pages." });
    return json(200, { pages: data ?? [] });
  }

  if (action === "group_list") {
    const { data, error } = await admin.from("group_members")
      .select("role,status,group:groups(id,name,description,privacy,owner_id,created_at)")
      .eq("user_id", currentProfile.id).eq("status", "active");
    if (error) return json(500, { error: "Could not load your Groups." });
    return json(200, { groups: data ?? [] });
  }

  if (action === "post_create") {
    const validation = validatePost(input);
    if (!validation.ok) return json(400, { error: validation.error });
    const { body, visibility } = validation;
    const destination = validatePostDestination(input);
    if (!destination.ok) return json(400, { error: destination.error });
    const { destinationType, destinationId } = destination;
    const insert: Record<string, unknown> = { author_id: currentProfile.id, body, visibility, page_id: null, group_id: null };
    if (destinationType !== "profile") {
      if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(destinationId)) {
        return json(400, { error: "A valid destination_id is required." });
      }
      if (destinationType === "page") {
        const { data: membership, error } = await admin.from("page_members").select("role")
          .eq("page_id", destinationId).eq("user_id", currentProfile.id)
          .in("role", ["owner", "admin", "editor"]).maybeSingle();
        if (error) return json(500, { error: "Could not verify Page publishing permissions." });
        if (!membership) return json(403, { error: "You need Page owner, admin, or editor access to publish here." });
        insert.page_id = destinationId;
      } else {
        const { data: membership, error } = await admin.from("group_members").select("role")
          .eq("group_id", destinationId).eq("user_id", currentProfile.id).eq("status", "active")
          .in("role", ["owner", "admin", "moderator", "member"]).maybeSingle();
        if (error) return json(500, { error: "Could not verify Group publishing permissions." });
        if (!membership) return json(403, { error: "Join this Group before publishing to it." });
        insert.group_id = destinationId;
      }
    }
    const { data: created, error } = await admin.from("posts").insert(insert).select(POST_FIELDS).single();
    if (error || !created) {
      console.error("Post creation failed", error?.code ?? "unknown");
      return json(500, { error: "Could not publish your post." });
    }
    return json(201, { post: created });
  }

  if (action === "page_feed_read" || action === "group_feed_read") {
    const isPage = action === "page_feed_read";
    let isPrivateGroup = false;
    const id = typeof input.destination_id === "string" ? input.destination_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(id)) {
      return json(400, { error: "A valid destination_id is required." });
    }
    if (isPage) {
      const { data: page, error: pageError } = await admin.from("pages").select("id").eq("id", id).maybeSingle();
      if (pageError) return json(500, { error: "Could not load this Page." });
      if (!page) return json(404, { error: "Page not found." });
    } else {
      const { data: group, error: groupError } = await admin.from("groups").select("id,privacy").eq("id", id).maybeSingle();
      if (groupError) return json(500, { error: "Could not load this Group." });
      if (!group) return json(404, { error: "Group not found." });
      if (group.privacy === "private") {
        isPrivateGroup = true;
        const { data: membership, error } = await admin.from("group_members").select("id")
          .eq("group_id", id).eq("user_id", currentProfile.id).eq("status", "active").maybeSingle();
        if (error) return json(500, { error: "Could not verify Group membership." });
        if (!membership) return json(403, { error: "Join this private Group to view its posts." });
      }
    }
    const column = isPage ? "page_id" : "group_id";
    const { data: posts, error } = await admin.from("posts").select(POST_FIELDS)
      .eq(column, id).is("deleted_at", null).order("created_at", { ascending: false }).limit(50);
    if (error) return json(500, { error: "Could not load this destination feed." });

    // Public destination feeds still respect each post author's audience.
    // Private Group members can see posts shared inside their private Group.
    let visiblePosts = posts ?? [];
    if (isPage || !isPrivateGroup) {
      const filtered: typeof visiblePosts = [];
      for (const post of visiblePosts) {
        try {
          if (await canViewPost(admin, post, currentProfile.id)) filtered.push(post);
        } catch (accessError) {
          console.error("Destination post visibility check failed", accessError);
          return json(500, { error: "Could not verify destination post visibility." });
        }
      }
      visiblePosts = filtered;
    }
    return json(200, { posts: visiblePosts });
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
    const destinationType = input.destination_type === "page" || input.destination_type === "group" ? input.destination_type : "profile";
    if (destinationType !== "profile") {
      const destinationId = typeof input.destination_id === "string" ? input.destination_id : "";
      if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(destinationId)) return json(400, { error: "A valid destination_id is required." });
      let permitted = false;
      if (destinationType === "page") {
        const { data: membership, error: memberError } = await admin.from("page_members").select("role")
          .eq("page_id", destinationId).eq("user_id", currentProfile.id).in("role", ["owner", "admin", "editor"]).maybeSingle();
        if (memberError) return json(500, { error: "Could not verify Page permissions." });
        permitted = !!membership;
      } else {
        const { data: membership, error: memberError } = await admin.from("group_members").select("role")
          .eq("group_id", destinationId).eq("user_id", currentProfile.id).eq("status", "active")
          .in("role", ["owner", "admin", "moderator"]).maybeSingle();
        if (memberError) return json(500, { error: "Could not verify Group permissions." });
        permitted = !!membership;
      }
      if (!permitted) return json(403, { error: "You need Page editor/admin access or Group moderator/admin access to repost there." });
      const destination = destinationType === "page" ? { page_id: destinationId, group_id: null } : { page_id: null, group_id: destinationId };
      const destinationColumn = destinationType === "page" ? "page_id" : "group_id";
      const { data: existing, error: existingError } = await admin.from("post_reposts").select("id")
        .eq("post_id", postId).eq("destination_type", destinationType).eq(destinationColumn, destinationId).maybeSingle();
      if (existingError) return json(500, { error: "Could not check the existing repost." });
      if (existing) return json(200, { reposted: false, already_reposted: true });
      const { data: repost, error } = await admin.from("post_reposts")
        .insert({ post_id: postId, user_id: currentProfile.id, destination_type: destinationType, ...destination, caption })
        .select("id,post_id,user_id,destination_type,page_id,group_id,caption,created_at").single();
      if (error || !repost) return json(500, { error: "Could not repost to this destination." });
      return json(201, { reposted: true, repost });
    }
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

  if (action === "story_create") {
    const validation = validateStory(input);
    if (!validation.ok) return json(400, { error: validation.error });
    const { body, visibility } = validation;
    const now = new Date().toISOString();
    const expiresAt = new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString();
    const { data: story, error } = await admin.from("stories").insert({
      author_id: currentProfile.id, body, visibility, expires_at: expiresAt,
    }).select("id,author_id,body,visibility,created_at,expires_at").single();
    if (error || !story) return json(500, { error: "Could not publish your Story." });
    return json(201, { story });
  }

  if (action === "story_read") {
    const { data: friendships, error: friendError } = await admin.from("friendships").select("requester_id,addressee_id")
      .eq("status", "accepted").or(`requester_id.eq.${currentProfile.id},addressee_id.eq.${currentProfile.id}`).limit(500);
    if (friendError) return json(500, { error: "Could not load Story friend access." });
    const friendIds = [...new Set((friendships ?? []).map((f) => f.requester_id === currentProfile.id ? f.addressee_id : f.requester_id))];
    const visibleIds = [...friendIds, currentProfile.id];
    const activeAfter = new Date().toISOString();
    const storyFields = "id,author_id,body,visibility,created_at,expires_at";
    const [friendStories, publicStories] = await Promise.all([
      admin.from("stories").select(storyFields).gt("expires_at", activeAfter).is("deleted_at", null)
        .in("author_id", visibleIds).order("created_at", { ascending: false }).limit(100),
      // Public Stories must be queried independently; restricting this query to
      // friend IDs accidentally hid public Stories from non-friends.
      admin.from("stories").select(storyFields).eq("visibility", "public")
        .gt("expires_at", activeAfter).is("deleted_at", null)
        .order("created_at", { ascending: false }).limit(100),
    ]);
    if (friendStories.error || publicStories.error) return json(500, { error: "Could not load active Stories." });
    const uniqueStories = new Map<string, any>();
    for (const story of [...(friendStories.data ?? []), ...(publicStories.data ?? [])]) uniqueStories.set(story.id, story);
    // Select the newest 100 across both audiences, then restore chronological
    // order for the Story viewer.
    const stories = [...uniqueStories.values()]
      .sort((a, b) => b.created_at.localeCompare(a.created_at)).slice(0, 100).reverse();
    const filtered = stories.filter((story) =>
      story.author_id === currentProfile.id || story.visibility === "public" || (story.visibility === "friends" && friendIds.includes(story.author_id))
    );
    const result = [];
    for (const story of filtered) {
      const { data: author, error: authorError } = await admin.from("profiles")
        .select("id,username,display_name,avatar_url").eq("id", story.author_id).maybeSingle();
      if (authorError) return json(500, { error: "Could not load Story author." });
      result.push({ ...story, author });
    }
    return json(200, { stories: result });
  }

  if (action === "story_delete") {
    const storyId = typeof input.story_id === "string" ? input.story_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(storyId)) return json(400, { error: "A valid story_id is required." });
    const { data, error } = await admin.from("stories").update({ deleted_at: new Date().toISOString() })
      .eq("id", storyId).eq("author_id", currentProfile.id).is("deleted_at", null).select("id").maybeSingle();
    if (error) return json(500, { error: "Could not delete this Story." });
    if (!data) return json(404, { error: "Story not found." });
    return json(200, { deleted: true });
  }

  if (action === "friend_search") {
    const query = typeof input.query === "string" ? input.query.trim().slice(0, 80) : "";
    if (query.length < 2) return json(400, { error: "Enter at least two characters to search." });
    const safeQuery = query.replace(/[,%_\\]/g, "");
    if (safeQuery.length < 2) return json(400, { error: "Search text is not valid." });
    const { data, error } = await admin.from("profiles").select("id,username,display_name,bio,avatar_url")
      .neq("id", currentProfile.id).or(`display_name.ilike.%${safeQuery}%,username.ilike.%${safeQuery}%`)
      .order("display_name", { ascending: true }).limit(30);
    if (error) return json(500, { error: "Could not search PeopleHub members." });
    const { data: relationships, error: relError } = await admin.from("friendships").select("id,requester_id,addressee_id,status")
      .or(`requester_id.eq.${currentProfile.id},addressee_id.eq.${currentProfile.id}`);
    if (relError) return json(500, { error: "Could not check existing friend relationships." });
    const relByPerson = new Map((relationships ?? []).map((r) => [r.requester_id === currentProfile.id ? r.addressee_id : r.requester_id, r]));
    return json(200, { people: (data ?? []).map((person) => {
      const rel = relByPerson.get(person.id);
      return { ...person, friendship_id: rel?.id ?? null, friendship_status: rel?.status ?? null,
        request_direction: rel ? (rel.requester_id === currentProfile.id ? "outgoing" : "incoming") : null };
    }) });
  }
  if (action === "friend_list") {
    const { data: relationships, error } = await admin.from("friendships").select("id,requester_id,addressee_id,status,created_at")
      .eq("status", "accepted").or(`requester_id.eq.${currentProfile.id},addressee_id.eq.${currentProfile.id}`)
      .order("updated_at", { ascending: false }).limit(500);
    if (error) return json(500, { error: "Could not load your friends." });
    const ids = [...new Set((relationships ?? []).map((r) => r.requester_id === currentProfile.id ? r.addressee_id : r.requester_id))];
    const { data: people, error: peopleError } = ids.length ? await admin.from("profiles").select("id,username,display_name,bio,avatar_url").in("id", ids) : { data: [], error: null };
    if (peopleError) return json(500, { error: "Could not load friend profiles." });
    const byId = new Map((people ?? []).map((p) => [p.id, p]));
    return json(200, { friends: (relationships ?? []).map((r) => ({ friendship_id: r.id, profile: byId.get(r.requester_id === currentProfile.id ? r.addressee_id : r.requester_id) })).filter((r) => r.profile) });
  }
  if (action === "friend_requests") {
    const { data: requests, error } = await admin.from("friendships").select("id,requester_id,created_at")
      .eq("addressee_id", currentProfile.id).eq("status", "pending").order("created_at", { ascending: false }).limit(100);
    if (error) return json(500, { error: "Could not load friend requests." });
    const ids = (requests ?? []).map((r) => r.requester_id);
    const { data: people, error: peopleError } = ids.length ? await admin.from("profiles").select("id,username,display_name,bio,avatar_url").in("id", ids) : { data: [], error: null };
    if (peopleError) return json(500, { error: "Could not load request profiles." });
    const byId = new Map((people ?? []).map((p) => [p.id, p]));
    return json(200, { requests: (requests ?? []).map((r) => ({ request_id: r.id, profile: byId.get(r.requester_id) })).filter((r) => r.profile) });
  }
  if (action === "friend_request") {
    const targetId = typeof input.profile_id === "string" ? input.profile_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(targetId)) return json(400, { error: "A valid profile_id is required." });
    if (targetId === currentProfile.id) return json(400, { error: "You cannot add yourself." });
    const { data: target, error: targetError } = await admin.from("profiles").select("id").eq("id", targetId).maybeSingle();
    if (targetError) return json(500, { error: "Could not verify this member." });
    if (!target) return json(404, { error: "Member not found." });
    const { data: existing, error } = await admin.from("friendships").select("id,requester_id,addressee_id,status")
      .or(`and(requester_id.eq.${currentProfile.id},addressee_id.eq.${targetId}),and(requester_id.eq.${targetId},addressee_id.eq.${currentProfile.id})`).maybeSingle();
    if (error) return json(500, { error: "Could not check this friend relationship." });
    if (existing?.status === "accepted") return json(409, { error: "You are already friends." });
    if (existing?.status === "pending" && existing.addressee_id === currentProfile.id) {
      const { data: accepted, error: ae } = await admin.from("friendships").update({ status: "accepted", updated_at: new Date().toISOString() }).eq("id", existing.id).eq("addressee_id", currentProfile.id).select("id").single();
      if (ae || !accepted) return json(500, { error: "Could not accept the incoming request." });
      return json(200, { accepted: true });
    }
    if (existing?.status === "pending") return json(409, { error: "A friend request is already pending." });
    if (existing && (existing.status === "rejected" || existing.status === "cancelled")) {
      const { data: reopened, error: reopenError } = await admin.from("friendships")
        .update({ requester_id: currentProfile.id, addressee_id: targetId, status: "pending", updated_at: new Date().toISOString() })
        .eq("id", existing.id).select("id,status").single();
      if (reopenError || !reopened) return json(500, { error: "Could not reopen this friend request." });
      return json(200, { request: reopened, reopened: true });
    }
    const { data: created, error: ce } = await admin.from("friendships").insert({ requester_id: currentProfile.id, addressee_id: targetId, status: "pending" }).select("id,status").single();
    if (ce || !created) return json(500, { error: "Could not send the friend request." });
    return json(201, { request: created });
  }
  if (action === "friend_accept") {
    const requestId = typeof input.request_id === "string" ? input.request_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(requestId)) return json(400, { error: "A valid request_id is required." });
    const { data, error } = await admin.from("friendships").update({ status: "accepted", updated_at: new Date().toISOString() }).eq("id", requestId).eq("addressee_id", currentProfile.id).eq("status", "pending").select("id").maybeSingle();
    if (error) return json(500, { error: "Could not accept this request." });
    if (!data) return json(404, { error: "Friend request not found." });
    return json(200, { accepted: true });
  }
  if (action === "friend_remove") {
    const friendshipId = typeof input.friendship_id === "string" ? input.friendship_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(friendshipId)) return json(400, { error: "A valid friendship_id is required." });
    const { data, error } = await admin.from("friendships").update({ status: "cancelled", updated_at: new Date().toISOString() }).eq("id", friendshipId)
      .or(`requester_id.eq.${currentProfile.id},addressee_id.eq.${currentProfile.id}`).in("status", ["accepted", "pending"]).select("id").maybeSingle();
    if (error) return json(500, { error: "Could not remove this friend relationship." });
    if (!data) return json(404, { error: "Friend relationship not found." });
    return json(200, { removed: true });
  }
  if (action === "chat_create") {
    const targetId = typeof input.profile_id === "string" ? input.profile_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(targetId)) return json(400, { error: "A valid profile_id is required." });
    if (targetId === currentProfile.id) return json(400, { error: "You cannot start a conversation with yourself." });
    const { data: friend, error: friendError } = await admin.from("friendships").select("id").eq("status", "accepted")
      .or(`and(requester_id.eq.${currentProfile.id},addressee_id.eq.${targetId}),and(requester_id.eq.${targetId},addressee_id.eq.${currentProfile.id})`).maybeSingle();
    if (friendError) return json(500, { error: "Could not verify this friend." });
    if (!friend) return json(403, { error: "You can message accepted friends only." });
    const [participantA, participantB] = [currentProfile.id, targetId].sort();
    const { data: existingConversation, error: existingConversationError } = await admin.from("chat_conversations")
      .select("id,created_at,updated_at")
      .eq("participant_a", participantA).eq("participant_b", participantB).maybeSingle();
    if (existingConversationError) return json(500, { error: "Could not check existing conversations." });
    if (existingConversation) return json(200, { conversation: existingConversation, existing: true });

    // The unique pair index makes this safe when both users create a chat at once.
    const { data: conversation, error: createError } = await admin.from("chat_conversations")
      .insert({ created_by: currentProfile.id, participant_a: participantA, participant_b: participantB })
      .select("id,created_at,updated_at").single();
    if (createError || !conversation) {
      const { data: raced, error: raceError } = await admin.from("chat_conversations")
        .select("id,created_at,updated_at")
        .eq("participant_a", participantA).eq("participant_b", participantB).maybeSingle();
      if (!raceError && raced) return json(200, { conversation: raced, existing: true });
      return json(500, { error: "Could not create this conversation." });
    }
    const { error: participantError } = await admin.from("chat_participants").insert([
      { conversation_id: conversation.id, user_id: currentProfile.id },
      { conversation_id: conversation.id, user_id: targetId },
    ]);
    if (participantError) {
      await admin.from("chat_conversations").delete().eq("id", conversation.id);
      return json(500, { error: "Could not set up conversation participants." });
    }
    return json(201, { conversation, existing: false });
  }

  if (action === "chat_list") {
    const { data: memberships, error } = await admin.from("chat_participants").select("conversation_id").eq("user_id", currentProfile.id).limit(100);
    if (error) return json(500, { error: "Could not load your conversations." });
    const ids = [...new Set((memberships ?? []).map((m) => m.conversation_id))];
    const { data: conversations, error: convError } = ids.length ? await admin.from("chat_conversations").select("id,created_at,updated_at").in("id", ids).order("updated_at", { ascending: false }).limit(100) : { data: [], error: null };
    if (convError) return json(500, { error: "Could not load your conversations." });
    const results = [];
    for (const conv of conversations ?? []) {
      const { data: members, error: memberError } = await admin.from("chat_participants").select("user_id,last_read_at").eq("conversation_id", conv.id).neq("user_id", currentProfile.id);
      if (memberError) return json(500, { error: "Could not load conversation participants." });
      const otherId = members?.[0]?.user_id;
      if (!otherId) continue;
      const { data: person, error: profileError } = await admin.from("profiles").select("id,username,display_name,avatar_url").eq("id", otherId).maybeSingle();
      if (profileError) return json(500, { error: "Could not load conversation profile." });
      const { data: lastMessage, error: messageError } = await admin.from("chat_messages").select("id,sender_id,body,created_at").eq("conversation_id", conv.id).is("deleted_at", null).order("created_at", { ascending: false }).limit(1).maybeSingle();
      if (messageError) return json(500, { error: "Could not load latest message." });
      results.push({ ...conv, other_profile: person, last_message: lastMessage });
    }
    return json(200, { conversations: results });
  }

  if (action === "chat_read" || action === "chat_send") {
    const conversationId = typeof input.conversation_id === "string" ? input.conversation_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(conversationId)) return json(400, { error: "A valid conversation_id is required." });
    const { data: membership, error: membershipError } = await admin.from("chat_participants").select("id").eq("conversation_id", conversationId).eq("user_id", currentProfile.id).maybeSingle();
    if (membershipError) return json(500, { error: "Could not verify conversation access." });
    if (!membership) return json(404, { error: "Conversation not found." });
    if (action === "chat_read") {
      const beforeCreatedAt = typeof input.before_created_at === "string" ? input.before_created_at : "";
      const beforeId = typeof input.before_id === "string" ? input.before_id : "";
      if (beforeCreatedAt && (!Number.isFinite(Date.parse(beforeCreatedAt)) ||
          !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(beforeId))) {
        return json(400, { error: "A valid message pagination cursor is required." });
      }
      let messageQuery = admin.from("chat_messages").select("id,conversation_id,sender_id,body,created_at,edited_at")
        .eq("conversation_id", conversationId).is("deleted_at", null);
      if (beforeCreatedAt) {
        const cursorTime = new Date(beforeCreatedAt).toISOString();
        messageQuery = messageQuery.or(`created_at.lt.${cursorTime},and(created_at.eq.${cursorTime},id.lt.${beforeId})`);
      }
      const { data: newestFirst, error } = await messageQuery
        .order("created_at", { ascending: false }).order("id", { ascending: false }).limit(100);
      if (error) return json(500, { error: "Could not load messages." });
      const messages = (newestFirst ?? []).reverse();
      const oldest = messages[0];
      const nextBefore = messages.length === 100 && oldest
        ? { created_at: oldest.created_at, id: oldest.id }
        : null;
      const { error: readError } = await admin.from("chat_participants").update({ last_read_at: new Date().toISOString() }).eq("id", membership.id);
      if (readError) return json(500, { error: "Messages loaded, but read status could not be updated." });
      return json(200, { messages, next_before: nextBefore });
    }
    const body = typeof input.body === "string" ? input.body.trim() : "";
    if (!body || body.length > 4000) return json(400, { error: "Message must be between 1 and 4000 characters." });
    const { data: message, error: sendError } = await admin.from("chat_messages").insert({ conversation_id: conversationId, sender_id: currentProfile.id, body })
      .select("id,conversation_id,sender_id,body,created_at").single();
    if (sendError || !message) return json(500, { error: "Could not send this message." });
    const { error: updateError } = await admin.from("chat_conversations").update({ updated_at: new Date().toISOString() }).eq("id", conversationId);
    if (updateError) console.error("Conversation timestamp update failed", updateError.code);
    return json(201, { message });
  }


  // Video operations: the Firebase-verified profile owns each private Storage object.
  if (action === "video_upload_prepare") {
    const title = typeof input.title === "string" ? input.title.trim() : "";
    const description = typeof input.description === "string" ? input.description.trim() : "";
    const mimeType = typeof input.mime_type === "string" ? input.mime_type : "";
    const sizeBytes = typeof input.size_bytes === "number" ? input.size_bytes : 0;
    const visibility = typeof input.visibility === "string" ? input.visibility : "public";
    if (title.length < 1 || title.length > 120) return json(400, { error: "Video title must be between 1 and 120 characters." });
    if (description.length > 2000) return json(400, { error: "Video description must be at most 2000 characters." });
    if (mimeType !== "video/mp4" && mimeType !== "video/webm") return json(400, { error: "Only MP4 and WebM videos are supported." });
    if (!Number.isInteger(sizeBytes) || sizeBytes < 1 || sizeBytes > 262144000) return json(400, { error: "Video size must be between 1 byte and 250 MiB." });
    if (visibility !== "public" && visibility !== "private") return json(400, { error: "Visibility must be public or private." });
    const extension = mimeType === "video/mp4" ? "mp4" : "webm";
    const storagePath = `${currentProfile.id}/${crypto.randomUUID()}.${extension}`;
    const { data, error } = await admin.storage.from("peoplehub-videos").createSignedUploadUrl(storagePath);
    if (error || !data) {
      console.error("Video signed upload URL creation failed", error?.message);
      return json(500, { error: "Could not prepare video upload." });
    }
    return json(200, { upload: { path: storagePath, signed_url: data.signedUrl, token: data.token }, video: { title, description, mime_type: mimeType, size_bytes: sizeBytes, visibility } });
  }

  if (action === "video_publish") {
    const storagePath = typeof input.storage_path === "string" ? input.storage_path : "";
    const title = typeof input.title === "string" ? input.title.trim() : "";
    const description = typeof input.description === "string" ? input.description.trim() : "";
    const mimeType = typeof input.mime_type === "string" ? input.mime_type : "";
    const sizeBytes = typeof input.size_bytes === "number" ? input.size_bytes : 0;
    const visibility = typeof input.visibility === "string" ? input.visibility : "public";
    const pathPrefix = `${currentProfile.id}/`;
    const fileName = storagePath.startsWith(pathPrefix) ? storagePath.slice(pathPrefix.length) : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\.(mp4|webm)$/i.test(fileName)) {
      return json(400, { error: "Storage path is invalid or not owned by this account." });
    }
    if (title.length < 1 || title.length > 120 || description.length > 2000) return json(400, { error: "Video title or description is invalid." });
    if (mimeType !== "video/mp4" && mimeType !== "video/webm") return json(400, { error: "Only MP4 and WebM videos are supported." });
    if (!Number.isInteger(sizeBytes) || sizeBytes < 1 || sizeBytes > 262144000) return json(400, { error: "Video size is invalid." });
    if (visibility !== "public" && visibility !== "private") return json(400, { error: "Visibility must be public or private." });
    const { data: objects, error: objectError } = await admin.storage.from("peoplehub-videos").list(currentProfile.id, { search: fileName, limit: 10 });
    if (objectError) return json(500, { error: "Could not verify uploaded video." });
    if (!(objects ?? []).some((object) => object.name === fileName)) return json(409, { error: "Uploaded video was not found in your private storage." });
    const { data: video, error } = await admin.from("videos").insert({
      owner_id: currentProfile.id, title, description, storage_path: storagePath,
      mime_type: mimeType, size_bytes: sizeBytes, visibility,
    }).select("id,owner_id,title,description,mime_type,size_bytes,visibility,created_at").single();
    if (error || !video) {
      console.error("Video metadata publish failed", error?.code);
      return json(500, { error: "Could not publish video metadata." });
    }
    const { data: playback, error: playbackError } = await admin.storage.from("peoplehub-videos").createSignedUrl(storagePath, 3600);
    return json(201, { video, playback_url: playbackError ? null : playback?.signedUrl ?? null });
  }

  if (action === "video_list") {
    const { data: videos, error } = await admin.from("videos")
      .select("id,owner_id,title,description,storage_path,mime_type,size_bytes,visibility,created_at")
      .or(`visibility.eq.public,owner_id.eq.${currentProfile.id}`)
      .order("created_at", { ascending: false }).limit(50);
    if (error) {
      console.error("Video list failed", error.code);
      return json(500, { error: "Could not load videos." });
    }
    const results = [];
    for (const video of videos ?? []) {
      const { data: signed, error: signedError } = await admin.storage.from("peoplehub-videos").createSignedUrl(video.storage_path, 3600);
      results.push({ ...video, playback_url: signedError ? null : signed?.signedUrl ?? null });
    }
    return json(200, { videos: results });
  }

  if (action === "video_delete") {
    const videoId = typeof input.video_id === "string" ? input.video_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(videoId)) return json(400, { error: "A valid video_id is required." });
    const { data: video, error: lookupError } = await admin.from("videos").select("id,storage_path").eq("id", videoId).eq("owner_id", currentProfile.id).maybeSingle();
    if (lookupError) return json(500, { error: "Could not verify video ownership." });
    if (!video) return json(404, { error: "Video not found." });
    const { error: storageError } = await admin.storage.from("peoplehub-videos").remove([video.storage_path]);
    if (storageError) return json(500, { error: "Could not remove video media." });
    const { error: deleteError } = await admin.from("videos").delete().eq("id", videoId).eq("owner_id", currentProfile.id);
    if (deleteError) return json(500, { error: "Media was removed, but video metadata could not be deleted." });
    return json(200, { deleted: true });
  }

  // Preserve the existing notification API used by the current Android app.")}/[0-9a-f-]{36}\\.(mp4|webm)import { createClient, type SupabaseClient } from "@supabase/supabase-js";
import { createRemoteJWKSet, jwtVerify } from "jose";
import { validateComment, validatePost, validatePostDestination, validateProfileUpdates, validateReaction, validateStory } from "./validation.ts";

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
const POST_FIELDS = "id,author_id,body,visibility,page_id,group_id,created_at,updated_at";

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
    const email = typeof claims.email === "string" ? claims.email.trim().toLowerCase() : "";

    // Preserve existing Supabase-authenticated accounts by linking only an
    // email-confirmed Supabase user to the already-verified Firebase identity.
    if (!email) {
      return json(403, { error: "A verified Firebase email address is required to link your PeopleHub account." });
    }
    {
      // Supabase Auth's admin list is paginated. Search beyond the first page
      // so established accounts are never silently duplicated after 1,000 users.
      let matchingUser: { id: string; email?: string; email_confirmed_at?: string | null } | null = null;
      for (let page = 1; page <= 100; page++) {
        const { data: authUsers, error: authUsersError } = await admin.auth.admin.listUsers({
          page,
          perPage: 1000,
        });
        if (authUsersError) {
          console.error("Legacy account lookup failed", authUsersError.message);
          return json(500, { error: "Could not safely link your existing PeopleHub account." });
        }
        const matches = authUsers.users.filter((user) =>
          user.email?.trim().toLowerCase() === email && !!user.email_confirmed_at
        );
        if (matches.length > 1) {
          return json(409, { error: "Multiple existing accounts match this email. Contact PeopleHub support before linking." });
        }
        if (matches.length === 1) {
          matchingUser = matches[0];
          break;
        }
        if (authUsers.users.length < 1000) break;
      }
      if (matchingUser) {
        const { data: legacyProfile, error: legacyProfileError } = await admin
          .from("profiles").select(PROFILE_FIELDS).eq("id", matchingUser.id).maybeSingle();
        if (legacyProfileError) {
          console.error("Legacy profile lookup failed", legacyProfileError.code);
          return json(500, { error: "Could not safely link your existing PeopleHub account." });
        }
        if (legacyProfile) {
          if (legacyProfile.firebase_uid && legacyProfile.firebase_uid !== uid) {
            return json(409, { error: "This PeopleHub account is already linked to another sign-in." });
          }
          const { data: linked, error: linkError } = await admin.from("profiles")
            .update({ firebase_uid: uid, updated_at: new Date().toISOString() })
            .eq("id", matchingUser.id).is("firebase_uid", null)
            .select(PROFILE_FIELDS).maybeSingle();
          if (linkError) {
            console.error("Legacy account link failed", linkError.code);
            return json(409, { error: "Could not link this Firebase account to the existing PeopleHub profile." });
          }
          if (linked) return json(200, { profile: linked, linked_existing_account: true });
          const { data: raced } = await resolveProfile(admin, uid);
          if (raced) return json(200, { profile: raced, linked_existing_account: true });
          return json(409, { error: "This PeopleHub account changed while it was being linked. Please sign in again." });
        }
      }
    }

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

  if (action === "page_create" || action === "group_create") {
    const name = typeof input.name === "string" ? input.name.trim() : "";
    const description = typeof input.description === "string" ? input.description.trim() : "";
    if (name.length < 2 || name.length > 80) return json(400, { error: "Name must be between 2 and 80 characters." });
    if (description.length > 500) return json(400, { error: "Description must be 500 characters or fewer." });
    if (action === "page_create") {
      const slugBase = name.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "").slice(0, 42);
      const slug = `${slugBase || "page"}-${crypto.randomUUID().slice(0, 8)}`;
      const { data: page, error } = await admin.from("pages")
        .insert({ owner_id: currentProfile.id, name, slug, description })
        .select("id,owner_id,name,slug,description,created_at").single();
      if (error || !page) return json(500, { error: "Could not create this Page." });
      const { error: memberError } = await admin.from("page_members")
        .insert({ page_id: page.id, user_id: currentProfile.id, role: "owner" });
      if (memberError) {
        await admin.from("pages").delete().eq("id", page.id);
        return json(500, { error: "Could not finish Page ownership setup." });
      }
      return json(201, { page });
    }
    const privacy = input.privacy === "private" ? "private" : "public";
    const { data: group, error } = await admin.from("groups")
      .insert({ owner_id: currentProfile.id, name, description, privacy })
      .select("id,owner_id,name,description,privacy,created_at").single();
    if (error || !group) return json(500, { error: "Could not create this Group." });
    const { error: memberError } = await admin.from("group_members")
      .insert({ group_id: group.id, user_id: currentProfile.id, role: "owner", status: "active" });
    if (memberError) {
      await admin.from("groups").delete().eq("id", group.id);
      return json(500, { error: "Could not finish Group ownership setup." });
    }
    return json(201, { group });
  }

  if (action === "group_join") {
    const groupId = typeof input.group_id === "string" ? input.group_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(groupId)) return json(400, { error: "A valid group_id is required." });
    const { data: group, error: groupError } = await admin.from("groups").select("id,privacy").eq("id", groupId).maybeSingle();
    if (groupError) return json(500, { error: "Could not load this Group." });
    if (!group) return json(404, { error: "Group not found." });
    const { data: existing, error: existingError } = await admin.from("group_members")
      .select("id,group_id,user_id,role,status,created_at")
      .eq("group_id", groupId).eq("user_id", currentProfile.id).maybeSingle();
    if (existingError) return json(500, { error: "Could not check existing Group membership." });
    if (existing?.status === "banned") return json(403, { error: "You are banned from this Group." });
    if (existing) return json(200, { membership: existing, existing: true });
    const status = group.privacy === "private" ? "pending" : "active";
    const { data: membership, error } = await admin.from("group_members")
      .insert({ group_id: groupId, user_id: currentProfile.id, role: "member", status })
      .select("id,group_id,user_id,role,status,created_at").single();
    if (error || !membership) {
      // A concurrent join may have created the unique membership row. Never
      // overwrite it: in particular, never turn a banned member into active.
      const { data: raced, error: raceError } = await admin.from("group_members")
        .select("id,group_id,user_id,role,status,created_at")
        .eq("group_id", groupId).eq("user_id", currentProfile.id).maybeSingle();
      if (raceError) return json(500, { error: "Could not verify Group membership." });
      if (raced?.status === "banned") return json(403, { error: "You are banned from this Group." });
      if (raced) return json(200, { membership: raced, existing: true });
      return json(500, { error: "Could not request Group membership." });
    }
    return json(200, { membership, existing: false });
  }

  if (action === "group_member_requests" || action === "group_member_decide") {
    const groupId = typeof input.group_id === "string" ? input.group_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(groupId)) {
      return json(400, { error: "A valid group_id is required." });
    }
    const { data: actor, error: actorError } = await admin.from("group_members")
      .select("role,status").eq("group_id", groupId).eq("user_id", currentProfile.id).maybeSingle();
    if (actorError) return json(500, { error: "Could not verify Group management permissions." });
    if (!actor || actor.status !== "active" || !["owner", "admin", "moderator"].includes(actor.role)) {
      return json(403, { error: "You do not have permission to manage this Group." });
    }

    if (action === "group_member_requests") {
      const { data: requests, error } = await admin.from("group_members")
        .select("id,user_id,role,status,created_at")
        .eq("group_id", groupId).eq("status", "pending")
        .order("created_at", { ascending: true }).limit(100);
      if (error) return json(500, { error: "Could not load pending Group requests." });
      const userIds = [...new Set((requests ?? []).map((request) => request.user_id))];
      const { data: people, error: peopleError } = userIds.length
        ? await admin.from("profiles").select("id,username,display_name,avatar_url").in("id", userIds)
        : { data: [], error: null };
      if (peopleError) return json(500, { error: "Could not load Group request profiles." });
      const byId = new Map((people ?? []).map((person) => [person.id, person]));
      return json(200, { requests: (requests ?? []).map((request) => ({ ...request, profile: byId.get(request.user_id) })) });
    }

    const memberId = typeof input.member_id === "string" ? input.member_id : "";
    const decision = typeof input.decision === "string" ? input.decision : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(memberId)) {
      return json(400, { error: "A valid member_id is required." });
    }
    if (!["approve", "reject", "ban"].includes(decision)) {
      return json(400, { error: "Decision must be approve, reject, or ban." });
    }
    if (decision === "ban" && !["owner", "admin"].includes(actor.role)) {
      return json(403, { error: "Only Group owners and admins can ban members." });
    }
    const { data: target, error: targetError } = await admin.from("group_members")
      .select("id,user_id,role,status")
      .eq("id", memberId).eq("group_id", groupId).maybeSingle();
    if (targetError) return json(500, { error: "Could not load the Group member." });
    if (!target) return json(404, { error: "Group member not found." });
    if (target.role === "owner" || target.user_id === currentProfile.id) {
      return json(403, { error: "You cannot change this Group membership." });
    }
    if (target.role === "admin" && actor.role !== "owner") {
      return json(403, { error: "Only the Group owner can manage another admin." });
    }
    if (decision !== "ban" && target.status !== "pending") {
      return json(409, { error: "Only pending membership requests can be approved or rejected." });
    }

    if (decision === "reject") {
      const { data: deleted, error } = await admin.from("group_members").delete()
        .eq("id", memberId).eq("group_id", groupId).eq("status", "pending").select("id").maybeSingle();
      if (error) return json(500, { error: "Could not reject this Group request." });
      if (!deleted) return json(409, { error: "This membership request is no longer pending." });
      return json(200, { rejected: true });
    }
    const status = decision === "approve" ? "active" : "banned";
    let updateQuery = admin.from("group_members").update({ status })
      .eq("id", memberId).eq("group_id", groupId);
    if (decision === "approve") updateQuery = updateQuery.eq("status", "pending");
    const { data: updated, error } = await updateQuery
      .select("id,group_id,user_id,role,status,created_at").maybeSingle();
    if (error) return json(500, { error: "Could not update Group membership." });
    if (!updated) return json(409, { error: "This Group membership changed before your decision could be saved." });
    return json(200, { membership: updated, approved: decision === "approve", banned: decision === "ban" });
  }

  if (action === "page_list") {
    const { data, error } = await admin.from("page_members")
      .select("role,page:pages(id,name,slug,description,owner_id,created_at)")
      .eq("user_id", currentProfile.id);
    if (error) return json(500, { error: "Could not load your Pages." });
    return json(200, { pages: data ?? [] });
  }

  if (action === "group_list") {
    const { data, error } = await admin.from("group_members")
      .select("role,status,group:groups(id,name,description,privacy,owner_id,created_at)")
      .eq("user_id", currentProfile.id).eq("status", "active");
    if (error) return json(500, { error: "Could not load your Groups." });
    return json(200, { groups: data ?? [] });
  }

  if (action === "post_create") {
    const validation = validatePost(input);
    if (!validation.ok) return json(400, { error: validation.error });
    const { body, visibility } = validation;
    const destination = validatePostDestination(input);
    if (!destination.ok) return json(400, { error: destination.error });
    const { destinationType, destinationId } = destination;
    const insert: Record<string, unknown> = { author_id: currentProfile.id, body, visibility, page_id: null, group_id: null };
    if (destinationType !== "profile") {
      if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(destinationId)) {
        return json(400, { error: "A valid destination_id is required." });
      }
      if (destinationType === "page") {
        const { data: membership, error } = await admin.from("page_members").select("role")
          .eq("page_id", destinationId).eq("user_id", currentProfile.id)
          .in("role", ["owner", "admin", "editor"]).maybeSingle();
        if (error) return json(500, { error: "Could not verify Page publishing permissions." });
        if (!membership) return json(403, { error: "You need Page owner, admin, or editor access to publish here." });
        insert.page_id = destinationId;
      } else {
        const { data: membership, error } = await admin.from("group_members").select("role")
          .eq("group_id", destinationId).eq("user_id", currentProfile.id).eq("status", "active")
          .in("role", ["owner", "admin", "moderator", "member"]).maybeSingle();
        if (error) return json(500, { error: "Could not verify Group publishing permissions." });
        if (!membership) return json(403, { error: "Join this Group before publishing to it." });
        insert.group_id = destinationId;
      }
    }
    const { data: created, error } = await admin.from("posts").insert(insert).select(POST_FIELDS).single();
    if (error || !created) {
      console.error("Post creation failed", error?.code ?? "unknown");
      return json(500, { error: "Could not publish your post." });
    }
    return json(201, { post: created });
  }

  if (action === "page_feed_read" || action === "group_feed_read") {
    const isPage = action === "page_feed_read";
    let isPrivateGroup = false;
    const id = typeof input.destination_id === "string" ? input.destination_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(id)) {
      return json(400, { error: "A valid destination_id is required." });
    }
    if (isPage) {
      const { data: page, error: pageError } = await admin.from("pages").select("id").eq("id", id).maybeSingle();
      if (pageError) return json(500, { error: "Could not load this Page." });
      if (!page) return json(404, { error: "Page not found." });
    } else {
      const { data: group, error: groupError } = await admin.from("groups").select("id,privacy").eq("id", id).maybeSingle();
      if (groupError) return json(500, { error: "Could not load this Group." });
      if (!group) return json(404, { error: "Group not found." });
      if (group.privacy === "private") {
        isPrivateGroup = true;
        const { data: membership, error } = await admin.from("group_members").select("id")
          .eq("group_id", id).eq("user_id", currentProfile.id).eq("status", "active").maybeSingle();
        if (error) return json(500, { error: "Could not verify Group membership." });
        if (!membership) return json(403, { error: "Join this private Group to view its posts." });
      }
    }
    const column = isPage ? "page_id" : "group_id";
    const { data: posts, error } = await admin.from("posts").select(POST_FIELDS)
      .eq(column, id).is("deleted_at", null).order("created_at", { ascending: false }).limit(50);
    if (error) return json(500, { error: "Could not load this destination feed." });

    // Public destination feeds still respect each post author's audience.
    // Private Group members can see posts shared inside their private Group.
    let visiblePosts = posts ?? [];
    if (isPage || !isPrivateGroup) {
      const filtered: typeof visiblePosts = [];
      for (const post of visiblePosts) {
        try {
          if (await canViewPost(admin, post, currentProfile.id)) filtered.push(post);
        } catch (accessError) {
          console.error("Destination post visibility check failed", accessError);
          return json(500, { error: "Could not verify destination post visibility." });
        }
      }
      visiblePosts = filtered;
    }
    return json(200, { posts: visiblePosts });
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
    const destinationType = input.destination_type === "page" || input.destination_type === "group" ? input.destination_type : "profile";
    if (destinationType !== "profile") {
      const destinationId = typeof input.destination_id === "string" ? input.destination_id : "";
      if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(destinationId)) return json(400, { error: "A valid destination_id is required." });
      let permitted = false;
      if (destinationType === "page") {
        const { data: membership, error: memberError } = await admin.from("page_members").select("role")
          .eq("page_id", destinationId).eq("user_id", currentProfile.id).in("role", ["owner", "admin", "editor"]).maybeSingle();
        if (memberError) return json(500, { error: "Could not verify Page permissions." });
        permitted = !!membership;
      } else {
        const { data: membership, error: memberError } = await admin.from("group_members").select("role")
          .eq("group_id", destinationId).eq("user_id", currentProfile.id).eq("status", "active")
          .in("role", ["owner", "admin", "moderator"]).maybeSingle();
        if (memberError) return json(500, { error: "Could not verify Group permissions." });
        permitted = !!membership;
      }
      if (!permitted) return json(403, { error: "You need Page editor/admin access or Group moderator/admin access to repost there." });
      const destination = destinationType === "page" ? { page_id: destinationId, group_id: null } : { page_id: null, group_id: destinationId };
      const destinationColumn = destinationType === "page" ? "page_id" : "group_id";
      const { data: existing, error: existingError } = await admin.from("post_reposts").select("id")
        .eq("post_id", postId).eq("destination_type", destinationType).eq(destinationColumn, destinationId).maybeSingle();
      if (existingError) return json(500, { error: "Could not check the existing repost." });
      if (existing) return json(200, { reposted: false, already_reposted: true });
      const { data: repost, error } = await admin.from("post_reposts")
        .insert({ post_id: postId, user_id: currentProfile.id, destination_type: destinationType, ...destination, caption })
        .select("id,post_id,user_id,destination_type,page_id,group_id,caption,created_at").single();
      if (error || !repost) return json(500, { error: "Could not repost to this destination." });
      return json(201, { reposted: true, repost });
    }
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

  if (action === "story_create") {
    const validation = validateStory(input);
    if (!validation.ok) return json(400, { error: validation.error });
    const { body, visibility } = validation;
    const now = new Date().toISOString();
    const expiresAt = new Date(Date.now() + 24 * 60 * 60 * 1000).toISOString();
    const { data: story, error } = await admin.from("stories").insert({
      author_id: currentProfile.id, body, visibility, expires_at: expiresAt,
    }).select("id,author_id,body,visibility,created_at,expires_at").single();
    if (error || !story) return json(500, { error: "Could not publish your Story." });
    return json(201, { story });
  }

  if (action === "story_read") {
    const { data: friendships, error: friendError } = await admin.from("friendships").select("requester_id,addressee_id")
      .eq("status", "accepted").or(`requester_id.eq.${currentProfile.id},addressee_id.eq.${currentProfile.id}`).limit(500);
    if (friendError) return json(500, { error: "Could not load Story friend access." });
    const friendIds = [...new Set((friendships ?? []).map((f) => f.requester_id === currentProfile.id ? f.addressee_id : f.requester_id))];
    const visibleIds = [...friendIds, currentProfile.id];
    const activeAfter = new Date().toISOString();
    const storyFields = "id,author_id,body,visibility,created_at,expires_at";
    const [friendStories, publicStories] = await Promise.all([
      admin.from("stories").select(storyFields).gt("expires_at", activeAfter).is("deleted_at", null)
        .in("author_id", visibleIds).order("created_at", { ascending: false }).limit(100),
      // Public Stories must be queried independently; restricting this query to
      // friend IDs accidentally hid public Stories from non-friends.
      admin.from("stories").select(storyFields).eq("visibility", "public")
        .gt("expires_at", activeAfter).is("deleted_at", null)
        .order("created_at", { ascending: false }).limit(100),
    ]);
    if (friendStories.error || publicStories.error) return json(500, { error: "Could not load active Stories." });
    const uniqueStories = new Map<string, any>();
    for (const story of [...(friendStories.data ?? []), ...(publicStories.data ?? [])]) uniqueStories.set(story.id, story);
    // Select the newest 100 across both audiences, then restore chronological
    // order for the Story viewer.
    const stories = [...uniqueStories.values()]
      .sort((a, b) => b.created_at.localeCompare(a.created_at)).slice(0, 100).reverse();
    const filtered = stories.filter((story) =>
      story.author_id === currentProfile.id || story.visibility === "public" || (story.visibility === "friends" && friendIds.includes(story.author_id))
    );
    const result = [];
    for (const story of filtered) {
      const { data: author, error: authorError } = await admin.from("profiles")
        .select("id,username,display_name,avatar_url").eq("id", story.author_id).maybeSingle();
      if (authorError) return json(500, { error: "Could not load Story author." });
      result.push({ ...story, author });
    }
    return json(200, { stories: result });
  }

  if (action === "story_delete") {
    const storyId = typeof input.story_id === "string" ? input.story_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(storyId)) return json(400, { error: "A valid story_id is required." });
    const { data, error } = await admin.from("stories").update({ deleted_at: new Date().toISOString() })
      .eq("id", storyId).eq("author_id", currentProfile.id).is("deleted_at", null).select("id").maybeSingle();
    if (error) return json(500, { error: "Could not delete this Story." });
    if (!data) return json(404, { error: "Story not found." });
    return json(200, { deleted: true });
  }

  if (action === "friend_search") {
    const query = typeof input.query === "string" ? input.query.trim().slice(0, 80) : "";
    if (query.length < 2) return json(400, { error: "Enter at least two characters to search." });
    const safeQuery = query.replace(/[,%_\\]/g, "");
    if (safeQuery.length < 2) return json(400, { error: "Search text is not valid." });
    const { data, error } = await admin.from("profiles").select("id,username,display_name,bio,avatar_url")
      .neq("id", currentProfile.id).or(`display_name.ilike.%${safeQuery}%,username.ilike.%${safeQuery}%`)
      .order("display_name", { ascending: true }).limit(30);
    if (error) return json(500, { error: "Could not search PeopleHub members." });
    const { data: relationships, error: relError } = await admin.from("friendships").select("id,requester_id,addressee_id,status")
      .or(`requester_id.eq.${currentProfile.id},addressee_id.eq.${currentProfile.id}`);
    if (relError) return json(500, { error: "Could not check existing friend relationships." });
    const relByPerson = new Map((relationships ?? []).map((r) => [r.requester_id === currentProfile.id ? r.addressee_id : r.requester_id, r]));
    return json(200, { people: (data ?? []).map((person) => {
      const rel = relByPerson.get(person.id);
      return { ...person, friendship_id: rel?.id ?? null, friendship_status: rel?.status ?? null,
        request_direction: rel ? (rel.requester_id === currentProfile.id ? "outgoing" : "incoming") : null };
    }) });
  }
  if (action === "friend_list") {
    const { data: relationships, error } = await admin.from("friendships").select("id,requester_id,addressee_id,status,created_at")
      .eq("status", "accepted").or(`requester_id.eq.${currentProfile.id},addressee_id.eq.${currentProfile.id}`)
      .order("updated_at", { ascending: false }).limit(500);
    if (error) return json(500, { error: "Could not load your friends." });
    const ids = [...new Set((relationships ?? []).map((r) => r.requester_id === currentProfile.id ? r.addressee_id : r.requester_id))];
    const { data: people, error: peopleError } = ids.length ? await admin.from("profiles").select("id,username,display_name,bio,avatar_url").in("id", ids) : { data: [], error: null };
    if (peopleError) return json(500, { error: "Could not load friend profiles." });
    const byId = new Map((people ?? []).map((p) => [p.id, p]));
    return json(200, { friends: (relationships ?? []).map((r) => ({ friendship_id: r.id, profile: byId.get(r.requester_id === currentProfile.id ? r.addressee_id : r.requester_id) })).filter((r) => r.profile) });
  }
  if (action === "friend_requests") {
    const { data: requests, error } = await admin.from("friendships").select("id,requester_id,created_at")
      .eq("addressee_id", currentProfile.id).eq("status", "pending").order("created_at", { ascending: false }).limit(100);
    if (error) return json(500, { error: "Could not load friend requests." });
    const ids = (requests ?? []).map((r) => r.requester_id);
    const { data: people, error: peopleError } = ids.length ? await admin.from("profiles").select("id,username,display_name,bio,avatar_url").in("id", ids) : { data: [], error: null };
    if (peopleError) return json(500, { error: "Could not load request profiles." });
    const byId = new Map((people ?? []).map((p) => [p.id, p]));
    return json(200, { requests: (requests ?? []).map((r) => ({ request_id: r.id, profile: byId.get(r.requester_id) })).filter((r) => r.profile) });
  }
  if (action === "friend_request") {
    const targetId = typeof input.profile_id === "string" ? input.profile_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(targetId)) return json(400, { error: "A valid profile_id is required." });
    if (targetId === currentProfile.id) return json(400, { error: "You cannot add yourself." });
    const { data: target, error: targetError } = await admin.from("profiles").select("id").eq("id", targetId).maybeSingle();
    if (targetError) return json(500, { error: "Could not verify this member." });
    if (!target) return json(404, { error: "Member not found." });
    const { data: existing, error } = await admin.from("friendships").select("id,requester_id,addressee_id,status")
      .or(`and(requester_id.eq.${currentProfile.id},addressee_id.eq.${targetId}),and(requester_id.eq.${targetId},addressee_id.eq.${currentProfile.id})`).maybeSingle();
    if (error) return json(500, { error: "Could not check this friend relationship." });
    if (existing?.status === "accepted") return json(409, { error: "You are already friends." });
    if (existing?.status === "pending" && existing.addressee_id === currentProfile.id) {
      const { data: accepted, error: ae } = await admin.from("friendships").update({ status: "accepted", updated_at: new Date().toISOString() }).eq("id", existing.id).eq("addressee_id", currentProfile.id).select("id").single();
      if (ae || !accepted) return json(500, { error: "Could not accept the incoming request." });
      return json(200, { accepted: true });
    }
    if (existing?.status === "pending") return json(409, { error: "A friend request is already pending." });
    if (existing && (existing.status === "rejected" || existing.status === "cancelled")) {
      const { data: reopened, error: reopenError } = await admin.from("friendships")
        .update({ requester_id: currentProfile.id, addressee_id: targetId, status: "pending", updated_at: new Date().toISOString() })
        .eq("id", existing.id).select("id,status").single();
      if (reopenError || !reopened) return json(500, { error: "Could not reopen this friend request." });
      return json(200, { request: reopened, reopened: true });
    }
    const { data: created, error: ce } = await admin.from("friendships").insert({ requester_id: currentProfile.id, addressee_id: targetId, status: "pending" }).select("id,status").single();
    if (ce || !created) return json(500, { error: "Could not send the friend request." });
    return json(201, { request: created });
  }
  if (action === "friend_accept") {
    const requestId = typeof input.request_id === "string" ? input.request_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(requestId)) return json(400, { error: "A valid request_id is required." });
    const { data, error } = await admin.from("friendships").update({ status: "accepted", updated_at: new Date().toISOString() }).eq("id", requestId).eq("addressee_id", currentProfile.id).eq("status", "pending").select("id").maybeSingle();
    if (error) return json(500, { error: "Could not accept this request." });
    if (!data) return json(404, { error: "Friend request not found." });
    return json(200, { accepted: true });
  }
  if (action === "friend_remove") {
    const friendshipId = typeof input.friendship_id === "string" ? input.friendship_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(friendshipId)) return json(400, { error: "A valid friendship_id is required." });
    const { data, error } = await admin.from("friendships").update({ status: "cancelled", updated_at: new Date().toISOString() }).eq("id", friendshipId)
      .or(`requester_id.eq.${currentProfile.id},addressee_id.eq.${currentProfile.id}`).in("status", ["accepted", "pending"]).select("id").maybeSingle();
    if (error) return json(500, { error: "Could not remove this friend relationship." });
    if (!data) return json(404, { error: "Friend relationship not found." });
    return json(200, { removed: true });
  }
  if (action === "chat_create") {
    const targetId = typeof input.profile_id === "string" ? input.profile_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(targetId)) return json(400, { error: "A valid profile_id is required." });
    if (targetId === currentProfile.id) return json(400, { error: "You cannot start a conversation with yourself." });
    const { data: friend, error: friendError } = await admin.from("friendships").select("id").eq("status", "accepted")
      .or(`and(requester_id.eq.${currentProfile.id},addressee_id.eq.${targetId}),and(requester_id.eq.${targetId},addressee_id.eq.${currentProfile.id})`).maybeSingle();
    if (friendError) return json(500, { error: "Could not verify this friend." });
    if (!friend) return json(403, { error: "You can message accepted friends only." });
    const [participantA, participantB] = [currentProfile.id, targetId].sort();
    const { data: existingConversation, error: existingConversationError } = await admin.from("chat_conversations")
      .select("id,created_at,updated_at")
      .eq("participant_a", participantA).eq("participant_b", participantB).maybeSingle();
    if (existingConversationError) return json(500, { error: "Could not check existing conversations." });
    if (existingConversation) return json(200, { conversation: existingConversation, existing: true });

    // The unique pair index makes this safe when both users create a chat at once.
    const { data: conversation, error: createError } = await admin.from("chat_conversations")
      .insert({ created_by: currentProfile.id, participant_a: participantA, participant_b: participantB })
      .select("id,created_at,updated_at").single();
    if (createError || !conversation) {
      const { data: raced, error: raceError } = await admin.from("chat_conversations")
        .select("id,created_at,updated_at")
        .eq("participant_a", participantA).eq("participant_b", participantB).maybeSingle();
      if (!raceError && raced) return json(200, { conversation: raced, existing: true });
      return json(500, { error: "Could not create this conversation." });
    }
    const { error: participantError } = await admin.from("chat_participants").insert([
      { conversation_id: conversation.id, user_id: currentProfile.id },
      { conversation_id: conversation.id, user_id: targetId },
    ]);
    if (participantError) {
      await admin.from("chat_conversations").delete().eq("id", conversation.id);
      return json(500, { error: "Could not set up conversation participants." });
    }
    return json(201, { conversation, existing: false });
  }

  if (action === "chat_list") {
    const { data: memberships, error } = await admin.from("chat_participants").select("conversation_id").eq("user_id", currentProfile.id).limit(100);
    if (error) return json(500, { error: "Could not load your conversations." });
    const ids = [...new Set((memberships ?? []).map((m) => m.conversation_id))];
    const { data: conversations, error: convError } = ids.length ? await admin.from("chat_conversations").select("id,created_at,updated_at").in("id", ids).order("updated_at", { ascending: false }).limit(100) : { data: [], error: null };
    if (convError) return json(500, { error: "Could not load your conversations." });
    const results = [];
    for (const conv of conversations ?? []) {
      const { data: members, error: memberError } = await admin.from("chat_participants").select("user_id,last_read_at").eq("conversation_id", conv.id).neq("user_id", currentProfile.id);
      if (memberError) return json(500, { error: "Could not load conversation participants." });
      const otherId = members?.[0]?.user_id;
      if (!otherId) continue;
      const { data: person, error: profileError } = await admin.from("profiles").select("id,username,display_name,avatar_url").eq("id", otherId).maybeSingle();
      if (profileError) return json(500, { error: "Could not load conversation profile." });
      const { data: lastMessage, error: messageError } = await admin.from("chat_messages").select("id,sender_id,body,created_at").eq("conversation_id", conv.id).is("deleted_at", null).order("created_at", { ascending: false }).limit(1).maybeSingle();
      if (messageError) return json(500, { error: "Could not load latest message." });
      results.push({ ...conv, other_profile: person, last_message: lastMessage });
    }
    return json(200, { conversations: results });
  }

  if (action === "chat_read" || action === "chat_send") {
    const conversationId = typeof input.conversation_id === "string" ? input.conversation_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(conversationId)) return json(400, { error: "A valid conversation_id is required." });
    const { data: membership, error: membershipError } = await admin.from("chat_participants").select("id").eq("conversation_id", conversationId).eq("user_id", currentProfile.id).maybeSingle();
    if (membershipError) return json(500, { error: "Could not verify conversation access." });
    if (!membership) return json(404, { error: "Conversation not found." });
    if (action === "chat_read") {
      const beforeCreatedAt = typeof input.before_created_at === "string" ? input.before_created_at : "";
      const beforeId = typeof input.before_id === "string" ? input.before_id : "";
      if (beforeCreatedAt && (!Number.isFinite(Date.parse(beforeCreatedAt)) ||
          !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(beforeId))) {
        return json(400, { error: "A valid message pagination cursor is required." });
      }
      let messageQuery = admin.from("chat_messages").select("id,conversation_id,sender_id,body,created_at,edited_at")
        .eq("conversation_id", conversationId).is("deleted_at", null);
      if (beforeCreatedAt) {
        const cursorTime = new Date(beforeCreatedAt).toISOString();
        messageQuery = messageQuery.or(`created_at.lt.${cursorTime},and(created_at.eq.${cursorTime},id.lt.${beforeId})`);
      }
      const { data: newestFirst, error } = await messageQuery
        .order("created_at", { ascending: false }).order("id", { ascending: false }).limit(100);
      if (error) return json(500, { error: "Could not load messages." });
      const messages = (newestFirst ?? []).reverse();
      const oldest = messages[0];
      const nextBefore = messages.length === 100 && oldest
        ? { created_at: oldest.created_at, id: oldest.id }
        : null;
      const { error: readError } = await admin.from("chat_participants").update({ last_read_at: new Date().toISOString() }).eq("id", membership.id);
      if (readError) return json(500, { error: "Messages loaded, but read status could not be updated." });
      return json(200, { messages, next_before: nextBefore });
    }
    const body = typeof input.body === "string" ? input.body.trim() : "";
    if (!body || body.length > 4000) return json(400, { error: "Message must be between 1 and 4000 characters." });
    const { data: message, error: sendError } = await admin.from("chat_messages").insert({ conversation_id: conversationId, sender_id: currentProfile.id, body })
      .select("id,conversation_id,sender_id,body,created_at").single();
    if (sendError || !message) return json(500, { error: "Could not send this message." });
    const { error: updateError } = await admin.from("chat_conversations").update({ updated_at: new Date().toISOString() }).eq("id", conversationId);
    if (updateError) console.error("Conversation timestamp update failed", updateError.code);
    return json(201, { message });
  }

, "i");
    if (!pathPattern.test(storagePath)) return json(400, { error: "Storage path is invalid or not owned by this account." });
    if (title.length < 1 || title.length > 120 || description.length > 2000) return json(400, { error: "Video title or description is invalid." });
    if (mimeType !== "video/mp4" && mimeType !== "video/webm") return json(400, { error: "Only MP4 and WebM videos are supported." });
    if (!Number.isInteger(sizeBytes) || sizeBytes < 1 || sizeBytes > 262144000) return json(400, { error: "Video size is invalid." });
    if (visibility !== "public" && visibility !== "private") return json(400, { error: "Visibility must be public or private." });
    const folder = currentProfile.id;
    const fileName = storagePath.split("/")[1];
    const { data: objects, error: objectError } = await admin.storage.from("peoplehub-videos").list(folder, { search: fileName, limit: 10 });
    if (objectError) return json(500, { error: "Could not verify uploaded video." });
    if (!(objects ?? []).some((object) => object.name === fileName)) return json(409, { error: "Uploaded video was not found in your private storage." });
    const { data: video, error } = await admin.from("videos").insert({
      owner_id: currentProfile.id, title, description, storage_path: storagePath,
      mime_type: mimeType, size_bytes: sizeBytes, visibility,
    }).select("id,owner_id,title,description,mime_type,size_bytes,visibility,created_at").single();
    if (error || !video) {
      console.error("Video metadata publish failed", error?.code);
      return json(500, { error: "Could not publish video metadata." });
    }
    const { data: playback, error: playbackError } = await admin.storage.from("peoplehub-videos").createSignedUrl(storagePath, 3600);
    if (playbackError || !playback) return json(201, { video, playback_url: null });
    return json(201, { video, playback_url: playback.signedUrl });
  }

  if (action === "video_list") {
    const { data: videos, error } = await admin.from("videos")
      .select("id,owner_id,title,description,storage_path,mime_type,size_bytes,visibility,created_at")
      .or(`visibility.eq.public,owner_id.eq.${currentProfile.id}`)
      .order("created_at", { ascending: false }).limit(50);
    if (error) {
      console.error("Video list failed", error.code);
      return json(500, { error: "Could not load videos." });
    }
    const results = [];
    for (const video of videos ?? []) {
      const { data: signed, error: signedError } = await admin.storage.from("peoplehub-videos").createSignedUrl(video.storage_path, 3600);
      results.push({ ...video, playback_url: signedError ? null : signed?.signedUrl ?? null });
    }
    return json(200, { videos: results });
  }

  if (action === "video_delete") {
    const videoId = typeof input.video_id === "string" ? input.video_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(videoId)) return json(400, { error: "A valid video_id is required." });
    const { data: video, error: lookupError } = await admin.from("videos").select("id,storage_path").eq("id", videoId).eq("owner_id", currentProfile.id).maybeSingle();
    if (lookupError) return json(500, { error: "Could not verify video ownership." });
    if (!video) return json(404, { error: "Video not found." });
    const { error: storageError } = await admin.storage.from("peoplehub-videos").remove([video.storage_path]);
    if (storageError) return json(500, { error: "Could not remove video media." });
    const { error: deleteError } = await admin.from("videos").delete().eq("id", videoId).eq("owner_id", currentProfile.id);
    if (deleteError) return json(500, { error: "Media was removed, but video metadata could not be deleted." });
    return json(200, { deleted: true });
  }

  // Preserve the existing notification API used by the current Android app.
  if (action === "notifications_read") {
    const limit = typeof input.limit === "number" && Number.isInteger(input.limit) ? input.limit : 100;
    if (limit < 1 || limit > 100) return json(400, { error: "Notification limit must be between 1 and 100." });
    const { data: notifications, error } = await admin.from("notifications")
      .select("id,user_id,actor_id,notification_type,entity_type,entity_id,title,body,metadata,created_at,read_at")
      .eq("user_id", currentProfile.id).order("created_at", { ascending: false }).limit(limit);
    if (error) {
      console.error("Notification read failed", error.code);
      return json(500, { error: "Could not load notifications." });
    }
    return json(200, { notifications: notifications ?? [] });
  }

  if (action === "notification_mark_read") {
    const notificationId = typeof input.notification_id === "string" ? input.notification_id : "";
    if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(notificationId)) {
      return json(400, { error: "A valid notification_id is required." });
    }
    const { data: updated, error } = await admin.from("notifications")
      .update({ read_at: new Date().toISOString() })
      .eq("id", notificationId).eq("user_id", currentProfile.id)
      .select("id").maybeSingle();
    if (error) {
      console.error("Notification mark-read failed", error.code);
      return json(500, { error: "Could not mark this notification as read." });
    }
    if (!updated) return json(404, { error: "Notification not found." });
    return json(200, { marked_read: true });
  }

  if (action === "notifications_mark_all_read") {
    const { data: updated, error } = await admin.from("notifications")
      .update({ read_at: new Date().toISOString() })
      .eq("user_id", currentProfile.id).is("read_at", null).select("id");
    if (error) {
      console.error("Notification mark-all-read failed", error.code);
      return json(500, { error: "Could not mark notifications as read." });
    }
    return json(200, { marked_read: true, updated_count: updated?.length ?? 0 });
  }

  return json(400, { error: "Unsupported action." });
});
