# Test Exchange ActiveSync at KU

Use Node.js 24 or later and a Linux desktop with `xdg-open`. Run these commands
from the repository root.

```sh
cd prototype
npm ci
npm run check
npm start
```

The tests use simulated responses and a local browser callback. The last command
sends an empty bearer challenge to KU's ActiveSync endpoint. A
[401 response advertising Bearer](https://learn.microsoft.com/en-us/exchange/clients/outlook-for-ios-and-android/use-hybrid-modern-auth#autodiscover-and-activesync)
is expected. Discovery uses no credentials.

## Register Epost

1. Open [App registrations](https://entra.microsoft.com/#view/Microsoft_AAD_RegisteredApps/ApplicationsListBlade)
   and select **New registration**. Name the app **Epost prototype**.
2. Choose **Accounts in this organizational directory only** if registering
   in KU's tenant. If you own a separate Entra tenant, use **Accounts in any
   organizational directory** so KU accounts can sign in. KU still controls
   consent and access.
3. Set the platform to **Mobile and desktop applications** and the redirect URI
   to `http://localhost`. The [Microsoft desktop client](https://learn.microsoft.com/en-us/entra/identity-platform/scenario-desktop-app-registration)
   chooses a free loopback port. No client secret is needed.
4. Save the **Application (client) ID** in `prototype/.env` as a single line.
   Replace the placeholder with your app's public ID.

   ```dotenv
   EPOST_CLIENT_ID=your-application-client-id
   ```

Epost requests the delegated [ActiveSync permission](https://learn.microsoft.com/en-us/graph/permissions-reference#easaccessasuserall)
during sign-in. This permission grants broad mailbox access, including the
ability to send mail. The prototype only checks capabilities, requests policy
settings and retrieves folder metadata. It never requests message contents,
sends mail, or syncs calendars or tasks.

The scope under test is `https://mail.ku.dk/EAS.AccessAsUser.All`. This assumes
KU has registered the [Exchange hostname as a service principal name](https://learn.microsoft.com/en-us/microsoft-365/enterprise/configure-exchange-server-for-hybrid-modern-authentication).
The server's bearer challenge alone cannot confirm that Entra will grant this
scope to Epost.

## Run the signed-in checks

First run `npm start -- options`. Complete KU sign-in and MFA in your browser
on the same computer. The CLI reports the protocol versions and commands the
server advertises. Each invocation starts a new sign-in. Tokens stay in memory
until the process exits.

The following commands can create a **separate mobile device entry** in KU
webmail. Epost saves a random identifier in `prototype/.device-id` and reuses
it on subsequent runs. Keep that file in place. The device type is `Epost`.

- `npm start -- policy` requests the [initial device policy](https://learn.microsoft.com/en-us/openspecs/exchange_server_protocols/ms-asprov/b33d521a-6b3b-4a96-a52f-f5bd9ae75819)
  and prints numeric settings. It never acknowledges a policy or acts on wipe requests.
- `npm start -- folders` requests the initial folder hierarchy with a zero
  policy key. It reports counts and discards names, IDs and sync keys.
  If Exchange requires provisioning, Epost retrieves the requirements and stops.
  Exit code 2 means folder sync was blocked pending provisioning.

If Entra denies sign-in, record the error code and the stage that failed.
`AADSTS53003` means [Conditional Access blocked this sign-in](https://learn.microsoft.com/en-us/entra/identity/conditional-access/troubleshoot-conditional-access).
An HTTP 401 **after** token issuance means Exchange rejected the token.
If KU requires approval, contact KU IT with the app name and error code.
Keep sign-in URLs, tokens and device identifiers private.
