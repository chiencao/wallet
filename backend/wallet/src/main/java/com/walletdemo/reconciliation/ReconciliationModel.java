// nexxo-fp: b2805555
package com.walletdemo.reconciliation;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** Read model of reconciliation runs and items (JSON shapes of the admin API, docs/design.md §6). */
public final class ReconciliationModel {

  private ReconciliationModel() {}

  public enum Trigger { SCHEDULED, EXTERNAL, MANUAL }

  public enum Status { RUNNING, CLEAN, ISSUES, FAILED }

  public enum Kind { MISSING_IN_WALLET, MISSING_IN_BANK, AMOUNT_MISMATCH, LEDGER_IMBALANCE, BALANCE_MISMATCH }

  /** One run. {@code issuesByKind} counts its items per kind. */
  public record RunSummary(
      UUID id,
      LocalDate businessDate,
      Trigger trigger,
      Status status,
      boolean superseded,
      Instant startedAt,
      Instant finishedAt,
      int matchedCount,
      int issueCount,
      Boolean ledgerOk,
      Boolean balanceOk,
      Long bankClosingMinor,
      Long walletSettlementMinor,
      String error,
      Map<String, Integer> issuesByKind) {}

  /** One finding. {@code details} is a JSON object (for MISSING_IN_WALLET: the bank entry's vaNumber, amount, time). */
  public record Item(
      long id,
      UUID runId,
      Kind kind,
      String bankReference,
      UUID journalEntryId,
      Long bankAmountMinor,
      Long walletAmountMinor,
      JsonNode details,
      String status,
      String resolutionNote,
      UUID resolvedBy,
      Instant resolvedAt) {}

  public record RunDetail(RunSummary run, java.util.List<Item> items) {}
}
