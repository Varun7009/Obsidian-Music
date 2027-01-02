package com.varun.obsidian.core.utils

/** "1 song", "2 songs". Only for nouns whose plural is a plain "s". */
internal fun countLabel(count: Int, singular: String): String =
    if (count == 1) "1 $singular" else "$count ${singular}s"
