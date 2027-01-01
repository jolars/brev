use crate::{Account, Action, Folder, MessageId, Provider, Result};
use imap::{
    Client, Session,
    types::{Flag, Name, NameAttribute},
};
use mail_parser::MessageParser;
use rustls::{ClientConfig, ClientConnection, RootCertStore, StreamOwned};
use serde_json::{Value, json};
use std::{
    net::{TcpStream, ToSocketAddrs},
    time::Duration,
};

type Mailbox = Session<StreamOwned<ClientConnection, TcpStream>>;
pub(super) const NETWORK: &str = "Could not connect securely. Check your network.";
const REFRESH: &str = "The mailbox changed. Refresh and try again.";

struct Outlook<'a>(&'a Account);
impl imap::Authenticator for Outlook<'_> {
    type Response = String;
    fn process(&self, challenge: &[u8]) -> String {
        if !challenge.is_empty() {
            return String::new();
        }
        format!(
            "user={}\x01auth=Bearer {}\x01\x01",
            self.0.login, self.0.secret
        )
    }
}

fn imap_error(error: imap::Error, fallback: &'static str) -> &'static str {
    match error {
        imap::Error::Io(_) | imap::Error::ConnectionLost => NETWORK,
        _ => fallback,
    }
}

fn connect(account: &Account) -> Result<Mailbox> {
    let host = match account.provider {
        Provider::Ku => "exchange.ku.dk",
        Provider::Fastmail => "imap.fastmail.com",
        Provider::Posteo => "posteo.de",
        Provider::Gmail => "imap.gmail.com",
        Provider::Outlook => "outlook.office365.com",
    };
    let stream = (host, 993)
        .to_socket_addrs()
        .map_err(|_| NETWORK)?
        .find_map(|addr| TcpStream::connect_timeout(&addr, Duration::from_secs(8)).ok())
        .ok_or(NETWORK)?;
    let timeout = Some(Duration::from_secs(25));
    stream.set_read_timeout(timeout).map_err(|_| NETWORK)?;
    stream.set_write_timeout(timeout).map_err(|_| NETWORK)?;
    let roots = RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    #[expect(
        deprecated,
        reason = "Use the same ring provider as lettre and ureq on Android"
    )]
    let config =
        ClientConfig::builder_with_provider(rustls::crypto::ring::default_provider().into())
            .with_safe_default_protocol_versions()
            .map_err(|_| NETWORK)?
            .with_root_certificates(roots)
            .with_no_client_auth();
    let tls = ClientConnection::new(config.into(), host.try_into().map_err(|_| NETWORK)?)
        .map_err(|_| NETWORK)?;
    let mut client = Client::new(StreamOwned::new(tls, stream));
    client.read_greeting().map_err(|_| NETWORK)?;
    if account.provider == Provider::Outlook {
        client.authenticate("XOAUTH2", &Outlook(account))
    } else {
        client.login(&account.login, &account.secret)
    }
    .map_err(|(error, _)| {
        imap_error(
            error,
            "IMAP sign-in failed. Check your credentials and provider settings.",
        )
    })
}

fn summary(header: &[u8], sent: bool) -> Value {
    let Some(msg) = MessageParser::default().parse_headers(header) else {
        return json!({});
    };
    let person = if sent { msg.to() } else { msg.from() }.and_then(|a| a.first());
    let addresses = |list: Option<&mail_parser::Address<'_>>| {
        list.into_iter()
            .flat_map(|list| list.iter())
            .filter_map(|a| a.address())
            .filter(|value| {
                !value.contains([',', '\n', '\r']) && value.parse::<lettre::Address>().is_ok()
            })
            .map(str::to_owned)
            .collect::<Vec<_>>()
    };
    let reply = addresses(msg.reply_to().or_else(|| msg.from()));
    json!({
        "name":person.and_then(|a|a.name()).unwrap_or_default(),
        "address":person.and_then(|a|a.address()).unwrap_or_default(),
        "reply":reply.first().map_or("",String::as_str),
        "replyTo":reply,
        "to":addresses(msg.to()),
        "cc":addresses(msg.cc()),
        "subject":msg.subject().unwrap_or_default(),
        "date":msg.date().map(|d|d.to_timestamp()).unwrap_or_default(),
        "parent":msg.message_id().unwrap_or_default(),
        "references":msg.references().as_text_list().unwrap_or_default(),
        "inReplyTo":msg.in_reply_to().as_text_list().unwrap_or_default()
    })
}

