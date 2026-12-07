package com.lumenopen.lumenbox.conversation

/**
 * The line under a list's title: what is true right now, joined — and what is not true leaves no
 * trace. A list of parts that may be absent, joined as it is, writes «null» where a part is missing.
 */
fun statusLine(vararg parts: String?): String = parts.filterNotNull().joinToString(" · ")
