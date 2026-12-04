use ropey::Rope;
use serde::{Deserialize, Serialize};
use std::collections::HashSet;
use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use thiserror::Error;
use tree_sitter::{Language, Node, Parser, Tree};

const HISTORY_LIMIT: usize = 1_000;

#[derive(Debug, Error)]
pub enum EditorError {
    #[error("I/O error for {path}: {source}")]
    Io {
        path: PathBuf,
        #[source]
        source: std::io::Error,
    },
    #[error("UTF-16 offset {offset} is outside the document or splits a surrogate pair")]
    InvalidUtf16Offset { offset: usize },
    #[error("Replacement start {start} is after end {end}")]
    InvalidRange { start: usize, end: usize },
    #[error("Invalid search expression: {0}")]
    InvalidRegex(#[from] regex::Error),
    #[error("Tree-sitter rejected the {0} grammar")]
    Grammar(&'static str),
    #[error("Cannot save a document without a path")]
    MissingPath,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct SearchMatch {
    pub start: usize,
    pub end: usize,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "lowercase")]
pub enum HighlightKind {
    Keyword,
    String,
    Comment,
    Number,
    Type,
    Function,
    Property,
    Operator,
    Punctuation,
    Variable,
    Tag,
    Attribute,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Serialize, Deserialize)]
pub struct HighlightSpan {
    pub start: usize,
    pub end: usize,
    pub kind: HighlightKind,
}

#[derive(Debug, Clone)]
struct EditRecord {
    start_char: usize,
    old_text: String,
    new_text: String,
}

#[derive(Debug, Clone, Copy)]
enum LanguageId {
    Rust,
    Kotlin,
    Java,
    JavaScript,
    TypeScript,
    Tsx,
    Python,
    C,
    Cpp,
    Json,
    Toml,
    Yaml,
    Markdown,
    Xml,
}

impl LanguageId {
    fn from_path(path: &Path) -> Option<Self> {
        let extension = path.extension()?.to_str()?.to_ascii_lowercase();
        Some(match extension.as_str() {
            "rs" => Self::Rust,
            "kt" | "kts" => Self::Kotlin,
            "java" => Self::Java,
            "js" | "mjs" | "cjs" | "jsx" => Self::JavaScript,
            "ts" | "mts" | "cts" => Self::TypeScript,
            "tsx" => Self::Tsx,
            "py" | "pyi" => Self::Python,
            "c" | "h" => Self::C,
            "cc" | "cpp" | "cxx" | "hpp" | "hh" | "hxx" => Self::Cpp,
            "json" | "jsonc" => Self::Json,
            "toml" => Self::Toml,
            "yaml" | "yml" => Self::Yaml,
            "md" | "markdown" => Self::Markdown,
            "xml" | "svg" | "xhtml" => Self::Xml,
            _ => return None,
        })
    }

    fn name(self) -> &'static str {
        match self {
            Self::Rust => "Rust",
            Self::Kotlin => "Kotlin",
            Self::Java => "Java",
            Self::JavaScript => "JavaScript",
            Self::TypeScript | Self::Tsx => "TypeScript",
            Self::Python => "Python",
            Self::C => "C",
            Self::Cpp => "C++",
            Self::Json => "JSON",
            Self::Toml => "TOML",
            Self::Yaml => "YAML",
            Self::Markdown => "Markdown",
            Self::Xml => "XML",
        }
    }

    fn language(self) -> Result<Language, EditorError> {
        Ok(match self {
            Self::Rust => tree_sitter_rust::LANGUAGE.into(),
            Self::Kotlin => tree_sitter_kotlin::LANGUAGE.into(),
            Self::Java => tree_sitter_java::LANGUAGE.into(),
            Self::JavaScript => tree_sitter_javascript::LANGUAGE.into(),
            Self::TypeScript => tree_sitter_typescript::LANGUAGE_TYPESCRIPT.into(),
            Self::Tsx => tree_sitter_typescript::LANGUAGE_TSX.into(),
            Self::Python => tree_sitter_python::LANGUAGE.into(),
            Self::C => tree_sitter_c::LANGUAGE.into(),
            Self::Cpp => tree_sitter_cpp::LANGUAGE.into(),
            Self::Json => tree_sitter_json::LANGUAGE.into(),
            Self::Toml => tree_sitter_toml_ng::LANGUAGE.into(),
            Self::Yaml => tree_sitter_yaml::LANGUAGE.into(),
            Self::Markdown => tree_sitter_md::LANGUAGE.into(),
            Self::Xml => tree_sitter_xml::LANGUAGE_XML.into(),
        })
    }
}

