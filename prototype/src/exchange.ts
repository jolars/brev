import { parseResponse, requestBody, userAgent, type Command } from "./wire.ts";

const endpoint = "https://mail.ku.dk/Microsoft-Server-ActiveSync";
const contentType = "application/vnd.ms-sync.wbxml";
export const scope = "https://mail.ku.dk/EAS.AccessAsUser.All";
export type Mode = "options" | "policy" | "folders";
export type Session = { accessToken: string; username: string };
type Transport = (url: URL, init: RequestInit) => Promise<Response>;

async function send(transport: Transport, url: URL, init: RequestInit) {
  try {
    return await transport(url, {
      ...init,
      redirect: "manual",
      signal: AbortSignal.timeout(20_000),
    });
  } catch {
    throw new Error("Cannot reach KU Exchange. Check connectivity and TLS.");
  }
}

function options(transport: Transport, authorization: string) {
  return send(transport, new URL(endpoint), {
    method: "OPTIONS",
    headers: { Authorization: authorization, "User-Agent": userAgent },
  });
}

export async function discover(transport: Transport = fetch) {
  // Exchange advertises modern auth in response to an empty bearer challenge.
  const response = await options(transport, "Bearer");
  const challenge = response.headers.get("www-authenticate") ?? "";
  const bearer = /(?:^|,)\s*Bearer\b/i.test(challenge);
  if (response.status !== 401 || !bearer) {
    throw new Error(`No expected bearer challenge from KU (HTTP ${response.status}).`);
  }
  return {
    bearer,
    basic: /(?:^|,)\s*Basic\b/i.test(challenge),
    entra: /authorization_uri="https:\/\/login\.(?:windows\.net|microsoftonline\.com)\//i.test(
      challenge,
    ),
  };
}

function checkHttp(response: Response, command: Command | "OPTIONS") {
  if (response.status === 200) return;
  const hint =
    response.status === 401
      ? "Check the Exchange resource and delegated permission."
      : response.status === 403
        ? "KU denied access to this app, account or device."
        : response.status >= 300 && response.status < 400
          ? "Refused to forward credentials."
          : "No request was retried.";
  throw new Error(`${command} returned HTTP ${response.status}. ${hint}`);
}

function list(header: string | null) {
  return (header ?? "")
    .split(",")
    .map((item) => item.trim())
    .filter((item) => /^[\w.]+$/.test(item));
}

export async function probe(
  mode: Mode,
  session: Session,
  getDeviceId: () => string,
  transport: Transport = fetch,
  log = console.log,
) {
  const authorization = `Bearer ${session.accessToken}`;
  const response = await options(transport, authorization);
  checkHttp(response, "OPTIONS");
  const versions = list(response.headers.get("ms-asprotocolversions"));
  const commands = list(response.headers.get("ms-asprotocolcommands"));
  if (!versions.length || !commands.length)
    throw new Error("Missing ActiveSync capability headers.");
  log(`ActiveSync versions: ${versions.join(", ")}`);
  log(`Commands: ${commands.join(", ")}`);
  if (mode === "options") return;
  if (!versions.includes("16.1")) throw new Error("This prototype requires ActiveSync 16.1.");
  if (!session.username) throw new Error("The sign-in did not return a username.");
  const deviceId = getDeviceId();

  async function post(command: Command) {
    if (!commands.includes(command)) throw new Error(`Exchange did not advertise ${command}.`);
    const url = new URL(endpoint);
    url.search = new URLSearchParams({
      Cmd: command,
      User: session.username,
      DeviceId: deviceId,
      DeviceType: "Epost",
    }).toString();
    const res = await send(transport, url, {
      method: "POST",
      headers: {
        Authorization: authorization,
        "User-Agent": userAgent,
        "Content-Type": contentType,
        "MS-ASProtocolVersion": "16.1",
        "X-MS-PolicyKey": "0",
      },
      body: requestBody(command),
    });
    if (command === "FolderSync" && res.status === 449) return { kind: "needsPolicy" } as const;
    checkHttp(res, command);
    if (res.headers.get("content-type")?.split(";")[0].trim().toLowerCase() !== contentType) {
      throw new Error(`Expected WBXML from ${command}.`);
    }
    return parseResponse(command, await res.bytes());
  }

  // A fresh device can try FolderSync with key zero. If Exchange requires
  // provisioning, download the requirements and stop before acknowledging them.
  if (mode === "folders") {
    const result = await post("FolderSync");
    if (result.kind !== "needsPolicy") return result;
    log("Exchange requires provisioning before folder sync.");
  }
  return post("Provision");
}
