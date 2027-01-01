use std::io::{Read, Write};
use std::{
    cell::RefCell,
    io::{self, Cursor},
    rc::Rc,
};

pub(crate) struct Transcript {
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

pub(crate) fn session(replies: &str, sent: Rc<RefCell<Vec<u8>>>) -> imap::Session<Transcript> {
    let stream = Transcript {
        replies: Cursor::new(format!("* OK Ready\r\na1 OK logged in\r\n{replies}").into_bytes()),
        sent,
    };
    let mut client = imap::Client::new(stream);
    client.read_greeting().unwrap();
    client.login("fake", "fake").ok().unwrap()
}
