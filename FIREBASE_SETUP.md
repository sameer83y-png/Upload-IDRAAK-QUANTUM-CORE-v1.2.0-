# Idraak remote diagnostics and owner email reporting

The Android client and Cloud Function source are prepared for the Firebase Android app whose exact package is `com.idraak.quantum`. Remote delivery is **not active** until the Firebase Console setup and deployment below are completed.

## 1. Register the correct Android app

1. Open Firebase Console and select the existing project `idraak-central-diagnostics` (project number `714517595527`), if that remains the intended diagnostics project.
2. Add a second Android app with package name exactly `com.idraak.quantum`.
3. Download that app's `google-services.json`.
4. Place it at `app/google-services.json`. This is Android client configuration (not a service-account credential) and may be committed with the app so GitHub builds receive it. Never commit Firebase service-account JSON, SMTP credentials, or Gmail App Passwords. Do not substitute the older `com.idraak.core` configuration.
5. In Authentication → Sign-in method, enable **Anonymous**.
6. Create the default Firestore database in the `asia-south1` region.

The Android Gradle build applies Google Services only when this local file exists. Without it, Firebase remains inactive and offline/local diagnostics continue to work.

## 2. Configure App Check

Register the Android app in Firebase App Check and configure Play Integrity. Install the app through a suitable Play Integrity test/distribution track and register debug tokens only for controlled development. The callable endpoint enforces App Check; requests without valid App Check are rejected.

## 3. Configure owner email delivery

Use a dedicated Gmail account or a supported SMTP relay. For Gmail, use a Google App Password where eligible; do not use the account's normal password. Configure these Firebase Functions secrets interactively:

- `IDRAAK_SMTP_HOST` — usually `smtp.gmail.com`
- `IDRAAK_SMTP_PORT` — usually `465` (SSL) or `587` (STARTTLS)
- `IDRAAK_SMTP_USER` — sender Gmail address
- `IDRAAK_SMTP_APP_PASSWORD` — sender's app password
- `IDRAAK_REPORT_TO` — owner destination email address (configured destination: `sameer83y@gmail.com`)

Never put any of these values in the Android app, source code, or GitHub repository.

## 4. Deploy from an authenticated Firebase CLI environment

Select the intended Firebase project explicitly, then run:

```sh
firebase login
firebase use --add
cd functions && npm install && cd ..
firebase functions:secrets:set IDRAAK_SMTP_HOST
firebase functions:secrets:set IDRAAK_SMTP_PORT
firebase functions:secrets:set IDRAAK_SMTP_USER
firebase functions:secrets:set IDRAAK_SMTP_APP_PASSWORD
firebase functions:secrets:set IDRAAK_REPORT_TO
firebase deploy --only firestore:rules,functions
```

Firebase Cloud Functions deployment generally requires the project's billing plan to support deployed functions. Confirm the selected project before deploying; do not deploy to the old `com.idraak.core` app configuration by mistake.

## 5. Data handling and limits

Only technical crash, non-fatal issue, Android process-exit and suspected-ANR reports are eligible. Failed-command history, command text, conversations, contacts, notifications, local memories and credentials are not uploaded. The server requires an anonymous Firebase Auth session and valid App Check token, checks the package id, limits each installation identity to eight reports per UTC day, stores reports server-side, then sends the owner email.

Firestore client reads and writes are denied. Diagnostic reports and daily quota records carry an `expiresAt` timestamp (90 days for reports, 3 days for quota records). Enable Firestore TTL on the `expiresAt` field for both `diagnosticReports` and `_diagnosticQuotas` to enforce automatic cleanup. Email delivery failure does not delete the stored report; the document's `emailStatus` is marked `failed`.

## 6. Verification still required

After configuration and deployment: install a debug build on a test device, trigger the Diagnostics self-test (or a safe non-fatal test event), verify a document in `diagnosticReports`, verify the owner email, and inspect Cloud Function logs. A local diagnostics self-test alone does not prove Firebase or Gmail delivery.
