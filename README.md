# Brev for Android

Brev is a small email app for Android 9 and later. Read mail across accounts or
switch to a single mailbox. Open a message to mark it read, reply, mark it
unread, or archive it. Compose a message from any connected address.

To open email links in Brev, tap an email address in a browser and choose
**Brev**, then **Always** if Android offers it. If another app opens
automatically, clear its defaults under **Settings** → **Apps** → the app's name
→ **Open by default**. Review the recipients, subject, and body before tapping
**Send**.

Open **Mailboxes** from the top left and expand an account to see its folders.
Choose **All accounts** to return to the combined view. Brev loads additional
IMAP folders when you open them and saves the pages you browse for offline use.

To choose folders for drafts, archives, sent mail, spam, and trash, open
**Settings → Accounts** and tap **Special folders** under the address. Choose a
folder for each role or keep **Automatic** to use the folder Brev detects. Tap
**Save** to apply your choices. Changing a mapping leaves existing messages on
the server in place. Inbox stays fixed.

For Fastmail and Posteo, Brev saves outgoing copies in the selected Sent folder.
Gmail, Outlook, and KU save their own copies. For those accounts, the Sent
setting tells Brev where to find them.

Brev keeps recent mail and previews ready for Inbox, Archive, Sent, Spam, and
Trash. Each folder remembers your scroll position separately for each account
and the combined view. Pull down to refresh.

Search checks the sender, subject, and account of saved messages in **Inbox**
and **Archive** together. It respects the account you selected. Tap a folder
button to search just that folder. Tap it again to return to Inbox and Archive,
or clear the search to return to the folder you were browsing.

Use `from:` for a sender's name or email address, `subject:` for the subject,
and `is:unread` for unread mail. Combine filters to require every condition. For
example, `from:ada subject:"team meeting" is:unread` finds unread messages from
Ada with “team meeting” in the subject.

Turn on **Fuzzy search** in **Settings** to allow one typo in search terms of
four or more characters. For example, `subject:meeitng` matches “meeting”.
Quoted filter values still require an exact phrase. Fuzzy search is off by
default.

**Conversation view** groups replies within each account using the messages'
reply headers. Open a conversation to read it newest first, including synced
replies from Sent. The newest message and unread messages open expanded. Tap a
sender to expand or collapse a message. To list messages individually, turn off
**Conversation view** in **Settings**.

Each row shows the sender and date, a one-line subject, and a preview of the
latest message if its body is saved on your phone. Unread mail has a dot to the
left of the date. The sender, date, and subject are also bold.

Long-press a row or tap a sender's circle to select a message or conversation.
Tap more rows to add or remove them from the selection. Use **Archive** or
**Delete** in the top bar, or open the three-dot menu to mark messages read or
unread or move them to a folder. If you select mail from several accounts, Brev
shows folders they have in common and keeps each message in its own account.
**Undo** reverses the action across accounts. Tap **×** or press Back to clear
the selection.

Swiping a conversation or using the reader's top toolbar moves all its messages
in the current folder. One **Undo** restores them together. To move or reply to
one message, open the three-dot menu beside its sender.

Brev displays HTML when available. Open the three-dot menu in the top right of a
message and choose **Plain text** or **Show HTML** to switch versions. In dark
mode, choose **Original colors** to see the sender’s colors or **Use dark
colors** to switch back. Brev blocks remote images by default. **Show images**
allows HTTPS images until you close the message.

To load images automatically, choose **Always show images from this sender** in
the three-dot menu. This applies only to that sender address in the receiving
account on this device. Choose **Block images from this sender** to revoke
access, or review and remove addresses in **Settings** under **Trusted
senders**. Loading images can reveal when you open mail. Sender addresses can be
spoofed. Brev disables scripts and forms and opens web links in your browser.

Swipe left on a message to move it to Trash or right to archive it. You can
archive messages from Inbox and Trash. To change either gesture or turn it off,
open **Settings** and select **Swipe gestures**. Your choices apply to all
accounts.

The message disappears immediately. Tap **Undo** at the bottom of the screen
within five seconds to restore it. Moving another message ends the previous undo
window. Brev saves pending moves on your phone and retries when the network
returns, even if automatic fetching is off. The destination folder shows the
message after it syncs. If the server rejects a move, the message reappears in
its original folder.

