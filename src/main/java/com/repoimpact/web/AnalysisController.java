package com.repoimpact.web;

import com.repoimpact.store.AnalysisStore;
import com.repoimpact.store.RunRecord;
import com.repoimpact.store.StoredReport;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PostFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Read access to the stored impact reports. */
@RestController
public class AnalysisController {

    private final AnalysisStore store;

    public AnalysisController(AnalysisStore store) {
        this.store = store;
    }

    /** Admins see every run; users only runs of the repositories they were granted. */
    @GetMapping("/api/analyses")
    @PostFilter("@analysisAccess.canReadRepository(filterObject.repository())")
    public List<RunRecord> recent(@RequestParam(value = "repository", required = false) String repository,
                                  @RequestParam(value = "limit", defaultValue = "20") int limit) {
        // a modifiable copy: @PostFilter may remove entries from the returned list
        return new java.util.ArrayList<>(store.recent(repository, Math.min(Math.max(limit, 1), 100)));
    }

    @GetMapping("/api/analyses/{id}")
    @PreAuthorize("@analysisAccess.canRead(#id)")
    public ResponseEntity<StoredReport> report(@PathVariable("id") long id) {
        return store.report(id).map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.notFound().build());
    }
}
