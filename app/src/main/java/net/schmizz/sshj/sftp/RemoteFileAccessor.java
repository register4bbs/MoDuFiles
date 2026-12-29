/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package net.schmizz.sshj.sftp;

import net.schmizz.concurrent.Promise;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import androidx.annotation.NonNull;

public class RemoteFileAccessor {
    private RemoteFileAccessor() {}

    @NonNull
    public static Promise<Response, SFTPException> asyncRead(@NonNull RemoteFile file, long offset,
                                                             int length) throws IOException {
        return file.asyncRead(offset, length);
    }

    /**
     * MoDuFiles: an input stream that keeps {@code maxUnconfirmedReads} read requests in flight.
     *
     * <p>{@link RemoteFile} only exposes these streams through inner classes, so they have to be
     * created from inside this package.
     */
    @NonNull
    public static InputStream newReadAheadInputStream(@NonNull RemoteFile file,
                                                      int maxUnconfirmedReads, long fileOffset) {
        return file.new ReadAheadRemoteFileInputStream(maxUnconfirmedReads, fileOffset);
    }

    /**
     * MoDuFiles: a read-ahead stream limited to {@code readAheadLength} bytes starting at
     * {@code fileOffset}, which keeps a segment of a parallel download inside its own range.
     */
    @NonNull
    public static InputStream newReadAheadInputStream(@NonNull RemoteFile file,
                                                      int maxUnconfirmedReads, long fileOffset,
                                                      long readAheadLength) {
        return file.new ReadAheadRemoteFileInputStream(maxUnconfirmedReads, fileOffset,
                readAheadLength);
    }

    /**
     * MoDuFiles: an output stream that keeps {@code maxUnconfirmedWrites} write requests in flight,
     * starting at {@code startingOffset} (used to append after a resumed part file).
     */
    @NonNull
    public static OutputStream newPipelinedOutputStream(@NonNull RemoteFile file,
                                                         long startingOffset,
                                                         int maxUnconfirmedWrites) {
        return file.new RemoteFileOutputStream(startingOffset, maxUnconfirmedWrites);
    }

}