pub struct Editor {
    path: PathBuf,
    rope: Rope,
    language: Option<LanguageId>,
    tree: Option<Tree>,
    revision: u64,
    undo: Vec<EditRecord>,
    redo: Vec<EditRecord>,
}

impl Editor {
    pub fn open(path: impl Into<PathBuf>, initial_text: String) -> Result<Self, EditorError> {
        let path = path.into();
        let text = if path.as_os_str().is_empty() {
            initial_text
        } else if path.exists() {
            fs::read_to_string(&path).map_err(|source| EditorError::Io {
                path: path.clone(),
                source,
            })?
        } else {
            initial_text
        };
        let language = LanguageId::from_path(&path);
        Ok(Self {
            path,
            rope: Rope::from_str(&text),
            language,
            tree: None,
            revision: 0,
            undo: Vec::new(),
            redo: Vec::new(),
        })
    }

    pub fn text(&self) -> String {
        self.rope.to_string()
    }

    pub fn line_count(&self) -> usize {
        self.rope.len_lines()
    }

    pub fn line(&self, line: usize) -> Option<String> {
        let value = self.rope.get_line(line)?;
        let mut value = value.to_string();
        if value.ends_with('\n') {
            value.pop();
            if value.ends_with('\r') {
                value.pop();
            }
        }
        Some(value)
    }

    pub fn revision(&self) -> u64 {
        self.revision
    }

    fn utf16_to_char(&self, offset: usize) -> Result<usize, EditorError> {
        let character = self
            .rope
            .try_utf16_cu_to_char(offset)
            .map_err(|_| EditorError::InvalidUtf16Offset { offset })?;
        if self.rope.char_to_utf16_cu(character) != offset {
            return Err(EditorError::InvalidUtf16Offset { offset });
        }
        Ok(character)
    }

    fn char_to_utf16(&self, offset: usize) -> usize {
        self.rope.char_to_utf16_cu(offset)
    }

    fn replace_chars(&mut self, start: usize, end: usize, text: &str) {
        self.rope.remove(start..end);
        if !text.is_empty() {
            self.rope.insert(start, text);
        }
        self.tree = None;
        self.revision = self.revision.wrapping_add(1);
    }

    pub fn replace(
        &mut self,
        start_utf16: usize,
        end_utf16: usize,
        text: String,
    ) -> Result<u64, EditorError> {
        if start_utf16 > end_utf16 {
            return Err(EditorError::InvalidRange {
                start: start_utf16,
                end: end_utf16,
            });
        }
        let start = self.utf16_to_char(start_utf16)?;
        let end = self.utf16_to_char(end_utf16)?;
        let old_text: String = self.rope.slice(start..end).into();
        if old_text == text {
            return Ok(self.revision);
        }
        let record = EditRecord {
            start_char: start,
            old_text,
            new_text: text.clone(),
        };
        self.replace_chars(start, end, &text);
        self.undo.push(record);
        if self.undo.len() > HISTORY_LIMIT {
            self.undo.remove(0);
        }
        self.redo.clear();
        Ok(self.revision)
    }

    pub fn undo(&mut self) -> Option<u64> {
        let record = self.undo.pop()?;
        let end = record.start_char + record.new_text.chars().count();
        self.replace_chars(record.start_char, end, &record.old_text);
        self.redo.push(record);
        Some(self.revision)
    }

    pub fn redo(&mut self) -> Option<u64> {
        let record = self.redo.pop()?;
        let end = record.start_char + record.old_text.chars().count();
        self.replace_chars(record.start_char, end, &record.new_text);
        self.undo.push(record);
        Some(self.revision)
    }

