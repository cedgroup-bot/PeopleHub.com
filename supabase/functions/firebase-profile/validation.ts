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
  if (Object.prototype.hasOwnProperty.call(input, "visibility") && typeof input.visibility !== "string") {
    return { ok: false, error: "Post visibility must be text." };
  }
  const visibility = typeof input.visibility === "string" ? input.visibility : "friends";
  const hasMedia = Array.isArray(input.media_paths) && input.media_paths.length > 0;
  if ((!body && !hasMedia) || body.length > 5000) {
    return { ok: false, error: "A post needs text or at least one photo, and text cannot exceed 5000 characters." };
  }
  if (visibility !== "public" && visibility !== "friends") {
    return { ok: false, error: "Post visibility must be public or friends." };
  }
  return { ok: true, body, visibility };
}

export function validateComment(input: Record<string, unknown>):
  | { ok: true; body: string }
  | { ok: false; error: string } {
  const body = typeof input.body === "string" ? input.body.trim() : "";
  if (!body || body.length > 2000) return { ok: false, error: "Comment text must be between 1 and 2000 characters." };
  return { ok: true, body };
}

export function validateReaction(input: Record<string, unknown>):
  | { ok: true; reaction: "like" | "love" | "care" | "haha" | "wow" | "sad" | "angry" }
  | { ok: false; error: string } {
  const allowed = ["like", "love", "care", "haha", "wow", "sad", "angry"] as const;
  const reaction = input.reaction === undefined ? "like" : input.reaction;
  if (typeof reaction !== "string" || !allowed.includes(reaction as typeof allowed[number])) {
    return { ok: false, error: "Unsupported reaction." };
  }
  return { ok: true, reaction: reaction as typeof allowed[number] };
}


export function validatePostDestination(input: Record<string, unknown>):
  | { ok: true; destinationType: "profile"; destinationId: null }
  | { ok: true; destinationType: "page" | "group"; destinationId: string }
  | { ok: false; error: string } {
  const type = input.destination_type === undefined ? "profile" : input.destination_type;
  if (type !== "profile" && type !== "page" && type !== "group") {
    return { ok: false, error: "Destination type must be profile, page, or group." };
  }
  if (type === "profile") {
    if (input.destination_id !== undefined && input.destination_id !== null && input.destination_id !== "") {
      return { ok: false, error: "Profile posts must not include a destination_id." };
    }
    return { ok: true, destinationType: "profile", destinationId: null };
  }
  const id = typeof input.destination_id === "string" ? input.destination_id : "";
  if (!/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(id)) {
    return { ok: false, error: "A valid destination_id is required." };
  }
  return { ok: true, destinationType: type, destinationId: id };
}


export function validateStory(input: Record<string, unknown>):
  | { ok: true; body: string; visibility: "public" | "friends" }
  | { ok: false; error: string } {
  const body = typeof input.body === "string" ? input.body.trim() : "";
  if (!body || body.length > 1000) return { ok: false, error: "Story text must be between 1 and 1000 characters." };
  if (Object.prototype.hasOwnProperty.call(input, "visibility") && typeof input.visibility !== "string") {
    return { ok: false, error: "Story visibility must be text." };
  }
  const visibility = typeof input.visibility === "string" ? input.visibility : "friends";
  if (visibility !== "public" && visibility !== "friends") return { ok: false, error: "Story visibility must be public or friends." };
  return { ok: true, body, visibility };
}

export function validatePostMediaPaths(input: unknown, firebaseUid: string):
  | { ok: true; paths: string[] }
  | { ok: false; error: string } {
  if (input === undefined || input === null) return { ok: true, paths: [] };
  if (!Array.isArray(input) || input.length > 4) return { ok: false, error: "A post can contain up to four photos." };
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(firebaseUid)) return { ok: false, error: "Invalid account identity." };
  const paths: string[] = [];
  for (const item of input) {
    if (typeof item !== "string" || item.length > 180 || !item.startsWith(firebaseUid + "/") || !/^[0-9a-f-]{36}\.(jpg|png|webp)$/i.test(item.slice(firebaseUid.length + 1))) return { ok: false, error: "An uploaded photo path is invalid or belongs to another account." };
    if (paths.includes(item)) return { ok: false, error: "Duplicate photo uploads are not allowed." };
    paths.push(item);
  }
  return { ok: true, paths };
}

