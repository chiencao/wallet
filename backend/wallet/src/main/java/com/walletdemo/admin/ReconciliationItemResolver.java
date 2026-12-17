// nexxo-fp: 627fbbd3
package com.walletdemo.admin;

import com.walletdemo.ledger.Account;
import com.walletdemo.ledger.AuditLog;
import com.walletdemo.ledger.JournalCommand;
import com.walletdemo.ledger.LedgerQueries;
import com.walletdemo.ledger.LedgerService;
import com.walletdemo.ledger.PostedEntry;
import com.walletdemo.reconciliation.ReconciliationModel.Item;
import com.walletdemo.reconciliation.ReconciliationModel.Kind;
import com.walletdemo.reconciliation.ReconciliationRuns;
import com.walletdemo.shared.web.ApiException;
import com.walletdemo.shared.web.RequestInfo;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Admin actions on reconciliation items. Separation of duties: the only way an admin moves money is
 * POST_MISSING_DEPOSIT, which posts exactly what the bank statement shows (reference, VA, amount) and is idempotent on
 * the bank reference, so it can never credit twice or credit an amount the bank did not receive.
 */
@Service
public class ReconciliationItemResolver {

  public enum Action { POST_MISSING_DEPOSIT, MARK_RESOLVED }

  static final String DEPOSIT_MEMO = "Bank top-up (posted by admin from statement)";

  private final JdbcClient jdbc;
  private final ReconciliationRuns runs;
  private final LedgerService ledger;
  private final LedgerQueries ledgerQueries;
  private final AuditLog audit;

  public ReconciliationItemResolver(JdbcClient jdbc, ReconciliationRuns runs, LedgerService ledger,
      LedgerQueries ledgerQueries, AuditLog audit) {
    this.jdbc = jdbc;
    this.runs = runs;
    this.ledger = ledger;
    this.ledgerQueries = ledgerQueries;
    this.audit = audit;
  }

  /** Resolves the item; the deposit (if any), the item update and the audit event commit together. */
  @Transactional
  public Item resolve(long itemId, Action action, String note, UUID adminId, RequestInfo request) {
    Item item = runs.item(itemId).orElseThrow(() -> ApiException.notFound("item-not-found",
        "Reconciliation item not found."));
    if (!"OPEN".equals(item.status())) {
      throw ApiException.conflict("item-already-resolved", "This item is already resolved.");
    }
    UUID journalEntryId = item.journalEntryId();
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("itemId", itemId);
    details.put("runId", item.runId().toString());
    details.put("kind", item.kind().name());
    details.put("action", action.name());
    if (item.bankReference() != null) {
      details.put("bankReference", item.bankReference());
    }

    if (action == Action.POST_MISSING_DEPOSIT) {
      PostedEntry entry = postMissingDeposit(item, adminId);
      journalEntryId = entry.id();
      details.put("journalEntryId", entry.id().toString());
      details.put("amountMinor", item.bankAmountMinor());
      details.put("replayed", entry.replayed());
    } else if (journalEntryId != null) {
      details.put("journalEntryId", journalEntryId.toString());
    }

    int updated = jdbc.sql("""
            UPDATE wallet.reconciliation_items
            SET status = 'RESOLVED', resolution_note = :note, resolved_by = :admin, resolved_at = now(),
                journal_entry_id = coalesce(journal_entry_id, :entry)
            WHERE id = :id AND status = 'OPEN'""")
        .param("note", note).param("admin", adminId).param("entry", journalEntryId).param("id", itemId)
        .update();
    if (updated == 0) {
      throw ApiException.conflict("item-already-resolved", "This item is already resolved.");
    }
    audit.record(adminId, AuditLog.ActorType.ADMIN, "RECON_ITEM_RESOLVED", request, details);
    return runs.item(itemId).orElseThrow();
  }

  private PostedEntry postMissingDeposit(Item item, UUID adminId) {
    if (item.kind() != Kind.MISSING_IN_WALLET) {
      throw ApiException.unprocessable("action-not-allowed", "Action not allowed",
          "POST_MISSING_DEPOSIT is only allowed for MISSING_IN_WALLET items.");
    }
    String va = item.details() == null || !item.details().hasNonNull("vaNumber") ? null
        : item.details().get("vaNumber").asString();
    if (va == null || item.bankReference() == null || item.bankAmountMinor() == null || item.bankAmountMinor() <= 0) {
      throw ApiException.unprocessable("bank-entry-incomplete", "Bank entry incomplete",
          "The bank entry has no virtual account, reference or amount.");
    }
    Account wallet = ledgerQueries.walletByVaNumber(va).filter(Account::isUserWallet)
        .orElseThrow(() -> ApiException.unprocessable("wallet-not-found", "Wallet not found",
            "No wallet has the virtual account " + va + "."));
    // A virtual account opened after the bank transfer belongs to someone who did not send that money (the VA was
    // unassigned when the bank booked it): never credit them (found by the independent review). Such money needs a
    // suspense account and a manual move: listed as future work; MARK_RESOLVED records the decision meanwhile.
    String bankCreatedAt = item.details() != null && item.details().hasNonNull("bankCreatedAt")
        ? item.details().get("bankCreatedAt").asString() : null;
    if (bankCreatedAt != null) {
      boolean walletIsNewer = jdbc.sql("SELECT created_at > CAST(:t AS timestamptz) FROM wallet.accounts WHERE id = :id")
          .param("t", bankCreatedAt).param("id", wallet.id()).query(Boolean.class).single();
      if (walletIsNewer) {
        throw ApiException.unprocessable("wallet-opened-after-transfer", "Wallet opened after the transfer",
            "Virtual account " + va + " was assigned after the bank booked this transfer, so its current owner did "
                + "not send it. Mark the item resolved and handle the funds manually.");
      }
    }
    return ledger.post(JournalCommand.bankDeposit(item.bankReference(), ledgerQueries.bankSettlement().id(),
        wallet.id(), item.bankAmountMinor(), adminId, DEPOSIT_MEMO));
  }
}
