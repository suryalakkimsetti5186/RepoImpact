package com.repoimpact.exec;

import java.io.IOException;

/** The source tree is larger than the limits allow, so it is not sent to a sandbox. */
public class TreeTooLargeException extends IOException {
    public TreeTooLargeException(String message) {
        super(message);
    }
}
