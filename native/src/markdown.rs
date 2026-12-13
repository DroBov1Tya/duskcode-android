//! Parse display text outside the application lock. Never interpret HTML or fetch media.
use pulldown_cmark::{CodeBlockKind, Event, Options, Parser, Tag, TagEnd};
use serde::Serialize;
use std::mem;

#[derive(Serialize, Default, Debug)]
pub struct Run {
    text: String,
    bold: bool,
    italic: bool,
    strike: bool,
    code: bool,
    link: Option<String>,
}

#[derive(Serialize, Default, Debug)]
pub struct Block {
    kind: &'static str,
    runs: Vec<Run>,
    marker: String,
    indent: usize,
    quote: bool,
    level: u8,
    language: String,
    rows: Vec<Vec<Vec<Run>>>,
}

#[derive(Default)]
struct Document {
    blocks: Vec<Block>,
    current: Block,
    lists: Vec<Option<u64>>,
    quotes: usize,
    bold: usize,
    italic: usize,
    strike: usize,
    link: Option<String>,
}

impl Document {
    fn finish(&mut self) {
        let mut block = mem::take(&mut self.current);
        if block.kind.is_empty() {
            if block.runs.is_empty() {
                return;
            }
            block.kind = "text";
        }
        block.indent = self.lists.len().saturating_sub(1).min(6);
        block.quote = self.quotes > 0;
        self.blocks.push(block);
    }

    fn text(&mut self, text: &str, code: bool) {
        let runs = &mut self.current.runs;
        let style = (self.bold > 0, self.italic > 0, self.strike > 0, code);
        if let Some(last) = runs.last_mut() {
            if (last.bold, last.italic, last.strike, last.code) == style && last.link == self.link {
                last.text.push_str(text);
                return;
            }
        }
        runs.push(Run {
            text: text.into(),
            bold: style.0,
            italic: style.1,
            strike: style.2,
            code,
            link: self.link.clone(),
        });
    }

    fn push(&mut self, event: Event<'_>) {
        match event {
            Event::Start(tag) => match tag {
                Tag::Strong => self.bold += 1,
                Tag::Emphasis => self.italic += 1,
                Tag::Strikethrough => self.strike += 1,
                Tag::Link { dest_url, .. } => {
                    self.link = reqwest::Url::parse(&dest_url)
                        .ok()
                        .filter(|url| {
                            matches!(url.scheme(), "http" | "https")
                                && url.has_host()
                                && url.username().is_empty()
                                && url.password().is_none()
                                && url.as_str().len() <= 4096
                        })
                        .map(|u| u.to_string());
                }
                Tag::Heading { level, .. } => self.current.level = level as u8,
                Tag::BlockQuote(_) => {
                    self.finish();
                    self.quotes += 1;
                }
                Tag::List(first) => {
                    self.finish();
                    self.lists.push(first);
                }
                Tag::Item => {
                    self.finish();
                    self.current.marker = if let Some(Some(n)) = self.lists.last_mut() {
                        let label = format!("{n}.");
                        *n = n.saturating_add(1);
                        label
                    } else {
                        "•".into()
                    };
                }
                Tag::CodeBlock(kind) => {
                    self.current.kind = "code";
                    if let CodeBlockKind::Fenced(info) = kind {
                        self.current.language = info
                            .split_whitespace()
                            .next()
                            .unwrap_or_default()
                            .chars()
                            .take(32)
                            .collect();
                    }
                }
                Tag::Table(_) => self.current.kind = "table",
                Tag::TableHead | Tag::TableRow => self.current.rows.push(Vec::new()),
                _ => {}
            },
            Event::End(tag) => match tag {
                TagEnd::Strong => self.bold -= 1,
                TagEnd::Emphasis => self.italic -= 1,
                TagEnd::Strikethrough => self.strike -= 1,
                TagEnd::Link => self.link = None,
                TagEnd::BlockQuote(_) => {
                    self.finish();
                    self.quotes -= 1;
                }
                TagEnd::List(_) => {
                    self.finish();
                    self.lists.pop();
                }
                TagEnd::TableCell => {
                    if let Some(row) = self.current.rows.last_mut() {
                        row.push(mem::take(&mut self.current.runs));
                    }
                }
                TagEnd::Paragraph
                | TagEnd::Heading(_)
                | TagEnd::Item
                | TagEnd::CodeBlock
                | TagEnd::Table
                | TagEnd::HtmlBlock => self.finish(),
                _ => {}
            },
            Event::Text(t) | Event::Html(t) | Event::InlineHtml(t) => self.text(&t, false),
            Event::Code(t) => self.text(&t, true),
            Event::TaskListMarker(done) => {
                self.current.marker = if done { "☑" } else { "☐" }.into()
            }
            Event::SoftBreak | Event::HardBreak => self.text("\n", false),
            Event::Rule => {
                self.current.kind = "rule";
                self.finish();
            }
            _ => {}
        }
    }
}

pub fn parse(text: &str) -> Vec<Block> {
    let mut doc = Document::default();
    let options =
        Options::ENABLE_STRIKETHROUGH | Options::ENABLE_TABLES | Options::ENABLE_TASKLISTS;
    for event in Parser::new_ext(text, options) {
        doc.push(event);
    }
    doc.finish();
    doc.blocks
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn strong_inline_and_unclosed_streaming_code() {
        let blocks = parse("Адрес: **192.0.2.1** (через `curl`).\n\n```bash\nprintf '**raw**'");
        assert_eq!(blocks[0].runs[1].text, "192.0.2.1");
        assert!(blocks[0].runs[1].bold && blocks[0].runs[3].code);
        assert_eq!(blocks[1].language, "bash");
        assert_eq!(blocks[1].runs[0].text, "printf '**raw**'");
        assert!(!blocks[1].runs[0].bold);
        assert_eq!(parse("**partial")[0].runs[0].text, "**partial");
    }

    #[test]
    fn nested_lists_tables_and_links() {
        let b = parse("> ## **Title**\n\n3. one\n   - [x] ~~done~~\n4. next\n\n|Name|Value|\n|---|---|\n|*x*|**42**|");
        assert!(b[0].quote && b[0].level == 2);
        assert_eq!(b[1].marker, "3.");
        assert!(b[2].indent == 1 && b[2].marker == "☑" && b[2].runs[0].strike);
        assert_eq!(b[3].marker, "4.");
        assert!(b[4].rows[1][0][0].italic && b[4].rows[1][1][0].bold);
        let links = parse("[web](https://example.test) [local](file:///etc) [bad](javascript:alert) ![alt](https://image.test)");
        assert_eq!(links[0].runs.iter().filter(|r| r.link.is_some()).count(), 1);
    }
}
