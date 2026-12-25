import { randomBytes } from "node:crypto";
import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { signIn } from "./auth.ts";
import { discover, probe, scope } from "./exchange.ts";

function deviceId() {
  const path = new URL("../.device-id", import.meta.url);
  try {
    writeFileSync(path, randomBytes(16).toString("hex"), { flag: "wx", mode: 0o600 });
  } catch (error) {
    if ((error as NodeJS.ErrnoException).code !== "EEXIST") throw error;
  }
  const id = readFileSync(path, "utf8").trim();
  if (!/^[a-f0-9]{32}$/.test(id)) throw new Error("Invalid local .device-id.");
  return id;
}

async function main() {
  const [mode = "discover", ...rest] = process.argv.slice(2);
  if (
    rest.length ||
    (mode !== "discover" && mode !== "options" && mode !== "policy" && mode !== "folders")
  ) {
    console.log("Usage: npm start -- [discover|options|policy|folders]");
    if (mode !== "--help") process.exitCode = 1;
    return;
  }
  if (mode === "discover") {
    const auth = await discover();
    console.log("KU ActiveSync advertised", auth);
    console.log("Discovery only. No account or token was used.");
    return;
  }
  const env = new URL("../.env", import.meta.url);
  if (existsSync(env)) process.loadEnvFile(env);
  const clientId = process.env.EPOST_CLIENT_ID ?? "";
  if (!/^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i.test(clientId)) {
    throw new Error(
      "Set EPOST_CLIENT_ID to the Application (client) ID of your Entra registration.",
    );
  }
  console.log(`Opening Microsoft sign-in for ${scope}`);
  if (mode !== "options") console.log("Exchange may add Epost as a separate mobile device.");
  const timeout = setTimeout(() => {
    console.error("Microsoft sign-in timed out.");
    process.exit(1);
  }, 300_000);
  const session = await signIn(clientId).finally(() => clearTimeout(timeout));
  console.log("Token received. Checking KU Exchange.");
  const result = await probe(mode, session, deviceId);
  if (result?.kind === "folders") {
    console.log(`Received ${result.total} folders, including ${result.mail} mail folders.`);
  } else if (result?.kind === "policy") {
    console.log("Exchange policy settings (numeric values only)", result.settings);
    console.log("Stopped without applying or acknowledging the policy.");
  } else if (result?.kind === "noPolicy") {
    console.log("Exchange reported no policy for this client.");
  }
  if (mode === "folders" && result?.kind !== "folders") process.exitCode = 2;
}

main().catch((error) => {
  console.error(error instanceof Error ? error.message : "The probe failed.");
  process.exitCode = 1;
});
