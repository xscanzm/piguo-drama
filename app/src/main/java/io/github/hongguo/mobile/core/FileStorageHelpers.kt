// SPDX-License-Identifier: GPL-3.0-only
package io.github.hongguo.mobile.core

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal fun ensureWritableDir(dir: File): File {
    if (dir.exists() && !dir.isDirectory) {
        dir.delete()
    }
    if (!dir.exists()) {
        dir.mkdirs()
    }
    if (!dir.isDirectory) {
        throw IOException("无法创建目录：${dir.absolutePath}")
    }
    return dir
}

internal fun File.openOutputStreamEnsuringParent(append: Boolean = false): FileOutputStream {
    parentFile?.let { ensureWritableDir(it) }
    return FileOutputStream(this, append)
}
