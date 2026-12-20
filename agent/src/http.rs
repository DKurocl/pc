//! A small HTTP/1.1 server side: just what one phone needs. Bodies by Content-Length only, bounded sizes,
//! keep-alive, and server-sent events written by the caller.

use std::io::{self, BufRead, Write};

pub const MAX_HEAD: usize = 16 * 1024;
pub const MAX_BODY: usize = 64 * 1024;
// A 2 MiB JPEG fits the helper pipe's 4 MiB JSON line even after base64 encoding.
const PHOTO_MAX: usize = 2 * 1024 * 1024;

pub fn wallpaper_photo(bytes: &[u8]) -> bool {
    bytes.len() <= PHOTO_MAX
        && bytes.starts_with(&[0xff, 0xd8, 0xff])
        && bytes.ends_with(&[0xff, 0xd9])
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Request {
    pub method: String,
    pub path: String,
    pub query: String,
    pub headers: Vec<(String, String)>,
    pub body: Vec<u8>,
}

impl Request {
    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case(name))
            .map(|(_, v)| v.as_str())
    }

    pub fn keep_alive(&self) -> bool {
        !self
            .header("connection")
            .is_some_and(|v| v.eq_ignore_ascii_case("close"))
    }

    pub fn bearer(&self) -> Option<&str> {
        let v = self.header("authorization")?;
        let (scheme, token) = v.split_once(' ')?;
        scheme
            .eq_ignore_ascii_case("bearer")
            .then_some(token.trim())
    }
}

