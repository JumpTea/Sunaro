# Privacy in Sunaro Dev

You can try a Nim checklist or write a note without connecting an account. Grant access only for the features you choose. Android settings and available permissions vary by device.

## What the app can access

- **Calls and notifications.** If you enable call history for summaries, the app can read phone numbers, cached caller names, call type, time and duration. It does not request access to the full address book. Notification access can expose message previews and other sensitive content from your apps.
- **Media and calendar.** Voice input uses the microphone. Camera features use the camera. Calendar and gallery features can read events and the photos or videos you allow. Older Android versions may offer broader storage access.
- **Devices and system controls.** Bluetooth and NFC support nearby device features. With permission to display over other apps, the optional floating orb shows fixed shortcuts outside Sunaro when there is no call. During a call, Sunaro Live can show call status and controls instead. The overlay permission alone does not grant access to screen contents. Do Not Disturb controls and the optional Shizuku integration involve separate system access.
- **Models and voice.** When you use cloud chat, speech or vision, the selected provider receives the request and the context included with it. Avoid private material when testing. Check the provider's retention policy before use.
- **Connectors.** Email, calendars, webhooks and remote devices may exchange content with configured services. A direct request to send specific content to a unique recipient through an available account can submit once while the device is unlocked, including during a background call. Asking for wording alone does not send. A provider accepting a message does not guarantee delivery. Check sent items if the outcome is uncertain. Test with non-sensitive data.

## Sunaro Live in development builds

- **Realtime service.** Configuring Live stores a separate credential for the selected Alibaba Cloud Model Studio workspace and region. During a realtime call, unmuted microphone audio goes to both Qwen Omni and realtime speech recognition. A call can send sampled JPEG images from an enabled camera or shared screen. Spoken replies and captions come back from Omni. A detailed answer, a typed question or a requested visual extraction can send text and an image to another model in that workspace. Charges and retention depend on the provider.
- **Context.** The optional context setting adds language and style from your profile. In a regular Chat call it can include up to two recent eligible exchanges in the current conversation. Nim does not receive this Chat history through the call setting. Within a call the service can retain conversational context. A reconnect may include recent eligible turns from the call. Temporary Chat omits saved profile information and prior chat history. Private tool results and explicit cross-lookups use local speech playback. The microphone still transmits the words you say.
- **Screen sharing.** Android asks what to share each time you start a new capture. The choice can expose other apps, notifications or messages. Closing the controls leaves sharing active. Stop sharing, hang up, lock the device or revoke capture to end it. Saving a screenshot places an attachment in the current conversation. Shared screen frames are otherwise transient. Muting stops microphone input while camera or screen transmission can continue.
- **Background use.** A foreground service can keep audio running after you leave the app or remove its recent task. The camera closes when you leave. Locking pauses audio and ends capture. Unlocking can resume voice in the same call. Restart screen sharing or the camera manually. Android can end the service. Hang up to stop the call.
- **Conversation history.** Ordinary Chat can store final user speech, visible answers and interrupted text. Nim keeps a local call summary with eligible excerpts. With Home tracking authorized, Nim can follow a project from eligible Chat text or final transcripts, without a 30-day expiry. Removing one source leaves other valid sources in use. Stop following the project or remove all its sources to end tracking. Dismissing an opening suggestion only hides that suggestion.

## Chat profiles and character cards

- **AI profiles.** Display names and portrait thumbnails are stored locally in encrypted app files. Changing them does not add them to the model prompt. A model mark comes from a bundled icon. Choosing a new model in the default profile keeps that profile’s history. Use **Add AI** in the Home title menu for a separate text chat, endpoint and API key.
- **Sharing.** Profiles start separate. Confirming a share keeps your handwritten preferences in sync across the named profiles. Copy and move are one-time operations. Leaving a group clears the note on that profile. Conversations, inferred memories, character cards and keys stay separate. A request to each provider can include the current note, the new message and relevant history. Added profiles keep up to 20 exchanges on the device and include up to six recent exchanges per request. Do not put passwords or API keys in these notes.
- **Character cards.** Import reads only the file you select. Review the description before accepting. Imported character notes, portraits and histories are stored separately by card. Using a card sends its character description, relevant conversation context and any saved preference to the chosen chat model. Temporary chats omit the saved preference. Voice and vision may use additional services you configure. Deleting a card removes its app data. It leaves the original file and any copies already sent to a provider untouched.
- **Smart home.** Nim can display the devices your connectors discover. Check the destination and action before confirming an operation.

## How to limit access

Open **Android Settings → Apps → Sunaro Dev → Permissions** to review microphone, camera, calendar, call log, media and nearby device permissions. Also check notification access, display over other apps and Do Not Disturb access in Android's special access settings. Turning off Sunaro notifications alone does not revoke its ability to read notifications.

Sunaro Dev and Sunaro Test have separate app storage. To stop a test, disable its rule and revoke permissions. Revoke external account access with the provider as well. Clearing app storage removes local settings and history and cannot retract messages or delete copies held by other services.

Redact account names, messages, tokens, screenshots and logs from reports. Follow [SECURITY.md](SECURITY.md) for private disclosures.
