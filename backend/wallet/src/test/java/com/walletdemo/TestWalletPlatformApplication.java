// nexxo-fp: 2e6c144a
package com.walletdemo;

import org.springframework.boot.SpringApplication;

public class TestWalletPlatformApplication {

	public static void main(String[] args) {
		SpringApplication.from(WalletPlatformApplication::main).with(TestcontainersConfiguration.class).run(args);
	}

}
