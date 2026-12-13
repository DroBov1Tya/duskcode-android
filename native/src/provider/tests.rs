use super::*;
use std::{
    io::{BufRead, BufReader, Read, Write},
    net::TcpListener,
    sync::mpsc,
    thread,
};

#[tokio::test]
async fn request_waits_for_review_and_resumes_with_tool_result() -> Result<()> {
    let listener = TcpListener::bind("127.0.0.1:0")?;
    let settings = Settings {
        endpoint: format!("http://{}", listener.local_addr()?),
        remote_model: "fixture".into(),
        terminal_tool: true,
        ..Settings::default()
    };
    let fixture = thread::spawn(move || -> Result<()> {
        for step in 0..2 {
            let (mut socket, _) = listener.accept()?;
            socket.set_read_timeout(Some(Duration::from_secs(4)))?;
            let mut input = BufReader::new(&socket);
            let mut size = 0;
            loop {
                let mut line = String::new();
                ensure!(input.read_line(&mut line)? > 0, "closed");
                if line.trim().is_empty() {
                    break;
                }
                if let Some(length) = line.to_lowercase().strip_prefix("content-length:") {
                    size = length.trim().parse()?;
                }
            }
            let mut buf = vec![0; size];
            input.read_exact(&mut buf)?;
            let body: Value = serde_json::from_slice(&buf)?;
            let (mime, payload) = if step == 0 {
                assert_eq!(body["tools"][0]["function"]["name"], "terminal");
                let call = json!({"type":"function","id":"abc","function":{"name":"terminal","arguments":"{\"command\":\"pwd\"}"}});
                (
                    "application/json",
                    json!({"choices":[{"message":{"tool_calls":[call]}}]}).to_string(),
                )
            } else {
                let last = body["messages"].as_array().unwrap().last().unwrap();
                assert_eq!(
                    last,
                    &json!({"role":"tool","tool_call_id":"abc","content":"reviewed"})
                );
                ("text/event-stream","data: {\"choices\":[{\"delta\":{\"content\":\"Готово\"}}]}\n\ndata: [DONE]\n\n".into())
            };
            write!(socket,"HTTP/1.1 200 OK\r\nContent-Type: {mime}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{payload}",payload.len())?;
        }
        Ok(())
    });
    let (tx, rx) = mpsc::channel();
    let review = thread::spawn(move || {
        let Event::Ask(command, reply) = rx.recv_timeout(Duration::from_secs(4)).unwrap() else {
            panic!("approval missing")
        };
        assert_eq!(command.text, "pwd");
        reply.send("reviewed".into()).unwrap();
        assert!(
            matches!(rx.recv_timeout(Duration::from_secs(4)),Ok(Event::Delta(text)) if text=="Готово")
        );
    });
    let client = reqwest::Client::builder()
        .no_proxy()
        .timeout(Duration::from_secs(5))
        .build()?;
    let answer = converse(&client, settings, String::new(), vec![], &tx).await?;
    assert_eq!(answer, "Готово");
    review.join().unwrap();
    fixture.join().unwrap()?;
    Ok(())
}

#[test]
fn catalog_accepts_provider_shapes_and_ignores_output_cap() {
    for field in [
        "context_window",
        "max_model_len",
        "max_input_tokens",
        "max_context_length",
        "context_length",
    ] {
        assert_eq!(
            model_entry(&json!({"id":"x",field:16384.0})).unwrap().limit,
            Some(16384)
        );
    }
    assert_eq!(
        model_entry(&json!({"id":"x","context_window":32000,"max_input_tokens":"16000"}))
            .unwrap()
            .limit,
        Some(16000)
    );
    assert_eq!(
        model_entry(&json!({"id":"x","top_provider":{"context_length":"1000000"}}))
            .unwrap()
            .limit,
        Some(1000000)
    );
    assert_eq!(
        model_entry(&json!({"id":"x","max_output_tokens":2048}))
            .unwrap()
            .limit,
        None
    );
    assert_eq!(
        crate::context::windows::refused_window(
            "This model's maximum context length is 8192 tokens"
        ),
        Some(8192)
    );
}

