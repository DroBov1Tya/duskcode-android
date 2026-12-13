//! Local-only comparison. Snapshots are transient and never enter a provider request.
use serde::{Deserialize, Serialize};
use similar::{ChangeTag, TextDiff};
use std::{
    collections::{BTreeMap, BTreeSet},
    time::Duration,
};

#[derive(Debug, Deserialize, Serialize, Default)]
pub struct Changes {
    pub files: Vec<FileDiff>,
    pub partial: bool,
}

#[derive(Debug, Deserialize, Serialize)]
pub struct FileDiff {
    pub path: String,
    pub kind: String,
    pub added: usize,
    pub removed: usize,
    pub patch: String,
    pub truncated: bool,
}

#[derive(Deserialize, Serialize, Default)]
pub struct Report {
    pub elapsed: u64,
    pub code: Option<i32>,
    pub changes: Option<Changes>,
}

pub fn compare(
    before: BTreeMap<String, String>,
    after: BTreeMap<String, String>,
    partial: bool,
) -> Changes {
    let paths: BTreeSet<_> = before.keys().chain(after.keys()).collect();
    let mut changes = Changes {
        files: vec![],
        partial,
    };
    let mut remaining = 24000usize;
    for path in paths {
        let old = before.get(path);
        let new = after.get(path);
        if old == new {
            continue;
        }
        if remaining == 0 || changes.files.len() == 40 {
            changes.partial = true;
            break;
        }
        let kind = match (old, new) {
            (None, _) => "added",
            (_, None) => "deleted",
            _ => "modified",
        };
        let diff = TextDiff::configure()
            .timeout(Duration::from_millis(50))
            .diff_lines(
                old.map_or("", String::as_str),
                new.map_or("", String::as_str),
            );
        let (mut added, mut removed) = (0, 0);
        for c in diff.iter_all_changes() {
            match c.tag() {
                ChangeTag::Insert => added += 1,
                ChangeTag::Delete => removed += 1,
                _ => {}
            }
        }
        let raw = diff.unified_diff().context_radius(3).to_string();
        let patch: String = raw.chars().take(remaining.min(10000)).collect();
        remaining -= patch.chars().count();
        changes.files.push(FileDiff {
            path: path.clone(),
            kind: kind.into(),
            added,
            removed,
            truncated: patch.len() < raw.len(),
            patch,
        });
    }
    changes
}

#[test]
fn unified_changes_cover_edits_moves_and_empty_files() {
    let changes = compare(
        BTreeMap::from([("a".into(), "a\nb\n".into()), ("gone".into(), "old".into())]),
        BTreeMap::from([
            ("a".into(), "a\nc\n".into()),
            ("empty".into(), String::new()),
        ]),
        false,
    );
    let a = &changes.files[0];
    assert_eq!((a.added, a.removed), (1, 1));
    assert!(a.patch.contains("-b\n+c"));
    assert_eq!(changes.files[1].kind, "added");
    assert_eq!(changes.files[2].kind, "deleted");
}
