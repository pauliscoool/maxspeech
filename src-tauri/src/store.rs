use rusqlite::{Connection, params};
use serde::Serialize;
use std::sync::Mutex;

#[derive(Debug, Serialize, Clone)]
pub struct HistoryEntry {
    pub id: i64,
    pub text: String,
    pub app_name: String,
    pub created_at: String,
    /// Absolute path to local Remake WAV, if still retained (max 10 recent).
    pub recording_path: Option<String>,
    /// True when a Remake audio file exists on disk.
    pub can_remake: bool,
    /// `Some("failed")` when transcription never produced text (Retry re-runs it).
    pub status: Option<String>,
}

/// One dictation crossing the cloud: `id` is the local id going up, the Supabase UUID coming down.
#[derive(Debug, Serialize, serde::Deserialize, Clone)]
pub struct CloudHistoryRow {
    pub id: String,
    pub text: String,
    pub app_name: String,
    /// UTC, `YYYY-MM-DD HH:MM:SS` (SQLite datetime format).
    pub created_at: String,
}

#[derive(Debug, Serialize, Clone)]
pub struct DictWord {
    pub id: i64,
    pub word: String,
    pub boost: f32,
}

#[derive(Debug, Serialize, Clone)]
pub struct Macro {
    pub id: i64,
    pub trigger: String,
    pub expansion: String,
}

#[derive(Debug, Serialize, Clone)]
pub struct AppProfile {
    pub id: i64,
    pub exe_pattern: String,
    pub title_pattern: String,
    pub tone: String,
    pub enabled: bool,
}

pub struct Store {
    conn: Mutex<Connection>,
}

