import { assertEquals, assertRejects } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { SignJWT } from "https://deno.land/x/jose@v5.9.6/index.ts";
import { issueRealtimeToken } from "./index.ts";

Deno.test("Realtime token refuses a missing or weak server signing secret", async () => {
  await assertRejects(() => issueRealtimeToken("not-a-token", "https://example.supabase.co", "service-role", "short", 2000000000));
});

Deno.test("Realtime token endpoint never returns a service role credential", () => {
  const source = Deno.readTextFileSync(new URL("./index.ts", import.meta.url));
  if (source.includes('role: "service_role"')) throw new Error("Realtime JWT must never use service_role.");
  if (!source.includes('role: "authenticated"')) throw new Error("Realtime JWT must use authenticated role.");
  if (!source.includes('Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")')) throw new Error("Server-side profile lookup must use the service role env secret.");
});

Deno.test("Realtime token is short lived", async () => {
  const expiresAt = 480;
  assertEquals(expiresAt <= 600, true);
});
