CREATE TABLE projects (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    name TEXT NOT NULL, path TEXT NOT NULL, termux INTEGER NOT NULL, note TEXT NOT NULL,
    UNIQUE(termux,path)
);
ALTER TABLE chats ADD COLUMN project INTEGER REFERENCES projects(id) ON DELETE SET NULL;
ALTER TABLE chats ADD COLUMN policy TEXT;
CREATE TABLE actions (
    id INTEGER PRIMARY KEY,
    message INTEGER NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
    payload TEXT NOT NULL
);
CREATE INDEX action_order ON actions(message,id);
PRAGMA user_version=3;
