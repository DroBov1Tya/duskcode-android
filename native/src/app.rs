use crate::{
    bridge::{Request, Snapshot},
    config::Settings,
    context,
    databases::{Activity, Database, Message},
    plugins::Plugins,
    provider,
};
use anyhow::{ensure, Result};
use std::{
    sync::{
        mpsc::{self, Receiver, TryRecvError},
        Mutex, OnceLock,
    },
    time::Instant,
};
use tokio::{runtime::Runtime, task::JoinHandle};

pub(crate) enum Event {
    Ask(provider::Command, tokio::sync::oneshot::Sender<String>),
    Window(usize),
    Meter(u64, u64),
    ToolWindow(usize),
    Delta(String),
    Done(Result<String>, u64),
}

struct Turn {
    message: i64,
    root: String,
    live: usize,
    meter: Option<(u64, u64)>,
    chat: i64,
    endpoint: String,
    model: String,
    started: Instant,
    pending: Option<(provider::Command, tokio::sync::oneshot::Sender<String>)>,
    detail: String,
    partial: String,
    events: Receiver<Event>,
    task: JoinHandle<()>,
}

#[derive(serde::Serialize)]
struct Receipt {
    chat: i64,
    message: i64,
    live: usize,
    action: Activity,
}

struct App {
    runtime: Runtime,
    db: Database,
    plugins: Plugins,
    remote: bool,
    key: String,
    turn: Option<Turn>,
}

impl App {
    fn build(path: &str, plugins: String) -> Result<Self> {
        let db = Database::open(path)?;
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .enable_all()
            .build()?;
        Ok(Self {
            runtime,
            db,
            plugins: Plugins(plugins.into()),
            remote: false,
            key: String::new(),
            turn: None,
        })
    }

    fn send(&mut self, chat: i64, text: &str, mut settings: Settings) -> Result<()> {
        ensure!(self.turn.is_none(), "dusk.busy");
        ensure!(!text.is_empty(), "dusk.empty_message");
        ensure!(self.remote, "dusk.no_provider");
        let mut history = self.db.history(chat)?;
        let tokens = context::count(text);
        let project_id = self.db.project_id(chat)?;
        let project = self
            .db
            .projects()?
            .into_iter()
            .find(|p| Some(p.id) == project_id);
        let plan = context::plan(
            &settings,
            true,
            &history,
            project.as_ref(),
            &self.db.policy(chat)?,
            tokens,
        );
        ensure!(
            settings.auto_limit == 0
                || plan.usage.total() + plan.usage.reserve <= settings.auto_limit,
            "dusk.context_full"
        );
        let mut keep = plan.keep.into_iter();
        history.retain(|_| keep.next().unwrap_or(false));
        settings.trim_at = self.db.policy(chat)?.threshold;
        settings.prompt = plan.prompt;
        let root = if let Some(p) = project {
            settings.termux = p.termux;
            p.path
        } else {
            String::new()
        };
        let model = settings.remote_model.clone();
        let endpoint = settings.endpoint.clone();
        let detail = match self.plugins.text_stats(text) {
            Ok(chars) => format!("dusk.stats:{chars}:{tokens}:{model}"),
            Err(_) => model.clone(),
        };
        self.db.append(chat, "user", text, "", None)?;
        let message = self.db.last_message(chat)?;
        history.push(Message {
            actions: vec![],
            id: 0,
            pinned: false,
            role: "user".into(),
            content: text.into(),
            detail: String::new(),
            elapsed: None,
        });
        let key = self.key.clone();
        let (tx, events) = mpsc::channel();
        let started = Instant::now();
        let task = self.runtime.spawn(async move {
            let result = provider::complete(settings, key, history, &tx).await;
            let _ = tx.send(Event::Done(result, started.elapsed().as_millis() as u64));
        });
        self.turn = Some(Turn {
            message,
            root,
            live: 0,
            meter: None,
            endpoint,
            model,
            started,
            pending: None,
            chat,
            detail,
            events,
            task,
            partial: String::new(),
        });
        Ok(())
    }

