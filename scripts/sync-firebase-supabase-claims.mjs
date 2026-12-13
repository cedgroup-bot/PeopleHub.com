import { applicationDefault, initializeApp } from "firebase-admin/app";
import { getAuth } from "firebase-admin/auth";

const projectId = "peoplehub-bdc03";
initializeApp({ credential: applicationDefault(), projectId });
const auth = getAuth();

let scanned = 0;
let updated = 0;
let pageToken;

do {
  const page = await auth.listUsers(1000, pageToken);
  for (const user of page.users) {
    scanned += 1;
    const claims = user.customClaims ?? {};
    if (claims.role === "authenticated") continue;

    // Preserve existing custom claims; never print account identifiers.
    await auth.setCustomUserClaims(user.uid, {
      ...claims,
      role: "authenticated",
    });
    updated += 1;
  }
  pageToken = page.pageToken;
} while (pageToken);

console.log(`Firebase project: ${projectId}`);
console.log(`Accounts scanned: ${scanned}`);
console.log(`Accounts updated: ${updated}`);
console.log("Claim sync completed. Clients must refresh their Firebase ID token.");
