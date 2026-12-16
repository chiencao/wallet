// nexxo-fp: 9c47f678
package com.walletdemo.shared;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.walletdemo.shared.money.Money;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class MoneyTest {

  @ParameterizedTest
  @CsvSource({"25,2500", "25.5,2550", "25.50,2550", "0.01,1", " 7.05 ,705", "10000,1000000", "0.10,10"})
  void parsesWithoutFloatingPoint(String input, long expected) {
    assertThat(Money.parseToMinor(input)).isEqualTo(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "0", "0.00", "-1", "1.234", "1,000", "abc", "10000.01", "1e3", ".5", "5."})
  void rejectsInvalidAmounts(String input) {
    assertThatThrownBy(() -> Money.parseToMinor(input)).isInstanceOf(IllegalArgumentException.class);
  }

  @ParameterizedTest
  @CsvSource({"2550,25.50", "5,0.05", "-2550,-25.50", "0,0.00", "100000000,1000000.00"})
  void formats(long minor, String expected) {
    assertThat(Money.format(minor)).isEqualTo(expected);
  }
}