    fn collect(&mut self) -> Result<Option<String>> {
        let Some(turn) = self.turn.as_mut() else {
            return Ok(None);
        };
        loop {
            match turn.events.try_recv() {
                Ok(Event::ToolWindow(tokens)) => turn.live = tokens,
                Ok(Event::Meter(input, output)) => {
                    let (a, b) = turn.meter.unwrap_or_default();
                    turn.meter = Some((a.saturating_add(input), b.saturating_add(output)));
                }
                Ok(Event::Window(limit)) => {
                    let mut settings = self.db.settings()?;
                    if settings.endpoint == turn.endpoint && settings.remote_model == turn.model {
                        settings.auto_limit = limit;
                        settings.limit_source = "server".into();
                        self.db.configure(&settings)?;
                    }
                }
                Ok(Event::Delta(s)) => turn.partial.push_str(&s),
                Ok(Event::Ask(mut command, reply)) => {
                    command.root = turn.root.clone();
                    command.message = turn.message;
                    turn.pending = Some((command, reply));
                }
                Ok(Event::Done(result, elapsed)) => {
                    let turn = self.turn.take().unwrap();
                    return match result {
                        Ok(s) => {
                            let detail = if let Some((input, output)) = turn.meter {
                                format!("dusk.meter:{input}:{output}:{}", turn.detail)
                            } else {
                                turn.detail
                            };
                            self.db
                                .append(turn.chat, "assistant", &s, &detail, Some(elapsed))?;
                            Ok(None)
                        }
                        Err(e) => Ok(Some(e.to_string())),
                    };
                }
                Err(TryRecvError::Empty) => return Ok(None),
                Err(TryRecvError::Disconnected) => {
                    self.turn = None;
                    return Ok(Some("dusk.interrupted".into()));
                }
            }
        }
    }

    fn submit(
        &mut self,
        id: u64,
        output: String,
        report: Option<crate::changes::Report>,
    ) -> Result<Receipt> {
        let turn = self
            .turn
            .as_mut()
            .ok_or_else(|| anyhow::anyhow!("dusk.finished"))?;
        let cmd = &turn
            .pending
            .as_ref()
            .filter(|(cmd, _)| cmd.id == id)
            .ok_or_else(|| anyhow::anyhow!("dusk.stale"))?
            .0;
        let action = Activity {
            command: cmd.text.clone(),
            termux: cmd.termux,
            path: cmd.root.clone(),
            output: output.chars().take(4096).collect(),
            stopped: false,
            report: report.unwrap_or_default(),
        };
        self.db.record(turn.message, &action)?;
        turn.live += context::count(&cmd.text) + context::count(&output);
        let (_, reply) = turn.pending.take().unwrap();
        reply
            .send(output)
            .map_err(|_| anyhow::anyhow!("dusk.cancelled"))?;
        Ok(Receipt {
            chat: turn.chat,
            message: turn.message,
            live: turn.live,
            action,
        })
    }