mod drafts;

const SPECIAL: [Folder; 5] = [
    Folder::Archive,
    Folder::Sent,
    Folder::Drafts,
    Folder::Spam,
    Folder::Trash,
];

impl Folder {
    fn role(&self) -> Option<&'static str> {
        match self {
            Self::Archive => Some("Archive"),
            Self::Sent => Some("Sent"),
            Self::Drafts => Some("Drafts"),
            Self::Spam => Some("Spam"),
            Self::Trash => Some("Trash"),
            Self::Inbox | Self::Custom(_) => None,
        }
    }

    fn mapped<'a>(&self, account: &'a Account) -> Option<&'a str> {
        account
            .folders
            .get(self.role()?)
            .map(String::as_str)
            .filter(|name| selectable_name(name))
    }
}

fn selectable_name(name: &str) -> bool {
    !name.is_empty() && !name.eq_ignore_ascii_case("INBOX") && !name.chars().any(char::is_control)
}

fn special_folder<'a>(names: &'a [Name], provider: Provider, folder: &Folder) -> Option<&'a str> {
    resolve_special(
        names.iter().map(|item| (item.name(), item.attributes())),
        provider,
        folder,
    )
}

fn resolve_special<'a>(
    names: impl Iterator<Item = (&'a str, &'a [NameAttribute<'a>])> + Clone,
    provider: Provider,
    folder: &Folder,
) -> Option<&'a str> {
    let roles: &[&str] = match folder {
        Folder::Archive if provider == Provider::Gmail => &[r"\Archive", r"\All"],
        Folder::Archive => &[r"\Archive"],
        Folder::Sent => &[r"\Sent"],
        Folder::Drafts => &[r"\Drafts"],
        Folder::Spam => &[r"\Junk"],
        Folder::Trash => &[r"\Trash"],
        _ => return None,
    };
    let selectable = names.filter(|(name, attributes)| {
        selectable_name(name) && !attributes.contains(&NameAttribute::NoSelect)
    });
    for role in roles {
        if let Some((name, _)) = selectable.clone().find(|(_, attributes)| {
            attributes.iter().any(
                |attr| matches!(attr, NameAttribute::Custom(value) if value.eq_ignore_ascii_case(role)),
            )
        }) {
            return Some(name);
        }
    }
    let fallback = provider.folder(folder);
    let aliases: &[&str] = match folder {
        Folder::Spam => &["Spam", "Junk", "Junk Email", "Junk E-mail"],
        Folder::Drafts => &[
            "Drafts",
            "Draft",
            "Draft Messages",
            "Entw&APw-rfe",
            "Utkast",
            "Kladder",
        ],
        Folder::Sent => &["Sent", "Sent Items", "Sent Mail", "Sent Messages"],
        Folder::Archive => &["Archive", "Archives"],
        Folder::Trash => &["Trash", "Deleted Items", "Deleted Messages"],
        _ => &[],
    };
    std::iter::once(fallback)
        .chain(aliases.iter().copied())
        .find_map(|candidate| {
            selectable
                .clone()
                .find(|(name, _)| name.eq_ignore_ascii_case(candidate))
                .map(|(name, _)| name)
        })
}

fn folders(session: &mut Mailbox, account: &Account) -> Result<Value> {
    let names = session
        .list(None, Some("*"))
        .map_err(|_| "Could not list folders.")?;
    let available = names
        .iter()
        .filter(|item| {
            selectable_name(item.name()) && !item.attributes().contains(&NameAttribute::NoSelect)
        })
        .map(Name::name)
        .collect::<Vec<_>>();
    let mut automatic = json!({});
    let mut custom = available.clone();
    for folder in SPECIAL {
        let detected = special_folder(&names, account.provider, &folder);
        automatic[folder.role().unwrap()] = json!(detected);
        if let Some(mapped) = folder.mapped(account).or(detected) {
            custom.retain(|name| *name != mapped);
        }
    }
    Ok(json!({"folders":custom, "available":available, "automatic":automatic}))
}

