package com.repoimpact.store;

/**
 * The caller no longer owns the lease it presented: it expired, was taken over by recovery, or was released. The write
 * that needed the lease did not happen. This is a normal outcome of losing ownership, not a database failure, so it is not
 * a {@link StoreException}; a worker that sees it must stop and write nothing more for that run.
 */
public class LeaseLostException extends IllegalStateException {

    private final String key;

    public LeaseLostException(String key) {
        super("The lease " + key + " is no longer held by this worker");
        this.key = key;
    }

    public String key() {
        return key;
    }
}
