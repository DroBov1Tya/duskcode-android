use crate::{config::Settings, databases::Message};
use anyhow::{anyhow, ensure, Result};
use serde_json::{json, Value};
use std::time::Duration;

fn body(s: &Settings, history: &[Message]) -> Value {
    let mut messages = vec![];
    if !s.prompt.is_empty() {
        messages.push(json!({"role":"system","content":s.prompt}));
    }
    for message in history {
        messages.push(json!({"role":message.role,"content":message.content}));
    }
    let mut request = json!({"model":s.remote_model,"messages":messages});
    if s.stream {
        request["stream"] = json!(true);
    }
    if s.terminal_tool {
        request["tools"] = tools(s.termux);
    }
    if s.output_limit > 0 {
        request["max_completion_tokens"] = json!(s.output_limit);
    }
    if s.send_effort {
        request["reasoning_effort"] = json!(s.effort);
    }
    request
}

mod response;
use crate::app::Event;
use std::sync::{
    atomic::{AtomicU64, Ordering},
    mpsc::Sender,
};

#[derive(serde::Serialize, Clone)]
pub struct Command {
    pub id: u64,
    pub text: String,
    pub server: String,
    pub termux: bool,
    pub timeout: u32,
    pub root: String,
    pub message: i64,
    pub step: u64,
    pub position: usize,
    pub batch: usize,
}

pub fn tools(termux: bool) -> Value {
    let environment = if termux {
        "Termux bash in the selected working directory"
    } else {
        "Android /system/bin/sh in the selected working directory"
    };
    json!([{"type":"function","function":{
        "name":"terminal",
        "description":format!("Run one noninteractive command in {environment}. Multiple calls execute in order, each in a fresh shell. The app handles permissions. Use relative paths and do not request secrets."),
        "parameters":{"type":"object","properties":{"command":{"type":"string"}},"required":["command"],"additionalProperties":false}
    }}])
}

fn client(timeout: u64) -> Result<reqwest::Client> {
    Ok(reqwest::Client::builder()
        .https_only(true)
        .redirect(reqwest::redirect::Policy::none())
        .timeout(Duration::from_secs(timeout))
        .build()?)
}

async fn send(
    mut request: reqwest::RequestBuilder,
    key: &str,
    events: Option<&Sender<Event>>,
) -> Result<reqwest::Response> {
    if !key.is_empty() {
        request = request.bearer_auth(key);
    }
    let response = request.send().await.map_err(|e| {
        if e.is_timeout() {
            anyhow!("dusk.server_timeout")
        } else {
            anyhow!("dusk.connection")
        }
    })?;
    if let Some(tx) = events.filter(|_| matches!(response.status().as_u16(), 400 | 413 | 422)) {
        let status = response.status().as_u16();
        if let Ok(data) = response::json_body(response).await {
            let message = data["error"]["message"].as_str().unwrap_or_default();
            if let Some(n) =
                crate::context::windows::refused_window(message).filter(|n| *n <= i32::MAX as u64)
            {
                let _ = tx.send(Event::Window(n as usize));
                anyhow::bail!("dusk.window:{n}");
            }
        }
        anyhow::bail!("dusk.http:{status}");
    }
    ensure!(
        response.status().is_success(),
        "dusk.status:{}",
        response.status().as_u16()
    );
    Ok(response)
}

#[derive(serde::Serialize)]
pub struct Model {
    pub id: String,
    pub limit: Option<usize>,
}
fn model_entry(model: &Value) -> Option<Model> {
    let id = model["id"].as_str()?.trim();
    if id.is_empty() {
        return None;
    }
    let limit = [
        model,
        &model["top_provider"],
        &model["meta"],
        &model["capabilities"],
    ]
    .into_iter()
    .find_map(|obj| {
        [
            "max_input_tokens",
            "context_length",
            "context_window",
            "max_context_length",
            "max_model_len",
            "context_size",
            "max_position_embeddings",
        ]
        .iter()
        .find_map(|k| {
            let n = obj[*k]
                .as_f64()
                .or_else(|| obj[*k].as_str()?.trim().parse::<f64>().ok())?;
            (n.fract() == 0.0 && n > 0.0 && n <= i32::MAX as f64).then_some(n as usize)
        })
    });
    Some(Model {
        id: id.to_owned(),
        limit,
    })
}

pub async fn models(endpoint: String, key: String) -> Result<Vec<Model>> {
    Settings {
        endpoint: endpoint.clone(),
        remote_model: "probe".into(),
        ..Settings::default()
    }
    .validate(true)?;
    let resp = send(
        client(15)?.get(format!("{}/models", endpoint.trim_end_matches('/'))),
        &key,
        None,
    )
    .await?;
    let data = response::json_body(resp).await?;
    let mut ids: Vec<_> = data["data"]
        .as_array()
        .ok_or_else(|| anyhow!("dusk.catalog"))?
        .iter()
        .filter_map(model_entry)
        .collect();
    ids.sort_by(|a, b| a.id.cmp(&b.id));
    ids.dedup_by(|a, b| a.id == b.id);
    ensure!(!ids.is_empty(), "dusk.empty_catalog");
    Ok(ids)
}

pub async fn complete(
    s: Settings,
    key: String,
    history: Vec<Message>,
    tx: &Sender<Event>,
) -> Result<String> {
    let client = client(s.timeout)?;
    converse(&client, s, key, history, tx).await
}

