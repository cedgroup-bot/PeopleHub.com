export type ProfileUpdates = Record<string, string>;

export function validateProfileUpdates(input: Record<string, unknown>):
  | { ok: true; updates: ProfileUpdates }
  | { ok: false; error: string } {
  const allowed = ["display_name", "bio", "username"] as const;
  const updates: ProfileUpdates = {};
  for (const key of allowed) {
    if (!Object.prototype.hasOwnProperty.call(input, key)) continue;
    if (typeof input[key] !== "string") return { ok: false, error: `${key} must be text.` };
    const value = (input[key] as string).trim();
    const max = key === "bio" ? 160 : key === "username" ? 30 : 80;
    if (value.length > max || (key !== "bio" && value.length === 0)) {
      return { ok: false, error: `${key} has an invalid length.` };
    }
    if (key === "username" && !/^[a-zA-Z0-9_.]+$/.test(value)) {
      return { ok: false, error: "Username may contain only letters, numbers, underscores, and periods." };
    }
    updates[key] = value;
  }
  if (Object.keys(updates).length === 0) {
    return { ok: false, error: "No supported profile fields were supplied." };
  }
  return { ok: true, updates };
}

export function validatePost(input: Record<string, unknown>):
  | { ok: true; body: string; visibility: "public" | "friends" }
  | { ok: false; error: string } {
  const body = typeof input.body === "string" ? input.body.trim() : "";
  if (Object.prototype.hasOwnProperty.call(input, "visibility") && typeof input.visibility !== "string") {\n    return { ok: false, error: "Post visibility must be text." };\n  }\n  if (Object.prototype.hasOwnProperty.call(input, "visibility") && typeof input.visibility !== "string") {\n    return { ok: false, error: "Post visibility must be text." };\n  }\n  const visibility = typeof input.visibility === "string" ? input.visibility : "friends";
  if (!body || body.length > 5000) {
    return { ok: false, error: "Post text must be between 1 and 5000 characters." };
  }
  if (visibility !== "public" && visibility !== "friends") {
    return { ok: false, error: "Post visibility must be public or friends." };
  }
  return { ok: true, body, visibility };
}