    pub fn search(
        &self,
        pattern: &str,
        regex: bool,
        case_sensitive: bool,
    ) -> Result<Vec<SearchMatch>, EditorError> {
        let expression = if regex {
            pattern.to_owned()
        } else {
            regex::escape(pattern)
        };
        let matcher = regex::RegexBuilder::new(&expression)
            .case_insensitive(!case_sensitive)
            .multi_line(true)
            .build()?;
        let text = self.text();
        matcher
            .find_iter(&text)
            .map(|found| {
                let start_char = self.rope.byte_to_char(found.start());
                let end_char = self.rope.byte_to_char(found.end());
                Ok(SearchMatch {
                    start: self.char_to_utf16(start_char),
                    end: self.char_to_utf16(end_char),
                })
            })
            .collect()
    }

    fn parse(&mut self) -> Result<Option<&Tree>, EditorError> {
        if self.tree.is_some() {
            return Ok(self.tree.as_ref());
        }
        let Some(language_id) = self.language else {
            return Ok(None);
        };
        let mut parser = Parser::new();
        parser
            .set_language(&language_id.language()?)
            .map_err(|_| EditorError::Grammar(language_id.name()))?;
        self.tree = parser.parse(self.text(), None);
        Ok(self.tree.as_ref())
    }

    pub fn highlights(&mut self, start_line: usize, end_line: usize) -> Vec<HighlightSpan> {
        if start_line >= end_line || start_line >= self.line_count() {
            return Vec::new();
        }
        let start_byte = self.rope.line_to_byte(start_line);
        let end_line = end_line.min(self.line_count());
        let end_byte = self.rope.line_to_byte(end_line);
        let Ok(Some(tree)) = self.parse() else {
            return Vec::new();
        };
        let mut byte_spans = Vec::new();
        collect_highlights(tree.root_node(), None, &mut byte_spans);
        byte_spans.retain(|(start, end, _)| *end > start_byte && *start < end_byte);
        byte_spans.sort_by_key(|(start, end, _)| (*start, *end));
        byte_spans.dedup();
        let mut previous_end = 0;
        let mut spans: Vec<HighlightSpan> = Vec::new();
        for (start, end, kind) in byte_spans {
            if start < previous_end || start >= end || end > self.rope.len_bytes() {
                continue;
            }
            previous_end = end;
            let start = self.char_to_utf16(self.rope.byte_to_char(start));
            let end = self.char_to_utf16(self.rope.byte_to_char(end));
            if let Some(last) = spans.last_mut() {
                if last.end == start && last.kind == kind {
                    last.end = end;
                    continue;
                }
            }
            spans.push(HighlightSpan { start, end, kind });
        }
        spans
    }

    pub fn matching_bracket(&self, offset_utf16: usize) -> Option<usize> {
        let target = self.utf16_to_char(offset_utf16).ok()?;
        let target_char = self.rope.get_char(target)?;
        if !matches!(target_char, '(' | ')' | '[' | ']' | '{' | '}') {
            return None;
        }
        let mut stack = Vec::new();
        for (index, value) in self.rope.chars().enumerate() {
            match value {
                '(' | '[' | '{' => stack.push((value, index)),
                ')' | ']' | '}' => {
                    let (open, open_index) = stack.pop()?;
                    if !pairs(open, value) {
                        return None;
                    }
                    if index == target {
                        return Some(self.char_to_utf16(open_index));
                    }
                    if open_index == target {
                        return Some(self.char_to_utf16(index));
                    }
                }
                _ => {}
            }
        }
        None
    }

    pub fn foldable_lines(&mut self) -> Vec<usize> {
        let mut lines = HashSet::new();
        if let Ok(Some(tree)) = self.parse() {
            collect_folds(tree.root_node(), &mut lines);
        } else {
            for (index, line) in self.rope.lines().enumerate() {
                let text: String = line.into();
                if text.trim_end().ends_with('{') {
                    lines.insert(index);
                }
            }
        }
        let mut lines: Vec<_> = lines.into_iter().collect();
        lines.sort_unstable();
        lines
    }

