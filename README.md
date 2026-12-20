# Rentals

Rentals helps you manage properties, rooms, shops and tenancies on Android 9 or newer.

## Install

Download **Rentals.apk** from the [latest release](https://github.com/sanmeetsharma/Rentals/releases/latest). You can download it without a GitHub account or token. Open the APK and confirm the Android installation. Install updates over the existing app to keep your records.

## Manage rentals

- Tap date fields to open a calendar. Billing months, rent months, and rent changes use a month and year picker.
- Open **Edit** on a saved record to change or delete it. Attachments have their own menu for renaming, replacing, or deleting a file. Deleting a floor moves its rentals to **Unassigned rentals**.
- Add a property and its floors, then add a tenant or rental using one shared room/tenant name (or add a vacant room/shop first and fill in a tenancy later). Existing rentals appear under **Unassigned rentals** until you move them using **Edit**. Property files are available from **Edit → Manage property files**. **Overview** lists each tenant with currently overdue rent.
- **Overview** shows outstanding rent, payments received this month and monthly rent. Tap a tenant with rent due to open their history. Back returns to the same place on Overview.
- Open a rental to see who lives there or when its next tenant moves in. Tap the tenant’s name and phone number to expand or collapse details and edit the tenancy. **End tenancy** is at the bottom. Tap the green **Rent** or blue **Electricity bill** card to open its history, or choose **Add payment** or **Add bill** directly below.
- Tenancies store the tenant’s name, phone, occupation, household size, tenancy dates, notes, monthly rent, due day and rent collection cycle (**Due basis** collects a month’s rent on the due day of the following month after living it; **Advance** collects on the due day of the preceding month). Attach an agreed ID document such as a masked Aadhaar copy with the QR code covered. Ending a tenancy preserves its payments, rent changes and documents.
- In the **Rent** tab, switch between **Due**, **Upcoming** (next 30 days), **Paid** and **All**. Tap a month to view payments, collect a balance or open the tenant’s history.
- Use **Add payment** to choose a payment date and **Due basis** or **Advance**. Leave the rent month blank for automatic allocation or select a specific month. Rent history shows the oldest outstanding charge first in the summary and pairs each payment date with the month it covers below.
- Save the rental’s 12-digit HPSEBL consumer ID. Rentals checks the [official bill viewer](https://app.hpseb.in/BillViewApp/) on opening and when you tap **Refresh**, showing responses such as **No outstanding amount** while keeping saved bills intact. Each saved bill provides inline **Pay**, **Proof**, and **Show bill** actions, and the [HPSEBL history portal](https://cportal.amihpseb.co.in/Forms/Pages/ConsumerLogin) stays accessible for older bills.
- Rent is calculated per calendar month. Start and end months use the full monthly rate. The due date is limited to the days within the tenancy and the month. Rent changes take effect in the selected month. A month with recorded payments keeps its existing rent amount.

## App lock and backups

Rentals prompts for your fingerprint or Android screen lock on a fresh launch and when returning after five minutes in the background. A shorter break keeps your session unlocked. If the device has no screen lock, set one in Android Settings first.

Records and attachments are stored locally on the device (`Android` cloud backups are excluded). Use **Settings → Export backup** to save a portable backup to Google Drive or another location, and **Settings → Restore backup** to open it on another device (older passphrase-encrypted backups remain supported on restore).

## Google sync

Use **Sign in with Google** (on **Overview** or in **Settings**) to connect your Google account. Once signed in, **Settings** displays the active Google account email with **Sign out** and syncs records and attachments automatically with Google Drive’s private app-data folder whenever the app opens, after local edits, and every few seconds while open—with no separate sync button or passphrase. Independent offline edits merge cleanly; if the same field changed on two devices, Settings asks which saved value to keep.

To enable Google sign-in and Drive sync for a signed build, enable **Google Drive API** and configure the Google Auth consent screen in your Google Cloud project. Create an **Android OAuth client** for package `com.sanmeetsharma.rentals` and the SHA-1 of the certificate signing that build (if sign-in fails with a Google OAuth error, Rentals displays the error code and a **Copy SHA-1** button). For a consent screen in Testing, add the Google account you will use as a test user. Register the debug certificate separately if testing with a debug build.

## App updates

Rentals automatically checks the public `sanmeetsharma/Rentals` GitHub releases on launch. You can also use **Settings → App updates → Check now**. Rentals verifies the release asset SHA-256 checksum, package ID, signing certificate and Android version code before handing installation over to Android.

## Publish a release

Build with JDK 17 or 21 and Android SDK 36. To verify changes locally, run `gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug`.

1. Increment `versionCode` and `versionName` in `app/build.gradle`. Commit the change on `main`.
2. On the Windows signing machine, run `pwsh -File scripts/Publish-Release.ps1 -JavaHome 'C:/Program Files/Java/jdk-21.0.10'`. This builds and signs the APK, pushes `main`, then publishes the APK named `Rentals.apk` to the repository’s GitHub release. The script uses Git Credential Manager and the signing key in `%LOCALAPPDATA%/RentalsSigning`.
3. Keep the original signing keystore and password recoverable before moving machines. Android requires the same signing key to update an installed app. The Windows password file is protected for the account that created it. The key and password are kept outside Git.

## Automatic tenant reminders

- **WhatsApp Business Platform** is the first option to evaluate. Use a business sender, capture tenant opt-in, and use an approved utility template for scheduled rent reminders. Meta’s API or a provider such as Twilio can deliver the template. [WhatsApp Business Platform via Twilio](https://www.twilio.com/docs/whatsapp/api)
- **SMS gateway** offers coverage without WhatsApp. For a domestic Indian route, choose a provider that supports DLT sender and template registration. [TRAI guidance for senders](https://www.trai.gov.in/advice-to-senders)
- Either option needs a small scheduled service with encrypted access to the minimum reminder data, including the recipient, due date and current balance. Once a payment is recorded, the service should cancel pending notices for that balance and deduplicate sends. The current app uses on-device owner notifications and manual tenant sends.
