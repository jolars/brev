import { readFileSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";
import { randomUUID } from "node:crypto";
import { setTimeout as wait } from "node:timers/promises";
import { ImapFlow } from "imapflow";
import { ews, type Account } from "./ews.ts";

export function parseAccount(config: string) {
  const block = config
    .split(/^account[ \t]+/m)
    .find((section) => section.split("\n")[0].trim() === "math-ku");
  const user = block?.match(/^user[ \t]+([a-z0-9._-]+@ku\.dk)[ \t]*$/im)?.[1];
  const address = block?.match(/^from[ \t]+([a-z0-9._+-]+@math\.ku\.dk)[ \t]*$/im)?.[1];
  if (!user || !address) throw new Error("Missing math-ku user or sender address in msmtp config.");
  return { user, address };
}

function loadAccount(): Account {
  const home = homedir();
  const identity = parseAccount(readFileSync(join(home, ".config/msmtp/config"), "utf8"));
  // Read only the configured agenix file. Never execute passwordeval or a shell.
  const password = readFileSync(join(home, ".agenix/agenix/ucph-password"), "utf8").replace(
    /\r?\n$/,
    "",
  );
  if (!password || /[\r\n\0]/.test(password)) throw new Error("Invalid KU password file.");
  return { ...identity, password };
}

async function imap<T>(operation: Promise<T>) {
  try {
    return await operation;
  } catch {
    throw new Error("IMAP operation failed. Check KU access, TLS and the account configuration.");
  }
}

interface Mailbox {
  mailboxOpen(name: string, options: { readOnly: true }): Promise<unknown>;
  search(query: { subject: string }, options: { uid: true }): Promise<number[] | false | undefined>;
}

export async function checkMail(
  client: Mailbox,
  exchange: ReturnType<typeof ews>,
  send = false,
  log = console.log,
) {
  const folders = ["INBOX", "Sent Items"];
  for (const folder of folders) {
    await imap(client.mailboxOpen(folder, { readOnly: true }));
  }
  log("IMAP opened Inbox and Sent Items read-only.");
  await exchange.checkSentFolder();
  log("EWS confirmed access to Sent Items.");
  if (!send) return;

  const subject = "Epost delivery test " + randomUUID();
  log(`Sending one message to the configured KU address. Subject: ${subject}`);
  try {
    await exchange.sendToSelf(subject);
  } catch (error) {
    log("Send was attempted. Check Sent Items before retrying.");
    throw error;
  }
  log("EWS accepted the message. Checking both folders over IMAP.");
  const pending = new Set(folders);
  for (const delay of [0, 2000, 5000, 10000, 15000]) {
    await wait(delay);
    for (const folder of pending) {
      await imap(client.mailboxOpen(folder, { readOnly: true }));
      const matches = await imap(client.search({ subject }, { uid: true }));
      if (!Array.isArray(matches)) throw new Error("IMAP search failed.");
      if (matches.length) {
        log(`IMAP found ${matches.length} matching message(s) in ${folder}.`);
        pending.delete(folder);
      }
    }
    if (!pending.size) return;
  }
  throw new Error(`Delivery still unconfirmed in ${[...pending].join(", ")}. No resend attempted.`);
}

async function main() {
  const args = process.argv.slice(2);
  if (args.length > 1 || (args.length && args[0] !== "send-self")) {
    throw new Error("Usage: npm run ku [-- send-self]");
  }
  const account = loadAccount();
  const client = new ImapFlow({
    host: "exchange.ku.dk",
    port: 993,
    secure: true,
    tls: { rejectUnauthorized: true },
    auth: { user: account.user, pass: account.password, loginMethod: "LOGIN" },
    logger: false,
    disableAutoIdle: true,
    connectionTimeout: 15_000,
    socketTimeout: 30_000,
  });
  client.on("error", () => client.close());
  try {
    await imap(client.connect());
    await checkMail(client, ews(account), args[0] === "send-self");
  } finally {
    if (client.usable) await client.logout().catch(() => client.close());
    else client.close();
  }
}

if (import.meta.main) {
  main().catch((error) => {
    console.error(error instanceof Error ? error.message : "The KU test failed.");
    process.exitCode = 1;
  });
}