export function validatePostMediaUpload(input: Record<string, unknown>):
  | { ok: true; mimeType: "image/jpeg" | "image/png" | "image/webp"; extension: "jpg" | "png" | "webp"; sizeBytes: number }
  | { ok: false; error: string } {
  const formats = { "image/jpeg": "jpg", "image/png": "png", "image/webp": "webp" } as const;
  const mimeType = input.mime_type;
  const sizeBytes = input.size_bytes;
  if (typeof mimeType !== "string" || !Object.prototype.hasOwnProperty.call(formats, mimeType)) return { ok: false, error: "Choose a JPEG, PNG, or WebP image." };
  if (typeof sizeBytes !== "number" || !Number.isSafeInteger(sizeBytes) || sizeBytes <= 0 || sizeBytes > 8 * 1024 * 1024) return { ok: false, error: "Each photo must be no larger than 8 MB." };
  return { ok: true, mimeType: mimeType as keyof typeof formats, extension: formats[mimeType as keyof typeof formats], sizeBytes };
}


/** Verify post image bytes against their declared MIME type, not only Storage metadata. */
export function validatePostMediaContent(
  bytes: Uint8Array,
  mimeType: unknown,
): { ok: true } | { ok: false; error: string } {
  if (bytes.length === 0 || bytes.length > 8 * 1024 * 1024) {
    return { ok: false, error: "Post photos must be no larger than 8 MB." };
  }
  const startsWith = (signature: number[]) =>
    signature.every((value, index) => bytes[index] === value);
  const valid = mimeType === "image/jpeg"
    ? bytes.length >= 3 && startsWith([0xff, 0xd8, 0xff])
    : mimeType === "image/png"
    ? bytes.length >= 8 && startsWith([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])
    : mimeType === "image/webp"
    ? bytes.length >= 12 &&
      startsWith([0x52, 0x49, 0x46, 0x46]) &&
      bytes[8] === 0x57 && bytes[9] === 0x45 && bytes[10] === 0x42 && bytes[11] === 0x50
    : false;
  return valid
    ? { ok: true }
    : { ok: false, error: "The uploaded file is not a valid JPEG, PNG, or WebP image." };
}

/** Accept only a UUID-named avatar/cover object under the authenticated Firebase UID prefix. */
export function validateProfileMediaPath(
  input: unknown,
  firebaseUid: string,
  mediaKind: unknown,
): input is string {
  if (typeof mediaKind !== "string" || (mediaKind !== "avatar" && mediaKind !== "cover")) return false;
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(firebaseUid) || typeof input !== "string" || input.length > 220) return false;
  const prefix = firebaseUid + "/profile/" + mediaKind + "/";
  if (!input.startsWith(prefix)) return false;
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}\.(jpg|png|webp)$/i.test(input.slice(prefix.length));
}

/** Verify uploaded profile media size and its actual image signature, not only its declared MIME type. */
export function validateProfileMediaContent(
  bytes: Uint8Array,
  mimeType: unknown,
): { ok: true } | { ok: false; error: string } {
  if (bytes.length === 0 || bytes.length > 8 * 1024 * 1024) {
    return { ok: false, error: "Profile photos must be no larger than 8 MB." };
  }
  const startsWith = (signature: number[]) =>
    signature.every((value, index) => bytes[index] === value);
  const valid = mimeType === "image/jpeg"
    ? bytes.length >= 3 && startsWith([0xff, 0xd8, 0xff])
    : mimeType === "image/png"
    ? bytes.length >= 8 && startsWith([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])
    : mimeType === "image/webp"
    ? bytes.length >= 12 &&
      startsWith([0x52, 0x49, 0x46, 0x46]) &&
      bytes[8] === 0x57 && bytes[9] === 0x45 && bytes[10] === 0x42 && bytes[11] === 0x50
    : false;
  return valid
    ? { ok: true }
    : { ok: false, error: "The uploaded file is not a valid JPEG, PNG, or WebP image." };
}