    pub fn save(&mut self) -> Result<u64, EditorError> {
        if self.path.as_os_str().is_empty() {
            return Err(EditorError::MissingPath);
        }
        let parent = self
            .path
            .parent()
            .filter(|p| !p.as_os_str().is_empty())
            .unwrap_or(Path::new("."));
        fs::create_dir_all(parent).map_err(|source| EditorError::Io {
            path: parent.to_path_buf(),
            source,
        })?;
        let file_name = self
            .path
            .file_name()
            .and_then(|name| name.to_str())
            .ok_or(EditorError::MissingPath)?;
        let temporary = parent.join(format!(
            ".{file_name}.dango-{}-{}.tmp",
            std::process::id(),
            self.revision
        ));
        let result = (|| {
            let mut file = fs::File::create(&temporary).map_err(|source| EditorError::Io {
                path: temporary.clone(),
                source,
            })?;
            if let Ok(metadata) = fs::metadata(&self.path) {
                let permissions = metadata.permissions();
                file.set_permissions(permissions)
                    .map_err(|source| EditorError::Io {
                        path: temporary.clone(),
                        source,
                    })?;
            }
            for chunk in self.rope.chunks() {
                file.write_all(chunk.as_bytes())
                    .map_err(|source| EditorError::Io {
                        path: temporary.clone(),
                        source,
                    })?;
            }
            file.sync_all().map_err(|source| EditorError::Io {
                path: temporary.clone(),
                source,
            })?;
            fs::rename(&temporary, &self.path).map_err(|source| EditorError::Io {
                path: self.path.clone(),
                source,
            })?;
            Ok(self.revision)
        })();
        if result.is_err() {
            let _ = fs::remove_file(&temporary);
        }
        result
    }
}

impl Drop for Editor {
    fn drop(&mut self) {
        self.undo.clear();
        self.redo.clear();
    }
}

fn pairs(open: char, close: char) -> bool {
    matches!((open, close), ('(', ')') | ('[', ']') | ('{', '}'))
}

fn collect_folds(node: Node<'_>, lines: &mut HashSet<usize>) {
    let start = node.start_position().row;
    let end = node.end_position().row;
    if node.is_named() && end > start && node.parent().is_some() {
        let kind = node.kind();
        if kind.contains("block")
            || kind.contains("declaration")
            || kind.contains("definition")
            || kind.contains("class")
            || kind.contains("function")
            || kind.contains("object")
            || kind.contains("array")
            || kind.contains("element")
        {
            lines.insert(start);
        }
    }
    let mut cursor = node.walk();
    for child in node.children(&mut cursor) {
        collect_folds(child, lines);
    }
}

fn collect_highlights(
    node: Node<'_>,
    parent: Option<Node<'_>>,
    output: &mut Vec<(usize, usize, HighlightKind)>,
) {
    if let Some(highlight) = classify_node(node, parent) {
        if node.child_count() == 0 {
            output.push((node.start_byte(), node.end_byte(), highlight));
            return;
        }
    }
    let mut cursor = node.walk();
    for child in node.children(&mut cursor) {
        collect_highlights(child, Some(node), output);
    }
}

