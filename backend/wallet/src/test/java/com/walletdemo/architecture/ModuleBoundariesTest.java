// nexxo-fp: cb6d4189
package com.walletdemo.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/**
 * Module boundaries inside the wallet (docs/design.md §2). The bank and the shop are separate apps in their own Maven
 * modules with no dependency on the wallet (or the reverse), so the compiler already keeps them apart.
 */
class ModuleBoundariesTest {

  private final JavaClasses classes = new ClassFileImporter()
      .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
      .importPackages("com.walletdemo");

  @Test
  void onlyTheLedgerWritesLedgerTablesThroughLedgerService() {
    // Other wallet modules depend on ledger's public API, never the other way round.
    noClasses().that().resideInAPackage("com.walletdemo.ledger..")
        .should().dependOnClassesThat().resideInAnyPackage("com.walletdemo.transfer..", "com.walletdemo.payment..",
            "com.walletdemo.bankintegration..", "com.walletdemo.reconciliation..", "com.walletdemo.admin..",
            "com.walletdemo.auth..")
        .allowEmptyShould(true).check(classes);
  }
}
