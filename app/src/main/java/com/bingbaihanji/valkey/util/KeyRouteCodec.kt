package com.bingbaihanji.valkey.util

import android.util.Base64

object KeyRouteCodec {
    private const val FLAGS = Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING

    fun encode(key: String): String =
        Base64.encodeToString(key.toByteArray(Charsets.UTF_8), FLAGS)

    fun decode(encoded: String): String =
        String(Base64.decode(encoded, FLAGS), Charsets.UTF_8)
}
