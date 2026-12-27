use crate::{Result, incoming::message_body};
use imap_proto::{BodyParams, BodyStructure, ContentEncoding, SectionPath};
use mail_parser::{MessageParser, MimeHeaders};
use serde_json::{Value, json};
use std::io::{Read, Write};

const UNAVAILABLE: &str = "Cannot load this message part.";
const TEXT_LIMIT: u32 = 8 * 1024 * 1024;
const CALENDAR_LIMIT: u32 = 512 * 1024;
const FILE_LIMIT: u32 = 32 * 1024 * 1024;

#[derive(Default)]
struct Parts {
    plain: Option<Part>,
    html: Option<Part>,
    files: Vec<Part>,
}

struct Part {
    path: Vec<u32>,
    mime: String,
    encoding: &'static str,
    charset: String,
    size: u32,
    cid: String,
    name: String,
}

fn param<'a>(params: &'a BodyParams<'_>, name: &str) -> Option<&'a str> {
    params
        .as_ref()?
        .iter()
        .find(|(k, _)| k.eq_ignore_ascii_case(name))
        .map(|(_, v)| *v)
}

impl Parts {
    fn parse(body: &BodyStructure<'_>) -> Self {
        let mut result = Self::default();
        result.visit(body, vec![]);
        result
    }

    fn visit(&mut self, body: &BodyStructure<'_>, mut path: Vec<u32>) {
        let (common, other) = match body {
            BodyStructure::Multipart { bodies, .. } => {
                for (i, child) in bodies.iter().enumerate() {
                    let mut next = path.clone();
                    next.push(i as u32 + 1);
                    self.visit(child, next);
                }
                return;
            }
            BodyStructure::Basic { common, other, .. }
            | BodyStructure::Text { common, other, .. }
            | BodyStructure::Message { common, other, .. } => (common, other),
        };
        if path.is_empty() {
            path.push(1);
        }
        let mime = format!("{}/{}", common.ty.ty, common.ty.subtype).to_ascii_lowercase();
        let disp = common.disposition.as_ref();
        let filename = disp
            .and_then(|d| filename_param(&d.params, "filename"))
            .or_else(|| filename_param(&common.ty.params, "name"));
        let attached =
            filename.is_some() || disp.is_some_and(|d| d.ty.eq_ignore_ascii_case("attachment"));
        let encoding = match other.transfer_encoding {
            ContentEncoding::Base64 => "base64",
            ContentEncoding::QuotedPrintable => "quoted-printable",
            _ => "binary",
        };
        let charset = param(&common.ty.params, "charset")
            .filter(|c| {
                c.chars()
                    .all(|v| v.is_ascii_alphanumeric() || "-_.".contains(v))
            })
            .unwrap_or("utf-8")
            .to_owned();
        let name = filename.unwrap_or_else(|| format!("Attachment {}", self.files.len() + 1));
        let part = Part {
            path,
            mime,
            encoding,
            charset,
            size: other.octets,
            cid: other
                .id
                .unwrap_or_default()
                .trim_matches(['<', '>'])
                .to_owned(),
            name,
        };
        match part.mime.as_str() {
            "text/plain" if !attached && self.plain.is_none() => self.plain = Some(part),
            "text/html" if !attached && self.html.is_none() => self.html = Some(part),
            _ => self.files.push(part),
        }
    }

    fn read(&self, session: &mut imap::Session<impl Read + Write>, uid: u32) -> Result<Value> {
        let mut body = json!({"body":"This message has no text body.","files":self.files.iter().map(Part::metadata).collect::<Vec<_>>()});
        for part in [&self.html, &self.plain].into_iter().flatten() {
            if part.size > TEXT_LIMIT {
                if body.get("html").is_none() {
                    body["body"] = json!("This text part exceeds 8 MiB.");
                }
                continue;
            }
            let bytes = part.fetch(session, uid)?;
            let parsed = message_body(&part.mime_bytes(&bytes, true))?;
            body["body"] = parsed["body"].clone();
            if let Some(html) = parsed.get("html") {
                body["html"] = html.clone();
            }
        }
        // Use the existing IMAP session. An unreadable invite must not hide the email.
        if let Some(part) = self.files.iter().find(|part| {
            part.mime == "text/calendar" || part.name.to_ascii_lowercase().ends_with(".ics")
        }) && part.size <= CALENDAR_LIMIT
            && let Ok(bytes) = part
                .fetch(session, uid)
                .and_then(|bytes| part.decode(&bytes))
        {
            body["calendar"] = json!(String::from_utf8_lossy(&bytes));
        }
        Ok(body)
    }
}

