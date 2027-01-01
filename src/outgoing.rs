use crate::{Account, Provider, Result, incoming};
use base64::{Engine, engine::general_purpose::STANDARD};
use lettre::{
    Message, SmtpTransport, Transport,
    message::{Attachment, Mailbox, MultiPart, SinglePart, header::ContentType},
    transport::smtp::authentication::{Credentials, Mechanism},
};
use serde_json::{Value, json};
use std::time::Duration;

const UNCERTAIN: &str = "Send not confirmed. Check Sent before retrying.";

#[derive(serde::Deserialize)]
pub(super) struct Upload {
    name: String,
    mime: String,
    path: String,
}

#[derive(Default, serde::Deserialize)]
pub(super) struct Thread {
    parent: Option<String>,
    #[serde(default)]
    references: Vec<String>,
}

fn valid_id(id: &str) -> bool {
    !id.is_empty()
        && id.is_ascii()
        && !id.contains(['<', '>'])
        && !id.chars().any(|c| c.is_control() || c.is_whitespace())
}

fn message(
    from: &str,
    recipients: (&str, &str),
    subject: &str,
    body: String,
    thread: Thread,
    files: Vec<Upload>,
    calendar: Option<String>,
) -> Result<Message> {
    let (to, cc) = recipients;
    if cc.contains(['\n', '\r'])
        || to.contains(['\n', '\r'])
        || subject.contains(['\n', '\r'])
        || (body.trim().is_empty() && files.is_empty())
    {
        return Err("Check the recipient, subject and message.");
    }
    let mut builder = Message::builder()
        .from(
            from.parse::<Mailbox>()
                .map_err(|_| "Check your email address.")?,
        )
        .message_id(None)
        .subject(subject);
    let mut seen = std::collections::HashSet::new();
    for (field, copy) in [(to, false), (cc, true)] {
        if copy && field.trim().is_empty() {
            continue;
        }
        for value in field.split(',') {
            let recipient = value
                .trim()
                .parse::<Mailbox>()
                .map_err(|_| "Check the recipient addresses.")?;
            if seen.insert(recipient.email.to_string().to_lowercase()) {
                builder = if copy {
                    builder.cc(recipient)
                } else {
                    builder.to(recipient)
                };
            }
        }
    }
    finish(builder, body, thread, files, calendar)
}

#[derive(serde::Deserialize)]
pub(super) struct Draft {
    pub revision: String,
    to: String,
    #[serde(default)]
    cc: String,
    subject: String,
    body: String,
    #[serde(flatten)]
    thread: Thread,
    #[serde(default)]
    files: Vec<Upload>,
}

// Keep the proof of the exact MIME bytes in the local journal. A Message-ID
// alone can survive edits in another application, even on a different UID.
pub(super) fn draft_digest(wire: &[u8]) -> String {
    STANDARD.encode(ring::digest::digest(&ring::digest::SHA256, wire).as_ref())
}

impl Draft {
    pub fn format(self, address: &str) -> Result<Vec<u8>> {
        use lettre::message::{
            Mailboxes,
            header::{Cc, HeaderName, HeaderValue, To},
        };
        if [&self.to, &self.cc, &self.subject]
            .iter()
            .any(|field| field.contains(['\n', '\r', '\0']))
        {
            return Err("Check the draft headers.");
        }
        let from = address
            .parse::<Mailbox>()
            .map_err(|_| "Check your email address.")?;
        // Drafts have no SMTP envelope and can have incomplete recipient fields.
        let envelope = lettre::address::Envelope::new(None, vec![from.email.clone()])
            .map_err(|_| "Check your email address.")?;
        let mut builder = Message::builder()
            .from(from)
            .envelope(envelope)
            .message_id(Some(format!("<{}@draft.brev>", self.revision)))
            .subject(self.subject);
        for (field, name) in [(self.to, "To"), (self.cc, "Cc")] {
            if field.trim().is_empty() {
                continue;
            }
            builder = match field.parse::<Mailboxes>() {
                Ok(list) if name == "To" => builder.header(To::from(list)),
                Ok(list) => builder.header(Cc::from(list)),
                Err(_) => builder.raw_header(HeaderValue::new(
                    HeaderName::new_from_ascii_str(name),
                    field,
                )),
            };
        }
        Ok(finish(builder, self.body, self.thread, self.files, None)?.formatted())
    }
}

