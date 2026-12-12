package com.sprig.persistence;

import com.sun.jna.Memory;
import com.sun.jna.Platform;
import com.sun.jna.platform.win32.Kernel32;
import com.sun.jna.platform.win32.WinBase;
import com.sun.jna.platform.win32.WinDef;
import com.sun.jna.platform.win32.WinNT;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.HexFormat;

public final class FileIdentity {
    private FileIdentity() {}

    public static String read(Path path, BasicFileAttributes attrs) {
        if (attrs.fileKey() != null) return attrs.fileKey() + ":" + attrs.creationTime();
        return Platform.isWindows() ? windowsId(path) : null;
    }

    // Windows 的 NIO 属性可能没有 fileKey。FILE_ID_INFO 含卷序列号及 128 位文件标识。
    private static String windowsId(Path path) {
        final int fileIdInfo = 18;
        final int size = Long.BYTES + 16;
        var api = Kernel32.INSTANCE;
        var handle = api.CreateFile(path.toString(), 0,
                WinNT.FILE_SHARE_READ | WinNT.FILE_SHARE_WRITE | WinNT.FILE_SHARE_DELETE,
                null, WinNT.OPEN_EXISTING, WinNT.FILE_FLAG_OPEN_REPARSE_POINT, null);
        if (WinBase.INVALID_HANDLE_VALUE.equals(handle)) return null;
        try (var info = new Memory(size)) {
            if (!api.GetFileInformationByHandleEx(handle, fileIdInfo, info, new WinDef.DWORD(size))) return null;
            return HexFormat.of().formatHex(info.getByteArray(0, size));
        } finally {
            api.CloseHandle(handle);
        }
    }
}
