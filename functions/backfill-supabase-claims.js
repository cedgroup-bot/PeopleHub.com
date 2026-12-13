"use strict";

const admin = require("firebase-admin");

const PROJECT_ID = "peoplehub-bdc03";
const PAGE_SIZE = 1000;

admin.initializeApp({ projectId: PROJECT_ID });

async function main() {
  let pageToken;
  let scanned = 0;
  let updated = 0;

  do {
    const page = await admin.auth().listUsers(PAGE_SIZE, pageToken);
    for (const user of page.users) {
      scanned += 1;
      const claims = user.customClaims || {};
      if (claims.role === "authenticated") continue;

      await admin.auth().setCustomUserClaims(user.uid, {
        ...claims,
        role: "authenticated",
      });
      updated += 1;
    }
    pageToken = page.pageToken;
    console.log(`Processed ${scanned} Firebase users; assigned claim to ${updated}.`);
  } while (pageToken);

  console.log(`Backfill complete. Scanned ${scanned}; updated ${updated}; project ${PROJECT_ID}.`);
}

main().catch((error) => {
  console.error("Firebase claim backfill failed:", error);
  process.exitCode = 1;
});
