//! Wire types shared with the Kotlin :bridge module.
use crate::{
    changes::Report,
    config::Settings,
    context::Usage,
    databases::{Chat, Message, Policy, Project},
};
use jni::{
    objects::{JClass, JString},
    sys::jstring,
    JNIEnv,
};
use serde::{Deserialize, Serialize};

#[derive(Deserialize)]
#[serde(tag = "op", rename_all = "camelCase")]
pub enum Request {
    Open {
        path: String,
        plugins: String,
    },
    Refresh,
    Summarize {
        chat: i64,
        endpoint: String,
        model: String,
    },
    Diff {
        before: std::collections::BTreeMap<String, String>,
        after: std::collections::BTreeMap<String, String>,
        partial: bool,
    },
    SaveProject {
        chat: i64,
        project: Project,
    },
    Attach {
        chat: i64,
        project: Option<i64>,
    },
    ForgetProject {
        id: i64,
    },
    Context {
        chat: i64,
        policy: Policy,
    },
    Estimate {
        chat: i64,
        text: String,
    },
    Markdown {
        text: String,
    },
    Pin {
        chat: i64,
        id: i64,
        pinned: bool,
    },
    Fork {
        chat: i64,
        id: i64,
        title: String,
    },
    Poll,
    Count {
        text: String,
    },
    New,
    Select {
        id: i64,
    },
    Rename {
        text: String,
    },
    Delete,
    Configure {
        settings: Settings,
        remote: bool,
        key: Option<String>,
    },
    Send {
        text: String,
    },
    CatalogLimit {
        endpoint: String,
        model: String,
        limit: usize,
    },
    Stop,
    ToolResult {
        id: u64,
        output: String,
        report: Option<Report>,
        #[serde(default)]
        incremental: bool,
    },
    Zoom {
        percent: u16,
    },
    Models {
        endpoint: String,
        key: Option<String>,
    },
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Snapshot {
    pub active: i64,
    pub projects: Vec<Project>,
    pub policy: Policy,
    pub chats: Vec<Chat>,
    pub messages: Vec<Message>,
    pub settings: Settings,
    pub usage: Usage,
    pub remote: bool,
    pub has_key: bool,
    pub generating: Option<i64>,
    pub partial: String,
    pub elapsed: u64,
    pub command: Option<crate::provider::Command>,
    pub error: Option<String>,
}

fn handle(input: &str) -> anyhow::Result<String> {
    let request: Request = serde_json::from_str(input)?;
    if let Request::Diff {
        before,
        after,
        partial,
    } = request
    {
        return Ok(serde_json::to_string(&crate::changes::compare(
            before, after, partial,
        ))?);
    }
    if let Request::Markdown { text } = request {
        return Ok(serde_json::to_string(&crate::markdown::parse(&text))?);
    }
    if let Request::Count { text } = request {
        return Ok(crate::context::count(&text).to_string());
    }
    crate::app::dispatch(request)
}

#[no_mangle]
pub extern "system" fn Java_dev_duskcode_bridge_Native_exchange(
    mut env: JNIEnv,
    _class: JClass,
    input: JString,
) -> jstring {
    let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(
        || -> anyhow::Result<String> {
            let raw: String = env.get_string(&input)?.into();
            handle(&raw)
        },
    ))
    .unwrap_or_else(|_| Err(anyhow::anyhow!("dusk.crash")));
    match result.and_then(|s| Ok(env.new_string(s)?.into_raw())) {
        Ok(s) => s,
        Err(error) => {
            let _ = env.throw_new("java/lang/IllegalStateException", error.to_string());
            std::ptr::null_mut()
        }
    }
}
