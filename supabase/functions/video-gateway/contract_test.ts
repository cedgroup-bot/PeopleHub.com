import { assertEquals } from "https://deno.land/std@0.224.0/assert/mod.ts";
import { canDeleteVideo, canReadVideo, prepareUploadContract, publishContract } from "./contract.ts";

const uid = "firebase-user-a";
const otherUid = "firebase-user-b";
const video = { owner_firebase_uid: uid, visibility: "private", storage_path: `${uid}/video.mp4` };

Deno.test("upload preparation returns a caller-scoped path and complete signed-upload contract", () => {
  const result = prepareUploadContract(uid, { title: "  Demo  ", description: "clip", mime_type: "video/mp4", size_bytes: 1024, visibility: "public" }, "video-id");
  assertEquals(result, { ok: true, value: { videoId: "video-id", storagePath: `${uid}/video-id.mp4`, title: "Demo", description: "clip", mimeType: "video/mp4", sizeBytes: 1024, visibility: "public" } });
});

Deno.test("upload preparation rejects unsupported MIME types, empty files, and files above 50 MiB", () => {
  for (const input of [
    { title: "x", mime_type: "image/png", size_bytes: 1 },
    { title: "x", mime_type: "video/mp4", size_bytes: 0 },
    { title: "x", mime_type: "video/mp4", size_bytes: 50 * 1024 * 1024 + 1 },
  ]) assertEquals(prepareUploadContract(uid, input, "id").ok, false);
});

Deno.test("publishing accepts only a matching uploaded object and metadata size", () => {
  const result = publishContract(uid, { storage_path: video.storage_path, title: "Clip", mime_type: "video/mp4", size_bytes: 1024, duration_seconds: 12 }, { size: 1024, contentType: "video/mp4" });
  assertEquals(result.ok, true);
});

Deno.test("publishing rejects another user's path, missing object, mismatched size, MIME, and invalid duration", () => {
  const foreignPath = publishContract(uid, { storage_path: `${otherUid}/x.mp4`, title: "x", mime_type: "video/mp4", size_bytes: 10 }, { size: 10, contentType: "video/mp4" });\n  assertEquals(foreignPath.ok, false);\n  if (!foreignPath.ok) assertEquals(foreignPath.status, 403);
  assertEquals(publishContract(uid, { storage_path: video.storage_path }, null).ok, false);
  for (const input of [
    { storage_path: video.storage_path, title: "x", mime_type: "video/mp4", size_bytes: 11 },
    { storage_path: video.storage_path, title: "x", mime_type: "video/webm", size_bytes: 10 },
    { storage_path: video.storage_path, title: "x", mime_type: "video/mp4", size_bytes: 10, duration_seconds: -1 },
  ]) assertEquals(publishContract(uid, input, { size: 10, contentType: "video/mp4" }).ok, false);
});

Deno.test("playback authorization allows owners and public videos, but blocks other users from private videos", () => {
  assertEquals(canReadVideo(uid, video), true);
  assertEquals(canReadVideo(otherUid, video), false);
  assertEquals(canReadVideo(otherUid, { ...video, visibility: "public" }), true);
  assertEquals(canReadVideo(uid, null), false);
});

Deno.test("deletion authorization is owner-only and rejects missing records", () => {
  assertEquals(canDeleteVideo(uid, video), true);
  assertEquals(canDeleteVideo(otherUid, video), false);
  assertEquals(canDeleteVideo(uid, null), false);
});
