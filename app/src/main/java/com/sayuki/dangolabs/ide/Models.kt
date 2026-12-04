package com.sayuki.dangolabs.ide

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

internal val lenientJson = Json { ignoreUnknownKeys = true }