fn classify_node(node: Node<'_>, parent: Option<Node<'_>>) -> Option<HighlightKind> {
    let kind = node.kind();
    let lower = kind.to_ascii_lowercase();
    if lower.contains("comment") {
        return Some(HighlightKind::Comment);
    }
    if lower.contains("string")
        || matches!(
            lower.as_str(),
            "char_literal" | "character_literal" | "escape_sequence"
        )
    {
        return Some(HighlightKind::String);
    }
    if lower.contains("integer")
        || lower.contains("float")
        || matches!(lower.as_str(), "number" | "number_literal")
    {
        return Some(HighlightKind::Number);
    }
    if lower.contains("tag_name") || lower == "tag" {
        return Some(HighlightKind::Tag);
    }
    if lower.contains("attribute_name") || lower == "attribute" {
        return Some(HighlightKind::Attribute);
    }
    if lower.contains("type_identifier")
        || lower == "class_type"
        || lower == "builtin_type"
        || lower == "primitive_type"
    {
        return Some(HighlightKind::Type);
    }
    if lower.contains("property_identifier") || lower == "field_identifier" || lower == "pair" {
        return Some(HighlightKind::Property);
    }
    if lower.contains("identifier") {
        if let Some(parent) = parent {
            let parent_kind = parent.kind();
            if parent_kind.contains("function")
                || parent_kind.contains("call")
                || parent_kind.contains("method")
            {
                return Some(HighlightKind::Function);
            }
            if parent_kind.contains("type") || parent_kind.contains("class") {
                return Some(HighlightKind::Type);
            }
        }
        return Some(HighlightKind::Variable);
    }
    if !node.is_named() {
        if matches!(
            kind,
            "(" | ")" | "[" | "]" | "{" | "}" | "<" | ">" | "," | ";" | "."
        ) {
            return Some(HighlightKind::Punctuation);
        }
        if matches!(
            kind,
            "+" | "-"
                | "*"
                | "/"
                | "%"
                | "="
                | "=="
                | "!="
                | "<="
                | ">="
                | "&&"
                | "||"
                | "!"
                | "=>"
                | "->"
                | ":"
                | "?"
        ) {
            return Some(HighlightKind::Operator);
        }
        return Some(HighlightKind::Keyword);
    }
    if lower.contains("keyword") || matches!(lower.as_str(), "true" | "false" | "null" | "none") {
        return Some(HighlightKind::Keyword);
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn editor(text: &str) -> Editor {
        Editor::open("test.rs", text.to_owned()).expect("test editor")
    }

    #[test]
    fn utf16_editing_and_search_preserve_surrogates() {
        let mut editor = editor("fn main() { println!(\"a😀b\"); }\n");
        let matches = editor.search("😀", false, true).expect("search");
        assert_eq!(matches.len(), 1);
        assert!(editor
            .replace(matches[0].start + 1, matches[0].start + 2, "x".into())
            .is_err());
        editor
            .replace(matches[0].start, matches[0].end, "世界".into())
            .expect("replace");
        assert!(editor.text().contains("a世界b"));
        assert_eq!(
            editor.search("世界", false, true).expect("search")[0],
            matches[0]
        );
    }

    #[test]
    fn undo_and_redo_restore_exact_text() {
        let mut editor = editor("one two");
        let original = editor.text();
        editor.replace(4, 7, "three 😀".into()).expect("edit");
        assert_eq!(editor.text(), "one three 😀");
        editor.undo();
        assert_eq!(editor.text(), original);
        editor.redo();
        assert_eq!(editor.text(), "one three 😀");
    }

    #[test]
    fn search_supports_literal_and_case_insensitive_regex() {
        let editor = editor("a.b Ab abb\n");
        assert_eq!(editor.search(".", false, true).expect("literal").len(), 1);
        let found = editor.search("a.", true, false).expect("regex");
        assert!(found.len() >= 3);
        assert!(editor.search("[", true, false).is_err());
    }

    #[test]
    fn matches_nested_brackets() {
        let editor = editor("{ a: [1, { b: 2 }] }");
        assert_eq!(editor.matching_bracket(0), Some(19));
        assert_eq!(editor.matching_bracket(19), Some(0));
        assert_eq!(editor.matching_bracket(5), Some(17));
    }

    #[test]
    fn grammars_produce_spans_and_folds() {
        for (path, text) in [
            ("main.rs", "fn main() {\n let value = 42; // answer\n}\n"),
            ("Main.kt", "fun main() {\n val value = 42 // answer\n}\n"),
            ("Main.java", "class Main {\n int value = 42; // answer\n}\n"),
            ("main.py", "def main():\n    value = 42 # answer\n"),
            ("main.json", "{\n  \"value\": 42\n}\n"),
            ("main.toml", "[section]\nvalue = 42\n"),
            ("main.yaml", "section:\n  value: 42\n"),
            ("main.md", "# Heading\n\nSome **text**.\n"),
            ("main.xml", "<root>\n  <value>42</value>\n</root>\n"),
        ] {
            let mut editor = Editor::open(path, text.into()).expect("open");
            assert!(
                !editor.highlights(0, editor.line_count()).is_empty(),
                "no highlights for {path}"
            );
        }
    }

    #[test]
    fn folds_a_block_starting_on_the_first_line() {
        let mut editor = editor("fn main() {\n    work();\n}\n");
        assert!(editor.foldable_lines().contains(&0));
    }

    #[test]
    fn save_is_atomic_and_preserves_content() {
        let directory =
            std::env::temp_dir().join(format!("dango-editor-test-{}", std::process::id()));
        fs::create_dir_all(&directory).expect("directory");
        let path = directory.join("unicode.rs");
        let mut editor = Editor::open(&path, "const VALUE: &str = \"😀\";\n".into()).expect("open");
        editor.save().expect("save");
        assert_eq!(fs::read_to_string(&path).expect("read"), editor.text());
        fs::remove_dir_all(directory).expect("cleanup");
    }
}
