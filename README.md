# Rentals

Rentals is a private Android app for managing properties, rooms, shops and tenancies. It runs on Android 9 or newer.

## Install

Download **Rentals.apk** from the [latest private release](https://github.com/sanmeetsharma/Rentals/releases/latest) while signed in to GitHub. Open the APK and confirm the Android installation. Install future versions over the existing app to retain the vault.

## Manage rentals

- Add a property, then create single rooms, multi-room rentals, shops or other units. Attach PDFs and photos from the device or Google Drive.
- Add a tenancy with the tenant’s name, phone, occupation, household size, tenancy dates, notes, monthly rent and due day. Attach an agreed ID document such as a masked Aadhaar copy with the QR code covered. Ending a tenancy preserves its payments, rent changes and documents.
- Use **Rent ledger** to record full or partial payments, view balances, and open a prefilled SMS or WhatsApp reminder. You confirm and send the message in the messaging app. Owner notifications are optional and check for rent due within three days and overdue balances.
- Look up electricity bills by saving the HPSEBL consumer ID on a rental and tapping **Look up latest HPSEBL bill**. Rentals submits the ID to the [official bill viewer](https://app.hpseb.in/BillViewApp/). Save a PDF or a copy of the displayed bill in the vault. For older bills, open the [HPSEBL history portal](https://cportal.amihpseb.co.in/Forms/Pages/ConsumerLogin), then add downloaded bills to the rental. The in-app list shows the latest saved bill first.
- Rent is calculated per calendar month. Start and end months use the full monthly rate. The due date is limited to the days within the tenancy and the month. Rent changes take effect in the selected month. A month with recorded payments keeps its existing rent amount.

## Encryption and Google Drive

Rentals locks when you leave the app and automatically prompts for authentication when you reopen it. Use your enrolled fingerprint or your Android screen-lock PIN, pattern, or password. If the device has no screen lock, set one in Android Settings first.

Records and attachments use AES-256-GCM. A wrapping key in Android Keystore protects the device copy of the vault key. The app blocks screenshots on its screens and disables Android app backups for the vault.

Use **Settings → Export encrypted backup** and choose Google Drive from the Android file picker. The backup contains encrypted records and attachments and requires the backup passphrase to restore. Drive must be available in the file picker. The app uses a manual backup and restore workflow. Imported originals stay wherever you selected them from.

A backup can be restored to another device. Keep its passphrase and a recent backup before switching phones or uninstalling the app. Restoring replaces the current device’s vault after validating the backup. The GitHub update token is entered separately on each device.

## Update from the private repository

In GitHub, create a fine-grained personal access token restricted to **sanmeetsharma/Rentals** with **Contents: Read-only**. Enter it under **Settings → GitHub release access**. Then tap **Check for update**. Rentals checks the release asset checksum, package ID, signing certificate and Android version code before handing installation over to Android.

## Publish a release

Build with JDK 17 or 21 and Android SDK 36. To verify changes locally, run `gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`.

1. Increment `versionCode` and `versionName` in `app/build.gradle`. Commit the change on `main`.
2. On the Windows signing machine, run `pwsh -File scripts/Publish-Release.ps1 -JavaHome 'C:/Program Files/Java/jdk-21.0.10'`. This builds and signs the APK, pushes `main`, then publishes the APK named `Rentals.apk` to a private GitHub release. The script uses Git Credential Manager and the signing key in `%LOCALAPPDATA%/RentalsSigning`.
3. Keep the original signing keystore and password recoverable before moving machines. Android requires the same signing key to update an installed app. The Windows password file is protected for the account that created it. The key and password are kept outside Git.

## Automatic tenant reminders

- **WhatsApp Business Platform** is the first option to evaluate. Use a business sender, capture tenant opt-in, and use an approved utility template for scheduled rent reminders. Meta’s API or a provider such as Twilio can deliver the template. [WhatsApp Business Platform via Twilio](https://www.twilio.com/docs/whatsapp/api)
- **SMS gateway** offers coverage without WhatsApp. For a domestic Indian route, choose a provider that supports DLT sender and template registration. [TRAI guidance for senders](https://www.trai.gov.in/advice-to-senders)
- Either option needs a small scheduled service with encrypted access to the minimum reminder data, including the recipient, due date and current balance. Once a payment is recorded, the service should cancel pending notices for that balance and deduplicate sends. The current app uses on-device owner notifications and manual tenant sends.