fn folder_name(session: &mut Mailbox, account: &Account, folder: &Folder) -> String {
    if let Some(name) = folder.mapped(account) {
        return name.to_owned();
    }
    if folder.role().is_some()
        && let Ok(names) = session.list(None, Some("*"))
        && let Some(name) = special_folder(&names, account.provider, folder)
    {
        return name.to_owned();
    }
    account.provider.folder(folder).to_owned()
}

fn list(session: &mut Mailbox, account: &Account, folder: Folder, before: u32) -> Result<Value> {
    let name = folder_name(session, account, &folder);
    let selected = session
        .examine(name)
        .map_err(|_| "Cannot open this folder.")?;
    let end = if before == 0 {
        selected.exists
    } else {
        selected.exists.min(before - 1)
    };
    if end == 0 {
        return Ok(json!({"messages":[], "before":0}));
    }
    let start = end.saturating_sub(39).max(1);
    let validity = selected.uid_validity.ok_or(REFRESH)?;
    let batch = session
        .fetch(
            format!("{start}:{end}"),
            "(UID FLAGS RFC822.SIZE BODYSTRUCTURE BODY.PEEK[HEADER])",
        )
        .map_err(|_| "Cannot load message headers.")?;
    Ok(header_page(
        &batch,
        validity,
        folder,
        if start > 1 { start } else { 0 },
    ))
}

fn header_page(batch: &[imap::types::Fetch], validity: u32, folder: Folder, before: u32) -> Value {
    let mut messages = vec![];
    for item in batch.iter() {
        let (Some(uid), Some(header)) = (item.uid, item.header()) else {
            continue;
        };
        let mut row = summary(header, folder == Folder::Sent);
        row["uid"] = json!(uid);
        row["validity"] = json!(validity);
        row["seen"] = json!(item.flags().contains(&Flag::Seen));
        row["size"] = json!(item.size);
        row["files"] = crate::parts::files(item);
        messages.push(row);
    }
    messages.sort_by_key(|row| std::cmp::Reverse(row["uid"].as_u64()));
    json!({"messages":messages,"before":before})
}

fn select(session: &mut Mailbox, account: &Account, id: &MessageId, write: bool) -> Result<String> {
    let name = folder_name(session, account, &id.folder);
    let selected = if write {
        session.select(name)
    } else {
        session.examine(name)
    }
    .map_err(|error| imap_error(error, REFRESH))?;
    if selected.uid_validity != Some(id.validity) || id.uid == 0 {
        return Err(REFRESH);
    }
    Ok(id.uid.to_string())
}

fn can_move(source: &Folder, destination: &Folder) -> bool {
    source != destination
}

fn move_message(
    session: &mut Mailbox,
    account: &Account,
    id: &MessageId,
    destination: Folder,
) -> Result<Value> {
    if !can_move(&id.folder, &destination) {
        return Err("Cannot move this message to that folder.");
    }
    let name = folder_name(session, account, &destination);
    let uid = select(session, account, id, true)?;
    session.uid_mv(uid, name).map_err(|error| {
        imap_error(
            error,
            match destination {
                Folder::Trash => "Could not move the message to Trash.",
                Folder::Archive => "Archive is unavailable on this server.",
                _ => "Could not move the message to that folder.",
            },
        )
    })?;
    Ok(json!({}))
}

pub(super) fn message_body(bytes: &[u8]) -> Result<Value> {
    let msg = MessageParser::default()
        .parse(bytes)
        .ok_or("Could not decode the message.")?;
    let text = msg
        .body_text(0)
        .map(|t| t.into_owned())
        .unwrap_or_else(|| "This message has no text body.".into());
    let mut result = json!({"body":text});
    if let Some(mail_parser::PartType::Html(html)) = msg.html_part(0).map(|p| &p.body)
        && !html.trim().is_empty()
    {
        result["html"] = json!(html);
    }
    Ok(result)
}