#[derive(Debug, PartialEq, Eq)]
pub enum HttpError {
    /// The request is malformed: answer 400 and close.
    Bad(&'static str),
    /// Head or body too large: answer 413 and close.
    TooLarge,
    /// A transfer encoding this server does not take: answer 501 and close.
    Unsupported,
    Io(io::ErrorKind),
}

impl From<io::Error> for HttpError {
    fn from(e: io::Error) -> Self {
        HttpError::Io(e.kind())
    }
}

/// Reads one request. `Ok(None)` when the peer closed the connection between requests.
pub fn read_request<R: BufRead>(r: &mut R) -> Result<Option<Request>, HttpError> {
    let mut head = Vec::with_capacity(512);
    loop {
        let before = head.len();
        let n = io::Read::take(&mut *r, (MAX_HEAD + 1 - head.len()) as u64)
            .read_until(b'\n', &mut head)?;
        if n == 0 {
            return if head.is_empty() {
                Ok(None)
            } else {
                Err(HttpError::Bad("connection closed in the head"))
            };
        }
        if head.len() > MAX_HEAD {
            return Err(HttpError::TooLarge);
        }
        let line = &head[before..];
        if line == b"\r\n" || line == b"\n" {
            if before == 0 {
                // Tolerate empty lines before a request line (RFC 9112 section 2.2).
                head.clear();
                continue;
            }
            break;
        }
        if !line.ends_with(b"\n") {
            return Err(HttpError::Bad("connection closed in the head"));
        }
    }
    let text = std::str::from_utf8(&head).map_err(|_| HttpError::Bad("head is not UTF-8"))?;
    let mut lines = text.split('\n').map(|l| l.strip_suffix('\r').unwrap_or(l));
    let start = lines.next().ok_or(HttpError::Bad("no request line"))?;
    let mut parts = start.split(' ');
    let (Some(method), Some(target), Some(version), None) =
        (parts.next(), parts.next(), parts.next(), parts.next())
    else {
        return Err(HttpError::Bad("bad request line"));
    };
    if version != "HTTP/1.1" && version != "HTTP/1.0" {
        return Err(HttpError::Bad("bad version"));
    }
    if method.is_empty()
        || !method.bytes().all(|b| b.is_ascii_uppercase())
        || !target.starts_with('/')
    {
        return Err(HttpError::Bad("bad request line"));
    }
    let (path, query) = target.split_once('?').unwrap_or((target, ""));
    let mut headers = Vec::new();
    for line in lines {
        if line.is_empty() {
            continue;
        }
        let (k, v) = line.split_once(':').ok_or(HttpError::Bad("bad header"))?;
        if k.is_empty() || k.bytes().any(|b| b.is_ascii_whitespace()) {
            return Err(HttpError::Bad("bad header name"));
        }
        headers.push((k.to_string(), v.trim().to_string()));
    }
    let mut req = Request {
        method: method.into(),
        path: path.into(),
        query: query.into(),
        headers,
        body: Vec::new(),
    };
    if req.header("transfer-encoding").is_some() {
        return Err(HttpError::Unsupported);
    }
    let lengths: Vec<&str> = req
        .headers
        .iter()
        .filter(|(k, _)| k.eq_ignore_ascii_case("content-length"))
        .map(|(_, v)| v.as_str())
        .collect();
    if lengths.len() > 1 {
        return Err(HttpError::Bad("several Content-Length headers"));
    }
    if let Some(len) = lengths.first() {
        if len.is_empty() || !len.bytes().all(|b| b.is_ascii_digit()) {
            return Err(HttpError::Bad("bad Content-Length"));
        }
        let len: usize = len.parse().map_err(|_| HttpError::TooLarge)?;
        let limit = if method == "PUT"
            && target == "/v1/display/wallpaper"
            && req
                .header("content-type")
                .is_some_and(|v| v.eq_ignore_ascii_case("image/jpeg"))
        {
            PHOTO_MAX
        } else {
            MAX_BODY
        };
        if len > limit {
            return Err(HttpError::TooLarge);
        }
        req.body = vec![0; len];
        r.read_exact(&mut req.body)?;
    }
    Ok(Some(req))
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Response {
    pub status: u16,
    pub content_type: &'static str,
    pub body: Vec<u8>,
}

impl Response {
    pub fn json<T: serde::Serialize>(status: u16, value: &T) -> Response {
        Response {
            status,
            content_type: "application/json",
            body: serde_json::to_vec(value).unwrap_or_default(),
        }
    }

    pub fn empty(status: u16) -> Response {
        Response {
            status,
            content_type: "application/json",
            body: Vec::new(),
        }
    }

    pub fn error(status: u16, code: &str, message: &str) -> Response {
        Response::json(
            status,
            &crate::proto::ErrorBody {
                error: code.into(),
                message: message.into(),
            },
        )
    }

    pub fn write_to<W: Write>(&self, w: &mut W, keep_alive: bool) -> io::Result<()> {
        let mut head = format!(
            "HTTP/1.1 {} {}\r\nContent-Length: {}\r\nCache-Control: no-store\r\n",
            self.status,
            reason(self.status),
            self.body.len()
        );
        if !self.body.is_empty() {
            head += &format!("Content-Type: {}\r\n", self.content_type);
        }
        head += if keep_alive {
            "Connection: keep-alive\r\n\r\n"
        } else {
            "Connection: close\r\n\r\n"
        };
        w.write_all(head.as_bytes())?;
        w.write_all(&self.body)?;
        w.flush()
    }
}

pub fn write_event_stream_head<W: Write>(w: &mut W) -> io::Result<()> {
    w.write_all(
        b"HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n",
    )?;
    w.flush()
}

pub fn write_event<W: Write>(w: &mut W, json: &str) -> io::Result<()> {
    debug_assert!(!json.contains('\n'));
    w.write_all(format!("data: {json}\n\n").as_bytes())?;
    w.flush()
}

pub fn reason(status: u16) -> &'static str {
    match status {
        200 => "OK",
        204 => "No Content",
        400 => "Bad Request",
        401 => "Unauthorized",
        403 => "Forbidden",
        404 => "Not Found",
        405 => "Method Not Allowed",
        409 => "Conflict",
        413 => "Content Too Large",
        429 => "Too Many Requests",
        500 => "Internal Server Error",
        501 => "Not Implemented",
        503 => "Service Unavailable",
        _ => "Unknown",
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::io::BufReader;

    fn parse(raw: &[u8]) -> Result<Option<Request>, HttpError> {
        read_request(&mut BufReader::new(raw))
    }

    #[test]
    fn get_with_headers_and_query() {
        let r =
            parse(b"GET /v1/state?x=1 HTTP/1.1\r\nHost: pc\r\nAuthorization: Bearer abc \r\n\r\n")
                .unwrap()
                .unwrap();
        assert_eq!(
            (r.method.as_str(), r.path.as_str(), r.query.as_str()),
            ("GET", "/v1/state", "x=1")
        );
        assert_eq!(r.bearer(), Some("abc"));
        assert!(r.keep_alive());
        assert!(r.body.is_empty());
    }

    #[test]
    fn post_body_and_two_requests_on_one_connection() {
        let raw = b"POST /v1/power HTTP/1.1\r\nContent-Length: 20\r\n\r\n{\"action\":\"sleep\"}  GET /a HTTP/1.1\r\nConnection: close\r\n\r\n";
        let mut r = BufReader::new(&raw[..]);
        let first = read_request(&mut r).unwrap().unwrap();
        assert_eq!(first.body, b"{\"action\":\"sleep\"}  ");
        let second = read_request(&mut r).unwrap().unwrap();
        assert_eq!(second.path, "/a");
        assert!(!second.keep_alive());
        assert_eq!(read_request(&mut r).unwrap(), None);
    }

    #[test]
    fn bare_newlines_and_leading_empty_line() {
        let r = parse(b"\r\nGET / HTTP/1.1\nHost: x\n\n").unwrap().unwrap();
        assert_eq!(r.header("HOST"), Some("x"));
    }

    #[test]
    fn only_wallpaper_accepts_large_jpegs() {
        let size = MAX_BODY + 1;
        let upload = |request: &str, mime: &str, count: usize| {
            let head = format!(
                "{request} HTTP/1.1\r\nContent-Type: {mime}\r\nContent-Length: {count}\r\n\r\n"
            );
            let mut raw = head.into_bytes();
            raw.resize(raw.len() + size, 0);
            parse(&raw)
        };
        let put = "PUT /v1/display/wallpaper";
        assert_eq!(
            upload(put, "image/jpeg", size).unwrap().unwrap().body.len(),
            size
        );
        for request in [
            "PUT /v1/sound/volume",
            "GET /v1/display/wallpaper",
            "PUT /v1/display/wallpaper?x",
        ] {
            assert_eq!(
                upload(request, "image/jpeg", size),
                Err(HttpError::TooLarge)
            );
        }
        assert_eq!(
            upload(put, "application/json", size),
            Err(HttpError::TooLarge)
        );
        assert_eq!(
            upload(put, "image/jpeg", PHOTO_MAX + 1),
            Err(HttpError::TooLarge)
        );
    }

    #[test]
    fn malformed_requests() {
        assert_eq!(
            parse(b"GET /\r\n\r\n"),
            Err(HttpError::Bad("bad request line"))
        );
        assert_eq!(
            parse(b"get / HTTP/1.1\r\n\r\n"),
            Err(HttpError::Bad("bad request line"))
        );
        assert_eq!(
            parse(b"GET x HTTP/1.1\r\n\r\n"),
            Err(HttpError::Bad("bad request line"))
        );
        assert_eq!(
            parse(b"GET / HTTP/2\r\n\r\n"),
            Err(HttpError::Bad("bad version"))
        );
        assert_eq!(
            parse(b"GET / HTTP/1.1\r\nNoColon\r\n\r\n"),
            Err(HttpError::Bad("bad header"))
        );
        assert_eq!(
            parse(b"GET / HTTP/1.1\r\nBad Name: x\r\n\r\n"),
            Err(HttpError::Bad("bad header name"))
        );
        assert_eq!(
            parse(b"GET / HTTP/1.1\r\nHost: x"),
            Err(HttpError::Bad("connection closed in the head"))
        );
        assert_eq!(
            parse(b"POST / HTTP/1.1\r\nContent-Length: -1\r\n\r\n"),
            Err(HttpError::Bad("bad Content-Length"))
        );
        assert_eq!(
            parse(b"POST / HTTP/1.1\r\nContent-Length: 1\r\nContent-Length: 1\r\n\r\nx"),
            Err(HttpError::Bad("several Content-Length headers"))
        );
        assert_eq!(
            parse(b"POST / HTTP/1.1\r\nTransfer-Encoding: chunked\r\n\r\n"),
            Err(HttpError::Unsupported)
        );
        assert_eq!(
            parse(b"POST / HTTP/1.1\r\nContent-Length: 10\r\n\r\nabc"),
            Err(HttpError::Io(io::ErrorKind::UnexpectedEof))
        );
    }

    #[test]
    fn oversized_requests() {
        let mut big = b"GET / HTTP/1.1\r\nX: ".to_vec();
        big.extend(std::iter::repeat_n(b'a', MAX_HEAD));
        big.extend(b"\r\n\r\n");
        assert_eq!(parse(&big), Err(HttpError::TooLarge));
        let body = format!(
            "POST / HTTP/1.1\r\nContent-Length: {}\r\n\r\n",
            MAX_BODY + 1
        );
        assert_eq!(parse(body.as_bytes()), Err(HttpError::TooLarge));
        assert_eq!(
            parse(b"POST / HTTP/1.1\r\nContent-Length: 99999999999999999999999\r\n\r\n"),
            Err(HttpError::TooLarge)
        );
    }

    #[test]
    fn response_and_events() {
        let mut out = Vec::new();
        Response::json(200, &serde_json::json!({"a": 1}))
            .write_to(&mut out, true)
            .unwrap();
        let text = String::from_utf8(out).unwrap();
        assert!(text.starts_with("HTTP/1.1 200 OK\r\nContent-Length: 7\r\n"));
        assert!(text.contains("Content-Type: application/json\r\n"));
        assert!(text.ends_with("keep-alive\r\n\r\n{\"a\":1}"));
        let mut out = Vec::new();
        Response::empty(204).write_to(&mut out, false).unwrap();
        assert!(
            String::from_utf8(out)
                .unwrap()
                .ends_with("Connection: close\r\n\r\n")
        );
        let mut out = Vec::new();
        write_event(&mut out, "{}").unwrap();
        assert_eq!(out, b"data: {}\n\n");
    }
}
