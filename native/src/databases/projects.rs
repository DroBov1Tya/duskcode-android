use super::*;
use crate::changes::Report;
use serde::Deserialize;

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct Project {
    pub id: i64,
    pub name: String,
    pub path: String,
    pub termux: bool,
    pub note: String,
}

#[derive(Serialize, Deserialize, Clone, Debug)]
pub struct Policy {
    pub turns: i32,
    pub threshold: usize,
    pub note: String,
}

impl Default for Policy {
    fn default() -> Self {
        Self {
            turns: 0,
            threshold: 85,
            note: String::new(),
        }
    }
}

#[derive(Serialize, Deserialize)]
pub struct Activity {
    pub command: String,
    pub termux: bool,
    pub path: String,
    pub output: String,
    pub stopped: bool,
    pub report: Report,
}

impl Database {
    pub fn projects(&self) -> Result<Vec<Project>> {
        let mut q = self.0.prepare(
            "SELECT id,name,path,termux,note FROM projects ORDER BY name COLLATE NOCASE",
        )?;
        let rows = q.query_map([], |r| {
            Ok(Project {
                id: r.get(0)?,
                name: r.get(1)?,
                path: r.get(2)?,
                termux: r.get(3)?,
                note: r.get(4)?,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }

    pub fn project_id(&self, chat: i64) -> Result<Option<i64>> {
        Ok(self
            .0
            .query_row("SELECT project FROM chats WHERE id=?", [chat], |r| r.get(0))?)
    }

    pub fn attach(&self, chat: i64, project: Option<i64>) -> Result<()> {
        ensure!(self.0.execute("UPDATE chats SET project=?1 WHERE id=?2 AND (?1 IS NULL OR EXISTS(SELECT 1 FROM projects WHERE id=?1))",params![project,chat])?==1,"dusk.stale");
        Ok(())
    }

    pub fn save_project(&mut self, chat: i64, project: Project) -> Result<()> {
        let Project {
            id,
            name,
            path,
            termux,
            note,
        } = project;
        ensure!(
            !name.trim().is_empty()
                && name.len() <= 320
                && note.len() <= 64000
                && path.len() <= 512
                && !path.chars().any(char::is_control)
                && path.split('/').all(|s| !matches!(s, "" | "." | "..")),
            "dusk.invalid_project"
        );
        let tx = self.0.transaction()?;
        if id == 0 {
            ensure!(
                tx.execute(
                    "INSERT OR IGNORE INTO projects(name,path,termux,note) VALUES(?,?,?,?)",
                    params![name.trim(), path, termux, note]
                )? == 1,
                "dusk.duplicate_project"
            );
            tx.execute(
                "UPDATE chats SET project=? WHERE id=?",
                params![tx.last_insert_rowid(), chat],
            )?;
        } else {
            ensure!(
                tx.execute(
                    "UPDATE projects SET name=?,note=? WHERE id=? AND path=? AND termux=?",
                    params![name.trim(), note, id, path, termux]
                )? == 1,
                "dusk.stale"
            );
        }
        tx.commit()?;
        Ok(())
    }

    pub fn forget_project(&self, id: i64) -> Result<()> {
        self.0.execute("DELETE FROM projects WHERE id=?", [id])?;
        Ok(())
    }

    pub fn policy(&self, chat: i64) -> Result<Policy> {
        let json: Option<String> =
            self.0
                .query_row("SELECT policy FROM chats WHERE id=?", [chat], |r| r.get(0))?;
        Ok(json
            .map(|value| serde_json::from_str(&value))
            .transpose()?
            .unwrap_or_default())
    }

    pub fn set_policy(&self, chat: i64, policy: Policy) -> Result<()> {
        ensure!(
            (-1..=10000).contains(&policy.turns)
                && (policy.threshold == 0 || (50..=95).contains(&policy.threshold))
                && policy.note.len() <= 64000,
            "dusk.invalid_limits"
        );
        self.0.execute(
            "UPDATE chats SET policy=? WHERE id=?",
            params![serde_json::to_string(&policy)?, chat],
        )?;
        Ok(())
    }

    pub fn record(&self, message: i64, activity: &Activity) -> Result<()> {
        self.0.execute(
            "INSERT INTO actions(message,payload) VALUES(?,?)",
            params![message, serde_json::to_string(activity)?],
        )?;
        Ok(())
    }

    pub fn last_message(&self, chat: i64) -> Result<i64> {
        Ok(self
            .0
            .query_row("SELECT MAX(id) FROM messages WHERE chat=?", [chat], |r| {
                r.get(0)
            })?)
    }
}

#[test]
fn folders_follow_branches_and_forgetting_preserves_history() -> Result<()> {
    let mut db = Database::open(":memory:")?;
    let chat = db.active()?;
    db.save_project(
        chat,
        Project {
            id: 0,
            name: "Example".into(),
            path: "demo".into(),
            termux: true,
            note: "Kotlin".into(),
        },
    )?;
    let project = db.project_id(chat)?.unwrap();
    db.set_policy(
        chat,
        Policy {
            turns: 3,
            ..Default::default()
        },
    )?;
    db.append(chat, "user", "hello", "", None)?;
    let message = db.last_message(chat)?;
    db.record(
        message,
        &Activity {
            command: "pwd".into(),
            termux: true,
            path: "demo".into(),
            output: "private output".into(),
            stopped: false,
            report: Report::default(),
        },
    )?;
    let fork = db.fork(chat, message, "branch")?;
    assert_eq!(db.project_id(fork)?, Some(project));
    assert_eq!(db.policy(fork)?.turns, 3);
    assert_eq!(db.history(fork)?[0].actions[0].command, "pwd");
    let next = db.new_chat()?;
    assert_eq!(db.project_id(next)?, Some(project));
    db.forget_project(project)?;
    assert!(db.project_id(fork)?.is_none());
    assert_eq!(db.history(chat)?[0].actions[0].output, "private output");
    Ok(())
}
