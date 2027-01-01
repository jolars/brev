//! Brev's mail engine. Each request works on one account and one folder.
mod incoming;
mod outgoing;
mod parts;
#[cfg(test)]
mod transcript;

use jni::{
    JNIEnv,
    objects::{JObject, JString},
    sys::jstring,
};
use serde::Deserialize;
use serde_json::{Value, json};

type Result<T> = std::result::Result<T, &'static str>;

#[derive(Deserialize, PartialEq, Eq, Clone, Copy)]
#[serde(rename_all = "lowercase")]
enum Provider {
    Ku,
    Fastmail,
    Posteo,
    Gmail,
    Outlook,
}

#[derive(Deserialize)]
struct Account {
    provider: Provider,
    address: String,
    login: String,
    secret: String,
    #[serde(default)]
    folders: std::collections::HashMap<String, String>,
}

#[derive(Deserialize, Clone, PartialEq, Eq)]
#[serde(try_from = "String")]
enum Folder {
    Inbox,
    Archive,
    Sent,
    Drafts,
    Spam,
    Trash,
    Custom(String),
}

impl TryFrom<String> for Folder {
    type Error = &'static str;
    fn try_from(value: String) -> Result<Self> {
        match value.as_str() {
            "Inbox" => Ok(Self::Inbox),
            "Archive" => Ok(Self::Archive),
            "Sent" => Ok(Self::Sent),
            "Drafts" => Ok(Self::Drafts),
            "Spam" => Ok(Self::Spam),
            "Trash" => Ok(Self::Trash),
            _ => value
                .strip_prefix("imap:")
                .filter(|name| !name.is_empty() && !name.chars().any(char::is_control))
                .map(|name| Self::Custom(name.to_owned()))
                .ok_or("Invalid folder."),
        }
    }
}

impl Provider {
    fn folder(self, folder: &Folder) -> &str {
        match (self, folder) {
            (_, Folder::Custom(name)) => name,
            (_, Folder::Inbox) => "INBOX",
            (Self::Gmail, Folder::Archive) => "[Gmail]/All Mail",
            (Self::Gmail, Folder::Sent) => "[Gmail]/Sent Mail",
            (Self::Ku, Folder::Sent) => "Sent Items",
            (_, Folder::Sent) => "Sent",
            (Self::Gmail, Folder::Drafts) => "[Gmail]/Drafts",
            (_, Folder::Drafts) => "Drafts",
            (_, Folder::Archive) => "Archive",
            (Self::Gmail, Folder::Spam) => "[Gmail]/Spam",
            (Self::Ku | Self::Outlook, Folder::Spam) => "Junk Email",
            (_, Folder::Spam) => "Spam",
            (Self::Gmail, Folder::Trash) => "[Gmail]/Trash",
            (Self::Ku | Self::Outlook, Folder::Trash) => "Deleted Items",
            (_, Folder::Trash) => "Trash",
        }
    }
}

#[derive(Deserialize)]
struct MessageId {
    folder: Folder,
    validity: u32,
    uid: u32,
}

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "camelCase")]
enum Action {
    Folders,
    Drafts,
    PrepareDraft {
        #[serde(flatten)]
        draft: outgoing::Draft,
        destination: String,
    },
    SaveDraft {
        revision: String,
        path: String,
        digest: String,
    },
    RemoveDraft {
        mailbox: String,
        validity: u32,
        uid: u32,
    },
    FindDraft {
        revision: String,
        digest: Option<String>,
    },
    EditDraft {
        mailbox: String,
        validity: u32,
        uid: u32,
    },
    Inventory {
        folder: Folder,
    },
    Headers {
        folder: Folder,
        validity: u32,
        uids: Vec<u32>,
    },
    Bodies {
        folder: Folder,
        validity: u32,
        uids: Vec<u32>,
    },
    List {
        folder: Folder,
        #[serde(default)]
        before: u32,
    },
    Open {
        id: MessageId,
    },
    Attachment {
        id: MessageId,
        section: String,
        destination: String,
    },
    Seen {
        id: MessageId,
        seen: bool,
        #[serde(default)]
        additional: Vec<u32>,
    },
    Move {
        id: MessageId,
        destination: Folder,
    },
    Archive {
        id: MessageId,
    },
    Delete {
        id: MessageId,
    },
    Send {
        to: String,
        #[serde(default)]
        cc: String,
        subject: String,
        body: String,
        #[serde(flatten)]
        thread: outgoing::Thread,
        #[serde(default)]
        files: Vec<outgoing::Upload>,
        calendar: Option<String>,
    },
}

#[derive(Deserialize)]
struct Request {
    account: Account,
    #[serde(flatten)]
    action: Action,
}

