//! Minimal JSON writer (no dependencies, keeps the library small).

use std::fmt::Write;

pub struct Json {
    buf: String,
    need_comma: Vec<bool>,
    after_key: bool,
}

impl Json {
    pub fn object() -> Json {
        Json { buf: String::from("{"), need_comma: vec![false], after_key: false }
    }

    fn sep(&mut self) {
        if self.after_key {
            self.after_key = false;
            return;
        }
        if let Some(n) = self.need_comma.last_mut() {
            if *n {
                self.buf.push(',');
            }
            *n = true;
        }
    }

    fn raw_str(&mut self, s: &str) {
        self.buf.push('"');
        // Runs that need no escaping are copied whole: a rendered sheet is
        // tens of thousands of short strings, almost none with an escape.
        let mut start = 0;
        for (i, b) in s.bytes().enumerate() {
            let esc = match b {
                b'"' => "\\\"",
                b'\\' => "\\\\",
                b'\n' => "\\n",
                b'\r' => "\\r",
                b'\t' => "\\t",
                0..=0x1f => "",
                _ => continue,
            };
            self.buf.push_str(&s[start..i]);
            if esc.is_empty() {
                let _ = write!(self.buf, "\\u{:04x}", b);
            } else {
                self.buf.push_str(esc);
            }
            start = i + 1;
        }
        self.buf.push_str(&s[start..]);
        self.buf.push('"');
    }

    pub fn key(&mut self, k: &str) -> &mut Self {
        self.sep();
        self.raw_str(k);
        self.buf.push(':');
        self.after_key = true;
        self
    }

    pub fn string(&mut self, s: &str) -> &mut Self {
        self.sep();
        self.raw_str(s);
        self
    }

    pub fn int(&mut self, v: i64) -> &mut Self {
        self.sep();
        // A rendered sheet writes a line kind or span style (0..7) per span.
        if (0..10).contains(&v) {
            self.buf.push((b'0' + v as u8) as char);
        } else {
            let _ = write!(self.buf, "{v}");
        }
        self
    }

    pub fn bool(&mut self, v: bool) -> &mut Self {
        self.sep();
        self.buf.push_str(if v { "true" } else { "false" });
        self
    }

    pub fn begin_array(&mut self) -> &mut Self {
        self.sep();
        self.buf.push('[');
        self.need_comma.push(false);
        self
    }

    pub fn end_array(&mut self) -> &mut Self {
        self.need_comma.pop();
        self.buf.push(']');
        self
    }

    pub fn begin_object(&mut self) -> &mut Self {
        self.sep();
        self.buf.push('{');
        self.need_comma.push(false);
        self
    }

    pub fn end_object(&mut self) -> &mut Self {
        self.need_comma.pop();
        self.buf.push('}');
        self
    }

    pub fn finish(mut self) -> String {
        self.buf.push('}');
        self.buf
    }
}

/// A parsed JSON value. Only reading is needed (a site's embedded data), so
/// numbers are kept as f64 and objects as a list of pairs, in order.
#[derive(Debug, Clone, PartialEq)]
pub enum Value {
    Null,
    Bool(bool),
    Num(f64),
    Str(String),
    Arr(Vec<Value>),
    Obj(Vec<(String, Value)>),
}

impl Value {
    pub fn get(&self, key: &str) -> Option<&Value> {
        match self {
            Value::Obj(kv) => kv.iter().find(|(k, _)| k == key).map(|(_, v)| v),
            _ => None,
        }
    }

    pub fn str(&self) -> &str {
        match self {
            Value::Str(s) => s,
            _ => "",
        }
    }

    pub fn num(&self) -> f64 {
        match self {
            Value::Num(n) => *n,
            Value::Str(s) => s.trim().parse().unwrap_or(0.0),
            _ => 0.0,
        }
    }

    pub fn items(&self) -> &[Value] {
        match self {
            Value::Arr(a) => a,
            _ => &[],
        }
    }
}

/// Parses one JSON document. None when it is not valid JSON.
pub fn parse(s: &str) -> Option<Value> {
    let mut p = Parser { s: s.as_bytes(), i: 0, src: s };
    let v = p.value(0)?;
    p.ws();
    (p.i == p.s.len()).then_some(v)
}

struct Parser<'a> {
    s: &'a [u8],
    src: &'a str,
    i: usize,
}

