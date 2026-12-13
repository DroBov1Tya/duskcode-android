// Adapted from duskcode projects/core/src/providers/windows.rs (MIT).
//! Context windows the catalogue does not report: the input limit of known model
//! families, and the limit a provider names when it refuses a request as too large.
//!
//! OpenAI's `/v1/models` and many compatible servers list model IDs alone, so without
//! this table a 1M model was taken at the 128k of an unknown one and compacted far too
//! early. Only families that one vendor serves are listed, as their window is a property
//! of the model: an open-weights model runs with whatever window its server gives it.

/// Input limits by ID prefix; the longest prefix that matches wins.
const KNOWN: &[(&str, u64)] = &[
    // OpenAI. The GPT-5 family takes 272k in of its 400k window.
    ("gpt-5", 272_000),
    ("gpt-5-chat", 128_000),
    ("gpt-4.1", 1_047_576),
    ("gpt-4o", 128_000),
    ("o1", 200_000),
    ("o1-mini", 128_000),
    ("o3", 200_000),
    ("o4-mini", 200_000),
    ("codex-mini", 200_000),
    // Anthropic: 1M from the 4.6 models on, 200k before.
    ("claude-", 200_000),
    ("claude-opus-4-6", 1_000_000),
    ("claude-opus-4-7", 1_000_000),
    ("claude-opus-4-8", 1_000_000),
    ("claude-opus-5", 1_000_000),
    ("claude-sonnet-4-6", 1_000_000),
    ("claude-sonnet-5", 1_000_000),
    ("claude-haiku-5", 1_000_000),
    ("claude-fable", 1_000_000),
    ("claude-mythos", 1_000_000),
    // Google.
    ("gemini-1.5-pro", 2_097_152),
    ("gemini-1.5-flash", 1_048_576),
    ("gemini-2", 1_048_576),
    ("gemini-3", 1_048_576),
    // xAI.
    ("grok-3", 131_072),
    ("grok-4", 256_000),
    ("grok-4-fast", 2_000_000),
    ("grok-4-1-fast", 2_000_000),
    ("grok-code-fast", 256_000),
];

/// The input limit of a known model family, by its ID as a provider or a proxy names it:
/// `gpt-4.1-mini-2025-04-14`, `openai/gpt-4.1`, `us.anthropic.claude-opus-4-6-v1`.
pub fn known_window(model_id: &str) -> Option<u64> {
    let id = model_id.to_ascii_lowercase();
    let mut id = id.rsplit('/').next().unwrap_or_default();
    // Cloud IDs put a region and a vendor before the name.
    if let Some(at) = id.find("claude-") {
        id = &id[at..];
    }
    KNOWN
        .iter()
        .filter(|(prefix, _)| {
            id.strip_prefix(prefix).is_some_and(|rest| {
                // `o3` is not `o30`; `claude-` and `gemini-2` end where a name may go on.
                prefix.ends_with('-') || rest.is_empty() || rest.starts_with(['-', '.', '@', ':'])
            })
        })
        .max_by_key(|(prefix, _)| prefix.len())
        .map(|(_, window)| *window)
}

/// The window a provider names in its refusal of a request as too large, in the words
/// of OpenAI, Anthropic, Gemini, vLLM, llama.cpp, Mistral and the proxies that pass
/// them on.
pub fn refused_window(words: &str) -> Option<u64> {
    let words = words.to_ascii_lowercase();
    // The number right after each phrase, or before it for Anthropic's and Mistral's.
    let after = [
        "maximum context length is",
        "maximum number of tokens allowed (",
        "available context size (",
        "context window of",
        "context length of",
    ];
    let before = ["maximum context length", "maximum"];
    if let Some(window) = after.iter().find_map(|phrase| number_after(&words, phrase)) {
        return Some(window);
    }
    // "prompt is too long: 215000 tokens > 200000 maximum"; "too large for model with
    // 32768 maximum context length".
    let at = words.find("too long").or_else(|| words.find("too large"))?;
    let rest = &words[at..];
    before
        .iter()
        .find_map(|phrase| number_before(rest, &format!(" {phrase}")))
}

fn number_after(words: &str, phrase: &str) -> Option<u64> {
    let rest = &words[words.find(phrase)? + phrase.len()..];
    let digits: String = rest
        .trim_start()
        .chars()
        .take_while(|c| c.is_ascii_digit() || *c == ',')
        .filter(char::is_ascii_digit)
        .collect();
    digits.parse().ok().filter(|tokens| *tokens > 0)
}

fn number_before(words: &str, phrase: &str) -> Option<u64> {
    let head = words[..words.find(phrase)?].trim_end();
    let start = head
        .rfind(|c: char| !(c.is_ascii_digit() || c == ','))
        .map_or(0, |at| at + 1);
    let digits: String = head[start..].chars().filter(char::is_ascii_digit).collect();
    digits.parse().ok().filter(|tokens| *tokens > 0)
}
