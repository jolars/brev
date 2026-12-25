import assert from "node:assert/strict";
import { test } from "node:test";
import { decode } from "wbxml";
import { activesync } from "wbxml/activesync";
import { discover, probe, type Mode } from "../src/exchange.ts";
import { signInError } from "../src/auth.ts";
import { requestBody } from "../src/wire.ts";

const session = { accessToken: "private-token", username: "test+eas@example.test" };
const id = "e".repeat(32);
const type = "application/vnd.ms-sync.wbxml";

function options(versions = "14.1, 16.0, 16.1", commands = "Provision,FolderSync,SendMail") {
  return new Response(null, {
    headers: {
      "MS-ASProtocolVersions": versions,
      "MS-ASProtocolCommands": commands,
    },
  });
}

// Wire fixtures use the published code pages independently of the request encoder.
function wbxml(hex: string) {
  return new Response(Buffer.from("03016a0000" + hex.replaceAll(" ", ""), "hex"), {
    headers: { "Content-Type": type },
  });
}

const policy = () =>
  wbxml(
    "0e 45 4b03310001 46 47 48 03" +
      Buffer.from("MS-EAS-Provisioning-WBXML").toString("hex") +
      "0001 4b03310001 490339390001 4a 4d 4e03310001 5403380001 0101010101",
  );

function run(mode: Mode, ...responses: Response[]) {
  const calls: { url: URL; init: RequestInit }[] = [];
  const output: string[] = [];
  const result = probe(
    mode,
    session,
    () => id,
    async (url, init) => {
      calls.push({ url, init });
      return responses.shift()!;
    },
    (line) => output.push(line),
  );
  return { calls, output, result };
}

test("discovery sends an empty challenge to KU without a user or device", async () => {
  const auth = await discover(async (url, init) => {
    assert.equal(url.href, "https://mail.ku.dk/Microsoft-Server-ActiveSync");
    assert.equal(init.method, "OPTIONS");
    assert.equal(new Headers(init.headers).get("Authorization"), "Bearer");
    return new Response(null, {
      status: 401,
      headers: {
        "WWW-Authenticate":
          'Bearer authorization_uri="https://login.windows.net/common/oauth2/authorize", Basic realm="mail.ku.dk"',
      },
    });
  });
  assert.deepEqual(auth, { bearer: true, basic: true, entra: true });
  await assert.rejects(
    discover(async () => new Response(null, { status: 401 })),
    /bearer challenge/,
  );
});

test("signed-in OPTIONS alone requires no device or provisioning", async () => {
  const { calls, output, result } = run("options", options());
  await result;
  assert.equal(calls.length, 1);
  assert.equal(calls[0].url.search, "");
  assert.equal(calls[0].init.method, "OPTIONS");
  assert.match(output.join(" "), /16.1.*FolderSync/);
});

test("folder sync sends a zero sync key and returns counts without folder names or keys", async () => {
  // SyncKey 99, one Inbox and one Calendar.
  const reply = wbxml(
    "07 56 4c03310001 520339390001 4e 5703320001 " +
      "4f 4703496e626f780001 4a03320001 01 4f 4a03380001 01 0101",
  );
  const { result, calls, output } = run("folders", options(), reply);
  assert.deepEqual(await result, { kind: "folders", total: 2, mail: 1 });
  assert.equal(calls.length, 2);
  const { url, init } = calls[1];
  assert.equal(url.origin, "https://mail.ku.dk");
  assert.deepEqual(Object.fromEntries(url.searchParams), {
    Cmd: "FolderSync",
    User: session.username,
    DeviceId: id,
    DeviceType: "Epost",
  });
  assert.equal(init.method, "POST");
  assert.equal(init.redirect, "manual");
  const headers = new Headers(init.headers);
  assert.equal(headers.get("authorization"), "Bearer " + session.accessToken);
  assert.equal(headers.get("ms-asprotocolversion"), "16.1");
  assert.equal(headers.get("x-ms-policykey"), "0");
  assert.deepEqual(init.body, Buffer.from("03016a00000756520330000101", "hex"));
  assert.doesNotMatch(output.join(" "), /private-token|example.test|Inbox|99/);
});

test("initial Provision supplies device information, never a policy acknowledgement", () => {
  const body = JSON.stringify(decode(requestBody("Provision"), activesync));
  assert.match(body, /DeviceInformation.*Model.*UserAgent.*MS-EAS-Provisioning-WBXML/);
  assert.doesNotMatch(body, /PolicyKey|Status|Wipe/);
});

test("HTTP 449 and ActiveSync 142 trigger policy inspection exactly once", async () => {
  for (const blocked of [new Response(null, { status: 449 }), wbxml("07 56 4c033134320001 01")]) {
    const { result, calls } = run("folders", options(), blocked, policy());
    assert.deepEqual(await result, {
      kind: "policy",
      settings: {
        DevicePasswordEnabled: "1",
        MinDevicePasswordLength: "8",
      },
    });
    assert.deepEqual(
      calls.map((c) => c.url.searchParams.get("Cmd")),
      [null, "FolderSync", "Provision"],
    );
    assert.equal(calls[2].url.searchParams.get("DeviceId"), id);
    assert.deepEqual(calls[2].init.body, requestBody("Provision"));
  }
});

test("policy status 2 is distinct from a policy or a sync success", async () => {
  const { result, calls } = run(
    "policy",
    options(),
    wbxml("0e 45 4b03310001 46 47 4b03320001 010101"),
  );
  assert.deepEqual(await result, { kind: "noPolicy" });
  assert.equal(calls.length, 2);
});

test("device wipe directives stop without a follow-up command", async () => {
  for (const tag of ["0c", "3b"]) {
    const { result, calls } = run("policy", options(), wbxml("0e 45 4b03310001 " + tag + " 01"));
    await assert.rejects(result, /wipe/);
    assert.equal(calls.length, 2);
  }
});

test("reject redirects, denied requests and unsupported capabilities before POST", async () => {
  for (const response of [
    new Response(null, { status: 302, headers: { Location: "https://example.test/" } }),
    new Response(null, { status: 401 }),
    new Response(null, { status: 403 }),
    new Response("<html>sign in</html>"),
    options("14.1"),
    options("16.1", "Provision"),
  ]) {
    const { result, calls } = run("folders", response);
    await assert.rejects(result, /HTTP|headers|16.1|FolderSync/);
    assert.equal(calls.length, 1);
    assert.equal(calls[0].init.redirect, "manual");
  }
});

test("reject invalid responses and service errors without exposing raw data", async () => {
  for (const response of [
    new Response("secret"),
    wbxml("07 56 4c033134300001 01"),
    policy(),
    wbxml("07 56"),
  ]) {
    const { result, calls } = run("folders", options(), response);
    await assert.rejects(result, (error) => !String(error).includes("secret"));
    assert.equal(calls.length, 2);
  }
});

test("sign-in errors preserve diagnostic codes but redact identity details", () => {
  assert.equal(
    signInError(new Error("AADSTS53003: private details")),
    "AADSTS53003. KU Conditional Access blocked this sign-in.",
  );
  assert.doesNotMatch(signInError(new Error("secret")), /secret/);
});