## Send delay

Brev waits 10 seconds after you tap **Send**. Tap **Undo** or press Back to keep
editing, or tap **Send now** to skip the wait. Change the delay or turn it off
in **Settings → Send delay**. This applies to email across all accounts.
Calendar responses go out immediately.

## Drafts

Brev saves an encrypted copy on your phone about a second after you pause
typing. It syncs the message to the sending account's Drafts folder after a
10-second pause and at least once a minute while you keep typing. Press Back or
tap **Close** to save and leave the composer. Leaving Brev also starts a sync.
Opening a reply or forward and closing it without editing skips autosave.

Open **Mailboxes → Drafts** to resume a message. Expand an account and choose
**Drafts** to see just that account's drafts. Tap the refresh icon to check for
changes from another mail app or retry a pending upload.

Brev edits messages as plain text. If a draft includes Bcc recipients, use your
other mail app to edit it.

**Saved on this device** means you can keep writing offline. Brev retries when
the network returns. Wait for **Saved to Drafts** before switching devices. If
you edit the same message on two devices, check both copies before sending. Brev
keeps both when it detects a conflict.

Tap **Discard** and confirm to remove a draft. Brev also removes it after
sending. If you cancel the send or delivery fails, you can keep editing.

## Reply and forward

Use the floating buttons at the bottom of a message to reply, reply to all, or
forward. **Reply all** fills in the original reply address and the visible
**To** and **Cc** recipients, excluding your connected addresses. Review or edit
the lists before sending. Separate addresses with commas.

Forwarding includes the original text and regular attachments. Remove any files
you don't want to send. Brev downloads the remaining files when it syncs the
draft or sends the message.

## Choose a recipient

Tap **To** to see recent correspondents from the sending account. Select
**Enable contact suggestions** to search your Android address book as you type a
name or email address. This includes Google and DAVx⁵ contacts synced to the
phone. Brev reads suggestions locally and does not copy your address book.

You can also tap the address book icon to pick one email address without
granting Brev access to all your contacts, or type the address yourself.

## Automatic fetching

Open **Settings** and select **Automatic fetching**. Choose a default interval
of 15, 30, or 60 minutes, or leave it on **Manual**. Each account follows the
default unless you choose a different interval for it. Select **Use default** to
remove an override.

Brev checks scheduled accounts when a network is available. Android may delay
checks to save battery.

## Local mail

Brev saves encrypted headers for all messages in Inbox, Archive, Sent, Spam, and
Trash, including accounts set to **Manual**. The first download runs in the
background. Open Brev or pull down to resume an interrupted download.

Under **Settings**, open **Local mail** to choose how much message content to
keep on the phone. The default is **90 days**. Choose **30 days**, **One year**,
or **All mail** to change it. Choose **On demand** to download the body only
when you open a message and discard it afterward. Each account can use its own
setting or follow the default.

Brev downloads plain text and HTML separately from attachments and encrypts both
versions on the phone. Shortening the retention period removes older bodies from
the phone and leaves server mail unchanged. Removing an account clears its local
mail.

## Attachments

A paperclip marks messages with attachments. Open the message to see file names,
types, and transfer sizes. Choose **Open** to view a file in another app,
**Save** to choose a destination, or **Share** to send it to another app. Brev
downloads the file when you choose an action. Opening and sharing use temporary
files in the app's private cache.

Choose **Show embedded images** to download images included in an HTML message.
This does not change your remote image preferences.

Tap the paperclip while writing a new message or reply to select one or more
files. Tap the cross beside a file to remove it. You can also share files to
Brev from another app. Review the draft and tap **Send** when ready.

## Calendar invitations

Brev reads the first calendar part up to 512 KiB when it downloads a message
body. It keeps the event details with the encrypted body so you can see the
invitation offline. Brev discards the original calendar file after reading it.
With **On demand**, Brev loads the details each time you open the message. Brev
displays events in your local time.

For a one-time invitation addressed to your account, choose **Accept**,
**Maybe**, or **Decline** and confirm the email to the organizer. Replying does
not change your calendar.

