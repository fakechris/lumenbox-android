package com.lumenopen.lumenbox.app.ui

import androidx.compose.runtime.saveable.Saver

/**
 * A tab kept across process death is kept by its name (`INV-2764`). A name this version no longer
 * has — a tab renamed or removed since — comes back as the first screen, not as a failure to come
 * back at all: read as an enum constant, a name that is gone stops the restore.
 */
internal fun destinationNamed(name: String?): WorkspacePrimaryDestination =
    WorkspacePrimaryDestination.entries.firstOrNull { it.name == name } ?: WorkspacePrimaryDestination.CONVERSATIONS

/**
 * The same for a segment of 事: a name this version no longer has — `DESKTOP` was one before the
 * segment became 需要你 (`INV-2760`) — comes back as the segment the tab lands on when nothing waits.
 */
internal fun mattersSegmentNamed(name: String?): MattersSegment =
    MattersSegment.entries.firstOrNull { it.name == name } ?: MattersSegment.BOARD_DELIVERABLES

internal val destinationSaver: Saver<WorkspacePrimaryDestination, String> =
    Saver(save = { it.name }, restore = { destinationNamed(it) })

internal val mattersSegmentSaver: Saver<MattersSegment, String> =
    Saver(save = { it.name }, restore = { mattersSegmentNamed(it) })