impl Store {
    pub fn new() -> Result<Self, String> {
        let data_dir = dirs_data_dir();
        std::fs::create_dir_all(&data_dir).map_err(|e| {
            format!("Cannot create data folder at {data_dir}: {e}")
        })?;
        let db_path = std::path::Path::new(&data_dir).join("maxspeech.db");
        let db_display = db_path.display().to_string();
        let conn = Connection::open(&db_path)
            .map_err(|e| format!("Cannot open database at {db_display}: {e}"))?;
        let _ = conn.pragma_update(None, "journal_mode", "WAL");
        let _ = conn.pragma_update(None, "synchronous", "NORMAL");
        let _ = conn.pragma_update(None, "temp_store", "MEMORY");
        conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT);
             CREATE TABLE IF NOT EXISTS history (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 text TEXT NOT NULL,
                 app_name TEXT NOT NULL DEFAULT '',
                 created_at TEXT NOT NULL DEFAULT (datetime('now')),
                 recording_path TEXT
             );
             CREATE TABLE IF NOT EXISTS dictionary (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 word TEXT NOT NULL UNIQUE,
                 boost REAL NOT NULL DEFAULT 1.0
             );
             CREATE TABLE IF NOT EXISTS autocorrect_ignore (
                 word TEXT PRIMARY KEY
             );
             CREATE TABLE IF NOT EXISTS learned_substitutions (
                 from_phrase TEXT PRIMARY KEY,
                 to_phrase TEXT NOT NULL,
                 updated_at TEXT NOT NULL DEFAULT (datetime('now'))
             );
             CREATE TABLE IF NOT EXISTS macros (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 trigger TEXT NOT NULL UNIQUE,
                 expansion TEXT NOT NULL
             );
             CREATE TABLE IF NOT EXISTS app_profiles (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 exe_pattern TEXT NOT NULL,
                 title_pattern TEXT NOT NULL DEFAULT '',
                 tone TEXT NOT NULL DEFAULT 'default',
                 enabled INTEGER NOT NULL DEFAULT 1
             );
             CREATE TABLE IF NOT EXISTS usage_events (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 word_count INTEGER NOT NULL,
                 created_at TEXT NOT NULL DEFAULT (datetime('now')),
                 history_id INTEGER
             );
             CREATE INDEX IF NOT EXISTS idx_history_created ON history(created_at);
             CREATE INDEX IF NOT EXISTS idx_history_text ON history(text);
             CREATE INDEX IF NOT EXISTS idx_usage_created ON usage_events(created_at);",
        )
        .map_err(|e| format!("Cannot initialize database schema at {db_display}: {e}"))?;
        let store = Self { conn: Mutex::new(conn) };
        // Dedupe + unique index must run before any seed that relies on it.
        // Never create the unique index in the schema batch above — existing DBs
        // can still have duplicate (exe, title) rows and that would fail open.
        store
            .migrate()
            .map_err(|e| format!("Cannot migrate database at {db_display}: {e}"))?;
        let _ = store.seed_default_profiles();
        Ok(store)
    }

    fn migrate(&self) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        // recording_path for local Remake cache (nullable)
        let _ = conn.execute(
            "ALTER TABLE history ADD COLUMN recording_path TEXT",
            [],
        );
        // NULL = fine; "failed" = transcription produced nothing (nullable, additive).
        let _ = conn.execute("ALTER TABLE history ADD COLUMN status TEXT", []);
        // Supabase dictation_history id for rows pulled from the phone (nullable, additive).
        let _ = conn.execute("ALTER TABLE history ADD COLUMN cloud_id TEXT", []);
        let _ = conn.execute(
            "CREATE UNIQUE INDEX IF NOT EXISTS idx_history_cloud_id ON history(cloud_id)",
            [],
        );
        // Append-only usage ledger — deletes must never refund quota.
        conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS usage_events (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 word_count INTEGER NOT NULL,
                 created_at TEXT NOT NULL DEFAULT (datetime('now')),
                 history_id INTEGER,
                 duration_secs INTEGER NOT NULL DEFAULT 0
             );
             CREATE INDEX IF NOT EXISTS idx_usage_created ON usage_events(created_at);",
        )?;
        // Older DBs created usage_events before duration_secs existed.
        let _ = conn.execute(
            "ALTER TABLE usage_events ADD COLUMN duration_secs INTEGER NOT NULL DEFAULT 0",
            [],
        );

        // One-time backfill from existing history so this week isn't under-counted.
        let already: i64 = conn
            .query_row(
                "SELECT COUNT(*) FROM usage_events",
                [],
                |row| row.get(0),
            )
            .unwrap_or(0);
        if already == 0 {
            let rows: Vec<(i64, String, String)> = {
                let mut stmt =
                    conn.prepare("SELECT id, text, created_at FROM history")?;
                let mapped = stmt.query_map([], |row| {
                    Ok((
                        row.get::<_, i64>(0)?,
                        row.get::<_, String>(1)?,
                        row.get::<_, String>(2)?,
                    ))
                })?;
                mapped.filter_map(|r| r.ok()).collect()
            };
            for (id, text, created_at) in rows {
                let word_count = text.split_whitespace().count() as i64;
                conn.execute(
                    "INSERT INTO usage_events (word_count, created_at, history_id) VALUES (?1, ?2, ?3)",
                    params![word_count, created_at, id],
                )?;
            }
        }
        // Ensure unique (exe, title) before creating the unique index.
        // Re-run dedupe whenever the index is missing — older DBs (or a failed
        // prior migrate) can still have duplicates even if profiles_deduped=1.
        let has_unique: bool = conn
            .query_row(
                "SELECT COUNT(*) FROM sqlite_master
                 WHERE type = 'index' AND name = 'idx_app_profiles_exe_title'",
                [],
                |row| row.get::<_, i64>(0),
            )
            .map(|n| n > 0)
            .unwrap_or(false);
        let deduped: Option<String> = conn
            .query_row(
                "SELECT value FROM meta WHERE key = 'profiles_deduped'",
                [],
                |row| row.get(0),
            )
            .ok();
        if !has_unique || deduped.as_deref() != Some("1") {
            conn.execute_batch(
                "DELETE FROM app_profiles
                 WHERE id NOT IN (
                   SELECT MIN(id) FROM app_profiles GROUP BY exe_pattern, title_pattern
                 );
                 CREATE UNIQUE INDEX IF NOT EXISTS idx_app_profiles_exe_title
                 ON app_profiles(exe_pattern, title_pattern);
                 INSERT OR REPLACE INTO meta (key, value) VALUES ('profiles_deduped', '1');",
            )?;
        }

        conn.execute_batch(
            "CREATE TABLE IF NOT EXISTS learned_substitutions (
                 from_phrase TEXT PRIMARY KEY,
                 to_phrase TEXT NOT NULL,
                 updated_at TEXT NOT NULL DEFAULT (datetime('now'))
             );",
        )?;

        Ok(())
    }

    pub fn is_onboarded(&self) -> bool {
        let conn = self.conn.lock().unwrap();
        conn.query_row(
            "SELECT value FROM meta WHERE key = 'onboarded'",
            [],
            |row| row.get::<_, String>(0),
        )
        .map(|v| v == "true")
        .unwrap_or(false)
    }

    pub fn set_onboarded(&self, val: bool) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT OR REPLACE INTO meta (key, value) VALUES ('onboarded', ?1)",
            params![if val { "true" } else { "false" }],
        )?;
        Ok(())
    }

    pub fn get_setting(&self, key: &str) -> Result<Option<String>, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        match conn.query_row(
            "SELECT value FROM meta WHERE key = ?1",
            params![key],
            |row| row.get::<_, String>(0),
        ) {
            Ok(v) => Ok(Some(v)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn set_setting(&self, key: &str, value: &str) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT OR REPLACE INTO meta (key, value) VALUES (?1, ?2)",
            params![key, value],
        )?;
        Ok(())
    }

    pub fn get_plan_tier(&self) -> crate::plan::PlanTier {
        self.get_setting("plan_tier")
            .ok()
            .flatten()
            .map(|v| crate::plan::PlanTier::parse(&v))
            .unwrap_or(crate::plan::PlanTier::Free)
    }

    pub fn set_plan_tier(&self, tier: crate::plan::PlanTier) -> Result<(), rusqlite::Error> {
        self.set_setting("plan_tier", tier.as_str())?;
        self.set_setting(
            "plan_updated_at",
            &chrono::Utc::now().to_rfc3339_opts(chrono::SecondsFormat::Millis, true),
        )
    }

    fn active_usage_bonus(&self, week_start: &str) -> u64 {
        let week = self
            .get_setting("usage_bonus_week")
            .ok()
            .flatten()
            .unwrap_or_default();
        if week != week_start {
            return 0;
        }
        self.get_setting("usage_bonus")
            .ok()
            .flatten()
            .and_then(|v| v.parse::<u64>().ok())
            .unwrap_or(0)
    }

    pub fn set_usage_bonus(&self, bonus: u64) -> Result<(), rusqlite::Error> {
        let week_start = crate::plan::week_starts_at_sql();
        self.set_setting("usage_bonus", &bonus.to_string())?;
        self.set_setting("usage_bonus_week", &week_start)
    }

    /// Append a usage ledger row. Negative `delta` credits words back this week.
    pub fn adjust_usage(&self, delta: i64) -> Result<(), rusqlite::Error> {
        if delta == 0 {
            return Ok(());
        }
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO usage_events (word_count, history_id) VALUES (?1, NULL)",
            params![delta],
        )?;
        Ok(())
    }

    /// Sum of billed words since Monday 00:00 UTC from the append-only usage ledger.
    /// Deleting history never reduces this total.
    pub fn words_this_week(&self) -> Result<u64, rusqlite::Error> {
        let week_start = crate::plan::week_starts_at_sql();
        let conn = self.conn.lock().unwrap();
        let total: i64 = conn.query_row(
            "SELECT COALESCE(SUM(word_count), 0) FROM usage_events WHERE created_at >= ?1",
            params![week_start],
            |row| row.get(0),
        )?;
        Ok(total.max(0) as u64)
    }

    /// Sum of billed recording seconds in the last 24 hours (UTC).
    pub fn seconds_last_24h(&self) -> Result<u64, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let total: i64 = conn.query_row(
            "SELECT COALESCE(SUM(duration_secs), 0) FROM usage_events
             WHERE created_at >= datetime('now', '-24 hours')",
            [],
            |row| row.get(0),
        )?;
        Ok(total.max(0) as u64)
    }

    /// Append recording time to the usage ledger (Free 24h clock).
    pub fn record_duration(&self, duration_secs: u64) -> Result<(), rusqlite::Error> {
        if duration_secs == 0 {
            return Ok(());
        }
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO usage_events (word_count, duration_secs, history_id) VALUES (0, ?1, NULL)",
            params![duration_secs as i64],
        )?;
        Ok(())
    }

    /// "Continue locally" has no identity, so it never reaches the cloud speech/AI keys.
    pub fn is_local_account(&self) -> bool {
        self.get_setting("account_email")
            .ok()
            .flatten()
            .map(|e| crate::plan::is_local_account_email(&e))
            .unwrap_or(false)
    }

    /// Maximus Fast Speech (the on-device engine) is a paid-plan feature; the owner always has it.
    pub fn fast_speech_allowed(&self) -> bool {
        let owner = self
            .get_setting("account_email")
            .ok()
            .flatten()
            .map(|e| crate::plan::is_owner_email(&e))
            .unwrap_or(false);
        owner || self.get_plan_tier() != crate::plan::PlanTier::Free
    }

    pub fn get_plan_status(&self) -> Result<crate::plan::PlanStatus, rusqlite::Error> {
        let tier = self.get_plan_tier();
        let words_used = self.words_this_week()?;
        let week_starts_at = crate::plan::week_starts_at_sql();
        let bonus_words = self.active_usage_bonus(&week_starts_at);
        let daily_seconds_used = self.seconds_last_24h()?;
        let email = self
            .get_setting("account_email")
            .ok()
            .flatten()
            .unwrap_or_default();
        let unlimited = crate::plan::is_owner_email(&email);
        Ok(crate::plan::PlanStatus::from_usage_with_bonus(
            tier,
            words_used,
            week_starts_at,
            bonus_words,
            daily_seconds_used,
            unlimited,
        ))
    }

    pub fn add_history(&self, text: &str, app_name: &str) -> Result<i64, rusqlite::Error> {
        let word_count = text.split_whitespace().count() as i64;
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO history (text, app_name) VALUES (?1, ?2)",
            params![text, app_name],
        )?;
        let id = conn.last_insert_rowid();
        // Bill usage at insert time. History deletes must never remove these rows.
        conn.execute(
            "INSERT INTO usage_events (word_count, history_id) VALUES (?1, ?2)",
            params![word_count, id],
        )?;
        Ok(id)
    }

    /// A dictation whose transcription failed. Never billed — no words were produced.
    pub fn add_failed_history(&self, reason: &str, app_name: &str) -> Result<i64, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO history (text, app_name, status) VALUES (?1, ?2, 'failed')",
            params![reason, app_name],
        )?;
        Ok(conn.last_insert_rowid())
    }

    pub fn set_history_recording_path(
        &self,
        id: i64,
        path: Option<&str>,
    ) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE history SET recording_path = ?1 WHERE id = ?2",
            params![path, id],
        )?;
        Ok(())
    }

    /// Keep recordings only for the newest `keep` history rows that have paths; delete the rest.
    pub fn prune_recordings(&self, keep: usize) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT id, recording_path FROM history WHERE recording_path IS NOT NULL AND recording_path != '' ORDER BY id DESC",
        )?;
        let rows: Vec<(i64, String)> = stmt
            .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))?
            .filter_map(|r| r.ok())
            .collect();
        drop(stmt);

        for (i, (id, path)) in rows.into_iter().enumerate() {
            if i < keep {
                // Drop stale DB pointers if file missing
                if !std::path::Path::new(&path).is_file() {
                    conn.execute(
                        "UPDATE history SET recording_path = NULL WHERE id = ?1",
                        params![id],
                    )?;
                }
                continue;
            }
            crate::recording::delete_recording_file(&path);
            conn.execute(
                "UPDATE history SET recording_path = NULL WHERE id = ?1",
                params![id],
            )?;
        }
        Ok(())
    }

    fn map_history_row(
        id: i64,
        text: String,
        app_name: String,
        created_at: String,
        recording_path: Option<String>,
        status: Option<String>,
    ) -> HistoryEntry {
        let path = recording_path.filter(|p| !p.is_empty());
        let can_remake = path
            .as_ref()
            .map(|p| std::path::Path::new(p).is_file())
            .unwrap_or(false);
        HistoryEntry {
            id,
            text,
            app_name,
            created_at,
            recording_path: if can_remake { path } else { None },
            can_remake,
            status,
        }
    }

    /// This PC's own finished dictations (not failed, not pulled from the phone), newest first.
    pub fn history_for_upload(&self, limit: i64) -> Result<Vec<CloudHistoryRow>, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT id, text, app_name, created_at FROM history
             WHERE cloud_id IS NULL AND (status IS NULL OR status != 'failed') AND text != ''
             ORDER BY id DESC LIMIT ?1",
        )?;
        let rows = stmt.query_map(params![limit.clamp(1, 1000)], |row| {
            Ok(CloudHistoryRow {
                id: row.get::<_, i64>(0)?.to_string(),
                text: row.get(1)?,
                app_name: row.get(2)?,
                created_at: row.get(3)?,
            })
        })?;
        rows.collect()
    }

    /// Add dictations made on another device. Not billed: the other device already was.
    /// Returns how many were new (cloud_id is unique, so repeats are skipped).
    pub fn import_cloud_history(&self, rows: &[CloudHistoryRow]) -> Result<usize, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut added = 0;
        for r in rows {
            if r.text.trim().is_empty() {
                continue;
            }
            added += conn.execute(
                "INSERT OR IGNORE INTO history (text, app_name, created_at, cloud_id) VALUES (?1, ?2, ?3, ?4)",
                params![r.text.trim(), r.app_name, r.created_at, r.id],
            )?;
        }
        Ok(added)
    }

    pub fn get_history(
        &self,
        search: &str,
        limit: i64,
        offset: i64,
    ) -> Result<Vec<HistoryEntry>, rusqlite::Error> {
        let limit = limit.clamp(1, 200);
        let offset = offset.max(0);
        let conn = self.conn.lock().unwrap();
        if search.is_empty() {
            let mut stmt = conn.prepare(
                "SELECT id, text, app_name, created_at, recording_path, status FROM history ORDER BY created_at DESC, id DESC LIMIT ?1 OFFSET ?2",
            )?;
            let rows = stmt.query_map(params![limit, offset], |row| {
                Ok(Self::map_history_row(
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                    row.get(5)?,
                ))
            })?;
            rows.collect()
        } else {
            let mut stmt = conn.prepare(
                "SELECT id, text, app_name, created_at, recording_path, status FROM history WHERE text LIKE '%' || ?1 || '%' ORDER BY created_at DESC, id DESC LIMIT ?2 OFFSET ?3",
            )?;
            let rows = stmt.query_map(params![search, limit, offset], |row| {
                Ok(Self::map_history_row(
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                    row.get(5)?,
                ))
            })?;
            rows.collect()
        }
    }

    pub fn get_dictionary(&self) -> Result<Vec<DictWord>, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare("SELECT id, word, boost FROM dictionary ORDER BY word")?;
        let rows = stmt.query_map([], |row| {
            Ok(DictWord {
                id: row.get(0)?,
                word: row.get(1)?,
                boost: row.get(2)?,
            })
        })?;
        rows.collect()
    }

    pub fn add_dict_word(&self, word: &str, boost: f32) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT OR REPLACE INTO dictionary (word, boost) VALUES (?1, ?2)",
            params![word, boost],
        )?;
        Ok(())
    }

    pub fn delete_dict_word(&self, id: i64) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM dictionary WHERE id = ?1", params![id])?;
        Ok(())
    }

    /// Words typing autocorrect must leave alone. Separate from the dictionary on purpose:
    /// the dictionary also boosts speech recognition and is only ever edited by the user.
    pub fn get_autocorrect_ignore(&self) -> Result<Vec<String>, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare("SELECT word FROM autocorrect_ignore ORDER BY word")?;
        let rows = stmt.query_map([], |row| row.get::<_, String>(0))?;
        rows.collect()
    }

    pub fn add_autocorrect_ignore(&self, word: &str) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT OR IGNORE INTO autocorrect_ignore (word) VALUES (?1)",
            params![word.trim().to_lowercase()],
        )?;
        Ok(())
    }

    pub fn delete_autocorrect_ignore(&self, word: &str) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM autocorrect_ignore WHERE word = ?1", params![word.to_lowercase()])?;
        Ok(())
    }

    /// Remove every learned "heard → meant" pair; they were auto-learned from edits and did harm.
    pub fn clear_substitutions(&self) -> Result<usize, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM learned_substitutions", [])
    }

    /// Learned ASR substitutions (from_phrase is stored lowercase).
    pub fn get_substitutions(&self) -> Result<Vec<(String, String)>, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut stmt =
            conn.prepare("SELECT from_phrase, to_phrase FROM learned_substitutions")?;
        let rows = stmt.query_map([], |row| Ok((row.get(0)?, row.get(1)?)))?;
        rows.collect()
    }

    pub fn upsert_substitution(
        &self,
        from_phrase: &str,
        to_phrase: &str,
    ) -> Result<(), rusqlite::Error> {
        const MAX_LEARNED: i64 = 400;
        let from_phrase = from_phrase.trim();
        let to_phrase = to_phrase.trim();
        if from_phrase.is_empty() || to_phrase.is_empty() {
            return Ok(());
        }
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT INTO learned_substitutions (from_phrase, to_phrase, updated_at)
             VALUES (?1, ?2, datetime('now'))
             ON CONFLICT(from_phrase) DO UPDATE SET
               to_phrase = excluded.to_phrase,
               updated_at = datetime('now')",
            params![from_phrase, to_phrase],
        )?;
        let count: i64 = conn.query_row(
            "SELECT COUNT(*) FROM learned_substitutions",
            [],
            |row| row.get(0),
        )?;
        if count > MAX_LEARNED {
            let extra = count - MAX_LEARNED;
            conn.execute(
                "DELETE FROM learned_substitutions WHERE rowid IN (
                   SELECT rowid FROM learned_substitutions
                   ORDER BY updated_at ASC LIMIT ?1
                 )",
                params![extra],
            )?;
        }
        Ok(())
    }

    pub fn get_macros(&self) -> Result<Vec<Macro>, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare("SELECT id, trigger, expansion FROM macros ORDER BY trigger")?;
        let rows = stmt.query_map([], |row| {
            Ok(Macro {
                id: row.get(0)?,
                trigger: row.get(1)?,
                expansion: row.get(2)?,
            })
        })?;
        rows.collect()
    }

    pub fn add_macro(&self, trigger: &str, expansion: &str) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "INSERT OR REPLACE INTO macros (trigger, expansion) VALUES (?1, ?2)",
            params![trigger, expansion],
        )?;
        Ok(())
    }

    pub fn delete_macro(&self, id: i64) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute("DELETE FROM macros WHERE id = ?1", params![id])?;
        Ok(())
    }

    /// Enabled profiles whose exe pattern is contained in `exe_lower`, in match-priority
    /// order. Same rows the tone matcher would keep, without loading every seeded rule.
    pub fn get_app_profiles_for_exe(
        &self,
        exe_lower: &str,
    ) -> Result<Vec<AppProfile>, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT id, exe_pattern, title_pattern, tone, enabled FROM app_profiles
             WHERE enabled = 1 AND exe_pattern <> '' AND instr(?1, lower(exe_pattern)) > 0
             ORDER BY
               CASE WHEN title_pattern = '' THEN 1 ELSE 0 END,
               length(title_pattern) DESC,
               exe_pattern COLLATE NOCASE",
        )?;
        let rows = stmt.query_map(params![exe_lower], |row| {
            Ok(AppProfile {
                id: row.get(0)?,
                exe_pattern: row.get(1)?,
                title_pattern: row.get(2)?,
                tone: row.get(3)?,
                enabled: row.get::<_, i32>(4)? != 0,
            })
        })?;
        rows.collect()
    }

    pub fn get_app_profiles(&self) -> Result<Vec<AppProfile>, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT id, exe_pattern, title_pattern, tone, enabled FROM app_profiles
             ORDER BY
               CASE WHEN title_pattern = '' THEN 1 ELSE 0 END,
               length(title_pattern) DESC,
               exe_pattern COLLATE NOCASE",
        )?;
        let rows = stmt.query_map([], |row| {
            Ok(AppProfile {
                id: row.get(0)?,
                exe_pattern: row.get(1)?,
                title_pattern: row.get(2)?,
                tone: row.get(3)?,
                enabled: row.get::<_, i32>(4)? != 0,
            })
        })?;
        rows.collect()
    }

    pub fn update_app_profile(
        &self,
        id: i64,
        tone: Option<&str>,
        enabled: Option<bool>,
    ) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        if let Some(t) = tone {
            conn.execute(
                "UPDATE app_profiles SET tone = ?1 WHERE id = ?2",
                params![t, id],
            )?;
        }
        if let Some(e) = enabled {
            conn.execute(
                "UPDATE app_profiles SET enabled = ?1 WHERE id = ?2",
                params![if e { 1 } else { 0 }, id],
            )?;
        }
        Ok(())
    }

    pub fn get_stats(&self) -> Result<Stats, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        // Word count via SQL space estimate — never materialize every history text.
        let (total_entries, total_words, days_active): (i64, i64, i64) = conn.query_row(
            "SELECT
                COUNT(*),
                COALESCE(SUM(
                    CASE
                        WHEN TRIM(text) = '' THEN 0
                        ELSE LENGTH(TRIM(text))
                             - LENGTH(REPLACE(TRIM(text), ' ', ''))
                             + 1
                    END
                ), 0),
                COUNT(DISTINCT date(created_at))
             FROM history
             WHERE status IS NULL",
            [],
            |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
        )?;
        Ok(Stats {
            total_words,
            total_entries,
            days_active,
            avg_wpm: if total_entries > 0 {
                // rough estimate assuming ~3s per dictation average
                ((total_words as f64) / (total_entries as f64 * 0.05)).round() as i64
            } else {
                0
            },
        })
    }

    pub fn get_history_by_id(&self, id: i64) -> Result<Option<HistoryEntry>, rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        match conn.query_row(
            "SELECT id, text, app_name, created_at, recording_path, status FROM history WHERE id = ?1",
            params![id],
            |row| {
                Ok(Self::map_history_row(
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                    row.get(5)?,
                ))
            },
        ) {
            Ok(e) => Ok(Some(e)),
            Err(rusqlite::Error::QueryReturnedNoRows) => Ok(None),
            Err(e) => Err(e),
        }
    }

    pub fn update_history_text(&self, id: i64, text: &str) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        conn.execute(
            "UPDATE history SET text = ?1, status = NULL WHERE id = ?2",
            params![text, id],
        )?;
        Ok(())
    }

    pub fn delete_history(&self, id: i64) -> Result<(), rusqlite::Error> {
        let path: Option<String> = {
            let conn = self.conn.lock().unwrap();
            conn.query_row(
                "SELECT recording_path FROM history WHERE id = ?1",
                params![id],
                |row| row.get::<_, Option<String>>(0),
            )
            .ok()
            .flatten()
            .filter(|p| !p.is_empty())
        };
        if let Some(path) = path {
            crate::recording::delete_recording_file(&path);
        }
        self.conn.lock().unwrap().execute("DELETE FROM history WHERE id = ?1", params![id])?;
        crate::corrections::delete(&crate::corrections::dir(), id);
        Ok(())
    }

    pub fn delete_history_many(&self, ids: &[i64]) -> Result<usize, rusqlite::Error> {
        if ids.is_empty() {
            return Ok(0);
        }
        let mut deleted = 0usize;
        for id in ids {
            self.delete_history(*id)?;
            deleted += 1;
        }
        Ok(deleted)
    }

    pub fn clear_all_history(&self) -> Result<(), rusqlite::Error> {
        let conn = self.conn.lock().unwrap();
        let mut stmt = conn.prepare(
            "SELECT recording_path FROM history WHERE recording_path IS NOT NULL AND recording_path != ''",
        )?;
        let paths: Vec<String> = stmt
            .query_map([], |row| row.get(0))?
            .filter_map(|r| r.ok())
            .collect();
        drop(stmt);
        for path in paths {
            crate::recording::delete_recording_file(&path);
        }
        conn.execute("DELETE FROM history", [])?;
        drop(conn);
        if let Err(e) = crate::corrections::delete_all(&crate::corrections::dir()) {
            log::warn!("Could not delete the saved corrections: {e}");
        }
        Ok(())
    }

    /// Reset local "signed in" / session meta so the app returns to a clean state.
    pub fn clear_session_meta(&self) -> Result<(), rusqlite::Error> {
        self.set_onboarded(false)?;
        let conn = self.conn.lock().unwrap();
        // Drop preference keys that imply a configured local account/session.
        for key in [
            "user_name",
            "plan_tier",
            "plan_updated_at",
            "usage_bonus",
            "usage_bonus_week",
            "account_email",
            "dictation_unlocked",
            "deepgram_api_key",
            "llm_api_key",
            "api_key",
            "profile_first_name",
            "profile_last_name",
            "profile_avatar",
        ] {
            let _ = conn.execute("DELETE FROM meta WHERE key = ?1", params![key]);
        }
        Ok(())
    }

    pub fn seed_default_profiles(&self) -> Result<(), rusqlite::Error> {
        // Skip the hundreds of INSERT OR IGNORE rows once the seed has landed.
        if self
            .get_setting("profiles_seed_rev")
            .ok()
            .flatten()
            .as_deref()
            == Some("1")
        {
            return Ok(());
        }
        let defaults = crate::profiles::defaults::all_default_profiles();
        let conn = self.conn.lock().unwrap();
        // Unique index makes INSERT OR IGNORE skip existing (exe, title) pairs
        // so user tone/enabled customizations are never overwritten.
        let tx = conn.unchecked_transaction()?;
        {
            let mut stmt = tx.prepare(
                "INSERT OR IGNORE INTO app_profiles (exe_pattern, title_pattern, tone)
                 VALUES (?1, ?2, ?3)",
            )?;
            for (exe, title, tone) in defaults {
                stmt.execute(params![exe, title, tone])?;
            }
        }
        tx.commit()?;
        drop(conn);
        let _ = self.set_setting("profiles_seed_rev", "1");
        Ok(())
    }
}

