# Test email access at KU

Use Node.js 24.2 or later on Linux. Run these commands from the repository root
to install dependencies, check types and run offline tests.

```sh
cd prototype
npm ci
npm run check
```

## IMAP and Exchange Web Services

This test uses the `math-ku` user and sender address from
`~/.config/msmtp/config` and reads the password from
`~/.agenix/agenix/ucph-password`. It connects directly to KU using IMAP LOGIN
over TLS on `exchange.ku.dk:993` and HTTP Basic over HTTPS on `ews.ku.dk`. It
requires password access to both services. DavMail can stay closed.

Run `npm run ku` for a read-only check. It opens Inbox and Sent Items over IMAP
and requests the Sent Items folder ID through Exchange Web Services.

**Running `npm run ku -- send-self` sends one real email** to the configured KU
sender address after both checks pass. Exchange saves a copy in Sent Items. The
test searches both folders for the unique subject without downloading message
bodies or changing read flags. It leaves both copies in place. If delivery is
uncertain, check the folders before running the command again.

## Exchange ActiveSync

Run `npm start` to send an empty bearer challenge to KU's ActiveSync endpoint. A
[401 response advertising
Bearer](https://learn.microsoft.com/en-us/exchange/clients/outlook-for-ios-and-android/use-hybrid-modern-auth#autodiscover-and-activesync)
is expected. Discovery uses no credentials.

### Register Epost

1. Open [App
   registrations](https://entra.microsoft.com/#view/Microsoft_AAD_RegisteredApps/ApplicationsListBlade)
   and select **New registration**. Name the app **Epost prototype**.

2. Choose **Accounts in this organizational directory only** if registering in
   KU's tenant. If you own a separate Entra tenant, use **Accounts in any
   organizational directory** so KU accounts can sign in. KU still controls
   consent and access.

3. Set the platform to **Mobile and desktop applications** and the redirect URI
   to `http://localhost`. The [Microsoft desktop
   client](https://learn.microsoft.com/en-us/entra/identity-platform/scenario-desktop-app-registration)
   chooses a free loopback port. No client secret is needed.

4. Save the **Application (client) ID** in `prototype/.env` as a single line.
   Replace the placeholder with your app's public ID.

   ```dotenv
   EPOST_CLIENT_ID=your-application-client-id
   ```

Epost requests the delegated [ActiveSync
permission](https://learn.microsoft.com/en-us/graph/permissions-reference#easaccessasuserall)
during sign-in. This permission grants broad mailbox access, including the
ability to send mail. The ActiveSync commands only check capabilities, request
policy settings and retrieve folder metadata.

The scope under test is `https://mail.ku.dk/EAS.AccessAsUser.All`. This assumes
KU has registered the [Exchange hostname as a service principal
name](https://learn.microsoft.com/en-us/microsoft-365/enterprise/configure-exchange-server-for-hybrid-modern-authentication).
The server's bearer challenge alone cannot confirm that Entra will grant this
scope to Epost.

### Run the signed-in checks

First run `npm start -- options` on a desktop with `xdg-open`. Complete KU
sign-in and MFA in your browser on the same computer. The CLI reports the
protocol versions and commands the server advertises. Each invocation starts a
new sign-in. Tokens stay in memory until the process exits.

The following commands can create a **separate mobile device entry** in KU
webmail. Epost saves a random identifier in `prototype/.device-id` and reuses it
on subsequent runs. Keep that file in place. The device type is `Epost`.

- `npm start -- policy` requests the [initial device
  policy](https://learn.microsoft.com/en-us/openspecs/exchange_server_protocols/ms-asprov/b33d521a-6b3b-4a96-a52f-f5bd9ae75819)
  and prints numeric settings. It never acknowledges a policy or acts on wipe
  requests.
- `npm start -- folders` requests the initial folder hierarchy with a zero
  policy key. It reports counts and discards names, IDs and sync keys. If
  Exchange requires provisioning, Epost retrieves the requirements and stops.
  Exit code 2 means folder sync was blocked pending provisioning.

If Entra denies sign-in, record the error code and the stage that failed.
`AADSTS53003` means [Conditional Access blocked this
sign-in](https://learn.microsoft.com/en-us/entra/identity/conditional-access/troubleshoot-conditional-access).
An HTTP 401 **after** token issuance means Exchange rejected the token. If KU
requires approval, contact KU IT with the app name and error code. Keep sign-in
URLs, tokens and device identifiers private.
