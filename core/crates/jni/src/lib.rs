use dango_editor::Editor;
use dango_package::{PackageConfig, PackageManager, ProgressCallback, Repository};
use dango_terminal::{TerminalConfig, TerminalManager};
use jni::objects::{JByteArray, JClass, JObject, JString};
use jni::sys::{jboolean, jbyte, jint, jintArray, jlong, JNI_FALSE};
use jni::JNIEnv;
use parking_lot::Mutex;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, LazyLock};

type SharedEditor = Arc<Mutex<Editor>>;
type Editors = HashMap<u64, SharedEditor>;

static EDITORS: LazyLock<Mutex<Editors>> = LazyLock::new(|| Mutex::new(HashMap::new()));
static NEXT_EDITOR: AtomicU64 = AtomicU64::new(1);

fn editors() -> &'static Mutex<Editors> {
    &EDITORS
}

fn editor(handle: jlong) -> Result<SharedEditor, String> {
    if handle <= 0 {
        return Err("Invalid editor handle".into());
    }
    editors()
        .lock()
        .get(&(handle as u64))
        .cloned()
        .ok_or_else(|| "Editor is closed".into())
}

fn string(env: &mut JNIEnv, value: JString) -> Result<String, String> {
    env.get_string(&value)
        .map(String::from)
        .map_err(|error| format!("Invalid Java string: {error}"))
}

fn throw(env: &mut JNIEnv, class: &str, message: String) {
    let _ = env.throw_new(class, message);
}

fn boundary<T>(
    env: &mut JNIEnv,
    default: T,
    body: impl FnOnce(&mut JNIEnv) -> Result<T, String>,
) -> T {
    match catch_unwind(AssertUnwindSafe(|| body(env))) {
        Ok(Ok(value)) => value,
        Ok(Err(message)) => {
            throw(env, "java/lang/IllegalStateException", message);
            default
        }
        Err(_) => {
            throw(
                env,
                "java/lang/IllegalStateException",
                "Rust editor operation panicked".into(),
            );
            default
        }
    }
}

