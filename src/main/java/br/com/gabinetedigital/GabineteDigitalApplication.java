package br.com.gabinetedigital;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.ConfigurableApplicationContext;

@SpringBootApplication
public class GabineteDigitalApplication {

	public static void main(String[] args) {
		ConfigurableApplicationContext context = SpringApplication.run(GabineteDigitalApplication.class, args);
		if (java.util.Arrays.stream(args).anyMatch(arg -> arg.startsWith("--app.finance.maintenance.mode="))) {
			System.exit(SpringApplication.exit(context));
		}
	}

}
