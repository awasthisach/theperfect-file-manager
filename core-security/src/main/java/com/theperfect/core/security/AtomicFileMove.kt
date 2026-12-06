package com.theperfect.core.security

import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.CopyOption
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

internal fun interface PathMover {
  fun move(source: Path, target: Path, vararg options: CopyOption): Path
}

internal val SystemPathMover: PathMover = PathMover { source, target, options ->
  Files.move(source, target, *options)
}

/**
 * Moves [source] to [target] using [StandardCopyOption.ATOMIC_MOVE] and
 * [StandardCopyOption.REPLACE_EXISTING]. If the filesystem does not support atomic moves,
 * retries once with [StandardCopyOption.REPLACE_EXISTING] only.
 *
 * If the move (or fallback retry) fails, deletes [source] if it still exists and rethrows.
 */
internal fun moveFileAtomicallyWithFallback(
  source: File,
  target: File,
  mover: PathMover = SystemPathMover,
) {
  val sourcePath = source.toPath()
  val targetPath = target.toPath()
  try {
    try {
      mover.move(
        sourcePath,
        targetPath,
        StandardCopyOption.REPLACE_EXISTING,
        StandardCopyOption.ATOMIC_MOVE,
      )
    } catch (_: AtomicMoveNotSupportedException) {
      mover.move(
        sourcePath,
        targetPath,
        StandardCopyOption.REPLACE_EXISTING,
      )
    }
  } catch (e: Exception) {
    source.delete()
    throw e
  }
}
