use super::{Account, Action, Flag, Folder, REFRESH, Result, summary};
use imap::Session;
use mail_parser::MessageParser;
use serde_json::{Value, json};
use std::io::{Read, Write};

const SYNC: &str = "Could not sync Drafts.";
const CHANGED: &str = "Drafts folder changed. Check the folder settings.";

pub(super) fn run(
    session: &mut super::Mailbox,
    account: &Account,
    action: Action,
) -> Result<Value> {
    let name = if let Some(mapped) = Folder::Drafts.mapped(account) {
        mapped.to_owned()
    } else {
        let names = session
            .list(None, Some("*"))
            .map_err(|error| super::imap_error(error, SYNC))?;
        super::special_folder(&names, account.provider, &Folder::Drafts)
            .ok_or("Choose a Drafts folder in Special folders.")?
            .to_owned()
    };
    let selected = session
        .select(&name)
        .map_err(|e| super::imap_error(e, "Cannot open Drafts. Check the folder settings."))?;
    let validity = selected.uid_validity.ok_or(REFRESH)?;
    match action {
        Action::Drafts => list(session, &name, validity),
        Action::SaveDraft {
            revision,
            path,
            digest,
        } => {
            let mime = std::fs::read(path).map_err(|_| "Cannot read the staged draft.")?;
            if crate::outgoing::draft_digest(&mime) != digest {
                return Err("The staged draft changed.");
            }
            save(session, &name, validity, &revision, &mime)
        }
        Action::FindDraft { revision, digest } => {
            Ok(find(session, &revision, digest.as_deref())?.response(&name, validity))
        }
        Action::RemoveDraft {
            mailbox,
            validity: expected,
            uid,
        } => {
            if name != mailbox || expected != validity || uid == 0 {
                return Ok(json!({"missing":true}));
            }
            remove(session, uid)
        }
        Action::EditDraft {
            mailbox,
            validity: expected,
            uid,
        } => {
            if name != mailbox || expected != validity || uid == 0 {
                return Err(CHANGED);
            }
            edit(session, uid)
        }
        _ => unreachable!(),
    }
}

fn list(session: &mut Session<impl Read + Write>, name: &str, validity: u32) -> Result<Value> {
    let mut ids = session
        .uid_search("UNDELETED")
        .map_err(|_| SYNC)?
        .into_iter()
        .collect::<Vec<_>>();
    ids.sort_unstable();
    let mut messages = Vec::with_capacity(ids.len());
    for chunk in ids.chunks(128) {
        let batch = session
            .uid_fetch(super::uid_set(chunk, 128)?, "(UID FLAGS BODY.PEEK[HEADER])")
            .map_err(|_| SYNC)?;
        let mut outstanding = chunk
            .iter()
            .copied()
            .collect::<std::collections::HashSet<_>>();
        for item in batch.iter() {
            let (Some(uid), Some(header)) = (item.uid, item.header()) else {
                continue;
            };
            if !outstanding.remove(&uid) || item.flags().contains(&Flag::Deleted) {
                continue;
            }
            let mut row = summary(header, true);
            if !row.is_object() {
                return Err(REFRESH);
            }
            row["uid"] = json!(uid);
            messages.push(row);
        }
    }
    // Android removes clean local copies absent from a successful inventory.
    // If a concurrent edit interrupted FETCH, keep the old snapshot until retry.
    if messages.len() != ids.len() {
        return Err(REFRESH);
    }
    Ok(json!({"mailbox":name,"validity":validity,"messages":messages}))
}

fn edit(session: &mut Session<impl Read + Write>, uid: u32) -> Result<Value> {
    let batch = session
        .uid_fetch(uid.to_string(), "(UID FLAGS BODY.PEEK[HEADER])")
        .map_err(|_| SYNC)?;
    let header = batch
        .iter()
        .find(|f| f.uid == Some(uid) && !f.flags().contains(&Flag::Deleted))
        .and_then(|f| f.header())
        .ok_or(REFRESH)?;
    let msg = MessageParser::default()
        .parse_headers(header)
        .ok_or(REFRESH)?;
    if msg.bcc().is_some() {
        return Err("Edit drafts with Bcc recipients in your other mail app.");
    }
    let mut row = editable_headers(header, &msg);
    let data = crate::parts::edit(session, uid)?;
    row["body"] = data["body"].clone();
    row["files"] = data["files"].clone();
    Ok(row)
}