#[tokio::test]
async fn two_hundred_rounds_of_ordered_batches_and_stream_fragments() -> Result<()> {
    const ROUNDS: usize = 200;
    let listener = TcpListener::bind("127.0.0.1:0")?;
    let s = Settings {
        endpoint: format!("http://{}", listener.local_addr()?),
        remote_model: "fixture".into(),
        terminal_tool: true,
        auto_limit: 2600,
        ..Settings::default()
    };
    let server = thread::spawn(move || -> Result<()> {
        for round in 0..=ROUNDS {
            let (mut socket, _) = listener.accept()?;
            socket.set_read_timeout(Some(Duration::from_secs(10)))?;
            let mut input = BufReader::new(&socket);
            let mut size = 0;
            loop {
                let mut line = String::new();
                ensure!(input.read_line(&mut line)? > 0, "closed");
                if line.trim().is_empty() {
                    break;
                }
                if let Some(n) = line.to_lowercase().strip_prefix("content-length:") {
                    size = n.trim().parse()?;
                }
            }
            let mut bytes = vec![0; size];
            input.read_exact(&mut bytes)?;
            let request: Value = serde_json::from_slice(&bytes)?;
            let messages = request["messages"].as_array().unwrap();
            if round > 0 {
                let tools = &messages[messages.len() - 3..];
                assert_eq!(tools[0]["tool_calls"].as_array().unwrap().len(), 2);
                for i in 0..2 {
                    assert_eq!(
                        tools[i + 1]["tool_call_id"],
                        tools[0]["tool_calls"][i]["id"]
                    );
                    assert_eq!(
                        tools[i + 1]["content"],
                        format!("done-{}", 2 * (round - 1) + i + 1)
                    );
                }
                let mut ids = std::collections::HashSet::new();
                for m in messages.iter().filter(|m| m["role"] == "tool") {
                    assert!(ids.insert(m["tool_call_id"].to_string()));
                }
                assert!(messages.len() < 150);
            }
            let (mime, payload) = if round == ROUNDS {
                (
                    "application/json",
                    json!({"choices":[{"message":{"content":"finished"}}]}).to_string(),
                )
            } else if round % 2 == 0 {
                let first = json!({"choices":[{"delta":{"tool_calls":[
                    {"index":1,"id":"b","function":{"name":"terminal","arguments":"{\"command\":\""}},
                    {"index":0,"id":"a","function":{"name":"terminal","arguments":"{\"command\":\""}}]}}]});
                let last = json!({"choices":[{"delta":{"tool_calls":[
                    {"index":0,"function":{"arguments":format!("cmd-{}\"}}",round*2+1)}},
                    {"index":1,"function":{"arguments":format!("cmd-{}\"}}",round*2+2)}}]}}]});
                (
                    "text/event-stream",
                    format!("data: {first}\n\ndata: {last}\n\ndata: [DONE]\n\n"),
                )
            } else {
                let calls: Vec<_> = (1..=2)
                    .map(|i| {
                        json!({"type":"function","id":"a","function":{"name":"terminal",
                    "arguments":json!({"command":format!("cmd-{}",round*2+i)}).to_string()}})
                    })
                    .collect();
                (
                    "application/json",
                    json!({"choices":[{"message":{"tool_calls":calls}}]}).to_string(),
                )
            };
            write!(socket,"HTTP/1.1 200 OK\r\nContent-Type: {mime}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{payload}",payload.len())?;
        }
        Ok(())
    });
    let (tx, rx) = mpsc::channel();
    let runner = thread::spawn(move || {
        let (mut count, mut trims) = (0, 0);
        while count < 2 * ROUNDS {
            match rx.recv_timeout(Duration::from_secs(10)).unwrap() {
                Event::Ask(cmd, reply) => {
                    count += 1;
                    assert_eq!(cmd.text, format!("cmd-{count}"));
                    assert_eq!(cmd.step, count as u64);
                    assert_eq!(cmd.position, 1 + (count - 1) % 2);
                    assert_eq!(cmd.batch, 2);
                    reply.send(format!("done-{count}")).unwrap();
                }
                Event::ToolWindow(_) => trims += 1,
                _ => panic!("unexpected event"),
            }
        }
        assert!(trims > 0);
    });
    let client = reqwest::Client::builder()
        .no_proxy()
        .timeout(Duration::from_secs(10))
        .build()?;
    let result = converse(&client, s, String::new(), vec![], &tx).await?;
    assert_eq!(result, "finished");
    runner.join().unwrap();
    server.join().unwrap()?;
    Ok(())
}
