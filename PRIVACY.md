# Privacy in Sunaro Dev

You can try a Nim checklist or write a note without connecting an account. Grant access only for the features you choose. Android settings and available permissions vary by device.

## What the app can access

- **Calls and notifications.** If you enable call history for summaries, the app can read phone numbers, cached caller names, call type, time and duration. It does not request access to the full address book. Notification access can expose message previews and other sensitive content from your apps.
- **Media and calendar.** Voice input uses the microphone. Camera features use the camera. Calendar and gallery features can read events and the photos or videos you allow. Older Android versions may offer broader storage access.
- **Devices and system controls.** Bluetooth and NFC support nearby device features. The eye-comfort overlay can appear over other apps. Do Not Disturb controls and the optional Shizuku integration involve separate system access.
- **Models and voice.** When you use cloud chat, speech or vision, the selected provider receives the request and the context included with it. Avoid private material when testing. Check the provider's retention policy before use.
- **Connectors.** Email, calendars, webhooks and remote devices may exchange content with configured services. Review recipients and drafts before sending. Disable automatic rules before connecting a real mailbox.

## How to limit access

Open **Android Settings → Apps → Sunaro Dev → Permissions** to review microphone, camera, calendar, call log, media and nearby device permissions. Also check notification access, display over other apps and Do Not Disturb access in Android's special access settings. Turning off Sunaro notifications alone does not revoke its ability to read notifications.

Sunaro Dev and Sunaro Test have separate app storage. To stop a test, disable its rule and revoke permissions. Revoke external account access with the provider as well. Clearing app storage removes local settings and history and cannot retract messages or delete copies held by other services.

Redact account names, messages, tokens, screenshots and logs from reports. Follow [SECURITY.md](SECURITY.md) for private disclosures.
