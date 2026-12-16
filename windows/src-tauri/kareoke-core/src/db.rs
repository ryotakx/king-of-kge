use crate::models::{LibraryError, Song};
use parking_lot::Mutex;
use rusqlite::{params, Connection};
use std::path::Path;

pub struct SongDatabase {
    conn: Mutex<Connection>,
}

impl SongDatabase {
    pub fn open(path: &Path) -> Result<Self, LibraryError> {
        let conn = Connection::open(path)
            .map_err(|e| LibraryError::new(format!("Unable to open local database: {e}")))?;
        conn.execute_batch(
            "PRAGMA journal_mode=WAL;
             PRAGMA synchronous=NORMAL;
             PRAGMA busy_timeout=5000;
             CREATE TABLE IF NOT EXISTS songs (id TEXT PRIMARY KEY, payload BLOB NOT NULL);",
        )
        .map_err(|e| LibraryError::new(format!("Unable to initialize local database: {e}")))?;
        Ok(Self {
            conn: Mutex::new(conn),
        })
    }

    pub fn read(&self) -> Result<Vec<Song>, LibraryError> {
        let conn = self.conn.lock();
        let mut stmt = conn
            .prepare("SELECT payload FROM songs")
            .map_err(|e| LibraryError::new(format!("Unable to access local database: {e}")))?;
        let rows = stmt
            .query_map([], |row| row.get::<_, Vec<u8>>(0))
            .map_err(|e| LibraryError::new(format!("Unable to read local database: {e}")))?;
        let mut songs = Vec::new();
        for row in rows {
            if let Ok(bytes) = row {
                if !bytes.is_empty() {
                    if let Ok(song) = serde_json::from_slice::<Song>(&bytes) {
                        songs.push(song);
                    }
                }
            }
        }
        Ok(songs)
    }

    pub fn save(&self, song: &Song) -> Result<(), LibraryError> {
        let payload = serde_json::to_vec(song)
            .map_err(|e| LibraryError::new(format!("Failed to serialize song: {e}")))?;
        let conn = self.conn.lock();
        conn.execute(
            "INSERT INTO songs (id, payload) VALUES (?1, ?2) ON CONFLICT(id) DO UPDATE SET payload=excluded.payload",
            params![song.id, payload],
        )
        .map_err(|e| LibraryError::new(format!("Database write failed: {e}")))?;
        Ok(())
    }

    pub fn remove(&self, song_id: &str) -> Result<(), LibraryError> {
        let conn = self.conn.lock();
        conn.execute("DELETE FROM songs WHERE id = ?1", params![song_id])
            .map_err(|e| LibraryError::new(format!("Unable to remove track: {e}")))?;
        Ok(())
    }
}
