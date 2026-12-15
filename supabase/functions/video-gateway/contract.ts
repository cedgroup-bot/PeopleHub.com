export const MAX_VIDEO_BYTES = 50 * 1024 * 1024;
export const VIDEO_MIME_TYPES = ["video/mp4", "video/webm", "video/quicktime"] as const;

type ContractResult<T> = { ok: true; value: T } | { ok: false; status: number; error: string };

export function prepareUploadContract(uid: string, input: Record<string, unknown>, id: string): ContractResult<{
  videoId: string; storagePath: string; title: string; description: string;
  mimeType: string; sizeBytes: number; visibility: "public" | "private";
}> {
  const title = typeof input.title === "string" ? input.title.trim() : "";
  const description = typeof input.description === "string" ? input.description : "";
  const mimeType = typeof input.mime_type === "string" ? input.mime_type : "";
  const sizeBytes = Number(input.size_bytes);
  if (!uid || !id || !title || title.length > 200 || description.length > 5000) {
    return { ok: false, status: 400, error: "Invalid title or description" };
  }
  if (!VIDEO_MIME_TYPES.includes(mimeType as typeof VIDEO_MIME_TYPES[number])) {
    return { ok: false, status: 415, error: "Unsupported video MIME type" };
  }
  if (!Number.isSafeInteger(sizeBytes) || sizeBytes <= 0 || sizeBytes > MAX_VIDEO_BYTES) {
    return { ok: false, status: 413, error: "Video must be at most 50 MB" };
  }
  const extension = mimeType === "video/webm" ? "webm" : mimeType === "video/quicktime" ? "mov" : "mp4";
  return { ok: true, value: {
    videoId: id, storagePath: `${uid}/${id}.${extension}`, title, description,
    mimeType, sizeBytes, visibility: input.visibility === "public" ? "public" : "private",
  }};
}

export function publishContract(uid: string, input: Record<string, unknown>, file: { size?: unknown; contentType?: unknown } | null): ContractResult<{
  storagePath: string; title: string; description: string; mimeType: string;
  sizeBytes: number; durationSeconds: number | null; visibility: "public" | "private";
}> {
  const storagePath = typeof input.storage_path === "string" ? input.storage_path : "";
  if (!storagePath.startsWith(uid + "/")) return { ok: false, status: 403, error: "Storage ownership mismatch" };
  if (!file) return { ok: false, status: 400, error: "Uploaded object not found" };
  const mimeType = String(input.mime_type ?? file.contentType ?? "");
  const actualSize = Number(file.size);
  const expectedSize = Number(input.size_bytes);
  const rawDuration = input.duration_seconds;
  const durationSeconds = rawDuration == null ? null : Number(rawDuration);
  if (!VIDEO_MIME_TYPES.includes(mimeType as typeof VIDEO_MIME_TYPES[number]) ||
      !Number.isSafeInteger(actualSize) || actualSize <= 0 || actualSize > MAX_VIDEO_BYTES ||
      !Number.isSafeInteger(expectedSize) || expectedSize !== actualSize ||
      (file.contentType && file.contentType !== mimeType) ||
      (durationSeconds !== null && (!Number.isSafeInteger(durationSeconds) || durationSeconds < 0))) {
    return { ok: false, status: 400, error: "Uploaded file validation failed" };
  }
  const title = typeof input.title === "string" ? input.title.trim() : "";
  const description = typeof input.description === "string" ? input.description : "";
  if (!title || title.length > 200 || description.length > 5000) {
    return { ok: false, status: 400, error: "Invalid video title or description" };
  }
  return { ok: true, value: {
    storagePath, title, description, mimeType, sizeBytes: actualSize, durationSeconds,
    visibility: input.visibility === "public" ? "public" : "private",
  }};
}

export function canReadVideo(uid: string, video: { owner_firebase_uid?: string; visibility?: string } | null): boolean {
  return !!video && (video.owner_firebase_uid === uid || video.visibility === "public");
}

export function canDeleteVideo(uid: string, video: { owner_firebase_uid?: string } | null): boolean {
  return !!video && video.owner_firebase_uid === uid;
}