fn editable_headers(header: &[u8], msg: &mail_parser::Message<'_>) -> Value {
    let mut row = summary(header, true);
    // The address parser skips unfinished entries even if earlier recipients
    // are valid. Keep the unfolded field when it isn't a complete mailbox list.
    for (field, key) in [("To", "to"), ("Cc", "cc")] {
        let Some(raw) = msg.header_raw(field) else {
            continue;
        };
        let value = raw
            .trim()
            .lines()
            .map(str::trim)
            .collect::<Vec<_>>()
            .join(" ");
        let complete = value
            .parse::<lettre::message::Mailboxes>()
            .ok()
            .is_some_and(|list| {
                let addresses = list.iter().map(|m| m.email.to_string()).collect::<Vec<_>>();
                row[key] == json!(addresses)
            });
        if !complete {
            // Decode RFC 2047 words as text without feeding the unfinished
            // list back through a parser that would drop the last recipient.
            let decoded = msg.header_as(field, mail_parser::HeaderForm::Text);
            let text = decoded.first().and_then(|v| v.as_text()).unwrap_or(&value);
            row[key] = json!([text.trim()]);
        }
    }
    row
}

#[derive(Debug, PartialEq, Eq)]
enum Match {
    Missing,
    Verified(u32),
    Conflict,
}

impl Match {
    fn response(&self, name: &str, validity: u32) -> Value {
        match self {
            Self::Missing => json!({"uid":null}),
            Self::Conflict => json!({"conflict":true}),
            Self::Verified(uid) => json!({"mailbox":name,"validity":validity,"uid":uid}),
        }
    }
}

// Another client may keep the Message-ID when it replaces a draft. Only an
// exact match to the locally journaled wire image may become a deletion target.
fn find(
    session: &mut Session<impl Read + Write>,
    revision: &str,
    digest: Option<&str>,
) -> Result<Match> {
    if revision.len() != 36 || !revision.bytes().all(|b| b.is_ascii_hexdigit() || b == b'-') {
        return Err("Invalid draft revision.");
    }
    let id = format!("{revision}@draft.brev");
    let matches = session
        .uid_search(format!("UNDELETED HEADER Message-ID \"<{id}>\""))
        .map_err(|_| SYNC)?;
    if matches.is_empty() {
        return Ok(Match::Missing);
    }
    let Some(expected) = digest.filter(|_| matches.len() == 1) else {
        return Ok(Match::Conflict);
    };
    let uid = *matches.iter().next().unwrap();
    // Bound a replacement's size even if it is much larger than the original.
    let batch = session
        .uid_fetch(uid.to_string(), "(UID RFC822.SIZE BODY.PEEK[]<0.41943040>)")
        .map_err(|_| SYNC)?;
    let item = batch.iter().find(|f| f.uid == Some(uid)).ok_or(SYNC)?;
    let body = item.body().ok_or(SYNC)?;
    if item.size.map(|n| n as usize) != Some(body.len())
        || crate::outgoing::draft_digest(body) != expected
    {
        return Ok(Match::Conflict);
    }
    let msg = MessageParser::default().parse_headers(body).ok_or(SYNC)?;
    if msg.message_id() != Some(id.as_str()) {
        return Ok(Match::Conflict);
    }
    Ok(Match::Verified(uid))
}

fn save(
    session: &mut Session<impl Read + Write>,
    name: &str,
    validity: u32,
    revision: &str,
    mime: &[u8],
) -> Result<Value> {
    let digest = crate::outgoing::draft_digest(mime);
    let mut matched = find(session, revision, Some(&digest))?;
    if matched == Match::Missing {
        session
            .append_with_flags(name, mime, &[Flag::Seen, Flag::Draft])
            .map_err(|e| super::imap_error(e, "Cannot upload this draft."))?;
        matched = find(session, revision, Some(&digest))?;
        if matched == Match::Missing {
            return Err("Draft upload could not be confirmed.");
        }
    }
    Ok(matched.response(name, validity))
}