#[derive(Debug, Serialize, Clone)]
pub struct Stats {
    pub total_words: i64,
    pub total_entries: i64,
    pub days_active: i64,
    pub avg_wpm: i64,
}

fn dirs_data_dir() -> String {
    data_dir()
}

pub fn data_dir() -> String {
    // A second copy under test must not write into the user's own history.
    if let Some(dir) = std::env::var_os("MAXSPEECH_DATA_DIR") {
        return dir.to_string_lossy().into_owned();
    }
    // Prefer the OS app-data location (dirs::data_dir):
    // Windows: %APPDATA%\MaxSpeech (Roaming)
    // macOS: ~/Library/Application Support/MaxSpeech
    // Linux: $XDG_DATA_HOME/MaxSpeech or ~/.local/share/MaxSpeech
    if let Some(base) = dirs::data_dir() {
        return base.join("MaxSpeech").to_string_lossy().into_owned();
    }
    if let Some(d) = std::env::var_os("APPDATA").or_else(|| std::env::var_os("LOCALAPPDATA"))
    {
        return std::path::Path::new(&d)
            .join("MaxSpeech")
            .to_string_lossy()
            .into_owned();
    }
    "maxspeech_data".to_string()
}

#[cfg(test)]
mod stats_tests {
    use super::*;

