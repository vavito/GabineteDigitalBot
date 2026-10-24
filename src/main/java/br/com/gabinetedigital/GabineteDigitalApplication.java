package br.com.gabinetedigital;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class GabineteDigitalApplication {

	public static void main(String[] args) {
		SpringApplication.run(GabineteDigitalApplication.class, args);
	}

}