fn finish(
    mut builder: lettre::message::MessageBuilder,
    body: String,
    thread: Thread,
    files: Vec<Upload>,
    calendar: Option<String>,
) -> Result<Message> {
    if let Some(id) = thread.parent.filter(|id| valid_id(id)) {
        let mut unique = std::collections::HashSet::new();
        let chain = thread
            .references
            .iter()
            .filter(|item| valid_id(item) && **item != id && unique.insert(*item))
            .chain(std::iter::once(&id))
            .map(|item| format!("<{item}>"))
            .collect::<Vec<_>>()
            .join(" ");
        builder = builder.in_reply_to(format!("<{id}>")).references(chain);
    }
    if let Some(reply) = calendar {
        let mime = ContentType::parse("text/calendar; charset=utf-8; method=REPLY").unwrap();
        return builder
            .multipart(
                MultiPart::alternative()
                    .singlepart(SinglePart::plain(body))
                    .singlepart(SinglePart::builder().header(mime).body(reply)),
            )
            .map_err(|_| "Could not compose the invitation response.");
    }
    if !files.is_empty() {
        let mut mixed = MultiPart::mixed().singlepart(SinglePart::plain(body));
        let mut remaining = 20 * 1024 * 1024;
        for file in files {
            if file.name.is_empty()
                || file.name.chars().any(char::is_control)
                || file.mime.chars().any(char::is_control)
            {
                return Err("Invalid attachment details.");
            }
            let bytes = std::fs::read(file.path).map_err(|_| "Cannot read attachment.")?;
            if bytes.len() > remaining {
                return Err("Attachments exceed 20 MiB.");
            }
            remaining -= bytes.len();
            let mime = ContentType::parse(&file.mime)
                .unwrap_or_else(|_| ContentType::parse("application/octet-stream").unwrap());
            mixed = mixed.singlepart(Attachment::new(file.name).body(bytes, mime));
        }
        return builder
            .multipart(mixed)
            .map_err(|_| "Could not compose the message.");
    }
    builder
        .header(ContentType::TEXT_PLAIN)
        .body(body)
        .map_err(|_| "Could not compose the message.")
}

fn soap(body: &str) -> String {
    format!(
        r#"<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"
      xmlns:m="http://schemas.microsoft.com/exchange/services/2006/messages"
      xmlns:t="http://schemas.microsoft.com/exchange/services/2006/types">
      <s:Header><t:RequestServerVersion Version="Exchange2013_SP1"/></s:Header>
      <s:Body>{body}</s:Body></s:Envelope>"#
    )
}

fn envelope(mime: &[u8]) -> String {
    let encoded = STANDARD.encode(mime);
    soap(&format!(
        r#"<m:CreateItem MessageDisposition="SendAndSaveCopy">
      <m:SavedItemFolderId><t:DistinguishedFolderId Id="sentitems"/></m:SavedItemFolderId>
      <m:Items><t:Message><t:MimeContent>{encoded}</t:MimeContent></t:Message></m:Items>
      </m:CreateItem>"#
    ))
}

const NS: &str = "http://schemas.microsoft.com/exchange/services/2006/messages";

fn accepted(xml: &str, operation: &str) -> bool {
    let Ok(doc) = roxmltree::Document::parse(xml) else {
        return false;
    };
    let tag = format!("{operation}ResponseMessage");
    let mut responses = doc
        .descendants()
        .filter(|n| n.has_tag_name((NS, tag.as_str())));
    responses.next().is_some_and(|node| {
        node.attribute("ResponseClass") == Some("Success")
            && node
                .children()
                .any(|n| n.has_tag_name((NS, "ResponseCode")) && n.text() == Some("NoError"))
    }) && responses.next().is_none()
}

