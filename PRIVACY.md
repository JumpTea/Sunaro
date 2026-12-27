# Privacy in Sunaro Dev

You can try a Nim checklist or write a note without connecting an account. Grant access only for the features you choose. Android settings and available permissions vary by device.

## What the app can access

- **Calls and notifications.** If you enable call history for summaries, the app can read phone numbers, cached caller names, call type, time and duration. It does not request access to the full address book. Notification access can expose message previews and other sensitive content from your apps.
- **Media and calendar.** Voice input uses the microphone. Camera features use the camera. Calendar and gallery features can read events and the photos or videos you allow. Older Android versions may offer broader storage access.
- **Devices and system controls.** Bluetooth and NFC support nearby device features. The eye-comfort overlay can appear over other apps. Do Not Disturb controls and the optional Shizuku integration involve separate system access.
- **Models and voice.** When you use cloud chat, speech or vision, the selected provider receives the request and the context included with it. Avoid private material when testing. Check the provider's retention policy before use.
- **Connectors.** Email, calendars, webhooks and remote devices may exchange content with configured services. Review recipients and drafts before sending. Disable automatic rules before connecting a real mailbox.

## Chat profiles and character cards

- **AI profiles.** Display names and portrait thumbnails are stored locally in encrypted app files. Changing them does not add them to the model prompt. A model mark comes from a bundled icon. Choosing a new model in the default profile keeps that profile’s history. Use **Add AI** in the Home title menu for a separate text chat, endpoint and API key.
- **Sharing.** Profiles start separate. Confirming a share keeps your handwritten preferences in sync across the named profiles. Copy and move are one-time operations. Leaving a group clears the note on that profile. Conversations, inferred memories, character cards and keys stay separate. A request to each provider can include the current note, the new message and relevant history. Added profiles keep up to 20 exchanges on the device and include up to six recent exchanges per request. Do not put passwords or API keys in these notes.
- **Character cards.** Import reads only the file you select. Review the description before accepting. Imported character notes, portraits and histories are stored separately by card. Using a card sends its character description, relevant conversation context and any saved preference to the chosen chat model. Temporary chats omit the saved preference. Voice and vision may use additional services you configure. Deleting a card removes its app data. It leaves the original file and any copies already sent to a provider untouched.
- **Smart home.** Nim can display the devices your connectors discover. Check the destination and action before confirming an operation. The manual eye-comfort overlay and smart-home Bluetooth access are independent of one another.

## How to limit access

Open **Android Settings → Apps → Sunaro Dev → Permissions** to review microphone, camera, calendar, call log, media and nearby device permissions. Also check notification access, display over other apps and Do Not Disturb access in Android's special access settings. Turning off Sunaro notifications alone does not revoke its ability to read notifications.

Sunaro Dev and Sunaro Test have separate app storage. To stop a test, disable its rule and revoke permissions. Revoke external account access with the provider as well. Clearing app storage removes local settings and history and cannot retract messages or delete copies held by other services.

Redact account names, messages, tokens, screenshots and logs from reports. Follow [SECURITY.md](SECURITY.md) for private disclosures.