fn handle(input: &str) -> Result<Value> {
    let Request { account, action } =
        serde_json::from_str(input).map_err(|_| "Invalid mail request.")?;
    if [&account.login, &account.secret, &account.address]
        .iter()
        .any(|s| s.is_empty() || s.contains(['\n', '\r', '\0', '\u{1}']))
    {
        return Err("Check your account details.");
    }
    match action {
        Action::PrepareDraft { draft, destination } => {
            let wire = draft.format(&account.address)?;
            let digest = outgoing::draft_digest(&wire);
            std::fs::write(destination, wire).map_err(|_| "Could not stage this draft.")?;
            Ok(json!({"digest":digest}))
        }
        Action::Send {
            to,
            cc,
            subject,
            body,
            thread,
            files,
            calendar,
        } => outgoing::send(
            &account,
            (&to, &cc),
            &subject,
            body,
            thread,
            files,
            calendar,
        ),
        _ => incoming::run(&account, action),
    }
}

/// Process an Android request without exposing server diagnostics or credentials to the UI.
#[unsafe(no_mangle)]
pub extern "system" fn Java_co_jolars_brev_MailEngine_call(
    mut env: JNIEnv,
    _object: JObject,
    input: JString,
) -> jstring {
    let reply = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        let request: String = env
            .get_string(&input)
            .map_err(|_| "Cannot read request.")?
            .into();
        handle(&request)
    }))
    .unwrap_or(Err(
        "Mail operation failed. Check your mailbox before retrying.",
    ));
    let json = reply
        .unwrap_or_else(|error| json!({"error": error, "retryable": error == incoming::NETWORK}));
    env.new_string(json.to_string())
        .map(|s| s.into_raw())
        .unwrap_or_default()
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn folder_roles_follow_each_provider() {
        assert_eq!(Provider::Ku.folder(&Folder::Sent), "Sent Items");
        assert_eq!(Provider::Gmail.folder(&Folder::Archive), "[Gmail]/All Mail");
        assert_eq!(Provider::Fastmail.folder(&Folder::Sent), "Sent");
        let spam = Folder::try_from("Spam".to_owned()).unwrap();
        assert_eq!(Provider::Gmail.folder(&spam), "[Gmail]/Spam");
        assert_eq!(Provider::Outlook.folder(&spam), "Junk Email");
        assert_eq!(Provider::Fastmail.folder(&spam), "Spam");
        assert_eq!(Provider::Gmail.folder(&Folder::Trash), "[Gmail]/Trash");
        assert_eq!(Provider::Ku.folder(&Folder::Trash), "Deleted Items");
        assert_eq!(Provider::Outlook.folder(&Folder::Trash), "Deleted Items");
        assert_eq!(Provider::Posteo.folder(&Folder::Trash), "Trash");
        assert_eq!(Provider::Fastmail.folder(&Folder::Trash), "Trash");
    }

    #[test]
    fn custom_mailboxes_preserve_wire_names() {
        let folder = Folder::try_from("imap:Work/Notes &- Tasks".to_owned()).unwrap();
        assert_eq!(Provider::Gmail.folder(&folder), "Work/Notes &- Tasks");
        for invalid in ["imap:", "imap:Bad\r\nName", "Invalid"] {
            assert!(Folder::try_from(invalid.to_owned()).is_err());
        }
    }

    #[test]
    fn move_requests_include_the_source_folder() {
        let parse = |op, folder| {
            serde_json::from_value::<Action>(json!({
                "op": op, "id": {"folder": folder, "uid": 12, "validity": 8}
            }))
            .unwrap()
        };
        assert!(matches!(
            parse("delete", "Sent"),
            Action::Delete {
                id: MessageId {
                    folder: Folder::Sent,
                    uid: 12,
                    validity: 8
                }
            }
        ));
        assert!(matches!(
            parse("archive", "Trash"),
            Action::Archive {
                id: MessageId {
                    folder: Folder::Trash,
                    ..
                }
            }
        ));
    }

    #[test]
    fn selection_actions_preserve_folder_and_uids() {
        let id = json!({"folder":"Inbox","uid":12,"validity":8});
        let action = serde_json::from_value::<Action>(json!({
            "op":"move", "id":id, "destination":"imap:Work/Notes &- Tasks"
        }))
        .unwrap();
        assert!(
            matches!(action, Action::Move { destination: Folder::Custom(name), .. } if name == "Work/Notes &- Tasks")
        );
        let action = serde_json::from_value::<Action>(json!({
            "op":"seen", "id":id, "additional":[13, 14], "seen":false
        }))
        .unwrap();
        assert!(
            matches!(action, Action::Seen { id: MessageId { uid:12, .. }, seen:false, additional } if additional == [13, 14])
        );
    }

    #[test]
    fn reject_invalid_input_before_login() {
        assert!(handle(r#"{"op":"list","account":{"provider":"ku","address":"a","login":"b","secret":"\n"},"folder":"Inbox"}"#).is_err());
    }
}
