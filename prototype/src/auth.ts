import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { PublicClientApplication, type INetworkModule } from "@azure/msal-node";
import { scope, type Session } from "./exchange.ts";

export function signInError(error: unknown) {
  // Raw OAuth errors can contain account information and request URLs.
  const code = error instanceof Error ? error.message.match(/AADSTS\d+/)?.[0] : undefined;
  const hints: Record<string, string> = {
    AADSTS53003: "KU Conditional Access blocked this sign-in.",
    AADSTS50011: "Register http://localhost as a mobile and desktop redirect.",
    AADSTS700016: "Check the Epost client ID and whether it is available to KU.",
    AADSTS500011: "KU Entra did not recognize the Exchange resource.",
    AADSTS65001: "This account needs consent for the delegated ActiveSync permission.",
    AADSTS65004: "Consent was declined.",
    AADSTS650053: "The requested ActiveSync scope is unavailable for this resource.",
    AADSTS70011: "Entra rejected the requested ActiveSync scope.",
  };
  return code
    ? `${code}. ${hints[code] ?? "Check the Entra sign-in details."}`
    : "Sign-in failed. Check the browser, app registration and KU access policy.";
}

async function openDesktopBrowser(url: string) {
  await promisify(execFile)("xdg-open", [url], { timeout: 15_000 });
}

export async function signIn(
  clientId: string,
  openBrowser = openDesktopBrowser,
  networkClient?: INetworkModule,
): Promise<Session> {
  const app = new PublicClientApplication({
    auth: { clientId, authority: "https://login.microsoftonline.com/ku.dk" },
    system: networkClient ? { networkClient } : {},
  });
  const result = await app
    .acquireTokenInteractive({
      scopes: [scope],
      openBrowser,
      successTemplate: "Epost received the response. Return to your terminal to check the result.",
      errorTemplate: "Epost sign-in failed. Return to your terminal.",
    })
    .catch((error) => {
      throw new Error(signInError(error));
    });
  if (!result.accessToken) throw new Error("Entra did not issue an access token.");
  return { accessToken: result.accessToken, username: result.account?.username ?? "" };
}
