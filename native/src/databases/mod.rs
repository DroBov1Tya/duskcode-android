mod projects;
use crate::config::Settings;
use anyhow::{ensure, Result};
pub use projects::{Activity, Policy, Project};
use rusqlite::{params, Connection};
use serde::Serialize;

pub struct Database(Connection);

#[derive(Serialize)]
pub struct Chat {
    pub id: i64,
    pub title: String,
    pub project: Option<i64>,
}

#[derive(Serialize)]
pub struct Message {
    pub id: i64,
    pub pinned: bool,
    pub actions: Vec<Activity>,
    pub role: String,
    pub content: String,
    pub detail: String,
    pub elapsed: Option<u64>,
}

impl Database {
    pub fn open(path: &str) -> Result<Self> {
        let mut db = Connection::open(path)?;
        db.execute_batch(include_str!("schema.sql"))?;
        let tx = db.transaction()?;
        // v0.1 did not record durations. Keep historical values unknown.
        if tx.pragma_query_value(None, "user_version", |row| row.get::<_, u32>(0))? < 1 {
            tx.execute_batch(
                "ALTER TABLE messages ADD COLUMN elapsed INTEGER; PRAGMA user_version = 1;",
            )?;
        }
        if tx.pragma_query_value(None, "user_version", |row| row.get::<_, u32>(0))? < 2 {
            tx.execute_batch("ALTER TABLE messages ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0; PRAGMA user_version = 2;")?;
        }
        if tx.pragma_query_value(None, "user_version", |row| row.get::<_, u32>(0))? < 3 {
            tx.execute_batch(include_str!("v3.sql"))?;
        }
        if tx.pragma_query_value(None, "user_version", |row| row.get::<_, u32>(0))? < 4 {
            // Legacy preferences did not distinguish defaults from explicit choices.
            tx.execute_batch(
                "UPDATE preferences SET settings = json_set(settings, '$.steps', 0)
                 WHERE json_extract(settings, '$.steps') IN (4, 100);
                 PRAGMA user_version = 4;",
            )?;
        }
        if tx.execute(
            "INSERT OR IGNORE INTO preferences VALUES(1, 1, ?)",
            [serde_json::to_string(&Settings::default())?],
        )? > 0
        {
            tx.execute("INSERT INTO chats(title) VALUES ('')", [])?;
        }
        tx.commit()?;
        Ok(Self(db))
    }