fn new_string(env: &mut JNIEnv, value: String) -> jni::sys::jstring {
    match env.new_string(value) {
        Ok(value) => value.into_raw(),
        Err(error) => {
            throw(
                env,
                "java/lang/OutOfMemoryError",
                format!("Unable to allocate Java string: {error}"),
            );
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorOpen(
    mut env: JNIEnv,
    _class: JClass,
    path: JString,
    initial_text: JString,
) -> jlong {
    boundary(&mut env, 0, |env| {
        let path = string(env, path)?;
        let initial_text = string(env, initial_text)?;
        let editor = Editor::open(path, initial_text).map_err(|error| error.to_string())?;
        let handle = NEXT_EDITOR.fetch_add(1, Ordering::Relaxed);
        if handle == 0 {
            return Err("Editor handle space exhausted".into());
        }
        editors()
            .lock()
            .insert(handle, Arc::new(Mutex::new(editor)));
        Ok(handle as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorClose(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    boundary(&mut env, (), |_env| {
        if handle <= 0 || editors().lock().remove(&(handle as u64)).is_none() {
            return Err("Editor is already closed".into());
        }
        Ok(())
    });
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorText(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |_env| {
        Ok(Some(editor(handle)?.lock().text()))
    });
    value.map_or(std::ptr::null_mut(), |text| new_string(&mut env, text))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorLineCount(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jint {
    boundary(&mut env, 0, |_env| {
        let count = editor(handle)?.lock().line_count();
        jint::try_from(count).map_err(|_| "File has too many lines".into())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorLine(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    line: jint,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |_env| {
        if line < 0 {
            return Err("Line cannot be negative".into());
        }
        let line = editor(handle)?
            .lock()
            .line(line as usize)
            .ok_or_else(|| "Line is outside the document".to_string())?;
        Ok(Some(line))
    });
    value.map_or(std::ptr::null_mut(), |text| new_string(&mut env, text))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorReplace(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start: jint,
    end: jint,
    text: JString,
) -> jlong {
    boundary(&mut env, -1, |env| {
        if start < 0 || end < start {
            return Err("Invalid UTF-16 replacement range".into());
        }
        let text = string(env, text)?;
        editor(handle)?
            .lock()
            .replace(start as usize, end as usize, text)
            .map_err(|error| error.to_string())
            .and_then(|revision| jlong::try_from(revision).map_err(|_| "Revision overflow".into()))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorUndo(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jlong {
    boundary(&mut env, -1, |_env| {
        Ok(editor(handle)?
            .lock()
            .undo()
            .and_then(|revision| jlong::try_from(revision).ok())
            .unwrap_or(-1))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorRedo(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jlong {
    boundary(&mut env, -1, |_env| {
        Ok(editor(handle)?
            .lock()
            .redo()
            .and_then(|revision| jlong::try_from(revision).ok())
            .unwrap_or(-1))
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorRevision(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jlong {
    boundary(&mut env, -1, |_env| {
        jlong::try_from(editor(handle)?.lock().revision()).map_err(|_| "Revision overflow".into())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorSearch(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    pattern: JString,
    regex: jboolean,
    case_sensitive: jboolean,
) -> jintArray {
    boundary(&mut env, std::ptr::null_mut(), |env| {
        let pattern = string(env, pattern)?;
        let matches = editor(handle)?
            .lock()
            .search(&pattern, regex != JNI_FALSE, case_sensitive != JNI_FALSE)
            .map_err(|error| error.to_string())?;
        let mut offsets = Vec::with_capacity(matches.len().saturating_mul(2));
        for found in matches {
            offsets.push(jint::try_from(found.start).map_err(|_| "Search offset overflow")?);
            offsets.push(jint::try_from(found.end).map_err(|_| "Search offset overflow")?);
        }
        let output = env
            .new_int_array(jint::try_from(offsets.len()).map_err(|_| "Too many search results")?)
            .map_err(|error| error.to_string())?;
        env.set_int_array_region(&output, 0, &offsets)
            .map_err(|error| error.to_string())?;
        Ok(output.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorHighlight(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    start_line: jint,
    end_line: jint,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |_env| {
        if start_line < 0 || end_line < start_line {
            return Err("Invalid highlight line range".into());
        }
        let spans = editor(handle)?
            .lock()
            .highlights(start_line as usize, end_line as usize)
            .map_err(|error| error.to_string())?;
        let json = serde_json::to_string(&spans).map_err(|error| error.to_string())?;
        Ok(Some(json))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorMatchingBracket(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    offset: jint,
) -> jint {
    boundary(&mut env, -1, |_env| {
        if offset < 0 {
            return Err("Bracket offset cannot be negative".into());
        }
        let found = editor(handle)?.lock().matching_bracket(offset as usize);
        found.map_or(Ok(-1), |value| {
            jint::try_from(value).map_err(|_| "Bracket offset overflow".into())
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorFoldableLines(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jintArray {
    boundary(&mut env, std::ptr::null_mut(), |env| {
        let lines = editor(handle)?
            .lock()
            .foldable_lines()
            .map_err(|error| error.to_string())?;
        let lines = lines
            .into_iter()
            .map(|line| jint::try_from(line).map_err(|_| "Line number overflow".to_owned()))
            .collect::<Result<Vec<_>, String>>()?;
        let output = env
            .new_int_array(jint::try_from(lines.len()).map_err(|_| "Too many folds")?)
            .map_err(|error| error.to_string())?;
        env.set_int_array_region(&output, 0, &lines)
            .map_err(|error| error.to_string())?;
        Ok(output.into_raw())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_NativeBridge_editorSave(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jlong {
    boundary(&mut env, -1, |_env| {
        let revision = editor(handle)?
            .lock()
            .save()
            .map_err(|error| error.to_string())?;
        jlong::try_from(revision).map_err(|_| "Revision overflow".into())
    })
}

static TERMINALS: LazyLock<TerminalManager> = LazyLock::new(TerminalManager::new);
static PACKAGES: LazyLock<Mutex<HashMap<u64, Arc<PackageManager>>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));
static PACKAGE_PROGRESS: LazyLock<Mutex<HashMap<u64, String>>> =
    LazyLock::new(|| Mutex::new(HashMap::new()));
static NEXT_PACKAGE: AtomicU64 = AtomicU64::new(1);

fn progress_callback(handle: u64) -> ProgressCallback {
    Arc::new(move |progress| {
        if let Ok(json) = serde_json::to_string(&progress) {
            PACKAGE_PROGRESS.lock().insert(handle, json);
        }
    })
}

fn package(handle: jlong) -> Result<Arc<PackageManager>, String> {
    if handle <= 0 {
        return Err("Invalid package manager handle".into());
    }
    PACKAGES
        .lock()
        .get(&(handle as u64))
        .cloned()
        .ok_or_else(|| "Package manager is closed".into())
}

fn json_string<T: serde::Serialize>(value: &T) -> Result<String, String> {
    serde_json::to_string(value).map_err(|error| error.to_string())
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_TerminalBridge_terminalOpen(
    mut env: JNIEnv,
    _class: JClass,
    configuration: JString,
    transcript: JString,
) -> jlong {
    boundary(&mut env, 0, |env| {
        let configuration = string(env, configuration)?;
        let transcript = string(env, transcript)?;
        let configuration: TerminalConfig =
            serde_json::from_str(&configuration).map_err(|error| error.to_string())?;
        let id = TERMINALS
            .spawn_with_transcript(configuration, transcript.as_bytes())
            .map_err(|error| error.to_string())?;
        jlong::try_from(id).map_err(|_| "Terminal handle overflow".into())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_TerminalBridge_terminalWrite(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    bytes: JByteArray,
) {
    boundary(&mut env, (), |env| {
        if handle <= 0 {
            return Err("Invalid terminal handle".into());
        }
        let length = env
            .get_array_length(&bytes)
            .map_err(|error| error.to_string())?;
        let mut input = vec![0_u8; length as usize];
        let signed = unsafe {
            std::slice::from_raw_parts_mut(input.as_mut_ptr().cast::<jbyte>(), input.len())
        };
        env.get_byte_array_region(bytes, 0, signed)
            .map_err(|error| error.to_string())?;
        TERMINALS
            .write(handle as u64, &input)
            .map_err(|error| error.to_string())
    });
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_TerminalBridge_terminalResize(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    columns: jint,
    rows: jint,
) {
    boundary(&mut env, (), |_env| {
        if handle <= 0 || columns <= 0 || rows <= 0 {
            return Err("Invalid terminal handle or dimensions".into());
        }
        let columns = u16::try_from(columns).map_err(|_| "Too many terminal columns")?;
        let rows = u16::try_from(rows).map_err(|_| "Too many terminal rows")?;
        TERMINALS
            .resize(handle as u64, columns, rows)
            .map_err(|error| error.to_string())
    });
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_TerminalBridge_terminalRevision(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jlong {
    boundary(&mut env, -1, |_env| {
        if handle <= 0 {
            return Err("Invalid terminal handle".into());
        }
        let revision = TERMINALS
            .revision(handle as u64)
            .map_err(|error| error.to_string())?;
        jlong::try_from(revision).map_err(|_| "Terminal revision overflow".into())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_TerminalBridge_terminalSnapshot(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    scroll_offset: jint,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |_env| {
        if handle <= 0 || scroll_offset < 0 {
            return Err("Invalid terminal handle or scroll offset".into());
        }
        let snapshot = TERMINALS
            .read_snapshot(handle as u64, scroll_offset as usize)
            .map_err(|error| error.to_string())?;
        Ok(Some(json_string(&snapshot)?))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_TerminalBridge_terminalExitStatus(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |_env| {
        if handle <= 0 {
            return Err("Invalid terminal handle".into());
        }
        let status = TERMINALS
            .exit_status(handle as u64)
            .map_err(|error| error.to_string())?;
        Ok(Some(match status {
            Some(status) => json_string(&status)?,
            None => String::new(),
        }))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_TerminalBridge_terminalExportState(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |_env| {
        if handle <= 0 {
            return Err("Invalid terminal handle".into());
        }
        let state = TERMINALS
            .export_state(handle as u64)
            .map_err(|error| error.to_string())?;
        Ok(Some(json_string(&state)?))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_TerminalBridge_terminalClose(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    boundary(&mut env, (), |_env| {
        if handle <= 0 {
            return Err("Invalid terminal handle".into());
        }
        TERMINALS
            .close(handle as u64)
            .map_err(|error| error.to_string())
    });
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_PackageBridge_packageOpen(
    mut env: JNIEnv,
    _class: JClass,
    prefix: JString,
    cache: JString,
    repositories: JString,
) -> jlong {
    boundary(&mut env, 0, |env| {
        let prefix = string(env, prefix)?;
        let cache = string(env, cache)?;
        let repositories = string(env, repositories)?;
        let repositories: Vec<Repository> =
            serde_json::from_str(&repositories).map_err(|error| error.to_string())?;
        let manager = PackageManager::new(PackageConfig {
            prefix: prefix.into(),
            cache: cache.into(),
            repositories,
        })
        .map_err(|error| error.to_string())?;
        let id = NEXT_PACKAGE.fetch_add(1, Ordering::Relaxed);
        if id == 0 {
            return Err("Package handle space exhausted".into());
        }
        PACKAGES.lock().insert(id, Arc::new(manager));
        PACKAGE_PROGRESS.lock().remove(&id);
        Ok(id as jlong)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_PackageBridge_packageSearch(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    query: JString,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |env| {
        let query = string(env, query)?;
        let packages = package(handle)?
            .search(&query)
            .map_err(|error| error.to_string())?;
        Ok(Some(json_string(&packages)?))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_PackageBridge_packageInfo(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    name: JString,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |env| {
        let name = string(env, name)?;
        let packages = package(handle)?
            .info(&name)
            .map_err(|error| error.to_string())?;
        Ok(Some(json_string(&packages)?))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_PackageBridge_packageList(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |_env| {
        let packages = package(handle)?.list().map_err(|error| error.to_string())?;
        Ok(Some(json_string(&packages)?))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_PackageBridge_packageInstall(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    name: JString,
    constraint: JString,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |env| {
        let name = string(env, name)?;
        let constraint = if constraint.is_null() {
            None
        } else {
            Some(string(env, constraint)?)
        };
        let installed = package(handle)?
            .install(
                &name,
                constraint.as_deref(),
                progress_callback(handle as u64),
            )
            .map_err(|error| error.to_string())?;
        Ok(Some(json_string(&installed)?))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_PackageBridge_packageRemove(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    name: JString,
) {
    boundary(&mut env, (), |env| {
        let name = string(env, name)?;
        package(handle)?
            .remove(&name)
            .map_err(|error| error.to_string())
    });
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_PackageBridge_packageUpgrade(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |_env| {
        let installed = package(handle)?
            .upgrade(progress_callback(handle as u64))
            .map_err(|error| error.to_string())?;
        Ok(Some(json_string(&installed)?))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_PackageBridge_packageProgress(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) -> jni::sys::jstring {
    let value = boundary(&mut env, None, |_env| {
        if handle <= 0 {
            return Err("Invalid package manager handle".into());
        }
        package(handle)?;
        Ok(Some(
            PACKAGE_PROGRESS
                .lock()
                .get(&(handle as u64))
                .cloned()
                .unwrap_or_default(),
        ))
    });
    value.map_or(std::ptr::null_mut(), |json| new_string(&mut env, json))
}

#[no_mangle]
pub extern "system" fn Java_com_sayuki_dangolabs_ide_PackageBridge_packageClose(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    boundary(&mut env, (), |_env| {
        if handle <= 0 || PACKAGES.lock().remove(&(handle as u64)).is_none() {
            return Err("Package manager is already closed".into());
        }
        PACKAGE_PROGRESS.lock().remove(&(handle as u64));
        Ok(())
    });
}

#[allow(dead_code)]
fn assert_jobject(_: JObject<'_>) {}