    fn mem_store() -> Store {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE history (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 text TEXT NOT NULL,
                 app_name TEXT NOT NULL DEFAULT '',
                 created_at TEXT NOT NULL DEFAULT (datetime('now')),
                 recording_path TEXT,
                 status TEXT
             );",
        )
        .unwrap();
        Store {
            conn: Mutex::new(conn),
        }
    }

    #[test]
    fn get_stats_uses_sql_aggregates_not_row_loads() {
        let store = mem_store();
        {
            let conn = store.conn.lock().unwrap();
            for text in ["one two", "three four five", ""] {
                conn.execute(
                    "INSERT INTO history (text, app_name) VALUES (?1, 'test')",
                    params![text],
                )
                .unwrap();
            }
            conn.execute(
                "INSERT INTO history (text, app_name, status) VALUES ('ignored failed', 'test', 'failed')",
                [],
            )
            .unwrap();
        }
        let stats = store.get_stats().unwrap();
        assert_eq!(stats.total_entries, 3);
        // Space-count estimate: "one two"=2, "three four five"=3, ""=0
        assert_eq!(stats.total_words, 5);
        assert!(stats.days_active >= 1);
    }
}

#[cfg(test)]
mod cloud_history_tests {
    use super::*;

    #[test]
    fn imports_once_and_never_reuploads_phone_rows() {
        let conn = Connection::open_in_memory().unwrap();
        conn.execute_batch(
            "CREATE TABLE history (
                 id INTEGER PRIMARY KEY AUTOINCREMENT,
                 text TEXT NOT NULL,
                 app_name TEXT NOT NULL DEFAULT '',
                 created_at TEXT NOT NULL DEFAULT (datetime('now')),
                 recording_path TEXT,
                 status TEXT
             );
             CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT);
             CREATE TABLE app_profiles (id INTEGER PRIMARY KEY AUTOINCREMENT, exe_pattern TEXT NOT NULL, title_pattern TEXT NOT NULL DEFAULT '', tone TEXT NOT NULL, enabled INTEGER NOT NULL DEFAULT 1);",
        )
        .unwrap();
        let store = Store { conn: Mutex::new(conn) };
        store.migrate().unwrap();
        store.add_history("typed on pc", "Code").unwrap();
        let phone = CloudHistoryRow {
            id: "6a0d796c-7baf-4f94-b52d-dcb64ee1cfca".into(),
            text: "said on phone".into(),
            app_name: "Messages".into(),
            created_at: "2020-01-01 10:00:00".into(),
        };
        assert_eq!(store.import_cloud_history(&[phone.clone()]).unwrap(), 1);
        assert_eq!(store.import_cloud_history(&[phone]).unwrap(), 0);
        let up = store.history_for_upload(100).unwrap();
        assert_eq!(up.len(), 1);
        assert_eq!(up[0].text, "typed on pc");
        let all = store.get_history("", 10, 0).unwrap();
        assert_eq!(all.len(), 2);
        assert_eq!(all.last().unwrap().text, "said on phone");
    }
}
