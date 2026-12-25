import { SaxesParser } from "saxes";

const endpoint = "https://ews.ku.dk/ews/exchange.asmx";
const soap = "http://schemas.xmlsoap.org/soap/envelope/";
const messages = "http://schemas.microsoft.com/exchange/services/2006/messages";
const types = "http://schemas.microsoft.com/exchange/services/2006/types";
type Operation = "GetFolder" | "CreateItem";
export type Account = { user: string; address: string; password: string };

function xmlText(value: string) {
  return value.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");
}

function envelope(body: string) {
  return `<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="${soap}" xmlns:m="${messages}" xmlns:t="${types}">
  <s:Header><t:RequestServerVersion Version="Exchange2013_SP1"/></s:Header>
  <s:Body>${body}</s:Body>
</s:Envelope>`;
}

// EWS can return HTTP 200 for a failed operation. Only report the status code,
// never the server's diagnostic text, folder identifiers or account information.
function checkResult(operation: Operation, xml: string) {
  const parser = new SaxesParser({ xmlns: true });
  let responses = 0;
  let success = false;
  let inResponse = false;
  let inCode = false;
  let code = "";
  let hasFolder = false;
  parser.on("doctype", () => {
    throw new Error();
  });
  parser.on("opentag", (tag) => {
    if (tag.uri === messages && tag.local === operation + "ResponseMessage") {
      responses++;
      inResponse = true;
      success = tag.attributes.ResponseClass?.value === "Success";
    }
    if (inResponse && tag.uri === messages && tag.local === "ResponseCode") inCode = true;
    if (inResponse && tag.uri === types && tag.local === "FolderId" && tag.attributes.Id?.value) {
      hasFolder = true;
    }
  });
  parser.on("text", (text) => {
    if (inCode) code += text;
  });
  parser.on("closetag", (tag) => {
    if (tag.uri === messages && tag.local === "ResponseCode") inCode = false;
    if (tag.uri === messages && tag.local === operation + "ResponseMessage") inResponse = false;
  });
  try {
    parser.write(xml).close();
  } catch {
    throw new Error(`Invalid XML in EWS ${operation} response.`);
  }
  if (
    responses !== 1 ||
    !success ||
    code !== "NoError" ||
    (operation === "GetFolder" && !hasFolder)
  ) {
    const reason = /^Error[A-Za-z0-9]{1,70}$/.test(code) ? code : "unexpected response";
    throw new Error(`EWS ${operation} failed (${reason}).`);
  }
}

export function ews(account: Account, transport = fetch) {
  async function call(operation: Operation, body: string) {
    const credentials = Buffer.from(account.user + ":" + account.password).toString("base64");
    const result = await transport(endpoint, {
      method: "POST",
      redirect: "manual",
      signal: AbortSignal.timeout(25_000),
      headers: {
        Authorization: "Basic " + credentials,
        "Content-Type": "text/xml; charset=utf-8",
        SOAPAction: `"${messages}/${operation}"`,
        "User-Agent": "Epost/0.1",
      },
      body: envelope(body),
    }).catch(() => {
      throw new Error(`EWS ${operation} connection failed.`);
    });
    if (result.status !== 200) throw new Error(`EWS ${operation} returned HTTP ${result.status}.`);
    const xml = await result.text().catch(() => {
      throw new Error("Incomplete EWS response.");
    });
    checkResult(operation, xml);
  }

  return {
    checkSentFolder: () =>
      call(
        "GetFolder",
        `
      <m:GetFolder>
        <m:FolderShape><t:BaseShape>IdOnly</t:BaseShape></m:FolderShape>
        <m:FolderIds><t:DistinguishedFolderId Id="sentitems"/></m:FolderIds>
      </m:GetFolder>`,
      ),
    sendToSelf: (subject: string) =>
      call(
        "CreateItem",
        `
      <m:CreateItem MessageDisposition="SendAndSaveCopy">
        <m:SavedItemFolderId><t:DistinguishedFolderId Id="sentitems"/></m:SavedItemFolderId>
        <m:Items><t:Message>
          <t:Subject>${xmlText(subject)}</t:Subject>
          <t:Body BodyType="Text">This message tests sending and receiving mail in Epost.</t:Body>
          <t:ToRecipients><t:Mailbox><t:EmailAddress>${xmlText(account.address)}</t:EmailAddress></t:Mailbox></t:ToRecipients>
        </t:Message></m:Items>
      </m:CreateItem>`,
      ),
  };
}
