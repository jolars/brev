import assert from "node:assert/strict";
import { test } from "node:test";
import { ews } from "../src/ews.ts";
import { checkMail, parseAccount } from "../src/ku.ts";

const account = { user: "test@ku.dk", address: "self@math.ku.dk", password: "example" };
const silent = () => {};

function response(operation: string, code = "NoError") {
  return new Response(`<m:${operation}ResponseMessage
    xmlns:m="http://schemas.microsoft.com/exchange/services/2006/messages"
    xmlns:t="http://schemas.microsoft.com/exchange/services/2006/types"
    ResponseClass="${code === "NoError" ? "Success" : "Error"}">
    <m:MessageText>private details</m:MessageText>
    <m:ResponseCode>${code}</m:ResponseCode>
    ${operation === "GetFolder" ? '<t:FolderId Id="private"/>' : ""}
  </m:${operation}ResponseMessage>`);
}

function mailbox() {
  const opened: string[] = [];
  const subjects: string[] = [];
  return {
    opened,
    subjects,
    async mailboxOpen(folder: string, options: { readOnly: true }) {
      assert.deepEqual(options, { readOnly: true });
      opened.push(folder);
    },
    async search(query: { subject: string }) {
      subjects.push(query.subject);
      return [123];
    },
  };
}

test("KU uses only the math-ku login and sender, ignoring password commands", () => {
  const config = `account other
from other@math.ku.dk
user other@ku.dk
account math-ku
from self@math.ku.dk
passwordeval ignored
user test@ku.dk
account next
user next@ku.dk`;
  assert.deepEqual(parseAccount(config), { user: account.user, address: account.address });
  assert.throws(() => parseAccount(config.replace("self@math.ku.dk", "outside@example.test")));
  assert.throws(() => parseAccount(config.replace("user test@ku.dk", "")));
});

test("read-only mode opens both folders and requests only the Sent Items ID", async () => {
  const client = mailbox();
  const requests: string[] = [];
  const exchange = ews(account, async (url, init) => {
    assert.equal(url, "https://ews.ku.dk/ews/exchange.asmx");
    assert.equal(init?.redirect, "manual");
    assert.equal(init?.method, "POST");
    requests.push(String(init.body));
    return response("GetFolder");
  });
  await checkMail(client, exchange, undefined, silent);
  assert.deepEqual(client.opened, ["INBOX", "Sent Items"]);
  assert.deepEqual(client.subjects, []);
  assert.equal(requests.length, 1);
  assert.match(requests[0], /GetFolder[\s\S]*IdOnly[\s\S]*Id="sentitems"/);
  assert.doesNotMatch(requests[0], /CreateItem|example/);
});

test("one self-send is verified by searching for the unique subject in both folders", async () => {
  const client = mailbox();
  const sent: string[] = [];
  const exchange = ews(account, async (_, init) => {
    const body = String(init?.body);
    if (body.includes("<m:GetFolder>")) return response("GetFolder");
    sent.push(body);
    return response("CreateItem");
  });
  await checkMail(client, exchange, true, silent);
  assert.equal(sent.length, 1);
  assert.match(sent[0], /MessageDisposition="SendAndSaveCopy"/);
  assert.match(sent[0], /Id="sentitems"/);
  assert.deepEqual(sent[0].match(/<t:EmailAddress>.*?<\/t:EmailAddress>/g), [
    "<t:EmailAddress>self@math.ku.dk</t:EmailAddress>",
  ]);
  assert.deepEqual(client.opened, ["INBOX", "Sent Items", "INBOX", "Sent Items"]);
  assert.equal(client.subjects.length, 2);
  assert.equal(client.subjects[0], client.subjects[1]);
  assert.match(client.subjects[0], /^Epost delivery test [a-f0-9-]{36}$/);
  assert.ok(sent[0].includes("<t:Subject>" + client.subjects[0] + "</t:Subject>"));
});

test("a redirect, SOAP error or invalid response stops before sending", async () => {
  for (const reply of [
    new Response(null, { status: 302, headers: { Location: "https://example.test/" } }),
    response("GetFolder", "ErrorAccessDenied"),
    response("CreateItem"),
    new Response("<broken>private details"),
  ]) {
    let calls = 0;
    const exchange = ews(account, async () => {
      calls++;
      return reply;
    });
    await assert.rejects(
      checkMail(mailbox(), exchange, true, silent),
      (error) => !String(error).includes("private details"),
    );
    assert.equal(calls, 1);
  }
});

test("a lost send response never causes a second send", async () => {
  let calls = 0;
  const exchange = ews(account, async () => {
    if (++calls === 1) return response("GetFolder");
    throw new Error("private details");
  });
  await assert.rejects(
    checkMail(mailbox(), exchange, true, silent),
    /EWS CreateItem connection failed/,
  );
  assert.equal(calls, 2);
});
