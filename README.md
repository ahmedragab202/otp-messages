# OTP Messages

A privacy-first, dual-SIM **Default SMS App** for Android (forked from [FossifyOrg/Messages](https://github.com/FossifyOrg/Messages)) built to reliably detect **English + Arabic OTP codes**, auto-copy them to your keyboard clipboard, and forward **only OTPs** (from the SIM card you choose) to one or multiple phone numbers or email addresses.

---

## Why a Default SMS App?

On **Android 15, 16, and 17**, standard background SMS-forwarding apps hit hard OS walls:

- **Android 17 3-hour OTP delay (`redact_otp_sms`)**: Non-default SMS apps targeting API 37+ have OTP SMS withheld from `SMS_RECEIVED` and `content://sms` queries for 3 hours.
- **Notification OTP redaction**: Standard `NotificationListenerService` listeners receive *"Sensitive notification content hidden"* instead of OTP text.
- **OEM background killing**: Aggressive OEM battery managers kill background daemons overnight.

By running as your **Default SMS App** (`android.app.role.SMS`), **OTP Messages** stays completely idle with **zero background daemon** and is woken directly by Android via `SMS_DELIVER_ACTION` the instant an SMS arrives—receiving OTPs immediately and writing directly to the clipboard (`OP_WRITE_CLIPBOARD` is allowed without window focus in AOSP).

> **Trade-off:** Like all open-source SMS clients, Google's proprietary **RCS** is not supported; standard SMS/MMS work normally.

---

## Key Features

- **Dual-SIM Precision Routing**: Pick trigger SIM (`SIM 1`, `SIM 2`, or `Any SIM`) independently per rule and for outbound SMS forwarding.
- **Bilingual All-Rounder OTP Filter (EN + AR)**:
  - Recognizes English and Arabic OTP patterns, Arabic-Indic digits (`٠١٢٣٤٥٦٧٨٩`), hyphenated codes (`123-456`), prefixed codes (`G-123456`), and colon-tight formats (`Code:841920`).
  - Uses anchor-proximity ranking (both left and right of OTP keywords) to ignore masked card endings (`*1234`), tracking numbers, phone numbers, dates, amounts, and Android SMS Retriever hashes.
  - Rejects common false positives: carrier invoices, data usage %, missed calls, weather alerts, contests, card-activation confirmations, and promotional `-AD` sender suffixes—without falsely dropping Arabic fraud warnings (`يعرضك للاحتيال`).
  - Optional **Password-Reset Link** forwarding mode, sender allowlist/denylist, saved-contact exclusion, and custom regex rules.
- **Auto or Manual Sending**:
  - **Auto Forward**: Dispatches immediately on arrival (emails are queued via `WorkManager` with exponential backoff and a configurable OTP expiry TTL so stale codes aren't sent hours later).
  - **Manual Approval**: Posts an interactive notification with **`Forward`**, **`Pick To`** (multi-receiver dialog), **`Copy`**, and **`Ignore`**.
- **Flexible Email & SMS Delivery**:
  - **Email sender options**:
    1. **Device Google Account (No Password)** via `Identity.getAuthorizationClient` (`gmail.send` scope, silent token refresh)
    2. **Google / Gmail (Browser OAuth2 PKCE)** (`gmail.send`)
    3. **Microsoft / Hotmail / Outlook / M365 (Browser OAuth2 PKCE)** (`Mail.Send`)
    4. **Gmail / Yahoo Mail (App Password SMTPS)**
    5. **Custom / Company SMTP** (SMTPS 465 or STARTTLS 587)
  - **Multi-recipient & Groups**: Send to one or multiple `To`/`CC` emails, SMS numbers (with loop protection), or reusable Recipient Groups (e.g., *IT Team*).
  - **Payload Privacy**: Choose **OTP + Sender Only** or **Full SMS Message**.
- **Independent Auto-Copy OTP**: Automatically copies extracted OTP digits to your keyboard clipboard (configurable per SIM, optional `EXTRA_IS_SENSITIVE` masking, toast, and timed auto-clear).
- **Live Filter Tester & 50-SMS Inbox Dry-Run**: Test custom English/Arabic messages or dry-run your last 50 inbox SMS locally (nothing is sent).
- **Encrypted Credential Vault**: All OAuth tokens, SMTP passwords, rules, and logs are stored locally using **Android Keystore AES-256-GCM**. JSON rule export/import explicitly **excludes** credentials.

---

## Self-Host Email Setup

No third-party relay server is used—your credentials stay encrypted on your device.

### 1. Google / Gmail (Passwordless Device Account — Recommended)
1. In [Google Cloud Console](https://console.cloud.google.com/), create or pick a project and enable **Gmail API**.
2. Under **Google Auth Platform** (OAuth consent screen):
   - Choose **External** (**Testing** mode — no Google review required for personal use).
   - Add scope `https://www.googleapis.com/auth/gmail.send`.
   - Under **Audience → Test users**, add your Gmail address(es).
3. Under **Clients → Create OAuth client ID**:
   - Type: **Android**
   - Package name: `org.fossify.messages.otp.debug` (or your release package name)
   - SHA-1: output of `keytool -list -v -keystore <your-keystore> -alias <alias>`
4. In **OTP Messages → Settings → OTP Forwarding & Auto-Copy → Email Sender Accounts**, tap `+` → **Sign in with Device Google Account (No Password)**.

### 2. Microsoft / Hotmail / Outlook (OAuth2 PKCE)
1. Register a free app in Microsoft Entra ID (supporting personal + work accounts) with redirect URI `org.fossify.messages.otp:/oauth2redirect` and permission `Mail.Send`.
2. Enter the Client ID under **Email Sender Accounts → Sign in with Microsoft / Hotmail / Outlook**.

### 3. Yahoo Mail / Gmail App Password / Custom SMTP
- Generate an App Password in your provider's security settings and select the corresponding preset in **Email Sender Accounts**.

---

## Build & Test

Requirements: JDK 17+, Android SDK.

```bash
./gradlew :app:testFossDebugUnitTest :app:assembleFossDebug
```

The unit test suite (`OtpClassifierTest`) runs 32 bilingual OTP and false-positive test cases without an emulator.

---

## Attribution & License

Forked from **[FossifyOrg/Messages](https://github.com/FossifyOrg/Messages)** by the Fossify community.  
Licensed under the **GNU General Public License v3.0 (GPLv3)** — see [LICENSE](LICENSE).