fn inventory(session: &mut Mailbox, account: &Account, folder: Folder) -> Result<Value> {
    let name = folder_name(session, account, &folder);
    let selected = session.examine(name).map_err(|_| REFRESH)?;
    let validity = selected.uid_validity.ok_or(REFRESH)?;
    // A negative UID denotes a read message. Reject incomplete scans before pruning.
    let mut ids = std::collections::BTreeMap::new();
    for start in (1..=selected.exists).step_by(4096) {
        let end = selected.exists.min(start.saturating_add(4095));
        for item in session
            .fetch(format!("{start}:{end}"), "(UID FLAGS)")
            .map_err(|_| REFRESH)?
            .iter()
        {
            if let Some(uid) = item.uid {
                let value = i64::from(uid);
                ids.insert(
                    uid,
                    if item.flags().contains(&Flag::Seen) {
                        -value
                    } else {
                        value
                    },
                );
            }
        }
    }
    if ids.len() != selected.exists as usize {
        return Err(REFRESH);
    }
    Ok(json!({"validity":validity,"ids":ids.into_values().collect::<Vec<_>>()}))
}

fn uid_set(uids: &[u32], limit: usize) -> Result<String> {
    if uids.is_empty() || uids.len() > limit || uids.contains(&0) {
        return Err(REFRESH);
    }
    Ok(uids
        .iter()
        .map(u32::to_string)
        .collect::<Vec<_>>()
        .join(","))
}

fn download(
    session: &mut Mailbox,
    account: &Account,
    folder: Folder,
    validity: u32,
    uids: &[u32],
    bodies: bool,
) -> Result<Value> {
    let set = uid_set(uids, if bodies { 16 } else { 256 })?;
    select(
        session,
        account,
        &MessageId {
            folder: folder.clone(),
            validity,
            uid: uids[0],
        },
        false,
    )?;
    if !bodies {
        let batch = session
            .uid_fetch(
                set,
                "(UID FLAGS RFC822.SIZE BODYSTRUCTURE BODY.PEEK[HEADER])",
            )
            .map_err(|_| REFRESH)?;
        return Ok(header_page(&batch, validity, folder, 0));
    }
    crate::parts::read(session, &set, false)
}

pub(super) fn run(account: &Account, action: Action) -> Result<Value> {
    let mut session = connect(account)?;
    let result = match action {
        Action::Folders => folders(&mut session, account),
        Action::Drafts
        | Action::SaveDraft { .. }
        | Action::RemoveDraft { .. }
        | Action::FindDraft { .. }
        | Action::EditDraft { .. } => drafts::run(&mut session, account, action),
        Action::Inventory { folder } => inventory(&mut session, account, folder),
        Action::Headers {
            folder,
            validity,
            uids,
        } => download(&mut session, account, folder, validity, &uids, false),
        Action::Bodies {
            folder,
            validity,
            uids,
        } => download(&mut session, account, folder, validity, &uids, true),
        Action::List { folder, before } => list(&mut session, account, folder, before),
        Action::Open { id } => {
            let uid = select(&mut session, account, &id, false)?;
            crate::parts::read(&mut session, &uid, true)
        }
        Action::Attachment {
            id,
            section,
            destination,
        } => {
            select(&mut session, account, &id, false)?;
            crate::parts::download(&mut session, id.uid, &section, &destination)
        }
        Action::Move { id, destination } => move_message(&mut session, account, &id, destination),
        Action::Seen {
            id,
            seen,
            mut additional,
        } => {
            additional.push(id.uid);
            let uid = uid_set(&additional, 256)?;
            select(&mut session, account, &id, true)?;
            let flags = if seen {
                r"+FLAGS.SILENT (\Seen)"
            } else {
                r"-FLAGS.SILENT (\Seen)"
            };
            session
                .uid_store(uid, flags)
                .map_err(|_| "Could not update read status.")?;
            Ok(json!({}))
        }
        Action::Archive { id } => move_message(&mut session, account, &id, Folder::Archive),
        Action::Delete { id } => move_message(&mut session, account, &id, Folder::Trash),
        Action::PrepareDraft { .. } | Action::Send { .. } => unreachable!(),
    };
    let _ = session.logout();
    result
}