// Pass both regular and RFC 2231 continued parameters through the MIME decoder.
fn filename_param(params: &BodyParams<'_>, key: &str) -> Option<String> {
    let mut header = String::from("Content-Disposition: attachment");
    for (name, value) in params.as_ref()? {
        let lower = name.to_ascii_lowercase();
        let Some(suffix) = lower.strip_prefix(key) else {
            continue;
        };
        if !(suffix.is_empty()
            || suffix.starts_with('*') && suffix.chars().all(|c| c == '*' || c.is_ascii_digit()))
            || value.chars().any(char::is_control)
        {
            continue;
        }
        let escaped = value.replace('\\', "\\\\").replace('"', "\\\"");
        header.push_str(&format!("; filename{suffix}=\"{escaped}\""));
    }
    header.push_str("\r\n\r\n");
    let parsed = MessageParser::default().parse_headers(header.as_bytes())?;
    parsed.root_part().attachment_name().map(str::to_owned)
}

impl Part {
    fn section(&self) -> String {
        self.path
            .iter()
            .map(u32::to_string)
            .collect::<Vec<_>>()
            .join(".")
    }
    fn metadata(&self) -> Value {
        json!({"section":self.section(),"name":self.name,"mime":self.mime,"size":self.size,"cid":self.cid})
    }
    fn fetch(&self, session: &mut imap::Session<impl Read + Write>, uid: u32) -> Result<Vec<u8>> {
        let query = format!(
            "(UID BODY.PEEK[{}]<0.{}>)",
            self.section(),
            self.size.max(1)
        );
        let batch = session
            .uid_fetch(uid.to_string(), query)
            .map_err(|_| UNAVAILABLE)?;
        let data = batch
            .iter()
            .find(|row| row.uid == Some(uid))
            .and_then(|row| row.section(&SectionPath::Part(self.path.clone(), None)))
            .ok_or(UNAVAILABLE)?;
        if data.len() != self.size as usize {
            return Err(UNAVAILABLE);
        }
        Ok(data.to_vec())
    }
    fn mime_bytes(&self, bytes: &[u8], text: bool) -> Vec<u8> {
        let mime = if text {
            self.mime.as_str()
        } else {
            "application/octet-stream"
        };
        let mut data = format!(
            "Content-Type: {mime}; charset={}\r\nContent-Transfer-Encoding: {}\r\n\r\n",
            self.charset, self.encoding
        )
        .into_bytes();
        data.extend_from_slice(bytes);
        data
    }
    fn decode(&self, bytes: &[u8]) -> Result<Vec<u8>> {
        let data = self.mime_bytes(bytes, false);
        let message = MessageParser::default().parse(&data).ok_or(UNAVAILABLE)?;
        if message.root_part().is_encoding_problem {
            return Err(UNAVAILABLE);
        }
        Ok(message.root_part().contents().to_vec())
    }
}

pub(super) fn files(row: &imap::types::Fetch) -> Value {
    let parts = row.bodystructure().map(Parts::parse).unwrap_or_default();
    json!(parts.files.iter().map(Part::metadata).collect::<Vec<_>>())
}