    pub fn settings(&self) -> Result<Settings> {
        let json: String = self
            .0
            .query_row("SELECT settings FROM preferences", [], |r| r.get(0))?;
        Ok(serde_json::from_str(&json)?)
    }
    pub fn configure(&self, settings: &Settings) -> Result<()> {
        self.0.execute(
            "UPDATE preferences SET settings = ?",
            [serde_json::to_string(settings)?],
        )?;
        Ok(())
    }
    pub fn active(&self) -> Result<i64> {
        Ok(self
            .0
            .query_row("SELECT active FROM preferences", [], |r| r.get(0))?)
    }
    pub fn list(&self) -> Result<Vec<Chat>> {
        let mut q = self.0.prepare("SELECT id,title,project FROM chats ORDER BY COALESCE((SELECT MAX(id) FROM messages WHERE chat=chats.id),9223372036854775807) DESC, id DESC")?;
        let rows = q.query_map([], |r| {
            Ok(Chat {
                id: r.get(0)?,
                title: r.get(1)?,
                project: r.get(2)?,
            })
        })?;
        Ok(rows.collect::<rusqlite::Result<_>>()?)
    }
    pub fn select(&self, id: i64) -> Result<()> {
        ensure!(
            self.0.execute(
                "UPDATE preferences SET active=?1 WHERE EXISTS (SELECT 1 FROM chats WHERE id=?1)",
                [id]
            )? == 1,
            "dusk.missing_chat"
        );
        Ok(())
    }
    pub fn new_chat(&mut self) -> Result<i64> {
        let project = self.project_id(self.active()?)?;
        let tx = self.0.transaction()?;
        tx.execute("INSERT INTO chats(title,project) VALUES ('',?)", [project])?;
        let id = tx.last_insert_rowid();
        tx.execute("UPDATE preferences SET active=?", [id])?;
        tx.commit()?;
        Ok(id)
    }
    pub fn rename(&self, id: i64, title: &str) -> Result<()> {
        ensure!(!title.trim().is_empty(), "dusk.empty_title");
        self.0.execute(
            "UPDATE chats SET title=? WHERE id=?",
            params![title.trim(), id],
        )?;
        Ok(())
    }
    pub fn delete(&mut self, id: i64) -> Result<()> {
        let tx = self.0.transaction()?;
        tx.execute("DELETE FROM chats WHERE id=?", [id])?;
        tx.execute(
            "INSERT INTO chats(title) SELECT '' WHERE NOT EXISTS(SELECT 1 FROM chats)",
            [],
        )?;
        tx.execute(
            "UPDATE preferences SET active=(SELECT MAX(id) FROM chats) WHERE active=?",
            [id],
        )?;
        tx.commit()?;
        Ok(())
    }
    pub fn history(&self, id: i64) -> Result<Vec<Message>> {
        let mut q = self.0.prepare(
            "SELECT role, content, detail, elapsed, id, pinned FROM messages WHERE chat=? ORDER BY id",
        )?;
        let rows = q.query_map([id], |r| {
            Ok(Message {
                role: r.get(0)?,
                content: r.get(1)?,
                detail: r.get(2)?,
                elapsed: r.get(3)?,
                id: r.get(4)?,
                pinned: r.get(5)?,
                actions: Vec::new(),
            })
        })?;
        let mut history = rows.collect::<rusqlite::Result<Vec<_>>>()?;
        let mut q=self.0.prepare("SELECT message,payload FROM actions JOIN messages ON messages.id=actions.message WHERE messages.chat=? ORDER BY actions.id")?;
        let mut rows = q.query([id])?;
        while let Some(r) = rows.next()? {
            let message: i64 = r.get(0)?;
            if let Ok(index) = history.binary_search_by_key(&message, |m| m.id) {
                history[index]
                    .actions
                    .push(serde_json::from_str(&r.get::<_, String>(1)?)?);
            }
        }
        Ok(history)
    }
    pub fn pin(&self, chat: i64, message: i64, pinned: bool) -> Result<()> {
        ensure!(
            self.0.execute(
                "UPDATE messages SET pinned=? WHERE chat=? AND id=?",
                params![pinned, chat, message]
            )? == 1,
            "dusk.stale"
        );
        Ok(())
    }

