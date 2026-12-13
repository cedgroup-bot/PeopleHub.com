"use strict";

const admin = require("firebase-admin");
const functions = require("firebase-functions");

admin.initializeApp();

/**
 * Assign the Supabase-required authenticated role to every newly-created
 * Firebase user. Existing custom claims are preserved.
 *
 * This is an asynchronous account-created trigger. The Android client must
 * force-refresh its Firebase ID token before its first Supabase request.
 */
exports.syncSupabaseAuthenticatedRole = functions
  .region("asia-southeast1")
  .auth.user()
  .onCreate(async (createdUser) => {
    const user = await admin.auth().getUser(createdUser.uid);
    const existingClaims = user.customClaims || {};

    if (existingClaims.role === "authenticated") {
      console.log("Authenticated role already present for new user:", user.uid);
      return;
    }

    await admin.auth().setCustomUserClaims(user.uid, {
      ...existingClaims,
      role: "authenticated",
    });

    console.log("Supabase authenticated role assigned for Firebase UID:", user.uid);
  });
