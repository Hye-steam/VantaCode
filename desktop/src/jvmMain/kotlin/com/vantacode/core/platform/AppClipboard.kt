/*
 * VantaCode Desktop — system clipboard via AWT (usable from non-Compose code, like the
 * terminal session clients), plus a Compose-friendly read/write pair.
 * Copyright (C) 2026 VantaCode contributors. GPL-3.0.
 */
package com.vantacode.core.platform

import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection

object AppClipboard {
    fun setText(text: String): Boolean = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        true
    }.getOrDefault(false)

    fun getText(): String? = runCatching {
        Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String
    }.getOrNull()?.takeIf { it.isNotEmpty() }

    /** 剪贴板里的文件列表（从资源管理器复制文件/图片/视频后 Ctrl+V）：没有时返回 null。 */
    fun getFiles(): List<java.io.File>? = runCatching {
        val contents = Toolkit.getDefaultToolkit().systemClipboard.getContents(null) ?: return null
        if (!contents.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) return null
        @Suppress("UNCHECKED_CAST")
        (contents.getTransferData(DataFlavor.javaFileListFlavor) as? List<*>)
            ?.filterIsInstance<java.io.File>()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** 剪贴板里的图片（截图、复制图片后 Ctrl+V）：没有时返回 null。 */
    fun getImage(): java.awt.Image? = runCatching {
        val contents = Toolkit.getDefaultToolkit().systemClipboard.getContents(null) ?: return null
        if (!contents.isDataFlavorSupported(DataFlavor.imageFlavor)) return null
        contents.getTransferData(DataFlavor.imageFlavor) as? java.awt.Image
    }.getOrNull()
}
