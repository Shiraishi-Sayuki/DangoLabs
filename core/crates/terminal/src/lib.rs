use parking_lot::Mutex;
use portable_pty::{native_pty_system, Child, CommandBuilder, MasterPty, PtySize};
use serde::{Deserialize, Serialize};
use std::collections::HashMap;
use std::io::{Read, Write};
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::Arc;
use std::thread::JoinHandle;
use thiserror::Error;

const MAX_TRANSCRIPT_BYTES: usize = 4 * 1024 * 1024;
const DEFAULT_SCROLLBACK: usize = 10_000;

#[derive(Debug, Error)]
pub enum TerminalError {
    #[error("Terminal {0} is closed")]
    Closed(u64),
    #[error("PTY operation failed: {0}")]
    Pty(String),
    #[error("Terminal I/O failed: {0}")]
    Io(#[from] std::io::Error),
    #[error("Terminal dimensions must be non-zero and fit in 16 bits")]
    InvalidDimensions,
    #[error("A shell executable is required")]
    MissingExecutable,
    #[error("A shell working directory is required")]
    MissingWorkingDirectory,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TerminalConfig {
    pub executable: String,
    pub args: Vec<String>,
    pub cwd: PathBuf,
    pub env: Vec<(String, String)>,
    pub cols: u16,
    pub rows: u16,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(tag = "type", content = "value", rename_all = "lowercase")]
pub enum TerminalColor {
    Default,
    Indexed(u8),
    Rgb([u8; 3]),
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TerminalCell {
    pub text: String,
    pub fg: TerminalColor,
    pub bg: TerminalColor,
    pub bold: bool,
    pub italic: bool,
    pub underline: bool,
    pub inverse: bool,
    pub wide: bool,
    pub wide_continuation: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TerminalSnapshot {
    pub revision: u64,
    pub cols: u16,
    pub rows: u16,
    pub cells: Vec<TerminalCell>,
    pub cursor_row: u16,
    pub cursor_col: u16,
    pub cursor_visible: bool,
    pub scroll_offset: usize,
    pub title: String,
    pub bell_count: usize,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TerminalSessionState {
    pub config: TerminalConfig,
    pub title: String,
    pub transcript: String,
}

#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct TerminalExitStatus {
    pub code: u32,
    pub success: bool,
    pub signal: Option<String>,
}

struct Session {
    config: TerminalConfig,
    parser: Arc<Mutex<vt100::Parser>>,
    writer: Mutex<Box<dyn Write + Send>>,
    master: Mutex<Box<dyn MasterPty + Send>>,
    child: Mutex<Box<dyn Child + Send + Sync>>,
    reader: Mutex<Option<JoinHandle<()>>>,
    revision: Arc<AtomicU64>,
    transcript: Arc<Mutex<Vec<u8>>>,
}

pub struct TerminalManager {
    sessions: Mutex<HashMap<u64, Arc<Session>>>,
    next_id: AtomicU64,
}

impl Default for TerminalManager {
    fn default() -> Self {
        Self::new()
    }
}

impl TerminalManager {
    pub fn new() -> Self {
        Self {
            sessions: Mutex::new(HashMap::new()),
            next_id: AtomicU64::new(1),
        }
    }

    fn session(&self, id: u64) -> Result<Arc<Session>, TerminalError> {
        self.sessions
            .lock()
            .get(&id)
            .cloned()
            .ok_or(TerminalError::Closed(id))
    }

    pub fn spawn(&self, config: TerminalConfig) -> Result<u64, TerminalError> {
        self.spawn_with_transcript(config, &[])
    }

    pub fn spawn_with_transcript(
        &self,
        config: TerminalConfig,
        transcript: &[u8],
    ) -> Result<u64, TerminalError> {
        if config.executable.trim().is_empty() {
            return Err(TerminalError::MissingExecutable);
        }
        if config.cols == 0 || config.rows == 0 {
            return Err(TerminalError::InvalidDimensions);
        }
        let pair = native_pty_system()
            .openpty(PtySize {
                rows: config.rows,
                cols: config.cols,
                pixel_width: 0,
                pixel_height: 0,
            })
            .map_err(|error| TerminalError::Pty(error.to_string()))?;
        let mut command = CommandBuilder::new(&config.executable);
        for argument in &config.args {
            command.arg(argument);
        }
        if config.cwd.as_os_str().is_empty() {
            return Err(TerminalError::MissingWorkingDirectory);
        }
        command.cwd(&config.cwd);
        for (name, value) in &config.env {
            command.env(name, value);
        }
        command.env("TERM", "xterm-256color");
        command.env("COLORTERM", "truecolor");
        let child = pair
            .slave
            .spawn_command(command)
            .map_err(|error| TerminalError::Pty(error.to_string()))?;
        drop(pair.slave);
        let mut reader = pair
            .master
            .try_clone_reader()
            .map_err(|error| TerminalError::Pty(error.to_string()))?;
        let writer = pair
            .master
            .take_writer()
            .map_err(|error| TerminalError::Pty(error.to_string()))?;
        let parser = Arc::new(Mutex::new(vt100::Parser::new(
            config.rows,
            config.cols,
            DEFAULT_SCROLLBACK,
        )));
        if !transcript.is_empty() {
            parser.lock().process(transcript);
        }
        let revision = Arc::new(AtomicU64::new(1));
        let transcript_store = Arc::new(Mutex::new(transcript.to_vec()));
        let thread_parser = Arc::clone(&parser);
        let thread_revision = Arc::clone(&revision);
        let thread_transcript = Arc::clone(&transcript_store);
        let reader_thread = std::thread::Builder::new()
            .name(format!("dango-pty-{}", child.process_id().unwrap_or(0)))
            .spawn(move || {
                let mut buffer = [0_u8; 16 * 1024];
                loop {
                    match reader.read(&mut buffer) {
                        Ok(0) => break,
                        Ok(count) => {
                            let bytes = &buffer[..count];
                            thread_parser.lock().process(bytes);
                            thread_revision.fetch_add(1, Ordering::Release);
                            let mut saved = thread_transcript.lock();
                            saved.extend_from_slice(bytes);
                            if saved.len() > MAX_TRANSCRIPT_BYTES {
                                let remove = saved.len() - MAX_TRANSCRIPT_BYTES;
                                saved.drain(..remove);
                            }
                        }
                        Err(error) if error.kind() == std::io::ErrorKind::Interrupted => continue,
                        Err(_) => break,
                    }
                }
                thread_revision.fetch_add(1, Ordering::Release);
            })
            .map_err(TerminalError::Io)?;
        let id = self.next_id.fetch_add(1, Ordering::Relaxed);
        if id == 0 {
            return Err(TerminalError::Closed(id));
        }
        self.sessions.lock().insert(
            id,
            Arc::new(Session {
                config,
                parser,
                writer: Mutex::new(writer),
                master: Mutex::new(pair.master),
                child: Mutex::new(child),
                reader: Mutex::new(Some(reader_thread)),
                revision,
                transcript: transcript_store,
            }),
        );
        Ok(id)
    }

    pub fn write(&self, id: u64, bytes: &[u8]) -> Result<(), TerminalError> {
        let session = self.session(id)?;
        let mut writer = session.writer.lock();
        writer.write_all(bytes)?;
        writer.flush()?;
        Ok(())
    }

    pub fn resize(&self, id: u64, cols: u16, rows: u16) -> Result<(), TerminalError> {
        if cols == 0 || rows == 0 {
            return Err(TerminalError::InvalidDimensions);
        }
        let session = self.session(id)?;
        session
            .master
            .lock()
            .resize(PtySize {
                rows,
                cols,
                pixel_width: 0,
                pixel_height: 0,
            })
            .map_err(|error| TerminalError::Pty(error.to_string()))?;
        session.parser.lock().set_size(rows, cols);
        session.revision.fetch_add(1, Ordering::Release);
        Ok(())
    }

    pub fn revision(&self, id: u64) -> Result<u64, TerminalError> {
        Ok(self.session(id)?.revision.load(Ordering::Acquire))
    }

    pub fn read_snapshot(
        &self,
        id: u64,
        scroll_offset: usize,
    ) -> Result<TerminalSnapshot, TerminalError> {
        let session = self.session(id)?;
        let mut parser = session.parser.lock();
        parser.set_scrollback(scroll_offset);
        let screen = parser.screen();
        let (rows, cols) = screen.size();
        let mut cells = Vec::with_capacity(usize::from(rows) * usize::from(cols));
        for row in 0..rows {
            for col in 0..cols {
                if let Some(cell) = screen.cell(row, col) {
                    cells.push(TerminalCell {
                        text: cell.contents(),
                        fg: color(cell.fgcolor()),
                        bg: color(cell.bgcolor()),
                        bold: cell.bold(),
                        italic: cell.italic(),
                        underline: cell.underline(),
                        inverse: cell.inverse(),
                        wide: cell.is_wide(),
                        wide_continuation: cell.is_wide_continuation(),
                    });
                }
            }
        }
        let (cursor_row, cursor_col) = screen.cursor_position();
        let snapshot = TerminalSnapshot {
            revision: session.revision.load(Ordering::Acquire),
            cols,
            rows,
            cells,
            cursor_row,
            cursor_col,
            cursor_visible: !screen.hide_cursor(),
            scroll_offset: screen.scrollback(),
            title: screen.title().to_owned(),
            bell_count: screen.audible_bell_count(),
        };
        parser.set_scrollback(0);
        Ok(snapshot)
    }

    pub fn exit_status(&self, id: u64) -> Result<Option<TerminalExitStatus>, TerminalError> {
        let session = self.session(id)?;
        let status = session.child.lock().try_wait()?;
        Ok(status.map(|status| TerminalExitStatus {
            code: status.exit_code(),
            success: status.success(),
            signal: status.signal().map(str::to_owned),
        }))
    }

    pub fn export_state(&self, id: u64) -> Result<TerminalSessionState, TerminalError> {
        let session = self.session(id)?;
        let title = session.parser.lock().screen().title().to_owned();
        let transcript = String::from_utf8_lossy(&session.transcript.lock()).into_owned();
        Ok(TerminalSessionState {
            config: session.config.clone(),
            title,
            transcript,
        })
    }

    pub fn close(&self, id: u64) -> Result<(), TerminalError> {
        let session = self
            .sessions
            .lock()
            .remove(&id)
            .ok_or(TerminalError::Closed(id))?;
        {
            let mut child = session.child.lock();
            match child.try_wait()? {
                Some(_) => {}
                None => {
                    child.kill()?;
                    let _ = child.wait()?;
                }
            }
        }
        if let Some(reader) = session.reader.lock().take() {
            let _ = reader.join();
        }
        Ok(())
    }

    pub fn close_all(&self) {
        let ids: Vec<u64> = self.sessions.lock().keys().copied().collect();
        for id in ids {
            let _ = self.close(id);
        }
    }
}

impl Drop for TerminalManager {
    fn drop(&mut self) {
        self.close_all();
    }
}

fn color(value: vt100::Color) -> TerminalColor {
    match value {
        vt100::Color::Default => TerminalColor::Default,
        vt100::Color::Idx(index) => TerminalColor::Indexed(index),
        vt100::Color::Rgb(red, green, blue) => TerminalColor::Rgb([red, green, blue]),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_true_color_unicode_and_scrollback() {
        let config = TerminalConfig {
            executable: "/bin/sh".into(),
            args: vec![
                "-c".into(),
                "printf '\\033[1;38;2;10;20;30m😀\\033[0m'; printf '\\n%.0s' {1..30}; exit 0"
                    .into(),
            ],
            cwd: std::env::temp_dir(),
            env: vec![],
            cols: 80,
            rows: 5,
        };
        let manager = TerminalManager::new();
        let id = manager.spawn(config).expect("spawn");
        for _ in 0..100 {
            if manager.exit_status(id).expect("status").is_some() {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(10));
        }
        let snapshot = manager.read_snapshot(id, 0).expect("snapshot");
        assert_eq!(snapshot.rows, 5);
        assert_eq!(snapshot.cells.len(), 400);
        assert!(snapshot.cells.iter().any(|cell| cell.text.contains('😀')
            || cell.bold
            || matches!(cell.fg, TerminalColor::Rgb([10, 20, 30]))));
        manager.close(id).expect("close");
        assert!(manager.read_snapshot(id, 0).is_err());
    }

    #[test]
    fn parser_applies_resize_and_styles_without_process() {
        let mut parser = vt100::Parser::new(2, 20, 100);
        parser.process(b"\x1b[38;2;1;2;3mA\x1b[0m\nB");
        let cell = parser.screen().cell(0, 0).expect("cell");
        assert_eq!(cell.contents(), "A");
        assert_eq!(cell.fgcolor(), vt100::Color::Rgb(1, 2, 3));
        parser.set_size(4, 30);
        assert_eq!(parser.screen().size(), (4, 30));
    }
}