    fn run(&mut self, req: Request) -> Result<Snapshot> {
        let error = self.collect()?;
        let id = self.db.active()?;
        match req {
            Request::Open { .. } | Request::Refresh | Request::Poll => {}
            Request::SaveProject { chat, project } => {
                ensure!(chat == id && self.turn.is_none(), "dusk.busy");
                self.db.save_project(chat, project)?;
            }
            Request::Attach { chat, project } => {
                ensure!(chat == id && self.turn.is_none(), "dusk.busy");
                self.db.attach(chat, project)?;
            }
            Request::ForgetProject { id } => {
                ensure!(self.turn.is_none(), "dusk.busy");
                self.db.forget_project(id)?;
            }
            Request::Context { chat, policy } => {
                ensure!(chat == id, "dusk.stale");
                self.db.set_policy(chat, policy)?;
            }
            Request::Summarize { .. }
            | Request::Diff { .. }
            | Request::Estimate { .. }
            | Request::Markdown { .. }
            | Request::Count { .. }
            | Request::Models { .. } => {
                unreachable!()
            }
            Request::Zoom { percent } => {
                let mut s = self.db.settings()?;
                s.zoom = percent;
                s.validate(self.remote)?;
                self.db.configure(&s)?;
            }
            Request::CatalogLimit {
                endpoint,
                model,
                limit,
            } => {
                let mut s = self.db.settings()?;
                if self.remote
                    && s.endpoint == endpoint
                    && s.remote_model == model
                    && s.limit_source != "server"
                    && limit > 0
                {
                    s.auto_limit = limit;
                    s.limit_source = "catalog".into();
                    self.db.configure(&s)?;
                }
            }
            Request::ToolResult {
                id, output, report, ..
            } => {
                self.submit(id, output, report)?;
            }
            Request::Pin {
                chat,
                id: message,
                pinned,
            } => {
                ensure!(chat == id, "dusk.stale");
                self.db.pin(chat, message, pinned)?;
            }
            Request::Fork {
                chat,
                id: message,
                title,
            } => {
                ensure!(chat == id, "dusk.stale");
                self.db.fork(chat, message, &title)?;
            }
            Request::New => {
                if !self.db.history(id)?.is_empty() {
                    self.db.new_chat()?;
                }
            }
            Request::Select { id } => self.db.select(id)?,
            Request::Rename { text } => self.db.rename(id, &text)?,
            Request::Delete => {
                if self.turn.as_ref().is_some_and(|t| t.chat == id) {
                    self.turn.take().unwrap().task.abort();
                }
                self.db.delete(id)?;
            }
            Request::Configure {
                settings,
                remote,
                key,
            } => {
                let mut settings = settings;
                let previous = self.db.settings()?;
                let same = settings.endpoint == previous.endpoint
                    && settings.remote_model == previous.remote_model;
                if same && previous.limit_source == "server" {
                    settings.auto_limit = previous.auto_limit;
                    settings.limit_source = previous.limit_source.clone();
                } else if !same || settings.auto_limit == 0 {
                    settings.auto_limit = context::windows::known_window(&settings.remote_model)
                        .unwrap_or(0) as usize;
                    settings.limit_source = if settings.auto_limit > 0 {
                        "family"
                    } else {
                        ""
                    }
                    .into();
                }
                settings.validate(remote)?;
                if !remote || settings.endpoint != previous.endpoint {
                    self.key.clear();
                }
                self.db.configure(&settings)?;
                self.remote = remote;
                if let Some(key) = key.filter(|_| remote) {
                    self.key = key;
                }
            }
            Request::Send { text } => self.send(id, text.trim(), self.db.settings()?)?,
            Request::Stop => {
                if let Some(turn) = self.turn.take() {
                    turn.task.abort();
                    if let Some((cmd, _)) = turn.pending {
                        self.db.record(
                            turn.message,
                            &Activity {
                                command: cmd.text,
                                termux: cmd.termux,
                                path: cmd.root,
                                output: String::new(),
                                stopped: true,
                                report: Default::default(),
                            },
                        )?;
                    }
                    if !turn.partial.is_empty() {
                        self.db.append(
                            turn.chat,
                            "assistant",
                            &turn.partial,
                            "dusk.stopped",
                            Some(turn.started.elapsed().as_millis() as u64),
                        )?;
                    }
                }
            }
        }
        let active = self.db.active()?;
        let messages = self.db.history(active)?;
        let settings = self.db.settings()?;
        let projects = self.db.projects()?;
        let active_project = self.db.project_id(active)?;
        let policy = self.db.policy(active)?;
        let mut usage = context::plan(
            &settings,
            self.remote,
            &messages,
            projects.iter().find(|p| Some(p.id) == active_project),
            &policy,
            0,
        )
        .usage;
        usage.live = self
            .turn
            .as_ref()
            .filter(|t| t.chat == active)
            .map_or(0, |t| t.live);
        let generating = self.turn.as_ref().map(|turn| turn.chat);
        let partial = self
            .turn
            .as_ref()
            .filter(|t| t.chat == active)
            .map(|t| t.partial.clone())
            .unwrap_or_default();
        let elapsed = self
            .turn
            .as_ref()
            .map_or(0, |t| t.started.elapsed().as_millis() as u64);
        let command = self
            .turn
            .as_ref()
            .and_then(|t| t.pending.as_ref().map(|(c, _)| c.clone()));
        Ok(Snapshot {
            projects,
            policy,
            elapsed,
            command,
            active,
            chats: self.db.list()?,
            messages,
            settings,
            usage,
            remote: self.remote,
            has_key: !self.key.is_empty(),
            generating,
            partial,
            error,
        })
    }
}