pub(super) fn save_sent(account: &Account, mime: &[u8]) -> Result<()> {
    let mut session = connect(account)?;
    let name = folder_name(&mut session, account, &Folder::Sent);
    session
        .append_with_flags(&name, mime, &[Flag::Seen])
        .map_err(|_| "Sent copy failed.")?;
    let _ = session.logout();
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn bounded_uid_batches() {
        assert_eq!(uid_set(&[1, u32::MAX], 2).unwrap(), "1,4294967295");
        assert!(uid_set(&[], 2).is_err());
        assert!(uid_set(&[0], 2).is_err());
        assert!(uid_set(&[1, 2, 3], 2).is_err());
    }

    #[test]
    fn special_roles_require_selectable_folders() {
        let names = [
            ("Spam", vec![]),
            (
                "Hidden",
                vec![NameAttribute::NoSelect, NameAttribute::from(r"\Junk")],
            ),
            ("Courrier", vec![NameAttribute::from(r"\JUNK")]),
            ("Corbeille", vec![NameAttribute::from(r"\TRASH")]),
            ("Skickat", vec![NameAttribute::from(r"\Sent")]),
            ("Alla", vec![NameAttribute::from(r"\All")]),
            ("Arkiv", vec![NameAttribute::from(r"\Archive")]),
            ("Drafts", vec![]),
            ("Kladder", vec![NameAttribute::from(r"\Drafts")]),
        ];
        let resolve = |folder: Folder, count: usize| {
            resolve_special(
                names[..count]
                    .iter()
                    .map(|(name, attrs)| (*name, attrs.as_slice())),
                Provider::Gmail,
                &folder,
            )
        };
        assert_eq!(resolve(Folder::Drafts, 8), Some("Drafts"));
        assert_eq!(resolve(Folder::Drafts, 9), Some("Kladder"));
        assert_eq!(resolve(Folder::Sent, 7), Some("Skickat"));
        assert_eq!(resolve(Folder::Archive, 6), Some("Alla"));
        assert_eq!(resolve(Folder::Archive, 7), Some("Arkiv"));
        assert_eq!(resolve(Folder::Spam, 4), Some("Courrier"));
        assert_eq!(resolve(Folder::Trash, 4), Some("Corbeille"));
        assert_eq!(resolve(Folder::Spam, 2), Some("Spam"));
        assert_eq!(resolve(Folder::Trash, 2), None);
    }

    #[test]
    fn account_overrides_are_scoped_to_special_roles() {
        let account: Account = serde_json::from_value(json!({
            "provider":"fastmail","address":"test@example.org","login":"test","secret":"test",
            "folders":{"Sent":"Mail/Outbox","Archive":"Old &- Done","Inbox":"Other","Trash":"INBOX"}
        }))
        .unwrap();
        assert_eq!(Folder::Sent.mapped(&account), Some("Mail/Outbox"));
        assert_eq!(Folder::Archive.mapped(&account), Some("Old &- Done"));
        assert_eq!(Folder::Spam.mapped(&account), None);
        assert_eq!(Folder::Trash.mapped(&account), None);
        assert_eq!(Folder::Inbox.mapped(&account), None);
        assert_eq!(Folder::Custom("Sent".into()).mapped(&account), None);
    }

    #[test]
    fn only_transport_errors_queue_a_move_for_retry() {
        assert_eq!(imap_error(imap::Error::ConnectionLost, REFRESH), NETWORK);
        assert_eq!(
            imap_error(imap::Error::No("denied".into()), REFRESH),
            REFRESH
        );
    }

    #[test]
    fn allowed_message_moves() {
        use Folder::*;
        for (source, archive, trash) in [
            (Inbox, true, true),
            (Archive, false, true),
            (Sent, true, true),
            (Custom("Work".into()), true, true),
            (Spam, true, true),
            (Trash, true, false),
        ] {
            assert!(!can_move(&source, &source));
            assert!(can_move(&source, &Custom("Personal".into())));
            assert_eq!(can_move(&source, &Archive), archive);
            assert_eq!(can_move(&source, &Trash), trash);
        }
    }

    #[test]
    fn header_decoding_and_reply_identity() {
        let raw=b"From: Ada <a@example.org>\r\nTo: b@example.org, c@example.org\r\nCc: d@example.org\r\nBcc: secret@example.org\r\nReply-To: team@example.org\r\nSubject: =?utf-8?Q?H=C3=A4lsning?=\r\nMessage-ID: <xyz@a>\r\nReferences: <first@a> <second@a>\r\nIn-Reply-To: <second@a>\r\n\r\n";
        let row = summary(raw, false);
        assert_eq!(row["subject"], "Hälsning");
        assert_eq!(row["name"], "Ada");
        assert_eq!(row["to"], json!(["b@example.org", "c@example.org"]));
        assert_eq!(row["cc"], json!(["d@example.org"]));
        assert!(!row.to_string().contains("secret@example.org"));
        assert_eq!(row["reply"], "team@example.org");
        assert_eq!(row["parent"], "xyz@a");
        assert_eq!(row["references"], json!(["first@a", "second@a"]));
        assert_eq!(row["inReplyTo"], json!(["second@a"]));
        assert_eq!(summary(raw, true)["address"], "b@example.org");
    }
    #[test]
    fn html_has_a_text_fallback() {
        let html =
            message_body(b"Content-Type: text/html\r\n\r\n<p>Hello <b>there</b></p>").unwrap();
        assert_eq!(html["html"], "<p>Hello <b>there</b></p>");
        assert_eq!(html["body"].as_str().unwrap().trim(), "Hello there");
        let text = message_body(b"Content-Type: text/plain\r\n\r\n<b>literal</b>").unwrap();
        assert_eq!(text, json!({"body":"<b>literal</b>"}));
    }

    #[test]
    fn multipart_keeps_both_alternatives() {
        let body = message_body(b"Content-Type: multipart/alternative; boundary=x\r\n\r\n--x\r\nContent-Type: text/plain\r\n\r\nPlain\r\n--x\r\nContent-Type: text/html\r\n\r\n<b>Rich</b>\r\n--x--\r\n").unwrap();
        assert_eq!(body, json!({"body":"Plain","html":"<b>Rich</b>"}));
    }
}

