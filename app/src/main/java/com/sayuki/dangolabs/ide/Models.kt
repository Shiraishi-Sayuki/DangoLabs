package com.sayuki.dangolabs.ide

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal val lenientJson = Json { ignoreUnknownKeys = true }

internal fun languageFor(path: String): String? = when (java.io.File(path).extension.lowercase()) {
    "rs" -> "rust"
    "kt", "kts" -> "kotlin"
    "c", "h" -> "c"
    "cc", "cpp", "cxx", "hpp" -> "cpp"
    "py", "pyi" -> "python"
    "ts", "tsx" -> "typescript"
    "js", "jsx", "mjs", "cjs" -> "javascript"
    else -> null
}