pub fn dispatch(req: Request) -> Result<String> {
    static APP: OnceLock<Mutex<Option<App>>> = OnceLock::new();
    let mut app = APP
        .get_or_init(|| {
            crate::config::init();
            Mutex::new(None)
        })
        .lock()
        .map_err(|_| anyhow::anyhow!("dusk.unavailable"))?;
    if app.is_none() {
        let Request::Open { path, plugins } = &req else {
            anyhow::bail!("dusk.not_open")
        };
        *app = Some(App::build(path, plugins.clone())?);
        tracing::info!("Runtime initialized");
    }
    let mut guard = app;
    let app = guard.as_mut().unwrap();
    if let Request::Estimate { chat, text } = req {
        let id = app.db.project_id(chat)?;
        let projects = app.db.projects()?;
        let plan = context::plan(
            &app.db.settings()?,
            app.remote,
            &app.db.history(chat)?,
            projects.iter().find(|p| Some(p.id) == id),
            &app.db.policy(chat)?,
            context::count(text.trim()),
        );
        return Ok(serde_json::to_string(&plan.usage)?);
    }
    if let Request::Summarize {
        chat,
        endpoint,
        model,
    } = req
    {
        let settings = app.db.settings()?;
        ensure!(
            app.remote
                && app.turn.is_none()
                && app.db.active()? == chat
                && settings.endpoint == endpoint
                && settings.remote_model == model,
            "dusk.stale"
        );
        let (settings, history) = context::summary_input(settings, app.db.history(chat)?)?;
        let key = app.key.clone();
        let runtime = app.runtime.handle().clone();
        drop(guard);
        let response = runtime.block_on(async {
            let (tx, _events) = mpsc::channel();
            provider::complete(settings, key, history, &tx).await
        })?;
        return Ok(serde_json::to_string(&response)?);
    }
    if let Request::Models { endpoint, key } = req {
        let saved = if app.db.settings()?.endpoint == endpoint {
            app.key.clone()
        } else {
            String::new()
        };
        let runtime = app.runtime.handle().clone();
        drop(guard);
        let task = runtime.spawn(provider::models(endpoint, key.unwrap_or(saved)));
        return Ok(serde_json::to_string(&runtime.block_on(task)??)?);
    }
    // Long turns append just the new step. Re-reading the entire transcript and all
    // previous patches on each tool response would make the transfer quadratic.
    if let Request::ToolResult {
        id,
        output,
        report,
        incremental: true,
    } = req
    {
        return Ok(serde_json::to_string(&app.submit(id, output, report)?)?);
    }
    // A progress tick should never load or tokenize the entire history again.
    if matches!(req, Request::Poll) {
        let error = app.collect()?;
        if let Some(turn) = &app.turn {
            return Ok(serde_json::to_string(
                &serde_json::json!({"partial":turn.partial,"live":turn.live,"elapsed":turn.started.elapsed().as_millis() as u64,"command":turn.pending.as_ref().map(|(c,_)|c)}),
            )?);
        }
        let mut snapshot = app.run(Request::Refresh)?;
        snapshot.error = error;
        return Ok(serde_json::to_string(
            &serde_json::json!({"snapshot":snapshot}),
        )?);
    }
    Ok(serde_json::to_string(&app.run(req)?)?)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn fixture() -> App {
        App::build(":memory:", String::new()).unwrap()
    }
    #[test]
    fn incremental_receipt_stays_local_and_stale_results_are_rejected() -> Result<()> {
        let mut app = fixture();
        let chat = app.db.active()?;
        app.db.append(chat, "user", "task", "", None)?;
        let message = app.db.last_message(chat)?;
        let (tx, events) = mpsc::channel();
        let (reply, rx) = tokio::sync::oneshot::channel();
        app.turn = Some(Turn {
            message,
            root: "demo".into(),
            live: 0,
            meter: None,
            chat,
            model: "test".into(),
            endpoint: "https://example.test".into(),
            started: Instant::now(),
            pending: None,
            detail: String::new(),
            partial: String::new(),
            events,
            task: app.runtime.spawn(async {}),
        });
        tx.send(Event::Ask(
            provider::Command {
                id: 12,
                text: "sample".into(),
                server: "https://example.test".into(),
                termux: true,
                timeout: 10,
                root: String::new(),
                message: 0,
                step: 2,
                position: 2,
                batch: 2,
            },
            reply,
        ))
        .unwrap();
        let cmd = app.run(Request::Refresh)?.command.unwrap();
        assert_eq!(cmd.message, message);
        assert_eq!(cmd.root, "demo");
        assert!(app.submit(11, "wrong".into(), None).is_err());
        let report = crate::changes::Report {
            elapsed: 20,
            code: Some(0),
            changes: Some(crate::changes::compare(
                Default::default(),
                std::collections::BTreeMap::from([("app.txt".into(), "private diff".into())]),
                false,
            )),
        };
        let result = app.submit(12, "approved output".into(), Some(report))?;
        assert_eq!(app.runtime.block_on(rx)?, "approved output");
        assert!(app.submit(12, "duplicate".into(), None).is_err());
        assert_eq!(
            result.action.report.changes.unwrap().files[0].path,
            "app.txt"
        );
        tx.send(Event::Meter(100, 8)).unwrap();
        tx.send(Event::Meter(180, 15)).unwrap();
        tx.send(Event::Done(Ok("done".into()), 200)).unwrap();
        let saved = app.run(Request::Refresh)?;
        assert_eq!(saved.messages[0].actions.len(), 1);
        assert_eq!(saved.messages[1].detail, "dusk.meter:280:23:");
        Ok(())
    }

    #[test]
    fn offline_never_fabricates_an_answer() -> Result<()> {
        let mut app = fixture();
        let initial = app.run(Request::Refresh)?;
        assert!(initial.messages.is_empty());
        assert!(app
            .run(Request::Send {
                text: "Привет".into()
            })
            .is_err());
        assert!(app.db.history(initial.active)?.is_empty());
        app.db
            .append(initial.active, "user", "Сохранить", "", None)?;
        let chat = app.run(Request::New)?;
        assert_ne!(chat.active, initial.active);
        assert_eq!(app.run(Request::Delete)?.active, initial.active);
        assert_eq!(app.run(Request::Delete)?.messages.len(), 0);
        Ok(())
    }

    #[test]
    fn model_change_and_server_limit() -> Result<()> {
        let mut app = fixture();
        let mut settings = Settings {
            endpoint: "https://example.org/v1".into(),
            remote_model: "gpt-4o".into(),
            ..Settings::default()
        };
        let known = app.run(Request::Configure {
            settings: settings.clone(),
            remote: true,
            key: None,
        })?;
        assert_eq!(known.settings.auto_limit, 128000);
        let small = app.run(Request::CatalogLimit {
            endpoint: settings.endpoint.clone(),
            model: settings.remote_model.clone(),
            limit: 256,
        })?;
        assert_eq!(small.settings.auto_limit, 256);
        assert!(app
            .run(Request::Send {
                text: "large ".repeat(500)
            })
            .is_err());
        settings.remote_model = "unknown".into();
        let changed = app.run(Request::Configure {
            settings,
            remote: true,
            key: None,
        })?;
        assert_eq!(changed.settings.auto_limit, 0);
        Ok(())
    }
    #[test]
    fn key_is_not_serialized_or_reused_for_a_different_server() -> Result<()> {
        let mut app = fixture();
        let mut settings = app.db.settings()?;
        settings.remote_model = "llm".into();
        for bad in [
            "http://example.org",
            "https://user:key@example.org",
            "https://example.org/?key=secret",
        ] {
            settings.endpoint = bad.into();
            assert!(settings.validate(true).is_err());
        }
        settings.endpoint = "https://example.org/v1".into();
        let state = app.run(Request::Configure {
            settings: settings.clone(),
            remote: true,
            key: Some("private-test-key".into()),
        })?;
        assert!(state.has_key);
        assert!(!serde_json::to_string(&state)?.contains("private-test-key"));
        settings.endpoint = "https://example.com/v1".into();
        assert!(
            !app.run(Request::Configure {
                settings,
                remote: true,
                key: None
            })?
            .has_key
        );
        Ok(())
    }
}