pub(super) fn read(
    session: &mut imap::Session<impl Read + Write>,
    set: &str,
    single: bool,
) -> Result<Value> {
    let batch = session
        .uid_fetch(set, "(UID BODYSTRUCTURE)")
        .map_err(|_| UNAVAILABLE)?;
    let mut result = serde_json::Map::new();
    for row in batch.iter() {
        let (Some(uid), Some(body)) = (row.uid, row.bodystructure()) else {
            continue;
        };
        if !set.split(',').any(|s| s.parse() == Ok(uid)) {
            continue;
        }
        let value = Parts::parse(body).read(session, uid);
        if single {
            return value;
        }
        if let Ok(value) = value {
            result.insert(uid.to_string(), value);
        }
    }
    if single {
        Err(UNAVAILABLE)
    } else {
        Ok(Value::Object(result))
    }
}

pub(super) fn download(
    session: &mut imap::Session<impl Read + Write>,
    uid: u32,
    section: &str,
    destination: &str,
) -> Result<Value> {
    let batch = session
        .uid_fetch(uid.to_string(), "(UID BODYSTRUCTURE)")
        .map_err(|_| UNAVAILABLE)?;
    let body = batch
        .iter()
        .find(|row| row.uid == Some(uid))
        .and_then(|row| row.bodystructure())
        .ok_or(UNAVAILABLE)?;
    let part = Parts::parse(body)
        .files
        .into_iter()
        .find(|p| p.section() == section)
        .ok_or(UNAVAILABLE)?;
    if part.size > FILE_LIMIT {
        return Err("This attachment exceeds the 32 MiB transfer limit.");
    }
    let bytes = part.decode(&part.fetch(session, uid)?)?;
    let mut file =
        std::fs::File::create_new(destination).map_err(|_| "Cannot create attachment file.")?;
    file.write_all(&bytes)
        .map_err(|_| "Could not save attachment.")?;
    Ok(json!({}))
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::{
        cell::RefCell,
        io::{self, Cursor},
        rc::Rc,
    };

    struct Transcript {
        replies: Cursor<Vec<u8>>,
        sent: Rc<RefCell<Vec<u8>>>,
    }
    impl Read for Transcript {
        fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
            self.replies.read(buf)
        }
    }
    impl Write for Transcript {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            self.sent.borrow_mut().extend_from_slice(buf);
            Ok(buf.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }

    fn session(replies: &str, sent: Rc<RefCell<Vec<u8>>>) -> imap::Session<Transcript> {
        let stream = Transcript {
            replies: Cursor::new(
                format!("* OK Ready\r\na1 OK logged in\r\n{replies}").into_bytes(),
            ),
            sent,
        };
        let mut client = imap::Client::new(stream);
        client.read_greeting().unwrap();
        client.login("fake", "fake").ok().unwrap()
    }

    const MIXED: &str = r#"(("TEXT" "PLAIN" ("CHARSET" "utf-8") NIL NIL "7BIT" 5 1)(("TEXT" "HTML" NIL NIL NIL "7BIT" 9 1)("IMAGE" "PNG" NIL "<logo>" NIL "BASE64" 4 NIL ("INLINE" NIL)) "RELATED")("APPLICATION" "PDF" ("NAME" "notes.pdf") NIL NIL "BASE64" 20000000 NIL ("ATTACHMENT" ("FILENAME" "notes.pdf"))) "MIXED")"#;

    #[test]
    fn encoded_file_names() {
        let params = Some(vec![("filename*", "utf-8''H%C3%A4lsning.pdf")]);
        assert_eq!(
            filename_param(&params, "filename").as_deref(),
            Some("Hälsning.pdf")
        );
    }

    #[test]
    fn large_mail_only_requests_body_sections() {
        for single in [true, false] {
            let sent = Rc::new(RefCell::new(Vec::new()));
            let replies = format!(
                "* 1 FETCH (UID 42 BODYSTRUCTURE {MIXED})\r\na2 OK done\r\n* 1 FETCH (UID 42 BODY[2.1]<0> {{9}}\r\n<b>Hi</b>)\r\na3 OK done\r\n* 1 FETCH (UID 42 BODY[1]<0> {{5}}\r\nHello)\r\na4 OK done\r\n"
            );
            let mut mailbox = session(&replies, sent.clone());
            let response = read(&mut mailbox, "42", single).unwrap();
            let body = if single { &response } else { &response["42"] };
            assert_eq!(body["body"], "Hello");
            assert_eq!(body["html"], "<b>Hi</b>");
            assert_eq!(body["files"][0]["cid"], "logo");
            assert_eq!(body["files"][0]["section"], "2.2");
            assert_eq!(body["files"][1]["name"], "notes.pdf");
            let commands = String::from_utf8(sent.borrow().clone()).unwrap();
            assert!(commands.contains("BODY.PEEK[1]"));
            assert!(commands.contains("BODY.PEEK[2.1]"));
            assert_eq!(commands.matches("BODY.PEEK[").count(), 2);
        }
    }

    #[test]
    fn reads_one_small_invitation_with_the_body() {
        for single in [true, false] {
            let sent = Rc::new(RefCell::new(Vec::new()));
            let structure = r#"(("TEXT" "PLAIN" NIL NIL NIL "7BIT" 5 1)("TEXT" "CALENDAR" NIL NIL NIL "BASE64" 8 1)("APPLICATION" "OCTET-STREAM" ("NAME" "copy.ics") NIL NIL "7BIT" 10) "MIXED")"#;
            let replies = format!(
                "* 1 FETCH (UID 42 BODYSTRUCTURE {structure})\r\na2 OK done\r\n* 1 FETCH (UID 42 BODY[1]<0> {{5}}\r\nHello)\r\na3 OK done\r\n* 1 FETCH (UID 42 BODY[2]<0> {{8}}\r\nQkVHSU4=)\r\na4 OK done\r\n"
            );
            let response = read(&mut session(&replies, sent.clone()), "42", single).unwrap();
            let body = if single { &response } else { &response["42"] };
            assert_eq!(body["body"], "Hello");
            assert_eq!(body["calendar"], "BEGIN");
            assert_eq!(body["files"][0]["mime"], "text/calendar");
            assert_eq!(
                String::from_utf8_lossy(&sent.borrow())
                    .matches("BODY.PEEK[")
                    .count(),
                2
            );
        }
    }

    #[test]
    fn oversized_or_missing_calendar_does_not_break_mail() {
        for size in [524289, 20] {
            let sent = Rc::new(RefCell::new(Vec::new()));
            let structure = format!(
                r#"(("TEXT" "PLAIN" NIL NIL NIL "7BIT" 5 1)("APPLICATION" "OCTET-STREAM" ("NAME" "event.ICS") NIL NIL "7BIT" {size}) "MIXED")"#
            );
            let replies = format!(
                "* 1 FETCH (UID 42 BODYSTRUCTURE {structure})\r\na2 OK done\r\n* 1 FETCH (UID 42 BODY[1]<0> {{5}}\r\nHello)\r\na3 OK done\r\na4 NO unavailable\r\n"
            );
            let body = read(&mut session(&replies, sent.clone()), "42", true).unwrap();
            assert_eq!(body["body"], "Hello");
            assert!(body.get("calendar").is_none());
            assert_eq!(
                String::from_utf8_lossy(&sent.borrow()).contains("BODY.PEEK[2]"),
                size == 20
            );
        }
    }

    #[test]
    fn explicit_download_decodes_only_the_requested_file() {
        let sent = Rc::new(RefCell::new(Vec::new()));
        let replies = format!(
            "* 1 FETCH (UID 42 BODYSTRUCTURE {MIXED})\r\na2 OK done\r\n* 1 FETCH (UID 42 BODY[2.2]<0> {{4}}\r\nAP8A)\r\na3 OK done\r\n"
        );
        let mut mailbox = session(&replies, sent.clone());
        let target = std::env::temp_dir().join(format!("brev-test-image-{}", std::process::id()));
        download(&mut mailbox, 42, "2.2", target.to_str().unwrap()).unwrap();
        let data = std::fs::read(&target).unwrap();
        std::fs::remove_file(target).unwrap();
        assert_eq!(data, [0, 255, 0]);
        assert!(String::from_utf8_lossy(&sent.borrow()).contains("BODY.PEEK[2.2]"));
    }
}