#[cfg(test)]
mod live {
    use super::*;

    #[test]
    #[ignore = "Requires a KU account and the ID of an existing Epost delivery test"]
    fn read_delivery_test() -> Result<()> {
        let marker = std::env::var("EPOST_TEST_ID").expect("Set EPOST_TEST_ID");
        assert!(marker.len() == 36 && marker.chars().all(|c| c.is_ascii_hexdigit() || c == '-'));
        let subject = format!("Epost delivery test {marker}");
        let account = Account {
            provider: Provider::Ku,
            folders: Default::default(),
            login: std::env::var("EPOST_KU_LOGIN").expect("Set EPOST_KU_LOGIN"),
            address: String::new(),
            secret: std::io::read_to_string(std::io::stdin())
                .unwrap()
                .trim_end()
                .to_owned(),
        };
        crate::outgoing::check_sent_folder(&account)?;
        let mut session = connect(&account)?;
        let folder = Folder::Sent;
        let selected = session
            .examine(account.provider.folder(&folder))
            .map_err(|_| REFRESH)?;
        let hits = session
            .uid_search(format!("SUBJECT \"{subject}\""))
            .map_err(|_| "Search failed.")?;
        let uid = *hits.iter().next().ok_or("Test message is absent.")?;
        let batch = session
            .uid_fetch(
                uid.to_string(),
                "(UID FLAGS RFC822.SIZE BODYSTRUCTURE BODY.PEEK[HEADER])",
            )
            .map_err(|_| REFRESH)?;
        let row = batch
            .iter()
            .find(|f| f.uid == Some(uid))
            .and_then(|f| f.header())
            .ok_or(REFRESH)?;
        assert!(summary(row, true)["subject"] == subject);
        let _ = session.logout();
        let id = MessageId {
            uid,
            validity: selected.uid_validity.ok_or(REFRESH)?,
            folder,
        };
        let response = run(&account, Action::Open { id })?;
        assert!(
            response["body"]
                .as_str()
                .is_some_and(|s| s.contains("tests sending and receiving mail in Epost"))
        );
        Ok(())
    }
}
