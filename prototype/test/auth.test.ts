import assert from "node:assert/strict";
import { test } from "node:test";
import type { INetworkModule } from "@azure/msal-node";
import { signIn } from "../src/auth.ts";

const host = "login.microsoftonline.com";
const tenant = "https://" + host + "/ku.dk";
const offline: INetworkModule = {
  async sendGetRequestAsync<T>(url: string) {
    const body = url.includes("/discovery/instance")
      ? {
          tenant_discovery_endpoint: tenant + "/v2.0/.well-known/openid-configuration",
          metadata: [{ preferred_network: host, preferred_cache: host, aliases: [host] }],
        }
      : {
          authorization_endpoint: tenant + "/oauth2/v2.0/authorize",
          token_endpoint: tenant + "/oauth2/v2.0/token",
          issuer: tenant + "/v2.0",
          jwks_uri: tenant + "/discovery/v2.0/keys",
        };
    return { status: 200, headers: {}, body: body as T };
  },
  async sendPostRequestAsync() {
    throw new Error("Unexpected token exchange");
  },
};

test("MSAL uses PKCE and handles a denied browser callback on loopback", async () => {
  const clientId = "00000000-0000-0000-0000-000000000000";
  let callbackStatus = 0;
  const browser = async (url: string) => {
    const auth = new URL(url);
    const params = auth.searchParams;
    assert.equal(auth.host, host);
    assert.equal(params.get("client_id"), clientId);
    assert.equal(params.get("code_challenge_method"), "S256");
    assert.ok(params.get("code_challenge"));
    assert.deepEqual(
      params
        .get("scope")
        ?.split(" ")
        .filter((s) => s.startsWith("https:")),
      ["https://mail.ku.dk/EAS.AccessAsUser.All"],
    );
    const redirect = new URL(params.get("redirect_uri")!);
    assert.equal(redirect.hostname, "localhost");
    redirect.hostname = "127.0.0.1";
    const reply = await fetch(redirect, {
      method: "POST",
      body: new URLSearchParams({
        state: params.get("state")!,
        error: "access_denied",
        error_description: "AADSTS53003: private details",
      }),
    });
    callbackStatus = reply.status;
  };
  await assert.rejects(signIn(clientId, browser, offline), {
    message: "AADSTS53003. KU Conditional Access blocked this sign-in.",
  });
  assert.equal(callbackStatus, 200);
});