Choose **Save to calendar** to grant calendar access and select a writable
Android calendar. Check whether your calendar already contains the event before
adding it. Brev can update or remove events it added on this device when you
open an update or cancellation and confirm the change. For recurring events,
multiple events in one file, or unsupported time zones, open the attachment in a
calendar app.

## Add an account

Choose a provider on first launch. To add another, open **Settings**, select
**Accounts**, and tap **Add account**. Enter each account on the phone. Brev
encrypts sign-in details with a key in Android Keystore and connects directly to
the provider.

  | Provider                 | Sign-in                                                                                                   |
  | ------------------------ | --------------------------------------------------------------------------------------------------------- |
  | University of Copenhagen | Enter your sending address, your separate KU login ending in `@ku.dk`, and your KU password.              |
  | Fastmail                 | Create an app password with mail access. Fill in the login field if it differs from your sending address. |
  | Posteo                   | Use your email address and mailbox password.                                                              |
  | Gmail                    | Use a Google app password without spaces. Your account must allow app passwords.                          |
  | Outlook.com              | Enter your address and a Microsoft application ID, then sign in through the browser.                      |

KU mail uses IMAP over TLS at `exchange.ku.dk` and Exchange Web Services over
HTTPS at `ews.ku.dk`. It works without DavMail and depends on KU continuing to
allow password access to both services. The other providers use IMAP and SMTP.
Gmail's Archive view opens All Mail.

For personal Outlook.com accounts, use a public Microsoft app registration that
accepts personal accounts. Under **Authentication → Mobile and desktop
applications**, register the custom redirect URI for each build you use.

- Debug – `co.jolars.brev.debug://auth/oauth2redirect`
- Personal and release – `co.jolars.brev://auth/oauth2redirect`

Brev requests delegated `IMAP.AccessAsUser.All`, `SMTP.Send`, and
`offline_access` permissions. Enable IMAP in Outlook.com.

## Current limits

You can attach up to 32 files totaling 20 MiB. Your provider may set a lower
limit. Incoming messages have no total size limit. Brev reads each text part up
to 8 MiB and downloads individual attachments up to 32 MiB in their encoded
form. Embedded images can total 8 MiB per message. Brev has no notifications.
Archiving and deleting require IMAP MOVE and an existing destination folder.

## Install and update

If you installed Epost or Brev 0.3.1 or earlier, Android installs the new
package (`co.jolars.brev`) alongside the old one (`co.jolars.epost`). Add your
accounts again and verify that you can read mail before removing the old app.
For Outlook.com, add the new redirect URI above to your existing registration.

Download the signed APK from [GitHub
Releases](https://github.com/jolars/brev/releases/latest). To receive updates
through [Obtainium](https://obtainium.imranr.dev/), add
`https://github.com/jolars/brev` as a GitHub source and install the first
release through Obtainium. For a private repository, use a fine-grained token
limited to this repository with read access to Contents. Enable background
checks and silent installs in Obtainium. Android may still ask you to confirm an
update.

The debug app can stay installed alongside the release. Add your accounts once
in the release app. A locally signed personal build uses the same package name
as the release and a different key. Uninstalling that build removes its local
accounts and drafts.

## Build locally

On x86-64 Linux, use Nix and devenv. The project environment enables the
[Android SDK license](https://developer.android.com/studio/terms) and provides
Rust 1.100.1, JDK 21, the Android 36 SDK, and NDK r28c.

```sh
devenv shell -- ./gradlew :app:assemblePersonal
```

Open `app/build/outputs/apk/personal/app-personal.apk` on an ARM64 or x86-64
Android device. With one device connected and USB debugging enabled, you can
also install it with ADB.

```sh
devenv shell -- adb install -r app/build/outputs/apk/personal/app-personal.apk
```

The personal build disables debugging and uses this computer's Android debug
signing key. For development alongside the signed app, use
`devenv shell -- ./gradlew :app:installDebug`.

The [desktop prototype](prototype/) contains separate TypeScript checks for KU
mail protocols. See [AGENTS.md](AGENTS.md) for development checks.

## License

[MIT](LICENSE)