fn ews(account: &Account, operation: &str, request: &str) -> Result<()> {
    let auth = STANDARD.encode(format!("{}:{}", account.login, account.secret));
    let response = ureq::AgentBuilder::new()
        .redirects(0)
        .timeout(Duration::from_secs(30))
        .build()
        .post("https://ews.ku.dk/ews/exchange.asmx")
        .set("Authorization", &format!("Basic {auth}"))
        .set("Content-Type", "text/xml; charset=utf-8")
        .set("SOAPAction", &format!("\"{NS}/{operation}\""))
        .set("User-Agent", concat!("Brev/", env!("CARGO_PKG_VERSION")))
        .send_string(request)
        .map_err(|error| match error {
            ureq::Error::Status(401 | 403, _) => "KU denied access to Exchange Web Services.",
            _ => UNCERTAIN,
        })?;
    if response.status() != 200
        || !accepted(&response.into_string().map_err(|_| UNCERTAIN)?, operation)
    {
        return Err(UNCERTAIN);
    }
    Ok(())
}

#[cfg(test)]
pub(super) fn check_sent_folder(account: &Account) -> Result<()> {
    let request = soap(
        r#"<m:GetFolder>
        <m:FolderShape><t:BaseShape>IdOnly</t:BaseShape></m:FolderShape>
        <m:FolderIds><t:DistinguishedFolderId Id="sentitems"/></m:FolderIds>
        </m:GetFolder>"#,
    );
    ews(account, "GetFolder", &request).map_err(|_| "Could not read the EWS Sent Items folder.")
}

