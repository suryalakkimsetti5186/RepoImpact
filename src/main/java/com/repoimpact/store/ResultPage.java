package com.repoimpact.store;

import java.util.List;

/** One page of results; {@code page} counts from 0. */
public record ResultPage(List<TestExecutionResult> items, int page, int size, long total) {
}
