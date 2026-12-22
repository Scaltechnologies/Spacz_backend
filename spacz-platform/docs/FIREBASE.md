# Firebase: phone OTP and push notifications

SPACZ uses one Firebase project for two things:

| Feature | Who uses it | What the server needs |
|---|---|---|
| **Phone OTP** (Firebase Phone Auth): Forgot PIN, OTP login and sign-up | student app, partner app | the **project ID** |
| **Push notifications** (Firebase Cloud Messaging) | student app, partner app, admin panel | the **service-account key** |

Firebase sends the SMS and checks the code inside the app. The server never sees the code: it receives the
**Firebase ID token** the app gets afterwards, verifies it against Google's keys, and reads the verified phone
number from it.

All Firebase settings are managed by an admin in the **admin panel → System → Firebase**. Nothing needs a
developer, a server login or a redeploy, and changes apply within a minute.

## 1. One-time setup (admin)

1. **Firebase console** (<https://console.firebase.google.com>): create or open the **SPACZ** project. Do not use
   the Strike project: SPACZ apps registered elsewhere will not get OTPs or pushes from it.
2. **Authentication → Sign-in method → Phone**: enable it. For India, also check **Authentication → Settings →
   SMS region policy** allows India.
3. **Project settings → General → Your apps**: add the apps.
   * Android apps (student, partner): package name and the **SHA-1 and SHA-256** fingerprints of the signing key
     (debug and release; for Play Store builds, the Play App Signing key). Phone Auth fails without them.
   * iOS apps: bundle ID, and upload an **APNs auth key** under Project settings → Cloud Messaging.
   * Web app (admin panel), optional: only for browser push.
4. **Project settings → Service accounts → Generate new private key**: downloads a JSON file.
   Keep it private; it is the key that sends pushes.
5. **Admin panel → System → Firebase**:
   * Project ID (from Project settings → General).
   * App config: Web API key, Auth domain, Sender ID and the App IDs (all on Project settings → General).
     These values are public by Firebase's design; the apps read them from the server.
   * Upload the service-account JSON. It is checked (must be a service-account key of the same project),
     stored **encrypted** (AES-256-GCM with `ADMIN_SECRETS_ENCRYPTION_KEY`) and never shown again: the panel shows
     only its account email and the last 4 characters of its key ID.
   * Switches: **Phone OTP** and **Push notifications**. Switching one off stops it within a minute.
   * Save. The status cards show whether push is live (provider `FCM`, project, devices per role) and whether
     phone OTP is available.

To rotate the key: generate a new one in Firebase, upload it, then delete the old key in the Google Cloud console.
**Remove key** in the panel stops push immediately (e.g. after a leak).

### Fallbacks (developers only)

While nothing is saved in the admin panel, the services fall back to environment variables:
`FIREBASE_PROJECT_ID` (auth-service) and `FCM_CREDENTIALS_BASE64` / `FCM_CREDENTIALS_FILE` (notification-service).
Once the admin panel has settings, they win and these are ignored.

## 2. Forgot PIN (student and partner apps)

```
App                                   Firebase                         SPACZ API
 │ "Forgot PIN?" → enter phone number
 │ signInWithPhoneNumber(+91…) ─────────► SMS with code
 │ user enters code → confirm(code) ────► ✓ signed in
 │ idToken = currentUser.getIdToken()
 │ enter new PIN twice
 │ POST /api/auth/pin/forgot {idToken, newPin, accountType} ────────────► verify token, set PIN
 │ ◄── tokens (logged in)                                                  other sessions signed out
 │ firebase.auth().signOut()
```

1. On app start, `GET /api/auth/firebase/config` (public). If `phoneAuthEnabled` is `false`, hide "Forgot PIN"
   (or show "Try again later"). The response also has the config to initialise Firebase with.
2. Verify the phone with the Firebase SDK (`signInWithPhoneNumber` / `verifyPhoneNumber`). Use the same number
   the account was registered with, in `+91XXXXXXXXXX` form.
3. Send the ID token **right away**: the phone must have been verified within the last **10 minutes**.

```http
POST /api/auth/pin/forgot
Content-Type: application/json

{ "idToken": "<Firebase ID token>", "newPin": "4821", "accountType": "VENDOR" }
```

`accountType` is `USER` in the student app and `VENDOR` in the partner app, so one app never resets the other
kind of account. The response is the same as `POST /api/auth/pin/login` (`accessToken`, `refreshToken`, `user`).

| Status | `error` | Show the user |
|---|---|---|
| 200 | | logged in with the new PIN |
| 400 | `VALIDATION_ERROR` | PIN must be 4 digits |
| 401 | `INVALID_CREDENTIALS` | "Verification expired. Verify your number again." (restart from step 2) |
| 403 | `PIN_RESET_BY_OWNER` | incharge: "Ask the study hall owner to reset your PIN" |
| 403 | `ACCOUNT_SUSPENDED` / `ACCOUNT_DISABLED` | contact support |
| 404 | `ACCOUNT_NOT_FOUND` | "No account with this number. Sign up?" |
| 503 | `FIREBASE_NOT_CONFIGURED` | "Try again later" |

A reset also clears a lockout from wrong PINs, and signs out every other device of the account.

## 3. OTP login and sign-up (optional)

The same Firebase verification logs in, or registers a new number:

```http
POST /api/auth/otp/firebase
{ "idToken": "<Firebase ID token>" }
```

* Existing account: 200 with tokens.
* New number: `422 REGISTRATION_REQUIRED`. Ask for the details, then repeat the call with `role` (`USER` or
  `VENDOR`) and, for `USER`, `firstName` (also accepted: `lastName`, `city`, `businessName`, `contactName`).
  The ID token stays valid for these 10 minutes, so the user does not need a second SMS.

The older `POST /api/auth/otp/request` + `/otp/verify` pair (server-sent SMS) still exists, but no SMS gateway
is connected (`OTP_SMS_PROVIDER=log`), so apps should use Firebase.

## 4. Push notifications

The device side is described in [NOTIFICATIONS.md](NOTIFICATIONS.md) §3 (register the FCM token after login with
`POST /api/notifications/devices`, unregister on logout). With the service-account key saved in the admin panel,
the server sends every notification marked for push through FCM. Check it with
`GET /api/notifications/admin/push-status`:

```json
{ "provider": "FCM", "projectId": "spacz-app", "credentialsSource": "ADMIN_PANEL",
  "devices": { "USER": 120, "VENDOR": 14, "ADMIN": 2, "INCHARGE": 3 } }
```

`provider: DISABLED` means push is off (no key, or switched off); notifications still reach the in-app inbox.

## 5. API summary

| Method & path | Who | Purpose |
|---|---|---|
| `GET /api/auth/firebase/config` | public | Firebase client config + `phoneAuthEnabled` |
| `POST /api/auth/pin/forgot` | public | new PIN after a Firebase phone verification |
| `POST /api/auth/otp/firebase` | public | log in / register with a Firebase phone verification |
| `GET /api/admin/firebase` | ADMIN | settings (key never returned) |
| `PUT /api/admin/firebase` | ADMIN | save settings; blank `serviceAccountJson` keeps the stored key |
| `DELETE /api/admin/firebase/service-account` | ADMIN | remove the stored key (push stops) |
| `GET /api/notifications/admin/push-status` | ADMIN | is push live, which project, devices per role |
| `GET /internal/firebase/config` | services only | decrypted settings for auth- and notification-service |

Every change in the admin panel is written to the audit log (`FIREBASE_CONFIG_UPDATED`), without the key itself.

## 6. Troubleshooting

* **Forgot PIN answers 401 every time**: the app's Firebase project is not the one saved in the admin panel
  (compare the project ID in the app's `google-services.json` / `GoogleService-Info.plist`), or the token was sent
  more than 10 minutes after the SMS check.
* **Firebase says "app not authorized" / reCAPTCHA appears on Android**: add the app's SHA-1 and SHA-256 in
  Firebase (step 3), download the new `google-services.json` and rebuild.
* **Push status stays `DISABLED`** after uploading the key: Push switch is off, or the key could not be loaded.
  `docker logs spacz-notification-service-1 | grep -i fcm` shows why.
* **Pushes "sent" but nothing arrives on iPhone**: the APNs key is missing in Firebase (step 3).
