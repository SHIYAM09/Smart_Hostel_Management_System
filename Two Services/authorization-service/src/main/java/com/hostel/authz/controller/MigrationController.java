package com.hostel.authz.controller;

import com.hostel.authz.dto.ApiResponse;
import com.hostel.authz.service.AccountReconciliationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin/migration")
@Tag(name = "Account Migration & Reconciliation", description = "Non-destructive Oracle <-> MongoDB account audit and reconciliation endpoints")
public class MigrationController {

    private final AccountReconciliationService reconciliationService;

    public MigrationController(AccountReconciliationService reconciliationService) {
        this.reconciliationService = reconciliationService;
    }

    @GetMapping("/backup")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Export Pre-Migration Snapshot", description = "Exports read-only snapshot of MongoDB users (without passwords) and students prior to reconciliation.")
    public ResponseEntity<ApiResponse<Map<String, Object>>> exportBackupSnapshot() {
        return ResponseEntity.ok(ApiResponse.success("Pre-migration snapshot exported", reconciliationService.exportPreMigrationBackupSnapshot()));
    }

    @PostMapping("/reconcile")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Reconcile Existing Accounts", description = "Non-destructively inspects or links existing MongoDB users/students with Oracle USERS without deleting records or overwriting passwords.")
    public ResponseEntity<ApiResponse<Map<String, Object>>> reconcile(
            @RequestParam(value = "dryRun", defaultValue = "true") boolean dryRun) {
        return ResponseEntity.ok(ApiResponse.success(
                dryRun ? "Dry-run reconciliation report generated" : "Account reconciliation completed non-destructively",
                reconciliationService.reconcileAccounts(dryRun)));
    }
}
