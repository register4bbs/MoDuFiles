/*
 * Copyright (c) 2026 register4bbs
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.io.IOException

/**
 * MoDuFiles: the bytes accepted so far cannot be trusted, so a part file left behind by this
 * attempt must be thrown away instead of resumed from.
 *
 * Two situations produce it: a server that answered a ranged read with data from another offset
 * (see [ParallelRangeDownload]), and a server that refused SFTP write packets and ended up with a
 * shorter file than what was handed to it.
 */
open class UntrustedTransferException(message: String) : IOException(message)
