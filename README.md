# Rentals

Rentals is a private Android app for managing properties, rooms, shops and tenancies. It runs on Android 9 or newer.

## Install

Download **Rentals.apk** from the [latest private release](https://github.com/sanmeetsharma/Rentals/releases/latest) while signed in to GitHub. Open the APK and confirm the Android installation. Install future versions over the existing app to retain the vault.

## Manage rentals

- Tap date fields to open a calendar. Billing months, rent months, and rent changes use a month and year picker.
- Open **Edit** on a saved record to change or delete it. Attachments have their own menu for renaming, replacing, or deleting a file. Deleting a floor moves its rentals to **Unassigned rentals**.
- Add a property and its floors, then assign rooms, apartments and shops to a floor. Existing rentals appear under **Unassigned rentals** until you move them using **Edit**. Property files are available from **Edit → Manage property files**.
- Open a rental to see who lives there or when its next tenant moves in. Tap the tenant’s name and phone number to expand or collapse details, edit the tenancy, or end it directly on the rental page. Use the green **Rent** and blue **Electricity bill** cards to preview balances and open full rent or bill history.
- Add a tenancy with the tenant’s name, phone, occupation, household size, tenancy dates, notes, monthly rent, due day and rent collection cycle (**Due basis** or **Advance**). Attach an agreed ID document such as a masked Aadhaar copy with the QR code covered. Ending a tenancy preserves its payments, rent changes and documents.
- Use **Add payment**, **Collect rent**, or **Mark rent received** (with two-step confirmation for unpaid current-month rent) in **Rent history** or the **Rent** tab. Enter the payment date, choose **Due basis** or **Advance**, and leave the rent month blank to apply automatically or select a specific month. Rent history summarizes the current month’s rent status, any advances received, and any due or upcoming **Collect rent** action (highlighting overdue days), followed by each month’s payment date alongside the rent month it covers.
- Save the rental’s 12-digit HPSEBL consumer ID. Rentals checks the [official bill viewer](https://app.hpseb.in/BillViewApp/) on opening and when you tap **Refresh**, showing responses such as **No outstanding amount** while keeping saved bills intact. Each saved bill provides inline **Pay**, **Proof**, and **Show bill** actions, and the [HPSEBL history portal](https://cportal.amihpseb.co.in/Forms/Pages/ConsumerLogin) stays accessible for older bills.
- Rent is calculated per calendar month. Start and end months use the full monthly rate. The due date is limited to the days within the tenancy and the month. Rent changes take effect in the selected month. A month with recorded payments keeps its existing rent amount.

## Encryption and Google Drive

Rentals prompts for your fingerprint or Android screen lock on a fresh launch and when returning after five minutes in the background. A shorter break keeps your session unlocked. If the device has no screen lock, set one in Android Settings first.

Records and attachments use AES-256-GCM. A wrapping key in Android Keystore protects the device copy of the vault key. Android app backups exclude the vault.

Use **Settings → Export encrypted backup** and choose Google Drive or another destination from the Android file picker. The backup contains encrypted records and attachments and requires the backup passphrase to restore. Imported originals stay wherever you selected them from.

A backup can be restored to another device. Keep its passphrase and a recent backup before switching phones or uninstalling the app. Restoring replaces the current device’s vault after validating the backup. The GitHub update token is entered separately on each device.

## Sync across phones

Use **Settings → Sign in with Google** to connect your account. On the phone that already has your records, choose **Start sync on this phone** and set a sync passphrase. On an empty installation on another phone, sign in with the same Google account, choose **Connect this phone**, and enter the same passphrase. Sync runs on opening, after local changes, and every minute while the app is open. Use **Sync now** to check immediately.

Records and attachments are encrypted on the phone before uploading to Rentals’ private Google Drive app-data folder. Independent offline edits merge when both phones reconnect. If the same field changed on both phones, Settings asks which saved value to keep. The Google Drive copy retains encrypted revisions for merging offline changes. A phone with a different existing vault must be backed up separately before joining from an empty installation.

To enable Google sign-in and Drive sync for a signed build, enable **Google Drive API** and configure the Google Auth consent screen in your Google Cloud project. Create an **Android OAuth client** for package `com.sanmeetsharma.rentals` and the SHA-1 of the certificate signing that build. For a consent screen in Testing, add the Google account you will use as a test user. Register the debug certificate separately if testing with a debug build. Sign-in verifies your email using the `openid` and `email` scopes. The app requests `drive.appdata` separately when enabling sync.

## Update from the private repository

Create a fine-grained personal access token for **sanmeetsharma/Rentals** with read-only **Contents** access. Enter it under **Settings → GitHub release access** and tap **Check for update**. Rentals checks the release asset checksum, package ID, signing certificate and Android version code before handing installation over to Android. [Create a GitHub token](https://github.com/settings/personal-access-tokens/new)

## Publish a release

Build with JDK 17 or 21 and Android SDK 36. To verify changes locally, run `gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`.

1. Increment `versionCode` and `versionName` in `app/build.gradle`. Commit the change on `main`.
2. On the Windows signing machine, run `pwsh -File scripts/Publish-Release.ps1 -JavaHome 'C:/Program Files/Java/jdk-21.0.10'`. This builds and signs the APK, pushes `main`, then publishes the APK named `Rentals.apk` to a private GitHub release. The script uses Git Credential Manager and the signing key in `%LOCALAPPDATA%/RentalsSigning`.
3. Keep the original signing keystore and password recoverable before moving machines. Android requires the same signing key to update an installed app. The Windows password file is protected for the account that created it. The key and password are kept outside Git.

## Automatic tenant reminders

- **WhatsApp Business Platform** is the first option to evaluate. Use a business sender, capture tenant opt-in, and use an approved utility template for scheduled rent reminders. Meta’s API or a provider such as Twilio can deliver the template. [WhatsApp Business Platform via Twilio](https://www.twilio.com/docs/whatsapp/api)
- **SMS gateway** offers coverage without WhatsApp. For a domestic Indian route, choose a provider that supports DLT sender and template registration. [TRAI guidance for senders](https://www.trai.gov.in/advice-to-senders)
- Either option needs a small scheduled service with encrypted access to the minimum reminder data, including the recipient, due date and current balance. Once a payment is recorded, the service should cancel pending notices for that balance and deduplicate sends. The current app uses on-device owner notifications and manual tenant sends.
