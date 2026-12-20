# Privacy in Sunaro Dev

Start with a Nim checklist or a note without connecting an account. Grant permissions only for features you want to use. Android Settings → Apps → Sunaro Dev → Permissions controls camera, microphone, contacts and calendar access. Notification access is managed separately under special app access.

- **Models and voice.** When you use cloud chat, speech or vision, the selected provider receives the request and the context included with it. Avoid private material when testing. Check the provider's retention policy before use.
- **Connectors.** Email, calendars, webhooks and remote devices may exchange content with configured services. Review recipients and drafts before sending. Disable automatic rules before connecting a real mailbox.
- **Device data.** Sunaro Dev and Sunaro Test have separate app storage. To stop a test, disable its rule and revoke permissions. Revoke external account access with the provider as well. Clearing app storage removes local settings and history and cannot retract messages or delete copies held by other services.
- **Reports.** Redact account names, messages, tokens, screenshots and logs. Follow [SECURITY.md](SECURITY.md) for private disclosures.
