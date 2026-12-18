import { createClient } from "https://esm.sh/@supabase/supabase-js@2.49.1";
import { assertEquals, assertExists } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { createFirebaseProfileHandler } from "./index.ts";

const supabaseUrl = Deno.env.get("SUPABASE_URL") ?? "";
const serviceRoleKey = Deno.env.get("SUPABASE_SERVICE_ROLE_KEY") ?? "";

Deno.test({
  name: "Story archive is owner-only and archived/expired Stories are absent from active reads (real database)",
  ignore: !supabaseUrl || !serviceRoleKey,
  sanitizeOps: false,
  sanitizeResources: false,
  fn: async () => {
    const admin = createClient(supabaseUrl, serviceRoleKey, {
      auth: { autoRefreshToken: false, persistSession: false },
    });
    const uidA = `story-archive-test-a-${crypto.randomUUID()}`;
    const uidB = `story-archive-test-b-${crypto.randomUUID()}`;
    const profileAId = crypto.randomUUID();
    const profileBId = crypto.randomUUID();
    const handler = createFirebaseProfileHandler({
      // Only this test injects verified identities. Production never accepts test tokens.
      verifyFirebaseToken: async (token) => {
        if (token === "test-account-a") return { sub: uidA, email_verified: true };
        if (token === "test-account-b") return { sub: uidB, email_verified: true };
        if (token === "test-account-unverified") return { sub: uidA, email_verified: false };
        throw new Error("Unknown test identity");
      },
      createAdminClient: () => admin,
    });

    let archivedStoryId = "";
    let expiredStoryId = "";
    try {
      const { error: profileError } = await admin.from("profiles").insert([
        { id: profileAId, firebase_uid: uidA, display_name: "Story Test A", bio: "" },
        { id: profileBId, firebase_uid: uidB, display_name: "Story Test B", bio: "" },
      ]);
      if (profileError) throw profileError;

      const now = Date.now();
      const { data: activeStory, error: activeError } = await admin.from("stories").insert({
        author_id: profileAId,
        body: "Owner-only archive integration fixture",
        visibility: "public",
        created_at: new Date(now - 60_000).toISOString(),
        expires_at: new Date(now + 60 * 60 * 1000).toISOString(),
      }).select("id,archived_at").single();
      if (activeError || !activeStory) throw activeError ?? new Error("Active Story fixture was not created.");
      archivedStoryId = activeStory.id;

      const { data: expiredStory, error: expiredError } = await admin.from("stories").insert({
        author_id: profileAId,
        body: "Expired Story integration fixture",
        visibility: "public",
        created_at: new Date(now - 2 * 24 * 60 * 60 * 1000).toISOString(),
        expires_at: new Date(now - 24 * 60 * 60 * 1000).toISOString(),
      }).select("id").single();
      if (expiredError || !expiredStory) throw expiredError ?? new Error("Expired Story fixture was not created.");
      expiredStoryId = expiredStory.id;

      const call = (token: string, action: string, extra: Record<string, unknown> = {}) =>
        handler(new Request("http://localhost/firebase-profile", {
          method: "POST",
          headers: { Authorization: `Bearer ${token}`, "Content-Type": "application/json" },
          body: JSON.stringify({ action, ...extra }),
        }));

      const missingAuth = await handler(new Request("http://localhost/firebase-profile", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ action: "story_archive", story_id: archivedStoryId }),
      }));
      assertEquals(missingAuth.status, 401, "Missing bearer token must be rejected");
      const invalidAuth = await call("not-a-valid-test-token", "story_archive", { story_id: archivedStoryId });
      assertEquals(invalidAuth.status, 401, "Invalid Firebase token must be rejected");
      const unverifiedAuth = await call("test-account-unverified", "story_archive", { story_id: archivedStoryId });
      assertEquals(unverifiedAuth.status, 403, "Unverified Firebase identity must be rejected");

      // Attack while the target is still active; this proves the ownership filter,
      // rather than the already-archived predicate, is what rejects Account B.
      const attackerArchive = await call("test-account-b", "story_archive", {
        story_id: archivedStoryId,
        author_id: profileAId,
        owner_id: profileAId,
      });
      assertEquals(attackerArchive.status, 404, "Account B must not archive Account A's active Story");

      const { data: afterAttack, error: attackReadError } = await admin.from("stories")
        .select("author_id,archived_at,deleted_at").eq("id", archivedStoryId).single();
      if (attackReadError || !afterAttack) throw attackReadError ?? new Error("Could not verify state after unauthorized archive.");
      assertEquals(afterAttack.author_id, profileAId);
      assertEquals(afterAttack.archived_at, null, "Unauthorized request must leave the active Story unchanged");
      assertEquals(afterAttack.deleted_at, null, "Unauthorized request must not delete the Story");

      const ownerArchive = await call("test-account-a", "story_archive", { story_id: archivedStoryId });
      assertEquals(ownerArchive.status, 200, "Account A must archive its own active Story");
      const ownerResult = await ownerArchive.json();
      assertEquals(ownerResult.archived, true);
      assertExists(ownerResult.story.archived_at);
      const originalArchivedAt = ownerResult.story.archived_at;

      const { data: persisted, error: persistedError } = await admin.from("stories")
        .select("author_id,archived_at,deleted_at").eq("id", archivedStoryId).single();
      if (persistedError || !persisted) throw persistedError ?? new Error("Could not verify archived Story state.");
      assertEquals(persisted.author_id, profileAId);
      assertEquals(persisted.archived_at, originalArchivedAt);
      assertEquals(persisted.deleted_at, null, "Archive must not delete the Story");

      const repeatArchive = await call("test-account-a", "story_archive", { story_id: archivedStoryId });
      assertEquals(repeatArchive.status, 404, "Archiving an already archived Story must not succeed twice");
      const { data: afterRepeat, error: afterRepeatError } = await admin.from("stories")
        .select("archived_at").eq("id", archivedStoryId).single();
      if (afterRepeatError || !afterRepeat) throw afterRepeatError ?? new Error("Could not verify idempotency.");
      assertEquals(afterRepeat.archived_at, originalArchivedAt, "Repeated archive must preserve original timestamp");

      const activeRead = await call("test-account-b", "story_read");
      assertEquals(activeRead.status, 200);
      const activePayload = await activeRead.json();
      const activeIds = (activePayload.stories ?? []).map((story: { id: string }) => story.id);
      assertEquals(activeIds.includes(archivedStoryId), false, "Archived Story must not appear in active reads");
      assertEquals(activeIds.includes(expiredStoryId), false, "Expired Story must not appear in active reads");
    } finally {
      // Clean only rows created by this test; never touches production data.
      if (archivedStoryId) await admin.from("stories").delete().eq("id", archivedStoryId);
      if (expiredStoryId) await admin.from("stories").delete().eq("id", expiredStoryId);
      await admin.from("profiles").delete().in("id", [profileAId, profileBId]);
    }
  },
});
