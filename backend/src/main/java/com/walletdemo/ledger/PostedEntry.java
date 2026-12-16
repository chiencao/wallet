// nexxo-fp: 7fed7ea0
package com.walletdemo.ledger;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * A journal entry as stored. {@code replayed} is true when the command matched an existing entry (idempotent retry):
 * no money moved this time.
 */
public record PostedEntry(UUID id, JournalType type, String memo, Instant createdAt, List<Line> lines, boolean replayed) {

  public record Line(UUID accountId, long amountMinor, long balanceAfterMinor) {}

  public Line lineFor(UUID accountId) {
    return lines.stream().filter(l -> l.accountId().equals(accountId)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("account not in entry: " + accountId));
  }

  PostedEntry asReplay() {
    return new PostedEntry(id, type, memo, createdAt, lines, true);
  }
}
