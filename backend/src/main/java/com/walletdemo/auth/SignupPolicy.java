// nexxo-fp: 9a85e7ce
package com.walletdemo.auth;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Sign-up input rules (NIST SP 800-63B): password 12–128 characters, not a known common password, not the email or
 * name; no composition rules (they push people to predictable patterns like "Password1!").
 */
final class SignupPolicy {

  static final int PASSWORD_MIN = 12;
  static final int PASSWORD_MAX = 128;
  static final int NAME_MAX = 60;
  static final int EMAIL_MAX = 254;

  private static final Pattern EMAIL = Pattern.compile("^[^\\s@]{1,64}@[^\\s@.]+(\\.[^\\s@.]+)+$");

  /**
   * Common passwords that pass the length rule (shorter ones are already rejected by length). Compared
   * case-insensitively. Taken from the top of public breach lists (e.g. SecLists) plus obvious variants.
   */
  private static final Set<String> COMMON = Set.of(
      "123456789012", "1234567890123", "12345678901234", "123456789012345", "1234567890qwerty",
      "123123123123", "121212121212", "111111111111", "000000000000", "999999999999", "987654321098",
      "112233445566", "11223344556677", "123qweasdzxc", "1q2w3e4r5t6y", "q1w2e3r4t5y6", "1qaz2wsx3edc",
      "zaq12wsxcde3", "qazwsxedcrfv", "1234qwerasdf", "qwerty123456", "qwertyuiop12", "qwertyuiopas",
      "qwertyqwerty", "qwertyuiopasdfgh", "asdfghjkl123", "asdfasdfasdf", "zxcvbnm12345", "abcdefghijkl",
      "abc123abc123", "abcd1234abcd", "aaaaaaaaaaaa", "password1234", "password12345", "password123!",
      "password123456", "passwordpassword", "password0000", "password2024", "password2025", "password2026",
      "password2027", "passw0rd1234", "p@ssw0rd1234", "p@ssword1234", "p@ssw0rd123!", "mypassword123",
      "secretpassword", "masterpassword", "rootpassword", "adminpassword", "administrator", "administrator1",
      "adminadmin123", "letmein12345", "letmeinletmein", "welcome12345", "welcome123!!", "welcome2026!",
      "changeme1234", "changemenow!", "iloveyou1234", "iloveyouiloveyou", "trustno1trustno1", "baseball1234",
      "football1234", "basketball12", "superman1234", "batman123456", "monkey123456", "dragon123456",
      "sunshine1234", "princess1234", "starwars1234", "whatever1234", "michael12345", "jennifer1234",
      "computer1234", "internet1234", "shadow123456", "master123456", "freedom12345", "summer2026!!",
      "winter2026!!", "spring2026!!", "autumn2026!!", "correcthorsebatterystaple", "thequickbrownfox",
      "qwerty1234567", "qwertyuiop123", "1234567890ab", "0987654321ab", "abcdef123456", "123456abcdef",
      "wallet123456", "walletpassword", "bitcoin12345", "money1234567", "password!!!!", "11111111111111",
      "123456123456", "654321654321", "asdf1234asdf", "zxcvbnmasdfg");

  private SignupPolicy() {}

  static String normaliseEmail(String email) {
    return email == null ? "" : email.strip().toLowerCase(Locale.ROOT);
  }

  static String normaliseName(String name) {
    return name == null ? "" : name.strip();
  }

  /** Field errors as {field, message} maps (empty = valid). Inputs must already be normalised. */
  static List<Map<String, String>> validate(String email, String displayName, String password) {
    List<Map<String, String>> errors = new ArrayList<>();
    if (email.length() > EMAIL_MAX || !EMAIL.matcher(email).matches()) {
      errors.add(error("email", "Enter a valid email address."));
    }
    int nameLength = displayName.codePointCount(0, displayName.length());
    if (nameLength < 1 || nameLength > NAME_MAX || displayName.chars().anyMatch(Character::isISOControl)) {
      errors.add(error("displayName", "Display name must be 1 to " + NAME_MAX + " characters."));
    }
    String pw = password == null ? "" : password;
    int pwLength = pw.codePointCount(0, pw.length());
    if (pwLength < PASSWORD_MIN || pwLength > PASSWORD_MAX) {
      errors.add(error("password", "Password must be " + PASSWORD_MIN + " to " + PASSWORD_MAX + " characters."));
    } else if (isCommon(pw) || pw.equalsIgnoreCase(email) || pw.equalsIgnoreCase(displayName)) {
      errors.add(error("password", "This password is too common or easy to guess. Choose another one."));
    }
    return errors;
  }

  static boolean isCommon(String password) {
    return COMMON.contains(password.toLowerCase(Locale.ROOT));
  }

  private static Map<String, String> error(String field, String message) {
    return Map.of("field", field, "message", message);
  }
}
