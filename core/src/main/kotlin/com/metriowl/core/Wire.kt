package com.metriowl.core

import org.json.JSONArray
import org.json.JSONObject

/** Request shapes are generated. Responses whose OpenAPI schema is simply {data: {}} stay forward-compatible. */
enum class WireType { STRING, BOOLEAN, INTEGER, ARRAY }

data class WireField(
    val name: String,
    val type: WireType,
    val required: Boolean = false,
    val nullable: Boolean = false,
    val maxLength: Int = Int.MAX_VALUE
) {
    fun accepts(body: JSONObject): Boolean {
        if (!body.has(name)) return !required
        if (body.isNull(name)) return nullable
        val value = body.opt(name)
        return when (type) {
            WireType.STRING -> value is String && value.codePointCount(0, value.length) <= maxLength
            WireType.INTEGER -> value is Long || value is Int
            WireType.BOOLEAN -> value is Boolean
            WireType.ARRAY -> value is JSONArray
        }
    }
}

internal fun Op.validate(body: JSONObject?) {
    val input = body ?: JSONObject()
    if (fields.any { !it.accepts(input) } || input.keys().asSequence().any { key -> fields.none { it.name == key } }) {
        throw Failure(422)
    }
}
