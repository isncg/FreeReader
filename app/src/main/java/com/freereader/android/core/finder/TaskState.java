package com.freereader.android.core.finder;

/** 下载任务状态机（§17.2）与失败码。 */
public enum TaskState {
    QUEUED, NEED_LOGIN, RESOLVING, DOWNLOADING, VERIFYING, IMPORTED, FAILED, FALLBACK_EXTERNAL;

    public boolean terminal() {
        return this == IMPORTED || this == FAILED || this == FALLBACK_EXTERNAL;
    }

    public static boolean canGo(TaskState from, TaskState to) {
        if (from == null || to == null) return false;
        if (from == to) return true;
        if (from.terminal()) return false;
        switch (from) {
            case QUEUED:
                return to == NEED_LOGIN || to == RESOLVING || to == FAILED || to == FALLBACK_EXTERNAL;
            case NEED_LOGIN:
                return to == RESOLVING || to == FALLBACK_EXTERNAL || to == FAILED;
            case RESOLVING:
                return to == DOWNLOADING || to == FALLBACK_EXTERNAL || to == FAILED;
            case DOWNLOADING:
                return to == VERIFYING || to == FAILED;
            case VERIFYING:
                return to == IMPORTED || to == FAILED;
            default:
                return false;
        }
    }

    public enum FailCode {
        NEED_LOGIN, LOGIN_CANCELLED, NO_DIRECT_LINK, LINK_EXPIRED, TOO_LARGE,
        UNSUPPORTED_FORMAT, CORRUPT, NETWORK, SOURCE_BLOCKED,
        ARCHIVE_ENCRYPTED, NO_BOOK_IN_ARCHIVE
    }
}
