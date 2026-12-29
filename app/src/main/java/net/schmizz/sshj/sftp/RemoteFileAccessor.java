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

    @NonNull
    public static SFTPEngine getRequester(@NonNull RemoteFile file) {
        return file.requester;
    }

    /**
     * MoDuFiles: a read stream that keeps {@code maxUnconfirmedReads} requests in flight.
     *
     * <p>{@link RemoteFile} only exposes these streams as inner classes, so they have to be
     * created from inside this package.
     */
    @NonNull
    public static InputStream newReadAheadInputStream(@NonNull RemoteFile file,
                                                      int maxUnconfirmedReads, long fileOffset) {
        return file.new ReadAheadRemoteFileInputStream(maxUnconfirmedReads, fileOffset);
    }

    /**
     * MoDuFiles: a write stream that keeps {@code maxUnconfirmedWrites} packets in flight, starting
     * at {@code startingOffset} (the size of a part file when an upload resumes).
     */
    @NonNull
    public static OutputStream newPipelinedOutputStream(@NonNull RemoteFile file,
                                                        long startingOffset,
                                                        int maxUnconfirmedWrites) {
        return file.new RemoteFileOutputStream(startingOffset, maxUnconfirmedWrites);
    }
}
