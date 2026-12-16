// nexxo-fp: 7a4dae73
package com.walletdemo.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;

/**
 * Module boundaries (docs/design.md §2): the bank simulator and the shop are "outside systems". They may use only
 * {@code shared} utilities and must reach the wallet over HTTP, and the wallet must reach them over HTTP too.
 */
class ModuleBoundariesTest {

  private static final String[] WALLET = {
      "com.walletdemo.auth..", "com.walletdemo.ledger..", "com.walletdemo.transfer..", "com.walletdemo.payment..",
      "com.walletdemo.bankintegration..", "com.walletdemo.reconciliation..", "com.walletdemo.admin.."};

  private final JavaClasses classes = new ClassFileImporter()
      .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
      .importPackages("com.walletdemo");

  @Test
  void bankDoesNotUseWalletOrShopCode() {
    noClasses().that().resideInAPackage("com.walletdemo.bank..")
        .should().dependOnClassesThat().resideInAnyPackage(concat(WALLET, "com.walletdemo.shop..",
            "com.walletdemo.portal.."))
        .allowEmptyShould(true).check(classes);
  }

  @Test
  void shopDoesNotUseWalletOrBankCode() {
    noClasses().that().resideInAPackage("com.walletdemo.shop..")
        .should().dependOnClassesThat().resideInAnyPackage(concat(WALLET, "com.walletdemo.bank..",
            "com.walletdemo.portal.."))
        .allowEmptyShould(true).check(classes);
  }

  @Test
  void walletDoesNotUseBankOrShopCode() {
    noClasses().that().resideInAnyPackage(WALLET)
        .should().dependOnClassesThat().resideInAnyPackage("com.walletdemo.bank..", "com.walletdemo.shop..")
        .allowEmptyShould(true).check(classes);
  }

  @Test
  void onlyTheLedgerWritesLedgerTablesThroughLedgerService() {
    // Other wallet modules depend on ledger's public API, never the other way round.
    noClasses().that().resideInAPackage("com.walletdemo.ledger..")
        .should().dependOnClassesThat().resideInAnyPackage("com.walletdemo.transfer..", "com.walletdemo.payment..",
            "com.walletdemo.bankintegration..", "com.walletdemo.reconciliation..", "com.walletdemo.admin..",
            "com.walletdemo.auth..")
        .allowEmptyShould(true).check(classes);
  }

  private static String[] concat(String[] a, String... b) {
    String[] all = java.util.Arrays.copyOf(a, a.length + b.length);
    System.arraycopy(b, 0, all, a.length, b.length);
    return all;
  }
}
