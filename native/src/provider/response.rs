use super::*;
const MAX: usize = 4 * 1024 * 1024;

pub(super) async fn json_body(mut resp: reqwest::Response) -> Result<Value> {
    let mut data = Vec::new();
    while let Some(chunk) = resp.chunk().await? {
        ensure!(data.len() + chunk.len() <= MAX, "dusk.too_large");
        data.extend_from_slice(&chunk);
    }
    Ok(serde_json::from_slice(&data)?)
}

#[derive(Default)]
pub(super) struct Completion {
    pub text: String,
    pub calls: Vec<Value>,
}

fn meter(v: &Value, tx: &Sender<Event>) {
    if let (Some(input), Some(output)) = (
        v["usage"]["prompt_tokens"].as_u64(),
        v["usage"]["completion_tokens"].as_u64(),
    ) {
        let _ = tx.send(Event::Meter(input, output));
    }
}

impl Completion {
    fn line(&mut self, line: &[u8], tx: &Sender<Event>) -> Result<bool> {
        let Some(data) = std::str::from_utf8(line)?.trim().strip_prefix("data:") else {
            return Ok(false);
        };
        if data.trim() == "[DONE]" {
            return Ok(true);
        }
        let v: Value = serde_json::from_str(data)?;
        ensure!(v["error"].is_null(), "dusk.generation");
        meter(&v, tx);
        let delta = &v["choices"][0]["delta"];
        if let Some(text) = delta["content"].as_str().filter(|s| !s.is_empty()) {
            self.text.push_str(text);
            tx.send(Event::Delta(text.into()))
                .map_err(|_| anyhow!("dusk.stopped"))?;
        }
        if let Some(calls) = delta["tool_calls"].as_array() {
            for (pos, call) in calls.iter().enumerate() {
                let index = call["index"].as_u64().unwrap_or(pos as u64);
                ensure!(index <= 65535, "dusk.invalid_command");
                let index = index as usize;
                if index >= self.calls.len() {
                    self.calls.resize(index + 1, Value::Null);
                }
                let dest = &mut self.calls[index];
                if dest.is_null() {
                    *dest =
                        json!({"type":"function","id":"","function":{"name":"","arguments":""}});
                }
                if let Some(id) = call["id"].as_str() {
                    if !id.is_empty() {
                        dest["id"] = json!(id);
                    }
                }
                for field in ["name", "arguments"] {
                    if let Some(fragment) = call["function"][field].as_str() {
                        let prefix = dest["function"][field].as_str().unwrap_or_default();
                        dest["function"][field] = json!(format!("{prefix}{fragment}"));
                    }
                }
            }
        }
        Ok(false)
    }
}

pub(super) async fn read(mut resp: reqwest::Response, tx: &Sender<Event>) -> Result<Completion> {
    let stream = resp
        .headers()
        .get("content-type")
        .and_then(|v| v.to_str().ok())
        .is_some_and(|v| v.starts_with("text/event-stream"));
    if !stream {
        let data = json_body(resp).await?;
        meter(&data, tx);
        let message = &data["choices"][0]["message"];
        return Ok(Completion {
            text: message["content"].as_str().unwrap_or_default().into(),
            calls: message["tool_calls"]
                .as_array()
                .cloned()
                .unwrap_or_default(),
        });
    }
    let mut result = Completion::default();
    let mut buffer = Vec::new();
    let mut size = 0;
    while let Some(chunk) = resp.chunk().await? {
        size += chunk.len();
        ensure!(size <= MAX, "dusk.too_large");
        for b in chunk {
            if b == b'\n' {
                if result.line(&buffer, tx)? {
                    return Ok(result);
                }
                buffer.clear();
            } else {
                buffer.push(b);
            }
        }
    }
    ensure!(result.line(&buffer, tx)?, "dusk.stream_failed");
    Ok(result)
}

#[test]
fn merges_stream_fragments() -> Result<()> {
    let (tx, rx) = std::sync::mpsc::channel();
    let mut c = Completion::default();
    for delta in [
        json!({"content":"Тест"}),
        json!({"tool_calls":[{"index":0,"id":"a","function":{"name":"terminal","arguments":"{"}}]}),
        json!({"tool_calls":[{"index":0,"function":{"arguments":"}"}}]}),
    ] {
        c.line(
            format!("data: {}", json!({"choices":[{"delta":delta}]})).as_bytes(),
            &tx,
        )?;
    }
    assert_eq!(c.calls[0]["function"]["arguments"], "{}");
    assert!(matches!(rx.recv()?,Event::Delta(text) if text=="Тест"));
    assert!(c.line(b"data: [DONE]", &tx)?);
    Ok(())
}