    pub fn fork(&mut self, chat: i64, through: i64, title: &str) -> Result<i64> {
        let tx = self.0.transaction()?;
        ensure!(tx.execute("INSERT INTO chats(title) SELECT ? WHERE EXISTS(SELECT 1 FROM messages WHERE chat=? AND id=?)",
            params![title, chat, through])? == 1, "dusk.stale");
        let fork = tx.last_insert_rowid();
        tx.execute("UPDATE chats SET (project,policy)=(SELECT project,policy FROM chats WHERE id=?) WHERE id=?",params![chat,fork])?;
        tx.execute("INSERT INTO messages(chat,role,content,detail,elapsed,pinned)
                    SELECT ?,role,content,detail,elapsed,pinned FROM messages WHERE chat=? AND id<=? ORDER BY id",
            params![fork, chat, through])?;
        tx.execute("WITH original AS (SELECT id,row_number() OVER(ORDER BY id) AS n FROM messages WHERE chat=? AND id<=?),
            copied AS (SELECT id,row_number() OVER(ORDER BY id) AS n FROM messages WHERE chat=?)
            INSERT INTO actions(message,payload) SELECT copied.id,a.payload FROM original JOIN copied USING(n)
            JOIN actions a ON a.message=original.id ORDER BY a.id",params![chat,through,fork])?;
        tx.execute("UPDATE preferences SET active=?", [fork])?;
        tx.commit()?;
        Ok(fork)
    }

    pub fn append(
        &mut self,
        id: i64,
        role: &str,
        content: &str,
        detail: &str,
        elapsed: Option<u64>,
    ) -> Result<()> {
        let tx = self.0.transaction()?;
        if role == "user" {
            let title: String = content
                .lines()
                .next()
                .unwrap_or_default()
                .chars()
                .take(48)
                .collect();
            tx.execute(
                "UPDATE chats SET title=? WHERE id=? AND title=''",
                params![title, id],
            )?;
        }
        tx.execute(
            "INSERT INTO messages(chat,role,content,detail,elapsed) VALUES (?,?,?,?,?)",
            params![id, role, content, detail, elapsed],
        )?;
        tx.commit()?;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn migrate_legacy_budgets_only_once() -> Result<()> {
        let path = std::env::temp_dir().join(format!("dusk-budget-{}.db", std::process::id()));
        let file = path.to_str().unwrap();
        assert_eq!(Database::open(file)?.settings()?.steps, 0);
        for (old, expected) in [(4, 0), (100, 0), (0, 0), (12, 12), (500, 500)] {
            let db = Database::open(file)?;
            db.configure(&Settings {
                steps: old,
                zoom: 125,
                ..Settings::default()
            })?;
            db.0.pragma_update(None, "user_version", 3)?;
            drop(db);
            let db = Database::open(file)?;
            assert_eq!(db.settings()?.steps, expected);
            assert_eq!(db.settings()?.zoom, 125);
            db.configure(&Settings {
                steps: old,
                ..Settings::default()
            })?;
            drop(db);
            assert_eq!(Database::open(file)?.settings()?.steps, old);
        }
        std::fs::remove_file(path)?;
        Ok(())
    }

    #[test]
    fn migrate_pin_and_fork_only_through_selected_message() -> Result<()> {
        let path = std::env::temp_dir().join(format!("dusk-migrate-{}.db", std::process::id()));
        {
            let legacy = Connection::open(&path)?;
            legacy.execute_batch(include_str!("schema.sql"))?;
            legacy.execute_batch("ALTER TABLE messages ADD COLUMN elapsed INTEGER;
                PRAGMA user_version=1;
                INSERT INTO chats(title) VALUES ('Original');
                INSERT INTO preferences VALUES(1,1,'{}');
                INSERT INTO messages(chat,role,content,detail,elapsed) VALUES
                (1,'user','First','',NULL),(1,'assistant','**Reply**','info',45),(1,'user','Later','',NULL);")?;
        }
        {
            let db = Database::open(path.to_str().unwrap())?;
            assert!(!db.history(1)?[1].pinned);
            db.pin(1, 2, true)?;
        }
        let mut db = Database::open(path.to_str().unwrap())?;
        assert!(db.fork(1, 99, "invalid").is_err());
        let branch = db.fork(1, 2, "Branch")?;
        assert_eq!(db.active()?, branch);
        assert_eq!(db.list()?.len(), 2);
        let copy = db.history(branch)?;
        assert_eq!(copy.len(), 2);
        assert_eq!(copy[1].elapsed, Some(45));
        assert!(copy[1].pinned && copy[1].content == "**Reply**");
        assert!(db.pin(branch, 2, false).is_err());
        db.pin(branch, copy[1].id, false)?;
        assert!(db.history(1)?[1].pinned);
        assert_eq!(db.history(1)?.len(), 3);
        drop(db);
        std::fs::remove_file(path)?;
        Ok(())
    }

    #[test]
    fn persists_history_and_active_chat_across_reopen() -> Result<()> {
        let path = std::env::temp_dir().join(format!(
            "dusk-test-{}-{}.db",
            std::process::id(),
            std::time::SystemTime::now()
                .duration_since(std::time::UNIX_EPOCH)?
                .as_nanos()
        ));
        let file = path.to_str().unwrap();
        let id = {
            let mut db = Database::open(file)?;
            let id = db.new_chat()?;
            db.append(id, "user", "Тест", "", None)?;
            db.append(id, "assistant", "Готово", "", Some(1423))?;
            id
        };
        let db = Database::open(file)?;
        assert_eq!(db.active()?, id);
        assert_eq!(db.list()?.len(), 2);
        assert_eq!(db.history(id)?[0].content, "Тест");
        assert_eq!(db.history(id)?[1].elapsed, Some(1423));
        drop(db);
        std::fs::remove_file(path)?;
        Ok(())
    }
}