pub(super) fn send(
    account: &Account,
    recipients: (&str, &str),
    subject: &str,
    body: String,
    thread: Thread,
    files: Vec<Upload>,
    calendar: Option<String>,
) -> Result<Value> {
    let msg = message(
        &account.address,
        recipients,
        subject,
        body,
        thread,
        files,
        calendar,
    )?;
    let sent = json!({"messageId": msg.headers().get_raw("Message-ID").unwrap_or_default().trim_matches(['<', '>'])});
    let smtp = match account.provider {
        Provider::Ku => {
            ews(account, "CreateItem", &envelope(&msg.formatted()))?;
            return Ok(sent);
        }
        Provider::Fastmail => SmtpTransport::relay("smtp.fastmail.com"),
        Provider::Posteo => SmtpTransport::relay("posteo.de"),
        Provider::Gmail => SmtpTransport::relay("smtp.gmail.com"),
        Provider::Outlook => SmtpTransport::starttls_relay("smtp-mail.outlook.com")
            .map(|s| s.authentication(vec![Mechanism::Xoauth2])),
    }
    .map_err(|_| "Could not set up secure submission.")?;
    let transport = smtp
        .credentials(Credentials::new(
            account.login.clone(),
            account.secret.clone(),
        ))
        .timeout(Some(Duration::from_secs(30)))
        .build();
    transport.send(&msg).map_err(|_| UNCERTAIN)?;
    if matches!(account.provider, Provider::Fastmail | Provider::Posteo)
        && incoming::save_sent(account, &msg.formatted()).is_err()
    {
        return Ok(json!({"warning":"Sent, but saving a copy failed."}));
    }
    Ok(sent)
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn android_send_preserves_thread_headers() {
        let request: super::super::Request = serde_json::from_value(json!({
            "account": {"provider":"fastmail","address":"a@example.org","login":"a","secret":"test"},
            "op":"send","to":"b@example.org","subject":"Re: Test","body":"Hi",
            "parent":"b@example.org","references":["a@example.org"]
        })).unwrap();
        let super::super::Action::Send { thread, .. } = request.action else {
            panic!()
        };
        assert_eq!(thread.parent.as_deref(), Some("b@example.org"));
        assert_eq!(thread.references, ["a@example.org"]);
    }
    #[test]
    fn reply_survives_ews_encoding() {
        let msg = message(
            "a@example.org",
            ("b@example.org", ""),
            "Re: Tea & <coffee>",
            "Hälsningar".into(),
            Thread {
                parent: Some("123@example.org".into()),
                references: vec![
                    "root@example.org".into(),
                    "bad\r\nBcc: other".into(),
                    "123@example.org".into(),
                ],
            },
            vec![],
            None,
        )
        .unwrap();
        let data = msg.formatted();
        assert!(msg.headers().get_raw("Message-ID").is_some());
        let xml = envelope(&data);
        let doc = roxmltree::Document::parse(&xml).unwrap();
        let blob = doc
            .descendants()
            .find(|n| n.tag_name().name() == "MimeContent")
            .unwrap()
            .text()
            .unwrap();
        assert_eq!(STANDARD.decode(blob).unwrap(), data);
        assert!(xml.contains("SendAndSaveCopy"));
        assert!(String::from_utf8_lossy(&data).contains("In-Reply-To: <123@example.org>"));
        assert!(
            String::from_utf8_lossy(&data)
                .contains("References: <root@example.org> <123@example.org>")
        );
    }
    #[test]
    fn multipart_reply_contains_both_files() {
        use mail_parser::MimeHeaders;
        let files = ["one.txt", "two.txt"]
            .into_iter()
            .map(|name| Upload {
                name: name.into(),
                mime: "text/plain".into(),
                path: "Cargo.toml".into(),
            })
            .collect();
        let message = message(
            "a@example.org",
            ("b@example.org", ""),
            "Test",
            "Hello".into(),
            Thread {
                parent: Some("id@example.org".into()),
                ..Default::default()
            },
            files,
            None,
        )
        .unwrap();
        let raw = message.formatted();
        let parsed = mail_parser::MessageParser::default().parse(&raw).unwrap();
        assert_eq!(parsed.attachment_count(), 2);
        assert_eq!(
            parsed.attachment(0).unwrap().attachment_name(),
            Some("one.txt")
        );
        assert_eq!(
            parsed.attachment(1).unwrap().contents(),
            include_bytes!("../Cargo.toml")
        );
        assert_eq!(parsed.body_text(0).unwrap().trim(), "Hello");
        assert!(String::from_utf8_lossy(&raw).contains("In-Reply-To: <id@example.org>"));
    }
    #[test]
    fn calendar_reply_is_an_alternative() {
        let message = message(
            "a@example.org",
            ("b@example.org", ""),
            "Accepted",
            "Yes".into(),
            Thread::default(),
            vec![],
            Some("BEGIN:VCALENDAR\r\nMETHOD:REPLY\r\nEND:VCALENDAR\r\n".into()),
        )
        .unwrap();
        let data = message.formatted();
        let raw = String::from_utf8_lossy(&data);
        assert!(raw.contains("multipart/alternative"));
        assert!(raw.contains("text/calendar; charset=utf-8; method=REPLY"));
        assert!(raw.contains("METHOD:REPLY"));
    }
    #[test]
    fn reply_all_addresses_are_visible_and_unique() {
        let msg = message(
            "a@example.org",
            (
                "b@example.org, c@example.org",
                "B@example.org, d@example.org",
            ),
            "Hello",
            "Reply".into(),
            Thread::default(),
            vec![],
            None,
        )
        .unwrap();
        let data = msg.formatted();
        let parsed = mail_parser::MessageParser::default().parse(&data).unwrap();
        assert_eq!(parsed.to().unwrap().iter().count(), 2);
        assert_eq!(parsed.cc().unwrap().iter().count(), 1);
        assert_eq!(msg.envelope().to().len(), 3);
    }
    #[test]
    fn reject_header_injection() {
        assert!(
            message(
                "a@example.org",
                ("b@example.org", ""),
                "Hey\r\nBcc: other@example.org",
                "hi".into(),
                Thread::default(),
                vec![],
                None,
            )
            .is_err()
        );
    }
    #[test]
    fn soap_error_is_not_success() {
        let xml = r#"<CreateItemResponseMessage xmlns="http://schemas.microsoft.com/exchange/services/2006/messages" ResponseClass="Success"><ResponseCode>NoError</ResponseCode></CreateItemResponseMessage>"#;
        assert!(accepted(xml, "CreateItem"));
        assert!(!accepted(xml, "GetFolder"));
        assert!(!accepted(
            &xml.replace("NoError", "ErrorAccessDenied"),
            "CreateItem"
        ));
        assert!(!accepted("<html/>", "CreateItem"));
    }
}
