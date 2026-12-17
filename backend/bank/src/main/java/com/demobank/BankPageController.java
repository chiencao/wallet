// nexxo-fp: 2dd16bcf
package com.demobank;

import com.demobank.BankTransfers.Chaos;
import com.demobank.support.Money;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * "Demo Bank" page: a customer tops up a wallet virtual account. Post/Redirect/Get with the result in the query string
 * (no session, no flash attributes). The bank does not ask the wallet whether a virtual account exists: a real bank
 * would not know either, so an unknown VA is the wallet's problem (stored, not credited, flagged by reconciliation).
 */
@Controller
class BankPageController {

  private static final Pattern VA = Pattern.compile("^\\d{6,20}$");
  private static final DateTimeFormatter TIME =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss 'UTC'").withZone(ZoneOffset.UTC);

  /** Which demo customer this browser acts as (no login: a simulator). Own name: cookies on localhost ignore ports. */
  static final String CUSTOMER_COOKIE = "BANK-CUSTOMER";

  private final BankTransfers transfers;
  private final BankCustomers customers;
  private final WebhookDispatcher webhooks;
  private final String walletWebhookUrl;
  private final boolean secureCookies;

  BankPageController(BankTransfers transfers, BankCustomers customers, WebhookDispatcher webhooks,
      BankProperties props) {
    this.transfers = transfers;
    this.customers = customers;
    this.secureCookies = props.baseUrl().startsWith("https://");
    this.webhooks = webhooks;
    this.walletWebhookUrl = props.walletWebhookUrl();
  }

  @GetMapping("/")
  String page(@RequestParam(required = false) String va, @RequestParam(required = false) String created,
      @RequestParam(required = false) String resent, @RequestParam(required = false) String error,
      @CookieValue(name = CUSTOMER_COOKIE, required = false) String customerId, Model model) {
    var customer = customers.find(customerId);
    // A link from the wallet (?va=) wins; else the signed-in customer's saved payee (their wallet VA).
    String prefill = va != null ? va : customer.map(BankCustomers.Customer::walletVa).orElse("");
    model.addAttribute("va", prefill == null ? "" : prefill);
    model.addAttribute("customers", customers.all());
    model.addAttribute("customer", customer.orElse(null));
    model.addAttribute("created", created);
    model.addAttribute("resent", resent);
    model.addAttribute("errorMessage", errorMessage(error));
    Integer who = customer.map(BankCustomers.Customer::id).orElse(null);
    model.addAttribute("transfers", transfers.latestOf(who, 10).stream().map(Row::of).toList());
    model.addAttribute("walletWebhookUrl", walletWebhookUrl);
    return "bank/index";
  }

  /** "Signed in as": remembers the chosen demo customer (empty = Guest) in a cookie. */
  @PostMapping("/customer")
  String switchCustomer(@RequestParam(defaultValue = "") String id, HttpServletResponse response) {
    String value = customers.find(id).map(c -> Integer.toString(c.id())).orElse("");
    response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(CUSTOMER_COOKIE, value).httpOnly(true)
        .secure(secureCookies).sameSite("Lax").path("/").maxAge(value.isEmpty() ? Duration.ZERO : Duration.ofDays(30))
        .build().toString());
    return "redirect:/";
  }

  @PostMapping("/topups")
  String topUp(@RequestParam(defaultValue = "") String va, @RequestParam(defaultValue = "") String amount,
      @RequestParam(defaultValue = "NONE") String chaos,
      @CookieValue(name = CUSTOMER_COOKIE, required = false) String customerId) {
    String vaNumber = va.strip();
    if (!VA.matcher(vaNumber).matches()) {
      return redirect(vaNumber, "error", "va");
    }
    long amountMinor;
    try {
      amountMinor = Money.parseToMinor(amount);
    } catch (IllegalArgumentException | ArithmeticException e) {
      return redirect(vaNumber, "error", "amount");
    }
    Chaos mode;
    try {
      mode = Chaos.valueOf(chaos);
    } catch (IllegalArgumentException e) {
      mode = Chaos.NONE;
    }
    Integer sender = customers.find(customerId).map(BankCustomers.Customer::id).orElse(null);
    var transfer = transfers.createIncoming(vaNumber, amountMinor, mode, sender);
    webhooks.afterTopUp(transfer);
    return redirect(vaNumber, "created", transfer.reference());
  }

  @PostMapping("/topups/{reference}/resend-webhook")
  String resend(@PathVariable String reference) {
    return transfers.find(reference)
        .map(t -> {
          webhooks.resend(t);
          return redirect(t.vaNumber(), "resent", t.reference());
        })
        .orElseGet(() -> redirect("", "error", "not-found"));
  }

  /** One line of the "last transfers" table, formatted for display. */
  record Row(String reference, String vaNumber, String amount, String createdAt, String chaos, String webhookStatus,
      int webhookAttempts, String walletAnswer) {
    static Row of(BankTransfers.Transfer t) {
      return new Row(t.reference(), t.vaNumber(), Money.formatUsd(t.amountMinor()), TIME.format(t.createdAt()),
          t.chaos().name(), t.webhookStatus().name(), t.webhookAttempts(),
          t.webhookLastAnswer() == null ? "" : t.webhookLastAnswer());
    }
  }

  private static String redirect(String va, String key, String value) {
    var uri = UriComponentsBuilder.fromPath("/");
    if (!va.isEmpty() && VA.matcher(va).matches()) {
      uri.queryParam("va", va);
    }
    return "redirect:" + uri.queryParam(key, value).encode().build().toUriString();
  }

  private static String errorMessage(String code) {
    if (code == null) {
      return null;
    }
    return switch (code) {
      case "va" -> "Enter a virtual account number (6 to 20 digits).";
      case "amount" -> "Enter an amount between 0.01 and 10000.00, like 25 or 25.50.";
      case "not-found" -> "That transfer does not exist.";
      default -> "Something went wrong.";
    };
  }
}