async fn converse(
    client: &reqwest::Client,
    s: Settings,
    key: String,
    history: Vec<Message>,
    tx: &Sender<Event>,
) -> Result<String> {
    static NEXT: AtomicU64 = AtomicU64::new(1);
    let url = format!("{}/chat/completions", s.endpoint.trim_end_matches('/'));
    let mut request = body(&s, &history);
    let mut answer = String::new();
    let mut step = 0u64;
    let mut ids = std::collections::HashSet::new();
    let mut window = ToolWindow::new(&request);
    loop {
        let resp = send(client.post(&url).json(&request), &key, Some(tx)).await?;
        let mut result = response::read(resp, tx).await?;
        answer.push_str(&result.text);
        if result.calls.is_empty() {
            ensure!(!answer.trim().is_empty(), "dusk.empty_response");
            return Ok(answer);
        }
        ensure!(s.terminal_tool, "dusk.unknown_tool");
        // Validate the entire batch before starting any command. Providers
        // sometimes reuse call_0, even on consecutive rounds.
        let texts = result
            .calls
            .iter()
            .map(command_text)
            .collect::<Result<Vec<_>>>()?;
        let batch = texts.len();
        for (i, call) in result.calls.iter_mut().enumerate() {
            let original = call["id"].as_str().unwrap_or_default();
            if original.is_empty() || !ids.insert(original.to_owned()) {
                let mut id = format!("dusk_{}", step + i as u64 + 1);
                while !ids.insert(id.clone()) {
                    id.push('_');
                }
                call["id"] = json!(id);
            }
        }
        let mut group =
            vec![json!({"role":"assistant","content":result.text,"tool_calls":result.calls})];
        for (i, text) in texts.into_iter().enumerate() {
            step += 1;
            let (reply, rx) = tokio::sync::oneshot::channel();
            let cmd = Command {
                id: NEXT.fetch_add(1, Ordering::Relaxed),
                text,
                server: s.endpoint.clone(),
                termux: s.termux,
                timeout: s.command_timeout,
                root: String::new(),
                message: 0,
                step,
                position: i + 1,
                batch,
            };
            tx.send(Event::Ask(cmd, reply))
                .map_err(|_| anyhow!("dusk.stopped"))?;
            let output = rx.await?;
            group
                .push(json!({"role":"tool","tool_call_id":result.calls[i]["id"],"content":output}));
        }
        let trimmed = window.push(&mut request, group, &s)?;
        if trimmed {
            let _ = tx.send(Event::ToolWindow(window.cost));
        }
        if !result.text.is_empty() {
            answer.push_str("\n\n");
            tx.send(Event::Delta("\n\n".into())).ok();
        }
    }
}

fn command_text(call: &Value) -> Result<String> {
    ensure!(call["function"]["name"] == "terminal", "dusk.unknown_tool");
    let args: Value = serde_json::from_str(call["function"]["arguments"].as_str().unwrap_or(""))?;
    let text = args["command"]
        .as_str()
        .ok_or_else(|| anyhow!("dusk.missing_command"))?;
    ensure!(!text.trim().is_empty() && text.len()<=8192 && !text.chars().any(|c| (c.is_control() && c!='\n') || matches!(c,'\u{202a}'..='\u{202e}'|'\u{2066}'..='\u{2069}'|'\u{200b}'..='\u{200f}')),"dusk.invalid_command");
    Ok(text.into())
}

// Keep assistant/tool envelopes atomic when sliding the working window.
// Count each round once instead of re-tokenizing every prior result.
struct ToolWindow {
    start: usize,
    base: usize,
    cost: usize,
    rounds: std::collections::VecDeque<(usize, usize)>,
}
impl ToolWindow {
    fn new(request: &Value) -> Self {
        Self {
            start: request["messages"].as_array().unwrap().len(),
            base: crate::context::count(&request.to_string()),
            cost: 0,
            rounds: Default::default(),
        }
    }
    fn push(&mut self, request: &mut Value, group: Vec<Value>, s: &Settings) -> Result<bool> {
        let tokens = crate::context::count(&serde_json::to_string(&group)?);
        let messages = request["messages"].as_array_mut().unwrap();
        self.rounds.push_back((group.len(), tokens));
        self.cost += tokens;
        messages.extend(group);
        let hard = if s.auto_limit == 0 {
            usize::MAX
        } else {
            s.auto_limit.saturating_sub(s.output_limit as usize)
        };
        let soft = if s.trim_at == 0 {
            usize::MAX
        } else if s.auto_limit == 0 {
            self.base + 64000
        } else {
            hard.min(s.auto_limit * s.trim_at / 100)
        };
        let mut removed = 0;
        while self.rounds.len() > 1 && self.base + self.cost > soft {
            let (len, tokens) = self.rounds.pop_front().unwrap();
            self.cost -= tokens;
            removed += len;
        }
        if removed > 0 {
            messages.drain(self.start..self.start + removed);
        }
        ensure!(self.base + self.cost <= hard, "dusk.result_too_large");
        Ok(removed > 0)
    }
}
#[test]
fn request_omits_local_metadata_and_optional_effort() {
    let mut s = Settings {
        remote_model: "my-model".into(),
        ..Settings::default()
    };
    let history = [Message {
        actions: vec![crate::databases::Activity {
            command: "local command".into(),
            output: "local preview".into(),
            path: "private root".into(),
            stopped: false,
            termux: true,
            report: Default::default(),
        }],
        id: 1,
        pinned: true,
        role: "user".into(),
        content: "hi".into(),
        detail: "local".into(),
        elapsed: None,
    }];
    let payload = body(&s, &history);
    assert_eq!(payload["messages"][0]["content"], s.prompt);
    assert_eq!(
        payload["messages"][1],
        json!({"role":"user","content":"hi"})
    );
    assert!(payload.get("reasoning_effort").is_none());
    s.send_effort = true;
    assert_eq!(body(&s, &history)["reasoning_effort"], "medium");
}

#[cfg(test)]
mod tests;
