use anyhow::{ensure, Result};
use serde::{Deserialize, Serialize};

pub const EFFORTS: [&str; 5] = ["low", "medium", "high", "xhigh", "max"];

#[derive(Clone, Serialize, Deserialize)]
#[serde(default, rename_all = "camelCase")]
pub struct Settings {
    pub effort: String,
    pub prompt: String,
    pub send_effort: bool,
    pub remember_provider: bool,
    pub endpoint: String,
    pub remote_model: String,
    pub auto_limit: usize,
    pub limit_source: String,
    pub zoom: u16,
    pub stream: bool,
    pub output_limit: u32,
    pub timeout: u64,
    pub termux: bool,
    pub terminal_tool: bool,
    pub command_timeout: u32,
    pub steps: u32,
    #[serde(skip)]
    pub trim_at: usize,
    pub wrap_code: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Self {
            effort: "medium".into(),
            prompt: obfstr::obfstr!("Ты Duskcode, помощник разработчика. Отвечай на языке пользователя. Предлагай проверяемые изменения и кратко объясняй код. Не утверждай, что выполнил команды, если у тебя нет доступа к проекту.").to_owned(),
            send_effort: false,
            remember_provider: false,
            endpoint: String::new(),
            remote_model: String::new(),
            auto_limit: 0, limit_source:String::new(),
            zoom: 100, stream: true, output_limit:0, timeout:90,
            termux:false, terminal_tool:false, command_timeout:30, steps:0, trim_at:85, wrap_code:false,
        }
    }
}

impl Settings {
    pub fn validate(&self, remote: bool) -> Result<()> {
        ensure!(
            EFFORTS.contains(&self.effort.as_str()),
            "dusk.invalid_effort"
        );
        ensure!((65..=200).contains(&self.zoom), "dusk.invalid_zoom");
        ensure!(
            (5..=600).contains(&self.timeout) && (1..=300).contains(&self.command_timeout),
            "dusk.invalid_timeout"
        );
        ensure!(
            (self.auto_limit == 0 || self.output_limit as usize <= self.auto_limit)
                && self.steps <= 999999,
            "dusk.invalid_limits"
        );
        if remote || !self.endpoint.is_empty() {
            let url = reqwest::Url::parse(&self.endpoint)
                .map_err(|_| anyhow::anyhow!("dusk.https_required"))?;
            ensure!(
                url.scheme() == "https"
                    && url.username().is_empty()
                    && url.password().is_none()
                    && url.query().is_none()
                    && url.fragment().is_none(),
                "dusk.invalid_url"
            );
            ensure!(
                !remote || !self.remote_model.trim().is_empty(),
                "dusk.model_required"
            );
        }
        Ok(())
    }
}

pub fn init() {
    let _ = tracing_subscriber::fmt()
        .with_max_level(tracing::Level::WARN)
        .try_init();
}