fn remove(session: &mut Session<impl Read + Write>, uid: u32) -> Result<Value> {
    let id = uid.to_string();
    let batch = session.uid_fetch(&id, "(UID FLAGS)").map_err(|_| SYNC)?;
    let present = batch
        .iter()
        .any(|f| f.uid == Some(uid) && !f.flags().contains(&Flag::Deleted));
    if !present && batch.iter().all(|f| f.uid != Some(uid)) {
        return Ok(json!({"missing":true}));
    }
    if present {
        session
            .uid_store(&id, r"+FLAGS.SILENT (\Deleted)")
            .map_err(|_| SYNC)?;
    }
    // Ordinary EXPUNGE would also remove unrelated messages marked by other clients.
    if session.capabilities().map_err(|_| SYNC)?.has_str("UIDPLUS") {
        session.uid_expunge(&id).map_err(|_| SYNC)?;
    }
    Ok(json!({"missing":!present}))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::transcript::session;
    use std::rc::Rc;
    const REV: &str = "b6e4c828-98a7-4e84-9dd4-75745ea44666";

    fn content(body: &str) -> String {
        format!("Message-ID: <{REV}@draft.brev>\r\nSubject: Note\r\n\r\n{body}")
    }

    fn fetch(tag: u32, wire: &str) -> String {
        format!(
            "* SEARCH 42\r\na{tag} OK found\r\n* 1 FETCH (UID 42 RFC822.SIZE {0} BODY[]<0> {{{0}}}\r\n{wire})\r\na{1} OK fetched\r\n",
            wire.len(),
            tag + 1
        )
    }

    fn response(tag: u32) -> String {
        fetch(tag, &content("original"))
    }

    #[test]
    fn replacement_with_same_message_id_is_not_owned_by_the_journal() {
        let digest = crate::outgoing::draft_digest(content("original").as_bytes());
        let reply = fetch(2, &content("external edit"));
        let sent = Rc::default();
        let mut server = session(&reply, Rc::clone(&sent));
        assert_eq!(
            find(&mut server, REV, Some(&digest)).unwrap(),
            Match::Conflict
        );
        let commands = String::from_utf8(sent.borrow().clone()).unwrap();
        assert!(!commands.contains("STORE"));
        assert!(!commands.contains("EXPUNGE"));
        let mut duplicates = session("* SEARCH 1 4\r\na2 OK found\r\n", Rc::default());
        assert_eq!(
            find(&mut duplicates, REV, Some(&digest)).unwrap(),
            Match::Conflict
        );
        let mut legacy = session("* SEARCH 42\r\na2 OK found\r\n", Rc::default());
        assert_eq!(find(&mut legacy, REV, None).unwrap(), Match::Conflict);
    }

    #[test]
    fn unfinished_recipients_survive_mime_round_trip() {
        for (to, cc) in [
            ("a@example.org, partial", "b@example.org, unfinished"),
            ("partial, a@example.org", "other, b@example.org"),
            ("a@example.org, Björ", "b@example.org, Jør"),
            ("Élod, a@example.org", "Åke, b@example.org"),
        ] {
            let draft: crate::outgoing::Draft = serde_json::from_value(json!({
                "to":to,"cc":cc,"body":"Note","subject":"","revision":REV,
            }))
            .unwrap();
            let wire = draft.format("me@example.org").unwrap();
            let msg = MessageParser::default().parse_headers(&wire).unwrap();
            let row = editable_headers(&wire, &msg);
            assert_eq!(row["to"], json!([to]));
            assert_eq!(row["cc"], json!([cc]));
        }
    }

    #[test]
    fn incomplete_inventory_must_not_prune_the_local_copy() {
        let wire = "* SEARCH 42\r\na2 OK found\r\na3 OK fetched\r\n";
        let mut server = session(wire, Rc::default());
        assert!(list(&mut server, "Drafts", 8).is_err());
    }

    #[test]
    fn listing_and_editing_remote_drafts_never_marks_them_read() {
        let header =
            "To: Friend <to@example.org>\r\nSubject: Topic\r\nIn-Reply-To: <prev@thread>\r\n\r\n";
        let fetch = format!(
            "* 1 FETCH (UID 42 FLAGS (\\Draft) BODY[HEADER] {{{}}}\r\n{header})\r\n",
            header.len()
        );
        let replies = format!(
            "* SEARCH 42\r\na2 OK found\r\n{fetch}a3 OK list\r\n{fetch}a4 OK header\r\n* 1 FETCH (UID 42 BODYSTRUCTURE (\"TEXT\" \"PLAIN\" (\"CHARSET\" \"utf-8\") NIL NIL \"7BIT\" 5 1))\r\na5 OK parts\r\n* 1 FETCH (UID 42 BODY[1] {{5}}\r\nDraft)\r\na6 OK body\r\n"
        );
        let sent = Rc::default();
        let mut server = session(&replies, Rc::clone(&sent));
        let page = list(&mut server, "Kladder", 15).unwrap();
        assert_eq!(page["messages"][0]["to"], json!(["to@example.org"]));
        let draft = edit(&mut server, 42).unwrap();
        assert_eq!(draft["body"], "Draft");
        assert_eq!(draft["inReplyTo"], json!(["prev@thread"]));
        let commands = String::from_utf8(sent.borrow().clone()).unwrap();
        assert!(!commands.contains(" BODY["));
        assert!(!commands.contains("STORE"));
    }

    #[test]
    fn a_draft_with_hidden_recipients_cannot_lose_them_in_the_composer() {
        let header = "Bcc: friend@example.org\r\n\r\n";
        let reply = format!(
            "* 1 FETCH (UID 42 FLAGS (\\Draft) BODY[HEADER] {{{}}}\r\n{header})\r\na2 OK header\r\n",
            header.len()
        );
        let mut server = session(&reply, Rc::default());
        assert!(edit(&mut server, 42).unwrap_err().contains("Bcc"));
    }

    #[test]
    fn upload_marks_draft_and_verifies_uid_before_replacement() {
        let sent = Rc::default();
        let reply = format!(
            "* SEARCH\r\na2 OK none\r\n+ ready\r\na3 OK appended\r\n{}",
            response(4)
        );
        let mut server = session(&reply, Rc::clone(&sent));
        let saved = save(
            &mut server,
            "My Drafts",
            12,
            REV,
            content("original").as_bytes(),
        )
        .unwrap();
        assert_eq!(saved, json!({"uid":42,"validity":12,"mailbox":"My Drafts"}));
        let commands = String::from_utf8(sent.borrow().clone()).unwrap();
        assert!(
            commands.contains(r#"APPEND "My Drafts" (\Seen \Draft)"#),
            "{commands}"
        );
        assert!(!commands.contains("STORE"));
    }

    #[test]
    fn retry_recovers_committed_append() {
        let sent = Rc::default();
        let mut server = session(&response(2), Rc::clone(&sent));
        assert_eq!(
            save(
                &mut server,
                "Drafts",
                9,
                REV,
                content("original").as_bytes()
            )
            .unwrap()["uid"],
            42
        );
        assert!(
            !String::from_utf8(sent.borrow().clone())
                .unwrap()
                .contains("APPEND")
        );
    }

    #[test]
    fn missing_uid_is_a_conflict_and_never_targets_its_replacement() {
        let sent = Rc::default();
        let mut server = session(
            "* 1 FETCH (UID 53 FLAGS (\\Draft))\r\na2 OK fetched\r\n",
            Rc::clone(&sent),
        );
        assert_eq!(remove(&mut server, 12).unwrap()["missing"], true);
        assert!(
            !String::from_utf8(sent.borrow().clone())
                .unwrap()
                .contains("STORE")
        );
    }

    #[test]
    fn removal_only_expunges_the_requested_uid() {
        let sent = Rc::default();
        let mut server = session(
            "* 1 FETCH (UID 12 FLAGS (\\Draft))\r\na2 OK fetched\r\na3 OK stored\r\n* CAPABILITY IMAP4rev1 UIDPLUS\r\na4 OK capabilities\r\n* 1 EXPUNGE\r\na5 OK removed\r\n",
            Rc::clone(&sent),
        );
        remove(&mut server, 12).unwrap();
        let commands = String::from_utf8(sent.borrow().clone()).unwrap();
        assert!(commands.contains(r"UID STORE 12 +FLAGS.SILENT (\Deleted)"));
        assert!(commands.contains("UID EXPUNGE 12\r\n"));
    }

    #[test]
    fn draft_wire_format_accepts_unfinished_messages_and_preserves_thread() {
        for to in ["", "unfinished", "ab@example.org"] {
            let request:crate::Request=serde_json::from_value(json!({
                "account":{"provider":"posteo","address":"me@example.org","login":"fake","secret":"fake"},
                "op":"prepareDraft","destination":"unused","to":to,"subject":"Å","body":"","revision":REV,
                "parent":"id@example.org","references":["start@example.org"]
            })).unwrap();
            let Action::PrepareDraft { draft, .. } = request.action else {
                panic!()
            };
            let data = draft.format(&request.account.address).unwrap();
            let parsed = MessageParser::default().parse(&data).unwrap();
            assert_eq!(parsed.subject(), Some("Å"));
            assert_eq!(
                parsed.message_id(),
                Some(format!("{REV}@draft.brev").as_str())
            );
            assert_eq!(parsed.in_reply_to().as_text(), Some("id@example.org"));
            if to.is_empty() {
                assert!(parsed.to().is_none());
            } else {
                assert!(parsed.header_raw("To").unwrap().contains(to));
            }
        }
    }
}
