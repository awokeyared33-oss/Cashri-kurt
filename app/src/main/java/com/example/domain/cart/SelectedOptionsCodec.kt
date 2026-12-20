package com.example.domain.cart

import com.example.domain.catalog.SelectedProductOption

/**
 * Zero-dependency, escape-safe encoder/decoder for persisting [SelectedProductOption] lists
 * in Room. Works identically on Android API 24+, Robolectric, and plain JVM unit tests.
 */
object SelectedOptionsCodec {
  private const val FIELD_SEP = '\u001F'
  private const val RECORD_SEP = '\u001E'
  private const val ESCAPE = '\\'

  fun encode(options: List<SelectedProductOption>): String {
    if (options.isEmpty()) return ""
    return options
      .sortedWith(compareBy({ it.groupId }, { it.optionId }))
      .joinToString(separator = RECORD_SEP.toString()) { opt ->
        listOf(
          escape(opt.groupId),
          escape(opt.groupName),
          escape(opt.optionId),
          escape(opt.optionName),
          opt.priceDeltaMinor.toString(),
        ).joinToString(separator = FIELD_SEP.toString())
      }
  }

  fun decode(encoded: String?): List<SelectedProductOption> {
    if (encoded.isNullOrEmpty()) return emptyList()
    val records = splitEscaped(encoded, RECORD_SEP)
    val result = ArrayList<SelectedProductOption>(records.size)
    for (record in records) {
      if (record.isEmpty()) continue
      val fields = splitEscaped(record, FIELD_SEP)
      if (fields.size != 5) continue
      val delta = fields[4].toLongOrNull() ?: continue
      result.add(
        SelectedProductOption(
          groupId = unescape(fields[0]),
          groupName = unescape(fields[1]),
          optionId = unescape(fields[2]),
          optionName = unescape(fields[3]),
          priceDeltaMinor = delta,
        ),
      )
    }
    return result
  }

  private fun escape(value: String): String = buildString(value.length) {
    for (ch in value) {
      when (ch) {
        ESCAPE -> append(ESCAPE).append(ESCAPE)
        FIELD_SEP -> append(ESCAPE).append('f')
        RECORD_SEP -> append(ESCAPE).append('r')
        else -> append(ch)
      }
    }
  }

  private fun unescape(value: String): String = buildString(value.length) {
    var i = 0
    while (i < value.length) {
      val ch = value[i]
      if (ch == ESCAPE && i + 1 < value.length) {
        when (val next = value[i + 1]) {
          ESCAPE -> append(ESCAPE)
          'f' -> append(FIELD_SEP)
          'r' -> append(RECORD_SEP)
          else -> append(next)
        }
        i += 2
      } else {
        append(ch)
        i += 1
      }
    }
  }

  private fun splitEscaped(input: String, delimiter: Char): List<String> {
    val parts = mutableListOf<String>()
    val current = StringBuilder()
    var i = 0
    while (i < input.length) {
      val ch = input[i]
      if (ch == ESCAPE && i + 1 < input.length) {
        current.append(ch).append(input[i + 1])
        i += 2
      } else if (ch == delimiter) {
        parts.add(current.toString())
        current.setLength(0)
        i += 1
      } else {
        current.append(ch)
        i += 1
      }
    }
    parts.add(current.toString())
    return parts
  }
}
