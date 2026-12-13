# PeopleHub branded email verification

The branded Firebase email-action page is at `web/auth-action.html`.

## Deploy
From the repository root, using an account with access to Firebase project `peoplehub-bdc03`:
```sh
firebase deploy --only hosting
```
Then confirm `https://peoplehub-bdc03.web.app/auth/action` loads.

## Configure Firebase Authentication
In Firebase Console, open **Authentication → Templates → Email address verification**. Set the custom action URL to:
`https://peoplehub-bdc03.web.app/auth/action`
Save the template, then request a brand-new verification email from PeopleHub and test that new link.

## Notes
- The handler reads Firebase's `mode`, `oobCode`, and `apiKey` parameters and calls Firebase Auth `applyActionCode`.
- It does not log or persist the one-time code and removes the query string after successful verification.
- A source-code commit does not deploy Firebase Hosting or change the Firebase email template. Both steps above are required.
- Do not reuse a verification link that has already been shared or exposed; generate a fresh one for testing.