impl Parser<'_> {
    fn ws(&mut self) {
        while self.i < self.s.len() && matches!(self.s[self.i], b' ' | b'\n' | b'\r' | b'\t') {
            self.i += 1;
        }
    }

    fn eat(&mut self, lit: &str) -> bool {
        if self.s[self.i..].starts_with(lit.as_bytes()) {
            self.i += lit.len();
            true
        } else {
            false
        }
    }

    fn value(&mut self, depth: usize) -> Option<Value> {
        if depth > 200 {
            return None;
        }
        self.ws();
        match *self.s.get(self.i)? {
            b'{' => {
                self.i += 1;
                let mut kv = Vec::new();
                self.ws();
                if self.eat("}") {
                    return Some(Value::Obj(kv));
                }
                loop {
                    self.ws();
                    if !self.eat("\"") {
                        return None;
                    }
                    let k = self.string()?;
                    self.ws();
                    if !self.eat(":") {
                        return None;
                    }
                    let v = self.value(depth + 1)?;
                    kv.push((k, v));
                    self.ws();
                    if self.eat(",") {
                        continue;
                    }
                    return self.eat("}").then_some(Value::Obj(kv));
                }
            }
            b'[' => {
                self.i += 1;
                let mut a = Vec::new();
                self.ws();
                if self.eat("]") {
                    return Some(Value::Arr(a));
                }
                loop {
                    a.push(self.value(depth + 1)?);
                    self.ws();
                    if self.eat(",") {
                        continue;
                    }
                    return self.eat("]").then_some(Value::Arr(a));
                }
            }
            b'"' => {
                self.i += 1;
                self.string().map(Value::Str)
            }
            b't' if self.eat("true") => Some(Value::Bool(true)),
            b'f' if self.eat("false") => Some(Value::Bool(false)),
            b'n' if self.eat("null") => Some(Value::Null),
            _ => {
                let start = self.i;
                while self.i < self.s.len() && matches!(self.s[self.i], b'-' | b'+' | b'.' | b'e' | b'E' | b'0'..=b'9') {
                    self.i += 1;
                }
                self.src[start..self.i].parse().ok().map(Value::Num)
            }
        }
    }

    /// The rest of a string whose opening quote was just read.
    fn string(&mut self) -> Option<String> {
        let mut out = String::new();
        loop {
            // Copy the plain run up to the next quote or backslash in one go.
            let run = self.s[self.i..].iter().position(|&b| b == b'"' || b == b'\\')?;
            out.push_str(&self.src[self.i..self.i + run]);
            self.i += run;
            if self.s[self.i] == b'"' {
                self.i += 1;
                return Some(out);
            }
            self.i += 1;
            let c = *self.s.get(self.i)?;
            self.i += 1;
            match c {
                b'n' => out.push('\n'),
                b'r' => out.push('\r'),
                b't' => out.push('\t'),
                b'b' | b'f' => {}
                b'u' => {
                    let mut code = self.hex4()?;
                    if (0xD800..0xDC00).contains(&code) && self.eat("\\u") {
                        let low = self.hex4()?;
                        code = 0x10000 + ((code - 0xD800) << 10) + (low.wrapping_sub(0xDC00) & 0x3FF);
                    }
                    out.push(char::from_u32(code).unwrap_or('\u{fffd}'));
                }
                other => out.push(other as char),
            }
        }
    }

    fn hex4(&mut self) -> Option<u32> {
        let h = self.src.get(self.i..self.i + 4)?;
        self.i += 4;
        u32::from_str_radix(h, 16).ok()
    }
}

#[cfg(test)]
mod tests {
    #[test]
    fn parses() {
        let v = super::parse(r#" {"a":[1,-2.5e1,"x\"yé🎸"],"b":{"c":null,"d":true},"e":[]} "#).unwrap();
        assert_eq!(v.get("a").unwrap().items()[1].num(), -25.0);
        assert_eq!(v.get("a").unwrap().items()[2].str(), "x\"yé🎸");
        assert_eq!(v.get("b").unwrap().get("d"), Some(&super::Value::Bool(true)));
        assert!(super::parse("{\"a\":1,}").is_none());
        assert!(super::parse("[1] x").is_none());
    }

    #[test]
    fn writes() {
        let mut j = super::Json::object();
        j.key("a").int(1);
        j.key("b").begin_array();
        j.string("x\"y").bool(true);
        j.begin_object();
        j.key("c").string("é");
        j.end_object();
        j.end_array();
        assert_eq!(j.finish(), r#"{"a":1,"b":["x\"y",true,{"c":"é"}]}"#);
    }
}
